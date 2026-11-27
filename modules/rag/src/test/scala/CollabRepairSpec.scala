package scholarchain.rag

import scala.collection.mutable
import org.scalatest.funsuite.AnyFunSuite
import scholarchain.core.{Ids, SourceType, VerificationStatus}
import scholarchain.rag.CollabFixture.*
import scholarchain.storage.*

/** Feature tests of the Phase 9 review repairs (B1-B3, M1-M5, m1-m5, n1, redaction). EVERY
  * dependency is a FAKE: [[ScriptedFake]] (FakeLlm's rule planner plus a scripted synthesizer, not
  * a model), the fixture Neptune endpoint behind the real storage reader, and fake directories,
  * readers, clocks and audit stores defined here. No AWS service and no model is called.
  */
class CollabRepairSpec extends AnyFunSuite:
  private val W       = "2020-2021"
  private val Breadth = "How many distinct coauthors did Alice Archer have in 2020-2021?"
  private val Explain = "Explain the research profile of Alice Archer."

  /** FAKE LLM, NOT A MODEL: FakeLlm's planner (optionally edited) and a synthesizer scripted over
    * the bundle it is sent. `planRaw` replaces the planner output entirely.
    */
  final class ScriptedFake(
      planEdit: ujson.Obj => Unit = _ => (),
      synth: ujson.Value => String = b => claims(FakeLlm().wellFormedClaims(b)),
      planRaw: Option[String] = None
  ) extends LlmPort:
    val requests = mutable.ListBuffer.empty[LlmRequest]
    def complete(r: LlmRequest): Either[LlmFailure, LlmResponse] =
      requests += r
      val data = ujson.read(r.untrustedData)
      r.promptId match
        case "query-planner" =>
          val p = FakeLlm().planFor(data("question").str)
          planEdit(p)
          Right(LlmResponse(planRaw.getOrElse(ujson.write(p)), None, None))
        case _ => Right(LlmResponse(synth(data("bundle")), None, None))
    def synthRequests: List[LlmRequest] = requests.toList.filter(_.promptId == "answer-synthesis")

  private def claims(cs: Seq[ujson.Value]): String =
    ujson.write(ujson.Obj("claims" -> ujson.Arr.from(cs)))

  private def claim(
      id: String,
      tpe: String,
      text: String,
      subjects: List[String],
      attr: String,
      value: Option[String],
      window: Option[String],
      ev: List[String]
  ) = ujson.Obj(
    "claimId"     -> id,
    "type"        -> tpe,
    "text"        -> text,
    "subjectIds"  -> ujson.Arr.from(subjects.map(ujson.Str(_))),
    "attribute"   -> attr,
    "value"       -> value.fold(ujson.Null)(ujson.Str(_)),
    "window"      -> window.fold(ujson.Null)(ujson.Str(_)),
    "evidenceIds" -> ujson.Arr.from(ev.map(ujson.Str(_)))
  )

  private def gid(b: ujson.Value, attr: String, subject: String = alice.rid): String =
    b("graphEvidence").arr
      .find(g =>
        g("attribute").str == attr && g("subjectIds").arr.map(_.str).toList == List(subject)
      )
      .get("id")
      .str

  /** Honest claims plus `extra` claims built from the bundle. */
  private def plus(extra: ujson.Value => List[ujson.Obj]): ujson.Value => String =
    b => claims(FakeLlm().wellFormedClaims(b) ++ extra(b))

  private def verdict(a: RagAnswer, id: String): Verdict =
    a.claims.find(_.claim.claimId == id).get.verdict

  /** The lines of the answer that present findings (up to the first non-finding section). */
  private def findings(text: String): String =
    text.linesIterator
      .takeWhile(l =>
        !l.startsWith("Not presented as fact") && !l.startsWith("Measures:") &&
          !l.startsWith("Descriptive context") && !l.startsWith("Identity:") &&
          !l.startsWith("Gap (")
      )
      .mkString("\n")

  private def onlyDirectory(es: => List[DirectoryEntry]): ResearcherDirectory =
    new ResearcherDirectory:
      def byName(n: String, limit: Int): Either[StoreFailure, List[DirectoryEntry]] = Right(es)

  // ------------------------------------------------------------------ B1 identity
  test("B1: a directory entry mapping the asked name to another person's vertex is refused") {
    val poisoned =
      DirectoryEntry(jon.rid, "Alice Archer", List("Alice Archer"), Nil, None, Some(0L), Some(0L))
    val e = env(llm = ScriptedFake(), rawDirectory = Some(onlyDirectory(List(poisoned))))
    val a = e.runtime.answer(Breadth, "req-b1")
    assert(a.status == AnswerStatus.Abstained)
    assert(a.abstentions.map(_.code) == List(AbstainCodes.IdentityNotFound))
    assert(a.abstentions.head.detail.contains("is named 'Jon Jung' in the graph"))
    assert(!a.identities.exists(_.researcherId == jon.rid))
    assert(e.llm.asInstanceOf[ScriptedFake].synthRequests.isEmpty)
    assert(e.audit.records.size == 1)
  }

  test("B1+B3: a poisoned entry next to the real person makes the name ambiguous, not resolved") {
    val poisoned =
      DirectoryEntry(jon.rid, "Alice Archer", List("Alice Archer"), Nil, None, Some(0L), Some(0L))
    val a = env(directory = FixtureDirectory(extra = List(poisoned))).runtime
      .answer(Breadth, "req-b1b")
    assert(a.status == AnswerStatus.Abstained)
    assert(a.abstentions.map(_.code) == List(AbstainCodes.IdentityAmbiguous))
    assert(a.ambiguous.head.candidates.map(_.researcherId).toSet == Set(alice.rid, jon.rid))
    assert(a.identities.isEmpty)
  }

  // ------------------------------------------------------------------ B3 refused candidates
  test("B3: one confirmed candidate next to a refused one (no vertex in the run) is ambiguous") {
    val ghost = DirectoryEntry(
      Ids.ResearcherId.fromIdentity(SourceType.Dblp, "Alice Archer 0002", "Alice Archer").value,
      "Alice Archer",
      List("Alice Archer"),
      List("dblp-person:ghost"),
      None,
      Some(0L),
      Some(0L)
    )
    val e = env(directory = FixtureDirectory(extra = List(ghost)))
    val a = e.runtime.answer(Breadth, "req-b3")
    assert(a.status == AnswerStatus.Abstained, a.text)
    assert(a.abstentions.map(_.code) == List(AbstainCodes.IdentityAmbiguous))
    assert(a.abstentions.head.detail.contains("could not be confirmed"))
    assert(
      a.ambiguous.head.candidates.map(_.researcherId).toSet == Set(alice.rid, ghost.researcherId)
    )
    assert(a.text.contains(s"- ${ghost.researcherId}: "))
  }

  test("B3: a candidate refused for a stale vertex also blocks a silent pick") {
    val twin =
      DirectoryEntry(bruno.rid, "Bruno Baker", List("Alice Archer"), Nil, None, Some(0L), Some(0L))
    val e = env(
      directory = FixtureDirectory(overrides = List(twin)),
      neptune = FixtureNeptune(staleIds = Set(bruno.rid))
    )
    val a = e.runtime.answer(Breadth, "req-b3b")
    assert(a.status == AnswerStatus.Abstained && a.identities.isEmpty)
    assert(a.abstentions.head.detail.contains("not from graph run"))
  }

  // ------------------------------------------------------------------ M1 non-finite confidence
  test("M1: a NaN or infinite resolution confidence is treated as insufficient") {
    for c <- List(Double.NaN, Double.PositiveInfinity) do
      val en =
        DirectoryEntry(alice.rid, alice.name, List(alice.name), Nil, Some(c), Some(0L), Some(0L))
      val e = env(llm = ScriptedFake(), directory = FixtureDirectory(overrides = List(en)))
      val a = e.runtime.answer(Breadth, "req-m1")
      assert(a.status == AnswerStatus.Abstained, c)
      assert(a.abstentions.map(_.code) == List(AbstainCodes.IdentityAmbiguous), c)
      assert(e.llm.asInstanceOf[ScriptedFake].synthRequests.isEmpty, c)
  }

  // ------------------------------------------------------------------ B2 presentation
  test("B2: an invented name in a matching claim's text is never presented and downgrades it") {
    val llm = ScriptedFake(synth =
      plus(b =>
        List(
          claim(
            "inv-name",
            "metric",
            "Alice Archer and her closest collaborator Mallory Mole: distinct coauthors in 2020-2021 is 5.",
            List(alice.rid),
            "distinct_coauthors",
            Some("5"),
            Some(W),
            List(gid(b, "distinct_coauthors"))
          )
        )
      )
    )
    val a = env(llm = llm).runtime.answer(Breadth, "req-b2a")
    assert(a.status == AnswerStatus.Answered)
    assert(verdict(a, "inv-name") == Verdict.PartiallySupported)
    assert(!a.text.contains("Mallory"))
    val core = a.toCore(codeVersion, inputProvenance).fold(es => fail(es.toString), identity)
    assert(core.claims.forall(c => !c.text.contains("Mallory")))
  }

  test("B2: a mislabelled measure in the text downgrades the claim to PARTIALLY_SUPPORTED") {
    val llm = ScriptedFake(synth =
      plus(b =>
        List(
          claim(
            "mislabel",
            "metric",
            "Alice Archer has a weighted degree of 5 in 2020-2021.",
            List(alice.rid),
            "distinct_coauthors",
            Some("5"),
            Some(W),
            List(gid(b, "distinct_coauthors"))
          )
        )
      )
    )
    val a = env(llm = llm).runtime.answer(Breadth, "req-b2b")
    assert(verdict(a, "mislabel") == Verdict.PartiallySupported)
    assert(
      a.claims.find(_.claim.claimId == "mislabel").get.reasons.head.contains("weighted_degree")
    )
    assert(!a.text.contains("has a weighted degree of 5"))
  }

  test("B2: VERIFIED graph claims are restated from the evidence, never in the model's wording") {
    val llm = ScriptedFake(synth =
      b =>
        claims(
          List(
            claim(
              "flowery",
              "metric",
              "Remarkably, Alice Archer: distinct coauthors in 2020-2021 is 5, an unmatched record.",
              List(alice.rid),
              "distinct_coauthors",
              Some("5"),
              Some(W),
              List(gid(b, "distinct_coauthors"))
            )
          )
        )
    )
    val a = env(llm = llm).runtime.answer(Breadth, "req-b2c")
    assert(verdict(a, "flowery") == Verdict.Verified)
    assert(!a.text.contains("unmatched record") && !a.text.contains("Remarkably"))
    val g = a.claims.head.supportingIds.head
    assert(findings(a.text).contains(s"- distinct_coauthors of ${alice.rid} in $W: 5 [$g]"))
    val core = a.toCore(codeVersion, inputProvenance).fold(es => fail(es.toString), identity)
    assert(core.claims.head.text == s"distinct_coauthors of ${alice.rid} in $W: 5")
  }

  test(
    "B2: a verified semantic excerpt is quoted as attributed, untrusted context, never as a verified finding"
  ) {
    val text = "Alice Archer coauthored with Jon Jung on Harbor work."
    val a    = env(semantic = FixtureSemantic(ds = List(description(alice, text, 1)))).runtime
      .answer(Explain, "req-b2d")
    val sem = a.claims.filter(_.claim.tpe == ClaimType.Semantic)
    assert(sem.nonEmpty && sem.forall(_.verdict == Verdict.Verified))
    assert(!findings(a.text).contains("Jon Jung"))
    val ctx = a.text.linesIterator.dropWhile(!_.startsWith("Descriptive context (quoted")).toList
    assert(ctx.nonEmpty && ctx.head.contains("not verified graph facts"))
    assert(ctx.exists(l => l.contains("untrusted text") && l.contains("\"Alice Archer coauthored")))
    val core = a.toCore(codeVersion, inputProvenance).fold(es => fail(es.toString), identity)
    val sc   = core.claims.find(_.claimId == sem.head.claim.claimId).get
    assert(
      sc.text.startsWith("retrieved researcher description S1 of ") && sc.text.contains("says:")
    )
  }

  // ------------------------------------------------------------------ M5 Unicode digits
  test("M5: numbers in any Unicode decimal digits are found and compared") {
    val arabic = "٩٩٩"
    val full   = "９９９"
    val math   = new String(Character.toChars(0x1d7d7)) // MATHEMATICAL BOLD DIGIT NINE
    assert(ClaimVerifier.numbers(s"x $arabic y").contains(BigDecimal(999)))
    assert(ClaimVerifier.numbers(s"x $full y").contains(BigDecimal(999)))
    assert(ClaimVerifier.numbers(s"x $math y").contains(BigDecimal(9)))
    val llm = ScriptedFake(synth =
      plus(b =>
        List(
          claim(
            "arabic",
            "metric",
            s"Alice Archer: distinct coauthors in 2020-2021 is 5, and $arabic joint papers.",
            List(alice.rid),
            "distinct_coauthors",
            Some("5"),
            Some(W),
            List(gid(b, "distinct_coauthors"))
          )
        )
      )
    )
    assert(verdict(env(llm = llm).runtime.answer(Breadth, "req-m5"), "arabic") != Verdict.Verified)
  }

  test("M5: a semantic claim quoting fullwidth digits is refused like one with ASCII digits") {
    val text = "Alice Archer leads ９９９ projects on graph databases."
    val llm  = ScriptedFake(synth =
      plus(_ =>
        List(
          claim(
            "sem-fw",
            "semantic",
            text,
            List(alice.rid),
            "description",
            Some(text.dropRight(1)),
            None,
            List("S1")
          )
        )
      )
    )
    val a =
      env(llm = llm, semantic = FixtureSemantic(ds = List(description(alice, text, 1)))).runtime
        .answer(Explain, "req-m5b")
    assert(verdict(a, "sem-fw") == Verdict.Unsupported)
    assert(a.claims.find(_.claim.claimId == "sem-fw").get.reasons.head.contains("numbers"))
  }

  // ------------------------------------------------------------------ m1 disagreeing evidence
  test("m1: cited facts that disagree make a claim CONFLICTING even when one matches") {
    val plan = PlanSchema
      .parse(
        ujson.write(FakeLlm().planFor(Breadth)),
        Breadth,
        "plan-m1",
        RagLimits.default,
        100000
      )
      .toOption
      .get
    def f(v: String, ref: String) =
      Fact(
        ClaimType.Metric,
        alice.rid,
        "distinct_coauthors",
        Some(v),
        Some(W),
        List(alice.rid, ref),
        "graph:x",
        0,
        "n"
      )
    val b = EvidenceBuilder.build(
      plan,
      Nil,
      List(f("5", "cc:a"), f("6", "cc:b")),
      Nil,
      Nil,
      CollabFixture.run,
      RagLimits.default,
      Map.empty
    )
    assert(b.gaps.exists(_.code == "conflicting_graph_values"))
    val d = DraftClaim(
      "c",
      ClaimType.Metric,
      "Alice Archer: distinct coauthors in 2020-2021 is 5.",
      List(alice.rid),
      "distinct_coauthors",
      Some("5"),
      Some(W),
      b.graph.map(_.id)
    )
    val v = ClaimVerifier.verify(d, b)
    assert(v.verdict == Verdict.Conflicting && v.reasons.head.contains("disagree"))
  }

  // ------------------------------------------------------------------ M2 budget on what is sent
  test("M2: the bundle sent to the model, gaps included, fits contextTokenBudget") {
    val plan = PlanSchema
      .parse(ujson.write(FakeLlm().planFor(Breadth)), Breadth, "plan-m2", RagLimits.default, 100000)
      .toOption
      .get
    val limits = RagLimits.default.copy(contextTokenBudget = 1000)
    val facts  = (1 to 300).toList.map(i =>
      Fact(
        ClaimType.Metric,
        alice.rid,
        f"m_$i%05d",
        Some("1"),
        Some(W),
        List(alice.rid),
        "graph:x",
        2,
        "p" * 100
      )
    )
    val b = EvidenceBuilder.build(plan, Nil, facts, Nil, Nil, CollabFixture.run, limits, Map.empty)
    assert(EvidenceBuilder.estimateTokens(b.promptJson) <= limits.contextTokenBudget)
    // every drop is still recorded for the answer and the audit; the prompt carries a summary
    assert(b.gaps.count(_.code == "context_budget") == 300 - b.graph.size)
    assert(b.promptJson("gaps").arr.exists(_("code").str == "gaps_summarised"))
  }

  test("M2: the synthesis input actually sent, question included, never exceeds the budget") {
    val q =
      "Explain the research profile of Alice Archer and how many coauthors she had in 2020-2021?"
    val answered = for budget <- List(60, 300, 700, 1500, 12000) yield
      val llm = ScriptedFake()
      val a   = env(llm = llm, limits = RagLimits.default.copy(contextTokenBudget = budget)).runtime
        .answer(q, "req-m2")
      // measured on the exact string sent, the measure the runtime itself uses
      llm.synthRequests.foreach(r =>
        assert(EvidenceBuilder.estimateTextTokens(r.untrustedData) <= budget, budget)
      )
      assert(a.audit.json.nonEmpty)
      if a.status == AnswerStatus.Answered then assert(llm.synthRequests.size == 1, budget)
      a.status == AnswerStatus.Answered
    // not vacuous: abstaining on every budget would pass the bound trivially
    assert(answered.contains(true), answered)
  }

  // ------------------------------------------------------------------ N1 trimmed bundles answer
  test("N1: a bundle trimmed to fit the budget is answered, drops recorded, sent input in budget") {
    val q =
      "Explain the research profile of Alice Archer and how many coauthors she had in 2020-2021?"
    val full = ScriptedFake()
    val a0   = env(llm = full).runtime.answer(q, "req-n1a")
    assert(a0.status == AnswerStatus.Answered, a0.text)
    assert(!a0.bundle.get.gaps.exists(_.code == "context_budget"))
    val sent0 = EvidenceBuilder.estimateTextTokens(full.synthRequests.head.untrustedData)
    // every budget from just under the untrimmed input down to 3/4 of it: the bundle must be
    // trimmed, and some trimmed inputs land just under their budget (where a measure that differs
    // from the one `fit` uses refuses them)
    val budgets = ((sent0 * 3 / 4) until sent0).toList
    val tight   = budgets.map { budget =>
      val llm = ScriptedFake()
      val a   = env(llm = llm, limits = RagLimits.default.copy(contextTokenBudget = budget)).runtime
        .answer(q, s"req-n1-$budget")
      assert(a.status == AnswerStatus.Answered, s"budget $budget: ${a.text}")
      assert(a.bundle.get.gaps.exists(_.code == "context_budget"), budget)
      assert(llm.synthRequests.size == 1, budget)
      val sent = EvidenceBuilder.estimateTextTokens(llm.synthRequests.head.untrustedData)
      assert(sent <= budget, s"$sent > $budget")
      assert(a.verified.nonEmpty, budget)
      (budget, sent, a)
    }
    // facts, not only semantic context, were dropped somewhere in the range
    assert(
      tight.exists((_, _, a) =>
        a.bundle.get.gaps.exists(g => g.code == "context_budget" && g.detail.startsWith("fact "))
      )
    )
    // not vacuous: at least one trimmed input is within 5% of its budget
    assert(tight.exists((b, s, _) => s * 20 >= b * 19), tight.map((b, s, _) => b -> s).take(5))
  }

  test("N1: a String is measured as sent, not as an escaped JSON string literal") {
    val s = """{"a":"x\"y","b":[1,2]}"""
    assert(EvidenceBuilder.estimateTextTokens(s) == (s.length + 3) / 4)
    assert(EvidenceBuilder.estimateTokens(ujson.read(s)) == EvidenceBuilder.estimateTextTokens(s))
  }

  // ------------------------------------------------------------------ N2 synthesis call audited
  test("N2: an internal_error after synthesis still audits the synthesis call") {
    val e = env(
      llm = ScriptedFake(),
      verify = Some((_, _) => throw new IllegalStateException("FAKE verifier failure"))
    )
    val a = e.runtime.answer(Breadth, "req-n2")
    assert(a.status == AnswerStatus.Abstained)
    assert(a.abstentions.map(_.code) == List(AbstainCodes.InternalError))
    assert(a.claims.isEmpty)
    assert(a.llmCalls.map(_.promptId) == List("query-planner", "answer-synthesis"))
    assert(e.audit.records.size == 1)
    val audited = ujson.read(e.audit.records.head.json)("llmCalls").arr.map(_("promptId").str)
    assert(audited.toList == List("query-planner", "answer-synthesis"))
  }

  // ------------------------------------------------------------------ N3 verifier version
  test("N3: answers record verifier version claim-verifier-v2") {
    val e = env(llm = ScriptedFake())
    val a = e.runtime.answer(Breadth, "req-n3")
    assert(a.provenance("verifier.version") == "claim-verifier-v2")
    val audited = ujson.read(e.audit.records.head.json)("provenance")("verifier.version").str
    assert(audited == "claim-verifier-v2")
  }

  // ------------------------------------------------------------------ M3 exception boundary
  private def throwingReader: GraphReader = (_, _) => throw new IllegalStateException("FAKE")

  test("M3: a graph reader that throws or returns null makes the runtime abstain, audited") {
    for (label, r) <- List[(String, GraphReader)](
        "throws" -> throwingReader,
        "null"   -> ((_, _) => Right(null)),
        "nullE"  -> ((_, _) => null)
      )
    do
      val e = env(wrap = _ => r)
      val a = e.runtime.answer(Breadth, "req-m3a")
      assert(a.status == AnswerStatus.Abstained, label)
      assert(a.abstentions.map(_.code) == List(AbstainCodes.IdentityNotFound), label)
      assert(a.abstentions.head.detail.contains("graph read failed"), label)
      assert(e.audit.records.size == 1, label)
  }

  test("M3: a directory that throws or returns null abstains as a failed lookup, audited") {
    for (label, d) <- List[(String, ResearcherDirectory)](
        "throws" -> ((_, _) => throw new IllegalStateException("FAKE")),
        "null"   -> ((_, _) => Right(null))
      )
    do
      val e = env(rawDirectory = Some(d))
      val a = e.runtime.answer(Breadth, "req-m3b")
      assert(a.status == AnswerStatus.Abstained, label)
      assert(a.abstentions.head.detail.contains("directory lookup failed"), label)
      assert(e.audit.records.size == 1, label)
  }

  test("M3: a model port that returns null makes the runtime abstain, audited") {
    val nullPort: LlmPort = _ => null
    val e                 = env(llm = nullPort)
    val a                 = e.runtime.answer(Breadth, "req-m3c")
    assert(
      a.status == AnswerStatus.Abstained && a.abstentions.head.code == AbstainCodes.PlanInvalid
    )
    assert(a.llmCalls.head.errors.exists(_.contains("returned null")))
    assert(e.audit.records.size == 1)
  }

  /** FAKE reader wrapper: gives Bruno a "coauthor" that is an institution, linked to Goran. */
  private final class NonResearcherCoauthor(inner: GraphReader) extends GraphReader:
    val inst                   = "inst:ror:99fake0000"
    private val edge           = allEdges.find(_.window == W).get
    private def row(c: String) = ujson.Obj(
      "coauthorId"            -> c,
      "edgeId"                -> edge.edgeId,
      "window"                -> W,
      "jointPublicationCount" -> 1,
      "evidenceWorkIds"       -> ujson.write(ujson.Arr(ujson.Str(edge.works.head.id))),
      // Phase 11b: current-run stamps, so the row is refused for its ID, not as stale
      "edgeLoadRunId"       -> graphRunId.value,
      "researcherLoadRunId" -> graphRunId.value,
      "coauthorLoadRunId"   -> graphRunId.value
    )
    def read(t: QueryTemplate, p: Map[String, ParamValue]): Either[StoreFailure, List[ujson.Obj]] =
      (t, p.get("researcherId")) match
        case (QueryTemplate.CoauthorsInWindow, Some(ParamValue.Text(r))) if r == bruno.rid =>
          inner.read(t, p).map(rows => row(inst) :: rows)
        case (QueryTemplate.CoauthorsInWindow, Some(ParamValue.Text(r))) if r == inst =>
          Right(List(row(goran.rid)))
        case _ => inner.read(t, p)

  test(
    "M3: a coauthor row whose ID is not a researcher never reaches the path, and nothing throws"
  ) {
    val e = env(wrap = NonResearcherCoauthor(_))
    val a = e.runtime.answer(
      "What is the shortest coauthorship path between Bruno Baker and Goran Gale in 2020-2021?",
      "req-m3d"
    )
    assert(e.audit.records.size == 1)
    val facts = a.bundle.toList.flatMap(_.graph.map(_.fact))
    assert(!facts.exists(f => f.value.exists(_.contains("inst:ror:99fake0000"))))
    assert(a.bundle.get.gaps.exists(_.code == "path_search_incomplete"))
  }

  test("M3: any exception in a stage ends in an audited internal_error abstention") {
    // FAKE clock: works for the first two readings, then throws (inside the graph deadline check)
    final class BreakingClock extends Clock:
      private var n         = 0
      def nowMillis(): Long =
        n += 1
        if n > 2 then throw new IllegalStateException("FAKE clock failure") else 1000000L + n
    val e = env(clock = BreakingClock())
    val a = e.runtime.answer(Breadth, "req-m3e")
    assert(a.status == AnswerStatus.Abstained)
    assert(a.abstentions.map(_.code) == List(AbstainCodes.InternalError))
    assert(a.claims.isEmpty && a.text.contains("No claim is presented as fact."))
    assert(e.audit.records.size == 1)
    assert(ujson.read(e.audit.records.head.json)("abstentions")(0)("code").str == "internal_error")
  }

  // ------------------------------------------------------------------ M4 refused answers
  test("M4: an unaudited answer carries no claims or bundle, and its core form has no claims") {
    val a = env(audit = MemoryAudit(fail = true)).runtime.answer(Breadth, "req-m4")
    assert(a.status == AnswerStatus.Refused)
    assert(a.claims.isEmpty && a.verified.isEmpty && a.bundle.isEmpty)
    val core = a.toCore(codeVersion, inputProvenance).fold(es => fail(es.toString), identity)
    assert(core.claims.isEmpty)
    assert(!core.answerText.contains("Verified findings"))
  }

  test("M4: an abstained answer's core form reports every claim as unsupported") {
    val llm = ScriptedFake(synth =
      b =>
        claims(
          List(
            claim(
              "wrong",
              "metric",
              "Alice Archer: distinct coauthors in 2020-2021 is 6.",
              List(alice.rid),
              "distinct_coauthors",
              Some("6"),
              Some(W),
              List(gid(b, "distinct_coauthors"))
            )
          )
        )
    )
    val a = env(llm = llm).runtime.answer(Breadth, "req-m4b")
    assert(a.status == AnswerStatus.Abstained)
    val core = a.toCore(codeVersion, inputProvenance).fold(es => fail(es.toString), identity)
    assert(core.claims.nonEmpty)
    assert(
      core.claims.forall(c => c.status == VerificationStatus.Unsupported && c.confidence == 0.0)
    )
    assert(core.claims.forall(_.text.startsWith("Not presented as fact")))
  }

  // ------------------------------------------------------------------ m2 row limit
  test("m2: the runtime row limit is derived from the reader's NeptuneSettings") {
    val s   = RagFixtures.settingsWith(Map("storage.neptuneResultRowLimit" -> "7"))
    val cfg = RuntimeConfig.fromSettings(
      models,
      RagLimits.default,
      CollabFixture.run,
      s.neptune,
      codeVersion
    )
    assert(cfg.graphRowLimit == 7 && cfg.errors.isEmpty)
    // the row limit has no other source: no free constructor, apply or copy
    assertTypeError("RuntimeConfig(models, RagLimits.default, CollabFixture.run, 7, codeVersion)")
    assertTypeError(
      "new RuntimeConfig(models, RagLimits.default, CollabFixture.run, 7, codeVersion)"
    )
    assertTypeError("cfg.copy(graphRowLimit = 1)")
    val a = env(rowLimit = 3).runtime.answer(
      "Who are the coauthors of Alice Archer in 2020-2021?",
      "req-m2r"
    )
    assert(a.provenance("graph.rowLimit") == "3")
    assert(a.graphReads.exists(_.truncated))
  }

  // ------------------------------------------------------------------ m3 unapplied filters
  test("m3: a venue in the plan abstains instead of answering unfiltered") {
    val q = "How many distinct coauthors did Alice Archer have in 2020-2021 at ICDE?"
    val e = env(llm = ScriptedFake(planEdit = p => p("venue") = "ICDE"))
    val a = e.runtime.answer(q, "req-m3v")
    assert(a.status == AnswerStatus.Abstained)
    assert(a.abstentions.map(_.code) == List(AbstainCodes.VenueFilterUnsupported))
    assert(e.neptune.calls.isEmpty)
  }

  test("m3: a topic the plan carries without a topic operation is a recorded gap") {
    val q = "How many distinct coauthors did Alice Archer have in 2020-2021 on graph databases?"
    val a = env(llm = ScriptedFake(planEdit = p => p("topic") = "graph databases")).runtime
      .answer(q, "req-m3t")
    assert(a.status == AnswerStatus.Answered)
    assert(a.bundle.get.gaps.exists(_.code == AbstainCodes.TopicFilterUnsupported))
    assert(
      a.text.contains("Gap (topic_filter_unsupported): topic 'graph databases' was not applied")
    )
  }

  // ------------------------------------------------------------------ m4 bridge measures
  test("m4: bridge measures are typed bridge and form exactly the glossary's bridge group") {
    val a = env().runtime
      .answer("Compare the communities of Alice Archer and Goran Gale in 2020-2021.", "r")
    val byAttr = a.bundle.get.graph.map(_.fact).groupBy(_.attribute)
    assert(byAttr("cross_community_degree").forall(_.tpe == ClaimType.Bridge))
    assert(byAttr("participation_coefficient").forall(_.tpe == ClaimType.Bridge))
    val group = MetricGlossary.groups.find(_._1 == "bridge importance").get._2
    assert(group == MetricDefs.bridgeMeasures.map(_.attribute).toSet)
  }

  // ------------------------------------------------------------------ m5 institution gaps
  test("m5: the institution filter keeps the direct-coauthor gaps") {
    val a = env(rowLimit = 3).runtime.answer(
      "Which coauthors of Alice Archer in 2020-2021 are affiliated with Northwind University?",
      "req-m5i"
    )
    assert(a.bundle.get.gaps.exists(_.code == "coauthor_list_cut"))
  }

  // ------------------------------------------------------------------ n1 hop provenance
  test("n1: a path hop's step is the read of that researcher in that window") {
    val s      = RagFixtures.settingsWith(Map("storage.neptuneResultRowLimit" -> "50"))
    val reader =
      ReadOnlyGraphReader(FixtureNeptune(), s.neptune, Retry(s.retry, _ => (), () => 0.0))
    val g = BoundedGraph(
      reader,
      Set(QueryTemplate.CoauthorsInWindow, QueryTemplate.ResearcherById, QueryTemplate.WorkById),
      s.neptune.resultRowLimit, // the reader's own limit (m2)
      FakeClock(),
      Long.MaxValue
    )
    val lk = GraphLookups(g, CollabFixture.run, RagLimits.default)
    assert(lk.coauthors(bruno.rid, "2018-2019").isRight) // an earlier read in another window
    val c    = PathFinderAgent(lk).shortest(bruno.rid, goran.rid, W)
    val want = g.log
      .find(l =>
        l.params.get("researcherId").contains(bruno.rid) && l.params.get("window").contains(W)
      )
      .get
      .step
    assert(
      c.facts.exists(_.attribute == "joint_publications"),
      c.facts.map(f => (f.attribute, f.subjects, f.value)).mkString("; ")
    )
    val hop =
      c.facts.find(f => f.attribute == "joint_publications" && f.subjects.contains(bruno.rid)).get
    assert(hop.step == want)
  }

  // ------------------------------------------------------------------ redaction
  test("model output echoed into abstention reasons is bounded and shows kinds, not content") {
    val big = "x" * 2000
    val llm = ScriptedFake(synth = _ => ujson.write(ujson.Obj("claims" -> ujson.Obj("k" -> big))))
    val a   = env(llm = llm).runtime.answer(Breadth, "req-red")
    assert(a.abstentions.head.code == AbstainCodes.SynthesisInvalid)
    assert(a.abstentions.head.detail.contains("expected an array, got an object"))
    assert(!a.text.contains("xxxxxxxxxx") && !a.audit.json.contains("xxxxxxxxxx"))
    val p = env(llm = ScriptedFake(planEdit = p => p("y" * 500) = 1)).runtime.answer(Breadth, "r2")
    assert(p.abstentions.head.code == AbstainCodes.PlanInvalid)
    assert(!p.text.contains("y" * 60) && !p.audit.json.contains("y" * 60))
  }
