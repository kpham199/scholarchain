package scholarchain.services

import java.io.ByteArrayInputStream
import java.net.http.HttpRequest
import java.util.concurrent.{CountDownLatch, TimeUnit}
import org.scalatest.funsuite.AnyFunSuite
import scholarchain.rag.*

/** Feature tests of `POST /v1/query`, the jobs API and the HTTP behaviour, in process on 127.0.0.1
  * with FAKES only: the real Phase 9 runtime over [[FakeModel]] / [[FakeGraph]] / [[FakeDirectory]]
  * / [[MemoryAudit]], or a [[StubEngine]]. No result here says anything about a real model or AWS.
  */
class QueryApiSpec extends AnyFunSuite:
  import Harness.*

  private def realEngine(audit: MemoryAudit = MemoryAudit()) =
    QueryEngine.runtime(Fx.runtime(audit = audit))

  // ------------------------------------------------------------------ required: successful sync
  test("successful synchronous query returns the verified answer with evidence links") {
    val audit = MemoryAudit()
    withApp(realEngine(audit)) { h =>
      val r = h.ask(Fx.Breadth)
      assert(r.status == 200, r.body)
      val j = r.json
      assert(j("status").str == "answered")
      val qid = j("queryId").str
      assert(RandomIds.QueryIdPattern.matches(qid))
      val claims = j("answer")("claims").arr
      assert(claims.nonEmpty)
      assert(claims.forall(_("verdict").str == "VERIFIED"))
      val breadth = claims.find(_("text").str.startsWith("distinct_coauthors")).get
      assert(breadth("text").str == s"distinct_coauthors of ${Fx.alice} in 2020-2021: 3")
      assert(breadth("evidenceIds").arr.forall(_.str.startsWith(qid + ".G")))
      assert(j("latencyMs").num >= 0 && !j("clockFailed").bool)
      assert(j("provenance")("verifier.version").str == "claim-verifier-v2")
      // the runtime audited the answer under the service's query ID
      assert(audit.records.map(_.requestId) == List(qid))
    }
  }

  // ------------------------------------------------------------------ required: async path
  test("asynchronous query returns 202 with a job reference; the job reports state and result") {
    val gate = CountDownLatch(1)
    val rt   = Fx.runtime()
    val eng  = new QueryEngine:
      def answer(q: String, id: String): RagAnswer =
        gate.await(5, TimeUnit.SECONDS)
        rt.answer(q, id)
      def readiness: Either[String, Unit] = Right(())
    withApp(eng) { h =>
      val r = h.ask(Fx.Breadth, mode = "async")
      assert(r.status == 202, r.body)
      val jobId = r.json("jobId").str
      assert(r.header("Location").contains(s"/v1/jobs/$jobId"))
      val early = h.get(s"/v1/jobs/$jobId", Auth)
      assert(early.status == 200)
      assert(Set("queued", "running").contains(early.json("state").str))
      assert(early.json("finishedAt").isNull)
      val notYet = h.get(s"/v1/jobs/$jobId/result", Auth)
      assert(notYet.status == 409 && notYet.errorCode == "job_not_ready")
      gate.countDown()
      val done = h.awaitJob(jobId)
      assert(done("state").str == "succeeded")
      assert(done("stage").str == "completed")
      assert(done("error").isNull)
      assert(
        done("createdAt").str.nonEmpty && done("startedAt").str.nonEmpty && done(
          "finishedAt"
        ).str.nonEmpty
      )
      assert(done("links")("result").str == s"/v1/jobs/$jobId/result")
      val res = h.get(s"/v1/jobs/$jobId/result", Auth)
      assert(res.status == 200)
      assert(res.json("status").str == "answered")
      assert(res.json("queryId").str == done("queryId").str)
    }
  }

  test("unknown and malformed job IDs are 404 and 400") {
    withApp(realEngine()) { h =>
      assert(h.get(s"/v1/jobs/job-${"0" * 32}", Auth).errorCode == "job_not_found")
      assert(h.get("/v1/jobs/not-a-job", Auth).errorCode == "invalid_id")
    }
  }

  // ------------------------------------------------------------------ required: invalid JSON
  test("invalid JSON is 400 invalid_json and never reaches the engine") {
    val eng = StubEngine((_, q) => Answers.make(AnswerStatus.Answered, queryId = q))
    withApp(eng) { h =>
      for body <- List("{not json", "", "[1,2", "\"unterminated") do
        val r = h.query(body)
        assert(r.status == 400, body)
        assert(r.errorCode == "invalid_json")
        assert(r.json("error")("requestId").str.nonEmpty)
      val bad = h.send(
        HttpRequest
          .newBuilder(h.uri("/v1/query"))
          .header(Auth._1, Auth._2)
          .header(Json._1, Json._2)
          .POST(
            HttpRequest.BodyPublishers.ofByteArray(Array(0x7b, 0xff.toByte, 0x7d).map(_.toByte))
          )
      )
      assert(bad.status == 400 && bad.errorCode == "invalid_json")
      assert(eng.calls.get == 0)
    }
  }

  test("schema violations are typed 400 errors naming the field") {
    withApp(realEngine()) { h =>
      def err(body: String) = h.query(body).json("error")
      assert(err("""{"question": 5}""")("details")("field").str == "question")
      assert(err("""{"question": "   "}""")("details")("field").str == "question")
      assert(err(s"""{"question": "${"x" * 501}"}""")("code").str == "invalid_request")
      assert(err("""{"question": "q", "mode": "later"}""")("details")("field").str == "mode")
      assert(err("""{"question": "q", "extra": 1}""")("code").str == "invalid_request")
      assert(err("""[1]""")("code").str == "invalid_request")
      assert(
        err("""{"question": "q", "constraints": {"timeoutMs": 5}}""")("details")(
          "field"
        ).str == "constraints.timeoutMs"
      )
    }
  }

  // ------------------------------------------------------------------ required: unsupported constraint
  test("an unsupported query constraint is 422 unsupported_constraint and is never ignored") {
    val eng = StubEngine((_, q) => Answers.make(AnswerStatus.Answered, queryId = q))
    withApp(eng) { h =>
      for c <- List("venue", "topic", "window", "model", "somethingElse") do
        val r = h.query(s"""{"question": "${Fx.Breadth}", "constraints": {"$c": "x"}}""")
        assert(r.status == 422, c)
        assert(r.errorCode == "unsupported_constraint")
        assert(r.json("error")("details")("constraint").str == c)
        assert(r.json("error")("details")("supported").arr.map(_.str).toList == List("timeoutMs"))
      assert(eng.calls.get == 0)
      // the supported constraint is accepted
      val ok = h.query(s"""{"question": "${Fx.Breadth}", "constraints": {"timeoutMs": 4000}}""")
      assert(ok.status == 200, ok.body)
    }
  }

  // ------------------------------------------------------------------ required: idempotency
  test("a repeated request with the same Idempotency-Key replays the first response") {
    val eng = StubEngine((_, q) => Answers.make(AnswerStatus.Answered, queryId = q))
    withApp(eng) { h =>
      val k  = "Idempotency-Key" -> "client-key-001"
      val r1 = h.ask(Fx.Breadth, headers = Seq(k))
      val r2 = h.ask(Fx.Breadth, headers = Seq(k))
      assert(r1.status == 200 && r2.status == 200)
      assert(r1.json("queryId") == r2.json("queryId"))
      assert(r2.header("Idempotent-Replayed").contains("true"))
      assert(r1.header("Idempotent-Replayed").isEmpty)
      assert(eng.calls.get == 1)
      // same key, different request: conflict, engine not called
      val r3 = h.ask("A different question about Alice Archer in 2020-2021?", headers = Seq(k))
      assert(r3.status == 409 && r3.errorCode == "idempotency_key_conflict")
      // async: the same job reference is replayed with its Location
      val a1 = h.ask(Fx.Breadth, "async", Seq("Idempotency-Key" -> "client-key-002"))
      val a2 = h.ask(Fx.Breadth, "async", Seq("Idempotency-Key" -> "client-key-002"))
      assert(a1.status == 202 && a2.status == 202)
      assert(a1.json("jobId") == a2.json("jobId"))
      assert(a2.header("Location") == a1.header("Location"))
      h.awaitJob(a1.json("jobId").str)
      assert(eng.calls.get == 2)
      // without a key every request is new
      h.ask(Fx.Breadth); h.ask(Fx.Breadth)
      assert(eng.calls.get == 4)
      // a malformed key is refused
      assert(
        h.ask(Fx.Breadth, headers = Seq("Idempotency-Key" -> "has space"))
          .errorCode == "invalid_request"
      )
    }
  }

  test(
    "a request that reached the engine and failed keeps its Idempotency-Key: a retry replays the failure"
  ) {
    @volatile var fail = true
    val eng            = new QueryEngine:
      def answer(q: String, id: String): RagAnswer =
        if fail then throw new RuntimeException("FAKE engine failure")
        else Answers.make(AnswerStatus.Answered, queryId = id)
      def readiness: Either[String, Unit] = Right(())
    withApp(eng) { h =>
      val k = Seq("Idempotency-Key" -> "retry-me")
      assert(h.ask(Fx.Breadth, headers = k).status == 502)
      fail = false
      val r = h.ask(Fx.Breadth, headers = k)
      // human decision (Phase 10 repair 2): the key holds the final outcome of the first attempt
      assert(r.status == 502 && r.errorCode == "downstream_failure")
      assert(r.header("Idempotent-Replayed").contains("true"))
      // a new key runs the request again
      assert(h.ask(Fx.Breadth, headers = Seq("Idempotency-Key" -> "retry-me-2")).status == 200)
    }
  }

  // ------------------------------------------------------------------ required: timeout and downstream failure
  test("a sync query over its timeout is 504 upstream_timeout; the job is marked failed") {
    val eng = StubEngine { (_, q) =>
      try Thread.sleep(3000)
      catch case _: InterruptedException => ()
      Answers.make(AnswerStatus.Answered, queryId = q)
    }
    withApp(eng) { h =>
      val r = h.query(s"""{"question": "${Fx.Breadth}", "constraints": {"timeoutMs": 200}}""")
      assert(r.status == 504, r.body)
      assert(r.errorCode == "upstream_timeout")
      val jobId = r.json("error")("details")("jobId").str
      val j     = h.get(s"/v1/jobs/$jobId", Auth).json
      assert(j("state").str == "failed")
      assert(j("error")("code").str == "upstream_timeout")
      assert(h.get(s"/v1/jobs/$jobId/result", Auth).errorCode == "job_failed")
      assert(h.app.metrics.counter("scholarchain_query_timeouts_total") == 1)
    }
  }

  test("an async job over its timeout is failed with upstream_timeout") {
    val eng = StubEngine { (_, q) =>
      try Thread.sleep(3000)
      catch case _: InterruptedException => ()
      Answers.make(AnswerStatus.Answered, queryId = q)
    }
    withApp(eng) { h =>
      val r = h.query(
        s"""{"question": "${Fx.Breadth}", "mode": "async", "constraints": {"timeoutMs": 200}}"""
      )
      assert(r.status == 202)
      val j = h.awaitJob(r.json("jobId").str)
      assert(j("state").str == "failed" && j("error")("code").str == "upstream_timeout")
    }
  }

  test("a downstream failure is 502 downstream_failure with no internal detail") {
    val eng =
      StubEngine((_, _) => throw new IllegalStateException("secret-host.internal:8182 exploded"))
    withApp(eng) { h =>
      val r = h.ask(Fx.Breadth)
      assert(r.status == 502)
      assert(r.errorCode == "downstream_failure")
      assert(!r.body.contains("secret-host") && !r.body.contains("IllegalStateException"))
      assert(!r.body.contains("at scholarchain"))
    }
  }

  test("the circuit breaker opens after consecutive downstream failures and sheds with 503") {
    val eng = StubEngine((_, _) => throw new RuntimeException("FAKE outage"))
    withApp(eng) { h =>
      (1 to 3).foreach(_ => assert(h.ask(Fx.Breadth).status == 502))
      val r = h.ask(Fx.Breadth)
      assert(r.status == 503 && r.errorCode == "circuit_open")
      assert(r.header("Retry-After").exists(_.toLong >= 1))
      assert(eng.calls.get == 3)
      assert(h.get("/readyz").status == 503)
      assert(h.get("/healthz").status == 200)
    }
  }

  test(
    "abstentions with internal_error or audit_failed count as downstream failures; others do not"
  ) {
    val eng = StubEngine((q, id) =>
      if q.contains("fail") then
        Answers.abstained(AbstainCodes.AuditFailed).copy(status = AnswerStatus.Refused)
      else Answers.abstained(AbstainCodes.IdentityNotFound)
    )
    withApp(eng) { h =>
      (1 to 5).foreach(_ => assert(h.ask("ok question").status == 200))
      assert(h.app.queryBreaker.currentState == "closed")
      (1 to 3).foreach(_ => assert(h.ask("fail question").status == 200))
      assert(h.app.queryBreaker.currentState == "open")
    }
  }

  // ------------------------------------------------------------------ required: unauthorized
  test("requests without valid credentials are 401 with a challenge, for every protected route") {
    val eng = StubEngine((_, q) => Answers.make(AnswerStatus.Answered, queryId = q))
    withApp(eng) { h =>
      val paths = List(
        s"/v1/jobs/job-${"0" * 32}",
        s"/v1/jobs/job-${"0" * 32}/result",
        s"/v1/evidence/q-${"0" * 32}.G1",
        s"/v1/explain/q-${"0" * 32}",
        s"/v1/graph/nodes/${Fx.alice}",
        s"/v1/graph/nodes/${Fx.alice}/neighbors",
        "/metrics"
      )
      for
        p   <- paths;
        hdr <- List(
          Nil,
          List("Authorization" -> "Bearer wrong-token-0123456789"),
          List("Authorization" -> Harness.Token)
        )
      do
        val r = h.get(p, hdr*)
        assert(r.status == 401, s"$p $hdr")
        assert(r.errorCode == "unauthorized")
        assert(r.header("WWW-Authenticate").exists(_.startsWith("Bearer")))
        assert(!r.body.contains(Harness.Token))
      val q = h.post("/v1/query", s"""{"question": "${Fx.Breadth}"}""", Json)
      assert(q.status == 401)
      assert(eng.calls.get == 0)
    }
  }

  test("with no token configured every protected request is refused (fail closed)") {
    withApp(StubEngine((_, q) => Answers.make(AnswerStatus.Answered, queryId = q)), token = None) {
      h =>
        assert(h.ask(Fx.Breadth).status == 401)
        assert(h.get("/readyz").json("checks")("auth").str == "failing")
    }
  }

  test("the API-key scheme reads X-Api-Key") {
    val s = Harness.settings.copy(auth = AuthSettings(AuthScheme.ApiKey, "SOME_VAR_NAME"))
    withApp(StubEngine((_, q) => Answers.make(AnswerStatus.Answered, queryId = q)), settings = s) {
      h =>
        val body = s"""{"question": "${Fx.Breadth}"}"""
        assert(h.post("/v1/query", body, Json, Auth).status == 401)
        assert(h.post("/v1/query", body, Json, "X-Api-Key" -> Harness.Token).status == 200)
    }
  }

  // ------------------------------------------------------------------ HTTP behaviour
  test("unknown paths are 404; known paths with another method are 405 with Allow") {
    withApp(realEngine()) { h =>
      assert(h.get("/v2/query", Auth).status == 404)
      assert(h.get("/v1/query/", Auth).status == 404)
      val r = h.get("/v1/query", Auth)
      assert(r.status == 405 && r.errorCode == "method_not_allowed")
      assert(r.header("Allow").contains("POST"))
      val d = h.send(
        HttpRequest
          .newBuilder(h.uri("/v1/jobs/job-x"))
          .method("DELETE", HttpRequest.BodyPublishers.noBody())
          .header(Auth._1, Auth._2)
      )
      assert(d.status == 405 && d.header("Allow").contains("GET"))
      val p = h.post("/healthz", "{}", Json)
      assert(p.status == 405 && p.header("Allow").contains("GET"))
    }
  }

  test("a POST without application/json is 415") {
    val eng = StubEngine((_, q) => Answers.make(AnswerStatus.Answered, queryId = q))
    withApp(eng) { h =>
      val body = s"""{"question": "${Fx.Breadth}"}"""
      assert(h.post("/v1/query", body, Auth).status == 415)
      assert(
        h.post("/v1/query", body, Auth, "Content-Type" -> "text/plain")
          .errorCode == "unsupported_media_type"
      )
      assert(
        h.post("/v1/query", body, Auth, "Content-Type" -> "application/json; charset=latin-1")
          .status == 415
      )
      assert(
        h.post("/v1/query", body, Auth, "Content-Type" -> "application/json; charset=UTF-8")
          .status == 200
      )
      assert(eng.calls.get == 1)
    }
  }

  test("a body over the limit is 413, counted while reading even without Content-Length") {
    val eng = StubEngine((_, q) => Answers.make(AnswerStatus.Answered, queryId = q))
    withApp(eng) { h =>
      val big = s"""{"question": "${"a" * 4000}"}""".getBytes("UTF-8")
      // chunked: no Content-Length, so only counting the bytes read can catch it
      val chunked = h.send(
        HttpRequest
          .newBuilder(h.uri("/v1/query"))
          .header(Auth._1, Auth._2)
          .header(Json._1, Json._2)
          .POST(HttpRequest.BodyPublishers.ofInputStream(() => ByteArrayInputStream(big)))
      )
      assert(chunked.status == 413, chunked.body)
      assert(chunked.errorCode == "payload_too_large")
      // with a Content-Length over the limit
      val declared = h.post("/v1/query", new String(big, "UTF-8"), Auth, Json)
      assert(declared.status == 413)
      assert(eng.calls.get == 0)
    }
  }

  test("request and trace IDs are echoed when valid and generated otherwise") {
    withApp(realEngine()) { h =>
      val tp = "00-0af7651916cd43dd8448eb211c80319c-b7ad6b7169203331-01"
      val r  = h.get("/healthz", "X-Request-Id" -> "client-req-1", "traceparent" -> tp)
      assert(r.header("X-Request-Id").contains("client-req-1"))
      assert(r.header("X-Trace-Id").contains("0af7651916cd43dd8448eb211c80319c"))
      val g = h.get("/healthz", "X-Request-Id" -> "bad id with spaces")
      assert(g.header("X-Request-Id").exists(_.matches("[0-9a-f]{32}")))
      assert(g.header("X-Trace-Id").exists(_.matches("[0-9a-f]{32}")))
      val e = h.get("/v1/jobs/nope", Auth, "X-Request-Id" -> "client-req-2")
      assert(e.json("error")("requestId").str == "client-req-2")
      assert(e.json("error")("traceId").str == e.header("X-Trace-Id").get)
    }
  }

  test("query parameters on routes that take none are refused") {
    withApp(realEngine()) { h =>
      assert(h.get("/healthz?x=1").errorCode == "invalid_parameter")
    }
  }

  test("when the query workers are saturated a new query is shed with 503 overloaded") {
    val gate = CountDownLatch(1)
    val eng  = StubEngine { (_, q) =>
      gate.await(10, TimeUnit.SECONDS)
      Answers.make(AnswerStatus.Answered, queryId = q)
    }
    val s = Harness.settings.copy(jobThreads = 1, jobQueueCapacity = 1)
    withApp(eng, settings = s) { h =>
      assert(h.ask(Fx.Breadth, "async").status == 202) // running
      assert(h.ask(Fx.Breadth, "async").status == 202) // queued
      val r = h.ask(Fx.Breadth, "async")
      assert(r.status == 503 && r.errorCode == "overloaded")
      assert(r.header("Retry-After").nonEmpty)
      gate.countDown()
    }
  }

  test("an unconfigured engine refuses queries with 503 not_ready") {
    withApp(QueryEngine.unconfigured("not configured")) { h =>
      val r = h.ask(Fx.Breadth)
      assert(r.status == 503 && r.errorCode == "not_ready")
    }
  }
