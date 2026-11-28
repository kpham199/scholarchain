# Phase 17 progress log

Written by the orchestrator (Claude Code main session), started 2026-11-28, under the human's Phase 17 order (tasks 1-7). One entry is added after each task. Nothing here is committed by an agent; the human commits.

## Task 1: er-gold researcher difference diagnosis (entity-resolution-engineer, read-only)

- Cause: `caca4c2` (Phase 11b ER-2). Accepted drafts whose endpoints end up in different clusters after a component split are demoted to `conflict` (`accepted_not_merged_component_split`, Resolve.scala:52, :136-137). The same commit added the CLUSTER LEVEL section.
- Not a new regression: Phase 11b measured the same 45/8 -> 40/13 shift and the human accepted it (`phase-11b/human-gate.md:70`, `:167`). Inputs, split, thresholds and evaluator arguments are ruled out.
- Open: 4 of the 5 pair IDs are named, the 5th is not, and the triggering violation is not determined (it needs a diagnostic run).
- Stage: `git add docs/agent-runs/phase-16/er-gold-diagnosis.md docs/agent-runs/phase-17/progress.md docs/agent-runs/phase-17/needs-human.md`

## Task 2: G2 graph-fixture manifest brought to the er-gold standard (experiment-engineer; code-reviewer 2 rounds)

- Real environment output, caveats (expected values hand-derived; the 82 checks = 52 counter + 13 edge + 17 node on one synthetic fixture), `results_use: exploratory`, `approval: draft`. The comparator now pins expected.tsv and fails closed on unlisted, missing or duplicate inputs.
- Review: CHANGES-REQUIRED (2 MAJOR: SHA256SUMS completeness, silent duplicate overwrite) -> fixed -> APPROVE-RECOMMENDED. The orchestrator re-checked: self-test PASS (28 checks); manifest sha256 `45f49d47a9b4718297a66ffa890e70071aa3a049ef67719744b5dd7e8491452e`, which the approval ceremony recomputes after setting approval and approved_commit.
- Stage: `git add experiments/phase16-graph-fixture/ experiments/README.md docs/agent-runs/phase-17/progress.md`

## Task 3: Phase 15/16 status and offline pieces for the Sunday window, plus task 4c release manifest (experiment-engineer, infra-engineer; code-reviewer 2 rounds)

- Status table: `docs/agent-runs/phase-17/phase15-16-status.md`. Only G1 is done. G2 and Exp D/G5 are built and offline-tested. Exp A, B, C, E and F and groups G3 and G4 are not built (a human decision is in needs-human.md). Exp D offline pieces: load self-test 142 passed (collector `50df5aa6…` = manifest `collector_sha256`; manifest `f96d381c…`, `approval: draft`). Scale-window collector: alarm history, `--run-end`, the CRLF-safe `jqr`, archive handoff; self-test 43 passed (collector `28be0b62…`). `archive-evidence.sh` now copies files with no e-mail address byte for byte (`f5911af4…`, feature tests A3-A5). The `cleanup.sh` header order is corrected (comment only).
- Release manifest: `scripts/evidence/release-manifest.sh` (`e8a29bc7…`) and its test (`0f702bd6…`, 29 passed, 1 skipped: no symlinks on this machine). Draft output `docs/agent-runs/phase-17/release-manifest-DRAFT.txt` at `ba29d1f` (141 files; all hashes re-checked by the orchestrator). It must be regenerated after commit, and the selection rule has since been extended.
- Review: CHANGES-REQUIRED (MAJOR: no feature test for the redaction change; CRLF dropped the ALB dimension, confirmed on this machine) -> APPROVE-RECOMMENDED. Open NITs: test-release-manifest.sh:201 pattern; the collect-load-d.sh header should mention CRLF and blank-row refusal. Open: section 7 script rows (needs-human item 8). Follow-up: the `common.sh` jq reads used by the deploy scripts are not CR-hardened (they are only safe inside `$(...)` on Git Bash).
- Stage: `git add docs/agent-runs/phase-17/phase15-16-status.md docs/agent-runs/phase-17/release-manifest-DRAFT.txt docs/agent-runs/phase-17/logs/ scripts/evidence/ scripts/cleanup/cleanup.sh load-tests/`

## Task 4: Phase 17 documents a, b, d, e, f (documentation-engineer; code-reviewer 3 rounds)

- Written: `docs/results.md` (G1 results with Phase 5 / Phase 11b comparison and caveats; PENDING and Not run sections), `docs/deliverables.md`, `docs/demo/demo-video-script.md` (9 min 10 s), `docs/runbook-sunday.md`, `docs/preflight-checklist.md`. The orchestrator filed `docs/agent-runs/phase-16/er-gold-runs/run-comparison.txt` (derived tables byte-identical) as the evidence they cite.
- Review: CHANGES-REQUIRED (4 MAJOR: plan-before-commit order, hardcoded hash, impossible secret-scan expectation, no runnable A8 path) -> 16 of 17 closed -> option (c) dropped -> closed. Blocker A8 (Experiment D needs a loaded graph) is open in needs-human.md.
- Item (c), the release manifest, is logged with the task 3 script batch below.
- Stage: `git add docs/results.md docs/deliverables.md docs/demo/demo-video-script.md docs/runbook-sunday.md docs/preflight-checklist.md docs/agent-runs/phase-16/er-gold-runs/run-comparison.txt`

## Task 6: documentation consistency audit (documentation-engineer; code-reviewer 1 round)

- Checked about 57 commands and about 110 links and paths in README.md, docs/runbook.md and load-tests/README.md. All the scripts and flags exist. Fixed stale "13b not signed" and gate-DRAFT text, the .gitkeep-only claim, the CC-1/M6 Open MAJOR rows (closed by 13b condition 6, clean-clone proof pending) and the deploy.sh line citations. experiment-engineer fixed three load-tests/README.md citations.
- Review: CHANGES-REQUIRED (2 MINOR, 2 NIT) -> fixed and verified by the orchestrator in the files. Open: the agents.md PROPOSED drift (factory-engineer) and the 13b commit.txt (needs-human).
- Stage: `git add README.md docs/runbook.md docs/threat-model.md docs/data-lineage.md load-tests/README.md`

## Task 7: fresh-clone rehearsal (orchestrator)

- PASS: a default Git for Windows clone (`core.autocrlf=true`) of `origin/main` at `ba29d1f` passed every `scripts/check.sh` gate, including `sbt check` (2,183 tests succeeded, 0 failed; rc=0; about 21 min). This is the Windows clean-clone proof for 13b condition 6. Limits: warm caches, so the first-download path was not tested; Linux/CI not run; uncommitted Phase 17 work is not in the clone.
- README fixes for documentation-engineer (not applied): README.md:220-226 (the default clone now works; `-c core.autocrlf=input` becomes an optional fallback); :216 (first-download path not exercised); :256 and the CC-1 "pending" notes in docs/runbook.md 2.1, docs/results.md G7 and docs/deliverables.md (cite the rehearsal).
- Stage: `git add docs/agent-runs/phase-17/fresh-clone-rehearsal.md docs/agent-runs/phase-17/progress.md docs/agent-runs/phase-17/needs-human.md` and `git add -f docs/agent-runs/phase-17/logs/fresh-clone-check.log` (`*.log` is git-ignored)

## Task 5: secret and privacy scan (orchestrator, read-only; run while task 2 was in progress)

- No real credential in tracked files or history. Every `sk-ant-`, `pa-` and `AKIA` match is a labelled test canary, and every ARN account ID is the `1234…9012` dummy.
- Privacy: the local username appears in 261 evidence files, and personal emails appear in commit metadata. Two scans were blocked by the guard and are listed in needs-human.md.
- Stage: `git add docs/agent-runs/phase-17/secret-scan.md docs/agent-runs/phase-17/needs-human.md docs/agent-runs/phase-17/progress.md`

