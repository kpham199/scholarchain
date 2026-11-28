# ScholarChain runbook (DRAFT skeleton)

Status: DRAFT, written by documentation-engineer in early Phase 17 from the repository state of 2026-11-27 (HEAD `c14a61f` plus an uncommitted Phase 13b working tree). No step in this runbook has been run against a live AWS environment. Every live path is UNVERIFIED (`docs/agent-runs/phase-13/human-gate.md`, condition 3). The steps that depend on Phase 13b work were filled on 2026-11-28 from the committed code at HEAD `b812f18` (clean working tree) and from `docs/agent-runs/phase-13b/`. That work covers the production storage adapters, `LoaderMain`, the Voyage and Anthropic model providers, secrets injection and the DynamoDB audit table. None of those steps has run live: not yet run. The Phase 13b gate is not signed; only the agent-drafted `docs/agent-runs/phase-13b/gate-DRAFT.md` exists.

## 0. Rules that govern every step

- **Only the human runs `terraform apply` and `terraform destroy`**, with their own credentials, in their own terminal, outside agent sessions (`CLAUDE.md`, "Cloud infrastructure"; `docs/agents.md` section 1, rule 4; the header of every script under `scripts/deploy/`, `scripts/smoke/`, `scripts/reproduce/` and `scripts/cleanup/`). The harness denies both to agents (`.claude/settings.json:77-78`).
- **Approved environments:** `local` and `dev` only (`docs/agents.md` section 7). Adding one is a matrix amendment.
- **Approved scripts:** committed, reviewed by code-reviewer, and unmodified in the working tree, under `scripts/deploy/**`, `scripts/smoke/**`, `scripts/reproduce/**`, `scripts/cleanup/**`, `scripts/experiment/**`, `scripts/evidence/**`, or `scripts/check.sh` and `scripts/package.sh` (`docs/agents.md` section 7).
- **Human approval is needed before** (`docs/agents.md` section 6): any deployment (a recorded approval naming the environment, the commit and the plan applied); any Terraform apply (agents attach `terraform plan -out=<file>`); any expensive scale change (EMR create or resize, scaling policies, or any run whose cost the human has not approved; the report states size, duration and cost estimate); any data destruction; any security change (IAM, KMS, security groups, network exposure, secrets, authentication, MCP scopes).
- **Human-local inputs** live outside the repository: `SCHOLARCHAIN_BACKEND_CONFIG` (`<env>.backend.hcl`) and `SCHOLARCHAIN_LOCAL_TFVARS` (`<env>.local.tfvars`). Templates: `environments/dev.backend.hcl.example` and `environments/dev.local.tfvars.example` (`scripts/deploy/plan.sh:17-24`). `TF_VAR_*` and `TF_CLI_ARGS*` are refused.
- **Greppable output markers:** `==> STEP`, `==> CHECK <name> PASS|FAIL|SKIP`, `==> FAIL`, `==> RESULT` (`scripts/deploy/lib/common.sh:12`).

## 1. Script and command map

Spec name to path, from `docs/agent-runs/phase-13/human-gate.md` lines 21-31.

| Purpose | Script | Who runs it | Credentials | Source |
|---|---|---|---|---|
| All non-cloud validation | `scripts/check.sh` | anyone; agents use `bash .claude/hooks/verify-tests-ran.sh run` for the Stop-hook marker | none | `scripts/check.sh:2-47`; `docs/agents.md` section 7 |
| Build artifacts and checksums | `scripts/package.sh` | anyone (no AWS call) | none | `scripts/package.sh:2-30` |
| Terraform plan for review | `scripts/deploy/plan.sh` | deploy-engineer, the human | plan-verify role | `scripts/deploy/plan.sh:2-30` |
| Publish images and jars, plan, verify | `scripts/deploy/deploy.sh` | deploy-engineer after recorded approval, the human | deployment role (build-push, publish-jobs); plan-verify role (plan, verify) | `scripts/deploy/deploy.sh:2-53` |
| Intentional rollback | `scripts/deploy/rollback.sh` | deploy-engineer, or incident-responder through `/rollback`, after recorded approval | plan-verify role | `scripts/deploy/rollback.sh:1-38` |
| Smoke test (read-only) | `scripts/smoke/smoke-test.sh` | deploy-engineer, the human | plan-verify role | `scripts/smoke/smoke-test.sh:1-37` |
| Bounded pipeline run | `scripts/reproduce/run-bounded-pipeline.sh` | deploy-engineer through `/run-pipeline` after a recorded cost approval, the human | pipeline-operator role | `scripts/reproduce/run-bounded-pipeline.sh:1-74` (header; the script is 393 lines) |
| One approved experiment | `scripts/experiment/run-experiment.sh` | `local`: experiment-engineer (infra-engineer `--dry-run` only); `dev`: deploy-engineer with recorded approval | none (local); pipeline-operator (dev) | `scripts/experiment/run-experiment.sh:1-50`; `docs/agents.md` section 7 |
| Evidence archive (local only) | `scripts/evidence/archive-evidence.sh` | deploy-engineer, experiment-engineer; infra-engineer for testing | none | `scripts/evidence/archive-evidence.sh:1-30`; `docs/agents.md` section 7 |
| Teardown support | `scripts/cleanup/cleanup.sh` | **human only** | the human's administrator credentials | `scripts/cleanup/cleanup.sh:1-65` |

| Command | Agent | Definition |
|---|---|---|
| `/deploy` | deploy-engineer | `.claude/commands/deploy.md` |
| `/rollback` | incident-responder | `.claude/commands/rollback.md` |
| `/incident` | incident-responder | `.claude/commands/incident.md` |
| `/run-pipeline` | deploy-engineer | `.claude/commands/run-pipeline.md` |
| `/experiment` | experiment-engineer | `.claude/commands/experiment.md` |

(`docs/agents.md` section 8.)

## 2. Pre-deployment (local)

1. Clone. The Phase 13 gate found that a default Windows clone with `core.autocrlf=true` fails `scripts/check.sh` (CC-1), and it required the README to document `git clone -c core.autocrlf=input` until a repository-wide LF rule existed (`docs/agent-runs/phase-13/human-gate.md` lines 53-55, 99-102). Commit `c14a61f` ("chore: LF line endings repo-wide") adds that rule, and `docs/agents.md` section 3 binds `.gitattributes`. A clean-clone re-run of `scripts/check.sh` on a default Windows clone after `c14a61f`: not yet run.
2. Run `bash scripts/check.sh`. Exit 0 means every gate passed. Exit 4 means PARTIAL (a gate was skipped by flag) and is not a pass (`scripts/check.sh:40-41`). Prerequisites are listed in `scripts/check.sh:43-47`.
3. Run `scripts/package.sh` on a clean tree. With `--allow-dirty` the tag is `<sha>-dirty` and the record says `deployable=false` (`scripts/package.sh:10-14`). Images (Phase 13b): `package.sh` and `deploy.sh build-push` both build the same `packaging/images.tsv` rows through `<project>/Docker/stage` (`scripts/package.sh:208-231`; `scripts/deploy/deploy.sh:17-21`, `:103-107`). `deploy.sh` rebuilds and tags its own images and never pushes `package.sh`'s local image (`scripts/package.sh:12-14`). The Phase 12 condition 11 loader-image gap (carried at `phase-13/human-gate.md` line 134) is closed in code: `packaging/images.tsv:12` defines the `loader` image (sbt project `storage`, ENTRYPOINT `/opt/docker/bin/loader --`), next to `query-api` (sbt project `services`, ENTRYPOINT `/opt/docker/bin/query-api`, `:11`). Because of the trailing `--`, every Command argument reaches `LoaderMain` unchanged; the `loader-args` step of `package.sh` checks this (`scripts/package.sh:40-43`, `:351-398`). The first real `docker build`: UNVERIFIED (`phase-13/human-gate.md` line 71; `gate-DRAFT.md` condition 3). The loader JVM option is `-XX:MaxRAMPercentage=70` (`docs/agent-runs/phase-13b/decisions-13b.md` decisions 30 and 47). The base image is pinned by tag, not digest (review-3 F4, `open-items.md` section A4). The deploy-script `jq` checks: UNVERIFIED (`gate-DRAFT.md` condition 3).
4. Archive: `scripts/evidence/archive-evidence.sh local --check-log <file> --package-record latest --out <dir outside the repository>`. Default output directories under `target/` are probably wiped by `sbt clean` (`phase-13/human-gate.md` line 48).

## 3. Deployment (`dev`)

Prerequisite: a recorded human approval naming the environment, the commit and the plan (`docs/agents.md` section 6; `.claude/commands/deploy.md`).

1. `scripts/deploy/deploy.sh dev build-push`: builds one image per ECR repository, tags it with the full HEAD SHA, skips tags that already exist (immutable repositories), and fails on CRITICAL scan findings (`deploy.sh:16-20`).
2. `scripts/deploy/deploy.sh dev publish-jobs --jar <name>=<path> ...`: uploads EMR jars to `s3://<artifacts>/jobs/<sha>/` with `sha256` and `commit` metadata, using a conditional PUT that never overwrites (`deploy.sh:21-27`).
3. `scripts/deploy/deploy.sh dev plan`: checks the images for HEAD and runs `plan.sh --image-tag <sha>`. Stops after the plan file is written (`deploy.sh:28-30`).
4. Archive the plan checksum: `scripts/evidence/archive-evidence.sh dev --plan-log <log> --plan-file <file> --plan-summary` (`phase-13/human-gate.md` line 25).
5. **Human only:** review the plan file. A plan with DESTRUCTIVE or SAFETY-REDUCING lines needs explicit sign-off (`plan.sh:11-12`). Then apply: `terraform -chdir=infra/terraform apply plans/<file>.tfplan` (`deploy.sh:10-13`).
6. `scripts/deploy/deploy.sh dev verify [--sha <sha>]`: confirms that the state records the SHA, that the `query-api` service runs that image tag and is stable, and that rolloutState is COMPLETED, then runs the smoke test (`deploy.sh:31-34`).
7. Secrets injection and readiness (Phase 13b code; live: not yet run).
   - Before any plan with `image_tag` set, the human creates the three secrets and puts their full ARNs in the human-local tfvars: `voyage_api_key_secret_arn`, `anthropic_api_key_secret_arn` and `api_token_secret_arn`. The human also sets `services_graph_run_id` from a published graph run (`infra/terraform/variables.tf:421-465`, `:573-586`; `docs/agent-runs/phase-13b/open-items.md` section A7).
   - ECS injects `VOYAGE_API_KEY`, `ANTHROPIC_API_KEY` and `SCHOLARCHAIN_API_TOKEN` into query-api, and `VOYAGE_API_KEY` only into the loader, at task start (`infra/terraform/main.tf:82-110`).
   - `/readyz` answers 200 only when all three checks pass (`modules/services/src/main/scala/Application.scala:253-259`):
     - `auth`: the API token is configured.
     - `queryEngine`: the wiring found the config, the graph run and its `neptune` load manifest, `SCHOLARCHAIN_CODE_VERSION`, the audit table and a Haiku-class Anthropic model. The generation and embedding preflights must pass (key present, budget left), and the query circuit must not be open (`Wiring.scala:70-75`, `:280-385`; `QueryService.scala:769-772`).
     - `graphStore`: a graph reader and a graph run exist, and the graph circuit is not open.
   - Selecting Bedrock for either provider keeps the service not ready (`AnthropicLlm.scala:492-503`; `modules/storage/src/main/scala/Embedders.scala:444-459`).
   - Missing pieces are logged at start-up by config path or variable name only (`Application.scala:304-308`, `:349`).
   - Stale text, routed to infra-engineer: the Terraform check `query_api_not_ready_behind_alb` and the smoke test still say that `/readyz` answers 503 until production adapters exist (`infra/terraform/main.tf:351-358`; `scripts/smoke/smoke-test.sh:26-29`, `:123`). Whether `/readyz` answers 200 on `dev`: not yet run.
8. Store loading through the loader task: see step 5.3. Live result: not yet run.

Live result of this section: not yet run.

## 4. Smoke tests

`scripts/smoke/smoke-test.sh dev [--expect-sha <sha>] [--base-url https://<host>]` (`scripts/smoke/smoke-test.sh:11-24`):

- S3 buckets reachable; DynamoDB tables ACTIVE; S3 Vectors indexes present; Neptune cluster available.
- ECS `query-api` running equals desired; with `--expect-sha`, the image tag matches.
- Only with ingress on: target health by `GET /readyz` (exact 200), and, with `--base-url`, `GET /healthz` and `GET /readyz`.
- Exit 0 when no check failed, otherwise 1 (`smoke-test.sh:31-32`).

Gap: the smoke test is PARTIAL. It covers health, readiness and resources only. A bounded collaboration query, evidence fetch, idempotency and error-path steps are still to be added by infra-engineer (`phase-13/human-gate.md` lines 27, 46, 133). Those steps were not added in Phase 13b. `scripts/smoke/smoke-test.sh` still checks only resources, ECS services, target health, `/healthz` and `/readyz` (`smoke-test.sh:14-29`). Owner: infra-engineer.

Live result: not yet run.

## 5. Bounded pipeline and experiments

5.1. Cost approval first: the run creates a transient EMR cluster and needs `--approved-cost-ref` (`run-bounded-pipeline.sh:11-15`). Enabling the pipeline (`emr_enabled`) is a human-applied Terraform change (`run-bounded-pipeline.sh:8-9`).

5.2. `scripts/reproduce/run-bounded-pipeline.sh dev --steps-file <committed JSON> --dataset-id <id> --dataset-version <version> --approved-cost-ref <ref> [--run-loader] [--timeout-minutes <n>]` (`run-bounded-pipeline.sh:17-32`). The steps-file contract is at lines 34-43. The dataset version is supplied by the operator and recorded as such (lines 55-56).

5.3. `--run-loader` (Phase 13b; live: not yet run):
   - Flags: `--run-loader` with exactly one of `--loader-graph-run run-<64 hex>` or `--loader-manifest-prefix <key prefix>/`. `{{RUN_ID}}` in the prefix is replaced by this run's ID. Optional flags: `--loader-stages` (default `neptune,s3vectors`), `--loader-neptune-confirm-polls <1..1000>` and `--loader-neptune-poll-interval-ms <1..600000>` (`scripts/reproduce/run-bounded-pipeline.sh:22-30`). `--loader-*` flags without `--run-loader` are refused (`:145`).
   - `dynamodb` is refused as a stage, because `LoaderMain` has no DynamoDB manifest loader (`run-bounded-pipeline.sh:24-25`, `:134-135`; `infra/terraform/modules/pipeline/main.tf:144-149`; `modules/storage/src/main/scala/LoaderMain.scala:141-142`).
   - Code version: the script resolves the latest ACTIVE loader task definition once. It refuses the run unless that revision's image tag and the `image_tag` in state both equal HEAD, and it passes that exact revision ARN to the state machine (`run-bounded-pipeline.sh:48-53`, `:183-197`).
   - The state machine validates every loader field again. Its `LoadStores` state builds the container Command as separate arguments, `(--graph-run X | --manifest-prefix X) --stages a,b [poll flags]`, and keeps `SCHOLARCHAIN_RUN_ID` as an environment variable (`infra/terraform/modules/pipeline/main.tf:34-65`, `:151-164`, `:403-427`). The JSONata is checked only as text by the Terraform tests and was never executed: UNVERIFIED (`docs/agent-runs/phase-13b/open-items.md` section A7).
   - `LoaderMain` runs the stages in the order neptune, dynamodb, s3vectors, and the first stage that does not end OK stops the run. Exit codes: 0 every stage OK, 1 a refusal or failure, 2 a usage or configuration error (`LoaderMain.scala:133-150`). The s3vectors stage embeds with Voyage under one `EmbedBudget` of `limits.maxEmbedTokens`. If the cap is reached, the stage fails with `CAP_REACHED` (`LoaderMain.scala:143-145`, `:448-471`).
   - Not run locally: the script needs AWS, a clean tree and `jq`, and `jq` is missing locally (`wire-formats.md`, "Step Functions loader input validation").

5.4. Experiments: `scripts/experiment/run-experiment.sh <env> <manifest> --approved-sha256 <hex> --approval-ref docs/agent-runs/<phase>/human-gate.md [--dry-run]` (`run-experiment.sh:12-27`). The approval record needs a line `APPROVED-EXPERIMENT <manifest path> sha256=<hex> env=<env>` (lines 41-45). Condition 1 of the Phase 13 gate (F4 tightening) must be done before the first approved experiment (`phase-13/human-gate.md` lines 38-43). No experiment manifest exists yet (`experiments/` and `load-tests/` hold only `.gitkeep`).

Live result: not yet run.

## 6. Common failures

| Symptom | Cause | Action | Source |
|---|---|---|---|
| `check.sh` fails at `scalafmtCheck` and the dataset hashes on Windows | CRLF checkout (CC-1) | Clone with `-c core.autocrlf=input`; see step 2.1 | `phase-13/human-gate.md` lines 89-102 |
| `terraform-init` gate fails with a fix hint | Windows `timeout.exe` ahead of coreutils on `PATH` | Put GNU or uutils `timeout` first | `scripts/check.sh:43-45` |
| A deploy subcommand refuses to start | Dirty working tree (every subcommand except `verify` refuses one) | Commit or restore your own files | `deploy.sh:52` |
| `plan.sh` refuses its input | `TF_VAR_*` or `TF_CLI_ARGS*` set, or uncommitted changes under `infra/terraform` | Unset them; use `SCHOLARCHAIN_LOCAL_TFVARS` | `plan.sh:23-28` |
| `publish-jobs` refuses a jar | Object exists with a different SHA-256 or with no `sha256` metadata | Never overwrite; investigate | `deploy.sh:23-27` |
| With ingress on, the deployment FAILS and the circuit breaker rolls back | `/readyz` answers 503 until production adapters exist | Keep ingress off (dev default, `infra/terraform/environments/dev.tfvars:74`). After 13b, the production wiring exists in code, so `/readyz` can answer 200 once all three readiness checks pass (step 3.7). Whether it does on `dev`: not yet run. The plan warning and the smoke test text still assume 503 (step 3.7). | `deploy.sh:36-45`; `rollback.sh:8-12` |
| Smoke test cannot run with the deployment role | It needs `s3:ListBucket` through the plan-verify role | Use the plan-verify role | `smoke-test.sh:4-7` |
| An agent's command is BLOCKED by the guard although harmless | Quote-blind splitting (false positive) | Rephrase, or use the Read, Grep or Glob tools | `docs/agents.md` section 10 |
| Stop hook keeps refusing after a passing `sbt check` | The check ran longer than about 180 s, was moved to the background, and was not recorded | Run `bash .claude/hooks/verify-tests-ran.sh run` as its own call | `CLAUDE.md`, "Definition of done"; `docs/agents.md` section 10 |
| `run-experiment.sh` exits 3 | An approval check failed (manifest drift, hash, gate file, `AWAITING HUMAN SIGNATURE`) | Fix the approval record; never edit the approved manifest | `run-experiment.sh:34-50` |
| Runtime model or embedding provider errors | Readiness: `/readyz` 503 with `queryEngine` failing. Causes: a key variable missing or empty, a spend cap reached, Bedrock selected (fails closed), or a generation model ID that is not Haiku-class. Per call: 429, 5xx (Anthropic 529 included), I/O errors and deadline timeouts are retried up to `models.maxRetries + 1` attempts, then reported Fatal. Any other non-2xx, an oversized body or a malformed response is Fatal at once. A reached cap refuses the call before any request (`generation spend cap reached`, `embedding token cap reached`). | Read the start-up `not ready:` log lines (names only, no values). Check the secret ARNs and the injected variable names (`VOYAGE_API_KEY`, `ANTHROPIC_API_KEY`). Caps are per process and restart with the process; changing a cap is a human cost decision, and a value above its core ceiling is rejected. Escalate with `/incident`. Live provider behaviour and wire formats: UNVERIFIED (no live call) | `modules/services/src/main/scala/AnthropicLlm.scala:26-35`, `:139-144`, `:330-332`, `:442-446`, `:492-503`; `modules/storage/src/main/scala/Embedders.scala:87-98`, `:444-459`, `:556-557`; `modules/core/src/main/scala/Config.scala:598-610`; `Application.scala:349` |

## 7. Rollback

- **Automatic:** the ECS deployment circuit breaker reverts to the last COMPLETED task definition when a task fails its health checks (`rollback.sh:5-12`).
- **Intentional:** after a recorded human approval (`/rollback`, `.claude/commands/rollback.md`):
  1. `scripts/deploy/rollback.sh dev plan --to <40-hex sha>`: verifies the target images exist and writes a plan with `image_tag=<target>`. Nothing is rebuilt.
  2. **Human only:** review the plan and `terraform -chdir=infra/terraform apply plans/<file>.tfplan`.
  3. `scripts/deploy/rollback.sh dev verify --to <sha>`.
  (`rollback.sh:16-31`.)
- **Infrastructure:** git revert of the Terraform change, then the normal `plan.sh` flow (`rollback.sh:20-21`).
- **Data is never rolled back by this script** (`rollback.sh:21`). Data repair is a human decision (`docs/agents.md` section 6).
- Single replica: each rollback has a short outage and drops in-memory async jobs and idempotency records (`rollback.sh:13-15`).
- Rollback of audit records or loaded store data: no script provides it.
  - Audit entries are append-only by the application's conditional put. They expire by TTL (default 30 days), and the table has PITR on (`infra/terraform/locals.tf:37-47`; `modules/storage/src/main/scala/Audit.scala:105`).
  - The loader only upserts, so elements of earlier graph runs stay in Neptune, and the service filters rows by the graph run it serves (`modules/services/src/main/scala/GraphService.scala:113-125`).
  - Any restore or data repair is a human decision (`docs/agents.md` section 6). Live result: not yet run.

Live result: not yet run.

## 8. Incident escalation

1. Open with `/incident <environment> <symptom summary>`. incident-responder diagnoses read-only first and opens the record under `docs/incidents/` (`.claude/commands/incident.md`, gates G1-G2).
2. Data deletion, data repair, schema changes, scale changes and Terraform apply are not part of `/incident`; each goes to the human as `BLOCKED-ON` (`incident.md`, gate G3).
3. Recovery goes through `/rollback` with a recorded human approval (`incident.md`, gate G4).
4. Any blocked agent returns `BLOCKED-ON` with evidence and the required owner (`docs/agents.md` section 1, rule 7). The escalation triggers are in `docs/agents.md` section 6.
5. Alarms and dashboards are defined in `infra/terraform/modules/observability/`. Alarm-to-action mapping: not yet written (no live alarm has fired; not yet run).

## 9. Cleanup (human only)

From `scripts/cleanup/cleanup.sh:44-59`. Read the no-backup warning (`cleanup.sh:25-35`) first.

0. Export `SCHOLARCHAIN_BACKEND_CONFIG` and `SCHOLARCHAIN_LOCAL_TFVARS`.
1. Set `cleanup_mode = true` in `environments/<env>.tfvars`, run `scripts/deploy/plan.sh`, review the plan, and apply it. This lifts deletion protection, final snapshots and the S3 Vectors deny-delete policy.
2. Commit that tfvars change.
3. Run `scripts/cleanup/cleanup.sh <env>` (LIST mode) and keep its output as the record of what will be deleted.
4. Run it with `--prepare-teardown-plan --confirm-environment <env> --confirm-account <id> --confirm-data-loss I-UNDERSTAND-ALL-DATA-IS-LOST` and review the plan file.
5. Run the printed `terraform -chdir=infra/terraform apply plans/<env>-teardown-<utc>.tfplan`.

KMS keys are scheduled for deletion with the configured waiting period. The Terraform state bucket is not managed here and is kept (`cleanup.sh:58-59`). Preserve evidence with `scripts/evidence/archive-evidence.sh` before teardown.

Live result: not yet run.
