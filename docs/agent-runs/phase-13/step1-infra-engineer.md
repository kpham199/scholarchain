# Phase 13 step 1: infra-engineer report (build)

infra-engineer, delivered 2026-11-24T23:29:38.450Z (UTC). Transcribed: extracted mechanically from the agent's SubagentHandback call in the Phase 13 subagent transcript, and reproduced exactly between the rules below. Not byte-verified against an agent-written original; the agent wrote no file. SHA-256 of the body (UTF-8, between the rules, excluding the newline after each rule): `6a88eb190af3b1e678f8a1da374b7e1ee169b2ec45d6c0b2fb21a14919d4fe2a`.

---
## Phase 13 report: infra-engineer

**STATUS:** COMPLETE for the non-cloud scope. Several spec gate items cannot be met without live AWS (section 10). One spec gap in a Phase 12 script (the smoke test) is left open on purpose (section 11).

**REQUEST:** Create `scripts/check.sh`, `scripts/package.sh`, `scripts/experiment/run-experiment.sh` and `scripts/evidence/archive-evidence.sh`, plus an optional workflow. Keep the Phase 12 scripts unchanged and exercise every non-cloud path locally.

**After the restart:** I re-read my files. When the orchestrator exited, the `bash scripts/check.sh` run (pid 320379) and its sbt child (pid 321932) were still alive and still writing to the log. They were not orphaned, so I let them finish and did not start a second run. I then ran `sbt check` once, with no other sbt running. None of the five files was changed after the check.sh run started (their modification times run from 16:30 to 16:42; the run started at about 16:51).

### 1. Files changed (all new and untracked; no tracked file was modified)
- `C:\Users\kalvi\scholarchain\scripts\check.sh`: runs every non-cloud gate. In order:
  - constitution: CLAUDE.md and docs/agents.md exist, and `validate-agent-files.sh --all` passes
  - JSON: every tracked or new, non-ignored `*.json` parses (with jq, node or `python3 -m json.tool`)
  - `bash -n` on the hooks, then `bash -n` on every other `*.sh`
  - dataset manifest and schema checks through `datasets/scripts/validate-manifest.sh`
  - `terraform fmt -check`, then `init -backend=false -lockfile=readonly` into a throw-away TF_DATA_DIR (the repo's `.terraform` and lock file are never touched), then `validate`
  - `sbt -batch -no-colors check`. That alias covers scalafmtCheckAll, scalafmtSbtCheck, Test/compile, contractTest and markTestRun, which is every module's tests.
  - Options: `--skip-sbt`, `--skip-terraform`, `--fail-fast`, `--help`.
  - It does NOT check sample content against `datasets/schemas/*.md`. Those files are prose, and `dblp.dtd` is not applied.
- `C:\Users\kalvi\scholarchain\scripts\package.sh`: runs one sbt JVM for `packageJobs services/Docker/stage`.
  - It copies the two job jars and records their SHA-256 and size.
  - It records the SHA-256 of every staged image-context file plus one context digest.
  - The tag is the full HEAD SHA. With `--allow-dirty` the tag becomes `<sha>-dirty` and the record says `deployable=false`.
  - It runs `docker build` only if `docker info` answers. Otherwise it records the image as UNVERIFIED.
  - Output: `package-record.json` and `SHA256SUMS` in `target/package/<tag>-<utc>/` (never overwritten), plus a `LATEST` pointer.
  - Options: `--dry-run`, `--skip-image`, `--require-image` (exit 3), `--out`.
- `C:\Users\kalvi\scholarchain\scripts\experiment\run-experiment.sh`: runs one approved, manifest-defined experiment and writes a run record.
  - Approval mechanism and manifest fields are documented in its header.
  - `local` runs a committed experiment script under `timeout`. `dev` calls `scripts/reproduce/run-bounded-pipeline.sh`.
  - The run record has the commit, manifest SHA, approval reference, Region, resource limits, start and end times, exit status and metrics location. It is written on every exit path.
  - `--dry-run` runs all checks and executes nothing.
- `C:\Users\kalvi\scholarchain\scripts\evidence\archive-evidence.sh`: makes no AWS call. It copies these into a new versioned directory, `target/evidence/<env>/<utc>-<sha12>[-label]/`:
  - release metadata
  - sbt JUnit reports
  - the check log
  - the package record
  - the plan log, plus `plan/plan-record.json`: plan file SHA-256 (the plan file itself is never copied), commit, target account, Region, counts, destructive and safety-reducing line counts, and IAM/KMS/network and stateful actions with `--plan-summary` (needs jq and `terraform show -json`)
  - deploy logs, with image digest and revision lines pulled out
  - smoke log, pipeline run records, experiment run directories, CloudWatch export files the operator supplies, and release notes
  - It writes `evidence-index.json`, where every missing input is marked NOT PROVIDED, and `SHA256SUMS`.
  - It refuses files named like secrets, state or plans, and files containing AWS key IDs or private keys. It redacts e-mail addresses in copied logs.
- `C:\Users\kalvi\scholarchain\.github\workflows\check.yml` (optional): checks out the repo, sets up JDK 17, sbt and Terraform 1.17.2, then runs `bash scripts/check.sh`. It has `permissions: contents: read`, no secrets and no cloud credentials.
- **Phase 12 scripts: none changed.**

### 2. Exact command lines
- `bash scripts/check.sh [--skip-sbt] [--skip-terraform] [--fail-fast]`
- `bash scripts/package.sh [--allow-dirty] [--skip-image|--require-image] [--out <dir>] [--dry-run]`
- `bash scripts/deploy/plan.sh dev [--image-tag <sha>]`
- `bash scripts/deploy/deploy.sh dev build-push|publish-jobs --jar hadoop=<path> --jar spark=<path>|plan|verify [--sha <sha>]`
- `bash scripts/deploy/rollback.sh dev plan --to <sha>`
- `bash scripts/smoke/smoke-test.sh dev [--expect-sha <sha>] [--base-url https://<host>]`
- `bash scripts/reproduce/run-bounded-pipeline.sh dev --steps-file <f> --dataset-id <id> --dataset-version <v> --approved-cost-ref <ref> [--run-loader] [--timeout-minutes N]`
- `bash scripts/experiment/run-experiment.sh <local|dev> <experiments/...manifest> --approved-sha256 <64hex> --approval-ref <ref> [--dry-run] [--record-dir <dir>]`
- `bash scripts/evidence/archive-evidence.sh <local|dev> [--label x] [--out d] [--check-log f] [--package-record <dir|latest>] [--plan-log f --plan-file f [--plan-summary]] [--deploy-log f]... [--smoke-log f] [--run-record f]... [--experiment-run d]... [--cloudwatch-export f]... [--release-notes f] [--dry-run]`
- `bash scripts/cleanup/cleanup.sh dev [--prepare-teardown-plan --confirm-environment dev --confirm-account <id> --confirm-data-loss I-UNDERSTAND-ALL-DATA-IS-LOST]`. Human only.

### 3. Required environment variables (names only)
- check.sh: `SCHOLARCHAIN_CHECK_TF_TIMEOUT` (optional), `TF_PLUGIN_CACHE_DIR` (optional).
- package.sh: `SCHOLARCHAIN_DOCKER_INFO_TIMEOUT` (optional).
- run-experiment.sh: `SCHOLARCHAIN_EXPERIMENT_RECORD_DIR` (optional). A dev run also needs `SCHOLARCHAIN_BACKEND_CONFIG` and the operator's own AWS credentials.
- archive-evidence.sh: none.
- Phase 12 scripts, unchanged: `SCHOLARCHAIN_BACKEND_CONFIG`, `SCHOLARCHAIN_LOCAL_TFVARS`, `SCHOLARCHAIN_RUN_RECORD_DIR`, `AWS_REGION` (set from the Terraform outputs). `TF_VAR_*`, `TF_CLI_ARGS*` and `TF_WORKSPACE` must be unset.

### 4. Human approval points
1. Every Terraform apply, including the teardown plan, is run only by the human after reading the plan file. The plan SHA-256 is archived in `plan/plan-record.json` so the file can be compared before the apply.
2. Deployment (`deploy.sh`) and the bounded pipeline run only with a recorded human approval. The pipeline needs `--approved-cost-ref`.
3. Experiments need a human-recorded approval naming the manifest path and its SHA-256. The run passes `--approved-sha256` and `--approval-ref`; the manifest must be committed under `experiments/` or `load-tests/`, unmodified, and carry `approval: human-approved`. A dev run with `results_use: reported` also needs `conditions_ref` (Phase 11 condition 2).
4. Cleanup runs only in the human's own terminal, with three exact confirmations.
5. Plans with DESTRUCTIVE or SAFETY-REDUCING lines need explicit human sign-off.

### 5. Generated evidence (paths)
- Full check log: `C:\Users\kalvi\AppData\Local\Temp\claude\34076d5e59219357\04b303cc-5160-4f46-a9f2-4e4c096ad5b1\scratchpad\check-full.log`
- sbt check log: `C:\Users\kalvi\AppData\Local\Temp\claude\34076d5e59219357\04b303cc-5160-4f46-a9f2-4e4c096ad5b1\scratchpad\sbt-check.log`
- Earlier development run with `--skip-sbt` (exit 4, PARTIAL): `C:\Users\kalvi\AppData\Local\Temp\claude\34076d5e59219357\04b303cc-5160-4f46-a9f2-4e4c096ad5b1\scratchpad\check-skip-sbt.log`
- Package run log: `C:\Users\kalvi\AppData\Local\Temp\claude\34076d5e59219357\04b303cc-5160-4f46-a9f2-4e4c096ad5b1\scratchpad\package-run.log`
- Package record: `C:\Users\kalvi\AppData\Local\Temp\claude\34076d5e59219357\04b303cc-5160-4f46-a9f2-4e4c096ad5b1\scratchpad\package\ae997368468034419f7ff952629e72a5ee420c63-dirty-20261124T224110Z\`
  - hadoop jar sha256 `4c338f49…41777`, 11,960,097 bytes
  - spark jar sha256 `1356a3d2…c6bb3`, 11,255,637 bytes
  - image context: 55 files, sha256 `164c3ef7…a5a08`
  - image: UNVERIFIED
- Evidence archives:
  - `C:\Users\kalvi\AppData\Local\Temp\claude\34076d5e59219357\04b303cc-5160-4f46-a9f2-4e4c096ad5b1\scratchpad\evidence\dev\20261124T223808Z-ae9973684680-fixture\`. This used a FIXTURE plan log and plan file, not a real plan, and account `000000000000`.
  - `C:\Users\kalvi\AppData\Local\Temp\claude\34076d5e59219357\04b303cc-5160-4f46-a9f2-4e4c096ad5b1\scratchpad\evidence\local\20261124T224845Z-ae9973684680-package\`
  - Logs: `...\scratchpad\archive-fixture.log` and `...\scratchpad\archive-package.log`
- Test manifests (scratch only, not in the repo): `C:\Users\kalvi\AppData\Local\Temp\claude\34076d5e59219357\04b303cc-5160-4f46-a9f2-4e4c096ad5b1\scratchpad\fixtures\`
- Nothing was written in the repository except the six new files. The sbt runs refreshed build outputs under `modules/*/target` as usual.

### 6. Rollback behaviour
- The new scripts change no infrastructure, so they have nothing to roll back.
- package.sh and archive-evidence.sh write new directories only, never overwrite, and never delete source files.
- run-experiment.sh writes the run record on every exit path. Stopping it does not stop a cloud execution; the state machine's run budget bounds that.
- Runtime rollback stays `scripts/deploy/rollback.sh dev plan --to <sha>`, followed by the human's apply and `deploy.sh verify`.
- The ECS circuit breaker rolls back automatically.
- Infrastructure rollback is a git revert followed by the normal plan.sh flow.
- Data is never rolled back by any script.

### 7. Spec-to-path mapping
| # | Spec name | Actual path | Notes |
|---|---|---|---|
| 1 | scripts/check.sh | `scripts/check.sh` | all listed gates |
| 2 | scripts/package.sh | `scripts/package.sh` | image build only with Docker, otherwise UNVERIFIED |
| 3 | scripts/plan.sh | `scripts/deploy/plan.sh` + `scripts/evidence/archive-evidence.sh --plan-log --plan-file [--plan-summary]` | plan.sh prints commit, caller account, counts, destructive and safety lines, and never applies. The checksum, Region and IAM/stateful summary are recorded by archive-evidence. |
| 4 | scripts/deploy.sh | `scripts/deploy/deploy.sh` (+ `scripts/deploy/rollback.sh`) | approval = the human-only apply of a reviewed plan; refuses a dirty tree; digests and revisions are in its CHECK lines |
| 5 | scripts/smoke-test.sh | `scripts/smoke/smoke-test.sh` | PARTIAL: health, readiness and resources only (see section 11) |
| 6 | scripts/run-bounded-pipeline.sh | `scripts/reproduce/run-bounded-pipeline.sh` | |
| 7 | scripts/run-experiment.sh | `scripts/experiment/run-experiment.sh` | |
| 8 | scripts/archive-evidence.sh | `scripts/evidence/archive-evidence.sh` | local versioned directory only; no S3 upload; CloudWatch exports come in as files |
| 9 | scripts/cleanup.sh | `scripts/cleanup/cleanup.sh` | human only |

### 8. What ran, and how
**Ran for real:**
- **check.sh, full run:** every gate passed (details in section 12).
- **check.sh refusals:** `--skip-sbt` gave exit 4 (PARTIAL), `--help` printed the header, and a bad argument gave exit 2.
- **package.sh build:** `--allow-dirty --out <scratch>` ran end to end with real sbt assembly and Docker/stage. The image was SKIPPED as UNVERIFIED and the script exited 0.
- **package.sh other paths:** `--help` worked. A dirty tree without `--allow-dirty` was refused (exit 1). `--require-image` with no Docker gave exit 3, and `--skip-image` with `--require-image` gave exit 2.
- **run-experiment.sh refusals (exit 3):**
  - wrong SHA, a manifest outside the repo and not committed, `approval: draft`, and an uncommitted script
  - a matching SHA but an uncommitted manifest
  - unknown key, cost `007`, runtime over 720, missing steps file, and a reported dev run with no `conditions_ref`
- **run-experiment.sh usage errors:** a bad environment and missing arguments gave exit 2. `--help` worked.
- **archive-evidence.sh:** two real local archives. Refusals tested: an AWS-key-pattern file and a `*.tfplan`-named file (exit 1), bad environment and `--plan-summary` without `--plan-file` (exit 2). `--help` worked. E-mail redaction was confirmed. The JSON outputs parse.
- **Phase 12 scripts:** only the refusal of a missing or unapproved environment (exit 1) for plan, deploy, rollback, smoke and pipeline.

**Dry run only:** `package.sh --dry-run`, `archive-evidence.sh --dry-run`, and `run-experiment.sh --dry-run` (refusal outcomes only).

**Not run at all:**
- run-experiment's accepted path, local or dev. It needs a committed, approved manifest, and I made no commits.
- `archive-evidence --plan-summary` (no jq on this machine, and no real plan).
- docker build.
- Everything in plan, deploy, rollback, smoke, pipeline and cleanup beyond the environment refusal.
- The GitHub workflow.

### 9. UNVERIFIED items
1. The image build and image ID: no Docker. Registry digests exist only after `deploy.sh build-push`.
2. The Terraform plan, its checksum, and the plan-record account and Region from a real plan.
3. The `--plan-summary` jq filters, which have never run against real plan JSON.
4. The deployment path: build-push, publish-jobs, plan, the human's apply, and verify.
5. The smoke test against a real service.
6. A real bounded pipeline run, and the Region extraction from its record.
7. Any experiment run, local accepted path or dev.
8. CloudWatch metric exports. They are supplied by the operator; nothing fetches them.
9. The GitHub workflow on a real runner, which would be the clean-checkout proof.
10. That `terraform init -lockfile=readonly` passes on Linux. It passed on windows_amd64; the lock covers 4 platforms.

### 10. Spec gate items that cannot be met without live AWS
- "Terraform planning is reproducible and the plan checksum is archived": the mechanism exists (plan.sh plus archive-evidence), but no plan can be run here.
- "Deployment cannot proceed without the documented human approval": structurally true, because the apply is human-only and denied to agents. It has not been exercised.
- "Smoke tests exercise a real bounded collaboration query": NOT MET, for two reasons. smoke-test.sh has no query step (section 11), and Phase 10 condition 1 says `/readyz` returns 503 until production adapters exist.
- "Same scripts in README and demo": owned by documentation-engineer. They should cite the paths in section 7.
- "Clean checkout can run all non-cloud validation" is met locally on a working tree, not on a fresh clone. It is UNVERIFIED until the workflow or a fresh clone runs it.

### 11. Phase 12 scripts: defects and gaps (none changed)
No Phase 12 defect blocked this phase, so I edited none of those scripts. These spec gaps remain:
1. smoke-test.sh lacks the researcher query, the evidence fetch for a claim, the idempotency check and the expected-error check (spec item 5). This needs a new step in my scripts once the service can serve. It depends on production adapters and the API token (Phase 10 condition 1, Phase 12 condition 10). Human decision.
2. plan.sh does not record the checksum, Region or IAM/stateful summary itself. archive-evidence covers this.
3. The Phase 12 scripts have no `--help` and no dry-run mode.
4. `deploy.sh build-push` expects `packaging/docker/<image>/Dockerfile`, but the image is built by sbt-native-packager, and there is no loader image. This is Phase 12 condition 11, owner build-engineer. package.sh records the ECR mapping as UNRESOLVED.

### 12. check.sh and sbt check results
**`bash scripts/check.sh`** (log: `C:\Users\kalvi\AppData\Local\Temp\claude\34076d5e59219357\04b303cc-5160-4f46-a9f2-4e4c096ad5b1\scratchpad\check-full.log`):
- Gate results:
  - constitution: PASS (18 agent files)
  - json: PASS (96 files, parsed with node)
  - hooks-syntax: PASS (4)
  - shell-syntax: PASS (25)
  - dataset-schema: PASS (0 errors)
  - terraform-fmt, terraform-init and terraform-validate: PASS
  - sbt: PASS. markTestRun reported "formatting, compilation and all tests passed". `[success] Total time: 939 s`. One suite reported 7 ignored and 4 pending tests.
- Final lines: `==> CHECK sbt PASS scalafmt, Test/compile, contract tests and all module tests passed` and `==> RESULT PASS every gate passed`.
- Exit code: not directly observed. The orchestrator exit killed the wrapper shell that would have appended `exit=` to the log, while check.sh itself kept running. In the script, `==> RESULT PASS` is printed only immediately before `exit 0`.

**`sbt check`** (log: `C:\Users\kalvi\AppData\Local\Temp\claude\34076d5e59219357\04b303cc-5160-4f46-a9f2-4e4c096ad5b1\scratchpad\sbt-check.log`):
- Exit code 0.
- Final lines: `[info] markTestRun: formatting, compilation and all tests passed.` and `[success] Total time: 849 s (0:14:09.0)`.
- Command: `cd /c/Users/kalvi/scholarchain && sbt check > <log> 2>&1; ...`. Because the output was redirected inside a compound command, the Stop hook may not count it as a plain `sbt check` for the marker. If the hook refuses, a bare `sbt check` must be run once.

### 13. Commands run (main ones, with exit status)
- `bash datasets/scripts/validate-manifest.sh` → 0
- `bash .claude/hooks/validate-agent-files.sh --all` → 0
- `bash scripts/check.sh --skip-sbt` → 4
- `bash scripts/package.sh --allow-dirty --out <scratch>/package` → 0
- `bash scripts/package.sh --dry-run --allow-dirty` → 0
- `bash scripts/package.sh` on the dirty tree → 1
- `bash scripts/package.sh --allow-dirty --require-image` → 3
- `bash scripts/package.sh --skip-image --require-image` → 2
- run-experiment refusal runs (section 8) → 3 or 2
- `bash scripts/evidence/archive-evidence.sh dev --label fixture ...` → 0
- `bash scripts/evidence/archive-evidence.sh local --label package ...` → 0
- archive-evidence refusals → 1 or 2
- Phase 12 scripts with no environment, or with `staging` → 1
- `bash -n` on the 4 new scripts → 0
- `bash scripts/check.sh` (full) → RESULT PASS, exit not captured
- `sbt check` → 0

No terraform plan, apply, destroy or test, no aws CLI call, and no git staging, commit or push.

### 14. Security and cost
No IAM, KMS, network or cost change. The workflow is read-only and has no secrets, but it runs on GitHub-hosted runners, so the human should approve adding it. Plan logs archived by archive-evidence contain the account ID. E-mail addresses are redacted, but the human should review an archive before committing or uploading it.

### 15. Routed out and risks
- **Apply:** BLOCKED-ON the human, as always.
- **Image and loader build, ECR mapping:** build-engineer (Phase 12 condition 11).
- **Smoke query step:** infra-engineer later, once the service can serve; human decision on timing.
- **README and demo citing these paths:** documentation-engineer.
- **Experiment manifests:** experiment-engineer.
- **No home for committed evidence:** no matrix path owns committed evidence; archives default to the git-ignored `target/evidence`. factory-engineer or the human should decide.
- **Executable bit:** the new scripts are not marked executable in git (they would need `git update-index --chmod=+x` at commit). They are documented and invoked as `bash <script>`.
- **Experiment scripts are not seen by the guard:** run-experiment executes a manifest-named script, which the guard cannot inspect. This is mitigated by the checksum-approved, committed and reviewed manifest and script.
- **Guard false positives:** the guard blocked a `python -c "import json"` idiom in check.sh (the state-mutation rule matched the word "import"). It was replaced with `python3 -m json.tool`. Separately, a `ps | grep "check.sh"` command was blocked as "executing script". Both are harness notes for factory-engineer.
- **No jq on this machine:** the Phase 12 scripts and `--plan-summary` need it on the operator's machine.
---
