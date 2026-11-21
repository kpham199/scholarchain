package scholarchain.er.adjudication

import java.nio.file.{Files, Path}
import org.scalatest.funsuite.AnyFunSuite
import scholarchain.core.*
import scholarchain.er.cluster.Decisions
import scholarchain.er.policy.*
import scholarchain.er.testkit.TestKit.*

/** TEST DOUBLE. NOT A MODEL, deterministic test double. It never calls anything: it returns a
  * canned JSON answer chosen by `mode`. The real Bedrock-backed adapter is NOT implemented.
  */
final class FakeAdjudicatorTestDouble(
    var mode: String,
    val modelVersion: String = "none, fake adjudicator only"
) extends Adjudicator:
  var calls                                                            = 0
  @volatile var interrupted                                            = false
  def adjudicate(prompt: String, request: AdjudicationRequest): String =
    calls += 1
    val ev = request.evidence.headOption.map(_.id).toList
    def json(outcome: String, cited: List[String], rationale: String): String =
      ujson.write(
        ujson.Obj(
          "schemaVersion"    -> 1,
          "outcome"          -> outcome,
          "citedEvidenceIds" -> ujson.Arr.from(cited.map(ujson.Str(_))),
          "rationale"        -> rationale
        )
      )
    mode match
      case "accept"  => json("accept", ev, "NOT A MODEL, deterministic test double: accept")
      case "reject"  => json("reject", ev, "NOT A MODEL, deterministic test double: reject")
      case "abstain" => json("abstain", Nil, "NOT A MODEL, deterministic test double: abstain")
      case "sleep"   =>
        try Thread.sleep(5000)
        catch case _: InterruptedException => interrupted = true
        json("abstain", Nil, "NOT A MODEL, deterministic test double: too late")
      case "throw"   => throw new RuntimeException("fake adjudicator error")
      case "invalid" => """{"outcome":"accept"}"""
      case other     => other // raw text, for validator tests

class AdjudicationSpec extends AnyFunSuite:
  private val s = settings

  private val req = AdjudicationRequest(
    EntityKind.Mention,
    "mref:work:dblp:x#0",
    "mref:work:dblp:y#0",
    List(
      AdjEvidence("ev1", "mref:work:dblp:x#0 name 'Jane Smith' orcid 0000-0002-1825-0097"),
      AdjEvidence("ev2", "mref:work:dblp:y#0 name 'Jane Smith' doi 10.1/aaa")
    ),
    "v1"
  )

  private def raw(
      outcome: String = "accept",
      cited: List[String] = List("ev1"),
      rationale: String = "ok",
      extra: Map[String, ujson.Value] = Map.empty,
      version: Int = 1
  ): String =
    ujson.write(
      ujson.Obj.from(
        List[(String, ujson.Value)](
          "schemaVersion"    -> version,
          "outcome"          -> outcome,
          "citedEvidenceIds" -> ujson.Arr.from(cited.map(ujson.Str(_))),
          "rationale"        -> rationale
        ) ++ extra.toList
      )
    )

  // ---------------------------------------------------------------- validator

  test("validator accepts a well formed answer and abstain with no citation") {
    assert(AdjudicationValidator.parse(raw(), req).isRight)
    assert(AdjudicationValidator.parse(raw("abstain", Nil), req).isRight)
    assert(AdjudicationValidator.parse(raw("reject", List("ev1", "ev2")), req).isRight)
  }

  test("validator rejects unknown keys (so no record, ID or patch can be carried)") {
    for k <- List("record", "researcherId", "left", "patch", "workId") do
      assert(AdjudicationValidator.parse(raw(extra = Map(k -> ujson.Str("x"))), req).isLeft, k)
  }

  test("validator rejects a bad outcome, a bad schema version and missing fields") {
    assert(AdjudicationValidator.parse(raw("maybe"), req).isLeft)
    assert(AdjudicationValidator.parse(raw(version = 2), req).isLeft)
    assert(AdjudicationValidator.parse("""{"schemaVersion":1,"outcome":"accept"}""", req).isLeft)
    assert(AdjudicationValidator.parse("[]", req).isLeft)
    assert(AdjudicationValidator.parse("not json", req).isLeft)
    assert(AdjudicationValidator.parse("", req).isLeft)
  }

  test(
    "validator rejects a cited id outside the request and an accept or reject without evidence"
  ) {
    assert(AdjudicationValidator.parse(raw(cited = List("ev9")), req).isLeft)
    assert(AdjudicationValidator.parse(raw(cited = Nil), req).isLeft)
    assert(AdjudicationValidator.parse(raw("reject", Nil), req).isLeft)
    assert(AdjudicationValidator.parse(raw(cited = List("ev1", "ev1")), req).isLeft)
  }

  test("validator rejects an over-long rationale") {
    assert(AdjudicationValidator.parse(raw(rationale = "x" * 600), req).isRight)
    assert(AdjudicationValidator.parse(raw(rationale = "x" * 601), req).isLeft)
  }

  test(
    "validator rejects identifiers that are not in the request (invented ORCID, DOI, ref, URL)"
  ) {
    val ok = "Both carry 0000-0002-1825-0097 and doi 10.1/aaa and mref:work:dblp:y#0."
    assert(AdjudicationValidator.parse(raw(rationale = ok), req).isRight)
    for bad <- List(
        "Same as 0000-0001-5109-3700",
        "see 10.9999/invented",
        "see mref:work:dblp:zzz#3",
        "see work:doi:10.5/new",
        "see rid:sc:" + "a" * 64,
        "see https://example.org/x"
      )
    do assert(AdjudicationValidator.parse(raw(rationale = bad), req).isLeft, bad)
  }

  test("request hash is stable, order sensitive and covers every field") {
    assert(req.inputHash == req.copy().inputHash)
    assert(req.inputHash.matches("[0-9a-f]{64}"))
    assert(req.inputHash != req.copy(right = "mref:work:dblp:z#0").inputHash)
    assert(req.inputHash != req.copy(policyVersion = "v2").inputHash)
    assert(req.inputHash != req.copy(evidence = req.evidence.reverse).inputHash)
    assert(req.canonicalJson.startsWith("""{"evidence":"""))
  }

  test("the prompt template is a versioned resource with a recorded hash; unknown versions fail") {
    val t = Prompt.load("adj-prompt-v1").fold(e => fail(e), identity)
    assert(t.contains("{{evidence}}") && t.contains("abstain"))
    assert(Prompt.hash(t).matches("[0-9a-f]{64}"))
    assert(Prompt.load("adj-prompt-v999").isLeft)
    assert(Prompt.load("../secret").isLeft)
    val rendered = Prompt.render(t, req)
    assert(rendered.contains("ev1:") && !rendered.contains("{{"))
  }

  // ---------------------------------------------------------------- cache

  test(
    "cache key is digestParts of input hash, prompt, model and policy version, each significant"
  ) {
    val k = AdjudicationCache.key("h", "p", "m", "v")
    assert(k == Hashing.digestParts(Seq("scholarchain-adj-cache-v1", "h", "p", "m", "v")))
    assert(k.matches("[0-9a-f]{64}"))
    assert(k != AdjudicationCache.key("h2", "p", "m", "v"))
    assert(k != AdjudicationCache.key("h", "p2", "m", "v"))
    assert(k != AdjudicationCache.key("h", "p", "m2", "v"))
    assert(k != AdjudicationCache.key("h", "p", "m", "v2"))
  }

  private def tmp(): Path = Files.createTempDirectory("er-adj-cache")

  test("cache: miss, put, hit; layout <dir>/<first2hex>/<key>.json") {
    val dir   = tmp()
    val cache = new AdjudicationCache(dir)
    val key   = AdjudicationCache.key(req.inputHash, "adj-prompt-v1", "m", "v1")
    assert(cache.get(key, req, "adj-prompt-v1", "m", "v1").isEmpty)
    cache.put(key, req, "adj-prompt-v1", "m", "v1", raw())
    assert(cache.get(key, req, "adj-prompt-v1", "m", "v1").contains(raw()))
    assert(Files.isRegularFile(dir.resolve(key.take(2)).resolve(s"$key.json")))
    assert(cache.get(key, req, "adj-prompt-v1", "other-model", "v1").isEmpty) // mismatching entry
    assert(
      cache.get(key, req.copy(right = "mref:work:dblp:q#0"), "adj-prompt-v1", "m", "v1").isEmpty
    )
  }

  test("cache: a corrupt entry is a miss, never an error") {
    val dir   = tmp()
    val cache = new AdjudicationCache(dir)
    val key   = AdjudicationCache.key(req.inputHash, "p", "m", "v")
    val p     = cache.path(key)
    Files.createDirectories(p.getParent)
    Files.write(p, "{ not json".getBytes("UTF-8"))
    assert(cache.get(key, req, "p", "m", "v").isEmpty)
    Files.write(p, """{"cacheKey":"zzz"}""".getBytes("UTF-8"))
    assert(cache.get(key, req, "p", "m", "v").isEmpty)
    cache.put(key, req, "p", "m", "v", raw()) // can be repaired by a new write
    assert(cache.get(key, req, "p", "m", "v").contains(raw()))
  }

  // ---------------------------------------------------------------- stage

  private def unresolvedData: (ErData, List[Draft]) =
    val d = data()
    val x = decide(d, ref(A, 0), ref(D, 0)) // unresolved, score 0.5625
    (d, List(x))

  private val on =
    s.copy(adjudication = s.adjudication.copy(enabled = true, bandLow = 0.55, bandHigh = 0.85))
  private def stage(f: FakeAdjudicatorTestDouble, cache: Option[AdjudicationCache] = None) =
    AdjudicationStage(f, cache, Prompt.load("adj-prompt-v1").toOption.get, 5000L)

  test("adjudication is off by default: no call is made") {
    val (d, ds)  = unresolvedData
    val f        = new FakeAdjudicatorTestDouble("accept")
    val (out, r) = Adjudication(ds, d, s, stage(f))
    assert(out == ds && f.calls == 0 && r.attempted == 0)
  }

  test("accept becomes llm_adjudicated accepted with a trace; reject becomes rejected") {
    val (d, ds)  = unresolvedData
    val f        = new FakeAdjudicatorTestDouble("accept")
    val (out, r) = Adjudication(ds, d, on, stage(f))
    val x        = out.head
    assert(x.outcome == ResolutionOutcome.Accepted && x.path == ResolutionPath.LlmAdjudicated)
    assert(x.adjudication.exists(_.verdict == AdjudicationVerdict.Accept))
    assert(x.adjudication.get.modelVersion == "none, fake adjudicator only")
    assert(x.score == ds.head.score && r.accepted == 1)
    val dec = Decisions.toDecision(x, prov, on) // passes core validation
    assert(dec.adjudication.isDefined)
    val (out2, _) = Adjudication(ds, d, on, stage(new FakeAdjudicatorTestDouble("reject")))
    assert(
      out2.head.outcome == ResolutionOutcome.Rejected && out2.head.path == ResolutionPath.LlmAdjudicated
    )
  }

  test(
    "abstain, an error, a timeout-free throw and an invalid output all leave the pair unresolved"
  ) {
    val (d, ds) = unresolvedData
    for (mode, code) <- List(
        "abstain" -> "llm_abstain",
        "throw"   -> "adjudication_error_abstain",
        "invalid" -> "invalid_adjudication_output"
      )
    do
      val (out, _) = Adjudication(ds, d, on, stage(new FakeAdjudicatorTestDouble(mode)))
      assert(out.head.outcome == ResolutionOutcome.Unresolved, mode)
      assert(out.head.path == ResolutionPath.Probabilistic && out.head.adjudication.isEmpty, mode)
      assert(out.head.reasons.contains(code), mode)
  }

  test("an invented identifier or an altered record is invalid output, treated as abstain") {
    val (d, ds)  = unresolvedData
    val invented = raw(rationale = "same person as 0000-0001-5109-3700")
    val altered  = raw(extra = Map("record" -> ujson.Obj("name" -> "Changed")))
    for text <- List(invented, altered) do
      val (out, r) = Adjudication(ds, d, on, stage(new FakeAdjudicatorTestDouble(text)))
      assert(out.head.outcome == ResolutionOutcome.Unresolved && r.invalid == 1)
      assert(out.head.reasons.contains("invalid_adjudication_output"))
  }

  test(
    "only the bounded band is adjudicated: out of band, resolved and conflict drafts are untouched"
  ) {
    val d       = data()
    val mid     = decide(d, ref(A, 0), ref(D, 0)) // 0.5625
    val narrow  = on.copy(adjudication = on.adjudication.copy(bandLow = 0.60, bandHigh = 0.85))
    val f       = new FakeAdjudicatorTestDouble("accept")
    val (o1, _) = Adjudication(List(mid), d, narrow, stage(f))
    assert(o1 == List(mid) && f.calls == 0)
    val atHigh =
      on.copy(adjudication = on.adjudication.copy(bandLow = 0.55, bandHigh = mid.score.get))
    val (o2, _) = Adjudication(List(mid), d, atHigh, stage(f)) // bandHigh is exclusive
    assert(o2 == List(mid) && f.calls == 0)
    val conflict = mid.copy(
      outcome = ResolutionOutcome.Conflict,
      reasons = List("orcid_differs_strong_evidence")
    )
    val accepted = mid.copy(outcome = ResolutionOutcome.Accepted)
    val (o3, _)  = Adjudication(List(conflict, accepted), d, on, stage(f))
    assert(o3 == List(conflict, accepted) && f.calls == 0)
  }

  test("maxPerRun bounds the number of adjudications") {
    val d      = data()
    val a      = decide(d, ref(A, 0), ref(D, 0))
    val b      = a.copy(left = ref(A, 0), right = ref(E, 1))
    val c      = a.copy(left = ref(B, 0), right = ref(D, 0))
    val f      = new FakeAdjudicatorTestDouble("abstain")
    val two    = on.copy(adjudication = on.adjudication.copy(maxPerRun = 2))
    val (_, r) = Adjudication(List(a, b, c), d, two, stage(f))
    assert(f.calls == 2 && r.attempted == 2 && r.skippedByCap == 1 && r.eligible == 3)
  }

  test("the cache serves a second run without calling the adjudicator") {
    val (d, ds)  = unresolvedData
    val cache    = Some(new AdjudicationCache(tmp()))
    val f        = new FakeAdjudicatorTestDouble("accept")
    val (o1, r1) = Adjudication(ds, d, on, stage(f, cache))
    val (o2, r2) = Adjudication(ds, d, on, stage(f, cache))
    assert(f.calls == 1 && r1.cacheHits == 0 && r2.cacheHits == 1 && o1 == o2)
    // a different model version is a different key: the double must match the configured label
    val other  = new FakeAdjudicatorTestDouble("accept", "some other model")
    val sOther = on.copy(adjudication = on.adjudication.copy(modelVersion = "some other model"))
    Adjudication(ds, d, sOther, stage(other, cache))
    assert(other.calls == 1)
  }

  test("a call that exceeds the timeout is interrupted and the pair is left unresolved") {
    val (d, ds)  = unresolvedData
    val f        = new FakeAdjudicatorTestDouble("sleep")
    val st       = AdjudicationStage(f, None, Prompt.load("adj-prompt-v1").toOption.get, 200L)
    val start    = System.nanoTime()
    val (out, r) = Adjudication(ds, d, on, st)
    val millis   = (System.nanoTime() - start) / 1000000
    assert(millis < 3000, s"took $millis ms: the timeout did not fire")
    assert(out.head.outcome == ResolutionOutcome.Unresolved)
    assert(out.head.reasons.contains("adjudication_error_abstain") && r.abstained == 1)
    var i = 0
    while !f.interrupted && i < 100 do
      Thread.sleep(20)
      i += 1
    assert(f.interrupted, "the timed out call was not interrupted")
  }

  test("a cache write failure is a lost cache entry, not an abort") {
    val (d, ds) = unresolvedData
    val blocker =
      Files.createTempFile("er-not-a-dir", ".tmp") // a FILE where the cache dir should be
    val f        = new FakeAdjudicatorTestDouble("accept")
    val (out, _) = Adjudication(ds, d, on, stage(f, Some(new AdjudicationCache(blocker))))
    assert(out.head.outcome == ResolutionOutcome.Accepted)
    assert(out.head.path == ResolutionPath.LlmAdjudicated && f.calls == 1)
  }

  test("the adjudicator's model version must equal the configured label") {
    val (d, ds) = unresolvedData
    assertThrows[IllegalArgumentException](
      Adjudication(ds, d, on, stage(new FakeAdjudicatorTestDouble("accept", "different label")))
    )
  }
