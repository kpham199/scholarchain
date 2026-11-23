package scholarchain.storage

import scholarchain.core.*
import upickle.default.*

/** Failure of a store call. `Retryable` failures (throttling, timeouts, 5xx) are retried by
  * [[Retry]]; every other failure is final.
  */
enum StoreFailure:
  case Retryable(message: String)
  case Fatal(message: String)
  case ConditionFailed(message: String)

  def message: String
  def isRetryable: Boolean = this match
    case _: Retryable => true
    case _            => false

/** Why a load was refused before any write. */
enum LoadRefusal:
  case ManifestInvalid(errors: List[ValidationError])
  case WrongTarget(expected: LoadTarget, actual: LoadTarget)
  case DirtyCodeVersion(codeVersion: String)

  /** The storage loader's own code version (a constructor argument) is not a clean commit. */
  case DirtyLoaderCodeVersion(codeVersion: String)
  case UnsafeTestMode(reason: String)
  case TableInvalid(table: String, errors: List[String])
  case SourceFailed(table: String, message: String)
  case StoreFailed(failure: StoreFailure)
  case Conflict(message: String)

/** One rejected element of a load (row, vertex, edge or vector), written to the S3 reports prefix
  * as JSON lines. `key` is the stable key of the element (vector key, edge ID, node ID).
  */
final case class Rejection(
    runId: String,
    target: String,
    table: String,
    key: String,
    reason: String,
    detail: String
)
object Rejection:
  given ReadWriter[Rejection] = macroRW[Rejection]

  /** Deterministic report order: (table, key, reason, detail). */
  val ordering: Ordering[Rejection] = Ordering.by(r => (r.table, r.key, r.reason, r.detail))

  def jsonLines(rs: Seq[Rejection]): String = rs.map(r => write(r)).mkString("", "\n", "\n")

/** Result of one loader run. `skipped` lists tables skipped by the idempotency rule. */
final case class LoadOutcome(
    runId: String,
    target: String,
    tablesLoaded: List[String],
    tablesSkipped: List[String],
    written: Long,
    rejected: List[Rejection],
    reportKeys: List[String]
)
