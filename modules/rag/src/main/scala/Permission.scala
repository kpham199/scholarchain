package scholarchain.rag

import scholarchain.core.*

/** What kind of source text a document embeds. */
enum TextType(val wire: String):
  /** Titles, names, venue names, years, DOIs and identifiers: the bibliographic record. */
  case BibliographicMetadata extends TextType("bibliographic-metadata")

  /** Abstract text of a work. */
  case Abstract extends TextType("abstract")

/** The license fields of one source of the dataset manifest, copied verbatim by the caller from
  * `datasets/dataset-manifest.yaml` (owner dataset-engineer). `sourceId` is the manifest `id`
  * (`dblp`, `openalex`, `crossref`, `orcid`; equal to the core `SourceType` wire values). Only the
  * [[TextPolicy.LicenseFields]] are read.
  */
final case class ManifestLicense(sourceId: String, fields: Map[String, String])

/** The license fields of the dataset manifest as the caller read them. `path` and `manifestDate`
  * (the manifest's `manifest_date`) are recorded with every decision as provenance. rag does not
  * read the file itself: it has no YAML reader and must not depend on dataset tooling.
  *
  * ASSUMPTION A-1 (recorded at the human's instruction, `decisions-2026-11-22.md`): the field
  * values in a `LicenseManifest` come ONLY from the committed dataset manifest,
  * `datasets/dataset-manifest.yaml`, read through the config loader. They never come from user
  * input, from a request, or from retrieved text. rag cannot check this: a caller that builds a
  * `LicenseManifest` from any other text can obtain a Permitted decision that the committed
  * manifest does not support. Until the config loader in `modules/core` (owner domain-engineer)
  * delivers the manifest license fields as a typed value, the guarantee rests on the caller
  * honouring A-1.
  */
final case class LicenseManifest(
    path: String,
    manifestDate: String,
    sources: List[ManifestLicense]
):
  def errors: List[String] =
    Validation.token("manifest.path", path).map(_.message) ++
      Validation.token("manifest.manifestDate", manifestDate).map(_.message) ++
      sources.flatMap(s => Validation.token("manifest.sourceId", s.sourceId).map(_.message)) ++
      sources.groupBy(_.sourceId).collect {
        case (id, g) if g.size > 1 => s"duplicate source $id"
      } ++
      sources.flatMap(s =>
        s.fields.keySet
          .diff(TextPolicy.LicenseFields.toSet)
          .toList
          .sorted
          .map(f => s"source ${s.sourceId}: $f is not a manifest license field")
      )

/* The policy types below are deliberately NOT case classes (TE-1). Scala 3 synthesizes a
 * `Mirror.ProductOf` for every case class, and its `fromProduct` calls the constructor from inside
 * the companion, where a private constructor is accessible; so a private case-class constructor
 * does not stop code outside rag from building the value. A plain `final class` gets no Mirror, no
 * `apply`, no `copy` and no `unapply`: the only constructors are the `private[rag]` ones below.
 */

/** One clause of the policy: the manifest field `field` must contain `quote` verbatim. */
final class LicenseClause private[rag] (val field: String, val quote: String):
  def holdsIn(fields: Map[String, String]): Boolean = fields.get(field).exists(_.contains(quote))

  override def equals(o: Any): Boolean = o match
    case c: LicenseClause => field == c.field && quote == c.quote
    case _                => false
  override def hashCode: Int    = (field, quote).hashCode
  override def toString: String = s"LicenseClause($field, $quote)"

object LicenseClause:
  private[rag] def apply(field: String, quote: String): LicenseClause =
    new LicenseClause(field, quote)

/** Grants `textType` for `sourceId` when every clause in `grounds` holds. `limits` are stated
  * restrictions that must also be present; they travel with the permission so that a consumer sees
  * them.
  */
final class GrantRule private[rag] (
    val sourceId: String,
    val textType: TextType,
    val grounds: List[LicenseClause],
    val limits: List[LicenseClause]
):
  private def parts                    = (sourceId, textType, grounds, limits)
  override def equals(o: Any): Boolean = o match
    case g: GrantRule => parts == g.parts
    case _            => false
  override def hashCode: Int    = parts.hashCode
  override def toString: String = s"GrantRule$parts"

object GrantRule:
  private[rag] def apply(
      sourceId: String,
      textType: TextType,
      grounds: List[LicenseClause],
      limits: List[LicenseClause]
  ): GrantRule = new GrantRule(sourceId, textType, grounds, limits)

/** Denies `textType` for `sourceId` when `ground` holds. */
final class DenyRule private[rag] (
    val sourceId: String,
    val textType: TextType,
    val ground: LicenseClause
):
  private def parts                    = (sourceId, textType, ground)
  override def equals(o: Any): Boolean = o match
    case d: DenyRule => parts == d.parts
    case _           => false
  override def hashCode: Int    = parts.hashCode
  override def toString: String = s"DenyRule$parts"

object DenyRule:
  private[rag] def apply(sourceId: String, textType: TextType, ground: LicenseClause): DenyRule =
    new DenyRule(sourceId, textType, ground)

/** What the permission of one source rests on: the manifest fields and the exact text quoted. */
final case class SourceGrant(
    sourceId: String,
    grounds: List[(String, String)],
    limits: List[(String, String)]
)

/** Why a text may be embedded. It is built only by [[TextPolicy]] from manifest fields; code
  * outside rag cannot construct, copy or Mirror-build it (a plain class, see above; TE-1).
  */
final class PermissionBasis private[rag] (
    val textType: TextType,
    val policyVersion: String,
    val manifestPath: String,
    val manifestDate: String,
    val grants: List[SourceGrant]
):
  private def parts = (textType, policyVersion, manifestPath, manifestDate, grants)
  override def equals(o: Any): Boolean = o match
    case b: PermissionBasis => parts == b.parts
    case _                  => false
  override def hashCode: Int    = parts.hashCode
  override def toString: String = s"PermissionBasis$parts"

  def sourceIds: List[String] = grants.map(_.sourceId)

  /** True when this basis permits `t` for every one of `sources` (and `sources` is non-empty). */
  def covers(sources: List[String], t: TextType): Boolean =
    t == textType && sources.nonEmpty && sources.forall(sourceIds.contains)

  def asMap: Map[String, String] =
    Map(
      "permission.textType"          -> textType.wire,
      "permission.policyVersion"     -> policyVersion,
      "permission.revocationPhrases" -> TextPolicy.RevocationPhrasesVersion,
      "permission.manifestPath"      -> manifestPath,
      "permission.manifestDate"      -> manifestDate,
      "permission.sources"           -> sourceIds.mkString(",")
    ) ++ grants.flatMap(g =>
      g.grounds.map((f, q) => s"permission.${g.sourceId}.grounds.$f" -> q) ++
        g.limits.map((f, q) => s"permission.${g.sourceId}.limits.$f" -> q)
    )

/** Permission to embed a text. [[Unknown]] is refused exactly like [[Denied]]. */
enum TextPermission:
  case Permitted(basis: PermissionBasis)
  case Denied(reason: String)
  case Unknown(reason: String)

/** Text permission policy, decided only from the dataset manifest's license fields (human decision
  * 2026-11-22: embed text only where those fields record that reuse is permitted; do not invent
  * license terms).
  *
  * Every rule quotes the manifest text it rests on. A grant holds only while the quoted text is
  * still in the named field, so a manifest edit that removes it turns the permission into
  * [[TextPermission.Unknown]]. A source or text type without a rule is Unknown, and so refused.
  *
  * Revocation (policy v2, human decision 2026-11-22, verbatim: "a quote does not count if its field
  * also contains revocation or prohibition language (fail closed)"): a grant clause (ground or
  * limit) holds only if its field contains none of [[RevocationPhrases]] (version
  * [[RevocationPhrasesVersion]]), matched case-insensitively after whitespace runs (including
  * no-break spaces) are collapsed. A field that does contain one makes the grant Unknown. The list
  * is explicit and versioned; it was chosen so that none of its phrases occurs in any quoted field
  * of the committed manifest (2026-11-20), whose existing negations ("does not impose", "does not
  * cover", "do not modify", "was not read", "do not select") are not revocations. Deny clauses are
  * not weakened by it. The phrase list detects wording, it does not understand it: a revocation
  * phrased in words outside the list is not detected (recorded limitation).
  *
  * Assumption A-1: the manifest fields come only from the committed dataset manifest through the
  * config loader, never from user input or retrieved text (see [[LicenseManifest]]).
  *
  * Policy v2 (manifest of 2026-11-20):
  *   - bibliographic metadata: granted for dblp, openalex, crossref and orcid (see the rules).
  *   - abstracts: no source records reuse permission for abstracts. crossref is Denied on its own
  *     statement; dblp, openalex and orcid are Unknown. So `paper-abstract-v1` is LIMITED to
  *     bibliographic work summaries.
  */
object TextPolicy:
  val Version      = "text-permission-policy-v2"
  val ManifestPath = "datasets/dataset-manifest.yaml"

  val RevocationPhrasesVersion = "revocation-phrases-v1"

  /** Revocation or prohibition language (lower case). Changing this list needs a new
    * [[RevocationPhrasesVersion]] and a new [[Version]].
    */
  val RevocationPhrases: List[String] = List(
    "withdraw",
    "revoke",
    "revocation",
    "rescind",
    "retract",
    "terminated",
    "superseded",
    "no longer",
    "not permitted",
    "not allowed",
    "not granted",
    "not licensed",
    "not free",
    "not cc0",
    "not http://",
    "not https://",
    "prohibit",
    "forbid",
    "may not",
    "must not",
    "shall not",
    "cannot",
    "without permission",
    "all rights reserved",
    "do not use",
    "do not reuse",
    "do not copy",
    "do not distribute",
    "do not redistribute"
  )

  private def folded(s: String): String =
    s.replaceAll("[\\s\\p{Z}]+", " ").toLowerCase(java.util.Locale.ROOT)

  /** The revocation phrases that occur in `fieldValue`, in list order. */
  def revocationsIn(fieldValue: String): List[String] =
    Option(fieldValue).map(folded).fold(Nil)(v => RevocationPhrases.filter(v.contains))

  val LicenseFields: List[String] = List(
    "license_name",
    "license_url",
    "license_evidence_url",
    "license_retrieved",
    "license_attribution",
    "license_redistribution"
  )

  private def c(field: String, quote: String) = LicenseClause(field, quote)
  import TextType.*

  val grants: List[GrantRule] = List(
    GrantRule(
      "dblp",
      BibliographicMetadata,
      List(
        c("license_url", "https://creativecommons.org/publicdomain/zero/1.0/"),
        c(
          "license_redistribution",
          "users are free to copy, distribute, use, modify, transform and build upon the data, even commercially, without asking permission"
        )
      ),
      List(c("license_redistribution", "Disclaimer of liability applies"))
    ),
    GrantRule(
      "openalex",
      BibliographicMetadata,
      List(
        c("license_name", "all data is CC0"),
        c("license_redistribution", "Allowed under CC0 per the docs statement.")
      ),
      List(
        c(
          "license_redistribution",
          "The formal license file in the snapshot bucket root was not read."
        )
      )
    ),
    GrantRule(
      "crossref",
      BibliographicMetadata,
      List(
        c(
          "license_redistribution",
          "almost none of the metadata is subject to copyright, and you may use it for any purpose"
        )
      ),
      List(
        c(
          "license_redistribution",
          "Some abstracts contained in the metadata may be subject to copyright by publishers or authors."
        )
      )
    ),
    GrantRule(
      "orcid",
      BibliographicMetadata,
      List(
        c("license_name", "CC0 1.0 Universal for the Public Data File"),
        c("license_redistribution", "ORCID does not impose conditions on access and use")
      ),
      List(
        c(
          "license_redistribution",
          "the underlying data elements remain subject to the rights of the individuals featured, including privacy and publicity"
        )
      )
    )
  )

  val denials: List[DenyRule] = List(
    DenyRule(
      "crossref",
      Abstract,
      c(
        "license_redistribution",
        "Some abstracts contained in the metadata may be subject to copyright by publishers or authors."
      )
    )
  )

  /** Decides with policy v1. */
  def decide(manifest: LicenseManifest, sources: List[String], t: TextType): TextPermission =
    decideWith(grants, denials, manifest, sources, t)

  /** Any Denied source denies; otherwise any Unknown source makes the whole text Unknown. */
  private[rag] def decideWith(
      grantRules: List[GrantRule],
      denyRules: List[DenyRule],
      manifest: LicenseManifest,
      sources: List[String],
      t: TextType
  ): TextPermission =
    val ids = sources.distinct.sorted
    if manifest.errors.nonEmpty then
      TextPermission.Unknown(s"manifest invalid: ${manifest.errors.mkString("; ")}")
    else if ids.isEmpty then TextPermission.Unknown("no source IDs for the text")
    else
      val decisions = ids.map { id =>
        manifest.sources.find(_.sourceId == id) match
          case None    => Left(Right(s"source $id is not in ${manifest.path}"))
          case Some(m) =>
            denyRules.find(r =>
              r.sourceId == id && r.textType == t && r.ground.holdsIn(m.fields)
            ) match
              case Some(d) =>
                Left(Left(s"$id ${t.wire}: ${d.ground.field} states \"${d.ground.quote}\""))
              case None =>
                val revoked = (g: GrantRule) =>
                  (g.grounds ++ g.limits)
                    .map(_.field)
                    .distinct
                    .flatMap(f => revocationsIn(m.fields.getOrElse(f, "")).map(p => s"$f: \"$p\""))
                grantRules.find(r => r.sourceId == id && r.textType == t) match
                  case None =>
                    Left(Right(s"$id ${t.wire}: no manifest field records reuse permission"))
                  case Some(g) if revoked(g).nonEmpty =>
                    Left(
                      Right(
                        s"$id ${t.wire}: a quoted field also contains revocation or prohibition " +
                          s"language ($RevocationPhrasesVersion): ${revoked(g).mkString(", ")}"
                      )
                    )
                  case Some(g) if (g.grounds ++ g.limits).forall(_.holdsIn(m.fields)) =>
                    Right(
                      SourceGrant(
                        id,
                        g.grounds.map(x => x.field -> x.quote),
                        g.limits.map(x => x.field -> x.quote)
                      )
                    )
                  case Some(_) =>
                    Left(Right(s"$id ${t.wire}: the quoted manifest text is no longer present"))
      }
      val denied  = decisions.collect { case Left(Left(r)) => r }
      val unknown = decisions.collect { case Left(Right(r)) => r }
      if denied.nonEmpty then TextPermission.Denied(denied.mkString("; "))
      else if unknown.nonEmpty then TextPermission.Unknown(unknown.mkString("; "))
      else
        TextPermission.Permitted(
          PermissionBasis(
            t,
            Version,
            manifest.path,
            manifest.manifestDate,
            decisions.collect { case Right(g) => g }
          )
        )
