# Phase 11b repair round 1: service-engineer (test fakes for C-F1/C-F2 stamps)

service-engineer, delivered 2026-11-26T00:16:17.912Z (UTC). Transcribed: extracted mechanically from the agent's SubagentHandback call in the Phase 11b session transcript, and reproduced exactly between the rules below. Not byte-verified against an agent-written original; the agent wrote no file. SHA-256 of the body (UTF-8, between the rules, excluding the newline after each rule): `c657db16cb342bef22288fde53973827245aa4cc1a0b29473b31fc17bf09003f`.

---
1. **STATUS:** COMPLETE. This was scoped to the services tests only. As instructed, I did not run the full `sbt check`.

2. **REQUEST:** Make the services test fake `FakeGraph` emit the Phase 11b run stamps (row stamp columns and per-window `P__loadRunId` property stamps) for the current run, so the 6 failing services tests pass. No assertion was loosened.

3. **FILES CHANGED:**
   - `C:\Users\kalvi\scholarchain\modules\services\src\test\scala\ServiceFakes.scala` (modified, +27/-5). This is the only changed file. Nothing under `modules/services/src/main/**` changed, and no test spec file changed.
     - `Fx.vertex`: adds a `GraphRunStamps.propertyStamp(P)` entry set to `Fx.runId` next to every non-null per-window property `P` (names matching `.*__w\d{4}_\d{4}`). It still writes the vertex `loadRunId` as before.
     - `Fx.graph()`: the work1 vertex properties now include `loadRunId -> Fx.runId`.
     - `FakeGraph.read`: each returned row now gets every column in `template.runStamps` set to `Fx.runId`. If a fixture row already sets a stamp column, its value is kept, so a test can still plant a foreign or stale stamp.

4. **COMMANDS RUN:**
   - Log grep: `grep -n -B2 -A12 "\*\*\* FAILED \*\*\*" .../docs/agent-runs/phase-11b/logs/rag-round1-sbt-check-FAILED.log | ...`, exit 0
   - `python - <<EOF ...`: failed with "Python was not found". It changed nothing, and I made the edits with the Edit tool instead.
   - `sbt -no-colors "services/Test/scalafmt" "services/Test/scalafmtCheck" "services/test"`, exit 0. This was one foreground sbt invocation. I added the format step because the PostToolUse format hook reported that the scalafmt CLI is not on PATH. It is limited to the services Test sources and reformatted only 1 file.
   - `git status --short modules/services; git diff --stat modules/services`, exit 0

5. **TESTS:**
   - Before: 6 services tests failed in `docs/agent-runs/phase-11b/logs/rag-round1-sbt-check-FAILED.log`. All 6 had status "abstained" (identity_not_found) where "answered" was expected:
     - Repair2Spec: "R2-2: an institution the planner spelled differently..." (line 1729)
     - EvidenceExplainSpec: "full query-to-evidence lifecycle..." (2017)
     - Repair1Spec: "MINOR-7: planner names are shown as the question's own span..." (2122)
     - GateConditionsSpec: "condition 4 (real runtime)..." (2436)
     - QueryApiSpec: "successful synchronous query..." (2836)
     - QueryApiSpec: "asynchronous query returns 202..." (2852)
   - After: `sbt "services/Test/scalafmt" "services/Test/scalafmtCheck" "services/test"` gave **PASS**, "Total number of tests run: 111 / Tests: succeeded 111, failed 0, canceled 0, ignored 0, pending 0 / All tests passed."
   - Log path: `C:\Users\kalvi\AppData\Local\Temp\claude\34076d5e59219357\ac348c43-04fa-425a-8bf7-8b9c1bbbece1\scratchpad\services-test.log`. It is in the session scratchpad, so copy it into the phase evidence if you want to keep it.

6. **PROVENANCE:**
   - The stamp shape comes from `modules/storage/src/main/scala/GraphRead.scala`: `QueryTemplate.runStamps` (lines 29-118) and `GraphRunStamps.propertyStamp` / `currentProperty` (lines 142-172).
   - I matched rag's reference fake `FixtureNeptune` in `modules/rag/src/test/scala/CollabFixture.scala` (lines 205-356).
   - The failure list is from the grep of the FAILED log above. The pass totals and exit 0 are from the scratchpad log.

7. **ROUTED OUT:** The FAILED log also shows `tests/**` failures, for example AdversarialCollabVerificationSpec (log lines 4407-4409). Those belong to test-engineer, and I did not touch them.

8. **BLOCKED-ON:** none.

9. **RISKS AND FOLLOW-UPS:**
   - Open follow-up (service-engineer, not in scope): `GraphService` in `modules/services/src/main/**` decodes graph template rows without checking the run stamps. The direct graph routes can therefore still return stale rows from an earlier run. Fixing this is a behavior change and needs its own feature test.
   - The fake now stamps every row with the current run by default. No services test plants a foreign or stale stamp yet. Those tests belong with the GraphService follow-up above.
   - The full `sbt check` has not run on this content. The orchestrator still needs to run it, and the Stop hook still requires it. `services/Test/scalafmtCheck` passed for the changed file.
   - No commits, pushes, AWS, terraform or model calls were made. I did not touch `.claude/` or the marker.
---
