package scholarchain.er.eval

import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.{Files, Path, Paths}
import java.time.LocalDate
import scholarchain.core.*
import scholarchain.er.cluster.*
import scholarchain.er.features.FeatureVersion
import scholarchain.er.io.Ndjson
import scholarchain.er.policy.*
import scholarchain.er.run.LocalEr

/** Loading of the Phase 4 kind directories (the same arguments as `LocalEr`). */
final case class InputDirs(
    candidates: Path,
    works: Path,
    mentions: Path,
    exactGroups: Path
)

object Inputs:
  def args(kv: Map[String, String]): InputDirs =
    def req(k: String) = kv.getOrElse(k, throw new IllegalArgumentException(s"missing --$k"))
    InputDirs(
      Paths.get(req("candidates")),
      Paths.get(req("works")),
      Paths.get(req("mentions")),
      Paths.get(req("exact-groups"))
    )

  def parse(args: Array[String]): Map[String, String] =
    args.toList.grouped(2).collect { case List(k, v) if k.startsWith("--") => k.drop(2) -> v }.toMap

  def load(d: InputDirs): (ErData, List[(String, String)]) =
    val cands = Ndjson.readDir[MatchCandidate](d.candidates)
    val works = Ndjson.readDir[WorkRecord](d.works)
    val ments = Ndjson.readDir[AuthorMention](d.mentions)
    val grps  = Ndjson.readDir[ExactIdGroup](d.exactGroups)
    (ErData.build(works, ments, grps), cands.map(c => (c.mentionA.value, c.mentionB.value)))

/** Writes the review queue. Run with `entityResolution/runMain scholarchain.er.eval.QueueRunner`.
  * It refuses to overwrite a queue file unless that file is missing, empty, or positively proven to
  * have every human column empty ([[GoldGuard]]).
  */
object QueueRunner:
  /** Write the three queue files into `outDir`. The guard runs FIRST: on refusal nothing is written
    * and an `IllegalArgumentException` carries the reason.
    */
  def write(outDir: Path, res: QueueResult): Unit =
    val csv = outDir.resolve(s"${QueueGenerator.QueueName}.csv")
    GoldGuard.check(csv).left.foreach(msg => throw new IllegalArgumentException(msg))
    Files.createDirectories(outDir)
    Files.write(csv, GoldFile.render(res.rows).getBytes(UTF_8))
    Files.write(
      outDir.resolve(s"${QueueGenerator.QueueName}.md"),
      QueueGenerator.markdown(res.rows).getBytes(UTF_8)
    )
    Files.write(
      outDir.resolve(s"${QueueGenerator.QueueName}.meta.json"),
      (ujson.write(res.meta, indent = 2) + "\n").getBytes(UTF_8)
    )

  /** Remove the three files of an earlier queue, but ONLY when [[GoldGuard]] proves that its CSV
    * has every human column empty. Returns the guard verdict and what was removed (nothing on a
    * refusal or when the CSV is missing).
    */
  def retire(outDir: Path, oldName: String): (Either[String, Unit], List[Path]) =
    val csv   = outDir.resolve(s"$oldName.csv")
    val check = GoldGuard.check(csv)
    if check.isLeft || !Files.exists(csv) then (check, Nil)
    else
      val files = List(csv, outDir.resolve(s"$oldName.md"), outDir.resolve(s"$oldName.meta.json"))
      val gone  = files.filter(Files.exists(_))
      gone.foreach(Files.delete(_))
      (check, gone)

  def main(args: Array[String]): Unit =
    val kv             = Inputs.parse(args)
    def req(k: String) = kv.getOrElse(k, throw new IllegalArgumentException(s"missing --$k"))
    val dirs           = Inputs.args(kv)
    val s              = LocalEr.loadSettings(Paths.get(req("values")))
    val samples        = Paths.get(req("samples"))
    val outDir         = Paths.get(kv.getOrElse("out-dir", "modules/entity-resolution/gold"))
    val seed           = kv.get("seed").map(_.toLong).getOrElse(QueueGenerator.Seed)
    val date           = kv.getOrElse("date", LocalDate.now().toString)
    val (data, cands)  = Inputs.load(dirs)
    val out            = Resolver.run(data, cands, s, None)
    val runNames       = List(dirs.candidates, dirs.works, dirs.mentions, dirs.exactGroups).map(
      LocalEr.relativeInputName
    )
    val res = QueueGenerator.generate(
      data,
      out,
      s,
      seed,
      date,
      req("code-version"),
      LocalEr.sampleHash(samples),
      LocalEr.sampleFiles(samples),
      runNames
    )
    QueueGenerator.checkMinRows(res).left.foreach(m => throw new IllegalArgumentException(m))
    write(outDir, res)
    println(s"rows: ${res.rows.size}, logical units: ${res.meta("logicalUnits")}")
    if kv.get("retire-previous").contains("true") then
      val (verdict, gone) = retire(outDir, QueueGenerator.PreviousQueueName)
      println(
        s"previous queue guard: ${verdict.fold(m => "REFUSED " + m, _ => "no human cell filled")}"
      )
      println(s"previous queue files removed: ${gone.map(_.getFileName.toString).mkString(", ")}")
    println(s"split check: ${res.meta("splitCheck")}")
    Strata.Targets.foreach { (st, n) =>
      val m = res.meta("strata")(st)
      println(
        s"  $st target $n selected ${m("selectedRows")} rows / ${m("selectedUnits")} units (available ${m("availableRows")} rows / ${m("availableUnits")} units)"
      )
    }

/** Connected components over work-group keys: two groups that appear together in any pair end up in
  * one component, so no group can be split between dev and test.
  */
object GroupClusters:
  def components(pairs: List[(String, String)]): Map[String, String] =
    val parent                  = scala.collection.mutable.Map.empty[String, String]
    def find(x: String): String =
      val p = parent.getOrElseUpdate(x, x)
      if p == x then x
      else
        val r = find(p)
        parent(x) = r
        r
    pairs.foreach { (a, b) =>
      val ra = find(a)
      val rb = find(b)
      if ra != rb then
        if ra < rb then parent(rb) = ra else parent(ra) = rb // the smaller key is the root
    }
    parent.keys.toList.map(k => k -> find(k)).toMap

/** Regenerates the review queue IN MEMORY (nothing is written) to recover the sampling strata. The
  * generator is deterministic, so with the same inputs it yields the same pairs. Seed, date, code
  * version and the input sample hash are read from the queue's meta file (the values the committed
  * queue was generated with); `--samples`, `--code-version` and `--date` may override them (they do
  * not change which pairs are selected). The caller must still compare pair_id sets.
  */
object StrataRegen:
  def regenerate(
      metaFile: Path,
      kv: Map[String, String],
      dirs: InputDirs,
      data: ErData,
      out: scholarchain.er.cluster.ErOutput,
      s: ErSettings
  ): Either[String, (List[String], Map[String, String])] =
    if !Files.isRegularFile(metaFile) then
      Left(
        s"strata not reproduced: meta file $metaFile not found. The per-stratum section is skipped."
      )
    else
      val m     = ujson.read(new String(Files.readAllBytes(metaFile), UTF_8))
      val names = List(dirs.candidates, dirs.works, dirs.mentions, dirs.exactGroups).map(
        LocalEr.relativeInputName
      )
      val metaRuns    = m("inputRunDirs").arr.toList.map(_.str)
      val metaPolicy  = m.obj.get("policyVersion").map(_.str)
      val metaFeature = m.obj.get("featureVersion").map(_.str)
      val mismatches  = List(
        Option.when(!metaPolicy.contains(s.policyVersion))(
          s"policyVersion: loaded ${s.policyVersion}, meta ${metaPolicy.getOrElse("absent")}"
        ),
        Option.when(!metaFeature.contains(FeatureVersion.Current))(
          s"featureVersion: current ${FeatureVersion.Current}, meta ${metaFeature.getOrElse("absent")}"
        ),
        Option.when(names != metaRuns)(
          s"input run directories: given $names, meta $metaRuns"
        )
      ).flatten
      if mismatches.nonEmpty then
        Left(
          s"strata not reproduced: metadata mismatch with ${metaFile.getFileName} (${mismatches.mkString("; ")}). A pair's stratum depends on the matcher output and settings, so it would be misattributed. The per-stratum section is skipped (strata are never guessed)."
        )
      else regenerateChecked(m, metaFile, kv, dirs, data, out, s, names)

  private def regenerateChecked(
      m: ujson.Value,
      metaFile: Path,
      kv: Map[String, String],
      dirs: InputDirs,
      data: ErData,
      out: scholarchain.er.cluster.ErOutput,
      s: ErSettings,
      names: List[String]
  ): Either[String, (List[String], Map[String, String])] =
    val seed        = m("seed").num.toLong
    val date        = kv.getOrElse("date", m("generatedOn").str)
    val codeVersion = kv.getOrElse("code-version", m("codeVersion").str)
    val metaFiles   =
      m("inputSampleFiles").arr.toList.map(o => (o("name").str, o("sha256").str))
    val metaHash                 = m("inputSampleSha256").str
    val (sampleSha, files, note) = kv.get("samples") match
      case None =>
        (metaHash, metaFiles, "sample files: taken from the meta file (--samples not given)")
      case Some(dir) =>
        val d = Paths.get(dir)
        val h = LocalEr.sampleHash(d)
        val n =
          if h == metaHash then s"sample files: $dir hash equals the meta file's"
          else
            s"sample files: NOTE ONLY (not a refusal): $dir hash $h DIFFERS from the meta file's $metaHash (the samples changed since generation; the pair_id check still decides)"
        (h, LocalEr.sampleFiles(d), n)
    val runNote =
      "input runs: equal to the meta file's inputRunDirs (checked; a difference refuses the section)"
    val res =
      QueueGenerator.generate(data, out, s, seed, date, codeVersion, sampleSha, files, names)
    val over =
      if kv.contains("date") || kv.contains("code-version") then ", with overrides" else ""
    val info = List(
      s"strata regenerated in memory: seed $seed, date $date, code version $codeVersion (from ${metaFile.getFileName}$over); policy ${s.policyVersion} (meta: ${m("policyVersion").str})",
      note,
      runNote
    )
    val mapped = StrataAnalysis.mapping(res)
    if mapped.size != res.selected.size then
      Left(
        s"strata not reproduced: the regenerated queue has ${res.selected.size} pairs but ${mapped.size} distinct pair_ids (a duplicate pair_id). The per-stratum section is skipped (strata are never guessed)."
      )
    else Right((info, mapped))

/** Evaluation after the human labeled the queue. Uses only `same` and `different` rows that have a
  * reviewer and a date. It does nothing (and says so) when no usable row exists.
  */
object EvalRunner:
  /** (unit key, group of the left record, group of the right record). */
  private def unitAndGroups(r: GoldRow, data: ErData): (String, String, String) =
    if r.kind == "researcher" then
      val a  = data.views(r.left)
      val b  = data.views(r.right)
      val ga = data.groupKey(a.workId)
      val gb = data.groupKey(b.workId)
      (List(s"$ga#${a.position}", s"$gb#${b.position}").sorted.mkString("||"), ga, gb)
    else
      val ga = data.groupKey(r.left)
      val gb = data.groupKey(r.right)
      (List(ga, gb).sorted.mkString("||"), ga, gb)

  /** Rows with their predictions. The split cluster of a row is the connected component of work
    * groups over ALL rows, so a group that appears in two pairs (A,B) and (B,C) cannot land on both
    * sides of the split. The decision-level `prediction` is unchanged (a pair with no pipeline
    * decision gets a direct policy call there); `clusterLevel` is what the pipeline OUTPUT says:
    * both records in one resolved cluster or not, and whether the pipeline made a decision.
    */
  def evalRows(rows: List[GoldRow], data: ErData, out: ErOutput, s: ErSettings): List[EvalRow] =
    val byKey = (out.mention ++ out.work).map(d => (d.kind.wire, d.left, d.right) -> d).toMap
    def index(cs: List[ClusterOut]) =
      cs.zipWithIndex.flatMap((c, i) => c.members.map(_ -> i)).toMap
    val mentionCl = index(out.mentionClusters)
    val workCl    = index(out.workClusters)
    val ug        = rows.map(unitAndGroups(_, data))
    val comps     = GroupClusters.components(ug.map((_, a, b) => (a, b)))
    rows.zip(ug).map { case (r, (unit, ga, _)) =>
      val kindE        = if r.kind == "researcher" then EntityKind.Mention else EntityKind.Work
      val key          = (kindE.wire, r.left, r.right)
      val cl           = if kindE == EntityKind.Mention then mentionCl else workCl
      val clusterLevel = for
        a <- cl.get(r.left)
        b <- cl.get(r.right)
      yield ClusterPrediction(a == b, byKey.contains(key))
      val d = byKey.getOrElse(
        key,
        if kindE == EntityKind.Mention then
          ResearcherPolicy.decide(data.views(r.left), data.views(r.right), data, s)
        else WorkPolicy.decide(r.left, r.right, data, s)
      )
      EvalRow(
        r.pairId,
        r.kind,
        r.label,
        unit,
        comps(ga),
        Prediction(d.path, d.outcome, d.score, d.reasons),
        r("assistant_suggestion"),
        clusterLevel
      )
    }

  /** The headline text for the held-out TEST rows: per kind, the decision-level report (unchanged)
    * followed by the cluster-level report of the same rows.
    */
  def headline(testR: List[EvalRow], testW: List[EvalRow]): String =
    List(
      Metrics.report("researcher identity", testR),
      ClusterLevel.report("researcher identity", testR),
      Metrics.report("work resolution", testW),
      ClusterLevel.report("work resolution", testW)
    ).mkString("\n")

  /** Rows for the headline: re-thresholding is skipped when the dev choice equals the configured
    * values, so the headline equals the actual output of the pipeline.
    */
  def headlineRows(
      test: List[EvalRow],
      chosen: (Double, Double),
      configured: (Double, Double)
  ): List[EvalRow] =
    if chosen == configured then test
    else Sensitivity.rethreshold(test, chosen._1, chosen._2)

  def main(args: Array[String]): Unit =
    val kv             = Inputs.parse(args)
    def req(k: String) = kv.getOrElse(k, throw new IllegalArgumentException(s"missing --$k"))
    val gold           = GoldFile.load(Paths.get(req("gold"))) match
      case Left(msg) =>
        println(s"cannot use the gold file: $msg")
        sys.exit(2)
      case Right(rows) => rows
    val ver = GoldVerification.verify(gold)
    println(
      s"rows ${ver.rows}, labeled ${ver.labeled} (same ${ver.same}, different ${ver.different}, unsure ${ver.unsure})"
    )
    ver.problems.foreach(p => println(s"  PROBLEM: $p"))
    val usable = GoldVerification.usable(gold)
    if !ver.ok then
      println("labels have problems; not evaluating")
      sys.exit(2)
    else if usable.isEmpty then
      println(
        "no usable labeled rows (same or different with reviewer and date); nothing to evaluate"
      )
      sys.exit(1)
    else
      val s             = LocalEr.loadSettings(Paths.get(req("values")))
      val (data, cands) = Inputs.load(Inputs.args(kv))
      val out           = Resolver.run(data, cands, s, None)
      val rows          = evalRows(usable, data, out, s)
      val sp            = Splitter.split(rows)
      println(
        s"split seed ${sp.seed} ${sp.ratio}: dev ${sp.dev.size} rows, test ${sp.test.size} rows"
      )
      val biggest = rows.groupBy(_.cluster).values.map(_.size).maxOption.getOrElse(0)
      if rows.nonEmpty && biggest * 10 > rows.size * 6 then
        println(
          s"WARNING: the largest cluster has $biggest of ${rows.size} rows, so the dev/test split is very unbalanced"
        )
      val accepts            = List(0.60, 0.65, 0.70, 0.75, 0.80, 0.85, 0.90, 0.95)
      val reviews            = List(0.35, 0.40, 0.45, 0.50, 0.55, 0.60, 0.65, 0.70)
      val devR               = sp.dev.filter(_.kind == "researcher")
      val configured         = (s.autoAcceptThreshold, s.reviewThreshold)
      val (chosen, devCells) = Sensitivity.chooseOnDev(devR, configured, accepts, reviews)
      val same               =
        if chosen == configured then "; equal, so the pipeline output is used unchanged" else ""
      println(
        s"researcher thresholds chosen on DEV only: accept ${chosen._1}, review ${chosen._2} (configured ${configured._1}, ${configured._2}$same)"
      )
      val testR = headlineRows(sp.test.filter(_.kind == "researcher"), chosen, configured)
      val testW = sp.test.filter(_.kind == "work")
      println("HEADLINE (held-out TEST part only)")
      println(headline(testR, testW))
      println(Sensitivity.table("researcher, DEV", devCells))
      println(
        Sensitivity.table(
          "researcher, TEST",
          Sensitivity.grid(sp.test.filter(_.kind == "researcher"), accepts, reviews)
        )
      )
      println(ErrorAnalysis.text(testR ++ testW))
      kv.get("strata-meta") match
        case None =>
          println(
            "BY STRATUM: not run (give --strata-meta <queue meta.json> to regenerate the strata in memory)"
          )
        case Some(metaFile) =>
          val goldIds = gold.map(_.pairId).toSet
          StrataRegen.regenerate(Paths.get(metaFile), kv, Inputs.args(kv), data, out, s) match
            case Left(msg)           => println(msg)
            case Right((notes, map)) =>
              notes.foreach(println)
              StrataAnalysis.reproduce(goldIds, map, Some(gold.size)) match
                case Left(msg)     => println(msg)
                case Right(strata) =>
                  val all = headlineRows(rows.filter(_.kind == "researcher"), chosen, configured) ++
                    rows.filter(_.kind == "work")
                  println(StrataAnalysis.report(gold, all, strata))
