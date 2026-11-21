package scholarchain.er.eval

import java.nio.file.{Files, Path, Paths}
import org.scalatest.funsuite.AnyFunSuite
import scholarchain.core.*
import scholarchain.er.cluster.Resolver
import scholarchain.er.run.LocalEr
import scholarchain.er.testkit.TestKit

/** The per-stratum analysis. Rows in the synthetic tests are made up to test the code; no number
  * computed from them is a result.
  */
class StrataSpec extends AnyFunSuite:
  import ResolutionOutcome.*

  private def er(id: String, label: String, outcome: ResolutionOutcome, unit: String = "") =
    EvalRow(
      id,
      "researcher",
      label,
      if unit.isEmpty then s"u-$id" else unit,
      s"c-$id",
      Prediction(ResolutionPath.ExactId, outcome, None, List("orcid_differs_strong_evidence"))
    )

  private def gr(id: String, label: String) =
    GoldRow(Map("pair_id" -> id, "pair_kind" -> "researcher", "human_label" -> label))

  private val hom = (1 to 12).toList.map { i =>
    val label = if i <= 3 then "same" else "different"
    val out   = if i <= 3 then Conflict else Rejected
    (s"h$i", label, out)
  }
  private val oneUnit  = List("s1", "s2", "s3")
  private val thinRows = List("t1", "t2", "t3")

  private val rows: List[EvalRow] =
    hom.map((id, l, o) => er(id, l, o)) ++
      oneUnit.map(id => er(id, "same", Accepted, unit = "the-one-unit")) ++
      List(er("t1", "same", Accepted), er("t2", "different", Rejected), er("t3", "same", Rejected))
  private val gold: List[GoldRow] =
    hom.map((id, l, _) => gr(id, l)) ++ oneUnit.map(gr(_, "same")) ++ List(
      gr("t1", "same"),
      gr("t2", "different"),
      gr("t3", "same")
    ) ++
      List(gr("t4", "unsure"))
  private val strata: Map[String, String] =
    hom.map(_._1 -> Strata.HomOrcid).toMap ++ oneUnit.map(_ -> Strata.WTitleVar) ++
      thinRows.map(_ -> Strata.RDet) + ("t4" -> Strata.RDet)

  test(
    "per-stratum grouping: homonym stratum is its own block and unsure counts but is no metric"
  ) {
    val t = StrataAnalysis.report(gold, rows, strata)
    assert(t.contains("BY STRATUM (analysis, not headline)"))
    assert(t.contains("Uses ALL labeled rows (dev and test together"))
    assert(t.indexOf("=== HOMONYM_DIFFERENT_ORCID (reported separately from the headline)") >= 0)
    assert(
      t.indexOf("HOMONYM_DIFFERENT_ORCID") < t.indexOf("=== OTHER STRATA ===")
    )
    assert(
      t.contains(
        "stratum homonym_different_orcid: gold rows (all) 12; labeled same/different rows 12 in 12 logical units"
      )
    )
    assert(t.contains("same -> accepted 0, rejected 0, unresolved 0, conflict 3"))
    assert(t.contains("different -> accepted 0, rejected 9, unresolved 0, conflict 0"))
    assert(t.contains("decided view"))
    // researcher_deterministic_bibliographic: 4 gold rows, 3 evaluable, one of them unsure
    assert(
      t.contains(
        "stratum researcher_deterministic_bibliographic: gold rows (all) 4; labeled same/different rows 3 in 3 logical units"
      )
    )
    assert(t.contains("labels same 2, different 1, unsure 1"))
  }

  test(
    "a stratum of one logical unit is a single case with no rate; thin strata show counts only"
  ) {
    val t      = StrataAnalysis.report(gold, rows, strata)
    val single = t.linesIterator.dropWhile(!_.startsWith("stratum work_title_variant")).toList
    val block  = single.takeWhile(l => l.startsWith("stratum work_title") || l.startsWith("  "))
    assert(block.exists(_.contains("SINGLE CASE (one logical unit, 3 row(s)); no rate is given")))
    assert(block.exists(_.contains("label same, outcome accepted")))
    assert(!block.exists(l => l.contains("precision") || l.contains("recall")))
    val thin = t.linesIterator
      .dropWhile(!_.startsWith("stratum researcher_deterministic"))
      .takeWhile(l => l.startsWith("stratum researcher_det") || l.startsWith("  "))
      .toList
    assert(thin.exists(_.contains("THIN: only 3 logical units")))
    assert(thin.exists(_.contains("counts only (thin stratum, not a rate): decided precision 1/1")))
    assert(!thin.exists(l => l.contains("view (") || l.contains("[0.")))
    // a thin block shows counts only: no decimal rate, no "rate:", no interval, anywhere
    assert(thin.nonEmpty)
    assert(!thin.exists(l => l.matches(".*\\d\\.\\d.*")), thin.mkString("\n"))
    assert(!thin.exists(_.contains("rate:")), thin.mkString("\n"))
    assert(!thin.exists(_.contains("[0.")))
    assert(thin.exists(_.contains("coverage: 3 decided of 3 labeled; unresolved: 0")))
    assert(t.contains("thin strata (fewer than 10 logical units):"))
    assert(t.contains("work_title_variant_different_doi (1)"))
    assert(t.contains("researcher_deterministic_bibliographic (3)"))
    assert(!t.contains("homonym_different_orcid (12)")) // 12 units is not thin
  }

  test("strata are used only when the regenerated pair_id set equals the gold pair_id set") {
    val ok = StrataAnalysis.reproduce(Set("a", "b"), Map("a" -> "x", "b" -> "y"))
    assert(ok == Right(Map("a" -> "x", "b" -> "y")))
    val bad = StrataAnalysis.reproduce(Set("a", "b", "c"), Map("a" -> "x", "z" -> "y"))
    val msg = bad.left.getOrElse(fail("a differing pair_id set must not be accepted"))
    assert(msg.startsWith("strata not reproduced"))
    assert(msg.contains("1 only in the regenerated queue, 2 only in the gold file"))
    assert(msg.contains("skipped"))
    // a duplicate gold pair_id (fewer distinct ids than rows) is refused too
    val dup = StrataAnalysis.reproduce(Set("a", "b"), Map("a" -> "x", "b" -> "y"), Some(3))
    assert(dup.left.exists(m => m.startsWith("strata not reproduced") && m.contains("duplicate")))
    assert(StrataAnalysis.reproduce(Set("a"), Map("a" -> "x"), Some(1)) == Right(Map("a" -> "x")))
  }

  private val fixtureDirs = InputDirs(
    Paths.get("run-1/ds/matchCandidate"),
    Paths.get("run-2/ds/work"),
    Paths.get("run-2/ds/mention"),
    Paths.get("run-2/ds/exactIdGroup")
  )
  private val fixtureNames = List("matchCandidate", "work", "mention", "exactIdGroup")
    .zip(List("run-1", "run-2", "run-2", "run-2"))
    .map((k, r) => s"$r/ds/$k")

  /** A synthetic queue meta file generated by the real generator from made-up data, plus the data.
    */
  private def fixture(names: List[String] = fixtureNames) =
    val d =
      TestKit.data(orcids = Map((TestKit.A, 0) -> TestKit.OrcidX, (TestKit.D, 0) -> TestKit.OrcidX))
    val s   = TestKit.settings
    val out = Resolver.run(d, Nil, s, None)
    val res = QueueGenerator.generate(
      d,
      out,
      s,
      QueueGenerator.Seed,
      "2026-01-01",
      "abc1234",
      "samplesha",
      List("a.txt" -> "h"),
      names
    )
    val meta = Files.createTempFile("strata-meta", ".json")
    Files.write(meta, ujson.write(res.meta).getBytes("UTF-8"))
    (meta, d, out, s, res)

  test("a missing meta file gives the 'strata not reproduced' message, nothing is guessed") {
    val d   = TestKit.data()
    val s   = TestKit.settings
    val out = Resolver.run(d, Nil, s, None)
    val r   = StrataRegen.regenerate(
      Paths.get("no-such-meta.json"),
      Map.empty,
      fixtureDirs,
      d,
      out,
      s
    )
    assert(r.left.exists(_.startsWith("strata not reproduced")))
  }

  test("matching metadata on the synthetic fixture yields the strata mapping") {
    val (meta, d, out, s, res) = fixture()
    val r                      = StrataRegen.regenerate(meta, Map.empty, fixtureDirs, d, out, s)
    val (notes, map)           = r.fold(e => fail(e), identity)
    assert(map == StrataAnalysis.mapping(res) && map.nonEmpty)
    assert(StrataAnalysis.reproduce(res.rows.map(_.pairId).toSet, map, Some(res.rows.size)).isRight)
    assert(notes.exists(_.contains("input runs: equal")))
  }

  test("a policyVersion that differs from the meta file refuses the strata section") {
    val (meta, d, out, s, _) = fixture()
    val other                = s.copy(policyVersion = s.policyVersion + "-other")
    val r                    = StrataRegen.regenerate(meta, Map.empty, fixtureDirs, d, out, other)
    val msg                  = r.left.getOrElse(fail("a policyVersion mismatch must refuse"))
    assert(msg.startsWith("strata not reproduced") && msg.contains("policyVersion"))
    assert(msg.contains("skipped"))
  }

  test("featureVersion in the meta file that differs from the current one refuses") {
    val (meta, d, out, s, _) = fixture()
    val j                    = ujson.read(new String(Files.readAllBytes(meta), "UTF-8"))
    j("featureVersion") = "feat-other"
    Files.write(meta, ujson.write(j).getBytes("UTF-8"))
    val r = StrataRegen.regenerate(meta, Map.empty, fixtureDirs, d, out, s)
    assert(
      r.left.exists(m => m.startsWith("strata not reproduced") && m.contains("featureVersion"))
    )
  }

  test("input run directories that differ from the meta file refuse the strata section") {
    val (meta, d, out, s, _) = fixture()
    val moved                = fixtureDirs.copy(works = Paths.get("run-9/ds/work"))
    val r                    = StrataRegen.regenerate(meta, Map.empty, moved, d, out, s)
    val msg                  = r.left.getOrElse(fail("different input run dirs must refuse"))
    assert(msg.startsWith("strata not reproduced") && msg.contains("input run directories"))
  }

  test("a samples hash that differs from the meta file is only a note, not a refusal") {
    val (meta, d, out, s, _) = fixture()
    val samples              = Files.createTempDirectory("strata-samples")
    Files.write(samples.resolve("a.txt"), "x".getBytes("UTF-8"))
    val r = StrataRegen.regenerate(
      meta,
      Map("samples" -> samples.toString),
      fixtureDirs,
      d,
      out,
      s
    )
    val (notes, _) = r.fold(e => fail(e), identity)
    assert(notes.exists(n => n.contains("NOTE ONLY") && n.contains("DIFFERS")))
  }

  private def kids(p: Path): List[Path] =
    val s = Files.list(p)
    try
      import scala.jdk.CollectionConverters.*
      s.iterator().asScala.toList
    finally s.close()

  test(
    "regenerating from the real Phase 4 inputs reproduces the committed pair_id set (guarded: hadoop/target is git-ignored)"
  ) {
    val metaFile = Paths.get(s"gold/${QueueGenerator.QueueName}.meta.json")
    val goldFile = Paths.get(s"gold/${QueueGenerator.QueueName}.csv")
    assume(Files.isRegularFile(metaFile) && Files.isRegularFile(goldFile), "no committed queue")
    val names = ujson
      .read(new String(Files.readAllBytes(metaFile), "UTF-8"))
      .obj
      .get("inputRunDirs")
      .map(_.arr.toList.map(_.str))
      .getOrElse(Nil)
    // Same variable as ClusterSpec. Without it, every ../hadoop/target/local-run* directory is tried
    // (the committed queue was generated from local-run-both), the first that holds all run dirs wins.
    val roots: List[Path] = sys.env.get("SCHOLARCHAIN_ER_PHASE4_ROOT") match
      case Some(r) => List(Paths.get(r))
      case None    =>
        val base = Paths.get("../hadoop/target")
        if !Files.isDirectory(base) then Nil
        else kids(base).filter(_.getFileName.toString.startsWith("local-run")).sorted
    val found =
      roots.find(r => names.nonEmpty && names.forall(n => Files.isDirectory(r.resolve(n))))
    val ok = names.size == 4 && found.isDefined
    if !ok then
      println(
        "*** SKIPPED: strata reproduction test. The meta file lists fewer than 4 inputRunDirs, or the Phase 4 run directories it names are absent (looked under $SCHOLARCHAIN_ER_PHASE4_ROOT or ../hadoop/target/local-run*). The check did NOT run."
      )
    assume(ok, "Phase 4 run directories named in the meta file not present")
    val runs    = names.map(found.get.resolve(_))
    val dirs    = InputDirs(runs(0), runs(1), runs(2), runs(3))
    val s       = LocalEr.loadSettings(Paths.get("config/er-values.PROVISIONAL.json"))
    val (d, cs) = Inputs.load(dirs)
    val out     = Resolver.run(d, cs, s, None)
    val res     =
      StrataRegen.regenerate(metaFile, Map.empty, dirs, d, out, s).fold(e => fail(e), identity)
    val gold =
      GoldFile.parse(new String(Files.readAllBytes(goldFile), "UTF-8")).fold(e => fail(e), identity)
    val map =
      StrataAnalysis
        .reproduce(gold.map(_.pairId).toSet, res._2, Some(gold.size))
        .fold(e => fail(e), identity)
    assert(map.size == gold.size)
    assert(map.values.count(_ == Strata.HomOrcid) == 20)
  }
