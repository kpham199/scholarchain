package scholarchain.storage

import scholarchain.core.RetrySettings

/** Wall clock, injectable for tests. */
trait Clock:
  def nowMillis(): Long

object Clock:
  val system: Clock = () => System.currentTimeMillis()

/** Blocking sleep, injectable for tests. */
trait Sleeper:
  def sleep(millis: Long): Unit

object Sleeper:
  val thread: Sleeper = ms => if ms > 0 then Thread.sleep(ms)

/** Source of jitter in [0, 1), injectable for tests. */
trait Jitter:
  def next(): Double

object Jitter:
  def random(): Jitter =
    val r = new java.util.Random()
    () => r.nextDouble()

/** Bounded retries with exponential backoff and full jitter. Values come only from
  * `storage.retry.*` ([[RetrySettings]]): at most `maxAttempts` calls in total, and before retry
  * number `n` (n >= 1) a sleep of `floor(jitter * baseBackoffMs * 2^(n-1))` milliseconds. Only
  * [[StoreFailure.Retryable]] failures are retried.
  */
final class Retry(settings: RetrySettings, sleeper: Sleeper, jitter: Jitter):
  require(settings.maxAttempts >= 1 && settings.baseBackoffMs >= 1, "retry settings must be >= 1")

  /** Upper bound of the backoff before retry `n` (1-based), saturating instead of overflowing. */
  def ceilingMillis(n: Int): Long =
    val shift = math.min(n - 1, 40)
    val c     = settings.baseBackoffMs.toLong << shift
    if c <= 0 then Long.MaxValue else c

  def delayMillis(n: Int): Long =
    val j = math.max(0.0, math.min(jitter.next(), 1.0))
    (j * ceilingMillis(n).toDouble).toLong

  def run[A](call: => Either[StoreFailure, A]): Either[StoreFailure, A] =
    @annotation.tailrec
    def loop(attempt: Int): Either[StoreFailure, A] =
      call match
        case Left(f) if f.isRetryable && attempt < settings.maxAttempts =>
          sleeper.sleep(delayMillis(attempt))
          loop(attempt + 1)
        case other => other
    loop(1)
