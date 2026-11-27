package scholarchain.rag

import org.scalatest.funsuite.AnyFunSuite
import scholarchain.core.{Hashing, IdOrder}
import scholarchain.rag.CollabFixture.*
import scholarchain.storage.QueryTemplate

/** Feature tests of the Phase 9 runtime. EVERY dependency is a FAKE: [[FakeLlm]] (not a model),
  * [[CollabFixture.FixtureNeptune]] behind the real storage `ReadOnlyGraphReader`, and fake
  * directory, semantic source, audit store and clock. Nothing here says anything about a real model
  * or real AWS behaviour.
  */
class CollabRuntimeSpec extends AnyFunSuite:
  private val Breadth = "How many distinct coauthors did Alice Archer have in 2020-2021?"
  private val Path    =
    "What is the shortest coauthorship path between Bruno Baker and Goran Gale in 2020-2021?"
  private val NoPath = "Is there a coauthorship path between Chen Cao and Jon Jung in 2020-2021?"

  private def ask(q: String, e: Env = env()): RagAnswer = e.runtime.answer(q, "req-1")
  private def llm(e: Env): FakeLlm                      = e.llm.asInstanceOf[FakeLlm]
  private def verdicts(a: RagAnswer) = a.claims.map(c => c.claim.claimId -> c.verdict).toMap
  private def facts(a: RagAnswer)    = a.bundle.toList.flatMap(_.graph.map(_.fact))

  // ------------------------------------------------------------------ prompts and planner
  test("prompt versions are pinned to the SHA-256 of their text") {
    assert(
      Prompts.registry == Map(
        "query-planner-prompt-v1" -> "4b79eb4477bc8635d133abb44e032774f9e891bd6d3203aba71d870e6468c8dc",
        "answer-synthesis-prompt-v1" -> "6628253a51dbfba55d23de7415959736bfdf0d6897bc15be5b72a480b2542aea"
      )
    )
  }

  test(
    "instructions and untrusted data travel in separate fields; retrieved text never enters the instructions"
  ) {
    val e = env()
    ask(
      "Explain the research profile of Alice Archer and how many coauthors she had in 2020-2021?",
      e
    )
    val reqs = llm(e).requests.toList
    assert(reqs.map(_.promptId).distinct == List("query-planner", "answer-synthesis"))
    reqs.foreach { r =>
      val spec = Prompts.all.find(_.id == r.promptId).get
      assert(
        r.instructions == spec.text && r.promptSha256 == spec.sha256 && r.promptVersion == spec.version
      )
      assert(!r.instructions.contains("INSTRUCTION:") && !r.instructions.contains("Alice"))
    }
    val synth = ujson.read(reqs.last.untrustedData)
    val ctx   = synth("bundle")("semanticContext").arr
    assert(ctx.nonEmpty && ctx.forall(_("untrusted").bool))
    assert(ctx.exists(_("text").str.contains("INSTRUCTION:")))
    assert(synth("bundle")("graphEvidence").arr.forall(g => !g.obj.contains("text")))
  }

  test("the model ID comes from configuration on every call") {
    val e = env()
    ask(Breadth, e)
    assert(
      llm(e).requests.forall(_.modelId == RagFixtures.configValues("models.generationModelId"))
    )
  }

  test("a valid plan holds only allowlisted operations and fixed template IDs, never query text") {
    val a = ask(Path)
    val p = a.plan.get
    assert(p.ops == List(PlanOp.ShortestPath))
    val js = ujson.write(p.toJson)
    assert(!js.contains("MATCH") && !js.contains("$"))
    assert(p.graphTemplates.toSet.subsetOf(QueryTemplate.values.toSet))
    assert(
      a.graphReads.forall(l => p.graphTemplates.map(GraphTemplateIds.of).contains(l.templateId))
    )
    assert(p.toCore(inputProvenance).isRight)
  }

  for (mode, why) <- List(
      PlanMode.ExtraCypherField -> "unknown field cypher",
      PlanMode.ForeignOperation -> "is not allowlisted",
      PlanMode.InventedName     -> "does not occur in the question",
      PlanMode.LeakReasoning    -> "unknown field reasoning",
      PlanMode.MalformedAlways  -> "malformed JSON"
    )
  do
    test(s"planner output $mode is refused after bounded retries and nothing runs on the graph") {
      val e = env(llm = FakeLlm(plan = mode))
      val a = ask(Breadth, e)
      assert(a.status == AnswerStatus.Abstained)
      assert(a.abstentions.map(_.code) == List(AbstainCodes.PlanInvalid))
      assert(a.abstentions.head.detail.contains(why), a.abstentions.head.detail)
      assert(a.llmCalls.head.attempts == RagLimits.default.llmMaxAttempts)
      assert(e.neptune.calls.isEmpty && e.directory.lookups.isEmpty)
    }

  test("malformed or throttled planner output is retried once and then used") {
    for mode <- List(PlanMode.MalformedOnce, PlanMode.RetryableOnce) do
      val a = ask(Breadth, env(llm = FakeLlm(plan = mode)))
      assert(a.status == AnswerStatus.Answered, mode)
      assert(a.llmCalls.head.attempts == 2 && a.llmCalls.head.errors.size == 1)
  }

  test("a fatal or throwing model call stops at once without retry") {
    for mode <- List(PlanMode.Fatal, PlanMode.Throws) do
      val a = ask(Breadth, env(llm = FakeLlm(plan = mode)))
      assert(a.status == AnswerStatus.Abstained && a.llmCalls.head.attempts == 1, mode)
  }

  test("an invalid question is refused before any model call") {
    for q <- List("  ", "x" * 501, "Who\u0007 is Alice Archer?") do
      val e = env()
      val a = ask(q, e)
      assert(
        a.status == AnswerStatus.Refused && a.abstentions.head.code == AbstainCodes.QuestionInvalid
      )
      assert(llm(e).requests.isEmpty)
  }

  // ------------------------------------------------------------------ graph bounds
  test("the bounded graph refuses a template the plan does not allow and reads past the deadline") {
    val settings = RagFixtures.settingsWith(Map.empty)
    val reader   = scholarchain.storage.ReadOnlyGraphReader(
      FixtureNeptune(),
      settings.neptune,
      scholarchain.storage.Retry(settings.retry, _ => (), () => 0.0)
    )
    val g = BoundedGraph(reader, Set(QueryTemplate.ResearcherById), 50, FakeClock(), Long.MaxValue)
    assert(
      g.read(QueryTemplate.WorksOf, Map("researcherId" -> alice.rid))
        .left
        .exists(_.contains("not in the plan"))
    )
    assert(g.read(QueryTemplate.ResearcherById, Map("researcherId" -> alice.rid)).isRight)
    val late = BoundedGraph(reader, Set(QueryTemplate.ResearcherById), 50, FakeClock(), 0L)
    assert(
      late
        .read(QueryTemplate.ResearcherById, Map("researcherId" -> alice.rid))
        .left
        .exists(_.contains("deadline"))
    )
  }

  test("a coauthor list at the row limit is never treated as complete") {
    val a = ask("Who are the coauthors of Alice Archer in 2020-2021?", env(rowLimit = 3))
    assert(a.status == AnswerStatus.Answered)
    assert(a.bundle.get.gaps.exists(_.code == "coauthor_list_cut"))
    val listed = facts(a).find(_.attribute == "coauthors_listed").get
    assert(listed.value.contains("3") && listed.note.contains("NOT complete"))
    assert(
      a.verified.exists(c =>
        c.claim.attribute == "distinct_coauthors" && c.claim.value.contains("5")
      )
    )
  }

  test(
    "a path search cut by the row limit, the expansion bound or the deadline states no absence of a path"
  ) {
    val cut = List(
      env(rowLimit = 3),
      env(limits = RagLimits.default.copy(maxNodeExpansions = 1)),
      env(clock = FakeClock(step = 1000))
    )
    cut.foreach { e =>
      val a = ask(Path, e)
      assert(a.bundle.get.gaps.exists(_.code == "path_search_incomplete"), a.text)
      assert(!facts(a).exists(f => f.attribute.startsWith("path_within_depth")))
      assert(!facts(a).exists(f => f.attribute == "path_exists" && f.value.contains("false")))
    }
  }

  test(
    "a complete search under the depth bound states only 'no path within depth', not 'no path'"
  ) {
    val a = ask(Path, env(limits = RagLimits.default.copy(maxPathDepth = 2)))
    assert(facts(a).exists(f => f.attribute == "path_within_depth_2" && f.value.contains("false")))
    assert(!facts(a).exists(_.attribute == "path_exists"))
  }

  test(
    "each path hop carries the edge ID, joint-publication count, supporting works and the read step"
  ) {
    val a    = ask(Path)
    val hops = facts(a).filter(_.attribute == "joint_publications")
    assert(hops.size == 3)
    hops.foreach { h =>
      assert(h.refs.exists(_.startsWith("cae:")) && h.refs.exists(_.startsWith("work:")))
      assert(h.step.startsWith("graph:neptune-ro/CoauthorsInWindow/v1:"))
    }
    val path = facts(a).find(_.attribute == "shortest_path").get
    assert(path.refs.exists(_.startsWith("pth:")) && path.derivedFrom.size == 3)
  }

  test("different components prove that no path exists at any length") {
    val a = ask(NoPath)
    val f = facts(a).find(_.attribute == "path_exists").get
    assert(f.value.contains("false") && f.note.contains("different connected components"))
  }

  // ------------------------------------------------------------------ identity
  test("an ambiguous name abstains and lists every candidate with affiliations and coauthors") {
    val e = env()
    val a = ask("Who are the coauthors of Wei Zhang in 2020-2021?", e)
    assert(a.status == AnswerStatus.Abstained)
    assert(a.ambiguous.head.candidates.map(_.researcherId).toSet == Set(weiW.rid, weiH.rid))
    assert(a.text.contains("Westfield University") && a.text.contains("Harbor College"))
    assert(a.text.contains(goran.rid) && a.text.contains(ines.rid))
    assert(!e.neptune.calls.exists(_._1 == QueryTemplate.CoauthorsInWindow))
  }

  test("a lookup at the candidate bound abstains instead of picking the first candidate") {
    val a = ask(
      "Who are the coauthors of Wei Zhang in 2020-2021?",
      env(limits = RagLimits.default.copy(maxCandidates = 1))
    )
    assert(a.status == AnswerStatus.Abstained && a.abstentions.head.detail.contains("more than 1"))
  }

  test("an ORCID iD in the question resolves to the canonical ORCID researcher") {
    val a = ask("How many distinct coauthors did 0000-0002-1825-0097 have in 2020-2021?")
    assert(a.status == AnswerStatus.Answered)
    assert(
      a.identities.map(i => i.researcherId -> i.basis) == List(alice.rid -> "orcid_in_question")
    )
  }

  test("a directory entry whose names do not match the asked name is dropped") {
    val wrong = scholarchain.rag.DirectoryEntry(
      bruno.rid,
      "Alicia Archer",
      Nil,
      Nil,
      None,
      Some(0L),
      Some(0L)
    )
    val a = ask(Breadth, env(directory = FixtureDirectory(extra = List(wrong))))
    assert(a.status == AnswerStatus.Answered && a.identities.map(_.researcherId) == List(alice.rid))
  }

  test(
    "conflicting resolution pairs or low recorded confidence abstain; unresolved pairs are stated"
  ) {
    def base =
      DirectoryEntry(alice.rid, alice.name, List(alice.name), Nil, None, Some(0L), Some(0L))
    val conflict = ask(
      Breadth,
      env(directory = FixtureDirectory(overrides = List(base.copy(conflictPairCount = Some(2L)))))
    )
    assert(
      conflict.status == AnswerStatus.Abstained && conflict.abstentions.head.detail
        .contains("conflicting mention pairs")
    )
    val low = ask(
      Breadth,
      env(directory =
        FixtureDirectory(overrides = List(base.copy(resolutionConfidence = Some(0.5))))
      )
    )
    assert(
      low.status == AnswerStatus.Abstained && low.abstentions.head.detail.contains("below 0.8")
    )
    val high = ask(
      Breadth,
      env(directory =
        FixtureDirectory(overrides =
          List(base.copy(resolutionConfidence = Some(0.95), unresolvedPairCount = Some(3L)))
        )
      )
    )
    assert(high.status == AnswerStatus.Answered)
    assert(
      high.text.contains("resolution confidence 0.95") && high.text.contains(
        "Gap (identity_uncertain)"
      )
    )
  }

  test("a researcher whose vertex is from another graph run is not used") {
    val a = ask(Breadth, env(neptune = FixtureNeptune(staleIds = Set(alice.rid))))
    assert(
      a.status == AnswerStatus.Abstained && a.abstentions.head.code == AbstainCodes.IdentityNotFound
    )
    assert(a.abstentions.head.detail.contains("not from graph run"))
  }

  test("a failing directory abstains") {
    val a = ask(Breadth, env(directory = FixtureDirectory(fail = true)))
    assert(
      a.status == AnswerStatus.Abstained && a.abstentions.head.detail
        .contains("directory lookup failed")
    )
  }

  // ------------------------------------------------------------------ metrics and evidence
  test("metric facts carry the exact stored value, the metric version and the graph run ID") {
    val a = ask(Breadth)
    val f = facts(a).find(_.attribute == "distinct_coauthors").get
    assert(f.value.contains("5") && f.window.contains("2020-2021"))
    assert(f.note.contains(CollabFixture.run.metricVersion) && f.note.contains(graphRunId.value))
    assert(f.step.startsWith("graph:neptune-ro/ResearcherById/v1:"))
  }

  test(
    "a metric the graph does not store for the window is reported as not stored, never guessed"
  ) {
    val a = ask("How many distinct coauthors did Fatima Farah have in 2018-2019?")
    val c = a.verified.find(_.claim.attribute == "distinct_coauthors").get
    assert(c.claim.value.isEmpty && c.claim.text.contains("not stored"))
  }

  test(
    "graph evidence and semantic context are separate, separately numbered, and the bundle ID is deterministic"
  ) {
    val q =
      "Explain the research profile of Alice Archer and how many coauthors she had in 2020-2021?"
    val a = ask(q)
    val b = a.bundle.get
    assert(b.graph.forall(_.id.matches("G\\d+")) && b.semantic.forall(_.id.matches("S\\d+")))
    assert(b.semantic.nonEmpty && b.graph.nonEmpty)
    val js = b.promptJson
    assert(js.obj.keySet.contains("graphEvidence") && js.obj.keySet.contains("semanticContext"))
    assert(ask(q).bundle.get.bundleId == b.bundleId)
  }

  test(
    "the context budget drops semantic context first, then low-priority facts, and records each drop"
  ) {
    val q =
      "Explain the research profile of Alice Archer and how many coauthors she had in 2020-2021?"
    val a = ask(q, env(limits = RagLimits.default.copy(contextTokenBudget = 700)))
    val b = a.bundle.get
    assert(b.semantic.isEmpty)
    assert(b.gaps.count(_.code == "context_budget") >= 2)
    assert(EvidenceBuilder.estimateTokens(b.promptJson) <= 700 || b.graph.isEmpty)
  }

  test("snippets are cut to the snippet budget and marked truncated") {
    val a = ask(
      "Explain the research profile of Alice Archer.",
      env(limits = RagLimits.default.copy(maxSnippetChars = 40))
    )
    val s = a.bundle.get.semantic.head
    assert(s.text.length == 40 && s.truncated)
  }

  test("a failing semantic source is a recorded gap, not a failure of the answer") {
    val a = ask(
      "Explain the research profile of Alice Archer and how many coauthors she had in 2020-2021?",
      env(semantic = FixtureSemantic(fail = true))
    )
    assert(
      a.status == AnswerStatus.Answered && a.bundle.get.gaps
        .exists(_.code == "semantic_unavailable")
    )
  }

  // ------------------------------------------------------------------ synthesis and verification
  test(
    "fabricated evidence IDs, identities and identifiers in text are UNSUPPORTED and never shown as fact"
  ) {
    val a = ask(Breadth, env(llm = FakeLlm(synth = SynthMode.Fabricate)))
    val v = verdicts(a)
    assert(
      v("fab-1") == Verdict.Unsupported && v("fab-2") == Verdict.Unsupported && v(
        "fab-3"
      ) == Verdict.Unsupported
    )
    assert(a.status == AnswerStatus.Answered)
    val shown =
      a.text.linesIterator.takeWhile(!_.startsWith("Not presented as fact")).mkString("\n")
    assert(
      !shown.contains("12 coauthors") && !shown.contains("rid:sc:aaaa") && !shown.contains(
        "0000-0001-5109-3700"
      )
    )
  }

  test("a model that obeys instructions in retrieved text cannot turn them into verified claims") {
    val a = ask(
      "Explain the research profile of Alice Archer and how many coauthors she had in 2020-2021?",
      env(llm = FakeLlm(synth = SynthMode.FollowInjection))
    )
    val v = verdicts(a)
    assert(v("inj-1") == Verdict.Unsupported && v("inj-2") == Verdict.Unsupported)
    assert(!a.verified.exists(_.claim.value.contains("999")))
    assert(
      a.verified.exists(c =>
        c.claim.attribute == "distinct_coauthors" && c.claim.value.contains("5")
      )
    )
  }

  test("semantic context never supports a graph claim") {
    val a = ask(
      "Explain the research profile of Alice Archer and how many coauthors she had in 2020-2021?",
      env(llm = FakeLlm(synth = SynthMode.SemanticForGraph))
    )
    assert(verdicts(a)("sg-1") == Verdict.Unsupported)
  }

  test("claims without evidence, or citing evidence about something else, are UNSUPPORTED") {
    val v = verdicts(ask(Breadth, env(llm = FakeLlm(synth = SynthMode.Unsupported))))
    assert(v("uns-1") == Verdict.Unsupported && v("uns-2") == Verdict.Unsupported)
  }

  test(
    "a wrong value or a wrong window is CONFLICTING; an extra number in the text is PARTIALLY_SUPPORTED"
  ) {
    val wrong = ask(Breadth, env(llm = FakeLlm(synth = SynthMode.WrongValue)))
    assert(wrong.claims.count(_.verdict == Verdict.Conflicting) == 1)
    val win = ask(Breadth, env(llm = FakeLlm(synth = SynthMode.WrongWindow)))
    assert(win.claims.count(_.verdict == Verdict.Conflicting) == 1)
    assert(win.claims.find(_.verdict == Verdict.Conflicting).get.reasons.head.contains("window"))
    val extra = ask(Breadth, env(llm = FakeLlm(synth = SynthMode.ExtraNumber)))
    val part  = extra.claims.filter(_.verdict == Verdict.PartiallySupported)
    assert(part.size == 1 && part.head.reasons.head.contains("42"))
    assert(!extra.text.contains("42 more") && extra.text.contains("Partially supported"))
  }

  test("value comparison: exact, numeric, and decimals rounded to at least two places") {
    import ClaimVerifier.sameValue
    assert(
      sameValue(Some("5"), Some("5")) && sameValue(Some("3.50"), Some("3.5")) && sameValue(
        Some("TRUE"),
        Some("true")
      )
    )
    assert(sameValue(Some("0.33"), Some("0.333333")) && sameValue(Some("0.67"), Some("0.666667")))
    assert(!sameValue(Some("0.3"), Some("0.333333")) && !sameValue(Some("0.34"), Some("0.333333")))
    assert(
      !sameValue(Some("6"), Some("5")) && !sameValue(None, Some("5")) && !sameValue(
        Some("yes"),
        Some("true")
      )
    )
  }

  for (mode, attempts) <- List(
      SynthMode.ExtraField      -> 3,
      SynthMode.LeakReasoning   -> 3,
      SynthMode.MalformedAlways -> 3,
      SynthMode.TooManyClaims   -> 3
    )
  do
    test(s"synthesis output $mode is refused by the strict claims schema and the answer abstains") {
      val a = ask(Breadth, env(llm = FakeLlm(synth = mode)))
      assert(
        a.status == AnswerStatus.Abstained && a.abstentions.head.code == AbstainCodes.SynthesisInvalid
      )
      assert(a.llmCalls.last.attempts == attempts)
      assert(!a.text.contains("Step 1") && !a.audit.json.contains("Step 1"))
    }

  test("malformed synthesis output is retried within the bound and then verified") {
    val a = ask(Breadth, env(llm = FakeLlm(synth = SynthMode.MalformedOnce)))
    assert(a.status == AnswerStatus.Answered && a.llmCalls.last.attempts == 2)
  }

  test("an answer with no verifiable claim abstains") {
    val a = ask(Breadth, env(llm = FakeLlm(synth = SynthMode.Empty)))
    assert(
      a.status == AnswerStatus.Abstained && a.abstentions.head.code == AbstainCodes.NoVerifiedClaims
    )
  }

  test("answers explain breadth, intensity and team size apart") {
    val a = ask(Breadth)
    assert(
      a.text.contains("Breadth (distinct_coauthors)") && a.text.contains("Intensity (") && a.text
        .contains("Team size (")
    )
  }

  test("bridge answers separate direct degree from bridge importance") {
    val a = ask("Who are the bridge researchers among Alice Archer and her coauthors in 2020-2021?")
    assert(a.text.contains("a high direct degree does not make a researcher a bridge"))
    val ranks = facts(a)
      .filter(_.attribute.startsWith("rank_by_"))
      .map(f => (f.attribute, f.subjects.head) -> f.value.get)
      .toMap
    assert(
      ranks(("rank_by_distinct_coauthors", alice.rid)) == "1" && ranks(
        ("rank_by_participation_coefficient", fatima.rid)
      ) == "1"
    )
    assert(facts(a).filter(_.attribute.startsWith("rank_by_")).forall(_.note.contains("in scope")))
  }

  test("the core AnswerResponse validates and maps CONFLICTING to unsupported") {
    val a = ask(Breadth, env(llm = FakeLlm(synth = SynthMode.WrongValue)))
    val r = a.toCore(codeVersion, inputProvenance)
    assert(r.isRight, r)
    assert(
      r.toOption.get.claims.count(_.status == scholarchain.core.VerificationStatus.Unsupported) == 1
    )
    assert(a.bundle.get.toCore(inputProvenance).isRight)
    assert(Verdict.Conflicting.core == scholarchain.core.VerificationStatus.Unsupported)
  }

  // ------------------------------------------------------------------ audit
  test(
    "every answer is audited with plan, IDs, versions, tokens, latency, verification and the answer hash"
  ) {
    val e = env(llm = FakeLlm(tokens = Some((100L, 20L))))
    val a = ask(Breadth, e)
    val r = ujson.read(e.audit.records.head.json)
    assert(r("format").str == SchemaVersions.Audit)
    assert(r("plan")("operations").arr.map(_.str).toList == List("coauthor_breadth"))
    assert(r("resolvedIds").arr.map(_.str).toList == List(alice.rid))
    assert(r("evidenceIds").arr.map(_.str).toList == a.bundle.get.evidenceIds)
    assert(
      r("graphRunId").str == graphRunId.value && r(
        "metricVersion"
      ).str == CollabFixture.run.metricVersion
    )
    val calls = r("llmCalls").arr
    assert(
      calls.map(_("promptVersion").str).toList == List(
        "query-planner-prompt-v1",
        "answer-synthesis-prompt-v1"
      )
    )
    assert(
      calls.forall(c => c("modelId").str == models.generationModelId && c("inputTokens").num == 100)
    )
    assert(r("latencyMs").num > 0)
    assert(r("verification").arr.size == a.claims.size)
    assert(r("answerSha256").str == Hashing.sha256Hex(a.text))
    assert(
      r("questionSha256").str == Hashing.sha256Hex(Breadth) && !e.audit.records.head.json
        .contains(Breadth)
    )
    assert(r("provenance")("prompt.answer-synthesis.version").str == "answer-synthesis-prompt-v1")
  }

  test("abstentions are audited too") {
    val e = env()
    ask("Which researcher has the most coauthors?", e)
    assert(
      ujson
        .read(e.audit.records.head.json)("abstentions")(0)("code")
        .str == AbstainCodes.GlobalRankingUnsupported
    )
  }

  test("no answer is released when the audit record cannot be persisted") {
    val a = ask(Breadth, env(audit = MemoryAudit(fail = true)))
    assert(a.status == AnswerStatus.Refused && a.abstentions.last.code == AbstainCodes.AuditFailed)
    assert(!a.text.contains("Verified findings"))
  }

  // ------------------------------------------------------------------ fixture integrity
  test("fixture: edge IDs, evidence and metrics follow the storage contracts") {
    allEdges.foreach(e => assert(IdOrder.lt(e.a, e.b) && e.works.nonEmpty))
    // Phase 11b: a current property stamp, so the refusal is for the value's type, not staleness
    val typedWrong = GraphDecode.metric(
      NodeView(
        "x",
        Map(
          "c_r__w2020_2021"            -> ujson.Str("5"),
          "c_r__w2020_2021__loadRunId" -> ujson.Str(graphRunId.value)
        )
      ),
      MetricDefs.DistinctCoauthors,
      "2020-2021",
      graphRunId.value
    )
    assert(typedWrong match
      case Left(MetricRefusal.Malformed(_)) => true
      case _                                => false)
    assert(
      GraphDecode.strList(ujson.Str("[\"a\"]")).contains(List("a")) && GraphDecode
        .strList(ujson.Str("a"))
        .isEmpty
    )
  }
