package scholarchain.spark

import java.io.{BufferedReader, File, InputStreamReader}
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.util.zip.GZIPInputStream
import org.apache.spark.sql.Row
import org.apache.spark.sql.types.*
import org.scalatest.funsuite.AnyFunSuite
import scholarchain.core.*
import scholarchain.core.Ids.*
import scholarchain.spark.TestKit.*

/** The Phase 16 group 2 fixture hook: [[FixtureWriter]] writes the one [[PipelineFixture]] in the
  * layout [[Main]] reads, and [[TableDumper]] prints the edge and node tables of a run.
  */
class FixtureHookSpec extends AnyFunSuite:

  private def names(d: File): Set[String] = Option(d.list()).map(_.toSet).getOrElse(Set.empty)

  private def gzLines(f: File): List[String] =
    val in = new BufferedReader(
      new InputStreamReader(new GZIPInputStream(Files.newInputStream(f.toPath)), UTF_8)
    )
    try Iterator.continually(in.readLine()).takeWhile(_ != null).toList
    finally in.close()

  private val tables = List(
    "teams"  -> List("authorPaper", "pair"),
    "ingest" -> List("work", "mention", "venue", "institution", "link"),
    "er"     -> List("researcherCluster", "workCluster", "researcherDecision")
  )

  test("fixture writer: Main's teams/ingest/er layout plus labels.tsv for the eight people") {
    val out = new File(tempDir("fixture-writer"), "fixture-input")
    val r   = FixtureWriter.run(List("--out", out.getPath))
    assert(r.isRight, r)
    assert(names(out) == Set("teams", "ingest", "er", "labels.tsv"))
    tables.foreach { (group, ts) =>
      assert(names(new File(out, group)) == ts.toSet, group)
      ts.foreach(t => assert(names(new File(new File(out, group), t)) == Set("part-00000.gz"), t))
    }
    // the paths handed back are the ones Main builds from --teams, --ingest and --er
    val p = r.toOption.get
    assert(p.authorPaper == new File(new File(out, "teams"), "authorPaper").getPath)
    assert(p.link == new File(new File(out, "ingest"), "link").getPath)
    assert(p.researcherDecision == new File(new File(out, "er"), "researcherDecision").getPath)
    // labels: the Phase 5 canonical ID of each person, computed here independently of the fixture
    val people = List("Ann", "Bob", "Cy", "Dee", "Eve", "Fay", "Gus1", "Gus2")
    val want   = people
      .map(w => s"$w\t${ResearcherId.fromIdentity(SourceType.Dblp, w, w).value}\n")
      .mkString
    val labels = new String(Files.readAllBytes(new File(out, "labels.tsv").toPath), UTF_8)
    assert(labels == want)
    assert(!labels.contains("\r"))
  }

  test("fixture writer: the files are exactly the fixture PipelineSpec reads") {
    val out = new File(tempDir("fixture-writer"), "fx")
    assert(FixtureWriter.run(List("--out", out.getPath)).isRight)
    val flat = new File(tempDir("fixture-flat"), "in")
    PipelineFixture.writeFixture(flat) // what PipelineSpec.runPipeline writes (FixtureOpts())
    tables.foreach { (group, ts) =>
      ts.foreach { t =>
        val a        = new File(new File(new File(out, group), t), "part-00000.gz")
        val b        = new File(new File(flat, t), "part-00000.gz")
        val (la, lb) = (gzLines(a), gzLines(b))
        assert(la.nonEmpty, t)
        assert(la == lb, t)
        assert(
          java.util.Arrays.equals(Files.readAllBytes(a.toPath), Files.readAllBytes(b.toPath)),
          t
        )
      }
    }
    assert(names(flat) == tables.flatMap(_._2).toSet)
    // read back through the core wire contract: 18 mentions, 10 pairs, 8 researcher clusters
    val mentions = gzLines(new File(new File(new File(out, "ingest"), "mention"), "part-00000.gz"))
    assert(mentions.map(Wire.read[AuthorMention]).forall(_.isRight))
    assert(mentions.length == 18)
    assert(
      gzLines(new File(new File(new File(out, "teams"), "pair"), "part-00000.gz")).length == 10
    )
    assert(
      gzLines(
        new File(new File(new File(out, "er"), "researcherCluster"), "part-00000.gz")
      ).length == 8
    )
  }

  test("fixture writer: refuses a non-empty --out, accepts an empty one, checks its arguments") {
    val full = tempDir("fixture-full")
    val keep = new File(full, "keep.txt")
    Files.write(keep.toPath, "x".getBytes(UTF_8))
    val r = FixtureWriter.run(List("--out", full.getPath))
    assert(r.left.toOption.exists(_.contains("not empty")))
    assert(names(full) == Set("keep.txt"))
    assert(
      intercept[IllegalArgumentException](
        FixtureWriter.main(Array("--out", full.getPath))
      ).getMessage.contains("not empty")
    )
    val empty = tempDir("fixture-empty")
    assert(FixtureWriter.run(List("--out", empty.getPath)).isRight)
    assert(names(empty).contains("labels.tsv"))
    assert(FixtureWriter.run(Nil).isLeft)
    assert(FixtureWriter.run(List("--out")).isLeft)
  }

  test("table dumper: edge and node lines, every window, sorted, tab-separated") {
    val run                                                   = tempDir("dumper-run")
    def df(schema: List[(String, DataType)], rows: List[Row]) =
      val l = new java.util.ArrayList[Row]()
      rows.foreach(l.add)
      spark.createDataFrame(l, StructType(schema.map((n, t) => StructField(n, t))))
    df(
      List(
        "a"                      -> StringType,
        "b"                      -> StringType,
        "jointPublicationCount"  -> LongType,
        "firstCollaborationYear" -> IntegerType,
        "lastCollaborationYear"  -> IntegerType,
        "weight"                 -> DoubleType,
        "window"                 -> StringType
      ),
      List(
        Row("rid:y", "rid:z", 1L, 2021, 2021, 1.0, "2021-2021"),
        Row("rid:x", "rid:z", 1L, 2020, 2020, 1.0, "2020-2021"),
        Row("rid:x", "rid:y", 2L, 2020, 2021, 2.0, "2020-2021")
      )
    ).write.partitionBy("window").parquet(new File(run, "edges_coauthored").toURI.toString)
    df(
      List(
        "researcherId"  -> StringType,
        "p_r"           -> LongType,
        "c_r"           -> LongType,
        "coreness"      -> LongType,
        "componentSize" -> LongType,
        "window"        -> StringType
      ),
      List(
        Row("rid:z", 2L, 2L, 1L, 3L, "2020-2021"),
        Row("rid:x", 3L, 2L, 1L, 3L, "2020-2021"),
        Row("rid:y", 1L, 1L, 1L, 2L, "2021-2021"),
        Row("rid:q", 1L, 0L, 0L, 1L, "2020-2021")
      )
    ).write.partitionBy("window").parquet(new File(run, "researcher_metrics").toURI.toString)
    val want = List(
      "edge\t2020-2021\trid:x\trid:y\t2\t2020\t2021",
      "edge\t2020-2021\trid:x\trid:z\t1\t2020\t2020",
      "edge\t2021-2021\trid:y\trid:z\t1\t2021\t2021",
      "node\t2020-2021\trid:q\t0\t0\t1",
      "node\t2020-2021\trid:x\t2\t1\t3",
      "node\t2020-2021\trid:z\t2\t1\t3",
      "node\t2021-2021\trid:y\t1\t1\t2"
    )
    // a run dir given as a local path and as a file: URI dump the same lines
    assert(TableDumper.dump(spark, run.getPath) == want)
    assert(TableDumper.dump(spark, run.toURI.toString) == want)
    val out = new File(tempDir("dumper-out"), "graph-dump.tsv")
    assert(TableDumper.write(spark, run.getPath, out) == Right(7))
    assert(new String(Files.readAllBytes(out.toPath), UTF_8) == want.map(_ + "\n").mkString)
    // never overwritten
    assert(TableDumper.write(spark, run.getPath, out).isLeft)
    assert(new String(Files.readAllBytes(out.toPath), UTF_8) == want.map(_ + "\n").mkString)
  }
