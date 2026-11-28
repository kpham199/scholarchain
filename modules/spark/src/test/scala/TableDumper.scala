package scholarchain.spark

import java.io.File
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import org.apache.spark.sql.{Row, SparkSession}
import org.apache.spark.sql.functions.col

/** Dumps the coauthorship edges and the per-researcher node metrics of one pipeline run as plain
  * text, for the hand-derived graph checks. Test scope; local Spark only, no network, no AWS.
  *
  * Usage: `scholarchain.spark.TableDumper --run <pipeline run dir> --out <file>`. The run dir is
  * the directory holding `_RUN.json` (a local path or a `file:` URI). Lines, tab-separated, LF:
  *   - `edge window a b jointPublicationCount firstCollaborationYear lastCollaborationYear` from
  *     `edges_coauthored`
  *   - `node window researcherId c_r coreness componentSize` from `researcher_metrics`
  *
  * Order: every edge line, then every node line; within each kind sorted by the remaining fields in
  * order (window, then a and b, or researcherId) with plain String ordering. Every window in the
  * tables is dumped; nothing is filtered or aggregated. Null values are written as empty fields.
  * Refuses an existing `--out` file.
  */
object TableDumper:

  val EdgeColumns: List[String] =
    List(
      "window",
      "a",
      "b",
      "jointPublicationCount",
      "firstCollaborationYear",
      "lastCollaborationYear"
    )
  val NodeColumns: List[String] =
    List("window", "researcherId", "c_r", "coreness", "componentSize")

  private val fieldsOrder: Ordering[List[String]] =
    Ordering.Implicits.seqOrdering[List, String](using Ordering.String)

  private def rows(spark: SparkSession, path: String, cols: List[String]): List[List[String]] =
    spark.read
      .option("basePath", path)
      .parquet(path)
      .select(cols.map(c => col(c).cast("string")): _*)
      .collect()
      .toList
      .map((r: Row) => cols.indices.toList.map(i => Option(r.getString(i)).getOrElse("")))
      .sorted(using fieldsOrder)

  /** The dump lines of the run in `runDir`, in the documented order. */
  def dump(spark: SparkSession, runDir: String): List[String] =
    val root     = runDir.stripSuffix("/")
    val previous = spark.conf.getOption("spark.sql.sources.partitionColumnTypeInference.enabled")
    // the window partition value is read back as the written string, never re-typed
    spark.conf.set("spark.sql.sources.partitionColumnTypeInference.enabled", "false")
    try
      rows(spark, s"$root/edges_coauthored", EdgeColumns).map(f => ("edge" :: f).mkString("\t")) ++
        rows(spark, s"$root/researcher_metrics", NodeColumns).map(f => ("node" :: f).mkString("\t"))
    finally
      previous match
        case Some(v) => spark.conf.set("spark.sql.sources.partitionColumnTypeInference.enabled", v)
        case None    => spark.conf.unset("spark.sql.sources.partitionColumnTypeInference.enabled")

  def write(spark: SparkSession, runDir: String, out: File): Either[String, Int] =
    if out.exists then Left(s"--out $out already exists; dumps are never overwritten")
    else
      val lines = dump(spark, runDir)
      Option(out.getAbsoluteFile.getParentFile).foreach(_.mkdirs())
      Files.write(out.toPath, lines.map(_ + "\n").mkString.getBytes(UTF_8))
      Right(lines.length)

  def main(argv: Array[String]): Unit =
    argv.toList match
      case List("--run", run, "--out", out) =>
        val tmp   = Files.createTempDirectory("scholarchain-table-dumper").toFile
        val spark = SparkSessions.local("scholarchain-table-dumper", 2, tmp)
        try
          write(spark, run, new File(out)) match
            case Left(msg) => throw new IllegalArgumentException(msg)
            case Right(n)  => println(s"dumped $n lines to $out")
        finally spark.stop()
      case _ =>
        throw new IllegalArgumentException(
          "usage: scholarchain.spark.TableDumper --run <pipeline run dir> --out <file>"
        )
