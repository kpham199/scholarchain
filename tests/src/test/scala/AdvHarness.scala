package scholarchain.adversarial

import java.io.File
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.util.zip.GZIPInputStream
import org.apache.hadoop.conf.Configuration
import org.apache.hadoop.fs.Path
import scala.jdk.CollectionConverters.*
import scholarchain.core.*
import scholarchain.hadoop.*

/** One input file: its base name and its raw bytes (bytes, so invalid UTF-8 can be written). */
final case class In(name: String, bytes: Array[Byte])
object In:
  def apply(name: String, text: String): In = In(name, text.getBytes(UTF_8))

/** Helpers that run the real Hadoop jobs (LocalJobRunner) on inputs written by the tests.
  *
  * Everything is written below `tests/target/adversarial` (git-ignored). This object deliberately
  * does NOT use the hadoop module's `TestEnv`: its initializer wipes `modules/hadoop/target/it`,
  * which would race with the hadoop module's own tests when sbt runs both projects in parallel. The
  * Hadoop-on-Windows pieces (LocalCompat, the DiskChecker shim) are reused, not copied.
  */
object Adv:
  val CodeVersion                   = "abc1234"
  val Versions: Map[String, String] =
    Map("dblp" -> "dblp-v", "openalex" -> "oa-v", "crossref" -> "cr-v", "orcid" -> "or-v")

  val repoRoot: File =
    Iterator
      .iterate(new File(".").getAbsoluteFile)(_.getParentFile)
      .takeWhile(_ != null)
      .find(d => new File(d, "build.sbt").exists())
      .getOrElse(throw new IllegalStateException("repository root not found"))

  private def wipe(f: File): Unit =
    Option(f.listFiles()).foreach(_.foreach(wipe))
    f.delete()
    ()

  /** The only place any test output is written: one short directory per test JVM, so a concurrent
    * sbt run of this project cannot wipe it. Stale directories of earlier runs (older than 30
    * minutes, judged by file time; this affects clean-up only, never an assertion) are removed.
    */
  val root: File =
    val parent = new File(repoRoot, "tests/target/adversarial")
    parent.mkdirs()
    val now = System.currentTimeMillis()
    Option(parent.listFiles()).toList.flatten
      .filter(f => now - f.lastModified() > 30L * 60 * 1000)
      .foreach(wipe)
    val f = new File(parent, "r" + ProcessHandle.current().pid())
    wipe(f)
    f.mkdirs()
    f

  /** Sizes of the tracked source trees before any test ran (used by the no-stray-writes check). */
  val baseline: Map[String, Long] = snapshotTrees()

  def snapshotTrees(): Map[String, Long] =
    val roots = List(
      new File(repoRoot, "datasets"),
      new File(repoRoot, "modules/core/src"),
      new File(repoRoot, "modules/hadoop/src"),
      new File(repoRoot, "tests/src")
    )
    def walk(f: File): List[File] =
      if f.isDirectory then Option(f.listFiles()).toList.flatten.flatMap(walk) else List(f)
    val top = Option(new File(repoRoot, "tests").listFiles()).toList.flatten.filter(_.isFile)
    (roots.flatMap(walk) ++ top).map(f => f.getPath -> f.length()).toMap

  private val counter = new java.util.concurrent.atomic.AtomicInteger(0)

  /** Short names keep Hadoop's deep attempt paths below the Windows path limit. */
  def freshDir(name: String): File =
    val d = new File(root, s"${name.take(8)}${counter.incrementAndGet()}")
    d.mkdirs()
    d

  def dirBytes(d: File): Long =
    if d.isDirectory then Option(d.listFiles()).toList.flatten.map(dirBytes).sum else d.length()

  // ---------------------------------------------------------------- settings

  private val provisionalJson: String =
    scala.io.Source
      .fromResource("hadoop-local-values.PROVISIONAL.json")(using scala.io.Codec.UTF8)
      .mkString

  /** Settings through the real values-file path. The shipped provisional file uses 4 partitions;
    * these tests use 1 unless a case says otherwise (every extra reduce task costs seconds under
    * LocalJobRunner), and replace the given `hadoop.*` keys.
    */
  def settingsWith(overrides: (String, Int)*): HadoopSettings =
    val base = ujson.read(provisionalJson)
    base("values")("hadoop.partitions") = ujson.Num(1.0)
    overrides.foreach((k, v) => base("values")(k) = ujson.Num(v.toDouble))
    Pipeline
      .loadSettings(ujson.write(base))
      .fold(es => throw new AssertionError(es.toString), identity)

  val settings: HadoopSettings = settingsWith()

  def params(s: HadoopSettings = settings): RunParams =
    RunParams(s, CodeVersion, "snap", "logical", Versions)

  // ---------------------------------------------------------------- reading

  /** LocalCompat configuration plus a 50 ms completion poll: `Job.waitForCompletion(false)` polls
    * every 5 s by default, which would make every tiny job cost at least 5 s. Test-side only.
    */
  def localConf(dir: File): Configuration =
    val c = LocalCompat.configure(new Configuration(), new File(dir, "_work"))
    c.setInt("mapreduce.client.completion.pollinterval", 50)
    c

  def gz(dir: File): List[String] =
    if !dir.exists() then Nil
    else
      dir
        .listFiles()
        .toList
        .filter(f => f.getName.startsWith("part-") && f.getName.endsWith(".gz"))
        .sortBy(_.getName)
        .flatMap { f =>
          val in = new GZIPInputStream(Files.newInputStream(f.toPath))
          try scala.io.Source.fromInputStream(in, "UTF-8").getLines().toList
          finally in.close()
        }

  def parse[A: upickle.default.Reader](line: String): A =
    Wire.read[A](line).fold(es => throw new AssertionError(es.toString + " in " + line), identity)

  /** Result of a stand-alone ingest job. */
  final case class Ingested(dir: File, counters: Map[String, Long]):
    def count(name: String): Long         = counters.getOrElse(s"scholarchain/$name", 0L)
    def lines(kind: String): List[String] = gz(new File(dir, kind))
    def recs[A: upickle.default.Reader](kind: String): List[A] = lines(kind).map(parse[A])
    def works: List[WorkRecord]                                = recs[WorkRecord]("work")
    def mentions: List[AuthorMention]                          = recs[AuthorMention]("mention")
    def rejects: List[RejectRecord]                            = recs[RejectRecord]("rejects")
    def kinds: List[String]                                    =
      dir.listFiles().toList.filter(f => f.isDirectory && !f.getName.startsWith("_")).map(_.getName)
    def allLines: List[String] = kinds.flatMap(lines)

  private def stage(dir: File, files: Map[String, List[In]]): Map[String, List[Path]] =
    files.map { (ds, fs) =>
      ds -> fs.map { f =>
        val file = new File(dir, s"in-$ds-${f.name}")
        Files.write(file.toPath, f.bytes)
        new Path(file.toURI.toString)
      }
    }

  /** Job 1 alone (ingest-normalize) on the given input files. */
  def ingest(
      name: String,
      files: Map[String, List[In]],
      s: HadoopSettings = settings,
      confTweak: Configuration => Unit = _ => ()
  ): Ingested =
    val dir  = freshDir(name)
    val ins  = stage(dir, files)
    val p    = RunParams(s, CodeVersion, "snap", dir.toURI.getPath + "logical", Versions)
    val out  = new File(dir, "out")
    val conf = localConf(dir)
    confTweak(conf)
    val job = IngestJob.build(conf, p, ins, new Path(out.toURI.toString))
    if !job.waitForCompletion(false) then throw new AssertionError("ingest job failed: " + name)
    val cs = job.getCounters.getGroupNames.asScala.toList.flatMap { g =>
      job.getCounters.getGroup(g).asScala.toList.map(c => s"$g/${c.getName}" -> c.getValue)
    }.toMap
    Ingested(out, cs)

  /** Writes input files for a pipeline run; the returned paths keep the order of `files`. */
  def stagePipeline(dir: File, files: Map[String, List[In]]): PipelineInputs =
    val ins = stage(dir, files)
    PipelineInputs(ins.map((ds, ps) => ds -> ps.map(p => new File(p.toUri).getPath)))

  def nonce(n: Int): String = f"00000000-0000-4000-8000-$n%012d"

  /** The five-job pipeline into `<dir>/out`. */
  def pipeline(
      dir: File,
      inputs: PipelineInputs,
      s: HadoopSettings = settings,
      n: Int = 1
  ): PipelineResult =
    val conf = localConf(dir)
    Pipeline
      .run(
        conf,
        s,
        CodeVersion,
        Versions.filter((k, _) => inputs.paths.contains(k)),
        inputs,
        new File(dir, "out").getPath,
        Some(nonce(n))
      )
      .fold(e => throw new AssertionError(e), identity)

  def runDir(run: JobRun): File = new File(run.dir.toUri)

  def lines(run: JobRun, kind: String): List[String] = gz(new File(runDir(run), kind))

  def recs[A: upickle.default.Reader](run: JobRun, kind: String): List[A] =
    lines(run, kind).map(parse[A])

  /** Sorted logical output of one job: kind to its sorted lines. */
  def logical(run: JobRun): Map[String, List[String]] =
    run.kinds.map(k => k -> lines(run, k).sorted(using IdOrder)).toMap

  /** The totals of every `scholarchain` and `dataset.*` counter (gauges excluded). */
  def totals(run: JobRun): Map[String, Long] =
    run.counters
      .filter(_.group != Counters.GaugeGroup)
      .map(c => s"${c.group}/${c.name}" -> c.value)
      .toMap

  def sha(lines: List[String]): String = Hashing.sha256Hex(lines.mkString("\n"))
