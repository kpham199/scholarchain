package scholarchain.rag

import scholarchain.core.*
import scholarchain.core.Validation.validated
import scholarchain.storage.{Clock, GraphReader}

enum AnswerStatus(val wire: String):
  case Answered  extends AnswerStatus("answered")
  case Abstained extends AnswerStatus("abstained")
  case Refused   extends AnswerStatus("refused")

/** Why the runtime abstained or refused. Codes are stable wire values. */
final case class Abstention(code: String, detail: String)

object AbstainCodes:
  val QuestionInvalid          = "question_invalid"
  val PlanInvalid              = "plan_invalid"
  val WindowNotComputed        = "window_not_computed"
  val TemporalNeedsTwoWindows  = "temporal_needs_two_windows"
  val IdentityNotFound         = "identity_not_found"
  val IdentityAmbiguous        = "identity_ambiguous"
  val SubjectMissing           = "subject_missing"
  val PathNeedsTwo             = "path_needs_two_researchers"
  val GlobalRankingUnsupported = "global_ranking_unsupported"
  val TopicFilterUnsupported   = "topic_filter_unsupported"
  val NoEvidence               = "no_evidence"
  val SynthesisInvalid         = "synthesis_output_invalid"
  val NoVerifiedClaims         = "no_verified_claims"
  val AuditFailed              = "audit_failed"
  val VenueFilterUnsupported   = "venue_filter_unsupported"
  val ContextBudgetExceeded    = "context_budget_exceeded"
  val InternalError            = "internal_error"

/** One audit record (format [[SchemaVersions.Audit]]): plan, resolved IDs, evidence IDs, metric
  * version, graph run, prompt and model versions, token counts (when the model reports them), graph
  * reads, latency, verification results and the answer hash. The question itself is stored only as
  * its SHA-256 and length.
  */
final case class AuditRecord(
    requestId: String,
    answerSha256: String,
    status: AnswerStatus,
    body: ujson.Obj
):
  def json: String = ujson.write(body)

/** The answer of one request. `text` is composed deterministically: VERIFIED and
  * PARTIALLY_SUPPORTED graph claims are restated from the cited evidence (never the model's
  * wording), VERIFIED semantic claims are quoted as attributed, untrusted descriptive context, and
  * every other claim is listed as not presented as fact ([[ClaimRendering]]). A refused answer
  * carries no claims and no bundle.
  */
final case class RagAnswer(
    requestId: String,
    status: AnswerStatus,
    text: String,
    claims: List[VerifiedClaim],
    abstentions: List[Abstention],
    ambiguous: List[Resolution.Ambiguous],
    identities: List[ResolvedIdentity],
    plan: Option[RagPlan],
    bundle: Option[RagBundle],
    llmCalls: List[LlmCallRecord],
    graphReads: List[GraphReadLog],
    latencyMs: Long,
    answerSha256: String,
    provenance: Map[String, String],
    audit: AuditRecord
):
  def verified: List[VerifiedClaim] = claims.filter(_.verdict == Verdict.Verified)

  /** The core [[AnswerResponse]]. Verdict mapping: VERIFIED to supported (confidence 1.0),
    * PARTIALLY_SUPPORTED to partially_supported (0.5), UNSUPPORTED and CONFLICTING to unsupported
    * (0.0). Confidence is the verifier's outcome, not a model probability.
    */
  def toCore(
      codeVersion: String,
      input: Provenance
  ): Either[List[ValidationError], AnswerResponse] =
    val p = Provenance(
      input.datasetId,
      input.datasetVersion,
      codeVersion,
      provenance,
      s"audit:$requestId"
    )
    // only an answered response presents claims; an abstained one reports every claim as
    // unsupported, and a refused one (for example an unaudited answer) carries none
    val presented = status == AnswerStatus.Answered
    val cs        = if status == AnswerStatus.Refused then Nil
    else
      claims.map { v =>
        val st   = if presented then v.verdict.core else VerificationStatus.Unsupported
        val conf = if !presented then 0.0
        else
          v.verdict match
            case Verdict.Verified           => 1.0
            case Verdict.PartiallySupported => 0.5
            case _                          => 0.0
        val ev = if st == VerificationStatus.Unsupported then
          v.claim.evidenceIds.filter(Validation.token("e", _).isEmpty)
        else v.supportingIds
        val text =
          if presented then ClaimRendering.coreText(v, bundle)
          else s"Not presented as fact: ${ClaimRendering.notPresented(v)}"
        AnswerClaim(AnswerClaim.SchemaVersion, v.claim.claimId, text, ev, st, conf, p)
      }
    AnswerResponse(
      AnswerResponse.SchemaVersion,
      plan.fold(s"plan-$requestId")(_.planId),
      bundle.fold(s"bundle-none-$requestId")(_.bundleId),
      text,
      cs,
      p
    ).validated

/** Runtime configuration. Model IDs come from configuration ([[RuntimeModels.fromDeployment]]), the
  * graph run from the load manifest ([[GraphRunContext.fromManifest]]), the code version from the
  * build (git commit). `graphRowLimit` MUST be the `storage.neptuneResultRowLimit` the
  * [[scholarchain.storage.ReadOnlyGraphReader]] applies, or truncation can be missed. It is
  * therefore derivable only from [[NeptuneSettings]]: the constructor (and so `apply` and `copy`)
  * is private, and [[RuntimeConfig.fromSettings]], which takes the same settings the reader is
  * built from, is the only way to build a config.
  */
final case class RuntimeConfig private (
    models: RuntimeModels,
    limits: RagLimits,
    run: GraphRunContext,
    graphRowLimit: Int,
    codeVersion: String
):
  def errors: List[String] =
    models.errors ++ limits.errors ++ run.errors ++
      Option.when(graphRowLimit < 1)("graphRowLimit must be >= 1").toList ++
      Option
        .when(!codeVersion.matches("[0-9a-f]{7,40}(-dirty)?"))("codeVersion must be a git commit")
        .toList

object RuntimeConfig:
  /** The config with the row limit taken from the reader's own [[NeptuneSettings]]. */
  def fromSettings(
      models: RuntimeModels,
      limits: RagLimits,
      run: GraphRunContext,
      neptune: NeptuneSettings,
      codeVersion: String
  ): RuntimeConfig =
    new RuntimeConfig(models, limits, run, neptune.resultRowLimit, codeVersion)

/** Every external dependency, behind a port. */
final case class RuntimeDeps(
    llm: LlmPort,
    graph: GraphReader,
    directory: ResearcherDirectory,
    semantic: SemanticSource,
    audit: AuditSink,
    clock: Clock
)

/** Fixed explanations of the collaboration measures (metric-glossary-v1). Appended when an answer
  * touches two or more of the dimensions, so that breadth, intensity, team size, connectivity and
  * bridge importance are never conflated. Fixed text: no model writes it.
  */
object MetricGlossary:
  val Version                                     = "metric-glossary-v1"
  val groups: List[(String, Set[String], String)] = List(
    (
      "breadth",
      Set("distinct_coauthors", "coauthors_listed"),
      "Breadth (distinct_coauthors) counts different coauthors; it says nothing about how often they worked together."
    ),
    (
      "intensity",
      Set("weighted_degree", "joint_publications"),
      "Intensity (weighted_degree, joint_publications) counts joint publications, so repeated collaboration with the same people raises it."
    ),
    (
      "team size",
      Set("mean_team_size", "max_team_size", "team_size_sum"),
      "Team size (mean_team_size, max_team_size) describes the author lists of the researcher's works, not their network."
    ),
    (
      "connectivity",
      Set(
        "component_id",
        "component_size",
        "coreness",
        "shortest_path",
        "path_length",
        "path_exists"
      ),
      "Connectivity (components, coreness, paths) describes reachability in the coauthorship graph of the window."
    ),
    (
      "bridge importance",
      MetricDefs.bridgeMeasures.map(_.attribute).toSet,
      "Bridge importance (participation_coefficient, cross_community_degree) measures how a researcher's coauthors spread over communities; a high direct degree does not make a researcher a bridge."
    )
  )

  def lines(attributes: Set[String]): List[String] =
    val hit = groups.filter((_, attrs, _) =>
      attributes.exists(a => attrs.exists(x => a == x || a.endsWith(x)))
    )
    if hit.size >= 2 then hit.map(_._3) else Nil

/** The collaboration-analysis workflow: plan, resolve, collect (metrics, paths, communities,
  * rankings, semantic context), build the bounded evidence bundle, synthesize, verify, audit.
  */
final class CollaborationRuntime private[rag] (
    deps: RuntimeDeps,
    cfg: RuntimeConfig,
    // package-private test seam only: callers outside `rag` always get the real ClaimVerifier, so
    // no caller can swap verification out
    verify: (DraftClaim, RagBundle) => VerifiedClaim
):
  def this(deps: RuntimeDeps, cfg: RuntimeConfig) = this(deps, cfg, ClaimVerifier.verify)

  require(cfg.errors.isEmpty, s"invalid runtime config: ${cfg.errors.mkString("; ")}")
  // v2: rule 6 (disagreeing cited facts), mislabelled-measure and stray-name checks
  val VerifierVersion = "claim-verifier-v2"

  private val planner       = QueryPlanner(deps.llm, cfg.models, cfg.limits)
  private val synthesizer   = AnswerSynthesizer(deps.llm, cfg.models, cfg.limits)
  private val semanticAgent = SemanticContextAgent(deps.semantic, cfg.limits)

  /** What is known so far, for the exception boundary of [[answer]]. */
  private final class Trace:
    var plan: Option[RagPlan]      = None
    var calls: List[LlmCallRecord] = Nil
    var partial: Partial           = Partial()

  /** The clock is a port too: a failing clock gives no reading (latency is then recorded as -1). */
  private def now(): Option[Long] =
    try Some(deps.clock.nowMillis())
    catch case scala.util.control.NonFatal(_) => None

  /** Answers one question. Never throws for a failing or misbehaving dependency: any exception from
    * a port or a stage ends in an abstention (`internal_error`) that is audited like every other
    * answer.
    */
  def answer(question: String, requestId: String): RagAnswer =
    val start = now().getOrElse(0L)
    val rid   =
      if Validation.token("requestId", requestId).isEmpty then requestId else "invalid-request-id"
    val trace = Trace()
    try answerTraced(question, rid, start, trace)
    catch
      case scala.util.control.NonFatal(e) =>
        val why = List(
          Abstention(
            AbstainCodes.InternalError,
            s"a runtime stage failed (${e.getClass.getSimpleName}); nothing is presented as fact"
          )
        )
        try
          finish(
            rid,
            question,
            start,
            AnswerStatus.Abstained,
            why,
            trace.plan,
            trace.calls,
            trace.partial.copy(claims = Nil)
          )
        catch
          case scala.util.control.NonFatal(_) =>
            finish(rid, question, start, AnswerStatus.Abstained, why, None, Nil)

  private def answerTraced(question: String, rid: String, start: Long, trace: Trace): RagAnswer =
    val planId              = s"plan-$rid"
    val (planRes, planCall) = planner.plan(question, planId, cfg.run.windows)
    val calls               = planCall.toList
    trace.calls = calls
    trace.plan = planRes.toOption
    planRes match
      case Left(es) if planCall.isEmpty =>
        finish(
          rid,
          question,
          start,
          AnswerStatus.Refused,
          List(Abstention(AbstainCodes.QuestionInvalid, es.mkString("; "))),
          None,
          calls
        )
      case Left(es) =>
        finish(
          rid,
          question,
          start,
          AnswerStatus.Abstained,
          List(Abstention(AbstainCodes.PlanInvalid, es.take(5).mkString("; "))),
          None,
          calls
        )
      case Right(plan) => withPlan(rid, question, start, plan, calls, trace)

  private def withPlan(
      rid: String,
      question: String,
      start: Long,
      plan: RagPlan,
      calls: List[LlmCallRecord],
      trace: Trace
  ): RagAnswer =
    val run    = cfg.run
    val window = plan.window.getOrElse(run.defaultWindow)
    val badWin = (window :: plan.compareWindows).filterNot(run.windows.contains)
    val ops    = plan.ops.toSet
    def abstain(code: String, detail: String, extra: Partial = Partial()) =
      finish(
        rid,
        question,
        start,
        AnswerStatus.Abstained,
        List(Abstention(code, detail)),
        Some(plan),
        calls,
        extra
      )
    if badWin.nonEmpty then
      abstain(
        AbstainCodes.WindowNotComputed,
        s"windows ${badWin.mkString(", ")} are not computed by graph run ${run.runId.value} (computed: ${run.windows.mkString(", ")})"
      )
    else if ops.contains(PlanOp.TemporalComparison) && plan.compareWindows.size != 2 then
      abstain(
        AbstainCodes.TemporalNeedsTwoWindows,
        "a temporal comparison needs two windows written in the question"
      )
    else if plan.venue.isDefined then
      // no graph template carries venues: an unfiltered answer would imply a filter was applied
      abstain(
        AbstainCodes.VenueFilterUnsupported,
        "the graph templates have no venue relation, so a venue filter cannot be applied; ask without the venue"
      )
    else
      val graph = BoundedGraph(
        deps.graph,
        plan.graphTemplates.toSet,
        cfg.graphRowLimit,
        deps.clock,
        start + cfg.limits.graphDeadlineMs
      )
      val resolver   = ResearcherResolver(deps.directory, graph, run, cfg.limits)
      val res        = resolver.resolveAll(plan)
      val resolved   = res.collect { case r: Resolution.Resolved => r }
      val ambiguous  = res.collect { case a: Resolution.Ambiguous => a }
      val notFound   = res.collect { case n: Resolution.NotFound => n }
      val identities = resolved.map(r =>
        ResolvedIdentity(
          r.name,
          r.candidate.researcherId,
          r.candidate.displayName,
          r.basis,
          r.candidate.resolutionConfidence,
          r.candidate.unresolvedPairCount,
          r.candidate.step
        )
      )
      val ids = identities.map(_.researcherId).distinct
      val p0  = Partial(ambiguous = ambiguous, identities = identities, graph = Some(graph))
      trace.partial = p0
      val rankingOps = Set(PlanOp.ResearcherRanking, PlanOp.BridgeRanking)
      val graphOps   = ops -- Set(PlanOp.TopicFilter, PlanOp.SemanticExplanation)
      if notFound.nonEmpty then
        abstain(
          AbstainCodes.IdentityNotFound,
          notFound.map(n => s"'${n.name}': ${n.reason}").mkString("; "),
          p0
        )
      else if ambiguous.nonEmpty then
        abstain(
          AbstainCodes.IdentityAmbiguous,
          ambiguous.map(a => s"'${a.name}': ${a.reason}").mkString("; "),
          p0
        )
      else if ids.isEmpty && graphOps.exists(rankingOps.contains) then
        abstain(
          AbstainCodes.GlobalRankingUnsupported,
          "a ranking over the whole graph needs a ranking query template that the storage module does not provide; name the researchers to rank, or one researcher to rank with their coauthors",
          p0
        )
      else if ids.isEmpty && ops.contains(PlanOp.TopicFilter) then
        abstain(
          AbstainCodes.TopicFilterUnsupported,
          "the graph templates have no topic relation, and semantic similarity is not proof of a topic; name a researcher to get descriptive context",
          p0
        )
      else if ids.isEmpty && graphOps.nonEmpty then
        abstain(
          AbstainCodes.SubjectMissing,
          s"operations ${graphOps.map(_.wire).toList.sorted.mkString(", ")} need a named researcher",
          p0
        )
      else if ops.contains(PlanOp.ShortestPath) && ids.size != 2 then
        abstain(
          AbstainCodes.PathNeedsTwo,
          s"a path needs exactly two researchers, got ${ids.size}",
          p0
        )
      else collect(rid, question, start, plan, calls, window, ids, identities, graph, p0, trace)

  private def collect(
      rid: String,
      question: String,
      start: Long,
      plan: RagPlan,
      calls: List[LlmCallRecord],
      window: String,
      ids: List[String],
      identities: List[ResolvedIdentity],
      graph: BoundedGraph,
      p0: Partial,
      trace: Trace
  ): RagAnswer =
    val lk        = GraphLookups(graph, cfg.run, cfg.limits)
    val metrics   = CollaborationMetricsAgent(lk)
    val paths     = PathFinderAgent(lk)
    val community = CommunityAnalystAgent(lk, metrics)
    val ranking   = RankingAgent(lk, metrics)
    val temporal  = TemporalAgent(metrics)
    val coauthors = CoauthorAgent(lk, metrics)
    val ops       = plan.ops

    val identityFacts = Collected(
      identities.map(i =>
        Fact(
          ClaimType.Identity,
          i.researcherId,
          "display_name",
          Some(i.displayName),
          None,
          List(i.researcherId),
          i.step,
          0,
          s"resolved from '${i.name}' by ${i.basis}; resolution confidence ${i.confidence.fold("not recorded")(_.toString)}; unresolved mention pairs ${i.unresolvedPairCount.fold("not recorded")(_.toString)}"
        )
      ),
      identities
        .filter(_.unresolvedPairCount.forall(_ > 0))
        .map(i =>
          Gap(
            "identity_uncertain",
            i.unresolvedPairCount.fold(
              s"${i.researcherId}: unresolved mention pairs are not recorded in entity resolution"
            )(k => s"${i.researcherId}: $k unresolved mention pairs in entity resolution")
          )
        )
    )

    def perOp(op: PlanOp): Collected = op match
      case PlanOp.CoauthorBreadth =>
        Collected.all(
          ids.map(r =>
            metrics.metrics(
              r,
              window,
              List(
                MetricDefs.DistinctCoauthors,
                MetricDefs.WeightedDegree,
                MetricDefs.Publications,
                MetricDefs.MeanTeamSize
              ),
              0
            )
          )
        )
      case PlanOp.MaxTeamSize     => Collected.all(ids.map(metrics.maxTeam(_, window)))
      case PlanOp.DirectCoauthors =>
        if ops.contains(PlanOp.InstitutionFilter) && plan.institution.isDefined then Collected.empty
        else Collected.all(ids.map(coauthors.direct(_, window)))
      case PlanOp.InstitutionFilter =>
        plan.institution match
          case Some(inst) => Collected.all(ids.map(coauthors.atInstitution(_, window, inst)))
          case None       =>
            Collected.gap(
              "institution_missing",
              "an institution filter was planned without an institution"
            )
      case PlanOp.ShortestPath =>
        val (a, b) = (ids(0), ids(1))
        val found  = paths.shortest(a, b, window)
        val comps  = Collected.all(
          ids.map(
            metrics.metrics(_, window, List(MetricDefs.ComponentId, MetricDefs.ComponentSize), 1)
          )
        )
        val cf     = comps.facts.filter(_.attribute == MetricDefs.ComponentId.attribute)
        val byComp =
          if found.facts.exists(_.attribute == "path_exists") then Collected.empty
          else
            (cf.find(_.subjects == List(a)), cf.find(_.subjects == List(b))) match
              case (Some(x), Some(y))
                  if x.value.isDefined && y.value.isDefined && x.value != y.value =>
                Collected(
                  List(
                    Fact.derived(
                      ClaimType.Path,
                      List(a, b),
                      "path_exists",
                      Some("false"),
                      Some(window),
                      List(x, y),
                      0,
                      "the researchers are in different connected components of the window, so no path exists at any length"
                    )
                  ),
                  Nil
                )
              case _ => Collected.empty
        found ++ comps ++ byComp
      case PlanOp.ComponentLookup =>
        val c = Collected.all(
          ids.map(
            metrics.metrics(
              _,
              window,
              List(MetricDefs.ComponentId, MetricDefs.ComponentSize, MetricDefs.Coreness),
              0
            )
          )
        )
        val same = ids match
          case List(a, b) =>
            val cf = c.facts.filter(_.attribute == MetricDefs.ComponentId.attribute)
            (cf.find(_.subjects == List(a)), cf.find(_.subjects == List(b))) match
              case (Some(x), Some(y)) if x.value.isDefined && y.value.isDefined =>
                Collected(
                  List(
                    Fact.derived(
                      ClaimType.Component,
                      List(a, b),
                      "same_component",
                      Some((x.value == y.value).toString),
                      Some(window),
                      List(x, y),
                      0,
                      "compares the stored component IDs"
                    )
                  ),
                  Nil
                )
              case _ => Collected.empty
          case _ => Collected.empty
        c ++ same
      case PlanOp.CommunityComparison =>
        val c = Collected.all(ids.map(community.analyse(_, window)))
        c ++ (ids match
          case List(a, b) => community.sameCommunity(a, b, c.facts, window)
          case _          => Collected.empty)
      case PlanOp.BridgeRanking =>
        val (scope, note, gaps) = ranking.scopeOf(ids, window)
        Collected(Nil, gaps) ++ ranking.rank(scope, note, window, MetricDefs.Participation) ++
          ranking.rank(scope, note, window, MetricDefs.DistinctCoauthors) ++
          Collected.all(
            scope.map(
              metrics.metrics(
                _,
                window,
                List(MetricDefs.IsBridge, MetricDefs.CrossCommunityDegree),
                1
              )
            )
          )
      case PlanOp.ResearcherRanking =>
        val (scope, note, gaps) = ranking.scopeOf(ids, window)
        Collected(Nil, gaps) ++ ranking.rank(
          scope,
          note,
          window,
          plan.rankingMetric.getOrElse(MetricDefs.DistinctCoauthors)
        )
      case PlanOp.TemporalComparison =>
        Collected.all(ids.map(temporal.compare(_, plan.compareWindows(0), plan.compareWindows(1))))
      case PlanOp.TopicFilter =>
        Collected.gap(
          AbstainCodes.TopicFilterUnsupported,
          s"topic '${plan.topic.getOrElse("")}': the graph templates have no topic relation; only descriptive semantic context is shown, and it is not proof of a topic"
        )
      case PlanOp.SemanticExplanation => Collected.empty

    // a topic the planner read from the question but no operation applies is a recorded gap, so
    // the answer never implies that a topic filter was applied
    val topicGap =
      if plan.topic.isDefined && !ops.contains(PlanOp.TopicFilter) then
        Collected.gap(
          AbstainCodes.TopicFilterUnsupported,
          s"topic '${plan.topic.getOrElse("")}' was not applied: the graph templates have no topic relation"
        )
      else Collected.empty
    val collected = identityFacts ++ Collected.all(ops.map(perOp)) ++ topicGap
    val entityIds = ids ++ collected.facts
      .filter(f => f.attribute == MetricDefs.Community.attribute)
      .flatMap(_.value) ++
      collected.facts
        .filter(_.attribute == "shortest_path")
        .flatMap(_.refs.filter(_.startsWith("pth:")))
    val (descs, semGaps, semProv) =
      semanticAgent.collect(
        question,
        plan.vectorKinds,
        Some(window),
        entityIds.distinct.take(20),
        Some(start + cfg.limits.graphDeadlineMs) // the request deadline bounds retry sleeps
      )
    // C-F1: every read that refused rows of another graph run is a stale-data gap
    val readGaps =
      graph.log.flatMap(l =>
        l.error.map(e => Gap("graph_read_failed", s"${l.templateId}: $e"))
      ) ++ graph.staleGaps
    val prov   = provenance(plan, graph, semProv)
    val bundle = EvidenceBuilder.build(
      plan,
      identities,
      collected.facts,
      descs,
      collected.gaps ++ semGaps ++ readGaps,
      cfg.run,
      cfg.limits,
      prov,
      // the question travels with the bundle: its share of the budget is reserved up front
      reserveTokens = synthesizer.overheadTokens(question)
    )
    val p1 = p0.copy(bundle = Some(bundle), semanticProvenance = semProv)
    trace.partial = p1
    // N1: the measure of the string actually sent (the same chars/4 rule `fit` uses for the bundle
    // and `overheadTokens` for the rest), never the string wrapped as a JSON literal
    val sentTokens = EvidenceBuilder.estimateTextTokens(synthesizer.data(question, bundle))
    if bundle.graph.forall(_.fact.tpe == ClaimType.Identity) && bundle.semantic.isEmpty then
      finish(
        rid,
        question,
        start,
        AnswerStatus.Abstained,
        List(
          Abstention(
            AbstainCodes.NoEvidence,
            "the graph holds no evidence for the planned operations" +
              bundle.gaps.headOption.fold("")(g => s" (${g.code}: ${g.detail})")
          )
        ),
        Some(plan),
        calls,
        p1
      )
    else if sentTokens > cfg.limits.contextTokenBudget then
      // the hard bound is on what is actually sent, question included
      finish(
        rid,
        question,
        start,
        AnswerStatus.Abstained,
        List(
          Abstention(
            AbstainCodes.ContextBudgetExceeded,
            s"the synthesis input needs about $sentTokens tokens, over contextTokenBudget ${cfg.limits.contextTokenBudget}; nothing was sent to the model"
          )
        ),
        Some(plan),
        calls,
        p1
      )
    else
      val (synth, call) = synthesizer.synthesize(question, bundle)
      // N2: the synthesis call is in the trace at once, so an internal_error after it still audits it
      trace.calls = calls :+ call
      synth match
        case Left(es) =>
          finish(
            rid,
            question,
            start,
            AnswerStatus.Abstained,
            List(Abstention(AbstainCodes.SynthesisInvalid, es.take(5).mkString("; "))),
            Some(plan),
            calls :+ call,
            p1
          )
        case Right(drafts) =>
          val checked = drafts.map(verify(_, bundle))
          val usable  = checked.filter(c =>
            c.verdict == Verdict.Verified || c.verdict == Verdict.PartiallySupported
          )
          if usable.isEmpty then
            finish(
              rid,
              question,
              start,
              AnswerStatus.Abstained,
              List(
                Abstention(
                  AbstainCodes.NoVerifiedClaims,
                  s"none of ${checked.size} claims could be verified against the evidence"
                )
              ),
              Some(plan),
              calls :+ call,
              p1.copy(claims = checked)
            )
          else
            finish(
              rid,
              question,
              start,
              AnswerStatus.Answered,
              Nil,
              Some(plan),
              calls :+ call,
              p1.copy(claims = checked)
            )

  /** State gathered so far, for the final answer and the audit. */
  private final case class Partial(
      ambiguous: List[Resolution.Ambiguous] = Nil,
      identities: List[ResolvedIdentity] = Nil,
      graph: Option[BoundedGraph] = None,
      bundle: Option[RagBundle] = None,
      claims: List[VerifiedClaim] = Nil,
      semanticProvenance: Map[String, String] = Map.empty
  )

  private def provenance(
      plan: RagPlan,
      graph: BoundedGraph,
      sem: Map[String, String]
  ): Map[String, String] =
    base(Some(plan), Some(graph)) ++ sem

  private def base(plan: Option[RagPlan], graph: Option[BoundedGraph]): Map[String, String] =
    Map(
      "models.generationModelId" -> cfg.models.generationModelId,
      "schema.queryPlan"         -> SchemaVersions.QueryPlan,
      "schema.answerClaims"      -> SchemaVersions.AnswerClaims,
      "schema.evidenceBundle"    -> SchemaVersions.EvidenceBundle,
      "schema.audit"             -> SchemaVersions.Audit,
      "verifier.version"         -> VerifierVersion,
      "glossary.version"         -> MetricGlossary.Version,
      "graph.rowLimit"           -> cfg.graphRowLimit.toString,
      "codeVersion"              -> cfg.codeVersion
    ) ++ Prompts.all.flatMap(_.asProvenance) ++ cfg.limits.asProvenance ++ cfg.run.asProvenance ++
      plan
        .map(p => "plan.graphTemplates" -> p.graphTemplates.map(GraphTemplateIds.of).mkString(","))
        .toMap ++
      graph.map(g => "graph.templatesRun" -> g.log.map(_.templateId).distinct.mkString(",")).toMap

  /** The answer text. C-F3: every line passes [[AnswerText.line]], so no stored or model string can
    * start a new line, and every stored string inside a line is neutralised by [[AnswerText]] (text
    * values as `(stored text) "..."`), so it can never imitate a finding line or a citation.
    */
  private def compose(status: AnswerStatus, abst: List[Abstention], p: Partial): String =
    val b                     = new StringBuilder
    def line(s: String): Unit =
      b ++= AnswerText.line(s)
      b += '\n'
    val run                   = cfg.run
    def ids(v: VerifiedClaim) = s"[${v.supportingIds.mkString(", ")}]"
    line(s"Status: ${status.wire}. Graph run ${run.runId.value}; ${run.metricVersion}.")
    status match
      case AnswerStatus.Answered =>
        val verified = p.claims.filter(_.verdict == Verdict.Verified)
        val ver      = verified.filterNot(_.claim.tpe == ClaimType.Semantic)
        val sem      = verified.filter(_.claim.tpe == ClaimType.Semantic)
        val part     = p.claims.filter(_.verdict == Verdict.PartiallySupported)
        val not      = p.claims.filterNot(c =>
          c.verdict == Verdict.Verified || c.verdict == Verdict.PartiallySupported
        )
        // B2: the model's prose is never printed as a finding; facts are restated from evidence
        line(
          s"Verified findings (${ver.size} of ${p.claims.size} claims; restated from the cited graph evidence):"
        )
        ver.foreach(v => line(s"- ${ClaimRendering.graphFact(v, p.bundle)} ${ids(v)}"))
        if part.nonEmpty then
          line(
            "Partially supported (restated from the evidence; the model's wording was not fully supported):"
          )
          part.foreach(v => line(s"- ${ClaimRendering.graphFact(v, p.bundle)} ${ids(v)}"))
        if not.nonEmpty then
          line("Not presented as fact:")
          not.foreach(v => line(s"- ${ClaimRendering.notPresented(v)}"))
        val attrs = (ver ++ part).map(_.claim.attribute).toSet
        val gl    = MetricGlossary.lines(attrs)
        if gl.nonEmpty then
          line("Measures:")
          gl.foreach(l => line(s"- $l"))
        if sem.nonEmpty then
          line(
            "Descriptive context (quoted from retrieved descriptions; untrusted text, not verified graph facts and not proof of any coauthorship, path or metric):"
          )
          sem.foreach(v => line(s"- ${ClaimRendering.semanticQuote(v, p.bundle)} ${ids(v)}"))
      case _ =>
        abst.foreach(a => line(s"Reason (${a.code}): ${a.detail}"))
        p.ambiguous.foreach { a =>
          line(s"Candidates for '${a.name}' (not chosen):")
          a.candidates.foreach(c =>
            line(
              s"- ${AnswerText.value(c.researcherId)}: ${AnswerText.stored(c.displayName)}; affiliations ${AnswerText
                  .storedList(c.affiliations, "none stored")}; coauthors ${
                  if c.coauthorIds.isEmpty then "none stored"
                  else c.coauthorIds.map(AnswerText.value).mkString(", ")
                }; resolution confidence ${c.resolutionConfidence.fold("not recorded")(_.toString)}"
            )
          )
        }
        if p.claims.nonEmpty then
          line("Claims not presented as fact:")
          p.claims.foreach(v => line(s"- ${ClaimRendering.notPresented(v)}"))
        line("No claim is presented as fact.")
    p.identities.foreach(i =>
      line(
        s"Identity: '${i.name}' -> ${AnswerText.value(i.researcherId)} (${i.basis}; resolution confidence ${i.confidence
            .fold("not recorded")(_.toString)}; unresolved mention pairs ${i.unresolvedPairCount
            .fold("not recorded")(_.toString)})"
      )
    )
    p.bundle.toList.flatMap(_.gaps).foreach(g => line(s"Gap (${g.code}): ${g.detail}"))
    b.result().trim

  private def finish(
      rid: String,
      question: String,
      start: Long,
      status0: AnswerStatus,
      abst1: List[Abstention],
      plan: Option[RagPlan],
      calls: List[LlmCallRecord],
      p: Partial = Partial()
  ): RagAnswer =
    // abstention details may carry store or model text: bounded and control-free
    val abst0   = abst1.map(a => a.copy(detail = Redact.short(a.detail, 600)))
    val text0   = compose(status0, abst0, p)
    val sha0    = Hashing.sha256Hex(text0)
    val latency = now().fold(-1L)(t => math.max(0L, t - start))
    val prov    = p.bundle.fold(base(plan, p.graph))(_.provenance)
    def record(status: AnswerStatus, abst: List[Abstention], sha: String) =
      val q = Option(question).getOrElse("")
      AuditRecord(
        rid,
        sha,
        status,
        ujson.Obj(
          "format"         -> SchemaVersions.Audit,
          "requestId"      -> rid,
          "status"         -> status.wire,
          "questionSha256" -> Hashing.sha256Hex(q),
          "questionChars"  -> q.length,
          "plan"           -> plan.fold(ujson.Null)(_.toJson),
          "resolvedIds"    -> ujson.Arr.from(p.identities.map(i => ujson.Str(i.researcherId))),
          "ambiguous"      -> ujson.Arr.from(
            p.ambiguous.map(a =>
              ujson.Obj(
                "name"       -> a.name,
                "candidates" -> ujson.Arr.from(a.candidates.map(c => ujson.Str(c.researcherId)))
              )
            )
          ),
          "bundleId"    -> p.bundle.fold(ujson.Null)(b => ujson.Str(b.bundleId)),
          "evidenceIds" -> ujson.Arr.from(p.bundle.toList.flatMap(_.evidenceIds).map(ujson.Str(_))),
          "graphRunId"  -> cfg.run.runId.value,
          "metricVersion" -> cfg.run.metricVersion,
          "llmCalls"      -> ujson.Arr.from(calls.map(_.toJson)),
          "graphReads"    -> ujson.Arr.from(
            p.graph.toList
              .flatMap(_.log)
              .map(l =>
                ujson.Obj(
                  "step"       -> l.step,
                  "templateId" -> l.templateId,
                  "rows"       -> l.rows,
                  "truncated"  -> l.truncated,
                  "error"      -> l.error.fold(ujson.Null)(ujson.Str(_))
                )
              )
          ),
          "latencyMs"    -> latency.toDouble,
          "verification" -> ujson.Arr.from(
            p.claims.map(v =>
              ujson.Obj(
                "claimId"     -> v.claim.claimId,
                "verdict"     -> v.verdict.wire,
                "evidenceIds" -> ujson.Arr.from(v.claim.evidenceIds.map(ujson.Str(_)))
              )
            )
          ),
          "abstentions" -> ujson.Arr.from(
            abst.map(a => ujson.Obj("code" -> a.code, "detail" -> a.detail))
          ),
          "gaps" -> ujson.Arr.from(p.bundle.toList.flatMap(_.gaps).map(g => ujson.Str(g.code))),
          "answerSha256" -> sha,
          "provenance"   -> ujson.Obj.from(prov.toSeq.sortBy(_._1).map((k, v) => k -> ujson.Str(v)))
        )
      )
    val rec0      = record(status0, abst0, sha0)
    val persisted =
      try deps.audit.persist(rec0).left.map(_.message)
      catch case scala.util.control.NonFatal(e) => Left(e.getClass.getSimpleName)
    val released                       = persisted.isRight
    val (status, abst, text, sha, rec) = persisted match
      case Right(_) => (status0, abst0, text0, sha0, rec0)
      case Left(e)  =>
        val a = abst0 :+ Abstention(
          AbstainCodes.AuditFailed,
          s"the audit record could not be persisted (${Redact.short(e, 120)}); no unaudited answer is released"
        )
        val t =
          s"Status: refused. Reason (${AbstainCodes.AuditFailed}): the audit record could not be persisted; no unaudited answer is released."
        val sh = Hashing.sha256Hex(t)
        (AnswerStatus.Refused, a, t, sh, record(AnswerStatus.Refused, a, sh))
    // M4: an unaudited (refused) answer carries no claims and no bundle, so nothing downstream,
    // including toCore, can present them
    RagAnswer(
      rid,
      status,
      text,
      if released then p.claims else Nil,
      abst,
      p.ambiguous,
      p.identities,
      plan,
      if released then p.bundle else None,
      calls,
      p.graph.toList.flatMap(_.log),
      latency,
      sha,
      prov,
      rec
    )
