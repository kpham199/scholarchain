package scholarchain.rag

import java.math.RoundingMode
import scholarchain.core.*
import scholarchain.core.GraphIds.*
import scholarchain.core.Ids.RunId
import scholarchain.storage.VectorIndexKind

/** Kind of a document that the runtime renders, chunks or embeds, and the S3 Vectors index it
  * belongs to. `summaryKind` is the core [[SummaryKind]] of the window-scoped kinds; it is also the
  * `kind` metadata value, so rag documents and the Phase 7 summary vectors share one `kind` schema.
  *
  * There is deliberately no kind for the topic-institution-summary index: no exported source exists
  * for it (Phase 7 gap; `nodes_topic` is always empty and no institution summary is computed).
  */
enum DocKind(val wire: String, val index: VectorIndexKind, val summaryKind: Option[SummaryKind]):
  case ResearcherProfile
      extends DocKind("researcher", VectorIndexKind.ResearcherProfile, Some(SummaryKind.Researcher))
  case CommunityProfile
      extends DocKind(
        "community",
        VectorIndexKind.CollaborationCommunity,
        Some(SummaryKind.Community)
      )
  case CollaborationPath
      extends DocKind("path", VectorIndexKind.CollaborationPath, Some(SummaryKind.Path))
  case WorkSummary   extends DocKind("work", VectorIndexKind.PaperAbstract, None)
  case AbstractChunk extends DocKind("abstract-chunk", VectorIndexKind.PaperAbstract, None)

object DocKind:
  def fromWire(s: String): Option[DocKind] = values.find(_.wire == s)

/** Versions of the deterministic templates. A change to any template text or field set needs a new
  * version: the version is part of every document ID and of every vector's metadata.
  */
object TemplateVersions:
  val ResearcherProfile = "researcher-profile-tpl-v1"
  val CommunityProfile  = "community-profile-tpl-v1"
  val CollaborationPath = "collaboration-path-tpl-v1"
  val WorkSummary       = "work-summary-tpl-v1"

/** Template IDs: what a template is, independent of its version. */
object TemplateIds:
  val ResearcherProfile = "researcher-profile"
  val CommunityProfile  = "community-profile"
  val CollaborationPath = "collaboration-path"
  val WorkSummary       = "work-summary"

/** The run whose export rows (or extracted texts) are the input of a document: its run ID, its core
  * [[Provenance]] (dataset ID and version, code version, parameters, output location) and the
  * dataset-manifest source IDs it read. Recorded with every document, vector and retrieval hit.
  */
final case class InputRun(runId: RunId, provenance: Provenance, sourceIds: List[String]):
  def errors: List[String] =
    Provenance.validator.errors(provenance).map(e => s"input.${e.path}: ${e.message}") ++
      Option.when(sourceIds.isEmpty)("input.sourceIds is empty").toList ++
      sourceIds.flatMap(Validation.token("input.sourceIds", _)).map(_.message)

  def asMap: Map[String, String] = Map(
    "input.runId"          -> runId.value,
    "input.datasetId"      -> provenance.datasetId,
    "input.datasetVersion" -> provenance.datasetVersion,
    "input.codeVersion"    -> provenance.codeVersion,
    "input.outputLocation" -> provenance.outputLocation,
    "input.sourceIds"      -> sourceIds.distinct.sorted.mkString(",")
  )

/** One deterministic statement of a rendered document: a value copied or computed by Spark, or the
  * explicit absence of one (`value = None`, rendered as [[Fmt.Missing]]). `evidenceIds` are the
  * graph IDs the value rests on.
  *
  * `derived = true` marks a value that rag computes from the rows it was given (a count of rows
  * supplied or listed), not a Spark column. Its label says so, and it is never a graph fact (F5).
  */
final case class Field(
    attribute: String,
    label: String,
    value: Option[String],
    evidenceIds: List[String],
    derived: Boolean = false
)

/** Output of a template. `subjectKey` is the stable key of what the document describes: the core
  * SummaryId for window-scoped kinds, the WorkId for work summaries. `text` is exactly the header
  * line followed by one `label: value` line per field. `evidenceIds` is the sorted, distinct union
  * of the field evidence. `textSources` are the manifest source IDs the text's source strings
  * (names, titles, venue names) come from; text permission is decided over them.
  *
  * Only [[Templates]] creates a rendered document (N1): the constructor is `private[rag]`, and it
  * is a plain class, not a case class, so there is no public `apply`, `copy` or Mirror. Code
  * outside rag therefore cannot attach other text (an abstract, say) to a document whose sources
  * permit only bibliographic metadata.
  */
final class RenderedDoc private[rag] (
    val kind: DocKind,
    val subjectKey: String,
    val entityId: String,
    val window: Option[String],
    val templateId: String,
    val templateVersion: String,
    val parameters: Map[String, String],
    val fields: List[Field],
    val text: String,
    val evidenceIds: List[String],
    val input: InputRun,
    val textSources: List[String]
):
  private def parts = (
    kind,
    subjectKey,
    entityId,
    window,
    templateId,
    templateVersion,
    parameters,
    fields,
    text,
    evidenceIds,
    input,
    textSources
  )
  override def equals(o: Any): Boolean = o match
    case d: RenderedDoc => parts == d.parts
    case _              => false
  override def hashCode: Int    = parts.hashCode
  override def toString: String = s"RenderedDoc$parts"

  /** rag-internal only (tests in package rag use it to build inconsistent documents). */
  private[rag] def copy(
      kind: DocKind = kind,
      subjectKey: String = subjectKey,
      entityId: String = entityId,
      window: Option[String] = window,
      templateId: String = templateId,
      templateVersion: String = templateVersion,
      parameters: Map[String, String] = parameters,
      fields: List[Field] = fields,
      text: String = text,
      evidenceIds: List[String] = evidenceIds,
      input: InputRun = input,
      textSources: List[String] = textSources
  ): RenderedDoc = new RenderedDoc(
    kind,
    subjectKey,
    entityId,
    window,
    templateId,
    templateVersion,
    parameters,
    fields,
    text,
    evidenceIds,
    input,
    textSources
  )

  /** Input run, template ID and version, and template parameters (F3). */
  def provenance: Map[String, String] =
    input.asMap ++ parameters ++ Map(
      "template.id"      -> templateId,
      "template.version" -> templateVersion
    )

/** Deterministic value formatting. Independent of locale and default charset. */
object Fmt:
  /** Rendered in place of any value the data does not contain. Never a guess. */
  val Missing = "not recorded"

  /** Decimal with at most 3 fraction digits, HALF_UP, trailing zeros stripped. NaN and infinities
    * are not values: they are missing.
    */
  def dec(d: Double): Option[String] =
    if d.isNaN || d.isInfinite then None
    else
      val s = java.math.BigDecimal
        .valueOf(d)
        .setScale(3, RoundingMode.HALF_UP)
        .stripTrailingZeros
        .toPlainString
      Some(if s == "-0" then "0" else s)

  def bool(b: Boolean): String = if b then "yes" else "no"

  /** Source text (names, titles) on one line: control characters and whitespace runs become one
    * space. Blank is missing.
    */
  def clean(s: String): Option[String] =
    Option(s)
      .map(_.map(c => if Character.isISOControl(c) || Character.isWhitespace(c) then ' ' else c))
      .map(_.trim.replaceAll(" +", " "))
      .filter(_.nonEmpty)

  def nameOf(names: Map[String, String], id: String): String =
    s"${names.get(id).flatMap(clean).getOrElse(s"name $Missing")} [$id]"

// ------------------------------------------------------------------ inputs (Spark export rows)

/** `nodes_researcher`: only the columns a template uses. */
final case class ResearcherNode(researcherId: String, displayName: Option[String])

/** One `researcher_metrics` row (Phase 6 `Metrics.researcher` joined with components, coreness,
  * communities and bridge measures, plus `communitiesConverged` and `communityRounds`). Column
  * names: p_r, c_r, t_r, a_r, m_r, m_work_ids, w_r, componentId, componentSize, coreness,
  * communityId, communitySize, crossCommunityDegree, neighbourCommunities,
  * participationCoefficient, isBridge, communitiesConverged, communityRounds, window.
  */
final case class ResearcherMetricsRow(
    researcherId: String,
    window: String,
    publications: Option[Long],
    distinctCoauthors: Option[Long],
    teamSizeSum: Option[Long],
    meanTeamSize: Option[Double],
    maxTeamSize: Option[Long],
    maxTeamSizeWorkIds: List[String],
    weightedDegree: Option[Double],
    componentId: Option[String],
    componentSize: Option[Long],
    coreness: Option[Long],
    communityId: Option[String],
    communitySize: Option[Long],
    crossCommunityDegree: Option[Long],
    neighbourCommunities: Option[Long],
    participationCoefficient: Option[Double],
    isBridge: Option[Boolean],
    communitiesConverged: Option[Boolean],
    communityRounds: Option[Long]
)

/** One `edges_coauthored` row (a < b). */
final case class CoauthorEdgeRow(
    edgeId: String,
    a: String,
    b: String,
    window: String,
    jointPublicationCount: Option[Long],
    firstCollaborationYear: Option[Long],
    lastCollaborationYear: Option[Long],
    workIds: List[String]
)

/** One `community_stats` row. */
final case class CommunityStatsRow(
    communityId: String,
    window: String,
    size: Option[Long],
    internalEdges: Option[Long],
    internalWeight: Option[Double],
    crossCommunityEdges: Option[Long],
    crossCommunityWeight: Option[Double],
    communitiesConverged: Option[Boolean],
    communityRounds: Option[Long]
)

/** One `communities` row: a member and its community. */
final case class CommunityMemberRow(researcherId: String, communityId: String, window: String)

/** One `path_evidence` row (Phase 6 `Summaries.enrichPaths` with the pair status). `nodeNames` is
  * not taken: Spark substitutes the ID for a missing name, so names come from `nodes_researcher`.
  */
final case class PathEvidenceRow(
    pathId: String,
    window: String,
    hops: Option[Long],
    nodes: List[String],
    edgeIds: List[Option[String]],
    edgeWeights: List[Option[Double]],
    evidenceWorkIds: List[Option[String]],
    minEdgeWeight: Option[Double],
    status: Option[String],
    pathCountCapped: Option[Boolean]
)

/** One `nodes_work` row. There is no abstract column: no source record carries one. */
final case class WorkNode(
    workId: String,
    title: Option[String],
    year: Option[Long],
    yearMin: Option[Long],
    yearMax: Option[Long],
    doi: Option[String],
    venueId: Option[String],
    sources: List[String],
    yearsDisagree: Option[Boolean]
)

/** One `edges_authored` row. */
final case class AuthoredEdge(
    workId: String,
    researcherId: String,
    position: Option[Long],
    role: Option[String]
)

/** One `nodes_venue` row. */
final case class VenueNode(venueId: String, name: Option[String])

/** Template parameters. They bound list lengths only and are recorded in every document. */
final case class TemplateParams(topCoauthors: Int, topMembers: Int, maxAuthors: Int):
  def errors: List[String] =
    List(
      Option.when(topCoauthors < 1)("topCoauthors must be >= 1"),
      Option.when(topMembers < 1)("topMembers must be >= 1"),
      Option.when(maxAuthors < 1)("maxAuthors must be >= 1")
    ).flatten

  def asMap: Map[String, String] = Map(
    "template.topCoauthors" -> topCoauthors.toString,
    "template.topMembers"   -> topMembers.toString,
    "template.maxAuthors"   -> maxAuthors.toString
  )

// ------------------------------------------------------------------ templates

/** Deterministic templates. Inputs are only Spark export rows; every value in the text is copied
  * from them or is [[Fmt.Missing]]. Equal inputs give byte-identical output, whatever the order of
  * the input lists. Inputs that contradict each other (wrong window, unparseable ID, an edge that
  * does not touch the researcher) are refused, never repaired.
  */
object Templates:
  type Result = Either[List[String], RenderedDoc]

  private def idErrors(what: String, id: String, kind: EvidenceKind): List[String] =
    EvidenceId.parse(id) match
      case Left(es)                   => List(s"$what: ${es.map(_.message).mkString("; ")}")
      case Right(r) if r.kind != kind =>
        List(s"$what: $id is a ${r.kind.wire} ID, not ${kind.wire}")
      case Right(_) => Nil

  private def windowErrors(what: String, w: String, expected: String): List[String] =
    WindowLabel.parse(w).left.map(_.map(e => s"$what: ${e.message}")).left.getOrElse(Nil) ++
      (if w != expected then List(s"$what: window $w differs from $expected") else Nil)

  private def lng(v: Option[Long]): Option[String]   = v.map(_.toString)
  private def dbl(v: Option[Double]): Option[String] = v.flatMap(Fmt.dec)

  private def sortedIds(xs: Iterable[String]): List[String] =
    xs.toList.distinct.sorted(using IdOrder)

  private def build(
      kind: DocKind,
      subjectKey: String,
      entityId: String,
      window: Option[String],
      templateId: String,
      version: String,
      params: Map[String, String],
      header: String,
      fields: List[Field],
      input: InputRun,
      textSources: List[String]
  ): RenderedDoc =
    val lines = header +: fields.map(f => s"${f.label}: ${f.value.getOrElse(Fmt.Missing)}")
    new RenderedDoc(
      kind,
      subjectKey,
      entityId,
      window,
      templateId,
      version,
      params,
      fields.map(f => f.copy(evidenceIds = sortedIds(f.evidenceIds))),
      lines.mkString("", "\n", "\n"),
      sortedIds(fields.flatMap(_.evidenceIds)),
      input,
      textSources.distinct.sorted
    )

  private def summaryKey(
      k: SummaryKind,
      window: String,
      entity: String
  ): Either[List[String], String] =
    WindowLabel
      .parse(window)
      .flatMap(w => SummaryId.of(k, w, entity))
      .map(_.value)
      .left
      .map(_.map(_.message))

  private def convergence(converged: Option[Boolean], rounds: Option[Long]): Option[String] =
    converged.map {
      case true  => s"yes (${rounds.fold(Fmt.Missing)(_.toString)} rounds)"
      case false =>
        s"no: did not converge after ${rounds.fold(Fmt.Missing)(_.toString)} rounds; community values are provisional"
    }

  /** Researcher profile for one window. Callers pass the `edges_coauthored` rows of this window
    * (pre-filtered by window); rows that do not touch this researcher are ignored, and a row of
    * this researcher from another window is refused. The number of rows supplied is a derived
    * value, not a Spark column, and is labelled as such (F5).
    */
  def researcherProfile(
      m: ResearcherMetricsRow,
      names: Map[String, String],
      edges: List[CoauthorEdgeRow],
      params: TemplateParams
  )(using input: InputRun): Result =
    val rid  = m.researcherId
    val mine = edges.filter(e => e.a == rid || e.b == rid)
    val errs = params.errors ++ input.errors ++
      idErrors("researcherId", rid, EvidenceKind.Researcher) ++
      WindowLabel.parse(m.window).left.getOrElse(Nil).map(e => s"window: ${e.message}") ++
      m.maxTeamSizeWorkIds.flatMap(idErrors("m_work_ids", _, EvidenceKind.Work)) ++
      m.componentId.toList.flatMap(idErrors("componentId", _, EvidenceKind.Component)) ++
      m.communityId.toList.flatMap(idErrors("communityId", _, EvidenceKind.Community)) ++
      mine.flatMap(e =>
        windowErrors(s"edge ${e.edgeId}", e.window, m.window) ++
          idErrors("edgeId", e.edgeId, EvidenceKind.CoauthorEdge) ++
          idErrors("edge a", e.a, EvidenceKind.Researcher) ++
          idErrors("edge b", e.b, EvidenceKind.Researcher) ++
          e.workIds.flatMap(idErrors("edge workIds", _, EvidenceKind.Work))
      )
    if errs.nonEmpty then Left(errs)
    else
      summaryKey(SummaryKind.Researcher, m.window, rid).map { key =>
        val r      = List(rid)
        val ranked = mine
          .map(e => (if e.a == rid then e.b else e.a, e))
          .sortBy((other, e) => (-e.jointPublicationCount.getOrElse(-1L), other))(using
            Ordering.Tuple2(Ordering.Long, IdOrder)
          )
        val shown    = ranked.take(params.topCoauthors)
        val coauthor = shown.zipWithIndex.map { case ((other, e), i) =>
          val count = e.jointPublicationCount.fold(Fmt.Missing)(_.toString)
          val years = (e.firstCollaborationYear, e.lastCollaborationYear) match
            case (Some(a), Some(b)) => s"$a-$b"
            case _                  => Fmt.Missing
          Field(
            s"coauthor.${i + 1}",
            s"Coauthor ${i + 1}",
            Some(
              s"${Fmt.nameOf(names, other)}, joint works $count, years $years, edge ${e.edgeId}"
            ),
            List(rid, other, e.edgeId) ++ e.workIds
          )
        }
        val comp   = m.componentId.toList
        val comm   = m.communityId.toList
        val fields = List(
          Field("displayName", "Name", names.get(rid).flatMap(Fmt.clean), r),
          Field("publications", "Publications in window (p_r)", lng(m.publications), r),
          Field("distinctCoauthors", "Distinct coauthors (c_r)", lng(m.distinctCoauthors), r),
          Field(
            "weightedDegree",
            "Weighted degree, sum of joint works (w_r)",
            dbl(m.weightedDegree),
            r
          ),
          Field("teamSizeSum", "Sum of team sizes (t_r)", lng(m.teamSizeSum), r),
          Field("meanTeamSize", "Mean team size (a_r)", dbl(m.meanTeamSize), r),
          Field(
            "maxTeamSize",
            "Maximum team size (m_r)",
            m.maxTeamSize.map(v =>
              val ws = m.maxTeamSizeWorkIds.sorted(using IdOrder)
              if ws.isEmpty then s"$v, works ${Fmt.Missing}" else s"$v, works ${ws.mkString(", ")}"
            ),
            r ++ m.maxTeamSizeWorkIds
          ),
          Field("componentId", "Connected component", m.componentId, r ++ comp),
          Field("componentSize", "Component size", lng(m.componentSize), r ++ comp),
          Field("coreness", "Coreness (k-core)", lng(m.coreness), r),
          Field("communityId", "Community (label propagation)", m.communityId, r ++ comm),
          Field("communitySize", "Community size", lng(m.communitySize), r ++ comm),
          Field(
            "crossCommunityDegree",
            "Neighbours in other communities",
            lng(m.crossCommunityDegree),
            r ++ comm
          ),
          Field(
            "neighbourCommunities",
            "Distinct neighbour communities",
            lng(m.neighbourCommunities),
            r ++ comm
          ),
          Field(
            "participationCoefficient",
            "Participation coefficient",
            dbl(m.participationCoefficient),
            r ++ comm
          ),
          Field("isBridge", "Bridge (bridge.minScore policy)", m.isBridge.map(Fmt.bool), r ++ comm),
          Field(
            "communitiesConverged",
            "Community assignment converged",
            convergence(m.communitiesConverged, m.communityRounds),
            r ++ comm
          ),
          Field(
            "derived.coauthorEdgeRows",
            "Coauthor edge rows supplied (derived by rag, not a Spark column)",
            Some(s"${mine.size}, listed ${shown.size} by joint works then ID"),
            r ++ mine.map(_.edgeId),
            derived = true
          )
        ) ++ coauthor
        build(
          DocKind.ResearcherProfile,
          key,
          rid,
          Some(m.window),
          TemplateIds.ResearcherProfile,
          TemplateVersions.ResearcherProfile,
          params.asMap,
          s"Researcher profile ${Fmt.nameOf(names, rid)}, window ${m.window}",
          fields,
          input,
          input.sourceIds
        )
      }

  /** Community profile for one window. `members` and `metrics` may cover other communities; members
    * of this community whose metrics row is missing are listed with a missing degree.
    */
  def communityProfile(
      s: CommunityStatsRow,
      members: List[CommunityMemberRow],
      metrics: List[ResearcherMetricsRow],
      names: Map[String, String],
      params: TemplateParams
  )(using input: InputRun): Result =
    val cid  = s.communityId
    val mine = members.filter(_.communityId == cid)
    val errs = params.errors ++ input.errors ++
      idErrors("communityId", cid, EvidenceKind.Community) ++
      WindowLabel.parse(s.window).left.getOrElse(Nil).map(e => s"window: ${e.message}") ++
      mine.flatMap(x =>
        windowErrors(s"member ${x.researcherId}", x.window, s.window) ++
          idErrors("member", x.researcherId, EvidenceKind.Researcher)
      ) ++
      metrics
        .filter(x => mine.exists(_.researcherId == x.researcherId))
        .flatMap(x => windowErrors(s"metrics ${x.researcherId}", x.window, s.window))
    if errs.nonEmpty then Left(errs)
    else
      summaryKey(SummaryKind.Community, s.window, cid).map { key =>
        val wr = metrics
          .map(x => x.researcherId -> x.weightedDegree.filter(d => !d.isNaN && !d.isInfinite))
          .toMap
        val ranked = mine
          .map(_.researcherId)
          .distinct
          .sortBy(id => (wr.get(id).flatten.fold(Double.PositiveInfinity)(-_), id))(using
            Ordering.Tuple2(Ordering.Double.TotalOrdering, IdOrder)
          )
        val shown = ranked.take(params.topMembers)
        val c     = List(cid)
        val top   = shown.zipWithIndex.map { (id, i) =>
          Field(
            s"member.${i + 1}",
            s"Member ${i + 1} by weighted degree",
            Some(
              s"${Fmt.nameOf(names, id)}, weighted degree ${wr.get(id).flatten.flatMap(Fmt.dec).getOrElse(Fmt.Missing)}"
            ),
            List(cid, id)
          )
        }
        val fields = List(
          Field("size", "Members", lng(s.size), c),
          Field("internalEdges", "Internal collaboration edges", lng(s.internalEdges), c),
          Field("internalWeight", "Internal joint-work weight", dbl(s.internalWeight), c),
          Field("crossCommunityEdges", "Cross-community edges", lng(s.crossCommunityEdges), c),
          Field(
            "crossCommunityWeight",
            "Cross-community joint-work weight",
            dbl(s.crossCommunityWeight),
            c
          ),
          Field(
            "communitiesConverged",
            "Community assignment converged",
            convergence(s.communitiesConverged, s.communityRounds),
            c
          ),
          Field(
            "derived.membersListed",
            "Members listed (derived by rag, not a Spark column)",
            Some(s"${shown.size} of ${ranked.size} member rows, by weighted degree then ID"),
            c,
            derived = true
          )
        ) ++ top
        build(
          DocKind.CommunityProfile,
          key,
          cid,
          Some(s.window),
          TemplateIds.CommunityProfile,
          TemplateVersions.CommunityProfile,
          params.asMap,
          s"Community profile $cid, window ${s.window}",
          fields,
          input,
          input.sourceIds
        )
      }

  /** Collaboration path for one window. A `found_truncated` path is never called shortest. */
  def collaborationPath(
      p: PathEvidenceRow,
      names: Map[String, String],
      params: TemplateParams
  )(using input: InputRun): Result =
    val hopCount    = p.nodes.size - 1
    val shapeErrors = List(
      Option.when(p.nodes.size < 2)("a path needs at least 2 nodes"),
      Option.when(p.edgeIds.size != hopCount)(s"${p.edgeIds.size} edge IDs for $hopCount hops"),
      Option.when(p.edgeWeights.size != hopCount)(
        s"${p.edgeWeights.size} edge weights for $hopCount hops"
      ),
      Option.when(p.evidenceWorkIds.size != hopCount)(
        s"${p.evidenceWorkIds.size} evidence works for $hopCount hops"
      ),
      Option.when(p.hops.exists(_ != hopCount))(s"hops ${p.hops.get} != $hopCount")
    ).flatten
    val nodeErrors = p.nodes.flatMap(idErrors("node", _, EvidenceKind.Researcher))
    // the path ID is a hash of the node sequence: recompute it, never trust it
    val pathIdErrors =
      if nodeErrors.nonEmpty || p.nodes.size < 2 then Nil
      else
        PathId.of(p.nodes.flatMap(n => Ids.ResearcherId.parse(n).toOption)) match
          case Right(id) if id.value == p.pathId => Nil
          case Right(_) => List(s"pathId ${p.pathId} does not match its nodes")
          case Left(es) => es.map(e => s"nodes: ${e.message}")
    val errs = params.errors ++ input.errors ++ shapeErrors ++
      idErrors("pathId", p.pathId, EvidenceKind.Path) ++
      WindowLabel.parse(p.window).left.getOrElse(Nil).map(e => s"window: ${e.message}") ++
      nodeErrors ++ pathIdErrors ++
      p.edgeIds.flatten.flatMap(idErrors("edgeId", _, EvidenceKind.CoauthorEdge)) ++
      p.evidenceWorkIds.flatten.flatMap(idErrors("evidenceWorkId", _, EvidenceKind.Work))
    if errs.nonEmpty then Left(errs)
    else
      summaryKey(SummaryKind.Path, p.window, p.pathId).map { key =>
        val pid    = List(p.pathId)
        val status = p.status.map {
          case "found"           => "found; shortest path"
          case "found_truncated" => "found_truncated; search truncated, may not be shortest"
          case other             => Fmt.clean(other).getOrElse(Fmt.Missing)
        }
        val hops = (0 until hopCount).toList.map { i =>
          val (x, y) = (p.nodes(i), p.nodes(i + 1))
          val edge   = p.edgeIds(i)
          val work   = p.evidenceWorkIds(i)
          Field(
            s"hop.${i + 1}",
            s"Hop ${i + 1}",
            Some(
              s"${Fmt.nameOf(names, x)} - ${Fmt.nameOf(names, y)}, joint works " +
                s"${p.edgeWeights(i).flatMap(Fmt.dec).getOrElse(Fmt.Missing)}, edge " +
                s"${edge.getOrElse(Fmt.Missing)}, first supporting work ${work.getOrElse(Fmt.Missing)}"
            ),
            p.pathId :: x :: y :: (edge.toList ++ work.toList)
          )
        }
        val fields = List(
          Field("status", "Search status", status, pid),
          Field("from", "From", Some(Fmt.nameOf(names, p.nodes.head)), pid :+ p.nodes.head),
          Field("to", "To", Some(Fmt.nameOf(names, p.nodes.last)), pid :+ p.nodes.last),
          Field("hops", "Hops", Some(hopCount.toString), pid ++ p.nodes),
          Field("minEdgeWeight", "Weakest hop, joint works", dbl(p.minEdgeWeight), pid),
          Field("pathCountCapped", "Path count capped", p.pathCountCapped.map(Fmt.bool), pid)
        ) ++ hops
        build(
          DocKind.CollaborationPath,
          key,
          p.pathId,
          Some(p.window),
          TemplateIds.CollaborationPath,
          TemplateVersions.CollaborationPath,
          params.asMap,
          s"Collaboration path ${p.pathId}, window ${p.window}",
          fields,
          input,
          input.sourceIds
        )
      }

  /** Bibliographic summary of one work: title, year, DOI, venue, sources and authors. It never
    * describes content: there is no abstract in any source record. Which works are "representative"
    * of a researcher is not decided here (no computed ranking exists).
    *
    * Text permission is decided over every source of the input run, as for profiles (N2): the text
    * also carries author names (`nodes_researcher`) and venue names (`nodes_venue`), whose rows
    * record no source, so the work's own `sources` would not cover them.
    */
  def workSummary(
      w: WorkNode,
      authored: List[AuthoredEdge],
      names: Map[String, String],
      venues: Map[String, String],
      params: TemplateParams
  )(using input: InputRun): Result =
    val mine = authored.filter(_.workId == w.workId)
    val errs = params.errors ++ input.errors ++ idErrors("workId", w.workId, EvidenceKind.Work) ++
      w.sources.flatMap(Validation.token("sources", _)).map(_.message) ++
      w.sources
        .filterNot(input.sourceIds.contains)
        .map(src => s"work source $src is not an input of run ${input.runId.value}") ++
      w.venueId.toList.flatMap(idErrors("venueId", _, EvidenceKind.Venue)) ++
      mine.flatMap(a => idErrors("author", a.researcherId, EvidenceKind.Researcher))
    if errs.nonEmpty then Left(errs)
    else
      val wid     = List(w.workId)
      val authors = mine
        .sortBy(a => (a.position.getOrElse(Long.MaxValue), a.researcherId))(using
          Ordering.Tuple2(Ordering.Long, IdOrder)
        )
      val shown  = authors.take(params.maxAuthors)
      val listed = shown.zipWithIndex.map { (a, i) =>
        Field(
          s"author.${i + 1}",
          s"Author ${i + 1}",
          Some(
            s"${Fmt.nameOf(names, a.researcherId)}, position ${a.position.fold(Fmt.Missing)(_.toString)}, role ${a.role.flatMap(Fmt.clean).getOrElse(Fmt.Missing)}"
          ),
          List(w.workId, a.researcherId)
        )
      }
      val yearRange = (w.yearMin, w.yearMax) match
        case (Some(a), Some(b)) => Some(s"$a-$b")
        case _                  => None
      val fields = List(
        Field("title", "Title", w.title.flatMap(Fmt.clean), wid),
        Field("year", "Year", lng(w.year), wid),
        Field("yearRange", "Year range across sources", yearRange, wid),
        Field("yearsDisagree", "Sources disagree on year", w.yearsDisagree.map(Fmt.bool), wid),
        Field("doi", "DOI", w.doi.flatMap(Fmt.clean), wid),
        Field(
          "venue",
          "Venue",
          w.venueId.map(v =>
            s"${venues.get(v).flatMap(Fmt.clean).getOrElse(s"name ${Fmt.Missing}")} [$v]"
          ),
          wid ++ w.venueId.toList
        ),
        Field(
          "sources",
          "Sources",
          Option.when(w.sources.nonEmpty)(
            w.sources.flatMap(Fmt.clean).distinct.sorted.mkString(", ")
          ),
          wid
        ),
        Field(
          "derived.authorsListed",
          "Authors listed (derived by rag, not a Spark column)",
          Some(s"${shown.size} of ${authors.size} authorship rows, by position then ID"),
          wid,
          derived = true
        )
      ) ++ listed
      Right(
        build(
          DocKind.WorkSummary,
          w.workId,
          w.workId,
          None,
          TemplateIds.WorkSummary,
          TemplateVersions.WorkSummary,
          params.asMap,
          s"Work summary ${w.workId}",
          fields,
          input,
          input.sourceIds
        )
      )
