**1. STATUS:** COMPLETE

**2. REQUEST:** Re-review of the Phase 9 repairs. I reread the current `modules/rag/src/main/scala/{Resolver,Verification,Runtime,Evidence,Synthesis,Prompts,GraphAccess,Agents,Planner}.scala`, `CollabRepairSpec.scala`, and the changed `tests/src/test/scala/ragadv/*Collab*` specs. Every original finding was checked against the file contents, not against the agents' claims.

**3. VERDICT:** CHANGES-REQUIRED. This is a recommendation; the human decides. One new MAJOR defect came in with the M2 repair. It is a one-line fix plus a test.

**4. FINDINGS**

**New**

- **N1 (MAJOR) — the hard budget check measures the synthesis input encoded twice, so any trimmed bundle now abstains. Owner: rag-engineer.**
  - Where: `C:\Users\kalvi\scholarchain\modules\rag\src\main\scala\Runtime.scala:609`
    ```scala
    val sentTokens = EvidenceBuilder.estimateTokens(synthesizer.data(question, bundle))
    ```
  - Cause: `synthesizer.data` returns a `String` (`C:\Users\kalvi\scholarchain\modules\rag\src\main\scala\Synthesis.scala:92-99`). `estimateTokens` takes a `ujson.Value` (`C:\Users\kalvi\scholarchain\modules\rag\src\main\scala\Evidence.scala:305`). The string is silently converted to `ujson.Str`, so `ujson.write` measures it as a JSON string literal: every `"` becomes `\"`, plus two outer quotes.
  - Size of the error: about 10–12% for this bundle shape. Each graph-evidence object has 12 quoted keys and several quoted values (`Evidence.scala:250-267`).
  - Why it bites: `fit` (`Evidence.scala:419-447`) trims the bundle to just under `contextTokenBudget - overheadTokens`, measured without that inflation. So whenever trimming happened, the bundle sits close to the budget, and the check at `Runtime.scala:627` almost always fails.
  - Failure scenario: a hub researcher with ~300 facts (~120k chars, over the default 48k-char budget). `fit` drops the low-priority facts as designed, then the request abstains with `context_budget_exceeded` instead of answering. This defeats "drop semantic context first, then facts by priority". It fails closed, so nothing unsafe is shown, but the trimming path can no longer produce an answer.
  - Fix: estimate the actual string, e.g. `(data.length + 3) / 4`, or `estimateTokens(ujson.read(data))`.
  - Why the tests miss it: `C:\Users\kalvi\scholarchain\modules\rag\src\test\scala\CollabRepairSpec.scala:383-394` only asserts that synthesis requests which were made fit the budget. If every budget abstains, there are no requests and the test passes. It needs a case where trimming happens and the answer status must be `Answered`.

- **N2 (MINOR) — internal-error audits lose the synthesis call. Owner: rag-engineer.**
  - Where: `Runtime.scala:266` sets `trace.calls` from the planner only. The synthesis call made at `Runtime.scala:645` is never added to `trace`.
  - Failure: if verification or `finish` throws after synthesis, the `internal_error` audit record has no synthesis call record (prompt version, tokens, attempts).

- **N3 (NIT) — verifier version not bumped. Owner: rag-engineer.**
  - Where: `Runtime.scala:212`. `VerifierVersion` stays `claim-verifier-v1` although verification behaviour changed (rule 6, mislabelled-measure and stray-name checks).
  - Nothing from Phase 9 is committed or released yet, so this is acceptable. Bump the version if any earlier v1 output was ever recorded.

**Original findings, rechecked**

- **B1 (D4, directory maps a name to another person): FIXED.** `C:\Users\kalvi\scholarchain\modules\rag\src\main\scala\Resolver.scala:79-81, 169-177`: the vertex's own `displayName`/`nameVariants` must match the asked name. I checked that these properties exist in the pipeline output: `C:\Users\kalvi\scholarchain\modules\spark\src\main\scala\Canonical.scala:278-280`. The regression test is now a plain test (`AdversarialCollabIdentitySpec.scala:194-209`).
- **B2 (model prose shown as fact, including the semantic variant): FIXED.** Graph claims are restated from the cited evidence (`Verification.scala:305-309`; `Runtime.scala:740-747`). Verified semantic claims appear only as attributed quotes marked "untrusted text, not a verified graph fact", in their own section (`Verification.scala:311-317`; `Runtime.scala:753-755`). `toCore` uses the same rendering (`Runtime.scala:103-105`).
- **B3 (silent pick next to a refused candidate): FIXED.** `Resolver.scala:199-204`. Read failure, a throwing read and a stale run are each tested (`AdversarialCollabIdentitySpec.scala:216-230`).
- **M1 (D3, NaN confidence): FIXED.** `Resolver.scala:98-99`.
- **M2 (D6, budget): FIXED in `EvidenceBuilder`.** `Evidence.scala:400-447` now measures the final gaps, bounded as they are sent, with a reserve for the question. The runtime-level check is wrong; see N1.
- **M3 (exception boundary, D5): FIXED.**
  - `answer()` now catches any failure and records an audited `internal_error` (`Runtime.scala:233-260`).
  - `BoundedGraph` treats a throw or a null result as a failed read (`C:\Users\kalvi\scholarchain\modules\rag\src\main\scala\GraphAccess.scala:60-72`).
  - Directory throw or null is handled (`Resolver.scala:147-153`).
  - LLM null results are handled (`C:\Users\kalvi\scholarchain\modules\rag\src\main\scala\Prompts.scala:205-212`).
  - The `.get` is gone (`C:\Users\kalvi\scholarchain\modules\rag\src\main\scala\Agents.scala:238-241`), and non-researcher coauthor rows are refused (`GraphAccess.scala:154-155`).
- **M4 (refused answer still carried claims): FIXED.** `Runtime.scala:856-879` drops claims and bundle when the audit write fails; `toCore` honours status (`Runtime.scala:89-107`).
- **M5 (D1, non-ASCII digits): FIXED.** `\p{Nd}` plus digit normalisation (`Verification.scala:65-83`).
- **m1 (conflicting values could verify): FIXED.** Rule 6 at `Verification.scala:227-234`.
- **m2 (row limit decoupled from storage): PARTIAL, as stated.** `RuntimeConfig.fromSettings` exists (`Runtime.scala:139-148`), but the positional constructor still takes any `Int`. Remaining risk is MINOR: a caller can still pass a limit above the reader's and lose truncation detection. Making the constructor private, or deriving the limit only from `NeptuneSettings`, would close it.
- **m3 (venue/topic ignored): FIXED.** A venue in the plan now abstains (`Runtime.scala:324-329`); an unapplied topic is recorded as a gap (`Runtime.scala:576-582`).
- **m4 (cross_community_degree typed wrong): FIXED.** `Agents.scala:93` with `MetricDefs.bridgeMeasures` (`C:\Users\kalvi\scholarchain\modules\rag\src\main\scala\Planner.scala:106-107`), matching the glossary (`Runtime.scala:196`).
- **m5 (gaps dropped): FIXED.** `Agents.scala:617`.
- **n1 (hop provenance ignored the window): FIXED.** `Agents.scala:227-229`.
- **Raw-output redaction:** `Redact` bounds model and store text in errors, abstentions and gaps (`Prompts.scala:248-261`; `Runtime.scala:789`). Prompt texts are unchanged, so the pinned prompt versions still hold.

**Test weakening:** none found, apart from the vacuous test noted under N1. The D3, D4 and B3 tests I read assert the abstention code, no synthesis call, and exactly one audit record.

**5. UNVERIFIED**
- Whether the full gate passes on the current content. Command: `sbt check`.
- Whether N1 reproduces when run. I found it by reading the code. Command: a test that runs the runtime on a bundle that needs trimming and asserts status `Answered`, e.g. 300 facts on one researcher with the default limits, then `sbt "rag/testOnly scholarchain.rag.CollabRepairSpec"`.
- The pass counts the agents reported (rag 175, ragadv 185). Command: `sbt "rag/test" "tests/testOnly scholarchain.adversarial.ragadv.*"`.

**6. OWNERSHIP AUDIT**

| Path | Writer (per coordinator) | Owner (`docs/agents.md`) | OK? |
|---|---|---|---|
| `modules/rag/src/main/scala/*` (9 files) | rag-engineer | rag-engineer | Yes |
| `modules/rag/src/test/scala/CollabFixture.scala`, `CollabRepairSpec.scala` | rag-engineer | rag-engineer (module tests, section 3) | Yes |
| `tests/src/test/scala/ragadv/*Collab*` | test-engineer | test-engineer | Yes |

I could not run `git status`, so I can't confirm that no other paths changed. The orchestrator should check that.

**7. ROUTED OUT / BLOCKED-ON**
- N1 (fix and a non-vacuous test), N2, N3 and the m2 remainder: rag-engineer.
- An optional end-to-end regression test for N1 in `tests/**`: test-engineer.
- Nothing is blocked.

REQUEST_CHANGES
