# Phase 6 gate amendment (DRAFT, not signed, not applied)

Drafted by the orchestrator (Claude Code) on 2026-11-22 at the human's request. `human-gate.md` is NOT edited. This file lists, for every Phase 6 gate claim the orchestrator reported as unbacked or out of date, the evidence that is now filed in the repository (paths) and the evidence that is not. Nothing here is committed. The human decides what to change in the gate.

"Filed" means a file under `docs/agent-runs/phase-06/` in the working tree, uncommitted as of this draft. "Agent report" means an agent's own statement copied verbatim, not a raw log.

## Logs filed with this draft

Copied verbatim from the orchestrator's scratchpad on 2026-11-22. Each copy was checked byte-for-byte with `cmp` (no output, exit 0).

| File | Lines | sha256 (prefix) | Source mtime | What it is |
|---|---|---|---|---|
| `logs/check-final.log` | 1799 | df4a045926dad51c | 2026-11-21 20:33:58 | `bash .claude/hooks/verify-tests-ran.sh run` on the pre-repair Phase 6 tree. Line 1797: `[success] Total time: 931 s (0:15:31.0), completed Nov 21, 2026, 8:33:55 PM`. Line 1798: `verify-tests-ran: recorded a successful 'sbt check' run`. Line 1799: `rc=0`. Totals at lines 1774-1794: 332, 128, 89 (1 pending), 65, 27, all 0 failed. Every suite ran twice in this run (the old `check` alias). |
| `logs/check-contract.log` | 16 | 242f56574a14519c | 2026-11-22 01:07:51 | The first pre-Phase-7 `sbt check` run. FAILED at formatting. Lines 11-13: `GraphAlgosSpec.scala isn't formatted properly!`, `1 files must be formatted`. Line 15: `'sbt check' exited with status 1; no marker written.` Line 16: `rc=1`. Nothing was compiled or tested. |
| `logs/check-contract-2.log` | 1258 | 7c0603a9826c15e6 | 2026-11-22 02:01:29 | The pre-Phase-7 `sbt check` on the current uncommitted content (after the single `sbt fmt`). Line 1255: `markTestRun: formatting, compilation and all tests passed.` Line 1256: `[success] Total time: 1247 s (0:20:47.0), completed Nov 22, 2026, 2:01:26 AM`. Line 1257: `recorded a successful 'sbt check' run`. Line 1258: `rc=0`. Totals at lines 1233-1253: 384, 128, 65, 130 (6 ignored, 1 pending), 57, all 0 failed; contract tests at line 404: 369, 0 failed. |

NOT filed (exist only in the orchestrator's scratchpad, which routine cleanup can delete):
- `check.log` (71,361 bytes, mtime 2026-11-21 22:37) and `quick.log` (1,465 bytes, mtime 2026-11-21 22:38). build-engineer names these in `build-engineer-report.md` as its logs for the 22:37 run and the `sbt quick` timing. Not copied, because this request named only the three files above.
- No log exists anywhere known to the orchestrator for spark-engineer's 22:11 run.

## Claims

### C1. `sbt check` passed at 20:33 (931 s), before the repairs (gate line 109)

- Now filed: `logs/check-final.log`, lines 1774-1799 (931 s, totals, hook recorded, `rc=0`). The log matches the claim.
- Not filed: nothing ties this log to a commit hash or a content fingerprint. The tree was uncommitted at the time. The log's timestamp and its 27 Spark tests are consistent with the pre-repair tree. That is an inference, not a recorded link.

### C2. `sbt check` passed again on the repaired content at 22:11; spark-engineer reported 799 s; the orchestrator observed the hook check passing at 22:11 (gate line 110)

- Now filed, agent report only:
  - `repair-01.md` line 7: "passed on the final content: exit 0, "[success] Total time: 799 s"".
  - `repair-01.md` line 42: "[success] Total time: 799 s (0:13:19.0), completed Nov 21, 2026, 10:10:53 PM".
  - `repair-01-final-message.md` line 10.
  These are spark-engineer's own statements.
- Not filed:
  - No raw log of this run exists.
  - The orchestrator's observation ("hook check passing at 22:11") exists only in the session transcript, as a Bash result. It shows the marker was valid at 22:11. It does not show the run's output.
  - The completion time quoted by the agent (10:10:53 PM) differs from the gate's "22:11", which is when the orchestrator saw the hook pass. The gate does not distinguish the two.

### C3. After the build change, `sbt check` passed and was recorded at 22:37: 1088 s (18 min 8 s), 0 failed, 1 pending (gate line 111)

- Now filed, agent report only:
  - `build-engineer-report.md` lines 37-44: PASS, "1 test is marked pending", "[success] Total time: 1088 s (0:18:08.0), completed Nov 21, 2026, 10:37:11 PM", "recorded a successful 'sbt check' run".
  - code-reviewer's build review (`review-build.md`) repeats these figures as reported by the orchestrator. It states it could not run them.
- Not filed: the raw log. build-engineer says it is the scratchpad `check.log`, which still exists but is not filed (see above).

### C4. "`sbt check` passed on the final content" (gate checklist line 143)

- Now filed: for the content committed as `bc08968`/`9879a20`, the only filed run logs are C1 (pre-repair, so not the final content) and, by agent report only, C2 and C3.
- Not filed: a raw log of a `sbt check` run on the exact committed content of `9879a20` (or `70a2612`).
- Note: `logs/check-contract-2.log` is a pass on DIFFERENT content: the current uncommitted pre-Phase-7 changes. It is not evidence for the committed Phase 6 content.

### C5. Human decisions "confirmed by the human in this session" (gate line 58; table lines 60-67)

The decisions are: window 2020/2021 with yearly slices, maxHops 3, minScore 0.0, policy v1, the P–W definitions, and EMR 8.2.

- Now filed: none of the human's own words for these decisions.
  - `decisions-2026-11-22.md` holds only the 2026-11-22 decision sets. It does not hold these 2026-11-21 parameter decisions.
  - `prerequisites.md` section 3 lists the same values, but as orchestrator PROPOSALS ("PROVISIONAL proposals"), not as the human's confirmation.
- Not filed:
  - The human's messages exist only in the session transcript, `C:\Users\kalvi\.claude\projects\C--Users-kalvi-scholarchain\5e811d18-1009-4671-9ed3-3b37f080a0a9.jsonl`.
  - There is no `docs/agent-runs/phase-06/prompt.md`. The Phase 6 prompt is not filed.

### C6. "The orchestrator checked this file, and a test loads it through `ConfigLoader`" (gate line 69, `spark-values.PROVISIONAL.json`)

- Now filed:
  - `logs/check-contract-2.log` line 990: `- the shipped provisional configuration loads through the core loader` (passed). That run is on the current uncommitted content, not the committed Phase 6 content.
  - The test did not exist in the run behind `logs/check-final.log`, which is pre-repair. It is not in that log.
- Not filed:
  - The orchestrator's check of the file is a Read tool call in the session transcript only.
  - No filed log shows this test passing on the committed Phase 6 content (it was added in the repair; see C2 for the missing log).

### C7. All real-data numbers: inputs, the per-window results table, convergence rounds, canonical table counts (gate lines 30-56, table lines 46-50)

- Now filed:
  - `agent-report.md` contains real-data numbers, but from the earlier runs (real-run-1 and real-run-2), not from run 3. Its community and bridge numbers are the stale ones the gate says must not be quoted.
  - Its input counts (authorPaper 2799, pair 6904, work 614, mention 2799, venue 31, institution 255, link 1019) and canonical table counts (nodes_researcher 1015, nodes_work 223, edges_authored 1089, edges_affiliated 949, edges_published_in 219, unlinked_mention_pairs 616, edges_coauthored 5396) match the gate. That is agreement between two runs, not a filing of run 3.
  - code-reviewer's independent review (`review-report.md`, "Summary") states it cross-checked the gate numbers against run 3's `_RUN.json` and `run-details.json` and found exact matches. That is a reviewer statement, not the record itself.
- Not filed:
  - The run 3 record (`modules/spark/target/real-run-3/run-26de72d1b5b69e50978c104a7a70120325eb0fe94b57022b4d10448bf9489cd7/`: `_RUN.json`, `run-details.json`, `load-manifests/`). It is git-ignored (`.gitignore:5:target/`), so not in the repository. It still exists on disk.
  - Run 3 was produced from uncommitted code (`be035fa-dirty`), so it cannot be regenerated from a commit as recorded.
  - The modularity values: the gate already says they are not quoted.

### C8. Root cause of non-convergence: "crc32 activation parity caused perpetual label swaps" (gate line 73)

- Now filed:
  - `repair-01-final-message.md` (spark-engineer's diagnosis: "CRC parities are affine, so they split the nodes into two fixed sets").
  - `review-round2.md` (code-reviewer: "the engineer's claim is sound", by reasoning).
  - `logs/check-contract-2.log` line 997: `CommunityConvergenceSpec` ran (on the current uncommitted content) and passed with xxhash64.
- Not filed: any run showing that `CommunityConvergenceSpec` FAILS with the crc32 activation. `review-report.md` lists this as UNVERIFIED. The root cause is a reasoned diagnosis, not a demonstrated one.

### C9. "The convergence flags … are carried into summaries" (gate line 76)

- Out of date in two ways:
  - As committed (`bc08968`), this is false. `review-report.md` finding F-E: "The summaries table has no `communitiesConverged`/`communityRounds` columns. It gets a text caveat only when LPA did not converge."
  - In the current uncommitted code it is true, and more than the gate says. `review-report-contract.md`, ordered-fixes table, row F-E: "`communitiesConverged`/`communityRounds` on summaries (`Pipeline.scala:274-292`); S3 Vectors metadata and notes", tested at `PipelineSpec.scala:691-736`. That review passed in `logs/check-contract-2.log`.
- Not filed: no run of the current code on real data shows the flags in the exported summaries. Only fixture tests do.

### C10. "The Phase 3 core contracts are unchanged" (gate line 13; checklist line 137)

- For the committed Phase 6 content this holds: `git diff --stat 1b89fda 70a2612 -- modules/core` printed nothing, so no core file changed across the Phase 6 commits. This is an orchestrator command result. It is not filed as a log.
- For the current working tree it is no longer true:
  - `git diff --stat HEAD -- modules/core` shows `modules/core/src/main/scala/Ids.scala | 17 ++++++++++++++---`. Typed ID readers now reject JSON `null`; the wire format of written records is unchanged.
  - There are 5 new untracked core files: `GraphIds.scala`, `LoadManifest.scala`, `LoadManifestChecks.scala`, `GraphIdContractSpec.scala`, `LoadManifestContractSpec.scala`.
  - `review-report-contract.md` finding F10 states the same.
- Not filed: nothing else is needed for the statement itself. Whether the gate should describe the committed content or the pending changes is the human's decision.

### C11. "EMR 8.2 (Spark 4.1.3)" (gate line 67; disclosure line 128)

- Now filed: nothing. The gate itself marks it "UNVERIFIED: confirm it in the EMR Release Guide before any deployment".
- Not filed:
  - Any AWS documentation page or release-guide extract.
  - The aws-docs MCP server failed to connect in every session where it was needed.
  - `prerequisites.md` section 1 records the earlier `emr-spark-8.1.0` facts, also UNVERIFIED.

### C12. "team 613" (gate line 40)

- Now filed: nothing confirms it. The gate already says run 3's `_RUN.json` has no team counter. `agent-report.md` does not contain the number 613.
- Not filed: the count appears only in the orchestrator's brief, which is in the session transcript.

## Gate statements that are now contradicted by filed evidence

- Gate line 28 says the reviews "are filed by the orchestrator with the phase evidence". At commit `70a2612` they were not filed (`review-report.md` finding F-A). They are now filed, uncommitted: `review-round1.md`, `review-round2.md`, `review-build.md`, `storage-signoff.md`, `agent-report.md`, `repair-01.md`, `repair-01-final-message.md`, `build-engineer-report.md`, `review-report.md`, `commit.txt`.
- Gate line 76: see C9.
- Gate lines 13 and 137: see C10 (true for the commits, false for the working tree).

## Unsigned

This draft changes nothing by itself. Amending `human-gate.md` is the human's decision.

Name: Kalvin Pham
Date: 11/22/2026
Decision: APPROVE WITH CONDITIONS
