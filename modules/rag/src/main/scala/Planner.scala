package scholarchain.rag

import java.text.Normalizer
import scholarchain.core.*
import scholarchain.core.Validation.validated
import scholarchain.storage.QueryTemplate

/** Value type of a stored metric column. */
enum MetricType:
  case IntegerV, DecimalV, BooleanV, IdV, IdListV

/** A Spark-computed per-researcher metric (Phase 6 `researcher_metrics`), stored as the Researcher
  * vertex property `<column>__w<start>_<end>` by the Neptune planner. `attribute` is the name used
  * in plans, evidence and claims.
  */
final case class MetricDef(attribute: String, column: String, tpe: MetricType, label: String)

object MetricDefs:
  val Publications =
    MetricDef("publications", "p_r", MetricType.IntegerV, "publications in the window (P_r)")
  val DistinctCoauthors = MetricDef(
    "distinct_coauthors",
    "c_r",
    MetricType.IntegerV,
    "distinct coauthors (collaboration breadth, C_r = degree)"
  )
  val TeamSizeSum =
    MetricDef("team_size_sum", "t_r", MetricType.IntegerV, "sum of team sizes over works (T_r)")
  val MeanTeamSize =
    MetricDef("mean_team_size", "a_r", MetricType.DecimalV, "average team size (A_r)")
  val MaxTeamSize =
    MetricDef("max_team_size", "m_r", MetricType.IntegerV, "maximum team size (M_r)")
  val MaxTeamSizeWorks =
    MetricDef("max_team_size_works", "m_work_ids", MetricType.IdListV, "works with the max team")
  val WeightedDegree = MetricDef(
    "weighted_degree",
    "w_r",
    MetricType.DecimalV,
    "weighted degree: sum of joint publications over coauthors (collaboration intensity, W_r)"
  )
  val ComponentId = MetricDef("component_id", "componentId", MetricType.IdV, "connected component")
  val ComponentSize =
    MetricDef("component_size", "componentSize", MetricType.IntegerV, "component size")
  val Coreness      = MetricDef("coreness", "coreness", MetricType.IntegerV, "k-core number")
  val Community     = MetricDef("community_id", "communityId", MetricType.IdV, "community")
  val CommunitySize =
    MetricDef("community_size", "communitySize", MetricType.IntegerV, "community size")
  val CrossCommunityDegree = MetricDef(
    "cross_community_degree",
    "crossCommunityDegree",
    MetricType.IntegerV,
    "coauthors in other communities"
  )
  val NeighbourCommunities = MetricDef(
    "neighbour_communities",
    "neighbourCommunities",
    MetricType.IntegerV,
    "distinct communities among coauthors (own included)"
  )
  val Participation = MetricDef(
    "participation_coefficient",
    "participationCoefficient",
    MetricType.DecimalV,
    "participation coefficient (bridge measure)"
  )
  val IsBridge             = MetricDef("is_bridge", "isBridge", MetricType.BooleanV, "bridge flag")
  val CommunitiesConverged = MetricDef(
    "communities_converged",
    "communitiesConverged",
    MetricType.BooleanV,
    "community assignment converged"
  )
  val CommunityRounds =
    MetricDef(
      "community_rounds",
      "communityRounds",
      MetricType.IntegerV,
      "label propagation rounds"
    )

  val all: List[MetricDef] = List(
    Publications,
    DistinctCoauthors,
    TeamSizeSum,
    MeanTeamSize,
    MaxTeamSize,
    MaxTeamSizeWorks,
    WeightedDegree,
    ComponentId,
    ComponentSize,
    Coreness,
    Community,
    CommunitySize,
    CrossCommunityDegree,
    NeighbourCommunities,
    Participation,
    IsBridge,
    CommunitiesConverged,
    CommunityRounds
  )

  /** The bridge-importance measures. One list drives the fact type (`bridge`) and the metric
    * glossary group "bridge importance", so they cannot disagree; the synthesis prompt (v1) also
    * calls participation_coefficient, cross_community_degree and is_bridge bridge importance.
    */
  val bridgeMeasures: List[MetricDef] =
    List(Participation, CrossCommunityDegree, IsBridge, NeighbourCommunities)

  /** Metrics a ranking may use: numeric ones only. */
  val rankable: List[MetricDef] =
    all.filter(m => m.tpe == MetricType.IntegerV || m.tpe == MetricType.DecimalV)

  def byAttribute(a: String): Option[MetricDef] = all.find(_.attribute == a)

/** The allowlisted plan operations. Each names the fixed storage [[QueryTemplate]]s and vector
  * document kinds it may use; nothing else can be executed. `core` is the closest core
  * [[QueryOperation]] (the core enum is coarser; the rag wire name is kept in the step arguments).
  */
enum PlanOp(
    val wire: String,
    val core: QueryOperation,
    val templates: List[QueryTemplate],
    val vectorKinds: List[DocKind]
):
  case ResearcherRanking
      extends PlanOp(
        "researcher_ranking",
        QueryOperation.RankCollaborators,
        List(QueryTemplate.ResearcherById, QueryTemplate.CoauthorsInWindow),
        Nil
      )
  case MaxTeamSize
      extends PlanOp(
        "max_team_size",
        QueryOperation.LookupResearcher,
        List(QueryTemplate.ResearcherById, QueryTemplate.WorkById),
        Nil
      )
  case CoauthorBreadth
      extends PlanOp(
        "coauthor_breadth",
        QueryOperation.LookupResearcher,
        List(QueryTemplate.ResearcherById),
        Nil
      )
  case DirectCoauthors
      extends PlanOp(
        "direct_coauthors",
        QueryOperation.FindCoauthors,
        List(QueryTemplate.CoauthorsInWindow, QueryTemplate.ResearcherById),
        Nil
      )
  case ShortestPath
      extends PlanOp(
        "shortest_path",
        QueryOperation.ExplainPath,
        List(QueryTemplate.CoauthorsInWindow, QueryTemplate.ResearcherById, QueryTemplate.WorkById),
        Nil
      )
  case ComponentLookup
      extends PlanOp(
        "component_lookup",
        QueryOperation.LookupResearcher,
        List(QueryTemplate.ResearcherById),
        Nil
      )
  case CommunityComparison
      extends PlanOp(
        "community_comparison",
        QueryOperation.LookupResearcher,
        List(QueryTemplate.ResearcherById, QueryTemplate.CoauthorsInWindow),
        Nil
      )
  case BridgeRanking
      extends PlanOp(
        "bridge_ranking",
        QueryOperation.FindBridges,
        List(QueryTemplate.ResearcherById, QueryTemplate.CoauthorsInWindow),
        Nil
      )
  case TemporalComparison
      extends PlanOp(
        "temporal_comparison",
        QueryOperation.LookupResearcher,
        List(QueryTemplate.ResearcherById),
        Nil
      )
  // No graph template carries topics: the topic filter yields descriptive context only.
  case TopicFilter
      extends PlanOp(
        "topic_filter",
        QueryOperation.RetrieveDocuments,
        Nil,
        List(DocKind.ResearcherProfile, DocKind.CommunityProfile)
      )
  case InstitutionFilter
      extends PlanOp(
        "institution_filter",
        QueryOperation.FindCoauthors,
        List(
          QueryTemplate.CoauthorsInWindow,
          QueryTemplate.AffiliationsOf,
          QueryTemplate.ResearcherById
        ),
        Nil
      )
  case SemanticExplanation
      extends PlanOp(
        "semantic_explanation",
        QueryOperation.RetrieveDocuments,
        Nil,
        List(DocKind.ResearcherProfile, DocKind.CommunityProfile, DocKind.CollaborationPath)
      )

object PlanOp:
  def fromWire(s: String): Option[PlanOp] = values.find(_.wire == s)

  /** Templates every plan may use to resolve and disambiguate identities. */
  val identityTemplates: List[QueryTemplate] =
    List(QueryTemplate.ResearcherById, QueryTemplate.AffiliationsOf, QueryTemplate.CoauthorsOf)

/** A validated, typed plan. Built only by [[PlanSchema.parse]]: every string in it was found in the
  * question, every operation and metric is allowlisted, and it holds no query text.
  */
final case class RagPlan(
    planId: String,
    question: String,
    ops: List[PlanOp],
    names: List[String],
    orcids: List[String],
    window: Option[String],
    compareWindows: List[String],
    topic: Option[String],
    venue: Option[String],
    institution: Option[String],
    rankingMetric: Option[MetricDef]
):
  def graphTemplates: List[QueryTemplate] =
    (PlanOp.identityTemplates ++ ops.flatMap(_.templates)).distinct.sortBy(_.ordinal)

  def vectorKinds: List[DocKind] = ops.flatMap(_.vectorKinds).distinct

  def toJson: ujson.Obj =
    def opt(o: Option[String]): ujson.Value = o.fold(ujson.Null)(ujson.Str(_))
    def arr(xs: List[String]): ujson.Value  = ujson.Arr.from(xs.map(ujson.Str(_)))
    ujson.Obj(
      "schemaVersion"   -> SchemaVersions.QueryPlan,
      "planId"          -> planId,
      "operations"      -> arr(ops.map(_.wire)),
      "researcherNames" -> arr(names),
      "orcids"          -> arr(orcids),
      "window"          -> opt(window),
      "compareWindows"  -> arr(compareWindows),
      "topic"           -> opt(topic),
      "venue"           -> opt(venue),
      "institution"     -> opt(institution),
      "rankingMetric"   -> opt(rankingMetric.map(_.attribute)),
      "graphTemplates"  -> arr(graphTemplates.map(_.toString)),
      "vectorKinds"     -> arr(vectorKinds.map(_.wire))
    )

  /** The core [[QueryPlan]] record (for audit and services). One step per operation; the rag wire
    * name and the plan parameters are step arguments.
    */
  def toCore(provenance: Provenance): Either[List[ValidationError], QueryPlan] =
    val common = Map(
      "names"       -> names.mkString("|"),
      "window"      -> window.getOrElse(""),
      "institution" -> institution.getOrElse(""),
      "topic"       -> topic.getOrElse(""),
      "venue"       -> venue.getOrElse(""),
      "metric"      -> rankingMetric.fold("")(_.attribute)
    ).filter(_._2.nonEmpty)
    val tw = window.flatMap(w => WindowLabel.parse(w).toOption)
    QueryPlan(
      QueryPlan.SchemaVersion,
      planId,
      question,
      ops.map(o => PlanStep(o.core, StringMap(common + ("ragOperation" -> o.wire)))),
      tw,
      provenance
    ).validated

/** query-plan-schema-v1: the planner model's output, validated before use. */
object PlanSchema:
  val Required: Set[String] = Set("operations", "researcherNames")
  val Optional: Set[String] =
    Set("orcids", "window", "compareWindows", "topic", "venue", "institution", "rankingMetric")
  val MaxFieldChars = 120

  /** Comparison form of a text: NFKC, lower case, every run of non letter-or-digit characters is
    * one space. Used to check that a plan string really occurs in the question.
    */
  def fold(s: String): String =
    " " + Normalizer
      .normalize(s, Normalizer.Form.NFKC)
      .toLowerCase(java.util.Locale.ROOT)
      .replaceAll("[^\\p{L}\\p{N}]+", " ")
      .trim + " "

  def occursIn(value: String, question: String): Boolean =
    val v = fold(value)
    v.trim.nonEmpty && fold(question).contains(v)

  def parse(
      raw: String,
      question: String,
      planId: String,
      limits: RagLimits,
      maxChars: Int
  ): Either[List[String], RagPlan] =
    import StrictJson.*
    def inQuestion(what: String, xs: List[String]): List[String] =
      xs.filterNot(occursIn(_, question))
        .map(x => s"$what '${Redact.short(x, 60)}' does not occur in the question")
    def windowErrs(what: String, w: String): List[String] =
      WindowLabel.parse(w).left.getOrElse(Nil).map(e => s"$what: ${e.message}") ++
        w.split("-")
          .toList
          .filterNot(y => question.contains(y))
          .map(y => s"$what: year $y does not occur in the question")
    for
      o     <- parseObject(raw, maxChars)
      _     <- keys(o, Required, Optional, "plan")
      opsS  <- strList(o, "operations", "plan", PlanOp.values.length, 40)
      names <- strList(o, "researcherNames", "plan", limits.maxNames, MaxFieldChars)
      orcs  <- strList(o, "orcids", "plan", limits.maxNames, 40)
      win   <- optStr(o, "window", "plan", 9)
      cws   <- strList(o, "compareWindows", "plan", 2, 9)
      topic <- optStr(o, "topic", "plan", MaxFieldChars)
      venue <- optStr(o, "venue", "plan", MaxFieldChars)
      inst  <- optStr(o, "institution", "plan", MaxFieldChars)
      met   <- optStr(o, "rankingMetric", "plan", 40)
      ops  = opsS.map(s => s -> PlanOp.fromWire(s))
      errs =
        Option.when(opsS.isEmpty)("plan: no operations").toList ++
          ops.collect { case (s, None) =>
            s"plan: operation '${Redact.short(s, 40)}' is not allowlisted"
          } ++
          Option.when(opsS.distinct.size != opsS.size)("plan: repeated operation") ++
          Option.when(names.map(Names.normalize).distinct.size != names.size)(
            "plan: repeated researcher name"
          ) ++
          inQuestion("researcher name", names) ++ inQuestion("institution", inst.toList) ++
          inQuestion("topic", topic.toList) ++ inQuestion("venue", venue.toList) ++
          orcs.flatMap(x =>
            Validation.orcid("plan.orcids", x).map(_.message) ++
              Option.when(!question.contains(x))(s"ORCID $x does not occur in the question")
          ) ++
          win.toList.flatMap(windowErrs("plan.window", _)) ++
          cws.flatMap(windowErrs("plan.compareWindows", _)) ++
          Option.when(cws.nonEmpty && cws.size != 2)("plan.compareWindows: needs exactly 2") ++
          met.toList.flatMap(m =>
            Option.when(!MetricDefs.rankable.exists(_.attribute == m))(
              s"plan.rankingMetric: '$m' is not allowlisted"
            )
          )
      plan <-
        if errs.nonEmpty then Left(errs)
        else
          Right(
            RagPlan(
              planId,
              question,
              ops.flatMap(_._2),
              names,
              orcs,
              win,
              cws,
              topic,
              venue,
              inst,
              met.flatMap(MetricDefs.byAttribute)
            )
          )
    yield plan

/** QueryPlannerAgent: question to a validated [[RagPlan]] through the planner prompt. The model
  * sees the question only as a JSON data value; its output is parsed by [[PlanSchema.parse]], so an
  * operation, metric or field outside the allowlist, a name not in the question, or any extra field
  * (for example free query text) refuses the output. Malformed output is retried within
  * [[BoundedLlm]].
  */
final class QueryPlanner(llm: LlmPort, models: RuntimeModels, limits: RagLimits):
  def questionErrors(q: String): List[String] =
    if q == null || q.trim.isEmpty then List("question is blank")
    else
      Option
        .when(q.length > limits.maxQuestionChars)(
          s"question has ${q.length} chars, over ${limits.maxQuestionChars}"
        )
        .toList ++ Option.when(q.exists(c => Character.isISOControl(c) && c != '\n' && c != '\t'))(
        "question contains control characters"
      )

  def plan(
      question: String,
      planId: String,
      windows: List[String]
  ): (Either[List[String], RagPlan], Option[LlmCallRecord]) =
    questionErrors(question) match
      case es if es.nonEmpty => (Left(es), None)
      case _                 =>
        val data = ujson.write(
          ujson.Obj(
            "format"            -> SchemaVersions.PlannerData,
            "question"          -> question,
            "availableWindows"  -> ujson.Arr.from(windows.map(ujson.Str(_))),
            "allowedOperations" -> ujson.Arr.from(PlanOp.values.map(o => ujson.Str(o.wire))),
            "allowedMetrics" -> ujson.Arr.from(MetricDefs.rankable.map(m => ujson.Str(m.attribute)))
          )
        )
        val (res, rec) = BoundedLlm.call(
          llm,
          Prompts.Planner,
          models.generationModelId,
          data,
          limits.maxOutputTokens,
          limits.llmMaxAttempts
        )(raw => PlanSchema.parse(raw, question, planId, limits, 8 * limits.maxOutputTokens))
        (res, Some(rec))
