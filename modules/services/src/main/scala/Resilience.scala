package scholarchain.services

import java.nio.charset.StandardCharsets
import java.security.{MessageDigest, SecureRandom}
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.LongAdder
import scala.jdk.CollectionConverters.*
import scholarchain.storage.Clock

/** A pass to call the dependency once, issued by [[CircuitBreaker.acquire]]. `generation` is the
  * breaker's state generation at issue time; `trial` marks the single half-open trial call.
  */
final case class BreakerPermit(generation: Long, trial: Boolean)

/** Circuit breaker over one downstream dependency.
  *
  *   - closed: calls pass; `failureThreshold` consecutive failures open it;
  *   - open: calls are refused at once (503 `circuit_open`, `Retry-After`) for `openMs`;
  *   - half-open: after `openMs` exactly one trial call passes; its success closes the breaker, its
  *     failure opens it again for another `openMs`.
  *
  * Every state change starts a new generation. An outcome reported with a permit from an older
  * generation is stale and ignored, so a late result (for example after a timeout) can neither
  * close an open breaker nor reset the failure count of a newer period. Only the half-open trial's
  * own success closes the breaker. Callers report each permit's outcome at most once.
  */
final class CircuitBreaker(val name: String, failureThreshold: Int, openMs: Long, clock: Clock):
  require(failureThreshold >= 1 && openMs >= 1, "breaker bounds must be >= 1")
  private var state         = "closed"
  private var generation    = 0L
  private var failures      = 0
  private var openedAt      = 0L
  private var trialInFlight = false

  private def transition(to: String): Unit =
    state = to
    generation += 1
    trialInFlight = false
    if to == "open" then openedAt = clock.nowMillis()
    if to == "closed" then failures = 0

  /** A permit, or None while the breaker refuses calls. */
  def acquire(): Option[BreakerPermit] = synchronized {
    state match
      case "closed" => Some(BreakerPermit(generation, trial = false))
      case "open"   =>
        if clock.nowMillis() - openedAt >= openMs then
          transition("half_open")
          trialInFlight = true
          Some(BreakerPermit(generation, trial = true))
        else None
      case _ =>
        if trialInFlight then None
        else
          trialInFlight = true
          Some(BreakerPermit(generation, trial = true))
  }

  def onSuccess(p: BreakerPermit): Unit = synchronized {
    if p.generation == generation then
      state match
        case "closed"               => failures = 0
        case "half_open" if p.trial => transition("closed")
        case _                      => ()
  }

  def onFailure(p: BreakerPermit): Unit = synchronized {
    if p.generation == generation then
      state match
        case "closed" =>
          failures += 1
          if failures >= failureThreshold then transition("open")
        case "half_open" if p.trial => transition("open")
        case _                      => ()
  }

  /** Gives back a permit whose call never reached the dependency (shed, never started), so a
    * half-open trial slot is not held forever. Neither a success nor a failure.
    */
  def release(p: BreakerPermit): Unit = synchronized {
    if p.generation == generation && p.trial && state == "half_open" then trialInFlight = false
  }

  /** The stored state (changes only on calls). */
  def currentState: String = synchronized(state)

  /** The state as time makes it: an open breaker whose `openMs` has elapsed counts as half-open (it
    * will admit a trial), even if no call has arrived yet. Readiness and metrics use this.
    */
  def effectiveState: String = synchronized {
    if state == "open" && clock.nowMillis() - openedAt >= openMs then "half_open" else state
  }

  def consecutiveFailures: Int = synchronized(failures)

  /** A half-open trial permit is out and not yet settled. */
  def trialOutstanding: Boolean = synchronized(state == "half_open" && trialInFlight)

  /** Seconds until a trial call may pass (at least 1). */
  def retryAfterSeconds: Long = synchronized {
    val left = openMs - (clock.nowMillis() - openedAt)
    math.max(1L, (left + 999) / 1000)
  }

  def refusal: ApiError =
    ApiError.withRetryAfter(
      ErrorCode.CircuitOpen,
      s"the $name dependency is failing; calls are paused",
      retryAfterSeconds
    )

/** Prometheus text exposition (format 0.0.4). Labels are fixed route templates and wire codes,
  * never raw paths, request bodies or header values. Durations are only ever observed for real,
  * non-negative measurements.
  */
final class Metrics:
  private val counters = new ConcurrentHashMap[(String, List[(String, String)]), LongAdder]()
  private val buckets  = List(50L, 100L, 250L, 500L, 1000L, 2500L, 5000L, 10000L, 30000L, 60000L)
  private val hists    = new ConcurrentHashMap[String, Array[LongAdder]]()
  private val gauges   = new ConcurrentHashMap[String, () => Double]()
  private val help     = new ConcurrentHashMap[String, String]()

  def inc(name: String, labels: (String, String)*): Unit =
    counters.computeIfAbsent((name, labels.toList), _ => new LongAdder).increment()

  def counter(name: String, labels: (String, String)*): Long =
    Option(counters.get((name, labels.toList))).fold(0L)(_.sum())

  /** Records one duration. A negative value is not a duration and is refused (returns false). */
  def observeMillis(name: String, ms: Long): Boolean =
    if ms < 0 then false
    else
      val h = hists.computeIfAbsent(name, _ => Array.fill(buckets.size + 3)(new LongAdder))
      buckets.zipWithIndex.foreach((b, i) => if ms <= b then h(i).increment())
      h(buckets.size).increment()     // +Inf
      h(buckets.size + 1).add(ms)     // sum
      h(buckets.size + 2).increment() // count
      true

  def histogramCount(name: String): Long =
    Option(hists.get(name)).fold(0L)(_(buckets.size + 2).sum())
  def histogramSum(name: String): Long = Option(hists.get(name)).fold(0L)(_(buckets.size + 1).sum())

  def gauge(name: String, doc: String)(f: () => Double): Unit =
    gauges.put(name, f)
    help.put(name, doc)

  private def esc(v: String) =
    v.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n")

  private def lbl(ls: List[(String, String)]) =
    if ls.isEmpty then "" else ls.map((k, v) => s"""$k="${esc(v)}"""").mkString("{", ",", "}")

  def render: String =
    val b = new StringBuilder
    counters.asScala.toList
      .map((k, v) => (k._1, k._2, v.sum()))
      .groupBy(_._1)
      .toList
      .sortBy(_._1)
      .foreach { (name, series) =>
        b ++= s"# TYPE $name counter\n"
        series.sortBy(s => lbl(s._2)).foreach((_, ls, v) => b ++= s"$name${lbl(ls)} $v\n")
      }
    hists.asScala.toList.sortBy(_._1).foreach { (name, h) =>
      b ++= s"# TYPE $name histogram\n"
      buckets.zipWithIndex
        .foreach((le, i) => b ++= s"""${name}_bucket{le="$le"} ${h(i).sum()}""" + "\n")
      b ++= s"""${name}_bucket{le="+Inf"} ${h(buckets.size).sum()}""" + "\n"
      b ++= s"${name}_sum ${h(buckets.size + 1).sum()}\n"
      b ++= s"${name}_count ${h(buckets.size + 2).sum()}\n"
    }
    gauges.asScala.toList.sortBy(_._1).foreach { (name, f) =>
      val v =
        try f()
        catch case scala.util.control.NonFatal(_) => Double.NaN
      b ++= s"# HELP $name ${help.getOrDefault(name, name)}\n# TYPE $name gauge\n$name $v\n"
    }
    b.result()

/** Bearer-token or API-key authentication.
  *
  * The secret is supplied once, at construction, by the caller (production: the value of the
  * environment variable NAMED in [[AuthSettings.tokenEnvVar]]; tests: a literal through a
  * function). Only its SHA-256 is kept. A presented credential is hashed and compared with
  * `MessageDigest.isEqual` on the two fixed-length digests, so the comparison takes the same time
  * whatever the presented value. A secret shorter than [[Authenticator.MinSecretChars]] or with
  * whitespace counts as not configured: every protected request is then refused (fail closed), and
  * `/readyz` reports not ready.
  */
final class Authenticator(val settings: AuthSettings, secret: () => Option[String]):
  private def sha(s: String): Array[Byte] =
    MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8))

  private val expected: Option[Array[Byte]] =
    secret()
      .filter(s => s.length >= Authenticator.MinSecretChars && !s.exists(_.isWhitespace))
      .map(sha)
  private val dummy = sha("scholarchain-auth-not-configured")

  def configured: Boolean = expected.isDefined

  /** The challenge header of a 401. */
  def challenge: (String, String) = settings.scheme match
    case AuthScheme.Bearer => "WWW-Authenticate" -> "Bearer realm=\"scholarchain\""
    case AuthScheme.ApiKey => "WWW-Authenticate" -> "ApiKey realm=\"scholarchain\""

  /** The credential from the headers (exactly one header value), without checking it. */
  def presented(header: String => List[String]): Option[String] = settings.scheme match
    case AuthScheme.Bearer =>
      header("Authorization") match
        case List(v) if v.length > 7 && v.substring(0, 7).equalsIgnoreCase("Bearer ") =>
          Some(v.substring(7)).filter(t => t.nonEmpty && !t.exists(_.isWhitespace))
        case _ => None
    case AuthScheme.ApiKey =>
      header("X-Api-Key") match
        case List(v) => Some(v).filter(t => t.nonEmpty && !t.exists(_.isWhitespace))
        case _       => None

  def check(header: String => List[String]): Boolean =
    val got = presented(header).filter(_.length <= 4096).map(sha).getOrElse(dummy)
    // compare even when nothing usable was presented, so timing does not reveal the reason
    val ok = MessageDigest.isEqual(got, expected.getOrElse(dummy))
    expected.isDefined && presented(header).isDefined && ok

object Authenticator:
  val MinSecretChars = 16

  /** Production: reads the value of the variable NAMED in the settings. Never logs it. */
  def fromEnvironment(settings: AuthSettings): Authenticator =
    Authenticator(settings, () => sys.env.get(settings.tokenEnvVar))

/** Random identifiers: 128 bits from `SecureRandom`, hex. */
object RandomIds:
  private val rnd = new SecureRandom()

  def hex(bytes: Int): String =
    val b = new Array[Byte](bytes)
    rnd.nextBytes(b)
    b.map(x => f"${x & 0xff}%02x").mkString

  def queryId(): String = "q-" + hex(16)
  def jobId(): String   = "job-" + hex(16)

  val QueryIdPattern = "q-[0-9a-f]{32}".r
  val JobIdPattern   = "job-[0-9a-f]{32}".r
