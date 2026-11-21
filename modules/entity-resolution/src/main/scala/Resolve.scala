package scholarchain.er.cluster

import scala.collection.mutable
import scholarchain.core.*
import scholarchain.core.Ids.*
import scholarchain.er.adjudication.*
import scholarchain.er.features.FeatureVersion
import scholarchain.er.policy.*

/** One resolved cluster before provenance is attached. `members` ascending by [[IdOrder]]. */
final case class ClusterOut(kind: EntityKind, resolvedId: String, members: List[String])

object Clusters:
  private val PairOrd = Ordering.Tuple2(IdOrder, IdOrder)

  private def canon(a: String, b: String) = if IdOrder.compare(a, b) <= 0 then (a, b) else (b, a)

  /** Connected components (union-find) over `edges`; members and components sorted by [[IdOrder]].
    */
  def components(nodes: List[String], edges: List[(String, String)]): List[List[String]] =
    val parent                  = mutable.Map.from(nodes.map(n => n -> n))
    def find(x: String): String =
      val p = parent.getOrElse(x, x)
      if p == x then x
      else
        val r = find(p)
        parent(x) = r
        r
    edges.foreach { (a, b) =>
      if parent.contains(a) && parent.contains(b) then
        val ra = find(a)
        val rb = find(b)
        if ra != rb then parent(rb) = ra
    }
    nodes
      .groupBy(find)
      .values
      .map(_.sorted(using IdOrder))
      .toList
      .sortBy(_.head)(using IdOrder)

  /** Clusters are formed from ACCEPTED edges only. A component is a "conflicted component" when it
    * transitively joins a pair that has a rejected or conflict decision, or when `extraViolations`
    * (for example two distinct ORCID iDs) says so. A conflicted component is NOT merged: its
    * members become singletons and each violating pair gets a `conflict` decision with reason
    * `transitive_cannot_link` (a missing decision is added). Nothing is merged silently.
    */
  def form(
      kind: EntityKind,
      nodes: List[String],
      drafts: List[Draft],
      violations: List[String] => List[((String, String), String)],
      idOf: List[String] => String,
      uniqueOf: List[String] => String
  ): (List[ClusterOut], List[Draft]) =
    val accepted = drafts.filter(_.outcome == ResolutionOutcome.Accepted).map(_.key)
    val comps    = components(nodes, accepted)
    val compOf   = comps.zipWithIndex.flatMap((c, i) => c.map(_ -> i)).toMap
    val cannot   = drafts.filter(d =>
      d.outcome == ResolutionOutcome.Rejected || d.outcome == ResolutionOutcome.Conflict
    )
    val viol = mutable.Map.empty[(String, String), String]
    comps.zipWithIndex.foreach { (c, i) =>
      cannot
        .filter(d => compOf.get(d.left).contains(i) && compOf.get(d.right).contains(i))
        .foreach(d => viol((d.left, d.right)) = "transitive_cannot_link")
      violations(c).foreach((k, code) => viol.getOrElseUpdate(k, code))
    }
    val badComps = comps.zipWithIndex.collect {
      case (c, i)
          if viol.keys.exists((l, r) => compOf.get(l).contains(i) && compOf.get(r).contains(i)) =>
        i
    }.toSet
    val byKey   = drafts.map(d => d.key -> d).toMap
    val updated = viol.toList.sortBy(_._1)(using PairOrd).map { case (k, code) =>
      byKey.get(k) match
        case Some(d) =>
          val base =
            if d.path == ResolutionPath.LlmAdjudicated then
              d.copy(path = ResolutionPath.Probabilistic, adjudication = None)
            else d
          base.copy(
            outcome = ResolutionOutcome.Conflict,
            // the ORIGINAL outcome stays visible as a reason code
            reasons = (base.reasons :+ code :+ s"original_outcome_${d.outcome.wire}").distinct
          )
        case None =>
          Draft(
            kind,
            k._1,
            k._2,
            ResolutionOutcome.Conflict,
            ResolutionPath.ExactId,
            None,
            List(code),
            Nil
          )
    }
    val updKeys   = updated.map(_.key).toSet
    val allDrafts =
      (drafts.filterNot(d => updKeys(d.key)) ++ updated).sortBy(_.key)(using PairOrd)
    val clustersRaw = comps.zipWithIndex.flatMap { (c, i) =>
      if badComps(i) then c.map(m => List(m)) else List(c)
    }
    val ids = clustersRaw.map(c => c -> idOf(c))
    val dup = ids.groupBy(_._2).filter(_._2.size > 1).keySet
    val out = ids.map { (c, id) =>
      ClusterOut(kind, if dup(id) then uniqueOf(c) else id, c)
    }
    (out.sortBy(_.members.head)(using IdOrder), allDrafts)

  /** Researcher clusters. Id: `rid:orcid:` when all members with an ORCID share one, else
    * [[ResearcherId.fromCluster]] of the smallest member mention ref. Two different ORCID iDs in
    * one component make it a conflicted component.
    */
  def mentionClusters(data: ErData, drafts: List[Draft]): (List[ClusterOut], List[Draft]) =
    val orcid = (m: String) => data.views.get(m).flatMap(_.orcid)
    def violations(c: List[String]): List[((String, String), String)] =
      val reps = c
        .flatMap(m => orcid(m).map(_ -> m))
        .groupBy(_._1)
        .toList
        .sortBy(_._1)
        .map(_._2.map(_._2).min(using IdOrder))
      reps.zip(reps.drop(1)).map((a, b) => canon(a, b) -> "transitive_orcid_conflict")
    def idOf(c: List[String]): String =
      val os = c.flatMap(orcid).distinct
      os match
        case List(o) => ResearcherId.fromOrcid(o).toOption.map(_.value).getOrElse(fromAnchor(c))
        case _       => fromAnchor(c)
    def fromAnchor(c: List[String]): String =
      ResearcherId.fromCluster(MentionRef.parse(c.min(using IdOrder)).toOption.get).value
    form(
      EntityKind.Mention,
      data.views.keys.toList.sorted(using IdOrder),
      drafts,
      violations,
      idOf,
      fromAnchor
    )

  /** Work clusters. Id: [[WorkId.fromDoi]] when the cluster has exactly one DOI, else
    * [[WorkId.fromContent]] of the smallest member; two DOIs in one component make it a conflicted
    * component. A singleton keeps its own source work id.
    */
  def workClusters(data: ErData, drafts: List[Draft]): (List[ClusterOut], List[Draft]) =
    def doi(w: String) = data.works.get(w).flatMap(_.doi).flatMap(scholarchain.er.ids.ExactIds.doi)
    def violations(c: List[String]): List[((String, String), String)] =
      val reps = c
        .flatMap(w => doi(w).map(_ -> w))
        .groupBy(_._1)
        .toList
        .sortBy(_._1)
        .map(_._2.map(_._2).min(using IdOrder))
      reps.zip(reps.drop(1)).map((a, b) => canon(a, b) -> "transitive_doi_conflict")
    def idOf(c: List[String]): String =
      if c.size == 1 then c.head
      else
        val ds = c.flatMap(doi).distinct
        ds match
          case List(d) => WorkId.fromDoi(d).toOption.map(_.value).getOrElse(content(c))
          case _       => content(c)
    def content(c: List[String]): String =
      val w     = data.works(c.min(using IdOrder))
      val first =
        data.mentionsByWork.getOrElse(w.workId.value, Nil).headOption.map(_.rawName).getOrElse("")
      WorkId.fromContent(w.title, w.year, first).value
    form(
      EntityKind.Work,
      data.works.keys.toList.sorted(using IdOrder),
      drafts,
      violations,
      idOf,
      _.min(using IdOrder)
    )

/** Full output of one resolution run. */
final case class ErOutput(
    mention: List[Draft],
    work: List[Draft],
    mentionClusters: List[ClusterOut],
    workClusters: List[ClusterOut],
    mentionAdjudication: Option[AdjudicationReport],
    workAdjudication: Option[AdjudicationReport]
)

object Resolver:
  /** Decide every candidate pair (researcher pairs from the Phase 4 candidates plus aligned and
    * exact-ID pairs, work pairs from [[Candidates.workPairs]]), adjudicate the bounded band when a
    * stage is given, then form clusters from accepted edges.
    */
  def run(
      data: ErData,
      candidatePairs: Seq[(String, String)],
      s: ErSettings,
      stage: Option[AdjudicationStage]
  ): ErOutput =
    val mPairs = Candidates.mentionPairs(candidatePairs, data)
    val m0 = mPairs.map((a, b) => ResearcherPolicy.decide(data.views(a), data.views(b), data, s))
    val wPairs   = Candidates.workPairs(data)
    val w0       = wPairs.map((a, b) => WorkPolicy.decide(a, b, data, s))
    val (m1, mr) = stage match
      case Some(st) => val (x, r) = Adjudication(m0, data, s, st); (x, Some(r))
      case None     => (m0, None)
    val (w1, wr) = stage match
      case Some(st) =>
        val (x, r) = Adjudication(w0, data, s, st)
        (x, Some(r))
      case None => (w0, None)
    val (mc, m2) = Clusters.mentionClusters(data, m1)
    val (wc, w2) = Clusters.workClusters(data, w1)
    ErOutput(m2, w2, mc, wc, mr, wr)

object Decisions:
  private def tok(s: String) = s.replaceAll("\\s+", "_")

  def toDecision(d: Draft, prov: Provenance, s: ErSettings): ResolutionDecision =
    val r = ResolutionDecision(
      ResolutionDecision.SchemaVersion,
      d.kind,
      d.left,
      d.right,
      d.outcome,
      d.path,
      d.score,
      s.policyVersion,
      FeatureVersion.Current,
      d.evidence.map(tok).distinct,
      d.reasons.distinct,
      d.adjudication,
      prov
    )
    import Validation.*
    r.validated.fold(es => throw new ContractViolation(es), identity)

  def toCluster(c: ClusterOut, prov: Provenance, s: ErSettings): ResolvedCluster =
    import Validation.*
    ResolvedCluster(
      ResolvedCluster.SchemaVersion,
      c.kind,
      c.resolvedId,
      c.members,
      s.policyVersion,
      prov
    ).validated
      .fold(es => throw new ContractViolation(es), identity)
