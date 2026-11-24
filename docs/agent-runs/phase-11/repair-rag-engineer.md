# Phase 11 Stage B rag-engineer repair (C-F3, C-F4, D2, D3)

rag-engineer, delivered 2026-11-24T12:58:34.841Z (UTC). Transcribed: extracted mechanically from the agent's SubagentHandback call in the Phase 11 session transcript, and reproduced exactly between the rules below. Not byte-verified against an agent-written original; the agent wrote no file. SHA-256 of the body (UTF-8, between the rules, excluding the newline after each rule): `6e6f0ad78e01d0ab7d579ae8dd916b727bf2751bebc3f22175fb197653ef7b0e`.

---
## 1. STATUS
**BLOCKED-ON** test-engineer, through the orchestrator. All four fixes are implemented and every rag, services and svcadv test passes. Two existing tests in `tests/**` fail only because of the intended C-F4 rule change. The instructions say I must not edit them, so they need re-routing (details in section 8). `sbt check` was not run, as instructed. Nothing was committed.

## 2. REQUEST
Phase 11 Stage B repair of C-F3, C-F4, D2 and D3 in `modules/rag/**`, with feature tests.

## 3. FILES CHANGED
All are under `C:\Users\kalvi\scholarchain\modules\rag\`:
- **New:** `src/main/scala/AnswerText.scala`
- **Modified:** `src/main/scala/Verification.scala`, `Runtime.scala`, `Retrieval.scala`, `RuntimeSettings.scala`, `RuntimePorts.scala`, `Agents.scala`
- **New tests:** `src/test/scala/Phase11OutputIntegritySpec.scala`, `RetrievalRetrySpec.scala`, `AnswerTextSpec.scala`

### Change per finding

**C-F3 (stored text forging answer lines)**
- **New `AnswerText` helper.** Stored text is printed as `(stored text) "..."` on one line. Inside the quotes, `\ " [ ]` are backslash-escaped and newlines show as `\n`/`\r`. Other control characters, Unicode line/paragraph separators and bidi controls show as `\uXXXX`. Text is cut at 300 characters, and the cut is marked outside the quotes.
- **What stays bare:** plain numbers, true/false, and ID-shaped tokens (`[A-Za-z0-9:._/%+@-]`). These cannot forge anything, so values like `5`, `2020-2021` and `rid:...` print as before.
- **Where it applies:**
  - `ClaimRendering.graphFact` (the value, subjects, window and attribute).
  - `semanticQuote`, which is now escaped. It used to be `Redact.short`, so a `"` in the text could end the quote early.
  - The ambiguous-candidate name, affiliations, IDs and coauthors.
  - The researcher ID on the Identity line.
- **Line guard in `compose`.** Every composed line now passes `AnswerText.line`, which turns any line-breaking character into a space. This covers reasons, gaps, abstentions, `metricVersion` and `notPresented`.
- **Behaviour change:** text values show as, for example, `- display_name of rid:...: (stored text) "Alice Archer" [G1]`. They used to print raw.

**C-F4 (quote-mining)**
- **Rule chosen:** a semantic value verifies only if it equals a whole sentence of the cited description, or the whole description. Matching collapses whitespace and ignores trailing punctuation; case and wording must be verbatim.
- **Sentence splitting** (`ClaimVerifier.sentences`):
  - Splits at line breaks, and at `.`, `!` or `?` followed by whitespace.
  - Does not split after a short list of abbreviations (Dr, Prof, e.g, et al, ...) or after a single-letter initial.
- **Results:** "coauthored with the Acme lab" and "Lee has never coauthored with the Acme lab" are now UNSUPPORTED, with the reason "...not a whole sentence...". The full sentence still verifies and is quoted in full, so the negation stays. The quote is the value, which is now always a whole sentence. The rule-3 docs are updated.

**D2 and D3 (no retries in `SemanticRetriever`)**
- **New `RetrievalRetry` class.** It wraps every retrieval call: `embedder.embed`, `vectors.query`, and the S3 `objects.get` for text and records.
- **Attempts:** at most min(policy maxAttempts, `storage.retry.maxAttempts`) calls per store call.
- **Classification:** only `StoreFailure.Retryable` is retried, reusing the storage classification. Fatal and ConditionFailed errors return at once.
- **Delay:** full-jitter exponential, as in storage `Retry`, using `storage.retry.baseBackoffMs`, capped at `maxBackoffMs`. Jitter is clamped to [0, 1].
- **Budget:** one shared sleep budget per retrieval, at most `maxTotalDelayMs`. A retry whose sleep would end at or after the request deadline is not made; the last failure is returned, with the same message as before.
- **New knob:** `RetrievalRetryPolicy` in `RuntimeSettings.scala`, default 3 attempts / 500 ms per sleep / 1000 ms total, with hard caps 5 / 5000 / 10000 and an `errors` check. No core keys were added.
- **Reuse:** storage's Sleeper, Jitter, Clock and failure classification are reused. Storage `Retry` itself is not, because it has no backoff cap (C-F6).
- **New `SemanticRetriever` parameters,** all with defaults so existing call sites compile: `retryPolicy`, `sleeper`, `jitter`, `clock`. There is also a new `retrieve(q, deadlineAtMs)`.
- **Request deadline:** `SemanticSource` has a new default method `retrieve(q, deadline)`, which `SemanticSource.of` forwards. `SemanticContextAgent.collect` takes the deadline, and `Runtime` passes the existing request deadline, `start + graphDeadlineMs`.
- **Provenance:** results now record `retrieval.retry.*` (policy, attempts per call, base backoff, retries done, milliseconds slept).

### New tests and evidence that they failed before the fix
- **`Phase11OutputIntegritySpec`** (4 tests) was run against the HEAD rag sources: 4 failed.
  - Forged title: the answer had a separate `- distinct_coauthors of rid:orcid:...` line.
  - Forged candidates: separate `Verified findings (...)` and `- path_exists ...` lines.
  - Fragment test: `Verified did not equal Unsupported`.
  - Whole-sentence test: the "tail" fragment was VERIFIED.
  - Test names: "C-F3: a forged stored title stays on one line, marked as quoted stored text"; "C-F3: forged candidate names and affiliations stay on the candidate line, quoted"; "C-F4: a fragment that drops the negation of a cited sentence is not VERIFIED"; "C-F4: the whole cited sentence still verifies and is quoted in full, negation kept".
- **`RetrievalRetrySpec`** (14 tests, using FakeTime clock/sleeper and scripted jitter; nothing sleeps for real). It uses the new constructor, so it cannot compile against HEAD. I used two mutants of `RetrievalRetry.run` instead:
  - **No-retry mutant:** 9 failed. These are "D2: one S3 Vectors throttle ... exactly 2 calls", "D3: one query-embedding throttle ... exactly 2 calls", "D3: one S3 read throttle is retried", "persistent throttling: bounded calls, then the existing failure is returned", "the attempts never exceed storage.retry.maxAttempts", the three "backoff:" tests (jittered exponential delays, cap and total budget, shared budget), and "deadline: ...".
  - **Retry-everything mutant:** "a validation or other fatal error is never retried: exactly 1 call, no sleep" failed.
  - Both mutants were reverted, and the restored file was compared with `cmp` against the backup.
- **`AnswerTextSpec`** (5 unit tests: escaping, bare versus quoted values, the cut, `line()`, sentence splitting). It uses the new APIs.

## 4. COMMANDS RUN
- `sbt rag/scalafmt rag/Test/scalafmt rag/test`: three iterations, exit 1, test-side fixes in between.
- `sbt rag/scalafmt rag/Test/scalafmt "rag/testOnly scholarchain.rag.Phase11OutputIntegritySpec"`: exit 0.
- `sbt "rag/testOnly scholarchain.rag.Phase11OutputIntegritySpec"` on the HEAD sources: exit 1, `Tests: succeeded 0, failed 4`.
- `sbt "rag/testOnly scholarchain.rag.RetrievalRetrySpec"` on the no-retry mutant: exit 1, `Tests: succeeded 5, failed 9`.
- The same command on the retry-everything mutant: exit 1, `Tests: succeeded 13, failed 1`.
- `sbt rag/scalafmt rag/Test/scalafmt rag/scalafmtCheck rag/Test/scalafmtCheck rag/test "tests/testOnly scholarchain.adversarial.p11adv.* scholarchain.adversarial.ragadv.* scholarchain.adversarial.svcadv.*" services/test`: exit 1.
  - The format check passed.
  - **rag:** `Tests: succeeded 202, failed 0`.
  - **tests:** `Tests: succeeded 271, failed 4, canceled 0, ignored 2, pending 1`.
  - services did not run because sbt stopped at the tests failure.
- `sbt services/test`: exit 0, `Tests: succeeded 111, failed 0`.

## 5. TESTS
- **rag:** PASS, 202/0.
- **services:** PASS, 111/0.
- **svcadv:** all passed.
- **p11adv:**
  - Now pass: the D2/D3 tests "one transient S3 Vectors throttle is retried..." and "one transient query-embedding throttle is retried...", "persistent S3 Vectors throttling fails ... within maxAttempts", and the title-injection runtime test.
  - Fail, out of my scope: 2 tests in `AdversarialP11XmlDoiSpec`. These are the known D4 (hadoop-engineer) and D5 (domain-engineer) defects.
- **ragadv:** FAIL, 2 tests, both caused by the intended C-F4 rule change (section 8).

## 6. PROVENANCE
- No model was called. Everything ran on fakes: FakeLlm's planner with a scripted synthesizer, the fixture Neptune endpoint behind the real `ReadOnlyGraphReader` (rows rewritten by a test wrapper), FixtureSemantic, the in-memory rag stores, FakeHashEmbedder, FakeTime and ScriptedJitter.
- Fixture `storage.retry` is maxAttempts 3, baseBackoffMs 100.
- Logs are in `C:\Users\kalvi\AppData\Local\Temp\claude\34076d5e59219357\b1190b5a-062f-4d0f-be9a-dcc548b44dea\scratchpad\`: `before-f3f4.log`, `before-d2d3.log`, `before-fatal.log`, `full.log` and `services.log`.

## 7. ROUTED OUT
- Deferred, not touched: C-F1, C-F2, C-F10, C-F11, C-F14, C-F15, C-F17, C-F18, C-F19.
- Storage `Retry` has no backoff cap: C-F6, storage-engineer.
- D4: hadoop-engineer. D5: domain-engineer.

## 8. BLOCKED-ON (owner: test-engineer, through the orchestrator)
Two tests in `tests/src/test/scala/ragadv/AdversarialCollabVerificationSpec.scala` expect the old substring rule:
- **"FAKES ONLY: a semantic claim with digits, a non-verbatim value or a graph citation is UNSUPPORTED"** (line 147)
  - Old expectation: the control `sem("Alice Archer studies graph databases")` is VERIFIED against "Alice Archer studies graph databases and query languages."
  - New output: UNSUPPORTED, because it is a sentence fragment.
  - Suggested update: use the whole sentence as the control.
- **"FAKES ONLY: a digit-free description asserting a coauthorship never becomes a verified graph fact"** (line 384)
  - The claim `co-sem` = "Alice Archer coauthored with Jon Jung" is a fragment of "...Jon Jung on harbor studies." It is now UNSUPPORTED, so no "Descriptive context" section is printed.
  - That makes `ctx.headOption.exists(_.contains("not verified graph facts"))` false. Every other assertion in the test holds.
  - Suggested update: use the whole sentence, or make the ctx assertion conditional.

## 9. RISKS AND FOLLOW-UPS
- **Real sleeps in p11adv:** the p11adv D2/D3 tests use the 4-argument constructor, so they get the real `Thread.sleep` with random jitter (at most 1000 ms per retrieval, about 100 ms in practice). test-engineer may want to pass the fake sleeper.
- **One clock for runtime and retriever:** the deadline is measured on the retriever's clock. If production code wires a `SemanticRetriever` with a different clock from `RuntimeDeps.clock`, retries are silently skipped. This is documented on `SemanticSource.of`. Nothing in the repo builds this wiring yet.
- **5xx is retried:** "Retryable" follows the storage adapters' classification, which includes 5xx as well as throttling and timeouts.
- **Stricter C-F4 rule:**
  - Honest fragment quotes ("X studies graph databases" of "X studies graph databases and query languages") are now refused. This is intentional: a prefix can drop a trailing "nobody" or "never". The FakeLlm honest path and the benchmark still verify.
  - Sentence splitting relies on a fixed abbreviation list and is heuristic. An unlisted abbreviation only causes over-splitting, which makes verification stricter.
- **Changed output format:** text values in answer lines are now `(stored text) "..."`, and `semanticQuote` escapes `"`, `[` and `]`. Nothing in services tests or svcadv broke. Downstream consumers that parse answer text should be told.
- **Unicode escapes in test sources:** scalafmt or the write path turned `\u2028`-style escapes in test strings into raw characters. The new test builds those characters from code points instead.
---
