package scholarchain.services

import scholarchain.core.NeptuneSettings
import scholarchain.storage.{
  Clock,
  GraphReader,
  Jitter,
  ParamValue,
  QueryTemplate,
  Retry,
  Sleeper,
  StoreFailure
}

/** Readiness: every named check must pass. Liveness (`/healthz`) checks nothing but the process. */
final class Readiness(checks: List[(String, () => Either[String, Unit])]):
  def evaluate: List[(String, Either[String, Unit])] =
    checks.map { (n, c) =>
      n -> (try c()
      catch
        case scala.util.control.NonFatal(e) => Left(s"check failed (${e.getClass.getSimpleName})"))
    }

/** The route table. Routes only parse and validate transport-level input and delegate to the
  * services; no application logic lives here.
  */
object Api:
  private def noQuery(req: Request): Either[ApiError, Unit] =
    Either.cond(
      req.query.isEmpty,
      (),
      ApiError(ErrorCode.InvalidParameter, "this resource takes no query parameters")
    )

  def routes(
      settings: ServiceSettings,
      query: QueryService,
      graph: GraphService,
      ready: Readiness,
      metrics: Metrics
  ): Router =
    Router(
      List(
        Route(
          "POST",
          "/v1/query",
          authRequired = true,
          jsonBody = true,
          r =>
            for
              _   <- noQuery(r)
              key <- query.idempotencyKey(r.header("Idempotency-Key"))
              req <- QueryRequest.parse(r.body, settings)
              out <- query.submit(req, key, r.requestId, r.traceId)
            yield out
        ),
        Route(
          "GET",
          "/v1/jobs/{jobId}",
          true,
          false,
          r => noQuery(r).flatMap(_ => query.job(r.params("jobId")))
        ),
        Route(
          "GET",
          "/v1/jobs/{jobId}/result",
          true,
          false,
          r => noQuery(r).flatMap(_ => query.jobResult(r.params("jobId")))
        ),
        Route(
          "GET",
          "/v1/evidence/{evidenceId}",
          true,
          false,
          r => noQuery(r).flatMap(_ => query.evidence(r.params("evidenceId")))
        ),
        Route(
          "GET",
          "/v1/explain/{queryId}",
          true,
          false,
          r => noQuery(r).flatMap(_ => query.explain(r.params("queryId")))
        ),
        Route(
          "GET",
          "/v1/graph/nodes/{nodeId}",
          true,
          false,
          r => noQuery(r).flatMap(_ => graph.node(r.params("nodeId")))
        ),
        Route(
          "GET",
          "/v1/graph/nodes/{nodeId}/neighbors",
          true,
          false,
          r => graph.neighbours(r.params("nodeId"), r.query)
        ),
        Route(
          "GET",
          "/healthz",
          false,
          false,
          r => noQuery(r).map(_ => Response.json(200, ujson.Obj("status" -> "ok"))),
          probe = true
        ),
        Route(
          "GET",
          "/readyz",
          false,
          false,
          r =>
            noQuery(r).map { _ =>
              val res = ready.evaluate
              val ok  = res.forall(_._2.isRight)
              Response.json(
                if ok then 200 else 503,
                ujson.Obj(
                  "status" -> (if ok then "ready" else "not_ready"),
                  "checks" -> ujson.Obj.from(
                    res.map((n, e) => n -> ujson.Str(if e.isRight then "ok" else "failing"))
                  )
                )
              )
            },
          // public: reports only ok or failing per check, never the internal reason
          probe = true
        ),
        Route(
          "GET",
          "/metrics",
          settings.metricsRequireAuth,
          false,
          r =>
            noQuery(r).map(_ =>
              Response(200, Body.Text(metrics.render, "text/plain; version=0.0.4; charset=utf-8"))
            )
        )
      )
    )

/** A graph reader for a deployment that has none: every read fails, readiness says why. No
  * production `GraphQueryPort` (Neptune openCypher HTTP client) exists in storage yet.
  */
object UnconfiguredGraphReader extends GraphReader:
  def read(
      template: QueryTemplate,
      params: Map[String, ParamValue]
  ): Either[StoreFailure, List[ujson.Obj]] = Left(StoreFailure.Fatal("graph reader not configured"))

/** The graph store of a deployment: the read-only reader and the row limit it applies. The limit is
  * taken from the SAME [[NeptuneSettings]] the reader is built from (as Phase 9's
  * `RuntimeConfig.fromSettings` does), so "possibly truncated" cannot drift from the real limit.
  * The constructor is private; [[GraphStore.of]] is the only way to build one.
  */
final case class GraphStore private (reader: GraphReader, rowLimit: Int)

object GraphStore:
  def of(reader: GraphReader, neptune: NeptuneSettings): GraphStore =
    new GraphStore(reader, neptune.resultRowLimit)

/** The assembled service. Every dependency is a constructor argument, so tests run it in process
  * with fakes on 127.0.0.1 and port 0.
  */
final class Application(
    val settings: ServiceSettings,
    engine: QueryEngine,
    graphStore: Option[GraphStore],
    val auth: Authenticator,
    clock: Clock = Clock.system,
    sleeper: Sleeper = Sleeper.thread,
    jitter: Jitter = Jitter.random(),
    newQueryId: () => String = () => RandomIds.queryId(),
    newJobId: () => String = () => RandomIds.jobId()
):
  require(settings.errors.isEmpty, s"invalid services settings: ${settings.errors.mkString("; ")}")

  val metrics     = Metrics()
  val pools       = Pools(settings)
  val jobs        = InMemoryJobStore(settings.maxStoredJobs)
  val records     = InMemoryQueryRecordStore(settings.maxStoredQueries)
  val idempotency = InMemoryIdempotencyStore(settings.maxIdempotencyKeys, settings.idempotencyTtlMs)

  val queryBreaker =
    CircuitBreaker("query-engine", settings.breakerFailureThreshold, settings.breakerOpenMs, clock)
  val graphBreaker =
    CircuitBreaker("graph-store", settings.breakerFailureThreshold, settings.breakerOpenMs, clock)

  val query = QueryService(
    engine,
    settings,
    jobs,
    records,
    idempotency,
    queryBreaker,
    metrics,
    clock,
    pools,
    newQueryId,
    newJobId
  )
  val graph = GraphService(
    graphStore.fold(UnconfiguredGraphReader: GraphReader)(_.reader),
    graphStore.fold(1)(_.rowLimit),
    settings,
    graphBreaker,
    Retry(settings.graphRetry, sleeper, jitter),
    pools,
    metrics
  )

  val readiness = Readiness(
    List(
      "auth"        -> (() => Either.cond(auth.configured, (), "not configured")),
      "queryEngine" -> (() => query.readiness),
      "graphStore"  -> (() => graphStore.toRight("not configured").flatMap(_ => graph.readiness))
    )
  )

  val router = Api.routes(settings, query, graph, readiness, metrics)
  val server = ApiServer(settings, router, auth, metrics)

  private def stateNo(b: CircuitBreaker): Double = b.effectiveState match
    case "closed" => 0
    case "open"   => 2
    case _        => 1
  metrics.gauge("scholarchain_breaker_state_query_engine", "0 closed, 1 half-open, 2 open")(() =>
    stateNo(queryBreaker)
  )
  metrics.gauge("scholarchain_breaker_state_graph_store", "0 closed, 1 half-open, 2 open")(() =>
    stateNo(graphBreaker)
  )
  metrics.gauge("scholarchain_query_queue_depth", "queued query jobs")(() =>
    pools.jobs.getQueue.size.toDouble
  )
  metrics.gauge("scholarchain_query_jobs_running", "query jobs running")(() =>
    pools.jobs.getActiveCount.toDouble
  )
  metrics.gauge("scholarchain_http_queue_depth", "queued HTTP requests")(() =>
    server.pool.getQueue.size.toDouble
  )
  metrics.gauge(
    "scholarchain_http_admitted_in_flight",
    "admitted non-probe requests running"
  )(() => server.inFlight.toDouble)

  def start(): Unit = server.start()
  def port: Int     = server.port

  def stop(graceSeconds: Int = 0): Unit =
    server.stop(graceSeconds)
    pools.shutdown()

/** Container entry point (`query-api`). Reads [[ServiceSettings]] from `SCHOLARCHAIN_SERVICES_*`
  * and the API token from the environment variable NAMED by
  * `SCHOLARCHAIN_SERVICES_AUTH_TOKEN_ENV_VAR` (default `SCHOLARCHAIN_API_TOKEN`; filled from
  * Secrets Manager by the task definition). No production LLM, researcher-directory, audit or
  * Neptune query adapter exists yet, so the engine and graph store start UNCONFIGURED: the process
  * is live (`/healthz` 200) but not ready (`/readyz` 503) and refuses queries with 503.
  */
object ServiceMain:
  def main(args: Array[String]): Unit =
    ServiceSettings.fromEnv(sys.env.get) match
      case Left(errs) =>
        System.err.println(s"invalid services configuration: ${errs.mkString("; ")}")
        sys.exit(2)
      case Right(s) =>
        // JVM-wide limits of com.sun.net.httpserver (static ServerConfig, read once when the first
        // server class loads, so they must be set before the Application is built). No per-server
        // form exists. Property names as read by JDK 17.0.21's ServerConfig; UNVERIFIED on the
        // container image's JDK.
        System.setProperty("sun.net.httpserver.maxReqTime", "30")
        System.setProperty("sun.net.httpserver.maxRspTime", "120")
        System.setProperty("jdk.httpserver.maxConnections", s.maxConnections.toString)
        val app = Application(
          s,
          QueryEngine.unconfigured(
            "not configured: no production LLM, researcher-directory or audit adapter exists"
          ),
          None,
          Authenticator.fromEnvironment(s.auth)
        )
        Runtime.getRuntime.addShutdownHook(Thread(() => app.stop(5)))
        app.start()
        System
          .getLogger("scholarchain.services")
          .log(System.Logger.Level.INFO, s"query-api listening on ${s.bindHost}:${app.port}")
