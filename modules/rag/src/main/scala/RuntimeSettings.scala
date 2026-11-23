package scholarchain.rag

import scholarchain.core.*
import scholarchain.core.Ids.RunId

/** Bounds of one runtime request. Every value is recorded as provenance with the answer.
  *
  * There are no `rag.*` keys in the core configuration yet (a domain-engineer follow-up), so the
  * values are constructor arguments with the documented [[RagLimits.default]]; [[errors]] refuses a
  * value outside `1..hard cap`. Model IDs are NOT here: they come only from configuration
  * ([[RuntimeModels.fromDeployment]]).
  */
final case class RagLimits(
    maxQuestionChars: Int,
    maxNames: Int,
    maxCandidates: Int,
    minIdentityConfidence: Double,
    maxPathDepth: Int,
    maxNodeExpansions: Int,
    maxPaths: Int,
    graphDeadlineMs: Long,
    maxCoauthorsListed: Int,
    maxWorksPerItem: Int,
    maxNeighbourReads: Int,
    maxGraphEvidence: Int,
    maxSemanticEvidence: Int,
    maxSnippetChars: Int,
    semanticTopK: Int,
    contextTokenBudget: Int,
    maxOutputTokens: Int,
    llmMaxAttempts: Int,
    maxClaims: Int
):
  def errors: List[String] =
    def in(name: String, v: Long, cap: Long) =
      Option.when(v < 1 || v > cap)(s"$name must be 1..$cap, was $v")
    List(
      in("maxQuestionChars", maxQuestionChars, 2000),
      in("maxNames", maxNames, 6),
      in("maxCandidates", maxCandidates, 20),
      in("maxPathDepth", maxPathDepth, RagLimits.HardMaxPathDepth),
      in("maxNodeExpansions", maxNodeExpansions, 500),
      in("maxPaths", maxPaths, 10),
      in("graphDeadlineMs", graphDeadlineMs, 120000),
      in("maxCoauthorsListed", maxCoauthorsListed, 100),
      in("maxWorksPerItem", maxWorksPerItem, 10),
      in("maxNeighbourReads", maxNeighbourReads, 100),
      in("maxGraphEvidence", maxGraphEvidence, 1000),
      in("maxSemanticEvidence", maxSemanticEvidence, 20),
      in("maxSnippetChars", maxSnippetChars, 4000),
      in("semanticTopK", semanticTopK, 20),
      in("contextTokenBudget", contextTokenBudget, 100000),
      in("maxOutputTokens", maxOutputTokens, 8000),
      in("llmMaxAttempts", llmMaxAttempts, RagLimits.HardMaxLlmAttempts),
      in("maxClaims", maxClaims, 100),
      Option.when(
        minIdentityConfidence.isNaN || minIdentityConfidence <= 0 || minIdentityConfidence > 1
      )(s"minIdentityConfidence must be in (0,1], was $minIdentityConfidence")
    ).flatten

  def asProvenance: Map[String, String] = Map(
    "limits.maxQuestionChars"      -> maxQuestionChars.toString,
    "limits.maxNames"              -> maxNames.toString,
    "limits.maxCandidates"         -> maxCandidates.toString,
    "limits.minIdentityConfidence" -> minIdentityConfidence.toString,
    "limits.maxPathDepth"          -> maxPathDepth.toString,
    "limits.maxNodeExpansions"     -> maxNodeExpansions.toString,
    "limits.maxPaths"              -> maxPaths.toString,
    "limits.graphDeadlineMs"       -> graphDeadlineMs.toString,
    "limits.maxCoauthorsListed"    -> maxCoauthorsListed.toString,
    "limits.maxWorksPerItem"       -> maxWorksPerItem.toString,
    "limits.maxNeighbourReads"     -> maxNeighbourReads.toString,
    "limits.maxGraphEvidence"      -> maxGraphEvidence.toString,
    "limits.maxSemanticEvidence"   -> maxSemanticEvidence.toString,
    "limits.maxSnippetChars"       -> maxSnippetChars.toString,
    "limits.semanticTopK"          -> semanticTopK.toString,
    "limits.contextTokenBudget"    -> contextTokenBudget.toString,
    "limits.maxOutputTokens"       -> maxOutputTokens.toString,
    "limits.llmMaxAttempts"        -> llmMaxAttempts.toString,
    "limits.maxClaims"             -> maxClaims.toString
  )

object RagLimits:
  val HardMaxPathDepth   = 6
  val HardMaxLlmAttempts = 5

  val default: RagLimits = RagLimits(
    maxQuestionChars = 500,
    maxNames = 4,
    maxCandidates = 5,
    minIdentityConfidence = 0.8,
    maxPathDepth = 4,
    maxNodeExpansions = 60,
    maxPaths = 3,
    graphDeadlineMs = 10000,
    maxCoauthorsListed = 20,
    maxWorksPerItem = 3,
    maxNeighbourReads = 20,
    maxGraphEvidence = 300,
    maxSemanticEvidence = 5,
    maxSnippetChars = 600,
    semanticTopK = 3,
    contextTokenBudget = 12000,
    maxOutputTokens = 1500,
    llmMaxAttempts = 3,
    maxClaims = 40
  )

/** Model IDs of the runtime. Only `models.generationModelId` exists in the core configuration, so
  * the planner and the synthesizer use the same configured model. Nothing is hardcoded.
  */
final case class RuntimeModels(generationModelId: String):
  def errors: List[String] = Validation.token("generationModelId", generationModelId).map(_.message)

object RuntimeModels:
  def fromDeployment(d: DeploymentSettings): RuntimeModels = RuntimeModels(d.generationModelId)

/** The graph run the runtime reads: run ID, the policy versions that define the stored metrics, the
  * computed windows and the input provenance. Built from the `neptune` load manifest of the run
  * that was loaded ([[GraphRunContext.fromManifest]]); never from user input.
  */
final case class GraphRunContext(
    runId: RunId,
    graphPolicyVersion: String,
    bridgePolicyVersion: String,
    exportSchemaVersion: Int,
    windows: List[String],
    input: Provenance
):
  /** The default when a question names no window: the widest computed window, and among equally
    * wide windows the most recent one.
    */
  def defaultWindow: String =
    windows
      .flatMap(w => WindowLabel.parse(w).toOption.map(t => (w, t)))
      .sortBy((w, t) => (-(t.endYear - t.startYear), -t.endYear, w))
      .head
      ._1

  /** Version label of every stored metric value. */
  def metricVersion: String =
    s"researcher_metrics/export-schema-$exportSchemaVersion/graph.policyVersion=$graphPolicyVersion/bridge.policyVersion=$bridgePolicyVersion"

  def errors: List[String] =
    Validation.nonBlank("graphPolicyVersion", graphPolicyVersion).map(_.message) ++
      Validation.nonBlank("bridgePolicyVersion", bridgePolicyVersion).map(_.message) ++
      Option.when(windows.isEmpty)("no windows").toList ++
      windows.flatMap(w => WindowLabel.parse(w).left.getOrElse(Nil).map(_.message)) ++
      Provenance.validator.errors(input).map(e => s"input.${e.path}: ${e.message}")

  def asProvenance: Map[String, String] = Map(
    "graph.runId"               -> runId.value,
    "graph.policyVersion"       -> graphPolicyVersion,
    "bridge.policyVersion"      -> bridgePolicyVersion,
    "graph.exportSchemaVersion" -> exportSchemaVersion.toString,
    "graph.windows"             -> windows.mkString(","),
    "graph.metricVersion"       -> metricVersion,
    "input.datasetId"           -> input.datasetId,
    "input.datasetVersion"      -> input.datasetVersion,
    "input.codeVersion"         -> input.codeVersion
  )

object GraphRunContext:
  /** From the `neptune` load manifest: run ID, `graph.policyVersion`, `bridge.policyVersion` and
    * `graph.windows` from its provenance parameters, and the schema version of the
    * `researcher_metrics` table. A missing value refuses the context.
    */
  def fromManifest(m: LoadManifest): Either[List[String], GraphRunContext] =
    val p                                              = m.provenance.parameters.values
    def param(k: String): Either[List[String], String] =
      p.get(k).filter(_.trim.nonEmpty).toRight(List(s"manifest parameter $k is missing"))
    for
      _ <- Either.cond(
        m.target == LoadTarget.Neptune,
        (),
        List(s"expected a neptune manifest, got ${m.target.wire}")
      )
      g <- param("graph.policyVersion")
      b <- param("bridge.policyVersion")
      w <- param("graph.windows")
      t <- m.tables
        .find(_.table == "researcher_metrics")
        .toRight(List("manifest has no researcher_metrics table"))
      ctx = GraphRunContext(
        m.runId,
        g,
        b,
        t.schemaVersion,
        w.split(",").map(_.trim).filter(_.nonEmpty).toList,
        m.provenance
      )
      _ <- if ctx.errors.isEmpty then Right(()) else Left(ctx.errors)
    yield ctx
