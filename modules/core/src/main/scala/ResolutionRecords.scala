package scholarchain.core

import scholarchain.core.Ids.*
import scholarchain.core.PipelineChecks.*
import scholarchain.core.Validation.*
import upickle.default.*

/** Records of entity resolution (Phase 5). All start at schemaVersion 1 and are additive: no
  * existing record, ID formula or wire format changed. `MatchCandidate` and `MatchFeatures` stay at
  * v1; `Schema.Supported` stays one global set.
  */

/** Trace of one LLM (or fake) adjudication, embedded in [[ResolutionDecision]]. A value type: it
  * has no `schemaVersion` of its own (it is versioned with its parent).
  *
  * @param promptVersion
  *   label of the prompt template, a token (for example `adj-prompt-v1`)
  * @param modelVersion
  *   human readable model label, 1 to 128 characters, non-blank, no control characters. Spaces and
  *   commas are allowed on purpose (the approved label is `none, fake adjudicator only`), so this
  *   is NOT a token.
  * @param cacheKey
  *   64 lower-case hex, the key under which the adjudication response is cached
  * @param verdict
  *   what the adjudicator answered
  */
final case class AdjudicationTrace(
    promptVersion: String,
    modelVersion: String,
    cacheKey: String,
    verdict: AdjudicationVerdict
)
object AdjudicationTrace:
  val MaxModelVersionChars = 128

  def modelVersionErrors(path: String, s: String): List[ValidationError] =
    if s == null || s.trim.isEmpty then
      err(path, ValidationCode.MissingRequired, "must not be blank")
    else if s.length > MaxModelVersionChars || s.exists(Character.isISOControl) then
      err(
        path,
        ValidationCode.InvalidValue,
        s"must be at most $MaxModelVersionChars chars without control characters"
      )
    else Nil

  given validator: Validator[AdjudicationTrace] = t =>
    token("promptVersion", t.promptVersion) ++ modelVersionErrors("modelVersion", t.modelVersion) ++
      hex64("cacheKey", t.cacheKey)
  given ReadWriter[AdjudicationTrace] = Wire.checked(macroRW[AdjudicationTrace])

private[core] object ResolutionChecks:
  /** `left`/`right` / member syntax for the two resolvable kinds. */
  def refErrors(path: String, kind: EntityKind, ref: String): List[ValidationError] =
    kind match
      case EntityKind.Mention =>
        MentionRef.parse(ref).left.map(prefixed(path, _)).left.getOrElse(Nil)
      case EntityKind.Work => WorkId.parse(ref).left.map(prefixed(path, _)).left.getOrElse(Nil)
      case _               => Nil

  def kindErrors(kind: EntityKind): List[ValidationError] =
    kind match
      case EntityKind.Mention | EntityKind.Work => Nil
      case other                                =>
        err(
          "entityKind",
          ValidationCode.InvalidValue,
          s"only mention and work can be resolved, got ${other.wire}"
        )

import ResolutionChecks.*

/** The decision for one canonical pair of mentions or works.
  *
  * `left < right` by [[IdOrder]], never equal (`SelfPair` / `NonCanonicalPair`). `score` is in
  * [0,1] when present; the `probabilistic` and `llm_adjudicated` paths require it. `reasonCodes`
  * are tokens, distinct, at least one. `evidenceIds` are tokens, distinct (may be empty).
  * `adjudication` is present exactly when `path` is `llm_adjudicated`. A `conflict` is never
  * adjudicable.
  */
final case class ResolutionDecision(
    schemaVersion: Int,
    entityKind: EntityKind,
    left: String,
    right: String,
    outcome: ResolutionOutcome,
    path: ResolutionPath,
    score: Option[Double],
    policyVersion: String,
    featureVersion: String,
    evidenceIds: List[String],
    reasonCodes: List[String],
    adjudication: Option[AdjudicationTrace],
    provenance: Provenance
)
object ResolutionDecision:
  val SchemaVersion = 1

  given validator: Validator[ResolutionDecision] = d =>
    schemaV(d.schemaVersion) ++ kindErrors(d.entityKind) ++
      refErrors("left", d.entityKind, d.left) ++ refErrors("right", d.entityKind, d.right) ++
      (if token("left", d.left).isEmpty && token("right", d.right).isEmpty then
         IdOrder.compare(d.left, d.right) match
           case 0          => err("pair", ValidationCode.SelfPair, s"self pair: ${d.left}")
           case n if n > 0 =>
             err("pair", ValidationCode.NonCanonicalPair, "expected left < right")
           case _ => Nil
       else Nil) ++
      d.score.toList.flatMap(confidence("score", _)) ++
      ((d.path, d.score) match
        case (ResolutionPath.Probabilistic | ResolutionPath.LlmAdjudicated, None) =>
          err("score", ValidationCode.MissingRequired, s"required for path ${d.path.wire}")
        case _ => Nil) ++
      token("policyVersion", d.policyVersion) ++ token("featureVersion", d.featureVersion) ++
      d.evidenceIds.flatMap(token("evidenceIds", _)) ++ distinct("evidenceIds", d.evidenceIds) ++
      (if d.reasonCodes.isEmpty then
         err("reasonCodes", ValidationCode.MissingRequired, "at least one")
       else
         d.reasonCodes
           .flatMap(token("reasonCodes", _)) ++ distinct("reasonCodes", d.reasonCodes)) ++
      d.adjudication.toList.flatMap(a =>
        prefixed("adjudication", AdjudicationTrace.validator.errors(a))
      ) ++
      ((d.path, d.adjudication) match
        case (ResolutionPath.LlmAdjudicated, None) =>
          err("adjudication", ValidationCode.MissingRequired, "required for path llm_adjudicated")
        case (p, Some(_)) if p != ResolutionPath.LlmAdjudicated =>
          err("adjudication", ValidationCode.InvalidValue, "only allowed for path llm_adjudicated")
        case _ => Nil) ++
      (if d.outcome == ResolutionOutcome.Conflict && d.path == ResolutionPath.LlmAdjudicated then
         err("path", ValidationCode.InvalidValue, "a conflict is never adjudicable")
       else Nil) ++ provenance("provenance", d.provenance)
  given ReadWriter[ResolutionDecision] = Wire.checked(macroRW[ResolutionDecision])

/** One resolved cluster. `resolvedId` is a [[ResearcherId]] for mention clusters (ORCID based when
  * the cluster has a valid ORCID, else [[ResearcherId.fromCluster]]) and a [[WorkId]] for work
  * clusters. `members` are [[MentionRef]]s or [[WorkId]]s, strictly ascending by [[IdOrder]], at
  * least one.
  */
final case class ResolvedCluster(
    schemaVersion: Int,
    entityKind: EntityKind,
    resolvedId: String,
    members: List[String],
    policyVersion: String,
    provenance: Provenance
)
object ResolvedCluster:
  val SchemaVersion = 1

  given validator: Validator[ResolvedCluster] = c =>
    schemaV(c.schemaVersion) ++ kindErrors(c.entityKind) ++
      (c.entityKind match
        case EntityKind.Mention =>
          ResearcherId.parse(c.resolvedId).left.map(prefixed("resolvedId", _)).left.getOrElse(Nil)
        case EntityKind.Work =>
          WorkId.parse(c.resolvedId).left.map(prefixed("resolvedId", _)).left.getOrElse(Nil)
        case _ => Nil) ++
      (if c.members.isEmpty then err("members", ValidationCode.MissingRequired, "at least one")
       else
         c.members.flatMap(m => token("members", m) ++ refErrors("members", c.entityKind, m)) ++
           strictlyAscending("members", c.members)) ++
      token("policyVersion", c.policyVersion) ++ provenance("provenance", c.provenance)
  given ReadWriter[ResolvedCluster] = Wire.checked(macroRW[ResolvedCluster])
