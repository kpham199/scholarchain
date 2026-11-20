package scholarchain.hadoop

import java.io.File
import java.nio.file.Files
import java.util.zip.GZIPInputStream
import org.apache.hadoop.conf.Configuration
import scholarchain.core.*
import scala.jdk.CollectionConverters.*

/** Shared test helpers. All job output goes below `modules/hadoop/target/it` (git-ignored). */
object TestEnv:
  val repoRoot: File =
    Iterator
      .iterate(new File(".").getAbsoluteFile)(_.getParentFile)
      .takeWhile(_ != null)
      .find(d => new File(d, "datasets/dataset-manifest.yaml").exists())
      .getOrElse(throw new IllegalStateException("repository root not found"))

  def repo(path: String): File = new File(repoRoot, path)

  val itRoot: File =
    // start every test JVM with an empty output area (it is under target/, which is git-ignored)
    def wipe(f: File): Unit = { Option(f.listFiles()).foreach(_.foreach(wipe)); f.delete(); () }
    wipe(new File(repoRoot, "modules/hadoop/target/it"))
    val f = repo("modules/hadoop/target/it")
    f.mkdirs()
    f

  def freshDir(name: String): File = Files.createTempDirectory(itRoot.toPath, name + "-").toFile

  val settings: HadoopSettings =
    val text = scala.io.Source
      .fromResource("hadoop-local-values.PROVISIONAL.json")(using scala.io.Codec.UTF8)
      .mkString
    Pipeline.loadSettings(text).fold(es => throw new AssertionError(es.toString), identity)

  lazy val versions: Map[String, String] =
    Pipeline.manifestVersions(
      scala.io.Source.fromFile(repo("datasets/dataset-manifest.yaml"), "UTF-8").mkString
    )

  def localConf(work: File): Configuration = LocalCompat.configure(new Configuration(), work)

  val CodeVersion = "abc1234"

  def sampleInputs: PipelineInputs = PipelineInputs(
    Map(
      "dblp" -> List(
        repo("datasets/samples/dblp/dblp-inproceedings-sigir-mobisys-2020-sample.xml").getPath
      ),
      "openalex" -> (1 to 6).toList.map(i =>
        repo(s"datasets/samples/openalex/openalex-works-by-dblp-doi-part$i.json").getPath
      ),
      "crossref" -> (1 to 4).toList.map(i =>
        repo(s"datasets/samples/crossref/crossref-works-by-dblp-doi-part$i.json").getPath
      ),
      "orcid" -> List(repo("datasets/samples/orcid/orcid-SYNTHETIC-from-dblp-sample.xml").getPath)
    )
  )

  def sampleVersions: Map[String, String] =
    List("dblp", "openalex", "crossref", "orcid").map(d => d -> versions(d)).toMap

  def runPipeline(
      name: String,
      s: HadoopSettings = settings,
      inputs: PipelineInputs = sampleInputs,
      nonce: Option[String] = None,
      rootDir: Option[File] = None
  ): (PipelineResult, File) =
    val root = rootDir.getOrElse(freshDir(name))
    val conf = localConf(new File(root, "_work"))
    val res  = Pipeline.run(
      conf,
      s,
      CodeVersion,
      sampleVersions.filter((k, _) => inputs.paths.contains(k)),
      inputs,
      root.getPath,
      nonce
    )
    (res.fold(e => throw new AssertionError(e), identity), root)

  /** All lines of all part files of one kind of one job run, in file order. */
  def lines(run: JobRun, kind: String): List[String] =
    val dir =
      new File(run.dir.toUri.getPath.stripPrefix("/").replaceFirst("^([A-Za-z]:)", "$1"), kind)
    val d = if dir.exists() then dir else new File(run.dir.toUri.getPath, kind)
    if !d.exists() then Nil
    else
      d.listFiles()
        .toList
        .filter(f => f.getName.startsWith("part-") && f.getName.endsWith(".gz"))
        .sortBy(_.getName)
        .flatMap { f =>
          val in = new GZIPInputStream(Files.newInputStream(f.toPath))
          try scala.io.Source.fromInputStream(in, "UTF-8").getLines().toList
          finally in.close()
        }

  def kindDir(run: JobRun, kind: String): File =
    val d = new File(run.dir.toUri.getPath.stripPrefix("/"), kind)
    if d.exists() then d else new File(run.dir.toUri.getPath, kind)

  def read[A: upickle.default.Reader](ls: List[String]): List[A] =
    ls.map(l =>
      Wire.read[A](l).fold(es => throw new AssertionError(es.toString + " in " + l), identity)
    )
