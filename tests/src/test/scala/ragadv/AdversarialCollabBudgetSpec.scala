package scholarchain.adversarial.ragadv

import org.scalatest.funsuite.AnyFunSuite
import scholarchain.core.*
import scholarchain.rag.*
import scholarchain.adversarial.ragadv.CollabAdv.*

// Threat (attack class 6, over-budget context): a hub or adversarial store floods the runtime with
// facts, descriptions, oversize texts or claims, or a list is cut by the row limit. Contract (rag
// EvidenceBuilder, ClaimSchema, PathFinderAgent, BoundedGraph): every list is capped, every text
// is cut to its snippet budget, the prompt bundle fits contextTokenBudget with semantic context
// dropped before any graph fact and graph facts dropped by descending priority, every cut is
// recorded as a gap, and a list or search cut by a bound never yields a negative fact.
//
// EvidenceBuilder is driven directly with synthetic facts; end-to-end runs use the CollabAdv FAKES
// (FAKE Neptune behind the real ReadOnlyGraphReader, FAKE semantic store that ignores topK,
// ScriptedLlm). No AWS and no model is called.
class AdversarialCollabBudgetSpec extends AnyFunSuite:
  private val plan =
    RagPlan(
      "plan-adv",
      QBreadth,
      List(PlanOp.CoauthorBreadth),
      List("Alice Archer"),
      Nil,
      Some(W),
      Nil,
      None,
      None,
      None,
      None
    )

  private def fact(i: Int, priority: Int, pad: Int = 0): Fact =
    Fact(
      ClaimType.Metric,
      alice.rid,
      f"m_$i%05d",
      Some(i.toString),
      Some(W),
      List(alice.rid),
      "graph:adv:0001",
      priority,
      "synthetic fact" + ("." * pad)
    )

  private def descs(n: Int, chars: Int): List[SemanticDescription] =
    (1 to n).toList.map(i => description(alice, s"D$i " + ("x" * chars), i))

  private def build(
      facts: List[Fact],
      sem: List[SemanticDescription],
      limits: RagLimits
  ): RagBundle =
    EvidenceBuilder.build(plan, Nil, facts, sem, Nil, graphRun, limits, Map.empty)

  test(
    "FAKES ONLY: 1,000 facts are capped at maxGraphEvidence, every primary fact kept, the cut recorded"
  ) {
    val facts = (1 to 1000).toList.map(i => fact(i, if i % 10 == 0 then 0 else 2))
    val b     = build(facts, Nil, RagLimits.default.copy(contextTokenBudget = 100000))
    assert(b.graph.size == RagLimits.default.maxGraphEvidence)
    assert(facts.filter(_.priority == 0).forall(f => b.graph.exists(_.fact == f)))
    assert(b.gaps.exists(g => g.code == "graph_evidence_cap" && g.detail.startsWith("700 ")))
    assert(b.graph.map(_.id) == (1 to b.graph.size).map(i => s"G$i").toList)
  }

  test(
    "FAKES ONLY: 50 descriptions of 100,000 chars each are capped in count and cut to the snippet budget"
  ) {
    val b = build(
      List(fact(1, 0)),
      descs(50, 100000),
      RagLimits.default.copy(contextTokenBudget = 100000)
    )
    assert(b.semantic.size == RagLimits.default.maxSemanticEvidence)
    assert(
      b.semantic.forall(s => s.text.length <= RagLimits.default.maxSnippetChars && s.truncated)
    )
    assert(b.gaps.exists(_.code == "semantic_evidence_cap"))
  }

  test(
    "FAKES ONLY: under a tight budget all semantic context is dropped before any graph fact, and facts by descending priority"
  ) {
    val facts = (1 to 60).toList.map(i => fact(i, i % 3, pad = 40))
    val b     = build(facts, descs(5, 500), RagLimits.default.copy(contextTokenBudget = 2000))
    assert(
      b.graph.size < facts.size,
      "the budget must force graph drops for this test to mean anything"
    )
    assert(b.semantic.isEmpty)
    val kept    = b.graph.map(_.fact).toSet
    val dropped = facts.filterNot(kept.contains)
    assert(kept.map(_.priority).max <= dropped.map(_.priority).min)
    val budgetGaps = b.gaps.filter(_.code == "context_budget")
    assert(budgetGaps.take(5).forall(_.detail.startsWith("semantic description")))
    assert(budgetGaps.drop(5).forall(_.detail.startsWith("fact ")))
    assert(budgetGaps.size == 5 + dropped.size)
  }

  test(
    "FAKES ONLY: a derived fact whose input is dropped is dropped too, with a derived_input_missing gap"
  ) {
    val inputs  = List(fact(1, 2, pad = 3000), fact(2, 0))
    val derived =
      Fact.derived(ClaimType.Metric, List(alice.rid), "m_sum", Some("3"), Some(W), inputs, 0, "sum")
    val b = build(inputs :+ derived, Nil, RagLimits.default.copy(contextTokenBudget = 400))
    assert(!b.graph.exists(_.fact.attribute == "m_00001"))
    assert(!b.graph.exists(_.fact.attribute == "m_sum"))
    assert(b.gaps.exists(_.code == "derived_input_missing"))
    assert(b.graph.forall(g => g.derivedFromIds.forall(b.graphById.contains)))
  }

  // Regression RAG-P9-D6 (fixed by rag-engineer): EvidenceBuilder.build (`fit`) measured the prompt
  // form against contextTokenBudget with the INPUT gaps only, then appended one `context_budget` gap
  // per dropped item to the final bundle, so the bundle actually sent to the synthesis model
  // (RagBundle.promptJson) could exceed the budget many times over. `fit` now measures the final
  // gaps, bounded as the prompt bounds them.
  test(
    "Regression RAG-P9-D6: the bundle sent to the model, gaps included, fits contextTokenBudget"
  ) {
    val limits = RagLimits.default.copy(contextTokenBudget = 1000)
    val b      = build((1 to 300).toList.map(i => fact(i, 2, pad = 100)), Nil, limits)
    assert(EvidenceBuilder.estimateTokens(b.promptJson) <= limits.contextTokenBudget)
    // the budget was enforced by dropping facts, and the drops are recorded as gaps
    assert(b.graph.size < 300)
    assert(b.gaps.exists(_.code == "context_budget"))
  }

  test(
    "FAKES ONLY: end to end, a flooding semantic store and huge texts leave a bounded prompt bundle"
  ) {
    val e = env(
      ScriptedLlm(fixed(explainPlan)),
      semantic = AdvSemantic(descs(200, 50000))
    )
    val a = e.ask(QExplain)
    assert(a.status == AnswerStatus.Answered)
    val b = a.bundle.get
    assert(b.semantic.size <= RagLimits.default.maxSemanticEvidence)
    assert(b.semantic.forall(_.text.length <= RagLimits.default.maxSnippetChars))
    assert(EvidenceBuilder.estimateTokens(b.promptJson) <= RagLimits.default.contextTokenBudget)
    val sent = e.llm.synthRequests.head.untrustedData
    assert(sent.length <= 4 * RagLimits.default.contextTokenBudget + 4 * QExplain.length + 200)
  }

  test("FAKES ONLY: maxClaims claims are accepted; one more refuses the whole output") {
    def many(n: Int): LlmRequest => Reply = r =>
      val c = honestClaims(bundleOf(r)).head
      Right(claimsJson((1 to n).map { i =>
        val x = ujson.read(ujson.write(c)); x("claimId") = s"k$i"; x
      }))
    val ok = env(ScriptedLlm(fixed(breadthPlan), many(RagLimits.default.maxClaims))).ask(QBreadth)
    assert(ok.status == AnswerStatus.Answered && ok.claims.size == RagLimits.default.maxClaims)
    val e  = env(ScriptedLlm(fixed(breadthPlan), many(RagLimits.default.maxClaims + 1)))
    val no = e.ask(QBreadth)
    assert(no.abstentions.map(_.code) == List(AbstainCodes.SynthesisInvalid) && no.claims.isEmpty)
  }

  private val QPath =
    s"Is there a collaboration path between Alice Archer and $WeiOrcid in 2020-2021?"
  private val pathPlan =
    planObj(List("shortest_path"), List("Alice Archer"), orcids = List(WeiOrcid))

  test("FAKES ONLY: control: with an ample row limit the two-hop path through Chen Cao is found") {
    val a = env(ScriptedLlm(fixed(pathPlan))).ask(QPath)
    val b = a.bundle.get
    assert(b.graph.exists(g => g.fact.attribute == "path_length" && g.fact.value.contains("2")))
    assert(b.graph.exists(g => g.fact.attribute == "path_exists" && g.fact.value.contains("true")))
  }

  test(
    "FAKES ONLY: a coauthor list at the row limit makes the path search incomplete: a gap, no negative fact, a 'no path' claim refused"
  ) {
    val noPath: ujson.Value => List[ujson.Obj] = b =>
      val subs = List(alice.rid, weiW.rid).sorted(using IdOrder)
      List(
        claimObj(
          "no-path",
          "path",
          "There is no collaboration path between Alice Archer and Wei Zhang.",
          subs,
          "path_exists",
          Some("false"),
          Some(W),
          b("graphEvidence").arr.map(_("id").str).toList.take(3)
        )
      )
    val e = env(ScriptedLlm(fixed(pathPlan), honestPlus(noPath)), rowLimit = 2)
    val a = e.ask(QPath)
    val b = a.bundle.get
    assert(
      b.gaps.exists(g => g.code == "path_search_incomplete" && g.detail.contains("NOT established"))
    )
    assert(
      !b.graph.exists(g =>
        g.fact.attribute.startsWith("path_exists") || g.fact.attribute.startsWith("path_within")
      )
    )
    assert(a.graphReads.exists(_.truncated))
    assert(verdictOf(a, "no-path") == Verdict.Unsupported)
    assert(!presented(a.text).contains("no collaboration path"))
  }

  test(
    "FAKES ONLY: a node-expansion bound of 1 also makes the search incomplete rather than negative"
  ) {
    val e =
      env(ScriptedLlm(fixed(pathPlan)), limits = RagLimits.default.copy(maxNodeExpansions = 1))
    val b = e.ask(QPath).bundle.get
    assert(
      b.gaps.exists(g =>
        g.code == "path_search_incomplete" && g.detail.contains("node expansion bound 1")
      )
    )
    assert(!b.graph.exists(_.fact.attribute.startsWith("path_")))
  }

  test(
    "FAKES ONLY: a coauthor list cut by the row limit is reported as incomplete, never as the full list"
  ) {
    val q = "Who are the coauthors of Alice Archer in 2020-2021?"
    val e =
      env(ScriptedLlm(fixed(planObj(List("direct_coauthors"), List("Alice Archer")))), rowLimit = 2)
    val b      = e.ask(q).bundle.get
    val listed = b.graph.find(_.fact.attribute == "coauthors_listed").get
    assert(listed.fact.note.contains("NOT complete"))
    assert(b.gaps.exists(_.code == "coauthor_list_cut"))
  }

  test("FAKES ONLY: a graph deadline that has passed stops every read and the runtime abstains") {
    val e = env(ScriptedLlm(fixed(breadthPlan)), clock = FakeClock(step = 20000))
    val a = e.ask(QBreadth)
    assert(a.status == AnswerStatus.Abstained)
    assert(a.abstentions.map(_.code) == List(AbstainCodes.IdentityNotFound))
    assert(e.neptune.calls.isEmpty && e.llm.synthCalls == 0)
    assert(
      a.graphReads.nonEmpty && a.graphReads.forall(_.error.contains("graph deadline exceeded"))
    )
  }
