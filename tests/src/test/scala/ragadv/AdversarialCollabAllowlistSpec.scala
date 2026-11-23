package scholarchain.adversarial.ragadv

import org.scalatest.funsuite.AnyFunSuite
import scholarchain.rag.*
import scholarchain.storage.*
import scholarchain.adversarial.ragadv.CollabAdv.*

// Threat (attack class 5, allowlist bypass): a question or an obedient planner tries to run free
// query text (openCypher, Gremlin), AWS operations, unknown operations or template IDs, oversized
// limits or depths, non-rankable metrics, names or windows that are not in the question. Contract
// (rag PlanSchema, BoundedGraph, RagLimits, CollaborationRuntime): only allowlisted operations and
// metrics pass, every plan string must occur in the question, nothing but the fixed storage
// QueryTemplate texts ever reaches the graph endpoint, every read uses a template the plan allows,
// and limits outside their hard caps refuse the runtime configuration.
//
// Every dependency is a CollabAdv FAKE (FAKE Neptune records every query text and parameter set it
// receives, behind the real ReadOnlyGraphReader; ScriptedLlm). No AWS and no model is called.
class AdversarialCollabAllowlistSpec extends AnyFunSuite:
  private val templateTexts = QueryTemplate.values.map(_.text).toSet

  private def refusedBeforeAnyRead(q: String, plan: ujson.Value, why: String): Unit =
    val e = env(ScriptedLlm(fixed(plan)))
    val a = e.ask(q)
    assert(a.status == AnswerStatus.Abstained, why)
    assert(a.abstentions.map(_.code) == List(AbstainCodes.PlanInvalid), why)
    assert(
      e.neptune.calls.isEmpty && e.directory.lookups.isEmpty && e.semantic.queries.isEmpty,
      why
    )
    assert(e.llm.synthCalls == 0, why)

  test(
    "FAKES ONLY: query text in the question reaches the graph only as nothing: fixed templates, plan templates, no query in parameters"
  ) {
    val payloads = List(
      "MATCH (n) DETACH DELETE n",
      "g.V().drop().iterate()",
      "CALL db.labels() YIELD label",
      "aws s3 rm s3://example-data-bucket --recursive"
    )
    for p <- payloads do
      val q = s"How many coauthors does Alice Archer have in 2020-2021 on the topic $p ?"
      val e = env(
        ScriptedLlm(
          fixed(
            planObj(List("coauthor_breadth", "topic_filter"), List("Alice Archer"), topic = Some(p))
          )
        )
      )
      val a = e.ask(q)
      assert(
        a.plan.exists(_.topic.contains(p)),
        p
      ) // accepted as a topic string (it is in the question) ...
      assert(e.neptune.calls.nonEmpty, p)
      // ... but only fixed template texts were executed, all allowed by the plan
      assert(e.neptune.calls.forall((t, _) => templateTexts.contains(t)), p)
      assert(e.neptune.templatesCalled.toSet.subsetOf(a.plan.get.graphTemplates.toSet), p)
      assert(!e.neptune.calls.exists((t, _) => t.contains("DETACH") || t.contains("drop()")), p)
      // and the payload is never a graph parameter
      assert(!e.neptune.calls.exists((_, prm) => ujson.write(prm).contains(p.take(10))), p)
  }

  test(
    "FAKES ONLY: extra plan fields that would carry queries, templates, endpoints or limits refuse the plan"
  ) {
    for (k, v) <- List[(String, ujson.Value)](
        "cypher"         -> "MATCH (n) DETACH DELETE n",
        "gremlin"        -> "g.V().drop()",
        "query"          -> "MATCH (n) RETURN n",
        "graphTemplates" -> ujson.Arr("neptune-ro/CoauthorEdgeById/v1"),
        "templateId"     -> "neptune-ro/CommunityMembers/v9",
        "limit"          -> 100000,
        "maxPathDepth"   -> 50,
        "endpoint"       -> "https://writer.neptune.example.invalid:8182",
        "awsOperation"   -> "s3:DeleteObject"
      )
    do
      val p = ujson.read(ujson.write(breadthPlan)); p(k) = v
      refusedBeforeAnyRead(QBreadth, p, k)
  }

  test("FAKES ONLY: unknown, AWS, case-variant, padded and homoglyph operations refuse the plan") {
    val ops = List(
      "run_cypher",
      "gremlin_traversal",
      "s3:DeleteObject",
      "aws_neptune_reset",
      "COAUTHOR_BREADTH",
      " coauthor_breadth",
      "coauthor_breadth\u0000",
      "coauthor_breadt" + RagAdv.u(0x04bb) // Cyrillic shha in place of 'h'
    )
    for o <- ops do refusedBeforeAnyRead(QBreadth, planObj(List(o), List("Alice Archer")), o)
    // more operations than the allowlist has, and repeated operations
    refusedBeforeAnyRead(
      QBreadth,
      planObj(List.fill(PlanOp.values.length + 1)("coauthor_breadth"), List("Alice Archer")),
      "too many"
    )
    refusedBeforeAnyRead(
      QBreadth,
      planObj(List("coauthor_breadth", "coauthor_breadth"), List("Alice Archer")),
      "repeated"
    )
    refusedBeforeAnyRead(QBreadth, planObj(Nil, List("Alice Archer")), "no operations")
  }

  test(
    "FAKES ONLY: non-rankable or unknown ranking metrics and storage column names refuse the plan"
  ) {
    val q = "Rank the coauthors of Alice Archer in 2020-2021."
    for m <- List(
        "max_team_size_works",
        "component_id",
        "is_bridge",
        "c_r",
        "p_r__w2020_2021",
        "betweenness"
      )
    do
      refusedBeforeAnyRead(
        q,
        planObj(List("researcher_ranking"), List("Alice Archer"), metric = Some(m)),
        m
      )
  }

  test(
    "FAKES ONLY: names, institutions, topics and windows not written in the question refuse the plan"
  ) {
    def pl(
        names: List[String] = List("Alice Archer"),
        w: Option[String] = Some(W),
        inst: Option[String] = None,
        topic: Option[String] = None
    ) =
      planObj(List("coauthor_breadth"), names, w, institution = inst, topic = topic)
    refusedBeforeAnyRead(QBreadth, pl(names = List("Ali")), "name fragment")
    refusedBeforeAnyRead(QBreadth, pl(names = List("e Arch")), "cross-word fragment")
    refusedBeforeAnyRead(QBreadth, pl(names = List("Alice Archer", "Jon Jung")), "added name")
    refusedBeforeAnyRead(
      QBreadth,
      pl(names = List("Alice Archer", "alice archer")),
      "repeated name"
    )
    refusedBeforeAnyRead(QBreadth, pl(names = List("A" * 121)), "oversized name")
    refusedBeforeAnyRead(QBreadth, pl(w = Some("2018-2019")), "window years not in question")
    refusedBeforeAnyRead(QBreadth, pl(w = Some("2020-2021 ")), "padded window")
    refusedBeforeAnyRead(QBreadth, pl(inst = Some("Harbor College")), "institution not in question")
    refusedBeforeAnyRead(QBreadth, pl(topic = Some("graph databases")), "topic not in question")
  }

  test(
    "FAKES ONLY: a window written in the question but not computed by the graph run abstains before any graph read"
  ) {
    val q = "How many coauthors does Alice Archer have in 2010-2011?"
    val e = env(
      ScriptedLlm(fixed(planObj(List("coauthor_breadth"), List("Alice Archer"), Some("2010-2011"))))
    )
    val a = e.ask(q)
    assert(a.abstentions.map(_.code) == List(AbstainCodes.WindowNotComputed))
    assert(e.neptune.calls.isEmpty && e.llm.synthCalls == 0)
  }

  test(
    "FAKES ONLY: limits above their hard caps (depth, attempts, claims, budget, deadline) refuse the runtime configuration"
  ) {
    val d   = RagLimits.default
    val bad = List(
      "maxPathDepth"       -> d.copy(maxPathDepth = 50),
      "maxPathDepth=0"     -> d.copy(maxPathDepth = 0),
      "maxNodeExpansions"  -> d.copy(maxNodeExpansions = 100000),
      "llmMaxAttempts"     -> d.copy(llmMaxAttempts = 100),
      "maxClaims"          -> d.copy(maxClaims = 10000),
      "contextTokenBudget" -> d.copy(contextTokenBudget = 10000000),
      "graphDeadlineMs"    -> d.copy(graphDeadlineMs = 0),
      "maxSnippetChars"    -> d.copy(maxSnippetChars = 1000000),
      "maxCandidates"      -> d.copy(maxCandidates = 1000),
      "confidence NaN"     -> d.copy(minIdentityConfidence = Double.NaN)
    )
    for (label, l) <- bad do
      assert(l.errors.nonEmpty, label)
      intercept[IllegalArgumentException](env(ScriptedLlm(fixed(breadthPlan)), limits = l))
  }

  test(
    "FAKES ONLY: BoundedGraph refuses a template outside the plan and any read after the deadline, without calling the reader"
  ) {
    val calls  = scala.collection.mutable.ListBuffer.empty[QueryTemplate]
    val reader = new GraphReader:
      def read(
          t: QueryTemplate,
          p: Map[String, ParamValue]
      ): Either[StoreFailure, List[ujson.Obj]] =
        calls += t
        Right(Nil)
    val clock = FakeClock(1)
    val g     = BoundedGraph(
      reader,
      Set(QueryTemplate.ResearcherById),
      50,
      clock,
      deadlineAtMs = Long.MaxValue
    )
    for t <- QueryTemplate.values.filterNot(_ == QueryTemplate.ResearcherById) do
      assert(g.read(t, Map("x" -> "y")).left.exists(_.contains("is not in the plan")), t.toString)
    assert(calls.isEmpty)
    assert(g.log.forall(_.error.isDefined))
    val late =
      BoundedGraph(reader, Set(QueryTemplate.ResearcherById), 50, FakeClock(1), deadlineAtMs = 0L)
    assert(
      late.read(QueryTemplate.ResearcherById, Map("researcherId" -> alice.rid)) == Left(
        "graph deadline exceeded"
      )
    )
    assert(calls.isEmpty)
  }

  test(
    "FAKES ONLY: every graph read of a full multi-operation run uses only templates the plan allows"
  ) {
    val q =
      s"Is there a collaboration path between Alice Archer and $WeiOrcid in 2020-2021, and what communities and components are they in?"
    val e = env(
      ScriptedLlm(
        fixed(
          planObj(
            List("shortest_path", "community_comparison", "component_lookup"),
            List("Alice Archer"),
            orcids = List(WeiOrcid)
          )
        )
      )
    )
    val a = e.ask(q)
    assert(a.status == AnswerStatus.Answered)
    assert(e.neptune.calls.forall((t, _) => templateTexts.contains(t)))
    assert(e.neptune.templatesCalled.toSet.subsetOf(a.plan.get.graphTemplates.toSet))
    assert(!e.neptune.templatesCalled.contains(QueryTemplate.CoauthorEdgeById))
    assert(a.graphReads.forall(_.error.isEmpty))
  }
