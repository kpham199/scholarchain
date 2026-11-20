package scholarchain.core

import java.util.Locale

/** Pure normalization and validation of external identifiers. `normalize` returns `None` for null,
  * blank or malformed input and is idempotent: `normalize(s, v)` of a normalized value `v` is
  * `Some(v)`.
  *
  * Normal forms:
  *   - `doi`: lower-case, no URL or `doi:` prefix ([[Ids.normalizeDoi]]).
  *   - `orcid`: hyphenated, upper-case check character, checksum verified ([[Orcid]]).
  *   - `openalex_work` / `openalex_author` / `openalex_institution`: short form `W`, `A` or `I`
  *     followed by digits; `https://openalex.org/...` URL forms are accepted.
  *   - `arxiv`: the identifier WITHOUT the version suffix. `arXiv:` and `https://arxiv.org/abs/`
  *     prefixes are accepted and a trailing `vN` is STRIPPED, so `2101.00001v3` normalizes to
  *     `2101.00001`. New style `YYMM.NNNN` (YYMM up to 1412) or `YYMM.NNNNN` (from 1501), month 01
  *     to 12. Old style `archive/YYMMNNN`, lower-case; a subject class (`math.GT/...`) is dropped.
  *   - `semantic_scholar`: 40 lower-case hex paperId, or a numeric CorpusId (digits only, no
  *     leading zero, at most 12 digits). `CorpusId:` prefixes and semanticscholar.org URLs (last
  *     path segment) are accepted.
  *   - `dblp_key`: the key string as is (trimmed, optional `https://dblp.org/rec/` prefix removed),
  *     a token without whitespace or control characters.
  *   - `ror`: bare 9 character id (leading `0`, 6 Crockford base32 characters, 2 digits), lower
  *     case; `https://ror.org/` URL accepted. The ROR checksum is not verified.
  *   - `issn`: `NNNN-NNNN` with the ISSN mod 11 check digit verified (`X` allowed); the bare 8
  *     character form and `ISSN`, `issn:` and `urn:issn:` prefixes are accepted.
  *   - `mag`: decimal digits without leading zero, at most 18 digits; `MAG:` prefix accepted.
  */
object ExternalIds:

  def normalize(scheme: IdScheme, raw: String): Option[String] =
    if raw == null then None
    else
      val s = raw.trim
      if s.isEmpty then None
      else
        scheme match
          case IdScheme.Doi                 => Ids.normalizeDoi(s)
          case IdScheme.Orcid               => Some(Orcid.normalize(s)).filter(Orcid.isValid)
          case IdScheme.OpenAlexWork        => openAlex('W', s)
          case IdScheme.OpenAlexAuthor      => openAlex('A', s)
          case IdScheme.OpenAlexInstitution => openAlex('I', s)
          case IdScheme.Arxiv               => arxiv(s)
          case IdScheme.SemanticScholar     => semanticScholar(s)
          case IdScheme.DblpKey             => dblpKey(s)
          case IdScheme.Ror                 => ror(s)
          case IdScheme.Issn                => issn(s)
          case IdScheme.Mag                 => mag(s)

  private def openAlex(letter: Char, s: String): Option[String] =
    val t = s
      .replaceFirst("(?i)^https?://openalex\\.org/(works/|authors/|institutions/)?", "")
      .toUpperCase(Locale.ROOT)
    if t.matches(s"$letter[0-9]{1,18}") then Some(t) else None

  private val ArxivNew = "([0-9]{2})(0[1-9]|1[0-2])\\.([0-9]{4,5})".r
  private val ArxivOld =
    "([a-z]+(?:-[a-z]+)*)(?:\\.[a-z]{2})?/([0-9]{2})(0[1-9]|1[0-2])([0-9]{3})".r

  private def arxiv(s: String): Option[String] =
    val t = s
      .replaceFirst("(?i)^(arxiv:|https?://(www\\.)?arxiv\\.org/abs/)", "")
      .replaceFirst("(?i)v[0-9]+$", "")
      .toLowerCase(Locale.ROOT)
    t match
      case ArxivNew(yy, mm, n) =>
        val yymm = (yy + mm).toInt
        if (n.length == 4 && yymm <= 1412) || (n.length == 5 && yymm >= 1501) then Some(t)
        else None
      case ArxivOld(archive, yy, mm, n) => Some(s"$archive/$yy$mm$n")
      case _                            => None

  private def semanticScholar(s: String): Option[String] =
    val seg =
      if s.matches("(?i)^https?://(www\\.|api\\.)?semanticscholar\\.org/.+") then
        s.stripSuffix("/").split('/').last
      else s
    val t = seg.replaceFirst("(?i)^corpus ?id:", "").trim
    if t.matches("[0-9a-fA-F]{40}") then Some(t.toLowerCase(Locale.ROOT))
    else if t.matches("[1-9][0-9]{0,11}") then Some(t)
    else None

  private def dblpKey(s: String): Option[String] =
    val k = s.replaceFirst("^https?://dblp\\.org/rec/", "")
    if Validation.token("dblpKey", k).isEmpty then Some(k) else None

  private def ror(s: String): Option[String] =
    val t = s.replaceFirst("(?i)^https?://(www\\.)?ror\\.org/", "").toLowerCase(Locale.ROOT)
    if t.matches("0[0-9a-hjkmnp-tv-z]{6}[0-9]{2}") then Some(t) else None

  /** ISSN check character for the first 7 digits: (11 - sum(d_i * (9 - i)) mod 11) mod 11, `X` for 10.
    */
  private[core] def issnCheck(first7: String): Char =
    val sum = first7.zipWithIndex.map((c, i) => (c - '0') * (8 - i)).sum
    val r   = (11 - sum % 11) % 11
    if r == 10 then 'X' else ('0' + r).toChar

  private def issn(s: String): Option[String] =
    val t = s.replaceFirst("(?i)^(urn:issn:|issn:?)\\s*", "").trim.toUpperCase(Locale.ROOT)
    val h = if t.matches("[0-9]{7}[0-9X]") then t.take(4) + "-" + t.drop(4) else t
    if h.matches("[0-9]{4}-[0-9]{3}[0-9X]") && issnCheck(h.replace("-", "").take(7)) == h.last then
      Some(h)
    else None

  private def mag(s: String): Option[String] =
    val t = s.replaceFirst("(?i)^mag:", "").trim
    if t.matches("[1-9][0-9]{0,17}") then Some(t) else None

/** Venue ID formulas. `Venue.venueId` is a plain token string, so these return strings that pass
  * [[Validation.token]].
  *   - `venue:dblp:<key without its last path segment, '/' replaced by '-'>`; the dblp key
  *     `reference/vision/Elder14` gives `venue:dblp:reference-vision` (the frozen venue example).
  *   - `venue:issn:<NNNN-NNNN>` (checksum verified).
  *   - `venue:openalex:S<digits>` (OpenAlex source ID; URL form accepted).
  *   - `venue:sc:<64 hex>`: fallback, SHA-256 of [[Names.normalize]] of the container title.
  */
object VenueIds:
  private def bad(path: String, msg: String): Left[List[ValidationError], Nothing] =
    Left(List(ValidationError(path, ValidationCode.MalformedId, msg)))

  def fromDblpKey(key: String): Either[List[ValidationError], String] =
    if key == null then bad("venueId", "null")
    else
      val k = key.trim
      val i = k.lastIndexOf('/')
      if i <= 0 || i == k.length - 1 then bad("venueId", s"dblp key has no venue part: $key")
      else
        val v = "venue:dblp:" + k.substring(0, i).replace('/', '-')
        if Validation.token("venueId", v).isEmpty then Right(v)
        else bad("venueId", s"bad key: $key")

  def fromIssn(raw: String): Either[List[ValidationError], String] =
    ExternalIds.normalize(IdScheme.Issn, raw) match
      case Some(i) => Right("venue:issn:" + i)
      case None    => bad("venueId", s"invalid ISSN: $raw")

  def fromOpenAlexSource(raw: String): Either[List[ValidationError], String] =
    val t = if raw == null then ""
    else raw.trim.replaceFirst("(?i)^https?://openalex\\.org/", "").toUpperCase(Locale.ROOT)
    if t.matches("S[0-9]{1,18}") then Right("venue:openalex:" + t)
    else bad("venueId", s"invalid OpenAlex source id: $raw")

  /** Fallback when no authoritative venue ID exists. */
  def fromContainerTitle(title: String): Either[List[ValidationError], String] =
    if title == null || title.trim.isEmpty then
      Left(
        List(ValidationError("venueId", ValidationCode.MissingRequired, "blank container title"))
      )
    else Right("venue:sc:" + Hashing.sha256Hex(Names.normalize(title)))
