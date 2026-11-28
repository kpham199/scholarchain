package scholarchain.storage

import com.sun.net.httpserver.{HttpExchange, HttpServer}
import java.net.{InetAddress, InetSocketAddress, URI}
import java.nio.charset.StandardCharsets.UTF_8
import java.util.concurrent.{ConcurrentLinkedQueue, Executors, TimeUnit}
import java.util.concurrent.atomic.AtomicInteger
import org.scalatest.funsuite.AnyFunSuite
import scala.jdk.CollectionConverters.*
import scholarchain.core.*

/** Local Voyage AI fake on 127.0.0.1, port 0. `reply(n, body, auth)` gets the 1-based request
  * number, the request body and the Authorization header, and returns (status, body, sleepMs).
  */
final class VoyageFake(reply: (Int, String, String) => (Int, String, Long)) extends AutoCloseable:
  val requests                   = ConcurrentLinkedQueue[(String, String)]()
  private val n                  = AtomicInteger(0)
  private val pool               = Executors.newCachedThreadPool()
  private val server: HttpServer =
    HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress, 0), 0)
  server.createContext(
    "/v1/embeddings",
    (ex: HttpExchange) =>
      try
        val body = new String(ex.getRequestBody.readAllBytes(), UTF_8)
        val auth = Option(ex.getRequestHeaders.getFirst("Authorization")).getOrElse("")
        requests.add(auth -> body)
        val (code, out, sleep) = reply(n.incrementAndGet(), body, auth)
        if sleep > 0 then Thread.sleep(sleep)
        val bytes = out.getBytes(UTF_8)
        ex.getResponseHeaders.add("Content-Type", "application/json")
        ex.sendResponseHeaders(code, if bytes.isEmpty then -1 else bytes.length.toLong)
        if bytes.nonEmpty then ex.getResponseBody.write(bytes)
      catch case _: InterruptedException => ()
      finally ex.close()
  )
  server.setExecutor(pool)
  server.start()

  def count: Int    = requests.size
  def uri: URI      = URI.create(s"http://127.0.0.1:${server.getAddress.getPort}/v1/embeddings")
  def close(): Unit =
    server.stop(0)
    pool.shutdownNow()
    pool.awaitTermination(5, TimeUnit.SECONDS)

object VoyageFake:
  def body(
      vectors: Seq[Seq[Double]],
      indexes: Seq[Int],
      tokens: Option[Long] = Some(7L)
  ): String =
    ujson.write(
      ujson.Obj.from(
        List(
          "object" -> ujson.Str("list"),
          "data"   -> ujson.Arr.from(indexes.zip(vectors).map { (i, v) =>
            ujson.Obj(
              "object"    -> "embedding",
              "embedding" -> ujson.Arr.from(v.map(ujson.Num(_))),
              "index"     -> i
            )
          }),
          "model" -> ujson.Str("voyage-4-lite")
        ) ++ tokens.map(t => "usage" -> ujson.Obj("total_tokens" -> t.toDouble))
      )
    )

  /** A well-formed reply for the request body: vector i = (i+1, i+1, ...) of `dims` values. */
  def okFor(req: String, dims: Int, tokens: Option[Long] = Some(7L)): String =
    val n = ujson.read(req)("input").arr.size
    body((0 until n).map(i => Seq.fill(dims)((i + 1).toDouble)), 0 until n, tokens)

object VoyageTestSettings:
  val KeyVar = "VOYAGE_API_KEY"

  /** Canary key value: must never appear in any message, log or toString. */
  val Canary = "pa-CANARYcanaryCANARY0123456789abcdef"

  def apply(
      endpoint: URI,
      dims: Int = 4,
      maxRetries: Int = 2,
      timeoutMs: Int = 2000,
      provider: EmbeddingProvider = EmbeddingProvider.Voyage,
      maxEmbedTokens: Long = 1000000L
  ): ModelClientSettings =
    ModelClientSettings(
      provider,
      GenerationProvider.Anthropic,
      "voyage-4-lite",
      dims,
      "example-generation-model",
      if provider == EmbeddingProvider.Voyage then Some(endpoint) else None,
      Some(URI.create("http://127.0.0.1:1/v1/messages")),
      KeyVar,
      "ANTHROPIC_API_KEY",
      timeoutMs,
      maxRetries,
      SpendCaps(300, 1500000L, 300000L, maxEmbedTokens)
    )

  val env: String => Option[String] = Map(KeyVar -> Canary).get

/** VoyageEmbedder over a local fake: request shape, validation, error classes, bounded retries,
  * timeouts, missing key, redaction. No network beyond 127.0.0.1.
  */
class VoyageEmbedderSpec extends AnyFunSuite:
  import VoyageTestSettings.*

  private def withFake[A](reply: (Int, String, String) => (Int, String, Long))(
      f: VoyageFake => A
  ): A =
    val fake = VoyageFake(reply)
    try f(fake)
    finally fake.close()

  private final class Logs:
    val lines                = ConcurrentLinkedQueue[String]()
    def add(l: String): Unit = { lines.add(l); () }
    def all: List[String]    = lines.asScala.toList

  private def embedder(
      fake: VoyageFake,
      maxRetries: Int = 2,
      timeoutMs: Int = 2000,
      logs: Logs = Logs(),
      sleeper: RecordingSleeper = RecordingSleeper(),
      env: String => Option[String] = VoyageTestSettings.env,
      inputType: EmbedInputType = EmbedInputType.Document
  ) =
    VoyageEmbedder(
      VoyageTestSettings(fake.uri, maxRetries = maxRetries, timeoutMs = timeoutMs),
      inputType,
      env,
      baseBackoffMs = 10,
      sleeper = sleeper,
      jitter = () => 0.5,
      log = logs.add
    )

  private def fatal(r: Either[StoreFailure, ?]): String = r match
    case Left(StoreFailure.Fatal(m)) => m
    case other                       => fail(s"expected Fatal, got $other")

  private def noCanary(texts: String*): Unit =
    texts.foreach(t => assert(!t.contains(Canary) && !t.contains("CANARY"), t))

  test("happy path: request shape, Bearer header, vectors ordered by index, usage read") {
    withFake { (_, req, _) =>
      val n = ujson.read(req)("input").arr.size
      // reply out of order: index 1 first
      (200, VoyageFake.body(Seq(Seq(2, 2, 2, 2), Seq(1, 1, 1, 1)), Seq(1, 0), Some(11L)), 0L)
    } { fake =>
      val e = embedder(fake)
      val r = e.embedWithUsage(Seq("alpha", "beta")).fold(f => fail(f.toString), identity)
      assert(r.vectors == Seq(Vector(1f, 1f, 1f, 1f), Vector(2f, 2f, 2f, 2f)))
      assert(r.totalTokens.contains(11L))
      val (auth, body) = fake.requests.peek()
      assert(auth == s"Bearer $Canary")
      val j = ujson.read(body)
      assert(j("input").arr.map(_.str).toList == List("alpha", "beta"))
      assert(j("model").str == "voyage-4-lite")
      assert(j("input_type").str == "document")
      assert(j("output_dimension").num == 4)
      assert(e.modelId == "voyage-4-lite" && e.modelVersion == "voyage-4-lite" && e.dimensions == 4)
      assert(e.embed(Seq.empty) == Right(Seq.empty) && fake.count == 1, "empty input sends nothing")
    }
  }

  test("input_type query is sent for runtime retrieval") {
    withFake((_, req, _) => (200, VoyageFake.okFor(req, 4), 0L)) { fake =>
      assert(embedder(fake, inputType = EmbedInputType.Query).embed(Seq("q")).isRight)
      assert(ujson.read(fake.requests.peek()._2)("input_type").str == "query")
    }
  }

  test("a vector of the wrong length rejects the whole batch, without retry") {
    withFake((_, _, _) =>
      (200, VoyageFake.body(Seq(Seq(1, 1, 1, 1), Seq(1, 1, 1)), Seq(0, 1)), 0L)
    ) { fake =>
      val m = fatal(embedder(fake).embed(Seq("a", "b")))
      assert(m.contains("data[1].embedding has 3 values, configured 4"), m)
      assert(fake.count == 1)
    }
  }

  test("a count different from the input count is rejected") {
    withFake((_, _, _) => (200, VoyageFake.body(Seq(Seq(1, 1, 1, 1)), Seq(0)), 0L)) { fake =>
      assert(fatal(embedder(fake).embed(Seq("a", "b"))).contains("1 embeddings for 2 inputs"))
    }
  }

  test("duplicate, out-of-range, fractional and missing indexes are rejected") {
    val v            = Seq(Seq(1.0, 1, 1, 1), Seq(1.0, 1, 1, 1))
    val missingIndex = ujson.write(
      ujson.Obj(
        "data" -> ujson.Arr(
          ujson.Obj("embedding" -> ujson.Arr(1, 1, 1, 1), "index" -> 0),
          ujson.Obj("embedding" -> ujson.Arr(1, 1, 1, 1))
        )
      )
    )
    val cases = List(
      VoyageFake.body(v, Seq(0, 0))                                         -> "duplicate index 0",
      VoyageFake.body(v, Seq(0, 2))                                         -> "out of range",
      VoyageFake.body(v, Seq(0, -1))                                        -> "out of range",
      VoyageFake.body(v, Seq(0, 1)).replace("\"index\":1", "\"index\":0.5") -> "out of range",
      missingIndex -> "data[1].index missing"
    )
    cases.foreach { (body, expected) =>
      withFake((_, _, _) => (200, body, 0L)) { fake =>
        val m = fatal(embedder(fake).embed(Seq("a", "b")))
        assert(m.contains(expected), s"$expected: $m")
      }
    }
  }

  test("non-JSON, missing fields and non-finite numbers are rejected") {
    val cases = List(
      "<html>gateway</html>"                                -> "not JSON",
      """{"object":"list"}"""                               -> "missing or non-array data",
      """{"data":[{"index":0}]}"""                          -> "embedding missing",
      """{"data":[{"index":0,"embedding":[1,2,"x",4]}]}"""  -> "non-number element",
      """{"data":[{"index":0,"embedding":[1,2,1e39,4]}]}""" -> "non-finite",
      """{"data":[{"index":0,"embedding":[1,2,3,4]}],"usage":{"total_tokens":-1}}""" ->
        "total_tokens"
    )
    cases.foreach { (body, expected) =>
      withFake((_, _, _) => (200, body, 0L)) { fake =>
        val m = fatal(embedder(fake).embed(Seq("a")))
        assert(m.contains(expected), s"$expected: $m")
        assert(fake.count == 1, "a bad 200 body is not retried")
      }
    }
  }

  test("401, 403, 400 and 422 are Fatal and never retried") {
    List(401, 403, 400, 422).foreach { code =>
      withFake((_, _, _) => (code, """{"detail":"no"}""", 0L)) { fake =>
        val sleeper = RecordingSleeper()
        val m       = fatal(embedder(fake, sleeper = sleeper).embed(Seq("a")))
        assert(m.contains(s"voyage HTTP $code"), m)
        assert(fake.count == 1 && sleeper.sleeps.isEmpty, s"$code retried")
      }
    }
    assert(!VoyageEmbedder.statusFailure(401, "").isRetryable)
    assert(VoyageEmbedder.statusFailure(429, "").isRetryable)
    assert(VoyageEmbedder.statusFailure(503, "").isRetryable)
    assert(!VoyageEmbedder.statusFailure(302, "").isRetryable)
  }

  test("429 then 200 succeeds within maxRetries, with one backoff sleep") {
    withFake { (n, req, _) =>
      if n == 1 then (429, """{"detail":"slow down"}""", 0L)
      else (200, VoyageFake.okFor(req, 4), 0L)
    } { fake =>
      val sleeper = RecordingSleeper()
      assert(embedder(fake, maxRetries = 2, sleeper = sleeper).embed(Seq("a")).isRight)
      assert(fake.count == 2 && sleeper.sleeps.size == 1)
    }
  }

  test("5xx past maxRetries: exactly maxRetries + 1 attempts, then Fatal (no outer re-retry)") {
    withFake((_, _, _) => (503, """{"detail":"unavailable"}""", 0L)) { fake =>
      val e = embedder(fake, maxRetries = 2)
      val m = fatal(e.embed(Seq("a")))
      assert(fake.count == 3 && e.maxAttempts == 3)
      assert(m.contains("after 3 attempts") && m.contains("voyage HTTP 503"), m)
      // an outer storage Retry (as in VectorLoader) does not multiply the attempts
      val outer = Retry(RetrySettings(3, 1), RecordingSleeper(), () => 0.0)
      assert(outer.run(e.embed(Seq("a"))).isLeft)
      assert(fake.count == 6, "outer Retry made no extra round: 3 + 3")
    }
  }

  test("a single attempt that times out is Retryable; the call ends Fatal after the retries") {
    withFake((_, req, _) => (200, VoyageFake.okFor(req, 4), 1500L)) { fake =>
      val e = embedder(fake, maxRetries = 1, timeoutMs = 150)
      assert(e.attemptOnce(Seq("a"), Canary).left.exists(_.isRetryable))
      val m = fatal(e.embed(Seq("a")))
      assert(m.contains("timed out after 150 ms") && m.contains("after 2 attempts"), m)
      assert(fake.count == 3)
    }
  }

  test("E1: a slow-dripping body after prompt headers is cut at the total deadline") {
    // A raw loopback server: status and headers at once, then one body byte every 100 ms
    // (60 bytes, about 6 s in total). The total deadline is 400 ms with no retry.
    val server   = java.net.ServerSocket(0, 50, InetAddress.getLoopbackAddress)
    val accepted = AtomicInteger(0)
    val acceptL  = java.util.concurrent.CountDownLatch(1)
    val dripDone = java.util.concurrent.CountDownLatch(1)
    val dripMs   = 100L
    val bodyLen  = 60
    val t        = Thread(() =>
      try
        val s = server.accept()
        accepted.incrementAndGet()
        acceptL.countDown()
        try
          val in = s.getInputStream
          // read the request head up to the blank line (the small JSON body is left unread)
          var last = List.empty[Int]
          var b    = 0
          while last != List(10, 13, 10, 13) && b >= 0 do
            b = in.read()
            last = (b :: last).take(4)
          val out = s.getOutputStream
          out.write(
            ("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\n" +
              s"Content-Length: $bodyLen\r\n\r\n").getBytes(UTF_8)
          )
          out.flush()
          var i = 0
          while i < bodyLen do
            out.write(' '.toInt)
            out.flush()
            Thread.sleep(dripMs)
            i += 1
        catch case _: java.io.IOException | _: InterruptedException => ()
        finally s.close()
      catch case _: java.io.IOException => ()
      finally dripDone.countDown()
    )
    t.setDaemon(true)
    t.start()
    try
      val uri = URI.create(s"http://127.0.0.1:${server.getLocalPort}/v1/embeddings")
      val e   = VoyageEmbedder(
        VoyageTestSettings(uri, maxRetries = 0, timeoutMs = 400),
        EmbedInputType.Query,
        env,
        10,
        RecordingSleeper(),
        () => 0.0
      )
      val t0      = System.nanoTime()
      val r       = e.embed(Seq("q"))
      val elapsed = (System.nanoTime() - t0) / 1000000L
      val m       = fatal(r)
      assert(m.contains("timed out") && m.contains("after 1 attempts"), m)
      noCanary(m, r.toString)
      assert(elapsed < 2500L, s"call took $elapsed ms; full drip is ${bodyLen * dripMs} ms")
      assert(acceptL.await(5, TimeUnit.SECONDS), "server never accepted")
      assert(accepted.get() == 1, "maxRetries 0: exactly one connection")
    finally
      server.close()
      t.interrupt()
      dripDone.await(5, TimeUnit.SECONDS)
      ()
  }

  test("connect failure is Retryable per attempt") {
    val fake = VoyageFake((_, _, _) => (200, "{}", 0L))
    val dead = fake.uri
    fake.close()
    val e = VoyageEmbedder(
      VoyageTestSettings(dead, maxRetries = 1, timeoutMs = 500),
      EmbedInputType.Document,
      env,
      10,
      RecordingSleeper(),
      () => 0.0
    )
    assert(e.attemptOnce(Seq("a"), Canary).left.exists(_.isRetryable))
    assert(fatal(e.embed(Seq("a"))).contains("after 2 attempts"))
  }

  test("a missing or empty key fails Fatal without any request") {
    List[String => Option[String]](_ => None, Map(KeyVar -> "  ").get).foreach { env0 =>
      withFake((_, req, _) => (200, VoyageFake.okFor(req, 4), 0L)) { fake =>
        val e = embedder(fake, env = env0)
        assert(fatal(e.embed(Seq("a"))) == s"voyage API key env var $KeyVar is missing or empty")
        assert(e.preflight().isLeft)
        assert(fake.count == 0)
      }
    }
  }

  test("redaction: the key never appears in errors, logs or toString, even when echoed") {
    // the fake echoes the Authorization header (and the key alone) back in every error body
    val replies: List[(Int, String, String) => (Int, String, Long)] = List(
      (_, _, auth) => (401, s"""{"detail":"bad key $auth"}""", 0L),
      (_, _, auth) => (500, s"oops ${auth.drop(7)} ${auth.drop(7)}", 0L),
      (_, _, auth) => (200, s"not json $auth", 0L),
      (_, _, auth) => (429, s"""{"detail":"$auth"}""", 0L)
    )
    replies.foreach { reply =>
      withFake(reply) { fake =>
        val logs = Logs()
        val e    = embedder(fake, maxRetries = 1, logs = logs)
        val r    = e.embed(Seq("a"))
        val m    = r.left.map(_.message).swap.getOrElse(fail("expected a failure"))
        assert(m.contains(Redact.Marker), m)
        noCanary((m :: r.toString :: e.toString :: logs.all)*)
        assert(logs.all.nonEmpty)
      }
    }
    // long bodies are truncated in errors
    withFake((_, _, _) => (400, "x" * 5000, 0L)) { fake =>
      val m = fatal(embedder(fake).embed(Seq("a")))
      assert(m.length < 400 && m.endsWith("...(truncated)"), m.length)
    }
    assert(Redact.scrub(s"a${Canary}b$Canary", Seq(Canary)) == "a[REDACTED]b[REDACTED]")
  }

  test("provider switch: voyage builds a VoyageEmbedder; bedrock fails closed without a request") {
    withFake((_, req, _) => (200, VoyageFake.okFor(req, 4), 0L)) { fake =>
      val v = Embedders.fromSettings(VoyageTestSettings(fake.uri), EmbedInputType.Query, env, 10)
      assert(v.isInstanceOf[VoyageEmbedder])
      val b = Embedders.fromSettings(
        VoyageTestSettings(fake.uri, provider = EmbeddingProvider.Bedrock),
        EmbedInputType.Document,
        env,
        10
      )
      val msg = "bedrock embedding not implemented; quota denied (UNVERIFIED for live use)"
      assert(b.embed(Seq("a")) == Left(StoreFailure.Fatal(msg)))
      assert(b.asInstanceOf[EmbedderPreflight].preflight() == Left(StoreFailure.Fatal(msg)))
      assert(CappedEmbedder(b, EmbedBudget(100)).embed(Seq("a")) == Left(StoreFailure.Fatal(msg)))
      assert(b.modelId == "voyage-4-lite" && b.dimensions == 4)
      assert(fake.count == 0)
    }
  }

  test("a response body over the batch bound is refused Fatal, read no further, not retried") {
    val limit = VoyageEmbedder.maxResponseBytes(1, 4)
    assert(limit == 64 * 1024 + 256 + 4 * 32)
    def tooLarge(r: Either[StoreFailure, Seq[Vector[Float]]]): Boolean = r match
      case Left(StoreFailure.Fatal(m)) => m.contains(VoyageEmbedder.ResponseTooLarge)
      case _                           => false
    withFake((_, req, _) => (200, VoyageFake.okFor(req, 4) + " " * (limit + 10), 0L)) { fake =>
      val r = embedder(fake).embed(Seq("a"))
      assert(tooLarge(r), r)
      assert(fake.count == 1)
    }
    withFake((_, _, _) => (500, "x" * (limit + 1), 0L)) { fake =>
      val r = embedder(fake).embed(Seq("a"))
      assert(tooLarge(r), r)
      assert(fake.count == 1)
    }
    // the same reply without the padding is accepted
    withFake((_, req, _) => (200, VoyageFake.okFor(req, 4), 0L)) { fake =>
      assert(embedder(fake).embed(Seq("a")).isRight)
    }
    assert(VoyageEmbedder.maxResponseBytes(Int.MaxValue, Int.MaxValue) == Int.MaxValue - 8)
  }
