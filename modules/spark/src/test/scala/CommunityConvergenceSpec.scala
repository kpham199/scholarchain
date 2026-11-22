package scholarchain.spark

import org.scalatest.funsuite.AnyFunSuite
import scholarchain.core.*
import scholarchain.core.Ids.*
import scholarchain.spark.TestKit.*

/** Regression: with a CRC based activation the nodes fell into two fixed sets and label propagation
  * never converged on small graphs with realistic IDs (found on the Phase 6 fixture: 100 rounds, no
  * fixpoint). The activation is now a non linear hash of (id, round).
  */
class CommunityConvergenceSpec extends AnyFunSuite:
  private def id(who: String) = ResearcherId.fromIdentity(SourceType.Dblp, who, who).value

  test(
    "label propagation reaches a fixpoint on a graph with a heavy edge, leaves and realistic IDs"
  ) {
    def e(x: String, y: String, w: Double) =
      val List(lo, hi) = List(id(x), id(y)).sorted(using IdOrder)
      (lo, hi, w)
    val (n, g) = graph(
      List(
        e("Ann", "Bob", 2.0),
        e("Ann", "Cy", 1.0),
        e("Bob", "Cy", 1.0),
        e("Cy", "Dee", 1.0),
        e("Ann", "Gus1", 1.0),
        e("Bob", "Gus2", 1.0)
      ),
      List(id("Fay"))
    )
    val (comm, info) = GraphAlgos.communities(n, g, checkpointer(), 50)
    assert(info.converged, s"no fixpoint after ${info.rounds} rounds")
    val m = comm.collect().map(r => r.getString(0) -> r.getString(1)).toMap
    // one connected component of six researchers is one community, the isolated one is alone
    assert(List("Ann", "Bob", "Cy", "Dee", "Gus1", "Gus2").map(x => m(id(x))).distinct.size == 1)
    assert(m(id("Fay")) != m(id("Ann")))
  }
