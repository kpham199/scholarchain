package scholarchain.services

import scholarchain.core.NeptuneSettings
import scholarchain.core.Ids.RunId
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

  /** The graph exploration API's path prefix (decoded segments). */
  val GraphPrefix: List[String] = List("v1", "graph")

  /** True for `/v1/graph` and every pattern below it. */
  def isGraphPattern(pattern: String): Boolean =
    pattern.split("/").toList.drop(1).take(GraphPrefix.size) == GraphPrefix

  /** The route table. While `settings.graphApiEnabled` is false, no route at or below `/v1/graph`
    * is registered (the filter covers every such pattern, also one added later), so those paths are
    * unknown paths: 401 without credentials, 404 `not_found` with them, exactly as any other
    * unknown path. Routing runs on the decoded, canonical segments of [[HttpSupport.segments]], so
    * no encoded or non-canonical spelling reaches [[GraphService]] either.
    *
    * While the switch is ON, percent-encoded spellings of the literal segments (for example
    * `/v1/gr%61ph/nodes/{nodeId}` or `/%76%31/graph/...`) are decoded BY DESIGN before matching, so
    * they reach exactly the same canonical graph route as the plain spelling, and nothing else.
    * Spellings that differ after decoding (other case, dot segments, empty segments) match no route
    * and are 404.
    */
  def routes(
      settings: ServiceSettings,
      query: QueryService,
      graph: GraphService,
      ready: Readiness,
      metrics: Metrics
  ): Router =
    Router(
      all(settings, query, graph, ready, metrics).filter(r =>
        settings.graphApiEnabled || !isGraphPattern(r.pattern)
      )
    )

  private def all(
      settings: ServiceSettings,
      query: QueryService,
      graph: GraphService,
      ready: Readiness,
      metrics: Metrics
  ): List[Route] =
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

/** A graph reader for a deployment that has none: every read fails, readiness says why. */
object UnconfiguredGraphReader extends GraphReader:
  def read(
      template: QueryTemplate,
      params: Map[String, ParamValue]
  ): Either[StoreFailure, List[ujson.Obj]] = Left(StoreFailure.Fatal("graph reader not configured"))

/** The graph store of a deployment: the read-only reader and the row limit it applies. The limit is
  * taken from the SAME [[NeptuneSettings]] the reader is built from (as Phase 9's
  * `RuntimeConfig.fromSettings` does), so "possibly truncated" cannot drift from the real limit.
  * The constructor is private; [[GraphStore.of]] is the only way to build one.
  *
  * `runId` is the graph run the store serves (Phase 11b N1): [[GraphService]] refuses every row
  * whose run stamps are not exactly this run. Blank means no run is known, and every row is
  * refused.
  */
final case class GraphStore private (reader: GraphReader, rowLimit: Int, runId: String)

object GraphStore:
  def of(reader: GraphReader, neptune: NeptuneSettings, runId: RunId): GraphStore =
    new GraphStore(reader, neptune.resultRowLimit, runId.value)

  /** A store that knows no graph run: it fails closed (every row is refused as stale). Kept so that
    * callers written before Phase 11b N1 still compile; they serve nothing from the graph.
    */
  @deprecated("pass the served graph run: GraphStore.of(reader, neptune, runId)", "phase-13b")
  def of(reader: GraphReader, neptune: NeptuneSettings): GraphStore =
    new GraphStore(reader, neptune.resultRowLimit, "")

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
    graphStore.fold("")(_.runId),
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

/** Container entry point (`query-api`). Reads [[ServiceSettings]] from `SCHOLARCHAIN_SERVICES_*`,
  * the core configuration (`ConfigLoader.fromSystem`: classpath defaults,
  * `SCHOLARCHAIN_CONFIG_FILE` and `SCHOLARCHAIN_*` variables) and the API token from the
  * environment variable NAMED by `SCHOLARCHAIN_SERVICES_AUTH_TOKEN_ENV_VAR` (default
  * `SCHOLARCHAIN_API_TOKEN`; filled from Secrets Manager by the task definition). The model API
  * keys are read by the adapters at call time from the variables NAMED in config
  * (`models.*ApiKeyEnvVar`), also filled from Secrets Manager; no key is read, printed or logged
  * here.
  *
  * The engine and the graph store are assembled by [[ServiceWiring.build]]. Anything missing (a
  * config value, the graph run or its manifest, the code version, a key, or Bedrock selected) keeps
  * the engine UNCONFIGURED: the process is live (`/healthz` 200) but not ready (`/readyz` 503), and
  * queries are refused with 503. The reasons are logged once at start-up (config paths and variable
  * NAMES only).
  */
object ServiceMain:
  /** The application and what the wiring found, without starting the server (the server socket is
    * bound when the [[Application]] is built; nothing else touches the network).
    */
  def application(
      s: ServiceSettings,
      cfg: Either[List[scholarchain.core.ValidationError], scholarchain.core.ResolvedConfig],
      env: String => Option[String],
      ports: scholarchain.core.StorageSettings => Either[String, ServicePorts],
      auth: Authenticator,
      http: Option[java.net.http.HttpClient] = None,
      clock: Clock = Clock.system,
      sleeper: Sleeper = Sleeper.thread,
      jitter: Jitter = Jitter.random()
  ): (Application, Wired) =
    val w = ServiceWiring.build(s, cfg, env, ports, clock, sleeper, jitter, http)
    (Application(s, w.engine, w.graph, auth, clock, sleeper, jitter), w)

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
        val logger   = System.getLogger("scholarchain.services")
        val (app, w) = application(
          s,
          scholarchain.core.ConfigLoader.fromSystem(),
          sys.env.get,
          ServiceWiring.awsPorts(),
          Authenticator.fromEnvironment(s.auth)
        )
        w.problems.foreach(p => logger.log(System.Logger.Level.WARNING, s"not ready: $p"))
        Runtime.getRuntime.addShutdownHook(Thread(() => app.stop(5)))
        app.start()
        logger.log(System.Logger.Level.INFO, s"query-api listening on ${s.bindHost}:${app.port}")
