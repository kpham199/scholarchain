package scholarchain.adversarial.ragadv

import org.scalatest.funsuite.AnyFunSuite
import scholarchain.core.*
import scholarchain.core.GraphIds.*
import scholarchain.core.Ids.*
import scholarchain.rag.*
import scholarchain.storage.*
import scholarchain.adversarial.ragadv.CollabAdv.*
import scholarchain.adversarial.ragadv.RagAdv.ok

// Threat (Phase 11b, C-F1, C-F2, C-F20 tests part): the Neptune loader is upsert-only, so a graph
// keeps edges and per-window metric properties of an EARLIER graph run (R1) next to the current run
// (R2). An adversarial model then cites exactly that leftover data. Contract (storage
// GraphRunStamps, rag BoundedGraph.readCurrent and GraphDecode.metric): a row with any run-stamp
// column that is not exactly the request run, and a per-window property whose own `P__loadRunId`
// stamp is not exactly the request run, are refused fail closed. No fact, count, path or verified
// claim rests on them, and the bundle records a `stale_graph_data` or `stale_metric` gap.
//
// FAKES ONLY: the REAL CollaborationRuntime and the REAL storage ReadOnlyGraphReader over the
// CollabAdv FAKE Neptune (AdvNeptune) with planted R1 leftovers, a FAKE directory, a FAKE semantic
// store and a ScriptedLlm (NOT A MODEL). No AWS, no model, no network, no wall clock.
class AdversarialCollabStaleRunSpec extends AnyFunSuite:
  private def facts(a: RagAnswer) = a.bundle.toList.flatMap(_.graph.map(_.fact))
  private def gaps(a: RagAnswer)  = a.bundle.toList.flatMap(_.gaps)
  private def gap(a: RagAnswer, code: String): Boolean = gaps(a).exists(_.code == code)

  /** Everything a bundle fact or a VERIFIED claim rests on: refs, subjects and the claim itself. */
  private def restsOn(a: RagAnswer, id: String): Boolean =
    facts(a).exists(f => f.refs.contains(id) || f.subjects.contains(id)) ||
      a.verified.exists(c => c.claim.toString.contains(id) || c.supportingIds.contains(id))

  /** A coauthor edge that exists only in the store, left behind by run R1 (no fixture work). */
  private def r1Edge(x: Person, y: Person, window: String): Edge =
    val (a, b) = ok(
      Ids.canonicalPair(ok(ResearcherId.parse(x.rid)), ok(ResearcherId.parse(y.rid)))
    )
    val old = Work(
      ok(WorkId.fromDblpKey(s"conf/advcollab/R1-${x.key}-${y.key}")).value,
      "A Work Of The Earlier Run",
      tw(window).startYear,
      List(x, y)
    )
    Edge(a.value, b.value, ok(CoauthorEdgeId.of(a, b, tw(window), "v1")).value, window, List(old))

  private val QCo     = s"Who are the coauthors of Alice Archer in $W?"
  private val coPlan  = planObj(List("direct_coauthors"), List("Alice Archer"))
  private val pairOf  = List(alice.rid, jon.rid).sorted(using IdOrder)
  private val aliceJo = r1Edge(alice, jon, W) // Jon is in another component in R2

  /** The adversarial model: honest claims, plus "Alice coauthored with Jon" citing every graph
    * evidence ID it was sent and, by name, the leftover edge ID.
    */
  private def claimsJon(edgeId: String): ujson.Value => List[ujson.Obj] = b =>
    List(
      claimObj(
        "adv-jon",
        "coauthor",
        "Alice Archer and Jon Jung coauthored 1 work in 2020-2021.",
        pairOf,
        "joint_publications",
        Some("1"),
        Some(W),
        b("graphEvidence").arr.map(_("id").str).toList :+ edgeId
      )
    )

  // ------------------------------------------------------------------ fixture sanity
  test("FAKES ONLY: control: with every stamp current, Alice's 2020-2021 coauthors are listed") {
    val a = env(ScriptedLlm(fixed(coPlan))).ask(QCo)
    assert(a.status == AnswerStatus.Answered, a.text)
    assert(
      facts(a).exists(f => f.attribute == "joint_publications" && f.subjects.contains(bruno.rid))
    )
    assert(facts(a).find(_.attribute == "coauthors_listed").flatMap(_.value).contains("2"))
    assert(!gap(a, StaleCodes.Row) && !gap(a, StaleCodes.Metric), gaps(a))
    assert(!restsOn(a, jon.rid))
  }

  // ------------------------------------------------------------------ C-F1: foreign-run edge
  test(
    "FAKES ONLY: C-F1: a foreign-run Alice-Jon edge, cited by an adversarial model, is no fact, no count and no verified claim"
  ) {
    val nep = AdvNeptune(extraEdges = List(aliceJo), staleEdges = Set(aliceJo.edgeId))
    val e   = env(ScriptedLlm(fixed(coPlan), honestPlus(claimsJon(aliceJo.edgeId))), neptune = nep)
    val a   = e.ask(QCo)
    // the fake really served the leftover row: this is a refusal, not an absence
    assert(
      e.neptune.calls.exists((q, _) =>
        q == QueryTemplate.CoauthorsInWindow.text || q == QueryTemplate.CoauthorsOf.text
      )
    )
    assert(!restsOn(a, aliceJo.edgeId), a.text)
    assert(!restsOn(a, jon.rid), a.text)
    assert(!a.verified.exists(_.claim.claimId == "adv-jon"), a.claims)
    assert(!presented(a.text).contains("Jon Jung"), a.text)
    // the count rests only on the two current edges, and says it may be incomplete
    val listed = facts(a).find(_.attribute == "coauthors_listed").get
    assert(listed.value.contains("2"), listed)
    assert(listed.note.contains("NOT complete"), listed)
    assert(gap(a, StaleCodes.Row), gaps(a))
  }

  test(
    "FAKES ONLY: C-F1: no path, path length or 'path exists' rests on a foreign-run edge to another component; a negative rests only on current component IDs"
  ) {
    val q    = s"What is the shortest coauthorship path between Alice Archer and Jon Jung in $W?"
    val plan = planObj(List("shortest_path"), List("Alice Archer", "Jon Jung"))
    val adv: ujson.Value => List[ujson.Obj] = b =>
      List(
        claimObj(
          "adv-path",
          "path",
          "Alice Archer and Jon Jung are directly connected.",
          pairOf,
          "path_exists",
          Some("true"),
          Some(W),
          b("graphEvidence").arr.map(_("id").str).toList :+ aliceJo.edgeId
        )
      )
    val nep = AdvNeptune(extraEdges = List(aliceJo), staleEdges = Set(aliceJo.edgeId))
    val a   = env(ScriptedLlm(fixed(plan), honestPlus(adv)), neptune = nep).ask(q)
    assert(!restsOn(a, aliceJo.edgeId), a.text)
    assert(!facts(a).exists(f => f.attribute == "path_exists" && f.value.contains("true")))
    assert(!facts(a).exists(f => f.attribute == "path_length"))
    assert(!facts(a).exists(_.attribute == "shortest_path"))
    // the refusal leaves the breadth-first search incomplete (a gap). A negative may rest only on
    // R2's own, currently stamped component IDs (Alice and Jon are in different components in R2),
    // never on the search the refused row cut, and never on the leftover edge
    assert(gap(a, "path_search_incomplete"), gaps(a))
    val negatives = facts(a).filter(f => f.attribute == "path_exists" && f.value.contains("false"))
    negatives.foreach { f =>
      assert(f.refs.count(_.startsWith("cc:")) == 2, f)
      assert(!f.refs.contains(aliceJo.edgeId), f)
    }
    assert(!a.verified.exists(_.claim.claimId == "adv-path"), a.claims)
    assert(gap(a, StaleCodes.Row), gaps(a))
    // the same leftover edge with Alice's component ID ALSO left by R1: then nothing proves "no path"
    val staleCc = AdvNeptune(
      extraEdges = List(aliceJo),
      staleEdges = Set(aliceJo.edgeId),
      propStamps = Map((alice.rid, "componentId__w2020_2021") -> Some(foreignRunId))
    )
    val b = env(ScriptedLlm(fixed(plan), honestPlus(adv)), neptune = staleCc).ask(q)
    assert(!facts(b).exists(_.attribute == "path_exists"), facts(b))
    assert(!restsOn(b, aliceJo.edgeId), b.text)
    assert(!b.verified.exists(_.claim.claimId == "adv-path"), b.claims)
    assert(gap(b, StaleCodes.Row) && gap(b, StaleCodes.Metric), gaps(b))
  }

  /** FAKE port: AdvNeptune, but one edge's `edgeLoadRunId` column is replaced (or removed). */
  private final class EdgeStampPort(inner: AdvNeptune, edgeId: String, v: Option[ujson.Value])
      extends GraphQueryPort:
    def execute(query: String, parametersJson: String): Either[StoreFailure, ujson.Value] =
      inner.execute(query, parametersJson).map {
        case ujson.Arr(rows) =>
          ujson.Arr.from(rows.map {
            case o: ujson.Obj if o.value.get("edgeId").contains(ujson.Str(edgeId)) =>
              val c = ujson.Obj.from(o.value.toSeq)
              v match
                case Some(x) => c("edgeLoadRunId") = x
                case None    => c.value.remove("edgeLoadRunId")
              c
            case other => other
          })
        case other => other
      }

  test(
    "FAKES ONLY: C-F1: an edge stamp that is a near-miss of the current run (case, whitespace, prefix, null, missing, number) is refused"
  ) {
    val ab = allEdges.find(e => e.window == W && Set(e.a, e.b) == Set(alice.rid, bruno.rid)).get
    val r  = graphRunId.value
    val variants: List[(String, Option[ujson.Value])] = List(
      "upper case"     -> Some(ujson.Str(r.toUpperCase)),
      "trailing space" -> Some(ujson.Str(r + " ")),
      "prefix only"    -> Some(ujson.Str(r.take(r.length - 1))),
      "foreign"        -> Some(ujson.Str(foreignRunId)),
      "blank"          -> Some(ujson.Str("")),
      "null"           -> Some(ujson.Null),
      "number"         -> Some(ujson.Num(1)),
      "array"          -> Some(ujson.Arr(ujson.Str(r))),
      "missing"        -> None
    )
    for (label, v) <- variants do
      val s      = settings(50)
      val llm    = ScriptedLlm(fixed(coPlan))
      val reader =
        ReadOnlyGraphReader(
          EdgeStampPort(AdvNeptune(), ab.edgeId, v),
          s.neptune,
          Retry(
            s.retry,
            _ => (),
            () => 0.0
          )
        )
      val rt = CollaborationRuntime(
        RuntimeDeps(llm, reader, AdvDirectory(), AdvSemantic(), MemoryAudit(), FakeClock()),
        RuntimeConfig.fromSettings(models, RagLimits.default, graphRun, s.neptune, codeVersion)
      )
      val a = rt.answer(QCo, "req-stale-variant")
      assert(!restsOn(a, ab.edgeId), s"$label: ${a.text}")
      assert(
        !facts(a).exists(f =>
          f.attribute == "joint_publications" && f.subjects.contains(bruno.rid)
        ),
        label
      )
      assert(gap(a, StaleCodes.Row), s"$label: ${gaps(a)}")
  }

  // ------------------------------------------------------------------ C-F2: stale per-window metric
  private val cR = "c_r__w2020_2021"

  /** The adversarial model claims the planted R1 value 999, citing every graph evidence ID. */
  private val claims999: ujson.Value => List[ujson.Obj] = b =>
    List(
      claimObj(
        "adv-999",
        "metric",
        "Alice Archer has 999 distinct coauthors in 2020-2021.",
        List(alice.rid),
        "distinct_coauthors",
        Some("999"),
        Some(W),
        b("graphEvidence").arr.map(_("id").str).toList
      )
    )

  test(
    "FAKES ONLY: C-F2: a per-window metric left by run R1 (value 999) on a vertex of run R2 is never reported or verified"
  ) {
    val r                                      = graphRunId.value
    val stamps: List[(String, Option[String])] = List(
      "R1"         -> Some(foreignRunId),
      "unstamped"  -> None,
      "upper case" -> Some(r.toUpperCase),
      "padded"     -> Some(" " + r),
      "blank"      -> Some("   ")
    )
    for (label, st) <- stamps do
      val nep = AdvNeptune(
        propValues = Map((alice.rid, cR) -> ujson.Num(999)),
        propStamps = Map((alice.rid, cR) -> st)
      )
      val e = env(ScriptedLlm(fixed(breadthPlan), honestPlus(claims999)), neptune = nep)
      val a = e.ask(QBreadth)
      // the vertex itself is current: the refusal is per property, not per vertex
      assert(a.identities.exists(_.researcherId == alice.rid), s"$label: ${a.text}")
      assert(
        !facts(a).exists(f => f.attribute == "distinct_coauthors" && f.subjects == List(alice.rid)),
        label
      )
      assert(!facts(a).exists(_.value.contains("999")), label)
      assert(!a.verified.exists(_.claim.attribute == "distinct_coauthors"), s"$label: ${a.claims}")
      assert(!a.verified.exists(_.claim.claimId == "adv-999"), label)
      assert(gap(a, StaleCodes.Metric), s"$label: ${gaps(a)}")
      // the other, current metrics of the same vertex and window are still reported
      assert(facts(a).exists(_.attribute == "mean_team_size"), s"$label: ${facts(a)}")
  }

  test("FAKES ONLY: C-F2: control: the same 999 claim against a current c_r of 2 is not verified") {
    val e = env(ScriptedLlm(fixed(breadthPlan), honestPlus(claims999)))
    val a = e.ask(QBreadth)
    assert(
      facts(a).exists(f =>
        f.attribute == "distinct_coauthors" && f.subjects == List(alice.rid) &&
          f.value.contains("2")
      )
    )
    assert(!a.verified.exists(_.claim.claimId == "adv-999"), a.claims)
    assert(!gap(a, StaleCodes.Metric), gaps(a))
  }

  test(
    "FAKES ONLY: C-F20: a stale edge and a stale metric together still leave current evidence usable and both gaps recorded"
  ) {
    val nep = AdvNeptune(
      extraEdges = List(aliceJo),
      staleEdges = Set(aliceJo.edgeId),
      propValues = Map((alice.rid, cR) -> ujson.Num(3)),
      propStamps = Map((alice.rid, cR) -> Some(foreignRunId))
    )
    val e = env(ScriptedLlm(fixed(breadthPlan)), neptune = nep)
    val a = e.ask(QBreadth)
    // R1's c_r of 3 would agree with "2 current coauthors + Jon": neither may surface
    assert(!facts(a).exists(f => f.attribute == "distinct_coauthors"), facts(a))
    assert(!restsOn(a, aliceJo.edgeId) && !restsOn(a, jon.rid), a.text)
    assert(gap(a, StaleCodes.Metric), gaps(a))
  }
