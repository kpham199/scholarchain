package scholarchain.services

import org.scalatest.funsuite.AnyFunSuite
import scholarchain.rag.*

/** The four Phase 9 human-gate conditions on the service layer, each with tests that fail without
  * the behaviour. FAKES only (see [[Fx]]): the real Phase 9 runtime over a fake model, graph,
  * directory, audit store and clock, or a stub engine with hand-built answers.
  */
class GateConditionsSpec extends AnyFunSuite:
  import Harness.*

  /** Every abstention code declared in the rag source, read from `AbstainCodes` by reflection, so a
    * code added to rag later is covered without editing this test.
    */
  private val allCodes: List[String] =
    AbstainCodes.getClass.getDeclaredMethods.toList
      .filter(m => m.getParameterCount == 0 && m.getReturnType == classOf[String])
      .map(_.invoke(AbstainCodes).asInstanceOf[String])
      .distinct
      .sorted

  // ------------------------------------------------------------------ condition 1
  test("condition 1: the abstention codes are enumerated from the rag source (17 known)") {
    assert(allCodes.size >= 17)
    assert(allCodes.contains(AbstainCodes.QuestionInvalid))
    assert(allCodes.contains(AbstainCodes.InternalError))
    assert(allCodes.forall(_.matches("[a-z_]+")))
    // every code has a dedicated client message: none falls back to the generic one
    assert(allCodes.filterNot(AbstentionMessages.byCode.contains) == Nil)
  }

  test("condition 1: every abstention code reaches the client unchanged, as an answer (200)") {
    val eng = StubEngine { (q, id) =>
      val code   = q.stripPrefix("code ")
      val status =
        if code == AbstainCodes.QuestionInvalid || code == AbstainCodes.AuditFailed then
          AnswerStatus.Refused
        else AnswerStatus.Abstained
      Answers.make(status, List(Abstention(code, s"${Answers.DetailMarker} $code")), queryId = id)
    }
    val s = Harness.settings.copy(breakerFailureThreshold = 1000)
    withApp(eng, settings = s) { h =>
      for code <- allCodes do
        val r = h.ask(s"code $code")
        assert(r.status == 200, s"$code: ${r.body}")
        val j = r.json
        assert(j("abstentions").arr.map(_("code").str).toList == List(code), code)
        assert(j("abstentions")(0)("message").str == AbstentionMessages.message(code))
        assert(Set("abstained", "refused").contains(j("status").str))
        assert(j("answer")("text").str.contains(s"Reason ($code)"))
        // the explain view carries the same code
        val e = h.get(s"/v1/explain/${j("queryId").str}", Auth).json
        assert(e("abstentions").arr.map(_("code").str).toList == List(code))
        // and so does the async job result
        val a     = h.ask(s"code $code", "async")
        val jobId = a.json("jobId").str
        h.awaitJob(jobId)
        val res = h.get(s"/v1/jobs/$jobId/result", Auth).json
        assert(res("abstentions").arr.map(_("code").str).toList == List(code))
      assert(
        h.app.metrics.counter("scholarchain_query_abstentions_total", "code" -> allCodes.head) == 2
      )
    }
  }

  test("condition 1: a code unknown to the service still passes through unchanged") {
    val eng = StubEngine((_, id) => Answers.abstained("future_code_v9").copy(requestId = id))
    withApp(eng) { h =>
      val j = h.ask(Fx.Breadth).json
      assert(j("abstentions")(0)("code").str == "future_code_v9")
    }
  }

  test("condition 1: several abstentions are all listed, in order") {
    val eng = StubEngine((_, id) =>
      Answers.make(
        AnswerStatus.Refused,
        List(
          Abstention(AbstainCodes.NoVerifiedClaims, "x"),
          Abstention(AbstainCodes.AuditFailed, "y")
        ),
        queryId = id
      )
    )
    withApp(eng) { h =>
      val codes = h.ask(Fx.Breadth).json("abstentions").arr.map(_("code").str).toList
      assert(codes == List(AbstainCodes.NoVerifiedClaims, AbstainCodes.AuditFailed))
    }
  }

  test(
    "condition 1 (real runtime): identity_not_found and audit_failed come from the Phase 9 workflow"
  ) {
    val unknown = "How broad was Zora Quist's collaboration in 2020-2021?"
    val plan    =
      """{"operations":["coauthor_breadth"],"researcherNames":["Zora Quist"],"window":"2020-2021"}"""
    withApp(QueryEngine.runtime(Fx.runtime(llm = FakeModel(plan = plan)))) { h =>
      val j = h.ask(unknown).json
      assert(j("status").str == "abstained")
      assert(j("abstentions").arr.map(_("code").str).toList == List(AbstainCodes.IdentityNotFound))
    }
    withApp(QueryEngine.runtime(Fx.runtime(audit = MemoryAudit(fail = true)))) { h =>
      val j = h.ask(Fx.Breadth).json
      assert(j("status").str == "refused")
      assert(j("abstentions").arr.map(_("code").str).toList.contains(AbstainCodes.AuditFailed))
    }
  }

  test("condition 1: the runtime's abstention detail text is not forwarded") {
    val eng =
      StubEngine((_, id) => Answers.abstained(AbstainCodes.PlanInvalid).copy(requestId = id))
    withApp(eng) { h =>
      val r = h.ask(Fx.Breadth)
      assert(!r.body.contains(Answers.DetailMarker))
    }
  }

  // ------------------------------------------------------------------ condition 2
  test(
    "condition 2: a refused or abstained answer carries no claims, even if the runtime kept some"
  ) {
    val claims = List(
      Answers.claim(Verdict.Verified, "c1"),
      Answers.claim(Verdict.PartiallySupported, "c2"),
      Answers.claim(Verdict.Unsupported, "c3")
    )
    for status <- List(AnswerStatus.Abstained, AnswerStatus.Refused) do
      val eng = StubEngine((_, id) =>
        Answers.make(
          status,
          List(Abstention(AbstainCodes.NoVerifiedClaims, "d")),
          claims,
          queryId = id
        )
      )
      withApp(eng) { h =>
        val r = h.ask(Fx.Breadth)
        val j = r.json
        assert(j("status").str == status.wire)
        assert(j("answer")("claims").arr.isEmpty, status)
        assert(j("answer")("unverifiedClaimsWithheld").num == 0)
        assert(!r.body.contains(Answers.ModelTextMarker))
        assert(!r.body.contains("claim-1"))
        val e = h.get(s"/v1/explain/${j("queryId").str}", Auth).json
        assert(e("verification")("claims").arr.isEmpty)
        assert(e("verification")("status").str == "no_claim_presented")
      }
  }

  test(
    "condition 2 (real runtime): an unaudited (refused) answer shows no claims and no evidence"
  ) {
    withApp(QueryEngine.runtime(Fx.runtime(audit = MemoryAudit(fail = true)))) { h =>
      val j = h.ask(Fx.Breadth).json
      assert(j("status").str == "refused")
      assert(j("answer")("claims").arr.isEmpty)
      assert(j("evidence").arr.isEmpty)
    }
  }

  // ------------------------------------------------------------------ condition 3
  test("condition 3: latencyMs -1 is reported as clockFailed, never as a latency or a metric") {
    val eng =
      StubEngine((_, id) => Answers.make(AnswerStatus.Answered, latencyMs = -1, queryId = id))
    withApp(eng) { h =>
      val r = h.ask(Fx.Breadth)
      val j = r.json
      assert(j("latencyMs").isNull)
      assert(j("clockFailed").bool)
      assert(!r.body.contains("\"latencyMs\":-1"))
      val e = h.get(s"/v1/explain/${j("queryId").str}", Auth).json
      assert(e("latencyMs").isNull && e("clockFailed").bool)
      val m = h.app.metrics
      assert(m.histogramCount("scholarchain_query_runtime_latency_ms") == 0)
      assert(m.histogramSum("scholarchain_query_runtime_latency_ms") == 0)
      assert(m.counter("scholarchain_query_clock_failures_total") == 1)
      val text = h.get("/metrics", Auth).body
      assert(text.contains("scholarchain_query_clock_failures_total 1"))
      assert(!text.contains("scholarchain_query_runtime_latency_ms_sum -"))
    }
  }

  test("condition 3: a real latency is reported and observed") {
    val eng =
      StubEngine((_, id) => Answers.make(AnswerStatus.Answered, latencyMs = 42, queryId = id))
    withApp(eng) { h =>
      val j = h.ask(Fx.Breadth).json
      assert(j("latencyMs").num == 42 && !j("clockFailed").bool)
      assert(h.app.metrics.histogramSum("scholarchain_query_runtime_latency_ms") == 42)
      assert(h.app.metrics.counter("scholarchain_query_clock_failures_total") == 0)
    }
  }

  test("condition 3 (real runtime): a failing clock gives clockFailed, not -1") {
    withApp(QueryEngine.runtime(Fx.runtime(clock = FailingClock))) { h =>
      val r = h.ask(Fx.Breadth)
      val j = r.json
      assert(j("status").str == "abstained")
      assert(j("abstentions")(0)("code").str == AbstainCodes.InternalError)
      assert(j("latencyMs").isNull && j("clockFailed").bool)
      assert(h.app.metrics.counter("scholarchain_query_clock_failures_total") == 1)
      assert(h.app.metrics.histogramCount("scholarchain_query_runtime_latency_ms") == 0)
    }
  }

  // ------------------------------------------------------------------ condition 4
  private val ModelMarkers =
    List(
      "zebrawording",
      "zebraclaim",
      "zebrabad",
      "zebrapartial",
      "unverifiedmarker",
      "partialmarker"
    )

  test("condition 4 (real runtime): only verified, evidence-restated text reaches any response") {
    val audit = MemoryAudit()
    val rt    = Fx.runtime(llm = FakeModel.withRejectedClaims(), audit = audit)
    withApp(QueryEngine.runtime(rt)) { h =>
      val sync = h.ask(Fx.Breadth)
      val j    = sync.json
      assert(j("status").str == "answered", sync.body)
      val qid = j("queryId").str
      // the runtime really did reject two claims (so the test is not vacuous)
      val auditBody = audit.records.head.json
      assert(auditBody.contains("PARTIALLY_SUPPORTED") && auditBody.contains("UNSUPPORTED"))
      assert(j("answer")("unverifiedClaimsWithheld").num == 2)
      val claims = j("answer")("claims").arr
      assert(claims.nonEmpty && claims.forall(_("verdict").str == "VERIFIED"))
      // the shown text is the stored value restated from the evidence
      for c <- claims do
        val ev = h.get(s"/v1/evidence/${c("evidenceIds")(0).str}", Auth).json
        val sr = ev("sourceRecord")
        assert(c("text").str.startsWith(sr("attribute").str))
        assert(c("text").str.endsWith(": " + sr("value").str))
      val async = h.ask(Fx.Breadth, "async")
      val jobId = async.json("jobId").str
      h.awaitJob(jobId)
      val bodies = List(
        sync.body,
        h.get(s"/v1/jobs/$jobId", Auth).body,
        h.get(s"/v1/jobs/$jobId/result", Auth).body,
        h.get(s"/v1/explain/$qid", Auth).body
      ) ++ j("evidence").arr.map(e => h.get(s"/v1/evidence/${e("evidenceId").str}", Auth).body)
      for b <- bodies; m <- ModelMarkers do assert(!b.contains(m), s"$m leaked")
      // the runtime's composed text lists unverified claims; it is never forwarded
      assert(!sync.body.contains("Not presented as fact"))
    }
  }

  test("condition 4: model wording, verifier reasons and the runtime text never appear (stub)") {
    val claims = List(
      Answers.claim(Verdict.Verified, "modelid1"),
      Answers.claim(Verdict.PartiallySupported, "modelid2"),
      Answers.claim(Verdict.Conflicting, "modelid3"),
      Answers.claim(Verdict.Unsupported, "modelid4")
    )
    val eng = StubEngine((_, id) => Answers.make(AnswerStatus.Answered, Nil, claims, queryId = id))
    withApp(eng) { h =>
      val r   = h.ask(Fx.Breadth)
      val qid = r.json("queryId").str
      val e   = h.get(s"/v1/explain/$qid", Auth)
      for b <- List(r.body, e.body) do
        for m <- List(
            Answers.ModelTextMarker,
            Answers.ReasonMarker,
            Answers.RuntimeTextMarker,
            "modelid"
          )
        do assert(!b.contains(m), s"$m leaked")
      val shown = r.json("answer")("claims").arr
      assert(shown.size == 1)
      assert(shown(0)("claimId").str == "claim-1")
      assert(r.json("answer")("unverifiedClaimsWithheld").num == 3)
      assert(e.json("verification")("claims").arr.map(_("claimId").str).toList == List("claim-1"))
      assert(e.json("counters")("claimsConflicting").num == 1)
    }
  }
