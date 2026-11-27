package scholarchain.services

import scholarchain.core.RetrySettings
import scholarchain.core.Ids.RunId

/** How a caller proves it may use the API. The secret VALUE is never configured here: only the NAME
  * of the environment variable that holds it (`tokenEnvVar`). In the container that variable is
  * filled from AWS Secrets Manager by the task definition; it is never read from a file, never
  * logged and never returned.
  */
enum AuthScheme(val wire: String):
  /** `Authorization: Bearer <token>`. */
  case Bearer extends AuthScheme("bearer")

  /** `X-Api-Key: <key>`. */
  case ApiKey extends AuthScheme("api-key")

object AuthScheme:
  def fromWire(s: String): Option[AuthScheme] = values.find(_.wire == s)

final case class AuthSettings(scheme: AuthScheme, tokenEnvVar: String)

/** Services-local settings.
  *
  * The core configuration contract ([[scholarchain.core.ConfigKeys]]) has no `services.*` keys, and
  * its deployment section requires `storage.vectorIndex`, `models.embeddingModelId` and
  * `models.generationModelId`, which the query-api container does not need to start. This type is
  * therefore local to the services module (a domain-engineer follow-up: add `services.*` keys to
  * core). Every value has a documented default and a bound; [[errors]] refuses a value outside it.
  * Every field is read by [[ServiceSettings.fromEnv]] (prefix `SCHOLARCHAIN_SERVICES_`).
  *
  * The graph row limit is NOT a setting here: it is `storage.neptuneResultRowLimit`, taken from the
  * same [[scholarchain.core.NeptuneSettings]] the graph reader is built from ([[GraphStore]]).
  *
  * Threads: `requestThreads` serve HTTP. At most `requestThreads - probeReserveThreads` requests
  * other than `/healthz` and `/readyz` are ADMITTED at once (the rest are shed with 503), and at
  * most `maxSyncWaits` of those may block waiting for a sync query. The probe reserve holds only
  * against admitted work: the JDK reads each request line and its headers on a worker BEFORE
  * admission, with no per-server deadline, so stalled request lines or headers (and the bodies of
  * admitted requests) can still occupy workers. A buffering load balancer with connection limits is
  * required in front. `requestQueueCapacity` is the TCP accept backlog. `maxConnections` is applied
  * by [[ServiceMain]] as the JVM-wide `jdk.httpserver.maxConnections` (UNVERIFIED on the image
  * JDK).
  *
  * Graph exploration API (`/v1/graph` and every path below it): OFF by default (`graphApiEnabled =
  * false`, `SCHOLARCHAIN_SERVICES_GRAPH_API_ENABLED`). While off, its routes are not registered at
  * all, so every `/v1/graph` path, in any encoding the router decodes, gets exactly the response of
  * an unknown path. Services-local because core has no `services.*` keys (domain-engineer
  * follow-up).
  *
  * Graph run (`graphRunId`, `SCHOLARCHAIN_SERVICES_GRAPH_RUN_ID`, optional): the graph run this
  * process serves, as `run:<64 hex>` or `run-<64 hex>`. [[ServiceMain]] reads that run's `neptune`
  * load manifest, and the graph API serves only rows stamped with that run; unset means the runtime
  * and the graph store stay unconfigured (not ready).
  *
  * Stores: `maxStoredJobs` and `maxStoredQueries` must hold every job that can be in flight
  * (`jobThreads + jobQueueCapacity`); `idempotencyTtlMs` must exceed both query timeouts, so a key
  * cannot expire while its request may still be running.
  */
final case class ServiceSettings(
    bindHost: String = "0.0.0.0",
    port: Int = 8080,
    requestThreads: Int = 16,
    probeReserveThreads: Int = 2,
    maxSyncWaits: Int = 8,
    requestQueueCapacity: Int = 64,
    jobThreads: Int = 4,
    jobQueueCapacity: Int = 32,
    graphThreads: Int = 4,
    graphQueueCapacity: Int = 32,
    maxBodyBytes: Int = 16 * 1024,
    maxQuestionChars: Int = 500,
    syncQueryTimeoutMs: Long = 30000,
    asyncJobTimeoutMs: Long = 120000,
    graphTimeoutMs: Long = 5000,
    graphRetry: RetrySettings = RetrySettings(3, 100),
    breakerFailureThreshold: Int = 5,
    breakerOpenMs: Long = 30000,
    maxGraphDepth: Int = 2,
    defaultNeighbourLimit: Int = 20,
    maxNeighbourLimit: Int = 100,
    maxNodeExpansions: Int = 50,
    maxStoredQueries: Int = 1000,
    maxStoredJobs: Int = 1000,
    maxIdempotencyKeys: Int = 10000,
    idempotencyTtlMs: Long = 24L * 60 * 60 * 1000,
    auth: AuthSettings = AuthSettings(AuthScheme.Bearer, "SCHOLARCHAIN_API_TOKEN"),
    metricsRequireAuth: Boolean = true,
    maxConnections: Int = 512,
    drainLimitBytes: Int = 64 * 1024,
    drainTimeoutMs: Long = 200,
    graphApiEnabled: Boolean = false,
    graphRunId: Option[String] = None
):
  /** The parsed graph run, when one is set and valid. */
  def graphRun: Option[RunId] =
    Option(graphRunId).flatten.flatMap(ServiceSettings.parseRun(_).toOption)

  /** Requests other than the probes that may run at once. */
  def admissionPermits: Int = requestThreads - probeReserveThreads

  def errors: List[String] =
    def in(name: String, v: Long, lo: Long, hi: Long) =
      Option.when(v < lo || v > hi)(s"$name must be $lo..$hi, was $v")
    List(
      Option.when(bindHost == null || bindHost.isBlank || bindHost.exists(_.isWhitespace))(
        "bindHost must be a host name or address"
      ),
      in("port", port, 0, 65535),
      in("requestThreads", requestThreads, 2, 256),
      in("probeReserveThreads", probeReserveThreads, 1, math.max(1, requestThreads - 1).toLong),
      in("maxSyncWaits", maxSyncWaits, 1, math.max(1, admissionPermits).toLong),
      in("requestQueueCapacity", requestQueueCapacity, 1, 10000),
      in("jobThreads", jobThreads, 1, 64),
      in("jobQueueCapacity", jobQueueCapacity, 1, 10000),
      in("graphThreads", graphThreads, 1, 64),
      in("graphQueueCapacity", graphQueueCapacity, 1, 10000),
      in("maxBodyBytes", maxBodyBytes, 256, 1024 * 1024),
      in("maxQuestionChars", maxQuestionChars, 1, 2000),
      in("syncQueryTimeoutMs", syncQueryTimeoutMs, 100, 600000),
      in("asyncJobTimeoutMs", asyncJobTimeoutMs, 100, 3600000),
      in("graphTimeoutMs", graphTimeoutMs, 50, 120000),
      in("graphRetry.maxAttempts", graphRetry.maxAttempts, 1, 5),
      in("graphRetry.baseBackoffMs", graphRetry.baseBackoffMs, 1, 10000),
      in("breakerFailureThreshold", breakerFailureThreshold, 1, 1000),
      in("breakerOpenMs", breakerOpenMs, 1, 3600000),
      in("maxGraphDepth", maxGraphDepth, 1, 3),
      in("maxNeighbourLimit", maxNeighbourLimit, 1, 1000),
      in("defaultNeighbourLimit", defaultNeighbourLimit, 1, maxNeighbourLimit.toLong),
      in("maxNodeExpansions", maxNodeExpansions, 1, 1000),
      in("maxStoredQueries", maxStoredQueries, 1, 1000000),
      in("maxStoredJobs", maxStoredJobs, 1, 1000000),
      in("maxIdempotencyKeys", maxIdempotencyKeys, 1, 1000000),
      in("idempotencyTtlMs", idempotencyTtlMs, 1000, 7L * 24 * 60 * 60 * 1000),
      in("maxConnections", maxConnections, 1, 100000),
      in("drainLimitBytes", drainLimitBytes, 0, 1024 * 1024),
      in("drainTimeoutMs", drainTimeoutMs, 10, 10000),
      Option.when(maxStoredJobs < jobThreads + jobQueueCapacity)(
        s"maxStoredJobs must be >= jobThreads + jobQueueCapacity (${jobThreads + jobQueueCapacity}), was $maxStoredJobs"
      ),
      Option.when(maxStoredQueries < jobThreads + jobQueueCapacity)(
        s"maxStoredQueries must be >= jobThreads + jobQueueCapacity (${jobThreads + jobQueueCapacity}), was $maxStoredQueries"
      ),
      Option.when(idempotencyTtlMs <= math.max(syncQueryTimeoutMs, asyncJobTimeoutMs))(
        s"idempotencyTtlMs must exceed syncQueryTimeoutMs and asyncJobTimeoutMs, was $idempotencyTtlMs"
      ),
      Option.when(!ServiceSettings.EnvNamePattern.matches(Option(auth.tokenEnvVar).getOrElse("")))(
        "auth.tokenEnvVar must be an environment variable NAME ([A-Z_][A-Z0-9_]{0,127})"
      ),
      Option.when(graphRunId == null || graphRunId.exists(ServiceSettings.parseRun(_).isLeft))(
        "graphRunId must be run:<64 lower-case hex> or run-<64 lower-case hex>"
      )
    ).flatten

object ServiceSettings:
  val Prefix                 = "SCHOLARCHAIN_SERVICES_"
  private val EnvNamePattern = "[A-Z_][A-Z0-9_]{0,127}".r

  private type S = ServiceSettings

  /** A graph run in its canonical (`run:<hex>`) or path-segment (`run-<hex>`) form. */
  def parseRun(s: String): Either[String, RunId] =
    RunId
      .parse(s)
      .orElse(RunId.parsePathSegment(s))
      .left
      .map(_ => "not a graph run ID")

  private def bool(n: String, g: S => Boolean, c: (S, Boolean) => S) =
    Field(
      Prefix + n,
      s => g(s).toString,
      (s, v) =>
        v.trim match
          case "true"  => Right(c(s, true))
          case "false" => Right(c(s, false))
          case _       => Left(s"${Prefix + n} must be true or false")
    )

  /** One environment variable: its name, how to render a value, how to apply one, and (for an
    * optional setting) when [[toEnv]] leaves the variable out because the setting is unset.
    */
  private final case class Field(
      env: String,
      get: S => String,
      set: (S, String) => Either[String, S],
      unset: S => Boolean = _ => false
  )

  private def int(n: String, g: S => Int, c: (S, Int) => S) =
    Field(
      Prefix + n,
      s => g(s).toString,
      (s, v) => v.trim.toIntOption.toRight(s"${Prefix + n} is not an integer").map(c(s, _))
    )

  private def long(n: String, g: S => Long, c: (S, Long) => S) =
    Field(
      Prefix + n,
      s => g(s).toString,
      (s, v) => v.trim.toLongOption.toRight(s"${Prefix + n} is not an integer").map(c(s, _))
    )

  private val fields: List[Field] = List(
    int("MAX_CONNECTIONS", _.maxConnections, (s, v) => s.copy(maxConnections = v)),
    int("DRAIN_LIMIT_BYTES", _.drainLimitBytes, (s, v) => s.copy(drainLimitBytes = v)),
    long("DRAIN_TIMEOUT_MS", _.drainTimeoutMs, (s, v) => s.copy(drainTimeoutMs = v)),
    Field(Prefix + "BIND_HOST", _.bindHost, (s, v) => Right(s.copy(bindHost = v.trim))),
    int("PORT", _.port, (s, v) => s.copy(port = v)),
    int("REQUEST_THREADS", _.requestThreads, (s, v) => s.copy(requestThreads = v)),
    int("PROBE_RESERVE_THREADS", _.probeReserveThreads, (s, v) => s.copy(probeReserveThreads = v)),
    int("MAX_SYNC_WAITS", _.maxSyncWaits, (s, v) => s.copy(maxSyncWaits = v)),
    int(
      "REQUEST_QUEUE_CAPACITY",
      _.requestQueueCapacity,
      (s, v) => s.copy(requestQueueCapacity = v)
    ),
    int("JOB_THREADS", _.jobThreads, (s, v) => s.copy(jobThreads = v)),
    int("JOB_QUEUE_CAPACITY", _.jobQueueCapacity, (s, v) => s.copy(jobQueueCapacity = v)),
    int("GRAPH_THREADS", _.graphThreads, (s, v) => s.copy(graphThreads = v)),
    int("GRAPH_QUEUE_CAPACITY", _.graphQueueCapacity, (s, v) => s.copy(graphQueueCapacity = v)),
    int("MAX_BODY_BYTES", _.maxBodyBytes, (s, v) => s.copy(maxBodyBytes = v)),
    int("MAX_QUESTION_CHARS", _.maxQuestionChars, (s, v) => s.copy(maxQuestionChars = v)),
    long("SYNC_QUERY_TIMEOUT_MS", _.syncQueryTimeoutMs, (s, v) => s.copy(syncQueryTimeoutMs = v)),
    long("ASYNC_JOB_TIMEOUT_MS", _.asyncJobTimeoutMs, (s, v) => s.copy(asyncJobTimeoutMs = v)),
    long("GRAPH_TIMEOUT_MS", _.graphTimeoutMs, (s, v) => s.copy(graphTimeoutMs = v)),
    int(
      "GRAPH_RETRY_MAX_ATTEMPTS",
      _.graphRetry.maxAttempts,
      (s, v) => s.copy(graphRetry = s.graphRetry.copy(maxAttempts = v))
    ),
    int(
      "GRAPH_RETRY_BASE_BACKOFF_MS",
      _.graphRetry.baseBackoffMs,
      (s, v) => s.copy(graphRetry = s.graphRetry.copy(baseBackoffMs = v))
    ),
    int(
      "BREAKER_FAILURE_THRESHOLD",
      _.breakerFailureThreshold,
      (s, v) => s.copy(breakerFailureThreshold = v)
    ),
    long("BREAKER_OPEN_MS", _.breakerOpenMs, (s, v) => s.copy(breakerOpenMs = v)),
    int("MAX_GRAPH_DEPTH", _.maxGraphDepth, (s, v) => s.copy(maxGraphDepth = v)),
    int(
      "DEFAULT_NEIGHBOUR_LIMIT",
      _.defaultNeighbourLimit,
      (s, v) => s.copy(defaultNeighbourLimit = v)
    ),
    int("MAX_NEIGHBOUR_LIMIT", _.maxNeighbourLimit, (s, v) => s.copy(maxNeighbourLimit = v)),
    int("MAX_NODE_EXPANSIONS", _.maxNodeExpansions, (s, v) => s.copy(maxNodeExpansions = v)),
    int("MAX_STORED_QUERIES", _.maxStoredQueries, (s, v) => s.copy(maxStoredQueries = v)),
    int("MAX_STORED_JOBS", _.maxStoredJobs, (s, v) => s.copy(maxStoredJobs = v)),
    int("MAX_IDEMPOTENCY_KEYS", _.maxIdempotencyKeys, (s, v) => s.copy(maxIdempotencyKeys = v)),
    long("IDEMPOTENCY_TTL_MS", _.idempotencyTtlMs, (s, v) => s.copy(idempotencyTtlMs = v)),
    Field(
      Prefix + "AUTH_SCHEME",
      _.auth.scheme.wire,
      (s, v) =>
        AuthScheme
          .fromWire(v.trim)
          .toRight(
            s"${Prefix}AUTH_SCHEME must be one of ${AuthScheme.values.map(_.wire).mkString(", ")}"
          )
          .map(a => s.copy(auth = s.auth.copy(scheme = a)))
    ),
    Field(
      Prefix + "AUTH_TOKEN_ENV_VAR",
      _.auth.tokenEnvVar,
      (s, v) => Right(s.copy(auth = s.auth.copy(tokenEnvVar = v.trim)))
    ),
    bool("GRAPH_API_ENABLED", _.graphApiEnabled, (s, v) => s.copy(graphApiEnabled = v)),
    // Phase 11 contract: an ABSENT variable means unset (here: no graph run, not ready); a variable
    // that is SET blank or whitespace is refused, never read as unset or defaulted. The value is
    // never echoed (it may be a misplaced secret).
    Field(
      Prefix + "GRAPH_RUN_ID",
      _.graphRunId.getOrElse(""),
      (s, v) =>
        if v.trim.isEmpty then Left(s"${Prefix}GRAPH_RUN_ID is set but blank")
        else Right(s.copy(graphRunId = Some(v.trim))),
      _.graphRunId.isEmpty
    ),
    Field(
      Prefix + "METRICS_REQUIRE_AUTH",
      _.metricsRequireAuth.toString,
      (s, v) =>
        v.trim match
          case "true"  => Right(s.copy(metricsRequireAuth = true))
          case "false" => Right(s.copy(metricsRequireAuth = false))
          case _       => Left(s"${Prefix}METRICS_REQUIRE_AUTH must be true or false")
    )
  )

  /** Every environment variable name [[fromEnv]] reads (names only, never values). */
  val envNames: List[String] = fields.map(_.env)

  /** The environment that reproduces `s` through [[fromEnv]]. */
  def toEnv(s: ServiceSettings): Map[String, String] =
    fields.filterNot(_.unset(s)).map(f => f.env -> f.get(s)).toMap

  /** Settings from an environment lookup (`sys.env.get` in production, a map in tests). Every field
    * is read; a value that does not parse or is out of bounds is an error, never silently replaced
    * by its default.
    */
  def fromEnv(env: String => Option[String]): Either[List[String], ServiceSettings] =
    val (s, errs) = fields.foldLeft((ServiceSettings(), List.empty[String])) {
      case ((acc, es), f) =>
        env(f.env) match
          case None    => (acc, es)
          case Some(v) => f.set(acc, v).fold(e => (acc, es :+ e), n => (n, es))
    }
    val all = errs ++ s.errors
    if all.isEmpty then Right(s) else Left(all)
