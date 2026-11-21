package scholarchain.er.run

import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.{Files, Path, Paths}
import scala.jdk.CollectionConverters.*
import scholarchain.core.*
import scholarchain.core.Ids.*
import scholarchain.er.cluster.*
import scholarchain.er.features.FeatureVersion
import scholarchain.er.io.Ndjson
import scholarchain.er.policy.*
import upickle.default.*

/** Parameters of one local run. Directories are the exact kind directories of ONE Phase 4 run (for
  * example `.../run-<hex>/<snapshot>/matchCandidate`), never a root with several runs.
  */
final case class LocalErParams(
    candidates: Path,
    works: Path,
    mentions: Path,
    exactGroups: Path,
    authorPaper: Option[Path],
    valuesFile: Path,
    samplesDir: Path,
    out: Path,
    codeVersion: String
)

object LocalEr:
  /** Loads settings from the shipped defaults (classpath) and the values file. No env vars. */
  def loadSettings(valuesFile: Path): ErSettings =
    val in = LocalEr.getClass.getResourceAsStream("/scholarchain-defaults.json")
    require(in != null, "scholarchain-defaults.json not on classpath")
    val defaults =
      try new String(in.readAllBytes(), UTF_8)
      finally in.close()
    val values = new String(Files.readAllBytes(valuesFile), UTF_8)
    val cfg    = ConfigLoader
      .resolve(defaults, Some(values), Map.empty, Map.empty)
      .fold(es => throw new IllegalArgumentException(es.toString), identity)
    ConfigLoader
      .entityResolution(cfg)
      .fold(es => throw new IllegalArgumentException(es.toString), identity)

  /** SHA-256 over the sorted (relative name, file SHA-256) pairs of every file under `dir`. */
  def sampleHash(dir: Path): String =
    Hashing.digestParts(sampleFiles(dir).flatMap((n, h) => List(n, h)))

  /** (relative name, SHA-256) of every file under `dir`, sorted by name. */
  def sampleFiles(dir: Path): List[(String, String)] =
    val stream = Files.walk(dir)
    try
      stream
        .iterator()
        .asScala
        .filter(Files.isRegularFile(_))
        .toList
        .map(p =>
          dir.relativize(p).toString.replace('\\', '/') -> Hashing.sha256Hex(Files.readAllBytes(p))
        )
        .sortBy(_._1)
    finally stream.close()

  /** `<run-hash dir>/<snapshot dir>/<kind>` of a Phase 4 kind directory, never an absolute path. */
  def relativeInputName(p: Path): String =
    val parts = p.toAbsolutePath.normalize.iterator().asScala.toList.map(_.toString)
    parts.takeRight(3).mkString("/")

  /** The dataset id and version of the input records, taken from THEIR provenance (which Phase 4
    * derived from `datasets/dataset-manifest.yaml`). UNKNOWN when there is none.
    */
  def inputDatasets(provs: List[Provenance]): (String, String) =
    val pairs = provs.map(p => p.datasetId -> p.datasetVersion).distinct.sorted
    if pairs.isEmpty then ("UNKNOWN", "UNKNOWN")
    else (pairs.map(_._1).distinct.mkString("+"), pairs.map((i, v) => s"$i=$v").mkString("; "))

  def provenance(
      kind: String,
      s: ErSettings,
      sampleSha: String,
      codeVersion: String,
      extra: Map[String, String] = Map.empty,
      dataset: (String, String) = ("UNKNOWN", "UNKNOWN")
  ): Provenance =
    Provenance(
      dataset._1,
      dataset._2,
      codeVersion,
      Map(
        "job"            -> "entity-resolution",
        "policyVersion"  -> s.policyVersion,
        "featureVersion" -> FeatureVersion.Current,
        "rulesVersion"   -> Rules.Version,
        "sampleSha256"   -> sampleSha
      ) ++ extra,
      s"er-run/$kind"
    )

  final case class Summary(
      researcherByOutcomePath: Map[(String, String), Int],
      workByOutcomePath: Map[(String, String), Int],
      conflictReasons: Map[(String, String), Int],
      researcherPairs: Int,
      workPairs: Int,
      researcherClusters: Int,
      researcherMultiClusters: Int,
      workClusters: Int,
      workMultiClusters: Int,
      unresolvedRateResearcher: Double,
      unresolvedRateWork: Double,
      authoritativeConflicts: Map[String, Int],
      cannotLinkOnlyConflicts: Map[String, Int]
  )

  def summarize(o: ErOutput): Summary =
    def counts(ds: List[Draft]) =
      ds.groupBy(d => (d.outcome.wire, d.path.wire)).view.mapValues(_.size).toMap
    def rate(ds: List[Draft]) =
      if ds.isEmpty then 0.0
      else ds.count(_.outcome == ResolutionOutcome.Unresolved).toDouble / ds.size
    val conflicts = (o.mention.map(d => ("researcher", d)) ++ o.work.map(d => ("work", d)))
      .filter(_._2.outcome == ResolutionOutcome.Conflict)
      .flatMap((k, d) => d.reasons.map(r => (k, r)))
      .groupBy(identity)
      .view
      .mapValues(_.size)
      .toMap
    Summary(
      counts(o.mention),
      counts(o.work),
      conflicts,
      o.mention.size,
      o.work.size,
      o.mentionClusters.size,
      o.mentionClusters.count(_.members.size > 1),
      o.workClusters.size,
      o.workClusters.count(_.members.size > 1),
      rate(o.mention),
      rate(o.work),
      kinds(o, auth = true),
      kinds(o, auth = false)
    )

  /** Conflict decisions per kind, split into authoritative-ID conflicts and cannot-link-only ones.
    */
  private def kinds(o: ErOutput, auth: Boolean): Map[String, Int] =
    def n(ds: List[Draft]) =
      ds.count(d =>
        d.outcome == ResolutionOutcome.Conflict && ConflictKinds.authoritative(d.reasons) == auth
      )
    Map("researcher" -> n(o.mention), "work" -> n(o.work))

  /** Run end to end and write gzip NDJSON per kind under `params.out`. Adjudication is OFF in the
    * local runner: no adjudicator adapter exists, and enabling it here is an error.
    */
  def run(p: LocalErParams): (ErOutput, Summary) =
    val s = loadSettings(p.valuesFile)
    require(
      !s.adjudication.enabled,
      "match.adjudication.enabled is true but no adjudicator adapter is implemented (fake adjudicator is test-only)"
    )
    val cands = Ndjson.readDir[MatchCandidate](p.candidates)
    val works = Ndjson.readDir[WorkRecord](p.works)
    val ments = Ndjson.readDir[AuthorMention](p.mentions)
    val grps  = Ndjson.readDir[ExactIdGroup](p.exactGroups)
    p.authorPaper.foreach(d => Ndjson.readDir[AuthorPaperRecord](d)) // read and validated only
    val data  = ErData.build(works, ments, grps)
    val out   = Resolver.run(data, cands.map(c => (c.mentionA.value, c.mentionB.value)), s, None)
    val sha   = sampleHash(p.samplesDir)
    val extra = Map(
      "input.matchCandidate" -> relativeInputName(p.candidates),
      "input.work"           -> relativeInputName(p.works),
      "input.mention"        -> relativeInputName(p.mentions),
      "input.exactIdGroup"   -> relativeInputName(p.exactGroups),
      "valuesFile"           -> p.valuesFile.getFileName.toString,
      "inputCandidates"      -> cands.size.toString,
      "inputWorks"           -> works.size.toString
    ) ++ p.authorPaper.map(d => "input.authorPaper" -> relativeInputName(d))
    val dataset         = inputDatasets(works.map(_.provenance) ++ ments.map(_.provenance))
    def prov(k: String) = provenance(k, s, sha, p.codeVersion, extra, dataset)
    Ndjson.writeGz(
      p.out.resolve("researcherDecision"),
      out.mention.map(Decisions.toDecision(_, prov("researcherDecision"), s))
    )
    Ndjson.writeGz(
      p.out.resolve("workDecision"),
      out.work.map(Decisions.toDecision(_, prov("workDecision"), s))
    )
    Ndjson.writeGz(
      p.out.resolve("researcherCluster"),
      out.mentionClusters.map(Decisions.toCluster(_, prov("researcherCluster"), s))
    )
    Ndjson.writeGz(
      p.out.resolve("workCluster"),
      out.workClusters.map(Decisions.toCluster(_, prov("workCluster"), s))
    )
    (out, summarize(out))

  def main(args: Array[String]): Unit =
    val kv = args.toList
      .grouped(2)
      .collect { case List(k, v) if k.startsWith("--") => k.drop(2) -> v }
      .toMap
    def req(k: String) = kv.getOrElse(k, throw new IllegalArgumentException(s"missing --$k"))
    val params         = LocalErParams(
      Paths.get(req("candidates")),
      Paths.get(req("works")),
      Paths.get(req("mentions")),
      Paths.get(req("exact-groups")),
      kv.get("author-paper").map(Paths.get(_)),
      Paths.get(req("values")),
      Paths.get(req("samples")),
      Paths.get(kv.getOrElse("out", "modules/entity-resolution/target/er-run")),
      req("code-version")
    )
    val (_, sm)                             = run(params)
    def show(m: Map[(String, String), Int]) =
      m.toList.sorted.map { case ((o, pa), n) => s"    $o / $pa = $n" }.mkString("\n")
    println(s"researcher pairs: ${sm.researcherPairs}\n${show(sm.researcherByOutcomePath)}")
    println(s"work pairs: ${sm.workPairs}\n${show(sm.workByOutcomePath)}")
    println("conflict reasons:\n" + show(sm.conflictReasons))
    println(
      s"conflicts, authoritative-ID: ${sm.authoritativeConflicts}; cannot-link only (probabilistic): ${sm.cannotLinkOnlyConflicts}"
    )
    println(
      "note: a pair labeled same but turned into a cannot-link conflict drops out of decided recall (strict view and missed list only)"
    )
    println(
      f"unresolved rate: researcher ${sm.unresolvedRateResearcher}%.4f work ${sm.unresolvedRateWork}%.4f"
    )
    println(
      s"clusters: researcher ${sm.researcherClusters} (${sm.researcherMultiClusters} with >1 member), work ${sm.workClusters} (${sm.workMultiClusters} with >1 member)"
    )
