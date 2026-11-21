package scholarchain.er.eval

import java.text.Normalizer
import java.util.Locale

// Evidence-only assistant suggestion for the review queue. This file must NOT import the matcher
// (scholarchain.er.norm, .features, .policy, .cluster, .adjudication, .ids, .io, .run): it reads
// only the evidence of the two records and applies simple, readable rules. It is advisory, it is
// never used by evaluation, and it never reads any matcher output.

/** What one side of a pair shows. `workKey` identifies the work (or the set of works that share an
  * exact identifier) the record belongs to.
  */
final case class SideEvidence(
    name: String,
    orcid: Option[String],
    year: Int,
    position: Int,
    workKey: String,
    doi: Option[String],
    title: String,
    coauthorSurnames: Set[String]
)

object Suggestion:
  private def fold(s: String): String =
    Normalizer
      .normalize(Normalizer.normalize(s, Normalizer.Form.NFKC), Normalizer.Form.NFD)
      .replaceAll("[\\p{Cf}\\p{M}]+", "")
      .toLowerCase(Locale.ROOT)
      .replaceAll("[^\\p{L}\\p{N}]+", " ")
      .trim

  private def nameTokens(raw: String): List[String] =
    fold(raw.replaceAll("\\s+[0-9]{4}$", "")).split(' ').filter(_.nonEmpty).toList

  private def titleTokens(t: String): Set[String] =
    fold(t.replaceAll("<[^>]{0,64}>", " ")).split(' ').filter(_.length >= 3).toSet

  private def compatible(a: List[String], b: List[String]): Boolean =
    a.nonEmpty && b.nonEmpty && (a.sorted == b.sorted || (
      a.last == b.last && a.head.take(1) == b.head.take(1) &&
        a.init
          .zip(b.init)
          .forall((x, y) =>
            x == y || (x.length == 1 && y.startsWith(x)) || (y.length == 1 && x.startsWith(y))
          )
    ))

  /** (`same` | `different` | `unsure`, rationale). */
  def researcher(l: SideEvidence, r: SideEvidence): (String, String) =
    val ln     = nameTokens(l.name)
    val rn     = nameTokens(r.name)
    val shared = l.coauthorSurnames.intersect(r.coauthorSurnames)
    (l.orcid, r.orcid) match
      case (Some(a), Some(b)) if a == b && compatible(ln, rn) =>
        ("same", "Both records carry the same ORCID iD and the names are compatible.")
      case (Some(a), Some(b)) if a != b && l.workKey == r.workKey && l.position == r.position =>
        // Different ORCID iDs but the same paper at the same author position: the identifiers
        // disagree with the structural evidence, so the identifiers alone cannot decide.
        (
          "unsure",
          "Same paper and same author position but different ORCID iDs: the identifiers disagree with the structural evidence. Label by independent evidence."
        )
      case (Some(a), Some(b)) if a != b =>
        ("different", "The two records carry different ORCID iDs.")
      case _ =>
        if !compatible(ln, rn) then
          ("different", "The surnames or the given-name initials do not agree.")
        else if l.workKey == r.workKey then
          if l.position == r.position then
            ("same", "Same work (shared identifier), same author position, compatible names.")
          else ("different", "Same work but different author positions: two authors of one paper.")
        else if shared.size >= 2 then
          ("same", s"Compatible names and ${shared.size} shared coauthor surnames.")
        else if shared.size == 1 then
          ("unsure", "Compatible names and exactly one shared coauthor surname: not enough alone.")
        else if ln.sorted == rn.sorted then
          (
            "unsure",
            "Identical name on different papers with no shared coauthor: could be two people."
          )
        else ("unsure", "Compatible but not identical names and no shared coauthor.")

  def work(l: SideEvidence, r: SideEvidence): (String, String) =
    val tl = titleTokens(l.title)
    val tr = titleTokens(r.title)
    val u  = tl.union(tr).size
    val j  = if u == 0 then 0.0 else tl.intersect(tr).size.toDouble / u
    (l.doi, r.doi) match
      case (Some(a), Some(b)) if a == b => ("same", "Both records carry the same DOI.")
      case (Some(_), Some(_))           =>
        if fold(l.title) == fold(r.title) && l.year == r.year then
          (
            "unsure",
            "Identical title and year but different DOIs: could be a preprint, a version or a duplicate."
          )
        else ("different", "Different DOIs and different titles.")
      case _ =>
        if fold(l.title) == fold(r.title) && l.year == r.year then
          ("same", "Identical title and year.")
        else if j < 0.3 then ("different", "The titles share few words.")
        else ("unsure", f"Similar titles (word overlap $j%.2f) but no shared identifier.")
