package scholarchain.spark

import java.io.File
import org.apache.spark.sql.DataFrame
import org.apache.spark.sql.functions.*
import org.scalatest.funsuite.AnyFunSuite
import scholarchain.core.*
import scholarchain.core.GraphIds.*
import scholarchain.core.Ids.*
import scholarchain.spark.TestKit.*

/** End to end on a small fixture whose expected values were worked out by hand (see the comments on
  * each fixture group). Inputs are written with the core record classes, so the readers see the
  * real wire format.
  */
class PipelineSpec extends AnyFunSuite:

  private val prov = Provenance("dblp", "v-test", "abcdef1", Map("job" -> "fixture"), "fixture")
  // the Hadoop teams-and-pairs job (authorPaper, pair) has its own code version
  private val teamsProv = prov.copy(codeVersion = "1234567")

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
  // SP-1 fixture (only with FixtureOpts.slotSplit): one work in dblp (wm) and crossref (wmx), one
  // work cluster. Slot 0 is "Hans Müller" in dblp and "Hans Mueller" in crossref; entity
  // resolution left that pair Unresolved (aligned_slot_name_mismatch), so they are two researchers.
  private val wm  = "work:dblp:t/wm"
  private val wmx = "work:doi:10.1/wm"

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
  private val slotMentions = List(
    M(wm, 0, "Hans Müller", "HansD", SourceType.Dblp),
    M(wm, 1, "Ann Lee", "AnnLee", SourceType.Dblp),
    M(wm, 2, "Bo Chen", "BoChen", SourceType.Dblp),
    M(wmx, 0, "Hans Mueller", "HansC", SourceType.Crossref),
    M(wmx, 1, "Ann Lee", "AnnLee", SourceType.Crossref),
    M(wmx, 2, "Bo Chen", "BoChen", SourceType.Crossref)
  )
  private val years = Map(
    wm    -> 2020,
    wmx   -> 2020,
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
      badIdPair: Boolean = false,
      teamsVersion: String = "v-test",
      unmappedPair: Boolean = false,
      slotSplit: Boolean = false
  )

  private def writeFixture(root: File, opts: FixtureOpts = FixtureOpts()): InputPaths =
    val workProv       = prov.copy(datasetVersion = opts.workVersion)
    val teamsP         = teamsProv.copy(datasetVersion = opts.teamsVersion)
    def d(n: String)   = new File(root, n)
    def rid(s: String) =
      ResearcherId.parse(s).fold(e => throw new AssertionError(e.toString), identity)
    val ms        = mentions ++ (if opts.slotSplit then slotMentions else Nil)
    val dblpWorks =
      List(w1, w2, w3, w4, w5, w6, w7, w8) ++ (if opts.slotSplit then List(wm) else Nil)
    val slotWorks =
      if opts.slotSplit then
        List(
          WorkRecord(
            1,
            wid(wmx),
            SourceType.Crossref,
            "10.1/wm",
            "Title of wm (crossref)",
            2020,
            Some("10.1/wm"),
            None,
            workProv
          )
        )
      else Nil
    writeNdjsonGz(
      d("work"),
      slotWorks ++ dblpWorks.map(w =>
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
      ms.map(m => AuthorMention(1, wid(m.work), m.pos, m.source, m.name, None, None, prov))
    )
    writeNdjsonGz(
      d("authorPaper"),
      ms.map(m =>
        AuthorPaperRecord(
          1,
          mref(m.work, m.pos),
          wid(m.work),
          m.pos,
          rid(provisional(m)),
          years(m.work),
          m.source,
          teamsP
        )
      ) :+ AuthorPaperRecord(
        1,
        mref(ghost, 0),
        wid(ghost),
        0,
        rid(ResearcherId.fromIdentity(SourceType.Dblp, "ghost", "Ghost").value),
        2020,
        SourceType.Dblp,
        teamsP
      )
    )
    def m(w: String, pos: Int) = ms.find(x => x.work == w && x.pos == pos).get
    val slotPairs              =
      if opts.slotSplit then
        for
          w      <- List(wm, wmx)
          (i, j) <- List((0, 1), (0, 2), (1, 2))
        yield pairRecord(m(w, i), m(w, j))
      else Nil
    writeNdjsonGz(
      d("pair"),
      slotPairs ++ List(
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
      ).map(_.copy(provenance = teamsP))
    )
    // a pair whose second mention (w2 position 7) does not exist: it maps to no researcher
    if opts.unmappedPair then
      writeLinesGz(
        d("pair"),
        "part-00001.gz",
        List(
          Wire.write(
            pairRecord(m(w2, 0), m(w2, 1)).copy(mentionRefB = mref(w2, 7), provenance = teamsP)
          )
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
    val clusterRows = ms.groupBy(_.who).toList.sortBy(_._1).map { (who, ms) =>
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
    val slotWorkCluster =
      if opts.slotSplit then
        List(
          ResolvedCluster(1, EntityKind.Work, wmx, List(wm, wmx).sorted(using IdOrder), "v1", prov)
        )
      else Nil
    val extraWorkCluster =
      if opts.dupWork then List(ResolvedCluster(1, EntityKind.Work, w1, List(w1), "v1", prov))
      else Nil
    writeNdjsonGz(
      d("workCluster"),
      List(
        ResolvedCluster(1, EntityKind.Work, w1x, List(w1, w1x).sorted(using IdOrder), "v1", prov)
      ) ++ extraWorkCluster ++ slotWorkCluster
    )
    def dec(l: String, r: String, outcome: ResolutionOutcome, reason: String = "fixture") =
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
        List(reason),
        None,
        prov
      )
    writeNdjsonGz(
      d("researcherDecision"),
      List(
        dec(mref(w7, 1).value, mref(w8, 1).value, ResolutionOutcome.Conflict),
        dec(mref(w3, 1).value, mref(w6, 0).value, ResolutionOutcome.Unresolved)
      ) ++ (if opts.slotSplit then
              List(
                dec(
                  mref(wm, 0).value,
                  mref(wmx, 0).value,
                  ResolutionOutcome.Unresolved,
                  "aligned_slot_name_mismatch"
                )
              )
            else Nil)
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

  // what Main records when no --config-file is given
  private val noConfigFile = Main.configParams(None)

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
      mode: String = "local",
      pol: PolicySettings = policy
  ): Ctx =
    val root   = tempDir("pipeline-fixture")
    val in     = writeFixture(new File(root, "in"), opts)
    val params = tweak(
      JobParams
        .default(new File(root, "ckpt").toURI.toString)
        .copy(partitions = 2, buckets = 2, extraPathPairs = extraPairs.toList)
    )
    val out = new File(root, "out").toURI.toString.stripSuffix("/")
    val r   = Pipeline.run(spark, in, pol, params, out, "abcdef1", nonce, mode, noConfigFile)
    Ctx(r, in, out, params, root)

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

  test("SP-1: an unresolved cross-source author slot does not inflate team size, C_r or edges") {
    val r                       = runPipeline(opts = FixtureOpts(slotSplit = true)).result
    def t(n: String): DataFrame = spark.read.parquet(r.tables.find(_.name == n).get.path)
    val cs                      = r.counters.toMap
    val a                       = t("researcher_metrics")
      .where(col("window") === Full && col("researcherId") === canonical("AnnLee"))
      .head()
    // team size is the number of slots (3), not the number of identities (4)
    assert(a.getAs[Long]("p_r") == 1L)
    assert(a.getAs[Long]("t_r") == 3L, "teamSize of the split-slot work")
    assert(a.getAs[Int]("m_r") == 3)
    // Bo Chen and ONE Hans slot: no extra edge to the second Hans identity
    assert(a.getAs[Long]("c_r") == 2L, "c_r counts the unresolved slot once")
    assert(a.getAs[Double]("w_r") == 2.0)
    val onWork = t("edges_coauthored").where(
      col("window") === Full && array_contains(col("workIds"), wmx)
    )
    assert(onWork.count() == 3L, "one edge per pair of slots")
    // Spark makes no identity decision: both Hans identities remain separate researcher nodes and
    // keep their source authorship edges; the dblp one (preferred source) represents the slot in
    // the window graph
    val nodes = t("nodes_researcher").select("researcherId").collect().map(_.getString(0)).toSet
    assert(Set(canonical("HansD"), canonical("HansC")).subsetOf(nodes))
    val authors = t("edges_authored")
      .where(col("workId") === wmx)
      .select("researcherId")
      .collect()
      .map(_.getString(0))
      .toSet
    assert(authors.contains(canonical("HansD")) && authors.contains(canonical("HansC")))
    val winNodes = t("researcher_metrics")
      .where(col("window") === Full)
      .select("researcherId")
      .collect()
      .map(_.getString(0))
      .toSet
    assert(winNodes.contains(canonical("HansD")) && !winNodes.contains(canonical("HansC")))
    // every affected work is flagged and counted
    assert(cs.get("canonical.work.unresolvedSlotSplit").contains(1L), cs.keys.toList.sorted)
    assert(cs.get("canonical.slot.openSplit").contains(1L))
    assert(cs.get("canonical.slot.openSplit.unresolved").contains(1L))
    assert(cs.get("canonical.slot.openSplit.conflict").contains(0L))
    assert(cs.get("canonical.authored.unresolvedSlotShadowed").contains(1L))
    assert(cs.get("pair.unresolvedSlotShadowed.dropped").contains(2L)) // HansC-Ann, HansC-Bo
    assert(cs.get("canonical.work.teamSizeAboveMaxSourceTeam").contains(0L))
    val rej = t("rejects").where(col("reason") === "authorship_unresolved_slot_shadowed").collect()
    assert(rej.length == 1 && rej.head.getAs[String]("entity") == canonical("HansC"))
    assert(rej.head.getAs[String]("detail").contains(wmx))
    // the counters and the slot policy reach the run record
    val report = Wire
      .read[RunReport](readText(r.outputDir, "_RUN.json"))
      .fold(es => throw new AssertionError(es.toString), identity)
    assert(
      report.counters.exists(x => x.name == "canonical.work.unresolvedSlotSplit" && x.value == 1L)
    )
    assert(report.manifest.provenance.parameters.values.contains("graph.unresolvedSlotPolicy"))
    // the shared fixture has no split slot, and says so
    assert(counter("canonical.work.unresolvedSlotSplit") == 0L)
    assert(counter("canonical.work.teamSizeAboveMaxSourceTeam") == 0L)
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
    // converged everywhere: the P = 0 sentence may say that such a node is never a bridge
    assert(d2("limitations").arr.exists(_.str.contains("is never a bridge")))
  }

  test("an existing output directory is never overwritten (the failure comes from the export)") {
    val first  = ctx
    val before = dirDigest(first.result.outputDir)
    // same inputs, same output root, same nonce (so the same run directory), but a DIFFERENT
    // checkpoint directory: the failure cannot be a checkpoint clash
    val p2 = first.params.copy(checkpointDir = new File(first.root, "ckpt2").toURI.toString)
    val e  = intercept[Exception](
      Pipeline.run(spark, first.in, policy, p2, first.out, "abcdef1", nonce, "local", noConfigFile)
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
    val flagged =
      List("communities", "community_stats", "bridge_measures", "researcher_metrics", "summaries")
    for t <- flagged do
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
    // the P = 0 sentence is conditional on convergence: here P = 0 does not rule out a bridge
    val lim = details("limitations").arr.map(_.str).toList
    assert(lim.exists(_.contains("can have all its neighbours in another community")), lim)
    assert(!lim.exists(_.contains("is never a bridge")), lim)
    // numbers in the run details are JSON numbers, not strings
    assert(
      details("tables")(0)("rows").num > 0.0 && details("execution")("jobPartitions").num == 2.0
    )
    // the dependency note reaches every manifest, and S3 Vectors carries the flags as metadata
    List("neptune", "dynamodb", "s3vectors", "s3").foreach { t =>
      assert(manifestOf(t).notes.exists(_.contains("communitiesConverged")), t)
    }
    val vec = manifestOf("s3vectors").tables.head.s3vectors.get
    assert(Set("communitiesConverged", "communityRounds").subsetOf(vec.metadataColumns.toSet))
  }

  test("deferred limitations (checkpoint cleanup, integer-weight ties) are stated in the run") {
    val lim = ujson.read(readText(result.outputDir, "run-details.json"))("limitations").arr
    assert(lim.exists(_.str.startsWith("Checkpoints are not cleaned up")))
    assert(lim.exists(_.str.contains("integer joint-publication counts")))
  }

  private def runParams: Map[String, String] =
    Wire
      .read[RunReport](readText(result.outputDir, "_RUN.json"))
      .fold(es => throw new AssertionError(es.toString), identity)
      .manifest
      .provenance
      .parameters
      .values

  test("the run records its Spark environment and writes checkpoints under the run nonce") {
    val p = runParams
    assert(p("execution.mode") == "local" && p("spark.master").startsWith("local"))
    assert(p("spark.version").nonEmpty && p("spark.sql.shuffle.partitions") == "2")
    assert(p("hadoop.codeVersion") == "1234567,abcdef1" && p("er.codeVersion") == "abcdef1")
    // the code versions of both Hadoop jobs are recorded separately
    assert(p("hadoop.ingest.codeVersion") == "abcdef1")
    assert(p("hadoop.teams.codeVersion") == "1234567")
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
    // exact comparison: Hadoop version v1 does not match dblp=v10 (a substring check accepted it)
    val ten = List(("crossref+dblp", "crossref=Cv; dblp=v10", "c2", "p1"))
    intercept[IllegalArgumentException](Pipeline.checkProvenance(both, ten))
    // a version value may itself contain "; " (the real source versions do)
    val semi  = List(("crossref+dblp", "crossref=Live API; probe 1; dblp=v1", "c2", "p1"))
    val semiH = List(("crossref", "Live API; probe 1", "c9"), ("dblp", "v1", "c1"))
    assert(Pipeline.checkProvenance(semiH, semi).hadoopCodeVersions == "c1,c9")
    assert(
      Pipeline.parseCompositeVersion("crossref+dblp", "crossref=Cv; dblp=v1") ==
        Map("crossref" -> "Cv", "dblp" -> "v1")
    )
    intercept[IllegalArgumentException](
      Pipeline.parseCompositeVersion("crossref+dblp", "dblp=v1; crossref=Cv")
    )
  }

  test("the teams-and-pairs inputs are provenance checked too") {
    val ex =
      intercept[IllegalArgumentException](runPipeline(opts = FixtureOpts(teamsVersion = "v-other")))
    assert(ex.getMessage.contains("inconsistent input provenance"), ex.getMessage)
  }

  test("a coauthor pair whose mention maps to no researcher fails the run (no silent drop)") {
    val ex =
      intercept[IllegalArgumentException](runPipeline(opts = FixtureOpts(unmappedPair = true)))
    assert(ex.getMessage.contains("violation.pair.mentionUnmapped"), ex.getMessage)
  }

  test("a coauthor edge without a core edge ID fails the run instead of being exported") {
    // a blank graph policy version makes the core edge ID formula reject every edge
    val ex =
      intercept[IllegalArgumentException](runPipeline(pol = policy.copy(graphPolicyVersion = " ")))
    assert(ex.getMessage.contains("edgeIdFailed"), ex.getMessage)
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

  private def provisionalConfig: File =
    List(
      "config/spark-values.PROVISIONAL.json",
      "modules/spark/config/spark-values.PROVISIONAL.json"
    ).map(new File(_))
      .find(_.isFile)
      .getOrElse(throw new AssertionError("spark-values.PROVISIONAL.json not found"))

  test("the configuration file path and SHA-256 are recorded; the match.* values are not") {
    val f     = provisionalConfig
    val bytes = java.nio.file.Files.readAllBytes(f.toPath)
    val ps    = Main.configParams(Some(f.getPath))
    assert(ps("config.file") == f.getPath)
    assert(ps("config.file.sha256") == Hashing.sha256Hex(bytes))
    assert(ps("config.file.sha256").matches("[0-9a-f]{64}"))
    // the fixture run had no configuration file, and says so
    val p = runParams
    assert(p("config.file") == "(none)" && p("config.file.sha256") == "(none)")
    assert(!p.keys.exists(_.startsWith("match.")), p.keys.toList.sorted)
  }

  test("the shipped provisional configuration loads through the core loader") {
    val f   = provisionalConfig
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

  // ---------------------------------------------------------------- core load-manifest contract

  private def manifestOf(target: String): LoadManifest =
    LoadManifest
      .read(readText(result.outputDir, s"load-manifests/$target.json"))
      .fold(es => throw new AssertionError(s"$target: $es"), identity)

  test("load manifests are written and read back through the core contract") {
    val targets = List("neptune", "dynamodb", "s3vectors", "s3")
    targets.foreach { t =>
      assert(!readText(result.outputDir, s"load-manifests/$t.json").contains("spark-load-v1"), t)
      val m = manifestOf(t) // LoadManifest.read validates the whole contract
      assert(m.manifestFormat == LoadManifest.FormatName, t)
      assert(m.formatVersion == LoadManifest.CurrentVersion && m.target.wire == t, t)
      assert(m.runId.value == result.runId, t)
      assert(m.outputRoot == result.outputDir && m.outputRoot.startsWith("file:"), m.outputRoot)
      assert(m.runRecordPath == "_RUN.json")
      assert(new File(new java.net.URI(s"${m.outputRoot}/${m.runRecordPath}")).isFile)
      assert(m.provenance.codeVersion == "abcdef1" && m.provenance.datasetId == "dblp", t)
      assert(m.provenance.parameters.values("graph.windows") == "2020-2021,2020-2020,2021-2021")
      m.tables.foreach { e =>
        val info = result.tables.find(_.name == e.table).get
        assert(new File(new java.net.URI(LoadManifest.resolve(m, e))).isDirectory, e.path)
        assert(e.path == e.table && e.schemaVersion == ExportSchemaVersion.Current, e.table)
        assert(e.columns.contains(ColumnSpec("schemaVersion", ColumnType.IntType, false)), e.table)
        assert(e.fingerprint.algorithm == FingerprintAlgorithm.SparkMurmur3RowHashSum)
        assert(e.rows == info.rows && e.fingerprint.value == info.fingerprint.toString, e.table)
        if info.rows > 0L then
          val written = spark.read.parquet(info.path).columns.toSet
          assert(e.columns.map(_.name).toSet == written, e.table)
      }
    }
    assert(manifestOf("s3").tables.map(_.table).toSet == result.tables.map(_.name).toSet)
    // window-keyed tables are perWindow with their window column, in every manifest
    val perWindow =
      Set("researcher_metrics", "communities", "components", "community_stats", "path_evidence")
    for t <- targets; e <- manifestOf(t).tables if perWindow.contains(e.table) do
      assert(e.cardinality == TableCardinality.PerWindow, s"$t ${e.table}")
      assert(e.windowColumn.contains("window"), s"$t ${e.table}")
    val nep = manifestOf("neptune").tables.map(e => e.table -> e).toMap
    assert(nep("researcher_metrics").neptune.get.element == NeptuneElement.VertexProperties)
    assert(nep("nodes_researcher").rows == 8L)
    val co = nep("edges_coauthored")
    assert(co.cardinality == TableCardinality.Global && co.neptune.get.directed.contains(false))
    assert(co.neptune.get.idColumn.contains("edgeId"))
    val dyn = manifestOf("dynamodb").tables.map(e => e.table -> e).toMap
    assert(dyn("researcher_metrics").dynamodb.get.sortKey.contains("window"))
    // column types come from the Spark schema
    val cols = nep("researcher_metrics").columns.map(c => c.name -> c).toMap
    assert(cols("m_work_ids").`type` == ColumnType.StringArray && !cols("researcherId").nullable)
    assert(cols("window") == ColumnSpec("window", ColumnType.StringType, false))
    assert(cols("p_r").`type` == ColumnType.LongType && cols("isBridge").nullable)
    // every exported row carries the export schema version
    result.tables.filter(_.rows > 0L).foreach { t =>
      val v = spark.read.parquet(t.path).select("schemaVersion").distinct().collect()
      assert(v.map(_.getInt(0)).toList == List(ExportSchemaVersion.Current), t.name)
    }
  }

  test("an exported column whose Spark type has no load-manifest column type fails the export") {
    val df  = spark.range(3).select(lit("w").as("window"), struct(col("id")).as("s"))
    val dir = new File(tempDir("export-type"), "t").toURI.toString.stripSuffix("/")
    val ex  = intercept[IllegalStateException](
      Export.windowTable(spark, df, dir, "t", List("window"), 1)
    )
    assert(ex.getMessage.contains("no load-manifest column type"), ex.getMessage)
  }

  test("Spark-computed component, community, path and summary IDs equal the core functions") {
    def rid(s: String): ResearcherId =
      ResearcherId.parse(s).fold(e => throw new AssertionError(e.toString), identity)
    def members(t: String, idCol: String): Map[(String, String), List[String]] =
      table(t)
        .select("window", idCol, "researcherId")
        .collect()
        .toList
        .map(r => ((r.getString(0), r.getString(1)), r.getString(2)))
        .groupMap(_._1)(_._2)
    val comps = members("components", "componentId")
    assert(comps.nonEmpty)
    comps.foreach { case ((w, id), ms) =>
      assert(ComponentId.of(rid(ms.min(using IdOrder))).value == id, s"$w $id")
    }
    val comms = members("communities", "communityId")
    assert(comms.nonEmpty)
    comms.foreach { case ((w, id), ms) =>
      assert(CommunityId.of(rid(ms.min(using IdOrder))).value == id, s"$w $id")
    }
    val paths = table("path_evidence").select("pathId", "nodes").collect()
    assert(paths.nonEmpty)
    paths.foreach { r =>
      val expected = PathId.of(r.getSeq[String](1).toList.map(rid)).map(_.value)
      assert(expected == Right(r.getString(0)), r.getString(0))
    }
    val sums = table("summaries").select("summaryId", "kind", "window", "entityId").collect()
    assert(sums.exists(_.getString(0).startsWith(s"sum:path:$Full:pth:")))
    sums.foreach { r =>
      val kind = SummaryKind.values.find(_.wire == r.getString(1)).get
      val w    = WindowLabel.parse(r.getString(2)).toOption.get
      assert(SummaryId.of(kind, w, r.getString(3)).map(_.value) == Right(r.getString(0)))
    }
  }

  test("every evidence ID of the fixture run is accepted by the core evidence-ID parser") {
    def ids(t: String, c: String): List[String] =
      table(t).select(explode(col(c))).collect().map(_.getString(0)).toList
    val all = ids("summaries", "evidenceIds") ++ ids("path_evidence", "nodes") ++
      ids("path_evidence", "edgeIds") ++ ids("path_evidence", "evidenceWorkIds")
    assert(all.nonEmpty)
    val bad = all.distinct.filter(s => EvidenceId.parse(s).isLeft)
    assert(bad.isEmpty, s"evidence IDs rejected by core: $bad")
    val kinds = all.flatMap(s => EvidenceId.kindOf(s).toOption).toSet
    val cited = Set(
      EvidenceKind.Researcher,
      EvidenceKind.Work,
      EvidenceKind.CoauthorEdge,
      EvidenceKind.Component,
      EvidenceKind.Community,
      EvidenceKind.Path
    )
    assert(cited.subsetOf(kinds), kinds)
  }

  test("table fingerprints follow the core definition, and the sum wraps around on overflow") {
    val t      = result.tables.find(_.name == "researcher_metrics").get
    val hashes = spark.read
      .parquet(t.path)
      .select(hash(t.columns.map(c => col(s"`${c.name}`"))*))
      .collect()
      .map(_.getInt(0).toLong)
    assert(hashes.length.toLong == t.rows)
    assert(t.fingerprint == hashes.foldLeft(0L)(_ + _)) // Long addition wraps around
    // Long.MaxValue + 1 wraps to Long.MinValue, where Spark's ANSI sum would throw
    import org.apache.spark.sql.Row
    import org.apache.spark.sql.types.*
    val rows = new java.util.ArrayList[Row]()
    List("up" -> Long.MaxValue, "up" -> 1L, "down" -> Long.MinValue, "down" -> -1L)
      .foreach((k, v) => rows.add(Row(k, v)))
    val df = spark.createDataFrame(
      rows,
      StructType(Seq(StructField("k", StringType), StructField("v", LongType)))
    )
    val sums = df
      .groupBy("k")
      .agg(Export.wrappingSum(col("v")))
      .collect()
      .map(r => r.getString(0) -> Export.wrappedLong(r, 1))
      .toMap
    assert(sums == Map("up" -> Long.MinValue, "down" -> Long.MaxValue))
  }
