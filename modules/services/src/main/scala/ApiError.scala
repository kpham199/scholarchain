package scholarchain.services

/** The typed error model. Every error response is
  * `{"error": {"code", "message", "requestId", "traceId", "details"?}}` with the status below. A
  * message is fixed or built from validated request input only: it never carries a stack trace, an
  * exception message, a store or model message, a credential or an internal host name.
  */
enum ErrorCode(val wire: String, val status: Int):
  case InvalidJson           extends ErrorCode("invalid_json", 400)
  case InvalidRequest        extends ErrorCode("invalid_request", 400)
  case InvalidParameter      extends ErrorCode("invalid_parameter", 400)
  case InvalidCursor         extends ErrorCode("invalid_cursor", 400)
  case InvalidId             extends ErrorCode("invalid_id", 400)
  case Unauthorized          extends ErrorCode("unauthorized", 401)
  case NotFound              extends ErrorCode("not_found", 404)
  case QueryNotFound         extends ErrorCode("query_not_found", 404)
  case JobNotFound           extends ErrorCode("job_not_found", 404)
  case EvidenceNotFound      extends ErrorCode("evidence_not_found", 404)
  case NodeNotFound          extends ErrorCode("node_not_found", 404)
  case MethodNotAllowed      extends ErrorCode("method_not_allowed", 405)
  case IdempotencyConflict   extends ErrorCode("idempotency_key_conflict", 409)
  case IdempotencyInProgress extends ErrorCode("idempotency_key_in_progress", 409)
  case JobNotReady           extends ErrorCode("job_not_ready", 409)
  case JobFailed             extends ErrorCode("job_failed", 409)
  case PayloadTooLarge       extends ErrorCode("payload_too_large", 413)
  case UnsupportedMediaType  extends ErrorCode("unsupported_media_type", 415)
  case UnsupportedConstraint extends ErrorCode("unsupported_constraint", 422)
  case UnsupportedEdgeType   extends ErrorCode("unsupported_edge_type", 422)
  case Internal              extends ErrorCode("internal_error", 500)
  case DownstreamFailure     extends ErrorCode("downstream_failure", 502)
  case DownstreamUnavailable extends ErrorCode("downstream_unavailable", 503)
  case CircuitOpen           extends ErrorCode("circuit_open", 503)
  case Overloaded            extends ErrorCode("overloaded", 503)
  case NotReady              extends ErrorCode("not_ready", 503)
  case UpstreamTimeout       extends ErrorCode("upstream_timeout", 504)

final case class ApiError(
    code: ErrorCode,
    message: String,
    details: ujson.Obj = ujson.Obj(),
    headers: List[(String, String)] = Nil
):
  def status: Int = code.status

  def body(requestId: String, traceId: String): ujson.Obj =
    val e = ujson.Obj(
      "code"      -> code.wire,
      "message"   -> message,
      "requestId" -> requestId,
      "traceId"   -> traceId
    )
    if details.value.nonEmpty then e("details") = details
    ujson.Obj("error" -> e)

object ApiError:
  def apply(code: ErrorCode, message: String): ApiError = new ApiError(code, message)

  def withRetryAfter(code: ErrorCode, message: String, seconds: Long): ApiError =
    ApiError(code, message, ujson.Obj(), List("Retry-After" -> math.max(1L, seconds).toString))

  /** Bounded, control-free echo of a caller-supplied value inside an error message. */
  def echo(s: String, max: Int = 60): String =
    val clean = Option(s).getOrElse("").filterNot(Character.isISOControl)
    if clean.length <= max then clean else clean.take(max) + "..."
