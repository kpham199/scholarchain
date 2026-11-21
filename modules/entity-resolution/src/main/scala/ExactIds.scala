package scholarchain.er.ids

import java.util.Locale
import scholarchain.core.*

/** Exact identifier rules. Thin wrappers over core [[ExternalIds]] plus the repository-URL rule,
  * which core does not have. Every function returns the normalized value or `None`.
  */
object ExactIds:
  def doi(raw: String): Option[String]          = ExternalIds.normalize(IdScheme.Doi, raw)
  def arxiv(raw: String): Option[String]        = ExternalIds.normalize(IdScheme.Arxiv, raw)
  def orcid(raw: String): Option[String]        = ExternalIds.normalize(IdScheme.Orcid, raw)
  def openAlexWork(raw: String): Option[String] = ExternalIds.normalize(IdScheme.OpenAlexWork, raw)
  def openAlexAuthor(raw: String): Option[String] =
    ExternalIds.normalize(IdScheme.OpenAlexAuthor, raw)
  def semanticScholar(raw: String): Option[String] =
    ExternalIds.normalize(IdScheme.SemanticScholar, raw)
  def repositoryUrl(raw: String): Option[String] = RepositoryUrl.normalize(raw)

  /** Schemes whose equal value on two works makes them the same work (exact-ID path). */
  val WorkSchemes: Set[IdScheme] =
    Set(IdScheme.Doi, IdScheme.Arxiv, IdScheme.OpenAlexWork, IdScheme.SemanticScholar)

/** Repository URL normal form `host/owner/repo`, lower-case. Accepted hosts: github.com,
  * gitlab.com, bitbucket.org, codeberg.org, huggingface.co. The scheme, `www.`, user info, a `.git`
  * suffix, a trailing slash, query, fragment and anything below `owner/repo` (such as `/tree/main`)
  * are dropped. `git@host:owner/repo` and `git://` forms are accepted. Anything else is `None`.
  */
object RepositoryUrl:
  private val Hosts =
    Set("github.com", "gitlab.com", "bitbucket.org", "codeberg.org", "huggingface.co")
  private val Seg = "[a-z0-9][a-z0-9._-]*"

  def normalize(raw: String): Option[String] =
    if raw == null then None
    else
      val s0 = raw.trim.toLowerCase(Locale.ROOT)
      val s1 =
        if s0.matches("^[a-z0-9._-]+@[a-z0-9.-]+:.+") then
          s0.replaceFirst("^[a-z0-9._-]+@", "").replaceFirst(":", "/")
        else s0.replaceFirst("^(https?|git|ssh)://", "").replaceFirst("^[^/@]+@", "")
      val s2    = s1.replaceFirst("^www\\.", "").takeWhile(c => c != '?' && c != '#')
      val parts = s2.split('/').toList.filter(_.nonEmpty)
      parts match
        case host :: owner :: repo :: _ if Hosts(host) =>
          val r = repo.stripSuffix(".git")
          if owner.matches(Seg) && r.matches(Seg) then Some(s"$host/$owner/$r") else None
        case _ => None
