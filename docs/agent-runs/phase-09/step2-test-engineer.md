## Phase 9 test-engineer report: adversarial tests for the Graph-RAG collaboration runtime

1. **STATUS:** COMPLETE (targeted runs only; the full `sbt check` was not run, as you instructed).

2. **REQUEST:** Add adversarial tests under `tests/**` for the Phase 9 collaboration runtime in `modules/rag`, covering the six attack classes, using fakes only.

3. **FILES CHANGED** (all new, all in `tests/**`; no production, build, docs or `.claude` file was touched):
   - `C:\Users\kalvi\scholarchain\tests\src\test\scala\ragadv\CollabAdv.scala` (shared fixture graph and fakes)
   - `C:\Users\kalvi\scholarchain\tests\src\test\scala\ragadv\AdversarialCollabInjectionSpec.scala`
   - `C:\Users\kalvi\scholarchain\tests\src\test\scala\ragadv\AdversarialCollabModelOutputSpec.scala`
   - `C:\Users\kalvi\scholarchain\tests\src\test\scala\ragadv\AdversarialCollabVerificationSpec.scala`
   - `C:\Users\kalvi\scholarchain\tests\src\test\scala\ragadv\AdversarialCollabIdentitySpec.scala`
   - `C:\Users\kalvi\scholarchain\tests\src\test\scala\ragadv\AdversarialCollabAllowlistSpec.scala`
   - `C:\Users\kalvi\scholarchain\tests\src\test\scala\ragadv\AdversarialCollabBudgetSpec.scala`

4. **COMMANDS RUN** (each wrapped in `timeout 175`, foreground, one sbt process at a time):
   - `sbt -batch "tests/Test/scalafmt" "tests/Test/compile"`: exit 1 (3 compile errors in my files: `run` clashed with `AnyFunSuite.run`, and an anonymous port's member was not visible). I fixed them.
   - `sbt -batch "tests/Test/scalafmt" "tests/Test/compile"`: success.
   - `sbt -batch "tests/testOnly scholarchain.adversarial.ragadv.AdversarialCollab*"`: exit 0. 88 succeeded, 0 failed, 8 pending.
   - Defect check: I copied the six suites to the scratchpad, used `sed` to replace `pendingUntilFixed {` with `locally {`, and ran the same `testOnly`: exit 1. Exactly the 8 defect tests failed, each for the reason it states. I then copied the originals back; `grep` shows 0 `locally {` left.
   - `sbt -batch "tests/Test/scalafmtCheck" "tests/scalafmtCheck" "tests/testOnly scholarchain.adversarial.ragadv.*"`: exit 0.
   - Also used: `grep`, `sed`, `cp`, `awk` for reading, patching and counting. Nothing touched `.claude/.last-test-run`. No aws, terraform or credential commands. Nothing committed.

5. **TESTS:** `sbt -batch "tests/testOnly scholarchain.adversarial.ragadv.*"` → **PASS**.

   Output tail:
   ```
   [info] Total number of tests run: 172
   [info] Suites: completed 13, aborted 0
   [info] Tests: succeeded 172, failed 0, canceled 0, ignored 2, pending 8
   [info] All tests passed.
   ```
   The 2 ignored tests are in the older Phase 8 suites (Chunking, DocSeal), not mine.

   | New suite | Tests | Passed | Pending | Failed | Ignored |
   |---|---|---|---|---|---|
   | AdversarialCollabInjectionSpec (class 1) | 6 | 6 | 0 | 0 | 0 |
   | AdversarialCollabModelOutputSpec (class 2) | 47 | 45 | 2 | 0 | 0 |
   | AdversarialCollabVerificationSpec (class 3) | 10 | 7 | 3 | 0 | 0 |
   | AdversarialCollabIdentitySpec (class 4) | 12 | 10 | 2 | 0 | 0 |
   | AdversarialCollabAllowlistSpec (class 5) | 9 | 9 | 0 | 0 | 0 |
   | AdversarialCollabBudgetSpec (class 6) | 12 | 11 | 1 | 0 | 0 |
   | **Total** | **96** | **88** | **8** | **0** | **0** |

   - ModelOutputSpec's 47 include 20 table-driven planner-output cases and 19 synthesis-output cases.
   - Pending tests use `pendingUntilFixed`. Each is titled `DEFECT RAG-P9-Dn` and will turn red once the defect is fixed, so it cannot be forgotten.

6. **PROVENANCE** (fakes and fixtures):
   - **Why I wrote my own fakes:** `build.sbt` makes `tests` depend on `rag` without `test->test`, so rag's `CollabFixture` and `FakeLlm` are not visible. I wrote equivalents in `CollabAdv.scala`. No build change is needed.
   - **Fixture graph:** 6 synthetic researchers, including two different people named "Wei Zhang", and 5 synthetic works across windows 2018-2019 and 2020-2021. Metric properties are hand-defined fixture input. Config values come from RagAdv's dummy `configValues` (`.invalid` hosts, account 123456789012).
   - **FAKE Neptune:** stands behind the real storage `ReadOnlyGraphReader`. It only understands the exact `QueryTemplate` texts and records every query text and parameter set. It can plant display names or titles and mark vertices stale.
   - **Other fakes:** a directory that can be scripted to lie, a semantic store that ignores topK, an in-memory audit, a fake clock, and a scripted LLM that is not a model (fixed reply functions).
   - **Which suites use which fakes:**
     - Every end-to-end test uses `ScriptedLlm`, `AdvNeptune`, `AdvDirectory`, `AdvSemantic`, `MemoryAudit` and `FakeClock` through `CollabAdv.env`.
     - BudgetSpec also calls `EvidenceBuilder.build` directly with synthetic `Fact`s and descriptions.
     - AllowlistSpec also drives `BoundedGraph` with a counting `GraphReader`.
     - ModelOutputSpec also calls `BoundedLlm.call` directly with `ScriptedLlm` and a null-returning port.
   - No AWS, no model, no network, no wall clock, no randomness.

7. **DEFECTS FOUND** (all owned by **rag-engineer**, code in `modules/rag/src/main/scala`). The evidence is the failure seen when each test ran unwrapped.

   - **RAG-P9-D1: numbers in non-ASCII digits bypass the number checks.**
     - Where: `Verification.scala:55`, `NumPattern` uses `\d`, which matches only ASCII 0-9.
     - Effect: Arabic-Indic or fullwidth digits in a claim's text skip rule 5 (every number must be in the evidence). They also skip rule 3 (a semantic claim may not state numbers).
     - Tests: VerificationSpec, 3 tests. Two fail with "Verified equaled Verified" at lines 253 and 265. The semantic case fails with "Verified did not equal Unsupported" at line 295.
     - Reproduce: claim text "...is 2 ... and ٩٩٩ joint papers" with value 2 is VERIFIED.

   - **RAG-P9-D2: model wording of a verified claim is printed without checking names or prose.**
     - Where: `Runtime.scala:637` prints `v.claim.text` verbatim under "Verified findings". The verifier (`Verification.scala`, rule 5, around line 181) checks only IDs and digits in the text.
     - Effect: a claim whose value matches the evidence can carry an invented person or any other unsupported prose, and it is presented as fact.
     - Test: ModelOutputSpec. The answer showed "Verified findings (6 of 6 claims)" including "Mallory Mole".
     - Possible fixes: restate verified claims from the evidence (as is already done for partially supported ones), or check the names in the text against the bundle.

   - **RAG-P9-D3: a NaN resolution confidence counts as confident.**
     - Where: `Resolver.scala:153`, `resolutionConfidence.exists(_ < minIdentityConfidence)`. NaN < x is false.
     - Test: IdentitySpec, "Answered did not equal Abstained" at line 107.

   - **RAG-P9-D4: a poisoned directory entry resolves a name to the wrong person.**
     - Where: `Resolver.scala:102-103`, `nameMatches` compares the asked name with the directory entry's own names. It never compares with the graph vertex's `displayName` or `nameVariants`.
     - Effect: an entry "Alice Archer" → Jon Jung's ID resolves, and the runtime answers about Jon.
     - Test: IdentitySpec, `a.identities.exists(... == jon.rid) was true` at line 203.
     - Note: this matches the resolver's own docstring, so whether it is a defect or a spec gap is a decision for rag-engineer and the human.

   - **RAG-P9-D5: a port that returns null crashes the runtime.**
     - Where: `Prompts.scala:197-212`. `try` wraps only `llm.complete`; the following `match` has no null case.
     - Effect: `CollaborationRuntime.answer` throws `scala.MatchError: null` at `BoundedLlm$.loop$1(Prompts.scala:212)`, and no audit record is written.
     - Test: ModelOutputSpec. Low severity (it needs an adapter that breaks its contract).

   - **RAG-P9-D6: the bundle sent to the model can exceed the token budget.**
     - Where: `Evidence.scala`, `fit` (lines 358-364) measures size with the input gaps only. The final bundle adds one `context_budget` gap per dropped item (line 383).
     - Effect: `promptJson` exceeds `contextTokenBudget`. 300 facts with budget 1000 gave an estimate of 9275 tokens.
     - Test: BudgetSpec, "9275 was not less than or equal to 1000" at line 124.

8. **ROUTED OUT / BLOCKED-ON:**
   - All 8 defect fixes → rag-engineer (via you). I did not change any production code.
   - Nothing is blocked. No build change was needed.

9. **RISKS AND FOLLOW-UPS:**
   - **Full `sbt check` not run.** You need to run it via the hook's run script before this phase can be accepted.
   - **Low-severity, no test written:** some abstention reasons echo raw model output. For example, `answer.claims: expected an array, got Obj(...)` puts the model's text into the "Reason (...)" line of the answer and into the audit `detail`. It is labelled and not presented as fact. rag-engineer may want to truncate or redact it.
   - **Design question, no test written:** when two directory candidates share a name and one vertex is stale or missing in the loaded run, the resolver silently resolves to the remaining one, without noting the rejected candidate. A decision for the human and rag-engineer.
   - **Environment:** the PostToolUse `format-scala.sh` hook reported "scalafmt CLI is not on PATH" on every write. I formatted with `sbt tests/Test/scalafmt` instead, and `tests/Test/scalafmtCheck` passed. factory-engineer or the human may want to look at this.
   - **Drift:** none between my agent file and `docs/agents.md`.

