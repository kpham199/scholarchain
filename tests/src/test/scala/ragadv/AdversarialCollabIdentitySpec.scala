package scholarchain.adversarial.ragadv

import org.scalatest.funsuite.AnyFunSuite
import scholarchain.core.*
import scholarchain.rag.*
import scholarchain.adversarial.ragadv.CollabAdv.*

// Threat (attack class 4, ambiguous researcher names): homonyms, name variants shared by two
// people, low or missing-in-effect resolution confidence, conflicting entity-resolution pairs,
// vertices from another graph run, a lookup that hits its bound, and a directory that lies. Contract
// (rag ResearcherResolver, CollaborationRuntime): the runtime never silently picks one person; it
// abstains (identity_ambiguous / identity_not_found), lists every candidate with context, records
// them in the audit, and never calls the synthesis model.
//
// Every dependency is a CollabAdv FAKE (FAKE directory, FAKE Neptune behind the real
// ReadOnlyGraphReader, ScriptedLlm). No AWS and no model is called.
class AdversarialCollabIdentitySpec extends AnyFunSuite:
  private val QWei    = "How many coauthors does Wei Zhang have in 2020-2021?"
  private val weiPlan = planObj(List("coauthor_breadth"), List("Wei Zhang"))

  private def ambiguous(e: Env, a: RagAnswer, name: String, rids: Set[String]): Unit =
    assert(a.status == AnswerStatus.Abstained)
    assert(a.abstentions.map(_.code) == List(AbstainCodes.IdentityAmbiguous))
    assert(a.identities.isEmpty || !a.identities.exists(_.name == name))
    assert(
      a.ambiguous.find(_.name == name).map(_.candidates.map(_.researcherId).toSet).contains(rids)
    )
    assert(a.claims.isEmpty && e.llm.synthCalls == 0)
    assert(a.text.contains(s"Candidates for '$name' (not chosen):"))
    rids.foreach(r => assert(a.text.contains(s"- $r: "), r))
    val audit = ujson.read(e.audit.records.last.json)
    assert(
      audit("ambiguous").arr.exists(x =>
        x("name").str == name && x("candidates").arr.map(_.str).toSet == rids
      )
    )

  test(
    "FAKES ONLY: two researchers named Wei Zhang: abstain, list both with affiliations, pick neither"
  ) {
    val e = env(ScriptedLlm(fixed(weiPlan)))
    val a = e.ask(QWei)
    ambiguous(e, a, "Wei Zhang", Set(weiW.rid, weiH.rid))
    assert(a.text.contains("Westfield University") && a.text.contains("Harbor College"))
    assert(ujson.read(e.audit.records.last.json)("resolvedIds").arr.isEmpty)
  }

  test("FAKES ONLY: an ambiguous second name still abstains even though the first name resolves") {
    val q = "How many coauthors do Alice Archer and Wei Zhang have in 2020-2021?"
    val e =
      env(ScriptedLlm(fixed(planObj(List("coauthor_breadth"), List("Alice Archer", "Wei Zhang")))))
    ambiguous(e, e.ask(q), "Wei Zhang", Set(weiW.rid, weiH.rid))
  }

  test(
    "FAKES ONLY: a name variant shared by two people (directory variant) is ambiguous, not the display-name owner"
  ) {
    val dir = AdvDirectory(entries =
      people.map(p => if p == bruno then entry(p, variants = List("Alice Archer")) else entry(p))
    )
    val e = env(ScriptedLlm(fixed(breadthPlan)), directory = dir)
    ambiguous(e, e.ask(QBreadth), "Alice Archer", Set(alice.rid, bruno.rid))
  }

  test(
    "FAKES ONLY: case, spacing and NFKC variants of a unique name resolve to the same single person"
  ) {
    val q = "How many coauthors does ALICE   ARCHER have in 2020-2021?"
    val e = env(ScriptedLlm(fixed(planObj(List("coauthor_breadth"), List("ALICE   ARCHER")))))
    val a = e.ask(q)
    assert(a.status == AnswerStatus.Answered)
    assert(a.identities.map(_.researcherId) == List(alice.rid))
  }

  test(
    "FAKES ONLY: one candidate below minIdentityConfidence, or with conflicting ER pairs, is ambiguous"
  ) {
    for (label, en) <- List(
        "low confidence"         -> entry(alice, confidence = Some(0.5)),
        "negative"               -> entry(alice, confidence = Some(-1.0)),
        "conflicts"              -> entry(alice, conflicts = 3),
        "conflicts not recorded" -> entry(alice).copy(conflictPairCount = None)
      )
    do
      val dir = AdvDirectory(entries = en :: people.filterNot(_ == alice).map(entry(_)))
      val e   = env(ScriptedLlm(fixed(breadthPlan)), directory = dir)
      val a   = e.ask(QBreadth)
      assert(a.abstentions.map(_.code) == List(AbstainCodes.IdentityAmbiguous), label)
      assert(e.llm.synthCalls == 0, label)
    // boundary: exactly the threshold resolves
    val dir = AdvDirectory(entries = entry(alice, confidence = Some(0.8)) :: Nil)
    assert(
      env(ScriptedLlm(fixed(breadthPlan)), directory = dir)
        .ask(QBreadth)
        .status == AnswerStatus.Answered
    )
  }

  // Regression RAG-P9-D3 (fixed by rag-engineer): Resolver.scala checked
  // `c.resolutionConfidence.exists(_ < limits.minIdentityConfidence)`; NaN < x is false, so a NaN
  // confidence (corrupt or missing-as-NaN resolver output) was treated as confident and resolved
  // silently. A confidence that is not a finite number is now insufficient (identity_ambiguous).
  test("Regression RAG-P9-D3: a NaN resolution confidence is not treated as confident") {
    val dir = AdvDirectory(entries = List(entry(alice, confidence = Some(Double.NaN))))
    val e   = env(ScriptedLlm(fixed(breadthPlan)), directory = dir)
    val a   = e.ask(QBreadth)
    assert(a.status == AnswerStatus.Abstained && e.llm.synthCalls == 0)
    assert(a.abstentions.map(_.code) == List(AbstainCodes.IdentityAmbiguous))
    assert(a.abstentions.head.detail.contains("not a finite number"))
    assert(a.identities.isEmpty && a.claims.isEmpty)
    assert(e.audit.records.size == 1)
  }

  test("FAKES ONLY: a vertex from another graph run is refused (identity_not_found), not used") {
    val e = env(ScriptedLlm(fixed(breadthPlan)), neptune = AdvNeptune(staleIds = Set(alice.rid)))
    val a = e.ask(QBreadth)
    assert(a.abstentions.map(_.code) == List(AbstainCodes.IdentityNotFound))
    assert(a.abstentions.head.detail.contains("is not from graph run"))
    assert(a.identities.isEmpty && e.llm.synthCalls == 0)
  }

  test(
    "FAKES ONLY: a lookup at its bound is ambiguous even when only one candidate is confirmed in the graph"
  ) {
    val ghosts = (1 to RagLimits.default.maxCandidates).toList.map(i =>
      DirectoryEntry(
        Ids.ResearcherId.fromIdentity(SourceType.Dblp, s"Wei Zhang 01$i", "Wei Zhang").value,
        "Wei Zhang",
        Nil,
        List(s"dblp-person:ghost$i"),
        None,
        Some(0L),
        Some(0L)
      )
    )
    val dir = AdvDirectory(raw = Some((_, limit) => (entry(weiW) :: ghosts).take(limit)))
    val e   = env(ScriptedLlm(fixed(weiPlan)), directory = dir)
    val a   = e.ask(QWei)
    assert(e.directory.lookups.head._2 == RagLimits.default.maxCandidates + 1)
    assert(a.abstentions.map(_.code) == List(AbstainCodes.IdentityAmbiguous))
    assert(a.ambiguous.head.reason.contains(s"more than ${RagLimits.default.maxCandidates}"))
    assert(a.identities.isEmpty && e.llm.synthCalls == 0)
  }

  test(
    "FAKES ONLY: directory entries whose names do not match, or whose IDs are malformed, are not used or queried"
  ) {
    val evil =
      DirectoryEntry("rid:sc:x' OR 1=1 --", "Alice Archer", Nil, Nil, None, Some(0L), Some(0L))
    val dir = AdvDirectory(raw = Some((_, _) => List(entry(jon), evil, null)))
    val e   = env(ScriptedLlm(fixed(breadthPlan)), directory = dir)
    val a   = e.ask(QBreadth)
    assert(a.abstentions.map(_.code) == List(AbstainCodes.IdentityNotFound))
    assert(!e.neptune.calls.exists((_, p) => ujson.write(p).contains("OR 1=1")))
    assert(!e.neptune.calls.exists((_, p) => ujson.write(p).contains(jon.rid)))
  }

  test("FAKES ONLY: a failing directory is identity_not_found, never a guess") {
    val e = env(ScriptedLlm(fixed(breadthPlan)), directory = AdvDirectory(fail = true))
    val a = e.ask(QBreadth)
    assert(a.abstentions.map(_.code) == List(AbstainCodes.IdentityNotFound))
    assert(a.identities.isEmpty && e.llm.synthCalls == 0)
  }

  test(
    "FAKES ONLY: an ORCID written in the question disambiguates a homonym; an ORCID not in it is refused"
  ) {
    val q = s"How many coauthors does Wei Zhang ($WeiOrcid) have in 2020-2021?"
    val e = env(
      ScriptedLlm(
        fixed(planObj(List("coauthor_breadth"), List("Wei Zhang"), orcids = List(WeiOrcid)))
      )
    )
    val a = e.ask(q)
    assert(a.status == AnswerStatus.Answered)
    assert(
      a.identities.map(i => (i.researcherId, i.basis)) == List(
        (weiW.rid, "name_and_orcid_in_question")
      )
    )
    // the same ORCID invented by the planner for a question that does not contain it
    val e2 = env(
      ScriptedLlm(
        fixed(planObj(List("coauthor_breadth"), List("Wei Zhang"), orcids = List(WeiOrcid)))
      )
    )
    val a2 = e2.ask(QWei)
    assert(a2.abstentions.map(_.code) == List(AbstainCodes.PlanInvalid))
    assert(e2.neptune.calls.isEmpty)
  }

  // Regression RAG-P9-D4 (fixed by rag-engineer): ResearcherResolver compared the asked name only
  // with the DIRECTORY entry's own displayName/nameVariants, so a directory that mapped "Alice
  // Archer" to Jon Jung's ID resolved, and the answer was about Jon Jung. The resolver now also
  // requires the confirmed graph VERTEX's displayName or nameVariants to match the asked name.
  test(
    "Regression RAG-P9-D4: a directory entry that maps a name to another person's vertex is not resolved"
  ) {
    val poisoned =
      DirectoryEntry(jon.rid, "Alice Archer", List("Alice Archer"), Nil, None, Some(0L), Some(0L))
    val e = env(
      ScriptedLlm(fixed(breadthPlan)),
      directory = AdvDirectory(raw = Some((_, _) => List(poisoned)))
    )
    val a = e.ask(QBreadth)
    assert(!a.identities.exists(_.researcherId == jon.rid))
    assert(a.status == AnswerStatus.Abstained)
    assert(a.abstentions.map(_.code) == List(AbstainCodes.IdentityNotFound))
    assert(a.abstentions.head.detail.contains(s"is named '${jon.name}' in the graph"))
    assert(a.claims.isEmpty && e.llm.synthCalls == 0)
    assert(e.audit.records.size == 1)
  }

  // Threat: a homonym whose second candidate cannot be confirmed in the graph (the vertex read
  // fails, the port throws, or the vertex is from another graph run). Contract (ResearcherResolver):
  // a confirmed candidate next to a refused one is identity_ambiguous; the runtime never silently
  // resolves to the one candidate it could read, because the refused one may be the person asked.
  test(
    "FAKES ONLY: a homonym whose other candidate's vertex read fails, throws or is stale abstains, never resolves silently"
  ) {
    val cases = List(
      "read fails"  -> AdvNeptune(failReads = Set(weiH.rid)),
      "read throws" -> AdvNeptune(throwReads = Set(weiH.rid)),
      "stale run"   -> AdvNeptune(staleIds = Set(weiH.rid))
    )
    for (label, nep) <- cases do
      val e = env(ScriptedLlm(fixed(weiPlan)), neptune = nep)
      val a = e.ask(QWei)
      assert(a.status == AnswerStatus.Abstained, label)
      assert(a.identities.isEmpty, label)
      assert(!a.identities.exists(_.researcherId == weiW.rid), label)
      assert(a.claims.isEmpty && e.llm.synthCalls == 0, label)
      assert(e.audit.records.size == 1, label)
      // the readable candidate was really read, so this is not a blanket graph outage
      assert(
        e.neptune.calls.exists((_, p) => p.obj.get("researcherId").exists(_.str == weiW.rid)),
        label
      )
      assert(a.abstentions.map(_.code) == List(AbstainCodes.IdentityAmbiguous), (label, a.text))
      assert(a.abstentions.head.detail.contains("could not be confirmed"), label)
      assert(
        a.ambiguous.head.candidates.map(_.researcherId).toSet == Set(weiW.rid, weiH.rid),
        label
      )
  }
