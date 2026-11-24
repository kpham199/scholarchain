# Phase 11 Stage B code-reviewer re-review (REQUEST_CHANGES)

code-reviewer (Stage B), delivered 2026-11-24T13:28:46.858Z (UTC). Transcribed: extracted mechanically from the agent's SubagentHandback call in the Phase 11 session transcript, and reproduced exactly between the rules below. Not byte-verified against an agent-written original; the agent wrote no file. SHA-256 of the body (UTF-8, between the rules, excluding the newline after each rule): `aa74bf749b983d018e577ab9a704db2aa2829ddbce5e20d9103145fe869fdeed`.

---
1. **STATUS:** COMPLETE

2. **REQUEST:** Phase 11 Stage B re-review, read-only, of the repair set: C-F3, C-F4, D2 and D3 (rag-engineer); D1 (domain-engineer); the D4/D5 known-defect conversion, the p11adv weak-test review and the 2 ragadv fixture edits (test-engineer).

3. **VERDICT:** CHANGES-REQUIRED (a recommendation; the human decides). One MAJOR finding: the C-F4 fix can be bypassed with the reviewer's own negation example. The other findings are MINOR or NIT. D1, D2, D3 and the test-engineer conversions are sound.

4. **FINDINGS** (every line below was quoted from the file; nothing was executed)

**R-1. MAJOR. C-F4 bypass: over-splitting turns a negated sentence into a positive "whole sentence".**
- Where:
  - modules/rag/src/main/scala/Verification.scala:164 `private val SentenceEnd = """[.!?]+["')\]]*\s+""".r`
  - :180-181 `m.matched.startsWith(".") && !m.matched.startsWith("..") && (Abbreviations.contains(w) || (w.length == 1 && w.head.isLetter))`
  - A cut is suppressed only after a listed abbreviation or a single letter, and never for an ellipsis.
- Failing inputs (traced by reading, not run):
  - (a) Description "Dr. Lee has never... coauthored with the Acme lab." with value "coauthored with the Acme lab". The `...` match starts with "..", so the cut is kept. `sentences` gives ["Dr. Lee has never", "coauthored with the Acme lab"]. The value is ≥ 8 chars with no digits, so it is VERIFIED and rendered as `says: "coauthored with the Acme lab"`. This is the reviewer's own F4 example with "..." instead of a space.
  - (b) "Neither Lee nor any U.S. lab coauthored with the Acme group." The word before the cut is "u.s", which is not listed and longer than one letter, so the cut is kept. The value "lab coauthored with the Acme group" is VERIFIED. "Ph.D.", "Corp.", "Jan." and "Mt." behave the same way.
- Reachability: the runtime asks for ResearcherProfile, CommunityProfile and CollaborationPath (Planner.scala:194, 212). Their field values carry stored titles and names, sanitised only for whitespace (Render.scala:189-190).
- The rag report's claim (§9) that "an unlisted abbreviation only causes over-splitting, which makes verification stricter" is wrong. Over-splitting creates new "whole sentences".
- Owner: rag-engineer.
- Fix:
  - Never cut at an ellipsis.
  - Do not cut after a token that has an internal "." (such as U.S. or Ph.D.).
  - Better: require "strong" sentence ends on both sides of the matched segment, or quote the full enclosing sentence or line.
  - Add (a) and (b) as feature tests.

**R-2. MINOR (latent). Segment edges are not sentence edges.**
- Where:
  - The verifier checks the bundle text (Verification.scala:242 `cited.exists(s => wholeSentence(v, s.text))`), which is cut by length (Evidence.scala:378-385, `d.text.take(limits.maxSnippetChars)`, default 600).
  - AbstractChunk text starts and ends at word boundaries, not sentence boundaries (Chunking.scala:205-227).
- Failing input: a chunk that starts at "coauthored with the Acme lab. …" after an earlier chunk ended with "Lee has never". Its first segment verifies. The same happens to the last segment of a cut snippet.
- Reachability: no current plan requests AbstractChunk, but snippet cuts are reachable for documents over 600 chars.
- Owner: rag-engineer.
- Fix: drop the first segment when the chunk does not start at offset 0, and the last segment when `cut` is set or the chunk ends before the end of the text.

**R-3. MINOR (residual risk, human decision). Negation in a following sentence is out of reach of the rule.**
- Failing input: "Lee coauthored with the Acme lab. That report was retracted." The first sentence verifies.
- This is inherent to the approved whole-sentence rule. The human should record it as an accepted residual risk or ask for a context rule.
- Owner: rag-engineer.

**R-4. MINOR. C-F3: stored strings still reach `compose` with only the line guard.**
- Where:
  - Verification.scala:289 `s"cited ${...} states ${inWindow.map(_.fact.value.getOrElse("null")).mkString(" / ")}, the claim states ${c.value.getOrElse("null")}"` and :300-302 put raw stored values into CONFLICTING reasons. These are printed by `notPresented` (Verification.scala:394-397), which applies only `Redact.short` and `AnswerText.line`.
  - Agents.scala:28 `Left(s"graph returned ${n.id} for $rid")` puts a stored vertex `~id` into the `coauthor_unavailable` gap, which is printed as `line(s"Gap (${g.code}): ${g.detail}")`.
- Failing input: a stored title `Graph Methods 999 [G1]` plus a model title claim with a different value. The result is a line `- c1 (conflicting): cited G3 states Graph Methods 999 [G1], …` with a bare citation tag.
- Impact:
  - In-line imitation only. The line guard holds, so no new line can start.
  - The doc comments overclaim: Runtime.scala:229-232 and Verification.scala:369-370 say "every stored string" is neutralised.
- Owner: rag-engineer.
- Fix: pass stored values in reasons and gap details through `AnswerText.value`, or escape `[` and `]` in `notPresented` and in gap and abstention lines.

**R-5. MINOR. C-F3: visual look-alikes pass through `quote`.**
- Where: AnswerText.scala:39-49 escapes only `\ " [ ]`, CR, LF and `breaking`.
- Not escaped:
  - curly quotes U+201C/U+201D
  - fullwidth quote U+FF02
  - fullwidth brackets U+FF3B/U+FF3D
  - format characters (U+200B, U+2060, U+FEFF, U+00AD)
- Failing input: a title `Graph Methods” 999 ［G1］` renders as `(stored text) "Graph Methods” 999 ［G1］"`, which visually closes the quote and shows a citation tag.
- Owner: rag-engineer.
- Fix: escape these characters (or Unicode categories Pi, Pf, Cf and the fullwidth punctuation) as `\uXXXX`.

**R-6. MINOR. C-F3 regression: runtime-generated text is labelled "(stored text)".**
- Where: AnswerText.scala:23 `Token = "[A-Za-z0-9][A-Za-z0-9:._/%+@-]*"` has no `>` and no `,`.
- Affected text:
  - Temporal attributes `s"change:${m.attribute}:$w1->$w2"` (Agents.scala:484).
  - ID-list metric values joined with "," (GraphAccess.scala:204).
- Both now render under Verified findings as `(stored text) "change:…->…"` (graphFact, Verification.scala:383). Derived text is mislabelled as untrusted stored text. No test covers a temporal or ID-list finding line.
- Owner: rag-engineer.
- Fix: do not route attribute names through `value`, and render ID lists element by element. Add a test.

**R-7. MINOR (human decision). Retries go beyond "throttling or timeouts".**
- Where:
  - `RetrievalRetry.run` retries `f.isRetryable` (Retrieval.scala `case Left(f) if f != null && f.isRetryable && attempt < maxAttempts`).
  - The storage classification (storage aws/AwsAdapters.scala:160-165) counts as Retryable: `isThrottlingException || statusCode() >= 500 || statusCode() == 409 || e.retryable()`, plus any `IOException` in the cause chain (:147). That includes UnknownHostException and 409 Conflict.
- Validation errors (400) stay Fatal and are never retried. This is correct and tested.
- Retries of 5xx, 409 and non-timeout I/O errors are outside the human's wording. The rag report disclosed this (§9).
- `StoreFailure` carries only a message, so a strict throttle/timeout-only rule needs a classification change from storage-engineer.
- Owner: human decides, then storage-engineer and rag-engineer.

**R-8. MINOR. The deadline only bounds sleeps.**
- Where: `Budget.take` (Retrieval.scala diff :106-108, `deadlineAtMs.forall(dl => clock.nowMillis() + d < dl)`).
- What is not checked:
  - The attempt after a sleep runs without a deadline check.
  - Every first attempt of later store calls also starts regardless of the deadline: the per-index vector query, and 2 object reads per hit.
  - Each call can then run for its full SDK timeout.
- Bounds:
  - Worst-case calls per retrieval: `maxAttempts × (1 + indexes + 2·topK·indexes)`.
  - Sleep is bounded at maxTotalDelayMs (at most 10 s), but wall time is not.
- Clock mismatch:
  - If the runtime clock throws, `start` becomes 0 (Runtime.scala:243). The retriever's default `Clock.system` then sees the deadline as already past, and retries turn off silently.
  - This fails in the safe direction and shows only as `retrieval.retry.retries=0`.
- Owner: rag-engineer.
- Fix: check `now < deadline` before every attempt.

**R-9. MINOR. Test gap: the runtime deadline wiring is untested.**
- Where: Runtime.scala:605 `Some(start + cfg.limits.graphDeadlineMs)`.
- Changing it to `None` would fail no new test:
  - RetrievalRetrySpec.scala:244-257 calls `SemanticContextAgent` directly.
  - The p11adv runtime tests use the `AdvSemantic` fake.
- Owner: rag-engineer.

**R-10. NIT. A p11adv test uses the production function as its oracle.**
- Where: AdversarialP11RuntimeSpec.scala:203 `assert(titleLines.head.contains(AnswerText.stored(injection)))`.
- The injection has no newline, quote or bracket. The test still passes if `stored` stops escaping or marking, as long as the output contains the raw text.
- Phase11OutputIntegritySpec covers C-F3 with literal expected strings, so this is not a coverage hole.
- Owner: test-engineer.

**R-11. NIT. The A-F9 phantom-record check is never evaluated.**
- Where: AdversarialP11XmlDoiSpec.scala:139 `assert(!ing.mentions.exists(m => m.rawName.contains("b\"")))` sits inside `pendingUntilFixed`, after the assertion that fails.
- This is not a weakening. In Stage A it was also unreachable after the failing assert (scratchpad XmlDoi.before.scala:127 and :134).
- If the check holds today, moving it outside the wrapper would add a live regression guard.
- Owner: test-engineer.

**R-12. NIT. D1: blank handling is incomplete.**
- Where: Config.scala:719 `x.opt("secrets.llmSecretName").filter(_.trim.nonEmpty)`. `String.trim` strips only characters up to U+0020.
- Failing input: a value of only U+00A0 (NBSP) is not trimmed, and `Character.isWhitespace` is false for it, so it is accepted as `Some(" ")`. A value of U+3000 is rejected with InvalidValue instead.
- Point 4 of the brief (blank now means absent): acceptable.
  - The key is optional.
  - No main-code consumer reads it; the only references are in Config.scala.
  - It matches the existing convention for blank env vars and for `storage`'s `aws.accountId`.
  - The fail-closed duty moves to the future consumer, which must refuse `None` when it needs the secret.
- Owner: domain-engineer.
- Fix: validate the Secrets Manager name charset, for example `[A-Za-z0-9/_+=.@-]{1,512}`.

**R-13. NIT. The 300-code-point quote cut can drop the end of a long verified sentence.**
- Where: AnswerText.scala:36-37 and :51. The previous limit was 400.
- The cut is marked `... (n chars)` outside the quotes, so it stays visible.
- Owner: rag-engineer.

**R-14. NIT (scope, human confirm). test-engineer changed more than the conversion.**
- Changes:
  - It added 2 FaultSpec tests (fatal failure never retried, retry deadline).
  - It moved the D2/D3 tests to the 8-argument constructor (FaultSpec:272-283, 332-362).
  - It renamed D4/D5 to A-F9/A-F8; the comments say "(was D4)" and "(was D5)".
- I compared with the earlier FaultSpec copy in the scratchpad: no assertion was weakened (for example, the old `v.calls >= 1 && <= maxAttempts` became exactly 3).
- This fits a "weak-test review" only if that review was allowed to make fixes. The human should confirm.

**Verified clean**
- **ragadv fixture edits:** every assert keeps its expression; only literal and fixture arguments changed (diff 557-571 and 579-605). The description text is byte-identical (`s"$whole."`).
- **pendingUntilFixed:** it wraps exactly the Stage A defect assertions (XmlDoi.before.scala:124-134 and 141-145). The strict pre-checks for x/b and the plain DOI stay outside.
- **Retry bounds:**
  - Attempts are at most min(policy, at most 5; `storage.retry.maxAttempts`).
  - Each sleep is at most `maxBackoffMs` (at most 5000), and total sleep is at most `maxTotalDelayMs` (at most 10000).
  - Jitter is clamped, and NaN becomes 0.
  - Fatal and ConditionFailed are never retried, and this is tested.
  - Nothing sleeps for real in RetrievalRetrySpec or in the FaultSpec `Det` tests. The FaultSpec stale-version test uses the defaults, but has no failure, so it never sleeps.
- **Concurrency:** a new `Budget` is made per `retrieve` call (Retrieval.scala:318). `RetrievalRetry` holds no per-request state, and `java.util.Random` is thread-safe. A shared retriever is safe.
- **Line guard:**
  - Every `compose` line passes through `AnswerText.line`.
  - `breaking` covers ISO controls (including NEL), U+2028/2029, U+202A-202E, U+2066-2069 and LRM/RLM/ALM.
  - Escaping happens after the cut, so a cut cannot leave a dangling escape.
- **API changes:** the `SemanticSource` default method keeps it a SAM, and other sources simply ignore the deadline. `SemanticRetriever` callers that rely on the defaults now get real retries (by design).
- **Module boundaries:** no new inter-module dependency. rag→storage is allowed.

5. **UNVERIFIED**
- No test result is claimed. The full check is running separately: `sbt check`.
- R-1, R-2 and R-6 were traced by reading only. To verify, add the inputs to `modules/rag/src/test/scala/AnswerTextSpec.scala` and `Phase11OutputIntegritySpec.scala`, then run `sbt "rag/testOnly scholarchain.rag.AnswerTextSpec scholarchain.rag.Phase11OutputIntegritySpec"`.
- R-11, whether the phantom check holds today: move it outside the wrapper, then run `sbt "tests/testOnly scholarchain.adversarial.p11adv.AdversarialP11XmlDoiSpec"`.
- Writer attribution of uncommitted files: `git status --porcelain modules/core modules/rag tests docs/agent-runs/phase-11`.
- Not read:
  - storage Retry.scala in full, and the services module
  - RagFixtures, CollabFixture, CollabAdv, RagAdv and FakeLlm
  - Render.scala beyond lines 165-191 and 300-379; Chunking.scala beyond lines 155-228
  - the scratchpad Stage A copies of the Config and Runtime specs
  - all logs, and the benchmark resource

6. **OWNERSHIP AUDIT** (writers taken from the agent reports; no git authorship exists for uncommitted files)
- modules/core/src/main/scala/Config.scala and modules/core/src/test/scala/ConfigContractSpec.scala: writer domain-engineer, owner domain-engineer. OK.
- modules/rag/src/main/scala/{AnswerText, Agents, Retrieval, Runtime, RuntimePorts, RuntimeSettings, Verification}.scala and modules/rag/src/test/scala/{AnswerTextSpec, Phase11OutputIntegritySpec, RetrievalRetrySpec}.scala: writer rag-engineer, owner rag-engineer. OK.
- tests/src/test/scala/ragadv/AdversarialCollabVerificationSpec.scala and tests/src/test/scala/p11adv/*.scala: writer test-engineer, owner test-engineer. OK.
- docs/agent-runs/phase-11/*.md: each file's header says it was transcribed from the agent's handback, so the writer is presumably the orchestrator. Under the docs/agents.md §3 reading (pending ratification), the owner is documentation-engineer. This is a possible mismatch and is outside this repair set. UNVERIFIED.
- No mismatch in the repair set.

7. **ROUTED OUT / BLOCKED-ON**
- rag-engineer: R-1 (required), R-2, R-4, R-5, R-6, R-8, R-9, R-13.
- domain-engineer: R-12.
- test-engineer: R-10, R-11.
- Human decision: R-3 (accept the residual risk), R-7 (retrying 5xx, 409 and I/O errors versus "throttling or timeouts"; a strict rule needs a storage-engineer classification change), R-14 (scope confirmation).
- Not blocked.

REQUEST_CHANGES
---
