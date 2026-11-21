package scholarchain.er.eval

import scala.util.Random
import scholarchain.core.*
import scholarchain.core.Ids.*
import scholarchain.er.features.*
import scholarchain.er.norm.Norm
import scholarchain.er.policy.*

/** Names of the sampling strata. They exist only inside the generator and the meta file counts;
  * they are never written next to a pair.
  */
object Strata:
  // Positives anchored on an exact identifier (ORCID iD, DOI): reported separately and never part
  // of the standard (hard-case) measure.
  val Anchored  = "orcid_anchored_positive"
  val WPositive = "work_exact_identifier_positive"
  // hard cases: (a) homonyms, (b) near-duplicate works, (c) no-DOI works, (d) cross-year authors
  val HomOrcid    = "homonym_different_orcid"
  val OrcidIncons = "orcid_equal_but_names_or_positions_disagree"
  val HomSuffix   = "homonym_dblp_suffix"
  val HomAff      = "homonym_different_affiliation"
  val WPreprint   = "work_preprint_published_different_doi"
  val WTitleVar   = "work_title_variant_different_doi"
  val WNoDoi      = "work_no_doi"
  val RNoDoi      = "researcher_no_doi_work"
  val RCrossYear  = "researcher_cross_year"
  // other standard strata and easy controls
  val RNameVariant = "researcher_probabilistic_name_variant"
  val RCross       = "researcher_probabilistic_cross_paper"
  val RHardNeg     = "researcher_hard_negative_same_paper"
  val RDet         = "researcher_deterministic_bibliographic"
  val REasy        = "researcher_easy_negative"
  val WEasy        = "work_easy_negative"

  /** Target rows per stratum (an upper bound: a stratum with fewer real pairs gets fewer rows). */
  val Targets: List[(String, Int)] = List(
    Anchored     -> 30,
    WPositive    -> 15,
    HomOrcid     -> 20,
    OrcidIncons  -> 10,
    HomSuffix    -> 25,
    HomAff       -> 25,
    RNoDoi       -> 30,
    RCrossYear   -> 40,
    WPreprint    -> 15,
    WTitleVar    -> 10,
    WNoDoi       -> 15,
    RNameVariant -> 15,
    RCross       -> 20,
    RHardNeg     -> 15,
    RDet         -> 10,
    REasy        -> 10,
    WEasy        -> 10
  )

  /** Strata held OUT of the standard measure (positives anchored on an exact identifier). */
  val AnchoredGroup: List[String] = List(Anchored, WPositive)

  /** The hard-case strata: homonyms, near-duplicate works, no-DOI works, cross-year authors. */
  val HardGroup: List[String] =
    List(HomOrcid, OrcidIncons, HomSuffix, HomAff, WPreprint, WTitleVar, WNoDoi, RNoDoi, RCrossYear)

  /** The other standard strata and the easy controls. */
  val OtherGroup: List[String] =
    Targets.map(_._1).filterNot(s => AnchoredGroup.contains(s) || HardGroup.contains(s))

/** A candidate row with its sampling metadata (never written to the queue). `group` only spreads
  * the pick over different people (round robin); it is empty when not used.
  */
final case class QueuePair(
    stratum: String,
    kind: String,
    left: String,
    right: String,
    unit: String,
    nearThreshold: Boolean,
    group: String = ""
)

final case class QueueResult(
    rows: List[GoldRow],
    meta: ujson.Obj,
    selected: List[QueuePair],
    available: Map[String, List[QueuePair]]
)

object QueueGenerator:
  val Seed      = 20261120L
  val QueueName = "review-queue-v2"

  /** The queue name this one replaces (never labeled; removed only when the guard proves it). */
  val PreviousQueueName = "review-queue-v1"

  /** A queue smaller than this is refused by the runner. */
  val MinRows = 200

  def checkMinRows(res: QueueResult): Either[String, Unit] =
    if res.rows.size >= MinRows then Right(())
    else Left(s"the queue has ${res.rows.size} rows, fewer than the required $MinRows")

  private def slot(v: MentionView, data: ErData) = s"${data.groupKey(v.workId)}#${v.position}"

  private def unitOf(a: String, b: String) = List(a, b).sorted.mkString("||")

  private def doiOf(workId: String, data: ErData): Option[String] =
    data.works.get(workId).flatMap(_.doi).flatMap(scholarchain.er.ids.ExactIds.doi)

  /** Different affiliations: both sides have an affiliation string and the token overlap is small.
    */
  private val AffiliationDiffers = 0.2

  private def classifyMention(d: Draft, data: ErData, s: ErSettings): Option[QueuePair] =
    val a     = data.views(d.left)
    val b     = data.views(d.right)
    val f     = Features.pair(a, b)
    val sameG = data.sameGroup(a.workId, b.workId)
    val unit  = unitOf(slot(a, data), slot(b, data))
    val near  = d.score.exists(sc =>
      math.abs(sc - s.autoAcceptThreshold) <= 0.10 || math.abs(sc - s.reviewThreshold) <= 0.10
    )
    val people        = List(a.name.full, b.name.full).sorted.mkString("|")
    def q(st: String) = Some(QueuePair(st, "researcher", d.left, d.right, unit, near, people))
    val noDoi         = doiOf(a.workId, data).isEmpty || doiOf(b.workId, data).isEmpty
    val sameFull      = a.name.full == b.name.full && a.name.hasFullGiven
    val suffix        = a.name.homonym.isDefined || b.name.homonym.isDefined
    if f.orcidRelation == OrcidRelation.BothEqual then
      q(if f.nameCompatible && !f.sameWork then Strata.Anchored else Strata.OrcidIncons)
    else if f.orcidRelation == OrcidRelation.BothDiffer && f.nameCompatible then q(Strata.HomOrcid)
    else if sameG then
      if !f.sameWork && f.samePosition && f.nameCompatible then
        q(if a.name.full == b.name.full then Strata.RDet else Strata.RNameVariant)
      else if !f.samePosition && a.name.surname == b.name.surname then q(Strata.RHardNeg)
      else None
    else if f.nameCompatible then
      if suffix then q(Strata.HomSuffix)
      else if sameFull && f.affiliationJaccard.exists(_ < AffiliationDiffers) then q(Strata.HomAff)
      else if noDoi then q(Strata.RNoDoi)
      else if a.year != b.year then q(Strata.RCrossYear)
      else q(Strata.RCross)
    else if a.name.surname == b.name.surname then q(Strata.REasy)
    else None

  private def classifyWork(d: Draft, data: ErData): Option[QueuePair] =
    val ga            = data.groupKey(d.left)
    val gb            = data.groupKey(d.right)
    val unit          = unitOf(ga, gb)
    def q(st: String) = Some(QueuePair(st, "work", d.left, d.right, unit, false))
    if ga == gb then if d.outcome == ResolutionOutcome.Accepted then q(Strata.WPositive) else None
    else
      val jac = WorkPolicy.features(d.left, d.right, data).titleJaccard
      if jac < 0.5 then None
      else if doiOf(d.left, data).isEmpty || doiOf(d.right, data).isEmpty then q(Strata.WNoDoi)
      else if jac >= 0.8 then q(Strata.WPreprint)
      else q(Strata.WTitleVar)

  /** No-DOI works against other works with some title overlap (below the matcher's own candidate
    * floor), so that a no-DOI work also gets plausible non-duplicates. These pairs are not in the
    * matcher output; their decision is computed on demand at evaluation time.
    */
  private def noDoiExtras(data: ErData, have: Set[(String, String)]): List[QueuePair] =
    val ids   = data.works.keys.toList.sorted(using IdOrder)
    val noDoi = ids.filter(i => doiOf(i, data).isEmpty)
    val pairs = for
      a <- noDoi
      b <- ids
      if a != b && data.groupKey(a) != data.groupKey(b)
    yield if IdOrder.compare(a, b) <= 0 then (a, b) else (b, a)
    pairs.distinct
      .filter(p => !have(p))
      .filter { (l, r) =>
        val jac = WorkPolicy.features(l, r, data).titleJaccard
        jac >= 0.3 && jac < 0.5
      }
      .map((l, r) =>
        QueuePair(Strata.WNoDoi, "work", l, r, unitOf(data.groupKey(l), data.groupKey(r)), false)
      )

  /** Pick `n` pairs: first one per logical unit, near-threshold units first (when the stratum has
    * any), then any remaining pairs, all in seeded order. When the pool carries person groups, the
    * first pick of each unit is spread round robin over the groups.
    */
  def pick(pool: List[QueuePair], n: Int, seed: Long, label: String): List[QueuePair] =
    val rnd           = new Random(seed ^ label.hashCode.toLong)
    val byUnit        = pool.groupBy(_.unit).toList.sortBy(_._1)
    val shuffledUnits = rnd.shuffle(byUnit)
    val firsts        = shuffledUnits.map { (_, ps) =>
      rnd.shuffle(ps.sortBy(p => (p.left, p.right))).head
    }
    val ordered0 = firsts.filter(_.nearThreshold) ++ firsts.filterNot(_.nearThreshold)
    val ordered  =
      if ordered0.forall(_.group.isEmpty) then ordered0
      else
        val order   = ordered0.map(_.group).distinct
        val buckets = ordered0.groupBy(_.group)
        val rounds  = buckets.values.map(_.size).max
        (0 until rounds).toList.flatMap(i => order.flatMap(g => buckets(g).lift(i)))
    val chosen = ordered.take(n)
    if chosen.size >= n then chosen
    else
      val used = chosen.toSet
      val rest = rnd.shuffle(pool.filterNot(used).sortBy(p => (p.left, p.right)))
      chosen ++ rest.take(n - chosen.size)

  private def coauthors(workId: String, pos: Int, data: ErData): List[String] =
    data.mentionsByWork.getOrElse(workId, Nil).filter(_.position != pos).map(_.rawName)

  /** The work-group keys of both sides of a pair (used for the leak-safe split check). */
  private def groupsOf(p: QueuePair, data: ErData): (String, String) =
    if p.kind == "researcher" then
      (data.groupKey(data.views(p.left).workId), data.groupKey(data.views(p.right).workId))
    else (data.groupKey(p.left), data.groupKey(p.right))

  private def side(v: MentionView, data: ErData): SideEvidence =
    SideEvidence(
      v.name.raw,
      v.orcid,
      v.year,
      v.position,
      data.groupKey(v.workId),
      doiOf(v.workId, data),
      data.works(v.workId).title,
      v.coauthorSurnames
    )

  private def clean(s: String) = s.replaceAll("[\\r\\n\\t]+", " ").trim

  private def researcherRow(p: QueuePair, data: ErData): GoldRow =
    val a  = data.views(p.left)
    val b  = data.views(p.right)
    val wa = data.works(a.workId)
    val wb = data.works(b.workId)
    val ma = data.mentionsByWork(a.workId).find(_.position == a.position).get
    val mb = data.mentionsByWork(b.workId).find(_.position == b.position).get
    val na = data.mentionsByWork(a.workId).size
    val nb = data.mentionsByWork(b.workId).size
    val sh = List.newBuilder[String]
    if a.orcid.isDefined && a.orcid == b.orcid then sh += s"orcid:${a.orcid.get}"
    val da = doiOf(a.workId, data)
    if da.isDefined && da == doiOf(b.workId, data) then sh += s"doi:${da.get}"
    val oaA = data.openAlexAuthor.get(a.ref)
    if oaA.isDefined && oaA == data.openAlexAuthor.get(b.ref) then
      sh += s"openalex_author:${oaA.get}"
    val shared     = a.coauthorSurnames.intersect(b.coauthorSurnames)
    val (sug, why) = Suggestion.researcher(side(a, data), side(b, data))
    val evidence   = List(
      s"Left is author ${a.position + 1} of $na on a ${a.source.wire} record (name form '${a.name.raw}'); right is author ${b.position + 1} of $nb on a ${b.source.wire} record (name form '${b.name.raw}').",
      if data.sameGroup(a.workId, b.workId) then
        "The two works carry the same exact identifier (same paper)."
      else "The two works are different papers.",
      s"Shared coauthor surnames: ${shared.size}${
          if shared.nonEmpty then " (" + shared.toList.sorted.mkString(", ") + ")" else ""
        }.",
      s"ORCID iDs: left ${a.orcid.getOrElse("none")}, right ${b.orcid.getOrElse("none")}."
    ).mkString(" ")
    GoldRow(
      Map(
        "pair_id"              -> GoldRow.pairId("researcher", p.left, p.right),
        "pair_kind"            -> "researcher",
        "left_record_id"       -> p.left,
        "right_record_id"      -> p.right,
        "left_source"          -> a.source.wire,
        "right_source"         -> b.source.wire,
        "left_name_or_title"   -> clean(a.name.raw),
        "right_name_or_title"  -> clean(b.name.raw),
        "left_orcid"           -> a.orcid.getOrElse(""),
        "right_orcid"          -> b.orcid.getOrElse(""),
        "left_year"            -> a.year.toString,
        "right_year"           -> b.year.toString,
        "left_venue"           -> a.venueId.getOrElse(""),
        "right_venue"          -> b.venueId.getOrElse(""),
        "left_coauthors"       -> clean(coauthors(a.workId, a.position, data).mkString("; ")),
        "right_coauthors"      -> clean(coauthors(b.workId, b.position, data).mkString("; ")),
        "left_affiliation"     -> clean(ma.affiliationRaw.getOrElse("")),
        "right_affiliation"    -> clean(mb.affiliationRaw.getOrElse("")),
        "left_work_title"      -> clean(wa.title),
        "right_work_title"     -> clean(wb.title),
        "shared_external_ids"  -> sh.result().mkString("; "),
        "evidence_text"        -> clean(evidence),
        "assistant_suggestion" -> sug,
        "assistant_rationale"  -> why,
        "human_label"          -> "",
        "human_reviewer"       -> "",
        "reviewed_on"          -> ""
      )
    )

  private def workRow(p: QueuePair, data: ErData): GoldRow =
    val wa                  = data.works(p.left)
    val wb                  = data.works(p.right)
    val da                  = doiOf(p.left, data)
    val db                  = doiOf(p.right, data)
    val aa                  = data.mentionsByWork.getOrElse(p.left, Nil).map(_.rawName)
    val ab                  = data.mentionsByWork.getOrElse(p.right, Nil).map(_.rawName)
    val sh                  = if da.isDefined && da == db then s"doi:${da.get}" else ""
    def ev(x: SideEvidence) = x
    val sa                  =
      SideEvidence(wa.title, None, wa.year, 0, data.groupKey(p.left), da, wa.title, Set.empty)
    val sb =
      SideEvidence(wb.title, None, wb.year, 0, data.groupKey(p.right), db, wb.title, Set.empty)
    val (sug, why) = Suggestion.work(sa, sb)
    val evidence   =
      s"Left: ${wa.source.wire} record, year ${wa.year}, DOI ${da.getOrElse("none")}, ${aa.size} authors, first author ${aa.headOption.getOrElse("none")}. Right: ${wb.source.wire} record, year ${wb.year}, DOI ${db.getOrElse("none")}, ${ab.size} authors, first author ${ab.headOption.getOrElse("none")}."
    GoldRow(
      Map(
        "pair_id"              -> GoldRow.pairId("work", p.left, p.right),
        "pair_kind"            -> "work",
        "left_record_id"       -> p.left,
        "right_record_id"      -> p.right,
        "left_source"          -> wa.source.wire,
        "right_source"         -> wb.source.wire,
        "left_name_or_title"   -> clean(wa.title),
        "right_name_or_title"  -> clean(wb.title),
        "left_year"            -> wa.year.toString,
        "right_year"           -> wb.year.toString,
        "left_venue"           -> wa.venueId.getOrElse(""),
        "right_venue"          -> wb.venueId.getOrElse(""),
        "left_coauthors"       -> clean(aa.mkString("; ")),
        "right_coauthors"      -> clean(ab.mkString("; ")),
        "left_work_title"      -> clean(wa.title),
        "right_work_title"     -> clean(wb.title),
        "shared_external_ids"  -> sh,
        "evidence_text"        -> clean(evidence),
        "assistant_suggestion" -> sug,
        "assistant_rationale"  -> why
      )
    )

  /** Seeded easy-negative work pairs: different groups, title Jaccard below 0.2. */
  private def easyWorkPairs(data: ErData, n: Int, seed: Long): List[QueuePair] =
    val ids = data.works.keys.toList.sorted(using IdOrder)
    if ids.size < 2 then Nil
    else
      val rnd   = new Random(seed ^ Strata.WEasy.hashCode.toLong)
      val seen  = scala.collection.mutable.LinkedHashSet.empty[(String, String)]
      var tries = 0
      while seen.size < n * 4 && tries < 200000 do
        tries += 1
        val a = ids(rnd.nextInt(ids.size))
        val b = ids(rnd.nextInt(ids.size))
        if a != b && data.groupKey(a) != data.groupKey(b) then
          val (l, r) = if IdOrder.compare(a, b) <= 0 then (a, b) else (b, a)
          if WorkPolicy.features(l, r, data).titleJaccard < 0.2 then seen += ((l, r))
      seen.toList.map((l, r) =>
        QueuePair(Strata.WEasy, "work", l, r, unitOf(data.groupKey(l), data.groupKey(r)), false)
      )

  /** Build the queue. `output` is the matcher output (used ONLY to choose near-threshold pairs and
    * the work pairs). No score, path, decision or stratum is written to any row. The human columns
    * are written empty.
    */
  def generate(
      data: ErData,
      output: scholarchain.er.cluster.ErOutput,
      s: ErSettings,
      seed: Long,
      date: String,
      codeVersion: String,
      sampleSha: String,
      sampleFiles: List[(String, String)],
      inputNames: List[String]
  ): QueueResult =
    val pairs =
      output.mention.flatMap(classifyMention(_, data, s)) ++ output.work.flatMap(
        classifyWork(_, data)
      )
    val easy      = easyWorkPairs(data, Strata.Targets.toMap.getOrElse(Strata.WEasy, 0), seed)
    val have      = pairs.filter(_.kind == "work").map(p => (p.left, p.right)).toSet
    val extras    = noDoiExtras(data, have)
    val available = (pairs ++ extras ++ easy).groupBy(_.stratum)
    val picked    = Strata.Targets.flatMap { (st, n) =>
      pick(available.getOrElse(st, Nil), n, seed, st)
    }
    val selected        = picked.distinctBy(p => (p.kind, p.left, p.right))
    val selectedOrdered = selected
    val rows            = selectedOrdered
      .sortBy(p => (p.kind, p.left, p.right))
      .map(p => if p.kind == "researcher" then researcherRow(p, data) else workRow(p, data))
    def entityType(st: String) = if st.startsWith("work_") then "work" else "researcher"
    val strataMeta             = ujson.Obj.from(Strata.Targets.map { (st, n) =>
      val av  = available.getOrElse(st, Nil)
      val sel = selectedOrdered.filter(_.stratum == st)
      st -> ujson.Obj(
        "entityType"     -> entityType(st),
        "target"         -> n,
        "availableRows"  -> av.size,
        "availableUnits" -> av.map(_.unit).distinct.size,
        "selectedRows"   -> sel.size,
        "selectedUnits"  -> sel.map(_.unit).distinct.size
      )
    })
    def groupRows(g: List[String]) = selectedOrdered.count(p => g.contains(p.stratum))
    // leak-safe split check: components of work groups over the selected rows (the same clustering
    // the evaluation split uses), so a work group never lands on both sides
    val comps = GroupClusters.components(selectedOrdered.map(groupsOf(_, data)))
    val sizes =
      selectedOrdered.map(p => comps(groupsOf(p, data)._1)).groupBy(identity).values.map(_.size)
    val largest = sizes.maxOption.getOrElse(0)
    val csvSha  = Hashing.sha256Hex(GoldFile.render(rows).getBytes("UTF-8"))
    val mdSha   = Hashing.sha256Hex(markdown(rows).getBytes("UTF-8"))
    val meta    = ujson.Obj(
      "queue"     -> QueueName,
      "replaces"  -> PreviousQueueName,
      "csvSha256" -> csvSha,
      "mdSha256"  -> mdSha,
      "seed"      -> ujson.Num(seed.toDouble),
      "splitSeed" -> ujson.Num(Splitter.Seed.toDouble),
      "splitClustering" -> "50/50, clustered by connected components of exact-identifier work groups over the labeled rows (unchanged from the first queue)",
      "splitCheck" -> ujson.Obj(
        "clusters"            -> sizes.size,
        "largestClusterRows"  -> largest,
        "largestClusterShare" -> (if rows.isEmpty then 0.0 else largest.toDouble / rows.size)
      ),
      "strataGroups" -> ujson.Obj(
        "anchoredPositivesHeldOut" -> ujson.Arr.from(Strata.AnchoredGroup.map(ujson.Str(_))),
        "hardCases"                -> ujson.Arr.from(Strata.HardGroup.map(ujson.Str(_))),
        "otherStandardAndControls" -> ujson.Arr.from(Strata.OtherGroup.map(ujson.Str(_)))
      ),
      "groupRows" -> ujson.Obj(
        "anchoredPositivesHeldOut" -> groupRows(Strata.AnchoredGroup),
        "hardCases"                -> groupRows(Strata.HardGroup),
        "otherStandardAndControls" -> groupRows(Strata.OtherGroup)
      ),
      "entityTypeCounts" -> ujson.Obj(
        "researcher" -> selectedOrdered.count(_.kind == "researcher"),
        "work"       -> selectedOrdered.count(_.kind == "work")
      ),
      "thinStrata" -> ujson.Arr.from(Strata.Targets.collect {
        case (st, n) if selectedOrdered.count(_.stratum == st) < n => ujson.Str(st)
      }),
      "heldOutNote" -> "Anchored positives (same ORCID iD on both sides; same exact work identifier) are reported separately and are not part of the standard hard-case measure.",
      "candidateFileNote" -> "Sample files that hold title-search or relation candidates are not links and are never used as a label or a feature; the sampling category used to build the second sample is likewise never a label or a feature.",
      "seedsNote"         -> "Row selection is deterministic for the seed.",
      "generatedOn"       -> date,
      "codeVersion"       -> codeVersion,
      "policyVersion"     -> s.policyVersion,
      "featureVersion"    -> FeatureVersion.Current,
      "inputSampleSha256" -> sampleSha,
      "inputSampleFiles"  -> ujson.Arr.from(
        sampleFiles.map((n, h) => ujson.Obj("name" -> n, "sha256" -> h))
      ),
      "inputRunDirs"   -> ujson.Arr.from(inputNames.map(ujson.Str(_))),
      "rows"           -> rows.size,
      "logicalUnits"   -> selected.map(p => p.kind + ":" + p.unit).distinct.size,
      "researcherRows" -> selected.count(_.kind == "researcher"),
      "workRows"       -> selected.count(_.kind == "work"),
      "strata"         -> strataMeta,
      "humanColumns" -> "human_label, human_reviewer and reviewed_on are written empty; only the human fills them",
      "note" -> "Matcher output was used only to choose near-threshold pairs; no matcher score, path, decision or stratum is written next to any pair."
    )
    QueueResult(rows, meta, selected, available)

  /** Read-only Markdown view: one side-by-side card per pair. */
  def markdown(rows: List[GoldRow]): String =
    def c(s: String) = s.replace("|", "\\|")
    val sb           = new StringBuilder
    sb ++= s"# Review queue v2 (generated view)\n\n"
    sb ++= s"This file is GENERATED from `$QueueName.csv` and is NOT evaluated. Put your labels in the CSV only: `human_label` (same / different / unsure), `human_reviewer`, `reviewed_on` (YYYY-MM-DD). Edits to this file are ignored and overwritten.\n\n"
    sb ++= s"Pairs: ${rows.size}\n\n"
    rows.foreach { r =>
      sb ++= s"## ${r.pairId} (${r.kind})\n\n| field | left | right |\n|---|---|---|\n"
      List(
        "record id"     -> ("left_record_id", "right_record_id"),
        "source"        -> ("left_source", "right_source"),
        "name or title" -> ("left_name_or_title", "right_name_or_title"),
        "ORCID"         -> ("left_orcid", "right_orcid"),
        "year"          -> ("left_year", "right_year"),
        "venue"         -> ("left_venue", "right_venue"),
        "coauthors"     -> ("left_coauthors", "right_coauthors"),
        "affiliation"   -> ("left_affiliation", "right_affiliation"),
        "work title"    -> ("left_work_title", "right_work_title")
      ).foreach { case (label, (l, rr)) => sb ++= s"| $label | ${c(r(l))} | ${c(r(rr))} |\n" }
      sb ++= s"\nShared external ids: ${c(r("shared_external_ids"))}\n\n"
      sb ++= s"Evidence: ${c(r("evidence_text"))}\n\n"
      sb ++= s"Assistant suggestion (advisory, not a label): **${r("assistant_suggestion")}** - ${c(r("assistant_rationale"))}\n\n"
      sb ++= "Your label goes in the CSV row with this pair_id.\n\n"
    }
    sb.toString
