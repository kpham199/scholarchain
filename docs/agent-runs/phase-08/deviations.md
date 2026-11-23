# Phase 8 deviations

Recorded by the orchestrator (Claude Code), 2026-11-22.

## D-1. Phase 8 ran in the same orchestrator session as Phase 7

- **What:** the rag-engineer half of Phase 8 was started in the same orchestrator session (same conversation context) that ran Phase 7. CLAUDE.md "Working efficiently" says a new phase starts from the gate file plus the phase prompt, not from the old conversation.
- **Why:** the human gave the Phase 8 prompt in this session and told the orchestrator to continue straight on from the Phase 7 follow-up once its condition held. The condition held: the full `sbt check` passed (`docs/agent-runs/phase-07/logs/check-final-2.log`, exit 0) and the code-reviewer re-review verdict was APPROVE (`docs/agent-runs/phase-07/review-report-2.md`).
- **State at the start of Phase 8:**
  - Phase 7 is not committed. HEAD is 66645fa.
  - `docs/agent-runs/phase-07/human-gate.md` has not been written, so Phase 7 is not accepted.
  - `docs/agent-runs/phase-07/gate-DRAFT.md` exists for the human to edit.
  - Phase 8 is built on top of the uncommitted Phase 7 working tree.
- **Risks:**
  - The orchestrator's context carries Phase 7 detail that a fresh session would not have. Subagents still start in fresh contexts and get only their briefs.
  - Phase 7 and Phase 8 changes share one working tree. Committing them separately needs explicit paths.
  - If the human rejects the Phase 7 gate, Phase 8 work that depends on the Phase 7 storage API may need rework.
- **Mitigations:**
  - Phase 8 does not touch `modules/storage/**` or any Phase 7 file.
  - Phase 8 evidence is filed only under `docs/agent-runs/phase-08/`.
  - Every Phase 8 subagent runs in a fresh context.

## D-2. Retrieval smoke test against the Phase 7 fakes not written (deliverable 5)

- **What:** rag-engineer delivered the templates, chunking, embedding versioning with the metadata schema, and the semantic-context format, plus 36 pure tests. It did not write the end-to-end retrieval smoke test. Evidence: `step1-rag-engineer.md` sections 1 and 9.
- **Why:**
  - **Classpath (build-engineer):** the Phase 7 fakes are in storage's test scope and are not on rag's test classpath. The fix is the `build.sbt` change `rag.dependsOn(core, storage % "compile->compile;test->test")`.
  - **Fake (storage-engineer):** `InMemoryVectorStore.query` returns empty metadata and ignores the filter, so every hit is correctly rejected by the rag retriever.
  - The second fix needs a change in `modules/storage/**`, which the Phase 8 prompt forbids ("Do not touch modules/storage or Phase 7 files"). The first would be useless without the second, and `build.sbt` still carries uncommitted Phase 7 edits.
- **Decision taken by the orchestrator:** route neither change. Continue the remaining Phase 8 steps on the delivered work, and leave deliverable 5 as BLOCKED-ON the human: allow a storage-engineer change to the test fake (and the `build.sbt` line), or accept the smoke test as deferred.

## D-3. test-engineer adversarial step not run

- **What:** the adversarial tests for Phase 8 (in `tests/**`) were not written.
- **Why:** the `tests` project depends on `core`, `hadoop` and `storage` only (`build.sbt:112-117`), not on `rag`, so `tests/**` cannot compile against the rag code. Adding `rag` is a `build.sbt` change (owner: build-engineer). `build.sbt` carries uncommitted Phase 7 edits that are in the drafted Phase 7 commit, and the Phase 8 prompt says not to touch Phase 7 files.
- **Decision taken by the orchestrator:** do not edit `build.sbt`. Run the full `sbt check` and code-reviewer on the delivered rag work. Leave the adversarial step BLOCKED-ON the human. If the human approves, build-engineer makes these two changes in one edit:
  - `tests.dependsOn(..., rag)`
  - `rag.dependsOn(core, storage % "compile->compile;test->test")` (from D-2)
  
  test-engineer then writes the adversarial tests, and the human can split the `build.sbt` hunks between the Phase 7 and Phase 8 commits.

## D-4. Three agent reports were transcribed, not copied byte for byte

- **What:** these three reports were written into the repository by the orchestrator, transcribed from the agents' returned messages:
  - `repair1-rag-engineer.md`
  - `repair2-build-engineer.md`
  - `step2-test-engineer.md`
- **Why:** none of the three agents wrote its report to a file, so there was no source file to copy and check with `cmp`. They are NOT byte-verified.
- **What is byte-verified:** the raw logs behind them, copied from the session scratchpad and checked with `cmp`:
  - `logs/rag-r2-*.log`
  - `logs/build-tests-compile.log`
  - `logs/test-adv-*.log`
- **Recorded:** at the human's instruction, 2026-11-22.

## Status update to D-2, D-3 and D-4 (2026-11-22, after the repair round)

- **D-2 resolved** by the human's decision "rag-engineer writes its own test doubles" (`decisions-2026-11-22.md`). rag-engineer wrote `modules/rag/src/test/scala/RagTestDoubles.scala` and `RetrievalSmokeSpec.scala` (`repair1-rag-engineer.md` §3). `build.sbt` and the storage test fakes were not changed for this.
- **D-3 resolved** by the human's follow-up decision to allow one `build.sbt` line. build-engineer added `rag` to `tests.dependsOn` (`repair2-build-engineer.md`). test-engineer wrote `tests/src/test/scala/ragadv/*.scala` (`step2-test-engineer.md`).
- **D-4 extended.** `review-report-2.md` is also transcribed from code-reviewer's returned message, which has no source file. It is NOT byte-verified.
- **Prompted by:** code-reviewer N6 (`review-report-2.md` §4).
- **Unrelated HEAD change:** HEAD is now `3a68f72` ("phase-07: file the F-B clean rerun record"). The orchestrator did not make this commit; it was made outside this orchestrator's commands.

## D-4 status after the fix batch (2026-11-22)

**Byte-verified with `cmp`:** each agent wrote its report to the session scratchpad, and the orchestrator copied it and checked the copy.
- `repair3-rag-engineer.md`
- `step3-test-engineer.md`
- `logs/rag-r3-*.log`
- `logs/test-t3-*.log`

**Transcribed, NOT byte-verified:** code-reviewer has no write tools, so there was no source file to compare against.
- `review-report-2.md`
- `review-report-3.md`

## D-4 correction (2026-11-22, at gate time)

**Two more reports are transcribed, NOT byte-verified:**
- `step1-rag-engineer.md`
- `review-report.md`

The orchestrator earlier recorded both as "verbatim, checked with `cmp`". The session transcript shows the orchestrator wrote both scratchpad copies itself with the Write tool (`p8-step1-rag-engineer.md`, `p8-review-report.md`), then copied them into this folder. The `cmp` therefore only compared the orchestrator's transcription with itself. It says nothing about fidelity to the agents' returned messages.

**Full list of transcribed reports in this folder:**
- `step1-rag-engineer.md`
- `repair1-rag-engineer.md`
- `repair2-build-engineer.md`
- `step2-test-engineer.md`
- `review-report.md`
- `review-report-2.md`
- `review-report-3.md`

**Still byte-verified:** `repair3-rag-engineer.md`, `step3-test-engineer.md` and the files in `logs/`. The orchestrator copied them from agent-written or command-written scratchpad files and checked the copies with `cmp`.

**Line endings of `logs/*.log`:** the scratchpad and working-tree copies use CRLF. Git normalizes them to LF in the index at staging (`git add -f` warned "CRLF will be replaced by LF"), so the committed blobs will differ byte for byte from the `cmp`-checked copies. Only the line endings differ.
