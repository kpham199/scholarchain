package scholarchain.spark

import java.io.File
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.{Files, Paths}
import scholarchain.core.*
import scholarchain.core.Ids.*

/** Command line entry point (`spark-submit` main class, or `sbt "sparkAnalytics/runMain ..."` with
  * `--local`).
  *
  * {{{
  * --teams <dir>      Hadoop teams-and-pairs output: <dir>/authorPaper, <dir>/pair
  * --ingest <dir>     Hadoop ingest-normalize output: <dir>/work, mention, venue, institution, link
  * --er <dir>         entity resolution output: <dir>/researcherCluster, workCluster, researcherDecision
  * --out <dir>        output root (a run-<id> directory is created inside; never overwritten)
  * --config-file <f>  Phase 3 configuration file (graph.* and bridge.* keys); env
  *                    SCHOLARCHAIN_* variables override it as in core
  * --code-version <c> git commit of the code, 7-40 hex digits, optional -dirty
  * --checkpoint-dir <d> checkpoint root; a sub directory per run nonce is used
  * --nonce <uuid4>    optional, fixes the run ID
  * --path-pair a,b   optional, repeatable: extra researcher pair (two researcher IDs) for path search
  * --partitions n    shuffle partitions; default 4 with --local; on a cluster, when absent, the
  *                    submit configuration decides
  * --components-max-rounds n, --kcore-max-rounds n, --lpa-max-rounds n   round limits
  * --local           local[2] session with the Windows safe local file system
  * }}}
  */
object Main:
  private def parse(args: List[String]): Map[String, List[String]] =
    @annotation.tailrec
    def go(a: List[String], acc: Map[String, List[String]]): Map[String, List[String]] = a match
      case "--local" :: rest                    => go(rest, acc.updated("--local", List("true")))
      case k :: v :: rest if k.startsWith("--") =>
        go(rest, acc.updated(k, acc.getOrElse(k, Nil) :+ v))
      case Nil    => acc
      case x :: _ => throw new IllegalArgumentException(s"bad argument: $x")
    go(args, Map.empty)

  /** `a,b` with two valid researcher IDs that differ; returned in canonical order. */
  def parsePathPair(s: String): (String, String) =
    val parts = s.split(",", -1)
    require(parts.length == 2, s"--path-pair must be <researcherId>,<researcherId>, was '$s'")
    val ids = parts.toList.map { x =>
      ResearcherId
        .parse(x.trim)
        .fold(es => throw new IllegalArgumentException(s"--path-pair '$s': $es"), _.value)
    }
    require(ids.head != ids(1), s"--path-pair '$s' names the same researcher twice")
    val List(lo, hi) = ids.sorted(using IdOrder)
    (lo, hi)

  /** Provenance of the configuration file (`--config-file`): its path as given and the SHA-256 of
    * its bytes. Only the graph.* and bridge.* values are used by this job (and recorded as
    * effective values); the match.* values of the file belong to entity resolution and are neither
    * used nor recorded here.
    */
  def configParams(configFile: Option[String]): Map[String, String] = configFile match
    case None    => Map("config.file" -> "(none)", "config.file.sha256" -> "(none)")
    case Some(f) =>
      Map(
        "config.file"        -> f,
        "config.file.sha256" -> Hashing.sha256Hex(Files.readAllBytes(Paths.get(f)))
      )

  def loadPolicy(configFile: Option[String]): PolicySettings =
    val defaults = new String(
      getClass.getResourceAsStream("/scholarchain-defaults.json").readAllBytes(),
      UTF_8
    )
    val file = configFile.map(f => new String(Files.readAllBytes(Paths.get(f)), UTF_8))
    import scala.jdk.CollectionConverters.*
    val resolved = ConfigLoader
      .resolve(defaults, file, System.getenv().asScala.toMap, Map.empty)
      .fold(es => throw new IllegalArgumentException(s"configuration invalid: $es"), identity)
    ConfigLoader
      .policy(resolved)
      .fold(es => throw new IllegalArgumentException(s"policy settings invalid: $es"), identity)

  def main(argv: Array[String]): Unit =
    val a                      = parse(argv.toList)
    def opt(k: String)         = a.get(k).flatMap(_.headOption)
    def one(k: String): String = opt(k).getOrElse(throw new IllegalArgumentException(s"missing $k"))
    val teams                  = one("--teams")
    val ingest                 = one("--ingest")
    val er                     = one("--er")
    val paths                  = InputPaths(
      authorPaper = s"$teams/authorPaper",
      pair = s"$teams/pair",
      work = s"$ingest/work",
      mention = s"$ingest/mention",
      venue = s"$ingest/venue",
      institution = s"$ingest/institution",
      link = s"$ingest/link",
      researcherCluster = s"$er/researcherCluster",
      workCluster = s"$er/workCluster",
      researcherDecision = s"$er/researcherDecision"
    )
    val pol   = loadPolicy(opt("--config-file"))
    val local = a.contains("--local")
    val ckDir = one("--checkpoint-dir")
    val spark =
      if local then
        SparkSessions.local(
          Pipeline.JobName,
          opt("--partitions").map(_.toInt).getOrElse(4),
          new File(ckDir, "spark-tmp")
        )
      else SparkSessions.cluster(Pipeline.JobName, opt("--partitions").map(_.toInt))
    // the effective shuffle partition count (also when the submit configuration chose it)
    val partitions = spark.conf.get("spark.sql.shuffle.partitions").toInt
    val defaults   = JobParams.default(ckDir)
    val params     = defaults.copy(
      partitions = partitions,
      componentsMaxRounds =
        opt("--components-max-rounds").map(_.toInt).getOrElse(defaults.componentsMaxRounds),
      kcoreMaxRounds = opt("--kcore-max-rounds").map(_.toInt).getOrElse(defaults.kcoreMaxRounds),
      lpaMaxRounds = opt("--lpa-max-rounds").map(_.toInt).getOrElse(defaults.lpaMaxRounds),
      extraPathPairs = a.getOrElse("--path-pair", Nil).map(parsePathPair)
    )
    val out = one("--out")
    try
      val r = Pipeline.run(
        spark,
        paths,
        pol,
        params,
        out,
        one("--code-version"),
        opt("--nonce").getOrElse(RunManifest.freshNonce()),
        if local then "local" else "cluster",
        configParams(opt("--config-file"))
      )
      println(s"run ${r.runId} written to ${r.outputDir}")
      r.counters.foreach((k, v) => println(s"COUNTER $k = $v"))
      r.tables.foreach(t =>
        println(s"TABLE ${t.name} rows=${t.rows} partitions=${t.partitions} files=${t.files}")
      )
    finally spark.stop()
