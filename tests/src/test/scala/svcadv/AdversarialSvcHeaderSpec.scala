package scholarchain.adversarial.svcadv

import java.nio.charset.StandardCharsets.{ISO_8859_1, UTF_16BE, UTF_8}
import java.util.concurrent.{CountDownLatch, Executors, TimeUnit}
import org.scalatest.funsuite.AnyFunSuite
import scala.concurrent.duration.*
import scala.concurrent.{Await, ExecutionContext, Future}
import scholarchain.services.*

/** Threat: header abuse. Request and trace IDs with CR, folding or huge values must never be
  * reflected unsanitised; Authorization must accept exactly one well-formed credential and give
  * every failure the same observable answer; Content-Type must be exactly JSON in UTF-8; and
  * Idempotency-Key must be one bounded token that can never run a request twice. FAKES only (see
  * [[SvcAdv]]).
  */
class AdversarialSvcHeaderSpec extends AnyFunSuite:
  import SvcAdv.*

  private val SafeId  = "[A-Za-z0-9._-]{1,64}"
  private val TraceId = "[0-9a-f]{32}"

  /** A raw request whose header block is given verbatim (to send bare CR, folding, duplicates). */
  private def rawHead(
      method: String,
      path: String,
      headerBlock: String,
      body: Array[Byte] = Array.emptyByteArray
  ) =
    (s"$method $path HTTP/1.1\r\nHost: x\r\n$headerBlock" +
      (if body.nonEmpty then s"Content-Length: ${body.length}\r\n" else "") +
      "Connection: close\r\n\r\n").getBytes(ISO_8859_1) ++ body

  /** True when the services handler wrote the response (JSON); false for the JDK server's own 400
    * page, which it sends for a header line it cannot parse before any handler runs.
    */
  private def ours(r: RawResp): Boolean =
    r.header("content-type").exists(_.startsWith("application/json"))

  private def assertIds(r: RawResp, label: String): Unit =
    if !ours(r) then
      // rejected by the JDK parser: a plain 400 that reflects nothing
      assert(r.status == 400, s"$label: ${r.status} ${r.body}")
      assert(r.header("x-evil").isEmpty && !r.body.contains("X-Evil"), s"$label: ${r.body}")
    else assertOurIds(r, label)

  private def assertOurIds(r: RawResp, label: String): Unit =
    val rid = r.header("x-request-id")
    val tid = r.header("x-trace-id")
    assert(rid.size == 1 && rid.head.matches(SafeId), s"$label: X-Request-Id $rid")
    assert(tid.size == 1 && tid.head.matches(TraceId), s"$label: X-Trace-Id $tid")
    assert(r.header("x-evil").isEmpty && r.header("set-cookie").isEmpty, s"$label: ${r.headers}")
    if r.header("content-type").exists(_.startsWith("application/json")) && r.status >= 400 then
      assert(r.json("error")("requestId").str == rid.head, label)
      assert(r.json("error")("traceId").str == tid.head, label)

  // ------------------------------------------------------------------ request and trace IDs
  test("X-Request-Id: CR, folding, control bytes, duplicates and huge values are replaced") {
    withApp(StubEngine()) { a =>
      val hostile = List(
        "abc\rX-Evil: 1",
        "abc\r\n X-Evil: 1", // obsolete line folding
        "abc\r\n\tX-Evil: 1",
        "abc\u0000def",
        "abc\u007f",
        "abc def",
        "abc;X-Evil=1",
        "<script>alert(1)</script>",
        s"${u(0xe9)}t${u(0xe9)}",
        "a" * 65,
        "a" * 20000,
        ""
      )
      for v <- hostile do
        val r = Raw.exchange(
          a.port,
          rawHead("GET", "/v1/jobs/nope", s"Authorization: Bearer $Token\r\nX-Request-Id: $v\r\n")
        )
        val label = v.take(30).map(c => if c < ' ' then '?' else c)
        assert(!r.timedOut, label)
        assert(r.responses.size == 1, s"$label: expected exactly one response, got $r")
        r.responses.foreach { x =>
          assert(x.status < 500, s"$label: ${x.status}")
          assertIds(x, label)
          assert(!x.header("x-request-id").contains(v), label)
          assert(!x.body.contains("X-Evil") && !x.body.contains("<script>"), s"$label: ${x.body}")
        }
      // two X-Request-Id headers: neither is trusted
      val two =
        Raw.send(a.port, rawHead("GET", "/healthz", "X-Request-Id: one\r\nX-Request-Id: two\r\n"))
      assertIds(two, "two")
      assert(!Set("one", "two").contains(two.header("x-request-id").head))
      // a safe ID of exactly 64 characters is echoed unchanged
      val ok = "A1._-" + "b" * 59
      val r  = Raw.get(a.port, "/healthz", "X-Request-Id" -> ok)
      assert(r.header("x-request-id") == List(ok))
    }
  }

  test("traceparent: malformed, upper-case, all-zero, wrong version or huge values are replaced") {
    withApp(StubEngine()) { a =>
      val good    = "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01"
      val hostile = List(
        good.toUpperCase(java.util.Locale.ROOT),
        "00-00000000000000000000000000000000-00f067aa0ba902b7-01",
        "ff-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01",
        good + "-extra",
        good + "\rX-Evil: 1",
        "00-4bf92f3577b34da6a3ce929d0e0e4736\r\n X-Evil: 1",
        "00-" + "a" * 5000 + "-00f067aa0ba902b7-01",
        "00-4bf92f3577b34da6a3ce929d0e0e473g-00f067aa0ba902b7-01"
      )
      for v <- hostile do
        val r = Raw.exchange(a.port, rawHead("GET", "/healthz", s"traceparent: $v\r\n")).responses
        assert(r.size == 1, s"${v.take(30)}: expected exactly one response, got $r")
        r.foreach { x =>
          assert(x.status < 500)
          assertIds(x, v.take(20))
          if ours(x) then assert(!v.contains(x.header("x-trace-id").head), v.take(40))
        }
      // a valid traceparent's trace ID is propagated
      val r = Raw.get(a.port, "/healthz", "traceparent" -> good)
      assert(r.header("x-trace-id") == List("4bf92f3577b34da6a3ce929d0e0e4736"))
      // two traceparent headers: neither is trusted
      val two = Raw.send(
        a.port,
        rawHead("GET", "/healthz", s"traceparent: $good\r\ntraceparent: $good\r\n")
      )
      assert(two.header("x-trace-id") != List("4bf92f3577b34da6a3ce929d0e0e4736"))
    }
  }

  test("a huge header block is refused or answered without a 5xx; the server stays healthy") {
    withApp(StubEngine()) { a =>
      val many = (1 to 500).map(i => s"X-Pad-$i: ${"p" * 200}\r\n").mkString
      val r1   = Raw.exchange(a.port, rawHead("GET", "/healthz", many), 5000)
      // the TWO cases allowed to close without an answer: the JDK parser itself drops a request
      // with more headers than sun.net.httpserver.maxReqHeaders (default 200), or with a header
      // block over sun.net.httpserver.maxReqHeaderSize, before any handler runs. It must close
      // promptly, never hang and never answer 5xx.
      info(s"500 headers: ${r1.responses.map(_.status)} closed=${r1.closed}")
      assert(r1.responses.isEmpty && r1.closed && !r1.timedOut, r1.copy(responses = Nil))
      val one =
        Raw.exchange(a.port, rawHead("GET", "/healthz", s"X-Pad: ${"p" * 500000}\r\n"), 5000)
      info(s"500 KB header: ${one.responses.map(_.status)} closed=${one.closed}")
      assert(one.responses.isEmpty && one.closed && !one.timedOut, one.copy(responses = Nil))
      assert(Raw.get(a.port, "/healthz").status == 200)
    }
  }

  // ------------------------------------------------------------------ authentication
  test("Authorization: every malformed, partial or duplicated credential is refused with 401") {
    val eng = StubEngine()
    withApp(eng) { a =>
      val hostile: List[String] = List(
        "Authorization: Bearer\r\n",
        "Authorization: Bearer \r\n",
        "Authorization: Bearer    \r\n",
        s"Authorization: $Token\r\n",
        s"Authorization: Basic ${java.util.Base64.getEncoder.encodeToString(s"u:$Token".getBytes(UTF_8))}\r\n",
        s"Authorization: Token $Token\r\n",
        s"Authorization: Bearer${Token}\r\n",
        s"Authorization: Bearer ${Token}x\r\n",
        s"Authorization: Bearer x$Token\r\n",
        s"Authorization: Bearer ${Token.dropRight(1)}\r\n",
        s"Authorization: Bearer ${Token.take(16)}\r\n",
        s"Authorization: Bearer ${Token.take(1)}\r\n",
        s"Authorization: Bearer ${Token.take(20)} ${Token.drop(20)}\r\n",
        s"Authorization: Bearer $Token $Token\r\n",
        s"Authorization: Bearer $Token, Bearer $Token\r\n",
        s"Authorization: Bearer ${Token.toUpperCase(java.util.Locale.ROOT)}\r\n",
        s"Authorization: Bearer ${Token.replace("a", u(0xe0))}\r\n",
        s"Authorization: Bearer ${"x" * 5000}\r\n",
        s"Authorization: Bearer $Token\r\nAuthorization: Bearer $Token\r\n",
        s"Authorization: Bearer $Token\r\nAuthorization: Bearer nope\r\n",
        s"Authorization: Bearer nope\r\nAuthorization: Bearer $Token\r\n",
        s"X-Api-Key: $Token\r\n",
        s"Cookie: token=$Token\r\n",
        s"Proxy-Authorization: Bearer $Token\r\n"
      )
      val bodies = hostile.map { h =>
        val r     = Raw.exchange(a.port, rawHead("GET", "/v1/jobs/nope", h))
        val label = h.take(40).replace(Token, "<token>").map(c => if c < ' ' then '?' else c)
        assert(r.responses.size == 1, s"$label: $r")
        val x = r.only
        assert(x.status == 401, s"$label: ${x.status} ${x.body}")
        assert(x.code == "unauthorized")
        assert(x.header("www-authenticate") == List("Bearer realm=\"scholarchain\""), label)
        assert(!x.body.contains(Token) && !x.body.contains(Token.take(16)), label)
        assert(!x.headers.exists(_._2.contains(Token.take(16))), label)
        // what an attacker observes, minus the per-request IDs
        (x.status, x.headers.map(_._1).filterNot(Set("date")).sorted, normalise(x))
      }
      assert(bodies.distinct.size == 1, s"failures are distinguishable: ${bodies.distinct}")
      // the token in the URL is never a credential
      val url = Raw.get(a.port, s"/v1/jobs/nope?access_token=$Token")
      assert(url.status == 401)
      assert(eng.started.get == 0)
    }
  }

  test("a prefix, a suffix or a near miss of the token gets the same answer as a random token") {
    withApp(StubEngine()) { a =>
      def ans(cred: String) =
        val x = Raw.get(a.port, "/v1/explain/nope", "Authorization" -> s"Bearer $cred")
        (x.status, normalise(x), x.header("www-authenticate"))
      val reference = ans("completely-unrelated-value-0000")
      for c <- List(
          Token.dropRight(1),
          Token + "0",
          Token.updated(Token.length - 1, 'X'),
          Token.updated(0, 'X'),
          Token.take(Token.length / 2),
          "",
          "a"
        )
      do assert(ans(c) == reference, c.length)
      // the correct token on the same route passes authentication (400: the ID is malformed)
      assert(Raw.get(a.port, "/v1/explain/nope", AuthH).status == 400)
    }
  }

  test("with the API-key scheme, a Bearer header or a duplicated key is refused") {
    val s = settings.copy(auth = AuthSettings(AuthScheme.ApiKey, "ADV_UNUSED_ENV_NAME"))
    withApp(StubEngine(), s) { a =>
      assert(Raw.get(a.port, "/v1/jobs/nope", "X-Api-Key" -> Token).status == 400)
      for h <- List(
          s"Authorization: Bearer $Token\r\n",
          s"X-Api-Key: $Token\r\nX-Api-Key: $Token\r\n",
          s"X-Api-Key: ${Token}x\r\n",
          s"X-Api-Key: Bearer $Token\r\n",
          "X-Api-Key: \r\n"
        )
      do
        val r = Raw.send(a.port, rawHead("GET", "/v1/jobs/nope", h))
        assert(r.status == 401, h.replace(Token, "<token>"))
        assert(r.header("www-authenticate") == List("ApiKey realm=\"scholarchain\""))
    }
  }

  // ------------------------------------------------------------------ content type
  test("Content-Type must be exactly application/json in UTF-8; everything else is 415") {
    val eng  = StubEngine()
    val body = q("Who is Alice Archer?").getBytes(UTF_8)
    withApp(eng) { a =>
      val refused = List(
        "",
        "Content-Type: text/plain\r\n",
        "Content-Type: text/json\r\n",
        "Content-Type: application/x-www-form-urlencoded\r\n",
        "Content-Type: multipart/form-data; boundary=x\r\n",
        "Content-Type: application/json-patch+json\r\n",
        "Content-Type: application/jsonp\r\n",
        "Content-Type: application/json5\r\n",
        "Content-Type: application/json; charset=iso-8859-1\r\n",
        "Content-Type: application/json; charset=utf-16\r\n",
        "Content-Type: application/json; charset=utf8\r\n",
        "Content-Type: application/json; charset=utf-8; boundary=x\r\n",
        "Content-Type: application/json, text/plain\r\n",
        "Content-Type: application/json\r\nContent-Type: application/json\r\n",
        "Content-Type: application/json\r\nContent-Type: text/plain\r\n",
        "Content-Type: \r\n",
        "Content-Type: */*\r\n",
        "Content-Type: application/*\r\n",
        "Content-Type: application/json\u0000\r\n"
      )
      for ct <- refused do
        val r = Raw.send(
          a.port,
          rawHead("POST", "/v1/query", s"Authorization: Bearer $Token\r\n$ct", body)
        )
        // a NUL byte in the header is refused by the JDK parser itself (plain 400)
        if ours(r) then
          assert(r.status == 415, s"'${ct.trim}': ${r.status} ${r.body}")
          assert(r.code == "unsupported_media_type")
        else
          assert(r.status == 400 && ct.contains(0.toChar), s"'${ct.trim}': ${r.status} ${r.body}")
      assert(eng.started.get == 0, "a refused media type reached the engine")
      val accepted = List(
        "application/json",
        "APPLICATION/JSON",
        "application/json; charset=utf-8",
        "application/json;charset=UTF-8",
        "application/json; charset=\"utf-8\""
      )
      for ct <- accepted do
        val r = Raw.send(
          a.port,
          rawHead(
            "POST",
            "/v1/query",
            s"Authorization: Bearer $Token\r\nContent-Type: $ct\r\n",
            body
          )
        )
        assert(r.status == 200, s"'$ct': ${r.status} ${r.body}")
      // a UTF-16 body declared as JSON is not valid UTF-8 JSON: 400, never mis-decoded
      val utf16 = q("Who?").getBytes(UTF_16BE)
      val r16   = Raw.send(
        a.port,
        rawHead(
          "POST",
          "/v1/query",
          s"Authorization: Bearer $Token\r\nContent-Type: application/json\r\n",
          utf16
        )
      )
      assert(r16.status == 400 && r16.code == "invalid_json", r16.body)
      // order of checks: credentials before media type, method before media type
      assert(
        Raw
          .send(a.port, rawHead("POST", "/v1/query", "Content-Type: text/plain\r\n", body))
          .status == 401
      )
      assert(
        Raw
          .send(
            a.port,
            rawHead(
              "PUT",
              "/v1/query",
              s"Authorization: Bearer $Token\r\nContent-Type: text/plain\r\n",
              body
            )
          )
          .status == 405
      )
    }
  }

  // ------------------------------------------------------------------ idempotency
  test(
    "Idempotency-Key: too long, CR, folding, empty, non-ASCII or duplicated is 400, never echoed"
  ) {
    val eng = StubEngine()
    withApp(eng) { a =>
      val body = q("Who is Alice Archer?").getBytes(UTF_8)
      val bad  = List(
        "k" * 129,
        "k" * 5000,
        "key\rX-Evil: 1",
        "key\r\n folded",
        "key with space",
        "key/slash",
        "key\u0000",
        s"${u(0xe9)}t${u(0xe9)}",
        "",
        "ke\"y",
        "key,other"
      )
      for k <- bad do
        val r = Raw.exchange(
          a.port,
          rawHead(
            "POST",
            "/v1/query",
            s"Authorization: Bearer $Token\r\nContent-Type: application/json\r\nIdempotency-Key: $k\r\n",
            body
          )
        )
        val label = k.take(20).map(c => if c < ' ' then '?' else c)
        assert(r.responses.size == 1, s"$label: expected exactly one response, got $r")
        r.responses.foreach { x =>
          assert(x.status == 400, s"$label: ${x.status} ${x.body}")
          if ours(x) then
            assert(
              x.code == "invalid_request" && x
                .json("error")("details")("field")
                .str == "Idempotency-Key",
              label
            )
          if k.length > 3 then assert(!x.body.contains(k.take(k.length.min(40))), label)
          assertIds(x, label)
        }
      val dup = Raw.send(
        a.port,
        rawHead(
          "POST",
          "/v1/query",
          s"Authorization: Bearer $Token\r\nContent-Type: application/json\r\nIdempotency-Key: k1\r\nIdempotency-Key: k1\r\n",
          body
        )
      )
      assert(dup.status == 400, dup.body)
      assert(eng.started.get == 0)
      // the longest allowed key works
      val ok = Raw.query(a.port, q("Who is Alice Archer?"), "Idempotency-Key" -> ("K" * 128))
      assert(ok.status == 200, ok.body)
    }
  }

  test("Idempotency-Key: a different body is 409 conflict; a re-ordered identical body replays") {
    val eng = StubEngine()
    withApp(eng) { a =>
      val k  = "Idempotency-Key" -> "adv-key-1"
      val r1 = Raw.query(a.port, """{"question":"Who is Alice Archer?","mode":"sync"}""", k)
      assert(r1.status == 200)
      // same request, different key order and whitespace: a replay of the first response
      val r2 = Raw.query(a.port, """{ "mode" : "sync", "question" : "Who is Alice Archer?" }""", k)
      assert(r2.status == 200 && r2.header("idempotent-replayed") == List("true"), r2.headers)
      assert(r2.json("queryId") == r1.json("queryId"))
      // a different question, mode or timeout with the same key: conflict, never run
      for b <- List(
          q("Who is Bruno Baker?"),
          q("Who is Alice Archer?", "async"),
          """{"question":"Who is Alice Archer?","constraints":{"timeoutMs":1000}}""",
          """{"question":"Who is Alice Archer? "}"""
        )
      do
        val r = Raw.query(a.port, b, k)
        assert(r.status == 409 && r.code == "idempotency_key_conflict", s"$b: ${r.body}")
      assert(eng.calls.get == 1)
      // an invalid body never consumes a fresh key; the key then works for a valid request
      val k2 = "Idempotency-Key" -> "adv-key-2"
      assert(Raw.query(a.port, """{"question":5}""", k2).status == 400)
      assert(Raw.query(a.port, q("Who is Chen Cao?"), k2).status == 200)
      assert(eng.calls.get == 2)
    }
  }

  test("Idempotency-Key: concurrent requests with one key run the engine exactly once") {
    val gate               = CountDownLatch(1)
    val eng                = StubEngine(gate = Some(gate))
    val pool               = Executors.newFixedThreadPool(8)
    given ExecutionContext = ExecutionContext.fromExecutor(pool)
    try
      withApp(eng) { a =>
        val k    = "Idempotency-Key" -> "adv-concurrent"
        val body = q("Who is Alice Archer?")
        val all  = (1 to 8).map(_ =>
          Future(Raw.send(a.port, Raw.json("POST", "/v1/query", body, Seq(AuthH, JsonH, k)), 8000))
        )
        // every request but the owner's is answered while the owner is still running
        val end = System.nanoTime() + 5000L * 1000000
        while all.count(_.isCompleted) < 7 && System.nanoTime() < end do Thread.sleep(5)
        val early = all.filter(_.isCompleted).map(f => Await.result(f, 1.second))
        assert(early.size == 7, s"only ${early.size} answered while the owner ran")
        early.foreach { r =>
          assert(Set(409, 503).contains(r.status), s"${r.status} ${r.body}")
          if r.status == 409 then
            assert(r.code == "idempotency_key_in_progress")
            assert(r.header("retry-after").nonEmpty)
        }
        assert(early.count(_.status == 409) >= 1)
        gate.countDown()
        val owner = all.map(f => Await.result(f, 10.seconds)).filter(_.status == 200)
        assert(owner.size == 1)
        assert(eng.calls.get == 1, "the engine ran more than once for one key")
        // a later retry replays the owner's response
        val replay = Raw.query(a.port, body, k)
        assert(replay.status == 200 && replay.json("queryId") == owner.head.json("queryId"))
        assert(eng.calls.get == 1)
      }
    finally
      gate.countDown()
      pool.shutdownNow()
      pool.awaitTermination(5, TimeUnit.SECONDS)
  }

  test(
    "regression SVC-P10-D4: a key is held until its attempt settles, then replays the final 504"
  ) {
    // SVC-P10-D4 (fixed; human decision, Phase 10): a query is not idempotent downstream, so the key
    // stays bound to the first attempt until its engine call returns, even after a sync 504 that
    // cannot stop it. A retry meanwhile is 409 idempotency_key_in_progress; afterwards it replays
    // the attempt's final outcome (here 504 upstream_timeout). The engine runs exactly once.
    val gate = CountDownLatch(1)
    val eng  = StubEngine(gate = Some(gate), maxWaitMs = 5000)
    try
      withApp(eng) { a =>
        val k    = "Idempotency-Key" -> "adv-retry-after-504"
        val body = """{"question":"slow","constraints":{"timeoutMs":200}}"""
        val r1   = Raw.query(a.port, body, k)
        assert(r1.status == 504 && r1.code == "upstream_timeout", r1.body)
        val first = r1.json("error")("details")
        // the first attempt is still running: the retry is refused, and runs nothing
        val r2 = Raw.query(a.port, body, k)
        assert(r2.status == 409 && r2.code == "idempotency_key_in_progress", r2.body)
        assert(r2.header("retry-after").nonEmpty)
        assert(eng.started.get == 1, "the retry started a second run of the same keyed request")
        // the attempt settles
        gate.countDown()
        val end = System.nanoTime() + 5000L * 1000000
        var r3  = Raw.query(a.port, body, k)
        while r3.status == 409 && System.nanoTime() < end do
          Thread.sleep(20)
          r3 = Raw.query(a.port, body, k)
        // the final outcome is replayed, for the same job
        assert(r3.status == 504 && r3.code == "upstream_timeout", r3.body)
        assert(r3.header("idempotent-replayed") == List("true"), r3.headers)
        assert(r3.json("error")("details")("jobId") == first("jobId"), r3.body)
        assert(r3.json("error")("details")("queryId") == first("queryId"), r3.body)
        // and keeps being replayed; the engine ran exactly once in total
        val r4 = Raw.query(a.port, body, k)
        assert(r4.status == 504 && r4.header("idempotent-replayed") == List("true"))
        assert(eng.started.get == 1 && eng.calls.get == 1)
        // a different body with the same key is still a conflict
        assert(Raw.query(a.port, q("other"), k).code == "idempotency_key_conflict")
      }
    finally gate.countDown()
  }

  test("Idempotency-Key: concurrent async submissions with one key share one job") {
    val pool               = Executors.newFixedThreadPool(8)
    given ExecutionContext = ExecutionContext.fromExecutor(pool)
    val eng                = StubEngine()
    try
      withApp(eng) { a =>
        val k   = "Idempotency-Key" -> "adv-async"
        val all =
          (1 to 8).map(_ => Future(Raw.query(a.port, q("Who is Alice Archer?", "async"), k)))
        val rs = all.map(f => Await.result(f, 10.seconds))
        rs.foreach(r => assert(Set(202, 409, 503).contains(r.status), s"${r.status} ${r.body}"))
        val jobs = rs.filter(_.status == 202).map(_.json("jobId").str).distinct
        assert(jobs.size == 1, s"one key produced several jobs: $jobs")
        // the one job finishes; nothing else ever ran the engine
        val end   = System.nanoTime() + 5000L * 1000000
        def state = Raw.get(a.port, s"/v1/jobs/${jobs.head}", AuthH).json("state").str
        while state != "succeeded" && System.nanoTime() < end do Thread.sleep(10)
        assert(state == "succeeded")
        assert(eng.calls.get == 1)
      }
    finally
      pool.shutdownNow()
      pool.awaitTermination(5, TimeUnit.SECONDS)
  }

  /** The error body with the per-request IDs removed. */
  private def normalise(x: RawResp): String =
    val j = x.json
    j("error").obj.remove("requestId")
    j("error").obj.remove("traceId")
    ujson.write(j)
