package scholarchain.spark

import java.io.File
import org.apache.spark.sql.DataFrame
import org.apache.spark.sql.functions.*
import org.scalatest.funsuite.AnyFunSuite
import scholarchain.core.*
import scholarchain.core.Ids.*
import scholarchain.spark.TestKit.*

/** End to end on a small fixture whose expected values were worked out by hand (see the comments on
  * each fixture group). Inputs are written with the core record classes, so the readers see the
  * real wire format.
  */
class PipelineSpec extends AnyFunSuite:

  private val prov = Provenance("dblp", "v-test", "abcdef1", Map("job" -> "fixture"), "fixture")
  private def wid(s: String) =
    WorkId.parse(s).fold(e => throw new AssertionError(e.toString), identity)
  private def mref(w: String, pos: Int) =
    MentionRef.of(wid(w), pos).fold(e => throw new AssertionError(e.toString), identity)

  // ---- fixture works
  private val w1  = "work:dblp:t/w1"    // 2020: Ann, Bob, Cy
  private val w1x = "work:doi:10.1/w1x" // 2020 crossref twin of w1: Ann, Bob. Same canonical work.
  private val w2  = "work:dblp:t/w2"    // 2021: Ann, Bob
  private val w3  = "work:dblp:t/w3"    // 2020: Cy, Dee
  private val w4  = "work:dblp:t/w4"    // 2019 (outside the window): Ann, Eve
  private val w5  = "work:dblp:t/w5"    // 2020: Fay alone
  private val w6 = "work:dblp:t/w6" // 2021: Dee twice (two spellings resolved into one researcher)
  private val w7 = "work:dblp:t/w7" // 2020: Ann, Gus1
  private val w8 = "work:dblp:t/w8" // 2021: Bob, Gus2 (Gus1 and Gus2 are in conflict, unmerged)
  private val ghost = "work:dblp:t/ghost" // author-paper record without a work record

  private case class M(work: String, pos: Int, name: String, who: String, source: SourceType)
  private val mentions = List(
    M(w1, 0, "Ann", "Ann", SourceType.Dblp),
    M(w1, 1, "Bob", "Bob", SourceType.Dblp),
    M(w1, 2, "Cy", "Cy", SourceType.Dblp),
    M(w1x, 0, "A. Ann", "Ann", SourceType.Crossref),
    M(w1x, 1, "B. Bob", "Bob", SourceType.Crossref),
    M(w2, 0, "Ann", "Ann", SourceType.Dblp),
    M(w2, 1, "Bob", "Bob", SourceType.Dblp),
    M(w3, 0, "Cy", "Cy", SourceType.Dblp),
    M(w3, 1, "Dee", "Dee", SourceType.Dblp),
    M(w4, 0, "Ann", "Ann", SourceType.Dblp),
    M(w4, 1, "Eve", "Eve", SourceType.Dblp),
    M(w5, 0, "Fay", "Fay", SourceType.Dblp),
    M(w6, 0, "Dee", "Dee", SourceType.Dblp),
    M(w6, 1, "D. Dee", "Dee", SourceType.Dblp),
    M(w7, 0, "Ann", "Ann", SourceType.Dblp),
    M(w7, 1, "Gus", "Gus1", SourceType.Dblp),
    M(w8, 0, "Bob", "Bob", SourceType.Dblp),
    M(w8, 1, "Gus", "Gus2", SourceType.Dblp)
  )
  private val years = Map(
    w1    -> 2020,
    w1x   -> 2020,
    w2    -> 2021,
    w3    -> 2020,
    w4    -> 2019,
    w5    -> 2020,
    w6    -> 2021,
    w7    -> 2020,
    w8    -> 2021,
    ghost -> 2020
  )

  /** Canonical researcher ID per person (what the Phase 5 clusters say). */
  private def canonical(who: String): String =
    ResearcherId.fromIdentity(SourceType.Dblp, who, who).value

  /** Provisional (Hadoop) ID per mention. */
  private def provisional(m: M): String =
    ResearcherId.fromIdentity(m.source, s"${m.work}#${m.pos}", m.name).value

  private def pairRecord(x: M, y: M): CoauthorPairRecord =
    val List(lo, hi) = List(x, y).sortBy(provisional)(using IdOrder)
    def r(s: String) =
      ResearcherId.parse(s).fold(e => throw new AssertionError(e.toString), identity)
    CoauthorPairRecord(
      1,
      r(provisional(lo)),
      r(provisional(hi)),
      wid(x.work),
      years(x.work),
      lo.pos,
      hi.pos,
      mref(lo.work, lo.pos),
      mref(hi.work, hi.pos),
      prov
    )

  /** Deliberate defects for the input checks. */
  private case class FixtureOpts(
      workVersion: String = "v-test",
      dupMention: Boolean = false,
      dupWork: Boolean = false,
      badSchemaPair: Boolean = false,
      badIdPair: Boolean = false
  )

  private def writeFixture(root: File, opts: FixtureOpts = FixtureOpts()): InputPaths =
    val workProv       = prov.copy(datasetVersion = opts.workVersion)
    def d(n: String)   = new File(root, n)
    def rid(s: String) =
      ResearcherId.parse(s).fold(e => throw new AssertionError(e.toString), identity)
    val dblpWorks = List(w1, w2, w3, w4, w5, w6, w7, w8)
    writeNdjsonGz(
      d("work"),
      dblpWorks.map(w =>
        WorkRecord(
          1,
          wid(w),
          SourceType.Dblp,
          w.stripPrefix("work:dblp:"),
          s"Title of $w",
          years(w),
          None,
          Some(if w == w2 then "venue:issn:1111-1111" else "venue:dblp:v1"),
          workProv
        )
      ) :+ WorkRecord(
        1,
        wid(w1x),
        SourceType.Crossref,
        "10.1/w1x",
        "Title of w1 (crossref)",
        2020,
        Some("10.1/w1x"),
        None,
        workProv
      )
    )
    writeNdjsonGz(
      d("mention"),
      mentions.map(m => AuthorMention(1, wid(m.work), m.pos, m.source, m.name, None, None, prov))
    )
    writeNdjsonGz(
      d("authorPaper"),
      mentions.map(m =>
        AuthorPaperRecord(
          1,
          mref(m.work, m.pos),
          wid(m.work),
          m.pos,
          rid(provisional(m)),
          years(m.work),
          m.source,
          prov
        )
      ) :+ AuthorPaperRecord(
        1,
        mref(ghost, 0),
        wid(ghost),
        0,
        rid(ResearcherId.fromIdentity(SourceType.Dblp, "ghost", "Ghost").value),
        2020,
        SourceType.Dblp,
        prov
      )
    )
    def m(w: String, pos: Int) = mentions.find(x => x.work == w && x.pos == pos).get
    writeNdjsonGz(
      d("pair"),
      List(
        pairRecord(m(w1, 0), m(w1, 1)),
        pairRecord(m(w1, 0), m(w1, 2)),
        pairRecord(m(w1, 1), m(w1, 2)),
        pairRecord(m(w1x, 0), m(w1x, 1)),
        pairRecord(m(w2, 0), m(w2, 1)),
        pairRecord(m(w3, 0), m(w3, 1)),
        pairRecord(m(w4, 0), m(w4, 1)),
        pairRecord(m(w6, 0), m(w6, 1)),
        pairRecord(m(w7, 0), m(w7, 1)),
        pairRecord(m(w8, 0), m(w8, 1))
      )
    )
    // deliberate input defects (separate part file, so the valid file is untouched)
    if opts.badSchemaPair then
      writeLinesGz(
        d("pair"),
        "part-00001.gz",
        List(
          Wire
            .write(pairRecord(m(w2, 0), m(w2, 1)))
            .replaceFirst("\"schemaVersion\":1", "\"schemaVersion\":2")
        )
      )
    if opts.badIdPair then
      writeLinesGz(
        d("pair"),
        "part-00001.gz",
        List(
          Wire
            .write(pairRecord(m(w2, 0), m(w2, 1)))
            .replaceFirst("\"a\":\"[^\"]*\"", "\"a\":\"rid:sc:zz\"")
        )
      )
    writeNdjsonGz(
      d("venue"),
      List(Venue(1, "venue:issn:1111-1111", "Journal One", List("1111-1111"), prov))
    )
    writeNdjsonGz(
      d("institution"),
      List(Institution(1, "inst:ror:0aaaaaa00", "Uni A", Some("ror:0aaaaaa00"), prov))
    )
    writeNdjsonGz(
      d("link"),
      List(
        EnrichmentLink(
          1,
          LinkType.MentionInstitution,
          mref(w1, 0).value,
          "inst:ror:0aaaaaa00",
          None,
          SourceType.Dblp,
          prov
        ),
        EnrichmentLink(
          1,
          LinkType.MentionInstitution,
          mref(w1, 1).value,
          "inst:ror:9missing",
          None,
          SourceType.Dblp,
          prov
        )
      )
    )
    // Phase 5 output: researcher clusters (every mention once) and the work cluster
    val clusterRows = mentions.groupBy(_.who).toList.sortBy(_._1).map { (who, ms) =>
      ResolvedCluster(
        1,
        EntityKind.Mention,
        canonical(who),
        ms.map(x => mref(x.work, x.pos).value).sorted(using IdOrder),
        "v1",
        prov
      )
    }
    val extraMentionCluster =
      if opts.dupMention then
        List(
          ResolvedCluster(
            1,
            EntityKind.Mention,
            ResearcherId.fromIdentity(SourceType.Dblp, "Fay2", "Fay2").value,
            List(mref(w5, 0).value),
            "v1",
            prov
          )
        )
      else Nil
    writeNdjsonGz(d("researcherCluster"), clusterRows ++ extraMentionCluster)
    val extraWorkCluster =
      if opts.dupWork then List(ResolvedCluster(1, EntityKind.Work, w1, List(w1), "v1", prov))
      else Nil
    writeNdjsonGz(
      d("workCluster"),
      List(
        ResolvedCluster(1, EntityKind.Work, w1x, List(w1, w1x).sorted(using IdOrder), "v1", prov)
      ) ++ extraWorkCluster
    )
    def dec(l: String, r: String, outcome: ResolutionOutcome) =
      val List(lo, hi) = List(l, r).sorted(using IdOrder)
      ResolutionDecision(
        1,
        EntityKind.Mention,
        lo,
        hi,
        outcome,
        ResolutionPath.ExactId,
        None,
        "v1",
        "er-features-v1",
        Nil,
        List("fixture"),
        None,
        prov
      )
    writeNdjsonGz(
      d("researcherDecision"),
      List(
        dec(mref(w7, 1).value, mref(w8, 1).value, ResolutionOutcome.Conflict),
        dec(mref(w3, 1).value, mref(w6, 0).value, ResolutionOutcome.Unresolved)
      )
    )
    InputPaths(
      d("authorPaper").getPath,
      d("pair").getPath,
      d("work").getPath,
      d("mention").getPath,
      d("venue").getPath,
      d("institution").getPath,
      d("link").getPath,
      d("researcherCluster").getPath,
      d("workCluster").getPath,
      d("researcherDecision").getPath
    )

  private val policy = PolicySettings(TimeWindow(2020, 2021), "v1", 0.85, 0.55, "v1", 3, 0.0, "v1")
  private val nonce  = "11111111-2222-4333-8444-555555555555"

  /** Everything a test needs to look at or repeat a run. */
  private case class Ctx(
      result: RunResult,
      in: InputPaths,
      out: String,
      params: JobParams,
      root: File
  )

  private def runPipeline(
      extraPairs: Seq[(String, String)] = Seq.empty,
      opts: FixtureOpts = FixtureOpts(),
      tweak: JobParams => JobParams = identity,
      mode: String = "local"
  ): Ctx =
    val root   = tempDir("pipeline-fixture")
    val in     = writeFixture(new File(root, "in"), opts)
    val params = tweak(
      JobParams
        .default(new File(root, "ckpt").toURI.toString)
        .copy(partitions = 2, buckets = 2, extraPathPairs = extraPairs.toList)
    )
    val out = new File(root, "out").toURI.toString.stripSuffix("/")
    Ctx(Pipeline.run(spark, in, policy, params, out, "abcdef1", nonce, mode), in, out, params, root)

  // One shared run for the read-only assertions. Label propagation is limited to ONE round, so
  // the fixture run cannot converge and the non-convergence flag can be checked downstream.
  private lazy val ctxTry = scala.util.Try(
    runPipeline(
      List(
        (canonical("Dee"), canonical("Gus1")),
        (canonical("Gus1"), canonical("Gus2")),
        (canonical("Ann"), canonical("Fay"))
      ).map((x, y) => if IdOrder.compare(x, y) < 0 then (x, y) else (y, x)),
      tweak = _.copy(lpaMaxRounds = 1)
    )
  )
  private def ctx: Ctx          = ctxTry.get
  private def result: RunResult = ctx.result

  private def table(name: String): DataFrame =
    spark.read.parquet(result.tables.find(_.name == name).get.path)
  private def win(name: String, w: String): DataFrame = table(name).where(col("window") === w)
  private def counter(n: String): Long                =
    result.counters.toMap.getOrElse(n, throw new AssertionError(s"no counter $n"))
  private val Full = "2020-2021"

  test("canonical tables: researchers keep conflict mentions apart, works merge by cluster") {
    assert(counter("canonical.researcher.nodes") == 8L) // Ann Bob Cy Dee Eve Fay Gus1 Gus2
    assert(counter("canonical.work.nodes") == 8L)       // w1 and w1x merged; w2..w8
    val g = table("nodes_researcher")
      .where(col("conflictPairCount") > 0)
      .select("researcherId")
      .collect()
      .map(_.getString(0))
      .toSet
    assert(g == Set(canonical("Gus1"), canonical("Gus2")))
    assert(counter("decision.open.conflict") == 1L && counter("decision.open.unresolved") == 1L)
    assert(counter("violation.decision.conflictPairInsideOneCluster") == 0L)
    val dee = table("nodes_researcher").where(col("researcherId") === canonical("Dee")).head()
    assert(dee.getAs[Long]("mentionCount") == 3L) // w3#1, w6#0, w6#1
  }

  test("canonical authorship: merged mentions, rejected edges counted and kept out") {
    assert(counter("authored.edges.beforeValidation") == 16L)
    assert(counter("violation.authored.workNodeMissing") == 1L)
    assert(counter("violation.authored.researcherNodeMissing") == 1L)
    assert(counter("canonical.authored.edges") == 15L)
    assert(counter("authored.edges.rejected") == 1L)
    assert(counter("authored.edges.mergedFromSeveralMentions") == 3L) // Ann,Bob on w1x; Dee on w6
    assert(table("rejects").where(col("reason") === "authored_work_node_missing").count() == 1L)
    // every written authorship edge points at existing nodes
    val e = table("edges_authored")
    assert(e.join(table("nodes_work").select("workId"), Seq("workId"), "left_anti").count() == 0L)
    assert(
      e.join(table("nodes_researcher").select("researcherId"), Seq("researcherId"), "left_anti")
        .count() == 0L
    )
  }

  test("other tables: institution and venue edges, empty topic table, reported violations") {
    assert(counter("canonical.affiliated.edges") == 1L)
    assert(counter("violation.affiliated.institutionNodeMissing") == 1L)
    assert(counter("canonical.publishedIn.edges") == 1L)
    assert(
      counter("violation.publishedIn.venueNodeMissing") == 7L
    ) // all but w2 have an unknown venue
    assert(counter("canonical.topic.nodes") == 0L)
  }

  test("pairs: self pair after resolution dropped, order canonical, duplicate works merged") {
    assert(counter("input.pair.records") == 10L)
    assert(
      counter("pair.selfAfterResolution.dropped") == 1L
    )                                              // w6: Dee and D. Dee are one researcher
    assert(counter("pair.duplicatesMerged") == 1L) // Ann-Bob on w1 and on its twin w1x
    assert(counter("pair.canonical.distinct(a,b,work)") == 8L)
    assert(counter("violation.pair.mentionUnmapped") == 0L)
    assert(table("edges_coauthored").where(col("a") >= col("b")).count() == 0L)
  }

  test("edges: weights, first and last year, supporting works, core edge ID") {
    val e = win("edges_coauthored", Full)
    assert(e.count() == 6L)
    val ab = e
      .where(
        col("a") === List(canonical("Ann"), canonical("Bob")).min(using IdOrder) &&
          col("b") === List(canonical("Ann"), canonical("Bob")).max(using IdOrder)
      )
      .head()
    assert(ab.getAs[Long]("jointPublicationCount") == 2L)
    assert(
      ab.getAs[Int]("firstCollaborationYear") == 2020 && ab.getAs[Int](
        "lastCollaborationYear"
      ) == 2021
    )
    assert(ab.getSeq[String](ab.fieldIndex("workIds")).sorted == List(w1x, w2).sorted)
    // the edge ID is the core formula
    val id = CoauthorEdgeId
      .of(
        ResearcherId.parse(ab.getAs[String]("a")).toOption.get,
        ResearcherId.parse(ab.getAs[String]("b")).toOption.get,
        TimeWindow(2020, 2021),
        "v1"
      )
      .toOption
      .get
    assert(ab.getAs[String]("edgeId") == id.value)
    // every aggregated edge validates as a core CoauthorEdge
    e.collect().foreach { r =>
      val edge = CoauthorEdge(
        1,
        CoauthorEdgeId.parse(r.getAs[String]("edgeId")).toOption.get,
        ResearcherId.parse(r.getAs[String]("a")).toOption.get,
        ResearcherId.parse(r.getAs[String]("b")).toOption.get,
        TimeWindow(2020, 2021),
        "v1",
        r.getAs[Long]("jointPublicationCount").toInt,
        r.getSeq[String](r.fieldIndex("workIds")).toList.map(s => WorkId.parse(s).toOption.get),
        prov
      )
      assert(summon[Validator[CoauthorEdge]].errors(edge).isEmpty)
    }
    // the work outside the window (w4, 2019) made no edge
    assert(e.where(array_contains(col("workIds"), w4)).count() == 0L)
  }

  test("windows: configured window first, then one slice per year, stated in the counters") {
    assert(counter("window.2020-2021.edges") == 6L)
    assert(counter("window.2020-2020.edges") == 5L)
    assert(counter("window.2021-2021.edges") == 2L)
    assert(counter("window.2020-2020.researcherNodes") == 6L)
    assert(counter("window.2021-2021.researcherNodes") == 4L)
    assert(counter("window.2020-2021.researcherNodes") == 7L) // Eve only wrote the 2019 work
  }

  test("metrics P C T A M W for Ann (full window) and every component stays visible") {
    val r = win("researcher_metrics", Full).where(col("researcherId") === canonical("Ann")).head()
    assert(r.getAs[Long]("p_r") == 3L) // w1x, w2, w7 (w4 is outside)
    assert(r.getAs[Long]("c_r") == 3L) // Bob, Cy, Gus1
    assert(r.getAs[Long]("t_r") == 7L) // team sizes 3 + 2 + 2
    assert(math.abs(r.getAs[Double]("a_r") - 7.0 / 3.0) < 1e-12)
    assert(r.getAs[Int]("m_r") == 3)
    assert(r.getSeq[String](r.fieldIndex("m_work_ids")) == Seq(w1x))
    assert(r.getAs[Double]("w_r") == 4.0) // Bob 2 + Cy 1 + Gus1 1
    val cols = table("researcher_metrics").columns.toSet
    assert(
      Set(
        "p_r",
        "c_r",
        "t_r",
        "a_r",
        "m_r",
        "w_r",
        "m_work_ids",
        "componentSize",
        "coreness",
        "communityId",
        "crossCommunityDegree",
        "participationCoefficient"
      ).subsetOf(cols)
    )
    // yearly slice: Ann has only w1x and w7 in 2020
    val r20 =
      win("researcher_metrics", "2020-2020").where(col("researcherId") === canonical("Ann")).head()
    assert(
      r20.getAs[Long]("p_r") == 2L && r20.getAs[Long]("c_r") == 3L && r20.getAs[Double](
        "w_r"
      ) == 3.0
    )
  }

  test("components, coreness and degree on the fixture graph") {
    val comp = win("components", "2020-2020")
    // 2020: A-B A-C B-C C-D A-G1 and isolated Fay
    assert(counter("window.2020-2020.componentCount") == 2L)
    assert(counter("window.2020-2020.largestComponentSize") == 5L)
    assert(counter("window.2020-2020.singletonComponents") == 1L)
    val sizes = comp
      .select("researcherId", "componentSize")
      .collect()
      .map(r => r.getString(0) -> r.getLong(1))
      .toMap
    assert(sizes(canonical("Fay")) == 1L && sizes(canonical("Ann")) == 5L)
    val core = win("researcher_metrics", "2020-2020")
      .select("researcherId", "coreness", "c_r")
      .collect()
      .map(r => r.getString(0) -> (r.getLong(1), r.getLong(2)))
      .toMap
    assert(core(canonical("Ann")) == ((2L, 3L)) && core(canonical("Bob")) == ((2L, 2L)))
    assert(core(canonical("Cy")) == ((2L, 3L)) && core(canonical("Dee")) == ((1L, 1L)))
    assert(core(canonical("Gus1")) == ((1L, 1L)) && core(canonical("Fay")) == ((0L, 0L)))
    val ws = win("window_summary", Full).head()
    assert(ws.getAs[Double]("components") == 2.0)
    assert(math.abs(ws.getAs[Double]("largestComponentFraction") - 6.0 / 7.0) < 1e-12)
  }

  test("communities cover every node and cross-community edges are counted") {
    val c = win("communities", Full)
    assert(c.count() == 7L)
    val stats = win("community_stats", Full)
    assert(stats.agg(sum("size")).head().getLong(0) == 7L)
    val internal = stats.agg(sum("internalEdges")).head().getLong(0)
    val cross    = stats.agg(sum("crossCommunityEdges")).head().getLong(0) / 2
    assert(internal + cross == 6L) // every edge is internal to one community or crosses two
  }

  test("paths: bounded by bridge.maxHops, evidence and status recorded") {
    val st = win("path_status", Full)
      .collect()
      .map(r => (r.getAs[String]("src"), r.getAs[String]("dst")) -> r.getAs[String]("status"))
      .toMap
    def key(x: String, y: String) = if IdOrder.compare(canonical(x), canonical(y)) < 0 then
      (canonical(x), canonical(y))
    else (canonical(y), canonical(x))
    assert(st(key("Dee", "Gus1")) == "found")  // Dee-Cy-Ann-Gus1: 3 hops
    assert(st(key("Gus1", "Gus2")) == "found") // Gus1-Ann-Bob-Gus2: 3 hops
    assert(
      st(key("Ann", "Fay")) == "not_found_within_max_hops"
    ) // Fay has no coauthor in the window
    val ev = win("path_evidence", Full).where(col("hops") === 3).collect()
    assert(ev.nonEmpty)
    ev.foreach { r =>
      assert(r.getSeq[String](r.fieldIndex("edgeIds")).size == 3)
      assert(r.getSeq[String](r.fieldIndex("edgeIds")).forall(_ != null))
    }
  }

  test("summaries come from computed data and cite their evidence") {
    val s    = win("summaries", Full)
    val ann  = s.where(col("entityId") === canonical("Ann") && col("kind") === "researcher").head()
    val text = ann.getAs[String]("text")
    assert(
      text.contains("Ann") && text.contains("3 publication(s)") && text.contains(
        "3 distinct coauthor(s)"
      )
    )
    assert(text.contains("team size mean 2.333, maximum 3"))
    val ids = ann.getSeq[String](ann.fieldIndex("evidenceIds"))
    assert(ids.contains(canonical("Ann")) && ids.contains(w1x))
    assert(s.where(col("kind") === "community").count() > 0L)
    assert(s.where(col("kind") === "path").count() > 0L)
    // a researcher without a coauthor says so
    val fay = win("summaries", Full)
      .where(col("entityId") === canonical("Fay"))
      .head()
      .getAs[String]("text")
    assert(fay.contains("no coauthor in this window"))
  }

  test("temporal analysis: metrics per window and overlap between yearly slices") {
    val t = table("temporal_metrics")
    assert(t.select("window").distinct().count() == 3L)
    val tr = win("window_transitions", "2020-2020").head()
    assert(tr.getAs[String]("toWindow") == "2021-2021")
    assert(tr.getAs[Double]("edgesFrom") == 5.0 && tr.getAs[Double]("edgesTo") == 2.0)
    assert(tr.getAs[Double]("edgesBoth") == 1.0) // only Ann-Bob is in both years
  }

  test("export: partitioned Parquet, run manifest, provenance and load manifests") {
    val runDir = new File(new java.net.URI(result.outputDir))
    assert(new File(runDir, "_RUN.json").isFile && new File(runDir, "run-details.json").isFile)
    List("neptune", "dynamodb", "s3vectors", "s3").foreach(t =>
      assert(new File(runDir, s"load-manifests/$t.json").isFile, s"missing $t manifest")
    )
    val report = Wire
      .read[RunReport](java.nio.file.Files.readString(new File(runDir, "_RUN.json").toPath))
      .fold(es => throw new AssertionError(es.toString), identity)
    assert(report.manifest.runId.value == result.runId)
    val p = report.manifest.provenance
    assert(p.codeVersion == "abcdef1" && p.datasetId == "dblp")
    assert(p.parameters.values("graph.windows") == "2020-2021,2020-2020,2021-2021")
    assert(p.parameters.values("bridge.maxHops") == "3")
    assert(p.parameters.values("er.policyVersion") == "v1")
    assert(p.parameters.values("config.status").startsWith("PROVISIONAL"))
    result.tables.foreach(t => assert(t.rows >= 0 && t.partitionColumns.nonEmpty))
    assert(result.tables.find(_.name == "researcher_metrics").get.partitions == 3L)
    assert(result.tables.find(_.name == "nodes_researcher").get.rows == 8L)
  }

  private def readText(dir: String, rel: String): String =
    java.nio.file.Files.readString(new File(new java.net.URI(dir + "/" + rel)).toPath)

  private def dirDigest(dir: String): String =
    val root  = new File(new java.net.URI(dir)).toPath
    val md    = java.security.MessageDigest.getInstance("SHA-256")
    val files = java.nio.file.Files.walk(root)
    try
      files
        .filter(p => java.nio.file.Files.isRegularFile(p))
        .sorted()
        .forEach { p =>
          md.update(root.relativize(p).toString.getBytes("UTF-8"))
          md.update(java.nio.file.Files.readAllBytes(p))
        }
    finally files.close()
    md.digest().map("%02x".format(_)).mkString

  test("a rerun with the same inputs and parameters gives identical table fingerprints") {
    val second           = runPipeline()
    val third            = runPipeline(mode = "cluster")
    def fp(r: RunResult) = r.tables.map(t => t.name -> (t.rows, t.fingerprint)).toMap
    assert(fp(second.result) == fp(third.result))
    // with the default round limit label propagation converges on the fixture, and says so
    val comm = spark.read.parquet(second.result.tables.find(_.name == "communities").get.path)
    assert(comm.where(!col("communitiesConverged")).count() == 0L)
    // the execution mode decides the scale limitation text and is recorded
    val d3 = ujson.read(readText(third.result.outputDir, "run-details.json"))
    assert(d3("execution")("mode").str == "cluster")
    assert(!d3("limitations").arr.exists(_.str.contains("no cluster run was made")))
    assert(d3("limitations").arr.exists(_.str.startsWith("Cluster-mode run")))
    val d2 = ujson.read(readText(second.result.outputDir, "run-details.json"))
    assert(d2("execution")("mode").str == "local")
    assert(d2("limitations").arr.exists(_.str.contains("no cluster run was made")))
    assert(d2("execution")("spark.master").str.startsWith("local"))
    assert(d2("execution")("spark.sql.shuffle.partitions").str == "2")
  }

  test("an existing output directory is never overwritten (the failure comes from the export)") {
    val first  = ctx
    val before = dirDigest(first.result.outputDir)
    // same inputs, same output root, same nonce (so the same run directory), but a DIFFERENT
    // checkpoint directory: the failure cannot be a checkpoint clash
    val params2 = first.params.copy(checkpointDir = new File(first.root, "ckpt2").toURI.toString)
    val e       = intercept[Exception](
      Pipeline.run(spark, first.in, policy, params2, first.out, "abcdef1", nonce, "local")
    )
    val text = Iterator
      .iterate[Throwable](e)(_.getCause)
      .takeWhile(_ != null)
      .map(_.toString)
      .mkString(" | ")
    assert(
      text.contains("already exists") || text.contains("PATH_ALREADY_EXISTS"),
      s"not an export clash: $text"
    )
    // the second checkpoint directory was used: the run got as far as the export
    assert(new File(new File(first.root, "ckpt2"), nonce).isDirectory)
    assert(dirDigest(first.result.outputDir) == before, "run 1 output changed")
  }

  test("label propagation non-convergence is visible in the data, the summaries and the manifest") {
    // lpaMaxRounds = 1 on the shared fixture run: it cannot converge
    for t <- List("communities", "community_stats", "bridge_measures", "researcher_metrics") do
      val d = table(t)
      assert(d.where(col("communitiesConverged")).count() == 0L, s"$t claims convergence")
      assert(d.select("communityRounds").distinct().collect().map(_.getInt(0)).toList == List(1))
    val ws = win("window_summary", Full).head()
    assert(
      ws.getAs[Double]("communitiesConverged") == 0.0 && ws.getAs[Double]("communityRounds") == 1.0
    )
    assert(
      ws.getAs[Double]("componentsConverged") == 1.0 && ws.getAs[Double]("kcoreConverged") == 1.0
    )
    val s = win("summaries", Full)
    List("researcher", "community").foreach { k =>
      val texts = s.where(col("kind") === k).select("text").collect().map(_.getString(0))
      assert(
        texts.nonEmpty &&
          texts.forall(_.contains("community assignment did not converge after 1 rounds")),
        k
      )
    }
    val pathTexts = s.where(col("kind") === "path").select("text").collect().map(_.getString(0))
    assert(pathTexts.forall(!_.contains("did not converge")))
    val details = ujson.read(readText(result.outputDir, "run-details.json"))
    val conv    = details("algorithms")("convergence")(Full)
    assert(!conv("communities")("converged").bool && conv("communities")("rounds").num == 1.0)
    assert(conv("components")("converged").bool && conv("kcore")("converged").bool)
    assert(details("limitations").arr.exists(_.str.contains("did NOT converge")))
    // numbers and booleans in the manifests are JSON numbers and booleans, not strings
    val nep = ujson.read(readText(result.outputDir, "load-manifests/neptune.json"))
    assert(nep("vertices")(0)("rows").num == 8.0 && nep("edges")(0)("directed").bool)
    assert(
      details("tables")(0)("rows").num > 0.0 && details("execution")("jobPartitions").num == 2.0
    )
    List("neptune", "dynamodb", "s3").foreach { t =>
      assert(
        readText(result.outputDir, s"load-manifests/$t.json").contains("communitiesConverged"),
        t
      )
    }
  }

  test("the run records its Spark environment and writes checkpoints under the run nonce") {
    val p = Wire
      .read[RunReport](readText(result.outputDir, "_RUN.json"))
      .fold(es => throw new AssertionError(es.toString), identity)
      .manifest
      .provenance
      .parameters
      .values
    assert(p("execution.mode") == "local" && p("spark.master").startsWith("local"))
    assert(p("spark.version").nonEmpty && p("spark.sql.shuffle.partitions") == "2")
    assert(p("hadoop.codeVersion") == "abcdef1" && p("er.codeVersion") == "abcdef1")
    assert(p("job.componentsMaxRounds") == "200" && p("job.lpaMaxRounds") == "1")
    assert(new File(new File(ctx.root, "ckpt"), nonce).isDirectory)
  }

  test("input provenance must be consistent") {
    val h = List(("dblp", "v1", "c1"))
    val e = List(("dblp", "v1", "c2", "p1"))
    assert(Pipeline.checkProvenance(h, e).hadoopCodeVersions == "c1")
    // the composite form written by the entity resolution job
    val comp = List(("crossref+dblp", "crossref=Cv; dblp=v1", "c2", "p1"))
    val both = List(("dblp", "v1", "c1"), ("crossref", "Cv", "c9"))
    assert(Pipeline.checkProvenance(both, comp).hadoopCodeVersions == "c1,c9")
    val mismatch = intercept[IllegalArgumentException](
      Pipeline.checkProvenance(List(("dblp", "v-other", "c1")), e)
    )
    assert(mismatch.getMessage.contains("inconsistent input provenance"))
    intercept[IllegalArgumentException](
      Pipeline.checkProvenance(h, e ++ List(("dblp", "v1", "c2", "p2")))
    )
    intercept[IllegalArgumentException](Pipeline.checkProvenance(Nil, e))
  }

  test("a run whose Hadoop work records have another dataset version fails before computing") {
    val ex =
      intercept[IllegalArgumentException](runPipeline(opts = FixtureOpts(workVersion = "v-other")))
    assert(ex.getMessage.contains("inconsistent input provenance"), ex.getMessage)
  }

  test("a mention in two researcher clusters fails the run") {
    val ex = intercept[IllegalArgumentException](runPipeline(opts = FixtureOpts(dupMention = true)))
    assert(ex.getMessage.contains("several researcher clusters"), ex.getMessage)
  }

  test("a work in two work clusters fails the run") {
    val ex = intercept[IllegalArgumentException](runPipeline(opts = FixtureOpts(dupWork = true)))
    assert(ex.getMessage.contains("several work clusters"), ex.getMessage)
  }

  test("a record with another schemaVersion fails the run") {
    val ex =
      intercept[IllegalArgumentException](runPipeline(opts = FixtureOpts(badSchemaPair = true)))
    assert(ex.getMessage.contains("schemaVersion other than 1"), ex.getMessage)
  }

  test("an ID rejected by the core parsers fails the run") {
    val ex = intercept[IllegalArgumentException](runPipeline(opts = FixtureOpts(badIdPair = true)))
    assert(ex.getMessage.contains("ID rejected by the core parsers"), ex.getMessage)
  }

  test("connected components that hit their round limit fail the run") {
    val ex = intercept[IllegalStateException](runPipeline(tweak = _.copy(componentsMaxRounds = 1)))
    assert(ex.getMessage.contains("connected components did not converge"), ex.getMessage)
  }

  test("a negative counter fails instead of being clamped") {
    val c = new Counters
    c.add("x", -1L)
    intercept[IllegalArgumentException](c.result)
  }

  test("--path-pair needs two different valid researcher IDs, returned in canonical order") {
    val a        = canonical("Ann")
    val b        = canonical("Bob")
    val (lo, hi) = Main.parsePathPair(s"$a,$b")
    assert(lo == List(a, b).min(using IdOrder) && hi == List(a, b).max(using IdOrder))
    intercept[IllegalArgumentException](Main.parsePathPair(s"$a,$a"))
    intercept[IllegalArgumentException](Main.parsePathPair(s"$a,rid:bad"))
    intercept[IllegalArgumentException](Main.parsePathPair(a))
  }

  test("the shipped provisional configuration loads through the core loader") {
    val f = List(
      "config/spark-values.PROVISIONAL.json",
      "modules/spark/config/spark-values.PROVISIONAL.json"
    ).map(new File(_))
      .find(_.isFile)
      .getOrElse(throw new AssertionError("spark-values.PROVISIONAL.json not found"))
    val pol = Main.loadPolicy(Some(f.getPath))
    assert(pol.graphWindow == TimeWindow(2020, 2021))
    assert(pol.bridgeMaxHops == 3 && pol.bridgeMinScore == 0.0)
    assert(pol.graphPolicyVersion == "v1" && pol.bridgePolicyVersion == "v1")
  }

  test("a window table is spread over several tasks, not one task per window") {
    import org.apache.spark.sql.Row
    import org.apache.spark.sql.types.*
    val rows = new java.util.ArrayList[Row]()
    (0 until 1000).foreach(i => rows.add(Row("w1", f"k$i%04d")))
    (0 until 10).foreach(i => rows.add(Row("w2", f"k$i%04d")))
    val df = spark.createDataFrame(
      rows,
      StructType(Seq(StructField("window", StringType), StructField("key", StringType)))
    )
    val dir  = new File(tempDir("export-range"), "t").toURI.toString.stripSuffix("/")
    val info = Export.windowTable(spark, df, dir, "t", List("key"), 4)
    assert(info.rows == 1010L && info.partitions == 2L)
    assert(info.files > 2L, s"one file per window: ${info.files}")
  }
