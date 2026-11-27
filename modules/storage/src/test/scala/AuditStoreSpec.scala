package scholarchain.storage

import org.scalatest.funsuite.AnyFunSuite
import scholarchain.storage.StorageFixtures.*

/** DynamoAuditStore: append-only items through the KeyValueStore with put-if-absent. */
class AuditStoreSpec extends AnyFunSuite:
  private val table = "example-audit"

  private final class World:
    val kv    = InMemoryKeyValueStore(settings.dynamo, Map(table -> DynamoSchemas.Audit))
    val clock = FixedClock(1_700_000_000_123L)
    val store =
      DynamoAuditStore(kv, table, 3600, Retry(settings.retry, RecordingSleeper(), () => 0.0), clock)

  test("one item per entry: key, payload, hash, created timestamp and TTL; put-if-absent") {
    val w = World()
    assert(w.store.append("audit-1", """{"answer":"x"}""") == Right(WriteOutcome.Written))
    val item = w.kv.items(table).head
    assert(item("auditId") == Attr.S("audit-1"))
    assert(item("payload") == Attr.S("""{"answer":"x"}"""))
    assert(
      item("payloadSha256") == Attr.S(scholarchain.core.Hashing.sha256Hex("""{"answer":"x"}"""))
    )
    assert(item("createdAtMs") == Attr.N("1700000000123"))
    assert(item("expiresAt") == Attr.N((1_700_000_000L + 3600L).toString))
    assert(w.kv.conditions.last == (table -> Condition.NotExists("auditId")))
    assert(DynamoSchemas.Audit == TableSchema("Audit", "auditId", None, Some("expiresAt")))
  }

  test("a duplicate ID with other content is a conflict and never overwrites") {
    val w = World()
    assert(w.store.append("audit-1", """{"a":1}""").isRight)
    w.clock.now += 5000
    w.store.append("audit-1", """{"a":2}""") match
      case Left(StoreFailure.ConditionFailed(m)) => assert(m.contains("not overwritten"), m)
      case other                                 => fail(other.toString)
    assert(w.kv.items(table).size == 1)
    assert(w.store.get("audit-1").toOption.flatten.map(_.payload).contains("""{"a":1}"""))
    // the identical payload (a retried put whose first attempt landed) is an idempotent skip
    assert(w.store.append("audit-1", """{"a":1}""") == Right(WriteOutcome.SkippedIdentical))
    assert(w.kv.items(table).head("createdAtMs") == Attr.N("1700000000123"))
  }

  test("blank IDs and non-JSON payloads are refused before any put") {
    val w = World()
    assert(w.store.append(" ", "{}").isLeft)
    assert(w.store.append("a" * 513, "{}").isLeft)
    assert(w.store.append("audit-2", "not json").isLeft)
    assert(w.kv.conditions.isEmpty)
  }

  test("fromConfig: the store from ConfigLoader.auditTable writes the configured table and TTL") {
    val in       = getClass.getResourceAsStream("/scholarchain-defaults.json")
    val defaults = try new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8)
    finally in.close()
    def resolve(extra: Map[String, String]) =
      scholarchain.core.ConfigLoader.resolve(defaults, None, Map.empty, configValues ++ extra)
    val audit = "example-audit-cfg"
    val kv    = InMemoryKeyValueStore(settings.dynamo, Map(audit -> DynamoSchemas.Audit))
    val clock = FixedClock(1_700_000_000_123L)
    val retry = Retry(settings.retry, RecordingSleeper(), () => 0.0)
    val store = resolve(Map("storage.table.audit" -> audit))
      .flatMap(DynamoAuditStore.fromConfig(_, kv, retry, clock))
      .fold(es => fail(es.toString), identity)
    assert(store.append("audit-cfg-1", """{"a":1}""") == Right(WriteOutcome.Written))
    val item = kv.items(audit).head
    assert(item("expiresAt") == Attr.N((1_700_000_000L + 2592000L).toString))
    assert(kv.conditions.last == (audit -> Condition.NotExists("auditId")))

    // invalid audit config: no store (missing name, a name equal to another table, a bad TTL)
    val invalid = List(
      Map.empty[String, String],
      Map("storage.table.audit" -> "example-run-ledger"),
      Map("storage.table.audit" -> audit, "storage.ttl.auditSeconds" -> "0")
    )
    invalid.foreach { extra =>
      val built = resolve(extra).flatMap(DynamoAuditStore.fromConfig(_, kv, retry, clock))
      assert(built.isLeft, extra)
    }
    assert(kv.items(audit).size == 1)
  }
