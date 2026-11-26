package scholarchain.spark

import org.apache.spark.sql.{Column, DataFrame}
import org.apache.spark.sql.api.java.UDF2
import org.apache.spark.sql.functions.*
import org.apache.spark.sql.types.*
import scala.util.chaining.*
import scholarchain.core.*
import scholarchain.core.Ids.*

/** `cae:` edge ID through the core formula ([[CoauthorEdgeId.of]]); null when core rejects the
  * inputs (counted by the caller as an invariant failure). A named class, not a lambda, so that it
  * serializes the same way on every Scala and Spark version.
  */
final class EdgeIdUdf(window: TimeWindow, policyVersion: String)
    extends UDF2[String, String, String]:
  override def call(a: String, b: String): String =
    if a == null || b == null then null
    else
      (for
        ra <- ResearcherId.parse(a)
        rb <- ResearcherId.parse(b)
        id <- CoauthorEdgeId.of(ra, rb, window, policyVersion)
      yield id.value).toOption.orNull

/** Validity of an ID string under the core parsers (false for null). */
final class IdValidUdf(kind: String)
    extends org.apache.spark.sql.api.java.UDF1[String, java.lang.Boolean]:
  override def call(s: String): java.lang.Boolean =
    if s == null then java.lang.Boolean.FALSE
    else
      val ok = kind match
        case "researcher" => ResearcherId.parse(s).isRight
        case "work"       => WorkId.parse(s).isRight
        case "mention"    => MentionRef.parse(s).isRight
        case other        => throw new IllegalArgumentException(s"unknown id kind $other")
      java.lang.Boolean.valueOf(ok)

/** The windows of a run: the configured window first, then one window per calendar year inside it.
  * Stated explicitly in the run manifest. Inclusion rule for every window: a canonical work belongs
  * to a window when its canonical year (the year of the preferred source record, see [[Canonical]])
  * lies in the window, bounds inclusive. Nothing else (no citation, no date) is used. Consequences
  * (also in the manifest): a yearly slice never contains a work that is not in the full window;
  * edge counts and components are NOT additive across slices; first and last collaboration years
  * are computed inside the window only.
  */
object Windows:
  def of(configured: TimeWindow): List[TimeWindow] =
    val slices = (configured.startYear to configured.endYear).map(y => TimeWindow(y, y)).toList
    (configured :: slices).distinct

/** Data of one window. */
final case class WindowData(
    window: TimeWindow,
    nodes: DataFrame,      // researcherId (authors of >= 1 in-window work)
    authorship: DataFrame, // workId, researcherId, teamSize
    edges: DataFrame       // a, b, weight, first/last year, workIds, edgeId
)

object CoauthorGraph:
  def label(w: TimeWindow): Column = lit(WindowLabel.of(w))

  /** Pair candidates mapped to canonical researchers and canonical works, deduplicated.
    *
    * Steps and counters: (1) both mention refs map to a canonical researcher (else the run fails,
    * `violation.pair.mentionUnmapped`); (2) pairs whose two sides resolved to the SAME researcher
    * are dropped (`selfAfterResolution`); (3) the order is re-canonicalized (a < b); (4) the work
    * maps to its canonical work, whose year is used (else the run fails,
    * `violation.pair.canonicalWorkMissing`); (5) exact duplicates (a, b, canonical work) from
    * several source records of one work are merged (`duplicatesMerged`). Shuffles: two mention
    * joins and the work join (hash joins on the key), one distinct on (a, b, work). Policy: a
    * violation fails the run, nothing is dropped silently (a dropped pair would understate C_r,
    * W_r, components and communities while the run reports success).
    */
  def pairWork(in: Inputs.Frames, canon: Canonical, c: Counters, ck: Checkpointer): DataFrame =
    val ck0 = (df: DataFrame) => ck(df, 0)
    val m   = canon.mentionMap.select(col("mentionRef"), col("researcherId"))
    val raw = in.pair.where(col("a").isNotNull && col("b").isNotNull)
    c.add("input.pair.records", raw.count())
    val mapped = raw
      .join(
        m.withColumnRenamed("mentionRef", "mentionRefA").withColumnRenamed("researcherId", "ca"),
        Seq("mentionRefA"),
        "left"
      )
      .join(
        m.withColumnRenamed("mentionRef", "mentionRefB").withColumnRenamed("researcherId", "cb"),
        Seq("mentionRefB"),
        "left"
      )
      .pipe(ck0)
    val unmapped  = mapped.where(col("ca").isNull || col("cb").isNull)
    val nUnmapped = c.count("violation.pair.mentionUnmapped", unmapped)
    require(
      nUnmapped == 0L,
      s"$nUnmapped coauthor pair record(s) name a mention that maps to no canonical researcher (violation.pair.mentionUnmapped)"
    )
    val ok    = mapped.where(col("ca").isNotNull && col("cb").isNotNull)
    val selfs = ok.where(col("ca") === col("cb"))
    c.count("pair.selfAfterResolution.dropped", selfs)
    val oriented = ok
      .where(col("ca") =!= col("cb"))
      .select(
        least(col("ca"), col("cb")).as("a"),
        greatest(col("ca"), col("cb")).as("b"),
        col("workId").as("sourceWorkId"),
        col("year").as("sourceYear")
      )
    val withWork = oriented
      .join(
        canon.workMap,
        oriented("sourceWorkId") === canon.workMap("memberWorkId"),
        "left"
      )
      .withColumn("workId", coalesce(col("canonWorkId"), col("sourceWorkId")))
      .join(canon.work.select(col("workId"), col("year")), Seq("workId"), "left")
    val noWork  = withWork.where(col("year").isNull)
    val nNoWork = c.count("violation.pair.canonicalWorkMissing", noWork)
    require(
      nNoWork == 0L,
      s"$nNoWork coauthor pair record(s) have no canonical work with a year (violation.pair.canonicalWorkMissing)"
    )
    c.add(
      "pair.sourceYearDiffersFromCanonicalYear",
      withWork.where(col("year").isNotNull && col("year") =!= col("sourceYear")).count()
    )
    val rowsAll = withWork.where(col("year").isNotNull).select("a", "b", "workId", "year")
    // (6) a pair whose endpoint is shadowed on that work (an unresolved cross-source slot that
    // another researcher represents, see Canonical) exists only because the slot was split: it is
    // dropped and counted (`unresolvedSlotShadowed.dropped`), never merged into another identity
    val sh   = canon.slotShadow
    val rows = rowsAll
      .join(sh.withColumnRenamed("researcherId", "a"), Seq("workId", "a"), "left_anti")
      .join(sh.withColumnRenamed("researcherId", "b"), Seq("workId", "b"), "left_anti")
      .select("a", "b", "workId", "year")
      .pipe(ck0)
    c.add("pair.unresolvedSlotShadowed.dropped", rowsAll.count() - rows.count())
    val before = rows.count()
    val dedup  = rows.distinct().pipe(ck0)
    val after  = c.count("pair.canonical.distinct(a,b,work)", dedup)
    c.add("pair.duplicatesMerged", before - after)
    dedup

  /** Edges, nodes and authorship for one window. */
  def forWindow(
      w: TimeWindow,
      policyVersion: String,
      canon: Canonical,
      pairs: DataFrame,
      c: Counters,
      ck: Checkpointer
  ): WindowData =
    val ck0                      = (df: DataFrame) => ck(df, 0)
    def inWin(y: Column): Column = y >= w.startYear && y <= w.endYear
    val worksIn                  = canon.work.where(inWin(col("year"))).select("workId")
    // team size counts each slot once: a researcher shadowed on a work (unresolved cross-source
    // slot represented by another researcher, see Canonical) is not a team member of that work here
    val authIn = canon.authored
      .join(worksIn, Seq("workId"), "left_semi")
      .join(canon.slotShadow, Seq("workId", "researcherId"), "left_anti")
      .select("workId", "researcherId")
    val teams      = authIn.groupBy("workId").agg(count(lit(1)).as("teamSize"))
    val authorship = authIn.join(teams, Seq("workId")).pipe(ck0)
    val nodes      = authorship.select("researcherId").distinct().pipe(ck0)
    val l          = WindowLabel.of(w)
    c.add(s"window.$l.works", worksIn.count())
    c.add(s"window.$l.authorshipEdges", authorship.count())
    c.add(s"window.$l.researcherNodes", nodes.count())

    val edgeId = udf(new EdgeIdUdf(w, policyVersion), StringType)
    val edges  = pairs
      .where(inWin(col("year")))
      .groupBy("a", "b")
      .agg(
        count(lit(1)).cast("long").as("jointPublicationCount"),
        min(col("year")).as("firstCollaborationYear"),
        max(col("year")).as("lastCollaborationYear"),
        array_sort(collect_set(col("workId"))).as("workIds")
      )
      .withColumn("edgeId", edgeId(col("a"), col("b")))
      .withColumn("weight", col("jointPublicationCount").cast("double"))
      .pipe(ck0)
    c.add(s"window.$l.edges", edges.count())
    // a null edge ID would be exported as the Neptune idColumn: fail instead
    val nNoId = c.count(s"violation.window.$l.edgeIdFailed", edges.where(col("edgeId").isNull))
    require(
      nNoId == 0L,
      s"$nNoId coauthor edge(s) of window $l have no core edge ID (violation.window.$l.edgeIdFailed)"
    )
    val nOutside =
      edges.join(nodes.withColumnRenamed("researcherId", "a"), Seq("a"), "left_anti").count() +
        edges.join(nodes.withColumnRenamed("researcherId", "b"), Seq("b"), "left_anti").count()
    c.add(s"violation.window.$l.edgeEndpointNotInWindowNodes", nOutside)
    require(
      nOutside == 0L,
      s"$nOutside coauthor edge endpoint(s) of window $l are not window nodes (violation.window.$l.edgeEndpointNotInWindowNodes)"
    )
    c.add(
      s"window.$l.worksWithTeamOver1ButNoPairs",
      authorship
        .where(col("teamSize") > 1)
        .select("workId")
        .distinct()
        .join(
          edges.select(explode(col("workIds")).as("workId")).distinct(),
          Seq("workId"),
          "left_anti"
        )
        .count()
    )
    WindowData(w, nodes, authorship, edges)
