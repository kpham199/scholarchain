# Phase 17 morning report (orchestrator, 2026-11-29)

Written at 10:33 local, after the 08:30 stop time. The chain stopped at the deadline for new work: tasks 6 and 7 were not started. Nothing is pushed. No sbt or java process is running. C: has 365 GB free.

## Commits of this chain (oldest first; HEAD before this file was `dc1efc6`)

| Task | Commit | What |
|---|---|---|
| 2 | `2d168e3` | Reran the two blocked secret scans with local tools (a scratch file plus the Grep tool, deleted afterwards). No secret value found. Recorded in `secret-scan.md`. |
| 1 | `08aeb29` | README refresh from the audit. Experiments not run stay NOT RUN. The case-ID placeholder is `<TO BE FILLED BY THE HUMAN>`. |
| extra | `58335e0` | Code review of the prep scripts: dotted `for_each` keys (the interface VPC endpoints) were missing from the costs-money list; empty engine-version list message. Tests: cost count 13/13, Neptune selection 19/19. Adds `final-check.md`. |
| 3 | `e9d0abc` | Draft `reports/final-report.md` (the spec path; `docs/agents.md` binds `docs/final-report/**`, noted in the file and in `needs-human.md` item 13). Live-AWS results are TODO. |
| 4 | `c90e31b` | `docs/results.md` G2 updated from the run record; demo closing scene lists what ran and what did not (total unchanged, 9:10). |
| 5 | `dc1efc6` | `sbt clean check` passed (rc 0, 23 min 13 s; 2,183 succeeded, 0 failed, 2 canceled, 7 ignored, 4 pending). Final review of the new documents: six stale-text defects fixed. |
| 8 | this commit | This report. |

## Failed or skipped

- **Task 6, fresh-clone rehearsal at the final HEAD: SKIPPED** (time). The earlier rehearsal (`fresh-clone-rehearsal.md`, at `ba29d1f`) still stands; `sbt clean check` at the current tree also passed, which covers the build but not the default Windows clone.
- **Task 7, release manifest regeneration: SKIPPED** (time). `docs/agent-runs/phase-17/release-manifest-DRAFT.txt` is still pinned at `ba29d1f` and is stale.
- Nothing failed in a run. Findings left open: `final-check.md` section 1 (three MINOR findings on the prep script, not fixed), and the report's live-window TODO sections have no result files yet.
- `sbt clean` deleted the git-ignored `modules/spark/target/real-run-*` outputs and `target/experiment-runs`. Copies are in `C:\Users\kalvi\sc-backup\pre-clean-2026-11-29` (outside the repository), including `real-run-fb`, the A8(b) fallback source.

## Commands for you

Run from the repo root. Fresh-clone rehearsal at the current HEAD, from the local repository, with defaults (about 21 minutes of sbt; needs 8 GB free; one sbt at a time):
```
git clone C:\Users\kalvi\scholarchain C:\Users\kalvi\fresh-scholarchain-2
cd C:\Users\kalvi\fresh-scholarchain-2
bash scripts/check.sh
```
Release manifest after your last commit (slow on Git Bash, over 2 minutes; the output goes outside the repo, then copy it over the draft):
```
bash scripts/evidence/release-manifest.sh --out C:/Users/kalvi/release-manifest-new.txt
```
Re-run the prep script's step 6 against the current HEAD (the prep `.ps1` has no apply in it):
```
powershell -NoProfile -ExecutionPolicy Bypass -File scripts\deploy\run-prep.ps1 -Only 6 -EmbeddingModelId voyage-4-lite -EmbeddingDimensions 1024 -GenerationModelId claude-haiku-5-5
```
Group 2 second run: follow `needs-human.md` item 18 (commit everything, set `approved_commit`, re-record the approval, commit only the manifest and the gate, then give the run order with no other change in the tree).

## Needs your decision (all in `needs-human.md`)

Items 1 to 22 there. The ones that block the Sunday window: the graph-load path A8(b) needs `real-run-fb` from the backup or the Group 2 run (item 11); EMR is denied by an organization policy (item 22), so the EMR run and Experiment B are NOT RUN; the model values for the prep script (items 19); the Group 2 re-approval (item 18).

HEAD before this file: `dc1efc608ba28dd3b3a239ba06e0f1fe6819135e`. The commit that adds this file is the final HEAD.
