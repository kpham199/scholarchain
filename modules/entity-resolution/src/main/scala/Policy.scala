package scholarchain.er.policy

import scala.collection.mutable
import scholarchain.core.*
import scholarchain.core.Ids.*
import scholarchain.er.features.*
import scholarchain.er.ids.ExactIds
import scholarchain.er.norm.*

/** Version label of the decision rules in this file (the numeric policy label is
  * `match.policyVersion` from configuration).
  */
object Rules:
  val Version = "er-rules-v1"

/** Which conflict reasons come from authoritative identifiers (ORCID, OpenAlex author id, exact-id
  * groups, DOIs) as opposed to a cluster-stage cannot-link between pairs that were rejected or
  * unresolved on their own.
  */
object ConflictKinds:
  def authoritative(reasons: List[String]): Boolean =
    reasons.exists(r =>
      r.startsWith("orcid_") || r.startsWith("openalex_author_") ||
        r.startsWith("exact_id_group_") || r.startsWith("different_dois_") ||
        r == "transitive_orcid_conflict" || r == "transitive_doi_conflict"
    )

/** A decision before provenance is attached. `left < right` by [[IdOrder]]. */
final case class Draft(
    kind: EntityKind,
    left: String,
    right: String,
    outcome: ResolutionOutcome,
    path: ResolutionPath,
    score: Option[Double],
    reasons: List[String],
    evidence: List[String],
    adjudication: Option[AdjudicationTrace] = None
):
  def key: (String, String) = (left, right)

/** Indexed input records. Built only from core records. A "work group" is a connected set of works
  * that share an exact identifier (DOI, arXiv, OpenAlex work id or Semantic Scholar id); its key is
  * the smallest member by [[IdOrder]].
  */
final case class ErData(
    works: Map[String, WorkRecord],
    mentionsByWork: Map[String, List[AuthorMention]],
    views: Map[String, MentionView],
    groupOf: Map[String, String],
    conflictGroups: Set[String],
    workIdGroups: List[ExactIdGroup],
    mentionIdGroups: List[ExactIdGroup],
    openAlexAuthor: Map[String, String]
):
  def groupKey(workId: String): String = groupOf.getOrElse(workId, workId)

  def sameGroup(a: String, b: String): Boolean =
    a == b || (groupOf.get(a).isDefined && groupOf.get(a) == groupOf.get(b))

  def groupMembers: Map[String, List[String]] =
    groupOf.groupMap(_._2)(_._1).view.mapValues(_.toList.sorted(using IdOrder)).toMap

  /** The author surnames of a work, in position order. */
  def authorSurnames(workId: String): List[String] =
    mentionsByWork.getOrElse(workId, Nil).map(m => Norm.parseName(m.rawName).surname)

  def firstAuthorSurname(workId: String): Option[String] =
    authorSurnames(workId).headOption.filter(_.nonEmpty)

object ErData:
  def build(
      workRecords: Seq[WorkRecord],
      mentions: Seq[AuthorMention],
      groups: Seq[ExactIdGroup]
  ): ErData =
    val works  = workRecords.map(w => w.workId.value -> w).toMap
    val byWork =
      mentions.groupBy(_.workId.value).view.mapValues(_.toList.sortBy(_.position)).toMap
    val views = (for
      (wid, ms) <- byWork.toList
      w         <- works.get(wid).toList
      m         <- ms
    yield
      val v = Features.view(m, w, ms)
      v.ref -> v
    ).toMap
    val workGroups    = groups.filter(_.members.headOption.exists(_.startsWith("work:"))).toList
    val mentionGroups = groups.filter(_.members.headOption.exists(_.startsWith("mref:"))).toList
    // union-find over work groups with an exact work scheme and at least two members
    val parent                  = mutable.Map.empty[String, String]
    def find(x: String): String =
      val p = parent.getOrElseUpdate(x, x)
      if p == x then x
      else
        val r = find(p)
        parent(x) = r
        r
    val exact = workGroups.filter(g => ExactIds.WorkSchemes(g.scheme) && g.members.size >= 2)
    exact.foreach { g =>
      val r = find(g.members.head)
      g.members.tail.foreach { m =>
        val rm = find(m)
        if rm != r then parent(rm) = r
      }
    }
    val comps   = parent.keys.toList.groupBy(find).values.toList
    val groupOf =
      comps.flatMap { c =>
        val key = c.min(using IdOrder)
        c.map(_ -> key)
      }.toMap
    val conflicts = exact.filter(_.conflict).flatMap(_.members).flatMap(groupOf.get).toSet
    val oa        = mentionGroups
      .filter(_.scheme == IdScheme.OpenAlexAuthor)
      .flatMap(g => g.members.map(_ -> g.value))
      .toMap
    ErData(works, byWork, views, groupOf, conflicts, workGroups, mentionGroups, oa)

/** Decision rules for pairs of author mentions (researcher identity). */
object ResearcherPolicy:
  private def order(a: MentionView, b: MentionView) =
    if IdOrder.compare(a.ref, b.ref) <= 0 then (a, b) else (b, a)

  def decide(x: MentionView, y: MentionView, data: ErData, s: ErSettings): Draft =
    val (a, b) = order(x, y)
    val f      = Features.pair(a, b)
    val sc     = Scorer.mention(f, s)
    val sameG  = data.sameGroup(a.workId, b.workId)
    val g      = data.groupOf.get(a.workId)
    def d(
        o: ResolutionOutcome,
        p: ResolutionPath,
        score: Option[Double],
        reasons: List[String],
        ev: List[String] = Nil
    )          = Draft(EntityKind.Mention, a.ref, b.ref, o, p, score, reasons, ev)
    val accept = s.autoAcceptThreshold
    val review = s.reviewThreshold
    val oaA    = data.openAlexAuthor.get(a.ref)
    val oaB    = data.openAlexAuthor.get(b.ref)
    if sameG && g.exists(data.conflictGroups) then
      d(
        ResolutionOutcome.Conflict,
        ResolutionPath.ExactId,
        None,
        List("exact_id_group_conflict"),
        List(s"workgroup:${g.get}")
      )
    else
      f.orcidRelation match
        case OrcidRelation.BothEqual =>
          val ev = List(s"exactid:orcid:${a.orcid.get}")
          if f.sameWork && !f.samePosition then
            d(
              ResolutionOutcome.Conflict,
              ResolutionPath.ExactId,
              None,
              List("orcid_equal_same_work_different_position"),
              ev
            )
          else if f.nameCompatible then
            d(ResolutionOutcome.Accepted, ResolutionPath.ExactId, None, List("orcid_equal"), ev)
          else
            d(
              ResolutionOutcome.Conflict,
              ResolutionPath.ExactId,
              None,
              List("orcid_equal_name_mismatch"),
              ev
            )
        case OrcidRelation.BothDiffer =>
          val ev      = List(s"orcid:${a.orcid.get}", s"orcid:${b.orcid.get}")
          val aligned = sameG && f.samePosition && f.nameCompatible
          val strong  = aligned || (f.nameCompatible && sc >= accept)
          if strong then
            d(
              ResolutionOutcome.Conflict,
              ResolutionPath.ExactId,
              None,
              List("orcid_differs_strong_evidence"),
              ev
            )
          else
            d(ResolutionOutcome.Rejected, ResolutionPath.ExactId, None, List("orcid_differs"), ev)
        case _ =>
          if oaA.isDefined && oaA == oaB then
            val ev = List(s"exactid:openalex_author:${oaA.get}")
            if f.nameCompatible then
              d(
                ResolutionOutcome.Accepted,
                ResolutionPath.ExactId,
                None,
                List("openalex_author_equal"),
                ev
              )
            else
              d(
                ResolutionOutcome.Conflict,
                ResolutionPath.ExactId,
                None,
                List("openalex_author_name_incompatible"),
                ev
              )
          else if f.homonymDiffer then
            d(
              ResolutionOutcome.Rejected,
              ResolutionPath.DeterministicBibliographic,
              None,
              List("dblp_homonym_differs")
            )
          else if sameG then
            val gk = g.getOrElse(a.workId)
            if f.sameWork then
              d(
                ResolutionOutcome.Rejected,
                ResolutionPath.DeterministicBibliographic,
                None,
                List("same_work_different_position")
              )
            // ASSUMPTION: author positions are aligned across the sources of one work group, so a
            // different position means a different person. This is certain only while the sources
            // list the same authors in the same order; it is brittle when sources list different
            // author counts (some groups in the sample do), and then it can wrongly reject a same pair.
            else if !f.samePosition then
              d(
                ResolutionOutcome.Rejected,
                ResolutionPath.DeterministicBibliographic,
                None,
                List("same_group_different_position"),
                List(s"workgroup:$gk")
              )
            else if f.nameCompatible then
              d(
                ResolutionOutcome.Accepted,
                ResolutionPath.DeterministicBibliographic,
                None,
                List("aligned_position_name_compatible"),
                List(s"slot:$gk#${a.position}")
              )
            else
              d(
                ResolutionOutcome.Unresolved,
                ResolutionPath.DeterministicBibliographic,
                None,
                List("aligned_slot_name_mismatch"),
                List(s"slot:$gk#${a.position}")
              )
          else if !f.nameCompatible then
            d(
              ResolutionOutcome.Rejected,
              ResolutionPath.Probabilistic,
              Some(sc),
              List("name_incompatible")
            )
          else if sc >= accept then
            d(
              ResolutionOutcome.Accepted,
              ResolutionPath.Probabilistic,
              Some(sc),
              List("score_at_or_above_accept")
            )
          else if sc < review then
            d(
              ResolutionOutcome.Rejected,
              ResolutionPath.Probabilistic,
              Some(sc),
              List("score_below_review")
            )
          else
            d(
              ResolutionOutcome.Unresolved,
              ResolutionPath.Probabilistic,
              Some(sc),
              List("score_in_review_band")
            )

/** Decision rules for pairs of works. */
object WorkPolicy:
  def features(a: String, b: String, data: ErData): Scorer.WorkFeatures =
    val wa = data.works(a)
    val wb = data.works(b)
    val sa = data.authorSurnames(a).filter(_.nonEmpty).toSet
    val sb = data.authorSurnames(b).filter(_.nonEmpty).toSet
    Scorer.WorkFeatures(
      titleJaccard = Norm.jaccard(Norm.titleTokens(wa.title), Norm.titleTokens(wb.title)),
      yearDelta = math.abs(wa.year - wb.year),
      firstAuthorEqual =
        for x <- data.firstAuthorSurname(a); y <- data.firstAuthorSurname(b) yield x == y,
      authorOverlap = if sa.isEmpty || sb.isEmpty then None else Some(Norm.jaccard(sa, sb))
    )

  def decide(x: String, y: String, data: ErData, s: ErSettings): Draft =
    val (a, b) = if IdOrder.compare(x, y) <= 0 then (x, y) else (y, x)
    val wa     = data.works(a)
    val wb     = data.works(b)
    val f      = features(a, b, data)
    val sc     = Scorer.work(f, s)
    def d(
        o: ResolutionOutcome,
        p: ResolutionPath,
        score: Option[Double],
        reasons: List[String],
        ev: List[String] = Nil
    )      = Draft(EntityKind.Work, a, b, o, p, score, reasons, ev)
    val gA = data.groupOf.get(a)
    if gA.isDefined && gA == data.groupOf.get(b) then
      val shared = data.workIdGroups
        .filter(g =>
          ExactIds.WorkSchemes(g.scheme) && g.members.contains(a) && g.members.contains(b)
        )
        .map(g => s"exactid:${g.scheme.wire}:${g.value}")
        .distinct
      val ev = if shared.isEmpty then List(s"workgroup:${gA.get}") else shared
      if data.conflictGroups(gA.get) then
        d(
          ResolutionOutcome.Conflict,
          ResolutionPath.ExactId,
          None,
          List("exact_id_group_conflict"),
          ev
        )
      else if f.yearDelta > s.work.maxDoiGroupYearDelta then
        d(
          ResolutionOutcome.Conflict,
          ResolutionPath.ExactId,
          None,
          List("exact_id_group_year_gap"),
          ev
        )
      else
        d(
          ResolutionOutcome.Accepted,
          ResolutionPath.ExactId,
          None,
          List("shared_exact_identifier"),
          ev
        )
    else
      val titleEq = Norm.titleKey(wa.title) == Norm.titleKey(wb.title)
      val dA      = wa.doi.flatMap(ExactIds.doi)
      val dB      = wb.doi.flatMap(ExactIds.doi)
      val firstEq = f.firstAuthorEqual.contains(true)
      if dA.isDefined && dB.isDefined && dA != dB then
        val strong = (titleEq || f.titleJaccard >= 0.8) && f.yearDelta == 0 && firstEq
        val ev     = List(s"doi:${dA.get}", s"doi:${dB.get}")
        if strong then
          d(
            ResolutionOutcome.Conflict,
            ResolutionPath.ExactId,
            None,
            List("different_dois_strong_bibliographic_agreement"),
            ev
          )
        else d(ResolutionOutcome.Rejected, ResolutionPath.ExactId, None, List("different_dois"), ev)
      else if titleEq && f.yearDelta == 0 && firstEq then
        d(
          ResolutionOutcome.Accepted,
          ResolutionPath.DeterministicBibliographic,
          None,
          List("title_year_first_author_equal")
        )
      else if sc >= s.work.autoAcceptThreshold then
        d(
          ResolutionOutcome.Accepted,
          ResolutionPath.Probabilistic,
          Some(sc),
          List("score_at_or_above_accept")
        )
      else if sc < s.work.reviewThreshold then
        d(
          ResolutionOutcome.Rejected,
          ResolutionPath.Probabilistic,
          Some(sc),
          List("score_below_review")
        )
      else
        d(
          ResolutionOutcome.Unresolved,
          ResolutionPath.Probabilistic,
          Some(sc),
          List("score_in_review_band")
        )

/** Candidate pair generation that is not already given by the Phase 4 `MatchCandidate` rows. */
object Candidates:
  /** Max members of one group for which all pairs are generated. */
  val MaxGroupPairs = 200

  private def canon(a: String, b: String) = if IdOrder.compare(a, b) <= 0 then (a, b) else (b, a)

  /** Mention pairs: the given candidates, plus aligned slots of works in one group, plus members of
    * ORCID and OpenAlex-author groups. Pairs with an unknown mention are dropped. Sorted.
    */
  def mentionPairs(given0: Seq[(String, String)], data: ErData): List[(String, String)] =
    val out = mutable.Set.empty[(String, String)]
    given0.foreach((a, b) => if a != b then out += canon(a, b))
    data.groupMembers.values.filter(_.size <= MaxGroupPairs).foreach { ws =>
      for
        (w1, i) <- ws.zipWithIndex
        w2      <- ws.drop(i + 1)
        m1      <- data.mentionsByWork.getOrElse(w1, Nil)
        m2      <- data.mentionsByWork.getOrElse(w2, Nil)
        if m1.position == m2.position
      do
        val r1 = Features.view(m1, data.works(w1), data.mentionsByWork(w1)).ref
        val r2 = Features.view(m2, data.works(w2), data.mentionsByWork(w2)).ref
        out += canon(r1, r2)
    }
    data.mentionIdGroups
      .filter(g =>
        (g.scheme == IdScheme.Orcid || g.scheme == IdScheme.OpenAlexAuthor) &&
          g.members.size <= MaxGroupPairs
      )
      .foreach { g =>
        for
          (m1, i) <- g.members.zipWithIndex
          m2      <- g.members.drop(i + 1)
        do out += canon(m1, m2)
      }
    out.toList
      .filter((a, b) => data.views.contains(a) && data.views.contains(b))
      .sorted(using
        Ordering.Tuple2(IdOrder, IdOrder)
      )

  /** Work pairs: all pairs inside a work group, pairs with equal normalized titles, and pairs that
    * share at least two rare title tokens with Jaccard of at least 0.5. Sorted.
    */
  def workPairs(data: ErData): List[(String, String)] =
    val out = mutable.Set.empty[(String, String)]
    data.groupMembers.values.filter(_.size <= MaxGroupPairs).foreach { ws =>
      for
        (w1, i) <- ws.zipWithIndex
        w2      <- ws.drop(i + 1)
      do out += canon(w1, w2)
    }
    val ids      = data.works.keys.toList.sorted(using IdOrder)
    val tokens   = ids.map(i => i -> Norm.titleTokens(data.works(i).title)).toMap
    val keys     = ids.map(i => i -> Norm.titleKey(data.works(i).title)).toMap
    val postings = mutable.Map.empty[String, mutable.ListBuffer[String]]
    ids.foreach(i =>
      tokens(i)
        .filter(_.length >= 4)
        .foreach(t => postings.getOrElseUpdate(t, mutable.ListBuffer.empty) += i)
    )
    val shared = mutable.Map.empty[(String, String), Int]
    postings.values.filter(p => p.size >= 2 && p.size <= 40).foreach { p =>
      val l = p.toList
      for
        (w1, i) <- l.zipWithIndex
        w2      <- l.drop(i + 1)
      do shared.update(canon(w1, w2), shared.getOrElse(canon(w1, w2), 0) + 1)
    }
    shared.foreach { case ((a, b), n) =>
      if n >= 2 && Norm.jaccard(tokens(a), tokens(b)) >= 0.5 then out += ((a, b))
    }
    val byKey = ids.filter(i => keys(i).nonEmpty).groupBy(keys)
    byKey.values.filter(l => l.size >= 2 && l.size <= 40).foreach { l =>
      for
        (w1, i) <- l.zipWithIndex
        w2      <- l.drop(i + 1)
      do out += canon(w1, w2)
    }
    out.toList.sorted(using Ordering.Tuple2(IdOrder, IdOrder))
