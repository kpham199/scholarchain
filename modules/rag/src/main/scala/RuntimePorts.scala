package scholarchain.rag

import scholarchain.storage.*

// Runtime ports of the Phase 9 collaboration-analysis workflow. Store access reuses the storage
// ports ([[GraphReader]] for Neptune, [[VectorStore]] / [[ObjectStore]] / [[Embedder]] through
// [[SemanticRetriever]]). The ports below did not exist in core or storage; they are rag-local
// abstractions (orchestrator clarification, Phase 9). Production adapters (Phase 13b):
//   - LlmPort: no Bedrock adapter (ownership open: rag-engineer does not own one in docs/agents.md).
//   - ResearcherDirectory: production bridge [[GraphResearcherDirectory]] (StorageBridges.scala).
//   - AuditSink: production bridge [[DynamoAuditSink]] (StorageBridges.scala).
// Every test uses deterministic fakes of all three.

/** Failure of one model call. `Retryable` (throttling, timeouts) may be retried inside the bounded
  * policy of [[BoundedLlm]]; `Fatal` stops the stage at once.
  */
enum LlmFailure:
  case Retryable(message: String)
  case Fatal(message: String)

  def message: String

/** One structured-output model call.
  *
  * Instructions and data are separate fields and an adapter must keep them separate: `instructions`
  * is the fixed, versioned prompt text from [[Prompts]] (system role), and `untrustedData` is ONE
  * JSON document (user role) that holds the question and any retrieved content as JSON strings. An
  * adapter must never concatenate the two, and must never put retrieved text into the system role.
  *
  * `modelId` comes from configuration only (`models.generationModelId`).
  */
final case class LlmRequest(
    modelId: String,
    promptId: String,
    promptVersion: String,
    promptSha256: String,
    schemaVersion: String,
    instructions: String,
    untrustedData: String,
    maxOutputTokens: Int,
    attempt: Int
)

/** Raw model output. Token counts are reported by the adapter when the service returns them. */
final case class LlmResponse(
    text: String,
    inputTokens: Option[Long],
    outputTokens: Option[Long]
)

/** Port: a text-generation model. NO PRODUCTION ADAPTER EXISTS (Phase 9: Bedrock quotas are zero,
  * and who owns a Bedrock adapter is an open question for the human). Tests use deterministic
  * fakes.
  */
trait LlmPort:
  def complete(request: LlmRequest): Either[LlmFailure, LlmResponse]

/** One candidate identity from a name lookup: canonical ID, display name and name variants, the
  * source identifiers it was resolved from (mention refs or source keys) when the directory has
  * them, the resolution confidence when the resolver recorded one, and the counts of unresolved and
  * conflicting mention pairs when the directory has them.
  *
  * Every statistic is optional and `None` means NOT RECORDED, never 0. The production directory
  * ([[GraphResearcherDirectory]]) reads only the Neptune name template, which carries none of them,
  * so it returns `None` counts and no source IDs; [[ResearcherResolver]] takes the pair counts from
  * the confirmed Researcher vertex and treats a count that is still unknown as its worst case.
  */
final case class DirectoryEntry(
    researcherId: String,
    displayName: String,
    nameVariants: List[String],
    sourceIds: List[String],
    resolutionConfidence: Option[Double],
    unresolvedPairCount: Option[Long],
    conflictPairCount: Option[Long]
)

/** Port: researcher name lookup. `normalizedName` is [[scholarchain.core.Names.normalize]] of a
  * user-supplied name; it travels only as a lookup key (a parameter), never as query text. At most
  * `limit` entries. Production adapter: [[GraphResearcherDirectory]] over the storage name template
  * (`QueryTemplate.ResearcherByNormalizedName`). Results are not trusted: [[ResearcherResolver]]
  * re-checks every entry.
  */
trait ResearcherDirectory:
  def byName(normalizedName: String, limit: Int): Either[StoreFailure, List[DirectoryEntry]]

/** Port: append-only audit persistence. Production adapter: [[DynamoAuditSink]]. */
trait AuditSink:
  def persist(record: AuditRecord): Either[StoreFailure, Unit]

/** Port: semantic retrieval. The production implementation is [[SemanticRetriever]] (Phase 8),
  * which re-checks every vector hit against S3.
  */
trait SemanticSource:
  def retrieve(q: SemanticQuery): Either[List[String], RetrievalResult]

  /** With the request deadline (ms on the runtime clock, [[RuntimeDeps.clock]]); a source that
    * cannot use it ignores it.
    */
  def retrieve(
      q: SemanticQuery,
      deadlineAtMs: Option[Long]
  ): Either[List[String], RetrievalResult] =
    retrieve(q)

object SemanticSource:
  /** The production source. The retriever's clock must be the runtime clock ([[RuntimeDeps.clock]])
    * so that the request deadline bounds its retry sleeps.
    */
  def of(r: SemanticRetriever): SemanticSource = new SemanticSource:
    def retrieve(q: SemanticQuery): Either[List[String], RetrievalResult] = r.retrieve(q)
    override def retrieve(
        q: SemanticQuery,
        deadlineAtMs: Option[Long]
    ): Either[List[String], RetrievalResult] = r.retrieve(q, deadlineAtMs)
