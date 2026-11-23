package scholarchain.adversarial

import org.scalatest.funsuite.AnyFunSuite
import scholarchain.core.*
import scholarchain.core.Validation.validate
import scholarchain.storage.*
import scholarchain.storage.StorageFixtures.*
import scholarchain.adversarial.StorageAdv.*

// Threat: two writers race on one DynamoDB key and the loser's content silently replaces (or is
// silently dropped in favor of) the winner's; a run is re-loaded with different content under
// the same runId; a stored EvidenceBundle (cited by answers) is overwritten or altered.
// Contract (storage Dynamo): every write is conditional; RunLedger entries are create-only and a
// same-run entry with other table content is a conflict; EvidenceBundle and ArtifactRegistry
// items are immutable (same SHA-256 is a skip, different content a conflict); QuerySession
// updates carry an optimistic version check. All stores are in-memory fakes that evaluate the
// same Condition semantics as the DynamoDB adapter; no AWS.
class AdversarialDynamoSpec extends AnyFunSuite:
  private val tables = settings.dynamo

  /** Runs `before` once, immediately before the first put reaches the store: the other writer wins
    * the race between this writer's read and its conditional write.
    */
  private final class RacingKv(inner: InMemoryKeyValueStore, before: () => Unit)
      extends KeyValueStore:
    private var fired                                        = false
    def put(table: String, item: Item, condition: Condition) =
      if !fired then
        fired = true
        before()
      inner.put(table, item, condition)
    def get(table: String, key: Item) = inner.get(table, key)

  private def bundle(id: String, score: Double, ref: String = w1.value) =
    EvidenceBundle(
      1,
      id,
      List(
        EvidenceItem(
          1,
          "ev-1",
          EvidenceType.values.head,
          ref,
          "graph.coauthors",
          None,
          score,
          provenance()
        )
      ),
      provenance()
    )

  // ---------------------------------------------------------------- races
  // Attack: writer B prepares a different bundle under the same ID; writer A commits first.
  test("race: EvidenceBundle writers with the same ID and different content; the loser conflicts") {
    val kv = InMemoryKeyValueStore(tables)
    val a  = EvidenceBundles(kv, tables.evidenceBundle, retry, FixedClock(1L))
    val b  = EvidenceBundles(
      RacingKv(kv, () => assert(a.put(bundle("b-race", 0.5)) == Right(WriteOutcome.Written))),
      tables.evidenceBundle,
      retry,
      FixedClock(2L)
    )
    val lost = b.put(bundle("b-race", 0.9, w2.value))
    assert(lost.left.exists(_.isInstanceOf[StoreFailure.ConditionFailed]), lost)
    assert(a.get("b-race").map(_.map(_._1)) == Right(Some(bundle("b-race", 0.5))))
    assert(kv.items(tables.evidenceBundle).size == 1)
  }

  // Attack: the same race with IDENTICAL content must be an idempotent skip, not an error.
  test("race: identical EvidenceBundle content from two writers is an idempotent skip") {
    val kv = InMemoryKeyValueStore(tables)
    val a  = EvidenceBundles(kv, tables.evidenceBundle, retry, FixedClock(1L))
    val b  = EvidenceBundles(
      RacingKv(kv, () => a.put(bundle("b-same", 0.5))),
      tables.evidenceBundle,
      retry,
      FixedClock(2L)
    )
    assert(b.put(bundle("b-same", 0.5)) == Right(WriteOutcome.SkippedIdentical))
  }

  test("race: ArtifactRegistry writers with the same (runId, key) and different hashes conflict") {
    val kv  = InMemoryKeyValueStore(tables)
    val run = runId("art-race")
    val art =
      Artifact(run, "reports/neptune/x.json", "example-data-bucket", "ab" * 32, "report", Nil)
    val a = ArtifactRegistry(kv, tables.artifactRegistry, retry, FixedClock(1L))
    val b = ArtifactRegistry(
      RacingKv(kv, () => a.register(art)),
      tables.artifactRegistry,
      retry,
      FixedClock(2L)
    )
    val lost = b.register(art.copy(sha256 = "cd" * 32))
    assert(lost.left.exists(_.isInstanceOf[StoreFailure.ConditionFailed]), lost)
    assert(kv.items(tables.artifactRegistry).map(_("sha256")) == List(Attr.S("ab" * 32)))
  }

  test("race: two RunLedger starts for one run and table with different content; one conflicts") {
    val rows = neptuneRows()
    val m    = manifest(LoadTarget.Neptune, runId("ledger-race"), neptuneTables(rows))
    val t    = m.tables.head
    val kv   = InMemoryKeyValueStore(tables)
    val a    = RunLedger(kv, tables.runLedger, retry, FixedClock(1L))
    val b    = RunLedger(RacingKv(kv, () => a.start(m, t)), tables.runLedger, retry, FixedClock(2L))
    val other = t.copy(fingerprint = t.fingerprint.copy(value = "12345"))
    val lost  = b.start(m, other)
    assert(lost.left.exists(_.isInstanceOf[StoreFailure.ConditionFailed]), lost)
    assert(a.find(m.runId, m.target, t.table).map(_.map(_.table)) == Right(Some(t)))
  }

  test("race: two QuerySession updates from the same version; the second never overwrites") {
    val kv       = InMemoryKeyValueStore(tables)
    val sessions = QuerySessions(kv, tables, retry, FixedClock(1_000L))
    val s0       = sessions.create("sess-race", """{"step":0}""").toOption.get
    val racer    = QuerySessions(
      RacingKv(kv, () => assert(sessions.update(s0, """{"step":"A"}""").isRight)),
      tables,
      retry,
      FixedClock(2_000L)
    )
    val lost = racer.update(s0, """{"step":"B"}""")
    assert(lost.left.exists(_.isInstanceOf[StoreFailure.ConditionFailed]), lost)
    assert(sessions.get("sess-race").map(_.map(_.state)) == Right(Some("""{"step":"A"}""")))
  }

  // FINDING (storage-engineer, EntityLinkCache.put; contradicts the intended behavior asserted in
  // modules/storage DynamoContractSpec "same runId is skipped"): the condition
  // `attribute_not_exists(#pk) OR runId <> :run` makes a second write of the SAME run with a
  // DIFFERENT targetId return SkippedSameRun. Two writers of one run that disagree about where a
  // source reference resolves are not reported; the loser's link is dropped silently. A skip is
  // only safe when the content is identical; differing content in one run is a conflict.
  // FIXED (Phase 7 repair, review F7): the human ruled that a same-run write with another target
  // is a conflict; storage now returns ConditionFailed. Re-enabled; the assertion is unchanged.
  test(
    "FINDING storage-engineer: same-run EntityLinkCache writes with different targets conflict"
  ) {
    val kv    = InMemoryKeyValueStore(tables)
    val cache = EntityLinkCache(kv, tables.entityLinkCache, retry, FixedClock(1L))
    val ref   = s"mref:${w1.value}#0"
    val run   = runId("elc-race")
    val racer = EntityLinkCache(
      RacingKv(kv, () => cache.put(EntityLink(ref, "mention_researcher", r1.value, "v1", run))),
      tables.entityLinkCache,
      retry,
      FixedClock(2L)
    )
    val second = racer.put(EntityLink(ref, "mention_researcher", r2.value, "v1", run))
    assert(
      second.left.exists(_.isInstanceOf[StoreFailure.ConditionFailed]),
      s"a conflicting same-run link was reported as $second"
    )
  }

  // ---------------------------------------------------------------- same runId, other content
  // Attack: re-load an already submitted run under the same runId with one table's fingerprint
  // (or row count) changed. It must be refused as a conflict and change nothing stored.
  test("same runId with a different table fingerprint: Neptune reload is a conflict, no writes") {
    val rows = neptuneRows()
    val m    = manifest(LoadTarget.Neptune, runId("fp-n"), neptuneTables(rows))
    val w    = NeptuneWorld()
    assert(w.loader().load(m, MapRowSource(rows)).isRight)
    val objects0 = w.objects.objects.keySet.toSet
    val data0    = w.kv.data.toMap
    val bulk0    = w.bulk.requests
    val i        = m.tables.indexWhere(_.table == "nodes_work")
    val t        = m.tables(i)
    val changed  = m.copy(tables =
      m.tables.updated(i, t.copy(fingerprint = t.fingerprint.copy(value = "424242")))
    )
    assert(changed.validate == Nil)
    val out = w.loader().load(changed, MapRowSource(rows))
    assert(out.left.exists(_.isInstanceOf[LoadRefusal.Conflict]), out)
    assert(w.objects.objects.keySet.toSet == objects0, "no new S3 object")
    assert(w.kv.data.toMap == data0, "no DynamoDB item changed")
    assert(w.bulk.requests == bulk0, "no bulk-load job submitted")
  }

  test("same runId with a different table fingerprint: vector reload is a conflict, no writes") {
    val m = vectorManifest(runId("fp-v"), summaryRows)
    val w = VectorWorld()
    assert(w.loader().load(m, MapRowSource(Map("summaries" -> summaryRows))).isRight)
    val objects0 = w.objects.objects.keySet.toSet
    val data0    = w.kv.data.toMap
    val puts0    = w.vectors.putCalls
    val vecs0    = w.vectors.vectors.toMap
    val t        = m.tables.head
    List(
      t.copy(fingerprint = t.fingerprint.copy(value = "99")),
      t.copy(fingerprint = t.fingerprint.copy(value = "-" + t.fingerprint.value))
    ).foreach { t2 =>
      val changed = m.copy(tables = List(t2))
      assert(changed.validate == Nil, t2.fingerprint)
      val out = w.loader().load(changed, MapRowSource(Map("summaries" -> summaryRows)))
      assert(out.left.exists(_.isInstanceOf[LoadRefusal.Conflict]), out)
      assert(w.objects.objects.keySet.toSet == objects0)
      assert(w.kv.data.toMap == data0)
      assert(w.vectors.putCalls == puts0 && w.vectors.vectors.toMap == vecs0)
    }
  }

  // Attack: a crashed run whose ledger entry is still STARTED is resumed with DIFFERENT content
  // under the same runId (the resume path must not become an overwrite path).
  test("same runId: a STARTED entry is never resumed with different table content") {
    val rows   = neptuneRows()
    val m      = manifest(LoadTarget.Neptune, runId("fp-started"), neptuneTables(rows))
    val w      = NeptuneWorld()
    val ledger = RunLedger(w.kv, tables.runLedger, retry, FixedClock(0L))
    m.tables.foreach(t => assert(ledger.start(m, t).isRight)) // crash after start
    val changed =
      m.copy(tables = m.tables.map(t => t.copy(fingerprint = t.fingerprint.copy(value = "7"))))
    val out = w.loader().load(changed, MapRowSource(rows))
    assert(out.left.exists(_.isInstanceOf[LoadRefusal.Conflict]), out)
    assert(w.objects.puts == 0 && w.bulk.requests.isEmpty)
  }

  // ---------------------------------------------------------------- EvidenceBundle overwrite
  // Attack: repeated attempts to replace an immutable bundle with altered content (score,
  // evidence reference, provenance); each must conflict and leave the original byte-identical.
  test("EvidenceBundle overwrite attempts all conflict and leave the stored item unchanged") {
    val kv       = InMemoryKeyValueStore(tables)
    val eb       = EvidenceBundles(kv, tables.evidenceBundle, retry, FixedClock(1L))
    val original = bundle("b-imm", 0.5)
    assert(eb.put(original) == Right(WriteOutcome.Written))
    val item0    = kv.items(tables.evidenceBundle).head
    val attempts = List(
      bundle("b-imm", 0.51),
      bundle("b-imm", 0.5, w2.value),
      original.copy(provenance = provenance(codeVersion = "fedcba9876543")),
      original.copy(items = original.items ++ original.items.map(_.copy(evidenceId = "ev-2")))
    )
    attempts.foreach { b =>
      assert(eb.put(b).left.exists(_.isInstanceOf[StoreFailure.ConditionFailed]), b)
      assert(kv.items(tables.evidenceBundle) == List(item0), "the stored item changed")
    }
    assert(eb.put(original) == Right(WriteOutcome.SkippedIdentical))
    assert(kv.items(tables.evidenceBundle) == List(item0))
    // Every attempt used a create-only condition; none was unconditional.
    assert(
      kv.conditions
        .filter(_._1 == tables.evidenceBundle)
        .forall(_._2 == Condition.NotExists("bundleId"))
    )
  }

  // FINDING (storage-engineer, EvidenceBundles.get and EvidenceBundles.put): the stored sha256
  // attribute is never checked against the stored bundle JSON. If the item is altered in the
  // table (bundle replaced, sha256 kept), `get` returns the altered bundle as authentic, and
  // `put` of any bundle whose hash equals the stale sha256 reports SkippedIdentical although the
  // stored content differs. The hash then gives no integrity for bundles cited by answers.
  // FIXED (Phase 7 repair, review F14): EvidenceBundles.get verifies the stored sha256. Re-enabled.
  test("FINDING storage-engineer: a stored bundle that does not match its sha256 is refused") {
    val kv       = InMemoryKeyValueStore(tables)
    val eb       = EvidenceBundles(kv, tables.evidenceBundle, retry, FixedClock(1L))
    val original = bundle("b-tamper", 0.5)
    assert(eb.put(original) == Right(WriteOutcome.Written))
    val (k, item) = kv.data.find(_._1._1 == tables.evidenceBundle).get
    val forged    = Wire.write(bundle("b-tamper", 0.99, w2.value))
    kv.data(k) = item.updated("bundle", Attr.S(forged)) // out-of-band alteration, sha256 kept
    val got = eb.get("b-tamper")
    assert(got.isLeft, s"altered bundle returned as authentic: $got")
    assert(eb.put(original) != Right(WriteOutcome.SkippedIdentical), "skip over altered content")
  }
