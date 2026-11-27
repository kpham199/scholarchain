package scholarchain.rag

import scholarchain.core.*
import scholarchain.core.Ids.*
import scholarchain.storage.*

// Production bridges from the rag ports to the Phase 13b storage adapters. rag depends only on
// core and storage here (no HTTP, no services); the storage adapters own every AWS detail.

/** [[AuditSink]] on the append-only DynamoDB audit log ([[DynamoAuditStore]]).
  *
  * Mapping: one [[AuditRecord]] is one audit entry with
  *   - `auditId` = [[DynamoAuditSink.auditId]] (`rag:` + the request ID, so rag entries cannot
  *     collide with another producer's IDs in the same table);
  *   - `payload` = [[AuditRecord.json]], the record body verbatim (it already carries the format,
  *     request ID, status, evidence IDs, model and prompt versions, graph reads and the answer
  *     hash). The store owns `payloadSha256`, `createdAtMs` and the TTL attribute `expiresAt`.
  *
  * Before the put the record must be self-consistent: its body's `requestId`, `answerSha256` and
  * `status` must equal the record's own fields, so an audit entry never says something the answer
  * does not.
  *
  * Semantics are the store's, unchanged: the put is conditional (`attribute_not_exists`), so an
  * existing entry is never overwritten. A retried put of the same payload is idempotent (the store
  * reports `SkippedIdentical`, the sink reports success); a different payload under the same ID is
  * returned as the store's `ConditionFailed`. Every store failure is returned as a `Left`, never
  * swallowed, so the runtime refuses to release an unaudited answer.
  */
final class DynamoAuditSink(store: DynamoAuditStore) extends AuditSink:
  require(store != null, "audit store is required")

  /** The body is serialised ONCE; the consistency check reads that same text, and that same text is
    * the stored payload (the body is a mutable `ujson.Obj`, so checking it and then serialising it
    * again could store something that was never checked).
    */
  def persist(record: AuditRecord): Either[StoreFailure, Unit] =
    DynamoAuditSink.payload(record).flatMap { json =>
      store.append(DynamoAuditSink.auditId(record), json).map(_ => ())
    }

object DynamoAuditSink:
  /** Prefix of every rag audit ID. */
  val IdPrefix: String = "rag:"

  def auditId(record: AuditRecord): String = IdPrefix + record.requestId

  private def str(o: ujson.Obj, k: String): Option[String] =
    o.value.get(k).collect { case ujson.Str(s) => s }

  /** The payload text, serialised once and checked as parsed back from that text. */
  def payload(record: AuditRecord): Either[StoreFailure, String] =
    if record == null then Left(StoreFailure.Fatal("audit record is null"))
    else if record.requestId == null || record.requestId.isBlank then
      Left(StoreFailure.Fatal("audit record has no request ID"))
    else if record.body == null then Left(StoreFailure.Fatal("audit record has no body"))
    else
      val json = record.json
      val back =
        try
          ujson.read(json) match
            case o: ujson.Obj => Right(o)
            case _            => Left(StoreFailure.Fatal("audit record body is not a JSON object"))
        catch
          case scala.util.control.NonFatal(_) =>
            Left(StoreFailure.Fatal("audit record body is not JSON"))
      back.flatMap(consistent(record, _)).map(_ => json)

  private def consistent(record: AuditRecord, b: ujson.Obj): Either[StoreFailure, Unit] =
    val mismatch = List(
      Option.when(!str(b, "requestId").contains(record.requestId))("requestId"),
      Option.when(!str(b, "answerSha256").contains(record.answerSha256))("answerSha256"),
      Option.when(record.status == null || !str(b, "status").contains(record.status.wire))(
        "status"
      )
    ).flatten
    if mismatch.isEmpty then Right(())
    else
      Left(
        StoreFailure.Fatal(
          s"audit record body disagrees with the record on ${mismatch.mkString(", ")}"
        )
      )

  /** The sink on the configured Audit table and TTL ([[AuditTableSettings]]). */
  def fromSettings(
      kv: KeyValueStore,
      audit: AuditTableSettings,
      retry: Retry,
      clock: Clock
  ): DynamoAuditSink =
    new DynamoAuditSink(DynamoAuditStore.fromSettings(kv, audit, retry, clock))

  /** The sink from resolved config through `ConfigLoader.auditTable`; an invalid audit config
    * yields its validation errors and no sink.
    */
  def fromConfig(
      cfg: ResolvedConfig,
      kv: KeyValueStore,
      retry: Retry,
      clock: Clock
  ): Either[List[ValidationError], DynamoAuditSink] =
    DynamoAuditStore.fromConfig(cfg, kv, retry, clock).map(new DynamoAuditSink(_))

/** [[ResearcherDirectory]] on the Neptune name lookup ([[ResearcherNames.lookup]], template
  * [[QueryTemplate.ResearcherByNormalizedName]]), restricted to the graph run `runId`.
  *
  * Mapping of one [[ResearcherNameRow]] to a [[DirectoryEntry]]: `researcherId`, `displayName` (the
  * researcher ID when the vertex has none, as [[ResearcherResolver]] shows unconfirmed entries) and
  * `nameVariants` are copied. The name template returns no entity-resolution statistics, so
  * `sourceIds` is empty and `resolutionConfidence` and both pair counts are `None` (NOT RECORDED,
  * never 0). [[ResearcherResolver]] then reads the pair counts from the confirmed Researcher vertex
  * itself (the Spark `nodes_researcher` columns `unresolvedPairCount` / `conflictPairCount`, which
  * the Neptune planner loads as vertex properties); a count that is still unknown is treated as the
  * worst case of the rule it feeds (see [[ResearcherResolver]]).
  *
  * The bridge fails closed (a `Left`, which the resolver turns into NotFound, never a guess) when:
  *   - `normalizedName` is not already in `Names.normalize` form, or `limit` < 1;
  *   - the lookup dropped any stale (another run's) or invalid row: a refused row may be the person
  *     asked about, so a partial list is not returned as if it were complete;
  *   - the reader's row limit is below the requested `limit` and was reached: the list may be
  *     truncated below the resolver's bound;
  *   - the store fails (the failure is passed through unchanged).
  *
  * The constructor is private: the only factory builds the [[ReadOnlyGraphReader]] and takes the
  * row limit from the SAME [[NeptuneSettings]], so the truncation guard always sees the reader's
  * real limit.
  */
final class GraphResearcherDirectory private (reader: GraphReader, runId: RunId, rowLimit: Int)
    extends ResearcherDirectory:
  require(reader != null, "graph reader is required")
  require(rowLimit >= 1, "row limit must be >= 1")

  def byName(normalizedName: String, limit: Int): Either[StoreFailure, List[DirectoryEntry]] =
    if limit < 1 then Left(StoreFailure.Fatal("directory limit must be >= 1"))
    else if normalizedName == null || Names.normalize(normalizedName) != normalizedName then
      Left(StoreFailure.Fatal("directory lookup key is not a normalized name"))
    else
      ResearcherNames.lookup(reader, normalizedName, runId.value).flatMap { l =>
        val seen = l.rows.size + l.stale + l.invalid
        if l.stale > 0 || l.invalid > 0 then
          Left(
            StoreFailure.Fatal(
              s"name lookup in graph run ${runId.value} dropped ${l.stale} stale and ${l.invalid} invalid rows; no partial candidate list is returned"
            )
          )
        else if rowLimit < limit && seen >= rowLimit then
          Left(
            StoreFailure.Fatal(
              s"name lookup reached the graph row limit $rowLimit below the requested $limit; the candidate list may be truncated"
            )
          )
        else Right(l.rows.take(limit).map(GraphResearcherDirectory.entry))
      }

object GraphResearcherDirectory:
  def entry(r: ResearcherNameRow): DirectoryEntry =
    DirectoryEntry(
      r.researcherId,
      r.displayName.getOrElse(r.researcherId),
      r.nameVariants,
      Nil,
      None,
      None,
      None
    )

  /** The directory for graph run `runId` over the read-only reader built here from `port`,
    * `neptune` and `retry`; the truncation guard uses `neptune.resultRowLimit`, the limit that same
    * reader applies.
    */
  def apply(
      port: GraphQueryPort,
      neptune: NeptuneSettings,
      retry: Retry,
      runId: RunId
  ): GraphResearcherDirectory =
    new GraphResearcherDirectory(
      ReadOnlyGraphReader(port, neptune, retry),
      runId,
      neptune.resultRowLimit
    )
