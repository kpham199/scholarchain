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

## Phase audit: phase gate audit, phases 01-13b and 16 (documentation-engineer, read-only; orchestrator git check)

- Written: `docs/agent-runs/phase-17/phase-audit.md`. DONE WITH DOCUMENTED LIMITATIONS: 01, 02, 04, 05, 06, 13b, 16. OPEN: 03, 07, 08, 09, 10, 11, 11b, 12, 13 (open items listed in the file). Phase 00 is outside the requested scope and DONE.
- `Status: AWAITING HUMAN SIGNATURE` is still the status line in `phase-09/human-gate.md:5` and `phase-12/human-gate.md:5`, although both gates are signed. Every other hit is quoted text or fixture output. Every commit.txt hash exists in git. Phase 16 has no commit.txt, prompt.md or agent-report.md.
- One audit claim was corrected by the orchestrator: the agents.md:166 "drift" is the new PROPOSED paragraph. needs-human item 7 is resolved.
- Stage: `git add docs/agent-runs/phase-17/phase-audit.md docs/agent-runs/phase-17/progress.md docs/agent-runs/phase-17/needs-human.md`

## Follow-up order (2026-11-28 evening)

### F1: rehearsal README fixes and the two NITs (documentation-engineer, infra-engineer, experiment-engineer)

- README.md:216, :220-232 and :262, docs/runbook.md:43, docs/results.md:139 and docs/deliverables.md:52 now cite the Windows clean-clone proof. Linux, macOS and CI stay UNVERIFIED.
- NIT 1: the test-release-manifest.sh name check now uses an exact `CREATED_NAMES` list instead of the regex (29 passed, 1 skipped). NIT 2: the collect-load-d.sh header now states the CRLF and blank-row behaviour as the code implements it. Blank rows are refused only in levels.tsv and phases.tsv; CRLF has no explicit handling, and the awk behaviour is INFERRED.
- Stage: `git add README.md docs/runbook.md docs/results.md docs/deliverables.md scripts/evidence/test-release-manifest.sh load-tests/experiment-d/collect-load-d.sh`

### F2: docs/agents.md section 7 (factory-engineer)

- The PROPOSED markers are removed from the two collector rows. The removal cites `phase-13b/human-gate.md` line 4. Two new release-manifest rows are marked (PROPOSED), with an amendment paragraph at :166.
- validate-agent-files.sh --all: OK (18 agent files). The new rows are not in force until the human ratifies them and the session restarts.
- Stage: `git add docs/agents.md`

### F3a: spec definitions and feasibility (orchestrator)

- The PDF named in the order does not exist; `course-spec.md` was read instead. `docs/agent-runs/phase-17/spec-feasibility.md` gives the verbatim definitions of A-F and G1-G7, D01-D20, and the feasibility of each item.
- Partly feasible offline: A (local substitute), G4 (fake-backed) and F (behaviour tests). Not feasible: B, C, E and G3, which need new production code or an EMR scaling change.
- Stage: `git add docs/agent-runs/phase-17/spec-feasibility.md`

### F3b: offline builds of A, G4 and F (experiment-engineer; code-reviewer 2 rounds)

- Built, not run, `approval: draft`, 0 USD local:
  - `experiments/phase15-a-local-baseline/` (manifest `b8749955…`; self-test 25/25). This is a local-mode substitute, NOT EMR.
  - `experiments/phase16-g4-answer-benchmark/` (`e2d15cff…`; 24/24). FakeLlm, so it tests mechanics, not model quality.
  - `experiments/phase15-f-failure-behaviour/` (`5c65bbc1…`; 17/17). Behaviour tests only; no DLQ, no recovery time.
- All three were finished by 17:50, before the 20:00 cut-off. C, E and G3 were not built: they need new production code. B needs an EMR scaling change.
- Review: CHANGES-REQUIRED (2 MAJOR: incomplete SHA256SUMS coverage, missing raw files silently accepted) -> APPROVE-RECOMMENDED. Rulings: `hadoop/Test/runMain` and the LocalEr bridge are accepted. Open NIT: a `die` inside a command substitution in the A runner (line 133) skips `finish`; it fails closed.
- Orchestrator check: every manifest script/dataset sha256 matches its file. Each inputs.sha256 passes `sha256sum -c`. The A, G4 and F self-tests were rerun and pass.
- Stage: `git add experiments/ docs/agent-runs/phase-17/phase15-16-status.md`

### F4: A8(b) staging, A9 self-signed cert and pinning, EMR draft (infra-engineer, experiment-engineer; code-reviewer 2 rounds)

- New, offline only: `scripts/reproduce/stage-local-graph-run.sh` (stages a local run for upload; `--stages neptune` default; s3vectors needs `--approved-cost-ref`), `scripts/deploy/make-selfsigned-cert.sh` (human-run, key outside the repo), `--cacert` and `--connect-to` in `smoke-test.sh`, `query-smoke.sh` and `run-load-d.sh`. Drafts: `scripts/reproduce/steps/` and `dev.emr-bounded.tfvars.example`. The EMR steps are BLOCKED by B1-B6.
- Bugs found and fixed: jq CRLF in `smoke-test.sh` (six reads); the cert instruction that put a key into the tfvars twice (HCL "Attribute redefined", verified offline); a home path in the Experiment D run record.
- Self-tests, rerun by the orchestrator: stage 31/31; query-smoke 38/38; smoke-test 12/12; release-manifest 31 passed, 1 skipped; cert 28 passed, 1 skipped (NTFS mode 600); Experiment D 162/162 (author's run).
- Review: CHANGES-REQUIRED (4 MINOR, 5 NIT) -> APPROVE-RECOMMENDED.
- Stage: `git add scripts/ infra/terraform/environments/dev.emr-bounded.tfvars.example load-tests/`

### O4: run-prep.ps1 step 4 Neptune version bug (infra-engineer; code-reviewer 1 round)

- Cause: the old line piped the `aws neptune describe-db-engine-versions` JSON array through `ConvertFrom-Json`; in PowerShell 5.1 the array arrives as one object, so every entry read as empty and the "no Neptune engine version" FAIL fired. Quoting was not the cause.
- Fix: fetch with `--output json` and no `--query`, parse with `ConvertFrom-Json -InputObject`, select numerically with `[version]`. Default is the highest 1.4.x (`1.4.8.1` / `neptune1.4`), never 1.5.x. New `-NeptuneEngineVersion`; it must exist in the returned list. The `describe-secret` `--query` projection was removed the same way. `scripts/deploy/run-prep.ps1` sha256 `32ec04fc…d5e1`; new offline test `scripts/deploy/test-run-prep-neptune.ps1` 19 passed, 0 failed (Windows PowerShell 5.1, rerun by the orchestrator); parse errors 0.
- Review: APPROVE-RECOMMENDED. Open MINOR (not fixed): an empty `DBEngineVersions` list gives a misleading message; a kept tfvars Neptune pair is not re-validated; a dry run cannot rehearse a version outside its canned list; no test reproduces the old pitfall; the merge and kept-version branch has no test. Neither script is in `docs/agents.md` section 7.
- Stage: `git add scripts/deploy/run-prep.ps1 scripts/deploy/test-run-prep-neptune.ps1 docs/agent-runs/phase-17/progress.md`

### O1: overnight task 1, one-shot prep script (infra-engineer; code-reviewer 2 rounds; NOT RUN)

- Written: `scripts/deploy/run-prep.ps1` (1,511 lines, sha256 `d4e0e057…`, parse check 0 errors). It is under `scripts/deploy/` because `scripts/prep/` has no owner (`docs/agents.md` s3, s6). It runs steps 1 to 7a of `prep-commands.md` with fail-fast checks, redacts every log, reads the keys only from the environment, refuses under an agent or on a dirty `infra/terraform`, and contains no apply or destroy text. Switches: `-DryRun -Force -SkipProbe -ReuseExistingSecrets -StartAt -Only -EmbeddingModelId -EmbeddingDimensions -GenerationModelId`.
- Finding: `scholarchain-defaults.json` has no embedding model, no embedding dimensions and no generation model. The script therefore refuses without `-EmbeddingModelId` and `-EmbeddingDimensions`, and it warns when `-GenerationModelId` is missing. It never guesses.
- Review: CHANGES-REQUIRED twice (round 1: 2 MAJOR, 7 MINOR; round 2: 1 MAJOR, 2 MINOR; no secret leak found) -> all fixed. The last fixes were verified by the orchestrator (hash, parse, no apply text) but not re-reviewed.
- Not run. The orchestrator did a parse-only check. UNVERIFIED: the Add-Type C# on PowerShell 5.1, Git Bash from .NET, the merge and `-StartAt` paths. `-DryRun` first.
- Stage: `git add scripts/deploy/run-prep.ps1 docs/agent-runs/phase-17/progress.md docs/agent-runs/phase-17/needs-human.md`

### O2: overnight task 2, first local docker build (orchestrator; no push, no AWS)

- Docker Desktop server 29.9.3. At HEAD `b1f1055`, `sbt -batch -no-colors services/Docker/stage storage/Docker/stage` passed (rc 0, 34 s of sbt time, no `[error]`, 08:40-08:45Z). The only warn is "no exposed ports" for the loader, which is expected.
- `docker build` of both images passed (rc 0). The first query-api build wrote its result only to the build cache ("No output specified with docker-container driver"), so no image was loaded; a rerun of the same command loaded it (builders afterwards: `default` and `desktop-linux`, both `docker` driver). Cause not diagnosed. If `deploy.sh build-push` ever prints that warning, no image exists to push.
- Contract check (`deploy.sh:139-159`) matches on both images: query-api Entrypoint `["/opt/docker/bin/query-api"]`, User `1001:0`, port `8080/tcp`, Cmd null, revision label = HEAD; loader Entrypoint `["/opt/docker/bin/loader","--"]`, User `1001:0`, no ports, Cmd null, revision label = HEAD. There are no differences from the contract. Image sizes: 603 MB and 597 MB, amd64.
- Not pushed. Local tags: `scholarchain-query-api:prep-b1f10558612d` and `scholarchain-loader:prep-b1f10558612d`. Redacted logs: `docs/agent-runs/phase-17/logs/task2-*.txt` (the user profile path and user name are masked; a leak scan found none).
- Stage: `git add docs/agent-runs/phase-17/logs/task2-sbt-docker-stage.txt docs/agent-runs/phase-17/logs/task2-docker-build-query-api-attempt1.txt docs/agent-runs/phase-17/logs/task2-docker-build-query-api-attempt2.txt docs/agent-runs/phase-17/logs/task2-docker-build-loader.txt docs/agent-runs/phase-17/logs/task2-inspect-query-api.json.txt docs/agent-runs/phase-17/logs/task2-inspect-loader.json.txt docs/agent-runs/phase-17/progress.md`

### O3: overnight task 3, graph-fixture rerun (orchestrator): REFUSED, nothing ran

- Memory state before: free physical 4,972 MB; free virtual (commit) 10,865 MB; pagefile allocated 41,305 MB, in use 5,647 MB, peak 7,480 MB; no java process; C: 341 GB free. The commit space is higher than at attempt 4.
- Command: the approved one, with the hash read from `human-gate.md:10` (`b69b5576…`). The runner exited 3: `FAIL experiment refused: 2 check(s) failed; nothing was run`. Every other check passed, including the manifest hash, the signed approval and `script_sha256`.
- Failed check 1, `field-approved_commit`: 38 files differ between `approved_commit` 94cc5d7 and HEAD `b1f1055`. They are the evidence you committed under `docs/agent-runs/`.
- Failed check 2, `tree-approved-code`: a tracked modification, ` M docs/agent-runs/phase-17/progress.md`, which is this session's own log. Logging each task in `progress.md` conflicts with the runner's clean-tree rule.
- No new run directory exists. The earlier four records are untouched. Nothing was diagnosed or edited.
- To run it: see `needs-human.md` item 18 (commit everything, set `approved_commit` to that HEAD, re-record the approval, commit only the manifest and gate, then run with nothing else modified).
- Stage: `git add docs/agent-runs/phase-17/progress.md`

### F7: preparation commands for tonight (documentation-engineer; code-reviewer 1 round, fixes applied, not re-reviewed)

- Written: `docs/agent-runs/phase-17/prep-commands.md` (8 steps: key variable names, Voyage host, state bucket and backend, the local tfvars file, three secrets, the plan script and its checksum, EMR label and `test-state`, first docker build). Every command is for the human to run; no key value is in the file.
- Findings: the key names match what the code reads, but no repo script reads them on the human's machine (only the containers, from Secrets Manager). The Voyage host is allowlisted to `api.voyageai.com` in code. Terraform creates no secrets, so they can pre-exist (pay-per-secret, INFERRED). The backend uses `use_lockfile`, so there is no lock table.
- Review: CHANGES-REQUIRED (2 MAJOR: wrong step number in the safety note; bearer token not saved) -> all fixed by the author; the orchestrator checked the headings and found no key-like string. Not re-reviewed.
- Stage: `git add docs/agent-runs/phase-17/prep-commands.md docs/agent-runs/phase-17/progress.md`

### F6: graph-fixture run 1 failed; MSYS path-conversion fix (experiment-engineer; code-reviewer 1 round)

- Run 1 of the approved Group 2 experiment failed at the fixture-writer step (exit 1, about 86 s; no run 2, no counts). The failed record is filed in `docs/agent-runs/phase-16/graph-fixture-runs/`. Cause: Git Bash rewrote the sbt command argument that contains a `C:/` path, turning `sparkAnalytics/Test/runMain` into backslashes.
- Fix: `run_sbt` in `run-graph-fixture.sh` sets `MSYS_NO_PATHCONV=1` and `MSYS2_ARG_CONV_EXCL='*'` for the sbt call only; `cygpath -m` stays for real paths. The same scoped fix is in `run-local-baseline.sh` (Experiment A). New offline stub-sbt test `test-run-graph-fixture-args.sh`: 5/5, and a mutant without the fix fails 6 checks. `test-compare-graph.sh` 28/28.
- Grep: `run-er-eval.sh`, F, G4 and `scripts/check.sh`, `package.sh`, `deploy.sh` pass no path in an sbt argument, so they are SAFE (er-gold's real run passed). They would be at risk if a `C:/` path were added.
- Pins: the Group 2 manifest changed only `script_sha256` (manifest sha256 `1f1a1bb6…`); `approval` and `approved_commit` are unchanged, so the human must approve it again. Experiment A's manifest (draft) pin was updated (manifest `6f7fd8a5…`).
- Review: APPROVE-RECOMMENDED. Limit: a bash stub gets no native-argument conversion, so only a real run proves that `java.exe` leaves the argument intact.
- Stage: `git add experiments/ docs/agent-runs/phase-16/graph-fixture-runs/ docs/agent-runs/phase-17/progress.md docs/agent-runs/phase-17/needs-human.md`

### F5: Sunday runbook, A8/A9 documents, results and deliverables (documentation-engineer; code-reviewer 2 rounds)

- `docs/runbook-sunday.md` has the A8(b) steps S1-S10 and the A9 steps C1-C4. EMR step 0 and the 12:00 fallback (d) are included. `docs/results.md` and `docs/deliverables.md` state every item as DONE, BUILT NOT RUN or NOT RUN. The A9 exception is in the README, threat model and runbook.
- Review: CHANGES-REQUIRED (2 MAJOR: duplicate certificate key; stale 161 count) -> APPROVE-RECOMMENDED. Two NITs fixed.
- Stage: `git add README.md docs/ load-tests/README.md experiments/README.md`

## Live chain step 1
BLOCKED: the AWS session has expired (sts get-caller-identity says "Your session has expired"). The staging directory sc-staging-graph does not exist, so graph steps 3.1-3.6 have not run. No AWS call succeeded and nothing was changed.

## Live chain (2026-11-30)
- Step 1 done: graph staged and uploaded (129/129), services_graph_run_id set.
- Step 2 done: plan add=6 change=2 delete=0, human applied; query-api ACTIVE, rollout COMPLETED, /healthz 200 in the log.
- Step 3 FAILED after 3 loader attempts (config keys missing from Terraform env; snappy native lib cannot load). Nothing loaded. See live-evidence.md.
- Step 4 done (evidence collected; Neptune counts and the token smoke not possible).
- Step 5: demo-script.md written; stack left up for the human to record.
- 17:09 local: loader SUCCEEDED (attempt 9, exit 0, 12 tables, 12,153 rows, 0 rejected); ledger shows all 12 COMPLETED. Re-plan no changes. query-api force-redeployed, reads the neptune manifest, /healthz 200. Real query and Neptune count NOT RUN (no ingress path). See live-evidence.md. Stack left up for the 5:30 PM recording; teardown only after "done recording".
