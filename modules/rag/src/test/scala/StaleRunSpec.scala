package scholarchain.rag

import org.scalatest.funsuite.AnyFunSuite
import scholarchain.core.*
import scholarchain.core.Ids.*
import scholarchain.rag.CollabFixture.*

/** Feature tests of the Phase 11b repair of C-F1 (stale coauthor edges, works, endpoint vertices
  * and institution rows from other graph runs) and C-F2 (per-window metrics that survive from an
  * earlier run on a vertex the current run re-stamped).
  *
  * The request serves graph run R2 (`CollabFixture.run`). The FAKE Neptune endpoint behind the REAL
  * storage reader plants leftovers of an earlier run R1 ([[CollabFixture.foreignRunId]]), which an
  * upsert-only loader leaves in place. FakeLlm is not a model: its synthesizer turns every bundle
  * fact into a well-formed claim, so any stale row that reaches the bundle would be VERIFIED. No
  * AWS service and no model is called.
  */
class StaleRunSpec extends AnyFunSuite:
  private val Early = "2018-2019"
  private val Late  = "2020-2021"

  private def facts(a: RagAnswer)                  = a.bundle.toList.flatMap(_.graph.map(_.fact))
  private def gaps(a: RagAnswer)                   = a.bundle.toList.flatMap(_.gaps)
  private def staleGap(a: RagAnswer, code: String) = gaps(a).exists(_.code == code)

  /** Everything a fact or a verified claim rests on, as text: refs, subjects and value. */
  private def restsOn(a: RagAnswer, id: String): Boolean =
    facts(a).exists(f => f.refs.contains(id) || f.subjects.contains(id)) ||
      a.verified.exists(c => c.claim.toString.contains(id))

  /** A coauthor edge of run R1 that run R2 does not have. */
  private def r1Edge(x: Person, y: Person, window: String): Edge =
    val (a, b) = ok(
      Ids.canonicalPair(ok(ResearcherId.parse(x.rid)), ok(ResearcherId.parse(y.rid)))
    )
    val old = Work(
      "R1",
      ok(WorkId.fromDblpKey(s"conf/fixture/R1-${x.key}-${y.key}")).value,
      "A Work Of The Earlier Run",
      ok(WindowLabel.parse(window)).startYear,
      List(x, y)
    )
    Edge(a.value, b.value, ok(CoauthorEdgeId.of(a, b, tw(window), "v1")).value, window, List(old))

  // ------------------------------------------------------------------ C-F1 coauthor edges
  test("C-F1: a foreign-run A-B edge (B not in R2) yields no coauthor or count fact, and a gap") {
    val stale = r1Edge(alice, fatima, Early) // Alice and Fatima have no joint work in 2018-2019
    for (label, staleIds) <- List("edge" -> Set.empty[String], "edge+B" -> Set(fatima.rid)) do
      val e = env(neptune =
        FixtureNeptune(
          extraEdges = List(stale),
          staleEdges = Set(stale.edgeId),
          staleIds = staleIds
        )
      )
      val a = e.runtime.answer(s"Who are the coauthors of Alice Archer in $Early?", "req-f1a")
      assert(!restsOn(a, stale.edgeId), s"$label: ${a.text}")
      assert(
        !facts(a).exists(f =>
          f.attribute == "joint_publications" && f.subjects.contains(fatima.rid)
        ),
        label
      )
      assert(!a.text.contains(fatima.rid), label)
      // the count rests only on current edges (Bruno, Chen), never on the stale one
      val listed = facts(a).find(_.attribute == "coauthors_listed").get
      assert(listed.value.contains("2"), s"$label: ${listed.value}")
      assert(listed.note.contains("NOT complete"), label)
      assert(staleGap(a, "stale_graph_data"), s"$label: ${gaps(a)}")
  }

  test("C-F1: no path, hop or path length rests on a foreign-run edge") {
    // direct: Alice-Fatima only through R1's edge
    val af = r1Edge(alice, fatima, Early)
    val a1 = env(neptune =
      FixtureNeptune(extraEdges = List(af), staleEdges = Set(af.edgeId))
    ).runtime
      .answer(
        s"What is the shortest coauthorship path between Alice Archer and Fatima Farah in $Early?",
        "req-f1p"
      )
    assert(!restsOn(a1, af.edgeId), a1.text)
    assert(!facts(a1).exists(f => f.attribute == "path_exists" && f.value.contains("true")))
    assert(!facts(a1).exists(_.attribute == "shortest_path"))
    assert(staleGap(a1, "stale_graph_data"), gaps(a1).toString)
    // a shortcut: R1's Bruno-Goran edge would make the 3-hop path 1 hop
    val bg = r1Edge(bruno, goran, Late)
    val a2 =
      env(neptune = FixtureNeptune(extraEdges = List(bg), staleEdges = Set(bg.edgeId))).runtime
        .answer(
          s"What is the shortest coauthorship path between Bruno Baker and Goran Gale in $Late?",
          "req-f1q"
        )
    assert(!restsOn(a2, bg.edgeId), a2.text)
    assert(!facts(a2).exists(f => f.attribute == "path_length" && f.value.contains("1")))
    // the refused row leaves the search incomplete: no absence of a path is claimed either
    assert(gaps(a2).exists(_.code == "path_search_incomplete"), gaps(a2).toString)
    assert(!facts(a2).exists(f => f.attribute == "path_exists" && f.value.contains("false")))
    assert(staleGap(a2, "stale_graph_data"))
  }

  test("C-F1: a current edge to a coauthor vertex of another run is refused as a whole row") {
    // the vertex stamp is per row: Bruno's vertex is R1, so the Alice-Bruno rows are refused
    val a = env(neptune = FixtureNeptune(staleIds = Set(bruno.rid))).runtime
      .answer(s"Who are the coauthors of Alice Archer in $Early?", "req-f1v")
    assert(
      !facts(a).exists(f => f.attribute == "joint_publications" && f.subjects.contains(bruno.rid))
    )
    assert(facts(a).find(_.attribute == "coauthors_listed").flatMap(_.value).contains("1"))
    assert(staleGap(a, "stale_graph_data"))
  }

  // ------------------------------------------------------------------ C-F1 works
  test("C-F1: a work vertex of another run gives no title or year fact, and a gap") {
    val w4 = works.find(_.key == "W4").get // Alice's largest team in 2020-2021
    val a  = env(neptune = FixtureNeptune(staleWorks = Set(w4.id))).runtime
      .answer(s"What is the largest team size of Alice Archer in $Late?", "req-f1w")
    assert(
      !facts(a).exists(f => f.subjects.contains(w4.id) && Set("title", "year")(f.attribute)),
      a.text
    )
    assert(!a.text.contains(w4.title))
    assert(staleGap(a, "stale_graph_data"), gaps(a).toString)
    // the current-run control: the same question cites the work
    val ok = env().runtime.answer(s"What is the largest team size of Alice Archer in $Late?", "r")
    assert(facts(ok).exists(f => f.subjects.contains(w4.id) && f.attribute == "title"))
  }

  // ------------------------------------------------------------------ C-F1 institutions
  test("C-F1: affiliation rows of another run are neither facts nor counted, and leave a gap") {
    val q = s"Which coauthors of Alice Archer in $Late are affiliated with Northwind University?"
    // control: Bruno and Emil are Alice's Northwind coauthors in 2020-2021
    val base = env().runtime.answer(q, "req-f1i0")
    assert(
      facts(base).find(_.attribute == "coauthors_at_institution").flatMap(_.value).contains("2")
    )
    for (label, nep) <- List(
        "edge"        -> FixtureNeptune(staleAffiliationsOf = Set(bruno.rid)),
        "institution" -> FixtureNeptune(staleInstitutions = Set(Northwind._1))
      )
    do
      val a   = env(neptune = nep).runtime.answer(q, "req-f1i")
      val aff = facts(a).filter(_.attribute == "affiliation")
      assert(!aff.exists(_.subjects.contains(bruno.rid)), label)
      val count = facts(a).find(_.attribute == "coauthors_at_institution").get
      val want  = if label == "edge" then "1" else "0"
      assert(count.value.contains(want), s"$label: ${count.value}")
      assert(count.note.contains("another graph run"), s"$label: ${count.note}")
      assert(staleGap(a, "stale_graph_data"), s"$label: ${gaps(a)}")
  }

  test("C-F1: candidate context drops affiliations and coauthors of another run") {
    val w7 = allEdges.find(e => Set(e.a, e.b) == Set(goran.rid, weiW.rid)).get
    val e  = env(neptune =
      FixtureNeptune(staleAffiliationsOf = Set(weiW.rid), staleEdges = Set(w7.edgeId))
    )
    val a = e.runtime.answer(s"Who are the coauthors of Wei Zhang in $Late?", "req-f1c")
    assert(a.status == AnswerStatus.Abstained)
    val westfield = a.ambiguous.head.candidates.find(_.researcherId == weiW.rid).get
    assert(westfield.affiliations.isEmpty && westfield.coauthorIds.isEmpty, westfield)
    assert(!a.text.contains("Westfield University") && !a.text.contains(goran.rid), a.text)
    // the other candidate's current context is still shown
    assert(a.text.contains("Harbor College") && a.text.contains(ines.rid))
  }

  // ------------------------------------------------------------------ C-F2 per-window metrics
  private val Breadth = s"How many distinct coauthors did Alice Archer have in $Late?"
  private val cR      = "c_r__w2020_2021"

  test("C-F2: a metric stamped by run R1 on a vertex of run R2 is not reported, and a gap") {
    for (label, stamp) <- List(
        "R1"        -> Some(foreignRunId),
        "unstamped" -> None,
        "blank"     -> Some(" ")
      )
    do
      val a = env(neptune = FixtureNeptune(propStamps = Map((alice.rid, cR) -> stamp))).runtime
        .answer(Breadth, "req-f2")
      assert(
        !facts(a).exists(f => f.attribute == "distinct_coauthors" && f.subjects == List(alice.rid)),
        label
      )
      assert(!a.verified.exists(_.claim.attribute == "distinct_coauthors"), label)
      assert(staleGap(a, "stale_metric"), s"$label: ${gaps(a)}")
      // the other metrics of the same vertex and window are current and still reported
      assert(facts(a).exists(_.attribute == "weighted_degree"), label)
    // control: the current stamp reports the stored value 5
    val ok = env().runtime.answer(Breadth, "req-f2ok")
    assert(
      facts(ok).exists(f => f.attribute == "distinct_coauthors" && f.value.contains("5"))
    )
  }

  test("C-F2: a current stamp without a value is not 'not stored' evidence, but a gap") {
    val a = env(neptune = FixtureNeptune(propValues = Map((alice.rid, cR) -> ujson.Null))).runtime
      .answer(Breadth, "req-f2n")
    assert(!facts(a).exists(_.attribute == "distinct_coauthors"))
    assert(staleGap(a, "stale_metric"))
  }

  test("C-F2: a stale component ID never proves that no path exists") {
    val q = s"Is there a coauthorship path between Chen Cao and Jon Jung in $Late?"
    val a = env(neptune =
      FixtureNeptune(propStamps = Map((jon.rid, "componentId__w2020_2021") -> Some(foreignRunId)))
    ).runtime.answer(q, "req-f2c")
    assert(
      !facts(a).exists(f =>
        f.attribute == "path_exists" && f.note.contains("different connected components")
      ),
      a.text
    )
    assert(staleGap(a, "stale_metric"))
  }
