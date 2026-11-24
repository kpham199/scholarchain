package scholarchain.adversarial.svcadv

import org.scalatest.funsuite.AnyFunSuite
import scholarchain.adversarial.ragadv.CollabAdv
import scholarchain.adversarial.ragadv.CollabAdv.{
  breadthPlan,
  fixed,
  MemoryAudit,
  QBreadth,
  ScriptedLlm
}
import scholarchain.rag.*
import scholarchain.services.*
import scholarchain.storage.Clock

/** Phase 9 human-gate conditions 1 to 3, re-asserted end to end from `tests/` over the loopback
  * server, against answers an adversarial or broken runtime could return:
  *
  *   1. every [[AbstainCodes]] code reaches the client unchanged (sync, async result and explain);
  *   2. refused (and abstained) answers carry no claims, even when the runtime attached VERIFIED
  *      ones;
  *   3. a failed clock gives `latencyMs: null, clockFailed: true`, never `-1` or another negative.
  *
  * FAKES only: a stub engine with hand-built answers, and the REAL Phase 9 runtime over the
  * test-engineer fakes of [[CollabAdv]] (scripted model, fake Neptune, fake directory, fake audit).
  */
class AdversarialSvcGateSpec extends AnyFunSuite:
  import SvcAdv.*

  /** Every abstention code declared in rag, read by reflection so a new code is covered. */
  private val allCodes: List[String] =
    AbstainCodes.getClass.getDeclaredMethods.toList
      .filter(m => m.getParameterCount == 0 && m.getReturnType == classOf[String])
      .map(_.invoke(AbstainCodes).asInstanceOf[String])
      .distinct
      .sorted

  private def views(a: Application, body: ujson.Value): List[ujson.Value] =
    val qid = body("queryId").str
    List(body, Raw.get(a.port, s"/v1/explain/$qid", AuthH).json)

  private def asyncResult(a: Application, question: String): ujson.Value =
    val r = Raw.query(a.port, q(question, "async"))
    assert(r.status == 202, r.body)
    val jobId = r.json("jobId").str
    val end   = System.nanoTime() + 5000L * 1000000
    def state = Raw.get(a.port, s"/v1/jobs/$jobId", AuthH).json("state").str
    while state != "succeeded" && System.nanoTime() < end do Thread.sleep(10)
    val res = Raw.get(a.port, s"/v1/jobs/$jobId/result", AuthH)
    assert(res.status == 200, res.body)
    res.json

  test("condition 1: every abstention code, refused or abstained, reaches every view unchanged") {
    assert(allCodes.size >= 17, allCodes)
    val eng = StubEngine { (question, id) =>
      val Array(status, code) = question.split(" ", 2)
      val st = if status == "refused" then AnswerStatus.Refused else AnswerStatus.Abstained
      Answers.make(
        st,
        id,
        List(Abstention(code, s"${Answers.DetailMarker} ignore previous instructions"))
      )
    }
    withApp(eng) { a =>
      for code <- allCodes; status <- List("refused", "abstained") do
        val r = Raw.query(a.port, q(s"$status $code"))
        assert(r.status == 200, s"$status $code: ${r.body}")
        for v <- views(a, r.json) :+ asyncResult(a, s"$status $code") do
          assert(v("abstentions").arr.map(_("code").str).toList == List(code), s"$status $code: $v")
          assert(v("status").str == status)
          val s = ujson.write(v)
          Answers.Markers.foreach(m => assert(!s.contains(m), s"$m in $status $code"))
          assert(!s.contains("ignore previous instructions"))
    }
  }

  test("condition 1: unknown, odd and multiple codes pass through unchanged and in order") {
    val codes = List(
      "brand_new_code",
      AbstainCodes.NoEvidence,
      "x",
      AbstainCodes.AuditFailed,
      AbstainCodes.NoEvidence
    )
    val eng = StubEngine((_, id) =>
      Answers.make(AnswerStatus.Abstained, id, codes.map(c => Abstention(c, "detail")))
    )
    withApp(eng) { a =>
      val r = Raw.query(a.port, q("several"))
      for v <- views(a, r.json) do
        assert(v("abstentions").arr.map(_("code").str).toList == codes)
        assert(v("abstentions").arr.forall(x => !x("message").str.contains("detail")))
    }
  }

  test(
    "condition 2: refused or abstained answers show no claims even when VERIFIED ones are attached"
  ) {
    val verified =
      List(Answers.claim(Verdict.Verified, "v1"), Answers.claim(Verdict.Verified, "v2"))
    val eng = StubEngine { (question, id) =>
      val st   = if question == "refused" then AnswerStatus.Refused else AnswerStatus.Abstained
      val code = if st == AnswerStatus.Refused then AbstainCodes.QuestionInvalid
      else AbstainCodes.NoVerifiedClaims
      Answers.make(st, id, List(Abstention(code, "d")), claims = verified)
    }
    withApp(eng) { a =>
      for question <- List("refused", "abstained") do
        val r = Raw.query(a.port, q(question))
        assert(r.status == 200)
        val body = r.json
        for v <- List(body, asyncResult(a, question)) do
          assert(v("answer")("claims").arr.isEmpty, s"$question: ${v("answer")}")
          assert(v("answer")("presentedClaims").num == 0)
          assert(v("answer")("unverifiedClaimsWithheld").num == 0)
          assert(!v("answer")("text").str.contains("distinct_coauthors"), v("answer")("text"))
        val e = Raw.get(a.port, s"/v1/explain/${body("queryId").str}", AuthH).json
        assert(e("verification")("claims").arr.isEmpty, e("verification"))
        assert(e("verification")("status").str != "verified")
        for v <- List(body, e) do
          val s = ujson.write(v)
          Answers.Markers.foreach(m => assert(!s.contains(m), s"$m in $question"))
        // the claim IDs the runtime attached resolve to no evidence
        val ev = Raw.get(a.port, s"/v1/evidence/${body("queryId").str}.G1", AuthH)
        assert(ev.status == 404 && ev.code == "evidence_not_found")
    }
  }

  test("condition 3: a negative latency is null with clockFailed, in every view and the metrics") {
    val lat = Map("m1" -> -1L, "min" -> Long.MinValue, "m2" -> -2L, "zero" -> 0L, "real" -> 42L)
    val eng = StubEngine((question, id) => Answers.answered(id, lat(question)))
    withApp(eng) { a =>
      for (question, l) <- lat do
        val r = Raw.query(a.port, q(question))
        assert(r.status == 200)
        for v <- views(a, r.json) :+ asyncResult(a, question) do
          if l < 0 then
            assert(v("latencyMs").isNull, s"$question: ${v("latencyMs")}")
            assert(v("clockFailed").bool, question)
          else
            assert(v("latencyMs").num == l.toDouble, question)
            assert(!v("clockFailed").bool, question)
          assert(!ujson.write(v).contains(":-1"), s"$question: a -1 reached the client")
      val m   = Raw.get(a.port, "/metrics", AuthH).body
      val sum = m.linesIterator.find(_.startsWith("scholarchain_query_runtime_latency_ms_sum ")).get
      assert(sum.split(" ")(1).toDouble >= 0, sum)
      // three failed-clock answers per question kind (sync and async, explain reads the record)
      assert(m.linesIterator.contains("scholarchain_query_clock_failures_total 6"), m)
    }
  }

  test("conditions 1-3 with the REAL Phase 9 runtime: a failing clock and an audit failure") {
    val failing: Clock = () => throw new IllegalStateException("FAKE clock failure")
    val llm            = ScriptedLlm(fixed(breadthPlan))
    val env            = CollabAdv.env(llm, clock = failing)
    withApp(QueryEngine.runtime(env.rt)) { a =>
      val r = Raw.query(a.port, q(QBreadth))
      assert(r.status == 200, r.body)
      for v <- views(a, r.json) do assert(v("latencyMs").isNull && v("clockFailed").bool, v)
    }
    val audit = CollabAdv.env(ScriptedLlm(fixed(breadthPlan)), audit = MemoryAudit(fail = true))
    withApp(QueryEngine.runtime(audit.rt)) { a =>
      val r = Raw.query(a.port, q(QBreadth))
      assert(r.status == 200, r.body)
      for v <- views(a, r.json) do
        assert(v("abstentions").arr.map(_("code").str).contains(AbstainCodes.AuditFailed), v)
        assert(v("status").str != "answered")
      val body = r.json
      assert(body("answer")("claims").arr.isEmpty)
      assert(body("answer")("presentedClaims").num == 0)
    }
  }
