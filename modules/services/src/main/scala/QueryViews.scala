package scholarchain.services

import java.time.Instant
import scholarchain.rag.*

/** Fixed client messages for the runtime's abstention codes.
  *
  * The CODE always reaches the client unchanged (Phase 9 gate condition 1): it is copied from the
  * answer, never re-mapped, and a code this table does not know still passes through with a generic
  * message. The runtime's own `detail` text is NOT forwarded: it can carry model output (planner
  * names, schema errors quoting model text) or store messages, so the client gets these fixed
  * messages instead (gate condition 4). The full detail stays in the audit record.
  */
object AbstentionMessages:
  val byCode: Map[String, String] = Map(
    AbstainCodes.QuestionInvalid -> "the question was refused by the runtime's input checks",
    AbstainCodes.PlanInvalid     ->
      "the question could not be turned into a valid query plan; rephrase it with the researcher names and window written out",
    AbstainCodes.WindowNotComputed ->
      "the question names a time window that the loaded graph run did not compute",
    AbstainCodes.TemporalNeedsTwoWindows ->
      "a temporal comparison needs two windows written in the question",
    AbstainCodes.IdentityNotFound ->
      "a researcher named in the question was not found in the loaded graph",
    AbstainCodes.IdentityAmbiguous ->
      "a researcher name in the question matches more than one identity; see the candidates",
    AbstainCodes.SubjectMissing -> "the question needs a named researcher",
    AbstainCodes.PathNeedsTwo   -> "a collaboration path needs exactly two named researchers",
    AbstainCodes.GlobalRankingUnsupported ->
      "rankings over the whole graph are not supported; name the researchers to rank",
    AbstainCodes.TopicFilterUnsupported ->
      "topic filters are not supported: the graph has no topic relation",
    AbstainCodes.NoEvidence       -> "the graph holds no evidence for the planned operations",
    AbstainCodes.SynthesisInvalid ->
      "the answer model's output failed validation; nothing is presented as fact",
    AbstainCodes.NoVerifiedClaims ->
      "no claim could be verified against the evidence; nothing is presented as fact",
    AbstainCodes.AuditFailed ->
      "the audit record could not be persisted, so no unaudited answer is released",
    AbstainCodes.VenueFilterUnsupported ->
      "venue filters are not supported: the graph has no venue relation",
    AbstainCodes.ContextBudgetExceeded ->
      "the evidence for this question is over the context budget; narrow the question",
    AbstainCodes.InternalError ->
      "a runtime stage failed; nothing is presented as fact"
  )

  def message(code: String): String =
    byCode.getOrElse(code, "the runtime did not present an answer for this question")

/** Every JSON view of a finished query. Rules (Phase 9 gate conditions):
  *
  *   1. every abstention code of the answer is listed unchanged, in order;
  *   2. a refused or abstained answer shows NO claims (the claim list is empty and nothing is
  *      counted as withheld);
  *   3. `latencyMs` is the runtime's measurement only when it is a real one (>= 0); the runtime's
  *      `-1` ("the clock failed") is shown as `latencyMs: null, clockFailed: true`;
  *   4. only VERIFIED claims are shown, as text restated from the cited evidence
  *      ([[ClaimRendering.coreText]]); the model's claim text, its claim IDs, PARTIALLY_SUPPORTED,
  *      UNSUPPORTED and CONFLICTING claims, verifier reasons, LLM error strings and the runtime's
  *      composed `text` (which lists unverified claims) never appear. Claims are renumbered
  *      `claim-<n>` in the answer's claim order. An ANSWERED query whose claims all failed
  *      verification shows `presentedClaims: 0` and the notice `no_verified_claims_presented`, and
  *      its explain status is `no_claim_presented`, never `verified`;
  *   5. strings the planner chose (plan names, topic, venue, institution; identity and candidate
  *      names; the identity note "resolved from '<name>'") are never shown as the model wrote them:
  *      each is replaced by the span of the user's OWN question that rag accepted it for
  *      ([[QuestionSpans]]), or omitted when no such span exists.
  */
object QuestionSpans:
  // letters, combining marks and digits: a decomposed accent stays inside its token, so a span
  // taken from the question is always a substring of the text the user wrote
  private val Token = "[\\p{L}\\p{M}\\p{N}]+".r

  /** Every planner-chosen free string of an answer: identity and candidate names, and the plan's
    * names, institution, topic and venue. Notes that embed any of them are rewritten by [[note]].
    */
  def plannerStrings(a: RagAnswer): List[String] =
    (a.identities.map(_.name) ++ a.ambiguous.map(_.name) ++ a.plan.toList.flatMap(p =>
      p.names ++ p.institution.toList ++ p.topic.toList ++ p.venue.toList
    ) ++ a.bundle.toList.flatMap(_.identities.map(_.name)))
      .filter(_ != null)
      .distinct
      .sortBy(-_.length) // longest first, so a name inside another is not replaced first

  /** The shortest-starting span of `question`, cut at token boundaries, whose rag normal form
    * ([[PlanSchema.fold]]: NFKC, lower case, every non letter-or-digit run one space) equals that
    * of `value`. This is the span rag's `PlanSchema.occursIn` accepted `value` for.
    */
  def find(question: String, value: String): Option[String] =
    if question == null || value == null then None
    else
      val target = PlanSchema.fold(value)
      val words  = target.trim.split(" ").count(_.nonEmpty)
      if words == 0 then None
      else
        val toks = Token.findAllMatchIn(question).toVector
        toks.indices.iterator
          .flatMap(i =>
            (i until math.min(toks.size, i + words + 2)).iterator
              .map(j => question.substring(toks(i).start, toks(j).end))
          )
          .find(span => PlanSchema.fold(span) == target)

  /** The plan as JSON with every planner-chosen free string re-derived from the question. Enum or
    * format-validated fields (operations, metric, windows, ORCID iDs, templates) are kept.
    */
  def plan(p: RagPlan, question: String): ujson.Obj =
    val j = p.toJson
    j("researcherNames") = ujson.Arr.from(p.names.flatMap(find(question, _)).map(ujson.Str(_)))
    for (k, v) <- List("topic" -> p.topic, "venue" -> p.venue, "institution" -> p.institution) do
      j(k) = v.flatMap(find(question, _)).fold(ujson.Null)(ujson.Str(_))
    j

  /** `"name"` from the question, or no field at all. */
  def nameField(question: String, name: String): List[(String, ujson.Value)] =
    find(question, name).map(s => "name" -> ujson.Str(s)).toList

  /** A fact note with every planner name replaced by its question span (or dropped). */
  def note(question: String, note: String, names: List[String]): String =
    names.distinct.foldLeft(note) { (n, name) =>
      find(question, name) match
        case Some(s) => n.replace(s"'$name'", s"'$s'")
        case None    =>
          n.replace(s"resolved from '$name' ", "resolved ").replace(s"'$name'", "[omitted]")
    }

object QueryViews:
  def iso(ms: Long): String = Instant.ofEpochMilli(ms).toString

  def evidenceId(queryId: String, localId: String): String = s"$queryId.$localId"

  private val EvidencePattern = "(q-[0-9a-f]{32})\\.([GS][1-9][0-9]{0,4})".r

  def parseEvidenceId(s: String): Option[(String, String)] = s match
    case EvidencePattern(q, l) => Some((q, l))
    case _                     => None

  def isAnswered(a: RagAnswer): Boolean = a.status == AnswerStatus.Answered

  /** The claims a client may see, with their service claim IDs. */
  def shownClaims(a: RagAnswer): List[(String, VerifiedClaim)] =
    if !isAnswered(a) then Nil
    else
      a.claims.zipWithIndex.collect {
        case (v, i) if v.verdict == Verdict.Verified => (s"claim-${i + 1}", v)
      }

  def latencyFields(a: RagAnswer): List[(String, ujson.Value)] =
    if a.latencyMs >= 0 then
      List("latencyMs"    -> ujson.Num(a.latencyMs.toDouble), "clockFailed" -> false)
    else List("latencyMs" -> ujson.Null, "clockFailed"                      -> true)

  def abstentions(a: RagAnswer): ujson.Arr =
    ujson.Arr.from(
      a.abstentions.map(x =>
        ujson.Obj("code" -> x.code, "message" -> AbstentionMessages.message(x.code))
      )
    )

  private def strs(xs: Iterable[String]) = ujson.Arr.from(xs.map(ujson.Str(_)))

  val NoVerifiedClaimsNotice = "no_verified_claims_presented"

  /** Fixed notices about the answer (not abstentions: the runtime did answer). */
  def notices(a: RagAnswer): List[String] =
    if isAnswered(a) && shownClaims(a).isEmpty then List(NoVerifiedClaimsNotice) else Nil

  private def text(qid: String, a: RagAnswer, shown: List[(String, VerifiedClaim)]): String =
    if isAnswered(a) && shown.isEmpty then
      s"Status: answered, but no claim passed verification, so no finding is presented as fact (${a.claims.size} withheld)."
    else if isAnswered(a) then
      val lines = shown.map { (_, v) =>
        val ids = v.supportingIds.map(evidenceId(qid, _)).mkString(", ")
        s"- ${ClaimRendering.coreText(v, a.bundle)} [$ids]"
      }
      val glossary = MetricGlossary.lines(shown.map(_._2.claim.attribute).toSet)
      (s"Verified findings (${shown.size}), restated from the cited evidence:" :: lines ++
        (if glossary.isEmpty then Nil else "Measures:" :: glossary.map("- " + _))).mkString("\n")
    else
      (s"Status: ${a.status.wire}. No claim is presented as fact." ::
        a.abstentions.map(x => s"Reason (${x.code}): ${AbstentionMessages.message(x.code)}"))
        .mkString("\n")

  def query(rec: QueryRecord): ujson.Obj =
    val a      = rec.answer
    val qid    = rec.queryId
    val shown  = shownClaims(a)
    val claims = shown.map { (cid, v) =>
      ujson.Obj(
        "claimId"     -> cid,
        "type"        -> v.claim.tpe.wire,
        "verdict"     -> v.verdict.wire,
        "text"        -> ClaimRendering.coreText(v, a.bundle),
        "evidenceIds" -> strs(v.supportingIds.map(evidenceId(qid, _)))
      )
    }
    val evidence = a.bundle.toList.flatMap(b =>
      b.graph.map(g => (g.id, "graph_fact")) ++ b.semantic.map(s => (s.id, "semantic_context"))
    )
    ujson.Obj.from(
      List(
        "queryId"   -> ujson.Str(qid),
        "requestId" -> ujson.Str(rec.requestId),
        "status"    -> ujson.Str(a.status.wire),
        "answer"    -> ujson.Obj(
          "text"            -> text(qid, a, shown),
          "claims"          -> ujson.Arr.from(claims),
          "presentedClaims" -> shown.size,
          // a count only; for a refused or abstained answer always 0 (nothing is shown or counted)
          "unverifiedClaimsWithheld" -> (if isAnswered(a) then a.claims.size - shown.size else 0),
          "notices"                  -> strs(notices(a))
        ),
        "abstentions" -> abstentions(a),
        "ambiguous"   -> ujson.Arr.from(a.ambiguous.map { x =>
          ujson.Obj.from(
            QuestionSpans.nameField(rec.question, x.name) :+
              ("candidates" -> ujson.Arr.from(x.candidates.map { c =>
                ujson.Obj(
                  "researcherId" -> c.researcherId,
                  "displayName"  -> c.displayName,
                  "affiliations" -> strs(c.affiliations)
                )
              }))
          )
        }),
        "identities" -> ujson.Arr.from(a.identities.map { i =>
          ujson.Obj.from(
            QuestionSpans.nameField(rec.question, i.name) ++ List(
              "researcherId" -> ujson.Str(i.researcherId),
              "displayName"  -> ujson.Str(i.displayName),
              "basis"        -> ujson.Str(i.basis)
            )
          )
        }),
        "evidence" -> ujson.Arr.from(evidence.map { (id, kind) =>
          val gid = evidenceId(qid, id)
          ujson.Obj("evidenceId" -> gid, "kind" -> kind, "link" -> s"/v1/evidence/$gid")
        }),
        "gaps"       -> strs(a.bundle.toList.flatMap(_.gaps.map(_.code)).distinct),
        "provenance" -> provenance(a)
      ) ++ latencyFields(a) ++ List(
        "links" -> ujson.Obj("explain" -> s"/v1/explain/$qid")
      )
    )

  def provenance(a: RagAnswer): ujson.Obj =
    ujson.Obj.from(
      (a.provenance + ("audit.ref" -> s"audit:${a.requestId}")).toList.sorted.map((k, v) =>
        k -> ujson.Str(v)
      )
    )

  def job(j: Job): ujson.Obj =
    val links = ujson.Obj("self" -> s"/v1/jobs/${j.jobId}")
    if j.state == JobState.Succeeded then
      links("result") = s"/v1/jobs/${j.jobId}/result"
      links("explain") = s"/v1/explain/${j.queryId}"
    ujson.Obj(
      "jobId"      -> j.jobId,
      "queryId"    -> j.queryId,
      "mode"       -> j.mode,
      "state"      -> j.state.wire,
      "stage"      -> j.stage,
      "createdAt"  -> iso(j.createdAtMs),
      "startedAt"  -> j.startedAtMs.fold(ujson.Null)(t => ujson.Str(iso(t))),
      "finishedAt" -> j.finishedAtMs.fold(ujson.Null)(t => ujson.Str(iso(t))),
      "error" -> j.error.fold(ujson.Null)((c, m) => ujson.Obj("code" -> c.wire, "message" -> m)),
      "links" -> links
    )

  /** Stages the workflow executed, derived from what the answer recorded. */
  def stages(a: RagAnswer): List[String] =
    val calls = a.llmCalls.map(_.promptId).toSet
    List(
      Some("validate"),
      Option.when(calls.contains(Prompts.Planner.id) || a.plan.isDefined)("plan"),
      Option.when(a.graphReads.nonEmpty || a.identities.nonEmpty || a.ambiguous.nonEmpty)(
        "resolve_and_read_graph"
      ),
      Option.when(a.bundle.isDefined)("evidence_bundle"),
      Option.when(calls.contains(Prompts.Synthesis.id))("synthesis"),
      Option.when(a.claims.nonEmpty)("verification"),
      Some("audit")
    ).flatten

  def explain(rec: QueryRecord): ujson.Obj =
    val a       = rec.answer
    val qid     = rec.queryId
    val shown   = shownClaims(a)
    val calls   = a.llmCalls
    val bundle  = a.bundle
    val verdict = (v: Verdict) => a.claims.count(_.verdict == v)
    val scores  = bundle.toList.flatMap(b =>
      b.graph.map(g =>
        ujson.Obj(
          "evidenceId" -> evidenceId(qid, g.id),
          "kind"       -> "graph_fact",
          "score"      -> 1.0,
          "basis"      -> "exact stored graph value (not a similarity)",
          "role"       -> (g.fact.priority match
            case 0 => "primary"
            case 1 => "supporting"
            case _ => "context")
        )
      ) ++ b.semantic.map { s =>
        val d = s.distance.filter(x => x >= 0 && !x.isNaN && !x.isInfinite)
        ujson.Obj(
          "evidenceId" -> evidenceId(qid, s.id),
          "kind"       -> "semantic_context",
          "score"      -> d.fold(0.0)(x => 1.0 / (1.0 + x)),
          "basis"      -> "vector similarity 1/(1+distance); descriptive only, never proof",
          "distance"   -> d.fold(ujson.Null)(ujson.Num(_))
        )
      }
    )
    val auditFailed = a.abstentions.exists(_.code == AbstainCodes.AuditFailed)
    ujson.Obj.from(
      List(
        "queryId"        -> ujson.Str(qid),
        "status"         -> ujson.Str(a.status.wire),
        "queryPlan"      -> a.plan.fold(ujson.Null)(QuestionSpans.plan(_, rec.question)),
        "stagesExecuted" -> strs(stages(a)),
        "promptVersions" -> ujson.Arr.from(
          calls
            .map(c =>
              ujson.Obj(
                "promptId"      -> c.promptId,
                "promptVersion" -> c.promptVersion,
                "promptSha256"  -> c.promptSha256,
                "schemaVersion" -> c.schemaVersion
              )
            )
            .distinct
        ),
        "modelVersions" -> ujson.Arr.from(
          calls.map(c => ujson.Obj("promptId" -> c.promptId, "modelId" -> c.modelId)).distinct
        ),
        "evidenceIds"     -> strs(bundle.toList.flatMap(_.evidenceIds).map(evidenceId(qid, _))),
        "scoreComponents" -> ujson.Arr.from(scores),
        "counters"        -> ujson.Obj(
          "llmCalls"                 -> calls.size,
          "llmAttempts"              -> calls.map(_.attempts).sum,
          "llmFailedAttempts"        -> calls.map(_.errors.size).sum,
          "inputTokens"              -> calls.flatMap(_.inputTokens).sum.toDouble,
          "outputTokens"             -> calls.flatMap(_.outputTokens).sum.toDouble,
          "graphReads"               -> a.graphReads.size,
          "graphRows"                -> a.graphReads.map(_.rows).sum,
          "graphReadsTruncated"      -> a.graphReads.count(_.truncated),
          "graphReadsFailed"         -> a.graphReads.count(_.error.isDefined),
          "graphEvidence"            -> bundle.fold(0)(_.graph.size),
          "semanticEvidence"         -> bundle.fold(0)(_.semantic.size),
          "gaps"                     -> bundle.fold(0)(_.gaps.size),
          "claimsVerified"           -> verdict(Verdict.Verified),
          "claimsPartiallySupported" -> verdict(Verdict.PartiallySupported),
          "claimsUnsupported"        -> verdict(Verdict.Unsupported),
          "claimsConflicting"        -> verdict(Verdict.Conflicting)
        ),
        "verification" -> ujson.Obj(
          "verifierVersion" -> a.provenance.getOrElse("verifier.version", "unknown"),
          "status"          -> (
            if a.claims.isEmpty then "not_run"
            else if isAnswered(a) && shown.nonEmpty then "verified"
            else "no_claim_presented"
          ),
          // only for an answered query, and only the shown (VERIFIED) claims
          "claims" -> ujson.Arr.from(
            shown.map((cid, v) =>
              ujson.Obj(
                "claimId"     -> cid,
                "verdict"     -> v.verdict.wire,
                "evidenceIds" -> strs(v.supportingIds.map(evidenceId(qid, _)))
              )
            )
          )
        ),
        "abstentions" -> abstentions(a),
        "notices"     -> strs(notices(a)),
        "audit"       -> ujson.Obj(
          "ref"                 -> s"audit:${a.requestId}",
          "status"              -> (if auditFailed then "failed" else "persisted"),
          "runtimeAnswerSha256" -> a.answerSha256
        ),
        "reasoning" -> ujson.Str(
          "not recorded: the runtime keeps no model reasoning; plans and claims are schema-validated structured outputs"
        )
      ) ++ latencyFields(a)
    )

  def evidence(rec: QueryRecord, localId: String): Option[ujson.Obj] =
    val qid = rec.queryId
    rec.answer.bundle.flatMap { b =>
      val prov = ujson.Obj.from(
        (b.provenance ++ Map(
          "bundleId"      -> b.bundleId,
          "planId"        -> b.planId,
          "graphRunId"    -> b.graphRunId,
          "metricVersion" -> b.metricVersion
        )).toList.sorted.map((k, v) => k -> ujson.Str(v))
      )
      b.graphById.get(localId).map { g =>
        val f   = g.fact
        val ref = f.refs.headOption.getOrElse(f.subjects.headOption.getOrElse(""))
        ujson.Obj(
          "evidenceId"   -> evidenceId(qid, g.id),
          "queryId"      -> qid,
          "kind"         -> "graph_fact",
          "sourceRecord" -> ujson.Obj(
            "type"        -> f.tpe.wire,
            "subjectIds"  -> strs(f.subjects),
            "attribute"   -> f.attribute,
            "value"       -> f.value.fold(ujson.Null)(ujson.Str(_)),
            "window"      -> f.window.fold(ujson.Null)(ujson.Str(_)),
            "derived"     -> g.derivedFromIds.nonEmpty,
            "derivedFrom" -> strs(g.derivedFromIds.map(evidenceId(qid, _)))
          ),
          "sourceUri" -> s"graph://${b.graphRunId}/$ref",
          "pointer"   -> ujson.Obj("graphPath" -> strs(f.refs), "retrievalStep" -> f.step),
          "content"   -> ujson.Obj(
            "summary" -> s"${f.attribute}=${f.value.getOrElse("null")}".take(500),
            "note"    -> QuestionSpans
              .note(
                rec.question,
                f.note,
                QuestionSpans.plannerStrings(rec.answer)
              )
              .take(300)
          ),
          "provenance" -> prov
        )
      } orElse b.semanticById.get(localId).map { s =>
        ujson.Obj(
          "evidenceId"   -> evidenceId(qid, s.id),
          "queryId"      -> qid,
          "kind"         -> "semantic_context",
          "untrusted"    -> true,
          "sourceRecord" -> ujson.Obj(
            "docKind"    -> s.kind.wire,
            "entityId"   -> s.entityId,
            "window"     -> s.window.fold(ujson.Null)(ujson.Str(_)),
            "key"        -> s.key,
            "textSha256" -> s.textSha256
          ),
          "sourceUri" -> s.sourceRef,
          "pointer"   -> ujson.Obj(
            "textPointer"   -> ujson.Obj("key" -> s.key, "truncated" -> s.truncated),
            "graphPointers" -> strs(s.pointers),
            "retrievalStep" -> s.step
          ),
          "content" -> ujson.Obj(
            "snippet" -> s.text.take(600),
            "note"    -> "retrieved descriptive text: untrusted, not a verified graph fact"
          ),
          "provenance" -> prov
        )
      }
    }
