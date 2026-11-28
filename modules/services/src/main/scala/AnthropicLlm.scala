package scholarchain.services

import java.net.URI
import java.net.http.{HttpClient, HttpRequest, HttpResponse, HttpTimeoutException}
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.ByteBuffer
import java.time.Duration
import java.util.concurrent.{
  CancellationException,
  CompletableFuture,
  CompletionStage,
  ExecutionException,
  Flow,
  TimeUnit,
  TimeoutException
}
import java.util.concurrent.atomic.{AtomicLong, AtomicReference}
import scholarchain.core.{GenerationProvider, ModelClientSettings, RetrySettings, SpendCaps}
import scholarchain.rag.{LlmFailure, LlmPort, LlmRequest, LlmResponse}
import scholarchain.storage.{Jitter, Redact, Retry, Sleeper, StoreFailure}

/** A check that makes no provider request: can the generation adapter be used at all (provider
  * implemented, key present, budget left)? `/readyz` runs it on every probe. The reason never holds
  * a key value.
  */
trait LlmPreflight:
  def preflight(): Either[String, Unit]

/** Shared, thread-safe generation spend budget (`limits.maxModelCalls`, `limits.maxInputTokens`,
  * `limits.maxOutputTokens`).
  *
  * "Per run" means per process: [[ServiceMain]] creates one budget at start-up and every request of
  * that process shares it. A restart starts a fresh budget; nothing is persisted, so this is NOT a
  * global spend limit (the spend limit configured with the provider is the true hard cap; see
  * [[SpendCaps]]).
  */
final class GenerationBudget(val caps: SpendCaps):
  require(caps != null, "spend caps are required")
  require(
    caps.maxModelCalls >= 1 && caps.maxInputTokens >= 1 && caps.maxOutputTokens >= 1,
    "spend caps must be >= 1"
  )
  private val callsRef = AtomicLong(0L)
  private val inRef    = AtomicLong(0L)
  private val outRef   = AtomicLong(0L)

  def calls: Long        = callsRef.get()
  def inputTokens: Long  = inRef.get()
  def outputTokens: Long = outRef.get()

  /** True while every counter is strictly below its cap. */
  def hasRoom: Boolean =
    calls < caps.maxModelCalls && inputTokens < caps.maxInputTokens &&
      outputTokens < caps.maxOutputTokens

  private def tryAdd(ref: AtomicLong, n: Long, cap: Long): Boolean =
    @annotation.tailrec
    def loop(): Boolean =
      val cur  = ref.get()
      val next = if n > Long.MaxValue - cur then Long.MaxValue else cur + n
      if next > cap then false
      else if ref.compareAndSet(cur, next) then true
      else loop()
    loop()

  /** Reserves one HTTP request; false (nothing added) when the call cap is reached. */
  private[services] def tryReserveCall(): Boolean = tryAdd(callsRef, 1L, caps.maxModelCalls.toLong)

  /** Atomically reserves both token estimates, or neither. */
  private[services] def tryReserveTokens(in: Long, out: Long): Boolean = synchronized {
    if inputTokens + in > caps.maxInputTokens || outputTokens + out > caps.maxOutputTokens then
      false
    else
      inRef.addAndGet(in)
      outRef.addAndGet(out)
      true
  }

  private[services] def adjust(inDelta: Long, outDelta: Long): Unit = synchronized {
    inRef.addAndGet(inDelta)
    outRef.addAndGet(outDelta)
    ()
  }

  override def toString: String =
    s"GenerationBudget(calls=$calls/${caps.maxModelCalls}, inputTokens=$inputTokens/" +
      s"${caps.maxInputTokens}, outputTokens=$outputTokens/${caps.maxOutputTokens})"

/** Anthropic Messages API generation adapter for the rag [[LlmPort]], over the JDK
  * `java.net.http.HttpClient` (no SDK, no new library). Owned by service-engineer (docs/agents.md
  * section 3.1); generation calls are made only in `modules/services`.
  *
  * UNVERIFIED against Anthropic's official documentation (not retrieved in this session; no
  * network): `POST <endpoint>` with headers `x-api-key: <key>`, `anthropic-version: 2023-06-01` and
  * `content-type: application/json`; request `{"model", "max_tokens", "system", "messages":
  * [{"role":"user","content": <untrustedData>}]}`; response fields `content[].type`/`.text`,
  * `stop_reason` and `usage.input_tokens`/`usage.output_tokens`; HTTP 529 as "overloaded".
  *
  * Separation of instructions and data (the [[LlmRequest]] contract): `instructions` goes ONLY into
  * `system`, `untrustedData` ONLY into the one user message; they are never concatenated.
  *
  * Model: the model ID comes from config only (`models.generationModelId`). A request whose
  * `modelId` differs from it is refused Fatal, and the configured ID must name a Haiku-class model
  * (it contains `haiku`, any case; [[AnthropicLlm.isHaikuClass]]), so a config mistake cannot
  * silently select a larger model.
  *
  * Endpoint: the validated `models.generationEndpoint`, re-checked here: https to exactly
  * [[ModelClientSettings.AnthropicHost]], or a loopback host (127.0.0.1, localhost, [::1]) over
  * http or https for tests; no user info, query or fragment. Redirects are never followed (the key
  * header must not travel elsewhere).
  *
  * API key: read at call time from the environment variable NAMED by
  * `models.generationApiKeyEnvVar`, through the injected `env` lookup. Never stored in a field,
  * never logged; every message that may leave this class (failures, which rag copies into the audit
  * record) has it replaced with `Redact.Marker`, and failure messages carry no provider body text
  * at all, only the status and the provider's error `type` token. `toString` names only the model,
  * endpoint and the key variable NAME.
  *
  * Spend caps ([[GenerationBudget]], mirroring storage `CappedEmbedder`):
  *   - before each `complete`, the input estimate (UTF-8 bytes of instructions plus data / 3,
  *     rounded up) and the output reservation (`request.maxOutputTokens`) are reserved atomically;
  *     if any counter is already at its cap or a reservation would pass it, the call is refused
  *     Fatal with exactly [[AnthropicLlm.CapReached]] and no HTTP request is made;
  *   - before EACH HTTP attempt (retries included) one model call is reserved the same way;
  *   - after a 2xx that reports usage, the token reservations are replaced by the reported counts;
  *     otherwise (no usage, a failure) the reservation stays charged;
  *   - so the token caps are soft by at most one call: a call admitted under the cap can leave
  *     `inputTokens` above it by that call's (reported - estimate); every later call is refused
  *     before any request. The estimate is NOT an upper bound on provider tokens.
  *
  * Response: read only up to [[AnthropicLlm.maxResponseBytes]]; a longer body is refused Fatal and
  * not retried. Deadline: each HTTP attempt, from send to the LAST body byte, is bounded in total
  * by `models.requestTimeoutMs`; past it the exchange is cancelled and the attempt fails as a
  * request timeout (Retryable), so a slow-dripping body cannot hold the calling thread. A 2xx must
  * be a JSON object with at least one `text` content block (the blocks are joined); `stop_reason`
  * `max_tokens` is refused Fatal (truncated output is never parsed); a present usage count must be
  * a non-negative integer.
  *
  * Failure classes per HTTP attempt: 429, 5xx (529 included), connect or I/O failures and timeouts
  * (`models.requestTimeoutMs` per request) are Retryable; every other non-2xx is Fatal. Retries:
  * storage [[Retry]] with `models.maxRetries + 1` attempts and the given `baseBackoffMs`. When
  * every attempt failed retryably, the final failure is returned as FATAL ("... after N attempts"),
  * so rag's `BoundedLlm` does not multiply the retries. Worst case per `complete`:
  * `models.maxRetries + 1` HTTP requests.
  */
final class AnthropicLlm(
    settings: ModelClientSettings,
    env: String => Option[String],
    val budget: GenerationBudget,
    baseBackoffMs: Int,
    sleeper: Sleeper = Sleeper.thread,
    jitter: Jitter = Jitter.random(),
    log: String => Unit = _ => (),
    client: Option[HttpClient] = None
) extends LlmPort
    with LlmPreflight:
  require(
    settings.generationProvider == GenerationProvider.Anthropic,
    "AnthropicLlm needs provider anthropic"
  )
  private val endpoint: URI = settings.generationEndpoint
    .filter(AnthropicLlm.allowedEndpoint)
    .getOrElse(throw new IllegalArgumentException("anthropic endpoint missing or not allowlisted"))
  require(
    AnthropicLlm.isHaikuClass(settings.generationModelId),
    "models.generationModelId must name a Haiku-class model"
  )

  val modelId: String = settings.generationModelId

  /** Total HTTP attempts per `complete`: `models.maxRetries + 1`. */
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
    s"AnthropicLlm(model=$modelId, endpoint=$endpoint, keyEnvVar=${settings.generationApiKeyEnvVar})"

  private def key(): Either[String, String] =
    env(settings.generationApiKeyEnvVar).map(_.trim).filter(_.nonEmpty) match
      case Some(k) => Right(k)
      case None    =>
        Left(s"generation API key env var ${settings.generationApiKeyEnvVar} is missing or empty")

  def preflight(): Either[String, Unit] =
    key().flatMap(_ => Either.cond(budget.hasRoom, (), AnthropicLlm.CapReached))

  def complete(request: LlmRequest): Either[LlmFailure, LlmResponse] =
    if request == null || request.instructions == null || request.untrustedData == null then
      Left(LlmFailure.Fatal("anthropic: incomplete request"))
    else if request.modelId != modelId then
      Left(LlmFailure.Fatal("anthropic: request model is not the configured generation model"))
    else if request.maxOutputTokens < 1 then
      Left(LlmFailure.Fatal("anthropic: maxOutputTokens must be >= 1"))
    else
      key() match
        case Left(why) => Left(LlmFailure.Fatal(why))
        case Right(k)  =>
          val inEst  = AnthropicLlm.estimate(request.instructions, request.untrustedData)
          val outRes = request.maxOutputTokens.toLong
          if !budget.hasRoom || !budget.tryReserveTokens(inEst, outRes) then
            Left(LlmFailure.Fatal(AnthropicLlm.CapReached))
          else
            val secrets  = Seq(k)
            var attempts = 0
            val out      = retry.run {
              if !budget.tryReserveCall() then Left(StoreFailure.Fatal(AnthropicLlm.CapReached))
              else
                attempts += 1
                log(s"anthropic attempt $attempts/$maxAttempts prompt=${request.promptId}")
                val r = attemptOnce(request, k)
                r.left.foreach(f =>
                  log(s"anthropic attempt $attempts failed: ${Redact.scrub(f.message, secrets)}")
                )
                r
            }
            out.foreach { r =>
              budget.adjust(
                r.inputTokens.fold(0L)(_ - inEst),
                r.outputTokens.fold(0L)(_ - outRes)
              )
            }
            out.left.map {
              case StoreFailure.Retryable(m) =>
                LlmFailure.Fatal(
                  s"anthropic generation failed after $attempts attempts (retries exhausted): " +
                    Redact.scrub(m, secrets)
                )
              case f => LlmFailure.Fatal(Redact.scrub(f.message, secrets))
            }

  private[services] def requestJson(r: LlmRequest): String =
    ujson.write(
      ujson.Obj(
        "model"      -> modelId,
        "max_tokens" -> r.maxOutputTokens,
        "system"     -> r.instructions,
        "messages"   -> ujson.Arr(ujson.Obj("role" -> "user", "content" -> r.untrustedData))
      )
    )

  /** One HTTP attempt, classified (Retryable or Fatal), never retried here. */
  private def attemptOnce(r: LlmRequest, apiKey: String): Either[StoreFailure, LlmResponse] =
    val secrets = Seq(apiKey)
    try
      val req = HttpRequest
        .newBuilder(endpoint)
        .timeout(timeout)
        .header("content-type", "application/json")
        .header("anthropic-version", AnthropicLlm.ApiVersion) // UNVERIFIED value
        .header("x-api-key", apiKey)                          // UNVERIFIED header name
        .POST(HttpRequest.BodyPublishers.ofString(requestJson(r), UTF_8))
        .build()
      val limit = AnthropicLlm.maxResponseBytes(r.maxOutputTokens)
      // F1: one total deadline (`models.requestTimeoutMs`) on the WHOLE exchange, body included.
      // The bounded subscriber completes only when the body is complete (or over the limit), so
      // the future below completes only then; on the deadline the exchange is cancelled and the
      // subscription dropped, and a slow-dripping body cannot hold the calling thread.
      val sub = AtomicReference[AnthropicLlm.BoundedBody]()
      val fut = http.sendAsync(
        req,
        (_: HttpResponse.ResponseInfo) =>
          val b = AnthropicLlm.BoundedBody(limit)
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
            throw new HttpTimeoutException("deadline")
          case e: InterruptedException =>
            abort()
            throw e
          case _: CancellationException =>
            abort()
            throw new HttpTimeoutException("deadline")
          case e: ExecutionException =>
            abort()
            e.getCause match
              case c: java.io.IOException      => throw c // HttpTimeoutException included
              case c: IllegalArgumentException => throw c
              case _                           => throw new java.io.IOException("exchange failed")
      val code = resp.statusCode()
      resp.body() match
        case None =>
          Left(
            StoreFailure.Fatal(s"${AnthropicLlm.ResponseTooLarge} (HTTP $code, over $limit bytes)")
          )
        case Some(bytes) =>
          val body = new String(bytes, UTF_8)
          if code >= 200 && code < 300 then AnthropicLlm.parse(body)
          else Left(AnthropicLlm.statusFailure(code, AnthropicLlm.errorType(body)))
    catch
      case _: HttpTimeoutException =>
        Left(
          StoreFailure.Retryable(
            s"anthropic request timed out after ${settings.requestTimeoutMs} ms"
          )
        )
      case e: java.io.IOException =>
        Left(
          StoreFailure.Retryable(
            s"anthropic connect or I/O failure (${e.getClass.getSimpleName})"
          )
        )
      case _: InterruptedException =>
        Thread.currentThread().interrupt()
        Left(StoreFailure.Fatal("anthropic request interrupted"))
      case e: IllegalArgumentException =>
        Left(
          StoreFailure.Fatal(
            "anthropic request could not be built: " +
              Redact.excerpt(String.valueOf(e.getMessage), secrets)
          )
        )

object AnthropicLlm:
  /** Message of the Fatal failure when a spend cap is reached. */
  val CapReached: String = "generation spend cap reached"

  /** Message prefix of the Fatal failure for a response body over [[maxResponseBytes]]. */
  val ResponseTooLarge: String = "anthropic response body too large"

  /** `anthropic-version` header value (UNVERIFIED against Anthropic's docs in this session). */
  val ApiVersion: String = "2023-06-01"

  /** Fixed allowance for the envelope or an error body: 64 KiB. */
  val ResponseOverheadBytes: Long = 64L * 1024L

  /** Allowance per output token: a token is a few characters, each at most 6 bytes JSON-escaped. */
  val ResponseBytesPerToken: Long = 32L

  /** Hard ceiling of any response read: 8 MiB. */
  val MaxResponseBytes: Long = 8L * 1024L * 1024L

  /** 64 KiB plus 32 bytes per requested output token, at most 8 MiB. */
  def maxResponseBytes(maxOutputTokens: Int): Int =
    math
      .min(
        ResponseOverheadBytes + math.max(0, maxOutputTokens).toLong * ResponseBytesPerToken,
        MaxResponseBytes
      )
      .toInt

  private val LoopbackHosts = Set("127.0.0.1", "localhost", "[::1]", "::1")

  /** The adapter's own endpoint check (core validates the same rule at config load). */
  def allowedEndpoint(u: URI): Boolean =
    u != null && u.getRawUserInfo == null && u.getRawQuery == null && u.getRawFragment == null &&
      Option(u.getHost).exists { h =>
        val host   = h.toLowerCase(java.util.Locale.ROOT)
        val scheme = Option(u.getScheme).map(_.toLowerCase(java.util.Locale.ROOT))
        (scheme.contains("https") && host == ModelClientSettings.AnthropicHost) ||
        (LoopbackHosts.contains(host) && (scheme.contains("http") || scheme.contains("https")))
      }

  /** A Haiku-class model ID: contains `haiku` (any case). */
  def isHaikuClass(modelId: String): Boolean =
    modelId != null && modelId.toLowerCase(java.util.Locale.ROOT).contains("haiku")

  /** ceil(UTF-8 bytes / 3) of the instructions plus the data. */
  def estimate(instructions: String, data: String): Long =
    (instructions.getBytes(UTF_8).length.toLong + data.getBytes(UTF_8).length.toLong + 2L) / 3L

  /** Collects at most `limit` body bytes: completes `Some(bytes)` when the body ends within the
    * limit, `None` (and cancels the subscription) as soon as it passes it. `cancel()` drops the
    * subscription (the deadline path); the body future then never completes normally.
    */
  final class BoundedBody(limit: Int) extends HttpResponse.BodySubscriber[Option[Array[Byte]]]:
    private val result = CompletableFuture[Option[Array[Byte]]]()
    private val sub    = AtomicReference[Flow.Subscription]()
    private val buf    = java.io.ByteArrayOutputStream()
    private var over   = false

    def getBody(): CompletionStage[Option[Array[Byte]]] = result

    def onSubscribe(s: Flow.Subscription): Unit =
      if sub.compareAndSet(null, s) then s.request(Long.MaxValue) else s.cancel()

    def onNext(items: java.util.List[ByteBuffer]): Unit = synchronized {
      if !over then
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

    def cancel(): Unit =
      Option(sub.get()).foreach(_.cancel())
      result.cancel(true)
      ()

  private val TypeToken = "[a-z_]{1,40}".r

  /** The provider's `error.type` when it is a short lower-case token, otherwise `unknown`. Nothing
    * else of an error body is ever copied (it could echo request content).
    */
  def errorType(body: String): String =
    try
      ujson.read(body) match
        case o: ujson.Obj =>
          o.value.get("error") match
            case Some(e: ujson.Obj) =>
              e.value.get("type") match
                case Some(ujson.Str(t)) if TypeToken.matches(t) => t
                case _                                          => "unknown"
            case _ => "unknown"
        case _ => "unknown"
    catch case scala.util.control.NonFatal(_) => "unknown"

  /** 429 and 5xx Retryable; every other non-2xx Fatal. */
  def statusFailure(code: Int, errType: String): StoreFailure =
    val msg = s"anthropic HTTP $code ($errType)"
    if code == 429 || (code >= 500 && code <= 599) then StoreFailure.Retryable(msg)
    else StoreFailure.Fatal(msg)

  private def bad(msg: String): Left[StoreFailure, Nothing] =
    Left(StoreFailure.Fatal(s"anthropic response rejected: $msg"))

  private def count(u: ujson.Obj, k: String): Either[StoreFailure, Option[Long]] =
    u.value.get(k) match
      case None | Some(ujson.Null)                               => Right(None)
      case Some(ujson.Num(n)) if n.isWhole && n >= 0 && n < 9e15 => Right(Some(n.toLong))
      case _ => bad(s"usage.$k is not a non-negative integer")

  /** Parse and validate a 2xx body (see the class comment). Errors never echo the body. */
  def parse(body: String): Either[StoreFailure, LlmResponse] =
    val json =
      try Right(ujson.read(body))
      catch case scala.util.control.NonFatal(_) => bad("not JSON")
    json.flatMap {
      case root: ujson.Obj =>
        for
          blocks <- root.value.get("content") match
            case Some(ujson.Arr(xs)) => Right(xs.toList)
            case _                   => bad("missing or non-array content")
          texts = blocks.collect {
            case o: ujson.Obj if o.value.get("type").contains(ujson.Str("text")) =>
              o.value.get("text")
          }
          parts <-
            if texts.isEmpty then bad("no text content block")
            else if texts.exists(t => !t.exists(_.isInstanceOf[ujson.Str])) then
              bad("a text block has no string text")
            else Right(texts.flatten.map(_.str))
          _ <- root.value.get("stop_reason") match
            case Some(ujson.Str("max_tokens")) => bad("output truncated at max_tokens")
            case _                             => Right(())
          usage <- root.value.get("usage") match
            case None | Some(ujson.Null) => Right((None, None))
            case Some(u: ujson.Obj)      =>
              for
                i <- count(u, "input_tokens")
                o <- count(u, "output_tokens")
              yield (i, o)
            case _ => bad("usage is not an object")
        yield LlmResponse(parts.mkString, usage._1, usage._2)
      case _ => bad("top level is not an object")
    }

/** The Bedrock generation provider: selectable through config, never implemented. Every call fails
  * Fatal with [[FailClosedLlm.Message]] and never touches the network; preflight fails too, so
  * `/readyz` reports not ready.
  */
final class FailClosedLlm(val modelId: String) extends LlmPort with LlmPreflight:
  def complete(request: LlmRequest): Either[LlmFailure, LlmResponse] =
    Left(LlmFailure.Fatal(FailClosedLlm.Message))
  def preflight(): Either[String, Unit] = Left(FailClosedLlm.Message)
  override def toString: String         = s"FailClosedLlm(model=$modelId)"

object FailClosedLlm:
  val Message: String = "bedrock generation not implemented; quota denied (fails closed)"

/** Provider switch over `models.generationProvider`. */
object Llms:
  def fromSettings(
      settings: ModelClientSettings,
      env: String => Option[String],
      budget: GenerationBudget,
      baseBackoffMs: Int,
      sleeper: Sleeper = Sleeper.thread,
      jitter: Jitter = Jitter.random(),
      log: String => Unit = _ => (),
      client: Option[HttpClient] = None
  ): LlmPort & LlmPreflight =
    settings.generationProvider match
      case GenerationProvider.Anthropic =>
        AnthropicLlm(settings, env, budget, baseBackoffMs, sleeper, jitter, log, client)
      case GenerationProvider.Bedrock => FailClosedLlm(settings.generationModelId)
