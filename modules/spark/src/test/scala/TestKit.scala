package scholarchain.spark

import java.io.{File, OutputStreamWriter}
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.util.zip.GZIPOutputStream
import org.apache.spark.sql.{DataFrame, Row, SparkSession}
import org.apache.spark.sql.types.*
import scholarchain.core.*
import scholarchain.core.Ids.*
import upickle.default.Writer

object TestKit:
  /** One local session for the whole test JVM (tests of one project run in one forked JVM). */
  lazy val spark: SparkSession =
    SparkSessions.local("scholarchain-spark-tests", 2, tempDir("spark-session"))

  def tempDir(prefix: String): File =
    val d = Files.createTempDirectory(prefix).toFile
    d.deleteOnExit()
    d

  def checkpointer(every: Int = 1): Checkpointer =
    new Checkpointer(spark, tempDir("ckpt").toURI.toString, every)

  /** Graph from simple string IDs: `edges` are (a, b, weight) with a < b, `extraNodes` are isolated
    * nodes.
    */
  def graph(
      edges: List[(String, String, Double)],
      extraNodes: List[String] = Nil
  ): (DataFrame, DataFrame) =
    require(edges.forall((a, b, _) => a < b), "test edges must be written with a < b")
    val ids      = (edges.flatMap((a, b, _) => List(a, b)) ++ extraNodes).distinct.sorted
    val nodeRows = new java.util.ArrayList[Row]()
    ids.foreach(i => nodeRows.add(Row(i)))
    val edgeRows = new java.util.ArrayList[Row]()
    edges.foreach((a, b, w) => edgeRows.add(Row(a, b, w)))
    (
      spark.createDataFrame(nodeRows, StructType(Seq(StructField("id", StringType)))),
      spark.createDataFrame(
        edgeRows,
        StructType(
          Seq(
            StructField("a", StringType),
            StructField("b", StringType),
            StructField("weight", DoubleType)
          )
        )
      )
    )

  def pairsDf(pairs: List[(String, String)]): DataFrame =
    val rows = new java.util.ArrayList[Row]()
    pairs.foreach((a, b) => rows.add(Row(a, b)))
    spark.createDataFrame(
      rows,
      StructType(Seq(StructField("src", StringType), StructField("dst", StringType)))
    )

  /** Raw JSON lines as one extra gzip part (used to plant deliberately broken records). */
  def writeLinesGz(dir: File, name: String, lines: List[String]): Unit =
    dir.mkdirs()
    val out = new OutputStreamWriter(
      new GZIPOutputStream(Files.newOutputStream(new File(dir, name).toPath)),
      UTF_8
    )
    try lines.foreach(l => out.write(l + "\n"))
    finally out.close()

  def writeNdjsonGz[A: Writer](dir: File, items: List[A]): Unit =
    dir.mkdirs()
    val out = new OutputStreamWriter(
      new GZIPOutputStream(Files.newOutputStream(new File(dir, "part-00000.gz").toPath)),
      UTF_8
    )
    try items.foreach(i => out.write(Wire.write(i) + "\n"))
    finally out.close()
