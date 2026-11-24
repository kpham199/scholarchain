package scholarchain.adversarial.svcadv

import java.lang.management.ManagementFactory
import java.net.{InetSocketAddress, Socket}
import java.nio.charset.StandardCharsets.ISO_8859_1
import java.util.concurrent.{CountDownLatch, Executors, TimeUnit}
import java.util.concurrent.atomic.AtomicReference
import org.scalatest.funsuite.AnyFunSuite
import scala.concurrent.duration.*
import scala.concurrent.{Await, ExecutionContext, Future}
import scholarchain.services.*

/** Threat: slow and concurrent clients. A slow-loris client must not make `/healthz` unanswerable;
  * saturation must shed with 503 `overloaded` and `Retry-After`; a burst of queries must leave no
  * threads behind; and a sync query past its timeout is 504, after which the late answer changes
  * nothing. FAKES only (see [[SvcAdv]]). Every wait is bounded.
  */
class AdversarialSvcLoadSpec extends AnyFunSuite:
  import SvcAdv.*

  private val small = settings.copy(requestThreads = 4, probeReserveThreads = 1, maxSyncWaits = 3)

  /** Opens `n` loopback connections and writes `prefix` on each, then holds them open. */
  private def hold(port: Int, n: Int, prefix: String): List[Socket] =
    (1 to n).toList.map { _ =>
      val s = new Socket()
      s.connect(new InetSocketAddress("127.0.0.1", port), 2000)
      s.getOutputStream.write(prefix.getBytes(ISO_8859_1))
      s.getOutputStream.flush()
      s
    }

  private def closeAll(ss: List[Socket]): Unit = ss.foreach(s => scala.util.Try(s.close()))

  private def healthz(port: Int): RawResult =
    Raw.exchange(port, Raw.request("GET", "/healthz"), 2000)

  /** Each declares 100 body bytes and sends 10, then stalls. */
  private val partialBody =
    s"POST /v1/query HTTP/1.1\r\nHost: x\r\nAuthorization: Bearer $Token\r\n" +
      "Content-Type: application/json\r\nContent-Length: 100\r\n\r\n{\"questio"

  test(
    "slow-loris partial bodies up to the admission limit leave /healthz and /readyz answerable"
  ) {
    withApp(StubEngine(), small) { a =>
      // admitted, then blocked reading the body: exactly the admission permits are taken
      val slow = hold(a.port, small.admissionPermits, partialBody)
      try
        // the probe only means something once the stalled uploads really hold their workers
        assert(
          waitUntil(3000)(a.server.inFlight == small.admissionPermits),
          s"the stalled uploads were not admitted: inFlight ${a.server.inFlight}"
        )
        val r = healthz(a.port)
        assert(r.responses.map(_.status) == List(200), s"/healthz under partial bodies: $r")
        val ready = Raw.exchange(a.port, Raw.request("GET", "/readyz"), 2000)
        assert(ready.responses.map(_.status) == List(200), s"/readyz under partial bodies: $ready")
        // the uploads still hold their workers: the probes were answered under load
        assert(a.server.inFlight == small.admissionPermits)
      finally closeAll(slow)
    }
  }

  test(
    "regression SVC-P10-D1: partial bodies past the admission limit leave /healthz answerable"
  ) {
    // SVC-P10-D1 (fixed in Phase 10 repair): requests over the admission limit are shed with 503
    // and their connection is closed without draining the unread declared body, so they free their
    // worker at once and the probe reserve keeps /healthz up.
    withApp(StubEngine(), small) { a =>
      val slow = hold(a.port, small.requestThreads + 2, partialBody)
      try
        // wait until the admitted uploads hold every admission permit (the rest are shed)
        assert(
          waitUntil(3000)(a.server.inFlight == small.admissionPermits),
          s"the stalled uploads were not admitted: inFlight ${a.server.inFlight}"
        )
        val r = healthz(a.port)
        assert(r.responses.map(_.status) == List(200), s"/healthz under partial bodies: $r")
        val ready = Raw.exchange(a.port, Raw.request("GET", "/readyz"), 2000)
        assert(ready.responses.map(_.status) == List(200), s"/readyz under partial bodies: $ready")
        // the admitted uploads still hold their workers: the probes were answered under load
        assert(a.server.inFlight == small.admissionPermits)
      finally closeAll(slow)
    }
  }

  test(
    "SVC-P10-D2 accepted residual (human decision): partial request lines and headers starve /healthz"
  ) {
    // Accepted residual (human decision, Phase 10): it cannot be fixed per server in
    // com.sun.net.httpserver. The JDK server reads the request line and headers ON the request
    // pool, before admission control, so requestThreads stalled connections starve every probe until
    // they close or hit the JVM-wide maxReqTime. Kept pending so that a future server change that
    // removes the residual is noticed.
    pendingUntilFixed {
      withApp(StubEngine(), small) { a =>
        val lines   = hold(a.port, small.requestThreads, "GET /heal")
        val headers = hold(a.port, 2, "GET /healthz HTTP/1.1\r\nHost: x\r\nX-Slow: ")
        try
          val r = healthz(a.port)
          info(s"observed: $r")
          assert(r.responses.map(_.status) == List(200), s"/healthz under slow loris: $r")
        finally closeAll(lines ++ headers)
      }
    }
  }

  test("saturation sheds with 503 overloaded and Retry-After; probes still answer; then recovers") {
    val gate               = CountDownLatch(1)
    val eng                = StubEngine(gate = Some(gate))
    val pool               = Executors.newFixedThreadPool(small.admissionPermits)
    given ExecutionContext = ExecutionContext.fromExecutor(pool)
    try
      withApp(eng, small) { a =>
        val blocked = (1 to small.admissionPermits).map(i =>
          Future(Raw.send(a.port, Raw.json("POST", "/v1/query", q(s"blocked $i")), 8000))
        )
        val end = System.nanoTime() + 5000L * 1000000
        while eng.started.get < small.admissionPermits && System.nanoTime() < end do Thread.sleep(5)
        assert(eng.started.get == small.admissionPermits)
        for path <- List(s"/v1/jobs/${f"job-${1}%032x"}", "/v1/query", "/metrics") do
          val r =
            if path == "/v1/query" then Raw.query(a.port, q("one more"))
            else Raw.get(a.port, path, AuthH)
          assert(r.status == 503 && r.code == "overloaded", s"$path: ${r.status} ${r.body}")
          assert(r.header("retry-after").exists(_.toLongOption.exists(_ >= 1)), r.headers)
        assert(Raw.get(a.port, "/healthz").status == 200)
        assert(Raw.get(a.port, "/readyz").status == 200)
        gate.countDown()
        blocked.foreach(f => assert(Await.result(f, 10.seconds).status == 200))
        assert(Raw.query(a.port, q("after")).status == 200)
        val m = Raw.get(a.port, "/metrics", AuthH).body
        assert(
          m.linesIterator.exists(l =>
            l.startsWith("scholarchain_http_shed_total") && !l.endsWith(" 0")
          ),
          m
        )
        assert(!m.contains("one more") && !m.contains("blocked"), "metrics carry request text")
      }
    finally
      gate.countDown()
      pool.shutdownNow()
      pool.awaitTermination(5, TimeUnit.SECONDS)
  }

  test("a burst of concurrent queries leaves no thread behind and stays within the pool bounds") {
    val mx     = ManagementFactory.getThreadMXBean
    val before = mx.getThreadCount
    val group  = new ThreadGroup("svcadv-leak")
    val holder = AtomicReference[Application]()
    val eng    = StubEngine()
    // build and start the app on a thread of its own group: every server, pool and timer thread it
    // creates inherits that group, so the group's count is the app's thread count
    val starter = new Thread(
      group,
      () =>
        val a = app(eng, settings.copy(maxSyncWaits = 4))
        a.start()
        holder.set(a)
    )
    starter.start()
    starter.join(5000)
    val a = holder.get
    assert(a != null, "the app did not start")
    val bound =
      settings.requestThreads + settings.jobThreads + settings.graphThreads + 1 + 1 + 1 + 4
    val peak               = java.util.concurrent.atomic.AtomicInteger()
    val pool               = Executors.newFixedThreadPool(12)
    given ExecutionContext = ExecutionContext.fromExecutor(pool)
    try
      val all = (1 to 120).map { i =>
        Future {
          val r =
            if i % 3 == 0 then Raw.query(a.port, q(s"q$i", "async"))
            else Raw.query(a.port, q(s"q$i"))
          peak.accumulateAndGet(group.activeCount, (x, y) => math.max(x, y))
          r.status
        }
      }
      val statuses = all.map(f => Await.result(f, 30.seconds))
      assert(
        statuses.forall(Set(200, 202, 503).contains),
        statuses.groupBy(identity).view.mapValues(_.size).toMap
      )
      assert(
        statuses.count(s => s == 200 || s == 202) >= 12,
        statuses.groupBy(identity).view.mapValues(_.size).toMap
      )
      assert(peak.get <= bound, s"the app ran ${peak.get} threads, bound $bound")
    finally
      pool.shutdownNow()
      pool.awaitTermination(5, TimeUnit.SECONDS)
      a.stop(0)
    val end = System.nanoTime() + 5000L * 1000000
    while group.activeCount > 0 && System.nanoTime() < end do Thread.sleep(20)
    val left =
      Thread.getAllStackTraces.keySet.toArray(Array.empty[Thread]).filter(_.getThreadGroup == group)
    assert(group.activeCount == 0, s"threads left after stop: ${left.map(_.getName).toList}")
    // the JVM-wide count is informational only: other suites' daemon threads make it noisy
    info(s"JVM threads before $before, after ${mx.getThreadCount}")
  }

  test("a sync query past its timeout is 504; the late answer changes no job, record or metric") {
    val gate = CountDownLatch(1)
    val eng  = StubEngine((_, id) => Answers.answered(id), gate = Some(gate))
    withApp(eng) { a =>
      val r = Raw.query(a.port, """{"question":"slow","constraints":{"timeoutMs":300}}""")
      assert(r.status == 504 && r.code == "upstream_timeout", r.body)
      val d     = r.json("error")("details")
      val jobId = d("jobId").str
      val qid   = d("queryId").str
      assert(d("timeoutMs").num == 300)
      assert(leaked(r.body).isEmpty)
      // the late answer arrives
      gate.countDown()
      val end = System.nanoTime() + 5000L * 1000000
      while (eng.calls.get < 1 || a.pools.jobs.getActiveCount > 0) && System.nanoTime() < end do
        Thread.sleep(5)
      assert(eng.calls.get == 1 && a.pools.jobs.getActiveCount == 0)
      val j = Raw.get(a.port, s"/v1/jobs/$jobId", AuthH).json
      assert(j("state").str == "failed" && j("stage").str == "timed_out", j)
      assert(j("error")("code").str == "upstream_timeout")
      val res = Raw.get(a.port, s"/v1/jobs/$jobId/result", AuthH)
      assert(res.status == 409 && res.code == "job_failed", res.body)
      assert(res.json("error")("details")("errorCode").str == "upstream_timeout")
      assert(Raw.get(a.port, s"/v1/explain/$qid", AuthH).status == 404)
      assert(Raw.get(a.port, s"/v1/evidence/$qid.G1", AuthH).status == 404)
      val m = Raw.get(a.port, "/metrics", AuthH).body
      assert(!m.contains("scholarchain_query_answers_total"), "the late answer was counted")
      assert(m.linesIterator.contains("scholarchain_query_timeouts_total 1"), m)
      Answers.Markers.foreach(mk => assert(!res.body.contains(mk)))
    }
  }

  test("an async job past its timeout fails once; its late answer is never published") {
    val gate = CountDownLatch(1)
    val eng  = StubEngine((_, id) => Answers.answered(id), gate = Some(gate))
    withApp(eng) { a =>
      val r =
        Raw.query(a.port, """{"question":"slow","mode":"async","constraints":{"timeoutMs":200}}""")
      assert(r.status == 202, r.body)
      val jobId = r.json("jobId").str
      val qid   = r.json("queryId").str
      val end   = System.nanoTime() + 5000L * 1000000
      def job   = Raw.get(a.port, s"/v1/jobs/$jobId", AuthH).json
      while job("state").str != "failed" && System.nanoTime() < end do Thread.sleep(10)
      assert(job("stage").str == "timed_out")
      gate.countDown()
      while (eng.calls.get < 1 || a.pools.jobs.getActiveCount > 0) && System.nanoTime() < end do
        Thread.sleep(5)
      assert(job("state").str == "failed")
      assert(Raw.get(a.port, s"/v1/explain/$qid", AuthH).status == 404)
      assert(Raw.get(a.port, s"/v1/jobs/$jobId/result", AuthH).code == "job_failed")
    }
  }

  test("regression SVC-P10-D3: stores smaller than the in-flight jobs are refused") {
    // SVC-P10-D3 (fixed in Phase 10 repair): a job or query store that cannot hold every job that
    // can be in flight (jobThreads + jobQueueCapacity) is a configuration error, never accepted.
    val base = settings.copy(jobThreads = 1, jobQueueCapacity = 1)
    for bad <- List(
        base.copy(maxStoredJobs = 1, maxStoredQueries = 2),
        base.copy(maxStoredJobs = 2, maxStoredQueries = 1),
        settings.copy(maxStoredJobs = settings.jobThreads + settings.jobQueueCapacity - 1)
      )
    do
      assert(bad.errors.exists(e => e.contains("maxStored")), s"accepted: ${bad.errors}")
      assert(ServiceSettings.fromEnv(ServiceSettings.toEnv(bad).get).isLeft)
    assert(base.copy(maxStoredJobs = 2, maxStoredQueries = 2).errors.isEmpty)
  }

  test("regression SVC-P10-D3: with the smallest valid job store a sync waiter never gets 500") {
    // SVC-P10-D3 (fixed): the job store never evicts a queued or running job. When it is full of
    // them a new query is shed with 503 overloaded, and the waiting sync request gets its answer.
    val s =
      settings.copy(jobThreads = 1, jobQueueCapacity = 1, maxStoredJobs = 2, maxStoredQueries = 2)
    assert(s.errors.isEmpty, s.errors)
    val gate               = CountDownLatch(1)
    val eng                = StubEngine((_, id) => Answers.answered(id), gate = Some(gate))
    val pool               = Executors.newSingleThreadExecutor()
    given ExecutionContext = ExecutionContext.fromExecutor(pool)
    try
      withApp(eng, s) { a =>
        val sync = Future(Raw.query(a.port, q("sync, running")))
        val end  = System.nanoTime() + 5000L * 1000000
        while eng.started.get < 1 && System.nanoTime() < end do Thread.sleep(5)
        assert(eng.started.get == 1)
        // the second job is queued: both store slots now hold unfinished jobs
        val queued = Raw.query(a.port, q("async, queued", "async"))
        assert(queued.status == 202, queued.body)
        // a third submission is shed, and evicts nothing
        val shed = Raw.query(a.port, q("async, shed", "async"))
        assert(shed.status == 503 && shed.code == "overloaded", shed.body)
        assert(shed.header("retry-after").nonEmpty)
        gate.countDown()
        val r = Await.result(sync, 10.seconds)
        assert(r.status == 200, s"${r.status} ${r.body}")
        assert(r.json("answer")("presentedClaims").num == 1)
        // the queued job also completes and keeps its record
        val jobId = queued.json("jobId").str
        def state = Raw.get(a.port, s"/v1/jobs/$jobId", AuthH).json("state").str
        while state != "succeeded" && System.nanoTime() < end + 5000L * 1000000 do Thread.sleep(10)
        assert(state == "succeeded")
        assert(Raw.get(a.port, s"/v1/jobs/$jobId/result", AuthH).status == 200)
        // once jobs are finished the store has room again
        assert(Raw.query(a.port, q("after")).status == 200)
      }
    finally
      gate.countDown()
      pool.shutdownNow()
      pool.awaitTermination(5, TimeUnit.SECONDS)
  }
