package scholarchain.er.cluster

import org.scalatest.funsuite.AnyFunSuite
import scholarchain.core.*
import scholarchain.core.Ids.*
import scholarchain.er.norm.Norm
import scholarchain.er.policy.*
import scholarchain.er.testkit.P11bFixtures.*
import scholarchain.er.testkit.TestKit.*

/** Phase 11b repair round 1: ER-1 and ER-2 (review report B). */
class ClusterRepairSpec extends AnyFunSuite:
  import ResolutionOutcome.*

  /** No accepted decision may contradict the output clusters. */
  private def acceptedAreMerged(cl: List[ClusterOut], ds: List[Draft]): Unit =
    for d <- ds if d.outcome == Accepted do
      assert(clusterOf(cl, d.left) == clusterOf(cl, d.right), s"accepted but not merged: ${d.key}")

  test("ER-1: the fixture's own pairs are accepted by the real policy (precondition)") {
    val d  = er1Data
    val ds = er1Drafts(d)
    assert(ds.forall(_.outcome == Accepted), ds.toString)
    assert(!Norm.nameCompatible(d.views(John).name, d.views(Jane).name))
  }

  test("ER-1: a chain of accepted pairs never merges John Smith and Jane Smith") {
    val d        = er1Data
    val (cl, ds) = Clusters.mentionClusters(d, er1Drafts(d))
    assert(clusterOf(cl, John) != clusterOf(cl, Jane), "John and Jane were merged")
    // the never-paired members get an explicit conflict decision with a reason code
    val jj = ds.find(_.key == canon(John, Jane))
    assert(jj.exists(_.outcome == Conflict), jj.toString)
    assert(jj.exists(_.reasons.contains("transitive_name_incompatible")), jj.toString)
    // no output cluster holds name-incompatible members
    for c <- cl; (a, i) <- c.members.zipWithIndex; b <- c.members.drop(i + 1) do
      assert(Norm.nameCompatible(d.views(a).name, d.views(b).name), s"$a $b in ${c.resolvedId}")
    // conservative resolution: the deterministic aligned slots stay merged, the score link is cut
    assert(clusterOf(cl, John).members == List(JSmith1, John).sorted(using IdOrder))
    assert(clusterOf(cl, Jane).members == List(JSmith2, Jane).sorted(using IdOrder))
    val cut = ds.find(_.key == canon(JSmith1, JSmith2)).get
    assert(cut.outcome == Conflict && cut.reasons.contains("accepted_not_merged_component_split"))
    assert(cut.reasons.contains("original_outcome_accepted"))
    acceptedAreMerged(cl, ds)
  }

  test("ER-1: two mentions of one work at different positions are never merged transitively") {
    val X = "work:dblp:conf/z/X1"
    val d = data(
      extraWorks = List(work(X, "Some Paper", 2020, None)),
      extraMentions = List(mention(X, 0, "J. Smith"), mention(X, 1, "J. Smith"))
    )
    val ds = List(
      hand(ref(X, 0), ref(E, 0), Accepted, 0.9, "score_at_or_above_accept"),
      hand(ref(X, 1), ref(E, 0), Accepted, 0.9, "score_at_or_above_accept")
    )
    val (cl, out) = Clusters.mentionClusters(d, ds)
    assert(clusterOf(cl, ref(X, 0)) != clusterOf(cl, ref(X, 1)))
    val c = out.find(_.key == canon(ref(X, 0), ref(X, 1)))
    assert(
      c.exists(x =>
        x.outcome == Conflict && x.reasons == List("transitive_same_work_different_position")
      )
    )
    acceptedAreMerged(cl, out)
  }

  test("ER-1: different dblp homonym numbers are never merged transitively") {
    val X = "work:dblp:conf/z/X1"
    val Y = "work:dblp:conf/z/Y1"
    val d = data(
      extraWorks = List(work(X, "Some Paper", 2020, None), work(Y, "Other Paper", 2021, None)),
      extraMentions = List(mention(X, 0, "Jane Smith 0001"), mention(Y, 0, "Jane Smith 0002"))
    )
    val ds = List(
      hand(ref(X, 0), ref(E, 0), Accepted, 0.9, "score_at_or_above_accept"),
      hand(ref(Y, 0), ref(E, 0), Accepted, 0.9, "score_at_or_above_accept")
    )
    val (cl, out) = Clusters.mentionClusters(d, ds)
    assert(clusterOf(cl, ref(X, 0)) != clusterOf(cl, ref(Y, 0)))
    assert(
      out.exists(x =>
        x.key == canon(ref(X, 0), ref(Y, 0)) && x.outcome == Conflict &&
          x.reasons == List("transitive_dblp_homonym_differs")
      )
    )
    acceptedAreMerged(cl, out)
  }

  test("ER-2: a split component keeps the exact-ID (ORCID) pair merged and its ORCID id") {
    val d  = er2Data
    val in = er2Drafts(d)
    // precondition: m1-m2 is the exact-ID accept from the real policy
    assert(in.head.outcome == Accepted && in.head.path == ResolutionPath.ExactId)
    assert(in.head.reasons == List("orcid_equal"))
    val (cl, ds) = Clusters.mentionClusters(d, in)
    val c12      = clusterOf(cl, M1)
    assert(c12.members.contains(M2), s"exact-ID pair split: ${cl.filter(_.members.contains(M2))}")
    assert(!c12.members.contains(M3))
    // the ORCID identity is still in the output
    assert(c12.resolvedId == ResearcherId.fromOrcid(OrcidX).toOption.get.value)
    assert(ds.find(_.key == canon(M1, M2)).get.outcome == Accepted)
    // the score-accepted link that was cut is marked, never left as a plain accept
    val m23 = ds.find(_.key == canon(M2, M3)).get
    assert(m23.outcome == Conflict, m23.toString)
    assert(
      m23.reasons == List(
        "score_at_or_above_accept",
        "accepted_not_merged_component_split",
        "original_outcome_accepted"
      )
    )
    val m13 = ds.find(_.key == canon(M1, M3)).get
    assert(m13.outcome == Conflict && m13.reasons.contains("transitive_cannot_link"))
    acceptedAreMerged(cl, ds)
  }
