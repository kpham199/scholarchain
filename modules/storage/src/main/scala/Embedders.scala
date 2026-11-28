package scholarchain.storage

import java.net.http.{HttpClient, HttpRequest, HttpResponse, HttpTimeoutException}
import java.nio.charset.StandardCharsets.UTF_8
import java.time.Duration
import java.nio.ByteBuffer
import java.util.concurrent.{
  CancellationException,
  CompletableFuture,
  CompletionStage,
  ExecutionException,
  Flow,
  TimeUnit,
  TimeoutException
}
import java.util.concurrent.atomic.{AtomicBoolean, AtomicLong, AtomicReference}
import scholarchain.core.*

/** Voyage AI `input_type` (UNVERIFIED wire values): `document` for the loader, `query` for runtime
  * retrieval.
  */
enum EmbedInputType(val wire: String):
  case Document extends EmbedInputType("document")
  case Query    extends EmbedInputType("query")

/** Vectors of one embed call plus the provider-reported token usage, when the provider sent it. */
final case class EmbedResult(vectors: Seq[Vector[Float]], totalTokens: Option[Long])

/** An [[Embedder]] that can also report provider token usage (read by [[CappedEmbedder]]). */
trait UsageReporting:
  def embedWithUsage(texts: Seq[String]): Either[StoreFailure, EmbedResult]

/** A check that makes no provider request: is the embedder usable at all (key present, provider
  * implemented, budget left)? [[LoaderMain]] runs it before a vector load, so an unusable embedder
  * refuses the stage instead of rejecting every vector.
  */
trait EmbedderPreflight:
  def preflight(): Either[StoreFailure, Unit]

/** Redaction of a secret value from text that may leave the process (errors, logs). */
object Redact:
  val Marker: String = "[REDACTED]"

  /** Bound on response-body excerpts in error messages. */
  val MaxBodyExcerpt: Int = 200

  /** Every occurrence of every non-empty secret replaced with [[Marker]]. */
  def scrub(text: String, secrets: Seq[String]): String =
    secrets.filter(s => s != null && s.nonEmpty).foldLeft(Option(text).getOrElse("")) { (acc, s) =>
      acc.replace(s, Marker)
    }

  /** Scrubbed first, then truncated to [[MaxBodyExcerpt]] characters. */
  def excerpt(text: String, secrets: Seq[String]): String =
    val c = scrub(text, secrets).replaceAll("[\\r\\n]+", " ")
    if c.length > MaxBodyExcerpt then c.take(MaxBodyExcerpt) + "...(truncated)" else c

/** Voyage AI embeddings over the JDK `java.net.http.HttpClient` (no SDK, no new library).
  *
  * UNVERIFIED against Voyage AI's official documentation (not retrieved in this session; no
  * network): the request shape `POST <endpoint>` with JSON
  * `{"input":[...],"model":<id>,"input_type":"document"|"query","output_dimension":<n>}`, the
  * `Authorization: Bearer <key>` header, and the response fields `data[].embedding`, `data[].index`
  * and `usage.total_tokens`. Default dimension 1024 for voyage-4-lite is also UNVERIFIED; the
  * length of every vector is checked at runtime against `embeddingDimensions`.
  *
  * The API key is read at call time from the environment variable NAMED by
  * `settings.embeddingApiKeyEnvVar`, through the injected `env` lookup. It is never stored in a
  * field, never logged, and every response excerpt in an error has it replaced with
  * [[Redact.Marker]]. `toString` names only the model, endpoint, input type and key variable NAME.
  *
  * The response body (2xx or not) is read only up to [[VoyageEmbedder.maxResponseBytes]] for the
  * batch; a longer body is refused Fatal ([[VoyageEmbedder.ResponseTooLarge]]) and not retried.
  *
  * Validation (any failure rejects the whole batch, Fatal): non-JSON; missing `data`, `embedding`
  * or `index`; a count different from the input count; an index that is not an integer, out of
  * range or repeated; a non-number or non-finite element (also after narrowing to Float); a vector
  * whose length is not `embeddingDimensions`; a present `usage.total_tokens` that is not a
  * non-negative integer. Vectors are returned ordered by `index`.
  *
  * Deadline: `requestTimeoutMs` is ONE total deadline per HTTP attempt over the whole exchange
  * (connect, response headers and every body byte). The request goes out with `sendAsync` and a
  * bounded body subscriber ([[VoyageEmbedder.BoundedBody]]) that completes only at body end; the
  * caller waits at most `requestTimeoutMs`, then cancels both the exchange and the subscription. A
  * stalled connection or a slow-dripping body cannot hold the caller (query path) past it.
  *
  * Failure classes per HTTP attempt: 400, 401, 403, 422 and every other non-2xx outside 429/5xx are
  * Fatal; 429, 5xx, connect or I/O failures and deadline timeouts are Retryable; a request that
  * cannot be built (IllegalArgumentException) is Fatal; an interrupt is Fatal and re-sets the
  * thread's interrupt flag. Redirects are never followed (the Authorization header must not travel
  * elsewhere).
  *
  * Retries: the existing storage [[Retry]] with `maxAttempts = models.maxRetries + 1` and the given
  * `baseBackoffMs` (callers pass `storage.retry.baseBackoffMs`). When every attempt failed
  * retryably, the final failure is returned as Fatal ("... after N attempts"), so an outer
  * Retryable-only loop ([[VectorLoader]]'s `retry.run`, rag `RetrievalRetry`) does not retry it
  * again. Worst case per `embed` call: `models.maxRetries + 1` HTTP requests (default 2 + 1 = 3),
  * whatever wraps it.
  *
  * `modelVersion`: no config key for an embedding model version exists, so it is `modelId` unless
  * the caller passes `modelVersionLabel`.
  */
final class VoyageEmbedder(
    settings: ModelClientSettings,
    val inputType: EmbedInputType,
    env: String => Option[String],
    baseBackoffMs: Int,
    sleeper: Sleeper = Sleeper.thread,
    jitter: Jitter = Jitter.random(),
    log: String => Unit = _ => (),
    client: Option[HttpClient] = None,
    modelVersionLabel: Option[String] = None
) extends Embedder
    with UsageReporting
    with EmbedderPreflight:
  require(
    settings.embeddingProvider == EmbeddingProvider.Voyage,
    "VoyageEmbedder needs provider voyage"
  )
  private val endpoint: java.net.URI =
    settings.embeddingEndpoint.getOrElse(
      throw new IllegalArgumentException("voyage provider without an embedding endpoint")
    )

  val modelId: String      = settings.embeddingModelId
  val modelVersion: String = modelVersionLabel.getOrElse(settings.embeddingModelId)
  val dimensions: Int      = settings.embeddingDimensions

  /** Total HTTP attempts per embed call: `models.maxRetries + 1`. */
  val maxAttempts: Int = settings.maxRetries + 1

  private val timeout = Duration.ofMillis(settings.requestTimeoutMs.toLong)
  private val retry = Retry(RetrySettings(maxAttempts, math.max(1, baseBackoffMs)), sleeper, jitter)
  private lazy val http: HttpClient = client.getOrElse(
    HttpClient
      .newBuilder()
      .connectTimeout(timeout)
      .followRedirects(HttpClient.Redirect.NEVER)
      .build()
  )

  override def toString: String =
    s"VoyageEmbedder(model=$modelId, endpoint=$endpoint, inputType=${inputType.wire}, " +
      s"keyEnvVar=${settings.embeddingApiKeyEnvVar})"

  private def key(): Either[StoreFailure, String] =
    env(settings.embeddingApiKeyEnvVar).map(_.trim).filter(_.nonEmpty) match
      case Some(k) => Right(k)
      case None    =>
        Left(
          StoreFailure.Fatal(
            s"voyage API key env var ${settings.embeddingApiKeyEnvVar} is missing or empty"
          )
        )

  def preflight(): Either[StoreFailure, Unit] = key().map(_ => ())

  def embed(texts: Seq[String]): Either[StoreFailure, Seq[Vector[Float]]] =
    embedWithUsage(texts).map(_.vectors)

  def embedWithUsage(texts: Seq[String]): Either[StoreFailure, EmbedResult] =
    if texts.isEmpty then Right(EmbedResult(Vector.empty, Some(0L)))
    else if texts.exists(_ == null) then Left(StoreFailure.Fatal("voyage embed: null input text"))
    else
      key().flatMap { k =>
        var attempts = 0
        retry.run {
          attempts += 1
          log(
            s"voyage embed attempt $attempts/$maxAttempts texts=${texts.size} " +
              s"inputType=${inputType.wire}"
          )
          val r = attemptOnce(texts, k)
          r.left.foreach(f => log(s"voyage embed attempt $attempts failed: ${f.message}"))
          r
        } match
          case Left(f: StoreFailure.Retryable) =>
            Left(
              StoreFailure.Fatal(
                s"voyage embedding failed after $attempts attempts (retries exhausted): ${f.message}"
              )
            )
          case other => other
      }

  private[storage] def requestJson(texts: Seq[String]): String =
    ujson.write(
      ujson.Obj(
        "input"            -> ujson.Arr.from(texts.map(ujson.Str(_))),
        "model"            -> modelId,
        "input_type"       -> inputType.wire,
        "output_dimension" -> dimensions
      )
    )

  /** One HTTP attempt, classified (Retryable or Fatal), never retried here. */
  private[storage] def attemptOnce(
      texts: Seq[String],
      apiKey: String
  ): Either[StoreFailure, EmbedResult] =
    val secrets = Seq(apiKey)
    try
      val req = HttpRequest
        .newBuilder(endpoint)
        .timeout(timeout)
        .header("Content-Type", "application/json")
        .header("Authorization", "Bearer " + apiKey) // UNVERIFIED header shape
        .POST(HttpRequest.BodyPublishers.ofString(requestJson(texts), UTF_8))
        .build()
      val limit = VoyageEmbedder.maxResponseBytes(texts.size, dimensions)
      // E1: one total deadline (`requestTimeoutMs`) on the WHOLE exchange: connect, headers and
      // every body byte. The bounded subscriber completes only at body end (or over the limit),
      // so the future completes only then; on the deadline or an interrupt the exchange is
      // cancelled and the subscription dropped, so a slow-dripping body cannot hold the caller.
      val sub = AtomicReference[VoyageEmbedder.BoundedBody]()
      val fut = http.sendAsync(
        req,
        (_: HttpResponse.ResponseInfo) =>
          val b = VoyageEmbedder.BoundedBody(limit)
          sub.set(b)
          b
      )
      def abort(): Unit =
        fut.cancel(true)
        Option(sub.get()).foreach(_.cancel())
      val resp =
        try fut.get(settings.requestTimeoutMs.toLong, TimeUnit.MILLISECONDS)
        catch
          case _: TimeoutException =>
            abort()
            throw new HttpTimeoutException("total deadline exceeded")
          case e: InterruptedException =>
            abort()
            throw e
          case _: CancellationException =>
            abort()
            throw new HttpTimeoutException("exchange cancelled")
          case e: ExecutionException =>
            abort()
            e.getCause match
              case c: java.io.IOException      => throw c // HttpTimeoutException included
              case c: IllegalArgumentException => throw c
              case c                           =>
                throw new java.io.IOException(s"exchange failed (${c.getClass.getSimpleName})")
      val code = resp.statusCode()
      resp.body() match
        case None =>
          Left(
            StoreFailure.Fatal(
              s"${VoyageEmbedder.ResponseTooLarge} (HTTP $code, over $limit bytes)"
            )
          )
        case Some(bytes) =>
          val body = new String(bytes, UTF_8)
          if code >= 200 && code < 300 then
            VoyageEmbedder.parse(body, texts.size, dimensions, secrets)
          else Left(VoyageEmbedder.statusFailure(code, Redact.excerpt(body, secrets)))
    catch
      case e: HttpTimeoutException =>
        Left(
          StoreFailure.Retryable(
            s"voyage request timed out after ${settings.requestTimeoutMs} ms: " +
              Redact.excerpt(String.valueOf(e.getMessage), secrets)
          )
        )
      case e: java.io.IOException =>
        Left(
          StoreFailure.Retryable(
            s"voyage connect or I/O failure (${e.getClass.getSimpleName}): " +
              Redact.excerpt(String.valueOf(e.getMessage), secrets)
          )
        )
      case _: InterruptedException =>
        Thread.currentThread().interrupt()
        Left(StoreFailure.Fatal("voyage request interrupted"))
      case e: IllegalArgumentException =>
        Left(
          StoreFailure.Fatal(
            "voyage request could not be built: " +
              Redact.excerpt(String.valueOf(e.getMessage), secrets)
          )
        )

object VoyageEmbedder:

  /** Message prefix of the Fatal failure for a response body over [[maxResponseBytes]]. */
  val ResponseTooLarge: String = "voyage response body too large"

  /** Fixed allowance for the envelope (`object`, `model`, `usage`) or an error body: 64 KiB. */
  val ResponseOverheadBytes: Long = 64L * 1024L

  /** Allowance per embedding object (`{"object":"embedding","embedding":[...],"index":n}`). */
  val ResponseBytesPerItem: Long = 256L

  /** Allowance per vector element: a JSON double is at most 24 characters plus a separator; 32. */
  val ResponseBytesPerValue: Long = 32L

  /** Largest response body read for a batch of `n` texts of `dims` dimensions: 64 KiB plus `n` x
    * (256 + 32 x dims), capped below 2 GiB. A larger body is refused Fatal ([[ResponseTooLarge]])
    * without reading the rest.
    */
  def maxResponseBytes(n: Int, dims: Int): Int =
    val b = ResponseOverheadBytes +
      n.toLong * (ResponseBytesPerItem + ResponseBytesPerValue * math.max(0, dims).toLong)
    math.min(b, Int.MaxValue - 8L).toInt

  /** Collects at most `limit` body bytes: completes `Some(bytes)` when the body ends within the
    * limit, `None` (and cancels the subscription) as soon as it passes it. `cancel()` (the deadline
    * path) drops the subscription and cancels the result. It is safe before `onSubscribe`: the
    * cancelled flag makes a later `onSubscribe` cancel the subscription instead of requesting.
    */
  final class BoundedBody(limit: Int) extends HttpResponse.BodySubscriber[Option[Array[Byte]]]:
    private val result    = CompletableFuture[Option[Array[Byte]]]()
    private val sub       = AtomicReference[Flow.Subscription]()
    private val cancelled = AtomicBoolean(false)
    private val buf       = java.io.ByteArrayOutputStream()
    private var over      = false

    def getBody(): CompletionStage[Option[Array[Byte]]] = result

    def onSubscribe(s: Flow.Subscription): Unit =
      if !sub.compareAndSet(null, s) then s.cancel()
      else if cancelled.get() then s.cancel()
      else s.request(Long.MaxValue)

    def onNext(items: java.util.List[ByteBuffer]): Unit = synchronized {
      if !over && !cancelled.get() then
        val it = items.iterator()
        while !over && it.hasNext do
          val bb = it.next()
          val n  = bb.remaining()
          if buf.size().toLong + n > limit then over = true
          else
            val a = new Array[Byte](n)
            bb.get(a)
            buf.write(a)
        if over then
          Option(sub.get()).foreach(_.cancel())
          result.complete(None)
          ()
    }

    def onError(t: Throwable): Unit =
      result.completeExceptionally(t)
      ()

    def onComplete(): Unit = synchronized {
      result.complete(Some(buf.toByteArray))
      ()
    }

    /** Idempotent. Races with `onSubscribe` are safe: set the flag first, then cancel whatever
      * subscription is already there; `onSubscribe` stores first, then checks the flag.
      */
    def cancel(): Unit =
      cancelled.set(true)
      Option(sub.get()).foreach(_.cancel())
      result.cancel(true)
      ()

  /** HTTP status to failure class: 429 and 5xx Retryable; everything else non-2xx Fatal (400, 401,
    * 403 and 422 explicitly).
    */
  def statusFailure(code: Int, excerpt: String): StoreFailure =
    val msg = s"voyage HTTP $code: $excerpt"
    if code == 429 || (code >= 500 && code <= 599) then StoreFailure.Retryable(msg)
    else StoreFailure.Fatal(msg)

  private def bad(msg: String): Left[StoreFailure, Nothing] =
    Left(StoreFailure.Fatal(s"voyage response rejected: $msg"))

  /** Parse and validate a 2xx body (see the class comment). Errors never echo the vectors. */
  def parse(
      body: String,
      expected: Int,
      dimensions: Int,
      secrets: Seq[String]
  ): Either[StoreFailure, EmbedResult] =
    val json =
      try Right(ujson.read(body))
      catch
        case scala.util.control.NonFatal(_) =>
          bad(s"not JSON: ${Redact.excerpt(body, secrets)}")
    json.flatMap {
      case root: ujson.Obj =>
        for
          data <- root.value.get("data") match
            case Some(ujson.Arr(xs)) => Right(xs.toList)
            case _                   => bad("missing or non-array data")
          _ <-
            if data.size != expected then bad(s"${data.size} embeddings for $expected inputs")
            else Right(())
          items <- data.zipWithIndex.traverse((d, i) => item(d, i, expected, dimensions))
          _     <-
            val dup = items.groupBy(_._1).collect { case (k, g) if g.size > 1 => k }
            if dup.nonEmpty then bad(s"duplicate index ${dup.toList.sorted.mkString(",")}")
            else Right(())
          tokens <- usage(root)
        yield EmbedResult(items.sortBy(_._1).map(_._2).toVector, tokens)
      case _ => bad("top level is not an object")
    }

  private def item(
      d: ujson.Value,
      pos: Int,
      expected: Int,
      dimensions: Int
  ): Either[StoreFailure, (Int, Vector[Float])] =
    d match
      case o: ujson.Obj =>
        for
          idx <- o.value.get("index") match
            case Some(ujson.Num(n)) if n.isWhole && n >= 0 && n < expected => Right(n.toInt)
            case Some(ujson.Num(n)) => bad(s"data[$pos].index $n out of range 0..${expected - 1}")
            case _                  => bad(s"data[$pos].index missing or not a number")
          raw <- o.value.get("embedding") match
            case Some(ujson.Arr(xs)) => Right(xs)
            case _                   => bad(s"data[$pos].embedding missing or not an array")
          _ <-
            if raw.size != dimensions then
              bad(s"data[$pos].embedding has ${raw.size} values, configured $dimensions")
            else Right(())
          vec <- raw.toList.traverse {
            case ujson.Num(x) if !x.isNaN && !x.isInfinite =>
              val f = x.toFloat
              if f.isNaN || f.isInfinite then bad(s"data[$pos].embedding has a non-finite value")
              else Right(f)
            case ujson.Num(_) => bad(s"data[$pos].embedding has a non-finite value")
            case _            => bad(s"data[$pos].embedding has a non-number element")
          }
        yield (idx, vec.toVector)
      case _ => bad(s"data[$pos] is not an object")

  private def usage(root: ujson.Obj): Either[StoreFailure, Option[Long]] =
    root.value.get("usage") match
      case None | Some(ujson.Null) => Right(None)
      case Some(u: ujson.Obj)      =>
        u.value.get("total_tokens") match
          case None | Some(ujson.Null)                               => Right(None)
          case Some(ujson.Num(n)) if n.isWhole && n >= 0 && n < 9e15 => Right(Some(n.toLong))
          case _ => bad("usage.total_tokens is not a non-negative integer")
      case _ => bad("usage is not an object")

/** The Bedrock embedding provider: selectable through config, never implemented. Every call fails
  * Fatal with [[FailClosedEmbedder.Message]] and never touches the network.
  */
final class FailClosedEmbedder(val modelId: String, val dimensions: Int)
    extends Embedder
    with UsageReporting
    with EmbedderPreflight:
  val modelVersion: String                    = modelId
  private def no                              = Left(StoreFailure.Fatal(FailClosedEmbedder.Message))
  def preflight(): Either[StoreFailure, Unit] = no
  def embed(texts: Seq[String])               = no
  def embedWithUsage(texts: Seq[String])      = no
  override def toString: String               = s"FailClosedEmbedder(model=$modelId)"

object FailClosedEmbedder:
  val Message: String = "bedrock embedding not implemented; quota denied (UNVERIFIED for live use)"

/** Provider switch over `models.embeddingProvider`. */
object Embedders:
  def fromSettings(
      settings: ModelClientSettings,
      inputType: EmbedInputType,
      env: String => Option[String],
      baseBackoffMs: Int,
      sleeper: Sleeper = Sleeper.thread,
      jitter: Jitter = Jitter.random(),
      log: String => Unit = _ => (),
      client: Option[HttpClient] = None
  ): Embedder =
    settings.embeddingProvider match
      case EmbeddingProvider.Voyage =>
        VoyageEmbedder(settings, inputType, env, baseBackoffMs, sleeper, jitter, log, client)
      case EmbeddingProvider.Bedrock =>
        FailClosedEmbedder(settings.embeddingModelId, settings.embeddingDimensions)

/** Shared, thread-safe embedding token budget (`limits.maxEmbedTokens`).
  *
  * "Per run" means per process: each [[LoaderMain]] run creates one budget, and each service
  * process creates one budget at start-up and shares it across all its requests. A process restart
  * starts a fresh budget; nothing is persisted.
  */
final class EmbedBudget(val maxEmbedTokens: Long):
  require(maxEmbedTokens >= 1, "maxEmbedTokens must be >= 1")
  private val usedRef = AtomicLong(0L)

  def used: Long      = usedRef.get()
  def remaining: Long = math.max(0L, maxEmbedTokens - used)

  /** Atomically adds `n` when `used + n <= maxEmbedTokens`; false (and nothing added) otherwise. */
  private[storage] def tryReserve(n: Long): Boolean =
    @annotation.tailrec
    def loop(): Boolean =
      val cur  = usedRef.get()
      val next = if n > Long.MaxValue - cur then Long.MaxValue else cur + n
      if next > maxEmbedTokens then false
      else if usedRef.compareAndSet(cur, next) then true
      else loop()
    loop()

  private[storage] def adjust(delta: Long): Unit = { usedRef.addAndGet(delta); () }

  override def toString: String = s"EmbedBudget(used=$used, cap=$maxEmbedTokens)"

/** Caps embedding spend with a shared [[EmbedBudget]].
  *
  *   - Before each call the estimate (sum over texts of UTF-8 bytes / 3, rounded up) is reserved
  *     atomically; if the budget is already spent (`used >= cap`) or `used + estimate` would exceed
  *     the cap, the call is refused Fatal with exactly [[CappedEmbedder.CapReached]] and the
  *     underlying embedder is not called (no HTTP request).
  *   - The estimate is NOT an upper bound on provider tokens: a tokenizer can emit more than one
  *     token per 3 UTF-8 bytes (for example some non-Latin scripts, digits or punctuation runs).
  *   - After a successful call that reports `usage.total_tokens`, the reservation is replaced by
  *     the reported count; otherwise (no usage, or a failed call) the estimate stays charged.
  *   - So the cap is soft by at most one batch: a call admitted under the cap can leave `used`
  *     above it by that batch's (reported - estimate). Every later call (and [[preflight]]) is then
  *     refused before any request.
  *   - Retried HTTP attempts inside one underlying call are charged once (whether a provider bills
  *     failed attempts is UNVERIFIED).
  */
final class CappedEmbedder(val underlying: Embedder, val budget: EmbedBudget)
    extends Embedder
    with UsageReporting
    with EmbedderPreflight:
  def modelId: String      = underlying.modelId
  def modelVersion: String = underlying.modelVersion
  def dimensions: Int      = underlying.dimensions

  def preflight(): Either[StoreFailure, Unit] =
    val inner = underlying match
      case p: EmbedderPreflight => p.preflight()
      case _                    => Right(())
    inner.flatMap(_ =>
      if budget.remaining <= 0L then Left(StoreFailure.Fatal(CappedEmbedder.CapReached))
      else Right(())
    )

  def embed(texts: Seq[String]): Either[StoreFailure, Seq[Vector[Float]]] =
    embedWithUsage(texts).map(_.vectors)

  def embedWithUsage(texts: Seq[String]): Either[StoreFailure, EmbedResult] =
    val est = CappedEmbedder.estimate(texts)
    if budget.remaining <= 0L || !budget.tryReserve(est) then
      Left(StoreFailure.Fatal(CappedEmbedder.CapReached))
    else
      val r = underlying match
        case u: UsageReporting => u.embedWithUsage(texts)
        case e                 => e.embed(texts).map(EmbedResult(_, None))
      r.foreach(_.totalTokens.foreach(t => budget.adjust(t - est)))
      r

  override def toString: String = s"CappedEmbedder($underlying, $budget)"

object CappedEmbedder:
  val CapReached: String = "embedding token cap reached"

  /** Sum over texts of ceil(UTF-8 bytes / 3). */
  def estimate(texts: Seq[String]): Long =
    texts.iterator.map(t => (Option(t).getOrElse("").getBytes(UTF_8).length.toLong + 2L) / 3L).sum
