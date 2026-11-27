package scholarchain.rag

import scholarchain.core.*
import scholarchain.core.Ids.ResearcherId
import scholarchain.storage.QueryTemplate

/** One candidate identity, with the context a person needs to tell candidates apart. */
final case class Candidate(
    researcherId: String,
    displayName: String,
    nameVariants: List[String],
    sourceIds: List[String],
    affiliations: List[String],
    coauthorIds: List[String],
    resolutionConfidence: Option[Double],
    unresolvedPairCount: Option[Long],
    conflictPairCount: Option[Long],
    step: String
):
  def toJson: ujson.Obj = ujson.Obj(
    "researcherId"         -> researcherId,
    "displayName"          -> displayName,
    "sourceIds"            -> ujson.Arr.from(sourceIds.map(ujson.Str(_))),
    "affiliations"         -> ujson.Arr.from(affiliations.map(ujson.Str(_))),
    "coauthorIds"          -> ujson.Arr.from(coauthorIds.map(ujson.Str(_))),
    "resolutionConfidence" -> resolutionConfidence.fold(ujson.Null)(ujson.Num(_)),
    "unresolvedPairCount"  -> unresolvedPairCount.fold(ujson.Null)(c => ujson.Num(c.toDouble)),
    "conflictPairCount"    -> conflictPairCount.fold(ujson.Null)(c => ujson.Num(c.toDouble))
  )

/** Outcome of resolving one name or ORCID iD from the question. */
enum Resolution:
  case Resolved(name: String, candidate: Candidate, basis: String)
  case Ambiguous(name: String, candidates: List[Candidate], reason: String)
  case NotFound(name: String, reason: String)

  def name: String

/** ResearcherResolverAgent. Resolves names and ORCID iDs to canonical researcher IDs using the
  * entity-resolution outputs (through [[ResearcherDirectory]]) and confirms each candidate in the
  * loaded graph. It never chooses silently:
  *
  *   - an ORCID iD in the question resolves to `rid:orcid:<iD>` only if that vertex exists;
  *   - a directory entry is kept only if its ID parses and its display name or a name variant
  *     normalizes to the asked name; it is CONFIRMED only if its vertex exists in the loaded graph
  *     run AND the vertex's own `displayName` or `nameVariants` normalize to the asked name (a
  *     directory that maps a name to another person's ID is refused, never trusted);
  *   - no confirmed candidate: NotFound; more than one: Ambiguous (all candidates, with
  *     affiliations and coauthors), unless exactly one candidate carries an ORCID iD written in the
  *     question;
  *   - a confirmed candidate next to a REFUSED one (name mismatch, read failure, deadline, stale
  *     run) is Ambiguous: the refused entry may be the person asked about, so nothing is picked;
  *   - one candidate with conflicting entity-resolution pairs, with an UNKNOWN conflict count, or
  *     with a recorded resolution confidence that is below `minIdentityConfidence` or not a finite
  *     number: Ambiguous. Pair counts come from the directory entry and from the confirmed vertex
  *     (`unresolvedPairCount` / `conflictPairCount`, loaded from the Spark `nodes_researcher`
  *     export); the larger known value wins, a malformed vertex value makes the count unknown, and
  *     an unknown count is never shown or used as 0. An unknown conflict count is Ambiguous because
  *     a known positive one is (the fail-closed choice: a person with possibly conflicting mentions
  *     is never picked silently);
  *   - a directory result at the lookup bound (`maxCandidates + 1`) is Ambiguous: more people may
  *     carry the name than were shown;
  *   - a directory that throws or returns no list is a failed lookup (NotFound), never a guess.
  */
final class ResearcherResolver(
    directory: ResearcherDirectory,
    graph: BoundedGraph,
    run: GraphRunContext,
    limits: RagLimits
):
  private def runId: String = run.runId.value

  private def vertex(rid: String): Either[String, (NodeView, String)] =
    graph.readCurrent(QueryTemplate.ResearcherById, Map("researcherId" -> rid), runId).flatMap {
      r =>
        r.rows match
          case Nil if r.stale > 0 => Left(s"vertex $rid is not from graph run ${run.runId.value}")
          case Nil                => Left(s"no vertex $rid in the loaded graph")
          case row :: _           =>
            GraphDecode.node(row, "researcher").flatMap { n =>
              if n.id != rid then Left(s"graph returned ${n.id} for $rid")
              else if !n.str("loadRunId").contains(run.runId.value) then
                Left(s"vertex $rid is not from graph run ${run.runId.value}")
              else Right((n, r.step))
            }
    }

  /** The asked name must be one of the VERTEX's own names, not only the directory entry's. */
  private def vertexNamed(n: NodeView, norm: String): Boolean =
    val variants = n.props.get("nameVariants").flatMap(GraphDecode.strList).getOrElse(Nil)
    (n.str("displayName").toList ++ variants).exists(v => v != null && Names.normalize(v) == norm)

  /** A refused directory entry shown as a candidate: the directory's name, no graph context. */
  private def unchecked(e: DirectoryEntry): Candidate =
    Candidate(
      e.researcherId,
      Option(e.displayName).getOrElse(e.researcherId),
      Option(e.nameVariants).getOrElse(Nil),
      Option(e.sourceIds).getOrElse(Nil),
      Nil,
      Nil,
      e.resolutionConfidence,
      Option(e.unresolvedPairCount).flatten,
      Option(e.conflictPairCount).flatten,
      "directory:unconfirmed"
    )

  private def confidenceTooLow(c: Candidate): Boolean =
    c.resolutionConfidence.exists(x => x.isNaN || x.isInfinite || x < limits.minIdentityConfidence)

  /** A pair count of the confirmed vertex: `Right(None)` when the vertex has no such property,
    * `Left` when the property is present but not a non-negative whole number.
    */
  private def vertexCount(n: NodeView, k: String): Either[String, Option[Long]] =
    n.props.get(k) match
      case None | Some(ujson.Null)                                  => Right(None)
      case Some(ujson.Num(d)) if d >= 0 && d.isWhole && d <= 9.0e15 => Right(Some(d.toLong))
      case Some(other) => Left(s"vertex property $k is not a count: $other")

  /** The pair count shown and used: the larger KNOWN value of the directory entry and the vertex;
    * `None` (not recorded) when neither knows it, or when the vertex value is malformed.
    */
  private def pairCount(fromDirectory: Option[Long], n: NodeView, k: String): Option[Long] =
    vertexCount(n, k) match
      case Left(_)  => None
      case Right(v) => (Option(fromDirectory).flatten.toList ++ v.toList).maxOption

  /** Affiliations and coauthors that help a person tell candidates apart. Only rows of the
    * request's graph run are shown (Phase 11b C-F1): `readCurrent` refuses a row whose edge,
    * researcher, institution or coauthor stamp is another run's, and records the stale gap.
    */
  private def context(e: DirectoryEntry, n: NodeView, step: String): Candidate =
    val affs = graph
      .readCurrent(QueryTemplate.AffiliationsOf, Map("researcherId" -> e.researcherId), runId)
      .toOption
      .toList
      .flatMap(_.rows.flatMap(GraphDecode.affiliation(_).toOption))
      .map(a => a.name.fold(a.institutionId)(nm => s"$nm (${a.institutionId})"))
      .take(3)
    val coas = graph
      .readCurrent(QueryTemplate.CoauthorsOf, Map("researcherId" -> e.researcherId), runId)
      .toOption
      .toList
      .flatMap(_.rows.flatMap(GraphDecode.coauthor(_).toOption))
      .map(_.coauthorId)
      .distinct
      .sorted(using IdOrder)
      .take(3)
    Candidate(
      e.researcherId,
      n.str("displayName").getOrElse(e.displayName),
      e.nameVariants,
      e.sourceIds,
      affs,
      coas,
      e.resolutionConfidence,
      pairCount(e.unresolvedPairCount, n, "unresolvedPairCount"),
      pairCount(e.conflictPairCount, n, "conflictPairCount"),
      step
    )

  private def nameMatches(e: DirectoryEntry, norm: String): Boolean =
    (e.displayName :: e.nameVariants).exists(v => v != null && Names.normalize(v) == norm)

  def resolveOrcid(orcid: String): Resolution =
    val rid = s"rid:orcid:$orcid"
    if ResearcherId.parse(rid).isLeft then Resolution.NotFound(orcid, "not a valid ORCID iD")
    else
      vertex(rid) match
        case Left(e)          => Resolution.NotFound(orcid, e)
        case Right((n, step)) =>
          val e =
            DirectoryEntry(
              rid,
              n.str("displayName").getOrElse(orcid),
              Nil,
              List(rid),
              None,
              None,
              None
            )
          Resolution.Resolved(orcid, context(e, n, step), "orcid_in_question")

  def resolveName(name: String, orcids: List[String]): Resolution =
    val norm   = Names.normalize(name)
    val lookup =
      try
        directory.byName(norm, limits.maxCandidates + 1) match
          case Right(null) => Left("the directory returned no list")
          case Right(es)   => Right(es)
          case Left(f)     => Left(Redact.short(String.valueOf(f.message)))
      catch case scala.util.control.NonFatal(e) => Left(s"threw ${e.getClass.getSimpleName}")
    lookup match
      case Left(f)        => Resolution.NotFound(name, s"directory lookup failed: $f")
      case Right(entries) =>
        val atBound = entries.size > limits.maxCandidates
        val matched = entries
          .filter(e =>
            e != null && ResearcherId.parse(e.researcherId).isRight && nameMatches(e, norm)
          )
          .distinctBy(_.researcherId)
          .take(limits.maxCandidates)
        // Left: refused (the entry, its graph context when the vertex was read, the reason)
        val checked: List[Either[(DirectoryEntry, Option[Candidate], String), Candidate]] =
          matched.map { e =>
            vertex(e.researcherId) match
              case Left(why)                               => Left((e, None, why))
              case Right((n, st)) if !vertexNamed(n, norm) =>
                val shown = Redact.short(n.str("displayName").getOrElse("(no display name)"), 80)
                Left(
                  (
                    e,
                    Some(context(e, n, st)),
                    s"vertex ${e.researcherId} is named '$shown' in the graph, not '$name'"
                  )
                )
              case Right((n, st)) => Right(context(e, n, st))
          }
        val confirmed = checked.collect { case Right(c) => c }
        val refused   = checked.collect { case Left(r) => r }
        val reasons   = refused.map(_._3)
        val byOrcid   = confirmed.filter(c => orcids.exists(o => c.researcherId == s"rid:orcid:$o"))
        confirmed match
          case Nil if refused.nonEmpty =>
            Resolution.NotFound(
              name,
              s"directory candidates for '$name' are not usable: ${reasons.mkString("; ")}"
            )
          case Nil => Resolution.NotFound(name, s"no researcher named '$name' in the loaded graph")
          case _ if byOrcid.size == 1 =>
            Resolution.Resolved(name, byOrcid.head, "name_and_orcid_in_question")
          case _ if atBound =>
            Resolution.Ambiguous(
              name,
              confirmed,
              s"more than ${limits.maxCandidates} researchers carry this name"
            )
          case _ if refused.nonEmpty =>
            Resolution.Ambiguous(
              name,
              confirmed ++ refused.map((e, c, _) => c.getOrElse(unchecked(e))),
              s"${refused.size} of ${matched.size} directory candidates could not be confirmed, so none is chosen: ${reasons.mkString("; ")}"
            )
          case List(c) if c.conflictPairCount.forall(_ > 0) =>
            Resolution.Ambiguous(
              name,
              List(c),
              c.conflictPairCount.fold(
                "entity-resolution conflict pairs are not recorded for this researcher, so the identity is not confirmed"
              )(k => s"entity resolution recorded $k conflicting mention pairs")
            )
          case List(c) if confidenceTooLow(c) =>
            Resolution.Ambiguous(
              name,
              List(c),
              s"resolution confidence ${c.resolutionConfidence.get} is below ${limits.minIdentityConfidence} or not a finite number"
            )
          case List(c) => Resolution.Resolved(name, c, "unique_name_match")
          case cs      => Resolution.Ambiguous(name, cs, s"${cs.size} researchers carry this name")

  def resolveAll(plan: RagPlan): List[Resolution] =
    val byOrcid = plan.orcids.map(resolveOrcid)
    val byName  = plan.names.map(resolveName(_, plan.orcids))
    // an ORCID that only disambiguated a name is not a second subject
    val nameIds = byName.collect { case r: Resolution.Resolved => r.candidate.researcherId }.toSet
    byName ++ byOrcid.filter {
      case r: Resolution.Resolved => !nameIds.contains(r.candidate.researcherId)
      case _                      => true
    }
