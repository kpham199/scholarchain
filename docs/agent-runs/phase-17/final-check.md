# Phase 17 final check (orchestrator, 2026-11-29)

Findings and verdicts of the final checks, in the order they ran. Written by the orchestrator from the code-reviewer's returned messages and the orchestrator's own runs. No agent approves its own work: the human decides.

## 1. Code review of the prep scripts (before the final `sbt clean check`)

- Scope: `scripts/deploy/run-prep.ps1`, `scripts/deploy/test-run-prep-neptune.ps1`, `scripts/deploy/test-run-prep-cost-count.ps1`, at HEAD `2e4b639`. These changed after the previous review (the Neptune version-selection fix and the step 6 counting fix). Reviewer: code-reviewer, read-only. Owner: infra-engineer.
- Verdict: **CHANGES-REQUIRED**, one MAJOR and several MINOR and NIT findings.

| # | Severity | Finding | Action |
|---|---|---|---|
| 1 | MAJOR (clear defect) | `run-prep.ps1` (`Get-CostlyCounts` and the security `byType` loop): the address regex ended in `\.[^.]+$`, so a `for_each` key containing a dot (`aws_vpc_endpoint.interface["ecr.api"]`) never matched and the most expensive per-hour resource was left out of the "costs money" list. The default plan has no endpoints, so a default plan was unaffected. | **Fixed** (strip the `[...]` index before matching; dedupe on the full address). Two dotted-key fixtures added; the old logic is shown to miss them. |
| 4 | MINOR (safe one-liner) | An empty `DBEngineVersions` list reported "no 1.4.x line", which was misleading. | **Fixed** (now: "returned no usable Neptune engine versions (N skipped as malformed)"). Test pattern updated. |
| 3 | MINOR | A kept tfvars Neptune version and family are not re-validated; a file with only one of the two silently selects a new pair. | Not fixed (not a clear defect; Terraform validation rejects a bad pair later). Open. |
| 5 | MINOR | `-DryRun -NeptuneEngineVersion <real version not in the canned list>` fails with "not in the returned list". | Not fixed. Open. |
| 6 | MINOR | The tests never reproduce the original PowerShell 5.1 array-unrolling pitfall (no regression guard for that exact bug). | Not fixed. Open. |
| 7, 8 | NIT | The cost-count test copies the header regex instead of exercising the real parse line; `describe-secret` in step 5 has no `-Echo None` (the log is redacted). | Not fixed. |
| 2 | checked | `secAddr` (security-change addresses) counts each resource once, because the plan script prints one `SECURITY-CHANGE` line per resource from a single pass. | No defect. |

- After the fixes (orchestrator, Windows PowerShell 5.1): parse errors 0; `test-run-prep-cost-count.ps1` 13 passed, 0 failed; `test-run-prep-neptune.ps1` 19 passed, 0 failed. New sha256: `run-prep.ps1` `edaed6ee…e040`, cost-count test `1e3f4104…d6a4`, Neptune test `e7fda7c2…ab1b`.
- The fixed files have not been re-reviewed. Under `docs/agents.md` section 7 they are not yet "approved scripts" (no row; committed and reviewed is required).
- Commit: `fix(phase-17): count dotted for_each keys in the prep cost summary; clearer empty-list message` (`58335e0`).

## 2. `sbt clean check` (orchestrator, run once, alone)

- Command: `sbt -batch -no-colors clean check`, at HEAD `58335e0` plus later documentation commits (no Scala, sbt or build file changed since `ba29d1f`; the diff over `modules/`, `project/`, `build.sbt`, `tests/` is empty). Started 11:55:50Z, ended 12:26:01Z.
- Result: rc 0; `[success] Total time: 1393 s (0:23:13.0)`; `markTestRun: formatting, compilation and all tests passed.` Ten test summaries total 2,183 succeeded, 0 failed, 2 canceled, 7 ignored, 4 pending (the same totals as the fresh-clone rehearsal). No `[error]` and no `FAILED` line.
- The clean removed the git-ignored `modules/spark/target/real-run-*` local outputs and `target/experiment-runs`; they were copied first to `C:\Users\kalvi\sc-backup\pre-clean-2026-11-29` (outside the repository). The A8(b) fallback source `real-run-fb` is in that backup, not in the repository.
- Because no source changed, the Stop-hook marker was not needed and was not written by this run.

## 3. Final review of the documents committed after the last review (code-reviewer, read-only)

- Scope: `reports/final-report.md`, `README.md` (refresh), the G2 section of `docs/results.md`, demo scene 15, the `secret-scan.md` rerun, `final-check.md`.
- Verdict: **CHANGES-REQUIRED**, no BLOCKER. Six clear defects, all stale text, all sent to documentation-engineer and fixed in the commit that follows this file: C1 (README and report said `results.md` still lists G2 as not run); C2 (`docs/deliverables.md` D16 still listed G2 as BUILT NOT RUN); C3 (only the 456 s figure in the report; the run record gives 446 s); C4 (README said the cost-count test result was not recorded); C5 (a stale HEAD in the report header); C6 (the demo's `sed` range missed the G2 row).
- Checked and correct: plan figures match `plan-checksum.txt` exactly (add 130, change 0, delete 0, replace 0, destructive 0, safety-reducing 0, security 40; the NAT and Neptune counts are marked as human-reported and uncommitted); G2 82 of 82 and the four attempts match the run record; the Bedrock case IDs match `README.md:458-459` (three denials plus one closed as a duplicate); the placeholder `<TO BE FILLED BY THE HUMAN>` is exact; no not-run item is presented as passed; no text says a plan was applied or a service is live; no account ID, key, email or token appears; the secret-scan method is honestly described.
- Not clear defects (open): `phase-16/graph-fixture-runs/README.txt` line 1 says "Run 2 was not run (stopped per order)" while a later line says run 2 succeeded (committed evidence, left as filed: the first line describes the failed attempt-1 record); the live-window TODO sections 13.2, 13.4-13.7 of the report have no committed result file yet (the human assigns paths); the report's line citations into `docs/results.md` and `docs/factory-statistics.md` in sections 7-8 were not each re-read.
