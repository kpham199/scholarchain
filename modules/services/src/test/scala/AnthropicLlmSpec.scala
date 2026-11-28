package scholarchain.services

import java.net.URI
import org.scalatest.funsuite.AnyFunSuite
import scholarchain.core.GenerationProvider
import scholarchain.rag.{LlmFailure, LlmResponse}
import scholarchain.services.P13b.*

/** Phase 13b: the Anthropic generation adapter against a loopback FAKE provider ([[FakeProvider]]).
  * No real provider, no real key: the keys are DUMMY values from [[P13b]].
  */
class AnthropicLlmSpec extends AnyFunSuite:
  private def llm(
      p: FakeProvider,
      retries: Int = 2,
      caps: scholarchain.core.SpendCaps = P13b.caps(),
      env: String => Option[String] = P13b.env
  ): AnthropicLlm =
    AnthropicLlm(
      modelSettings(p.endpoint, maxRetries = retries, caps = caps),
      env,
      GenerationBudget(caps),
      1,
      _ => ()
    )

  private def fatal(r: Either[LlmFailure, LlmResponse]): String = r match
    case Left(LlmFailure.Fatal(m)) => m
    case other                     => fail(s"expected Fatal, got $other")

  test("request shape: instructions only in system, data only in the one user message") {
    FakeProvider.using { p =>
      val (c, b) = ok("""{"a":1}""")
      p.push(c, b)
      val r = llm(p).complete(request(data = """{"question":"Q?"}""", instructions = "SYS"))
      assert(r == Right(LlmResponse("""{"a":1}""", Some(11), Some(7))))
      val s = p.messages.head
      val j = ujson.read(s.body)
      assert(j("model").str == GenModel)
      assert(j("system").str == "SYS")
      assert(j("messages").arr.size == 1)
      assert(j("messages")(0)("role").str == "user")
      assert(j("messages")(0)("content").str == """{"question":"Q?"}""")
      assert(j("max_tokens").num == 100)
      assert(s.headers("x-api-key") == List(DummyGenKey))
      assert(s.headers("anthropic-version") == List(AnthropicLlm.ApiVersion))
    }
  }

  test("the key is read at call time from the NAMED variable; missing means Fatal, no request") {
    FakeProvider.using { p =>
      var key: Option[String] = None
      val a                   = llm(p, env = n => if n == "EXAMPLE_GEN_KEY" then key else None)
      assert(fatal(a.complete(request())).contains("EXAMPLE_GEN_KEY"))
      assert(a.preflight().isLeft)
      assert(p.messages.isEmpty)
      key = Some("dummy-rotated-key-not-a-secret")
      val (c, b) = ok("{}")
      p.push(c, b)
      assert(a.complete(request()).isRight)
      assert(p.messages.head.headers("x-api-key") == List("dummy-rotated-key-not-a-secret"))
      assert(a.preflight() == Right(()))
    }
  }

  test("the key never appears in a failure, a log line or toString") {
    FakeProvider.using { p =>
      val logs = scala.collection.mutable.ListBuffer.empty[String]
      p.push(401, s"""{"error":{"type":"authentication_error","message":"bad $DummyGenKey"}}""")
      val a = AnthropicLlm(
        modelSettings(p.endpoint),
        P13b.env,
        GenerationBudget(P13b.caps()),
        1,
        _ => (),
        () => 0.0,
        logs += _
      )
      val m = fatal(a.complete(request()))
      assert(m.contains("401") && m.contains("authentication_error"))
      assert(!m.contains(DummyGenKey) && !m.contains("bad"))
      assert(!a.toString.contains(DummyGenKey) && a.toString.contains("EXAMPLE_GEN_KEY"))
      assert(logs.nonEmpty && logs.forall(!_.contains(DummyGenKey)))
    }
  }

  test("retryable statuses are retried up to models.maxRetries, then returned FATAL") {
    FakeProvider.using { p =>
      val (c, b) = ok("{}")
      p.push(529, """{"error":{"type":"overloaded_error"}}""")
      p.push(c, b)
      assert(llm(p).complete(request()).isRight)
      assert(p.messages.size == 2)
    }
    FakeProvider.using { p =>
      (1 to 5).foreach(_ => p.push(503, "{}"))
      val m = fatal(llm(p, retries = 2).complete(request()))
      assert(m.contains("after 3 attempts"))
      assert(p.messages.size == 3)
    }
    FakeProvider.using { p =>
      p.push(400, """{"error":{"type":"invalid_request_error"}}""")
      p.push(200, "{}")
      fatal(llm(p).complete(request()))
      assert(p.messages.size == 1) // 400 is never retried
    }
  }

  test("redirects are never followed (the key header must not travel)") {
    FakeProvider.using { other =>
      FakeProvider.using { p =>
        p.push(307, "{}", "Location" -> other.endpoint.toString)
        val m = fatal(llm(p).complete(request()))
        assert(m.contains("307"))
        assert(other.seen.isEmpty)
      }
    }
  }

  test("the response body is read only up to its bound") {
    FakeProvider.using { p =>
      val huge = "x" * (AnthropicLlm.maxResponseBytes(100) + 10)
      p.push(200, s"""{"content":[{"type":"text","text":"$huge"}]}""")
      assert(
        fatal(llm(p).complete(request(maxOut = 100))).startsWith(AnthropicLlm.ResponseTooLarge)
      )
      assert(p.messages.size == 1)
    }
  }

  test("F1: a body dripped slower than the deadline times out (bounded total exchange)") {
    // FAKE loopback server: sends status and headers at once, then ONE body byte every 200 ms;
    // the whole body would take about 16 s, the deadline is 400 ms
    val body   = ok("{}")._2.getBytes(java.nio.charset.StandardCharsets.UTF_8)
    val server = java.net.ServerSocket(0, 4, java.net.InetAddress.getLoopbackAddress)
    val stop   = java.util.concurrent.atomic.AtomicBoolean(false)
    val served = java.util.concurrent.atomic.AtomicInteger(0)
    // counted down by the accept thread AFTER it increments `served`, so the count is read only
    // once the accept is known to have happened (no race with the accept thread on a busy host)
    val accepted = java.util.concurrent.CountDownLatch(1)
    val thread   = Thread(() =>
      try
        while !stop.get() do
          val s = server.accept()
          served.incrementAndGet()
          accepted.countDown()
          Thread(() =>
            try
              val in  = s.getInputStream
              val hdr = StringBuilder()
              while !hdr.endsWith("\r\n\r\n") do
                val c = in.read()
                if c < 0 then throw java.io.EOFException("request ended")
                hdr.append(c.toChar)
              val len = "(?i)content-length:\\s*(\\d+)".r
                .findFirstMatchIn(hdr.toString)
                .fold(0)(_.group(1).toInt)
              in.readNBytes(len)
              val out = s.getOutputStream
              out.write(
                ("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\n" +
                  s"Content-Length: ${body.length}\r\n\r\n").getBytes("US-ASCII")
              )
              out.flush()
              var i = 0
              while i < body.length && !stop.get() do
                Thread.sleep(200)
                out.write(body(i).toInt)
                out.flush()
                i += 1
            catch case scala.util.control.NonFatal(_) => ()
            finally s.close()
          ).start()
      catch case scala.util.control.NonFatal(_) => ()
    )
    thread.setDaemon(true)
    thread.start()
    try
      val endpoint = URI.create(s"http://127.0.0.1:${server.getLocalPort}/v1/messages")
      val caps     = P13b.caps()
      val budget   = GenerationBudget(caps)
      val a        = AnthropicLlm(
        modelSettings(endpoint, maxRetries = 0, caps = caps, timeoutMs = 400),
        P13b.env,
        budget,
        1,
        _ => ()
      )
      val t0      = System.nanoTime()
      val r       = a.complete(request())
      val elapsed = (System.nanoTime() - t0) / 1000000L
      val m       = fatal(r)
      assert(m.contains("timed out after 400 ms"), m)
      assert(!m.contains(DummyGenKey))
      assert(elapsed < 4000L, s"took $elapsed ms")
      assert(
        accepted.await(5, java.util.concurrent.TimeUnit.SECONDS),
        "the fake server never saw a connection"
      )
      // exactly one connection: maxRetries = 0, so no second attempt arrived
      assert(served.get() == 1, s"served ${served.get()} connections")
      // the attempt stays charged: one call reserved, the token reservation not refunded
      assert(budget.calls == 1 && budget.outputTokens == 100)
    finally
      stop.set(true)
      server.close()
  }

  test("malformed or truncated output is refused") {
    FakeProvider.using { p =>
      p.push(200, "not json")
      p.push(200, """{"content":[]}""")
      p.push(
        200,
        """{"content":[{"type":"text","text":"{"}],"stop_reason":"max_tokens"}"""
      )
      p.push(200, """{"content":[{"type":"text","text":"{}"}],"usage":{"input_tokens":-1}}""")
      val a = llm(p)
      (1 to 4).foreach(_ => assert(fatal(a.complete(request())).contains("rejected")))
    }
  }

  test("model ID comes from config: another model is refused, a non-Haiku config is refused") {
    FakeProvider.using { p =>
      fatal(llm(p).complete(request(model = "some-other-model")))
      assert(p.messages.isEmpty)
      intercept[IllegalArgumentException](
        AnthropicLlm(
          modelSettings(p.endpoint, model = "example-large-model"),
          P13b.env,
          GenerationBudget(P13b.caps()),
          1
        )
      )
    }
  }

  test("call cap: checked before every HTTP attempt; nothing is sent past it") {
    FakeProvider.using { p =>
      val a = llm(p, caps = P13b.caps(calls = 2))
      (1 to 2).foreach { _ =>
        val (c, b) = ok("{}")
        p.push(c, b)
        assert(a.complete(request()).isRight)
      }
      assert(fatal(a.complete(request())) == AnthropicLlm.CapReached)
      assert(a.preflight() == Left(AnthropicLlm.CapReached))
      assert(p.messages.size == 2)
    }
    FakeProvider.using { p =>
      // a retry that would pass the call cap is not sent either
      val a = llm(p, retries = 3, caps = P13b.caps(calls = 2))
      (1 to 4).foreach(_ => p.push(503, "{}"))
      fatal(a.complete(request()))
      assert(p.messages.size == 2)
    }
  }

  test("token caps: estimate reserved before, provider usage charged after (soft by one call)") {
    FakeProvider.using { p =>
      val caps = P13b.caps(in = 100L, out = 1000L)
      val b    = GenerationBudget(caps)
      val a    = AnthropicLlm(modelSettings(p.endpoint, caps = caps), P13b.env, b, 1, _ => ())
      // estimate of 300 bytes is 100 tokens: fits exactly
      val (c1, b1) = ok("{}", in = 150, out = 9)
      p.push(c1, b1)
      assert(a.complete(request(data = "d" * 282, instructions = "s" * 18, maxOut = 50)).isRight)
      // the provider-reported usage replaces the estimate, leaving the budget above its cap
      assert(b.inputTokens == 150 && b.outputTokens == 9 && b.calls == 1)
      assert(fatal(a.complete(request())) == AnthropicLlm.CapReached)
      assert(p.messages.size == 1)
    }
    FakeProvider.using { p =>
      val caps = P13b.caps(in = 10L)
      val a    = llm(p, caps = caps)
      // estimate over the cap: refused before any request
      assert(fatal(a.complete(request(data = "d" * 300))) == AnthropicLlm.CapReached)
      assert(p.messages.isEmpty)
    }
  }

  test("Bedrock fails closed with no network; the provider switch picks the adapter") {
    FakeProvider.using { p =>
      val b = Llms.fromSettings(
        modelSettings(p.endpoint, provider = GenerationProvider.Bedrock),
        P13b.env,
        GenerationBudget(P13b.caps()),
        1
      )
      assert(b.isInstanceOf[FailClosedLlm])
      assert(fatal(b.complete(request())) == FailClosedLlm.Message)
      assert(b.preflight().isLeft)
      assert(p.seen.isEmpty)
      val a =
        Llms.fromSettings(modelSettings(p.endpoint), P13b.env, GenerationBudget(P13b.caps()), 1)
      assert(a.isInstanceOf[AnthropicLlm])
    }
  }

  test("endpoint allowlist: https api.anthropic.com or loopback only, no credentials in the URL") {
    def ok(u: String) = AnthropicLlm.allowedEndpoint(URI.create(u))
    assert(ok("https://api.anthropic.com/v1/messages"))
    assert(ok("http://127.0.0.1:9/v1/messages") && ok("https://localhost/v1/messages"))
    assert(ok("http://[::1]:9/v1/messages"))
    assert(!ok("http://api.anthropic.com/v1/messages"))
    assert(!ok("https://api.anthropic.com.evil.example/v1/messages"))
    assert(!ok("https://evil.example/v1/messages"))
    assert(!ok("https://user:pw@api.anthropic.com/v1/messages"))
    assert(!ok("https://api.anthropic.com/v1/messages?key=x"))
    intercept[IllegalArgumentException](
      AnthropicLlm(
        modelSettings(URI.create("https://evil.example/v1/messages")),
        P13b.env,
        GenerationBudget(P13b.caps()),
        1
      )
    )
  }
