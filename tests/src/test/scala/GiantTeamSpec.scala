package scholarchain.adversarial

import org.scalatest.funsuite.AnyFunSuite
import scholarchain.core.*
import scholarchain.core.Ids.*
import scholarchain.hadoop.*

/** Threat: a paper with hundreds of authors makes n*(n-1)/2 pair records. With
  * `hadoop.team.maxSize` lowered to 6: teams of 1, 2, 3, 4 and 6 (the limit) are expanded to exact,
  * hand-checkable pair sets; teams of 7 (limit + 1) and 500 keep their team and author-paper
  * records but get no pairs, and are counted and reported.
  */
class GiantTeamSpec extends AnyFunSuite:
  import Adv.*

  private def teams              = ScaleRun.run.res.run("teams-and-pairs")
  private def pairs              = Adv.recs[CoauthorPairRecord](teams, "pair")
  private def key(t: String)     = s"c/t/$t"
  private def wid(t: String)     = s"work:dblp:${key(t)}"
  private def namesOf(t: String) = ScaleRun.teams.toMap.apply(t)

  /** Independent oracle: pairs i<j, oriented by the core id order, with positions. */
  private def expected(t: String): Set[(String, String, Int, Int)] =
    val ids = namesOf(t).map(n => Names4Tests.dblpRid(n).value)
    (for
      i <- ids.indices
      j <- i + 1 until ids.size
    yield
      if IdOrder.compare(ids(i), ids(j)) < 0 then (ids(i), ids(j), i, j)
      else (ids(j), ids(i), j, i)).toSet

  private def actual(t: String) =
    pairs
      .filter(_.workId.value == wid(t))
      .map(p => (p.a.value, p.b.value, p.positionA, p.positionB))
      .toSet

  test("hand-checkable teams of 1, 2, 3, 4 and 6 authors: exact pair sets, n(n-1)/2 each") {
    List("T1" -> 0, "T2" -> 1, "T3" -> 3, "T4" -> 6, "T6" -> 15).foreach { (t, n) =>
      assert(expected(t).size == n, t)
      assert(actual(t) == expected(t), t)
      assert(pairs.count(_.workId.value == wid(t)) == n, s"$t has duplicate pair records")
    }
  }

  test("the 3-author paper has exactly the pairs of positions (0,1), (0,2), (1,2)") {
    val ps = pairs.filter(_.workId.value == wid("T3"))
    assert(ps.map(p => Set(p.positionA, p.positionB)).toSet == Set(Set(0, 1), Set(0, 2), Set(1, 2)))
    ps.foreach { p =>
      assert(p.year == 2020 && p.a.value < p.b.value)
      assert(p.mentionRefA.value == s"mref:${wid("T3")}#${p.positionA}")
      assert(p.mentionRefB.value == s"mref:${wid("T3")}#${p.positionB}")
      assert(p.provenance.parameters.values("idScope") == "provisional-source-identity")
      assert(p.provenance.codeVersion == CodeVersion)
    }
  }

  test(
    "team records: one per paper with authors, sized by distinct authors (1, 2, 3, 4, 6, 7, 500)"
  ) {
    val ts =
      Adv.recs[PublicationTeam](teams, "team").filter(_.workId.value.startsWith("work:dblp:c/t/"))
    assert(
      ts.map(t => t.workId.value -> t.researcherIds.size).toMap == Map(
        wid("T1")   -> 1,
        wid("T2")   -> 2,
        wid("T3")   -> 3,
        wid("T4")   -> 4,
        wid("T6")   -> 6,
        wid("T7")   -> 7,
        wid("T500") -> 500
      )
    )
    ts.foreach(t => assert(t.researcherIds == t.researcherIds.sortBy(_.value)(using IdOrder)))
  }

  test("limit + 1 (7) and 500 authors: team and author-paper records, but no pair records") {
    List("T7" -> 7, "T500" -> 500).foreach { (t, n) =>
      assert(pairs.count(_.workId.value == wid(t)) == 0, t)
      val aps = Adv.recs[AuthorPaperRecord](teams, "authorPaper").filter(_.workId.value == wid(t))
      assert(aps.size == n && aps.map(_.position).sorted == (0 until n).toList, t)
      assert(aps.map(_.researcherId.value).distinct.size == n)
    }
  }

  test("oversize teams are counted, reported with exact sizes, and the gauges are right") {
    val r = ScaleRun.run.res
    assert(r.total("teams-and-pairs", Counters.OversizeTeam) == 2)
    assert(r.total("teams-and-pairs", Counters.EmittedPair) == 0 + 1 + 3 + 6 + 15)
    assert(pairs.size == 25)
    assert(r.gaugeMax("teams-and-pairs", Counters.MaxTeamSize) == 500)
    assert(r.gaugeMax("teams-and-pairs", Counters.MaxPairExpansion) == 15)
    val reps = Adv.lines(teams, "reports").map(ujson.read(_)).sortBy(_("teamSize").num)
    assert(reps.map(_("workId").str) == List(wid("T7"), wid("T500")))
    assert(reps.map(_("report").str).distinct == List("oversize_team"))
    assert(reps.map(_("teamSize").num) == List(7.0, 500.0))
    assert(reps.map(_("limit").num).distinct == List(6.0))
    assert(reps.map(_("pairsNotEmitted").num) == List(21.0, 124750.0))
  }

  test("ingest saw every paper: 51 common-name papers and 7 team papers, none rejected") {
    val r = ScaleRun.run.res
    assert(r.total("ingest-normalize", Counters.Input) == 58)
    assert(r.total("ingest-normalize", Counters.Rejected) == 0)
    assert(r.total("teams-and-pairs", Counters.Rejected) == 0)
  }

  test("the output stays tiny despite a 500-author paper") {
    assert(dirBytes(ScaleRun.run.dir) < 8L * 1024 * 1024, dirBytes(ScaleRun.run.dir).toString)
  }
