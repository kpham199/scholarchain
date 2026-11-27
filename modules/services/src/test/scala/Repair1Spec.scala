package scholarchain.services

import java.io.OutputStream
import java.net.Socket
import java.nio.charset.StandardCharsets.UTF_8
import java.util.concurrent.{CountDownLatch, Executors, TimeUnit}
import java.util.concurrent.atomic.AtomicInteger
import org.scalatest.funsuite.AnyFunSuite
import scala.concurrent.{Await, ExecutionContext, Future}
import scala.concurrent.duration.*
import scholarchain.core.*
import scholarchain.rag.*

/** Feature tests of the Phase 10 review repairs (code-reviewer round 1). FAKES only: stub engines,
  * the real Phase 9 runtime over [[FakeModel]] / [[FakeGraph]] / [[FakeDirectory]], fake clocks.
  * Nothing here was run against AWS or a model.
  */
class Repair1Spec extends AnyFunSuite with org.scalatest.BeforeAndAfterAll:
  import Harness.*

  private val bg = Executors.newCachedThreadPool(r => { val t = Thread(r); t.setDaemon(true); t })
  override def afterAll(): Unit =
    bg.shutdownNow()
    bg.awaitTermination(5, TimeUnit.SECONDS)
  private given ExecutionContext   = ExecutionContext.fromExecutor(bg)
  private def answered(id: String) = Answers.make(AnswerStatus.Answered, queryId = id)
  private def waitUntil(maxMs: Long)(p: => Boolean): Boolean =
    val end = System.currentTimeMillis() + maxMs
    while !p && System.currentTimeMillis() < end do Thread.sleep(10)
    p

  /** Sleeps `ms` even when interrupted, like an engine that ignores cancellation. */
  private def stubbornSleep(ms: Long): Unit =
    val end = System.currentTimeMillis() + ms
    while System.currentTimeMillis() < end do
      try Thread.sleep(math.max(1, end - System.currentTimeMillis()))
      catch case _: InterruptedException => ()

  // ------------------------------------------------------------------ MAJOR 1: late results
  test("MAJOR-1: a late success after a sync timeout changes neither the breaker nor the metrics") {
    val done = CountDownLatch(1)
    val eng  = StubEngine { (_, id) =>
      stubbornSleep(700)
      done.countDown()
      answered(id)
    }
    withApp(eng) { h =>
      val r = h.query(s"""{"question": "${Fx.Breadth}", "constraints": {"timeoutMs": 150}}""")
      assert(r.status == 504)
      val b = h.app.queryBreaker
      assert(b.consecutiveFailures == 1 && b.currentState == "closed")
      assert(done.await(5, TimeUnit.SECONDS))
      Thread.sleep(200) // let the worker finish its bookkeeping
      assert(b.consecutiveFailures == 1, "the late success reset the failure count")
      assert(b.currentState == "closed")
      val jobId = r.json("error")("details")("jobId").str
      assert(h.get(s"/v1/jobs/$jobId", Auth).json("state").str == "failed")
      assert(h.app.metrics.counter("scholarchain_query_answers_total", "status" -> "answered") == 0)
      assert(h.app.metrics.histogramCount("scholarchain_query_runtime_latency_ms") == 0)
    }
  }

  test("MAJOR-1: a late success cannot close a breaker that opened meanwhile") {
    val slowDone = CountDownLatch(1)
    val eng      = StubEngine { (q, id) =>
      if q.startsWith("slow") then
        stubbornSleep(900)
        slowDone.countDown()
        answered(id)
      else throw new RuntimeException("FAKE outage")
    }
    withApp(eng, settings = Harness.settings.copy(breakerFailureThreshold = 2)) { h =>
      val slow = Future(h.ask("slow question", "async"))
      assert(Await.result(slow, 5.seconds).status == 202)
      Thread.sleep(50)
      assert(h.ask("fail 1").status == 502)
      assert(h.ask("fail 2").status == 502)
      assert(h.app.queryBreaker.currentState == "open")
      assert(slowDone.await(5, TimeUnit.SECONDS))
      Thread.sleep(200)
      assert(h.app.queryBreaker.currentState == "open", "a stale success closed the breaker")
    }
  }

  test("MAJOR-1: a graph read that returns after its request timed out is not counted twice") {
    val slow = FakeGraph(researchers = Map(Fx.alice -> Fx.aliceProps), delayMs = 600)
    withApp(StubEngine((_, id) => answered(id)), graph = Some(slow)) { h =>
      val r = h.get(
        s"/v1/graph/nodes/${java.net.URLEncoder.encode(Fx.alice, UTF_8)}/neighbors?timeoutMs=100",
        Auth
      )
      assert(r.status == 504)
      assert(h.app.graphBreaker.consecutiveFailures == 1)
      Thread.sleep(900) // the read finishes with a success
      assert(h.app.graphBreaker.consecutiveFailures == 1, "the late read success was reported")
    }
  }

  // ------------------------------------------------------------------ MAJOR 2: readiness recovers
  test("MAJOR-2: readiness recovers once openMs has elapsed, with no traffic") {
    val clock = StepClock(0)
    val eng   = StubEngine((_, _) => throw new RuntimeException("FAKE outage"))
    withApp(eng, clock = clock) { h =>
      (1 to 3).foreach(_ => assert(h.ask(Fx.Breadth).status == 502))
      assert(h.get("/readyz").status == 503)
      clock.advance(Harness.settings.breakerOpenMs)
      val r = h.get("/readyz")
      assert(r.status == 200, r.body)
      assert(eng.calls.get == 3) // no call was needed to become ready again
      assert(h.get("/metrics", Auth).body.contains("scholarchain_breaker_state_query_engine 1.0"))
    }
  }

  // ------------------------------------------------------------------ MAJOR 3 and 4: admission
  private val small =
    Harness.settings.copy(requestThreads = 4, probeReserveThreads = 2, maxSyncWaits = 2)

  test(
    "MAJOR-3/4: saturated workers shed with 503, probes still answer, a partial request stalls nothing"
  ) {
    val gate = CountDownLatch(1)
    val eng  = StubEngine { (_, id) =>
      gate.await(20, TimeUnit.SECONDS)
      answered(id)
    }
    withApp(eng, settings = small.copy(jobThreads = 4)) { h =>
      val waits = (1 to 2).map(_ => Future(h.ask(Fx.Breadth)))
      assert(waitUntil(5000)(h.app.server.inFlight == 2), "the two sync waits did not start")
      // HTTP-pool shedding: an ordinary request over the admission limit
      val shed = h.get(s"/v1/jobs/job-${"0" * 32}", Auth)
      assert(shed.status == 503 && shed.errorCode == "overloaded", shed.body)
      assert(shed.header("Retry-After").nonEmpty)
      // the probes still answer while every admitted request blocks
      assert(h.get("/healthz").status == 200)
      // a raw client that sends half a request line and stops
      val sock = Socket("127.0.0.1", h.app.port)
      try
        val out: OutputStream = sock.getOutputStream
        out.write("GET /heal".getBytes(UTF_8))
        out.flush()
        Thread.sleep(200)
        val t0 = System.currentTimeMillis()
        val hz = h.get("/healthz")
        assert(hz.status == 200)
        assert(System.currentTimeMillis() - t0 < 3000)
        assert(h.get("/readyz").status == 200)
      finally sock.close()
      gate.countDown()
      waits.foreach(w => assert(Await.result(w, 10.seconds).status == 200))
      assert(h.app.metrics.counter("scholarchain_http_shed_total") >= 1)
    }
  }

  test("MAJOR-4: sync waits are capped below the request threads; the rest are shed") {
    val gate = CountDownLatch(1)
    val eng  = StubEngine { (_, id) =>
      gate.await(20, TimeUnit.SECONDS)
      answered(id)
    }
    withApp(eng, settings = small.copy(maxSyncWaits = 1)) { h =>
      val first = Future(h.ask(Fx.Breadth))
      assert(waitUntil(5000)(eng.calls.get == 1))
      val second = h.ask(Fx.Breadth)
      assert(second.status == 503 && second.errorCode == "overloaded")
      // a non-waiting request is still admitted
      assert(h.get(s"/v1/jobs/job-${"0" * 32}", Auth).status == 404)
      assert(h.get("/healthz").status == 200)
      gate.countDown()
      assert(Await.result(first, 10.seconds).status == 200)
    }
  }

  // ------------------------------------------------------------------ MINOR-7: question spans
  test("MINOR-7: planner names are shown as the question's own span, never the model's spelling") {
    val plan =
      """{"operations":["coauthor_breadth"],"researcherNames":["alice  ARCHER"],"window":"2020-2021"}"""
    withApp(QueryEngine.runtime(Fx.runtime(llm = FakeModel(plan = plan)))) { h =>
      val r = h.ask(Fx.Breadth)
      assert(r.json("status").str == "answered", r.body)
      val qid = r.json("queryId").str
      assert(r.json("identities")(0)("name").str == "Alice Archer")
      val x = h.get(s"/v1/explain/$qid", Auth)
      assert(x.json("queryPlan")("researcherNames").arr.map(_.str).toList == List("Alice Archer"))
      val evidence = r.json("evidence").arr.map(e => h.get(e("link").str, Auth))
      val idNote   =
        evidence.map(_.json).find(_("sourceRecord")("attribute").str == "display_name").get
      assert(idNote("content")("note").str.contains("resolved from 'Alice Archer'"))
      for b <- r.body :: x.body :: evidence.map(_.body).toList do
        assert(!b.contains("ARCHER"), "the model's spelling leaked")
        assert(!b.contains("alice  "), "the model's spelling leaked")
    }
  }

  test("MINOR-7: span derivation uses rag's normal form, and omits what the question lacks") {
    val q = "Who works on graph-theory with ALICE archer at Northwind U. in 2020-2021?"
    assert(QuestionSpans.find(q, "alice  Archer").contains("ALICE archer"))
    assert(QuestionSpans.find(q, "Graph Theory").contains("graph-theory"))
    assert(QuestionSpans.find(q, "Bob").isEmpty)
    assert(QuestionSpans.find(q, "  ").isEmpty)
    val p = RagPlan(
      "plan-x",
      q,
      List(PlanOp.CoauthorBreadth),
      List("alice ARCHER", "Zed Zulu"),
      Nil,
      Some("2020-2021"),
      Nil,
      Some("GRAPH theory"),
      Some("Some Venue"),
      Some("northwind u"),
      None
    )
    val j = QuestionSpans.plan(p, q)
    assert(j("researcherNames").arr.map(_.str).toList == List("ALICE archer"))
    assert(j("topic").str == "graph-theory")
    assert(j("venue").isNull)
    assert(j("institution").str == "Northwind U")
    assert(j("window").str == "2020-2021")
    assert(
      QuestionSpans.note(q, "resolved from 'Zed Zulu' by unique_name_match", List("Zed Zulu")) ==
        "resolved by unique_name_match"
    )
  }

  // ------------------------------------------------------------------ M1: queue time
  test("M1: a sync query that times out while still queued is not a dependency failure") {
    val gate = CountDownLatch(1)
    val eng  = StubEngine { (q, id) =>
      if q.startsWith("block") then gate.await(20, TimeUnit.SECONDS)
      answered(id)
    }
    withApp(eng, settings = Harness.settings.copy(jobThreads = 1)) { h =>
      assert(h.ask("block the only worker", "async").status == 202)
      assert(waitUntil(5000)(eng.calls.get == 1))
      val r = h.query(s"""{"question": "${Fx.Breadth}", "constraints": {"timeoutMs": 150}}""")
      assert(r.status == 504)
      assert(h.app.queryBreaker.consecutiveFailures == 0, "queue time was counted as a failure")
      gate.countDown()
    }
  }

  test("M1: a graph request that times out while queued for a worker is not a dependency failure") {
    val slow = FakeGraph(researchers = Map(Fx.alice -> Fx.aliceProps), delayMs = 800)
    withApp(
      StubEngine((_, id) => answered(id)),
      graph = Some(slow),
      settings = Harness.settings.copy(graphThreads = 1)
    ) { h =>
      val id   = java.net.URLEncoder.encode(Fx.alice, UTF_8)
      val busy = Future(h.get(s"/v1/graph/nodes/$id", Auth))
      assert(waitUntil(5000)(slow.calls.get == 1))
      val r = h.get(s"/v1/graph/nodes/$id/neighbors?timeoutMs=100", Auth)
      assert(r.status == 504)
      assert(h.app.graphBreaker.consecutiveFailures == 0)
      assert(Await.result(busy, 10.seconds).status == 200)
    }
  }

  // ------------------------------------------------------------------ M2: answered, none presented
  test("M2: an answered query with no verified claim says so explicitly") {
    val claims =
      List(Answers.claim(Verdict.PartiallySupported, "a"), Answers.claim(Verdict.Unsupported, "b"))
    withApp(StubEngine((_, id) => Answers.make(AnswerStatus.Answered, Nil, claims, queryId = id))) {
      h =>
        val j = h.ask(Fx.Breadth).json
        assert(j("status").str == "answered")
        assert(j("answer")("presentedClaims").num == 0)
        assert(j("answer")("notices").arr.map(_.str).toList == List("no_verified_claims_presented"))
        assert(j("answer")("text").str.contains("no finding is presented as fact"))
        assert(!j("answer")("text").str.contains("Verified findings"))
        val x = h.get(s"/v1/explain/${j("queryId").str}", Auth).json
        assert(x("verification")("status").str == "no_claim_presented")
        assert(x("notices").arr.map(_.str).toList == List("no_verified_claims_presented"))
    }
  }

  // ------------------------------------------------------------------ M3: deadline timers
  test("M3: an async job's deadline timer is cancelled and removed when the job finishes") {
    withApp(StubEngine((_, id) => answered(id))) { h =>
      val jobId = h.ask(Fx.Breadth, "async").json("jobId").str
      assert(h.awaitJob(jobId)("state").str == "succeeded")
      assert(
        waitUntil(2000)(h.app.pools.scheduler.getQueue.size == 0),
        "a deadline timer is still queued"
      )
    }
  }

  // ------------------------------------------------------------------ M4: row limit
  test("M4: possiblyTruncated follows the Neptune row limit of the graph store") {
    val path =
      s"/v1/graph/nodes/${java.net.URLEncoder.encode(Fx.alice, UTF_8)}/neighbors?edgeTypes=COAUTHORED_WITH"
    withApp(StubEngine((_, id) => answered(id)), neptune = Fx.neptune.copy(resultRowLimit = 2)) {
      h =>
        assert(h.get(path, Auth).json("possiblyTruncated").bool)
    }
    withApp(StubEngine((_, id) => answered(id))) { h =>
      assert(!h.get(path, Auth).json("possiblyTruncated").bool)
    }
  }

  // ------------------------------------------------------------------ M6: more coverage
  test("M6: concurrent requests with the same Idempotency-Key: the second gets 409 in progress") {
    val gate = CountDownLatch(1)
    val eng  = StubEngine { (_, id) =>
      gate.await(20, TimeUnit.SECONDS)
      answered(id)
    }
    withApp(eng) { h =>
      val k     = Seq("Idempotency-Key" -> "race-1")
      val first = Future(h.ask(Fx.Breadth, headers = k))
      assert(waitUntil(5000)(eng.calls.get == 1))
      val second = h.ask(Fx.Breadth, headers = k)
      assert(second.status == 409 && second.errorCode == "idempotency_key_in_progress")
      assert(second.header("Retry-After").nonEmpty)
      gate.countDown()
      val r1 = Await.result(first, 10.seconds)
      assert(r1.status == 200)
      val third = h.ask(Fx.Breadth, headers = k)
      assert(third.json("queryId") == r1.json("queryId"))
      assert(eng.calls.get == 1)
    }
  }

  test("M6: breaker half-open recovery end to end") {
    val clock             = StepClock(0)
    @volatile var failing = true
    val eng               = StubEngine { (_, id) =>
      if failing then throw new RuntimeException("FAKE outage") else answered(id)
    }
    withApp(eng, clock = clock) { h =>
      (1 to 3).foreach(_ => assert(h.ask(Fx.Breadth).status == 502))
      assert(h.ask(Fx.Breadth).errorCode == "circuit_open")
      clock.advance(Harness.settings.breakerOpenMs)
      failing = false
      assert(h.ask(Fx.Breadth).status == 200) // the half-open trial
      assert(h.app.queryBreaker.currentState == "closed")
      assert(h.ask(Fx.Breadth).status == 200)
      assert(h.get("/readyz").status == 200)
    }
  }

  private val description = "Alice Archer studies collaboration graphs across institutions."

  private def semanticAnswer(id: String): RagAnswer =
    val s = SemanticEvidence(
      "S1",
      "profiles/researcher/alice.json",
      DocKind.ResearcherProfile,
      Fx.alice,
      Some(Fx.Window),
      description,
      false,
      Hashing.sha256Hex(description),
      Some(0.25),
      List(Fx.alice),
      "vector:researcher-profile:rank-000001",
      "s3://example-data-bucket/profiles/researcher/alice.json"
    )
    val bundle = RagBundle(
      "bundle:fake",
      "plan-fake",
      Nil,
      Nil,
      List(s),
      Nil,
      Fx.runId.value,
      "mv",
      Map("k" -> "v")
    )
    val claim = VerifiedClaim(
      DraftClaim(
        "modelsem",
        ClaimType.Semantic,
        s"${Answers.ModelTextMarker} sem",
        List(Fx.alice),
        "description",
        Some("studies collaboration graphs"),
        None,
        List("S1")
      ),
      Verdict.Verified,
      List(s"${Answers.ReasonMarker}"),
      List("S1")
    )
    Answers.make(AnswerStatus.Answered, Nil, List(claim), queryId = id, bundle = Some(bundle))

  test(
    "M6: a VERIFIED semantic claim is an attributed, untrusted quote; its evidence view is complete"
  ) {
    withApp(StubEngine((_, id) => semanticAnswer(id))) { h =>
      val r   = h.ask(Fx.Breadth)
      val j   = r.json
      val qid = j("queryId").str
      val c   = j("answer")("claims")(0)
      assert(c("type").str == "semantic")
      assert(c("text").str.contains("untrusted text, not a verified graph fact"))
      assert(c("text").str.contains("\"studies collaboration graphs\""))
      assert(c("text").str.contains(s"description S1 of ${Fx.alice}"))
      assert(c("evidenceIds").arr.map(_.str).toList == List(s"$qid.S1"))
      assert(!r.body.contains(Answers.ModelTextMarker) && !r.body.contains(Answers.ReasonMarker))
      val e = h.get(s"/v1/evidence/$qid.S1", Auth).json
      assert(e("kind").str == "semantic_context" && e("untrusted").bool)
      assert(e("sourceUri").str == "s3://example-data-bucket/profiles/researcher/alice.json")
      assert(e("sourceRecord")("docKind").str == "researcher")
      assert(e("pointer")("graphPointers").arr.map(_.str).toList == List(Fx.alice))
      assert(e("pointer")("retrievalStep").str.startsWith("vector:"))
      assert(e("content")("snippet").str == description)
      val x  = h.get(s"/v1/explain/$qid", Auth).json
      val sc = x("scoreComponents")(0)
      assert(
        sc("kind").str == "semantic_context" && sc("score").num == 0.8 && sc("distance").num == 0.25
      )
    }
  }

  // ------------------------------------------------------------------ M8: idempotency store
  test("M8: in-progress idempotency records are never evicted; a full store sheds with 503") {
    val s = InMemoryIdempotencyStore(2, 1000000)
    assert(s.begin("p", "a", "f", 0) == IdempotencyBegin.Started)
    assert(s.begin("p", "b", "f", 1) == IdempotencyBegin.Started)
    assert(s.begin("p", "c", "f", 2) == IdempotencyBegin.Full)
    assert(s.begin("p", "a", "f", 3) == IdempotencyBegin.InProgress) // still there
    s.complete("p", "a", "f", StoredResponse(200, "{}", Nil), 4)
    assert(s.begin("p", "c", "f", 5) == IdempotencyBegin.Started) // evicts the completed one
    assert(s.begin("p", "b", "f", 6) == IdempotencyBegin.InProgress)
    // expiry from the oldest still works
    assert(s.begin("p", "b", "f", 1000001) == IdempotencyBegin.Started)
    val gate = CountDownLatch(1)
    val eng  = StubEngine { (_, id) =>
      gate.await(20, TimeUnit.SECONDS)
      answered(id)
    }
    withApp(eng, settings = Harness.settings.copy(maxIdempotencyKeys = 1)) { h =>
      val first = Future(h.ask(Fx.Breadth, headers = Seq("Idempotency-Key" -> "k1")))
      assert(waitUntil(5000)(eng.calls.get == 1))
      val r = h.ask(Fx.Breadth, headers = Seq("Idempotency-Key" -> "k2"))
      assert(r.status == 503 && r.errorCode == "overloaded")
      gate.countDown()
      assert(Await.result(first, 10.seconds).status == 200)
    }
  }

  // ------------------------------------------------------------------ M9: every outcome resolved
  test(
    "M9: an InterruptedException or a fatal error from the engine ends the job and frees the trial"
  ) {
    val clock = StepClock(0)
    val mode  = AtomicInteger(0)
    val eng   = StubEngine { (_, id) =>
      mode.get match
        case 0 => throw new InterruptedException("FAKE interrupt")
        case 1 => throw new LinkageError("FAKE fatal")
        case _ => answered(id)
    }
    withApp(eng, clock = clock, settings = Harness.settings.copy(breakerFailureThreshold = 2)) {
      h =>
        val r1 = h.ask(Fx.Breadth)
        assert(r1.status == 502, r1.body)
        val job1 = r1.json("error")("details")("jobId").str
        assert(h.get(s"/v1/jobs/$job1", Auth).json("state").str == "failed")
        mode.set(1)
        val r2 = h.ask(Fx.Breadth)
        assert(r2.status == 502)
        assert(h.app.queryBreaker.currentState == "open")
        clock.advance(Harness.settings.breakerOpenMs)
        // the half-open trial dies with a fatal error: the breaker reopens, the trial is not stuck
        assert(h.ask(Fx.Breadth).status == 502)
        assert(h.app.queryBreaker.currentState == "open")
        clock.advance(Harness.settings.breakerOpenMs)
        mode.set(2)
        assert(h.ask(Fx.Breadth).status == 200)
    }
  }

  // ------------------------------------------------------------------ M10: settings
  test("M10: every setting is read from the environment") {
    val d = ServiceSettings()
    val t = ServiceSettings(
      bindHost = "127.0.0.2",
      port = 9091,
      requestThreads = 20,
      probeReserveThreads = 3,
      maxSyncWaits = 5,
      requestQueueCapacity = 70,
      jobThreads = 5,
      jobQueueCapacity = 33,
      graphThreads = 6,
      graphQueueCapacity = 34,
      maxBodyBytes = 20000,
      maxQuestionChars = 400,
      syncQueryTimeoutMs = 25000,
      asyncJobTimeoutMs = 100000,
      graphTimeoutMs = 4000,
      graphRetry = RetrySettings(2, 50),
      breakerFailureThreshold = 6,
      breakerOpenMs = 20000,
      maxGraphDepth = 3,
      defaultNeighbourLimit = 10,
      maxNeighbourLimit = 50,
      maxNodeExpansions = 40,
      maxStoredQueries = 500,
      maxStoredJobs = 600,
      maxIdempotencyKeys = 700,
      idempotencyTtlMs = 3600000,
      auth = AuthSettings(AuthScheme.ApiKey, "OTHER_TOKEN_VAR"),
      metricsRequireAuth = false,
      maxConnections = 600,
      drainLimitBytes = 32768,
      drainTimeoutMs = 300,
      graphApiEnabled = true,
      graphRunId = Some(Fx.runId.value)
    )
    // every field differs from its default, so a field fromEnv ignores would stay at the default
    t.productIterator.zip(d.productIterator).zip(t.productElementNames).foreach {
      case ((a, b), n) =>
        assert(a != b, s"$n equals its default in the test value")
    }
    assert(t.graphRetry.maxAttempts != d.graphRetry.maxAttempts)
    assert(t.graphRetry.baseBackoffMs != d.graphRetry.baseBackoffMs)
    assert(t.auth.scheme != d.auth.scheme && t.auth.tokenEnvVar != d.auth.tokenEnvVar)
    val env = ServiceSettings.toEnv(t)
    assert(env.keySet == ServiceSettings.envNames.toSet)
    assert(env.size == 35)
    assert(ServiceSettings.fromEnv(env.get) == Right(t))
    // each variable is validated
    assert(
      ServiceSettings.fromEnv(Map(ServiceSettings.Prefix + "MAX_SYNC_WAITS" -> "99").get).isLeft
    )
    assert(
      ServiceSettings
        .fromEnv(Map(ServiceSettings.Prefix + "GRAPH_RETRY_MAX_ATTEMPTS" -> "x").get)
        .isLeft
    )
    assert(
      ServiceSettings
        .fromEnv(Map(ServiceSettings.Prefix + "PROBE_RESERVE_THREADS" -> "16").get)
        .isLeft
    )
  }

  // ------------------------------------------------------------------ NITs
  test("NIT: unauthenticated callers learn nothing from 404, 405 or Allow") {
    withApp(StubEngine((_, id) => answered(id))) { h =>
      val unknown = h.get("/v2/nothing-here")
      assert(unknown.status == 401)
      val wrongMethod = h.send(
        java.net.http.HttpRequest
          .newBuilder(h.uri("/v1/query"))
          .method("DELETE", java.net.http.HttpRequest.BodyPublishers.noBody())
      )
      assert(wrongMethod.status == 401)
      assert(wrongMethod.header("Allow").isEmpty)
      // the public probes still route normally
      assert(h.post("/healthz", "{}", Json).status == 405)
    }
  }

  test("NIT: lower-case methods are not accepted") {
    withApp(StubEngine((_, id) => answered(id))) { h =>
      val r = h.send(
        java.net.http.HttpRequest
          .newBuilder(h.uri("/healthz"))
          .method("get", java.net.http.HttpRequest.BodyPublishers.noBody())
      )
      assert(r.status == 405)
      assert(r.header("Allow").contains("GET"))
    }
  }

  test("NIT: unauthenticated /readyz reports ok or failing, never the internal reason") {
    withApp(QueryEngine.unconfigured("SECRET-ISH internal reason"), graph = None) { h =>
      val r = h.get("/readyz")
      assert(r.status == 503)
      assert(!r.body.contains("SECRET-ISH") && !r.body.contains("not configured"))
      assert(r.json("checks").obj.values.map(_.str).toSet == Set("ok", "failing"))
    }
  }

  test("NIT: duplicate JSON keys are refused") {
    val eng = StubEngine((_, id) => answered(id))
    withApp(eng) { h =>
      val r = h.query(
        """{"question": "a", "question": "How broad was Alice Archer's collaboration in 2020-2021?"}"""
      )
      assert(r.status == 400 && r.errorCode == "invalid_json")
      val n = h.query(
        s"""{"question": "${Fx.Breadth}", "constraints": {"timeoutMs": 1000, "timeoutMs": 2000}}"""
      )
      assert(n.status == 400)
      assert(eng.calls.get == 0)
    }
    assert(
      JsonStrict
        .duplicateKey("""{"a": "x{\"a\":1,\"a\":2}", "b": [{"a":1},{"a":2}], "c": {"a": 1}}""")
        .isEmpty
    )
    assert(JsonStrict.duplicateKey("""{"a": {"b": 1, "b": 2}}""").contains("b"))
    assert(JsonStrict.duplicateKey("""{"a": 1, "a": 2}""").contains("a"))
  }
