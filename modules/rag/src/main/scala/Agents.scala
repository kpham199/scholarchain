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

/** Coauthor rows of one researcher in one window, from the request's graph run only.
  *   - `truncated`: cut by the row limit, or malformed rows were dropped;
  *   - `stale`: rows refused because the edge or an endpoint vertex is from another graph run.
  */
final case class CoauthorList(
    rows: List[CoauthorRow],
    truncated: Boolean,
    stale: Int,
    step: String
):
  /** The list may miss coauthors of the run: no count or absence may treat it as complete. */
  def incomplete: Boolean = truncated || stale > 0

/** Graph reads shared by the analysis agents. Every row must come from the graph run of the request
  * (Phase 11b C-F1): each read goes through [[BoundedGraph.readCurrent]], which refuses a row
  * unless the `loadRunId` stamp of every edge and vertex it binds is the request's run, and records
  * a [[StaleCodes.Row]] gap. A refused row becomes no fact, count or path. A stale researcher
  * vertex is also refused by its own `loadRunId`. Per-window metrics are checked by their own
  * property stamps ([[GraphDecode.metric]], C-F2).
  */
final class GraphLookups(val graph: BoundedGraph, val run: GraphRunContext, val limits: RagLimits):
  private def runId: String = run.runId.value

  def researcher(rid: String): Either[String, (NodeView, String)] =
    graph.readCurrent(QueryTemplate.ResearcherById, Map("researcherId" -> rid), runId).flatMap {
      r =>
        r.rows match
          case Nil if r.stale > 0 =>
            Left(s"vertex $rid is not from graph run $runId (stale or foreign load)")
          case Nil      => Left(s"no vertex $rid in the loaded graph")
          case row :: _ =>
            GraphDecode.node(row, "researcher").flatMap { n =>
              if n.id != rid then Left(s"graph returned ${n.id} for $rid")
              else if !n.str("loadRunId").contains(runId) then
                Left(s"vertex $rid is not from graph run $runId (stale or foreign load)")
              else Right((n, r.step))
            }
    }

  /** Coauthor rows of `rid` in `window`, ordered by joint publications (desc), then coauthor ID.
    * Only rows whose edge, researcher and coauthor stamps are all the request's run.
    */
  def coauthors(rid: String, window: String): Either[String, CoauthorList] =
    graph
      .readCurrent(
        QueryTemplate.CoauthorsInWindow,
        Map("researcherId" -> rid, "window" -> window),
        runId
      )
      .map { r =>
        val rows = r.rows.flatMap(GraphDecode.coauthor(_).toOption).filter(_.window == window)
        val bad  = r.rows.size - rows.size
        CoauthorList(
          rows.sortBy(c => (-c.joint, c.coauthorId))(using Ordering.Tuple2(Ordering.Long, IdOrder)),
          r.truncated || bad > 0,
          r.stale,
          r.step
        )
      }

  /** Title and year of a work of the request's run. A work vertex of another run gives no fact; its
    * refusal is the read's [[StaleCodes.Row]] gap.
    */
  def work(workId: String): Collected =
    graph.readCurrent(QueryTemplate.WorkById, Map("workId" -> workId), runId) match
      case Left(e) => Collected.gap("work_unavailable", s"$workId: $e")
      case Right(r) if r.rows.isEmpty && r.stale > 0 => Collected.empty
      case Right(r)                                  =>
        r.rows.headOption.map(GraphDecode.node(_, "work")) match
          case Some(Right(n)) if n.id == workId && n.str("loadRunId").contains(runId) =>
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
  * the window is a fact with value `null` ("not stored"), never a guess. A metric whose own
  * property stamp is not the request's run (C-F2) gives NO fact, not even "not stored", only a
  * [[StaleCodes.Metric]] gap: the vertex `loadRunId` says nothing about its per-window values.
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
          GraphDecode.metric(n, m, window, lk.run.runId.value) match
            case Left(MetricRefusal.Stale(why)) =>
              Collected.gap(
                StaleCodes.Metric,
                s"$rid ${m.attribute} in $window is not from graph run ${lk.run.runId.value}, so it is not reported: $why"
              )
            case Left(MetricRefusal.Malformed(e)) => Collected.gap("metric_malformed", s"$rid: $e")
            case Right(v)                         =>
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
              case Left(e)  => reasons += e
              case Right(c) =>
                lastStep = c.step
                if c.truncated then reasons += s"coauthor list of $u reached the row limit"
                // a refused stale row is never traversed, and it leaves the search incomplete:
                // the graph is not a clean snapshot of the run, so no absence or shortest length
                // may be claimed beyond what was found over current rows
                if c.stale > 0 then
                  reasons += s"${c.stale} coauthor rows of $u are not from graph run ${lk.run.runId.value} (refused as stale)"
                c.rows.foreach { r =>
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
      case Left(e)  => own ++ Collected.gap("coauthors_unavailable", e)
      case Right(c) =>
        val rows      = c.rows
        val truncated = c.incomplete
        val read      = rows.take(lk.limits.maxNeighbourReads)
        val neigh     = Collected.all(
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
               s"coauthors of $rid: ${rows.size} rows (truncated=${c.truncated}, stale refused=${c.stale}), ${read.size} read"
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
          case Left(e)  => (ids, "the named researcher only", List(Gap("coauthors_unavailable", e)))
          case Right(c) =>
            val rows    = c.rows
            val read    = rows.take(lk.limits.maxNeighbourReads)
            val partial = c.incomplete || rows.size > read.size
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
      case Left(e)  => Collected.gap("coauthors_unavailable", e)
      case Right(c) =>
        val (rows, step) = (c.rows, c.step)
        val listed       = rows.take(lk.limits.maxCoauthorsListed)
        val edges        = listed.map(r =>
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
        val cut     = c.truncated || rows.size > listed.size
        val partial = cut || c.stale > 0
        val why     = List(
          Option.when(cut)("the list was cut by a bound"),
          Option.when(c.stale > 0)(
            s"${c.stale} rows from another graph run were refused as stale"
          )
        ).flatten.mkString(" and ")
        val count = Fact.derived(
          ClaimType.Coauthor,
          List(rid),
          "coauthors_listed",
          Some(listed.size.toString),
          Some(window),
          edges,
          0,
          if partial then
            s"coauthors listed here; $why, so it is NOT complete (see distinct_coauthors for the stored count)"
          else "coauthors listed here; the stored list was read completely"
        )
        metrics.metrics(rid, window, List(MetricDefs.DistinctCoauthors), 1) ++ Collected(
          edges :+ count,
          Nil
        ) ++ names ++
          // stale refusals are the read's stale_graph_data gap
          (if cut then
             Collected.gap(
               "coauthor_list_cut",
               s"coauthors of $rid in $window: list cut by the row limit or maxCoauthorsListed"
             )
           else Collected.empty)

  def atInstitution(rid: String, window: String, institution: String): Collected =
    lk.coauthors(rid, window) match
      case Left(e)  => Collected.gap("coauthors_unavailable", e)
      case Right(c) =>
        val rows = c.rows
        val read = rows.take(lk.limits.maxNeighbourReads)
        val want = PlanSchema.fold(institution)
        // only affiliation rows whose edge, researcher and institution are of the request's run;
        // a refused row is no affiliation fact and is not counted (its read's stale gap)
        val per = read.map { r =>
          lk.graph.readCurrent(
            QueryTemplate.AffiliationsOf,
            Map("researcherId" -> r.coauthorId),
            lk.run.runId.value
          ) match
            case Left(e)    => (Collected.gap("affiliations_unavailable", e), false, 0)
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
                // stale rows were never decoded: a hit rests only on current rows
                hits.nonEmpty,
                res.stale
              )
        }
        val matched  = per.flatMap(_._1.facts)
        val cut      = c.truncated || rows.size > read.size
        val affStale = per.map(_._3).sum
        val notes    = List(
          Option.when(cut)("list cut by a bound"),
          Option.when(c.stale > 0)(
            s"${c.stale} coauthor rows from another graph run refused as stale"
          ),
          Option.when(affStale > 0)(
            s"$affStale affiliation rows from another graph run refused as stale; the count may be low"
          )
        ).flatten
        val count = Fact.derived(
          ClaimType.Affiliation,
          List(rid),
          "coauthors_at_institution",
          Some(per.count(_._2).toString),
          Some(window),
          matched,
          0,
          s"coauthors in $window whose stored affiliation name contains '$institution' (case-insensitive); ${read.size} coauthors checked${notes.map("; " + _).mkString}"
        )
        val partial = cut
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
