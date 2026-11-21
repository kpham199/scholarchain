package scholarchain.er.norm

import java.text.Normalizer
import java.util.Locale

/** A parsed personal name. `surname` is the last surname token; `particles` are further surname
  * tokens written before it with a comma form (`van der Berg, Jan` gives particles `van der`).
  * `homonym` is the dblp homonym suffix (`0001`) when present.
  */
final case class ParsedName(
    raw: String,
    surname: String,
    givenNames: List[String],
    particles: List[String],
    homonym: Option[String]
):
  /** Every token of the name, sorted: the order-free identity of the name. */
  def sortedTokens: List[String] = (particles ++ givenNames :+ surname).filter(_.nonEmpty).sorted

  /** Given names then surname, space separated (the string compared for similarity). */
  def full: String = (particles ++ givenNames :+ surname).filter(_.nonEmpty).mkString(" ")

  /** At least one given name is written in full (not an initial). */
  def hasFullGiven: Boolean = givenNames.exists(_.length > 1)

/** Pure normalization helpers. Everything uses `Locale.ROOT`, never the default locale. */
object Norm:
  private val Homonym = "\\s+([0-9]{4})$".r

  /** Unicode NFKC then NFD, format characters (zero width, bidi) and combining marks removed,
    * lower-cased, every other non-letter non-digit a single space, trimmed.
    */
  def fold(s: String): String =
    if s == null then ""
    else
      Normalizer
        .normalize(Normalizer.normalize(s, Normalizer.Form.NFKC), Normalizer.Form.NFD)
        .replaceAll("[\\p{Cf}\\p{M}]+", "")
        .toLowerCase(Locale.ROOT)
        .replaceAll("[^\\p{L}\\p{N}]+", " ")
        .trim

  private def toks(s: String): List[String] = fold(s).split(' ').filter(_.nonEmpty).toList

  /** `Last, First`, `First Last` and comma-less multi-part names. */
  def parseName(raw: String): ParsedName =
    val r         = if raw == null then "" else raw.trim
    val (base, h) = Homonym.findFirstMatchIn(r) match
      case Some(m) => (r.substring(0, m.start), Some(m.group(1)))
      case None    => (r, None)
    val comma = base.indexOf(',')
    if comma > 0 then
      val sur = toks(base.substring(0, comma))
      ParsedName(
        r,
        sur.lastOption.getOrElse(""),
        toks(base.substring(comma + 1)),
        sur.dropRight(1),
        h
      )
    else
      val t = toks(base)
      if t.isEmpty then ParsedName(r, "", Nil, Nil, h)
      else ParsedName(r, t.last, t.init, Nil, h)

  /** Given-name lists are compatible when the first initials agree and the aligned names are equal
    * or one is the initial of the other.
    */
  def givenCompatible(a: List[String], b: List[String]): Boolean =
    a.nonEmpty && b.nonEmpty && a.head.take(1) == b.head.take(1) &&
      a.zip(b)
        .forall((x, y) =>
          x == y || (x.length == 1 && y.startsWith(x)) || (y.length == 1 && x.startsWith(y))
        )

  /** Same tokens in any order, or same surname with compatible given names. */
  def nameCompatible(a: ParsedName, b: ParsedName): Boolean =
    a.surname.nonEmpty && b.surname.nonEmpty &&
      (a.sortedTokens == b.sortedTokens ||
        (a.surname == b.surname && givenCompatible(a.givenNames, b.givenNames)))

  /** Title without markup: tags, HTML entities, TeX commands and braces removed. */
  def stripMarkup(t: String): String =
    if t == null then ""
    else
      t.replaceAll("<[^>]{0,64}>", " ")
        .replaceAll("&[A-Za-z0-9#]{1,10};", " ")
        .replaceAll("\\\\[A-Za-z]+", " ")
        .replaceAll("[{}$^_~]", " ")

  /** All folded tokens of a title joined by one space (for equality). */
  def titleKey(t: String): String = fold(stripMarkup(t))

  /** Distinct title tokens of at least three characters. */
  def titleTokens(t: String): Set[String] =
    titleKey(t).split(' ').filter(_.length >= 3).toSet

  def textTokens(s: String): Set[String] = fold(s).split(' ').filter(_.length >= 3).toSet

  def jaccard[A](a: Set[A], b: Set[A]): Double =
    val u = a.union(b).size
    if u == 0 then 0.0 else a.intersect(b).size.toDouble / u

  /** Jaro-Winkler similarity in [0, 1]. */
  def jaroWinkler(s1: String, s2: String): Double =
    if s1 == s2 then 1.0
    else if s1.isEmpty || s2.isEmpty then 0.0
    else
      val window  = math.max(0, math.max(s1.length, s2.length) / 2 - 1)
      val m1      = new Array[Boolean](s1.length)
      val m2      = new Array[Boolean](s2.length)
      var matches = 0
      for i <- s1.indices do
        val lo    = math.max(0, i - window)
        val hi    = math.min(s2.length - 1, i + window)
        var j     = lo
        var found = false
        while j <= hi && !found do
          if !m2(j) && s1(i) == s2(j) then
            m1(i) = true
            m2(j) = true
            matches += 1
            found = true
          j += 1
      if matches == 0 then 0.0
      else
        var t = 0
        var k = 0
        for i <- s1.indices if m1(i) do
          while !m2(k) do k += 1
          if s1(i) != s2(k) then t += 1
          k += 1
        val m      = matches.toDouble
        val jaro   = (m / s1.length + m / s2.length + (m - t / 2.0) / m) / 3.0
        val prefix = s1.zip(s2).takeWhile(_ == _).size.min(4)
        math.min(1.0, jaro + prefix * 0.1 * (1.0 - jaro))
