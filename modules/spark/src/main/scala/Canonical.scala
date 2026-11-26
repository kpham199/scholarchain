package scholarchain.spark

import org.apache.spark.sql.{Column, DataFrame, SparkSession}
import org.apache.spark.sql.functions.*
import org.apache.spark.sql.types.*
import scala.collection.mutable.ListBuffer
import scala.util.chaining.*

/** Ordered run counters: every count is an observed value of this run, never an estimate. */
final class Counters:
  private val buf                              = ListBuffer.empty[(String, Long)]
  def add(name: String, v: Long): Unit         = buf += name -> v
  def count(name: String, df: DataFrame): Long =
    val n = df.count()
    add(name, n)
    n
  def result: List[(String, Long)] =
    buf.foreach((n, v) =>
      require(v >= 0L, s"counter $n is negative ($v): a bug, not a value to clamp")
    )
    buf.toList

/** Canonical node and edge tables (job 1).
  *
  * Entity assignment is the authoritative `researcherCluster` / `workCluster` of Phase 5. No link
  * is derived from pair decisions: unresolved and conflict pairs are NOT merged. They are kept in
  * [[Canonical.openPairs]] and counted per researcher.
  *
  * Shuffle boundaries (each is one exchange): cluster-member join on `mentionRef`; work map join on
  * `workId`; the groupBy per canonical researcher; the groupBy per (work, researcher). All inputs
  * of the joins that are small (clusters, work map) are tens of thousands of rows at the sample
  * scale; at scale Spark broadcasts or sort-merges them by size. Nothing is collected on the driver
  * except scalar counts.
  */
final case class Canonical(
    researcher: DataFrame,
    work: DataFrame,
    authored: DataFrame,
    venue: DataFrame,
    institution: DataFrame,
    topic: DataFrame,
    affiliated: DataFrame,
    publishedIn: DataFrame,
    workMap: DataFrame,
    mentionMap: DataFrame,
    openPairs: DataFrame,
    rejects: DataFrame,
    slotShadow: DataFrame // workId, researcherId: see "unresolved cross-source slots" in build
)

object Canonical:
  val RejectSchema: StructType = StructType(
    Seq(
      StructField("reason", StringType),
      StructField("entity", StringType),
      StructField("detail", StringType)
    )
  )

  private def prio(source: Column): Column =
    when(source === "dblp", 1)
      .when(source === "crossref", 2)
      .when(source === "openalex", 3)
      .otherwise(4)

  private def rejectsOf(df: DataFrame, reason: String, entity: Column, detail: Column): DataFrame =
    df.select(
      lit(reason).as("reason"),
      entity.cast("string").as("entity"),
      detail.cast("string").as("detail")
    )

  def build(spark: SparkSession, in: Inputs.Frames, c: Counters, ck: Checkpointer): Canonical =
    val ck0     = (df: DataFrame) => ck(df, 0) // checkpoint: cuts the lineage (see Checkpointer)
    val rejects = ListBuffer.empty[DataFrame]

    // ---------------------------------------------------------------- works
    val wcMembers = in.workCluster
      .where(col("entityKind") === "work")
      .select(col("resolvedId").as("canonWorkId"), explode(col("members")).as("memberWorkId"))
      .distinct()
    val worksInSeveral = wcMembers
      .groupBy("memberWorkId")
      .agg(countDistinct(col("canonWorkId")).as("n"))
      .where(col("n") > 1)
    val nWorkDup = c.count("violation.workCluster.workInSeveralClusters", worksInSeveral)
    require(
      nWorkDup == 0L,
      s"$nWorkDup work(s) are members of several work clusters: the entity resolution output is inconsistent"
    )
    val works = in.work.where(col("workId").isNotNull)
    c.add("input.work.records", works.count())
    val workIdsAll = works.select(col("workId").as("memberWorkId")).distinct()
    c.add("input.work.distinctWorkIds", workIdsAll.count())
    val workMap = wcMembers
      .unionByName(
        workIdsAll
          .join(wcMembers, Seq("memberWorkId"), "left_anti")
          .select(col("memberWorkId").as("canonWorkId"), col("memberWorkId"))
      )
      .distinct()
      .pipe(ck0)
    c.add("work.map.rows", workMap.count())
    val clusterMembersWithoutWork =
      wcMembers.join(workIdsAll, Seq("memberWorkId"), "left_anti")
    val nCmw = c.count("violation.workCluster.memberWithoutWorkRecord", clusterMembersWithoutWork)
    rejects += rejectsOf(
      clusterMembersWithoutWork,
      "work_cluster_member_without_record",
      col("memberWorkId"),
      concat(lit("cluster "), col("canonWorkId"))
    )

    // total order over the whole record: a tie between two records of one work cannot occur
    val rowOrd = struct(
      prio(col("source")),
      col("workId"),
      coalesce(col("title"), lit("")),
      coalesce(col("year"), lit(0)),
      coalesce(col("doi"), lit("")),
      coalesce(col("venueId"), lit(""))
    )
    val canonWork = works
      .join(workMap, works("workId") === workMap("memberWorkId"))
      .groupBy(col("canonWorkId").as("workId"))
      .agg(
        min_by(col("title"), rowOrd).as("title"),
        min_by(col("year"), rowOrd).as("year"),
        min(col("year")).as("yearMin"),
        max(col("year")).as("yearMax"),
        min_by(
          when(col("doi").isNotNull, col("doi")),
          struct(col("doi").isNull, rowOrd)
        ).as("doi"),
        min_by(
          when(col("venueId").isNotNull, col("venueId")),
          struct(col("venueId").isNull, rowOrd)
        ).as("venueId"),
        array_sort(collect_set(col("source"))).as("sources"),
        array_sort(collect_set(col("workId"))).as("memberWorkIds")
      )
      .withColumn("yearsDisagree", col("yearMin") =!= col("yearMax"))
      .pipe(ck0)
    c.add("canonical.work.nodes", canonWork.count())
    c.add("canonical.work.yearDisagreementWorks", canonWork.where(col("yearsDisagree")).count())

    // ---------------------------------------------------------------- mentions
    val cm = in.researcherCluster
      .where(col("entityKind") === "mention")
      .select(
        col("resolvedId").as("clusterRid"),
        size(col("members")).as("clusterSize"),
        explode(col("members")).as("mentionRef")
      )
    val dupMentions = cm.groupBy("mentionRef").count().where(col("count") > 1)
    val nMentionDup = c.count("violation.researcherCluster.mentionInSeveralClusters", dupMentions)
    require(
      nMentionDup == 0L,
      s"$nMentionDup mention(s) are members of several researcher clusters: the entity resolution output is inconsistent"
    )

    val mentionsAll = in.mention
      .where(col("workId").isNotNull && col("position").isNotNull)
      .withColumn("mentionRef", concat(lit("mref:"), col("workId"), lit("#"), col("position")))
    c.add("input.mention.records", mentionsAll.count())
    val apFallback = in.authorPaper.select(
      col("mentionRef"),
      col("researcherId").as("provisionalRid")
    )

    val mentionMap = mentionsAll
      .join(cm, Seq("mentionRef"), "left")
      .join(apFallback, Seq("mentionRef"), "left")
      .withColumn("researcherId", coalesce(col("clusterRid"), col("provisionalRid")))
      .withColumn("viaCluster", col("clusterRid").isNotNull)
      .select(
        col("mentionRef"),
        col("workId"),
        col("position"),
        col("source"),
        col("rawName"),
        col("sourceOrcid"),
        col("researcherId"),
        col("viaCluster"),
        coalesce(col("clusterSize"), lit(1)).as("clusterSize")
      )
      .pipe(ck0)
    val noIdentity = mentionMap.where(col("researcherId").isNull)
    c.count("violation.mention.withoutIdentity", noIdentity)
    rejects += rejectsOf(
      noIdentity,
      "mention_without_identity",
      col("mentionRef"),
      lit("no cluster and no author-paper record")
    )
    c.add("mention.viaCluster", mentionMap.where(col("viaCluster")).count())
    c.add(
      "mention.provisionalIdFallback",
      mentionMap.where(!col("viaCluster") && col("researcherId").isNotNull).count()
    )
    val cmNoMention = cm.join(mentionsAll.select("mentionRef"), Seq("mentionRef"), "left_anti")
    c.count("violation.researcherCluster.memberWithoutMention", cmNoMention)
    rejects += rejectsOf(
      cmNoMention,
      "cluster_member_without_mention",
      col("mentionRef"),
      col("clusterRid")
    )

    // ---------------------------------------------------------------- open (unresolved, conflict) pairs
    val ridOf     = mentionMap.select(col("mentionRef"), col("researcherId"))
    val openPairs = in.researcherDecision
      .where(col("entityKind") === "mention" && col("outcome").isin("unresolved", "conflict"))
      .select(
        col("left").as("mentionRefLeft"),
        col("right").as("mentionRefRight"),
        col("outcome"),
        col("path"),
        col("reasonCodes")
      )
      .join(
        ridOf
          .withColumnRenamed("mentionRef", "mentionRefLeft")
          .withColumnRenamed("researcherId", "researcherIdLeft"),
        Seq("mentionRefLeft"),
        "left"
      )
      .join(
        ridOf
          .withColumnRenamed("mentionRef", "mentionRefRight")
          .withColumnRenamed("researcherId", "researcherIdRight"),
        Seq("mentionRefRight"),
        "left"
      )
      .withColumn("mergedAnyway", col("researcherIdLeft") === col("researcherIdRight"))
      .select(
        "mentionRefLeft",
        "mentionRefRight",
        "outcome",
        "path",
        "reasonCodes",
        "researcherIdLeft",
        "researcherIdRight",
        "mergedAnyway"
      )
      .pipe(ck0)
    c.add("decision.open.unresolved", openPairs.where(col("outcome") === "unresolved").count())
    c.add("decision.open.conflict", openPairs.where(col("outcome") === "conflict").count())
    // A conflict pair whose two mentions share a canonical researcher means the cluster merged
    // something the decision refused (transitive merge). It is reported, not repaired.
    c.add(
      "violation.decision.conflictPairInsideOneCluster",
      openPairs.where(col("outcome") === "conflict" && col("mergedAnyway")).count()
    )
    c.add(
      "decision.open.unresolvedInsideOneCluster",
      openPairs.where(col("outcome") === "unresolved" && col("mergedAnyway")).count()
    )
    val openCounts = openPairs
      .select(col("researcherIdLeft").as("rid"), col("outcome"))
      .unionByName(openPairs.select(col("researcherIdRight").as("rid"), col("outcome")))
      .where(col("rid").isNotNull)
      .groupBy("rid")
      .agg(
        sum(when(col("outcome") === "unresolved", 1).otherwise(0))
          .cast("long")
          .as("unresolvedPairCount"),
        sum(when(col("outcome") === "conflict", 1).otherwise(0))
          .cast("long")
          .as("conflictPairCount")
      )

    // ---------------------------------------------------------------- researchers
    val researcher = mentionMap
      .where(col("researcherId").isNotNull)
      .groupBy(col("researcherId"))
      .agg(
        min_by(col("rawName"), struct(prio(col("source")), col("rawName"), col("mentionRef"))).as(
          "displayName"
        ),
        array_sort(collect_set(col("rawName"))).as("nameVariants"),
        array_sort(collect_set(col("source"))).as("sources"),
        count(lit(1)).as("mentionCount"),
        max(col("clusterSize")).as("clusterSize"),
        max(col("viaCluster")).as("viaCluster")
      )
      .withColumn(
        "orcid",
        when(col("researcherId").startsWith("rid:orcid:"), col("researcherId").substr(11, 19))
      )
      .join(openCounts.withColumnRenamed("rid", "researcherId"), Seq("researcherId"), "left")
      .withColumn("unresolvedPairCount", coalesce(col("unresolvedPairCount"), lit(0L)))
      .withColumn("conflictPairCount", coalesce(col("conflictPairCount"), lit(0L)))
      .pipe(ck0)
    c.add("canonical.researcher.nodes", researcher.count())
    c.add(
      "canonical.researcher.nodes.multiMention",
      researcher.where(col("mentionCount") > 1).count()
    )
    c.add(
      "canonical.researcher.nodes.withOpenPairs",
      researcher.where(col("unresolvedPairCount") + col("conflictPairCount") > 0).count()
    )

    // ---------------------------------------------------------------- authorship
    val apCanon = in.authorPaper
      .join(cm, Seq("mentionRef"), "left")
      .withColumn("researcherId", coalesce(col("clusterRid"), col("researcherId")))
      .join(workMap, in.authorPaper("workId") === workMap("memberWorkId"), "left")
      .withColumn("canonWorkId", coalesce(col("canonWorkId"), col("workId")))
    c.add("input.authorPaper.records", in.authorPaper.count())

    val authoredAll = apCanon
      .groupBy(col("canonWorkId").as("workId"), col("researcherId"))
      .agg(
        min(col("position")).as("position"),
        lit("author").as("role"),
        array_sort(collect_set(col("mentionRef"))).as("mentionRefs"),
        array_sort(collect_set(col("workId"))).as("sourceWorkIds")
      )
      .pipe(ck0)
    c.add("authored.edges.beforeValidation", authoredAll.count())
    val selfMerged = apCanon.groupBy("canonWorkId", "researcherId").count().where(col("count") > 1)
    c.add("authored.edges.mergedFromSeveralMentions", selfMerged.count())

    // ---------------------------------------------------------------- unresolved cross-source slots
    // One author slot of one canonical work (same position in two source records of the work) whose
    // two mentions entity resolution left OPEN (unresolved or conflict) maps to two researchers.
    // Spark does not decide that they are one person: both researcher nodes and both authored edges
    // stay. But the slot is one team position, so for the window graph (team size, pairs, C_r, W_r,
    // P_r, T_r) exactly one researcher represents the slot on that work: the one whose mention comes
    // from the preferred source (dblp, crossref, openalex; then the smaller researcher ID). The
    // others are "shadowed" on that work only (slotShadow), counted, and listed in rejects. A
    // researcher that also holds an unshadowed slot on the same work is not shadowed. Slot
    // alignment by position is the assumption entity resolution itself uses for
    // aligned_slot_name_mismatch.
    val slotPos = mentionMap
      .where(col("researcherId").isNotNull)
      .select(
        col("mentionRef"),
        col("workId").as("srcWorkId"),
        col("position"),
        col("source"),
        col("researcherId")
      )
      .join(
        workMap.select(col("memberWorkId").as("srcWorkId"), col("canonWorkId")),
        Seq("srcWorkId"),
        "left"
      )
      .withColumn("canonWorkId", coalesce(col("canonWorkId"), col("srcWorkId")))
    def slotSide(s: String): DataFrame =
      slotPos.select(slotPos.columns.toSeq.map(n => col(n).as(n + s))*)
    val splitPairs = openPairs
      .select("mentionRefLeft", "mentionRefRight", "outcome")
      .join(slotSide("Left"), Seq("mentionRefLeft"))
      .join(slotSide("Right"), Seq("mentionRefRight"))
      .where(
        col("canonWorkIdLeft") === col("canonWorkIdRight") &&
          col("srcWorkIdLeft") =!= col("srcWorkIdRight") &&
          col("positionLeft") === col("positionRight") &&
          col("researcherIdLeft") =!= col("researcherIdRight")
      )
    val slotRids = Seq("Left", "Right")
      .map(s =>
        splitPairs.select(
          col(s"canonWorkId$s").as("canonWorkId"),
          col(s"position$s").as("position"),
          col(s"researcherId$s").as("researcherId"),
          col("outcome")
        )
      )
      .reduce(_.unionByName(_))
    val slots = slotRids
      .groupBy("canonWorkId", "position")
      .agg(
        max((col("outcome") === "unresolved").cast("int")).as("hasUnresolved"),
        max((col("outcome") === "conflict").cast("int")).as("hasConflict")
      )
      .pipe(ck0)
    // the representative is chosen over every mention of the slot's researchers at that slot
    val slotReps = slotRids
      .select("canonWorkId", "position", "researcherId")
      .distinct()
      .join(slotPos, Seq("canonWorkId", "position", "researcherId"))
      .groupBy("canonWorkId", "position")
      .agg(
        min_by(col("researcherId"), struct(prio(col("source")), col("researcherId"))).as("repId")
      )
    val shadowCand = slotRids
      .select("canonWorkId", "position", "researcherId")
      .distinct()
      .join(slotReps, Seq("canonWorkId", "position"))
      .where(col("researcherId") =!= col("repId"))
    val keepsOtherSlot = slotPos
      .select("canonWorkId", "position", "researcherId")
      .distinct()
      .join(shadowCand, Seq("canonWorkId", "position", "researcherId"), "left_anti")
      .select("canonWorkId", "researcherId")
      .distinct()
    val shadowRows = shadowCand
      .join(keepsOtherSlot, Seq("canonWorkId", "researcherId"), "left_anti")
      .pipe(ck0)
    val slotShadow = shadowRows
      .select(col("canonWorkId").as("workId"), col("researcherId"))
      .distinct()
      .pipe(ck0)
    c.add("canonical.slot.openSplit", slots.count())
    c.add("canonical.slot.openSplit.unresolved", slots.where(col("hasUnresolved") === 1).count())
    c.add("canonical.slot.openSplit.conflict", slots.where(col("hasConflict") === 1).count())
    c.add("canonical.work.unresolvedSlotSplit", slots.select("canonWorkId").distinct().count())
    c.add("canonical.authored.unresolvedSlotShadowed", slotShadow.count())
    rejects += rejectsOf(
      shadowRows,
      "authorship_unresolved_slot_shadowed",
      col("researcherId"),
      concat(
        lit("work "),
        col("canonWorkId"),
        lit(" position "),
        col("position").cast("string"),
        lit(" is represented by "),
        col("repId"),
        lit(" in the window graph (open decision, no merge); the authored edge is kept")
      )
    )
    // safety net for splits that no open decision names: a canonical work whose team (after the
    // shadowing above) is larger than the largest team of any of its source records
    val maxSourceTeam = apCanon
      .where(col("researcherId").isNotNull)
      .groupBy("canonWorkId", "workId")
      .agg(countDistinct(col("researcherId")).as("n"))
      .groupBy(col("canonWorkId").as("workId"))
      .agg(max(col("n")).as("maxSourceTeam"))
    val teamAfterShadow = authoredAll
      .join(slotShadow, Seq("workId", "researcherId"), "left_anti")
      .groupBy("workId")
      .agg(count(lit(1)).as("team"))
    c.add(
      "canonical.work.teamSizeAboveMaxSourceTeam",
      teamAfterShadow
        .join(maxSourceTeam, Seq("workId"))
        .where(col("team") > col("maxSourceTeam"))
        .count()
    )

    val missingWork = authoredAll
      .join(canonWork.select(col("workId")), Seq("workId"), "left_anti")
    val missingResearcher = authoredAll
      .join(researcher.select(col("researcherId")), Seq("researcherId"), "left_anti")
    c.count("violation.authored.workNodeMissing", missingWork)
    c.count("violation.authored.researcherNodeMissing", missingResearcher)
    rejects += rejectsOf(
      missingWork,
      "authored_work_node_missing",
      col("workId"),
      col("researcherId")
    )
    rejects += rejectsOf(
      missingResearcher,
      "authored_researcher_node_missing",
      col("researcherId"),
      col("workId")
    )
    val authored = authoredAll
      .join(canonWork.select(col("workId")), Seq("workId"), "left_semi")
      .join(researcher.select(col("researcherId")), Seq("researcherId"), "left_semi")
      .select("workId", "researcherId", "position", "role", "mentionRefs", "sourceWorkIds")
      .pipe(ck0)
    c.add("canonical.authored.edges", authored.count())
    c.add("authored.edges.rejected", authoredAll.count() - authored.count())

    // ---------------------------------------------------------------- venue, institution, topic
    val venue = in.venue
      .where(col("venueId").isNotNull)
      .groupBy("venueId")
      .agg(
        min(col("name")).as("name"),
        min_by(col("issns"), struct(col("name"), col("issns"))).as("issns")
      )
      .pipe(ck0)
    c.add("canonical.venue.nodes", venue.count())
    val institution = in.institution
      .where(col("institutionId").isNotNull)
      .groupBy("institutionId")
      .agg(min(col("name")).as("name"), min(col("rorId")).as("rorId"))
      .pipe(ck0)
    c.add("canonical.institution.nodes", institution.count())
    val topic = spark.createDataFrame(
      new java.util.ArrayList[org.apache.spark.sql.Row](),
      StructType(Seq(StructField("topicId", StringType), StructField("label", StringType)))
    )
    c.add(
      "canonical.topic.nodes",
      0L
    ) // the Phase 4 output holds no work_topic link or Topic record

    val affRaw = in.link
      .where(col("linkType") === "mention_institution")
      .select(col("fromRef").as("mentionRef"), col("toRef").as("institutionId"))
      .join(ridOf, Seq("mentionRef"), "left")
    val affUnmapped = affRaw.where(col("researcherId").isNull)
    val affNoInst   = affRaw
      .where(col("researcherId").isNotNull)
      .join(institution.select("institutionId"), Seq("institutionId"), "left_anti")
    c.count("violation.affiliated.mentionUnmapped", affUnmapped)
    c.count("violation.affiliated.institutionNodeMissing", affNoInst)
    rejects += rejectsOf(
      affUnmapped,
      "affiliated_mention_unmapped",
      col("mentionRef"),
      col("institutionId")
    )
    rejects += rejectsOf(
      affNoInst,
      "affiliated_institution_node_missing",
      col("institutionId"),
      col("mentionRef")
    )
    val affiliated = affRaw
      .where(col("researcherId").isNotNull)
      .join(institution.select("institutionId"), Seq("institutionId"), "left_semi")
      .groupBy("researcherId", "institutionId")
      .agg(
        count(lit(1)).as("mentionCount"),
        array_sort(collect_set(col("mentionRef"))).as("mentionRefs")
      )
      .pipe(ck0)
    c.add("canonical.affiliated.edges", affiliated.count())

    val pubRaw     = canonWork.where(col("venueId").isNotNull).select("workId", "venueId")
    val pubMissing = pubRaw.join(venue.select("venueId"), Seq("venueId"), "left_anti")
    c.count("violation.publishedIn.venueNodeMissing", pubMissing)
    rejects += rejectsOf(
      pubMissing,
      "published_in_venue_node_missing",
      col("workId"),
      col("venueId")
    )
    val publishedIn = pubRaw.join(venue.select("venueId"), Seq("venueId"), "left_semi")
    c.add("canonical.publishedIn.edges", publishedIn.count())
    c.add("canonical.work.nodes.withoutVenueId", canonWork.where(col("venueId").isNull).count())

    val allRejects = rejects.reduce(_.unionByName(_)).pipe(ck0)
    c.add("rejects.rows", allRejects.count())

    Canonical(
      researcher,
      canonWork.drop("yearMin", "yearMax"),
      authored,
      venue,
      institution,
      topic,
      affiliated,
      publishedIn,
      workMap,
      mentionMap,
      openPairs,
      allRejects,
      slotShadow
    )
