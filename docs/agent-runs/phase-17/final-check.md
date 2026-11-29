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
- Commit: `fix(phase-17): count dotted for_each keys in the prep cost summary; clearer empty-list message` (hash in `morning-report.md`).
