package scholarchain.services

import org.scalatest.funsuite.AnyFunSuite
import scholarchain.rag.*

/** Evidence and explain APIs, and the full query-to-evidence lifecycle. FAKES only: the real Phase
  * 9 runtime over [[FakeModel]], [[FakeGraph]], [[FakeDirectory]], [[EmptySemantic]],
  * [[MemoryAudit]] and [[StepClock]]. Nothing here was run against AWS or a model.
  */
class EvidenceExplainSpec extends AnyFunSuite:
  import Harness.*

  // ------------------------------------------------------------------ required: lifecycle with fakes
  test("full query-to-evidence lifecycle: query, job, result, every cited evidence item, explain") {
    val audit = MemoryAudit()
    withApp(QueryEngine.runtime(Fx.runtime(audit = audit))) { h =>
      // 1. async submit with an idempotency key
      val sub = h.ask(Fx.Breadth, "async", Seq("Idempotency-Key" -> "lifecycle-1"))
      assert(sub.status == 202)
      val jobId = sub.json("jobId").str
      val qid   = sub.json("queryId").str
      // 2. job reaches succeeded
      val job = h.awaitJob(jobId)
      assert(job("state").str == "succeeded")
      // 3. result
      val res = h.get(s"/v1/jobs/$jobId/result", Auth)
      assert(res.status == 200)
      val ans = res.json
      assert(ans("status").str == "answered" && ans("queryId").str == qid)
      // 4. every cited evidence ID resolves, with provenance and a pointer
      val cited = ans("answer")("claims").arr.flatMap(_("evidenceIds").arr.map(_.str)).distinct
      assert(cited.nonEmpty)
      for id <- cited do
        val ev = h.get(s"/v1/evidence/$id", Auth)
        assert(ev.status == 200, id)
        val e = ev.json
        assert(e("evidenceId").str == id)
        assert(e("queryId").str == qid)
        assert(e("kind").str == "graph_fact")
        assert(e("sourceUri").str.startsWith(s"graph://${Fx.runId.value}/"))
        assert(e("pointer")("graphPath").arr.map(_.str).contains(Fx.alice))
        assert(e("pointer")("retrievalStep").str.startsWith("graph:neptune-ro/ResearcherById"))
        assert(e("provenance")("graphRunId").str == Fx.runId.value)
        assert(e("provenance")("input.datasetId").str == "example-dataset")
        assert(e("content")("summary").str.contains("="))
      // every evidence item listed with the answer resolves too
      for e <- ans("evidence").arr do assert(h.get(e("link").str, Auth).status == 200)
      // 5. explain
      val ex = h.get(s"/v1/explain/$qid", Auth)
      assert(ex.status == 200)
      val x = ex.json
      assert(x("queryPlan")("operations").arr.map(_.str).toList == List("coauthor_breadth"))
      assert(
        x("stagesExecuted").arr.map(_.str).toList ==
          List(
            "validate",
            "plan",
            "resolve_and_read_graph",
            "evidence_bundle",
            "synthesis",
            "verification",
            "audit"
          )
      )
      assert(
        x("promptVersions").arr.map(_("promptVersion").str).toSet ==
          Set(Prompts.Planner.version, Prompts.Synthesis.version)
      )
      assert(x("modelVersions").arr.forall(_("modelId").str == "fake-model-not-a-model"))
      assert(
        x("evidenceIds").arr.map(_.str).toSet == ans("evidence").arr.map(_("evidenceId").str).toSet
      )
      assert(x("scoreComponents").arr.forall(_("score").num == 1.0))
      assert(x("counters")("llmCalls").num == 2)
      assert(x("counters")("inputTokens").num == 110)
      assert(x("counters")("graphReads").num >= 1)
      assert(x("verification")("status").str == "verified")
      assert(x("verification")("verifierVersion").str == "claim-verifier-v2")
      assert(x("audit")("status").str == "persisted")
      assert(x("audit")("ref").str == s"audit:$qid")
      // 6. the audit fake holds exactly one record for this query
      assert(audit.records.map(_.requestId).toList == List(qid))
      // 7. the idempotent replay returns the same job
      val again = h.ask(Fx.Breadth, "async", Seq("Idempotency-Key" -> "lifecycle-1"))
      assert(again.json("jobId").str == jobId)
      assert(audit.records.size == 1)
    }
  }

  test("explain returns no hidden chain-of-thought and no prompt or model text") {
    withApp(QueryEngine.runtime(Fx.runtime())) { h =>
      val qid = h.ask(Fx.Breadth).json("queryId").str
      val ex  = h.get(s"/v1/explain/$qid", Auth)
      val x   = ex.json
      assert(x("reasoning").str.startsWith("not recorded"))
      assert(!ex.body.contains(Prompts.Planner.text.take(40)))
      assert(!ex.body.contains(Prompts.Synthesis.text.take(40)))
      assert(!ex.body.contains("zebrawording"))
      assert(!x.obj.contains("chainOfThought"))
      assert(!x("queryPlan").obj.contains("question"))
    }
  }

  // ------------------------------------------------------------------ required: missing evidence
  test("missing evidence is 404 evidence_not_found; a malformed ID is 400") {
    withApp(QueryEngine.runtime(Fx.runtime())) { h =>
      val qid          = h.ask(Fx.Breadth).json("queryId").str
      val missingLocal = h.get(s"/v1/evidence/$qid.G999", Auth)
      assert(missingLocal.status == 404 && missingLocal.errorCode == "evidence_not_found")
      val missingQuery = h.get(s"/v1/evidence/q-${"a" * 32}.G1", Auth)
      assert(missingQuery.status == 404 && missingQuery.errorCode == "evidence_not_found")
      val semantic = h.get(s"/v1/evidence/$qid.S1", Auth)
      assert(semantic.status == 404)
      for bad <- List("G1", "q-123.G1", s"$qid.X1", s"$qid.G0", s"$qid.G1;drop") do
        val r = h.get(s"/v1/evidence/${java.net.URLEncoder.encode(bad, "UTF-8")}", Auth)
        assert(r.status == 400, bad)
        assert(r.errorCode == "invalid_id")
    }
  }

  test("explain of an unknown query is 404; of a running query 409") {
    val gate = java.util.concurrent.CountDownLatch(1)
    val eng  = StubEngine { (_, id) =>
      gate.await(5, java.util.concurrent.TimeUnit.SECONDS)
      Answers.make(AnswerStatus.Answered, queryId = id)
    }
    withApp(eng) { h =>
      assert(h.get(s"/v1/explain/q-${"b" * 32}", Auth).errorCode == "query_not_found")
      assert(h.get("/v1/explain/nope", Auth).errorCode == "invalid_id")
      val qid = h.ask(Fx.Breadth, "async").json("queryId").str
      val r   = h.get(s"/v1/explain/$qid", Auth)
      assert(r.status == 409 && r.errorCode == "job_not_ready")
      gate.countDown()
    }
  }

  test("an abstained answer keeps its evidence and provenance but no claims") {
    // a window the run did not compute: the runtime abstains before reading the graph
    val q    = "How broad was Alice Archer's collaboration in 2014-2015?"
    val plan =
      """{"operations":["coauthor_breadth"],"researcherNames":["Alice Archer"],"window":"2014-2015"}"""
    withApp(QueryEngine.runtime(Fx.runtime(llm = FakeModel(plan = plan)))) { h =>
      val j = h.ask(q).json
      assert(j("status").str == "abstained")
      assert(j("abstentions")(0)("code").str == AbstainCodes.WindowNotComputed)
      assert(j("answer")("claims").arr.isEmpty)
      assert(j("provenance")("graph.runId").str == Fx.runId.value)
      val x = h.get(s"/v1/explain/${j("queryId").str}", Auth).json
      assert(x("verification")("status").str == "not_run")
      assert(!x("stagesExecuted").arr.map(_.str).contains("synthesis"))
    }
  }
