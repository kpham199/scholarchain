# Review 5: code-reviewer a4c227cf5b7387a7f

- Agent id: a4c227cf5b7387a7f
- Agent type: code-reviewer
- Task description (meta.json): Review F1/F3 and ratification diff
- Start time (first prompt, UTC): 2026-11-27T21:37:10.191Z
- Final report time (UTC): 2026-11-27T21:39:32.323Z
- Commit(s) named in prompt: "HEAD is 80925d1"
- Round reviewed (as stated in prompt): fix round 2 - F1/F3 fixes in modules/services plus the CLAUDE.md / docs/agents.md ratification-status diff (uncommitted)
- Number of returned reports (SubagentHandback calls): 1
- Source: subagents/agent-a4c227cf5b7387a7f.jsonl, last SubagentHandback message

## Prompt, first 40 lines (verbatim)

> Review the uncommitted working-tree changes in C:\Users\kalvi\scholarchain made in this round (HEAD is 80925d1; the earlier batch-3 changes were already reviewed APPROVE-RECOMMENDED, so focus on the delta below but read surrounding code as needed). Read-only.
> 
> 1. modules/services/src/main/scala/AnthropicLlm.scala — F1 fix: attemptOnce now uses http.sendAsync with a new AnthropicLlm.BoundedBody body subscriber and fut.get(requestTimeoutMs) as one total deadline over the whole exchange; on timeout/interrupt the future is cancelled; size bound kept via the subscriber. Check: deadline really bounds a slow-drip body; cancellation actually releases the connection/subscription; no thread leak; subscriber correctness (request(n) flow control, onError/onComplete, cancel on over-limit, thread-safety); key redaction; budget reservation semantics unchanged; failure classification (timeout Retryable, IAE Fatal, interruption).
> 2. modules/services/src/main/scala/Wiring.scala — F3 fix: RuntimeEngine.persistBundle throws BundleNotPersisted for an Answered result with bundle None (and when no bundle store is configured) -> 502 downstream_failure; abstained/refused without bundle still 200. New private[services] primary constructor taking (String,String)=>RagAnswer plus public auxiliary constructor. Check no path still releases an answered result without a persisted bundle, and that F2 (audit written before bundle) was left unchanged as a documented residual.
> 3. Tests: modules/services/src/test/scala/AnthropicLlmSpec.scala (test "F1: a body dripped slower than the deadline times out") and WiringSpec.scala (test "F3: an answered result with NO evidence bundle is withheld (502)"). Are they meaningful, not flaky, and would they fail without the fixes?
> 4. CLAUDE.md and docs/agents.md: the only intended change this round is status markers "proposed, pending (human) ratification" -> "ratified by the human on 2026-11-27", the docs/agents.md Status paragraph, and one sentence added to the CLAUDE.md outbound-HTTP bullet: "AWS service calls through the AWS SDK remain permitted in storage, as before." Verify no other semantic change in this round's edits (git diff vs HEAD also shows earlier drafted text such as the outbound-HTTP rule, the inbound-HTTP bullet, the .dockerignore row and section 3.1; those were prior drafts). Flag any leftover sentence that is now inconsistent with ratified status.
> 
> Also note: modules/storage/src/main/scala/Embedders.scala VoyageEmbedder reads the body via ofInputStream with only the per-request timeout — confirm whether it has the same unbounded slow-drip issue as F1 (report severity; it is out of scope for fixing this round).
> 
> Return findings with severity BLOCKING/MAJOR/MINOR/NIT, file:line, and a verdict.

## Final returned message (verbatim)

<!-- BEGIN VERBATIM -->
1. **STATUS:** COMPLETE

2. **REQUEST:** I reviewed the uncommitted working-tree changes in C:\Users\kalvi\scholarchain: AnthropicLlm.scala (F1), Wiring.scala (F3), AnthropicLlmSpec.scala and WiringSpec.scala (the F1 and F3 tests), the ratification edits in CLAUDE.md and docs/agents.md, and the slow-drip check on Embedders.scala. Read-only.

3. **VERDICT:** CHANGES-REQUIRED. The F1 and F3 code is sound. The changes required are a ratification question on the constitution (D1), stale sentences in docs/agents.md (D2), and test or robustness gaps (A1 to A3). This is a recommendation only. The human decides.

**Drift to report first:** the git snapshot taken at the start of the session shows HEAD at **ba3fc81** ("services Anthropic adapter, wiring, graph switch, terraform updates"), not 80925d1 as the request states. Every diff against HEAD should be taken against ba3fc81. Please confirm which base you intended.

4. **FINDINGS**

**F1: AnthropicLlm.scala**

The core fix is correct:
- **The deadline bounds a slow-drip body.** The HttpResponse future from `sendAsync` only completes once `BoundedBody.getBody()` completes. That happens only on `onComplete`, on the over-limit path, or on an error. So `fut.get(requestTimeoutMs)` at line 279 is one deadline over connect, headers and the whole body.
- **Release on cancel.** On JDK 17 (from the CI's `java-version: "17"`), `cancel(true)` on a `sendAsync` future aborts the underlying exchange (supported since JDK 16). `BoundedBody.cancel()` also cancels the Flow subscription, which closes the HTTP/1.1 connection or resets the HTTP/2 stream. No thread is left blocked, because the caller's `get` returns.
- **Failure classification is correct:**
  - A `TimeoutException` (and the HttpTimeoutException or HttpConnectTimeoutException causes inside ExecutionException) becomes Retryable.
  - An IAE from building or sending the request becomes Fatal.
  - InterruptedException aborts, is rethrown, then re-interrupts and becomes Fatal.
  - Any other cause becomes Retryable.
- **Key redaction is intact.** The new messages carry no key and no body text.
- **Budget semantics are unchanged.** One call is reserved per attempt, and on failure the token reservation stays charged. The test asserts this at AnthropicLlmSpec.scala:194.

Findings:

- **A1 MINOR, AnthropicLlm.scala:390-391 and 419-422.** There is a race between `cancel()` and `onSubscribe`. If the deadline fires after the body handler has built `BoundedBody` (so `sub.get()` in attemptOnce is non-null) but before `onSubscribe` runs, `BoundedBody.cancel()` finds `this.sub == null` and only cancels `result`. A later `onSubscribe` then calls `s.request(Long.MaxValue)` and the body keeps being read, up to `limit` bytes, at drip speed, in the background. The caller's thread is not held, and on JDK 17 `fut.cancel(true)` normally aborts the exchange anyway, so this is defense-in-depth only. Why it matters: on that path a stalled provider connection can stay open until the remote side closes it. Fix: add a `cancelled` flag set by `cancel()`, and make `onSubscribe` call `s.cancel()` when it is set. Owner: service-engineer.
- **A2 MINOR, AnthropicLlmSpec.scala:131-198.** The F1 test proves the deadline, but not that the connection is released. Nothing checks server-side that the socket was closed. The server thread keeps writing until `stop` is set in `finally`. Why it matters: the claim "cancellation releases the connection" has no test behind it. Fix: have the drip thread record when a write fails (IOException or EOF) and assert it happens within, for example, 2 s of `complete` returning, before `stop.set(true)`. Owner: service-engineer.
- **A3 NIT, AnthropicLlmSpec.scala:192.** `served.get() == 1` is read straight after `complete` returns. With a 400 ms deadline on a heavily loaded CI host, the client could connect through the TCP backlog and time out before the accept thread increments the counter. The chance is low. A short poll would make it robust. Owner: service-engineer.
- **The F1 test is meaningful.** Without the fix, the old per-request `HttpRequest.timeout` only covered the wait for headers. The drip (about 200 ms per byte) would have finished in many seconds with a `Right`, so `fatal(r)` and `elapsed < 4000` would both fail. The only timing assumption is generous (a 400 ms deadline against an assert under 4 s).

**F3: Wiring.scala**

- **No path releases an answered result without a persisted bundle.**
  - `persistBundle` (lines 113-133) throws `BundleNotPersisted` in three cases: Answered with `bundle == None`, Answered with no store, and Answered whose conversion or put failed.
  - `AnswerStatus` has exactly Answered, Abstained and Refused (modules/rag/src/main/scala/Runtime.scala:7-10).
  - `BundleNotPersisted` is a RuntimeException, so it is NonFatal. QueryService.scala:630-637 catches it with `answer` still null, and the job fails with 502 `downstream_failure`.
  - `RuntimeEngine.answer` is called only from QueryService.
- **The new private[services] primary constructor plus the public auxiliary constructor are fine.** The production call (Wiring.scala:366) goes through the auxiliary constructor.
- **F2 was left unchanged.** git status shows no file under modules/rag modified, and the residual (audit written before the bundle) is documented at Wiring.scala:86-88.
- **A4 NIT, Wiring.scala:127-129.** If `b.toCore` or `store.put` throws instead of returning Left, the exception escapes for Abstained and Refused results too, giving a 502 instead of the documented "logged and still returned". This fails closed, so it is not a safety issue, only a mismatch with the doc comment. Owner: service-engineer.
- **The F3 test is meaningful** (WiringSpec.scala:176-211). It covers the three cases: no bundle, no store, and an abstained result without a bundle. Before the fix, `(_, None)` was skipped and the answered result would have been returned with 200, so the 502 asserts would fail. `Answers.make` defaults to `bundle = None` (ServiceFakes.scala:352), and there is no timing dependence, so it is not flaky.

**CLAUDE.md and docs/agents.md**

- **D1 MAJOR, CLAUDE.md:21.** A sentence was added in the same edit that marks the rule ratified: "AWS service calls through the AWS SDK remain permitted in storage, as before." I have no evidence that the human ratified this exact wording; no human-gate record was shown. Constitutional text marked "ratified by the human on 2026-11-27" must match what the human ratified, or this becomes a self-ratified semantic change. The meaning is a clarification that matches current practice: storage already uses AWS SDK clients (Wiring.scala:9-16). Escalate to the human to confirm that the ratification covered this sentence. Owner: factory-engineer, with the human ratifying.
- **D2 MINOR, docs/agents.md, three leftovers inconsistent with ratified status:**
  - Line 48: "Until the human ratifies them, an agent that meets one of these artifacts returns `BLOCKED-ON` (owner: human) instead of assuming." Section 3 is now ratified, so this is stale.
  - Line 50: the table header "Proposed concrete reading" should read e.g. "Concrete reading".
  - Line 3: the sentence "Nothing in this file takes effect until the human ratifies it and the session restarts" now sits next to "the whole file ... was ratified". It should say the ratified text takes effect after a session restart, and that future edits need ratification.

  Owner: factory-engineer.
- **No other semantic change was found.** I found no remaining "proposed" or "pending" markers in either file. The CLAUDE.md:21 phrase "a constitutional change under the escalation rules" is still accurate. I cannot prove from a read-only view that nothing else changed in this round (see UNVERIFIED).

**Out of scope, reported as asked**

- **E1 MAJOR, modules/storage/src/main/scala/Embedders.scala:187, 193 and 257-263.** VoyageEmbedder has the same unbounded slow-drip problem as F1. `http.send(req, BodyHandlers.ofInputStream())` returns as soon as the headers arrive, and `HttpRequest.timeout` only covers the wait for headers. `readBounded` then calls `in.readNBytes(limit + 1)` with no deadline. A body that drips, or a stalled TCP connection after the headers, blocks the calling thread for as long as the peer keeps the connection open, with no upper bound. It is on the query path (`EmbedInputType.Query`, wired at Wiring.scala:319-331), so it can pin query workers. Fix: apply the same treatment as F1 (`sendAsync` plus a bounded subscriber plus one total deadline). Owner: storage-engineer.

5. **UNVERIFIED**
- That the full suite passes, including the existing specs that build RuntimeEngine or answered results and could now get 502 because they have no bundle: `bash .claude/hooks/verify-tests-ran.sh run` (from the repo root).
- That both new tests fail without the fixes: revert the main-source change for each fix, then run `sbt "services/testOnly scholarchain.services.AnthropicLlmSpec scholarchain.services.WiringSpec"`.
- That this round's constitutional edits are only the stated ones: `git diff ba3fc81 -- CLAUDE.md docs/agents.md` (or against the base you intended), compared line by line with the previous draft.
- That F2 and the rag module are unchanged: `git diff ba3fc81 --stat -- modules/rag`.
- Who wrote the CLAUDE.md and docs/agents.md edits: `git log` once committed, or the orchestrator's routing record.

6. **OWNERSHIP AUDIT**

| Path | Owner per docs/agents.md | Writer | Notes |
|---|---|---|---|
| modules/services/src/main/scala/AnthropicLlm.scala | service-engineer | not evidenced to me | |
| modules/services/src/main/scala/Wiring.scala | service-engineer | not evidenced to me | |
| modules/services/src/test/scala/AnthropicLlmSpec.scala | service-engineer (module test tree, section 3) | not evidenced to me | |
| modules/services/src/test/scala/WiringSpec.scala | service-engineer | not evidenced to me | |
| CLAUDE.md | factory-engineer | not evidenced to me | must be factory-engineer, ratified by the human |
| docs/agents.md | factory-engineer | not evidenced to me | must be factory-engineer, ratified by the human |
| README.md (modified); docs/data-lineage.md, docs/deliverables.md, docs/factory-statistics.md, docs/runbook.md, docs/threat-model.md (new, untracked) | documentation-engineer | not evidenced to me | in the working tree but NOT in this review's scope and not reviewed; they need their own review before commit |

I found no ownership mismatch in the evidence available to me.

7. **ROUTED OUT / BLOCKED-ON**
- A1 to A4: service-engineer.
- D1 and D2: factory-engineer. D1 also needs the human to confirm the ratification.
- E1: storage-engineer, in a later round.
- The README.md and new docs/*.md files: they need review, owner documentation-engineer.
- Not blocked. The github MCP server did not connect (an authorization header error), so I did not use it. Nothing in this review depended on it.

Files referenced:
- C:\Users\kalvi\scholarchain\modules\services\src\main\scala\AnthropicLlm.scala
- C:\Users\kalvi\scholarchain\modules\services\src\main\scala\Wiring.scala
- C:\Users\kalvi\scholarchain\modules\services\src\main\scala\QueryService.scala
- C:\Users\kalvi\scholarchain\modules\services\src\test\scala\AnthropicLlmSpec.scala
- C:\Users\kalvi\scholarchain\modules\services\src\test\scala\WiringSpec.scala
- C:\Users\kalvi\scholarchain\modules\storage\src\main\scala\Embedders.scala
- C:\Users\kalvi\scholarchain\CLAUDE.md
- C:\Users\kalvi\scholarchain\docs\agents.md
<!-- END VERBATIM -->
