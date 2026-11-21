package scholarchain.er.features

import scholarchain.core.*
import scholarchain.core.Ids.*
import scholarchain.er.ids.ExactIds
import scholarchain.er.norm.*

/** Label of the ER-internal feature definitions (not the wire `MatchFeatures` v1). */
object FeatureVersion:
  val Current = "er-features-v1"

/** Fixed per-source reliability constants. NOT tuned, NOT in the score; recorded as evidence only.
  * ORCID records are curated by the person, dblp by editors, Crossref by publishers, OpenAlex by
  * automatic disambiguation.
  */
object SourceReliability:
  def of(s: SourceType): Double = s match
    case SourceType.Orcid    => 0.95
    case SourceType.Dblp     => 0.90
    case SourceType.Crossref => 0.80
    case SourceType.OpenAlex => 0.70

/** Everything the matcher needs about one author mention, built from core records only. */
final case class MentionView(
    ref: String,
    workId: String,
    position: Int,
    source: SourceType,
    name: ParsedName,
    orcid: Option[String],
    affiliationTokens: Set[String],
    year: Int,
    venueId: Option[String],
    titleTokens: Set[String],
    coauthorSurnames: Set[String]
)

/** ER-internal pair features. `citation neighbourhood` evidence is NOT AVAILABLE (work_cites is
  * deferred in Phase 4) and is therefore not a feature.
  */
final case class PairFeatures(
    nameSimilarity: Double,
    nameCompatible: Boolean,
    givenCompatible: Boolean,
    fullNameEqual: Boolean,
    sharedCoauthors: Int,
    coauthorJaccard: Double,
    titleJaccard: Double,
    yearDelta: Int,
    venueApplicable: Boolean,
    sameVenue: Boolean,
    affiliationJaccard: Option[Double],
    orcidRelation: OrcidRelation,
    samePosition: Boolean,
    sameWork: Boolean,
    sameSource: Boolean,
    homonymDiffer: Boolean,
    sourceReliability: Double
)

object Features:
  /** `venue:<namespace>` prefix of a venue id; venue compatibility is defined only inside one. */
  def venueNamespace(v: String): String = v.split(':').take(2).mkString(":")

  def view(
      m: AuthorMention,
      work: WorkRecord,
      authors: Seq[AuthorMention]
  ): MentionView =
    val ref = MentionRef.of(m.workId, m.position).toOption.get.value
    MentionView(
      ref = ref,
      workId = m.workId.value,
      position = m.position,
      source = m.source,
      name = Norm.parseName(m.rawName),
      orcid = m.sourceOrcid.flatMap(ExactIds.orcid),
      affiliationTokens = m.affiliationRaw.map(Norm.textTokens).getOrElse(Set.empty),
      year = work.year,
      venueId = work.venueId,
      titleTokens = Norm.titleTokens(work.title),
      coauthorSurnames = authors
        .filter(_.position != m.position)
        .map(a => Norm.parseName(a.rawName).surname)
        .filter(_.nonEmpty)
        .toSet
    )

  def pair(a: MentionView, b: MentionView): PairFeatures =
    val rel = (a.orcid, b.orcid) match
      case (Some(x), Some(y)) =>
        if x == y then OrcidRelation.BothEqual else OrcidRelation.BothDiffer
      case (None, None) => OrcidRelation.BothMissing
      case _            => OrcidRelation.OneMissing
    val venueApp = (a.venueId, b.venueId) match
      case (Some(x), Some(y)) => venueNamespace(x) == venueNamespace(y)
      case _                  => false
    val shared = a.coauthorSurnames.intersect(b.coauthorSurnames).size
    PairFeatures(
      nameSimilarity = Norm.jaroWinkler(a.name.full, b.name.full),
      nameCompatible = Norm.nameCompatible(a.name, b.name),
      givenCompatible = Norm.givenCompatible(a.name.givenNames, b.name.givenNames),
      fullNameEqual = a.name.full == b.name.full && a.name.hasFullGiven,
      sharedCoauthors = shared,
      coauthorJaccard = Norm.jaccard(a.coauthorSurnames, b.coauthorSurnames),
      titleJaccard = Norm.jaccard(a.titleTokens, b.titleTokens),
      yearDelta = math.abs(a.year - b.year),
      venueApplicable = venueApp,
      sameVenue = venueApp && a.venueId == b.venueId,
      affiliationJaccard =
        if a.affiliationTokens.isEmpty || b.affiliationTokens.isEmpty then None
        else Some(Norm.jaccard(a.affiliationTokens, b.affiliationTokens)),
      orcidRelation = rel,
      samePosition = a.position == b.position,
      sameWork = a.workId == b.workId,
      sameSource = a.source == b.source,
      homonymDiffer = (a.name.homonym, b.name.homonym) match
        case (Some(x), Some(y)) => x != y
        case _                  => false,
      sourceReliability = math.min(SourceReliability.of(a.source), SourceReliability.of(b.source))
    )

/** Scoring: `sum(w_i * s_i) / sum(w_i)` over the applicable features, weights from [[ErSettings]].
  */
object Scorer:
  private def clamp(d: Double) = math.max(0.0, math.min(1.0, d))

  def mention(f: PairFeatures, s: ErSettings): Double =
    val w                          = s.mention
    var num                        = 0.0
    var den                        = 0.0
    def add(wt: Double, v: Double) =
      num += wt * clamp(v)
      den += wt
    add(w.nameSimilarity, f.nameSimilarity)
    add(w.fullNameEqual, if f.fullNameEqual then 1.0 else 0.0)
    add(
      w.sharedCoauthors,
      math.min(f.sharedCoauthors, s.sharedCoauthorSaturation).toDouble / s.sharedCoauthorSaturation
    )
    add(w.coauthorJaccard, f.coauthorJaccard)
    add(w.titleTokenJaccard, f.titleJaccard)
    add(w.yearProximity, 1.0 - f.yearDelta.toDouble / s.yearDecayYears)
    if f.venueApplicable then add(w.sameVenue, if f.sameVenue then 1.0 else 0.0)
    f.affiliationJaccard.foreach(add(w.affiliationJaccard, _))
    if den <= 0.0 then 0.0 else clamp(num / den)

  /** Inputs of the work score. `firstAuthorEqual` and `authorOverlap` are `None` when a side has no
    * authors, and their weights are then renormalised away.
    */
  final case class WorkFeatures(
      titleJaccard: Double,
      yearDelta: Int,
      firstAuthorEqual: Option[Boolean],
      authorOverlap: Option[Double]
  )

  def work(f: WorkFeatures, s: ErSettings): Double =
    val w                          = s.work
    var num                        = 0.0
    var den                        = 0.0
    def add(wt: Double, v: Double) =
      num += wt * clamp(v)
      den += wt
    add(w.weightTitle, f.titleJaccard)
    add(w.weightYear, if f.yearDelta == 0 then 1.0 else if f.yearDelta == 1 then 0.5 else 0.0)
    f.firstAuthorEqual.foreach(e => add(w.weightFirstAuthor, if e then 1.0 else 0.0))
    f.authorOverlap.foreach(add(w.weightAuthorOverlap, _))
    if den <= 0.0 then 0.0 else clamp(num / den)
