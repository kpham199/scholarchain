package scholarchain.rag

import org.scalatest.funsuite.AnyFunSuite

/** Unit tests of the R-1 cue detector [[ClaimVerifier.cues]] and the splitter. Pure functions. */
class SemanticCueUnitSpec extends AnyFunSuite:
  private def ch(cp: Int): String = new String(Character.toChars(cp))
  private def kinds(t: String)    = ClaimVerifier.cues(t).map(_.takeWhile(_ != '"').trim)

  test("the negation cue list is the documented one") {
    assert(ClaimVerifier.NegationCues == SemanticCueSpec.Negations)
  }

  test("a clean description has no cue; decimals are not cues") {
    assert(ClaimVerifier.cues("Kim coauthored with the Beta lab.").isEmpty)
    assert(ClaimVerifier.cues("Kim leads 3.5 projects. Kim studies graphs.").isEmpty)
    // words that merely contain a cue are not cues
    assert(ClaimVerifier.cues("A notable, nonlinear, knotty model for Nora.").isEmpty)
  }

  test("each cue class is reported") {
    assert(kinds("a... b").contains("an ellipsis"))
    assert(kinds("a" + ch(0x2026)).contains("an ellipsis"))
    assert(kinds("a U.S. lab").contains("a dotted abbreviation"))
    assert(kinds("Dr. Lee").contains("an abbreviation"))
    assert(kinds("Acme Corp. Kim").contains("an abbreviation"))
    assert(kinds("J. Lee").contains("an initial"))
    assert(kinds("Zork. labs").contains("a dotted token before a lowercase word"))
    SemanticCueSpec.Negations.foreach(n =>
      assert(kinds(s"It is ${n.toUpperCase} so.").contains("a negation cue"), n)
    )
    assert(kinds("Lee didn't.").contains("a negation cue"))
    assert(kinds(s"Lee didn${ch(0x2019)}t.").contains("a negation cue"))
  }

  test("a cue is reported escaped, so the reason cannot forge a citation tag") {
    assert(ClaimVerifier.cues("x [G1]... y").forall(c => !c.contains("[G1]")))
  }

  test("line breaks and decimals never cut a sentence") {
    assert(
      ClaimVerifier.sentences("Lee has never" + ch(0x0a) + "coauthored with the Acme lab.") ==
        List("Lee has never coauthored with the Acme lab")
    )
    assert(ClaimVerifier.sentences("In 3.5 percent of cases Lee coauthored.").size == 1)
  }
