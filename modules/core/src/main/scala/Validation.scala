package scholarchain.core

import java.util.Locale

/** Machine-readable reason for a rejected value. */
enum ValidationCode:
  case MissingProvenance, MissingRequired, ConfidenceOutOfRange, UnsupportedSchemaVersion,
    MalformedId, NonCanonicalPair, SelfPair, InvalidTimeWindow, InvalidValue, IdMismatch,
    MalformedWire, UnknownConfigKey, UnsupportedConfigVersion

/** One typed validation failure. `path` is a dotted field path such as `provenance.codeVersion`. */
final case class ValidationError(path: String, code: ValidationCode, message: String)

/** Thrown by deserialization when wire data violates the contract. Carries every error found. */
final class ContractViolation(val errors: List[ValidationError])
    extends RuntimeException(errors.map(e => s"${e.path}: ${e.code}: ${e.message}").mkString("; "))

/** Pure validation rules for one record type. An empty list means valid. */
trait Validator[A]:
  def errors(a: A): List[ValidationError]

/** Schema versions understood by this build. Every record carries an explicit `schemaVersion`. */
object Schema:
  /** Version written by this build for every record. */
  val Current: Int = 1

  /** Versions accepted on read. Anything else is rejected. */
  val Supported: Set[Int] = Set(1)

/** Shared validation helpers and the `validate` / `validated` extensions. */
object Validation:

  extension [A](a: A)(using v: Validator[A])
    def validate: List[ValidationError]             = v.errors(a)
    def validated: Either[List[ValidationError], A] = v.errors(a) match
      case Nil => Right(a)
      case es  => Left(es)

  private def err(path: String, code: ValidationCode, msg: String): List[ValidationError] =
    List(ValidationError(path, code, msg))

  def schema(path: String, version: Int): List[ValidationError] =
    if Schema.Supported.contains(version) then Nil
    else
      err(
        s"$path.schemaVersion",
        ValidationCode.UnsupportedSchemaVersion,
        s"unsupported schema version $version; supported: ${Schema.Supported.toList.sorted.mkString(",")}"
      )

  def nonBlank(path: String, s: String): List[ValidationError] =
    if s == null || s.trim.isEmpty then
      err(path, ValidationCode.MissingRequired, "must not be blank")
    else Nil

  /** Opaque entity or reference token: non-blank, at most 512 chars, no whitespace or control
    * chars.
    */
  def token(path: String, s: String): List[ValidationError] =
    if s == null || s.isEmpty || s.length > 512 || s.exists(c =>
        Character.isWhitespace(c) || Character.isISOControl(c)
      )
    then err(path, ValidationCode.MalformedId, "must be 1..512 chars without whitespace or control")
    else Nil

  /** Confidence or score: finite and within [0, 1]. NaN is rejected. */
  def confidence(path: String, d: Double): List[ValidationError] =
    if d.isNaN || d.isInfinite || d < 0.0 || d > 1.0 then
      err(path, ValidationCode.ConfidenceOutOfRange, s"must be in [0,1] and not NaN, was $d")
    else Nil

  def finite(path: String, d: Double): List[ValidationError] =
    if d.isNaN || d.isInfinite then
      err(path, ValidationCode.InvalidValue, s"must be finite, was $d")
    else Nil

  def year(path: String, y: Int): List[ValidationError] =
    if y < 1000 || y > 9999 then err(path, ValidationCode.InvalidValue, s"year out of range: $y")
    else Nil

  def nonNegative(path: String, n: Int): List[ValidationError] =
    if n < 0 then err(path, ValidationCode.InvalidValue, s"must be >= 0, was $n") else Nil

  def provenance(path: String, p: Provenance): List[ValidationError] =
    if p == null then err(path, ValidationCode.MissingProvenance, "provenance is required")
    else Provenance.validator.errors(p).map(e => e.copy(path = s"$path.${e.path}"))

  def timeWindow(path: String, w: TimeWindow): List[ValidationError] =
    if w == null then err(path, ValidationCode.MissingRequired, "time window is required")
    else TimeWindow.validator.errors(w).map(e => e.copy(path = s"$path.${e.path}"))

  /** Optional text: when present it must not be blank. */
  def optNonBlank(path: String, s: Option[String]): List[ValidationError] =
    s.toList.flatMap(nonBlank(path, _))

  def distinct(path: String, xs: Seq[String]): List[ValidationError] =
    if xs.distinct.size != xs.size then
      err(path, ValidationCode.InvalidValue, "entries must be distinct")
    else Nil

  /** Validate a normalized ORCID iD (hyphenated, checksum correct). */
  def orcid(path: String, s: String): List[ValidationError] =
    if Orcid.isValid(s) then Nil
    else err(path, ValidationCode.MalformedId, s"not a valid ORCID iD (format or checksum): $s")

  /** Lower-case DOI, starting with `10.`, no whitespace. */
  def doi(path: String, s: String): List[ValidationError] =
    if s == null || !s.startsWith("10.") || s != s.toLowerCase(Locale.ROOT) ||
      s.exists(Character.isWhitespace)
    then err(path, ValidationCode.MalformedId, s"DOI must be normalized lower-case 10.*: $s")
    else Nil
