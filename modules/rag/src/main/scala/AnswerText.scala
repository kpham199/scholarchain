package scholarchain.rag

/** Neutralises stored (untrusted) strings before they enter the composed answer text (Phase 11
  * C-F3). Titles, display names, affiliations and descriptions come from the stores; none of them
  * may add a line to the answer, imitate a finding line or imitate a citation tag.
  *
  *   - [[stored]] prints a stored string as `(stored text) "<escaped>"` on one line. Inside the
  *     quotes `\` `"` `[` and `]` are backslash-escaped, line breaks are `\n` / `\r`, and every
  *     other control character, Unicode line or paragraph separator and bidi control is `\uXXXX`.
  *     So the quoted part can never end early, never break the line and never contain a bare
  *     `[...]` citation tag. Longer than [[MaxQuotedChars]] code points is cut, and the cut is
  *     marked outside the quotes.
  *   - [[value]] prints plain numbers, booleans and canonical IDs made only of
  *     `[A-Za-z0-9:._/%+@-]` bare (they cannot forge anything); every other value is [[stored]].
  *   - [[line]] is the last guard on every composed line: control characters, line and paragraph
  *     separators and bidi controls become spaces, so no text can start a new line.
  */
object AnswerText:
  val MaxQuotedChars = 300
  val Mark           = "(stored text)"

  private val Plain = "-?[0-9]+(?:\\.[0-9]+)?|true|false".r
  private val Token = "[A-Za-z0-9][A-Za-z0-9:._/%+@-]*".r

  private def breaking(cp: Int): Boolean =
    Character.isISOControl(cp) ||
      Character.getType(cp) == Character.LINE_SEPARATOR ||
      Character.getType(cp) == Character.PARAGRAPH_SEPARATOR ||
      (cp >= 0x202a && cp <= 0x202e) || (cp >= 0x2066 && cp <= 0x2069) ||
      cp == 0x200e || cp == 0x200f || cp == 0x061c

  /** The quoted, escaped form of `s` (no mark). */
  def quote(s: String): String =
    val raw  = Option(s).getOrElse("")
    val n    = raw.codePointCount(0, raw.length)
    val kept = if n <= MaxQuotedChars then raw
    else raw.substring(0, raw.offsetByCodePoints(0, MaxQuotedChars))
    val b = new java.lang.StringBuilder("\"")
    kept.codePoints.forEach { cp =>
      if cp == '\\' then b.append("\\\\")
      else if cp == '"' then b.append("\\\"")
      else if cp == '[' then b.append("\\[")
      else if cp == ']' then b.append("\\]")
      else if cp == '\n' then b.append("\\n")
      else if cp == '\r' then b.append("\\r")
      else if breaking(cp) then b.append(f"\\u$cp%04x")
      else b.appendCodePoint(cp)
      ()
    }
    b.append('"')
    if n > MaxQuotedChars then b.append(s"... ($n chars)")
    b.toString

  /** `(stored text) "<escaped>"`. */
  def stored(s: String): String = s"$Mark ${quote(s)}"

  /** `(stored text) "a", "b"`; `none` when empty. */
  def storedList(xs: List[String], none: String): String =
    if xs.isEmpty then none else s"$Mark ${xs.map(quote).mkString(", ")}"

  /** Bare when a plain number, boolean or ID-shaped token; else [[stored]]. */
  def value(s: String): String =
    val v = Option(s).getOrElse("")
    if Plain.matches(v) || Token.matches(v) then v else stored(v)

  /** One line: every line-breaking or bidi character becomes a space. */
  def line(s: String): String =
    val b = new java.lang.StringBuilder
    Option(s).getOrElse("").codePoints.forEach { cp =>
      if breaking(cp) then b.append(' ') else b.appendCodePoint(cp)
      ()
    }
    b.toString
