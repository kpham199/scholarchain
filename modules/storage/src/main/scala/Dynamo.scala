package scholarchain.storage

import java.nio.charset.StandardCharsets.UTF_8
import scholarchain.core.*
import scholarchain.core.Ids.*

/** Low-level DynamoDB attribute value (no dynamodb-enhanced). Numbers travel as canonical decimal
  * strings, as on the DynamoDB wire.
  */
enum Attr:
  case S(v: String)
  case N(v: String)
  case Bool(v: Boolean)
  case Null
  case L(v: List[Attr])
  case M(v: Map[String, Attr])

object Attr:
  def num(l: Long): Attr = N(l.toString)

  def num(d: Double): Attr =
    require(!d.isNaN && !d.isInfinite, s"DynamoDB numbers must be finite: $d")
    N(BigDecimal(d).bigDecimal.stripTrailingZeros.toPlainString)

  /** Approximate stored size in bytes: attribute names plus UTF-8 values (conservative). */
  def sizeOf(a: Attr): Long = a match
    case S(v)    => v.getBytes(UTF_8).length.toLong
    case N(v)    => v.length.toLong
    case Bool(_) => 1L
    case Null    => 1L
    case L(vs)   => 3L + vs.map(x => 1L + sizeOf(x)).sum
    case M(m)    => 3L + m.map((k, v) => 1L + k.getBytes(UTF_8).length + sizeOf(v)).sum

  def itemSize(item: Item): Long =
    item.map((k, v) => k.getBytes(UTF_8).length.toLong + sizeOf(v)).sum

type Item = Map[String, Attr]

/** Typed reads from an item; a missing or mistyped attribute is an error naming it. */
object ItemReader:
  def s(item: Item, name: String): Either[String, String] = item.get(name) match
    case Some(Attr.S(v)) => Right(v)
    case other           => Left(s"attribute $name: expected S, got $other")

  def n(item: Item, name: String): Either[String, Long] = item.get(name) match
    case Some(Attr.N(v)) => v.toLongOption.toRight(s"attribute $name: not an integer: $v")
    case other           => Left(s"attribute $name: expected N, got $other")

  def optS(item: Item, name: String): Either[String, Option[String]] = item.get(name) match
    case None | Some(Attr.Null) => Right(None)
    case Some(Attr.S(v))        => Right(Some(v))
    case other                  => Left(s"attribute $name: expected S, got $other")

  def strMap(item: Item, name: String): Either[String, Map[String, String]] = item.get(name) match
    case None            => Right(Map.empty)
    case Some(Attr.M(m)) =>
      m.foldLeft[Either[String, Map[String, String]]](Right(Map.empty)) {
        case (acc, (k, Attr.S(v))) => acc.map(_ + (k -> v))
        case (_, (k, v))           => Left(s"attribute $name.$k: expected S, got $v")
      }
    case other => Left(s"attribute $name: expected M, got $other")

  def strList(item: Item, name: String): Either[String, List[String]] = item.get(name) match
    case None             => Right(Nil)
    case Some(Attr.L(vs)) =>
      vs.foldRight[Either[String, List[String]]](Right(Nil)) {
        case (Attr.S(v), acc) => acc.map(v :: _)
        case (v, _)           => Left(s"attribute $name: list entry $v is not S")
      }
    case other => Left(s"attribute $name: expected L, got $other")

/** Write condition, rendered to a DynamoDB `ConditionExpression` by the adapter and evaluated
  * directly by local fakes ([[holds]] is the reference semantics).
  */
enum Condition:
  /** `attribute_not_exists(#pk)`: create only. */
  case NotExists(partitionKey: String)

  /** `attribute_not_exists(#pk) OR #a <> :v`: upsert by stable key unless `attr` already equals
    * `value` (same runId: idempotent skip).
    */
  case NotExistsOrDiffers(partitionKey: String, attr: String, value: Attr)

  /** `#a = :v`: optimistic version check or status transition. */
  case AttrEquals(attr: String, value: Attr)

  def holds(existing: Option[Item]): Boolean = this match
    case NotExists(_)                => existing.isEmpty
    case NotExistsOrDiffers(_, a, v) => existing.forall(_.get(a) != Some(v))
    case AttrEquals(a, v)            => existing.exists(_.get(a) == Some(v))

  /** (expression, attribute names, attribute values) for `PutItem`. */
  def render: (String, Map[String, String], Map[String, Attr]) = this match
    case NotExists(pk)                => ("attribute_not_exists(#pk)", Map("#pk" -> pk), Map.empty)
    case NotExistsOrDiffers(pk, a, v) =>
      ("attribute_not_exists(#pk) OR #a <> :v", Map("#pk" -> pk, "#a" -> a), Map(":v" -> v))
    case AttrEquals(a, v) => ("#a = :v", Map("#a" -> a), Map(":v" -> v))

/** Port: low-level conditional key-value access. No delete, no scan, no unconditional put. */
trait KeyValueStore:
  /** Conditional put; a failed condition is [[StoreFailure.ConditionFailed]]. */
  def put(table: String, item: Item, condition: Condition): Either[StoreFailure, Unit]

  /** Strongly consistent get by full primary key. */
  def get(table: String, key: Item): Either[StoreFailure, Option[Item]]

/** Key schema of one table. Table creation, key types and TTL enablement belong to Terraform. */
final case class TableSchema(
    logicalName: String,
    partitionKey: String,
    sortKey: Option[String],
    ttlAttribute: Option[String]
)

/** The operational tables. All key attributes are strings (S). */
object DynamoSchemas:
  val RunLedger        = TableSchema("RunLedger", "runId", Some("entry"), None)
  val EntityLinkCache  = TableSchema("EntityLinkCache", "sourceRef", Some("linkType"), None)
  val QuerySession     = TableSchema("QuerySession", "sessionId", None, Some("expiresAt"))
  val EvidenceBundle   = TableSchema("EvidenceBundle", "bundleId", None, None)
  val ArtifactRegistry = TableSchema("ArtifactRegistry", "runId", Some("artifactKey"), None)

  /** Append-only runtime audit log ([[DynamoAuditStore]]): hash key `auditId` (S), no sort key, TTL
    * attribute `expiresAt` (epoch seconds).
    */
  val Audit                  = TableSchema("Audit", "auditId", None, Some("expiresAt"))
  val all: List[TableSchema] =
    List(RunLedger, EntityLinkCache, QuerySession, EvidenceBundle, ArtifactRegistry, Audit)

object DynamoLimits:
  /** UNVERIFIED (AWS docs not retrieved this session): the DynamoDB item size limit is believed to
    * be 400 KB. Items are checked against this bound before a put.
    */
  val MaxItemBytesUnverified: Long = 400L * 1024L

private def sizeChecked(table: String, item: Item): Either[StoreFailure, Item] =
  val size = Attr.itemSize(item)
  if size > DynamoLimits.MaxItemBytesUnverified then
    Left(StoreFailure.Fatal(s"item for $table is $size bytes, above the item size bound"))
  else Right(item)

// ------------------------------------------------------------------------------------ RunLedger

/** Ledger status of one table load.
  *
  *   - STARTED: the entry exists; the load has not finished (or crashed). Resumed by a rerun.
  *   - SUBMITTED: Neptune only. CSVs are staged and bulk-load jobs are submitted but not yet
  *     confirmed. A rerun first confirms the job (see `NeptuneLoader.confirm`); it never skips.
  *   - COMPLETED: every row of the table was stored and nothing was rejected (`rejected` = 0). The
  *     only status a same-run rerun skips.
  *   - COMPLETED_WITH_REJECTIONS: the store work finished, but `rejected` (> 0) rows of the table
  *     were rejected. A same-run rerun loads the table again.
  *   - FAILED: the store-side work failed (for example a failed Neptune bulk-load job). Resumed by
  *     a rerun.
  */
enum LedgerStatus(val wire: String):
  case Started                 extends LedgerStatus("STARTED")
  case Submitted               extends LedgerStatus("SUBMITTED")
  case Completed               extends LedgerStatus("COMPLETED")
  case CompletedWithRejections extends LedgerStatus("COMPLETED_WITH_REJECTIONS")
  case Failed                  extends LedgerStatus("FAILED")
object LedgerStatus:
  def parse(s: String): Either[String, LedgerStatus] =
    values.find(_.wire == s).toRight(s"unknown ledger status $s")

  /** The finished status for a table with `rejected` rejected rows. */
  def finished(rejected: Long): LedgerStatus =
    if rejected == 0L then Completed else CompletedWithRejections

/** One ledger entry: the load of one table of one run into one target. `entry` is
  * `<target>#<table>`. `codeVersion`, `datasetId` and `datasetVersion` are the INPUT provenance
  * (the manifest producer, for example the Spark commit). `detail` holds loader-specific
  * provenance: the storage loader's own code version (`loaderCodeVersion`) and effective parameters
  * (`loaderParameters`, JSON), bulk-load IDs, embedding model and report keys.
  */
final case class LedgerEntry(
    runId: RunId,
    target: LoadTarget,
    table: LoadTable,
    status: LedgerStatus,
    written: Long,
    rejected: Long,
    codeVersion: String,
    datasetId: String,
    datasetVersion: String,
    detail: Map[String, String],
    version: Long,
    updatedAtMs: Long
)

/** RunLedger table (PK `runId`, SK `entry` = `<target>#<table>`). Records the runId of every table
  * write. Entries are created with `attribute_not_exists` and advanced with a `version` check.
  */
final class RunLedger(store: KeyValueStore, tableName: String, retry: Retry, clock: Clock):
  private val schema = DynamoSchemas.RunLedger

  def entryKey(target: LoadTarget, table: String): String = s"${target.wire}#$table"

  private def key(runId: RunId, target: LoadTarget, table: String): Item =
    Map(schema.partitionKey -> Attr.S(runId.value), "entry" -> Attr.S(entryKey(target, table)))

  def toItem(e: LedgerEntry): Item =
    key(e.runId, e.target, e.table.table) ++ Map(
      "status"         -> Attr.S(e.status.wire),
      "loadTable"      -> Attr.S(upickle.default.write(e.table)),
      "written"        -> Attr.num(e.written),
      "rejected"       -> Attr.num(e.rejected),
      "codeVersion"    -> Attr.S(e.codeVersion),
      "datasetId"      -> Attr.S(e.datasetId),
      "datasetVersion" -> Attr.S(e.datasetVersion),
      "detail"         -> Attr.M(e.detail.map((k, v) => k -> Attr.S(v))),
      "version"        -> Attr.num(e.version),
      "updatedAtMs"    -> Attr.num(e.updatedAtMs)
    )

  def fromItem(item: Item): Either[String, LedgerEntry] =
    for
      run    <- ItemReader.s(item, "runId").flatMap(RunId.parse(_).left.map(_.toString))
      entry  <- ItemReader.s(item, "entry")
      target <- LoadTarget.values
        .find(t => entry.startsWith(t.wire + "#"))
        .toRight(s"bad ledger entry $entry")
      tjson <- ItemReader.s(item, "loadTable")
      table <- scala.util
        .Try(upickle.default.read[LoadTable](tjson))
        .toEither
        .left
        .map(_.getMessage)
      status <- ItemReader.s(item, "status").flatMap(LedgerStatus.parse)
      w      <- ItemReader.n(item, "written")
      r      <- ItemReader.n(item, "rejected")
      cv     <- ItemReader.s(item, "codeVersion")
      di     <- ItemReader.s(item, "datasetId")
      dv     <- ItemReader.s(item, "datasetVersion")
      detail <- ItemReader.strMap(item, "detail")
      v      <- ItemReader.n(item, "version")
      u      <- ItemReader.n(item, "updatedAtMs")
    yield LedgerEntry(run, target, table, status, w, r, cv, di, dv, detail, v, u)

  def find(
      runId: RunId,
      target: LoadTarget,
      table: String
  ): Either[StoreFailure, Option[LedgerEntry]] =
    retry.run(store.get(tableName, key(runId, target, table))).flatMap {
      case None       => Right(None)
      case Some(item) =>
        fromItem(item).map(Some(_)).left.map(m => StoreFailure.Fatal(s"bad ledger item: $m"))
    }

  /** Skip rule: true only when the same run already COMPLETED the same table content
    * ([[LoadManifest.isIdempotentSkip]]). STARTED, SUBMITTED, COMPLETED_WITH_REJECTIONS and FAILED
    * are never skipped.
    */
  def isSkip(m: LoadManifest, t: LoadTable): Either[StoreFailure, Boolean] =
    find(m.runId, m.target, t.table).map(e => RunLedger.skips(e, m, t))

  def start(m: LoadManifest, t: LoadTable): Either[StoreFailure, LedgerEntry] =
    start(m, t, Map.empty)

  /** Start (or resume) the entry for `t`. A crashed run left in STARTED or FAILED is resumed: the
    * writes are idempotent upserts. An entry of the same run with different table content is a
    * conflict. `loaderDetail` (the storage loader's code version and parameters) is recorded in
    * `detail` of a fresh entry.
    */
  def start(
      m: LoadManifest,
      t: LoadTable,
      loaderDetail: Map[String, String]
  ): Either[StoreFailure, LedgerEntry] =
    val fresh = LedgerEntry(
      m.runId,
      m.target,
      t,
      LedgerStatus.Started,
      0L,
      0L,
      m.provenance.codeVersion,
      m.provenance.datasetId,
      m.provenance.datasetVersion,
      loaderDetail ++ Map("outputRoot" -> m.outputRoot),
      1L,
      clock.nowMillis()
    )
    retry.run(
      sizeChecked(tableName, toItem(fresh))
        .flatMap(store.put(tableName, _, Condition.NotExists(schema.partitionKey)))
    ) match
      case Right(())                             => Right(fresh)
      case Left(_: StoreFailure.ConditionFailed) =>
        find(m.runId, m.target, t.table).flatMap {
          case Some(e) if e.table != t =>
            Left(
              StoreFailure.ConditionFailed(
                s"run ${m.runId.value} already recorded different content for table ${t.table}"
              )
            )
          case Some(e) => Right(e)
          case None    => Left(StoreFailure.Fatal("ledger entry vanished after a failed condition"))
        }
      case Left(other) => Left(other)

  /** Advance an entry (version check `version = :expected`). COMPLETED requires `rejected` = 0 and
    * COMPLETED_WITH_REJECTIONS requires `rejected` > 0, so a table with rejected rows can never be
    * recorded as plain COMPLETED.
    */
  def advance(
      e: LedgerEntry,
      status: LedgerStatus,
      written: Long,
      rejected: Long,
      detail: Map[String, String]
  ): Either[StoreFailure, LedgerEntry] =
    if status == LedgerStatus.Completed && rejected != 0L then
      Left(StoreFailure.Fatal(s"${e.table.table}: COMPLETED with $rejected rejected rows"))
    else if status == LedgerStatus.CompletedWithRejections && rejected <= 0L then
      Left(StoreFailure.Fatal(s"${e.table.table}: COMPLETED_WITH_REJECTIONS without rejections"))
    else advanceChecked(e, status, written, rejected, detail)

  private def advanceChecked(
      e: LedgerEntry,
      status: LedgerStatus,
      written: Long,
      rejected: Long,
      detail: Map[String, String]
  ): Either[StoreFailure, LedgerEntry] =
    val next = e.copy(
      status = status,
      written = written,
      rejected = rejected,
      detail = e.detail ++ detail,
      version = e.version + 1,
      updatedAtMs = clock.nowMillis()
    )
    retry
      .run(
        sizeChecked(tableName, toItem(next))
          .flatMap(store.put(tableName, _, Condition.AttrEquals("version", Attr.num(e.version))))
      )
      .map(_ => next)

object RunLedger:
  /** The skip rule on an already read entry: COMPLETED with the same run and table content. */
  def skips(e: Option[LedgerEntry], m: LoadManifest, t: LoadTable): Boolean = e match
    case Some(x) if x.status == LedgerStatus.Completed =>
      LoadManifest.isIdempotentSkip(x.runId, x.table, m.runId, t)
    case _ => false

// ------------------------------------------------------------------------------ EntityLinkCache

/** A cached link from a source reference (mention ref, ORCID, DOI, ...) to a resolved entity. */
final case class EntityLink(
    sourceRef: String,
    linkType: String,
    targetId: String,
    policyVersion: String,
    runId: RunId
)

enum WriteOutcome:
  case Written
  case SkippedIdentical

/** EntityLinkCache table (PK `sourceRef`, SK `linkType`). Upsert by stable key: a new runId
  * overwrites (condition `attribute_not_exists(#pk) OR runId <> :run`). When the condition fails
  * (the same runId already wrote the key), the stored item is read back: identical `targetId` and
  * `policyVersion` is an idempotent [[WriteOutcome.SkippedIdentical]]; anything else is a
  * [[StoreFailure.ConditionFailed]] conflict (human decision on F7, 2026-11-22).
  */
final class EntityLinkCache(store: KeyValueStore, tableName: String, retry: Retry, clock: Clock):
  private val schema = DynamoSchemas.EntityLinkCache

  def toItem(l: EntityLink): Item = Map(
    "sourceRef"     -> Attr.S(l.sourceRef),
    "linkType"      -> Attr.S(l.linkType),
    "targetId"      -> Attr.S(l.targetId),
    "policyVersion" -> Attr.S(l.policyVersion),
    "runId"         -> Attr.S(l.runId.value),
    "updatedAtMs"   -> Attr.num(clock.nowMillis())
  )

  def fromItem(item: Item): Either[String, EntityLink] =
    for
      s   <- ItemReader.s(item, "sourceRef")
      lt  <- ItemReader.s(item, "linkType")
      t   <- ItemReader.s(item, "targetId")
      p   <- ItemReader.s(item, "policyVersion")
      run <- ItemReader.s(item, "runId").flatMap(RunId.parse(_).left.map(_.toString))
    yield EntityLink(s, lt, t, p, run)

  def put(l: EntityLink): Either[StoreFailure, WriteOutcome] =
    val cond = Condition.NotExistsOrDiffers(schema.partitionKey, "runId", Attr.S(l.runId.value))
    retry.run(sizeChecked(tableName, toItem(l)).flatMap(store.put(tableName, _, cond))) match
      case Right(())                             => Right(WriteOutcome.Written)
      case Left(_: StoreFailure.ConditionFailed) =>
        get(l.sourceRef, l.linkType).flatMap {
          case Some(s)
              if s.runId == l.runId && s.targetId == l.targetId &&
                s.policyVersion == l.policyVersion =>
            Right(WriteOutcome.SkippedIdentical)
          case Some(s) =>
            Left(
              StoreFailure.ConditionFailed(
                s"link ${l.sourceRef}/${l.linkType} of run ${s.runId.value} holds target " +
                  s"${s.targetId} (policy ${s.policyVersion}); refused ${l.targetId} (policy ${l.policyVersion})"
              )
            )
          case None =>
            Left(StoreFailure.Fatal("entity link vanished after a failed condition"))
        }
      case Left(f) => Left(f)

  def get(sourceRef: String, linkType: String): Either[StoreFailure, Option[EntityLink]] =
    retry
      .run(
        store.get(tableName, Map("sourceRef" -> Attr.S(sourceRef), "linkType" -> Attr.S(linkType)))
      )
      .flatMap {
        case None    => Right(None)
        case Some(i) => fromItem(i).map(Some(_)).left.map(StoreFailure.Fatal(_))
      }

// --------------------------------------------------------------------------------- QuerySession

/** Runtime session state. `state` is opaque JSON owned by the caller. `expiresAt` is epoch seconds,
  * the TTL attribute (TTL enablement on the table is Terraform's job).
  */
final case class QuerySessionItem(
    sessionId: String,
    version: Long,
    state: String,
    createdAtMs: Long,
    updatedAtMs: Long,
    expiresAt: Long
)

/** QuerySession table (PK `sessionId`, TTL attribute `expiresAt`). Created with
  * `attribute_not_exists`, updated with an optimistic `version` check. The TTL is
  * `storage.ttl.querySessionSeconds` from config. It and the Audit table ([[DynamoAuditStore]]) are
  * the only tables with a TTL.
  */
final class QuerySessions(
    store: KeyValueStore,
    tables: DynamoTables,
    retry: Retry,
    clock: Clock
):
  private val schema = DynamoSchemas.QuerySession
  private def table  = tables.querySession

  private def expiry(nowMs: Long): Long = nowMs / 1000L + tables.querySessionTtlSeconds.toLong

  def toItem(s: QuerySessionItem): Item = Map(
    "sessionId"   -> Attr.S(s.sessionId),
    "version"     -> Attr.num(s.version),
    "state"       -> Attr.S(s.state),
    "createdAtMs" -> Attr.num(s.createdAtMs),
    "updatedAtMs" -> Attr.num(s.updatedAtMs),
    "expiresAt"   -> Attr.num(s.expiresAt)
  )

  def fromItem(i: Item): Either[String, QuerySessionItem] =
    for
      id <- ItemReader.s(i, "sessionId")
      v  <- ItemReader.n(i, "version")
      st <- ItemReader.s(i, "state")
      c  <- ItemReader.n(i, "createdAtMs")
      u  <- ItemReader.n(i, "updatedAtMs")
      e  <- ItemReader.n(i, "expiresAt")
    yield QuerySessionItem(id, v, st, c, u, e)

  def create(sessionId: String, state: String): Either[StoreFailure, QuerySessionItem] =
    val now = clock.nowMillis()
    val s   = QuerySessionItem(sessionId, 1L, state, now, now, expiry(now))
    retry
      .run(
        sizeChecked(table, toItem(s))
          .flatMap(store.put(table, _, Condition.NotExists(schema.partitionKey)))
      )
      .map(_ => s)

  /** Replace the state when the stored version is still `expectedVersion`; refreshes the TTL. */
  def update(
      current: QuerySessionItem,
      state: String
  ): Either[StoreFailure, QuerySessionItem] =
    val now  = clock.nowMillis()
    val next =
      current.copy(
        version = current.version + 1,
        state = state,
        updatedAtMs = now,
        expiresAt = expiry(now)
      )
    retry
      .run(
        sizeChecked(table, toItem(next))
          .flatMap(store.put(table, _, Condition.AttrEquals("version", Attr.num(current.version))))
      )
      .map(_ => next)

  def get(sessionId: String): Either[StoreFailure, Option[QuerySessionItem]] =
    retry.run(store.get(table, Map("sessionId" -> Attr.S(sessionId)))).flatMap {
      case None    => Right(None)
      case Some(i) => fromItem(i).map(Some(_)).left.map(StoreFailure.Fatal(_))
    }

// ------------------------------------------------------------------------------- EvidenceBundle

/** EvidenceBundle table (PK `bundleId`). Bundles are immutable and carry no TTL (reading R2): an
  * existing bundle with the same SHA-256 is an idempotent skip; different content is a conflict.
  * The stored `bundle` attribute is the core wire JSON ([[scholarchain.core.EvidenceBundle]]).
  */
final class EvidenceBundles(store: KeyValueStore, tableName: String, retry: Retry, clock: Clock):
  private val schema = DynamoSchemas.EvidenceBundle

  def toItem(b: EvidenceBundle, json: String): Item = Map(
    "bundleId"      -> Attr.S(b.bundleId),
    "schemaVersion" -> Attr.num(b.schemaVersion.toLong),
    "bundle"        -> Attr.S(json),
    "sha256"        -> Attr.S(Hashing.sha256Hex(json)),
    "codeVersion"   -> Attr.S(b.provenance.codeVersion),
    "createdAtMs"   -> Attr.num(clock.nowMillis())
  )

  def put(b: EvidenceBundle): Either[StoreFailure, WriteOutcome] =
    val json = Wire.write(b)
    val item = toItem(b, json)
    retry.run(
      sizeChecked(tableName, item)
        .flatMap(store.put(tableName, _, Condition.NotExists(schema.partitionKey)))
    ) match
      case Right(())                             => Right(WriteOutcome.Written)
      case Left(_: StoreFailure.ConditionFailed) =>
        get(b.bundleId).flatMap {
          case Some((_, sha)) if sha == Hashing.sha256Hex(json) =>
            Right(WriteOutcome.SkippedIdentical)
          case _ =>
            Left(
              StoreFailure.ConditionFailed(s"bundle ${b.bundleId} exists with different content")
            )
        }
      case Left(f) => Left(f)

  /** The stored bundle and its SHA-256. The stored `sha256` must equal the SHA-256 of the stored
    * `bundle` JSON (otherwise Fatal: the item was altered), and the bundle is re-validated by the
    * core reader.
    */
  def get(bundleId: String): Either[StoreFailure, Option[(EvidenceBundle, String)]] =
    retry.run(store.get(tableName, Map("bundleId" -> Attr.S(bundleId)))).flatMap {
      case None    => Right(None)
      case Some(i) =>
        (for
          json <- ItemReader.s(i, "bundle")
          sha  <- ItemReader.s(i, "sha256")
          _    <- Either.cond(
            Hashing.sha256Hex(json) == sha,
            (),
            s"bundle $bundleId does not match its stored sha256"
          )
          b <- Wire.read[EvidenceBundle](json).left.map(_.toString)
        yield Some((b, sha))).left.map(StoreFailure.Fatal(_))
    }

// ----------------------------------------------------------------------------- ArtifactRegistry

final case class Artifact(
    runId: RunId,
    artifactKey: String,
    bucket: String,
    sha256: String,
    kind: String,
    sourceRefs: List[String]
)

/** ArtifactRegistry table (PK `runId`, SK `artifactKey` = the S3 key). One immutable item per
  * object a run wrote. Same key and same SHA-256: skip; different SHA-256: conflict.
  */
final class ArtifactRegistry(store: KeyValueStore, tableName: String, retry: Retry, clock: Clock):
  private val schema = DynamoSchemas.ArtifactRegistry

  def toItem(a: Artifact): Item = Map(
    "runId"       -> Attr.S(a.runId.value),
    "artifactKey" -> Attr.S(a.artifactKey),
    "bucket"      -> Attr.S(a.bucket),
    "sha256"      -> Attr.S(a.sha256),
    "kind"        -> Attr.S(a.kind),
    "sourceRefs"  -> Attr.L(a.sourceRefs.map(Attr.S(_))),
    "createdAtMs" -> Attr.num(clock.nowMillis())
  )

  def register(a: Artifact): Either[StoreFailure, WriteOutcome] =
    retry.run(
      sizeChecked(tableName, toItem(a))
        .flatMap(store.put(tableName, _, Condition.NotExists(schema.partitionKey)))
    ) match
      case Right(())                             => Right(WriteOutcome.Written)
      case Left(_: StoreFailure.ConditionFailed) =>
        retry
          .run(
            store.get(
              tableName,
              Map("runId" -> Attr.S(a.runId.value), "artifactKey" -> Attr.S(a.artifactKey))
            )
          )
          .flatMap {
            case Some(i) if i.get("sha256").contains(Attr.S(a.sha256)) =>
              Right(WriteOutcome.SkippedIdentical)
            case _ =>
              Left(
                StoreFailure
                  .ConditionFailed(s"artifact ${a.artifactKey} registered with other content")
              )
          }
      case Left(f) => Left(f)
