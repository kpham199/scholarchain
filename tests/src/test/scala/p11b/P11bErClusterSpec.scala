package scholarchain.adversarial.p11b

import org.scalatest.funsuite.AnyFunSuite
import scholarchain.core.*
import scholarchain.er.cluster.*
import scholarchain.er.norm.Norm
import scholarchain.er.policy.*
import scholarchain.adversarial.p11b.P11bEr.*

/** Phase 11b adversarial categories 6 and 9 (test-engineer), cross-module: the REAL ER pipeline
  * (`Resolver.run`) on common-name, ORCID-chain, same-work and large-team inputs, checked against
  * what Spark's canonical tables rely on (see [[P11bEr.contractViolations]]).
  *
  * Threats: ER-1 (a chain of accepted pairs merges two different people, the common-name case),
  * ER-2 (a split component leaves accepted decisions that contradict the clusters and drops the
  * ORCID identity, invisible to Spark's open-pair counters), and the unresolved and conflicting
  * endpoints those outputs hand to Spark's coauthor graph (SP-1 input side).
  *
  * Tests named "[fail-before]" are expected to FAIL on baseline 959f7d6 and pass after the Phase
  * 11b ER repair; tests named "[guard]" are regression guards expected to pass on both. All data is
  * made up; no network, AWS, model or clock.
  */
class P11bErClusterSpec extends AnyFunSuite:
  private def decide(fx: Fx, a: String, b: String): Draft =
    val d = fx.data
    ResearcherPolicy.decide(d.views(a), d.views(b), d, settings)

  private def assertContract(fx: Fx, out: ErOutput): Unit =
    val v = contractViolations(fx, out)
    assert(v.isEmpty, v.mkString("\n") + "\nmulti-member clusters:\n" + pretty(out))

  // ------------------------------------------------------------------ ER-1, two links
  private val smith                  = chain("s", "J. Smith", List("John Smith", "Jane Smith"))
  private val List(jSmith1, jSmith2) = smith.initials: @unchecked
  private val List(john, jane)       = smith.full: @unchecked

  test("[guard] ER-1 precondition: the real policy accepts every link of the J. Smith chain") {
    val links = List(jSmith1 -> john, jSmith2 -> jane, jSmith1 -> jSmith2)
    links.foreach { (a, b) =>
      val d = decide(smith.fx, a, b)
      assert(d.outcome == ResolutionOutcome.Accepted, (a, b, d))
    }
    // and the two people at the ends are not the same person by name
    val v = smith.fx.data.views
    assert(!Norm.nameCompatible(v(john).name, v(jane).name))
    // Hadoop never paired them (the oversize-block case): the only candidate is J. Smith ~ J. Smith
    assert(smith.fx.candidates == List(canon(jSmith1, jSmith2)))
  }

  test(
    "[fail-before] ER-1: the real pipeline never merges John Smith and Jane Smith through two initial-only J. Smith mentions"
  ) {
    val out = smith.fx.run()
    assert(!sameCluster(out, john, jane), "John and Jane merged:\n" + pretty(out))
    assertContract(smith.fx, out)
  }

  test(
    "[fail-before] ER-1: a three-group W. Zhang chain never joins Wei, Wen and Wu Zhang, and each keeps its aligned initial"
  ) {
    val c   = chain("z", "W. Zhang", List("Wei Zhang", "Wen Zhang", "Wu Zhang"))
    val out = c.fx.run()
    for
      (a, i) <- c.full.zipWithIndex
      b      <- c.full.drop(i + 1)
    do assert(!sameCluster(out, a, b), s"$a and $b merged:\n" + pretty(out))
    // the aligned DOI-slot evidence (initial and full name of one paper) is not thrown away
    c.initials.zip(c.full).foreach((ini, full) => assert(sameCluster(out, ini, full), (ini, full)))
    assertContract(c.fx, out)
  }

  // ------------------------------------------------------------------ ER-1, same work
  test(
    "[fail-before] ER-1 / category 6: two Wei Zhangs on one paper are never one researcher (Spark would count one team member for two slots)"
  ) {
    val t = twins("t")
    // precondition: each X slot is accepted with Y's Wei Zhang by the real policy
    List(t.x0, t.x1).foreach { x =>
      assert(decide(t.fx, x, t.y0).outcome == ResolutionOutcome.Accepted, x)
    }
    val out = t.fx.run()
    assert(!sameCluster(out, t.x0, t.x1), "two slots of one paper merged:\n" + pretty(out))
    assertContract(t.fx, out)
  }

  // ------------------------------------------------------------------ ER-2
  test(
    "[fail-before] ER-2 / category 6: an ORCID chain that joins two iDs keeps the ORCID pair merged under its ORCID id, and no accepted decision is left unmerged"
  ) {
    val o   = orcidChain("o")
    val out = o.fx.run()
    val x   = s"rid:orcid:$OrcidX"
    val y   = s"rid:orcid:$OrcidY"
    // the two iDs are never merged
    assert(!sameCluster(out, o.m1, o.m4) && !sameCluster(out, o.m2, o.m4), pretty(out))
    // the exact-ID (same ORCID) pair stays one researcher, under the ORCID-based id
    assert(sameCluster(out, o.m1, o.m2), "exact-ID pair split:\n" + pretty(out))
    assert(clusterOf(out, o.m1).resolvedId == x, clusterOf(out, o.m1))
    // ORCID Y keeps its identity too
    assert(clusterOf(out, o.m4).resolvedId == y, clusterOf(out, o.m4))
    // Spark reads only unresolved and conflict decisions as open: none may stay "accepted" across
    // two output clusters
    assertContract(o.fx, out)
  }

  // ------------------------------------------------------------------ everything at once
  test(
    "[fail-before] category 6 and 9: on the union of every fixture the ER output meets the Spark-facing contract"
  ) {
    val fx = smith.fx ++ chain("u", "W. Zhang", List("Wei Zhang", "Wen Zhang")).fx ++
      twins("u").fx ++ orcidChain("u").fx ++ umlautSlot("u").fx ++ bigTeam("u", 12, 2, 9).fx
    val out = fx.run()
    assertContract(fx, out)
    // determinism: the same records in reverse order give identical clusters and decisions
    val rev = Fx(fx.works.reverse, fx.mentions.reverse, fx.groups.reverse, fx.candidates.reverse)
    val o2  = rev.run()
    assert(o2.mentionClusters == out.mentionClusters)
    assert(o2.mention == out.mention)
  }

  // ------------------------------------------------------------------ SP-1 input side (cat. 6)
  test(
    "[guard] category 6: the SP-1 Mueller/Müller slot reaches Spark as an OPEN decision with two separate researchers, the other slots merged"
  ) {
    val u   = umlautSlot("m")
    val out = u.fx.run()
    val d   = out.mention.find(x => (x.left, x.right) == canon(u.dblp0, u.cr0))
    assert(d.exists(_.outcome == ResolutionOutcome.Unresolved), d)
    assert(d.exists(_.reasons.contains("aligned_slot_name_mismatch")), d)
    // ER does not merge them, and does not drop them: two clusters, which is the split slot
    // Spark's SP-1 rule must count once (the Spark side is BLOCKED from tests/**, see the report)
    assert(!sameCluster(out, u.dblp0, u.cr0))
    List(1, 2).foreach(p => assert(sameCluster(out, ref(u.dblpW, p), ref(u.crW, p)), p))
    val distinct = (0 to 2)
      .flatMap(p => List(ref(u.dblpW, p), ref(u.crW, p)))
      .map(clusterOf(out, _).resolvedId)
      .distinct
    assert(distinct.size == 4, distinct) // one more researcher than the source team of 3
    assertContract(u.fx, out)
  }

  // ------------------------------------------------------------------ large team (cat. 9)
  test(
    "[guard] category 9: a 120-author paper in two sources resolves to exactly 120 researchers; two common-name slots stay apart"
  ) {
    val b   = bigTeam("b", 120, 3, 77)
    val out = b.fx.run()
    (0 until b.n).foreach { i =>
      val c = clusterOf(out, ref(b.dblpW, i))
      assert(c.members == List(ref(b.dblpW, i), ref(b.crW, i)).sorted(using IdOrder), (i, c))
    }
    val ids = (0 until b.n).map(i => clusterOf(out, ref(b.dblpW, i)).resolvedId).distinct
    assert(ids.size == b.n, s"team of ${b.n} became ${ids.size} researchers")
    // the cross-position Wei Zhang candidates are decided, and rejected
    b.fx.candidates.foreach { k =>
      val d = out.mention.find(x => (x.left, x.right) == k)
      assert(d.exists(_.outcome == ResolutionOutcome.Rejected), (k, d))
    }
    assertContract(b.fx, out)
  }
