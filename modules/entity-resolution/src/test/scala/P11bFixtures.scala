package scholarchain.er.testkit

import scholarchain.core.*
import scholarchain.er.cluster.ClusterOut
import scholarchain.er.policy.*
import scholarchain.er.testkit.TestKit.*

/** Phase 11b fixtures, built from the failing inputs in the Phase 11 part B review (ER-1, ER-2).
  * All records are made up.
  */
object P11bFixtures:
  def canon(a: String, b: String): (String, String) =
    if IdOrder.compare(a, b) <= 0 then (a, b) else (b, a)

  def hand(
      a: String,
      b: String,
      o: ResolutionOutcome,
      score: Double,
      reason: String
  ): Draft =
    val (l, r) = canon(a, b)
    Draft(
      EntityKind.Mention,
      l,
      r,
      o,
      ResolutionPath.Probabilistic,
      Some(score),
      List(reason),
      Nil
    )

  // ---------------------------------------------------------------- ER-1
  // Two DOI groups. In each, a dblp "J. Smith" is aligned with a crossref full name: John in P1,
  // Jane in P2. The two "J. Smith" mentions are accepted on score. John-Jane is never a pair.
  val P1 = "work:dblp:conf/z/P1"
  val Q1 = "work:doi:10.9/p1"
  val P2 = "work:dblp:conf/z/P2"
  val Q2 = "work:doi:10.9/p2"

  val JSmith1 = ref(P1, 0)
  val John    = ref(Q1, 0)
  val JSmith2 = ref(P2, 0)
  val Jane    = ref(Q2, 0)

  def er1Data: ErData =
    data(
      extraWorks = List(
        work(P1, "Graph Kernels", 2019, Some("10.9/p1")),
        work(Q1, "Graph Kernels", 2019, Some("10.9/p1"), SourceType.Crossref),
        work(P2, "Graph Kernels Again", 2019, Some("10.9/p2")),
        work(Q2, "Graph Kernels Again", 2019, Some("10.9/p2"), SourceType.Crossref)
      ),
      extraMentions = List(
        mention(P1, 0, "J. Smith"),
        mention(Q1, 0, "John Smith", src = SourceType.Crossref),
        mention(P2, 0, "J. Smith"),
        mention(Q2, 0, "Jane Smith", src = SourceType.Crossref)
      ),
      extraGroups = List(
        group(IdScheme.Doi, "10.9/p1", List(P1, Q1)),
        group(IdScheme.Doi, "10.9/p2", List(P2, Q2))
      )
    )

  /** The aligned pairs are decided by the real policy; the J. Smith pair is accepted on score. */
  def er1Drafts(d: ErData): List[Draft] = List(
    decide(d, JSmith1, John),
    decide(d, JSmith2, Jane),
    hand(JSmith1, JSmith2, ResolutionOutcome.Accepted, 0.90, "score_at_or_above_accept")
  )

  // ---------------------------------------------------------------- ER-2
  // m1 and m2 share ORCID X (accepted, exact_id orcid_equal); m2-m3 accepted on score; m1-m3
  // rejected on score.
  val M1 = ref(A, 0) // "Jane Smith", ORCID X
  val M2 = ref(B, 0) // "Smith, Jane", ORCID X
  val M3 = ref(E, 0) // "Jane Smith", no ORCID

  def er2Data: ErData = data(orcids = Map((A, 0) -> OrcidX, (B, 0) -> OrcidX))

  def er2Drafts(d: ErData): List[Draft] = List(
    decide(d, M1, M2),
    hand(M2, M3, ResolutionOutcome.Accepted, 0.90, "score_at_or_above_accept"),
    hand(M1, M3, ResolutionOutcome.Rejected, 0.30, "score_below_review")
  )

  /** Cluster of `m` in `cl`. */
  def clusterOf(cl: List[ClusterOut], m: String): ClusterOut =
    cl.find(_.members.contains(m)).getOrElse(throw new NoSuchElementException(m))
