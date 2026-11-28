# service-engineer a20eab4eb9647fa64

- Agent id: a20eab4eb9647fa64
- Agent type: service-engineer
- Task description (meta.json): Fix F1 and F3
- Start time (first prompt, UTC): 2026-11-27T21:18:04.617Z
- Final report time (UTC): 2026-11-27T21:26:10.573Z
- Commit(s) named in prompt: NOT FOUND (no "HEAD <sha>" in prompt)
- Number of returned reports (SubagentHandback calls): 1
- Source: subagents/agent-a20eab4eb9647fa64.jsonl, last SubagentHandback message

## Prompt, first 40 lines (verbatim)

> Human order, fix two final-review MINORs in modules/services (your module only). Do NOT run sbt check (the orchestrator runs the single check afterwards); you may run targeted `sbt "services/testOnly ..."` but keep each Bash call under ~170 s and never run more than one sbt. No live API calls, no secrets, no commit.
> 
> F1 (AnthropicLlm.scala ~lines 243, 250-252): the response body read has no deadline, so a slow-dripping body can hang a job thread. Fix: enforce a bounded total deadline on the whole exchange including the body read (e.g. derive it from the configured requestTimeoutMs; use sendAsync + get(timeout) / orTimeout and cancel, or a bounded read loop with an overall deadline), keep the existing response-size bound, and map a timeout to the same failure path as a request timeout (key still redacted, budget reservation semantics unchanged). Add a feature test with a loopback server that sends headers then drips the body slower than the deadline; the test must fail without the fix and finish quickly with it.
> 
> F3 (Wiring.scala ~lines 101-118): an Answered result whose evidence bundle is None is currently released. Fix: such a result must never be released as an answer: refuse/abstain fail-closed (follow the existing fail-closed pattern used when the bundle store fails, e.g. 502 or abstained, whichever is consistent with the existing code; state which). Add a feature test that fails without the fix.
> 
> F2 (audit written before bundle) is NOT to be changed; it stays a documented gate condition. If a code comment already documents it, leave it.
> 
> Report: files changed, the exact behavior for both, the test names, and targeted test results.

## Final returned message (verbatim)

<!-- BEGIN VERBATIM -->
**STATUS:** COMPLETE. Both fixes are in, and each has a feature test that I saw fail without its fix and pass with it. As ordered, I did not run `sbt check`. The orchestrator runs the single check.

**REQUEST:** Fix final-review MINORs F1 (no deadline on the AnthropicLlm body read) and F3 (an Answered result with no evidence bundle is released) in `modules/services`. F2 stays unchanged.

**FILES CHANGED (all modified, all inside modules/services):**
- `C:\Users\kalvi\scholarchain\modules\services\src\main\scala\AnthropicLlm.scala`
- `C:\Users\kalvi\scholarchain\modules\services\src\main\scala\Wiring.scala`
- `C:\Users\kalvi\scholarchain\modules\services\src\test\scala\AnthropicLlmSpec.scala`
- `C:\Users\kalvi\scholarchain\modules\services\src\test\scala\WiringSpec.scala`

**Behavior, F1:**
- `attemptOnce` no longer uses `send` with `ofInputStream`. It now uses `http.sendAsync` with a new `AnthropicLlm.BoundedBody` body subscriber, then `fut.get(models.requestTimeoutMs)`.
- The subscriber completes only when the body ends, so this one deadline covers the whole exchange: send, headers and every body byte. `.timeout(timeout)` stays on the request.
- When the deadline passes (or the call is interrupted or cancelled), the future is cancelled and the body subscription is dropped. The timeout produces the same failure as before: `StoreFailure.Retryable("anthropic request timed out after N ms")`. That means the usual retries, then Fatal "after N attempts".
- The key is still redacted.
- Budget semantics are unchanged: one call is reserved per attempt, and a failed attempt's token reservation stays charged.
- The size bound is kept. The subscriber cancels and returns `None` as soon as `maxResponseBytes` is passed, which still gives Fatal `ResponseTooLarge`.
- I/O errors in the exchange stay Retryable, and an `IllegalArgumentException` stays Fatal.
- The old `AnthropicLlm.readBounded` was only used here, so the subscriber replaced it. The class doc now describes the deadline.

**Behavior, F3:**
- In `RuntimeEngine.persistBundle`, an Answered result with `bundle = None` now throws `RuntimeEngine.BundleNotPersisted`. This follows the existing pattern when the bundle store fails: the service answers 502 `downstream_failure`. It logs only the request ID and a fixed message.
- An Answered result with no bundle store configured is withheld the same way. Production always passes `Some(bundles)`, so this only closes the gap. This part goes beyond the literal order.
- Abstained and refused results without a bundle are still returned (200).
- Test seam: the primary constructor is now `private[services]` and takes `(String, String) => RagAnswer`. A public auxiliary constructor takes `CollaborationRuntime`, so the production call site is unchanged.
- F2 is untouched. Its "Residual" note in the RuntimeEngine doc comment is kept word for word.

**Tests added:**
- `AnthropicLlmSpec`: "F1: a body dripped slower than the deadline times out (bounded total exchange)". A loopback `ServerSocket` sends status and headers at once, then one body byte every 200 ms (about 16 s for the whole body). The deadline is 400 ms with `maxRetries=0`. The test checks:
  - the message contains "timed out after 400 ms" and not the key;
  - the call took under 4000 ms;
  - there was exactly one connection;
  - `budget.calls == 1` and `outputTokens == 100`.
- `WiringSpec`: "F3: an answered result with NO evidence bundle is withheld (502), never released". It checks:
  - an Answered result with no bundle and a real `EvidenceBundles` store gets 502 `downstream_failure`, and the body carries neither the runtime text nor "bundle";
  - the log line is written and nothing is stored;
  - with no store, the answer still gets 502;
  - an abstained result with no bundle gets 200 "abstained".

**COMMANDS RUN:**
1. `timeout 170 sbt -batch "services/scalafmt" "services/Test/scalafmt" "services/Test/compile"`: exit 0. The PostToolUse formatter could not run because scalafmt is not on PATH, so I formatted with sbt.
2. `timeout 170 sbt -batch "services/testOnly scholarchain.services.AnthropicLlmSpec scholarchain.services.WiringSpec"`: exit 0, 21/21 passed.
3. Check without the fixes. I backed up the fixed sources to the scratchpad, used `sed` to replace the F3 throw with `()`, and restored `AnthropicLlm.scala` from `git show HEAD:...`. Then I ran `timeout 170 sbt -batch "services/testOnly ... -- -z F1 -z F3"`: exit 1. Both F1 and F3 FAILED (0 passed, 2 failed).
4. I restored the fixed sources from the scratchpad backups, then ran `timeout 170 sbt -batch "services/scalafmtCheck" "services/Test/scalafmtCheck" "services/testOnly scholarchain.services.AnthropicLlmSpec scholarchain.services.WiringSpec scholarchain.services.QueryApiSpec"`: exit 0. The format check passed and 44/44 tests passed.

I ran only one sbt at a time, and each call took under 170 s. I made no live API calls, read no secrets and made no commit.

**TESTS:** Targeted runs only (command 4): PASS, 44 succeeded, 0 failed. Full `sbt check`: NOT RUN, by order. The orchestrator runs it.

**PROVENANCE:** The test outputs from commands 2 to 4 above. After the restore, `git diff --stat -- modules/services` shows only the 4 files listed.

**ROUTED OUT:** `modules/storage/src/main/scala/Embedders.scala` (around line 195, `VoyageEmbedder.readBounded(resp.body(), ...)` with `ofInputStream`) appears to have the same unbounded body read. I did not change it. Owner: storage-engineer.

**BLOCKED-ON:** none.

**RISKS AND FOLLOW-UPS:**
- No API contract change. The only new 502 case is an Answered result with no traceable bundle (or no bundle store).
- A timed-out attempt is still Retryable, so the worst case per `complete` is (`maxRetries` + 1) × `requestTimeoutMs` plus backoff.
- The F1 test uses real time (about 0.4 s with the fix). Its pass mark of under 4000 ms leaves room for slow CI.
- `sbt check` is still needed on the final content.
- F2 remains a documented gate condition.
<!-- END VERBATIM -->
