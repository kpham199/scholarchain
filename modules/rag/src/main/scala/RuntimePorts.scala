package scholarchain.rag

import scholarchain.storage.*

// Runtime ports of the Phase 9 collaboration-analysis workflow. Store access reuses the storage
// ports ([[GraphReader]] for Neptune, [[VectorStore]] / [[ObjectStore]] / [[Embedder]] through
// [[SemanticRetriever]]). The ports below did not exist in core or storage; they are rag-local
// abstractions (orchestrator clarification, Phase 9). Production adapters for them do not exist:
//   - LlmPort: no Bedrock adapter (ownership open: rag-engineer does not own one in docs/agents.md).
//   - ResearcherDirectory: needs a name-lookup index over nodes_researcher (storage-engineer).
//   - AuditSink: needs an audit table or prefix (storage-engineer; Terraform by infra-engineer).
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

/** One candidate identity from the entity-resolution outputs (`nodes_researcher` and the resolution
  * records): canonical ID, display name and name variants, the source identifiers it was resolved
  * from (mention refs or source keys), the resolution confidence when the resolver recorded one,
  * and the counts of unresolved and conflicting mention pairs.
  */
final case class DirectoryEntry(
    researcherId: String,
    displayName: String,
    nameVariants: List[String],
    sourceIds: List[String],
    resolutionConfidence: Option[Double],
    unresolvedPairCount: Long,
    conflictPairCount: Long
)

/** Port: name lookup over the entity-resolution outputs. `normalizedName` is
  * [[scholarchain.core.Names.normalize]] of a user-supplied name; it travels only as a lookup key
  * (a parameter), never as query text. At most `limit` entries. NO PRODUCTION ADAPTER EXISTS: the
  * storage module has no name index (QueryTemplate has no name template, and no table is keyed by
  * name). Results are not trusted: [[ResearcherResolver]] re-checks every entry.
  */
trait ResearcherDirectory:
  def byName(normalizedName: String, limit: Int): Either[StoreFailure, List[DirectoryEntry]]

/** Port: append-only audit persistence. NO PRODUCTION ADAPTER EXISTS. */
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
