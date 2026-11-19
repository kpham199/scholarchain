package scholarchain.core

import scholarchain.core.Ids.*
import scholarchain.core.Validation.*
import upickle.default.*

/** Serialization helpers. Output is deterministic: field order is declaration order, maps are
  * written with keys sorted, options are uPickle's default (`None` is `null`, `Some(v)` is the bare
  * value `v`), no pretty printing.
  */
object Wire:
  /** Wrap a derived ReadWriter so that every read is validated; invalid wire data throws
    * [[ContractViolation]].
    */
  def checked[A](base: ReadWriter[A])(using v: Validator[A]): ReadWriter[A] =
    base.bimap[A](
      identity,
      a =>
        v.errors(a) match
          case Nil => a
          case es  => throw new ContractViolation(es)
    )

  def write[A: Writer](a: A): String = upickle.default.write(a)

  /** Parse and validate; never throws for bad input. */
  def read[A: Reader](json: String): Either[List[ValidationError], A] =
    try Right(upickle.default.read[A](json))
    catch
      case scala.util.control.NonFatal(t) =>
        def find(x: Throwable): Option[ContractViolation] = x match
          case null                 => None
          case c: ContractViolation => Some(c)
          case other => if other.getCause eq other then None else find(other.getCause)
        Left(
          find(t)
            .map(_.errors)
            .getOrElse {
              def chain(x: Throwable, depth: Int): List[String] =
                if x == null || depth > 8 then Nil
                else x.toString :: chain(x.getCause, depth + 1)
              val m    = chain(t, 0).mkString(" <- ")
              val code =
                if m.contains("provenance") then ValidationCode.MissingProvenance
                else ValidationCode.MalformedWire
              List(ValidationError("$", code, m))
            }
        )

/** String to string map whose wire form is a JSON object with keys sorted. */
final case class StringMap(values: Map[String, String])
object StringMap:
  val empty: StringMap        = StringMap(Map.empty)
  given ReadWriter[StringMap] = readwriter[ujson.Value].bimap[StringMap](
    m =>
      ujson.Obj.from(
        m.values.toSeq.sortBy(_._1)(using IdOrder).map((k, v) => k -> (ujson.Str(v): ujson.Value))
      ),
    j => StringMap(j.obj.iterator.map((k, v) => k -> v.str).toMap)
  )

/** Inclusive year window. */
final case class TimeWindow(startYear: Int, endYear: Int)
object TimeWindow:
  val validator: Validator[TimeWindow] = w =>
    year("startYear", w.startYear) ++ year("endYear", w.endYear) ++
      (if w.startYear > w.endYear then
         List(
           ValidationError(
             "startYear",
             ValidationCode.InvalidTimeWindow,
             s"start ${w.startYear} is after end ${w.endYear}"
           )
         )
       else Nil)
  given Validator[TimeWindow]  = validator
  given ReadWriter[TimeWindow] = Wire.checked(macroRW[TimeWindow])

/** Where data came from and how it was produced (CLAUDE.md Provenance rule).
  *
  * @param datasetId
  *   dataset ID from `datasets/dataset-manifest.yaml` (for example `dblp`)
  * @param datasetVersion
  *   snapshot or version string from the manifest
  * @param codeVersion
  *   git commit, 7 to 40 lower-case hex digits, optionally suffixed `-dirty`
  * @param parameters
  *   job parameters; values are never secrets
  * @param outputLocation
  *   where the output was written (URI or path)
  */
final case class Provenance(
    schemaVersion: Int,
    datasetId: String,
    datasetVersion: String,
    codeVersion: String,
    parameters: StringMap,
    outputLocation: String
)
object Provenance:
  val SchemaVersion  = 1
  private val Commit = "[0-9a-f]{7,40}(-dirty)?"

  def apply(
      datasetId: String,
      datasetVersion: String,
      codeVersion: String,
      parameters: Map[String, String],
      outputLocation: String
  ): Provenance =
    Provenance(
      SchemaVersion,
      datasetId,
      datasetVersion,
      codeVersion,
      StringMap(parameters),
      outputLocation
    )

  private def req(path: String, s: String) =
    if s == null || s.trim.isEmpty then
      List(ValidationError(path, ValidationCode.MissingProvenance, "must not be blank"))
    else Nil

  val validator: Validator[Provenance] = p =>
    schema("", p.schemaVersion).map(e => e.copy(path = "schemaVersion")) ++
      req("datasetId", p.datasetId) ++ req("datasetVersion", p.datasetVersion) ++
      req("outputLocation", p.outputLocation) ++
      (if p.codeVersion == null || !p.codeVersion.matches(Commit) then
         List(
           ValidationError(
             "codeVersion",
             ValidationCode.MissingProvenance,
             "must be a git commit (7-40 lower-case hex, optional -dirty)"
           )
         )
       else Nil)
  given Validator[Provenance]  = validator
  given ReadWriter[Provenance] = Wire.checked(macroRW[Provenance])

// ---------------------------------------------------------------- source records

/** A work (paper, chapter, book) from one source. */
final case class WorkRecord(
    schemaVersion: Int,
    workId: WorkId,
    source: SourceType,
    sourceRecordId: String,
    title: String,
    year: Int,
    doi: Option[String],
    venueId: Option[String],
    provenance: Provenance
)
object WorkRecord:
  val SchemaVersion                      = 1
  given validator: Validator[WorkRecord] = w =>
    schema("", w.schemaVersion).map(_.copy(path = "schemaVersion")) ++
      token("sourceRecordId", w.sourceRecordId) ++ nonBlank("title", w.title) ++
      year("year", w.year) ++ w.doi.toList.flatMap(doi("doi", _)) ++
      w.venueId.toList.flatMap(token("venueId", _)) ++ provenance("provenance", w.provenance)
  given ReadWriter[WorkRecord] = Wire.checked(macroRW[WorkRecord])

/** One author or editor name occurrence on one work, before resolution. */
final case class AuthorMention(
    schemaVersion: Int,
    workId: WorkId,
    position: Int,
    source: SourceType,
    rawName: String,
    sourceOrcid: Option[String],
    affiliationRaw: Option[String],
    provenance: Provenance
)
object AuthorMention:
  val SchemaVersion                         = 1
  given validator: Validator[AuthorMention] = m =>
    schema("", m.schemaVersion).map(_.copy(path = "schemaVersion")) ++
      nonNegative("position", m.position) ++ nonBlank("rawName", m.rawName) ++
      m.sourceOrcid.toList.flatMap(orcid("sourceOrcid", _)) ++
      optNonBlank("affiliationRaw", m.affiliationRaw) ++ provenance("provenance", m.provenance)
  given ReadWriter[AuthorMention] = Wire.checked(macroRW[AuthorMention])

/** A resolved researcher. If `orcid` is present the ID must be the ORCID based ID. */
final case class CanonicalResearcher(
    schemaVersion: Int,
    researcherId: ResearcherId,
    displayName: String,
    orcid: Option[String],
    nameVariants: List[String],
    provenance: Provenance
)
object CanonicalResearcher:
  val SchemaVersion                               = 1
  given validator: Validator[CanonicalResearcher] = r =>
    schema("", r.schemaVersion).map(_.copy(path = "schemaVersion")) ++
      nonBlank("displayName", r.displayName) ++ r.orcid.toList.flatMap { o =>
        orcid("orcid", o) ++ (if r.researcherId.value != "rid:orcid:" + o then
                                List(
                                  ValidationError(
                                    "researcherId",
                                    ValidationCode.IdMismatch,
                                    "researcherId must be rid:orcid:<orcid> when orcid is present"
                                  )
                                )
                              else Nil)
      } ++ provenance("provenance", r.provenance)
  given ReadWriter[CanonicalResearcher] = Wire.checked(macroRW[CanonicalResearcher])

/** Link between a work and a resolved researcher. `role` is `author` or `editor`. */
final case class AuthorshipRecord(
    schemaVersion: Int,
    workId: WorkId,
    researcherId: ResearcherId,
    position: Int,
    role: String,
    matchConfidence: Double,
    provenance: Provenance
)
object AuthorshipRecord:
  val SchemaVersion                            = 1
  given validator: Validator[AuthorshipRecord] = a =>
    schema("", a.schemaVersion).map(_.copy(path = "schemaVersion")) ++
      nonNegative("position", a.position) ++
      (if a.role == "author" || a.role == "editor" then Nil
       else
         List(
           ValidationError("role", ValidationCode.InvalidValue, "role must be author or editor")
         )) ++
      confidence("matchConfidence", a.matchConfidence) ++ provenance("provenance", a.provenance)
  given ReadWriter[AuthorshipRecord] = Wire.checked(macroRW[AuthorshipRecord])

/** The set of researchers on one work: strictly ascending (canonical order), no duplicates. */
final case class PublicationTeam(
    schemaVersion: Int,
    workId: WorkId,
    year: Int,
    researcherIds: List[ResearcherId],
    provenance: Provenance
)
object PublicationTeam:
  val SchemaVersion                           = 1
  given validator: Validator[PublicationTeam] = t =>
    schema("", t.schemaVersion)
      .map(_.copy(path = "schemaVersion")) ++ Validation.year("year", t.year) ++
      (if t.researcherIds.isEmpty then
         List(
           ValidationError(
             "researcherIds",
             ValidationCode.MissingRequired,
             "team must not be empty"
           )
         )
       else Nil) ++
      t.researcherIds
        .zip(t.researcherIds.drop(1))
        .flatMap((x, y) => pairErrors("researcherIds", x, y)) ++ provenance(
        "provenance",
        t.provenance
      )
  given ReadWriter[PublicationTeam] = Wire.checked(macroRW[PublicationTeam])

/** Undirected coauthor pair seen on one work. Canonical: a < b (see [[Ids.canonicalPair]]). */
final case class CoauthorPairCandidate(
    schemaVersion: Int,
    a: ResearcherId,
    b: ResearcherId,
    workId: WorkId,
    year: Int,
    provenance: Provenance
)
object CoauthorPairCandidate:
  val SchemaVersion                                 = 1
  given validator: Validator[CoauthorPairCandidate] = c =>
    schema("", c.schemaVersion)
      .map(_.copy(path = "schemaVersion")) ++ pairErrors("pair", c.a, c.b) ++
      Validation.year("year", c.year) ++ provenance("provenance", c.provenance)
  given ReadWriter[CoauthorPairCandidate] = Wire.checked(macroRW[CoauthorPairCandidate])

/** Aggregated undirected coauthor edge in a graph window. `weight` = number of distinct works. */
final case class CoauthorEdge(
    schemaVersion: Int,
    edgeId: CoauthorEdgeId,
    a: ResearcherId,
    b: ResearcherId,
    window: TimeWindow,
    policyVersion: String,
    weight: Int,
    workIds: List[WorkId],
    provenance: Provenance
)
object CoauthorEdge:
  val SchemaVersion                        = 1
  given validator: Validator[CoauthorEdge] = e =>
    schema("", e.schemaVersion)
      .map(_.copy(path = "schemaVersion")) ++ pairErrors("pair", e.a, e.b) ++
      timeWindow("window", e.window) ++ nonBlank("policyVersion", e.policyVersion) ++
      (if e.weight < 1 || e.weight != e.workIds.distinct.size then
         List(
           ValidationError(
             "weight",
             ValidationCode.InvalidValue,
             "weight must equal count of distinct workIds (>= 1)"
           )
         )
       else Nil) ++
      (CoauthorEdgeId.of(e.a, e.b, e.window, e.policyVersion) match
        case Right(id) if id.value != e.edgeId.value =>
          List(
            ValidationError("edgeId", ValidationCode.IdMismatch, "edgeId does not match its inputs")
          )
        case _ => Nil) ++ provenance("provenance", e.provenance)
  given ReadWriter[CoauthorEdge] = Wire.checked(macroRW[CoauthorEdge])

/** One metric value. */
final case class MetricValue(metric: CollaborationMetric, value: Double)
object MetricValue:
  given validator: Validator[MetricValue] = m => finite("value", m.value)
  given ReadWriter[MetricValue]           = Wire.checked(macroRW[MetricValue])

/** Collaboration metrics of one researcher in one window under one policy. */
final case class ResearcherMetrics(
    schemaVersion: Int,
    researcherId: ResearcherId,
    window: TimeWindow,
    policyVersion: String,
    values: List[MetricValue],
    provenance: Provenance
)
object ResearcherMetrics:
  val SchemaVersion                             = 1
  given validator: Validator[ResearcherMetrics] = m =>
    schema("", m.schemaVersion).map(_.copy(path = "schemaVersion")) ++
      timeWindow("window", m.window) ++ nonBlank("policyVersion", m.policyVersion) ++
      m.values.flatMap(v => finite("values.value", v.value)) ++
      distinct("values.metric", m.values.map(_.metric.wire)) ++ provenance(
        "provenance",
        m.provenance
      )
  given ReadWriter[ResearcherMetrics] = Wire.checked(macroRW[ResearcherMetrics])

/** Publication venue. */
final case class Venue(
    schemaVersion: Int,
    venueId: String,
    name: String,
    issns: List[String],
    provenance: Provenance
)
object Venue:
  val SchemaVersion                 = 1
  given validator: Validator[Venue] = v =>
    schema("", v.schemaVersion).map(_.copy(path = "schemaVersion")) ++ token(
      "venueId",
      v.venueId
    ) ++
      nonBlank("name", v.name) ++ provenance("provenance", v.provenance)
  given ReadWriter[Venue] = Wire.checked(macroRW[Venue])

/** Institution. `rorId` is the ROR identifier when known. */
final case class Institution(
    schemaVersion: Int,
    institutionId: String,
    name: String,
    rorId: Option[String],
    provenance: Provenance
)
object Institution:
  val SchemaVersion                       = 1
  given validator: Validator[Institution] = i =>
    schema("", i.schemaVersion).map(_.copy(path = "schemaVersion")) ++
      token("institutionId", i.institutionId) ++ nonBlank("name", i.name) ++
      i.rorId.toList.flatMap(token("rorId", _)) ++ provenance("provenance", i.provenance)
  given ReadWriter[Institution] = Wire.checked(macroRW[Institution])

/** Topic or subject label. */
final case class Topic(
    schemaVersion: Int,
    topicId: String,
    label: String,
    provenance: Provenance
)
object Topic:
  val SchemaVersion                 = 1
  given validator: Validator[Topic] = t =>
    schema("", t.schemaVersion).map(_.copy(path = "schemaVersion")) ++ token(
      "topicId",
      t.topicId
    ) ++
      nonBlank("label", t.label) ++ provenance("provenance", t.provenance)
  given ReadWriter[Topic] = Wire.checked(macroRW[Topic])

/** Entity-resolution decision linking a mention reference to a researcher. */
final case class MatchDecision(
    schemaVersion: Int,
    mentionRef: String,
    researcherId: ResearcherId,
    outcome: MatchOutcome,
    confidence: Double,
    policyVersion: String,
    reasons: List[String],
    provenance: Provenance
)
object MatchDecision:
  val SchemaVersion                         = 1
  given validator: Validator[MatchDecision] = d =>
    schema("", d.schemaVersion)
      .map(_.copy(path = "schemaVersion")) ++ token("mentionRef", d.mentionRef) ++
      Validation.confidence("confidence", d.confidence) ++ nonBlank(
        "policyVersion",
        d.policyVersion
      ) ++
      provenance("provenance", d.provenance)
  given ReadWriter[MatchDecision] = Wire.checked(macroRW[MatchDecision])

// ---------------------------------------------------------------- graph and runtime records

/** Graph node. `nodeType` is a label such as Researcher, Work, Venue. */
final case class GraphNode(
    schemaVersion: Int,
    nodeId: String,
    nodeType: String,
    properties: StringMap,
    provenance: Provenance
)
object GraphNode:
  val SchemaVersion                     = 1
  given validator: Validator[GraphNode] = n =>
    schema("", n.schemaVersion).map(_.copy(path = "schemaVersion")) ++ token("nodeId", n.nodeId) ++
      nonBlank("nodeType", n.nodeType) ++ provenance("provenance", n.provenance)
  given ReadWriter[GraphNode] = Wire.checked(macroRW[GraphNode])

/** Graph edge. Undirected edges need `from < to`; `edgeId` must match [[GraphEdgeId.of]]. */
final case class GraphEdge(
    schemaVersion: Int,
    edgeId: GraphEdgeId,
    edgeType: String,
    from: String,
    to: String,
    directed: Boolean,
    policyVersion: String,
    evidenceIds: List[String],
    weight: Double,
    provenance: Provenance
)
object GraphEdge:
  val SchemaVersion                     = 1
  given validator: Validator[GraphEdge] = e =>
    schema("", e.schemaVersion).map(_.copy(path = "schemaVersion")) ++ finite("weight", e.weight) ++
      e.evidenceIds.flatMap(token("evidenceIds", _)) ++
      (GraphEdgeId.of(e.edgeType, e.from, e.to, e.directed, e.policyVersion, e.evidenceIds) match
        case Left(es)                                => es
        case Right(id) if id.value != e.edgeId.value =>
          List(
            ValidationError("edgeId", ValidationCode.IdMismatch, "edgeId does not match its inputs")
          )
        case _ => Nil) ++ provenance("provenance", e.provenance)
  given ReadWriter[GraphEdge] = Wire.checked(macroRW[GraphEdge])

/** One piece of evidence found by a retrieval step. `score` is in [0,1]. */
final case class EvidenceItem(
    schemaVersion: Int,
    evidenceId: String,
    evidenceType: EvidenceType,
    refId: String,
    retrievalStep: String,
    snippet: Option[String],
    score: Double,
    provenance: Provenance
)
object EvidenceItem:
  val SchemaVersion                        = 1
  given validator: Validator[EvidenceItem] = i =>
    schema("", i.schemaVersion).map(_.copy(path = "schemaVersion")) ++ token(
      "evidenceId",
      i.evidenceId
    ) ++
      token("refId", i.refId) ++ nonBlank("retrievalStep", i.retrievalStep) ++
      confidence("score", i.score) ++ provenance("provenance", i.provenance)
  given ReadWriter[EvidenceItem] = Wire.checked(macroRW[EvidenceItem])

/** All evidence gathered for one plan. Evidence IDs are unique within a bundle. */
final case class EvidenceBundle(
    schemaVersion: Int,
    bundleId: String,
    items: List[EvidenceItem],
    provenance: Provenance
)
object EvidenceBundle:
  val SchemaVersion                          = 1
  given validator: Validator[EvidenceBundle] = b =>
    schema("", b.schemaVersion)
      .map(_.copy(path = "schemaVersion")) ++ token("bundleId", b.bundleId) ++
      distinct("items.evidenceId", b.items.map(_.evidenceId)) ++ provenance(
        "provenance",
        b.provenance
      )
  given ReadWriter[EvidenceBundle] = Wire.checked(macroRW[EvidenceBundle])

/** One step of a query plan. */
final case class PlanStep(operation: QueryOperation, arguments: StringMap)
object PlanStep:
  given ReadWriter[PlanStep] = macroRW[PlanStep]

/** Plan for answering a question. */
final case class QueryPlan(
    schemaVersion: Int,
    planId: String,
    question: String,
    steps: List[PlanStep],
    window: Option[TimeWindow],
    provenance: Provenance
)
object QueryPlan:
  val SchemaVersion                     = 1
  given validator: Validator[QueryPlan] = q =>
    schema("", q.schemaVersion).map(_.copy(path = "schemaVersion")) ++ token("planId", q.planId) ++
      nonBlank("question", q.question) ++
      (if q.steps.isEmpty then
         List(
           ValidationError("steps", ValidationCode.MissingRequired, "plan needs at least one step")
         )
       else Nil) ++ q.window.toList.flatMap(timeWindow("window", _)) ++ provenance(
        "provenance",
        q.provenance
      )
  given ReadWriter[QueryPlan] = Wire.checked(macroRW[QueryPlan])

/** One claim of an answer. Anything other than `Unsupported` must cite at least one evidence ID. */
final case class AnswerClaim(
    schemaVersion: Int,
    claimId: String,
    text: String,
    evidenceIds: List[String],
    status: VerificationStatus,
    confidence: Double,
    provenance: Provenance
)
object AnswerClaim:
  val SchemaVersion                       = 1
  given validator: Validator[AnswerClaim] = c =>
    schema("", c.schemaVersion).map(_.copy(path = "schemaVersion")) ++ token(
      "claimId",
      c.claimId
    ) ++
      nonBlank("text", c.text) ++ c.evidenceIds.flatMap(token("evidenceIds", _)) ++
      (if c.status != VerificationStatus.Unsupported && c.evidenceIds.isEmpty then
         List(
           ValidationError(
             "evidenceIds",
             ValidationCode.MissingRequired,
             "a claim without evidence must be unsupported"
           )
         )
       else Nil) ++ Validation.confidence("confidence", c.confidence) ++ provenance(
        "provenance",
        c.provenance
      )
  given ReadWriter[AnswerClaim] = Wire.checked(macroRW[AnswerClaim])

/** Final answer: text plus verified claims. */
final case class AnswerResponse(
    schemaVersion: Int,
    planId: String,
    bundleId: String,
    answerText: String,
    claims: List[AnswerClaim],
    provenance: Provenance
)
object AnswerResponse:
  val SchemaVersion                          = 1
  given validator: Validator[AnswerResponse] = r =>
    schema("", r.schemaVersion).map(_.copy(path = "schemaVersion")) ++ token("planId", r.planId) ++
      token("bundleId", r.bundleId) ++ nonBlank("answerText", r.answerText) ++
      distinct("claims.claimId", r.claims.map(_.claimId)) ++
      r.claims.flatMap(c => c.validate.map(e => e.copy(path = s"claims.${e.path}"))) ++
      provenance("provenance", r.provenance)
  given ReadWriter[AnswerResponse] = Wire.checked(macroRW[AnswerResponse])

/** Immutable manifest of one run. `runId` must equal [[RunId.compute]] of the other fields.
  *
  * Uniqueness without timestamps: the caller supplies `runNonce` (use [[RunManifest.freshNonce]], a
  * random UUID v4) once when the run starts and stores the manifest unchanged. The ID is a
  * deterministic hash of the manifest content including the nonce, so two runs with the same inputs
  * and parameters still get different IDs, the ID can be recomputed and verified on read, and no
  * clock is involved.
  */
final case class RunManifest(
    schemaVersion: Int,
    runId: RunId,
    runNonce: String,
    jobName: String,
    provenance: Provenance
)
object RunManifest:
  val SchemaVersion        = 1
  def freshNonce(): String = java.util.UUID.randomUUID().toString

  def create(
      runNonce: String,
      jobName: String,
      provenance: Provenance
  ): Either[List[ValidationError], RunManifest] =
    RunManifest(
      SchemaVersion,
      RunId.compute(runNonce, jobName, provenance),
      runNonce,
      jobName,
      provenance
    ).validated

  given validator: Validator[RunManifest] = m =>
    schema("", m.schemaVersion).map(_.copy(path = "schemaVersion")) ++
      (if m.runNonce != null && m.runNonce.matches(
           "[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}"
         )
       then Nil
       else
         List(
           ValidationError("runNonce", ValidationCode.MalformedId, "must be a lower-case UUID v4")
         )) ++
      nonBlank("jobName", m.jobName) ++ provenance("provenance", m.provenance) ++
      (if m.provenance != null && m.runNonce != null && m.jobName != null &&
         RunId.compute(m.runNonce, m.jobName, m.provenance).value != m.runId.value
       then
         List(
           ValidationError(
             "runId",
             ValidationCode.IdMismatch,
             "runId does not match manifest content"
           )
         )
       else Nil)
  given ReadWriter[RunManifest] = Wire.checked(macroRW[RunManifest])
