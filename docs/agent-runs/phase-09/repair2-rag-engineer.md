1. **STATUS:** COMPLETE. All four findings (N1, N2, N3, m2) are fixed. `rag/test` passes and the `tests/` RAG adversarial run passes. As you instructed, I did not run the full `sbt check`, so the Stop hook still refuses completion until you run it.

2. **REQUEST:** Phase 9 repair round 2: fix N1 (MAJOR), N2 (MINOR), N3 (NIT) and the rest of m2 (MINOR), all inside `modules/rag/**`.

3. **FILES CHANGED** (all inside `modules/rag/**`; the files are untracked, so there is no git diff):
- `C:\Users\kalvi\scholarchain\modules\rag\src\main\scala\Evidence.scala`
- `C:\Users\kalvi\scholarchain\modules\rag\src\main\scala\Runtime.scala`
- `C:\Users\kalvi\scholarchain\modules\rag\src\test\scala\CollabFixture.scala`
- `C:\Users\kalvi\scholarchain\modules\rag\src\test\scala\CollabRepairSpec.scala`

**Per finding:**
- **N1: FIXED.**
  - The problem was that the runtime's hard budget check measured the synthesis input as an escaped JSON string, while `fit` measured it without escaping. So any trimmed bundle could be refused.
  - `Evidence.scala` (about line 305): new `EvidenceBuilder.estimateTextTokens(text: String) = (text.length + 3) / 4`. `estimateTokens(json)` now just applies it to `ujson.write(json)`, so there is one chars/4 rule. The scaladoc warns not to pass a `String` to `estimateTokens`.
  - `Runtime.scala:620`: the check is now `estimateTextTokens(synthesizer.data(question, bundle))`, which measures the exact string sent.
  - The bundle measure in `fit` and the question measure in `overheadTokens` use the same rule on the same serialization. Rounding each part up means the two together are never less than the measure of the whole string, so a bundle that fits will pass the hard check.
  - **Proving tests** in `CollabRepairSpec`:
    - "N1: a bundle trimmed to fit the budget is answered, drops recorded, sent input in budget". It sweeps every budget from 3/4 of the untrimmed input up to just under it. For each budget it requires: status Answered, `context_budget` gaps present, exactly one synthesis request, the sent string within budget, and at least one verified claim. Across the sweep it also requires that some facts (not only semantic context) were dropped, and that at least one sent input is within 5% of its budget.
    - With the old measure temporarily restored, this test FAILED ("Abstained did not equal Answered budget 667"). With the fix it passes. The fix was restored afterwards and checked with grep at line 620.
    - Also "N1: a String is measured as sent, not as an escaped JSON string literal".
  - I made the vacuous test "M2: the synthesis input actually sent..." non-vacuous. It now measures the raw sent string and asserts that at least one budget in the loop ends Answered.
  - **Deviation from the suggested test:** I did not push about 300 facts on one researcher through the runtime with default limits. The default caps stop the fixture from producing that many facts (for example, at most 20 coauthors are listed). The budget sweep exercises the same trimming path end to end. The existing builder-level test with 300 facts still passes.
- **N2: FIXED.**
  - `Runtime.scala` (in the synthesis branch, about line 655): `trace.calls = calls :+ call` is set right after `synthesizer.synthesize`.
  - To make a stage after synthesis fail in a test, `CollaborationRuntime` now has a package-private constructor that takes a verifier function. The public constructor `CollaborationRuntime(deps, cfg)` always uses `ClaimVerifier.verify`, so nothing outside `rag` can swap verification out. `CollabFixture.env` gained an optional `verify` parameter for this.
  - **Proving test:** "N2: an internal_error after synthesis still audits the synthesis call". A fake verifier throws; the test requires an `internal_error` abstention, and both the answer's and the audit record's `llmCalls` must be `[query-planner, answer-synthesis]`.
  - I did not run this test against the old code. Before the fix, `trace.calls` held only the planner call, so the audit assertion would fail.
- **N3: FIXED.**
  - `Runtime.scala`: `VerifierVersion = "claim-verifier-v2"`.
  - **Proving test:** "N3: answers record verifier version claim-verifier-v2" checks both the answer provenance and the audit record.
  - I searched the whole repository: nothing in `tests/**`, `docs/**` or the test resources pins `claim-verifier`, so there is nothing to route.
- **m2: CLOSED.**
  - `Runtime.scala:125`: `final case class RuntimeConfig private (...)`. In Scala 3 this makes `apply` and `copy` private too.
  - `fromSettings` (which takes `NeptuneSettings`) is now the only way to build a config. The scaladoc is updated to say so.
  - **Proving test:** "m2: the runtime row limit is derived from the reader's NeptuneSettings" gained three `assertTypeError` checks, for `RuntimeConfig(...)`, `new RuntimeConfig(...)` and `cfg.copy(graphRowLimit = 1)`.
  - I searched `tests/**` for `RuntimeConfig(` first: there are only `RuntimeConfig.fromSettings` calls, at `CollabAdv.scala:551`, `AdversarialCollabAuditSpec.scala:46` and `AdversarialCollabModelOutputSpec.scala:336`. Nothing broke.

4. **COMMANDS RUN:**
- `tasklist //FI "IMAGENAME eq java.exe"` polling loops: exit 0. Two orphaned java.exe processes (PIDs 17880 and 29544), and later a new one (37112), were present until about 05:13. Then none remained. I killed nothing. I checked again before each sbt run.
- `sbt -batch "rag/scalafmtAll" "rag/test"`: success. 179 tests, 0 failed.
- `sbt -batch "rag/testOnly scholarchain.rag.CollabRepairSpec -- -z N1 -z M2"` with the old measure temporarily restored: 4 succeeded. This showed the first N1 test (fixed budget at 4/5) was vacuous, so I rewrote it as the sweep.
- `sbt -batch "rag/testOnly scholarchain.rag.CollabRepairSpec -- -z N1"` with the old measure temporarily restored: 1 failed and 1 passed, as intended. The fix was then restored.
- `sbt -batch "rag/scalafmtAll" "rag/test"` (final): `Total number of tests run: 179 / Suites: completed 12, aborted 0 / Tests: succeeded 179, failed 0, canceled 0, ignored 0, pending 0 / All tests passed. / [success] Total time: 17 s`
- `sbt -batch "tests/testOnly scholarchain.adversarial.ragadv.*"` (for information): `Total number of tests run: 185 / Suites: completed 14, aborted 0 / Tests: succeeded 185, failed 0, canceled 0, ignored 2, pending 0 / All tests passed. / [success]`
- `git status --short` on the relevant paths: exit 0.

5. **TESTS:** `sbt -batch "rag/scalafmtAll" "rag/test"`: PASS (179/179). `tests/testOnly scholarchain.adversarial.ragadv.*`: PASS (185 succeeded, 2 ignored, 0 failed). The full `sbt check` was not run by me, as you instructed; you need to run it.

6. **PROVENANCE:** Only deterministic fakes were used: `ScriptedFake` and `FakeLlm` (rule-based, not models), the fixture Neptune endpoint behind the real `ReadOnlyGraphReader`, `FixtureDirectory`, `FixtureSemantic`, `MemoryAudit`, `FakeClock`, and a fake throwing verifier. No live model or AWS call was made. The verifier version is now `claim-verifier-v2`. Prompt versions are unchanged.

7. **ROUTED OUT:** None. No `tests/**` test breaks or pins anything I changed.

8. **BLOCKED-ON:** None. The Stop hook still lists the rag source files as untested until your `sbt check` runs.

9. **RISKS AND FOLLOW-UPS:**
- The package-private verifier argument on `CollaborationRuntime` is a seam that exists only for tests. Code outside `scholarchain.rag` cannot reach it, but the reviewer should confirm this is acceptable.
- The N1 sweep runs about 170 runtime answers against fakes; the whole rag suite still finished in about 17 s.
- No 300-fact end-to-end runtime case exists with default limits; the reason is under N1 above.
