package scholarchain.rag

import scala.collection.mutable
import scholarchain.core.*
import scholarchain.core.GraphIds.PathId
import scholarchain.core.Ids.ResearcherId
import scholarchain.storage.QueryTemplate

/** Facts and gaps produced by one stage. */
final case class Collected(facts: List[Fact], gaps: List[Gap]):
  def ++(o: Collected): Collected = Collected(facts ++ o.facts, gaps ++ o.gaps)

object Collected:
  val empty: Collected                    = Collected(Nil, Nil)
  def gap(code: String, detail: String)   = Collected(Nil, List(Gap(code, detail)))
  def all(cs: List[Collected]): Collected = cs.foldLeft(empty)(_ ++ _)

/** Graph reads shared by the analysis agents. Every vertex must come from the graph run of the
  * request (`loadRunId`), otherwise it is refused as stale.
  */
final class GraphLookups(val graph: BoundedGraph, val run: GraphRunContext, val limits: RagLimits):
  def researcher(rid: String): Either[String, (NodeView, String)] =
    graph.read(QueryTemplate.ResearcherById, Map("researcherId" -> rid)).flatMap { r =>
      r.rows match
        case Nil      => Left(s"no vertex $rid in the loaded graph")
        case row :: _ =>
          GraphDecode.node(row, "researcher").flatMap { n =>
            if n.id != rid then Left(s"graph returned ${n.id} for $rid")
            else if !n.str("loadRunId").contains(run.runId.value) then
              Left(s"vertex $rid is not from graph run ${run.runId.value} (stale or foreign load)")
            else Right((n, r.step))
          }
    }

  /** Coauthor rows of `rid` in `window`, ordered by joint publications (desc), then coauthor ID. */
  def coauthors(rid: String, window: String): Either[String, (List[CoauthorRow], Boolean, String)] =
    graph
      .read(QueryTemplate.CoauthorsInWindow, Map("researcherId" -> rid, "window" -> window))
      .map { r =>
        val rows = r.rows.flatMap(GraphDecode.coauthor(_).toOption).filter(_.window == window)
        val bad  = r.rows.size - rows.size
        (
          rows.sortBy(c => (-c.joint, c.coauthorId))(using Ordering.Tuple2(Ordering.Long, IdOrder)),
          r.truncated || bad > 0,
          r.step
        )
      }

  def work(workId: String): Collected =
    graph.read(QueryTemplate.WorkById, Map("workId" -> workId)) match
      case Left(e)  => Collected.gap("work_unavailable", s"$workId: $e")
      case Right(r) =>
        r.rows.headOption.map(GraphDecode.node(_, "work")) match
          case Some(Right(n)) if n.id == workId =>
            val year = n.props.get("year").flatMap(GraphDecode.long).map(_.toString)
            Collected(
              List(
                Fact(
                  ClaimType.Publication,
                  workId,
                  "title",
                  n.str("title"),
                  None,
                  List(workId),
                  r.step,
                  1,
                  "work title as stored (untrusted text)"
                ),
                Fact(
                  ClaimType.Publication,
                  workId,
                  "year",
                  year,
                  None,
                  List(workId),
                  r.step,
                  1,
                  "publication year"
                )
              ),
              Nil
            )
          case _ => Collected.gap("work_unavailable", s"$workId: no such work vertex")

/** CollaborationMetricsAgent: exact stored Spark metrics of one researcher in one window, with the
  * metric version and the graph run ID in every fact's note. A metric the graph does not store for
  * the window is a fact with value `null` ("not stored"), never a guess.
  */
final class CollaborationMetricsAgent(lk: GraphLookups):
  private def tpeOf(m: MetricDef): ClaimType =
    if m.attribute.startsWith("component") then ClaimType.Component
    // the bridge-importance measures, exactly the metric-glossary "bridge importance" group
    else if MetricDefs.bridgeMeasures.contains(m) then ClaimType.Bridge
    else if m.attribute.startsWith("communit") || m.attribute.contains("communit") then
      ClaimType.Community
    else ClaimType.Metric

  def metrics(rid: String, window: String, defs: List[MetricDef], priority: Int): Collected =
    lk.researcher(rid) match
      case Left(e)          => Collected.gap("metrics_unavailable", e)
      case Right((n, step)) =>
        Collected.all(defs.map { m =>
          GraphDecode.metric(n, m, window) match
            case Left(e)  => Collected.gap("metric_malformed", s"$rid: $e")
            case Right(v) =>
              val ids = v.toList
                .filter(_ => m.tpe == MetricType.IdV || m.tpe == MetricType.IdListV)
                .flatMap(_.split(","))
                .toList
              Collected(
                List(
                  Fact(
                    tpeOf(m),
                    rid,
                    m.attribute,
                    v,
                    Some(window),
                    (rid :: ids).distinct,
                    step,
                    priority,
                    s"${m.label}${
                        if v.isEmpty then "; not stored for this window" else ""
                      }; metricVersion=${lk.run.metricVersion}; graphRunId=${lk.run.runId.value}"
                  )
                ),
                Nil
              )
        })

  /** Max team size plus the works that reach it (titles and years, at most `maxWorksPerItem`). */
  def maxTeam(rid: String, window: String): Collected =
    val c = metrics(
      rid,
      window,
      List(
        MetricDefs.MaxTeamSize,
        MetricDefs.MaxTeamSizeWorks,
        MetricDefs.MeanTeamSize,
        MetricDefs.Publications
      ),
      0
    )
    val works = c.facts
      .find(_.attribute == MetricDefs.MaxTeamSizeWorks.attribute)
      .flatMap(_.value)
      .toList
      .flatMap(_.split(","))
    val cut = works.drop(lk.limits.maxWorksPerItem)
    c ++ Collected.all(works.take(lk.limits.maxWorksPerItem).map(lk.work)) ++
      (if cut.nonEmpty then Collected.gap("works_cap", s"${cut.size} more max-team works not read")
       else Collected.empty)

/** PathFinderAgent: bounded breadth-first search over `CoauthorsInWindow` (a parameterized
  * template; rag sends no query text). Bounds: `maxPathDepth` hops, `maxNodeExpansions` reads, the
  * request deadline, at most `maxPaths` shortest paths. A search cut by any bound, or by a coauthor
  * list at the row limit, is INCOMPLETE: it yields no negative fact, only a gap.
  */
final class PathFinderAgent(lk: GraphLookups):
  final case class Search(
      paths: List[List[(String, CoauthorRow)]],
      complete: Boolean,
      exhausted: Boolean,
      reasons: List[String],
      lastStep: String
  )

  def search(src: String, dst: String, window: String): Search =
    val parents  = mutable.Map.empty[String, List[(String, CoauthorRow)]]
    val dist     = mutable.Map(src -> 0)
    var frontier = List(src)
    var depth    = 0
    var reads    = 0
    var lastStep = ""
    val reasons  = mutable.LinkedHashSet.empty[String]
    while depth < lk.limits.maxPathDepth && frontier.nonEmpty && !dist.contains(
        dst
      ) && reasons.isEmpty
    do
      val next = mutable.LinkedHashSet.empty[String]
      frontier.sorted(using IdOrder).foreach { u =>
        if reasons.isEmpty then
          if reads >= lk.limits.maxNodeExpansions then
            reasons += s"node expansion bound ${lk.limits.maxNodeExpansions} reached"
          else if lk.graph.deadlinePassed then reasons += "graph deadline exceeded"
          else
            reads += 1
            lk.coauthors(u, window) match
              case Left(e)                        => reasons += e
              case Right((rows, truncated, step)) =>
                lastStep = step
                if truncated then reasons += s"coauthor list of $u reached the row limit"
                rows.foreach { r =>
                  val v = r.coauthorId
                  dist.get(v) match
                    case None =>
                      dist(v) = depth + 1
                      parents(v) = List((u, r))
                      next += v
                    case Some(d) if d == depth + 1 => parents(v) = parents(v) :+ ((u, r))
                    case _                         => ()
                }
      }
      frontier = next.toList
      depth += 1
    def back(v: String): List[List[(String, CoauthorRow)]] =
      if v == src then List(Nil)
      else parents.getOrElse(v, Nil).flatMap((u, r) => back(u).map(_ :+ ((v, r))))
    val paths =
      if dist.contains(dst) then
        back(dst).sortBy(_.map(_._1).mkString(">")).take(lk.limits.maxPaths)
      else Nil
    Search(paths, reasons.isEmpty, frontier.isEmpty, reasons.toList, lastStep)

  def shortest(src: String, dst: String, window: String): Collected =
    val s     = search(src, dst, window)
    val found = s.paths.zipWithIndex.map { (p, k) =>
      val nodes = src :: p.map(_._1)
      val hops  = p.zip(nodes).map { case ((v, r), u) =>
        Fact(
          ClaimType.Coauthor,
          List(u, v).sorted(using IdOrder),
          "joint_publications",
          Some(r.joint.toString),
          Some(window),
          (r.edgeId :: List(u, v) ++ r.works).distinct,
          lk.graph.log
            .find(l =>
              l.templateId == GraphTemplateIds.of(QueryTemplate.CoauthorsInWindow) &&
                l.params.get("researcherId").contains(u) && l.params.get("window").contains(window)
            )
            .map(_.step)
            .getOrElse(s.lastStep),
          Nil,
          1,
          s"coauthorship edge ${r.edgeId}; years ${r.first.getOrElse("?")}-${r.last.getOrElse("?")}"
        )
      }
      // no `.get`: a node that is not a researcher ID yields no path ID, never an exception
      val rids = nodes.flatMap(n => ResearcherId.parse(n).toOption)
      val pid  =
        if rids.size != nodes.size then Nil
        else PathId.of(rids).toOption.map(_.value).toList
      val attr = if k == 0 then "shortest_path" else s"shortest_path_alternative_${k + 1}"
      val path = Fact.derived(
        ClaimType.Path,
        List(src, dst),
        attr,
        Some(nodes.mkString(">")),
        Some(window),
        hops,
        0,
        s"${p.size} hops; path ${pid.mkString}; bounded breadth-first search, depth limit ${lk.limits.maxPathDepth}"
      )
      val length = Fact.derived(
        ClaimType.Path,
        List(src, dst),
        if k == 0 then "path_length" else s"path_length_alternative_${k + 1}",
        Some(p.size.toString),
        Some(window),
        hops,
        0,
        "number of hops"
      )
      val works = p.flatMap(_._2.works.take(lk.limits.maxWorksPerItem)).distinct.map(lk.work)
      Collected(
        hops ++ List(path.copy(refs = (pid ++ path.refs).distinct), length),
        Nil
      ) ++ Collected.all(works)
    }
    if found.nonEmpty then
      val c = Collected.all(found)
      c ++ Collected(
        List(
          Fact.derived(
            ClaimType.Path,
            List(src, dst),
            "path_exists",
            Some("true"),
            Some(window),
            c.facts.filter(_.attribute == "shortest_path"),
            0,
            "a path was found"
          )
        ),
        Nil
      )
    else if !s.complete then
      Collected.gap(
        "path_search_incomplete",
        s"no path found, but the search was cut: ${s.reasons.mkString("; ")}; absence of a path is NOT established"
      )
    else
      val attr =
        if s.exhausted then "path_exists" else s"path_within_depth_${lk.limits.maxPathDepth}"
      Collected(
        List(
          Fact(
            ClaimType.Path,
            List(src, dst).sorted(using IdOrder),
            attr,
            Some("false"),
            Some(window),
            List(src, dst),
            s.lastStep,
            Nil,
            0,
            if s.exhausted then
              "the reachable set of the source was exhausted without reaching the target"
            else
              s"no path of at most ${lk.limits.maxPathDepth} hops (complete bounded breadth-first search)"
          )
        ),
        Nil
      )

/** CommunityAnalystAgent: community membership and size, bridge measures, and the communities of
  * the researcher's coauthors (at most `maxNeighbourReads`). Keeps direct degree (breadth) apart
  * from bridge importance (participation coefficient, cross-community degree).
  */
final class CommunityAnalystAgent(lk: GraphLookups, metrics: CollaborationMetricsAgent):
  val communityDefs = List(
    MetricDefs.Community,
    MetricDefs.CommunitySize,
    MetricDefs.CrossCommunityDegree,
    MetricDefs.NeighbourCommunities,
    MetricDefs.Participation,
    MetricDefs.IsBridge,
    MetricDefs.DistinctCoauthors,
    MetricDefs.CommunitiesConverged
  )

  def analyse(rid: String, window: String): Collected =
    val own    = metrics.metrics(rid, window, communityDefs, 0)
    val ownCom = own.facts.find(_.attribute == MetricDefs.Community.attribute)
    lk.coauthors(rid, window) match
      case Left(e)                     => own ++ Collected.gap("coauthors_unavailable", e)
      case Right((rows, truncated, _)) =>
        val read  = rows.take(lk.limits.maxNeighbourReads)
        val neigh = Collected.all(
          read.map(r => metrics.metrics(r.coauthorId, window, List(MetricDefs.Community), 2))
        )
        val comFacts = neigh.facts.filter(_.attribute == MetricDefs.Community.attribute)
        val others   = comFacts.filter(f => f.value.isDefined && f.value != ownCom.flatMap(_.value))
        val partial  = truncated || rows.size > read.size
        val derived  = ownCom.filter(_.value.isDefined).toList.flatMap { oc =>
          List(
            Fact.derived(
              ClaimType.Community,
              List(rid),
              "cross_community_coauthors_observed",
              Some(others.size.toString),
              Some(window),
              oc :: comFacts,
              1,
              s"coauthors read: ${read.size}${
                  if partial then " (list cut by a bound; may be incomplete)" else ""
                }"
            ),
            Fact.derived(
              ClaimType.Community,
              List(rid),
              "neighbouring_communities_observed",
              Some(others.flatMap(_.value).distinct.sorted(using IdOrder).mkString(","))
                .filter(_.nonEmpty)
                .orElse(Some("none")),
              Some(window),
              oc :: comFacts,
              1,
              "communities of coauthors other than the researcher's own"
            )
          )
        }
        own ++ neigh ++ Collected(derived, Nil) ++
          (if partial then
             Collected.gap(
               "neighbour_reads_cut",
               s"coauthors of $rid: ${rows.size} rows (truncated=$truncated), ${read.size} read"
             )
           else Collected.empty)

  def sameCommunity(a: String, b: String, facts: List[Fact], window: String): Collected =
    def com(r: String) = facts.find(f =>
      f.subjects == List(r) && f.attribute == MetricDefs.Community.attribute && f.window.contains(
        window
      )
    )
    (com(a), com(b)) match
      case (Some(x), Some(y)) if x.value.isDefined && y.value.isDefined =>
        Collected(
          List(
            Fact.derived(
              ClaimType.Community,
              List(a, b),
              "same_community",
              Some((x.value == y.value).toString),
              Some(window),
              List(x, y),
              0,
              "compares the stored community IDs"
            )
          ),
          Nil
        )
      case _ => Collected.gap("community_missing", s"community of $a or $b not stored for $window")

/** Rankings within an explicit, bounded scope (the named researchers, or one researcher and the
  * coauthors read for them). A global ranking needs a ranking template that the storage module does
  * not have, so the runtime never presents a scoped ranking as global: the scope and its size are
  * in every rank fact's note.
  */
final class RankingAgent(lk: GraphLookups, metrics: CollaborationMetricsAgent):
  def scopeOf(ids: List[String], window: String): (List[String], String, List[Gap]) =
    ids match
      case List(one) =>
        lk.coauthors(one, window) match
          case Left(e) => (ids, "the named researcher only", List(Gap("coauthors_unavailable", e)))
          case Right((rows, truncated, _)) =>
            val read    = rows.take(lk.limits.maxNeighbourReads)
            val partial = truncated || rows.size > read.size
            (
              one :: read.map(_.coauthorId),
              s"the named researcher and ${read.size} coauthors in $window${
                  if partial then " (coauthor list cut by a bound)" else ""
                }",
              if partial then
                List(Gap("ranking_scope_cut", s"coauthors of $one: list cut by a bound"))
              else Nil
            )
      case _ => (ids, "the named researchers", Nil)

  def rank(scope: List[String], scopeNote: String, window: String, m: MetricDef): Collected =
    val c       = Collected.all(scope.distinct.map(r => metrics.metrics(r, window, List(m), 1)))
    val valued  = c.facts.filter(f => f.attribute == m.attribute && f.value.isDefined)
    val missing = scope.distinct.filterNot(r => valued.exists(_.subjects == List(r)))
    val sorted  = valued.sortBy(f => (-BigDecimal(f.value.get), f.subjects.head))(using
      Ordering.Tuple2(Ordering[BigDecimal], IdOrder)
    )
    val ranks = sorted.map(f =>
      f -> (1 + sorted.count(o => BigDecimal(o.value.get) > BigDecimal(f.value.get)))
    )
    val facts = ranks.map((f, r) =>
      Fact.derived(
        ClaimType.Ranking,
        f.subjects,
        s"rank_by_${m.attribute}",
        Some(r.toString),
        Some(window),
        valued,
        0,
        s"rank among ${valued.size} researchers with a stored value in scope: $scopeNote; 1 = highest; ties share a rank"
      )
    )
    c ++ Collected(facts, Nil) ++
      (if missing.nonEmpty then
         Collected.gap(
           "ranking_value_missing",
           s"${missing.size} researchers in scope have no stored ${m.attribute} for $window"
         )
       else Collected.empty)

/** Temporal comparison: the same stored metrics in two windows and their exact differences. */
final class TemporalAgent(metrics: CollaborationMetricsAgent):
  val defs = List(
    MetricDefs.Publications,
    MetricDefs.DistinctCoauthors,
    MetricDefs.WeightedDegree,
    MetricDefs.MeanTeamSize,
    MetricDefs.MaxTeamSize
  )

  def compare(rid: String, w1: String, w2: String): Collected =
    val a       = metrics.metrics(rid, w1, defs, 1)
    val b       = metrics.metrics(rid, w2, defs, 1)
    val changes = defs.flatMap { m =>
      (a.facts.find(_.attribute == m.attribute), b.facts.find(_.attribute == m.attribute)) match
        case (Some(x), Some(y)) if x.value.isDefined && y.value.isDefined =>
          val d = (BigDecimal(y.value.get) - BigDecimal(
            x.value.get
          )).bigDecimal.stripTrailingZeros.toPlainString
          List(
            Fact.derived(
              ClaimType.Temporal,
              List(rid),
              s"change:${m.attribute}:$w1->$w2",
              Some(d),
              None,
              List(x, y),
              0,
              s"stored value in $w2 minus stored value in $w1"
            )
          )
        case _ => Nil
    }
    a ++ b ++ Collected(changes, Nil)

/** Direct collaborators (with exact joint-publication counts and supporting works) and the
  * institution filter over them.
  */
final class CoauthorAgent(lk: GraphLookups, metrics: CollaborationMetricsAgent):
  def direct(rid: String, window: String): Collected =
    lk.coauthors(rid, window) match
      case Left(e)                        => Collected.gap("coauthors_unavailable", e)
      case Right((rows, truncated, step)) =>
        val listed = rows.take(lk.limits.maxCoauthorsListed)
        val edges  = listed.map(r =>
          Fact(
            ClaimType.Coauthor,
            List(rid, r.coauthorId).sorted(using IdOrder),
            "joint_publications",
            Some(r.joint.toString),
            Some(window),
            (r.edgeId :: List(rid, r.coauthorId) ++ r.works).distinct,
            step,
            Nil,
            0,
            s"coauthorship edge ${r.edgeId}; years ${r.first.getOrElse("?")}-${r.last.getOrElse("?")}"
          )
        )
        val names = Collected.all(
          listed
            .take(lk.limits.maxNeighbourReads)
            .map(r =>
              lk.researcher(r.coauthorId) match
                case Right((n, st)) =>
                  Collected(
                    List(
                      Fact(
                        ClaimType.Identity,
                        r.coauthorId,
                        "display_name",
                        n.str("displayName"),
                        None,
                        List(r.coauthorId),
                        st,
                        1,
                        "stored display name"
                      )
                    ),
                    Nil
                  )
                case Left(e) => Collected.gap("coauthor_unavailable", e)
            )
        )
        val partial = truncated || rows.size > listed.size
        val count   = Fact.derived(
          ClaimType.Coauthor,
          List(rid),
          "coauthors_listed",
          Some(listed.size.toString),
          Some(window),
          edges,
          0,
          if partial then
            "coauthors listed here; the list was cut by a bound and is NOT complete (see distinct_coauthors for the stored count)"
          else "coauthors listed here; the stored list was read completely"
        )
        metrics.metrics(rid, window, List(MetricDefs.DistinctCoauthors), 1) ++ Collected(
          edges :+ count,
          Nil
        ) ++ names ++
          (if partial then
             Collected.gap(
               "coauthor_list_cut",
               s"coauthors of $rid in $window: list cut by the row limit or maxCoauthorsListed"
             )
           else Collected.empty)

  def atInstitution(rid: String, window: String, institution: String): Collected =
    lk.coauthors(rid, window) match
      case Left(e)                     => Collected.gap("coauthors_unavailable", e)
      case Right((rows, truncated, _)) =>
        val read = rows.take(lk.limits.maxNeighbourReads)
        val want = PlanSchema.fold(institution)
        val per  = read.map { r =>
          lk.graph.read(QueryTemplate.AffiliationsOf, Map("researcherId" -> r.coauthorId)) match
            case Left(e)    => (Collected.gap("affiliations_unavailable", e), false)
            case Right(res) =>
              val hits = res.rows
                .flatMap(GraphDecode.affiliation(_).toOption)
                .filter(a => a.name.exists(n => PlanSchema.fold(n).contains(want)))
              val fs = hits.map(a =>
                Fact(
                  ClaimType.Affiliation,
                  r.coauthorId,
                  "affiliation",
                  a.name,
                  None,
                  List(r.coauthorId, a.institutionId, a.edgeId),
                  res.step,
                  0,
                  "AFFILIATED_WITH edge; institution name as stored"
                )
              )
              (
                Collected(
                  fs,
                  if res.truncated then List(Gap("affiliation_list_cut", r.coauthorId)) else Nil
                ),
                hits.nonEmpty
              )
        }
        val matched = per.flatMap(_._1.facts)
        val partial = truncated || rows.size > read.size
        val count   = Fact.derived(
          ClaimType.Affiliation,
          List(rid),
          "coauthors_at_institution",
          Some(per.count(_._2).toString),
          Some(window),
          matched,
          0,
          s"coauthors in $window whose stored affiliation name contains '$institution' (case-insensitive); ${read.size} coauthors checked${
              if partial then "; list cut by a bound" else ""
            }"
        )
        // direct()'s gaps (cut lists, unreadable coauthors) are kept: they bound this answer too
        Collected.all(per.map(_._1)) ++ Collected(List(count), Nil) ++ direct(rid, window) ++
          (if partial then
             Collected.gap("institution_scope_cut", s"coauthors of $rid: list cut by a bound")
           else Collected.empty)

/** SemanticContextAgent: descriptions from the vector indexes (through [[SemanticSource]], whose
  * production form re-checks every hit against S3). Descriptions are context only: no fact, path or
  * metric is ever taken from them.
  */
final class SemanticContextAgent(source: SemanticSource, limits: RagLimits):
  def collect(
      question: String,
      kinds: List[DocKind],
      window: Option[String],
      entityIds: List[String],
      deadlineAtMs: Option[Long] = None
  ): (List[SemanticDescription], List[Gap], Map[String, String]) =
    if kinds.isEmpty then (Nil, Nil, Map.empty)
    else
      val q = SemanticQuery(question, kinds, window, entityIds.distinct, limits.semanticTopK)
      try
        source.retrieve(q, deadlineAtMs) match
          case Left(es) =>
            (Nil, List(Gap("semantic_unavailable", es.take(3).mkString("; "))), Map.empty)
          case Right(r) =>
            val rej = if r.rejections.nonEmpty then
              List(
                Gap(
                  "semantic_hits_rejected",
                  s"${r.rejections.size} vector hits failed the re-check"
                )
              )
            else Nil
            (r.descriptions, rej, r.provenance)
      catch
        case scala.util.control.NonFatal(e) =>
          (Nil, List(Gap("semantic_unavailable", e.getClass.getSimpleName)), Map.empty)
