package scholarchain.spark

import org.apache.spark.sql.DataFrame
import org.apache.spark.sql.functions.*
import org.scalatest.funsuite.AnyFunSuite
import scholarchain.spark.TestKit.*

/** Hand-checkable graphs. The expected values below were worked out on paper, not taken from the
  * code's output.
  */
class GraphAlgosSpec extends AnyFunSuite:

  private def toMap[A](df: DataFrame, k: String, v: String): Map[String, A] =
    df.select(k, v).collect().map(r => r.getString(0) -> r.getAs[A](1)).toMap

  test("degree and weighted degree, isolated node has zero") {
    // A-B 2, A-C 1, B-C 1, C-D 3, E isolated
    val (n, e) = graph(
      List(("A", "B", 2.0), ("A", "C", 1.0), ("B", "C", 1.0), ("C", "D", 3.0)),
      List("E")
    )
    val d = GraphAlgos.degrees(n, e)
    assert(
      toMap[Long](d, "id", "degree") == Map("A" -> 2L, "B" -> 2L, "C" -> 3L, "D" -> 1L, "E" -> 0L)
    )
    assert(
      toMap[Double](d, "id", "weightedDegree") ==
        Map("A" -> 3.0, "B" -> 3.0, "C" -> 5.0, "D" -> 3.0, "E" -> 0.0)
    )
  }

  test("connected components: ids, sizes, a long chain needs several rounds, singleton") {
    // chain A-B-C-D-E-F (diameter 5), pair G-H, isolated I
    val (n, e) = graph(
      List(
        ("A", "B", 1.0),
        ("B", "C", 1.0),
        ("C", "D", 1.0),
        ("D", "E", 1.0),
        ("E", "F", 1.0),
        ("G", "H", 1.0)
      ),
      List("I")
    )
    val (c, info) = GraphAlgos.components(n, e, checkpointer(2), 50)
    assert(info.converged)
    assert(info.rounds >= 5, s"a chain of diameter 5 cannot settle in ${info.rounds} rounds")
    assert(
      toMap[String](c, "id", "componentId") ==
        Map(
          "A" -> "cc:A",
          "B" -> "cc:A",
          "C" -> "cc:A",
          "D" -> "cc:A",
          "E" -> "cc:A",
          "F" -> "cc:A",
          "G" -> "cc:G",
          "H" -> "cc:G",
          "I" -> "cc:I"
        )
    )
    val sizes = c
      .select("componentId", "componentSize")
      .distinct()
      .collect()
      .map(r => r.getString(0) -> r.getLong(1))
      .toMap
    assert(sizes == Map("cc:A" -> 6L, "cc:G" -> 2L, "cc:I" -> 1L))
  }

  test("components stop with converged = false when the round limit is too small") {
    val (n, e)    = graph(List(("A", "B", 1.0), ("B", "C", 1.0), ("C", "D", 1.0), ("D", "E", 1.0)))
    val (_, info) = GraphAlgos.components(n, e, checkpointer(), 1)
    assert(!info.converged)
  }

  test("k-core: K4 with a pendant, a triangle, a path and an isolated node") {
    // K4 on A,B,C,D (coreness 3); E hangs on A (1); triangle H,I,J (2); path K-L (1); M isolated (0)
    val (n, e) = graph(
      List(
        ("A", "B", 1.0),
        ("A", "C", 1.0),
        ("A", "D", 1.0),
        ("B", "C", 1.0),
        ("B", "D", 1.0),
        ("C", "D", 1.0),
        ("A", "E", 1.0),
        ("H", "I", 1.0),
        ("H", "J", 1.0),
        ("I", "J", 1.0),
        ("K", "L", 1.0)
      ),
      List("M")
    )
    val (core, info) = GraphAlgos.coreness(n, e, checkpointer(), 100)
    assert(info.converged)
    assert(
      toMap[Long](core, "id", "coreness") ==
        Map(
          "A" -> 3L,
          "B" -> 3L,
          "C" -> 3L,
          "D" -> 3L,
          "E" -> 1L,
          "H" -> 2L,
          "I" -> 2L,
          "J" -> 2L,
          "K" -> 1L,
          "L" -> 1L,
          "M" -> 0L
        )
    )
  }

  private val twoTriangles = List(
    ("A", "B", 1.0),
    ("A", "C", 1.0),
    ("B", "C", 1.0),
    ("C", "D", 1.0),
    ("D", "E", 1.0),
    ("D", "F", 1.0),
    ("E", "F", 1.0)
  )

  test("communities: two triangles joined by one edge split into the two triangles") {
    val (n, e)     = graph(twoTriangles)
    val (comm, in) = GraphAlgos.communities(n, e, checkpointer(), 50)
    assert(in.converged)
    val m = toMap[String](comm, "id", "communityId")
    assert(m("A") == m("B") && m("B") == m("C"), s"left triangle not together: $m")
    assert(m("D") == m("E") && m("E") == m("F"), s"right triangle not together: $m")
    assert(m("A") != m("D"), s"the triangles must be separate communities: $m")
    assert(m("A") == "com:A" && m("D") == "com:D")
    val st   = GraphAlgos.communityStats(comm, e)
    val rows = st.collect().map(r => r.getAs[String]("communityId") -> r).toMap
    assert(rows.keySet == Set("com:A", "com:D"))
    rows.values.foreach { r =>
      assert(r.getAs[Long]("size") == 3L)
      assert(r.getAs[Long]("internalEdges") == 3L)
      assert(r.getAs[Long]("crossCommunityEdges") == 1L)
      assert(r.getAs[Double]("crossCommunityWeight") == 1.0)
    }
    // m = 7, in = 3+3, tot_c = 2*3 + 1 = 7 each: Q = 6/7 - 2*(7/14)^2 = 5/14
    assert(math.abs(GraphAlgos.modularity(st) - 5.0 / 14.0) < 1e-12)
  }

  test("communities are deterministic and a single edge converges (no oscillation)") {
    val (n, e)   = graph(List(("A", "B", 1.0)))
    val (c1, i1) = GraphAlgos.communities(n, e, checkpointer(), 50)
    val (c2, _)  = GraphAlgos.communities(n, e, checkpointer(), 50)
    assert(i1.converged)
    assert(toMap[String](c1, "id", "communityId") == toMap[String](c2, "id", "communityId"))
    assert(toMap[String](c1, "id", "communityId").values.toSet.size == 1)
  }

  test("bridge measures: cross-community degree and participation coefficient") {
    val (n, e)    = graph(twoTriangles)
    val (comm, _) = GraphAlgos.communities(n, e, checkpointer(), 50)
    val br        = GraphAlgos.bridges(n, e, comm, 0.0)
    val rows      = br.collect().map(r => r.getAs[String]("id") -> r).toMap
    // C: neighbours A, B (own community) and D (other): k = 3, P = 1 - (2^2 + 1^2) / 3^2 = 4/9
    assert(rows("C").getAs[Long]("crossCommunityDegree") == 1L)
    assert(math.abs(rows("C").getAs[Double]("participationCoefficient") - 4.0 / 9.0) < 1e-12)
    assert(rows("D").getAs[Long]("crossCommunityDegree") == 1L)
    assert(rows("C").getAs[Boolean]("isBridge") && rows("D").getAs[Boolean]("isBridge"))
    List("A", "B", "E", "F").foreach { x =>
      assert(rows(x).getAs[Long]("crossCommunityDegree") == 0L)
      assert(rows(x).getAs[Double]("participationCoefficient") == 0.0)
      assert(!rows(x).getAs[Boolean]("isBridge"))
    }
    // a minimum score above 4/9 removes the bridge flag, the measures stay
    val strict = GraphAlgos
      .bridges(n, e, comm, 0.5)
      .collect()
      .map(r => r.getString(0) -> r.getAs[Boolean]("isBridge"))
      .toMap
    assert(strict.values.forall(!_))
  }

  private val square = List(
    ("A", "B", 2.0),
    ("A", "C", 1.0),
    ("B", "D", 1.0),
    ("C", "D", 1.0),
    ("D", "E", 1.0)
  )

  private def run(maxHops: Int, cap: Int, pairs: List[(String, String)]) =
    val (n, e) = graph(square)
    GraphAlgos.shortestPaths(
      TestKit.spark,
      n,
      e,
      pairsDf(pairs),
      GraphAlgos.PathBounds(maxHops, cap, 1000),
      checkpointer()
    )

  test("paths: all shortest paths, hop bound, missing and identical nodes") {
    val (paths, status, counts) =
      run(3, 5, List(("A", "D"), ("A", "E"), ("A", "Z"), ("A", "A")))
    val st = status.collect().map(r => r.getString(1) -> r).toMap
    assert(st("D").getString(2) == "found" && st("D").getInt(3) == 2 && st("D").getLong(4) == 2L)
    assert(st("E").getString(2) == "found" && st("E").getInt(3) == 3 && st("E").getLong(4) == 2L)
    assert(st("Z").getString(2) == "node_missing")
    assert(st("A").getString(2) == "same_node")
    val ad = paths
      .where(col("dst") === "D")
      .select("nodes")
      .collect()
      .map(_.getSeq[String](0).mkString(">"))
      .toSet
    assert(ad == Set("A>B>D", "A>C>D"))
    val ae = paths
      .where(col("dst") === "E")
      .select("nodes")
      .collect()
      .map(_.getSeq[String](0).mkString(">"))
      .toSet
    assert(ae == Set("A>B>D>E", "A>C>D>E"))
    assert(counts("dropped.pathCap") == 0L)
  }

  test("paths: the hop bound is respected and reported as not found within the bound") {
    val (paths, status, _) = run(2, 5, List(("A", "D"), ("A", "E")))
    val st                 = status.collect().map(r => r.getString(1) -> r.getString(2)).toMap
    assert(st("D") == "found")
    assert(st("E") == "not_found_within_max_hops")
    assert(paths.where(col("dst") === "E").count() == 0L)
  }

  test("paths: the per-node path cap bounds the evidence and counts what it dropped") {
    val (paths, status, counts) = run(3, 1, List(("A", "D")))
    assert(paths.count() == 1L)
    assert(status.select("pathCount").head().getLong(0) == 1L)
    assert(counts("dropped.pathCap") >= 1L)
    // deterministic cut: the smaller path text survives
    assert(paths.select("nodes").head().getSeq[String](0).mkString(">") == "A>B>D")
  }

  test("path evidence carries edge IDs, weights and supporting works") {
    val (paths, _, _) = run(3, 5, List(("A", "D")))
    val edges         = {
      val (_, e) = graph(square)
      e.withColumn("edgeId", concat(lit("cae:"), col("a"), col("b")))
        .withColumn("workIds", array(concat(lit("w-"), col("a"), col("b"))))
    }
    val names = {
      val rows = new java.util.ArrayList[org.apache.spark.sql.Row]()
      List("A", "B", "C", "D", "E").foreach(x => rows.add(org.apache.spark.sql.Row(x, s"Name $x")))
      TestKit.spark.createDataFrame(
        rows,
        org.apache.spark.sql.types.StructType(
          Seq(
            org.apache.spark.sql.types
              .StructField("researcherId", org.apache.spark.sql.types.StringType),
            org.apache.spark.sql.types
              .StructField("displayName", org.apache.spark.sql.types.StringType)
          )
        )
      )
    }
    val ev = Summaries
      .enrichPaths(paths, edges, names)
      .collect()
      .map(r => r.getSeq[String](r.fieldIndex("nodes")).mkString(">") -> r)
      .toMap
    val abd = ev("A>B>D")
    assert(abd.getSeq[String](abd.fieldIndex("edgeIds")) == Seq("cae:AB", "cae:BD"))
    assert(abd.getSeq[Double](abd.fieldIndex("edgeWeights")) == Seq(2.0, 1.0))
    assert(abd.getSeq[String](abd.fieldIndex("evidenceWorkIds")) == Seq("w-AB", "w-BD"))
    assert(abd.getSeq[String](abd.fieldIndex("nodeNames")) == Seq("Name A", "Name B", "Name D"))
    assert(abd.getDouble(abd.fieldIndex("minEdgeWeight")) == 1.0)
  }

  // A-B, A-C, B-D, B-T: T is two hops from A (A-B-T). With a frontier cap of one, hop 1 keeps only
  // B (C is cut) and hop 2 reaches D and T from B but keeps only D (T is cut).
  private val cutGraph = List(("A", "B", 1.0), ("A", "C", 1.0), ("B", "D", 1.0), ("B", "T", 1.0))

  private def runCut(frontierCap: Int, edges: List[(String, String, Double)], target: String) =
    val (n, e) = graph(edges)
    GraphAlgos.shortestPaths(
      TestKit.spark,
      n,
      e,
      pairsDf(List(("A", target))),
      GraphAlgos.PathBounds(3, 5, frontierCap),
      checkpointer()
    )

  test("paths: a target cut from the frontier at its own hop is still found, and flagged") {
    val (paths, status, counts) = runCut(1, cutGraph, "T")
    val st                      = status.head()
    assert(st.getString(2) == "found_truncated", s"status ${st.getString(2)}")
    assert(st.getInt(3) == 2 && st.getLong(4) == 1L)
    assert(paths.select("nodes").head().getSeq[String](0) == Seq("A", "B", "T"))
    assert(counts("dropped.frontierCap") >= 1L)
    // without the cap the same pair is a plain `found`
    val (_, plain, _) = runCut(100, cutGraph, "T")
    assert(plain.head().getString(2) == "found")
  }

  test(
    "paths: nodes cut from the frontier are visited and a missing path is reported as truncated"
  ) {
    // A-B, A-C, C-T: with cap 1 the frontier keeps only B at hop 1, so T (behind C) is never reached
    val edges              = List(("A", "B", 1.0), ("A", "C", 1.0), ("C", "T", 1.0))
    val (paths, status, _) = runCut(1, edges, "T")
    assert(paths.count() == 0L)
    assert(status.head().getString(2) == "truncated_within_max_hops")
    val (_, ok, _) = runCut(100, edges, "T")
    assert(ok.head().getString(2) == "found")
  }

  test("paths: pathCountCapped says that the per-node path cap dropped paths") {
    val (_, capped, _) = run(3, 1, List(("A", "D")))
    assert(capped.head().getAs[Boolean]("pathCountCapped"))
    val (_, free, _) = run(3, 5, List(("A", "D")))
    assert(!free.head().getAs[Boolean]("pathCountCapped"))
  }
