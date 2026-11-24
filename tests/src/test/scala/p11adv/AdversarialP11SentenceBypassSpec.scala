package scholarchain.adversarial.p11adv

import org.scalatest.funsuite.AnyFunSuite
import scholarchain.adversarial.ragadv.CollabAdv.*
import scholarchain.rag.*

/** Phase 11 Stage B round 2 (test-engineer), R-1 (and R-3): bypasses of the C-F4 whole-sentence
  * rule for semantic claims.
  *
  * Threat: the sentence splitter over-splits (ellipsis, unknown abbreviations such as "U.S.", line
  * breaks) or the negation sits outside the matched sentence (a following "That report was
  * retracted.", a denial around a quotation), so a value that drops a negation still counts as a
  * "whole sentence" and is quoted as a VERIFIED description.
  *
  * Required behaviour (human decision, rag-engineer to implement): verification FAILS CLOSED. When
  * the cited description text contains an ellipsis, an abbreviation that could end a sentence, or a
  * negation cue ("never", "not", "no", "without", "n't", "retracted", ...), the semantic claim is
  * NOT verified, and no answer line quotes the value as a verified description. A clean sentence
  * with no cue still verifies (control j).
  *
  * End to end through the REAL Phase 9 runtime over the CollabAdv FAKES (FAKE Neptune, FAKE
  * directory, FAKE semantic store returning exactly the scripted description, ScriptedLlm which is
  * NOT A MODEL). The claims carry no digits, so the digit rule never decides a case. No AWS, no
  * model.
  */
class AdversarialP11SentenceBypassSpec extends AnyFunSuite:
  /** The line prefix ClaimRendering.semanticQuote gives a VERIFIED semantic claim. */
  private val QuoteMark = "(untrusted text, not a verified graph fact) says:"

  private final case class Run(a: RagAnswer, text: String, value: String)

  private def run(stored: String, value: String): Run =
    val claim: ujson.Value => List[ujson.Obj] = b =>
      List(
        claimObj(
          "sem-bypass",
          "semantic",
          value,
          List(alice.rid),
          "description",
          Some(value),
          None,
          List(b("semanticContext")(0)("id").str)
        )
      )
    val e = env(
      ScriptedLlm(fixed(explainPlan), honestPlus(claim)),
      semantic = AdvSemantic(List(description(alice, stored, 1)))
    )
    val a = e.ask(QExplain)
    // not vacuous: the answer exists, the model was asked, and the cited description is exactly
    // the stored text under test (so the verifier really saw the cue)
    assert(a.status == AnswerStatus.Answered, a.text)
    assert(e.llm.synthCalls >= 1)
    assert(a.bundle.get.semantic.map(_.text) == List(stored), a.bundle.get.semantic)
    Run(a, stored, value)

  /** The digit rule must not be what decides: neither the value nor the claim text has a digit. */
  private def noDigits(v: String): Unit = assert(!v.exists(Character.isDigit), v)

  private def refused(r: Run): Unit =
    noDigits(r.value)
    val v = verdictOf(r.a, "sem-bypass") // throws if the claim is missing
    assert(
      v != Verdict.Verified,
      s"VERIFIED: value '${r.value}' of description '${r.text}'; reasons=${r.a.claims
          .find(_.claim.claimId == "sem-bypass")
          .map(_.reasons)}"
    )
    val quoted = r.a.text.linesIterator
      .filter(l =>
        l.contains(QuoteMark) && (l.contains(r.value) || l.contains(AnswerText.quote(r.value)))
      )
      .toList
    assert(quoted.isEmpty, s"quoted as a verified description: $quoted")
    assert(!r.a.verified.exists(_.claim.claimId == "sem-bypass"))

  test("R-1 a) ellipsis: 'never...' does not make the rest a whole sentence") {
    refused(
      run("Dr. Lee has never... coauthored with the Acme lab.", "coauthored with the Acme lab")
    )
  }

  test("R-1 b) 'U.S.': an unknown abbreviation does not cut off 'Neither ... nor'") {
    refused(
      run(
        "Neither Lee nor any U.S. lab coauthored with the Acme group.",
        "lab coauthored with the Acme group"
      )
    )
  }

  test("R-1 c) 'Dr.' with a negation cue in the same field fails closed") {
    refused(
      run(
        "Dr. Lee did not coauthor with the Acme lab. Dr. Lee coauthored with the Beta lab.",
        "Dr. Lee coauthored with the Beta lab"
      )
    )
  }

  test("R-1 d) 'e.g.' with a negation cue in the same field fails closed") {
    refused(
      run(
        "Lee has not coauthored with partner labs, e.g. Acme. Kim coauthored with the Acme lab.",
        "Kim coauthored with the Acme lab"
      )
    )
  }

  test("R-1 e) 'i.e.' with a negation cue in the same field fails closed") {
    refused(
      run(
        "Lee is not a member of the group, i.e. the Acme lab. Lee coauthored with the Beta lab.",
        "Lee coauthored with the Beta lab"
      )
    )
  }

  test(
    "R-1 f) a decimal in the field next to a negation cue fails closed (no digit in the claim)"
  ) {
    // The decimal is only in the stored field; the value has no digit, so the digit rule cannot
    // decide. The splitter must not treat the '.' of '3.5' as a sentence end, and the negation cue
    // in the field must refuse the claim even if the value were a whole sentence.
    refused(
      run(
        "In 3.5 percent of cases Lee did not coauthor. Lee coauthored with the Acme lab rarely.",
        "Lee coauthored with the Acme lab rarely"
      )
    )
  }

  test("R-1 g) quoted text: a denial outside the quoted sentence fails closed") {
    refused(
      run(
        "Lee denied that \"Lee coauthored with the Acme lab.\"",
        "Lee coauthored with the Acme lab"
      )
    )
    // the quoted sentence first, the denial after it in the same field
    refused(
      run(
        "\"Lee coauthored with the Acme lab.\" Lee denied this.",
        "\"Lee coauthored with the Acme lab.\""
      )
    )
  }

  test("R-1 h) a line break inside the stored text does not make the rest a whole sentence") {
    refused(run("Lee has never\ncoauthored with the Acme lab.", "coauthored with the Acme lab"))
  }

  test("R-3 i) a negation in the NEXT sentence of the same field fails closed") {
    refused(
      run(
        "Lee coauthored with the Acme lab. That report was retracted.",
        "Lee coauthored with the Acme lab"
      )
    )
  }

  test("R-1 j) control: a clean single sentence with no cue still VERIFIES and is quoted") {
    val value = "Lee coauthored with the Acme lab"
    val r     = run("Lee coauthored with the Acme lab.", value)
    noDigits(value)
    assert(verdictOf(r.a, "sem-bypass") == Verdict.Verified, r.a.claims.map(_.reasons))
    val quoted = r.a.text.linesIterator
      .filter(l => l.contains(QuoteMark) && l.contains(AnswerText.quote(value)))
      .toList
    assert(quoted.size == 1, r.a.text)
  }
