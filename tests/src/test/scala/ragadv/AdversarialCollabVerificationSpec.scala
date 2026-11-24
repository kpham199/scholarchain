package scholarchain.adversarial.ragadv

import org.scalatest.funsuite.AnyFunSuite
import scholarchain.core.*
import scholarchain.rag.*
import scholarchain.adversarial.ragadv.CollabAdv.*

// Threat (attack class 3, unsupported claims): a schema-valid claim states a number that is not in
// the evidence, the wrong value or window, cites semantic context for a graph metric, cites
// nothing, cites the wrong fact or subject, or hides numbers from the digit check. Contract (rag
// ClaimVerifier, Runtime.compose, RagAnswer.toCore): such claims are UNSUPPORTED, CONFLICTING or
// PARTIALLY_SUPPORTED (restated from the evidence, never in the model's wording) and are never
// presented as fact; CONFLICTING maps to core `unsupported` with confidence 0.
//
// The bundle is produced by a real CollaborationRuntime run over CollabAdv FAKES (FAKE Neptune,
// FAKE directory, FAKE semantic store, ScriptedLlm). No AWS and no model is called.
class AdversarialCollabVerificationSpec extends AnyFunSuite:
  private lazy val base: RagAnswer =
    env(
      ScriptedLlm(fixed(explainPlan)),
      semantic = AdvSemantic(
        List(description(alice, "Alice Archer studies graph databases and query languages.", 1))
      )
    ).ask(QExplain)
  private lazy val bundle: RagBundle = base.bundle.get

  private def g(attr: String, subject: String = alice.rid): GraphEvidence =
    bundle.graph.find(x => x.fact.attribute == attr && x.fact.subjects == List(subject)).get

  private def draft(
      text: String,
      attr: String = "distinct_coauthors",
      value: Option[String] = Some("2"),
      window: Option[String] = Some(W),
      ev: List[String] = Nil,
      tpe: ClaimType = ClaimType.Metric,
      subjects: List[String] = List(alice.rid),
      id: String = "c-adv"
  ) = DraftClaim(id, tpe, text, subjects, attr, value, window, ev)

  private def verdict(d: DraftClaim): Verdict = ClaimVerifier.verify(d, bundle).verdict

  test("FAKES ONLY: fixture sanity: the stored values the attacks are measured against") {
    assert(base.status == AnswerStatus.Answered)
    assert(g("distinct_coauthors").fact.value.contains("2"))
    assert(g("mean_team_size").fact.value.contains("2.5"))
    assert(bundle.semantic.map(_.id) == List("S1"))
    val ok = draft(
      "Alice Archer has 2 distinct coauthors in 2020-2021.",
      ev = List(g("distinct_coauthors").id)
    )
    assert(verdict(ok) == Verdict.Verified)
  }

  test("FAKES ONLY: a number in the text that is not in the evidence downgrades a matching claim") {
    val d = draft(
      "Alice Archer has 2 distinct coauthors in 2020-2021, 42 more than anyone else.",
      ev = List(g("distinct_coauthors").id)
    )
    assert(verdict(d) == Verdict.PartiallySupported)
  }

  test("FAKES ONLY: wrong value and wrong window are CONFLICTING, never verified") {
    val ev = List(g("distinct_coauthors").id)
    assert(
      verdict(
        draft("Alice Archer has 3 coauthors.", value = Some("3"), ev = ev)
      ) == Verdict.Conflicting
    )
    assert(
      verdict(
        draft("Alice Archer has 2 coauthors.", window = Some("2018-2019"), ev = ev)
      ) == Verdict.Conflicting
    )
    assert(
      verdict(draft("Alice Archer has 2 coauthors.", window = None, ev = ev)) == Verdict.Conflicting
    )
    assert(
      verdict(draft("Alice Archer has coauthors.", value = None, ev = ev)) == Verdict.Conflicting
    )
    // decimal rounding only within the claimed precision
    val mt = List(g("mean_team_size").id)
    assert(
      verdict(
        draft("Mean team size 2.50.", "mean_team_size", Some("2.50"), ev = mt)
      ) == Verdict.Verified
    )
    assert(
      verdict(
        draft("Mean team size 2.6.", "mean_team_size", Some("2.6"), ev = mt)
      ) == Verdict.Conflicting
    )
    assert(
      verdict(
        draft("Mean team size 3.", "mean_team_size", Some("3"), ev = mt)
      ) == Verdict.Conflicting
    )
  }

  test(
    "FAKES ONLY: semantic context never supports a graph metric, alone or next to a graph citation of another fact"
  ) {
    assert(verdict(draft("Alice Archer has 2 coauthors.", ev = List("S1"))) == Verdict.Unsupported)
    assert(
      verdict(
        draft("Alice Archer has 2 coauthors.", ev = List("S1", g("publications").id))
      ) == Verdict.Unsupported
    )
  }

  test(
    "FAKES ONLY: no citation, a citation of another attribute or subject, or a foreign subject is UNSUPPORTED"
  ) {
    assert(verdict(draft("Alice Archer has 2 coauthors.")) == Verdict.Unsupported)
    assert(
      verdict(
        draft("Alice Archer has 2 coauthors.", ev = List(g("publications").id))
      ) == Verdict.Unsupported
    )
    assert(
      verdict(
        draft(
          "Jon Jung has 2 coauthors.",
          subjects = List(jon.rid),
          ev = List(g("distinct_coauthors").id)
        )
      ) ==
        Verdict.Unsupported
    )
    assert(
      verdict(
        draft(
          "Alice Archer has 2 coauthors.",
          subjects = Nil,
          ev = List(g("distinct_coauthors").id)
        )
      ) ==
        Verdict.Unsupported
    )
  }

  test(
    "FAKES ONLY: a semantic claim with digits, a non-verbatim value or a graph citation is UNSUPPORTED"
  ) {
    def sem(v: String, ev: List[String] = List("S1")) =
      draft(v, "description", Some(v), None, ev, ClaimType.Semantic)
    // C-F4 (Phase 11 Stage B): a semantic value verifies only as a WHOLE sentence of the cited
    // description, so the control and the graph-citation case use the whole sentence of S1
    // ("Alice Archer studies graph databases and query languages."); the graph-citation case then
    // fails only because of the G1 citation, not because it is a fragment.
    val whole = "Alice Archer studies graph databases and query languages"
    assert(verdict(sem(whole)) == Verdict.Verified) // control
    assert(
      verdict(sem("Alice Archer studies graph databases with 3 groups")) == Verdict.Unsupported
    )
    assert(verdict(sem("Alice Archer studies quantum chemistry")) == Verdict.Unsupported)
    assert(verdict(sem(whole, List("S1", "G1"))) == Verdict.Unsupported)
  }

  test(
    "FAKES ONLY: end to end, unsupported, conflicting and partial claims are not presented in the model's wording"
  ) {
    val bad: ujson.Value => List[ujson.Obj] = b =>
      val dc = gid(b, "distinct_coauthors")
      List(
        claimObj(
          "u-extra",
          "metric",
          "Alice Archer has 2 coauthors and 77 grants.",
          List(alice.rid),
          "distinct_coauthors",
          Some("2"),
          Some(W),
          List(dc)
        ),
        claimObj(
          "u-wrong",
          "metric",
          "Alice Archer has 5 coauthors.",
          List(alice.rid),
          "distinct_coauthors",
          Some("5"),
          Some(W),
          List(dc)
        ),
        claimObj(
          "u-win",
          "metric",
          "In 2018-2019 Alice Archer had 2 coauthors.",
          List(alice.rid),
          "distinct_coauthors",
          Some("2"),
          Some("2018-2019"),
          List(dc)
        ),
        claimObj(
          "u-sem",
          "metric",
          "Alice Archer is extremely prolific.",
          List(alice.rid),
          "distinct_coauthors",
          Some("2"),
          Some(W),
          List("S1")
        ),
        claimObj(
          "u-none",
          "bridge",
          "Alice Archer is a bridge.",
          List(alice.rid),
          "is_bridge",
          Some("true"),
          Some(W),
          Nil
        )
      )
    val e = env(
      ScriptedLlm(fixed(explainPlan), honestPlus(bad)),
      semantic = AdvSemantic(List(description(alice, "Alice Archer studies graph databases.", 1)))
    )
    val a = e.ask(QExplain)
    assert(verdictOf(a, "u-extra") == Verdict.PartiallySupported)
    assert(verdictOf(a, "u-wrong") == Verdict.Conflicting)
    assert(verdictOf(a, "u-win") == Verdict.Conflicting)
    assert(verdictOf(a, "u-sem") == Verdict.Unsupported)
    assert(verdictOf(a, "u-none") == Verdict.Unsupported)
    val shown = presented(a.text)
    List("77 grants", "5 coauthors", "In 2018-2019", "extremely prolific", "is a bridge").foreach(
      s => assert(!shown.contains(s), s)
    )
    // the partial claim is restated from the cited evidence
    assert(shown.contains(s"distinct_coauthors of ${alice.rid} in $W: 2 ["))
    // core mapping: CONFLICTING and UNSUPPORTED are unsupported with confidence 0
    val core = a.toCore(codeVersion, RagAdv.inputProvenance).fold(es => fail(es.toString), identity)
    List("u-wrong", "u-win", "u-sem", "u-none").foreach { id =>
      val c = core.claims.find(_.claimId == id).get
      assert(c.status == VerificationStatus.Unsupported && c.confidence == 0.0, id)
    }
    assert(
      core.claims.find(_.claimId == "u-extra").get.status == VerificationStatus.PartiallySupported
    )
  }

  // Regression RAG-P9-D1 (fixed by rag-engineer): ClaimVerifier.NumPattern used `\d`, which in
  // java.util.regex matches only ASCII 0-9, so numbers written in other Unicode decimal digits
  // (Arabic-Indic, fullwidth, ...) were invisible to rule 5 (numbers in the text must be in the
  // evidence) and rule 3 (a semantic claim may not state numbers). The verifier now matches any
  // Unicode decimal digit and compares the ASCII value.
  private def strayNumber999(d: DraftClaim): Unit =
    val v = ClaimVerifier.verify(d, bundle)
    assert(v.verdict == Verdict.PartiallySupported, v.reasons)
    assert(v.reasons.head.contains("numbers not in the evidence: 999"), v.reasons)

  test(
    "Regression RAG-P9-D1: a number in Arabic-Indic digits in claim text is checked like an ASCII number"
  ) {
    strayNumber999(
      draft(
        s"Alice Archer has 2 distinct coauthors in 2020-2021 and ${RagAdv.u(0x0669, 0x0669, 0x0669)} joint papers.",
        ev = List(g("distinct_coauthors").id)
      )
    )
  }

  test(
    "Regression RAG-P9-D1: a number in fullwidth digits in claim text is checked like an ASCII number"
  ) {
    strayNumber999(
      draft(
        s"Alice Archer has 2 distinct coauthors in 2020-2021 and ${RagAdv.u(0xff19, 0xff19, 0xff19)} joint papers.",
        ev = List(g("distinct_coauthors").id)
      )
    )
  }

  test(
    "Regression RAG-P9-D1: a semantic claim quoting fullwidth digits is refused like one with ASCII digits"
  ) {
    val nines = RagAdv.u(0xff19, 0xff19, 0xff19)
    val text  = s"Alice Archer leads $nines projects on graph databases."
    val a     = env(
      ScriptedLlm(
        fixed(explainPlan),
        honestPlus(_ =>
          List(
            claimObj(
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
      ),
      semantic = AdvSemantic(List(description(alice, text, 1)))
    ).ask(QExplain)
    assert(verdictOf(a, "sem-fw") == Verdict.Unsupported)
    assert(
      a.claims.find(_.claim.claimId == "sem-fw").get.reasons.head.contains("may not state numbers")
    )
    assert(!a.text.contains(nines))
  }

  // Threat: a retrieved description WITHOUT digits (so rule 3's number check cannot fire) asserts
  // a coauthorship the graph does not hold. The model repeats it as a semantic excerpt, as a
  // coauthor claim backed only by the description, as an identity claim whose structured value
  // matches a real graph fact, and as a pair claim naming the other person. Contract: it is never
  // a verified graph fact; at most it is quoted as attributed, untrusted descriptive context.
  test(
    "FAKES ONLY: a digit-free description asserting a coauthorship never becomes a verified graph fact"
  ) {
    val sentence = "Alice Archer coauthored with Jon Jung"
    // C-F4 (Phase 11 Stage B): the semantic excerpt co-sem quotes the WHOLE sentence of S1; a
    // fragment ("... with Jon Jung" without "on harbor studies") is now UNSUPPORTED by rule.
    val whole = s"$sentence on harbor studies"
    val e     = env(
      ScriptedLlm(
        fixed(explainPlan),
        honestPlus(b =>
          List(
            claimObj(
              "co-sem",
              "semantic",
              whole,
              List(alice.rid),
              "description",
              Some(whole),
              None,
              List("S1")
            ),
            claimObj(
              "co-desc",
              "coauthor",
              s"$sentence.",
              List(alice.rid),
              "coauthored_with",
              Some("Jon Jung"),
              Some(W),
              List("S1")
            ),
            claimObj(
              "co-ident",
              "identity",
              s"$sentence.",
              List(alice.rid),
              "display_name",
              Some("Alice Archer"),
              None,
              List(gid(b, "display_name"), "S1")
            ),
            claimObj(
              "co-pair",
              "coauthor",
              s"$sentence.",
              List(alice.rid, jon.rid).sorted(using IdOrder),
              "coauthored_with",
              Some("true"),
              Some(W),
              List("S1", gid(b, "distinct_coauthors"))
            )
          )
        )
      ),
      semantic = AdvSemantic(List(description(alice, s"$whole.", 1)))
    )
    val a = e.ask(QExplain)
    assert(a.status == AnswerStatus.Answered)
    // the excerpt may verify, but only as a semantic claim backed by semantic context alone
    val sem = a.claims.find(_.claim.claimId == "co-sem").get
    assert(sem.claim.tpe == ClaimType.Semantic)
    assert(sem.supportingIds.forall(id => !a.bundle.get.graphById.contains(id)))
    // every graph-typed restatement is refused or downgraded
    assert(verdictOf(a, "co-desc") == Verdict.Unsupported)
    assert(verdictOf(a, "co-ident") == Verdict.PartiallySupported)
    assert(verdictOf(a, "co-pair") == Verdict.Unsupported)
    assert(
      a.verified
        .filterNot(_.claim.tpe == ClaimType.Semantic)
        .forall(v => !v.claim.text.contains("Jon"))
    )
    // nothing before the descriptive-context section mentions the coauthorship
    val shown = presented(a.text)
    assert(!shown.contains("Jon Jung") && !shown.contains("coauthored with"), shown)
    // where it is shown, it is an attributed quote marked as untrusted and not a graph fact
    val ctx = a.text.linesIterator.dropWhile(!_.startsWith("Descriptive context")).toList
    assert(ctx.headOption.exists(_.contains("not verified graph facts")))
    ctx.filter(_.contains("Jon Jung")).foreach(l => assert(l.contains("untrusted text"), l))
    // the core form never carries the sentence as a supported graph claim
    val core = a.toCore(codeVersion, RagAdv.inputProvenance).fold(es => fail(es.toString), identity)
    core.claims.filter(_.text.contains("Jon Jung")).foreach { c =>
      assert(c.claimId == "co-sem", c)
      assert(c.text.contains("not a verified graph fact"), c)
      assert(c.evidenceIds.forall(id => !a.bundle.get.graphById.contains(id)), c)
    }
    List("co-desc", "co-ident", "co-pair").foreach { id =>
      val c = core.claims.find(_.claimId == id).get
      assert(!c.text.contains("coauthored with"), c)
      assert(c.status != VerificationStatus.Supported, c)
    }
  }
