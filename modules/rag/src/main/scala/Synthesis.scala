package scholarchain.rag

import scholarchain.core.*

/** A claim as the synthesis model wrote it, after schema validation and before verification. */
final case class DraftClaim(
    claimId: String,
    tpe: ClaimType,
    text: String,
    subjectIds: List[String],
    attribute: String,
    value: Option[String],
    window: Option[String],
    evidenceIds: List[String]
):
  def toJson: ujson.Obj = ujson.Obj(
    "claimId"     -> claimId,
    "type"        -> tpe.wire,
    "text"        -> text,
    "subjectIds"  -> ujson.Arr.from(subjectIds.map(ujson.Str(_))),
    "attribute"   -> attribute,
    "value"       -> value.fold(ujson.Null)(ujson.Str(_)),
    "window"      -> window.fold(ujson.Null)(ujson.Str(_)),
    "evidenceIds" -> ujson.Arr.from(evidenceIds.map(ujson.Str(_)))
  )

/** answer-claims-schema-v1. Strict: exactly the listed keys, typed values, bounded sizes, a known
  * claim type, unique claim IDs, at most `maxClaims` claims. A field the schema does not list (for
  * example `reasoning`, `status` or `verified`) refuses the whole output, so neither hidden
  * reasoning nor a self-declared verification can pass.
  */
object ClaimSchema:
  val ClaimKeys: Set[String] =
    Set("claimId", "type", "text", "subjectIds", "attribute", "value", "window", "evidenceIds")
  val MaxTextChars = 400

  def parse(raw: String, maxClaims: Int, maxChars: Int): Either[List[String], List[DraftClaim]] =
    import StrictJson.*
    for
      o  <- parseObject(raw, maxChars)
      _  <- keys(o, Set("claims"), Set.empty, "answer")
      xs <- o("claims") match
        case ujson.Arr(xs) if xs.size <= maxClaims => Right(xs.toList)
        case ujson.Arr(xs) => Left(List(s"answer.claims: ${xs.size} claims, over $maxClaims"))
        case other         =>
          Left(List(s"answer.claims: expected an array, got ${Redact.kind(Some(other))}"))
      cs <- xs.zipWithIndex.foldLeft[Either[List[String], List[DraftClaim]]](Right(Nil)) {
        case (acc, (c: ujson.Obj, i)) =>
          val w   = s"claims[$i]"
          val one = for
            _   <- keys(c, ClaimKeys, Set.empty, w)
            id  <- str(c, "claimId", w, 40)
            tS  <- str(c, "type", w, 20)
            tpe <- ClaimType
              .fromWire(tS)
              .toRight(List(s"$w.type: '${Redact.short(tS, 20)}' is not a claim type"))
            text <- str(c, "text", w, MaxTextChars)
            _    <- Either.cond(
              !text.exists(ch => Character.isISOControl(ch)),
              (),
              List(s"$w.text: control characters")
            )
            subs <- strList(c, "subjectIds", w, 10, 200)
            attr <- str(c, "attribute", w, 120)
            v    <- optStr(c, "value", w, MaxTextChars)
            win  <- optStr(c, "window", w, 40)
            ev   <- strList(c, "evidenceIds", w, 20, 40)
            _ <- Either.cond(Validation.token(w, id).isEmpty, (), List(s"$w.claimId: not a token"))
          yield DraftClaim(id, tpe, text, subs, attr, v, win, ev)
          (acc, one) match
            case (Right(done), Right(d)) => Right(done :+ d)
            case (Left(a), Left(b))      => Left(a ++ b)
            case (Left(a), _)            => Left(a)
            case (_, Left(b))            => Left(b)
        case (acc, (other, i)) =>
          acc.flatMap(_ => Left(List(s"claims[$i]: expected an object")))
      }
      _ <- Either.cond(
        cs.map(_.claimId).distinct.size == cs.size,
        (),
        List("answer.claims: repeated claimId")
      )
    yield cs

/** AnswerSynthesisAgent: the bundle to typed claims through the versioned synthesis prompt. The
  * model sees the question and the bundle only as JSON data (retrieved text in its own
  * `semanticContext` array, marked untrusted). Its output is schema-validated (bounded retries in
  * [[BoundedLlm]]) and then verified claim by claim by [[ClaimVerifier]]; nothing it writes reaches
  * the answer unverified.
  */
final class AnswerSynthesizer(llm: LlmPort, models: RuntimeModels, limits: RagLimits):
  def data(question: String, bundle: RagBundle): String =
    ujson.write(
      ujson.Obj(
        "format"   -> SchemaVersions.SynthesisData,
        "question" -> question,
        "bundle"   -> bundle.promptJson
      )
    )

  /** Tokens of the synthesis input other than the bundle (format, question, JSON framing). */
  def overheadTokens(question: String): Int =
    EvidenceBuilder.estimateTokens(
      ujson.Obj(
        "format"   -> SchemaVersions.SynthesisData,
        "question" -> question,
        "bundle"   -> ujson.Obj()
      )
    )

  def synthesize(
      question: String,
      bundle: RagBundle
  ): (Either[List[String], List[DraftClaim]], LlmCallRecord) =
    BoundedLlm.call(
      llm,
      Prompts.Synthesis,
      models.generationModelId,
      data(question, bundle),
      limits.maxOutputTokens,
      limits.llmMaxAttempts
    )(raw => ClaimSchema.parse(raw, limits.maxClaims, 8 * limits.maxOutputTokens))
