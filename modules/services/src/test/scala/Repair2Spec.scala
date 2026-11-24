package scholarchain.services

import java.io.ByteArrayOutputStream
import java.net.{InetSocketAddress, Socket, SocketTimeoutException, URLEncoder}
import java.nio.charset.StandardCharsets.{ISO_8859_1, UTF_8}
import java.util.concurrent.{CountDownLatch, Executors, TimeUnit}
import java.util.concurrent.atomic.AtomicBoolean
import org.scalatest.funsuite.AnyFunSuite
import scala.concurrent.{Await, ExecutionContext, Future}
import scala.concurrent.duration.*
import scholarchain.rag.*

/** Feature tests of the Phase 10 repair 2 (code-reviewer round 2, test-engineer defects
  * SVC-P10-D1..D4, human decisions). FAKES only; loopback sockets only.
  */
class Repair2Spec extends AnyFunSuite with org.scalatest.BeforeAndAfterAll:
  import Harness.*

  private val bg = Executors.newCachedThreadPool(r => { val t = Thread(r); t.setDaemon(true); t })
  override def afterAll(): Unit =
    bg.shutdownNow()
    bg.awaitTermination(5, TimeUnit.SECONDS)
  private given ExecutionContext   = ExecutionContext.fromExecutor(bg)
  private def answered(id: String) = Answers.make(AnswerStatus.Answered, queryId = id)
  private def enc(s: String)       = URLEncoder.encode(s, UTF_8)
  private def waitUntil(maxMs: Long)(p: => Boolean): Boolean =
    val end = System.currentTimeMillis() + maxMs
    while !p && System.currentTimeMillis() < end do Thread.sleep(10)
    p

  /** Raw loopback exchange: the bytes read until EOF or `readMs` of silence, and whether the server
    * closed the connection (EOF) before the timeout.
    */
  private final case class RawOut(text: String, closed: Boolean):
    def status: Option[Int] =
      text.linesIterator.nextOption().flatMap(_.split(" ").lift(1)).flatMap(_.toIntOption)

  private def raw(port: Int, bytes: Array[Byte], readMs: Int): RawOut =
    val s = new Socket()
    try
      s.connect(new InetSocketAddress("127.0.0.1", port), 2000)
      s.setSoTimeout(readMs)
      s.getOutputStream.write(bytes)
      s.getOutputStream.flush()
      val in     = s.getInputStream
      val out    = ByteArrayOutputStream()
      val buf    = new Array[Byte](4096)
      var closed = false
      try
        var n = in.read(buf)
        while n >= 0 do
          out.write(buf, 0, n)
          n = in.read(buf)
        closed = true
      catch
        case _: SocketTimeoutException => ()
        case _: java.io.IOException    => closed = true
      RawOut(new String(out.toByteArray, ISO_8859_1), closed)
    finally s.close()

  private def head(path: String, extra: String, contentLength: Long, body: String): Array[Byte] =
    (s"POST $path HTTP/1.1\r\nHost: x\r\n$extra" +
      s"Content-Type: application/json\r\nContent-Length: $contentLength\r\n\r\n$body")
      .getBytes(ISO_8859_1)

  /** Opens `n` connections that send `bytes` and then stall. */
  private def hold(port: Int, n: Int, bytes: Array[Byte]): List[Socket] =
    (1 to n).toList.map { _ =>
      val s = new Socket()
      s.connect(new InetSocketAddress("127.0.0.1", port), 2000)
      s.getOutputStream.write(bytes)
      s.getOutputStream.flush()
      s
    }

  // ------------------------------------------------------------------ SVC-P10-D1
  test(
    "D1: a 413 from a declared Content-Length closes the connection without waiting for the body"
  ) {
    withApp(StubEngine((_, id) => answered(id))) { h =>
      val t0 = System.currentTimeMillis()
      val r  = raw(
        h.app.port,
        head("/v1/query", s"Authorization: Bearer $Token\r\n", 1024000, "{\"question\":"),
        3000
      )
      assert(r.status.contains(413), r.text)
      assert(r.text.toLowerCase(java.util.Locale.ROOT).contains("connection: close"))
      assert(r.closed, "the server held the connection after the 413")
      assert(System.currentTimeMillis() - t0 < 2500)
    }
  }

  test("D1: shed requests with stalled bodies free their worker; /healthz keeps answering") {
    val s = Harness.settings.copy(requestThreads = 4, probeReserveThreads = 1, maxSyncWaits = 3)
    withApp(StubEngine((_, id) => answered(id)), settings = s) { h =>
      val stalled = head("/v1/query", s"Authorization: Bearer $Token\r\n", 100, "{\"questio")
      // the first admissionPermits are admitted and wait for their bodies; the rest are shed
      val slow = hold(h.app.port, s.requestThreads + 2, stalled.clone())
      try
        assert(waitUntil(3000)(h.app.server.inFlight == s.admissionPermits))
        val shed = raw(h.app.port, stalled.clone(), 3000)
        assert(shed.status.contains(503), shed.text)
        assert(shed.closed, "the shed connection was held open")
        val r = raw(
          h.app.port,
          "GET /healthz HTTP/1.1\r\nHost: x\r\nConnection: close\r\n\r\n".getBytes(ISO_8859_1),
          3000
        )
        assert(r.status.contains(200), s"/healthz: ${r.text}")
        assert(h.app.metrics.counter("scholarchain_http_aborted_unread_body_total") >= 1)
      finally slow.foreach(x => scala.util.Try(x.close()))
    }
  }

  test("D1: a normal keep-alive request still reads its whole body and answers 200") {
    withApp(StubEngine((_, id) => answered(id))) { h =>
      assert(h.ask(Fx.Breadth).status == 200)
      assert(h.ask(Fx.Breadth).status == 200)
      assert(h.app.metrics.counter("scholarchain_http_aborted_unread_body_total") == 0)
    }
  }

  // ------------------------------------------------------------------ SVC-P10-D3
  test("D3: the stores must hold every job that can be in flight") {
    val s = ServiceSettings()
    assert(s.copy(maxStoredJobs = 1).errors.exists(_.startsWith("maxStoredJobs")))
    assert(s.copy(maxStoredQueries = 1).errors.exists(_.startsWith("maxStoredQueries")))
    assert(s.copy(maxStoredJobs = s.jobThreads + s.jobQueueCapacity).errors.isEmpty)
  }

  test("D3: the job store never evicts a queued or running job") {
    val st                           = InMemoryJobStore(1)
    def job(id: String, s: JobState) = Job(id, "q-" + id, "sync", s, "x", 0, None, None, None)
    assert(st.put(job("a", JobState.Running)))
    assert(!st.put(job("b", JobState.Queued)))
    assert(st.get("a").exists(_.state == JobState.Running))
    st.update("a")(_.copy(state = JobState.Succeeded))
    assert(st.put(job("b", JobState.Queued))) // the finished one is evicted
    assert(st.get("a").isEmpty)
  }

  test("D3: a full job store sheds a new query with 503, never evicting an unfinished job") {
    val gate = CountDownLatch(1)
    val eng  = StubEngine { (_, id) =>
      gate.await(20, TimeUnit.SECONDS)
      answered(id)
    }
    val s = Harness.settings.copy(
      jobThreads = 1,
      jobQueueCapacity = 1,
      maxStoredJobs = 2,
      maxStoredQueries = 2
    )
    withApp(eng, settings = s) { h =>
      val sync = Future(h.ask(Fx.Breadth))
      assert(waitUntil(5000)(eng.calls.get == 1))
      assert(h.ask(Fx.Breadth, "async").status == 202) // queued
      val r = h.ask(Fx.Breadth, "async")
      assert(r.status == 503 && r.errorCode == "overloaded", r.body)
      assert(h.app.metrics.counter("scholarchain_job_store_full_total") == 1)
      gate.countDown()
      assert(Await.result(sync, 10.seconds).status == 200)
    }
  }

  // ------------------------------------------------------------------ SVC-P10-D4
  test(
    "D4: after a sync 504 the key stays bound: 409 while it runs, then its final outcome replays"
  ) {
    val release = CountDownLatch(1)
    val done    = CountDownLatch(1)
    val eng     = StubEngine { (_, id) =>
      // ignores interrupts: the timeout cannot stop it
      var waited = false
      while !waited do
        try
          release.await(20, TimeUnit.SECONDS)
          waited = true
        catch case _: InterruptedException => ()
      done.countDown()
      answered(id)
    }
    withApp(eng) { h =>
      val k    = Seq("Idempotency-Key" -> "d4-key")
      val body = s"""{"question": "${Fx.Breadth}", "constraints": {"timeoutMs": 150}}"""
      val r1   = h.query(body, k*)
      assert(r1.status == 504, r1.body)
      val r2 = h.query(body, k*)
      assert(r2.status == 409 && r2.errorCode == "idempotency_key_in_progress", r2.body)
      assert(eng.calls.get == 1)
      release.countDown()
      assert(done.await(5, TimeUnit.SECONDS))
      assert(waitUntil(3000)(h.query(body, k*).status != 409))
      val r3 = h.query(body, k*)
      assert(r3.status == 504 && r3.errorCode == "upstream_timeout", r3.body)
      assert(r3.header("Idempotent-Replayed").contains("true"))
      assert(r3.json("error")("details")("jobId") == r1.json("error")("details")("jobId"))
      assert(eng.calls.get == 1, "a retry ran the keyed request a second time")
    }
  }

  test("D4: a keyed sync request that timed out while still QUEUED releases its key") {
    val gate = CountDownLatch(1)
    val eng  = StubEngine { (q, id) =>
      if q.startsWith("block") then gate.await(20, TimeUnit.SECONDS)
      answered(id)
    }
    withApp(eng, settings = Harness.settings.copy(jobThreads = 1)) { h =>
      assert(h.ask("block the only worker", "async").status == 202)
      assert(waitUntil(5000)(eng.calls.get == 1))
      val k    = Seq("Idempotency-Key" -> "d4-queued")
      val body = s"""{"question": "${Fx.Breadth}", "constraints": {"timeoutMs": 150}}"""
      assert(h.query(body, k*).status == 504)
      gate.countDown()
      // the engine never ran for the keyed request, so the key is free: the retry runs it
      assert(waitUntil(5000)(h.query(body, k*).status == 200))
      assert(eng.calls.get == 2)
    }
  }

  // ------------------------------------------------------------------ MAJOR-R2-1
  test(
    "R2-1: a graph read that ignores interrupts and succeeds late is not reported to the breaker"
  ) {
    val g = FakeGraph(researchers = Map(Fx.alice -> Fx.aliceProps), delayMs = 600)
    withApp(StubEngine((_, id) => answered(id)), graph = Some(g)) { h =>
      val r = h.get(s"/v1/graph/nodes/${enc(Fx.alice)}/neighbors?timeoutMs=100", Auth)
      assert(r.status == 504)
      assert(h.app.graphBreaker.consecutiveFailures == 1)
      assert(waitUntil(3000)(g.calls.get >= 1))
      Thread.sleep(900) // the uninterruptible read returns a success after the timeout
      assert(h.app.graphBreaker.consecutiveFailures == 1, "the late read success was reported")
      assert(h.app.graphBreaker.currentState == "closed")
    }
  }

  test(
    "R2-1: a half-open trial read interrupted at its timeout reopens the breaker, 50 times over"
  ) {
    val clock = StepClock(0)
    val g     =
      FakeGraph(researchers = Map(Fx.alice -> Fx.aliceProps), delayMs = 400, interruptible = true)
    val s = Harness.settings.copy(breakerFailureThreshold = 1)
    withApp(StubEngine((_, id) => answered(id)), graph = Some(g), settings = s, clock = clock) {
      h =>
        val b    = h.app.graphBreaker
        val path = s"/v1/graph/nodes/${enc(Fx.alice)}/neighbors?timeoutMs=60"
        assert(h.get(path, Auth).status == 504)
        assert(waitUntil(2000)(b.currentState == "open"))
        for i <- 1 to 50 do
          clock.advance(s.breakerOpenMs)
          val r = h.get(path, Auth)
          assert(r.status == 504, s"iteration $i: ${r.body}")
          assert(waitUntil(2000)(!b.trialOutstanding), s"iteration $i: the trial permit is stuck")
          assert(b.currentState == "open", s"iteration $i: ${b.currentState}")
        // readiness follows the time-based state: ready again once openMs has passed
        clock.advance(s.breakerOpenMs)
        assert(h.get("/readyz").status == 200)
    }
  }

  // ------------------------------------------------------------------ MAJOR-R2-2
  test("R2-2: an institution the planner spelled differently is shown as the question's span") {
    val q    = "Which coauthors of Alice Archer were at Northwind U. in 2020-2021?"
    val plan =
      """{"operations":["institution_filter"],"researcherNames":["Alice Archer"],"institution":"NORTHWIND u","window":"2020-2021"}"""
    val graph = FakeGraph(
      researchers = Map(
        Fx.alice -> Fx.aliceProps,
        Fx.bruno -> Fx.vertex(Fx.bruno, "Bruno Baker"),
        Fx.chen  -> Fx.vertex(Fx.chen, "Chen Cao")
      ),
      coauthors = Map(
        Fx.alice -> List(
          Fx.coauthorRow(Fx.alice, Fx.bruno, List(Fx.work1)),
          Fx.coauthorRow(Fx.alice, Fx.chen, List(Fx.work2))
        )
      ),
      affiliations = Map(
        Fx.bruno -> List(
          ujson.Obj(
            "institutionId" -> "inst:ror:01north000",
            "name"          -> "Northwind U",
            "edgeId"        -> "gre:fake-aff-1"
          )
        )
      )
    )
    withApp(QueryEngine.runtime(Fx.runtime(llm = FakeModel(plan = plan), graph = graph))) { h =>
      val r = h.ask(q)
      assert(r.status == 200, r.body)
      val qid   = r.json("queryId").str
      val evs   = r.json("evidence").arr.map(e => h.get(e("link").str, Auth))
      val count =
        evs.map(_.json).find(_("sourceRecord")("attribute").str == "coauthors_at_institution")
      assert(count.isDefined, s"no institution count fact: ${r.body}")
      val note = count.get("content")("note").str
      assert(note.contains("'Northwind U'"), note)
      val x = h.get(s"/v1/explain/$qid", Auth)
      assert(x.json("queryPlan")("institution").str == "Northwind U")
      for b <- r.body :: x.body :: evs.map(_.body).toList do
        assert(!b.contains("NORTHWIND"), "the model's spelling leaked")
    }
  }

  test(
    "R2-2: every planner string in a note is re-derived, or omitted when the question lacks it"
  ) {
    val q = "Who at Northwind U. works on graph-theory?"
    assert(
      QuestionSpans.note(
        q,
        "name contains 'NORTHWIND u' (case-insensitive)",
        List("NORTHWIND u")
      ) ==
        "name contains 'Northwind U' (case-insensitive)"
    )
    assert(
      QuestionSpans.note(q, "topic 'Quantum Stuff' was not applied", List("Quantum Stuff")) ==
        "topic [omitted] was not applied"
    )
  }

  // ------------------------------------------------------------------ MINOR-R2-3
  test("R2-3: a fatal error in a handler never leaks the admission permit") {
    val fatal = AtomicBoolean(true)
    val eng   = new QueryEngine:
      def answer(q: String, id: String): RagAnswer = answered(id)
      def readiness: Either[String, Unit]          =
        if fatal.get then throw new LinkageError("FAKE fatal in a handler") else Right(())
    withApp(eng) { h =>
      for _ <- 1 to Harness.settings.admissionPermits + 2 do scala.util.Try(h.ask(Fx.Breadth))
      assert(
        waitUntil(3000)(h.app.server.inFlight == 0),
        s"leaked permits: ${h.app.server.inFlight}"
      )
      fatal.set(false)
      assert(h.ask(Fx.Breadth).status == 200)
    }
  }

  // ------------------------------------------------------------------ NITs
  test("NIT-R2-1: the idempotency TTL must exceed both query timeouts") {
    val s = ServiceSettings()
    assert(
      s.copy(idempotencyTtlMs = s.syncQueryTimeoutMs)
        .errors
        .exists(_.startsWith("idempotencyTtlMs"))
    )
    assert(
      s.copy(idempotencyTtlMs = s.asyncJobTimeoutMs).errors.exists(_.startsWith("idempotencyTtlMs"))
    )
    assert(s.copy(idempotencyTtlMs = s.asyncJobTimeoutMs + 1).errors.isEmpty)
  }

  test("NIT-R2-3: a name written with decomposed marks is found, as the user's own characters") {
    val q = "How broad was José Ortiz's collaboration in 2020-2021?"
    assert(QuestionSpans.find(q, "José Ortiz").contains("José Ortiz"))
    assert(QuestionSpans.find(q, "JOSÉ ortiz").contains("José Ortiz"))
    assert(q.contains(QuestionSpans.find(q, "josé ortiz").get))
  }

  test("observation: a Bearer credential with whitespace after the scheme is refused") {
    val a = Authenticator(AuthSettings(AuthScheme.Bearer, "X"), () => Some(Token))
    def hdr(v: String): String => List[String] = n => if n == "Authorization" then List(v) else Nil
    assert(a.check(hdr(s"Bearer $Token")))
    assert(!a.check(hdr(s"Bearer \t$Token")))
    assert(!a.check(hdr(s"Bearer  $Token")))
    assert(!a.check(hdr(s"Bearer $Token ")))
  }
