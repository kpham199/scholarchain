package scholarchain.adversarial.p11adv

import org.scalatest.funsuite.AnyFunSuite
import scholarchain.adversarial.{Adv, In, Names4Tests}
import scholarchain.core.*
import scholarchain.hadoop.*

/** Phase 11 (test-engineer), category 4: reordered author lists and reordered name parts.
  *
  * Threat: the same team listed in another order yields different pair identities (so one
  * collaboration becomes two edges downstream) or wrong positions; a reordered given/family name
  * ("Wei Wangx" vs "Wangx Wei") is silently merged at the provisional stage. Contract (hadoop
  * teams-and-pairs, core canonical pair order): pair (a, b) is ordered by the core ID order and is
  * a function of the author SET; positions are the authors' own positions in that record.
  *
  * Real Hadoop jobs under LocalJobRunner on inputs written by this test; output under
  * tests/target/adversarial only.
  */
class AdversarialP11ReorderSpec extends AnyFunSuite:
  private val names = List("Rana Reorder", "Sven Reorder", "Tomas Reorder")
  private val fwd   = names
  private val rev   = List(names(2), names(0), names(1))

  private def rec(key: String, as: List[String]): String =
    s"""<inproceedings key="$key" mdate="2020-01-01">${as
        .map(a => s"<author>$a</author>")
        .mkString}<title>t $key</title><year>2020</year></inproceedings>
       |""".stripMargin

  private lazy val run =
    val xml = "<dblp>\n" + rec("c/r/Fwd", fwd) + rec("c/r/Rev", rev) +
      rec("c/r/N1", List("Wei Wangx", "Ola Solo")) + rec("c/r/N2", List("Wangx Wei", "Ola Solo")) +
      "</dblp>\n"
    val dir = Adv.freshDir("p11reord")
    Adv.pipeline(dir, Adv.stagePipeline(dir, Map("dblp" -> List(In("reorder.xml", xml)))))

  private def pairs = Adv.recs[CoauthorPairRecord](run.run("teams-and-pairs"), "pair")

  /** Oracle: pairs i<j of `as`, oriented by the core ID order, with the authors' positions. */
  private def expected(as: List[String]): Set[(String, String, Int, Int)] =
    val ids = as.map(n => Names4Tests.dblpRid(n).value)
    (for
      i <- ids.indices
      j <- i + 1 until ids.size
    yield
      if IdOrder.compare(ids(i), ids(j)) < 0 then (ids(i), ids(j), i, j)
      else (ids(j), ids(i), j, i)).toSet

  private def actual(key: String) =
    pairs
      .filter(_.workId.value == s"work:dblp:$key")
      .map(p => (p.a.value, p.b.value, p.positionA, p.positionB))

  test(
    "a reordered author list gives the same 3 canonical pairs, with each record's own positions"
  ) {
    val f = actual("c/r/Fwd"); val r = actual("c/r/Rev")
    assert(f.size == 3 && r.size == 3, s"fwd=$f rev=$r")
    assert(f.toSet == expected(fwd))
    assert(r.toSet == expected(rev))
    assert(f.map(p => (p._1, p._2)).toSet == r.map(p => (p._1, p._2)).toSet)
    // e.g. Rana is position 0 in Fwd and position 1 in Rev
    val rana = Names4Tests.dblpRid("Rana Reorder").value
    val sven = Names4Tests.dblpRid("Sven Reorder").value
    val rs   = r.find(p => Set(p._1, p._2) == Set(rana, sven)).get
    assert((if rs._1 == rana then rs._3 else rs._4) == 1)
    assert((if rs._1 == sven then rs._3 else rs._4) == 2)
  }

  test("reordered given and family names are never merged at the provisional stage") {
    val a = Names4Tests.dblpRid("Wei Wangx").value
    val b = Names4Tests.dblpRid("Wangx Wei").value
    assert(a != b)
    val ids = pairs
      .filter(p => p.workId.value.startsWith("work:dblp:c/r/N"))
      .flatMap(p => List(p.a.value, p.b.value))
      .toSet
    assert(ids.contains(a) && ids.contains(b))
  }
