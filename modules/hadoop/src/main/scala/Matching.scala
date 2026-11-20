package scholarchain.hadoop

import java.text.Normalizer
import java.util.Locale
import scholarchain.core.*
import upickle.default.*

/** Hadoop-internal intermediate: everything blocking and features need about one mention. This is
  * NOT a core contract and is never exported to other modules. `keys` are the block keys of the
  * mention (set by the blocking mapper, sorted, at most `hadoop.blocking.maxKeysPerMention`).
  */
final case class MentionContext(
    mentionRef: String,
    workId: String,
    position: Int,
    source: String,
    rawName: String,
    orcid: Option[String],
    surname: String,
    givenNames: List[String],
    coauthorSurnames: List[String],
    titleTokens: List[String],
    year: Int,
    venueId: Option[String],
    affiliationTokens: List[String],
    provenance: Provenance,
    keys: List[String]
) derives ReadWriter

/** Name and text normalization used only for blocking keys and features. */
object NameKeys:
  private val HomonymSuffix = "\\s+[0-9]{4}$".r

  /** dblp homonym suffix (`Name 0001`) removed. */
  def stripHomonym(raw: String): String = HomonymSuffix.replaceFirstIn(raw.trim, "")

  /** Lower-case, diacritics removed, every non-alphanumeric character a single space. */
  def fold(s: String): String =
    Normalizer
      .normalize(Normalizer.normalize(s, Normalizer.Form.NFKC), Normalizer.Form.NFD)
      .replaceAll("\\p{M}+", "")
      .toLowerCase(Locale.ROOT)
      .replaceAll("[^\\p{L}\\p{N}]+", " ")
      .trim

  /** (surname, given-name tokens). `Last, First` and `First Last` are both understood. */
  def parse(raw: String): (String, List[String]) =
    val clean = stripHomonym(raw)
    val comma = clean.indexOf(',')
    if comma > 0 then
      val sur =
        fold(clean.substring(0, comma)).split(' ').filter(_.nonEmpty).lastOption.getOrElse("")
      (sur, fold(clean.substring(comma + 1)).split(' ').filter(_.nonEmpty).toList)
    else
      val toks = fold(clean).split(' ').filter(_.nonEmpty).toList
      if toks.isEmpty then ("", Nil) else (toks.last, toks.init)

  def tokens(s: String, minLen: Int = 3): List[String] =
    fold(s).split(' ').filter(_.length >= minLen).toList.distinct.sorted

object Blocking:
  /** Block keys of one mention, sorted by priority then value and capped at `max`. Returns the keys
    * and whether the cap removed some. Keys are tokens (no whitespace).
    */
  def keys(c: MentionContext, max: Int): (List[String], Boolean) =
    if c.surname.isEmpty then (Nil, false)
    else
      val initial = c.givenNames.headOption.map(_.take(1)).getOrElse("_")
      val n1      = List(s"n1:${c.surname}|$initial")
      val a1      = c.affiliationTokens.headOption.map(t => s"a1:${c.surname}|$t").toList
      val n2      = c.coauthorSurnames.filter(_ != c.surname).sorted.map(s => s"n2:${c.surname}|$s")
      val all     = (n1 ++ a1 ++ n2).distinct.map(_.replace(' ', '_'))
      val kept    = all.take(max)
      (kept.sorted(using IdOrder), kept.size < all.size)

object Features:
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

  private def initialsCompatible(a: List[String], b: List[String]): Boolean =
    a.nonEmpty && b.nonEmpty && a.head.take(1) == b.head.take(1) &&
      a.zip(b).forall { (x, y) =>
        x == y || (x.length == 1 && y.startsWith(x)) || (y.length == 1 && x.startsWith(y))
      }

  /** Deterministic features of two mentions (no decision). */
  def compute(a: MentionContext, b: MentionContext): MatchFeatures =
    val na  = (a.givenNames :+ a.surname).mkString(" ")
    val nb  = (b.givenNames :+ b.surname).mkString(" ")
    val ca  = a.coauthorSurnames.toSet
    val cb  = b.coauthorSurnames.toSet
    val rel = (a.orcid, b.orcid) match
      case (Some(x), Some(y)) =>
        if x == y then OrcidRelation.BothEqual else OrcidRelation.BothDiffer
      case (None, None) => OrcidRelation.BothMissing
      case _            => OrcidRelation.OneMissing
    val aff =
      if a.affiliationTokens.isEmpty || b.affiliationTokens.isEmpty then None
      else Some(jaccard(a.affiliationTokens.toSet, b.affiliationTokens.toSet))
    MatchFeatures(
      surnameEqual = a.surname == b.surname,
      givenNameInitialsCompatible = initialsCompatible(a.givenNames, b.givenNames),
      normalizedNameEqual = na == nb,
      nameSimilarity = jaroWinkler(na, nb),
      orcidRelation = rel,
      sharedCoauthorSurnames = ca.intersect(cb).size,
      coauthorJaccard = jaccard(ca, cb),
      titleTokenJaccard = jaccard(a.titleTokens.toSet, b.titleTokens.toSet),
      yearDelta = math.abs(a.year - b.year),
      sameVenue = a.venueId.isDefined && a.venueId == b.venueId,
      affiliationTokenJaccard = aff,
      sameSource = a.source == b.source
    )
