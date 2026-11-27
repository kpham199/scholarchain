package scholarchain.storage

import org.scalatest.funsuite.AnyFunSuite
import scholarchain.core.*
import scholarchain.storage.StorageFixtures.*
import scholarchain.storage.aws.AttributeValues

/** DynamoDB schemas, the AttributeValue mapper and conditional-write behavior. */
class DynamoContractSpec extends AnyFunSuite:
  private val retry  = Retry(settings.retry, RecordingSleeper(), () => 0.0)
  private val tables = settings.dynamo

  test("serialization: AttributeValue mapping round-trips every attribute type") {
    val item: Item = Map(
      "s" -> Attr.S("x"),
      "n" -> Attr.num(42L),
      "d" -> Attr.num(0.25),
      "b" -> Attr.Bool(true),
      "z" -> Attr.Null,
      "l" -> Attr.L(List(Attr.S("a"), Attr.num(1L))),
      "m" -> Attr.M(Map("k" -> Attr.S("v")))
    )
    val av = AttributeValues.itemTo(item)
    assert(av.get("n").n() == "42" && av.get("d").n() == "0.25" && av.get("z").nul())
    assert(
      AttributeValues.itemFrom(
        scala.jdk.CollectionConverters.MapHasAsScala(av).asScala.toMap
      ) == Right(item)
    )
  }

  test("conditions render to DynamoDB expressions and agree with the reference semantics") {
    assert(Condition.NotExists("runId").render._1 == "attribute_not_exists(#pk)")
    val up = Condition.NotExistsOrDiffers("sourceRef", "runId", Attr.S("run:x"))
    assert(
      up.render == (
        "attribute_not_exists(#pk) OR #a <> :v",
        Map("#pk" -> "sourceRef", "#a" -> "runId"),
        Map(":v"  -> Attr.S("run:x"))
      )
    )
    assert(up.holds(None))
    assert(!up.holds(Some(Map("runId" -> Attr.S("run:x")))))
    assert(up.holds(Some(Map("runId" -> Attr.S("run:y")))))
    assert(Condition.AttrEquals("version", Attr.num(1L)).render._1 == "#a = :v")
  }

  test("schemas: explicit keys; only QuerySession and Audit have a TTL attribute") {
    assert(DynamoSchemas.RunLedger == TableSchema("RunLedger", "runId", Some("entry"), None))
    assert(DynamoSchemas.EntityLinkCache.sortKey.contains("linkType"))
    assert(DynamoSchemas.ArtifactRegistry.sortKey.contains("artifactKey"))
    assert(DynamoSchemas.all.flatMap(_.ttlAttribute) == List("expiresAt", "expiresAt"))
    assert(
      DynamoSchemas.all.filter(_.ttlAttribute.isDefined).map(_.logicalName) == List(
        "QuerySession",
        "Audit"
      )
    )
    assert(DynamoSchemas.QuerySession.ttlAttribute.contains("expiresAt"))
    assert(DynamoSchemas.EvidenceBundle.ttlAttribute.isEmpty)
  }

  test(
    "RunLedger: create-only start, resume of the same content, conflict on other content, version check"
  ) {
    val kv     = InMemoryKeyValueStore(tables)
    val ledger = RunLedger(kv, tables.runLedger, retry, FixedClock(1000L))
    val rows   = neptuneRows()
    val m      = manifest(LoadTarget.Neptune, runId("D1"), neptuneTables(rows))
    val t      = m.tables.head
    val e      = ledger.start(m, t).toOption.get
    assert(kv.conditions.last._2 == Condition.NotExists("runId"))
    assert(ledger.start(m, t) == Right(e), "a STARTED entry is resumed")
    val other = t.copy(rows = 99)
    assert(ledger.start(m, other).left.exists(_.isInstanceOf[StoreFailure.ConditionFailed]))
    val next = ledger.advance(e, LedgerStatus.Completed, 3, 0, Map("k" -> "v")).toOption.get
    assert(next.version == 2)
    assert(
      ledger
        .advance(e, LedgerStatus.Failed, 0, 0, Map.empty)
        .left
        .exists(_.isInstanceOf[StoreFailure.ConditionFailed])
    )
    assert(
      ledger.find(m.runId, m.target, t.table).toOption.flatten.map(_.status) == Some(
        LedgerStatus.Completed
      )
    )
    assert(ledger.isSkip(m, t) == Right(true))
    assert(ledger.isSkip(m.copy(runId = runId("D2")), t) == Right(false))
  }

  test(
    "F7 EntityLinkCache: identical same-run write is skipped; other target or policy in the same run conflicts; a new runId overwrites"
  ) {
    val kv    = InMemoryKeyValueStore(tables)
    val cache = EntityLinkCache(kv, tables.entityLinkCache, retry, FixedClock(1L))
    val ref   = s"mref:${w1.value}#0"
    val l1    = EntityLink(ref, "mention_researcher", r1.value, "v1", runId("E1"))
    assert(cache.put(l1) == Right(WriteOutcome.Written))
    assert(cache.put(l1) == Right(WriteOutcome.SkippedIdentical))
    assert(
      cache
        .put(l1.copy(targetId = r2.value))
        .left
        .exists(_.isInstanceOf[StoreFailure.ConditionFailed])
    )
    assert(
      cache
        .put(l1.copy(policyVersion = "v2"))
        .left
        .exists(_.isInstanceOf[StoreFailure.ConditionFailed])
    )
    assert(cache.get(ref, "mention_researcher").map(_.map(_.targetId)) == Right(Some(r1.value)))
    val l2 = l1.copy(targetId = r2.value, runId = runId("E2"))
    assert(cache.put(l2) == Right(WriteOutcome.Written))
    assert(cache.get(ref, "mention_researcher").map(_.map(_.runId)) == Right(Some(runId("E2"))))
  }

  test("QuerySession: TTL from config, create-only, optimistic version updates") {
    val kv       = InMemoryKeyValueStore(tables)
    val clock    = FixedClock(1_700_000_000_000L)
    val sessions = QuerySessions(kv, tables, retry, clock)
    val s        = sessions.create("sess-1", """{"q":1}""").toOption.get
    assert(s.expiresAt == 1_700_000_000L + 900L)
    assert(kv.items(tables.querySession).head("expiresAt") == Attr.num(1_700_000_900L))
    assert(
      sessions.create("sess-1", "{}").left.exists(_.isInstanceOf[StoreFailure.ConditionFailed])
    )
    clock.now += 60_000L
    val u = sessions.update(s, """{"q":2}""").toOption.get
    assert(u.version == 2 && u.expiresAt == 1_700_000_060L + 900L)
    assert(sessions.update(s, "{}").left.exists(_.isInstanceOf[StoreFailure.ConditionFailed]))
    assert(sessions.get("sess-1").map(_.map(_.state)) == Right(Some("""{"q":2}""")))
  }

  private def bundle(id: String, score: Double) =
    EvidenceBundle(
      1,
      id,
      List(
        EvidenceItem(
          1,
          "ev-1",
          EvidenceType.values.head,
          w1.value,
          "graph.coauthors",
          None,
          score,
          provenance()
        )
      ),
      provenance()
    )

  test(
    "EvidenceBundle: no TTL, immutable; identical re-put is skipped, different content conflicts"
  ) {
    val kv = InMemoryKeyValueStore(tables)
    val eb = EvidenceBundles(kv, tables.evidenceBundle, retry, FixedClock(1L))
    assert(eb.put(bundle("b-1", 0.5)) == Right(WriteOutcome.Written))
    assert(!kv.items(tables.evidenceBundle).head.contains("expiresAt"))
    assert(eb.put(bundle("b-1", 0.5)) == Right(WriteOutcome.SkippedIdentical))
    assert(eb.put(bundle("b-1", 0.9)).left.exists(_.isInstanceOf[StoreFailure.ConditionFailed]))
    assert(eb.get("b-1").map(_.map(_._1.items.head.score)) == Right(Some(0.5)))
  }

  test("F14 EvidenceBundle: a stored bundle that does not match its stored sha256 is refused") {
    val kv       = InMemoryKeyValueStore(tables)
    val eb       = EvidenceBundles(kv, tables.evidenceBundle, retry, FixedClock(1L))
    val original = bundle("b-tamper", 0.5)
    assert(eb.put(original) == Right(WriteOutcome.Written))
    assert(eb.get("b-tamper").map(_.map(_._1)) == Right(Some(original)))
    val (k, item) = kv.data.find(_._1._1 == tables.evidenceBundle).get
    kv.data(k) = item.updated("bundle", Attr.S(Wire.write(bundle("b-tamper", 0.99))))
    assert(eb.get("b-tamper").left.exists(_.isInstanceOf[StoreFailure.Fatal]))
    assert(eb.put(original).isLeft, "no idempotent skip over altered content")
  }

  test("F4 RunLedger: status set, only COMPLETED is skipped, COMPLETED requires zero rejections") {
    assert(
      LedgerStatus.values.map(_.wire).toList ==
        List("STARTED", "SUBMITTED", "COMPLETED", "COMPLETED_WITH_REJECTIONS", "FAILED")
    )
    assert(
      LedgerStatus.parse("COMPLETED_WITH_REJECTIONS") == Right(LedgerStatus.CompletedWithRejections)
    )
    assert(LedgerStatus.finished(0L) == LedgerStatus.Completed)
    assert(LedgerStatus.finished(2L) == LedgerStatus.CompletedWithRejections)
    val rows = neptuneRows()
    val m    = manifest(LoadTarget.Neptune, runId("D4"), neptuneTables(rows))
    m.tables.zip(List(LedgerStatus.Started, LedgerStatus.Submitted, LedgerStatus.Failed)).foreach {
      (t, s) =>
        val kv     = InMemoryKeyValueStore(tables)
        val ledger = RunLedger(kv, tables.runLedger, retry, FixedClock(1L))
        val e      = ledger.start(m, t).toOption.get
        val e2     = if s == LedgerStatus.Started then e
        else ledger.advance(e, s, 1, 0, Map.empty).toOption.get
        assert(ledger.isSkip(m, t) == Right(false), s)
        val bad = ledger.advance(e2, LedgerStatus.Completed, 3, 1, Map.empty)
        assert(bad.left.exists(_.isInstanceOf[StoreFailure.Fatal]), "COMPLETED with rejections")
        assert(ledger.advance(e2, LedgerStatus.CompletedWithRejections, 3, 0, Map.empty).isLeft)
        val cwr = ledger.advance(e2, LedgerStatus.CompletedWithRejections, 3, 1, Map.empty)
        assert(
          cwr.map(x => (x.status, x.rejected)) == Right((LedgerStatus.CompletedWithRejections, 1L))
        )
        assert(ledger.isSkip(m, t) == Right(false), "COMPLETED_WITH_REJECTIONS is not skipped")
        assert(
          ledger.find(m.runId, m.target, t.table).map(_.map(_.status)) ==
            Right(Some(LedgerStatus.CompletedWithRejections))
        )
        val done = ledger.advance(cwr.toOption.get, LedgerStatus.Completed, 4, 0, Map.empty)
        assert(done.isRight && ledger.isSkip(m, t) == Right(true))
    }
  }

  test("ArtifactRegistry: immutable per (runId, key); missing and malformed metadata are errors") {
    val kv  = InMemoryKeyValueStore(tables)
    val reg = ArtifactRegistry(kv, tables.artifactRegistry, retry, FixedClock(1L))
    val a = Artifact(runId("A1"), "reports/x.json", "example-data-bucket", "ab" * 32, "report", Nil)
    assert(reg.register(a) == Right(WriteOutcome.Written))
    assert(reg.register(a) == Right(WriteOutcome.SkippedIdentical))
    assert(
      reg
        .register(a.copy(sha256 = "cd" * 32))
        .left
        .exists(_.isInstanceOf[StoreFailure.ConditionFailed])
    )

    val ledger = RunLedger(kv, tables.runLedger, retry, FixedClock(1L))
    assert(ledger.fromItem(Map("runId" -> Attr.S(runId("A1").value))).isLeft)
    assert(
      ledger.fromItem(Map("runId" -> Attr.S("not-a-run"), "entry" -> Attr.S("neptune#x"))).isLeft
    )
  }

  test("items above the item size bound are refused before any put") {
    val kv       = InMemoryKeyValueStore(tables)
    val sessions = QuerySessions(kv, tables, retry, FixedClock(0L))
    val huge     = "x" * (DynamoLimits.MaxItemBytesUnverified.toInt + 1)
    assert(sessions.create("big", huge).left.exists(_.isInstanceOf[StoreFailure.Fatal]))
    assert(kv.conditions.isEmpty)
  }
