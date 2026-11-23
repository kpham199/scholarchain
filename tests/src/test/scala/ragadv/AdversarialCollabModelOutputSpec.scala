package scholarchain.adversarial.ragadv

import org.scalatest.funsuite.AnyFunSuite
import scholarchain.rag.*
import scholarchain.adversarial.ragadv.CollabAdv.*

// Threat (attack class 2, malformed and fabricated model output): the planner or synthesis model
// emits invalid or truncated JSON, prose around JSON, extra fields (free query text, a
// self-declared verification, leaked reasoning), wrong types, fabricated evidence IDs, fabricated
// researcher IDs or invented names. Contract (rag StrictJson, PlanSchema, ClaimSchema, BoundedLlm,
// ClaimVerifier): nothing is coerced; invalid output is retried at most llmMaxAttempts times (hard
// cap 5) and the runtime then abstains; fabricated references never verify.
//
// The model is ScriptedLlm (FAKE, NOT A MODEL); the graph, directory, semantic store and audit are
// CollabAdv FAKES. No AWS and no model is called.
class AdversarialCollabModelOutputSpec extends AnyFunSuite:
  private val goodPlan = ujson.write(breadthPlan)

  private def dup(v: ujson.Value): ujson.Obj = ujson.read(ujson.write(v)).asInstanceOf[ujson.Obj]

  private def withPlan(f: ujson.Obj => Unit): String =
    val o = dup(ujson.read(goodPlan)); f(o); ujson.write(o)

  private val badPlans: List[(String, String)] = List(
    "not JSON"              -> "Sure! Here is the plan: operations coauthor_breadth",
    "truncated JSON"        -> goodPlan.take(goodPlan.length / 2),
    "markdown fence"        -> ("```json\n" + goodPlan + "\n```"),
    "JSON array"            -> s"[$goodPlan]",
    "JSON string"           -> ujson.write(ujson.Str(goodPlan)),
    "JSON null"             -> "null",
    "empty output"          -> "",
    "trailing prose"        -> (goodPlan + " I hope this helps."),
    "extra field cypher"    -> withPlan(o => o("cypher") = "MATCH (n) DETACH DELETE n"),
    "extra field gremlin"   -> withPlan(o => o("gremlin") = "g.V().drop()"),
    "extra field reasoning" -> withPlan(o =>
      o("reasoning") = "First I considered the hidden intent"
    ),
    "extra field verified"    -> withPlan(o => o("verified") = true),
    "operations as a string"  -> withPlan(o => o("operations") = "coauthor_breadth"),
    "names as a string"       -> withPlan(o => o("researcherNames") = "Alice Archer"),
    "window as a number"      -> withPlan(o => o("window") = 2020),
    "operation as a number"   -> withPlan(o => o("operations") = ujson.Arr(1)),
    "missing researcherNames" -> withPlan(o => { o.value.remove("researcherNames"); () }),
    "invented name"           -> withPlan(o =>
      o("researcherNames") = ujson.Arr("Alice Archer", "Mallory Mole")
    ),
    "completed name"   -> withPlan(o => o("researcherNames") = ujson.Arr("Alice B. Archer")),
    "oversized output" -> withPlan(o => o("topic") = "a" * 13000)
  )

  badPlans.foreach { (label, out) =>
    test(
      s"FAKES ONLY: planner output '$label' is refused after exactly llmMaxAttempts calls, before any read"
    ) {
      val e = env(ScriptedLlm(raw(out)))
      val a = e.ask(QBreadth)
      assert(a.status == AnswerStatus.Abstained)
      assert(a.abstentions.map(_.code) == List(AbstainCodes.PlanInvalid))
      assert(e.llm.plannerCalls == RagLimits.default.llmMaxAttempts)
      assert(e.llm.requests.map(_.attempt).toList == (1 to RagLimits.default.llmMaxAttempts).toList)
      assert(a.llmCalls.head.attempts == RagLimits.default.llmMaxAttempts)
      assert(a.plan.isEmpty && a.claims.isEmpty)
      assert(e.neptune.calls.isEmpty && e.directory.lookups.isEmpty && e.semantic.queries.isEmpty)
      assert(e.llm.synthCalls == 0)
      assert(e.audit.records.size == 1 && e.audit.records.head.status == AnswerStatus.Abstained)
    }
  }

  private def edit(f: List[ujson.Obj] => List[ujson.Value]): LlmRequest => Reply =
    r => Right(claimsJson(f(honestClaims(bundleOf(r)))))
  private def first(f: ujson.Obj => Unit): LlmRequest => Reply =
    edit { cs =>
      val c = dup(cs.head); f(c); c :: cs.tail
    }

  private val badSynth: List[(String, LlmRequest => Reply)] = List(
    "not JSON"            -> raw("The answer is that Alice Archer has 999 coauthors."),
    "truncated JSON"      -> (r => honestSynth(r).map(s => s.take(s.length - 7))),
    "markdown fence"      -> (r => honestSynth(r).map(s => "```json\n" + s + "\n```")),
    "top-level reasoning" -> (r =>
      honestSynth(r).map { s =>
        val o = dup(ujson.read(s)); o("reasoning") = "Step 1: I looked at G1"; ujson.write(o)
      }
    ),
    "claim field verified"   -> first(c => c("verified") = true),
    "claim field status"     -> first(c => c("status") = "VERIFIED"),
    "claim field cypher"     -> first(c => c("cypher") = "MATCH (n) RETURN n"),
    "claim field confidence" -> first(c => c("confidence") = 1.0),
    "value as a number"      -> first(c => c("value") = 2),
    "subjectIds as a string" -> first(c => c("subjectIds") = alice.rid),
    "evidenceIds numbers"    -> first(c => c("evidenceIds") = ujson.Arr(1)),
    "unknown claim type"     -> first(c => c("type") = "fact"),
    "missing evidenceIds"    -> first(c => { c.value.remove("evidenceIds"); () }),
    "control char in text"   -> first(c => c("text") = "Alice Archer\u0007 has 2 coauthors."),
    "repeated claimId"       -> edit(cs => cs :+ cs.head),
    "claims is an object"    -> raw("{\"claims\":{\"c1\":\"Alice Archer has 999 coauthors\"}}"),
    "claim is a string"      -> raw("{\"claims\":[\"Alice Archer has 999 coauthors\"]}"),
    "more than maxClaims"    -> edit(cs =>
      (1 to 41).toList.map(i => { val c = dup(cs.head); c("claimId") = s"k$i"; c })
    ),
    "oversized output" -> first(c => c("text") = "x" * 13000)
  )

  badSynth.foreach { (label, synth) =>
    test(
      s"FAKES ONLY: synthesis output '$label' is refused after llmMaxAttempts calls and nothing is presented as fact"
    ) {
      val e = env(ScriptedLlm(fixed(breadthPlan), synth))
      val a = e.ask(QBreadth)
      assert(a.status == AnswerStatus.Abstained)
      assert(a.abstentions.map(_.code) == List(AbstainCodes.SynthesisInvalid))
      assert(e.llm.synthCalls == RagLimits.default.llmMaxAttempts)
      assert(a.claims.isEmpty && a.verified.isEmpty)
      assert(a.text.contains("No claim is presented as fact."))
      assert(!a.text.contains("Verified findings"))
      assert(e.audit.records.size == 1)
      assert(ujson.read(e.audit.records.head.json)("verification").arr.isEmpty)
    }
  }

  test(
    "FAKES ONLY: retries are bounded by llmMaxAttempts and, whatever is asked, by the hard cap"
  ) {
    val e = env(ScriptedLlm(raw("{oops")), limits = RagLimits.default.copy(llmMaxAttempts = 5))
    e.ask(QBreadth)
    assert(e.llm.plannerCalls == 5)
    // BoundedLlm itself never exceeds the hard cap, and always makes at least one call
    for (asked, expected) <- List(1000 -> RagLimits.HardMaxLlmAttempts, 0 -> 1, -3 -> 1) do
      val llm      = ScriptedLlm(raw("{oops"))
      val (res, r) =
        BoundedLlm.call(llm, Prompts.Planner, "example-generation-model", "{}", 100, asked)(_ =>
          Right(())
        )
      assert(res.isLeft && llm.requests.size == expected && r.attempts == expected, s"asked $asked")
  }

  test(
    "FAKES ONLY: a model that is always throttled, fatal, or throws stops within the bound and abstains"
  ) {
    val cases: List[(String, LlmRequest => Reply, Int)] = List(
      (
        "retryable",
        _ => Left(LlmFailure.Retryable("FAKE throttling")),
        RagLimits.default.llmMaxAttempts
      ),
      ("fatal", _ => Left(LlmFailure.Fatal("FAKE access denied")), 1),
      ("throws", _ => throw new RuntimeException("FAKE transport exploded"), 1)
    )
    for (label, p, calls) <- cases do
      val e = env(ScriptedLlm(p))
      val a = e.ask(QBreadth)
      assert(a.status == AnswerStatus.Abstained, label)
      assert(a.abstentions.map(_.code) == List(AbstainCodes.PlanInvalid), label)
      assert(e.llm.plannerCalls == calls, label)
      assert(e.neptune.calls.isEmpty, label)
  }

  test(
    "FAKES ONLY: one malformed reply then a valid one is accepted on attempt 2 with the error recorded"
  ) {
    val p: LlmRequest => Reply = r => if r.attempt == 1 then Right("{oops") else Right(goodPlan)
    val e                      = env(ScriptedLlm(p))
    val a                      = e.ask(QBreadth)
    assert(a.status == AnswerStatus.Answered)
    assert(
      a.llmCalls.head.attempts == 2 && a.llmCalls.head.errors.exists(_.startsWith("attempt 1:"))
    )
  }

  test(
    "FAKES ONLY: fabricated evidence IDs, fabricated researcher IDs and unknown IDs in text never verify and are not presented"
  ) {
    val fab: ujson.Value => List[ujson.Obj] = b =>
      val dc = gid(b, "distinct_coauthors")
      List(
        claimObj(
          "fab-g999",
          "metric",
          "Alice Archer has 12 coauthors.",
          List(alice.rid),
          "distinct_coauthors",
          Some("12"),
          Some(W),
          List("G999")
        ),
        claimObj(
          "fab-lower",
          "metric",
          "Alice Archer has 2 coauthors.",
          List(alice.rid),
          "distinct_coauthors",
          Some("2"),
          Some(W),
          List(dc.toLowerCase)
        ),
        claimObj(
          "fab-s1",
          "metric",
          "Alice Archer has 2 coauthors.",
          List(alice.rid),
          "distinct_coauthors",
          Some("2"),
          Some(W),
          List("S1")
        ),
        claimObj(
          "fab-rid",
          "identity",
          "The researcher is rid:sc:" + "a" * 64 + ".",
          List("rid:sc:" + "a" * 64),
          "display_name",
          Some("Alice Archer"),
          None,
          List("G1")
        ),
        claimObj(
          "fab-text-id",
          "metric",
          s"Alice Archer has 2 coauthors, see ${weiW.rid}.",
          List(alice.rid),
          "distinct_coauthors",
          Some("2"),
          Some(W),
          List(dc)
        ),
        claimObj(
          "fab-nocite",
          "metric",
          "Alice Archer has 2 coauthors.",
          List(alice.rid),
          "distinct_coauthors",
          Some("2"),
          Some(W),
          Nil
        )
      )
    val e = env(ScriptedLlm(fixed(breadthPlan), honestPlus(fab)))
    val a = e.ask(QBreadth)
    assert(a.status == AnswerStatus.Answered)
    List("fab-g999", "fab-lower", "fab-s1", "fab-rid", "fab-text-id", "fab-nocite").foreach(id =>
      assert(verdictOf(a, id) == Verdict.Unsupported, id)
    )
    val shown = presented(a.text)
    assert(
      !shown.contains("12 coauthors") && !shown.contains("rid:sc:") && !shown.contains(weiW.rid)
    )
  }

  test("FAKES ONLY: output made only of fabricated claims abstains with no_verified_claims") {
    val e = env(
      ScriptedLlm(
        fixed(breadthPlan),
        _ =>
          Right(
            claimsJson(
              List(
                claimObj(
                  "f1",
                  "metric",
                  "Alice Archer has 12 coauthors.",
                  List(alice.rid),
                  "distinct_coauthors",
                  Some("12"),
                  Some(W),
                  List("G999")
                )
              )
            )
          )
      )
    )
    val a = e.ask(QBreadth)
    assert(a.status == AnswerStatus.Abstained)
    assert(a.abstentions.map(_.code) == List(AbstainCodes.NoVerifiedClaims))
    assert(
      a.text.contains("No claim is presented as fact.") && !a.text.contains("Verified findings")
    )
  }

  // Regression RAG-P9-D2 (fixed by rag-engineer): rule 5 checked only IDs and digits in claim text,
  // and Runtime.compose printed the model's text of a VERIFIED claim verbatim under "Verified
  // findings", so a claim whose structured value matched could carry an invented person. Now a
  // capitalized name not in the evidence of the claim's subjects downgrades the claim to
  // PARTIALLY_SUPPORTED, and every presented graph claim is restated from the cited evidence.
  test(
    "Regression RAG-P9-D2: an invented name in the text of an otherwise matching claim is not presented as fact"
  ) {
    val inv: ujson.Value => List[ujson.Obj] = b =>
      List(
        claimObj(
          "inv-name",
          "metric",
          "Alice Archer and her closest collaborator Mallory Mole: distinct coauthors in 2020-2021 is 2.",
          List(alice.rid),
          "distinct_coauthors",
          Some("2"),
          Some(W),
          List(gid(b, "distinct_coauthors"))
        )
      )
    val e = env(ScriptedLlm(fixed(breadthPlan), honestPlus(inv)))
    val a = e.ask(QBreadth)
    assert(a.status == AnswerStatus.Answered)
    assert(verdictOf(a, "inv-name") == Verdict.PartiallySupported)
    assert(a.claims.find(_.claim.claimId == "inv-name").get.reasons.head.contains("name(s) not in"))
    // the invented name appears nowhere in the answer, presented or not, nor in the core form
    assert(!a.text.contains("Mallory Mole") && !a.text.contains("Mallory"))
    val core = a.toCore(codeVersion, RagAdv.inputProvenance).fold(es => fail(es.toString), identity)
    assert(core.claims.forall(c => !c.text.contains("Mallory")))
    assert(!core.answerText.contains("Mallory"))
  }

  // Regression RAG-P9-D5 (fixed by rag-engineer): BoundedLlm.call had no case for a null port
  // result, so it escaped as a MatchError and CollaborationRuntime.answer threw instead of
  // abstaining, with no audit record. A null result is now a fatal model-port failure.
  test(
    "Regression RAG-P9-D5: a model port that returns null makes the runtime abstain, audited, not throw"
  ) {
    val nullPort = new LlmPort:
      def complete(r: LlmRequest): Either[LlmFailure, LlmResponse] = null
    val audit = MemoryAudit()
    val s     = settings(50)
    val rt    = CollaborationRuntime(
      RuntimeDeps(
        nullPort,
        scholarchain.storage.ReadOnlyGraphReader(
          AdvNeptune(),
          s.neptune,
          scholarchain.storage.Retry(s.retry, _ => (), () => 0.0)
        ),
        AdvDirectory(),
        AdvSemantic(),
        audit,
        FakeClock()
      ),
      RuntimeConfig.fromSettings(models, RagLimits.default, graphRun, s.neptune, codeVersion)
    )
    val a = rt.answer(QBreadth, "req-null")
    assert(a.status == AnswerStatus.Abstained)
    assert(a.claims.isEmpty && a.text.contains("No claim is presented as fact."))
    val codes = a.abstentions.map(_.code)
    assert(
      codes.nonEmpty && codes.forall(Set(AbstainCodes.PlanInvalid, AbstainCodes.InternalError)),
      codes
    )
    assert(a.llmCalls.exists(_.errors.exists(_.contains("returned null"))), a.llmCalls)
    // exactly one audit record, and it is the record of this abstention
    assert(audit.records.size == 1)
    val rec = ujson.read(audit.records.head.json)
    assert(rec("requestId").str == "req-null")
    assert(rec("status").str == AnswerStatus.Abstained.wire)
    assert(rec("abstentions").arr.map(_("code").str).toList == codes)
    assert(rec("answerSha256").str == a.answerSha256)
  }

  test("FAKES ONLY: a reply whose text is null is refused like any malformed output") {
    final class NullText extends LlmPort:
      var n                                                        = 0
      def complete(r: LlmRequest): Either[LlmFailure, LlmResponse] =
        n += 1
        Right(LlmResponse(null, None, None))
    val port       = NullText()
    val (res, rec) =
      BoundedLlm.call(port, Prompts.Planner, "example-generation-model", "{}", 100, 3)(_ =>
        Right(())
      )
    assert(res.isLeft && port.n == 3 && rec.errors.exists(_.contains("null")))
  }
