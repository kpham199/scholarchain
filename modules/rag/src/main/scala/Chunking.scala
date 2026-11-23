package scholarchain.rag

import scholarchain.core.*
import scholarchain.core.Ids.*

/** A longer source text (for example an abstract) of one work. `sourceId` is the dataset-manifest
  * source the text comes from; `permission` must come from [[TextPolicy.decide]] for that source
  * and `textType`. `input` is the run that extracted the text.
  */
final case class SourceText(
    workId: String,
    sourceId: String,
    sourceVersion: String,
    textType: TextType,
    text: String,
    permission: TextPermission,
    input: InputRun
)

/** Chunking parameters, all in Unicode code points. No config key exists for them yet (routed to
  * domain-engineer), so the caller passes them explicitly and every chunk records them. Chunk text
  * is never vector metadata (it lives in S3 like every other text), so the S3 Vectors metadata
  * bounds do not bound `maxChars`; the embedding model's input limit does, and it is not known for
  * any model yet.
  */
final case class ChunkPolicy(version: String, maxChars: Int, overlapChars: Int):
  def errors: List[String] =
    Validation.token("policy.version", version).map(_.message) ++
      List(
        // '@' joins the text type and the policy version in the chunk ID (F8)
        Option.when(Option(version).exists(_.contains(Chunker.Join)))(
          s"policy.version must not contain '${Chunker.Join}'"
        ),
        Option.when(maxChars < 1)("maxChars must be >= 1"),
        Option.when(overlapChars < 0)("overlapChars must be >= 0"),
        Option.when(overlapChars >= maxChars)("overlapChars must be < maxChars")
      ).flatten

  def asMap: Map[String, String] = Map(
    "chunk.policyVersion" -> version,
    "chunk.maxChars"      -> maxChars.toString,
    "chunk.overlapChars"  -> overlapChars.toString,
    "chunk.normalization" -> Chunker.Normalization
  )

/** Where a chunk came from. Offsets are code points of the normalized text,
  * `[startCodePoint, endCodePoint)`. `permission` is the basis that allowed it to be chunked.
  */
final case class ChunkProvenance(
    workId: String,
    sourceId: String,
    sourceVersion: String,
    textType: TextType,
    ordinal: Int,
    startCodePoint: Int,
    endCodePoint: Int,
    sourceTextSha256: String,
    permission: PermissionBasis,
    policy: ChunkPolicy,
    input: InputRun
):
  /** Everything except the permission basis, which is carried as a typed value. */
  def asMap: Map[String, String] =
    input.asMap ++ policy.asMap ++ Map(
      "chunk.workId"           -> workId,
      "chunk.sourceId"         -> sourceId,
      "chunk.sourceVersion"    -> sourceVersion,
      "chunk.textType"         -> textType.wire,
      "chunk.ordinal"          -> ordinal.toString,
      "chunk.startCodePoint"   -> startCodePoint.toString,
      "chunk.endCodePoint"     -> endCodePoint.toString,
      "chunk.sourceTextSha256" -> sourceTextSha256
    )

/** A chunk of permitted text. The constructor is private and there is no `apply`, `copy` or Mirror
  * (a plain class, not a case class: Scala 3 synthesizes a `Mirror.ProductOf` for every case class
  * whose `fromProduct` reaches a private constructor; TE-1). The only way to obtain a chunk is
  * [[Chunk.fromSource]] (or [[Chunker.chunk]]), which applies the permission gate (F4).
  */
final class Chunk private (
    val chunkId: String,
    val text: String,
    val provenance: ChunkProvenance
):
  /** The chunk and its work: what a claim built on this chunk cites. */
  def evidenceIds: List[String] = List(chunkId, provenance.workId).sorted(using IdOrder)

  private def parts                    = (chunkId, text, provenance)
  override def equals(o: Any): Boolean = o match
    case c: Chunk => parts == c.parts
    case _        => false
  override def hashCode: Int    = parts.hashCode
  override def toString: String = s"Chunk$parts"

enum ChunkRefusal:
  case PermissionUnknown(workId: String, reason: String)
  case PermissionDenied(workId: String, reason: String)
  case Invalid(errors: List[String])

object Chunk:
  /** The permission gate. Unknown and Denied are refused; a Permitted basis must be for this source
    * and this text type.
    */
  def fromSource(src: SourceText, policy: ChunkPolicy): Either[ChunkRefusal, List[Chunk]] =
    src.permission match
      case TextPermission.Unknown(reason) =>
        Left(ChunkRefusal.PermissionUnknown(src.workId, reason))
      case TextPermission.Denied(reason) =>
        Left(ChunkRefusal.PermissionDenied(src.workId, reason))
      case TextPermission.Permitted(basis) =>
        val errs = policy.errors ++ WorkId.parse(src.workId).left.getOrElse(Nil).map(_.message) ++
          Validation.token("sourceId", src.sourceId).map(_.message) ++
          Validation.token("sourceVersion", src.sourceVersion).map(_.message) ++
          src.input.errors ++
          Option
            .when(!src.input.sourceIds.contains(src.sourceId))(
              s"source ${src.sourceId} is not an input of run ${src.input.runId.value}"
            )
            .toList ++
          Option
            .when(!basis.covers(List(src.sourceId), src.textType))(
              s"permission basis (${basis.textType.wire} for ${basis.sourceIds.mkString(",")}) " +
                s"does not cover ${src.textType.wire} of ${src.sourceId}"
            )
            .toList ++
          Option
            .when(Chunker.isBlank(src.text))("text is blank")
            .toList
        if errs.nonEmpty then Left(ChunkRefusal.Invalid(errs))
        else Right(split(src, basis, policy))

  private def split(src: SourceText, basis: PermissionBasis, policy: ChunkPolicy): List[Chunk] =
    val norm    = Chunker.normalize(src.text)
    val cps     = norm.codePoints().toArray
    val srcSha  = Hashing.sha256Hex(src.text)
    val docType = Chunker.docTypePart(src.textType, policy)
    Chunker.spans(cps, policy.maxChars, policy.overlapChars).zipWithIndex.map { case ((s, e), i) =>
      val text = new String(cps, s, e - s)
      new Chunk(
        ChunkId.of(src.workId, src.sourceVersion, docType, Some(i), text).value,
        text,
        ChunkProvenance(
          src.workId,
          src.sourceId,
          src.sourceVersion,
          src.textType,
          i,
          s,
          e,
          srcSha,
          basis,
          policy,
          src.input
        )
      )
    }

/** Deterministic chunking.
  *
  *   1. Normalize: every whitespace or control character run becomes one space; trim.
  *   2. Cut at most `maxChars` code points; prefer the last space inside the window, otherwise cut
  *      hard (never inside a surrogate pair, because offsets are code points).
  *   3. The next chunk starts `overlapChars` before the cut, moved forward to a word start, and
  *      always after the previous start.
  *
  * Chunk ID = core `ChunkId.of(workId, sourceVersion, textType + "@" + policy version, ordinal,
  * chunk text)`. The text type is a fixed enum wire value and the policy version may not contain
  * `@`, so the joined part is unambiguous (F8).
  */
object Chunker:
  val Normalization = "whitespace-collapse-v1"
  val Join          = "@"

  /** The docType argument of the core ChunkId formula. */
  def docTypePart(t: TextType, policy: ChunkPolicy): String =
    require(
      !t.wire.contains(Join) && !policy.version.contains(Join),
      s"'$Join' is reserved in the chunk docType join"
    )
    s"${t.wire}$Join${policy.version}"

  /** True when `s` is null or has no visible code point: only whitespace, space separators
    * (no-break spaces U+00A0, U+2007, U+202F), control characters or format characters (zero-width
    * space, BOM, soft hyphen, word joiner; Unicode category Cf). Such text is refused as blank
    * (TE-9). It does not change normalization, so chunk text and chunk IDs of other text are
    * unchanged.
    */
  def isBlank(s: String): Boolean =
    s == null || s
      .codePoints()
      .allMatch(cp =>
        Character.isWhitespace(cp) || Character.isSpaceChar(cp) || Character.isISOControl(cp) ||
          Character.getType(cp) == Character.FORMAT
      )

  def normalize(s: String): String =
    s.map(c => if Character.isWhitespace(c) || Character.isISOControl(c) then ' ' else c)
      .trim
      .replaceAll(" +", " ")

  def chunk(src: SourceText, policy: ChunkPolicy): Either[ChunkRefusal, List[Chunk]] =
    Chunk.fromSource(src, policy)

  /** `[start, end)` code-point spans of the chunks of normalized text `cps`. */
  def spans(cps: Array[Int], maxChars: Int, overlapChars: Int): List[(Int, Int)] =
    val n   = cps.length
    val out = List.newBuilder[(Int, Int)]
    var s   = 0
    while s < n do
      val limit = math.min(s + maxChars, n)
      val cut   =
        if limit == n then n
        else
          // last space strictly inside (s, limit]: the chunk ends before it
          var k = limit
          while k > s && cps(k) != ' ' do k -= 1
          if k > s then k else limit
      val e = if cut > s && cps(cut - 1) == ' ' then cut - 1 else cut
      out += ((s, e))
      if cut >= n then s = n
      else
        var next = math.max(cut - overlapChars, s + 1)
        // move to a word start: after a space, or at the cut
        while next < cut && next > 0 && cps(next - 1) != ' ' do next += 1
        while next < n && cps(next) == ' ' do next += 1
        s = next
    out.result()
