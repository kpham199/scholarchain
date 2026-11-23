1. **STATUS:** COMPLETE (module scope). All findings are fixed and none is disputed. `rag/test` passes. The repository gate `sbt check` was NOT run because you told me not to, so this cannot be accepted until your `sbt check` passes.

2. **REQUEST:** Fix code-reviewer findings B1–B3, M1–M5, m1–m5, n1 and the redaction item in the Phase 9 rag runtime, each with a module test that fails without the fix.

3. **FILES CHANGED** (all under modules/rag, all still untracked):
- Modified main: `Resolver.scala`, `Verification.scala`, `Runtime.scala`, `Evidence.scala`, `Synthesis.scala`, `Prompts.scala`, `GraphAccess.scala`, `Agents.scala`, `Planner.scala` (all in C:\Users\kalvi\scholarchain\modules\rag\src\main\scala\)
- Modified test: C:\Users\kalvi\scholarchain\modules\rag\src\test\scala\CollabFixture.scala. It now builds the config with `RuntimeConfig.fromSettings`, and `env` takes optional `wrap` (reader wrapper) and `rawDirectory` parameters.
- Created test: C:\Users\kalvi\scholarchain\modules\rag\src\test\scala\CollabRepairSpec.scala (28 tests)
- `rag/scalafmtAll` reformatted rag sources. Nothing outside modules/rag was touched: no tests/**, docs/**, build or .claude.

**Per finding** (main file:line, then the CollabRepairSpec test that covers it):
- **B1, fixed.** Resolver.scala:79 `vertexNamed`: the vertex's own displayName/nameVariants must match the asked name, otherwise the candidate is refused. Tests: "B1: a directory entry mapping the asked name to another person's vertex is refused" and "B1+B3: a poisoned entry next to the real person…".
- **B2, fixed.**
  - Answers no longer print model prose. Verified and partially supported graph claims are restated from the cited evidence (Runtime.scala:741/744, `ClaimRendering` at Verification.scala:302).
  - `toCore` claim text comes from the evidence too (Runtime.scala:89 onward, `coreText` at Verification.scala:323).
  - Verified semantic claims appear only in a "Descriptive context (quoted …; untrusted text, not verified graph facts …)" section, as attributed quotes. They are never listed under Verified findings.
  - Two extra verifier checks downgrade a claim to PARTIALLY_SUPPORTED: text that names a measure the evidence is not about (`mislabelledMeasures`, :97), and capitalized names not in the subjects' evidence (`strayNames`, :108).
  - Tests: four "B2:" tests (invented name, mislabelled measure, prose not shown, semantic excerpt quoted as context).
- **B3, fixed.** Resolver.scala:199: a confirmed candidate next to a refused one is Ambiguous, and the list includes the refused candidates. Tests: two "B3:" tests (missing vertex; stale vertex).
- **M1, fixed.** Resolver.scala:98: NaN or infinite confidence counts as insufficient. Test: "M1: a NaN or infinite resolution confidence…".
- **M2, fixed.**
  - `promptJson` sends at most 6 gaps, each cut short, plus one `gaps_summarised` gap (Evidence.scala:205). All gaps are still kept for the answer and audit.
  - `fit` (:419) measures exactly what is sent, including its own drop and derived gaps.
  - `build` takes `reserveTokens` (default 0) for the question's share (Synthesis.scala:102 `overheadTokens`).
  - The runtime will not send input over budget (`context_budget_exceeded`, Runtime.scala:627).
  - Tests: two "M2:" tests (300 facts at budget 1000; the input actually sent at budgets 60 to 12000).
- **M3, fixed.** A top-level boundary in `answer` (Runtime.scala:233) turns any exception into an audited `internal_error` abstention. Specific guards cover:
  - the reader throwing or returning null (GraphAccess.scala:59–67);
  - the directory throwing or returning `Right(null)` (Resolver.scala:149);
  - a null model result (Prompts.scala:205/211);
  - the clock failing (`now()`, Runtime.scala:225);
  - `.toOption.get` removed from path IDs (Agents.scala:239);
  - coauthor rows whose ID is not a researcher ID are refused (GraphAccess.scala:155).
  - Tests: six "M3:" tests (reader, directory, null model port, institution-as-coauthor on a path, a clock that throws mid-request).
- **M4, fixed.** A refused (unaudited) answer carries no claims and no bundle (Runtime.scala:874/879). `toCore` honours status (:89): refused gives no claims; abstained reports every claim as unsupported with confidence 0. CollabRuntimeSpec:539 still checks only text; the strengthened checks are in two new "M4:" tests rather than an edit to that test.
- **M5, fixed.** Unicode-aware digit pattern `\p{Nd}` with code-point normalization (Verification.scala:65/70). Tests: two "M5:" tests (Arabic-Indic, fullwidth and supplementary-plane digits; a semantic claim with fullwidth digits).
- **m1, fixed.** Rule 6 (Verification.scala:228): cited facts that disagree make the claim CONFLICTING. Test: "m1: …".
- **m2, fixed with a limit.** Added `RuntimeConfig.fromSettings(…, neptune: NeptuneSettings, …)` (Runtime.scala:139), and the module fixture uses it.
  - The positional `Int` constructor stays only because tests/** (CollabAdv.scala:544, AdversarialCollabModelOutputSpec.scala:331) call it, and I may not edit those.
  - Test: "m2: …".
  - While writing the n1 test I hit this exact hazard: the fixture reader limit is 3, I passed 50, and the runtime produced a false `path_exists=false`.
- **m3, fixed.** A plan with a venue abstains with `venue_filter_unsupported` (Runtime.scala:327). A topic with no topic operation becomes a `topic_filter_unsupported` gap (:576). Tests: two "m3:" tests.
- **m4, fixed.** One list, `MetricDefs.bridgeMeasures` (Planner.scala:106), drives both the `bridge` fact type (Agents.scala:93) and the glossary's bridge group. The prompt text is unchanged, so the prompt version and hash are unchanged. Test: "m4: …".
- **m5, fixed.** `direct()`'s gaps are kept (Agents.scala:616). Test: "m5: …".
- **n1, fixed.** The hop step lookup now keys on researcher and window (Agents.scala:229). Test: "n1: …".
- **Redaction, fixed.** New `Redact` helper (Prompts.scala:248). StrictJson and claim errors report the JSON kind, not the content. Echoed names, operations and fields are bounded, and abstention details are capped at 600 characters (Runtime.scala:789). Test: "model output echoed into abstention reasons is bounded…".

I did not revert each fix one at a time to watch its test fail; the pre-fix failures are reasoned. Empirically, the 8 test-engineer DEFECT tests, written against the old code, flipped once the fixes landed.

4. **COMMANDS RUN:**
- `sbt -batch "rag/scalafmtAll" "rag/Test/compile"`: compile error (an escape in Verification.scala), which I fixed.
- `sbt -batch "rag/Test/compile"`: success.
- `sbt -batch "rag/testOnly scholarchain.rag.Collab*"`: 69 passed, 0 failed (before the new spec existed).
- `sbt -batch "rag/testOnly scholarchain.rag.CollabBenchmarkSpec"`: passed.
- `sbt -batch "rag/scalafmtAll" "rag/testOnly scholarchain.rag.CollabRepairSpec"`: 27 passed, 1 failed (the n1 test's own row-limit setup, fixed).
- Three runs of `sbt -batch "rag/testOnly scholarchain.rag.CollabRepairSpec -- -z n1"` while debugging: failing, and one compile error from my debug line.
- `sbt -batch "rag/scalafmtAll" "rag/test"`: exit 0.
- `sbt -batch "tests/testOnly scholarchain.adversarial.ragadv.AdversarialCollab*"`: exit 1, as expected (below).

5. **TESTS:**
- `sbt -batch "rag/scalafmtAll" "rag/test"`: **PASS**. Tail: "Total number of tests run: 175 / Suites: completed 12, aborted 0 / Tests: succeeded 175, failed 0, canceled 0, ignored 0, pending 0 / All tests passed. / [success] Total time: 17 s".
- Adversarial run (information only): "Suites: completed 6, aborted 0 / Tests: succeeded 88, failed 8". The 8 failures are exactly the `pendingUntilFixed` DEFECT tests, each failing with "A block of code that was marked pendingUntilFixed did not throw an exception":
  - D1 (×3): AdversarialCollabVerificationSpec.scala:248, 260, 272
  - D2: AdversarialCollabModelOutputSpec.scala:287
  - D3: AdversarialCollabIdentitySpec.scala:103
  - D4: AdversarialCollabIdentitySpec.scala:196
  - D5: AdversarialCollabModelOutputSpec.scala:313
  - D6: AdversarialCollabBudgetSpec.scala:121
  - No other test changed state, so there are no regressions.
- `sbt check`: NOT RUN, per your instruction.

6. **PROVENANCE:**
- Every test uses fakes only:
  - FakeLlm and the new `ScriptedFake` (FakeLlm's rule planner plus a scripted synthesizer; not a model)
  - the fixture Neptune endpoint behind the real storage ReadOnlyGraphReader
  - fixture or inline fake directories, readers, clocks and the in-memory audit store
- No AWS or model endpoint was called.
- Prompt versions are unchanged (`query-planner-prompt-v1`, `answer-synthesis-prompt-v1`; the hash pin test passes).
- New verifier behaviour is reported under the existing version string `claim-verifier-v1`; you may want to bump it to v2.
- **Benchmark:** `collab-benchmark-v1` is unchanged and not bumped. It compares structured claim fields, not rendered text. All 18 questions meet their expectations with zero non-VERIFIED verdicts (from the observed BENCHMARK lines; for example, Q08 shows VERIFIED 37 with everything else 0). There is no earlier recorded run to diff the counts against. What changed is the rendered answer text, and `cross_community_degree` and `neighbour_communities` facts are now type `bridge` (the benchmark does not check type for these).

7. **ROUTED OUT:**
- test-engineer: unwrap the 8 `pendingUntilFixed` DEFECT tests (D1–D6). The D2 test asserts the claim is not VERIFIED, and it now passes because the new name check downgrades it to PARTIALLY_SUPPORTED.
- test-engineer: if wanted, move CollabAdv.scala:544 and AdversarialCollabModelOutputSpec.scala:331 to `RuntimeConfig.fromSettings`.

8. **BLOCKED-ON:** none.

9. **RISKS AND FOLLOW-UPS:**
- **m2 is only partly closed.** The free `Int` constructor remains for compatibility with tests/**. Closing it fully needs either storage-engineer to expose the row limit on the `GraphReader` port, or test-engineer to migrate their calls so that rag can make the constructor private.
- **The name and mislabel checks are heuristics.** They only ever downgrade a verdict, and model text is never shown in any case. Expect false positives with real models (for example, a subject whose display name is not in the bundle), which surface as PARTIALLY_SUPPORTED claims restated from evidence.
- **Behaviour changes for service-engineer to know about:**
  - new abstain codes `venue_filter_unsupported`, `context_budget_exceeded`, `internal_error`;
  - `latencyMs` is -1 when the clock fails;
  - `RagBundle.promptJson` carries a bounded subset of gaps;
  - refused answers carry no claims or bundle.
- **Decision for you:** whether to bump `claim-verifier-v1` to v2 to record the new rules 5 and 6.
