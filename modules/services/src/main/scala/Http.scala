package scholarchain.services

import com.sun.net.httpserver.{HttpExchange, HttpServer}
import java.io.{ByteArrayOutputStream, InputStream}
import java.net.{InetSocketAddress, URLDecoder}
import java.nio.charset.StandardCharsets.UTF_8
import java.util.concurrent.{
  Callable,
  CompletableFuture,
  LinkedBlockingQueue,
  RejectedExecutionException,
  RejectedExecutionHandler,
  Semaphore,
  SynchronousQueue,
  ThreadFactory,
  ThreadPoolExecutor,
  TimeUnit
}
import java.util.concurrent.atomic.AtomicInteger
import scala.jdk.CollectionConverters.*

/** One parsed request, as handed to a route. Path parameters are percent-decoded; the body is
  * already bounded by `maxBodyBytes`. Header values are reachable only through `header`, so a route
  * cannot log the whole header map by accident.
  */
final case class Request(
    method: String,
    routeName: String,
    params: Map[String, String],
    query: Map[String, List[String]],
    header: String => List[String],
    body: Array[Byte],
    requestId: String,
    traceId: String
)

enum Body:
  case Json(value: ujson.Value)
  case Text(value: String, contentType: String)

final case class Response(status: Int, body: Body, headers: List[(String, String)] = Nil):
  def withHeader(h: (String, String)): Response = copy(headers = headers :+ h)

object Response:
  def json(status: Int, v: ujson.Value, headers: (String, String)*): Response =
    Response(status, Body.Json(v), headers.toList)

type Handler = Request => Either[ApiError, Response]

/** One route: method, path template (`{name}` segments are parameters), a fixed name used for
  * metrics and logs, whether it needs authentication, and whether it takes a JSON body.
  */
final case class Route(
    method: String,
    pattern: String,
    authRequired: Boolean,
    jsonBody: Boolean,
    handler: Handler,
    probe: Boolean = false
):
  val parts: List[String] = pattern.split("/").toList.drop(1)
  def name: String        = s"$method $pattern"

  def matchPath(segs: List[String]): Option[Map[String, String]] =
    if segs.size != parts.size then None
    else
      parts.zip(segs).foldLeft(Option(Map.empty[String, String])) {
        case (None, _)                                                 => None
        case (Some(m), (p, s)) if p.startsWith("{") && p.endsWith("}") =>
          Some(m + (p.drop(1).dropRight(1) -> s))
        case (Some(m), (p, s)) => Option.when(p == s)(m)
      }

/** Path routing with a method allowlist: a path that exists but not for the method is a 405 with an
  * `Allow` header listing the methods it does accept; an unknown path is a 404.
  */
final class Router(val routes: List[Route]):
  require(
    routes.map(r => (r.method, r.pattern)).distinct.size == routes.size,
    "duplicate route"
  )

  def resolve(method: String, segs: List[String]): Either[ApiError, (Route, Map[String, String])] =
    val byPath = routes.flatMap(r => r.matchPath(segs).map(r -> _))
    if byPath.isEmpty then Left(ApiError(ErrorCode.NotFound, "no such resource"))
    else
      byPath.find(_._1.method == method) match
        case Some(hit) => Right(hit)
        case None      =>
          val allow = byPath.map(_._1.method).distinct.sorted.mkString(", ")
          Left(
            ApiError(
              ErrorCode.MethodNotAllowed,
              s"method ${ApiError.echo(method, 16)} is not allowed here",
              ujson.Obj("allow" -> allow),
              List("Allow"      -> allow)
            )
          )

object HttpSupport:
  val JsonType = "application/json; charset=utf-8"

  private val RequestIdPattern   = "[A-Za-z0-9._-]{1,64}".r
  private val TraceParentPattern = "00-([0-9a-f]{32})-([0-9a-f]{16})-[0-9a-f]{2}".r

  /** The caller's `X-Request-Id` when it is a safe token, otherwise a new random one. */
  def requestId(header: String => List[String]): String =
    header("X-Request-Id") match
      case List(v) if RequestIdPattern.matches(v) => v
      case _                                      => RandomIds.hex(16)

  /** The trace ID of a valid W3C `traceparent` header, otherwise a new random one. */
  def traceId(header: String => List[String]): String =
    header("traceparent") match
      case List(TraceParentPattern(t, _)) if t != "0" * 32 => t
      case _                                               => RandomIds.hex(16)

  /** Percent-decodes one path segment ('+' stays '+'); None when the encoding is malformed or the
    * result has control characters.
    */
  def decodeSegment(s: String): Option[String] =
    try
      Some(URLDecoder.decode(s.replace("+", "%2B"), UTF_8))
        .filterNot(_.exists(Character.isISOControl))
    catch case _: IllegalArgumentException => None

  /** The percent-decoded path segments, or None (answered 404 like an unknown path) when there is
    * no leading `/`, an empty segment (`//`, a trailing `/`), malformed percent-encoding or a
    * control character. Routes match these DECODED segments exactly and case-sensitively, so
    * `/v1/gr%61ph` is `/v1/graph`, while `/v1/GRAPH` is an unknown path. Dot segments (`.`, `..`,
    * also as `%2e`) are NEVER resolved: they stay literal segments, which match no literal route
    * segment, so `/v1/./graph` or `/v1/x/../graph` can never be routed as `/v1/graph`; in a
    * parameter position they are an ordinary value that the route's ID validation refuses.
    */
  def segments(rawPath: String): Option[List[String]] =
    val p = Option(rawPath).getOrElse("")
    if !p.startsWith("/") then None
    else if p == "/" then Some(Nil)
    else
      val raw = p.drop(1).split("/", -1).toList
      if raw.exists(_.isEmpty) then None
      else
        val dec = raw.map(decodeSegment)
        if dec.exists(_.isEmpty) then None else Some(dec.flatten)

  def query(raw: String): Either[ApiError, Map[String, List[String]]] =
    if raw == null || raw.isEmpty then Right(Map.empty)
    else
      try
        Right(
          raw
            .split("&")
            .toList
            .filter(_.nonEmpty)
            .map { kv =>
              val i      = kv.indexOf('=')
              val (k, v) = if i < 0 then (kv, "") else (kv.substring(0, i), kv.substring(i + 1))
              URLDecoder.decode(k, UTF_8) -> URLDecoder.decode(v, UTF_8)
            }
            .groupMap(_._1)(_._2)
        )
      catch
        case _: IllegalArgumentException =>
          Left(
            ApiError(ErrorCode.InvalidParameter, "the query string is not valid percent-encoding")
          )

  /** `application/json`, optionally with `charset=utf-8` (any case). Nothing else is accepted. */
  def isJson(contentType: List[String]): Boolean =
    contentType match
      case List(v) =>
        val parts = v.split(";").map(_.trim.toLowerCase(java.util.Locale.ROOT)).toList
        parts.headOption.contains("application/json") &&
        parts.tail.forall(p => p == "charset=utf-8" || p == "charset=\"utf-8\"")
      case _ => false

  /** Reads at most `max` bytes. The limit is enforced on the bytes actually read: a declared
    * `Content-Length` over the limit is refused early, but a smaller or missing one (chunked) is
    * never trusted.
    */
  def readBounded(
      in: InputStream,
      declared: List[String],
      max: Int
  ): Either[ApiError, Array[Byte]] =
    def tooLarge =
      ApiError(
        ErrorCode.PayloadTooLarge,
        s"the request body is larger than $max bytes",
        ujson.Obj("maxBodyBytes" -> max)
      )
    val declaredLen = declared.headOption.flatMap(_.trim.toLongOption)
    if declaredLen.exists(_ > max) then Left(tooLarge)
    else
      val out = new ByteArrayOutputStream()
      val buf = new Array[Byte](4096)
      @annotation.tailrec
      def loop(total: Int): Either[ApiError, Array[Byte]] =
        val n = in.read(buf, 0, math.min(buf.length, max + 1 - total))
        if n < 0 then Right(out.toByteArray)
        else
          out.write(buf, 0, n)
          if total + n > max then Left(tooLarge) else loop(total + n)
      loop(0)

/** Thrown out of the handler on purpose after a response has been written and flushed for a request
  * whose unread body is too large to drain (over `drainLimitBytes`) or did not arrive within
  * `drainTimeoutMs`. The JDK server then closes the connection without draining
  * (`ServerImpl.Exchange.run`: an exception before the response stream is closed means
  * `closeConnection`), so a client that declares a body and stalls cannot pin the worker. The
  * exchange is then finished off the worker (its response stream closed once the connection is
  * gone), so the JDK's in-flight exchange count does not leak and `stop(grace)` does not wait.
  */
private final class AbortConnection
    extends RuntimeException("connection closed after response; unread body", null, false, false)

/** The HTTP server: the JDK's built-in `com.sun.net.httpserver` (module `jdk.httpserver`), no
  * third-party server.
  *
  * Threads and admission:
  *   - exchanges ALWAYS run on the request pool (`requestThreads` threads), never on the JDK
  *     dispatcher thread. The pool's queue is unbounded, so it never rejects while the server runs
  *     (the server is stopped before the pool, so the rejection handler is reached only for an
  *     exchange dispatched during shutdown; that connection is closed by `server.stop`);
  *   - admission control happens ON the worker, after the JDK has read the request line and the
  *     headers: at most `requestThreads - probeReserveThreads` requests other than `/healthz` and
  *     `/readyz` run at once; a request over that is answered at once with 503 `overloaded` and
  *     `Retry-After`, without reading its body. The probe reserve therefore protects the probes
  *     only against ADMITTED work. Before admission, the JDK reads the request line and headers on
  *     a worker with no per-server deadline (com.sun.net.httpserver has none: its read limits are
  *     JVM-wide system properties, `sun.net.httpserver.maxReqTime` and friends, read once per JVM),
  *     so clients that stall their request line or headers can still occupy workers. An admitted
  *     request that stalls its body also holds its worker. Deployments need a buffering load
  *     balancer with connection limits in front;
  *   - a response to a request whose body was not read to the end (413, shed 503, 401, 415, ...)
  *     carries `Connection: close`. A small remainder (at most `drainLimitBytes`, chunked bodies
  *     included) is drained on a drain thread within `drainTimeoutMs`, then the connection closes
  *     cleanly, so clients and load balancers reliably read the 4xx or 503 (no TCP reset). A larger
  *     declared body, or one that does not arrive in time, is aborted without draining
  *     ([[AbortConnection]]): a stalled upload holds a worker for at most `drainTimeoutMs`.
  *
  * Order of checks: path decoding, then AUTHENTICATION for every path that is not a public route
  * (so an unauthenticated caller learns nothing from 404, 405 or `Allow`), then routing (exact,
  * case-sensitive method; 404 or 405 with `Allow`), admission, `Content-Type` (415) and the bounded
  * body (413) for routes that take a JSON body. Every response carries `X-Request-Id` and
  * `X-Trace-Id`, JSON content type and `no-store`. A handler exception is a 500 `internal_error`
  * whose body names nothing internal; the log line holds the request ID, the route template, the
  * status and the exception class only. Whatever happens, including a fatal error, the admission
  * permit is released and the exchange is closed (or the connection aborted) in one `finally`.
  */
final class ApiServer(
    settings: ServiceSettings,
    router: Router,
    auth: Authenticator,
    metrics: Metrics
):
  private val logger = System.getLogger("scholarchain.services.http")

  private def daemonFactory(prefix: String): ThreadFactory =
    val n = new AtomicInteger()
    r =>
      val t = new Thread(r, s"$prefix-${n.incrementAndGet()}")
      t.setDaemon(true)
      t

  // reached only for an exchange dispatched while the pool shuts down (after server.stop, which
  // closes every connection itself); counted, never run on the dispatcher
  private val onRejected: RejectedExecutionHandler = (_, _) =>
    metrics.inc("scholarchain_http_rejected_after_shutdown_total")

  val pool: ThreadPoolExecutor = new ThreadPoolExecutor(
    settings.requestThreads,
    settings.requestThreads,
    60L,
    TimeUnit.SECONDS,
    new LinkedBlockingQueue[Runnable](),
    daemonFactory("scholarchain-http"),
    onRejected
  )

  /** In-flight requests other than the probes. */
  private val admission = new Semaphore(settings.admissionPermits)

  def inFlight: Int = settings.admissionPermits - admission.availablePermits()

  private val server: HttpServer =
    HttpServer.create(
      new InetSocketAddress(settings.bindHost, settings.port),
      settings.requestQueueCapacity
    )
  server.createContext("/", ex => handle(ex))
  server.setExecutor(pool)

  def start(): Unit = server.start()

  /** The bound port (useful with port 0). */
  def port: Int = server.getAddress.getPort

  def stop(graceSeconds: Int): Unit =
    server.stop(math.max(0, graceSeconds))
    pool.shutdown()
    pool.awaitTermination(math.max(1, graceSeconds).toLong, TimeUnit.SECONDS)
    drainPool.shutdownNow()

  private val publicPaths: List[Route] = router.routes.filterNot(_.authRequired)

  /** The request declares a body (a positive Content-Length, or any Transfer-Encoding). */
  private def declaresBody(header: String => List[String]): Boolean =
    header("Transfer-Encoding").nonEmpty ||
      header("Content-Length").headOption.flatMap(_.trim.toLongOption).exists(_ > 0)

  /** Drains small unread bodies under a deadline and finishes aborted exchanges, OFF the request
    * workers. Bounded: a full pool means no drain (the exchange is aborted at once).
    */
  private val drainPool = new ThreadPoolExecutor(
    0,
    math.max(2, settings.requestThreads * 2),
    30L,
    TimeUnit.SECONDS,
    new SynchronousQueue[Runnable](),
    daemonFactory("scholarchain-http-drain")
  )

  /** Reads `in` to its end; false when more than `limit` bytes remain. */
  private def readToEnd(in: InputStream, limit: Long): Boolean =
    val buf = new Array[Byte](8192)
    @annotation.tailrec
    def loop(total: Long): Boolean =
      val n = in.read(buf, 0, math.min(buf.length.toLong, limit + 1 - total).toInt)
      if n < 0 then true
      else if total + n > limit then false
      else loop(total + n)
    if limit < 0 then false else loop(0)

  /** Handles a request body that was not read to its end, before the response is written:
    *
    *   - a declared Content-Length over `drainLimitBytes` is not drained (abort);
    *   - otherwise (including chunked bodies) up to `drainLimitBytes` more bytes are read on a
    *     drain thread, and the worker waits at most `drainTimeoutMs`. Reaching the end of the body
    *     in time means a clean close (the client reliably receives its 401, 413, 415 or 503); too
    *     much, too slow or a read error means abort.
    *
    * Returns whether to abort, and the decision handle the caller completes AFTER writing the
    * response: on abort the drain thread then closes the response stream, which finishes the JDK
    * exchange once the connection is closed (no in-flight count leak).
    */
  private def settleUnreadBody(
      ex: HttpExchange,
      header: String => List[String]
  ): (Boolean, Option[CompletableFuture[java.lang.Boolean]]) =
    val declared             = header("Content-Length").headOption.flatMap(_.trim.toLongOption)
    val chunked              = header("Transfer-Encoding").nonEmpty
    val tooBig               = !chunked && declared.exists(_ > settings.drainLimitBytes)
    val drained              = new CompletableFuture[java.lang.Boolean]()
    val decision             = new CompletableFuture[java.lang.Boolean]()
    val task: Callable[Unit] = () =>
      if !tooBig then
        val ok =
          try readToEnd(ex.getRequestBody, settings.drainLimitBytes.toLong)
          catch case scala.util.control.NonFatal(_) => false
        drained.complete(ok)
      val abort =
        try decision.get(60, TimeUnit.SECONDS).booleanValue
        catch case scala.util.control.NonFatal(_) => false
      if abort then
        // blocks only until the JDK has closed the connection; then the exchange is finished
        try ex.getResponseBody.close()
        catch case scala.util.control.NonFatal(_) => ()
    val submitted =
      try
        drainPool.submit(task)
        true
      catch case _: RejectedExecutionException => false
    if !submitted then
      metrics.inc("scholarchain_http_drain_pool_full_total")
      (true, None)
    else if tooBig then (true, Some(decision))
    else
      val ok =
        try drained.get(settings.drainTimeoutMs, TimeUnit.MILLISECONDS).booleanValue
        catch case scala.util.control.NonFatal(_) => false
      if ok then metrics.inc("scholarchain_http_drained_unread_body_total")
      (!ok, Some(decision))

  private def handle(ex: HttpExchange): Unit =
    var admitted = false
    var finisher = Option.empty[CompletableFuture[java.lang.Boolean]]
    var abort    = false
    try
      val started                        = System.nanoTime()
      val header: String => List[String] =
        n => Option(ex.getRequestHeaders.get(n)).map(_.asScala.toList).getOrElse(Nil)
      val rid          = HttpSupport.requestId(header)
      val tid          = HttpSupport.traceId(header)
      val method       = Option(ex.getRequestMethod).getOrElse("")
      var routeName    = "unmatched"
      var bodyRead     = false
      def unauthorized =
        ApiError(
          ErrorCode.Unauthorized,
          "missing or invalid credentials",
          ujson.Obj(),
          List(auth.challenge)
        )
      val result: Either[ApiError, Response] =
        try
          for
            segs <- HttpSupport
              .segments(ex.getRequestURI.getRawPath)
              .toRight(ApiError(ErrorCode.NotFound, "no such resource"))
            public = publicPaths.exists(_.matchPath(segs).isDefined)
            _   <- Either.cond(public || auth.check(header), (), unauthorized)
            hit <- router.resolve(method, segs)
            route  = hit._1
            params = hit._2
            _ <-
              routeName = route.name
              if route.authRequired && !auth.check(header) then Left(unauthorized)
              else if route.probe then Right(())
              else if admission.tryAcquire() then
                admitted = true
                Right(())
              else
                metrics.inc("scholarchain_http_shed_total")
                Left(
                  ApiError.withRetryAfter(
                    ErrorCode.Overloaded,
                    "the server is at capacity; retry later",
                    1
                  )
                )
            q    <- HttpSupport.query(ex.getRequestURI.getRawQuery)
            body <-
              if !route.jsonBody then Right(Array.emptyByteArray)
              else if !HttpSupport.isJson(header("Content-Type")) then
                Left(
                  ApiError(
                    ErrorCode.UnsupportedMediaType,
                    "the request body must be application/json (UTF-8)"
                  )
                )
              else
                val b = HttpSupport.readBounded(
                  ex.getRequestBody,
                  header("Content-Length"),
                  settings.maxBodyBytes
                )
                bodyRead = b.isRight // Right only after the stream reached its end
                b
            resp <- route.handler(Request(method, route.name, params, q, header, body, rid, tid))
          yield resp
        catch
          case scala.util.control.NonFatal(e) =>
            logger.log(
              System.Logger.Level.ERROR,
              s"requestId=$rid route=$routeName handler failed: ${e.getClass.getName}"
            )
            Left(ApiError(ErrorCode.Internal, "the request could not be completed"))
      val resp0 = result.fold(
        e => Response(e.status, Body.Json(e.body(rid, tid)), e.headers),
        identity
      )
      val unread = declaresBody(header) && !bodyRead
      if unread then
        val (ab, dec) = settleUnreadBody(ex, header)
        abort = ab
        finisher = dec
      // an unread body always ends the connection after this response, cleanly or by abort
      val resp   = if unread then resp0.withHeader("Connection" -> "close") else resp0
      val status = write(ex, resp, rid, tid)
      val ms     = (System.nanoTime() - started) / 1000000L
      metrics.inc(
        "scholarchain_http_requests_total",
        "route"  -> routeName,
        "status" -> status.toString
      )
      metrics.observeMillis("scholarchain_http_request_duration_ms", ms)
      logger.log(
        System.Logger.Level.INFO,
        s"requestId=$rid traceId=$tid route=$routeName status=$status durationMs=$ms"
      )
    finally
      if admitted then admission.release()
      finisher.foreach(_.complete(abort))
      if !abort then ex.close()
    if abort then
      metrics.inc("scholarchain_http_aborted_unread_body_total")
      throw AbortConnection()

  /** Writes the response and flushes it. The exchange is NOT closed here (see [[handle]]). */
  private def write(ex: HttpExchange, r: Response, rid: String, tid: String): Int =
    try
      val (bytes, ctype) = r.body match
        case Body.Json(v)    => (ujson.write(v).getBytes(UTF_8), HttpSupport.JsonType)
        case Body.Text(s, c) => (s.getBytes(UTF_8), c)
      val h = ex.getResponseHeaders
      h.set("Content-Type", ctype)
      h.set("X-Request-Id", rid)
      h.set("X-Trace-Id", tid)
      h.set("Cache-Control", "no-store")
      h.set("X-Content-Type-Options", "nosniff")
      r.headers.foreach((k, v) => h.set(k, v))
      ex.sendResponseHeaders(r.status, if bytes.isEmpty then -1 else bytes.length.toLong)
      if bytes.nonEmpty then
        val os = ex.getResponseBody
        os.write(bytes)
        os.flush()
      r.status
    catch
      case scala.util.control.NonFatal(e) =>
        logger.log(
          System.Logger.Level.WARNING,
          s"requestId=$rid response not written: ${e.getClass.getName}"
        )
        r.status
