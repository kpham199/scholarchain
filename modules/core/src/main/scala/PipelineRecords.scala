package scholarchain.core

import scholarchain.core.Ids.*
import scholarchain.core.Validation.*
import upickle.default.*

/** Records of the Hadoop pipeline (Phase 4). All start at schemaVersion 1 and are additive: no
  * existing record or wire format changed. `Schema.Supported` stays one global set; there is no
  * per-type version set because adding one would need a new mechanism in [[Validation.schema]].
  */
private[core] object PipelineChecks:
  def err(path: String, code: ValidationCode, msg: String): List[ValidationError] =
    List(ValidationError(path, code, msg))

  def hex64(path: String, s: String): List[ValidationError] =
    if s != null && s.matches("[0-9a-f]{64}") then Nil
    else err(path, ValidationCode.MalformedId, "must be 64 lower-case hex characters")

  /** Each element must be a token; the list must be strictly ascending by [[IdOrder]]. */
  def strictlyAscending(path: String, xs: List[String]): List[ValidationError] =
    xs.zip(xs.drop(1))
      .collect { case (x, y) if IdOrder.compare(x, y) >= 0 => y }
      .headOption
      .toList
      .flatMap(y =>
        err(path, ValidationCode.InvalidValue, s"must be strictly ascending and distinct at $y")
      )

  def prefixed(prefix: String, es: List[ValidationError]): List[ValidationError] =
    es.map(e => e.copy(path = s"$prefix.${e.path}"))

  def schemaV(v: Int): List[ValidationError] =
    schema("", v).map(_.copy(path = "schemaVersion"))

  def mentionRefErrors(
      path: String,
      ref: MentionRef,
      workId: WorkId,
      position: Int
  ): List[ValidationError] =
    MentionRef.of(workId, position) match
      case Right(expected) if expected.value == ref.value => Nil
      case Right(expected)                                =>
        err(
          path,
          ValidationCode.IdMismatch,
          s"expected ${expected.value} from workId and position, got ${ref.value}"
        )
      case Left(es) => es

import PipelineChecks.*

/** One rejected input record. The reject schema version is this type's own constant, not a config
  * key.
  *
  * @param sourceLocator
  *   file path and byte offset, or the record key
  * @param rawExcerpt
  *   the start of the raw record, truncated by the job to `hadoop.reject.maxExcerptChars`; may be
  *   empty (an empty record is a legitimate reject), never longer than the bound
  * @param rawSha256
  *   SHA-256 of the FULL raw record bytes, 64 lower-case hex
  */
final case class RejectRecord(
    schemaVersion: Int,
    jobName: String,
    reason: RejectReason,
    detail: String,
    sourceLocator: String,
    rawExcerpt: String,
    rawSha256: String,
    provenance: Provenance
)
object RejectRecord:
  val SchemaVersion = 1

  /** Hard ceiling applied when reading rejects from the wire. Jobs apply their configured
    * `hadoop.reject.maxExcerptChars` (validated against this ceiling by the config loader) through
    * [[errorsWith]] before writing.
    */
  val MaxExcerptCharsCeiling = 8192

  /** Validation with an explicit excerpt bound (characters, UTF-16 code units). */
  def errorsWith(r: RejectRecord, maxExcerptChars: Int): List[ValidationError] =
    schemaV(r.schemaVersion) ++ nonBlank("jobName", r.jobName) ++ nonBlank("detail", r.detail) ++
      nonBlank("sourceLocator", r.sourceLocator) ++ hex64("rawSha256", r.rawSha256) ++
      (if r.rawExcerpt == null then err("rawExcerpt", ValidationCode.MissingRequired, "null")
       else if r.rawExcerpt.length > maxExcerptChars then
         err(
           "rawExcerpt",
           ValidationCode.InvalidValue,
           s"longer than $maxExcerptChars characters: ${r.rawExcerpt.length}"
         )
       else Nil) ++ provenance("provenance", r.provenance)

  given validator: Validator[RejectRecord] = r => errorsWith(r, MaxExcerptCharsCeiling)
  given ReadWriter[RejectRecord]           = Wire.checked(macroRW[RejectRecord])

/** An external identifier found on one entity. `value` must already be normalized by
  * [[ExternalIds.normalize]].
  */
final case class ExactIdKey(
    schemaVersion: Int,
    scheme: IdScheme,
    value: String,
    entityKind: EntityKind,
    entityRef: String,
    source: SourceType,
    provenance: Provenance
)
object ExactIdKey:
  val SchemaVersion                      = 1
  given validator: Validator[ExactIdKey] = k =>
    schemaV(k.schemaVersion) ++
      (if ExternalIds.normalize(k.scheme, k.value).contains(k.value) then Nil
       else
         err(
           "value",
           ValidationCode.MalformedId,
           s"not a normalized ${k.scheme.wire}: ${k.value}"
         )) ++
      token("entityRef", k.entityRef) ++
      (k.entityKind match
        case EntityKind.Work    => WorkId.parse(k.entityRef).left.getOrElse(Nil)
        case EntityKind.Mention => MentionRef.parse(k.entityRef).left.getOrElse(Nil)
        case _                  => Nil) ++ provenance("provenance", k.provenance)
  given ReadWriter[ExactIdKey] = Wire.checked(macroRW[ExactIdKey])

/** All entities that share one (scheme, value). `members` are entity refs, strictly ascending by
  * [[IdOrder]], at least one. `memberSources` are the distinct sources of the members, ascending by
  * wire name, at least one. `conflict` is set by the producing job when the members cannot all be
  * the same entity.
  */
final case class ExactIdGroup(
    schemaVersion: Int,
    scheme: IdScheme,
    value: String,
    members: List[String],
    memberSources: List[SourceType],
    conflict: Boolean,
    provenance: Provenance
)
object ExactIdGroup:
  val SchemaVersion                        = 1
  given validator: Validator[ExactIdGroup] = g =>
    schemaV(g.schemaVersion) ++
      (if ExternalIds.normalize(g.scheme, g.value).contains(g.value) then Nil
       else
         err(
           "value",
           ValidationCode.MalformedId,
           s"not a normalized ${g.scheme.wire}: ${g.value}"
         )) ++
      (if g.members.isEmpty then err("members", ValidationCode.MissingRequired, "at least one")
       else g.members.flatMap(token("members", _)) ++ strictlyAscending("members", g.members)) ++
      (if g.memberSources.isEmpty then
         err("memberSources", ValidationCode.MissingRequired, "at least one")
       else strictlyAscending("memberSources", g.memberSources.map(_.wire))) ++
      provenance("provenance", g.provenance)
  given ReadWriter[ExactIdGroup] = Wire.checked(macroRW[ExactIdGroup])

/** Comparison features of two mentions. Features only, no decision.
  *
  * VERSIONING: this is the v1 feature set. The entity-resolution module consumes it; further
  * features must be added as a NEW schema version (additive, a new `featureVersion` and
  * `schemaVersion`), never by editing v1.
  *
  * Every Double is finite and in [0,1]; `yearDelta` and `sharedCoauthorSurnames` are >= 0.
  * `affiliationTokenJaccard` is `None` when either side has no affiliation.
  */
final case class MatchFeatures(
    surnameEqual: Boolean,
    givenNameInitialsCompatible: Boolean,
    normalizedNameEqual: Boolean,
    nameSimilarity: Double,
    orcidRelation: OrcidRelation,
    sharedCoauthorSurnames: Int,
    coauthorJaccard: Double,
    titleTokenJaccard: Double,
    yearDelta: Int,
    sameVenue: Boolean,
    affiliationTokenJaccard: Option[Double],
    sameSource: Boolean
)
object MatchFeatures:
  given validator: Validator[MatchFeatures] = f =>
    confidence("nameSimilarity", f.nameSimilarity) ++
      confidence("coauthorJaccard", f.coauthorJaccard) ++
      confidence("titleTokenJaccard", f.titleTokenJaccard) ++
      f.affiliationTokenJaccard.toList.flatMap(confidence("affiliationTokenJaccard", _)) ++
      nonNegative("sharedCoauthorSurnames", f.sharedCoauthorSurnames) ++
      nonNegative("yearDelta", f.yearDelta)
  given ReadWriter[MatchFeatures] = Wire.checked(macroRW[MatchFeatures])

/** A candidate pair of mentions with the blocking keys that produced it and its features.
  * Canonical: `mentionA < mentionB` by [[IdOrder]], never equal. `blockKeys` are tokens, strictly
  * ascending (sorted, distinct), at least one. `featureVersion` labels the feature definition.
  */
final case class MatchCandidate(
    schemaVersion: Int,
    mentionA: MentionRef,
    mentionB: MentionRef,
    blockKeys: List[String],
    features: MatchFeatures,
    featureVersion: String,
    provenance: Provenance
)
object MatchCandidate:
  val SchemaVersion                          = 1
  given validator: Validator[MatchCandidate] = c =>
    schemaV(c.schemaVersion) ++
      (IdOrder.compare(c.mentionA.value, c.mentionB.value) match
        case 0 =>
          err("pair", ValidationCode.SelfPair, s"self pair: ${c.mentionA.value}")
        case n if n > 0 =>
          err("pair", ValidationCode.NonCanonicalPair, "expected mentionA < mentionB")
        case _ => Nil) ++
      (if c.blockKeys.isEmpty then err("blockKeys", ValidationCode.MissingRequired, "at least one")
       else
         c.blockKeys
           .flatMap(token("blockKeys", _)) ++ strictlyAscending("blockKeys", c.blockKeys)) ++
      prefixed("features", MatchFeatures.validator.errors(c.features)) ++
      token("featureVersion", c.featureVersion) ++ provenance("provenance", c.provenance)
  given ReadWriter[MatchCandidate] = Wire.checked(macroRW[MatchCandidate])

/** One author position on one work. `researcherId` is PROVISIONAL: it is derived by the Hadoop job
  * ([[ResearcherId.resolve]]) before entity resolution and may be replaced by a resolved ID later.
  * `mentionRef` must equal [[MentionRef.of]]`(workId, position)`.
  */
final case class AuthorPaperRecord(
    schemaVersion: Int,
    mentionRef: MentionRef,
    workId: WorkId,
    position: Int,
    researcherId: ResearcherId,
    year: Int,
    source: SourceType,
    provenance: Provenance
)
object AuthorPaperRecord:
  val SchemaVersion                             = 1
  given validator: Validator[AuthorPaperRecord] = r =>
    schemaV(r.schemaVersion) ++ nonNegative("position", r.position) ++
      (if r.position >= 0 then mentionRefErrors("mentionRef", r.mentionRef, r.workId, r.position)
       else Nil) ++
      Validation.year("year", r.year) ++ provenance("provenance", r.provenance)
  given ReadWriter[AuthorPaperRecord] = Wire.checked(macroRW[AuthorPaperRecord])

/** Coauthor pair on one work, with the author positions and mention refs of both sides. Canonical:
  * `a < b` ([[Ids.pairErrors]]). `mentionRefA` is [[MentionRef.of]]`(workId, positionA)`, likewise
  * B; the two positions differ.
  */
final case class CoauthorPairRecord(
    schemaVersion: Int,
    a: ResearcherId,
    b: ResearcherId,
    workId: WorkId,
    year: Int,
    positionA: Int,
    positionB: Int,
    mentionRefA: MentionRef,
    mentionRefB: MentionRef,
    provenance: Provenance
)
object CoauthorPairRecord:
  val SchemaVersion                              = 1
  given validator: Validator[CoauthorPairRecord] = r =>
    schemaV(r.schemaVersion) ++ pairErrors("pair", r.a, r.b) ++ Validation.year("year", r.year) ++
      nonNegative("positionA", r.positionA) ++ nonNegative("positionB", r.positionB) ++
      (if r.positionA >= 0 then
         mentionRefErrors("mentionRefA", r.mentionRefA, r.workId, r.positionA)
       else Nil) ++
      (if r.positionB >= 0 then
         mentionRefErrors("mentionRefB", r.mentionRefB, r.workId, r.positionB)
       else Nil) ++
      (if r.positionA == r.positionB then
         err("positionB", ValidationCode.InvalidValue, "positionA and positionB must differ")
       else Nil) ++ provenance("provenance", r.provenance)
  given ReadWriter[CoauthorPairRecord] = Wire.checked(macroRW[CoauthorPairRecord])

/** Bibliographic detail of a work that does not belong in [[WorkRecord]]. `recordType` is the dblp
  * element name (`inproceedings`, `article`, ...) or the OpenAlex or Crossref type. Dates are kept
  * as source text. Optional fields are non-blank when present.
  */
final case class WorkDetail(
    schemaVersion: Int,
    workId: WorkId,
    recordType: String,
    eeLinks: List[String],
    urls: List[String],
    pages: Option[String],
    venueName: Option[String],
    volume: Option[String],
    number: Option[String],
    crossrefKey: Option[String],
    language: Option[String],
    publicationDate: Option[String],
    sourceModifiedDate: Option[String],
    provenance: Provenance
)
object WorkDetail:
  val SchemaVersion                      = 1
  given validator: Validator[WorkDetail] = w =>
    schemaV(w.schemaVersion) ++ nonBlank("recordType", w.recordType) ++
      w.eeLinks.flatMap(nonBlank("eeLinks", _)) ++ w.urls.flatMap(nonBlank("urls", _)) ++
      optNonBlank("pages", w.pages) ++ optNonBlank("venueName", w.venueName) ++
      optNonBlank("volume", w.volume) ++ optNonBlank("number", w.number) ++
      optNonBlank("crossrefKey", w.crossrefKey) ++ optNonBlank("language", w.language) ++
      optNonBlank("publicationDate", w.publicationDate) ++
      optNonBlank("sourceModifiedDate", w.sourceModifiedDate) ++ provenance(
        "provenance",
        w.provenance
      )
  given ReadWriter[WorkDetail] = Wire.checked(macroRW[WorkDetail])

/** One Hadoop counter. */
final case class CounterValue(group: String, name: String, value: Long)
object CounterValue:
  given validator: Validator[CounterValue] = c =>
    nonBlank("group", c.group) ++ nonBlank("name", c.name) ++
      (if c.value < 0 then
         err("value", ValidationCode.InvalidValue, s"must be >= 0, was ${c.value}")
       else Nil)
  given ReadWriter[CounterValue] = Wire.checked(macroRW[CounterValue])

/** Run report written as `_RUN.json` beside each job output. `counters` are sorted by group then
  * name (by [[IdOrder]]), distinct. Provenance is carried by the manifest.
  */
final case class RunReport(
    schemaVersion: Int,
    manifest: RunManifest,
    counters: List[CounterValue],
    inputs: List[String],
    outputs: List[String]
)
object RunReport:
  val SchemaVersion                     = 1
  given validator: Validator[RunReport] = r =>
    schemaV(r.schemaVersion) ++
      (if r.manifest == null then
         err("manifest", ValidationCode.MissingProvenance, "manifest is required")
       else prefixed("manifest", summon[Validator[RunManifest]].errors(r.manifest))) ++
      r.counters.flatMap(c => prefixed("counters", CounterValue.validator.errors(c))) ++
      r.counters
        .zip(r.counters.drop(1))
        .collect {
          case (x, y)
              if IdOrder.compare(x.group, y.group) > 0 ||
                (x.group == y.group && IdOrder.compare(x.name, y.name) >= 0) =>
            err(
              "counters",
              ValidationCode.InvalidValue,
              s"must be sorted by group then name and distinct at ${y.group}/${y.name}"
            )
        }
        .headOption
        .toList
        .flatten ++ r.inputs.flatMap(nonBlank("inputs", _)) ++
      r.outputs.flatMap(nonBlank("outputs", _))
  given ReadWriter[RunReport] = Wire.checked(macroRW[RunReport])

/** Link from one entity to an enrichment entity. `work_topic`: `fromRef` is a [[WorkId]];
  * `mention_institution`: `fromRef` is a [[MentionRef]]. `toRef` is a token. `score` in [0,1] when
  * present. (`work_cites` is deferred.)
  */
final case class EnrichmentLink(
    schemaVersion: Int,
    linkType: LinkType,
    fromRef: String,
    toRef: String,
    score: Option[Double],
    source: SourceType,
    provenance: Provenance
)
object EnrichmentLink:
  val SchemaVersion                          = 1
  given validator: Validator[EnrichmentLink] = l =>
    schemaV(l.schemaVersion) ++ token("fromRef", l.fromRef) ++ token("toRef", l.toRef) ++
      (l.linkType match
        case LinkType.WorkTopic          => WorkId.parse(l.fromRef).left.getOrElse(Nil)
        case LinkType.MentionInstitution =>
          MentionRef.parse(l.fromRef).left.getOrElse(Nil)) ++ l.score.toList.flatMap(
        confidence("score", _)
      ) ++ provenance("provenance", l.provenance)
  given ReadWriter[EnrichmentLink] = Wire.checked(macroRW[EnrichmentLink])
