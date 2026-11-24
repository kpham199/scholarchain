package scholarchain.services

import java.io.ByteArrayInputStream
import org.scalatest.funsuite.AnyFunSuite
import scholarchain.rag.AnswerStatus

/** Operations endpoints (in process, fakes only) and unit tests of the service primitives. */
class OpsAndUnitSpec extends AnyFunSuite:
  import Harness.*

  private val eng = StubEngine((_, id) => Answers.make(AnswerStatus.Answered, queryId = id))

  // ------------------------------------------------------------------ required: health vs readiness
  test("health and readiness are distinct: live but not ready while a dependency is missing") {
    withApp(QueryEngine.unconfigured("not configured"), graph = None) { h =>
      val live = h.get("/healthz")
      assert(live.status == 200 && live.json("status").str == "ok")
      val ready = h.get("/readyz")
      assert(ready.status == 503)
      assert(ready.json("status").str == "not_ready")
      assert(ready.json("checks")("queryEngine").str == "failing")
      assert(ready.json("checks")("graphStore").str == "failing")
      assert(ready.json("checks")("auth").str == "ok")
    }
    withApp(eng) { h =>
      val ready = h.get("/readyz")
      assert(ready.status == 200, ready.body)
      assert(ready.json("status").str == "ready")
      assert(h.get("/healthz").status == 200)
    }
  }

  test("readiness and health need no credentials; their bodies hold no secret or env var value") {
    withApp(eng) { h =>
      for p <- List("/healthz", "/readyz") do
        val r = h.get(p)
        assert(r.status == 200)
        assert(!r.body.contains(Harness.Token))
    }
  }

  test("metrics are Prometheus text, need credentials, and count requests by route template") {
    withApp(eng) { h =>
      h.ask(Fx.Breadth)
      assert(h.get("/metrics").status == 401)
      val m = h.get("/metrics", Auth)
      assert(m.status == 200)
      assert(m.header("Content-Type").exists(_.startsWith("text/plain")))
      assert(
        m.body.contains(
          """scholarchain_http_requests_total{route="POST /v1/query",status="200"} 1"""
        )
      )
      assert(m.body.contains("scholarchain_query_answers_total{status=\"answered\"} 1"))
      assert(m.body.contains("scholarchain_breaker_state_query_engine 0.0"))
      assert(!m.body.contains(Harness.Token))
    }
    withApp(eng, settings = Harness.settings.copy(metricsRequireAuth = false)) { h =>
      assert(h.get("/metrics").status == 200)
    }
  }

  // ------------------------------------------------------------------ unit: breaker
  test("circuit breaker: closed -> open -> half-open trial -> closed or open again") {
    val clock = StepClock(0)
    val b     = CircuitBreaker("dep", 2, 1000, clock)
    b.onFailure(b.acquire().get)
    b.onFailure(b.acquire().get)
    assert(b.currentState == "open")
    assert(b.acquire().isEmpty)
    assert(b.retryAfterSeconds == 1)
    clock.advance(1000)
    val t1 = b.acquire().get // the one trial
    assert(t1.trial)
    assert(b.acquire().isEmpty) // no second trial while it runs
    b.onFailure(t1)
    assert(b.currentState == "open")
    clock.advance(1000)
    val t2 = b.acquire().get
    b.onSuccess(t2)
    assert(b.currentState == "closed")
    assert(b.acquire().isDefined && b.acquire().isDefined)
  }

  test("circuit breaker: release gives back a half-open trial without changing state") {
    val clock = StepClock(0)
    val b     = CircuitBreaker("dep", 1, 10, clock)
    b.onFailure(b.acquire().get); clock.advance(10)
    val t = b.acquire().get
    b.release(t)
    assert(b.currentState == "half_open")
    assert(b.acquire().isDefined)
  }

  test("circuit breaker: a stale success never closes an open breaker or a half-open one") {
    val clock = StepClock(0)
    val b     = CircuitBreaker("dep", 2, 1000, clock)
    val early = b.acquire().get // issued while closed, its call is slow
    b.onFailure(b.acquire().get)
    b.onFailure(b.acquire().get)
    assert(b.currentState == "open")
    b.onSuccess(early) // the slow call returns late
    assert(b.currentState == "open")
    clock.advance(1000)
    val trial = b.acquire().get
    b.onSuccess(early) // still stale: only the trial may close it
    assert(b.currentState == "half_open")
    b.onFailure(early) // a stale failure does not reopen it either
    assert(b.currentState == "half_open")
    b.onSuccess(trial)
    assert(b.currentState == "closed")
    // a stale success does not reset the failure count of a newer closed period
    b.onFailure(b.acquire().get)
    b.onSuccess(early)
    assert(b.consecutiveFailures == 1)
  }

  test("circuit breaker: the effective state turns half-open by time alone (readiness)") {
    val clock = StepClock(0)
    val b     = CircuitBreaker("dep", 1, 1000, clock)
    b.onFailure(b.acquire().get)
    assert(b.effectiveState == "open")
    clock.advance(999)
    assert(b.effectiveState == "open")
    clock.advance(1)
    assert(b.effectiveState == "half_open")
    assert(b.currentState == "open") // nothing was called; the stored state is unchanged
  }

  // ------------------------------------------------------------------ unit: auth
  test("authenticator: constant-time digest comparison, fail closed when unconfigured or short") {
    val s                                       = AuthSettings(AuthScheme.Bearer, "SOME_VAR")
    def hdr(v: String*): String => List[String] =
      n => if n == "Authorization" then v.toList else Nil
    val a = Authenticator(s, () => Some(Harness.Token))
    assert(a.configured)
    assert(a.check(hdr(s"Bearer ${Harness.Token}")))
    assert(a.check(hdr(s"bearer ${Harness.Token}")))
    assert(!a.check(hdr(s"Bearer ${Harness.Token}x")))
    assert(!a.check(hdr(Harness.Token)))
    assert(!a.check(hdr()))
    assert(!a.check(hdr(s"Bearer ${Harness.Token}", s"Bearer ${Harness.Token}")))
    val none = Authenticator(s, () => None)
    assert(!none.configured && !none.check(hdr("Bearer anything-at-all-long")))
    val short = Authenticator(s, () => Some("short"))
    assert(!short.configured && !short.check(hdr("Bearer short")))
    // the token is read once, through the supplied function only
    var reads = 0
    val once  = Authenticator(s, () => { reads += 1; Some(Harness.Token) })
    once.check(hdr("Bearer x")); once.check(hdr("Bearer y"))
    assert(reads == 1)
  }

  // ------------------------------------------------------------------ unit: settings
  test("settings from the environment: names only, defaults, and refusals") {
    val ok = ServiceSettings.fromEnv(
      Map(
        (ServiceSettings.Prefix + "PORT")               -> "9090",
        (ServiceSettings.Prefix + "AUTH_SCHEME")        -> "api-key",
        (ServiceSettings.Prefix + "AUTH_TOKEN_ENV_VAR") -> "MY_TOKEN_VAR"
      ).get
    )
    assert(ok.map(_.port) == Right(9090))
    assert(ok.map(_.auth) == Right(AuthSettings(AuthScheme.ApiKey, "MY_TOKEN_VAR")))
    assert(ServiceSettings.fromEnv(_ => None) == Right(ServiceSettings()))
    assert(ServiceSettings.fromEnv(Map((ServiceSettings.Prefix + "PORT") -> "http").get).isLeft)
    assert(ServiceSettings.fromEnv(Map((ServiceSettings.Prefix + "PORT") -> "70000").get).isLeft)
    // a token VALUE where a variable NAME belongs is refused
    assert(
      ServiceSettings
        .fromEnv(Map((ServiceSettings.Prefix + "AUTH_TOKEN_ENV_VAR") -> "abc def-123").get)
        .isLeft
    )
    assert(
      ServiceSettings.fromEnv(Map((ServiceSettings.Prefix + "AUTH_SCHEME") -> "basic").get).isLeft
    )
    assert(ServiceSettings().errors.isEmpty)
  }

  // ------------------------------------------------------------------ unit: HTTP support
  test("bounded read counts bytes actually read and ignores a lying small Content-Length") {
    val in = ByteArrayInputStream(Array.fill(5000)('a'.toByte))
    assert(
      HttpSupport.readBounded(in, List("10"), 1024).left.map(_.code) == Left(
        ErrorCode.PayloadTooLarge
      )
    )
    val ok = HttpSupport.readBounded(ByteArrayInputStream(Array.fill(1024)('a'.toByte)), Nil, 1024)
    assert(ok.map(_.length) == Right(1024))
    assert(
      HttpSupport
        .readBounded(ByteArrayInputStream(Array.emptyByteArray), List("99999"), 1024)
        .isLeft
    )
  }

  test("content type, path segments and router") {
    assert(HttpSupport.isJson(List("application/json")))
    assert(HttpSupport.isJson(List("Application/JSON; charset=utf-8")))
    assert(!HttpSupport.isJson(List("application/json", "application/json")))
    assert(!HttpSupport.isJson(List("application/jsonx")))
    assert(
      HttpSupport.segments("/v1/graph/nodes/rid%3Aorcid%3Ax") == Some(
        List("v1", "graph", "nodes", "rid:orcid:x")
      )
    )
    assert(HttpSupport.segments("/v1//x").isEmpty)
    assert(HttpSupport.segments("/v1/%0A").isEmpty)
    val r = Router(
      List(
        Route("GET", "/a/{id}", false, false, _ => Left(ApiError(ErrorCode.Internal, "x"))),
        Route("POST", "/a/{id}", false, false, _ => Left(ApiError(ErrorCode.Internal, "x")))
      )
    )
    assert(r.resolve("GET", List("a", "1")).map(_._2) == Right(Map("id" -> "1")))
    val e = r.resolve("PUT", List("a", "1")).left.toOption.get
    assert(e.status == 405 && e.headers == List("Allow" -> "GET, POST"))
    assert(r.resolve("GET", List("b")).left.toOption.get.status == 404)
  }

  test("cursor is bound to its query") {
    val c = Cursor.encode(20, "fp1")
    assert(Cursor.decode(c, "fp1") == Some(20))
    assert(Cursor.decode(c, "fp2").isEmpty)
    assert(Cursor.decode("%%%", "fp1").isEmpty)
  }

  test("idempotency store: replay, conflict, in-progress, abandon, TTL and bound") {
    val s = InMemoryIdempotencyStore(2, 1000)
    assert(s.begin("p", "k", "f", 0) == IdempotencyBegin.Started)
    assert(s.begin("p", "k", "f", 1) == IdempotencyBegin.InProgress)
    assert(s.begin("p", "k", "g", 1) == IdempotencyBegin.Conflict)
    val r = StoredResponse(200, "{}", Nil)
    s.complete("p", "k", "f", r, 2)
    assert(s.begin("p", "k", "f", 3) == IdempotencyBegin.Replay(r))
    assert(s.begin("p", "k", "f", 2000) == IdempotencyBegin.Started) // expired
    s.abandon("p", "k", "f")
    assert(s.begin("p", "k", "f", 2001) == IdempotencyBegin.Started)
    assert(s.begin("p", "k2", "f", 2001) == IdempotencyBegin.Started)
    // both records are in progress: nothing may be evicted, the new key is refused
    assert(s.begin("p", "k3", "f", 2001) == IdempotencyBegin.Full)
    assert(s.begin("p", "k", "f", 2002) == IdempotencyBegin.InProgress) // never evicted
  }

  test("metrics refuse negative durations") {
    val m = Metrics()
    assert(!m.observeMillis("d", -1))
    assert(m.observeMillis("d", 5))
    assert(m.histogramCount("d") == 1 && m.histogramSum("d") == 5)
  }

  test("abstention messages: none forwards runtime detail, all are fixed text") {
    assert(AbstentionMessages.message("no_such_code").nonEmpty)
    assert(AbstentionMessages.byCode.values.forall(m => m.nonEmpty && !m.contains("%s")))
  }
