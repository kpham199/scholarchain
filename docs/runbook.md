# ScholarChain runbook (DRAFT skeleton)

Status: DRAFT, written by documentation-engineer in early Phase 17 from the repository state of 2026-11-27 (HEAD `c14a61f` plus an uncommitted Phase 13b working tree). No step in this runbook has been run against a live AWS environment. Every live path is UNVERIFIED (`docs/agent-runs/phase-13/human-gate.md`, condition 3). The steps that depend on Phase 13b work were filled on 2026-11-28 from the committed code at HEAD `b812f18` (clean working tree) and from `docs/agent-runs/phase-13b/`. That work covers the production storage adapters, `LoaderMain`, the Voyage and Anthropic model providers, secrets injection and the DynamoDB audit table. None of those steps has run live: not yet run. The human signed the Phase 13b gate as ACCEPT WITH CONDITIONS on 2026-11-28 (`docs/agent-runs/phase-13b/human-gate.md`, lines 1-16 and 127-130); there is no separate `gate-DRAFT.md` for 13b. On 2026-11-28 (Phase 17 task 6) the command lines were checked against each script's argument parsing, and the `deploy.sh`, `smoke-test.sh`, `rollback.sh` and `run-experiment.sh` line citations were corrected; other line citations were not re-checked.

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
| Smoke test (read-only) | `scripts/smoke/smoke-test.sh` | deploy-engineer, the human | plan-verify role | `scripts/smoke/smoke-test.sh:1-53` |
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

1. Clone. The Phase 13 gate found that a default Windows clone with `core.autocrlf=true` fails `scripts/check.sh` (CC-1), and it required the README to document `git clone -c core.autocrlf=input` until a repository-wide LF rule existed (`docs/agent-runs/phase-13/human-gate.md` lines 53-55, 99-102). Commit `c14a61f` ("chore: LF line endings repo-wide") adds that rule, and `docs/agents.md` section 3 binds `.gitattributes`. The human closed CC-1 by `c14a61f` at the Phase 13b gate, with the clean-clone proof set as the fresh-clone build on Monday (`docs/agent-runs/phase-13b/human-gate.md` condition 6, line 12). That clean-clone proof is now filed for Windows: a default Git for Windows clone (`core.autocrlf=true`) of `ba29d1f` passed every gate of `scripts/check.sh`, including `sbt check` (2,183 tests succeeded, 0 failed; `docs/agent-runs/phase-17/fresh-clone-rehearsal.md`, "Result"; `docs/agent-runs/phase-17/logs/fresh-clone-check.log` lines 6511-6513). A plain clone is enough on Windows; `-c core.autocrlf=input` stays only as an optional fallback. Linux and macOS clones and the `.github/workflows/check.yml` runner: UNVERIFIED (same file, "Limits"). The caches were warm, so the first-download path was not exercised.
2. Run `bash scripts/check.sh`. Exit 0 means every gate passed. Exit 4 means PARTIAL (a gate was skipped by flag) and is not a pass (`scripts/check.sh:40-41`). Prerequisites are listed in `scripts/check.sh:43-47`.
3. Run `scripts/package.sh` on a clean tree. With `--allow-dirty` the tag is `<sha>-dirty` and the record says `deployable=false` (`scripts/package.sh:10-14`). Images (Phase 13b): `package.sh` and `deploy.sh build-push` both build the same `packaging/images.tsv` rows through `<project>/Docker/stage` (`scripts/package.sh:208-231`; `scripts/deploy/deploy.sh:17-21`, `:103-107`). `deploy.sh` rebuilds and tags its own images and never pushes `package.sh`'s local image (`scripts/package.sh:12-14`). The Phase 12 condition 11 loader-image gap (carried at `phase-13/human-gate.md` line 134) is closed in code: `packaging/images.tsv:12` defines the `loader` image (sbt project `storage`, ENTRYPOINT `/opt/docker/bin/loader --`), next to `query-api` (sbt project `services`, ENTRYPOINT `/opt/docker/bin/query-api`, `:11`). Because of the trailing `--`, every Command argument reaches `LoaderMain` unchanged; the `loader-args` step of `package.sh` checks this (`scripts/package.sh:40-43`, `:351-398`). The first real `docker build`: UNVERIFIED (`phase-13/human-gate.md` line 71; `docs/agent-runs/phase-13b/human-gate.md` signed condition 3, line 9). The loader JVM option is `-XX:MaxRAMPercentage=70` (`docs/agent-runs/phase-13b/decisions-13b.md` decisions 30 and 47). The base image is pinned by tag, not digest (review-3 F4, `open-items.md` section A4). The deploy-script `jq` checks: UNVERIFIED (`docs/agent-runs/phase-13b/human-gate.md` line 97, acknowledged under signed condition 3, line 9).
4. Archive: `scripts/evidence/archive-evidence.sh local --check-log <file> --package-record latest --out <dir outside the repository>`. Default output directories under `target/` are probably wiped by `sbt clean` (`phase-13/human-gate.md` line 48).

## 3. Deployment (`dev`)

Prerequisite: a recorded human approval naming the environment, the commit and the plan (`docs/agents.md` section 6; `.claude/commands/deploy.md`).

1. `scripts/deploy/deploy.sh dev build-push`: builds one image per ECR repository, tags it with the full HEAD SHA, skips tags that already exist (immutable repositories), and fails on CRITICAL scan findings (`deploy.sh:16-27`).
2. `scripts/deploy/deploy.sh dev publish-jobs --jar <name>=<path> ...`: uploads EMR jars to `s3://<artifacts>/jobs/<sha>/` with `sha256` and `commit` metadata, using a conditional PUT that never overwrites (`deploy.sh:28-34`).
3. `scripts/deploy/deploy.sh dev plan`: checks the images for HEAD and runs `plan.sh --image-tag <sha>`. Stops after the plan file is written (`deploy.sh:35-37`).
4. Archive the plan checksum: `scripts/evidence/archive-evidence.sh dev --plan-log <log> --plan-file <file> --plan-summary` (`phase-13/human-gate.md` line 25).
5. **Human only:** review the plan file. A plan with DESTRUCTIVE or SAFETY-REDUCING lines needs explicit sign-off (`plan.sh:11-12`). Then apply: `terraform -chdir=infra/terraform apply plans/<file>.tfplan` (`deploy.sh:10-13`).
6. `scripts/deploy/deploy.sh dev verify [--sha <sha>]`: confirms that the state records the SHA, that the `query-api` service runs that image tag and is stable, and that rolloutState is COMPLETED, then runs the smoke test (`deploy.sh:38-41`).
7. Secrets injection and readiness (Phase 13b code; live: not yet run).
   - Before any plan with `image_tag` set, the human creates the three secrets and puts their full ARNs in the human-local tfvars: `voyage_api_key_secret_arn`, `anthropic_api_key_secret_arn` and `api_token_secret_arn`. The human also sets `services_graph_run_id` from a published graph run (`infra/terraform/variables.tf:421-465`, `:573-586`; `docs/agent-runs/phase-13b/open-items.md` section A7).
   - ECS injects `VOYAGE_API_KEY`, `ANTHROPIC_API_KEY` and `SCHOLARCHAIN_API_TOKEN` into query-api, and `VOYAGE_API_KEY` only into the loader, at task start (`infra/terraform/main.tf:82-110`).
   - `/readyz` answers 200 only when all three checks pass (`modules/services/src/main/scala/Application.scala:253-259`):
     - `auth`: the API token is configured.
     - `queryEngine`: the wiring found the config, the graph run and its `neptune` load manifest, `SCHOLARCHAIN_CODE_VERSION`, the audit table and a Haiku-class Anthropic model. The generation and embedding preflights must pass (key present, budget left), and the query circuit must not be open (`Wiring.scala:70-75`, `:280-385`; `QueryService.scala:769-772`).
     - `graphStore`: a graph reader and a graph run exist, and the graph circuit is not open.
   - Selecting Bedrock for either provider keeps the service not ready (`AnthropicLlm.scala:492-503`; `modules/storage/src/main/scala/Embedders.scala:444-459`).
   - Missing pieces are logged at start-up by config path or variable name only (`Application.scala:304-308`, `:349`).
   - The Terraform check `query_api_not_ready_behind_alb`, the smoke test and `deploy.sh` now say that the production adapters exist in code and that `/readyz` has not yet run on `dev` (`infra/terraform/main.tf:358-360`; `scripts/smoke/smoke-test.sh:36-41`; `scripts/deploy/deploy.sh:48-53`). Whether `/readyz` answers 200 on `dev`: not yet run.
8. Store loading through the loader task: see step 5.3. Live result: not yet run.

Live result of this section: not yet run.

## 4. Smoke tests

`scripts/smoke/smoke-test.sh dev [--expect-sha <sha>] [--base-url https://<host>] [--cacert <pem file>] [--connect-to <host>:<port>:<target host>:<port>]` (`scripts/smoke/smoke-test.sh:11-22`). The A9 certificate pinning flags are described in 5.5, under "Certificate". The checks:

- S3 buckets reachable; DynamoDB tables ACTIVE; S3 Vectors indexes present; Neptune cluster available.
- ECS `query-api` running equals desired; with `--expect-sha`, the image tag matches.
- Only with ingress on: target health by `GET /readyz` (exact 200), and, with `--base-url`, `GET /healthz` and `GET /readyz`.
- Exit 0 when no check failed, otherwise 1 (`smoke-test.sh:47-48`).

`scripts/smoke/smoke-test.sh` sends no query and reads no data (`smoke-test.sh:24-34`, `:43-45`). The end-to-end check is `scripts/smoke/query-smoke.sh`, human-run only: `SMOKE_HUMAN_RUN=1 scripts/smoke/query-smoke.sh <env> --base-url https://<host> --question "<question>" [--auth-scheme bearer|api-key] [--cacert <absolute pem path>] [--connect-to <host>:<port>:<target host>:<port>]`, with the token in `SMOKE_API_TOKEN`. It sends one real sync query and checks the evidence citations and the audit entry (`query-smoke.sh:2-40`, checks `:55-75`). Gap: the Phase 13 gate asked for query, evidence fetch, idempotency and error-path steps (`phase-13/human-gate.md` lines 27, 46, 133); whether `query-smoke.sh` covers all of them has not been reviewed at a gate. Owner: infra-engineer.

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

5.4. Experiments: `scripts/experiment/run-experiment.sh <env> <manifest> --approved-sha256 <hex> --approval-ref docs/agent-runs/<phase>/human-gate.md [--dry-run]` (`run-experiment.sh:12-31`). The approval record needs a line `APPROVED-EXPERIMENT <manifest path> sha256=<hex> env=<env>` (lines 65-67), and its Signature section must carry exactly `Decision: ACCEPT` and no conditions line (lines 47-64; the Phase 13 condition 1 F4 tightening, `phase-13/human-gate.md` lines 38-43). The first approval in this form is `docs/agent-runs/phase-16/human-gate.md` line 6 (`phase16-er-gold`, local). Experiment D has a manifest, `load-tests/experiment-d/manifest.txt`. It is run differently, as described in 5.5.

Live result: not yet run.

5.5. Experiment D scale window (`dev`; human decisions D1-D5, 2026-11-28; live: not yet run).

- **Normal state.** `dev` keeps `query_api_max_capacity = 1` and `ingress_enabled = false` (`infra/terraform/environments/dev.tfvars:77`, `:92`). The overlay template `infra/terraform/environments/dev.experiment-d.tfvars.example` is never passed to Terraform directly. Its four keys (`query_api_max_capacity = 3`, `ingress_enabled = true`, `ingress_allowed_cidr`, `ingress_certificate_arn`) are merged into the human-local `SCHOLARCHAIN_LOCAL_TFVARS` file for the window only (overlay lines 10-13, 72-76).
- **Scaling policy while the window is open.** Target tracking on `ALBRequestCountPerTarget`, with scale-out cooldown 60 s and scale-in cooldown 120 s (`infra/terraform/modules/runtime/main.tf:398-399`, policy at `:396-403`). The target value is `query_api_requests_per_target`, default 20 requests per target per minute; that default is INFERRED and unmeasured (`infra/terraform/variables.tf:604-607`). The policy exists only while ingress is on (`modules/runtime/main.tf:370-376`). Even so, a scale-in follows roughly 15-17 minutes after the load drops, because the alarm window rather than the cooldown sets the pace (INFERRED, `modules/runtime/main.tf:383-386`).
- **Expected plan warnings in the window** (overlay lines 15-20): `query_api_not_ready_behind_alb` and `query_api_multi_replica_splits_state` (`infra/terraform/main.tf:383-388`; see the multi-replica note below).
- **The CIDR must be a /32.** With ingress on, a CIDR that is not a /32 is REJECTED: the plan fails on the `ingress_allowed_cidr` validation (decision D4; overlay lines 21-22; `infra/terraform/variables.tf:685-690`).
- **Certificate (recorded exception, human decision A9, 2026-11-28; the orchestrator relayed it, and no gate file records it yet).** The ACM certificate and the DNS name of the dev ALB stay outside Terraform. `infra/terraform` has no ACM or Route 53 resource, and the certificate reaches Terraform only as the `ingress_certificate_arn` value (`scripts/deploy/make-selfsigned-cert.sh:6-12`). With no domain, the steps are:
  1. The human runs `SELFSIGNED_CERT_HUMAN_RUN=1 scripts/deploy/make-selfsigned-cert.sh dev --out-dir <dir outside every git work tree> [--name <dns name>] [--days <1..825>]`. The default name is `scholarchain-dev.internal`. The script refuses without the flag and inside a Claude Code session. It refuses an `--out-dir` inside any git work tree. It never prints the key, and it makes no AWS call (`:14-19`, `:23-45`, `:133-151`).
  2. The human runs the printed `aws acm import-certificate ... --query CertificateArn --output text` command. This is a security change and needs human approval (`:20-21`, `:231-235`).
  3. The human keeps the ARN aside (it is not a secret) and does **not** add `ingress_certificate_arn` to the human-local tfvars before the window. The overlay adds that key itself (`dev.experiment-d.tfvars.example:76`). A second copy would be rejected as a duplicate key ("Attribute redefined", verified offline by infra-engineer), and the revert check (overlay `:49`) would fail. When the window opens (step 2 below), the ARN goes into the overlay's placeholder (`make-selfsigned-cert.sh:237-243`). The human-local tfvars file lives outside the repository, named by `SCHOLARCHAIN_LOCAL_TFVARS`. It is not a git-ignored file in the repository: `plan.sh` refuses a copy inside the working tree (`infra/terraform/environments/dev.local.tfvars.example:3-11`; `scripts/deploy/lib/common.sh:160-171`).
  4. Clients pin the certificate and reach the ALB by its DNS name: `--cacert <absolute pem path> --connect-to <name>:443:<alb dns name>:443`, with `--base-url https://<name>` for `smoke-test.sh` and `query-smoke.sh`, and `--target https://<name>` for `run-load-d.sh`. The `--connect-to` host and port must be those of the base URL or target, or curl ignores it. All three scripts refuse a `--cacert` file without a `BEGIN CERTIFICATE` line. The smoke scripts need an absolute path, and `run-load-d.sh` records the file's sha256 (`smoke-test.sh:12-22`; `query-smoke.sh:20-40`; `run-load-d.sh:92-101`).

  To rotate, rerun the script with a new `--out-dir` and re-import with `--certificate-arn <current arn>` (`make-selfsigned-cert.sh:47-49`). UNVERIFIED: Windows curl (Schannel) pinning against a real ALB, and whether the ALB accepts the imported self-signed certificate.
- **Graph for the window (human decision A8(b), 2026-11-28; the orchestrator relayed it, and no gate file records it yet).** A bounded graph is loaded from an existing local pipeline run with `scripts/reproduce/stage-local-graph-run.sh` and the commands it prints. The steps, their order, the `--stages` choice (default `neptune`; `neptune,s3vectors` needs `--approved-cost-ref`, `stage-local-graph-run.sh:18-36`) and the limits of comparing results with `expected.tsv` are in `docs/runbook-sunday.md`, "A8(b) steps". Fallback (d): if at Sunday 12:00 local time the graph is not loaded and `/readyz` is not 200, the live window is skipped and D and G5 are reported as NOT RUN. The EMR path (5.1-5.3) is approved only as a bounded parallel run, and its steps after step 0 are BLOCKED by B1-B6 (`scripts/reproduce/steps/README.md:13-22`).

**Open the window** (the human, in their own terminal, outside agent sessions; overlay lines 29-44):

1. Back up the human-local file: `cp "$SCHOLARCHAIN_LOCAL_TFVARS" "$SCHOLARCHAIN_LOCAL_TFVARS.pre-experiment-d"`
2. Append the four overlay keys (uncommented) to `"$SCHOLARCHAIN_LOCAL_TFVARS"` and replace both `<HUMAN-SUPPLIED ...>` placeholders. The certificate placeholder takes the ARN kept aside under "Certificate" above. `plan.sh` refuses a leftover `<...>` placeholder. Use your current public IPv4 address as `<ip>/32` only.
3. `scripts/deploy/plan.sh dev`. This keeps the deployed `image_tag`, so the image must already be deployed: if `image_tag` is null, no service exists and there is nothing to scale.
4. Review the FULL plan. Expect only:
   - creates for the load balancer, listener(s), listener rules, target group, the one 443 ingress rule and the tracking policy;
   - an in-place update of the query-api scalable target (`max_capacity` 1 -> 3);
   - an in-place update of the service (load balancer attachment);
   - the warnings listed above.

   Stop on any other destroy or replace.
5. `terraform -chdir=infra/terraform apply plans/<the file named in the "==> PLAN FILE" line>.tfplan`
6. Run Experiment D yourself, in your own terminal (decision D5). The load test is `load-tests/experiment-d/run-load-d.sh` (`run-load-d.sh:3-5`). Collect the window evidence with `scripts/evidence/collect-scale-window.sh` (read-only, human-run; see below).

**Close the window** (revert, right after the run; overlay lines 46-70):

1. Restore the human-local file: `cp "$SCHOLARCHAIN_LOCAL_TFVARS.pre-experiment-d" "$SCHOLARCHAIN_LOCAL_TFVARS"` (or delete the four keys from it). Then check that none of the four keys is left. This command must print nothing: `grep -En '^[[:space:]]*(query_api_max_capacity|ingress_enabled|ingress_allowed_cidr|ingress_certificate_arn)[[:space:]]*=' "$SCHOLARCHAIN_LOCAL_TFVARS"`
2. `scripts/deploy/plan.sh dev`
3. Review the FULL plan. Expect:
   - the window's resources as deletes: load balancer, listener(s), listener rules, target group, 443 ingress rule and tracking policy. `plan.sh` labels them DESTRUCTIVE. They hold no data, but they still need your explicit sign-off.
   - the scalable target `max_capacity` 3 -> 1;
   - NO warnings from `query_api_multi_replica_splits_state` or `query_api_not_ready_behind_alb`.

   Stop on any delete or replace of anything else.
4. `terraform -chdir=infra/terraform apply plans/<the file named in the "==> PLAN FILE" line>.tfplan`
5. Confirm (read-only):
   - `terraform -chdir=infra/terraform output -json ingress_dns_name` -> `null`
   - `terraform -chdir=infra/terraform output -json ingress_target_group_arns` -> `{}`
   - `aws ecs describe-services --cluster <ecs_cluster_name output> --services <query-api service name> --query 'services[0].{desired:desiredCount,running:runningCount,lb:loadBalancers}'` -> desired 1, running 1, lb `[]`
   - `aws application-autoscaling describe-scalable-targets --service-namespace ecs --query 'ScalableTargets[].{id:ResourceId,min:MinCapacity,max:MaxCapacity}'` -> min 1, max 1

   The desired count should drop to 1 when the max is lowered (INFERRED: Application Auto Scaling clamps the desired count into the new range). If it does not, stop and report it.
6. Delete the backup: `rm "$SCHOLARCHAIN_LOCAL_TFVARS.pre-experiment-d"`

**Load-test runner** (human-run; `load-tests/experiment-d/run-load-d.sh:3-19`, `:38-39`): `run-load-d.sh --target <https://alb-host[:port]> --graph-run-id <run:hex64|run-hex64> [options]`. Agents run only the offline self-test. It has two phases:

- The `query` phase measures latency on the real query path (POST `/v1/query`, sync mode) at low volume. By default it runs concurrency 1 with 6 requests and concurrency 10 with 20 requests (2 rounds), 26 queries in total. The 25 and 50 levels are dropped under the cost decision below, so no result at concurrency 25 or 50 will exist (`load-tests/experiment-d/manifest.txt:22-28`; `load-tests/README.md:107`; `run-load-d.sh:143`).
- The `scale` phase produces the scale evidence. `/healthz` is the non-LLM liveness endpoint. By default the phase runs:
  - a paced `GET /healthz` burst at 120/min for 900 s (1,800 requests);
  - then an 1,800 s idle period with a paced `/healthz` trickle of 2/min (60 requests), below the target value. The trickle is meant to keep the ALB publishing `RequestCountPerTarget` datapoints so that scale-in can be observed. That this works is INFERRED and UNVERIFIED (`manifest.txt:8-13`, `:30-34`; `load-tests/README.md:57-59`, `:160`).

**Cost decision (human, 2026-11-28).** The course cap is 25 USD, cumulative across AWS and external APIs, and the earlier 25.47 USD worst case was rejected (that rejection is recorded by the orchestrator's message of 2026-11-28; no repository file states the 25.47 figure any more). This run's INFERRED worst case therefore had to stay at or under 8 USD, and the cap was not raised to fit more levels (`manifest.txt:24-28`; `load-tests/README.md:104-107`). The INFERRED figures, with list prices from memory (`manifest.txt:54-61`; `load-tests/README.md:110-138`):

- Worst case 7.8087 USD: query 7.6951, with retries billed in full and 9 billed calls per stage, plus scale 0.1136. It holds only while the provider bills at most UTF-8 bytes / 3 input tokens, that is for ASCII English text.
- First attempts only: 1.0071 USD.
- A 27th query would raise the worst case to 8.1040 USD, so it is refused.

The run's 7.81 USD bound counts against the cumulative 25 USD cap, together with all other spend (`load-tests/README.md:138`).

The runner refuses (exit 4) any plan that exceeds one of the manifest bounds (`manifest.txt:62-66`, `:83-86`; `load-tests/README.md:15`, `:106`, `:116`; `run-load-d.sh:82-83`, `:143`, `:416`):

- the query cap, 26 requests, which is also the runner's hard maximum `HARD_MAX_TOTAL` (`max_requests: 26`). Going above it needs a reviewed script change;
- the scale cap, burst plus trickle = 1,860 requests, with a hard maximum of 3,600 (`scale_max_requests: 1860`);
- the planned run time, 3,010 s or 51 min, against `max_runtime_minutes: 60`;
- the INFERRED worst-case cost, `max_cost_usd: 7.81` (the worst case rounded up to the cent).

**Evidence collector** (human-run, read-only; `scripts/evidence/collect-scale-window.sh:6-11`, `:33-48`). The script is being changed by infra-engineer (uncommitted on 2026-11-28): its parser now also accepts `--run-end` and `--run-end-phases` (`collect-scale-window.sh:157-158`), which are not described here, and the line citations in this block may have moved. Re-check its `--help` before the window.

```
SCALE_EVIDENCE_HUMAN_RUN=1 scripts/evidence/collect-scale-window.sh <env> \
  --start <UTC, e.g. 2026-11-28T14:00:00Z> --end <UTC> --out <new directory> \
  [--cluster <name>] [--service <name>] [--target-group-arn <arn>] \
  [--load-balancer-suffix app/<name>/<id>] [--region <region>]
```

- It refuses unless `SCALE_EVIDENCE_HUMAN_RUN=1` is set, and it refuses inside a Claude Code session.
- `--out` must be a new directory outside the repository.
- After the window is closed, the target group is gone from the Terraform outputs. Then give all of `--cluster`, `--service`, `--target-group-arn` and `--region`, plus `--load-balancer-suffix`, copied from an earlier `run-record.json`.
- **Collect soon after the window.** CloudWatch keeps 1-minute metric data for 15 days, and ECS keeps only the most recent 100 service events (`collect-scale-window.sh:16-17`, `:31`).
- **The output directory is account-identifying.** The AWS account ID is never printed, but it is present in several output files (`collect-scale-window.sh:54-60`):
  - `run-record.json` (`aws_account`, `identifiers.target_group_arn`);
  - `raw/sts-get-caller-identity.json`;
  - `raw/calls.tsv` (target group ARN on the command lines);
  - the raw describe outputs (ARNs);
  - any `raw/*.stderr`.

  Handle the whole directory accordingly.

**Multi-replica limitation while max is above 1:**

- Idempotency keys, jobs and query records live in memory per replica (`modules/services/src/main/scala/Stores.scala:52`, `:138`, `:185`), and the target group sets no stickiness (`infra/terraform/modules/runtime/ingress.tf:30-59`). So `/v1/jobs/*`, `/v1/explain/*`, `/v1/evidence/*` and `Idempotency-Key` replays can fail across replicas, and a scale-in loses the stopped task's records (`infra/terraform/main.tf:386`).
- The LLM and embedding spend caps count per process, and a replaced task gets a fresh budget (`modules/core/src/main/scala/Config.scala:603-605`; `load-tests/README.md:70`).
- The query phase therefore uses sync mode only, with no `Idempotency-Key` and no follow-up request (`run-load-d.sh:35`, `:541`).
- A shared store (the DynamoDB `QuerySession` table, `infra/terraform/modules/dynamodb/main.tf:7-8`; `modules/storage/src/main/scala/Dynamo.scala:442`) is **not implemented** in services (`modules/services/src/main/scala/Application.scala:220-222`).

Live result: not yet run.

## 6. Common failures

| Symptom | Cause | Action | Source |
|---|---|---|---|
| `check.sh` fails at `scalafmtCheck` and the dataset hashes on Windows | CRLF checkout (CC-1). Since `c14a61f` a default Windows clone (`core.autocrlf=true`) passes `scripts/check.sh` | A plain clone is enough. Optional fallback if CRLF problems still appear: clone with `-c core.autocrlf=input`; see step 2.1 | `phase-13/human-gate.md` lines 89-102; `docs/agent-runs/phase-17/fresh-clone-rehearsal.md`, "Result"; `docs/agent-runs/phase-17/logs/fresh-clone-check.log` lines 6511-6513 |
| A pinned HTTPS call to the dev ALB fails on Windows | Windows curl (Schannel) with `--cacert` pinning: UNVERIFIED against a real ALB | Run the smoke and load scripts with a Git Bash curl built with OpenSSL, or from WSL | `docs/agent-runs/phase-17/needs-human.md`, follow-up item 5 |
| `terraform-init` gate fails with a fix hint | Windows `timeout.exe` ahead of coreutils on `PATH` | Put GNU or uutils `timeout` first | `scripts/check.sh:43-45` |
| A deploy subcommand refuses to start | Dirty working tree (every subcommand except `verify` refuses one) | Commit or restore your own files | `deploy.sh:60` |
| `plan.sh` refuses its input | `TF_VAR_*` or `TF_CLI_ARGS*` set, or uncommitted changes under `infra/terraform` | Unset them; use `SCHOLARCHAIN_LOCAL_TFVARS` | `plan.sh:23-28` |
| `publish-jobs` refuses a jar | Object exists with a different SHA-256 or with no `sha256` metadata | Never overwrite; investigate | `deploy.sh:31-32` |
| With ingress on, the deployment FAILS and the circuit breaker rolls back | `/readyz` answers 503: one of `auth`, `queryEngine`, `graphStore` fails | Keep ingress off (dev default, `infra/terraform/environments/dev.tfvars:77`). The production wiring exists in code, so `/readyz` can answer 200 once all three readiness checks pass (step 3.7). Whether it does on `dev`: not yet run. | `deploy.sh:43-53`; `rollback.sh:8-13` |
| Smoke test cannot run with the deployment role | It needs `s3:ListBucket` through the plan-verify role | Use the plan-verify role | `smoke-test.sh:4-7` |
| An agent's command is BLOCKED by the guard although harmless | Quote-blind splitting (false positive) | Rephrase, or use the Read, Grep or Glob tools | `docs/agents.md` section 10 |
| Stop hook keeps refusing after a passing `sbt check` | The check ran longer than about 180 s, was moved to the background, and was not recorded | Run `bash .claude/hooks/verify-tests-ran.sh run` as its own call | `CLAUDE.md`, "Definition of done"; `docs/agents.md` section 10 |
| `run-experiment.sh` exits 3 | An approval check failed (manifest drift, hash, gate file, `AWAITING HUMAN SIGNATURE`) | Fix the approval record; never edit the approved manifest | `run-experiment.sh:38-98` |
| Runtime model or embedding provider errors | Readiness: `/readyz` 503 with `queryEngine` failing. Causes: a key variable missing or empty, a spend cap reached, Bedrock selected (fails closed), or a generation model ID that is not Haiku-class. Per call: 429, 5xx (Anthropic 529 included), I/O errors and deadline timeouts are retried up to `models.maxRetries + 1` attempts, then reported Fatal. Any other non-2xx, an oversized body or a malformed response is Fatal at once. A reached cap refuses the call before any request (`generation spend cap reached`, `embedding token cap reached`). | Read the start-up `not ready:` log lines (names only, no values). Check the secret ARNs and the injected variable names (`VOYAGE_API_KEY`, `ANTHROPIC_API_KEY`). Caps are per process and restart with the process; changing a cap is a human cost decision, and a value above its core ceiling is rejected. Escalate with `/incident`. Live provider behaviour and wire formats: UNVERIFIED (no live call) | `modules/services/src/main/scala/AnthropicLlm.scala:26-35`, `:139-144`, `:330-332`, `:442-446`, `:492-503`; `modules/storage/src/main/scala/Embedders.scala:87-98`, `:444-459`, `:556-557`; `modules/core/src/main/scala/Config.scala:598-610`; `Application.scala:349` |

## 7. Rollback

- **Automatic:** the ECS deployment circuit breaker reverts to the last COMPLETED task definition when a task fails its health checks (`rollback.sh:5-13`).
- **Intentional:** after a recorded human approval (`/rollback`, `.claude/commands/rollback.md`):
  1. `scripts/deploy/rollback.sh dev plan --to <40-hex sha>`: verifies the target images exist and writes a plan with `image_tag=<target>`. Nothing is rebuilt.
  2. **Human only:** review the plan and `terraform -chdir=infra/terraform apply plans/<file>.tfplan`.
  3. `scripts/deploy/rollback.sh dev verify --to <sha>`.
  (`rollback.sh:17-32`.)
- **Infrastructure:** git revert of the Terraform change, then the normal `plan.sh` flow (`rollback.sh:21-22`).
- **Data is never rolled back by this script** (`rollback.sh:22`). Data repair is a human decision (`docs/agents.md` section 6).
- Single replica: each rollback has a short outage and drops in-memory async jobs and idempotency records (`rollback.sh:14-16`).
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
