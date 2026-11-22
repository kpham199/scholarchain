package scholarchain.core

import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets.{US_ASCII, UTF_8}
import java.security.MessageDigest
import java.text.Normalizer
import java.util.Locale
import upickle.default.*

/** Deterministic hashing primitives. Independent of default charset, locale and `hashCode`.
  *
  * `digestParts(parts)` = lower-case hex SHA-256 of the byte stream built by appending, for each
  * part in order: the decimal UTF-8 byte length of the part (ASCII), `:`, the UTF-8 bytes, `|`.
  * Length prefixing makes the encoding unambiguous for any part content.
  */
object Hashing:
  private val HexChars = "0123456789abcdef".toCharArray

  def hex(bytes: Array[Byte]): String =
    val out = new Array[Char](bytes.length * 2)
    var i   = 0
    while i < bytes.length do
      val v = bytes(i) & 0xff
      out(2 * i) = HexChars(v >>> 4)
      out(2 * i + 1) = HexChars(v & 0x0f)
      i += 1
    new String(out)

  def sha256Hex(bytes: Array[Byte]): String =
    hex(MessageDigest.getInstance("SHA-256").digest(bytes))

  /** SHA-256 of the UTF-8 bytes of `s`, lower-case hex. */
  def sha256Hex(s: String): String = sha256Hex(s.getBytes(UTF_8))

  /** Deterministic partition of `key` into `0 until n`: the first 4 bytes of SHA-256(UTF-8 key) as
    * a signed big-endian Int, then `Math.floorMod(that, n)`. `n` must be > 0.
    */
  def partition(key: String, n: Int): Int =
    require(n > 0, s"partition count must be > 0, was $n")
    val d = MessageDigest.getInstance("SHA-256").digest(key.getBytes(UTF_8))
    val h = ((d(0) & 0xff) << 24) | ((d(1) & 0xff) << 16) | ((d(2) & 0xff) << 8) | (d(3) & 0xff)
    Math.floorMod(h, n)

  def digestParts(parts: Seq[String]): String =
    val bos = new ByteArrayOutputStream()
    parts.foreach { p =>
      val b = p.getBytes(UTF_8)
      bos.write(b.length.toString.getBytes(US_ASCII))
      bos.write(':'.toInt)
      bos.write(b)
      bos.write('|'.toInt)
    }
    sha256Hex(bos.toByteArray)

/** Name normalization used inside identity hashes: Unicode NFKC, trimmed, lower-cased with
  * `Locale.ROOT`, internal whitespace runs collapsed to one space. Homonym suffixes (dblp `Name
  * 0001`) are kept, because they are part of identity.
  */
object Names:
  def normalize(s: String): String =
    Normalizer
      .normalize(s, Normalizer.Form.NFKC)
      .trim
      .toLowerCase(Locale.ROOT)
      .replaceAll("\\s+", " ")

/** ORCID iD syntax and ISO 7064 mod 11-2 checksum validation. */
object Orcid:
  private val Pattern = """\d{4}-\d{4}-\d{4}-\d{3}[\dX]""".r

  /** Strip an `https://orcid.org/` prefix, trim, upper-case the check character. */
  def normalize(raw: String): String =
    raw.trim.replaceFirst("^https?://orcid\\.org/", "").toUpperCase(Locale.ROOT)

  def checkChar(first15Digits: String): Char =
    var total = 0
    first15Digits.foreach(c => total = (total + (c - '0')) * 2)
    val result = (12 - (total % 11)) % 11
    if result == 10 then 'X' else ('0' + result).toChar

  /** True when `s` is already normalized (hyphenated, upper-case) and its checksum is correct. */
  def isValid(s: String): Boolean =
    s != null && Pattern.matches(s) && checkChar(s.replace("-", "").take(15)) == s.last

/** Total order on identifier strings: lexicographic over unsigned UTF-8 bytes. */
object IdOrder extends Ordering[String]:
  def compare(a: String, b: String): Int =
    java.util.Arrays.compareUnsigned(a.getBytes(UTF_8), b.getBytes(UTF_8))

/** Typed stable identifiers. Every ID is a string with a fixed prefix; hashed IDs are
  * `<prefix>:<64 lower-case hex of SHA-256>`.
  *
  * Formulas (H = [[Hashing.digestParts]]):
  *   - WorkId: `work:<ns>:<sourceId>`, ns in {dblp, doi, openalex}; or `work:sc:` +
  *     H("scholarchain-work-v1", norm(title), year, norm(firstAuthorKey)) when no authoritative ID
  *     exists.
  *   - ResearcherId: `rid:orcid:<ORCID>` when the ORCID checksum validates; otherwise `rid:sc:` +
  *     H("scholarchain-researcher-v1", source wire name, sourceKey, norm(name)).
  *   - ResearcherId.fromCluster: `rid:sc:` + H("scholarchain-researcher-cluster-v1", anchor mention
  *     ref), anchor = smallest cluster member by [[IdOrder]]; for clusters without an ORCID.
  *   - CoauthorEdgeId: `cae:` + H("scholarchain-coauthor-edge-v1", a, b, startYear, endYear,
  *     policyVersion) with a < b in [[IdOrder]].
  *   - ChunkId: `chk:` + H("scholarchain-chunk-v1", entityId, sourceVersion, docType, ordinal or
  *     "", sha256Hex(text)).
  *   - GraphEdgeId: `gre:` + H("scholarchain-graph-edge-v1", edgeType, "d" or "u", from, to,
  *     policyVersion, evidenceCount, sorted distinct evidence IDs...); undirected edges need from <
  *     to.
  *   - RunId: `run:` + H("scholarchain-run-v1", runNonce, jobName, codeVersion, datasetId,
  *     datasetVersion, outputLocation, parameters sorted by key as k, v pairs...). See
  *     [[RunManifest]].
  *   - MentionRef: `mref:` + workId + `#` + position (non-negative, decimal, no leading zeros).
  */
object Ids:

  private def bad(path: String, msg: String): Left[List[ValidationError], Nothing] =
    Left(List(ValidationError(path, ValidationCode.MalformedId, msg)))

  /** String-backed codec for a typed ID. The reader runs `parse` on every value INCLUDING JSON
    * `null` (uPickle's `bimap` reader skips `null` and would decode it as a null ID), so `null` is
    * rejected with the parser's error. `Option[ID]` fields are unaffected: their reader maps `null`
    * to `None` before this reader is reached. The writer is exactly the former `bimap` writer, so
    * the wire format does not change.
    */
  private[core] def strictStringRW[T](
      parse: String => Either[List[ValidationError], T],
      show: T => String
  ): ReadWriter[T] =
    val decode: String => T = s => parse(s).fold(es => throw new ContractViolation(es), identity)
    ReadWriter.join(reader[String].mapNulls(decode), readwriter[String].bimap[T](show, decode))

  private def rw[T](
      parse: String => Either[List[ValidationError], T],
      show: T => String
  ): ReadWriter[T] = strictStringRW(parse, show)

  private val Hex64 = "[0-9a-f]{64}"

  private def hashed(
      prefix: String,
      s: String,
      what: String
  ): Either[List[ValidationError], String] =
    if s != null && s.startsWith(prefix + ":") && s.drop(prefix.length + 1).matches(Hex64) then
      Right(s)
    else bad(what, s"expected $prefix:<64 lower-case hex>, got $s")

  /** Lower-case DOI without URL or `doi:` prefix; None when it does not start with `10.`. */
  def normalizeDoi(raw: String): Option[String] =
    val d = raw.trim
      .replaceFirst("(?i)^(https?://(dx\\.)?doi\\.org/|doi:)", "")
      .toLowerCase(Locale.ROOT)
    if d.startsWith("10.") && !d.exists(Character.isWhitespace) then Some(d) else None

  // ---------------- WorkId ----------------
  opaque type WorkId = String
  object WorkId:
    extension (id: WorkId) def value: String = id
    private val Namespaces                   = Set("dblp", "doi", "openalex")

    def parse(s: String): Either[List[ValidationError], WorkId] =
      if s == null then bad("workId", "null")
      else
        s.split(":", 3) match
          case Array("work", ns, rest)
              if Namespaces(ns) && Validation.token("workId", rest).isEmpty =>
            if ns == "doi" && Validation.doi("workId", rest).nonEmpty then
              bad("workId", s"bad DOI in $s")
            else if ns == "openalex" && !rest.matches("W[0-9]+") then
              bad("workId", s"bad OpenAlex id in $s")
            else Right(s)
          case Array("work", "sc", rest) if rest.matches(Hex64) => Right(s)
          case _ => bad("workId", s"malformed work id: $s")

    /** `work:dblp:<key>`; the dblp record key is used as is (case-sensitive). */
    def fromDblpKey(key: String): Either[List[ValidationError], WorkId] =
      parse(s"work:dblp:${key.trim}")

    /** `work:doi:<doi>`; DOI normalized by dropping `https://doi.org/`, `doi:` and lower-casing. */
    def fromDoi(raw: String): Either[List[ValidationError], WorkId] = normalizeDoi(raw) match
      case Some(d) => parse(s"work:doi:$d")
      case None    => bad("workId", s"not a DOI: $raw")

    /** `work:openalex:W<digits>`; accepts the full `https://openalex.org/W...` URL. */
    def fromOpenAlex(raw: String): Either[List[ValidationError], WorkId] =
      parse(
        "work:openalex:" + raw.trim
          .replaceFirst("^https?://openalex\\.org/", "")
          .toUpperCase(Locale.ROOT)
      )

    /** Fallback when no authoritative source ID exists. */
    def fromContent(title: String, year: Int, firstAuthorKey: String): WorkId =
      "work:sc:" + Hashing.digestParts(
        Seq(
          "scholarchain-work-v1",
          Names.normalize(title),
          year.toString,
          Names.normalize(firstAuthorKey)
        )
      )

    given ReadWriter[WorkId] = rw(parse, identity)
    given Ordering[WorkId]   = IdOrder

  // ---------------- ResearcherId ----------------
  opaque type ResearcherId = String
  object ResearcherId:
    extension (id: ResearcherId) def value: String = id

    def parse(s: String): Either[List[ValidationError], ResearcherId] =
      if s == null then bad("researcherId", "null")
      else if s.startsWith("rid:orcid:") then
        if Orcid.isValid(s.drop(10)) then Right(s) else bad("researcherId", s"bad ORCID in $s")
      else if s.startsWith("rid:sc:") && s.drop(7).matches(Hex64) then Right(s)
      else bad("researcherId", s"malformed researcher id: $s")

    /** `rid:orcid:<iD>` for a checksum-valid ORCID (URL form accepted). */
    def fromOrcid(raw: String): Either[List[ValidationError], ResearcherId] =
      val n = Orcid.normalize(raw)
      if Orcid.isValid(n) then Right("rid:orcid:" + n)
      else bad("researcherId", s"invalid ORCID: $raw")

    /** Versioned ScholarChain identity ID for a researcher with no valid ORCID. */
    def fromIdentity(source: SourceType, sourceKey: String, name: String): ResearcherId =
      "rid:sc:" + Hashing.digestParts(
        Seq("scholarchain-researcher-v1", source.wire, sourceKey, Names.normalize(name))
      )

    /** ID of a resolved mention cluster without an ORCID: `rid:sc:` +
      * H("scholarchain-researcher-cluster-v1", anchor), where `anchor` is the smallest member
      * [[MentionRef]] by [[IdOrder]].
      *
      * ORCID-bearing clusters use [[fromOrcid]] instead. The ID changes only when a smaller member
      * joins the cluster. It deliberately excludes the policy version and dataset versions, so
      * re-running with a new policy keeps the ID of an unchanged cluster.
      */
    def fromCluster(anchor: MentionRef): ResearcherId =
      "rid:sc:" + Hashing.digestParts(Seq("scholarchain-researcher-cluster-v1", anchor))

    /** ORCID based ID when `orcid` is present and valid, otherwise [[fromIdentity]]. */
    def resolve(
        orcid: Option[String],
        source: SourceType,
        sourceKey: String,
        name: String
    ): ResearcherId =
      orcid.flatMap(o => fromOrcid(o).toOption).getOrElse(fromIdentity(source, sourceKey, name))

    given ReadWriter[ResearcherId] = rw(parse, identity)
    given Ordering[ResearcherId]   = IdOrder

  /** Canonical undirected pair (a < b by [[IdOrder]]); rejects self-pairs. */
  def canonicalPair(
      x: ResearcherId,
      y: ResearcherId
  ): Either[List[ValidationError], (ResearcherId, ResearcherId)] =
    val c = IdOrder.compare(x, y)
    if c == 0 then Left(List(ValidationError("pair", ValidationCode.SelfPair, s"self pair: $x")))
    else if c < 0 then Right((x, y))
    else Right((y, x))

  /** Errors when (a, b) is a self pair or not in canonical order. */
  def pairErrors(path: String, a: ResearcherId, b: ResearcherId): List[ValidationError] =
    val c = IdOrder.compare(a, b)
    if c == 0 then List(ValidationError(path, ValidationCode.SelfPair, s"self pair: $a"))
    else if c > 0 then
      List(ValidationError(path, ValidationCode.NonCanonicalPair, s"expected a < b, got $a >= $b"))
    else Nil

  // ---------------- CoauthorEdgeId ----------------
  opaque type CoauthorEdgeId = String
  object CoauthorEdgeId:
    extension (id: CoauthorEdgeId) def value: String                    = id
    def parse(s: String): Either[List[ValidationError], CoauthorEdgeId] =
      hashed("cae", s, "coauthorEdgeId")

    def of(
        a: ResearcherId,
        b: ResearcherId,
        window: TimeWindow,
        policyVersion: String
    ): Either[List[ValidationError], CoauthorEdgeId] =
      val errs = pairErrors("pair", a, b) ++ Validation.timeWindow("window", window) ++
        Validation.nonBlank("policyVersion", policyVersion)
      if errs.nonEmpty then Left(errs)
      else
        Right(
          "cae:" + Hashing.digestParts(
            Seq(
              "scholarchain-coauthor-edge-v1",
              a,
              b,
              window.startYear.toString,
              window.endYear.toString,
              policyVersion
            )
          )
        )
    given ReadWriter[CoauthorEdgeId] = rw(parse, identity)

  // ---------------- ChunkId ----------------
  opaque type ChunkId = String
  object ChunkId:
    extension (id: ChunkId) def value: String                    = id
    def parse(s: String): Either[List[ValidationError], ChunkId] = hashed("chk", s, "chunkId")

    /** Chunk or profile ID. `ordinal` only when an entity has several documents of one type. */
    def of(
        entityId: String,
        sourceVersion: String,
        docType: String,
        ordinal: Option[Int],
        text: String
    ): ChunkId =
      "chk:" + Hashing.digestParts(
        Seq(
          "scholarchain-chunk-v1",
          entityId,
          sourceVersion,
          docType,
          ordinal.fold("")(_.toString),
          Hashing.sha256Hex(text)
        )
      )
    given ReadWriter[ChunkId] = rw(parse, identity)

  // ---------------- GraphEdgeId ----------------
  opaque type GraphEdgeId = String
  object GraphEdgeId:
    extension (id: GraphEdgeId) def value: String                    = id
    def parse(s: String): Either[List[ValidationError], GraphEdgeId] =
      hashed("gre", s, "graphEdgeId")

    def of(
        edgeType: String,
        from: String,
        to: String,
        directed: Boolean,
        policyVersion: String,
        evidenceIds: Seq[String]
    ): Either[List[ValidationError], GraphEdgeId] =
      val c    = IdOrder.compare(from, to)
      val errs = Validation.token("from", from) ++ Validation.token("to", to) ++
        Validation.nonBlank("edgeType", edgeType) ++ Validation.nonBlank(
          "policyVersion",
          policyVersion
        ) ++
        (if c == 0 then List(ValidationError("edge", ValidationCode.SelfPair, "self edge"))
         else Nil) ++
        (if !directed && c > 0 then
           List(
             ValidationError(
               "edge",
               ValidationCode.NonCanonicalPair,
               "undirected edge needs from < to"
             )
           )
         else Nil)
      if errs.nonEmpty then Left(errs)
      else
        val ev = evidenceIds.distinct.sorted(using IdOrder)
        Right(
          "gre:" + Hashing.digestParts(
            Seq(
              "scholarchain-graph-edge-v1",
              edgeType,
              if directed then "d" else "u",
              from,
              to,
              policyVersion,
              ev.size.toString
            ) ++ ev
          )
        )
    given ReadWriter[GraphEdgeId] = rw(parse, identity)

  // ---------------- RunId ----------------
  opaque type RunId = String
  object RunId:
    extension (id: RunId) def value: String                    = id
    def parse(s: String): Either[List[ValidationError], RunId] = hashed("run", s, "runId")

    def compute(runNonce: String, jobName: String, p: Provenance): RunId =
      val params =
        p.parameters.values.toSeq.sortBy(_._1)(using IdOrder).flatMap((k, v) => Seq(k, v))
      "run:" + Hashing.digestParts(
        Seq(
          "scholarchain-run-v1",
          runNonce,
          jobName,
          p.codeVersion,
          p.datasetId,
          p.datasetVersion,
          p.outputLocation
        ) ++ params
      )
    given ReadWriter[RunId] = rw(parse, identity)

    /** File-system safe form `run-<64 hex>` (a colon is illegal in Windows file names and Hadoop
      * Paths). Inverse of [[parsePathSegment]].
      */
    extension (id: RunId) def pathSegment: String = "run-" + id.drop(4)

    def parsePathSegment(s: String): Either[List[ValidationError], RunId] =
      if s != null && s.startsWith("run-") then parse("run:" + s.drop(4))
      else bad("runId", s"expected run-<64 lower-case hex>, got $s")

  // ---------------- MentionRef ----------------
  /** Reference to one author mention: the work and the author position within it. */
  opaque type MentionRef = String
  object MentionRef:
    extension (id: MentionRef)
      def value: String  = id
      def workId: WorkId = id.substring(5, id.lastIndexOf('#'))
      def position: Int  = id.substring(id.lastIndexOf('#') + 1).toInt

    def parse(s: String): Either[List[ValidationError], MentionRef] =
      if s == null || !s.startsWith("mref:") then bad("mentionRef", s"malformed mention ref: $s")
      else
        val h = s.lastIndexOf('#')
        if h < 6 || !s.substring(h + 1).matches("0|[1-9][0-9]{0,8}") then
          bad("mentionRef", s"expected mref:<workId>#<position>, got $s")
        else
          val errs = WorkId.parse(s.substring(5, h)).left.getOrElse(Nil) ++
            Validation.token("mentionRef", s)
          if errs.isEmpty then Right(s) else Left(errs)

    def of(workId: WorkId, position: Int): Either[List[ValidationError], MentionRef] =
      if position < 0 then
        Left(
          List(ValidationError("position", ValidationCode.InvalidValue, s"must be >= 0: $position"))
        )
      else parse(s"mref:$workId#$position")

    given ReadWriter[MentionRef] = rw(parse, identity)
    given Ordering[MentionRef]   = IdOrder
