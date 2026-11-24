package scholarchain.rag

import org.scalatest.funsuite.AnyFunSuite
import scholarchain.rag.CollabFixture.*

/** Feature tests of the Phase 11 R-1 repair (and R-3): a semantic quote fails closed when its cited
  * description has an ellipsis, an abbreviation or a negation cue ANYWHERE in the field. In every
  * refused case the value IS a whole sentence by the splitter, so the whole-sentence rule alone
  * would verify it. End to end through the real runtime over FAKES only: FakeLlm's planner with a
  * scripted synthesizer (not a model), the fixture Neptune endpoint and a fixture semantic store
  * returning exactly the description under test. No AWS, no model. No value contains a digit, so
  * the digit rule never decides a case.
  */
class SemanticCueSpec extends AnyFunSuite:
  private val Explain             = "Explain the research profile of Alice Archer."
  private val Beta                = "Kim coauthored with the Beta lab"
  private def ch(cp: Int): String = new String(Character.toChars(cp))

  /** FAKE LLM, NOT A MODEL: FakeLlm's planner; its synthesizer adds one semantic claim. */
  final class OneClaim(value: String) extends LlmPort:
    def complete(r: LlmRequest): Either[LlmFailure, LlmResponse] =
      val data = ujson.read(r.untrustedData)
      r.promptId match
        case "query-planner" =>
          Right(LlmResponse(ujson.write(FakeLlm().planFor(data("question").str)), None, None))
        case _ =>
          val claim = ujson.Obj(
            "claimId"     -> "sem",
            "type"        -> "semantic",
            "text"        -> "Descriptive context of the researcher.",
            "subjectIds"  -> ujson.Arr(alice.rid),
            "attribute"   -> "description",
            "value"       -> value,
            "window"      -> ujson.Null,
            "evidenceIds" -> ujson.Arr("S1")
          )
          // only FakeLlm's graph claims: its own semantic excerpt would copy line breaks of the
          // description into claim text (refused by the schema before verification)
          val graph = FakeLlm().wellFormedClaims(data("bundle")).filter(_("type").str != "semantic")
          val cs    = graph :+ claim
          Right(LlmResponse(ujson.write(ujson.Obj("claims" -> ujson.Arr.from(cs))), None, None))

  private def verdict(stored: String, value: String): (Verdict, RagAnswer) =
    assert(!value.exists(Character.isDigit), value)
    val a = env(
      llm = OneClaim(value),
      semantic = FixtureSemantic(ds = List(description(alice, stored, 1)))
    ).runtime.answer(Explain, "req-cue")
    assert(a.bundle.get.semantic.map(_.text) == List(stored), a.bundle.get.semantic)
    val c = a.claims.find(_.claim.claimId == "sem").getOrElse(fail(s"no claim: ${a.text}"))
    (c.verdict, a)

  private def refused(stored: String, value: String, reason: String = "fail closed"): Unit =
    val (v, a) = verdict(stored, value)
    assert(v == Verdict.Unsupported, s"'$value' of '$stored': ${a.claims.map(_.reasons)}")
    val why = a.claims.find(_.claim.claimId == "sem").get.reasons.head
    assert(why.contains(reason), why)
    assert(!a.text.linesIterator.exists(l => l.contains("says:") && l.contains(value)), a.text)

  private def verified(stored: String, value: String): Unit =
    val (v, a) = verdict(stored, value)
    assert(v == Verdict.Verified, s"'$value' of '$stored': ${a.claims.map(_.reasons)}")
    // FakeLlm's honest claim may quote the same sentence too: at least one quote line
    assert(a.text.linesIterator.exists(l => l.contains("says:") && l.contains(value)), a.text)

  test("control: a clean sentence, alone or after another clean sentence, still VERIFIES") {
    verified(s"$Beta.", Beta)
    verified(s"Kim studies graph databases. $Beta.", Beta)
  }

  test("ellipsis: '...', '. .' and the ellipsis character fail closed") {
    refused(s"Lee coauthored with the Acme lab... $Beta.", Beta)
    refused(s"Lee coauthored with the Acme lab. . $Beta.", Beta)
    refused(s"$Beta${ch(0x2026)}", s"$Beta${ch(0x2026)}")
  }

  test("dotted abbreviation: U.S., Ph.D., e.g. and i.e. fail closed") {
    refused(s"Kim joined a U.S. lab. $Beta.", Beta)
    refused(s"Kim earned a Ph.D. in physics. $Beta.", Beta)
    refused(s"Kim studies graphs, e.g. trees. $Beta.", Beta)
    refused(s"Kim studies one field, i.e. graphs. $Beta.", Beta)
  }

  test("listed abbreviations, initials and an unlisted dot before a lowercase word fail closed") {
    refused(s"Kim works with Dr. Lee. $Beta.", Beta)
    refused(s"Kim works at Acme Corp. $Beta.", Beta)
    refused(s"Kim moved in Jan. $Beta.", Beta)
    refused(s"Kim works with J. Lee. $Beta.", Beta)
    refused(s"Kim visited Zork. labs often. $Beta.", Beta)
  }

  test("R-3: every negation cue in the NEXT sentence of the field fails closed") {
    SemanticCueSpec.Negations.foreach(cue => refused(s"$Beta. The record says $cue.", Beta))
  }

  test("negation cue: n't contractions (ASCII and typographic apostrophe) fail closed") {
    refused(s"$Beta. Lee didn't.", Beta)
    refused(s"$Beta. Lee didn${ch(0x2019)}t.", Beta)
    refused(s"$Beta. Lee DOESN'T agree.", Beta)
  }

  test("negation cue in the SAME sentence, before the matched whole field") {
    refused("Lee never coauthored with the Acme lab.", "Lee never coauthored with the Acme lab")
  }

  test("decimal: not a sentence end and not a cue; a negation next to it still fails closed") {
    refused(
      "In 3.5 percent of cases Lee did not coauthor. Lee coauthored with the Acme lab rarely.",
      "Lee coauthored with the Acme lab rarely"
    )
    verified(s"Kim leads 3.5 projects. $Beta.", Beta)
  }

  test("quote: a denial outside the quoted sentence fails closed") {
    refused(
      "\"Lee coauthored with the Acme lab.\" Lee denied this.",
      "\"Lee coauthored with the Acme lab.\""
    )
  }

  test("line break: a negation before a line break fails closed") {
    // a line break no longer ends a sentence, so this fragment is not a whole sentence at all
    refused(
      s"Lee has never${ch(0x0a)}coauthored with the Acme lab.",
      "coauthored with the Acme lab",
      reason = "not a whole sentence"
    )
    // the whole negated field across the line break: refused by the cue rule
    refused(
      s"Lee has never${ch(0x0a)}coauthored with the Acme lab.",
      "Lee has never coauthored with the Acme lab"
    )
    refused(s"Kim joined a U.S.${ch(0x0a)}lab. $Beta.", Beta)
  }

object SemanticCueSpec:
  /** The documented R-1 negation cues (ClaimVerifier.NegationCues must equal this list). */
  val Negations: List[String] = List(
    "never",
    "not",
    "no",
    "nor",
    "neither",
    "none",
    "nobody",
    "nothing",
    "nowhere",
    "without",
    "cannot",
    "deny",
    "denies",
    "denied",
    "denial",
    "false",
    "falsely",
    "refute",
    "refutes",
    "refuted",
    "retract",
    "retracts",
    "retracted",
    "retraction",
    "withdraw",
    "withdraws",
    "withdrawn",
    "withdrew",
    "disputed",
    "disproved",
    "rejected",
    "unconfirmed"
  )
