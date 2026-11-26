package scholarchain.er.eval

import org.scalatest.funsuite.AnyFunSuite
import scholarchain.core.*
import scholarchain.er.cluster.*
import scholarchain.er.policy.*
import scholarchain.er.testkit.P11bFixtures.*
import scholarchain.er.testkit.TestKit.*

/** Phase 11b repair round 1: ER-3 (review report B). The evaluation must score what the pipeline
  * outputs (same cluster or not), next to the unchanged pair/decision-level section. The labels
  * here are SYNTHETIC (made up for the code test); they are not gold labels.
  */
class ClusterEvalSpec extends AnyFunSuite:
  import ResolutionOutcome.*

  private def gold(id: String, l: String, r: String, label: String): GoldRow =
    val (a, b) = canon(l, r)
    GoldRow(
      Map(
        "pair_id"         -> id,
        "pair_kind"       -> "researcher",
        "left_record_id"  -> a,
        "right_record_id" -> b,
        "human_label"     -> label
      )
    )

  private def output(drafts: List[Draft], clusters: List[List[String]]): ErOutput =
    ErOutput(
      drafts,
      Nil,
      clusters.map(c => ClusterOut(EntityKind.Mention, s"rid:test:${c.head}", c)),
      Nil,
      None,
      None
    )

  /** ER-1 shape as the pipeline used to output it: one cluster, no John-Jane decision. */
  private def er1Row: EvalRow =
    val d   = er1Data
    val out = output(er1Drafts(d), List(List(JSmith1, John, JSmith2, Jane)))
    EvalRunner.evalRows(List(gold("p-er1", John, Jane, "different")), d, out, settings).head

  /** ER-2 shape as the pipeline used to output it: m1-m2 "accepted" but all singletons. */
  private def er2Row: EvalRow =
    val d   = er2Data
    val out = output(er2Drafts(d), List(List(M1), List(M2), List(M3)))
    EvalRunner.evalRows(List(gold("p-er2", M1, M2, "same")), d, out, settings).head

  test("ER-3: a labeled pair with no draft is scored at cluster level only, never invented") {
    val r = er1Row
    // the pair/decision-level section is unchanged (direct policy call: name incompatible)
    assert(r.prediction.outcome == Rejected)
    // the cluster level scores what the pipeline output: John and Jane in one cluster
    assert(r.clusterLevel.contains(ClusterPrediction(sameCluster = true, pipelineDecision = false)))
    val txt = ClusterLevel.report("researcher identity", List(r))
    assert(txt.contains("false positive 1"), txt)
    assert(
      txt.contains("labeled pairs with no pipeline decision: 1 (scored at cluster level only)")
    )
  }

  test("ER-3: an accepted decision that the clusters did not merge is a cluster-level miss") {
    val r = er2Row
    assert(r.prediction.outcome == Accepted) // decision level: a true positive
    assert(r.clusterLevel.contains(ClusterPrediction(sameCluster = false, pipelineDecision = true)))
    val txt = ClusterLevel.report("researcher identity", List(r))
    assert(txt.contains("false negative 1"), txt)
    assert(txt.contains("decision and cluster disagree: 1"), txt)
  }

  test("ER-3: the EvalRunner headline reports the cluster level next to the decision level") {
    val rows = List(er1Row, er2Row)
    val h    = EvalRunner.headline(rows, Nil)
    assert(h.contains("researcher identity / all paths (rows)")) // decision level, unchanged
    assert(h.contains("researcher identity / CLUSTER LEVEL"))
    assert(h.contains("work resolution / CLUSTER LEVEL"))
    assert(
      h.indexOf("researcher identity / all paths") < h.indexOf("researcher identity / CLUSTER")
    )
  }

  test("ER-3: on the real resolver output the cluster level follows the clusters") {
    val d   = er1Data
    val out = Resolver.run(d, Nil, settings, None)
    val r   =
      EvalRunner.evalRows(List(gold("p-x", JSmith1, John, "same")), d, out, settings).head
    val same =
      out.mentionClusters.exists(c => c.members.contains(JSmith1) && c.members.contains(John))
    assert(r.clusterLevel.contains(ClusterPrediction(same, pipelineDecision = true)))
  }
