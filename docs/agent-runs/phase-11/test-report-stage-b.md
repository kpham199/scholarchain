# Phase 11 Stage B test-engineer report

test-engineer, delivered 2026-11-24T13:18:43.848Z (UTC). Transcribed: extracted mechanically from the agent's SubagentHandback call in the Phase 11 session transcript, and reproduced exactly between the rules below. Not byte-verified against an agent-written original; the agent wrote no file. SHA-256 of the body (UTF-8, between the rules, excluding the newline after each rule): `003a47dd8f0df54779f5600d5667067fd21bbf23b9c3b3b5d9185130b8f2f99c`.

---
## Phase 11 Stage B (test-engineer): report

**STATUS: DONE.** Your requested run gave **0 failed**, with A-F9 and A-F8 shown as pending:
`[info] Tests: succeeded 275, failed 0, canceled 0, ignored 2, pending 3`. The third pending test is the existing SVC-P10-D2 accepted residual. The `ragadv` assertions are unchanged, and no `p11adv` assertion was weakened.

### FILES CHANGED
All under `tests/**`; no production code, no commit.
- `tests/src/test/scala/ragadv/AdversarialCollabVerificationSpec.scala`: fixture values only, in the 2 tests.
- `tests/src/test/scala/p11adv/AdversarialP11XmlDoiSpec.scala`: D4 and D5 wrapped in `pendingUntilFixed`.
- `tests/src/test/scala/p11adv/AdversarialP11ConfigSpec.scala`: strengthened.
- `tests/src/test/scala/p11adv/AdversarialP11FaultSpec.scala`: strengthened, with 2 new tests.
- `tests/src/test/scala/p11adv/AdversarialP11RuntimeSpec.scala`: strengthened.

### 1) D4 and D5 as known defects
- **D4 → A-F9, owner hadoop-engineer.** The test is renamed "A-F9 (hadoop-engineer, known defect): …", with a comment on top.
  - The check that the following record `x/b` survives stays strict, outside the wrapper; it holds today.
  - The rest (`aOk || aRej`, the x/a title and mention checks, the phantom-text check) is inside `pendingUntilFixed`, unchanged.
- **D5 → A-F8, owner domain-engineer, deferred by the human.** Renamed "A-F8 (domain-engineer, deferred known defect): …".
  - The check `plain.contains("10.1002/x<1>")` stays strict.
  - The two percent-encoded equality assertions are inside `pendingUntilFixed`, unchanged.
- Each test reports `(pending)` while its defect exists. Once the defect is fixed it fails with "test was fixed", and the wrapper must then be removed (the comments say so).

### 2) The two ragadv tests (C-F4): 14 lines added, 8 removed in one file
**Test "a semantic claim with digits, a non-verbatim value or a graph citation is UNSUPPORTED":**
- Added `val whole = "Alice Archer studies graph databases and query languages"`, which is the whole sentence of S1 with its trailing period removed by the rule's normalisation.
- VERIFIED control: `sem("Alice Archer studies graph databases")` became `sem(whole)`.
- Graph-citation case: `sem("Alice Archer studies graph databases", List("S1","G1"))` became `sem(whole, List("S1","G1"))`. Without this change it would be UNSUPPORTED just for being a fragment, and so could no longer catch a graph-citation regression.
- The "…with 3 groups" and "quantum chemistry" cases are untouched.

**Test "a digit-free description asserting a coauthorship never becomes a verified graph fact":**
- Added `val whole = s"$sentence on harbor studies"`.
- `co-sem` text and value: `sentence` became `whole`.
- The description: `s"$sentence on harbor studies."` became `s"$whole."`. The text is identical, only built from `whole`.
- `co-desc`, `co-ident` and `co-pair` still use `sentence`, unchanged.

**Before and after:** every `assert` in both tests is the same expression, in the same number, none conditional and none removed. Only literal and fixture values changed. Both tests now pass, and each change has a C-F4 comment.

**Follow-up (not changed, because you allowed fixture values only):** two assertions in the second test still loop over filtered lists, so they would pass if the lists were empty. They are `ctx.filter(_.contains("Jon Jung")).foreach(...)` and `core.claims.filter(...).foreach(...)`. Adding a `nonEmpty` check would strengthen them. That needs your go-ahead, since it changes assertions.

### 3) Weak-test review of p11adv
| Test | Weakness | Fix, or "adequate, because…" |
|---|---|---|
| Config: blank required key in the file | — | Adequate: exact `(path, code)` list plus the env var name in the message |
| Config: required key removed | — | Adequate: exact one-element list |
| Config: blank env var or override | — | Adequate: exact value, origin and error |
| Config: blank secret name (D1) | Accepted either Right or Left; a "fix" that always returns None would pass | Now exactly `Right(None)` for file, override and env var, plus controls that a real name is kept from the file and from an override |
| Services: blank variables refused | Would pass if `fromEnv` refused everything | Added control: the default environment round-trips |
| Services: no echo of values | — | Adequate: it requires a Left for every name, so the no-echo check is never vacuous |
| Rag: manifest control, missing parameters, wrong target | — | Adequate: exact `Left` values |
| Rag: malformed windows | Only `isLeft` | Now the exact `Left(List("expected <startYear>-<endYear>, got 20x0-2021"))` |
| Rag: runtime config refused | `intercept` only, so any exception passed | Now checks "invalid runtime config" plus the specific reason for each case |
| Fault: transient Neptune timeout | — | Adequate: exact text, claims, call delta and sleeps `[50, 100]` |
| Fault: persistent vertex timeout | — | Adequate: exact code and exactly 3 calls |
| Fault: timed-out coauthor list | `bundle.forall` and `claims.find(...).forall` were vacuous when absent | Now requires the bundle and the `graph_read_failed` gap, exactly 3 calls, status `Abstained` with exactly `[no_evidence]`, 0 model calls and no claims. This is the observed safe outcome; my first stricter guess (that the model is asked) was wrong |
| Fault: timeouts never give "no path" | `claims.find("no-path").forall` was vacuous | Now requires the model to be asked and the claim to exist (`verdictOf` throws if it is missing) with a non-VERIFIED verdict |
| Fault: transient timeout on the bridge node | Did not prove the fault fired | Now exactly 2 reads of Chen's list and sleeps `[50]` |
| Fault: S3 Vectors (D2) and embedder (D3) throttle | Used the 4-argument constructor, so a real `Thread.sleep` with random jitter | Deterministic now: fake sleeper, jitter 0.5, fixed clock at 1000. Exactly 2 calls and sleeps `[50]` |
| Fault: persistent throttle | Bound only (between 1 and 3 calls) | Exact `Left` message, exactly 3 calls, sleeps `[50, 100]` |
| Fault (new): fatal failure never retried | Was missing | 1 call, no sleep, exact `Left` |
| Fault (new): retry deadline | Was missing | Deadline 1050 forbids the 50 ms sleep (1 call); 1051 allows it (2 calls, `[50]`, hit retrieved) |
| Fault: stale model version | — | Adequate: same key, rejected with a reason naming `FAKE-const-v0` |
| Runtime: replay | `None == None` would pass | Now asserts the bundle exists and verified claims are non-empty |
| Runtime: empty graph | — | Adequate: exact code, no model call |
| Runtime: missing metrics | `claims.find("zero").forall` was vacuous | Now requires the model to be asked and the claim to exist with a non-VERIFIED verdict |
| Runtime: confusables (core) | — | Adequate: exact ID count and normalization equalities |
| Runtime: confusable directory | Did not prove the directory was consulted | Now requires directory lookups to be non-empty and no model call |
| Runtime: title injection | Did not guard the C-F3 rendering | Exactly one line carries the injected text, and it contains `AnswerText.stored(injection)` |
| Runtime: redaction over HTTP | — | Adequate: it first proves the runtime recorded the marker (not vacuous) |
| Reorder (2 tests) | — | Adequate: exact pair sets and positions against an independent oracle |
| XmlDoi: XXE and entities (6 tests) | — | Adequate: `isLeft`, no canary or expansion, plus an ORCID positive control |

One observation, not a failing test: runtime-config error messages drop the field name. For example, a blank model ID gives only "must be 1..512 chars without whitespace or control". This is an observability issue for rag-engineer, low severity.

### 4) COMMANDS
Each run started with `sbt -Dsbt.color=false`; the scalafmt steps succeeded in every run that included them.

| Run | Command | Exit | Result |
|---|---|---|---|
| 1 | `"tests/scalafmt" "tests/Test/scalafmt" "tests/Test/scalafmtCheck" "tests/testOnly scholarchain.adversarial.p11adv.* scholarchain.adversarial.ragadv.* scholarchain.adversarial.svcadv.*"` | 1 | Compile error in my test (an anonymous-class member); fixed |
| 2 | Same as run 1 | 1 | `Tests: succeeded 274, failed 1, canceled 0, ignored 2, pending 3`. The failure was my wrong assumption in the timed-out-list test; fixed to the observed safe outcome |
| 3 | `"tests/scalafmt" "tests/Test/scalafmt" "tests/testOnly scholarchain.adversarial.p11adv.AdversarialP11FaultSpec"` | 0 | `Tests: succeeded 12, failed 0, canceled 0, ignored 0, pending 0` |
| 4 (final) | `"tests/Test/scalafmtCheck" "tests/testOnly scholarchain.adversarial.p11adv.* scholarchain.adversarial.ragadv.* scholarchain.adversarial.svcadv.*"` | 0 | **`Tests: succeeded 275, failed 0, canceled 0, ignored 2, pending 3`**, "All tests passed." |

- Pending in the final run: A-F9, A-F8, and the existing SVC-P10-D2.
- The final log is `C:\Users\kalvi\AppData\Local\Temp\claude\34076d5e59219357\b1190b5a-062f-4d0f-be9a-dcc548b44dea\scratchpad\stageb-final.log`.
- I did not run the full `sbt check`, as you instructed.
- Reviewer items 4 and 5 (the ER over-merge and the Spark team size) are still BLOCKED-ON build-engineer: `tests.dependsOn` has no `entityResolution` or `sparkAnalytics`.
---
