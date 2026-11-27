package scholarchain.adversarial.e2e13b

import java.nio.charset.StandardCharsets.UTF_8
import org.scalatest.funsuite.AnyFunSuite
import scholarchain.core.*
import scholarchain.rag.*
import scholarchain.storage.*
import scholarchain.storage.StorageFixtures.*
import scholarchain.adversarial.e2e13b.E2eWorld.*

/** Phase 13b end to end, through BOTH kinds of fake (test-engineer, step 6).
  *
  * Chain: Spark-layout snappy Parquet (parquet-mr bytes) in a FAKE object store -> PRODUCTION
  * `LoaderMain.productionPorts` / `LoaderMain.run` -> `ParquetRowSource` -> `NeptunePlanner` CSVs
  * staged in the FAKE object store and submitted to the FAKE bulk loader -> FAKE Neptune reader
  * that serves only what was staged -> PRODUCTION `ReadOnlyGraphReader` and
  * `GraphResearcherDirectory` -> PRODUCTION `CollaborationRuntime` (FAKE scripted model) ->
  * PRODUCTION `DynamoAuditSink` over `DynamoAuditStore` on a FAKE key-value store; semantic
  * retrieval through PRODUCTION `SemanticRetriever` with a PRODUCTION `CappedEmbedder` over a FAKE
  * embedding provider.
  *
  * No AWS, no model, no network, no wall clock.
  */
class P13bEndToEndSpec extends AnyFunSuite:

  private def loaded(w: World): World =
    assert(w.load() == 0, w.out.mkString("\n"))
    w

  private def lineOf(w: World, stage: String): String =
    w.out.find(_.startsWith(s"loader stage=$stage ")).getOrElse(fail(w.out.mkString("\n")))

  // ---------------------------------------------------------------- (1) happy path
  test(
    "E2E-1: Parquet load -> graph query -> Answered with cited evidence and a durable audit entry with TTL"
  ) {
    val w = loaded(World())
    assert(lineOf(w, "neptune").startsWith("loader stage=neptune status=OK "))
    // the loader staged CSVs and submitted them; the fake reader serves exactly those
    assert(w.bulk.requests.size == 2)
    assert(w.neptune.vertices.contains(r2.value) && w.neptune.edges.contains(e12.value))
    assert(w.objects.gets.count(_.endsWith(".parquet")) == w.parquetKeys.size)

    val llm = E2eWorld.llm(coauthorPlan)
    val a   = w.runtime(llm).answer(QCoauthors, "req-e2e-1")
    assert(a.status == AnswerStatus.Answered, a.text)
    assert(a.identities.map(_.researcherId) == List(r2.value))
    // the loaded vertex carries a MEASURED zero: shown as 0, no identity_uncertain gap
    assert(a.identities.head.unresolvedPairCount == Some(0L))
    assert(a.text.contains("unresolved mention pairs 0"))
    assert(!a.bundle.get.gaps.exists(_.code == "identity_uncertain"))

    // evidence: both loaded coauthor edges of Alice in the window, cited by verified claims
    val graphIds = a.bundle.get.graph.flatMap(_.fact.refs).toSet
    assert(Set(e12.value, e23.value, r1.value, r3.value, w1.value, w2.value).subsetOf(graphIds))
    val joint = a.verified.filter(_.claim.attribute == "joint_publications")
    assert(joint.size == 2, a.text)
    assert(joint.forall(_.claim.evidenceIds.nonEmpty))
    assert(
      a.verified.exists(v => v.claim.attribute == "coauthors_listed" && v.claim.value.contains("2"))
    )
    // every graph read was served from the loaded run, through the closed templates only
    assert(w.neptune.calls.nonEmpty)
    assert(w.neptune.calls.forall((q, _) => QueryTemplate.values.exists(_.text == q)))

    // durable audit: exactly one entry, keyed rag:<requestId>, payload = the record, TTL attribute
    val items = w.auditItems
    assert(items.size == 1)
    val entry = w.auditStore.get("rag:req-e2e-1").toOption.flatten.getOrElse(fail("no audit entry"))
    assert(entry.payload == a.audit.json)
    assert(entry.payloadSha256 == Hashing.sha256Hex(a.audit.json))
    assert(entry.createdAtMs == NowMs)
    assert(entry.expiresAt == NowMs / 1000L + AuditTtl)
    assert(items.head.contains("expiresAt"))
    val body = ujson.read(entry.payload)
    assert(body("requestId").str == "req-e2e-1")
    assert(body("status").str == AnswerStatus.Answered.wire)
    assert(body("answerSha256").str == a.answerSha256)
    // the audit cites the bundle evidence IDs of every verified claim, the bundle and the loaded run
    // (bundle-local IDs: resolving them to graph IDs needs the bundle itself, see the report)
    val cited = a.verified.flatMap(_.claim.evidenceIds).toSet
    assert(cited.nonEmpty && cited.subsetOf(body("evidenceIds").arr.map(_.str).toSet))
    assert(body("bundleId").str == a.bundle.get.bundleId)
    assert(body("graphRunId").str == loadRun.value)
    assert(body("resolvedIds").arr.map(_.str).toList == List(r2.value))
  }

  // ---------------------------------------------------------------- (2) audit store failures
  test(
    "E2E-2a: an audit entry already stored under the request ID (conflict) -> Refused audit_failed, nothing released or overwritten"
  ) {
    val w = loaded(World())
    assert(w.auditStore.append("rag:req-e2e-2", """{"planted":"earlier entry"}""").isRight)
    val before = w.auditItems
    val a      = w.runtime(E2eWorld.llm(coauthorPlan)).answer(QCoauthors, "req-e2e-2")
    assert(a.status == AnswerStatus.Refused, a.text)
    assert(a.abstentions.map(_.code).contains(AbstainCodes.AuditFailed))
    assert(a.claims.isEmpty && a.bundle.isEmpty, "an unaudited answer releases nothing")
    assert(a.verified.isEmpty)
    assert(!a.text.contains(e12.value) && !a.text.contains("joint publications"))
    assert(a.text.contains("no unaudited answer is released"))
    assert(w.auditItems == before, "the stored entry is never overwritten")
    // the model did run: the refusal is caused by the audit store alone
    assert(a.llmCalls.nonEmpty)
  }

  test(
    "E2E-2b: an audit store outage (fatal, or retryable past the bounded retries) -> Refused audit_failed, nothing released"
  ) {
    for failure <- List(
        StoreFailure.Fatal("FAKE DynamoDB: access denied"),
        StoreFailure.Retryable("FAKE DynamoDB: throttled")
      )
    do
      var flaky: Option[FlakyKv] = None
      val w                      = loaded(World(kvFor = kv => {
        val f = FlakyKv(kv, AuditTable, failure); flaky = Some(f); f
      }))
      val a = w.runtime(E2eWorld.llm(coauthorPlan)).answer(QCoauthors, "req-e2e-3")
      assert(a.status == AnswerStatus.Refused, failure.toString)
      assert(a.abstentions.map(_.code).contains(AbstainCodes.AuditFailed), failure.toString)
      assert(a.claims.isEmpty && a.bundle.isEmpty, failure.toString)
      assert(w.auditItems.isEmpty, failure.toString)
      val tries = flaky.get.failedPuts
      if failure.isRetryable then assert(tries == w.s.retry.maxAttempts, failure.toString)
      else assert(tries == 1, failure.toString)
  }

  // ---------------------------------------------------------------- (3) pair counts
  test(
    "E2E-3a: a loaded vertex with conflictPairCount > 0 is Ambiguous; the count is shown as measured, never 0"
  ) {
    val w   = loaded(World(rows = withAlice(r => set(r, "conflictPairCount" -> Cell.LongV(2)))))
    val llm = E2eWorld.llm(coauthorPlan)
    val a   = w.runtime(llm).answer(QCoauthors, "req-e2e-4")
    assert(a.status == AnswerStatus.Abstained, a.text)
    assert(a.abstentions.map(_.code) == List(AbstainCodes.IdentityAmbiguous))
    assert(a.abstentions.head.detail.contains("recorded 2 conflicting mention pairs"))
    val c = a.ambiguous.head.candidates.head
    assert(c.researcherId == r2.value && c.conflictPairCount == Some(2L))
    assert(c.toJson("conflictPairCount") == ujson.Num(2))
    assert(a.identities.isEmpty && llm.synthCalls == 0 && a.claims.isEmpty)
    assert(w.auditItems.size == 1, "an abstention is audited too")
  }

  test(
    "E2E-3b: a loaded vertex WITHOUT a conflict count is Ambiguous with 'not recorded', never 0"
  ) {
    val w           = loaded(World(rows = withAlice(r => set(r, "conflictPairCount" -> Cell.Null))))
    val loadedAlice = w.neptune.vertices(r2.value)
    assert(!loadedAlice.props.contains("conflictPairCount"), "the null column is not a property")
    val llm = E2eWorld.llm(coauthorPlan)
    val a   = w.runtime(llm).answer(QCoauthors, "req-e2e-5")
    assert(a.status == AnswerStatus.Abstained, a.text)
    assert(a.abstentions.map(_.code) == List(AbstainCodes.IdentityAmbiguous))
    assert(a.abstentions.head.detail.contains("conflict pairs are not recorded"))
    val c = a.ambiguous.head.candidates.head
    assert(c.conflictPairCount.isEmpty)
    assert(c.toJson("conflictPairCount") == ujson.Null)
    assert(!a.text.contains("0 conflicting"))
    assert(!ujson.write(c.toJson).contains("\"conflictPairCount\":0"))
    assert(llm.synthCalls == 0 && a.claims.isEmpty)
  }

  test(
    "E2E-3c: a loaded vertex WITHOUT an unresolved count resolves but says 'not recorded' with an identity_uncertain gap, never 0"
  ) {
    val w = loaded(World(rows = withAlice(r => set(r, "unresolvedPairCount" -> Cell.Null))))
    val a = w.runtime(E2eWorld.llm(coauthorPlan)).answer(QCoauthors, "req-e2e-6")
    assert(a.status == AnswerStatus.Answered, a.text)
    assert(a.identities.map(i => (i.researcherId, i.unresolvedPairCount)) == List((r2.value, None)))
    assert(a.text.contains("unresolved mention pairs not recorded"))
    assert(!a.text.contains("unresolved mention pairs 0"))
    val gaps = a.bundle.get.gaps.filter(_.code == "identity_uncertain")
    assert(gaps.size == 1 && gaps.head.detail.contains("not recorded"))
    // the gap reaches the durable audit entry
    val entry = w.auditStore.get("rag:req-e2e-6").toOption.flatten.get
    assert(ujson.read(entry.payload)("gaps").arr.map(_.str).contains("identity_uncertain"))
  }

  // ---------------------------------------------------------------- (4) embedding spend cap
  test(
    "E2E-4a: runtime: an exhausted embedding cap refuses semantic retrieval with NO provider call"
  ) {
    val w        = loaded(World())
    val provider = FakeEmbedder(reportTokens = Some(1000L))
    val budget   = EmbedBudget(1000L)
    val capped   = CappedEmbedder(provider, budget)
    // spend the whole budget with one provider-reported call
    assert(capped.embedWithUsage(List("spend")).isRight)
    assert(provider.calls == 1 && budget.remaining == 0L)

    val llm = E2eWorld.llm(explainPlan)
    val a   = w.runtime(llm, capped).answer(QExplain, "req-e2e-7")
    assert(provider.calls == 1, "no provider call once the cap is spent")
    assert(w.vectors.putCalls.isEmpty)
    assert(a.status == AnswerStatus.Abstained, a.text)
    assert(a.abstentions.map(_.code) == List(AbstainCodes.NoEvidence))
    assert(a.abstentions.head.detail.contains(CappedEmbedder.CapReached), a.abstentions)
    assert(llm.synthCalls == 0 && a.claims.isEmpty)
    assert(budget.used == 1000L, "a refused call charges nothing")
  }

  test(
    "E2E-4b: runtime contrast: with budget left the same question makes exactly one provider call and charges the budget"
  ) {
    val w        = loaded(World())
    val provider = FakeEmbedder(reportTokens = Some(7L))
    val budget   = EmbedBudget(1000L)
    val a        = w
      .runtime(E2eWorld.llm(explainPlan), CappedEmbedder(provider, budget))
      .answer(QExplain, "req-e2e-8")
    assert(provider.calls == 1 && provider.texts == List(QExplain))
    assert(budget.used == 7L)
    assert(!a.abstentions.exists(_.detail.contains(CappedEmbedder.CapReached)))
  }

  test(
    "E2E-4c: loader: an exhausted embedding cap refuses the s3vectors stage at preflight, no provider call, no vector"
  ) {
    val w  = World()
    val vm = vectorManifest(loadRun, summaryRows)
    ParquetTestFiles.putTable(w.memObjects, vm, vm.tables.head, summaryRows)
    w.memObjects.putIfAbsent(
      w.s.s3.dataBucket,
      S3Keys(w.s.s3).graphLoadManifest(loadRun, LoadTarget.S3Vectors),
      LoadManifest.write(vm).getBytes(UTF_8),
      ObjectMeta("0" * 64, Nil, loadRun.value, "application/json")
    )
    val provider = FakeEmbedder(reportTokens = Some(50L))
    val budget   = EmbedBudget(50L)
    val capped   = CappedEmbedder(provider, budget)
    assert(capped.embedWithUsage(List("spend")).isRight && budget.remaining == 0L)
    val ports = w.loaderPorts().copy(embedder = Some(capped), budget = Some(budget))
    assert(w.load("s3vectors", ports) == 1)
    val l = lineOf(w, "s3vectors")
    assert(l.contains("status=REFUSED") && l.contains(CappedEmbedder.CapReached), l)
    assert(provider.calls == 1, "no provider call after the cap")
    assert(w.vectors.putCalls.isEmpty && w.vectors.vectors.isEmpty)
    assert(w.out.last.contains("embedTokensRemaining=0"))
  }

  // ---------------------------------------------------------------- (5) bad Parquet
  private def assertNothingLoaded(w: World, code: Int): String =
    assert(code == 1, w.out.mkString("\n"))
    val l = lineOf(w, "neptune")
    assert(l.contains("status=REFUSED"), l)
    assert(w.bulk.requests.isEmpty, "no bulk load submitted")
    assert(w.writtenKeys.isEmpty, s"nothing staged or recorded: ${w.writtenKeys}")
    assert(w.memKv.conditions.isEmpty, "no ledger write")
    assert(w.neptune.vertices.isEmpty && w.neptune.edges.isEmpty)
    l

  private val researcherKey = (k: String) => k.contains("nodes_researcher")

  test(
    "E2E-5a: a corrupt (truncated) Parquet export is refused: nothing staged, submitted or recorded"
  ) {
    val w = World(mutate = (k, b) => if researcherKey(k) then b.dropRight(20) else b)
    val l = assertNothingLoaded(w, w.load())
    assert(l.contains("Corrupt"), l)
  }

  test(
    "E2E-5b: a Parquet file whose footer declares ZSTD is refused before decompression: nothing loaded"
  ) {
    val w = World(mutate =
      (k, b) =>
        if researcherKey(k) then
          withDeclaredCodec(b, org.apache.parquet.format.CompressionCodec.ZSTD)
        else b
    )
    val l = assertNothingLoaded(w, w.load())
    assert(l.contains("UnsupportedCodec") && l.contains("ZSTD"), l)
  }

  test(
    "E2E-5c: an oversized Parquet object (listed above the production bound) is refused without being fetched"
  ) {
    val over = ParquetLimits.DefaultMaxObjectBytes + 1L
    val w    = World(parquetListedSize = Some(over))
    val l    = assertNothingLoaded(w, w.load())
    assert(l.contains("ObjectTooLarge"), l)
    assert(!w.objects.gets.exists(_.endsWith(".parquet")), "the oversized object is never fetched")
  }

  test(
    "E2E-5d: contrast: the unmodified export loads (the refusals above are caused by the faults)"
  ) {
    val w = loaded(World(mutate = (_, b) => b))
    assert(w.bulk.requests.size == 2 && w.writtenKeys.nonEmpty)
  }
