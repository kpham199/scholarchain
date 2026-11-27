package scholarchain.storage

import scholarchain.core.*

/** One stored audit entry. `payload` is opaque JSON owned by the caller (rag's audit records are
  * mapped by the rag-side bridge; storage never depends on rag). `expiresAt` is epoch seconds.
  */
final case class AuditEntry(
    auditId: String,
    payload: String,
    payloadSha256: String,
    createdAtMs: Long,
    expiresAt: Long
)

/** Append-only audit log on DynamoDB, written through the existing [[KeyValueStore]].
  *
  * Item (table schema [[DynamoSchemas.Audit]]; the table, its key type and TTL enablement belong to
  * Terraform):
  *   - `auditId` (S, hash key, no sort key): the caller-supplied ID;
  *   - `payload` (S): the JSON payload text, validated as JSON before the put;
  *   - `payloadSha256` (S): lower-case hex SHA-256 of `payload`;
  *   - `createdAtMs` (N): epoch milliseconds from the injected clock;
  *   - `expiresAt` (N): epoch seconds, `createdAtMs / 1000 + ttlSeconds` (the TTL attribute).
  *
  * Every put carries `attribute_not_exists(auditId)`, so an existing entry is never overwritten.
  * When the condition fails the stored item is read back: the same ID with the same payload hash is
  * an idempotent [[WriteOutcome.SkippedIdentical]] (a retried put whose first attempt landed); a
  * different payload is a [[StoreFailure.ConditionFailed]] conflict.
  *
  * `tableName` and `ttlSeconds` come from the core config contract [[AuditTableSettings]]
  * (`storage.table.audit` / `SCHOLARCHAIN_DYNAMO_TABLE_AUDIT` and `storage.ttl.auditSeconds` /
  * `SCHOLARCHAIN_DYNAMO_TTL_AUDIT_SECONDS`, loaded by `ConfigLoader.auditTable`); build the store
  * with [[DynamoAuditStore.fromSettings]] or [[DynamoAuditStore.fromConfig]]. This class never
  * reads the environment.
  */
final class DynamoAuditStore(
    store: KeyValueStore,
    tableName: String,
    ttlSeconds: Int,
    retry: Retry,
    clock: Clock
):
  require(tableName != null && tableName.nonEmpty, "audit table name is required")
  require(ttlSeconds >= 1, "audit TTL must be >= 1 second")
  private val schema = DynamoSchemas.Audit

  /** Bound on the caller-supplied ID (a conservative pre-check; the DynamoDB key limit is
    * UNVERIFIED).
    */
  val MaxIdLength: Int = 512

  def toItem(e: AuditEntry): Item = Map(
    schema.partitionKey -> Attr.S(e.auditId),
    "payload"           -> Attr.S(e.payload),
    "payloadSha256"     -> Attr.S(e.payloadSha256),
    "createdAtMs"       -> Attr.num(e.createdAtMs),
    "expiresAt"         -> Attr.num(e.expiresAt)
  )

  def fromItem(i: Item): Either[String, AuditEntry] =
    for
      id  <- ItemReader.s(i, schema.partitionKey)
      p   <- ItemReader.s(i, "payload")
      sha <- ItemReader.s(i, "payloadSha256")
      c   <- ItemReader.n(i, "createdAtMs")
      e   <- ItemReader.n(i, "expiresAt")
    yield AuditEntry(id, p, sha, c, e)

  private def checks(auditId: String, payloadJson: String): Either[StoreFailure, Unit] =
    if auditId == null || auditId.isBlank then Left(StoreFailure.Fatal("audit ID is blank"))
    else if auditId.length > MaxIdLength then
      Left(StoreFailure.Fatal(s"audit ID longer than $MaxIdLength characters"))
    else if payloadJson == null then Left(StoreFailure.Fatal("audit payload is null"))
    else
      try
        ujson.read(payloadJson)
        Right(())
      catch
        case scala.util.control.NonFatal(_) => Left(StoreFailure.Fatal("audit payload is not JSON"))

  def append(auditId: String, payloadJson: String): Either[StoreFailure, WriteOutcome] =
    checks(auditId, payloadJson).flatMap { _ =>
      val now   = clock.nowMillis()
      val entry =
        AuditEntry(
          auditId,
          payloadJson,
          Hashing.sha256Hex(payloadJson),
          now,
          now / 1000L + ttlSeconds
        )
      val item = toItem(entry)
      val size = Attr.itemSize(item)
      if size > DynamoLimits.MaxItemBytesUnverified then
        Left(StoreFailure.Fatal(s"audit item for $tableName is $size bytes, above the item bound"))
      else putNew(auditId, entry, item)
    }

  private def putNew(
      auditId: String,
      entry: AuditEntry,
      item: Item
  ): Either[StoreFailure, WriteOutcome] =
    retry.run(store.put(tableName, item, Condition.NotExists(schema.partitionKey))) match
      case Right(())                             => Right(WriteOutcome.Written)
      case Left(_: StoreFailure.ConditionFailed) =>
        get(auditId).flatMap {
          case Some(s) if s.payloadSha256 == entry.payloadSha256 =>
            Right(WriteOutcome.SkippedIdentical)
          case Some(_) =>
            Left(
              StoreFailure.ConditionFailed(
                s"audit entry $auditId already exists with other content; not overwritten"
              )
            )
          case None => Left(StoreFailure.Fatal("audit entry vanished after a failed condition"))
        }
      case Left(f) => Left(f)

  def get(auditId: String): Either[StoreFailure, Option[AuditEntry]] =
    retry.run(store.get(tableName, Map(schema.partitionKey -> Attr.S(auditId)))).flatMap {
      case None    => Right(None)
      case Some(i) => fromItem(i).map(Some(_)).left.map(StoreFailure.Fatal(_))
    }

object DynamoAuditStore:

  /** The store for the configured Audit table and TTL ([[AuditTableSettings]]). */
  def fromSettings(
      store: KeyValueStore,
      audit: AuditTableSettings,
      retry: Retry,
      clock: Clock
  ): DynamoAuditStore =
    new DynamoAuditStore(store, audit.tableName, audit.ttlSeconds, retry, clock)

  /** The store from resolved config through `ConfigLoader.auditTable`; an invalid audit config
    * yields its validation errors and no store.
    */
  def fromConfig(
      cfg: ResolvedConfig,
      store: KeyValueStore,
      retry: Retry,
      clock: Clock
  ): Either[List[ValidationError], DynamoAuditStore] =
    ConfigLoader.auditTable(cfg).map(fromSettings(store, _, retry, clock))
