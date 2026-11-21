package scholarchain.er.policy

import org.scalatest.funsuite.AnyFunSuite
import scholarchain.core.*
import scholarchain.er.features.*
import scholarchain.er.testkit.TestKit.*

class PolicySpec extends AnyFunSuite:

  private val s = settings

  test("the provisional values file loads and has the approved label and switches") {
    assert(s.adjudication.modelVersion == "none, fake adjudicator only")
    assert(!s.adjudication.enabled)
    assert(s.policyVersion == "v1" && s.adjudication.promptVersion == "adj-prompt-v1")
    assert(s.autoAcceptThreshold == 0.85 && s.reviewThreshold == 0.55)
  }

  // ---------------------------------------------------------------- features

  test("features: position, work, source, venue namespace, affiliation, ORCID relation") {
    val d = data(
      orcids = Map((A, 0) -> OrcidX, (E, 0) -> OrcidX, (D, 0) -> OrcidY),
      extraWorks = Nil
    )
    val a  = d.views(ref(A, 0))
    val e  = d.views(ref(E, 0))
    val dd = d.views(ref(D, 0))
    assert(Features.pair(a, e).orcidRelation == OrcidRelation.BothEqual)
    assert(Features.pair(a, dd).orcidRelation == OrcidRelation.BothDiffer)
    assert(Features.pair(a, d.views(ref(A, 1))).sameWork)
    assert(Features.pair(a, d.views(ref(B, 0))).samePosition)
    assert(!Features.pair(a, d.views(ref(B, 0))).sameSource)
    assert(Features.pair(a, e).sharedCoauthors == 2)
    assert(Features.pair(a, e).titleJaccard == 1.0)
    assert(Features.pair(a, e).sourceReliability == 0.90)
  }

  test("features: venue compatibility applies only inside one venue namespace") {
    val w1 = work("work:dblp:conf/v/V1", "T one", 2020, None, venue = Some("venue:dblp:conf-v"))
    val w2 = work("work:dblp:conf/v/V2", "T two", 2020, None, venue = Some("venue:dblp:conf-v"))
    val w3 =
      work("work:doi:10.9/v3", "T three", 2020, None, SourceType.Crossref, Some("venue:sc:abc"))
    val ms = List(
      mention(w1.workId.value, 0, "A B"),
      mention(w2.workId.value, 0, "A B"),
      mention(w3.workId.value, 0, "A B", src = SourceType.Crossref)
    )
    val d   = scholarchain.er.policy.ErData.build(List(w1, w2, w3), ms, Nil)
    val f12 = Features.pair(d.views(ref(w1.workId.value, 0)), d.views(ref(w2.workId.value, 0)))
    val f13 = Features.pair(d.views(ref(w1.workId.value, 0)), d.views(ref(w3.workId.value, 0)))
    assert(f12.venueApplicable && f12.sameVenue)
    assert(!f13.venueApplicable && !f13.sameVenue)
  }

  test("features: affiliation Jaccard only when both sides have affiliations") {
    val w1 = work("work:dblp:conf/v/V1", "T one", 2020, None)
    val w2 = work("work:dblp:conf/v/V2", "T two", 2020, None)
    val ms = List(
      mention(w1.workId.value, 0, "A B", aff = Some("Carnegie Mellon University")),
      mention(w2.workId.value, 0, "A B", aff = Some("Carnegie Mellon Univ")),
      mention(w2.workId.value, 1, "A B")
    )
    val d       = ErData.build(List(w1, w2), ms, Nil)
    val withAff = Features.pair(d.views(ref(w1.workId.value, 0)), d.views(ref(w2.workId.value, 0)))
    val noAff   = Features.pair(d.views(ref(w1.workId.value, 0)), d.views(ref(w2.workId.value, 1)))
    assert(withAff.affiliationJaccard.exists(j => j > 0.0 && j < 1.0))
    assert(noAff.affiliationJaccard.isEmpty)
  }

  test("scorer: weights renormalise when features are not applicable; result in [0,1]") {
    val f = PairFeatures(
      1.0,
      true,
      true,
      true,
      3,
      1.0,
      1.0,
      0,
      false,
      false,
      None,
      OrcidRelation.BothMissing,
      false,
      false,
      false,
      false,
      0.7
    )
    assert(Scorer.mention(f, s) == 1.0)
    val g = f.copy(
      nameSimilarity = 0.0,
      fullNameEqual = false,
      sharedCoauthors = 0,
      coauthorJaccard = 0.0,
      titleJaccard = 0.0,
      yearDelta = 100
    )
    assert(Scorer.mention(g, s) == 0.0)
    val applicable = f.copy(venueApplicable = true, sameVenue = false)
    assert(Scorer.mention(applicable, s) < 1.0)
    val x = Scorer.mention(f.copy(nameSimilarity = 0.8, sharedCoauthors = 1), s)
    assert(x > 0.0 && x < 1.0)
  }

  // ---------------------------------------------------------------- researcher paths

  test("deterministic path: aligned position and compatible names are accepted without a score") {
    val d = data()
    val r = decide(d, ref(A, 0), ref(B, 0))
    assert(
      r.outcome == ResolutionOutcome.Accepted && r.path == ResolutionPath.DeterministicBibliographic
    )
    assert(r.score.isEmpty && r.reasons == List("aligned_position_name_compatible"))
    assert(
      decide(d, ref(A, 1), ref(C, 1)).outcome == ResolutionOutcome.Accepted
    ) // Bo Chen / B. Chen
  }

  test("same work or same group, different position: rejected (distinct people)") {
    val d    = data()
    val same = decide(d, ref(A, 0), ref(A, 1))
    assert(
      same.outcome == ResolutionOutcome.Rejected && same.reasons == List(
        "same_work_different_position"
      )
    )
    val grp = decide(d, ref(A, 0), ref(B, 1))
    assert(
      grp.outcome == ResolutionOutcome.Rejected && grp.reasons == List(
        "same_group_different_position"
      )
    )
  }

  test("aligned slot with incompatible names is unresolved") {
    val g1 = work("work:dblp:conf/g/G1", "Gee", 2020, Some("10.1/ggg"))
    val g2 = work("work:doi:10.1/ggg", "Gee", 2020, Some("10.1/ggg"), SourceType.Crossref)
    val ms = List(
      mention(g1.workId.value, 0, "Jane Smith"),
      mention(g2.workId.value, 0, "Xu Zhang", src = SourceType.Crossref)
    )
    val gr = group(IdScheme.Doi, "10.1/ggg", List(g1.workId.value, g2.workId.value))
    val d  = data(extraGroups = List(gr), extraWorks = List(g1, g2), extraMentions = ms)
    val r  = decide(d, ref(g1.workId.value, 0), ref(g2.workId.value, 0))
    assert(
      r.outcome == ResolutionOutcome.Unresolved && r.reasons == List("aligned_slot_name_mismatch")
    )
  }

  test("probabilistic path: hard gate, then three decisions from the two thresholds") {
    val d    = data()
    val gate = decide(d, ref(A, 1), ref(D, 1)) // Bo Chen / Zed Quux
    assert(gate.outcome == ResolutionOutcome.Rejected && gate.reasons == List("name_incompatible"))
    val mid = decide(d, ref(A, 0), ref(D, 0)) // identical name, no shared coauthor: score 0.5625
    assert(mid.path == ResolutionPath.Probabilistic)
    assert(math.abs(mid.score.get - 0.5625) < 1e-9)
    assert(
      mid.outcome == ResolutionOutcome.Unresolved && mid.reasons == List("score_in_review_band")
    )
    val hi = decide(d, ref(A, 0), ref(E, 0)) // two shared coauthors
    assert(hi.outcome == ResolutionOutcome.Accepted && hi.score.get >= 0.85)
    // thresholds come only from configuration
    val sc       = mid.score.get
    val accepted = s.copy(autoAcceptThreshold = sc - 0.01, reviewThreshold = 0.1)
    val rejected = s.copy(autoAcceptThreshold = 1.0, reviewThreshold = sc + 0.01)
    assert(decide(d, ref(A, 0), ref(D, 0), accepted).outcome == ResolutionOutcome.Accepted)
    assert(decide(d, ref(A, 0), ref(D, 0), rejected).outcome == ResolutionOutcome.Rejected)
    // boundary: score equal to the accept threshold is accepted, equal to review is unresolved
    assert(
      decide(
        d,
        ref(A, 0),
        ref(D, 0),
        s.copy(autoAcceptThreshold = sc, reviewThreshold = 0.1)
      ).outcome == ResolutionOutcome.Accepted
    )
    assert(
      decide(
        d,
        ref(A, 0),
        ref(D, 0),
        s.copy(autoAcceptThreshold = 1.0, reviewThreshold = sc)
      ).outcome == ResolutionOutcome.Unresolved
    )
  }

  test("dblp homonym suffixes that differ reject the pair") {
    val w1 = work("work:dblp:conf/h/H1", "H one", 2020, None)
    val w2 = work("work:dblp:conf/h/H2", "H two", 2020, None)
    val ms = List(
      mention(w1.workId.value, 0, "Wei Wang 0001"),
      mention(w2.workId.value, 0, "Wei Wang 0002")
    )
    val d = ErData.build(List(w1, w2), ms, Nil)
    val r = decide(d, ref(w1.workId.value, 0), ref(w2.workId.value, 0))
    assert(r.outcome == ResolutionOutcome.Rejected && r.reasons == List("dblp_homonym_differs"))
  }

  // ---------------------------------------------------------------- exact-ID path and conflicts

  test("ORCID equal and names compatible: accepted by the exact-ID path") {
    val d = data(orcids = Map((A, 0) -> OrcidX, (D, 0) -> OrcidX))
    val r = decide(d, ref(A, 0), ref(D, 0))
    assert(r.outcome == ResolutionOutcome.Accepted && r.path == ResolutionPath.ExactId)
    assert(r.evidence == List(s"exactid:orcid:$OrcidX"))
  }

  test("conflict: ORCID equal but names irreconcilable") {
    val d = data(orcids = Map((A, 1) -> OrcidX, (D, 1) -> OrcidX))
    val r = decide(d, ref(A, 1), ref(D, 1))
    assert(
      r.outcome == ResolutionOutcome.Conflict && r.reasons == List("orcid_equal_name_mismatch")
    )
  }

  test("conflict: ORCID equal on two positions of one work") {
    val d = data(orcids = Map((A, 0) -> OrcidX, (A, 1) -> OrcidX))
    val r = decide(d, ref(A, 0), ref(A, 1))
    assert(
      r.outcome == ResolutionOutcome.Conflict && r.reasons == List(
        "orcid_equal_same_work_different_position"
      )
    )
  }

  test("conflict: ORCIDs differ with strong other evidence; plain reject with weak evidence") {
    val aligned = data(orcids = Map((A, 0) -> OrcidX, (B, 0) -> OrcidY))
    val c1      = decide(aligned, ref(A, 0), ref(B, 0))
    assert(
      c1.outcome == ResolutionOutcome.Conflict && c1.reasons == List(
        "orcid_differs_strong_evidence"
      )
    )
    val strongScore = data(orcids = Map((A, 0) -> OrcidX, (E, 0) -> OrcidY))
    assert(decide(strongScore, ref(A, 0), ref(E, 0)).outcome == ResolutionOutcome.Conflict)
    val weak = data(orcids = Map((A, 0) -> OrcidX, (D, 0) -> OrcidY))
    val r    = decide(weak, ref(A, 0), ref(D, 0))
    assert(r.outcome == ResolutionOutcome.Rejected && r.reasons == List("orcid_differs"))
  }

  test("OpenAlex author id: equal ids accept when names agree, conflict when they do not") {
    val gr = group(IdScheme.OpenAlexAuthor, "A123", List(ref(A, 0), ref(D, 0)))
    val ok = data(extraGroups = List(gr))
    val r  = decide(ok, ref(A, 0), ref(D, 0))
    assert(r.outcome == ResolutionOutcome.Accepted && r.reasons == List("openalex_author_equal"))
    val gr2 = group(IdScheme.OpenAlexAuthor, "A124", List(ref(A, 1), ref(D, 1)))
    val bad = data(extraGroups = List(gr2))
    val c   = decide(bad, ref(A, 1), ref(D, 1))
    assert(
      c.outcome == ResolutionOutcome.Conflict && c.reasons == List(
        "openalex_author_name_incompatible"
      )
    )
  }

  test("conflict: an exact-id group flagged conflict is never merged") {
    val flagged = data(extraGroups = Nil).copy(conflictGroups = Set(groupKeyOf(data())))
    val r       = decide(flagged, ref(A, 0), ref(B, 0))
    assert(r.outcome == ResolutionOutcome.Conflict && r.reasons == List("exact_id_group_conflict"))
    val w = WorkPolicy.decide(A, B, flagged, s)
    assert(w.outcome == ResolutionOutcome.Conflict && w.reasons == List("exact_id_group_conflict"))
  }

  private def groupKeyOf(d: ErData): String = d.groupKey(A)

  // ---------------------------------------------------------------- work policy

  test("work: shared DOI is accepted by the exact-ID path") {
    val d = data()
    val w = WorkPolicy.decide(A, B, d, s)
    assert(w.outcome == ResolutionOutcome.Accepted && w.path == ResolutionPath.ExactId)
    assert(w.evidence == List("exactid:doi:10.1/aaa"))
  }

  test("work conflict: DOI group year gap above the configured maximum") {
    val gw = work("work:dblp:conf/q/Q1", "Qq", 2020, Some("10.1/qqq"))
    val gx = work("work:doi:10.1/qqq", "Qq", 2023, Some("10.1/qqq"), SourceType.Crossref)
    val gr = group(IdScheme.Doi, "10.1/qqq", List(gw.workId.value, gx.workId.value))
    val d  = ErData.build(works ++ List(gw, gx), mentions(), groups :+ gr)
    val w  = WorkPolicy.decide(gw.workId.value, gx.workId.value, d, s)
    assert(w.outcome == ResolutionOutcome.Conflict && w.reasons == List("exact_id_group_year_gap"))
  }

  test("work conflict: different DOIs but strong bibliographic agreement; plain reject otherwise") {
    val d = data()
    val c = WorkPolicy.decide(A, E, d, s) // same title, year, first author, different DOI
    assert(
      c.outcome == ResolutionOutcome.Conflict && c.reasons == List(
        "different_dois_strong_bibliographic_agreement"
      )
    )
    val r = WorkPolicy.decide(A, D, d, s)
    assert(r.outcome == ResolutionOutcome.Rejected && r.reasons == List("different_dois"))
  }

  test("work: deterministic bibliographic rule and the probabilistic score without DOIs") {
    val p  = work("work:dblp:conf/z/P1", "On Tests!", 2020, None)
    val q  = work("work:dblp:conf/z/Q1", "On tests", 2020, None)
    val r  = work("work:dblp:conf/z/R1", "Totally different words here", 2020, None)
    val ms = List(
      mention(p.workId.value, 0, "Ann Lee"),
      mention(p.workId.value, 1, "Bob Roe"),
      mention(q.workId.value, 0, "Ann Lee"),
      mention(r.workId.value, 0, "Ann Lee")
    )
    val d = ErData.build(List(p, q, r), ms, Nil)
    val a = WorkPolicy.decide(p.workId.value, q.workId.value, d, s)
    assert(
      a.outcome == ResolutionOutcome.Accepted && a.path == ResolutionPath.DeterministicBibliographic
    )
    val b = WorkPolicy.decide(p.workId.value, r.workId.value, d, s)
    assert(b.path == ResolutionPath.Probabilistic && b.outcome == ResolutionOutcome.Rejected)
    val loose = s.copy(work = s.work.copy(reviewThreshold = 0.1, autoAcceptThreshold = 0.99))
    assert(
      WorkPolicy
        .decide(p.workId.value, r.workId.value, d, loose)
        .outcome == ResolutionOutcome.Unresolved
    )
    val accept = s.copy(work = s.work.copy(reviewThreshold = 0.1, autoAcceptThreshold = 0.2))
    assert(
      WorkPolicy
        .decide(p.workId.value, r.workId.value, d, accept)
        .outcome == ResolutionOutcome.Accepted
    )
  }

  test("candidate generation adds aligned pairs and exact-id pairs and drops unknown mentions") {
    val d  = data(extraGroups = List(group(IdScheme.Orcid, OrcidX, List(ref(A, 0), ref(D, 0)))))
    val ps = Candidates.mentionPairs(List((ref(A, 0), "mref:work:dblp:unknown#0")), d)
    assert(ps.contains((ref(A, 0), ref(D, 0))) || ps.contains((ref(D, 0), ref(A, 0))))
    assert(ps.forall((a, b) => d.views.contains(a) && d.views.contains(b)))
    assert(ps.size == ps.distinct.size)
    assert(Candidates.workPairs(d).nonEmpty)
  }
