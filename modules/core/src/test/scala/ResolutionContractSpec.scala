package scholarchain.core

import org.scalatest.funsuite.AnyFunSuite
import scholarchain.core.Ids.*
import scholarchain.core.Validation.*
import upickle.default.*

/** Phase 5 contracts: enums, ResolutionDecision, ResolvedCluster, AdjudicationTrace and
  * `ResearcherId.fromCluster`. The `fromCluster` vector was computed independently with `sha256sum`
  * over the documented length-prefixed byte stream (see [[Hashing]]).
  */
class ResolutionContractSpec extends AnyFunSuite:
  import Fixtures.*
  import Fixtures4.*
  import Fixtures5.*

  private def codes[A](r: Either[List[ValidationError], A]): Set[ValidationCode] =
    r.left.getOrElse(Nil).map(_.code).toSet

  private val d = exactDecision
  private val l = llmDecision

  // ---------------------------------------------------------------- enums
  test("Phase 5 enum wire names are frozen and round-trip") {
    assert(
      ResolutionOutcome.values.map(_.wire).toList ==
        List("accepted", "rejected", "unresolved", "conflict")
    )
    assert(
      ResolutionPath.values.map(_.wire).toList ==
        List("exact_id", "deterministic_bibliographic", "probabilistic", "llm_adjudicated")
    )
    assert(AdjudicationVerdict.values.map(_.wire).toList == List("accept", "reject", "abstain"))
    ResolutionOutcome.values.foreach(v => assert(read[ResolutionOutcome](write(v)) == v))
    ResolutionPath.values.foreach(v => assert(read[ResolutionPath](write(v)) == v))
    AdjudicationVerdict.values.foreach(v => assert(read[AdjudicationVerdict](write(v)) == v))
    assert(Wire.read[ResolutionOutcome]("\"Accepted\"").isLeft)
    assert(Wire.read[ResolutionPath]("\"llm\"").isLeft)
    assert(Wire.read[AdjudicationVerdict]("\"unknown\"").isLeft)
  }

  // ---------------------------------------------------------------- fromCluster
  test("ResearcherId.fromCluster frozen vector (sha256sum over the length-prefixed encoding)") {
    // printf '34:scholarchain-researcher-cluster-v1|41:mref:work:dblp:reference/vision/Elder14#0|'
    //   | sha256sum
    assert(
      ResearcherId.fromCluster(mref0).value ==
        "rid:sc:3ed424da6e5c6384b890bd635b5462cdecde24ab8da6ddd5c6f2ad88cc8f2163"
    )
    assert(
      ResearcherId.parse(ResearcherId.fromCluster(mref0).value) == Right(
        ResearcherId.fromCluster(mref0)
      )
    )
  }

  test("ResearcherId.fromCluster depends on the anchor only and differs from other schemes") {
    assert(ResearcherId.fromCluster(mref0) == ResearcherId.fromCluster(mref0))
    assert(ResearcherId.fromCluster(mref0) != ResearcherId.fromCluster(mref1))
    assert(
      ResearcherId.fromCluster(mref0).value !=
        ResearcherId.fromIdentity(SourceType.Dblp, mref0.value, "x").value
    )
  }

  // ---------------------------------------------------------------- ResolutionDecision
  test("ResolutionDecision: fixtures are valid") {
    assert(d.validated.isRight)
    assert(l.validated.isRight)
    assert(workDecision.validated.isRight)
  }

  test("ResolutionDecision: only mention and work kinds") {
    assert(
      codes(d.copy(entityKind = EntityKind.Venue).validated).contains(ValidationCode.InvalidValue)
    )
    assert(d.copy(entityKind = EntityKind.Institution).validated.isLeft)
    // a work id is not a mention ref and vice versa
    assert(d.copy(entityKind = EntityKind.Work).validated.isLeft)
    assert(workDecision.copy(entityKind = EntityKind.Mention).validated.isLeft)
  }

  test("ResolutionDecision: canonical pair, self pair, malformed refs") {
    assert(codes(d.copy(right = d.left).validated) == Set(ValidationCode.SelfPair))
    assert(
      codes(d.copy(left = d.right, right = d.left).validated) == Set(
        ValidationCode.NonCanonicalPair
      )
    )
    assert(
      codes(workDecision.copy(right = workDecision.left).validated) == Set(ValidationCode.SelfPair)
    )
    assert(
      codes(workDecision.copy(left = workDoi.value, right = workDblp.value).validated) ==
        Set(ValidationCode.NonCanonicalPair)
    )
    assert(codes(d.copy(left = "mref:bad").validated).contains(ValidationCode.MalformedId))
    assert(
      codes(workDecision.copy(right = "work:bogus:x").validated)
        .contains(ValidationCode.MalformedId)
    )
  }

  test("ResolutionDecision: score range and per-path score rule") {
    List(Double.NaN, Double.PositiveInfinity, -0.01, 1.01).foreach(s =>
      assert(
        codes(d.copy(score = Some(s)).validated) == Set(ValidationCode.ConfidenceOutOfRange)
      )
    )
    assert(d.copy(score = Some(0.0)).validated.isRight)
    assert(d.copy(score = Some(1.0)).validated.isRight)
    assert(
      workDecision
        .copy(path = ResolutionPath.DeterministicBibliographic, score = None)
        .validated
        .isRight
    )
    assert(
      codes(workDecision.copy(path = ResolutionPath.Probabilistic, score = None).validated) ==
        Set(ValidationCode.MissingRequired)
    )
    assert(
      workDecision.copy(path = ResolutionPath.Probabilistic, score = Some(0.5)).validated.isRight
    )
    assert(
      codes(l.copy(score = None).validated) == Set(ValidationCode.MissingRequired)
    )
  }

  test("ResolutionDecision: labels, evidence ids and reason codes") {
    assert(d.copy(policyVersion = "v 1").validated.isLeft)
    assert(d.copy(policyVersion = "").validated.isLeft)
    assert(d.copy(featureVersion = " ").validated.isLeft)
    assert(d.copy(evidenceIds = Nil).validated.isRight)
    assert(d.copy(evidenceIds = List("a b")).validated.isLeft)
    assert(d.copy(evidenceIds = List("e1", "e1")).validated.isLeft)
    assert(codes(d.copy(reasonCodes = Nil).validated) == Set(ValidationCode.MissingRequired))
    assert(d.copy(reasonCodes = List("a", "a")).validated.isLeft)
    assert(d.copy(reasonCodes = List("a b")).validated.isLeft)
  }

  test("ResolutionDecision: adjudication appears exactly with path llm_adjudicated") {
    assert(
      codes(l.copy(adjudication = None).validated) == Set(ValidationCode.MissingRequired)
    )
    assert(
      codes(d.copy(adjudication = Some(trace)).validated) == Set(ValidationCode.InvalidValue)
    )
    assert(l.copy(outcome = ResolutionOutcome.Rejected).validated.isRight)
    assert(l.copy(outcome = ResolutionOutcome.Unresolved).validated.isRight)
  }

  test("ResolutionDecision: a conflict needs a reason and is never adjudicable") {
    val c = d.copy(outcome = ResolutionOutcome.Conflict, reasonCodes = List("orcid-differs"))
    assert(c.validated.isRight)
    assert(codes(c.copy(reasonCodes = Nil).validated) == Set(ValidationCode.MissingRequired))
    assert(
      codes(l.copy(outcome = ResolutionOutcome.Conflict).validated) == Set(
        ValidationCode.InvalidValue
      )
    )
    assert(
      c.copy(path = ResolutionPath.Probabilistic, score = Some(0.9)).validated.isRight
    )
  }

  test("ResolutionDecision: schema version, provenance and wire rejections") {
    assert(
      codes(d.copy(schemaVersion = 2).validated) == Set(ValidationCode.UnsupportedSchemaVersion)
    )
    assert(
      codes(d.copy(schemaVersion = 0).validated).contains(ValidationCode.UnsupportedSchemaVersion)
    )
    assert(
      codes(d.copy(provenance = prov.copy(datasetId = " ")).validated) ==
        Set(ValidationCode.MissingProvenance)
    )
    // a non-canonical pair on the wire is rejected
    val obj  = ujson.read(Wire.write(d))
    val left = obj("left")
    obj("left") = obj("right")
    obj("right") = left
    assert(
      codes(Wire.read[ResolutionDecision](ujson.write(obj))) == Set(ValidationCode.NonCanonicalPair)
    )
    // llm path without a trace on the wire
    val o2 = ujson.read(Wire.write(l))
    o2("adjudication") = ujson.Null
    assert(
      codes(Wire.read[ResolutionDecision](ujson.write(o2))) == Set(ValidationCode.MissingRequired)
    )
  }

  // ---------------------------------------------------------------- AdjudicationTrace
  test("AdjudicationTrace: validation and round trip") {
    assert(trace.validated.isRight)
    assert(Wire.read[AdjudicationTrace](Wire.write(trace)) == Right(trace))
    assert(trace.copy(modelVersion = "none, fake adjudicator only").validated.isRight)
    assert(codes(trace.copy(modelVersion = " ").validated) == Set(ValidationCode.MissingRequired))
    assert(trace.copy(modelVersion = "x" * 129).validated.isLeft)
    assert(trace.copy(modelVersion = "x" * 128).validated.isRight)
    assert(trace.copy(modelVersion = "a\nb").validated.isLeft)
    assert(trace.copy(promptVersion = "adj prompt").validated.isLeft)
    assert(trace.copy(promptVersion = "").validated.isLeft)
    assert(trace.copy(cacheKey = "abc").validated.isLeft)
    assert(trace.copy(cacheKey = trace.cacheKey.toUpperCase).validated.isLeft)
    // errors inside the nested trace surface through the decision
    assert(l.copy(adjudication = Some(trace.copy(cacheKey = "abc"))).validated.isLeft)
    assert(
      l.copy(adjudication = Some(trace.copy(verdict = AdjudicationVerdict.Abstain)))
        .validated
        .isRight
    )
  }

  // ---------------------------------------------------------------- ResolvedCluster
  test("ResolvedCluster: valid for mentions and works") {
    assert(cluster.validated.isRight)
    assert(workCluster.validated.isRight)
    assert(
      cluster
        .copy(resolvedId = ResearcherId.fromCluster(mref0).value, members = List(mref0.value))
        .validated
        .isRight
    )
    assert(Wire.read[ResolvedCluster](Wire.write(workCluster)) == Right(workCluster))
  }

  test("ResolvedCluster: members sorted, distinct, non-empty and kind-valid") {
    assert(codes(cluster.copy(members = Nil).validated) == Set(ValidationCode.MissingRequired))
    assert(cluster.copy(members = cluster.members.reverse).validated.isLeft)
    assert(cluster.copy(members = List(mref0.value, mref0.value)).validated.isLeft)
    assert(cluster.copy(members = List(workDblp.value)).validated.isLeft)
    assert(workCluster.copy(members = List(mref0.value)).validated.isLeft)
    assert(cluster.copy(members = List("a b")).validated.isLeft)
  }

  test("ResolvedCluster: resolvedId must parse for the kind; kinds are limited") {
    assert(cluster.copy(resolvedId = workDblp.value).validated.isLeft)
    assert(cluster.copy(resolvedId = "rid:sc:xyz").validated.isLeft)
    assert(workCluster.copy(resolvedId = rNowotny.value).validated.isLeft)
    assert(cluster.copy(entityKind = EntityKind.Venue).validated.isLeft)
    assert(cluster.copy(policyVersion = "v 1").validated.isLeft)
  }

  test("ResolvedCluster: schema version and provenance") {
    assert(
      codes(cluster.copy(schemaVersion = 2).validated) == Set(
        ValidationCode.UnsupportedSchemaVersion
      )
    )
    assert(
      codes(cluster.copy(provenance = prov.copy(outputLocation = "")).validated) ==
        Set(ValidationCode.MissingProvenance)
    )
  }
