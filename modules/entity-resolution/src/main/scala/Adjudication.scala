package scholarchain.er.adjudication

import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.{Files, Path, StandardCopyOption}
import java.util.concurrent.{Callable, Executors, TimeUnit}
import scala.util.control.NonFatal
import scholarchain.core.*
import scholarchain.er.norm.Norm
import scholarchain.er.policy.*

// LLM adjudication PORT. There is NO network client and NO live model call anywhere in this
// module. The real Bedrock-backed adapter is NOT implemented. Tests use only a deterministic fake
// in src/test (FakeAdjudicatorTestDouble). The LLM-adjudicated path is therefore NOT EVALUATED.

/** One numbered fact shown to the adjudicator. `id` is a token such as `ev1`. */
final case class AdjEvidence(id: String, text: String)

/** The immutable input of one adjudication. `inputHash` is SHA-256 of the canonical JSON (keys
  * sorted, no whitespace), so the same request always has the same hash.
  */
final case class AdjudicationRequest(
    kind: EntityKind,
    left: String,
    right: String,
    evidence: List[AdjEvidence],
    policyVersion: String
):
  def canonicalJson: String =
    ujson.write(
      ujson.Obj(
        "evidence" -> ujson.Arr.from(
          evidence.map(e => ujson.Obj("id" -> e.id, "text" -> e.text))
        ),
        "kind"          -> kind.wire,
        "left"          -> left,
        "policyVersion" -> policyVersion,
        "right"         -> right
      )
    )

  def inputHash: String = Hashing.sha256Hex(canonicalJson)

  /** Every string the response may legitimately quote. */
  def knownText: String =
    (left :: right :: evidence.flatMap(e => List(e.id, e.text))).mkString("\n")

/** A validated response. */
final case class AdjudicationResponse(
    outcome: AdjudicationVerdict,
    citedEvidenceIds: List[String],
    rationale: String
)

/** The port. `adjudicate` returns the RAW JSON text of the response; it may throw or time out (both
  * are treated as abstain). `modelVersion` must equal `match.adjudication.modelVersion`.
  */
trait Adjudicator:
  def modelVersion: String
  def adjudicate(prompt: String, request: AdjudicationRequest): String

/** The strict response schema, as data and as a validator.
  *
  * Schema: `{"schemaVersion":1,"outcome":"accept"|"reject"|"abstain","citedEvidenceIds":[...],
  * "rationale":"<=600 chars"}`, `additionalProperties:false`. A response that has any other key (so
  * it cannot carry a record, an ID or a patch), an outcome outside the enum, a cited ID that is not
  * in the request, an `accept` or `reject` without cited evidence, a too long rationale, or a
  * rationale that quotes an ORCID, DOI, mention ref, work ID, researcher ID or URL that does not
  * occur in the request is INVALID and is treated as abstain with reason
  * `invalid_adjudication_output`.
  */
object AdjudicationValidator:
  val SchemaVersion = 1
  val MaxRationale  = 600
  val Keys          = Set("schemaVersion", "outcome", "citedEvidenceIds", "rationale")

  /** The JSON schema document (documentation of the contract; the validator below enforces it). */
  val JsonSchema: String =
    """{"$schema":"https://json-schema.org/draft/2020-12/schema","type":"object","additionalProperties":false,"required":["schemaVersion","outcome","citedEvidenceIds","rationale"],"properties":{"schemaVersion":{"const":1},"outcome":{"enum":["accept","reject","abstain"]},"citedEvidenceIds":{"type":"array","items":{"type":"string"},"uniqueItems":true},"rationale":{"type":"string","maxLength":600}}}"""

  private val IdLike = List(
    "\\b[0-9]{4}-[0-9]{4}-[0-9]{4}-[0-9]{3}[0-9X]\\b".r,
    "10\\.[0-9]{4,9}/[^\\s,;)\\]\"]+".r,
    "mref:[^\\s,;)\\]\"]+".r,
    "work:[^\\s,;)\\]\"]+".r,
    "rid:[^\\s,;)\\]\"]+".r,
    "https?://[^\\s,;)\\]\"]+".r
  )

  def parse(raw: String, req: AdjudicationRequest): Either[String, AdjudicationResponse] =
    try
      ujson.read(raw) match
        case o: ujson.Obj =>
          val keys = o.value.keySet.toSet
          if keys != Keys then
            Left(s"keys must be exactly ${Keys.toList.sorted}, got ${keys.toList.sorted}")
          else
            val sv = o("schemaVersion") match
              case ujson.Num(d) if d == SchemaVersion => true
              case _                                  => false
            val outcome = o("outcome") match
              case ujson.Str(s) => AdjudicationVerdict.values.find(_.wire == s)
              case _            => None
            val cited = o("citedEvidenceIds") match
              case a: ujson.Arr =>
                val xs = a.value.toList.map {
                  case ujson.Str(s) => Some(s)
                  case _            => None
                }
                if xs.forall(_.isDefined) then Some(xs.flatten) else None
              case _ => None
            val rationale = o("rationale") match
              case ujson.Str(s) => Some(s)
              case _            => None
            if !sv then Left("schemaVersion must be 1")
            else if outcome.isEmpty then Left("outcome must be accept, reject or abstain")
            else if cited.isEmpty then Left("citedEvidenceIds must be an array of strings")
            else if rationale.isEmpty then Left("rationale must be a string")
            else
              val ids = req.evidence.map(_.id).toSet
              val c   = cited.get
              val r   = rationale.get
              val bad = c.filterNot(ids)
              if bad.nonEmpty then Left(s"cited ids not in the request: ${bad.mkString(",")}")
              else if c.distinct.size != c.size then Left("cited ids must be distinct")
              else if outcome.get != AdjudicationVerdict.Abstain && c.isEmpty then
                Left("accept or reject needs at least one cited evidence id")
              else if r.length > MaxRationale then Left(s"rationale longer than $MaxRationale")
              else
                val known    = req.knownText
                val invented = IdLike
                  .flatMap(_.findAllIn(r).toList)
                  .map(_.stripSuffix(".").stripSuffix(":"))
                  .filterNot(known.contains)
                if invented.nonEmpty then
                  Left(
                    s"rationale quotes identifiers not in the request: ${invented.distinct.mkString(",")}"
                  )
                else Right(AdjudicationResponse(outcome.get, c, r))
        case _ => Left("response must be a JSON object")
    catch case NonFatal(t) => Left(s"not valid JSON: ${t.getMessage}")

/** The versioned prompt template, a resource `er/prompts/<promptVersion>.txt`. */
object Prompt:
  def load(version: String): Either[String, String] =
    if !version.matches("[A-Za-z0-9._-]+") then Left(s"bad prompt version: $version")
    else
      val in = Prompt.getClass.getResourceAsStream(s"/er/prompts/$version.txt")
      if in == null then Left(s"prompt template not found: $version")
      else
        try Right(new String(in.readAllBytes(), UTF_8))
        finally in.close()

  /** SHA-256 of the template text, to be recorded with each run. */
  def hash(template: String): String = Hashing.sha256Hex(template)

  def render(template: String, req: AdjudicationRequest): String =
    template
      .replace("{{kind}}", req.kind.wire)
      .replace("{{left}}", req.left)
      .replace("{{right}}", req.right)
      .replace(
        "{{evidence}}",
        req.evidence.map(e => s"${e.id}: ${e.text}").mkString("\n")
      )
      .replace("{{schema}}", AdjudicationValidator.JsonSchema)

/** File-backed cache `<dir>/<first2hex>/<key>.json`. A missing, unreadable, corrupt or mismatching
  * entry is a miss. Writes are atomic (temp file, then move).
  */
final class AdjudicationCache(dir: Path):
  def path(key: String): Path = dir.resolve(key.take(2)).resolve(s"$key.json")

  def get(
      key: String,
      req: AdjudicationRequest,
      promptVersion: String,
      modelVersion: String,
      policyVersion: String
  ): Option[String] =
    try
      val p = path(key)
      if !Files.isRegularFile(p) then None
      else
        val o  = ujson.read(new String(Files.readAllBytes(p), UTF_8)).obj
        val ok = o("cacheKey").str == key && o("inputHash").str == req.inputHash &&
          o("promptVersion").str == promptVersion && o("modelVersion").str == modelVersion &&
          o("policyVersion").str == policyVersion
        if ok then Some(o("rawResponse").str) else None
    catch case NonFatal(_) => None

  def put(
      key: String,
      req: AdjudicationRequest,
      promptVersion: String,
      modelVersion: String,
      policyVersion: String,
      raw: String
  ): Unit =
    val p = path(key)
    Files.createDirectories(p.getParent)
    val tmp  = Files.createTempFile(p.getParent, key.take(8), ".tmp")
    val body = ujson.write(
      ujson.Obj(
        "cacheKey"      -> key,
        "inputHash"     -> req.inputHash,
        "modelVersion"  -> modelVersion,
        "policyVersion" -> policyVersion,
        "promptVersion" -> promptVersion,
        "rawResponse"   -> raw
      )
    )
    Files.write(tmp, body.getBytes(UTF_8))
    try Files.move(tmp, p, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    catch
      case _: java.nio.file.AtomicMoveNotSupportedException =>
        Files.move(tmp, p, StandardCopyOption.REPLACE_EXISTING)

object AdjudicationCache:
  /** `digestParts(["scholarchain-adj-cache-v1", inputHash, promptVersion, modelVersion, policyVersion])`.
    */
  def key(
      inputHash: String,
      promptVersion: String,
      modelVersion: String,
      policyVersion: String
  ): String =
    Hashing.digestParts(
      Seq("scholarchain-adj-cache-v1", inputHash, promptVersion, modelVersion, policyVersion)
    )

/** Result counts of one adjudication stage. */
final case class AdjudicationReport(
    eligible: Int,
    attempted: Int,
    cacheHits: Int,
    accepted: Int,
    rejected: Int,
    abstained: Int,
    invalid: Int,
    skippedByCap: Int
)

/** Everything the stage needs besides the settings. */
final case class AdjudicationStage(
    adjudicator: Adjudicator,
    cache: Option[AdjudicationCache],
    template: String,
    timeoutMillis: Long = 30000L
)

object Adjudication:
  /** Evidence shown for a draft: only facts from the input records. */
  def request(d: Draft, data: ErData, s: ErSettings): AdjudicationRequest =
    def mention(ref: String): List[String] =
      data.views.get(ref).toList.flatMap { v =>
        val w = data.works(v.workId)
        List(
          s"$ref name '${v.name.raw}' source ${v.source.wire} position ${v.position}",
          s"$ref work '${w.title}' year ${w.year} venue ${v.venueId.getOrElse("none")}",
          s"$ref coauthor surnames ${v.coauthorSurnames.toList.sorted.mkString(",")}",
          s"$ref orcid ${v.orcid.getOrElse("none")} affiliation tokens ${v.affiliationTokens.toList.sorted.mkString(",")}"
        )
      }
    def work(id: String): List[String] =
      data.works.get(id).toList.flatMap { w =>
        List(
          s"$id title '${w.title}' year ${w.year} doi ${w.doi.getOrElse("none")}",
          s"$id author surnames ${data.authorSurnames(id).mkString(",")}"
        )
      }
    val facts = d.kind match
      case EntityKind.Mention => mention(d.left) ++ mention(d.right)
      case _                  => work(d.left) ++ work(d.right)
    AdjudicationRequest(
      d.kind,
      d.left,
      d.right,
      facts.zipWithIndex.map((t, i) =>
        AdjEvidence(s"ev${i + 1}", Norm.stripMarkup(t).replace('\n', ' '))
      ),
      s.policyVersion
    )

  private def eligible(d: Draft, s: ErSettings): Boolean =
    val a = s.adjudication
    d.outcome == ResolutionOutcome.Unresolved && d.path == ResolutionPath.Probabilistic &&
    d.score.exists(sc => sc >= a.bandLow && sc < a.bandHigh)

  /** Adjudicate the eligible drafts (unresolved, probabilistic, score in `[bandLow, bandHigh)`), at
    * most `maxPerRun`, in key order. Everything else is returned unchanged. An error, a timeout or
    * an invalid output leaves the draft unresolved with a reason code; a conflict is never touched.
    */
  def apply(
      drafts: List[Draft],
      data: ErData,
      s: ErSettings,
      stage: AdjudicationStage
  ): (List[Draft], AdjudicationReport) =
    val a = s.adjudication
    require(
      stage.adjudicator.modelVersion == a.modelVersion,
      s"adjudicator model version '${stage.adjudicator.modelVersion}' differs from config '${a.modelVersion}'"
    )
    if !a.enabled then (drafts, AdjudicationReport(0, 0, 0, 0, 0, 0, 0, 0))
    else
      val elig =
        drafts.filter(eligible(_, s)).sortBy(_.key)(using Ordering.Tuple2(IdOrder, IdOrder))
      val chosen                    = elig.take(a.maxPerRun).map(_.key).toSet
      var hits, acc, rej, abst, inv = 0
      val updated                   = drafts.map { d =>
        if !chosen(d.key) then d
        else
          val req = request(d, data, s)
          val key =
            AdjudicationCache.key(req.inputHash, a.promptVersion, a.modelVersion, s.policyVersion)
          val cached =
            stage.cache.flatMap(_.get(key, req, a.promptVersion, a.modelVersion, s.policyVersion))
          if cached.isDefined then hits += 1
          val raw: Option[String] = cached.orElse {
            try
              val prompt = Prompt.render(stage.template, req)
              // one daemon thread per call, so a timeout can really interrupt it
              val pool = Executors.newSingleThreadExecutor { r =>
                val th = new Thread(r, "er-adjudicator")
                th.setDaemon(true)
                th
              }
              val fut = pool.submit(new Callable[String]:
                def call(): String = stage.adjudicator.adjudicate(prompt, req))
              try Some(fut.get(stage.timeoutMillis, TimeUnit.MILLISECONDS))
              catch
                case _: java.util.concurrent.TimeoutException =>
                  fut.cancel(true) // interrupt the call; a timed out call is treated as abstain
                  None
              finally pool.shutdownNow()
            catch case NonFatal(_) => None
          }
          raw match
            case None =>
              abst += 1
              d.copy(reasons = (d.reasons :+ "adjudication_error_abstain").distinct)
            case Some(text) =>
              AdjudicationValidator.parse(text, req) match
                case Left(_) =>
                  inv += 1
                  d.copy(reasons = (d.reasons :+ "invalid_adjudication_output").distinct)
                case Right(resp) =>
                  if cached.isEmpty then
                    // a cache write that fails (disk full, read-only) is a lost cache entry, not an abort
                    try
                      stage.cache.foreach(
                        _.put(key, req, a.promptVersion, a.modelVersion, s.policyVersion, text)
                      )
                    catch case NonFatal(_) => ()
                  val trace = AdjudicationTrace(a.promptVersion, a.modelVersion, key, resp.outcome)
                  resp.outcome match
                    case AdjudicationVerdict.Accept =>
                      acc += 1
                      d.copy(
                        outcome = ResolutionOutcome.Accepted,
                        path = ResolutionPath.LlmAdjudicated,
                        reasons = (d.reasons :+ "llm_accept").distinct,
                        adjudication = Some(trace)
                      )
                    case AdjudicationVerdict.Reject =>
                      rej += 1
                      d.copy(
                        outcome = ResolutionOutcome.Rejected,
                        path = ResolutionPath.LlmAdjudicated,
                        reasons = (d.reasons :+ "llm_reject").distinct,
                        adjudication = Some(trace)
                      )
                    case AdjudicationVerdict.Abstain =>
                      abst += 1
                      d.copy(reasons = (d.reasons :+ "llm_abstain").distinct)
      }
      (
        updated,
        AdjudicationReport(
          elig.size,
          chosen.size,
          hits,
          acc,
          rej,
          abst,
          inv,
          elig.size - chosen.size
        )
      )
