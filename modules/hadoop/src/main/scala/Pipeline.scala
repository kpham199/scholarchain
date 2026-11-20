package scholarchain.hadoop

import java.io.File
import java.nio.charset.StandardCharsets.UTF_8
import org.apache.hadoop.conf.Configuration
import org.apache.hadoop.fs.{FileSystem, Path}
import org.apache.hadoop.mapreduce.Job
import scala.jdk.CollectionConverters.*
import scholarchain.core.*
import scholarchain.core.Ids.*

/** Inputs of the pipeline: dataset id to input paths (files or directories). */
final case class PipelineInputs(paths: Map[String, List[String]])

/** What one job produced. */
final case class JobRun(
    jobName: String,
    runId: RunId,
    dir: Path,
    counters: List[CounterValue],
    kinds: List[String]
)

final case class PipelineResult(runs: List[JobRun]):
  def run(job: String): JobRun = runs.find(_.jobName == job).get

  /** Total of a counter in group `scholarchain` over all jobs, or the maximum over partitions for a
    * gauge.
    */
  def total(job: String, name: String): Long =
    run(job).counters.filter(c => c.group == Counters.Group && c.name == name).map(_.value).sum
  def gaugeMax(job: String, name: String): Long =
    run(job).counters
      .filter(c => c.group == Counters.GaugeGroup && c.name.startsWith(name + ".p"))
      .map(_.value)
      .maxOption
      .getOrElse(0L)

/** Runs the five jobs in order on a local Hadoop (LocalJobRunner): `ingest-normalize`,
  * `exact-identifiers`, `teams-and-pairs`, `blocking-candidates`, `candidate-consolidation`.
  *
  * Output of each job: `<outputRoot>/run-<64 hex>/<snapshot-slug>/<kind>/part-r-NNNNN.gz` plus
  * `_SUCCESS` and `_RUN.json` ([[RunReport]]). The run ID is the core [[RunId]] of the job's
  * [[RunManifest]]; the snapshot slug is derived from the dataset versions ([[Slug]]). Record
  * provenance holds the logical location `<outputRoot>/<snapshot-slug>/<kind>` (no run ID), so
  * repeated runs give identical records.
  */
object Pipeline:
  val Jobs5 = List(
    "ingest-normalize",
    "exact-identifiers",
    "teams-and-pairs",
    "blocking-candidates",
    "candidate-consolidation"
  )

  def versionString(versions: Map[String, String]): String =
    versions.toList.sortBy(_._1).map((k, v) => s"$k=$v").mkString("; ")

  private def norm(s: String): String = s.replace('\\', '/')

  def run(
      baseConf: Configuration,
      settings: HadoopSettings,
      codeVersion: String,
      datasetVersions: Map[String, String],
      inputs: PipelineInputs,
      outputRoot: String,
      nonce: Option[String] = None
  ): Either[String, PipelineResult] =
    val root     = norm(outputRoot).stripSuffix("/")
    val allVer   = versionString(datasetVersions)
    val slug     = SlugDatasets.of(datasetVersions)
    val p        = RunParams(settings, codeVersion, slug, s"$root/$slug", datasetVersions)
    val theNonce = nonce.getOrElse(RunManifest.freshNonce())
    val fs       = FileSystem.get(new java.net.URI("file:///"), baseConf)

    def manifest(jobName: String): Either[String, RunManifest] =
      val prov = Provenance(
        datasetVersions.keys.toList.sorted.mkString("+"),
        allVer,
        codeVersion,
        Map(
          "job"                -> jobName,
          "blockMaxSize"       -> settings.blockMaxSize.toString,
          "blockMaxKeys"       -> settings.blockMaxKeysPerMention.toString,
          "teamMaxSize"        -> settings.teamMaxSize.toString,
          "maxRecordBytes"     -> settings.maxRecordBytes.toString,
          "rejectExcerptChars" -> settings.rejectMaxExcerptChars.toString,
          "partitions"         -> settings.partitions.toString,
          "policyVersion"      -> settings.policyVersion
        ),
        s"$root/$slug/$jobName"
      )
      RunManifest.create(theNonce, jobName, prov).left.map(_.map(_.message).mkString("; "))

    def execute(jobName: String, inputsDesc: List[String])(
        mk: Path => Job
    ): Either[String, JobRun] =
      for
        m <- manifest(jobName)
        out = new Path(
          new File(root).getAbsoluteFile.toURI.toString + "/" + m.runId.pathSegment + "/" + slug
        )
        job = mk(out)
        ok  = job.waitForCompletion(false)
        _ <- Either.cond(ok, (), s"job $jobName failed: ${job.getStatus.getFailureInfo}")
        counters = job.getCounters.getGroupNames.asScala.toList
          .filter(g => g.startsWith(Counters.Group) || g.startsWith("dataset."))
          .flatMap(g =>
            job.getCounters
              .getGroup(g)
              .asScala
              .toList
              .map(c => CounterValue(g, c.getName, c.getValue))
          )
          .sortBy(c => c.group + "\u0001" + c.name)(using IdOrder)
        kinds = fs
          .listStatus(out)
          .toList
          .filter(s => s.isDirectory && !s.getPath.getName.startsWith("_"))
          .map(_.getPath.getName)
          .sorted
        report = RunReport(
          RunReport.SchemaVersion,
          m,
          counters,
          inputsDesc,
          kinds.map(k => s"${out.toUri}/$k")
        )
        _ <- RunReportCheck(report)
        _ = write(fs, new Path(out, "_RUN.json"), Wire.write(report))
      yield JobRun(jobName, m.runId, out, counters, kinds)

    def conf                                  = baseConf
    def has(r: JobRun, kind: String): Boolean = r.kinds.contains(kind)

    val ins = inputs.paths.map((k, v) =>
      k -> v.map(s => new Path(new File(s).getAbsoluteFile.toURI.toString))
    )
    for
      j1 <- execute("ingest-normalize", inputs.paths.toList.sortBy(_._1).flatMap(_._2))(out =>
        IngestJob.build(conf, p, ins, out)
      )
      j2 <- execute("exact-identifiers", List(s"${j1.dir}/exactIdKey"))(out =>
        ExactIdsJob.build(conf, p, new Path(j1.dir, "exactIdKey"), out)
      )
      j3 <- execute("teams-and-pairs", List(s"${j1.dir}/work", s"${j1.dir}/mention"))(out =>
        TeamsJob.build(conf, p, new Path(j1.dir, "work"), new Path(j1.dir, "mention"), out)
      )
      j4 <- execute("blocking-candidates", List(s"${j3.dir}/mentionContext"))(out =>
        BlockingJobs.blocking(conf, p, new Path(j3.dir, "mentionContext"), out)
      )
      j5 <- Either
        .cond(has(j4, "candidate"), (), "no candidates were produced")
        .fold(
          _ => Right(None),
          _ =>
            execute("candidate-consolidation", List(s"${j4.dir}/candidate"))(out =>
              BlockingJobs.consolidate(conf, p, new Path(j4.dir, "candidate"), out)
            ).map(Some(_))
        )
    yield PipelineResult(List(j1, j2, j3, j4) ++ j5.toList)

  private object RunReportCheck:
    def apply(r: RunReport): Either[String, Unit] =
      import scholarchain.core.Validation.*
      r.validated.left
        .map(es =>
          "invalid run report: " + es
            .take(3)
            .map(e => e.path + " " + e.message)
            .mkString("; ") + " counters=" + r.counters.filter(_.value < 0).take(5)
        )
        .map(_ => ())

  private def write(fs: FileSystem, p: Path, text: String): Unit =
    val o = fs.create(p, true)
    try o.write(text.getBytes(UTF_8))
    finally o.close()

  /** Dataset versions from `snapshot:` of each `- id:` entry of the dataset manifest. */
  def manifestVersions(manifestText: String): Map[String, String] =
    val Id   = """^  - id: (\S+)\s*$""".r
    val Snap = """^    snapshot: (.*)$""".r
    var cur  = ""
    val out  = Map.newBuilder[String, String]
    manifestText.linesIterator.foreach {
      case Id(id)                  => cur = id
      case Snap(v) if cur.nonEmpty =>
        out += cur -> v.trim.stripPrefix("\"").stripSuffix("\"")
        cur = ""
      case _ => ()
    }
    out.result()

  /** Hadoop settings from a values file in the core loader format plus the shipped defaults. */
  def loadSettings(
      valuesJson: String,
      env: Map[String, String] = Map.empty
  ): Either[List[ValidationError], HadoopSettings] =
    val in       = ConfigLoader.getClass.getResourceAsStream("/scholarchain-defaults.json")
    val defaults =
      try new String(in.readAllBytes(), UTF_8)
      finally in.close()
    ConfigLoader.resolve(defaults, Some(valuesJson), env, Map.empty).flatMap(ConfigLoader.hadoop)

/** Command-line driver for the local pipeline. Arguments: `--manifest <dataset-manifest.yaml>
  * --config <values.json> --output-root <dir> [--work-dir <dir>] [--code-version <hex>] [--nonce
  * <uuid>] [--dblp a,b] [--openalex a,b] [--crossref a,b] [--orcid a,b]`. Paths of a dataset are
  * comma separated files or directories.
  */
object LocalPipeline:
  private def parse(args: List[String]): Map[String, String] =
    args
      .grouped(2)
      .map {
        case List(k, v) if k.startsWith("--") => k.drop(2) -> v
        case other                            =>
          throw new IllegalArgumentException("bad arguments near " + other.mkString(" "))
      }
      .toMap

  private def gitVersion(): String =
    def sh(cmd: String*): String =
      val pr = new ProcessBuilder(cmd*).redirectErrorStream(true).start()
      val s  = new String(pr.getInputStream.readAllBytes(), UTF_8).trim
      pr.waitFor()
      s
    val head  = sh("git", "rev-parse", "--short=12", "HEAD")
    val dirty = sh("git", "status", "--porcelain", "--untracked-files=no").nonEmpty
    if dirty then head + "-dirty" else head

  def main(argv: Array[String]): Unit =
    val a               = parse(argv.toList)
    def need(k: String) = a.getOrElse(k, throw new IllegalArgumentException(s"missing --$k"))
    val versions        =
      Pipeline.manifestVersions(scala.io.Source.fromFile(need("manifest"), "UTF-8").mkString)
    val settings = Pipeline
      .loadSettings(scala.io.Source.fromFile(need("config"), "UTF-8").mkString, sys.env)
      .fold(es => throw new IllegalArgumentException(es.map(_.message).mkString("; ")), identity)
    val ds   = List("dblp", "openalex", "crossref", "orcid").filter(a.contains)
    val used = ds
      .map(d =>
        d -> versions.getOrElse(d, throw new IllegalArgumentException(s"no manifest entry for $d"))
      )
      .toMap
    val inputs = PipelineInputs(
      ds.map(d => d -> a(d).split(',').toList.map(_.trim).filter(_.nonEmpty)).toMap
    )
    val root = need("output-root")
    val work = new File(a.getOrElse("work-dir", root + "/_work"))
    work.mkdirs()
    val conf = LocalCompat.configure(new Configuration(), work)
    val res  = Pipeline.run(
      conf,
      settings,
      a.getOrElse("code-version", gitVersion()),
      used,
      inputs,
      root,
      a.get("nonce")
    )
    res match
      case Left(e) =>
        System.err.println("PIPELINE FAILED: " + e)
        sys.exit(1)
      case Right(r) =>
        r.runs.foreach { j =>
          println(s"JOB ${j.jobName} ${j.runId.value}")
          println(s"  dir ${j.dir.toUri}")
          println(s"  kinds ${j.kinds.mkString(",")}")
          j.counters.foreach(c => println(s"  ${c.group} ${c.name} = ${c.value}"))
        }
        println(s"MAX team size = ${r.gaugeMax("teams-and-pairs", Counters.MaxTeamSize)}")
        println(s"MAX pair expansion = ${r.gaugeMax("teams-and-pairs", Counters.MaxPairExpansion)}")
        println(s"MAX block size = ${r.gaugeMax("blocking-candidates", Counters.MaxBlockSize)}")
