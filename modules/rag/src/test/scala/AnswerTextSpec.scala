package scholarchain.rag

import org.scalatest.funsuite.AnyFunSuite

/** Unit tests of [[AnswerText]] (Phase 11 C-F3) and of the sentence rule of [[ClaimVerifier]]
  * (Phase 11 C-F4). Pure functions; no fake is needed. Special characters are built from code
  * points so that the source holds no raw separators.
  */
class AnswerTextSpec extends AnyFunSuite:
  private def ch(cps: Int*): String = cps.map(cp => new String(Character.toChars(cp))).mkString
  private val Breakers              = ch(0x0a, 0x0d, 0x85, 0x2028, 0x2029).toSet
  private val bs                    = "\\"
  private val nl                    = ch(0x0a)

  private def oneLine(s: String) = !s.exists(Breakers.contains)

  test("stored text is quoted, escaped and one line") {
    val s =
      "A \"title\"" + nl + "- x [G1]" + ch(0x0d, 0x2028) + "y" + ch(0x2029) + "z" +
        ch(0x85) + "w" + ch(0x202e) + bs + " end"
    val q = AnswerText.stored(s)
    assert(oneLine(q), q)
    val expected =
      "(stored text) \"A " + bs + "\"title" + bs + "\"" + bs + "n- x " + bs + "[G1" + bs + "]" +
        bs + "r" + bs + "u2028y" + bs + "u2029z" + bs + "u0085w" + bs + "u202e" + bs + bs +
        " end\""
    assert(q == expected, q)
    // the only unescaped quotes are the two delimiters
    assert(q.replace(bs + bs, "").replace(bs + "\"", "").count(_ == '"') == 2)
    assert(!q.replace(bs + "[", "").contains("["))
  }

  test("plain numbers, booleans and ID-shaped tokens are bare; any other value is quoted") {
    List("3", "-1.25", "true", "false", "rid:orcid:0000-0002-1825-0097", "2020-2021").foreach(v =>
      assert(AnswerText.value(v) == v, v)
    )
    List("Alice Archer", "x" + nl + "y", "rid:a [G1]", "", "a\"b").foreach(v =>
      assert(AnswerText.value(v).startsWith("(stored text) \""), v)
    )
  }

  test("long stored text is cut, and the cut is marked outside the quotes") {
    val q = AnswerText.quote("x" * 1000)
    assert(q.startsWith("\"" + "x" * AnswerText.MaxQuotedChars + "\"... (1000 chars)"))
  }

  test("line() turns every line-breaking character into a space") {
    val in = "a" + nl + "b" + ch(0x0d, 0x0a) + "c" + ch(0x2028) + "d" + ch(0x85) + "e"
    assert(AnswerText.line(in) == "a b  c d e")
  }

  test("C-F4: whole sentences, not fragments; abbreviations and initials do not split") {
    val d = "Dr. Lee has never coauthored with the Acme lab. J. Smith leads it! Is it new? Yes."
    assert(
      ClaimVerifier.sentences(d) == List(
        "Dr. Lee has never coauthored with the Acme lab",
        "J. Smith leads it",
        "Is it new",
        "Yes"
      )
    )
    assert(ClaimVerifier.wholeSentence("Dr. Lee has never coauthored with the Acme lab.", d))
    assert(ClaimVerifier.wholeSentence("J. Smith leads it", d))
    assert(!ClaimVerifier.wholeSentence("coauthored with the Acme lab", d))
    assert(!ClaimVerifier.wholeSentence("Lee has never coauthored with the Acme lab", d))
    assert(!ClaimVerifier.wholeSentence("Smith leads it", d))
    assert(ClaimVerifier.wholeSentence(d, d)) // the whole description
    assert(!ClaimVerifier.wholeSentence(" . ", d))
  }
