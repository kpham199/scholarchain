# infra-engineer ad2bbbf6332af10e7

- Agent id: ad2bbbf6332af10e7
- Agent type: infra-engineer
- Task description (meta.json): Terraform audit, secrets, ingress, ALB
- Start time (first prompt, UTC): 2026-11-27T09:21:56.625Z
- Final report time (UTC): 2026-11-27T12:20:24.894Z
- Commit(s) named in prompt: HEAD 3ca528f
- Number of returned reports (SubagentHandback calls): 6
- Source: subagents/agent-ad2bbbf6332af10e7.jsonl, last SubagentHandback message

## Prompt, first 40 lines (verbatim)

> ScholarChain, repo root C:\Users\kalvi\scholarchain, HEAD 3ca528f. Human-ordered Terraform work (security items approved in principle; the human reads the plan and applies — you never apply). Edit only infra/terraform/** (your paths). Run only `terraform fmt` and `terraform validate` (and `terraform test` ONLY if the existing tests are fully offline with mock providers and need no credentials — otherwise skip and say so). Do NOT run `terraform plan` (it contacts AWS; no live AWS this session; pre-plan inputs are human-only). No AWS CLI/API calls that change anything.
> 
> Required changes:
> 1. Audit DynamoDB table: add an `audit` entry to `local.dynamo_tables` (infra/terraform/locals.tf ~31-37): hash key `auditId` (S), no sort key, TTL attribute `expiresAt`, other settings (billing, PITR, encryption) consistent with the existing tables. App side: modules/storage/src/main/scala/Audit.scala and Dynamo.scala (schema `DynamoSchemas.Audit`).
> 2. Least-privilege IAM: runtime role gets only `dynamodb:PutItem` and `dynamodb:GetItem` on that table ARN (append-only with conditional put + readback). Nothing for the loader unless the code needs it (it does not write audit).
> 3. Env var `SCHOLARCHAIN_DYNAMO_TABLE_AUDIT` next to the other table names (infra/terraform/main.tf ~49-54). TTL comes from the app default (2592000 s) unless overridden — do not add an override.
> 4. ECS secret injection: container `secrets` entries — VOYAGE_API_KEY (runtime and loader tasks), ANTHROPIC_API_KEY (runtime), SCHOLARCHAIN_API_TOKEN (runtime; Phase 12 condition 10) — from Secrets Manager ARNs supplied as variables with NO defaults (the human creates the secrets). Grant `secretsmanager:GetSecretValue` on exactly those ARNs to the ECS EXECUTION role (not the task role). Reconcile the older `llm_secret_arn` / `SCHOLARCHAIN_LLM_SECRET_NAME` design (modules/identity/main.tf ~137-153, 233-247; main.tf ~71-72): remove it if superseded, and say exactly what you removed. Note any KMS grant needed if a customer-managed key is used (aws/secretsmanager managed key needs none) — mark UNVERIFIED if you cannot confirm from docs.
> 5. Provider variables separate from Bedrock grants: env `SCHOLARCHAIN_EMBEDDING_PROVIDER` / `SCHOLARCHAIN_GENERATION_PROVIDER` (and model IDs) settable without adding Bedrock InvokeModel grants; Bedrock grants only when Bedrock is selected (currently main.tf ~69-70, identity/main.tf ~40-43). Check the exact env names against modules/core/src/main/scala/Config.scala.
> 6. Ingress: replace the list `ingress_allowed_cidrs` with a single-CIDR variable with NO default, validated as one IPv4 CIDR, required only when ingress is enabled; one security-group rule.
> 7. ALB: a higher-priority listener rule refusing `/v1/graph/*` (fixed response 404 or 403 — pick and say why) before the `/*` forward (modules/runtime/ingress.tf ~74-88). The service-side switch is service-engineer's, not yours.
> 8. Update the `query_api_not_ready_behind_alb` check block (main.tf ~313-318) only if it is now wrong; otherwise leave and say why.
> 9. EMR: do NOT enable it. Propose a minimal bounded EMR size (release label, instance types/counts, max runtime/auto-termination) and an INFERRED cost per run and per hour (label it INFERRED, state the pricing assumptions and region us-east-1, no live pricing call). Put the proposal in your report and, if it fits your paths, as commented example values in an `.example` tfvars file — not as active settings.
> 
> Also note anything outbound: the workload SG already allows 443 to 0.0.0.0/0 described as "AWS APIs"; Voyage and Anthropic calls go through it — update the description to be truthful, and state that egress to third-party APIs is a network-exposure item for the human.
> 
> Report: files changed, a summary per item, fmt/validate results (exact output tail), anything removed, open questions, and every security-relevant change listed for the human's plan review.

## Final returned message (verbatim)

<!-- BEGIN VERBATIM -->
## Step-5 service settings: graph run ID, graph-API switch and code version wired for query-api

All three settings are done. `fmt`, `validate` and the offline `terraform test` pass (76 runs, up from 68). The script key-list change was checked with a local harness; no AWS calls were made.

1. **STATUS:** COMPLETE. Plan and apply are BLOCKED-ON the human.

2. **REQUEST:** wire `SCHOLARCHAIN_SERVICES_GRAPH_RUN_ID`, `SCHOLARCHAIN_SERVICES_GRAPH_API_ENABLED` and a commit-valued `SCHOLARCHAIN_CODE_VERSION` into query-api, with validations, tests, example and script updates.

3. **FILES CHANGED** (all within my paths)
   - Terraform:
     - `C:\Users\kalvi\scholarchain\infra\terraform\variables.tf` (two new variables)
     - `C:\Users\kalvi\scholarchain\infra\terraform\main.tf` (`local.role_environment`, passed to runtime)
     - `C:\Users\kalvi\scholarchain\infra\terraform\modules\runtime\main.tf` (new `local.task_environment`, used by the container definition)
     - `C:\Users\kalvi\scholarchain\infra\terraform\modules\runtime\variables.tf` (`role_environment`)
     - `C:\Users\kalvi\scholarchain\infra\terraform\modules\runtime\outputs.tf` (`task_environment_names`, `task_environment_known`, for tests)
   - Tests: `C:\Users\kalvi\scholarchain\infra\terraform\tests\root.tftest.hcl`
   - Environment files:
     - `C:\Users\kalvi\scholarchain\infra\terraform\environments\dev.tfvars` (explicit `services_graph_api_enabled = false`; commented `services_graph_run_id`)
     - `C:\Users\kalvi\scholarchain\infra\terraform\environments\dev.local.tfvars.example`
   - Scripts:
     - `C:\Users\kalvi\scholarchain\scripts\deploy\lib\common.sh`
     - `C:\Users\kalvi\scholarchain\scripts\deploy\plan.sh` (check message only)

4. **COMMANDS RUN**
   - `terraform -chdir=infra/terraform fmt -recursive`, then `fmt -recursive -check` → 0 (checked twice).
   - `terraform -chdir=infra/terraform validate -no-color` → "Success! The configuration is valid." (twice).
   - `terraform -chdir=infra/terraform test -no-color` → 0, "Success! 76 passed, 0 failed." (twice).
   - `bash -n` on `common.sh` and `plan.sh` → 0 and 0.
   - Scratch harness `scratchpad\lt\harness.sh`: local only; results in section 7.
   - One Bash heredoc was blocked by the guard because it contained the word "apply". I rewrote it with the Edit tool and reworded the comment; I did not work around the guard.
   - No AWS calls.

5. **PLAN:** NOT RUN. In dev today `image_tag` is null, so there are no task definitions and these settings change no resource. Once something is deployed, the query-api task definition gains `SCHOLARCHAIN_SERVICES_GRAPH_RUN_ID`, which creates a new revision.

6. **SECURITY AND COST:** none new.
   - The graph API stays off. It is refused in dev, and also refused whenever ingress is on.
   - No cost change.

7. **TESTS / VALIDATION**
   - **`services_graph_run_id`:**
     - Validated as `^run[:-][0-9a-f]{64}$`, and required only when `image_tag` is set.
     - It defaults to null, the same pattern as the secret ARNs. A variable with no default at all would be required for every plan, including `cleanup.sh`, which conflicts with "required only when deploying".
     - It goes only to the runtime role (query-api); the loader does not receive it.
     - It is not account-specific, so it may be committed in `dev.tfvars` or set locally.
   - **`services_graph_api_enabled`:**
     - A bool, default false, non-nullable.
     - The env var is set only when the value is true.
     - Refused when `environment == "dev"` (Phase 11b condition 1) and refused whenever `ingress_enabled` is true. `dev.tfvars` also states `false` explicitly.
     - Since dev is the only approved environment, the env var can never actually be set today.
   - **`SCHOLARCHAIN_CODE_VERSION`:** no code change. `image_tag` is already validated as a full 40-character lowercase commit SHA, which satisfies `[0-9a-f]{7,40}`, and the images are tagged with the commit they were built from. A separate `code_version` variable would only add a way for the two to drift apart. A test now pins this.
   - **New tests (8 runs):**
     - `graph_run_id_not_needed_without_image_tag`
     - `deploy_without_graph_run_id_rejected`
     - `graph_run_id_short_hex_rejected`
     - `graph_run_id_uppercase_hex_rejected`
     - `graph_run_id_colon_form_accepted`
     - `graph_api_enabled_refused_in_dev`
     - `graph_api_enabled_refused_with_ingress`
     - `query_api_graph_settings_and_code_version`: query-api gets the run ID and no switch env; the loader gets neither; the code version matches `[0-9a-f]{7,40}` in both containers and equals `image_tag`.
   - Because dev is the only environment, the "not with ingress" rule cannot be tested on its own; in that run both validations fail. The test file says so.
   - **Scripts:** `common.sh` has a new `SC_DEPLOY_EITHER_KEYS="services_graph_run_id"`, checked only in deploy mode and accepted from either file. The value must match the same pattern (new `sc_tfvars_graph_run`).
   - Harness results:
     - with the key absent, null, `run-abc` or uppercase hex: plain mode OK, deploy mode FAIL naming `services_graph_run_id`;
     - with `run-<64 hex>` or `run:<64 hex>`: both modes OK.

8. **ROUTED OUT / BLOCKED-ON**
   - Plan and apply: the human.
   - The real graph run ID to serve: the human, from the published graph run (spark-engineer and storage-engineer outputs).
   - Lifting the dev or ingress refusal of the graph API: a human decision.

9. **RISKS AND FOLLOW-UPS**
   - The served graph run is a deploy-time setting. Switching to a new graph run creates a new task-definition revision through plan and apply; it is not a runtime toggle.
   - **Not verified:** that `ServiceSettings` accepts both the `run:` and the `run-` form. This relies on the coordinator's description and was not checked against the services code.
<!-- END VERBATIM -->

## Earlier rounds in the same agent (verbatim, chronological)

### Returned report, 2026-11-27T09:36:16.595Z (verbatim)

<!-- BEGIN VERBATIM -->
## Phase 13b infra report: audit table, scoped IAM, ECS secret injection, provider-gated Bedrock, single-CIDR ingress, ALB graph refusal

All nine items are done in `infra/terraform/**`. `fmt`, `validate` and the offline `terraform test` all pass (52 runs). `terraform plan` was not run, as ordered, so no plan file exists and the human has nothing to apply yet.

1. **STATUS:** COMPLETE. Plan and apply are BLOCKED-ON the human.

2. **REQUEST:** Phase 13b Terraform changes, items 1–9 plus a truthful outbound-egress description. Only fmt, validate and the offline test were to be run.

3. **FILES CHANGED** (all under `C:\Users\kalvi\scholarchain\infra\terraform\`)
   - Root: `locals.tf`, `main.tf`, `variables.tf`, `outputs.tf`
   - Environments: `environments\dev.tfvars`, `environments\dev.local.tfvars.example`, and new `environments\emr-proposal.tfvars.example`
   - dynamodb: `modules\dynamodb\main.tf`, `modules\dynamodb\outputs.tf`
   - identity: `modules\identity\main.tf`, `modules\identity\variables.tf`, `modules\identity\outputs.tf`
   - network: `modules\network\security_groups.tf`, `modules\network\variables.tf`
   - observability: `modules\observability\dashboard.tf` (comment only)
   - runtime: `modules\runtime\ingress.tf`, `modules\runtime\main.tf`, `modules\runtime\outputs.tf`, `modules\runtime\variables.tf`
   - Tests: `tests\root.tftest.hcl`, `tests\identity_operators.tftest.hcl`
   - Running `init` also created the git-ignored `.terraform/` directory. The lock file was opened read-only and did not change.
   - The working tree also has changes I did not make: `CLAUDE.md`, `docs/agents.md`, `README.md`, `modules/rag/**`, and the untracked `docs/*.md` files. They belong to other owners and I did not touch them.

4. **COMMANDS RUN**
   - `terraform -chdir=infra/terraform fmt -recursive -check -diff` → exit 3 (one alignment diff in `modules/runtime/main.tf`)
   - `terraform -chdir=infra/terraform fmt -recursive` → exit 0. I ran it twice; the final `fmt -recursive -check` → exit 0.
   - `terraform -chdir=infra/terraform init -backend=false -input=false -lockfile=readonly` → exit 0. Needed for validate; it fetches the provider from the public registry only, with no backend and no AWS calls.
   - `terraform -chdir=infra/terraform validate -no-color` → exit 0, run twice
   - `terraform -chdir=infra/terraform test -no-color` → runs 1–4 exited 1 while I fixed my own new assertions and two existing dashboard counts (6 tables × 4 metrics = 24, was 20). Final run → exit 0.
   - No AWS CLI or API calls were made. I only read docs through aws-docs. One Bash call was blocked by the guard because an inline script contained the word "import"; I switched to the Edit tool and did not work around the guard.

5. **PLAN:** NOT RUN, because it contacts AWS and the pre-plan inputs are for the human to supply. Expected effect, INFERRED from the code and not from a plan:
   - **Adds:**
     - `module.dynamodb.aws_dynamodb_table.this["audit"]`
     - `module.observability.aws_cloudwatch_metric_alarm.dynamodb_throttles["audit"]`
   - **In-place updates:**
     - `module.identity.aws_iam_role_policy.ecs_execution` (new secrets statement)
     - `module.identity.aws_iam_role_policy.runtime` (adds AuditAppend, removes nothing that existed in dev, because `llm_secret_arn` was null there)
     - the dashboard body
     - the description on the two `workload_https` egress rules. I believe the description updates in place; confirm in the plan.
   - **Only when the relevant setting is on:**
     - With `image_tag` set, task definitions get new revisions (they gain `secrets`).
     - With `ingress_enabled`, `aws_lb_listener_rule.deny_graph[0]` is added.
   - **Destroys and replaces:** none expected. `alb_https` moves from `for_each` to `count`, but dev has ingress off, so there are no instances to move. If ingress was ever on in an applied state, the plan will show one destroy and one create for that rule. **Flag it if seen.**
   - **The plan fails until three secret ARNs are set** (see item 4 below).

### Per-item summary
1. **Audit table:** I added `audit` to `local.dynamo_tables` with name `scholarchain-dev-Audit`, hash key `auditId` (S), no sort key, and TTL on `expiresAt`. Like the other tables it is on-demand with deletion protection unless `cleanup_mode`, and is encrypted with the same data key. PITR is **on**: audit entries are evidence, not disposable state like QuerySession. A test asserts the keys, TTL, PITR and billing mode.

2. **Runtime IAM:** a new `AuditAppend` statement grants only `dynamodb:PutItem` and `dynamodb:GetItem` on the Audit table ARN. The loader gets nothing.

3. **Env var:** `SCHOLARCHAIN_DYNAMO_TABLE_AUDIT` is set. `SCHOLARCHAIN_DYNAMO_TTL_AUDIT_SECONDS` is deliberately not set, so the app default of 2592000 s applies; a test asserts it is absent.

4. **Secrets:**
   - Three new required variables with no default and `nullable = false`: `voyage_api_key_secret_arn`, `anthropic_api_key_secret_arn`, `api_token_secret_arn`. They are validated as **full** Secrets Manager ARNs ending in a 6-character suffix.
   - Container `secrets` entries:
     - query-api: `VOYAGE_API_KEY`, `ANTHROPIC_API_KEY`, `SCHOLARCHAIN_API_TOKEN`
     - loader: `VOYAGE_API_KEY` only
   - The **execution role** gets `secretsmanager:GetSecretValue` on exactly those ARNs (statement `InjectContainerSecrets`). The task roles get no secrets access.
   - **Removed:** the root variable `llm_secret_arn` and its validation; identity variable `llm_secret_arn`; the runtime-role `LlmSecret` GetSecretValue statement and its comment; env `SCHOLARCHAIN_LLM_SECRET_NAME`; the `llm_secret_arn` lines in `dev.local.tfvars.example`; and the "LLM secret by ARN" wording in `main.tf` and `outputs.tf`.
   - **Why it was superseded:** no code outside `modules/core` reads `secrets.llmSecretName` (I checked with grep). The core key is still in `Config.scala` and is optional; removing it is domain-engineer's decision.
   - **KMS:** none is needed if the secrets use `aws/secretsmanager`. This is VERIFIED from the ECS docs (`AmazonECS/latest/developerguide/task_execution_IAM_role.html`): kms:Decrypt is "required only if your secret uses a custom KMS key and not the default key". With a customer-managed key, the execution role would need `kms:Decrypt` on that key ARN (a security change, not added).

5. **Providers:**
   - New variables `embedding_provider` (voyage|bedrock) and `generation_provider` (anthropic|bedrock), default null. When null, nothing is set and the app defaults (voyage and anthropic) apply.
   - Env names are confirmed in `Config.scala`: `SCHOLARCHAIN_EMBEDDING_PROVIDER`, `SCHOLARCHAIN_GENERATION_PROVIDER`, `SCHOLARCHAIN_EMBEDDING_MODEL_ID`, `SCHOLARCHAIN_GENERATION_MODEL_ID`.
   - Bedrock model and inference-profile grants now exist only when that provider is `bedrock`; the loader's grants need `embedding_provider = bedrock`. Before, setting a model ID alone created a Bedrock grant.
   - Choosing `bedrock` requires the matching model ID (validated). Tests cover all three gating cases.

6. **Ingress:**
   - `ingress_allowed_cidrs` (list) is replaced by `ingress_allowed_cidr` (string) with **no default**.
   - A variable with no default is always required, so `dev.tfvars` states `ingress_allowed_cidr = null` explicitly.
   - Validations:
     - it must be one IPv4 CIDR in network form;
     - `0.0.0.0/0` and any /0 are refused;
     - it must be non-null when `ingress_enabled`.
   - It feeds one security-group rule (`count`). Tests reject null-with-ingress, /0, a comma list, host bits set, and IPv6.
   - The certificate validation no longer mentions CIDRs.

7. **ALB:**
   - `aws_lb_listener_rule.deny_graph` sits at priority 10, before the forward rules at 100+, and a precondition enforces that order.
   - It matches `/v1/graph` and `/v1/graph/*` and returns a fixed **404** with body "not found".
   - **Why 404 rather than 403:** it matches the listener's default answer for unrouted paths, so it does not reveal that the route exists. A 403 suggests that a different token would work.
   - The service is ordered after this rule (`depends_on`).
   - ALB docs (`rule-condition-types.html`) VERIFY that path patterns are case-sensitive and are evaluated after "URI normalization". So `/V1/graph/...` is forwarded. What that normalization covers (percent-encoding, `//`) is UNVERIFIED.
   - This rule is defense in depth. The service-side switch (service-engineer) remains the primary control.

8. **Check block:** left unchanged because it is still correct. At HEAD, `ServiceMain` starts the engine unconfigured, so `/readyz` still returns 503 (`Application.scala` around lines 254–259, `QueryService.unconfigured`).

9. **EMR:** not enabled; the proposal is in `environments\emr-proposal.tfvars.example`, all commented out and read by no script.
   - **Size:** primary 1× m5.xlarge, core 2× m5.xlarge on-demand, no Spot, `emr_max_capacity = 2` (no scale-out).
   - **Time limits:** `pipeline_timeout_seconds = 7200` (2 h), `emr_idle_timeout_seconds = 900` (15 min).
   - **INFERRED cost, us-east-1 list prices from memory:**
     - per node: m5.xlarge $0.192/h + EMR uplift $0.048/h + about $0.007/h EBS
     - per hour (3 nodes): about **$0.74/h**
     - per run, worst case (2 h + 15 min idle + 1 h Fargate loader): about **$1.70**
     - per run, typical sample run (about 45 min): about **$0.60**
     - NAT, Neptune, DynamoDB and S3 are excluded. dev deploys to us-east-2; I assumed its prices equal us-east-1.
   - **Release label blocker:**
     - All EMR 7.x releases ship Scala 2.12 / Spark 3.5. The jobs are built for Spark 4.1.4 / Scala 2.13.
     - The docs list `emr-spark-8.1.0` (Spark 4.1.1, Scala 2.13.17, LTS), but:
       - (a) our label validation accepts only `^emr-X.Y.Z$`;
       - (b) that release page lists no "Hadoop" application, while the pipeline requests Hadoop+Spark and runs MapReduce steps (UNVERIFIED);
       - (c) the cluster has Spark 4.1.1 while the jars are compiled against 4.1.4.

**Egress:** the `workload_https` description now reads "HTTPS via NAT or endpoints: AWS APIs and third-party model APIs (Voyage AI, Anthropic)", with a comment explaining that security groups cannot filter by hostname.

6. **SECURITY AND COST** (each needs human approval)
   - IAM, execution role: GetSecretValue on the 3 secret ARNs. The role is shared by query-api and loader, so the loader's execution role can technically fetch the Anthropic key and the API token, although its container never receives them. Separate execution roles per task would be stricter (option for the human).
   - IAM, runtime role: added PutItem and GetItem on Audit; removed the LlmSecret grant; Bedrock grants now depend on the selected provider.
   - KMS: no change. The secrets must use `aws/secretsmanager`.
   - **Network exposure:** 443 egress to 0.0.0.0/0 now knowingly carries traffic to third-party APIs (Voyage, Anthropic) with API keys. Only the app's hostname allowlist restricts it. Domain filtering would need a proxy or Network Firewall, which is not built.
   - Ingress narrowed to a single CIDR and /0 forbidden; ALB `/v1/graph` refusal added.
   - Cost:
     - Audit table on-demand plus PITR: small (INFERRED, under $1/month at dev volume).
     - One more alarm: about $0.20/month (INFERRED).
     - EMR is a proposal only (figures above).

7. **TESTS / VALIDATION**
   - `fmt -check`: exit 0.
   - `validate`: "Success! The configuration is valid." (exit 0).
   - `terraform test` is fully offline (mock providers, no credentials): "Success! 52 passed, 0 failed." (exit 0). That includes 23 new runs covering the CIDR rules, secret ARN validation, provider gating, the audit env and schema, per-task secrets, the execution-role ARNs, and the graph rule's priority, paths and 404.
   - `sbt check`: not run. No file covered by sbt changed, and other agents' uncommitted `modules/rag` Scala changes are in the tree.

8. **ROUTED OUT / BLOCKED-ON**
   - `terraform plan` and apply: BLOCKED-ON the human.
   - Before planning, the human must create the 3 secrets (plaintext, `aws/secretsmanager`) and put their full ARNs in `dev.local.tfvars`.
   - The `/v1/graph` switch inside the service is service-engineer's.
   - Removing `secrets.llmSecretName` from core config is domain-engineer's call.

9. **RISKS AND FOLLOW-UPS**
   - The secret ARNs are required with no default, so **every** plan fails until they are set. That includes `plan.sh`, `deploy.sh plan`, `rollback.sh plan` and `cleanup.sh`, even with `image_tag` null or a bedrock provider. If you want them conditional, that is a human decision.
   - `scripts/deploy/lib/common.sh` should add the three ARN keys to `SC_LOCAL_ONLY_KEYS` and `ingress_allowed_cidr` to `SC_REQUIRED_KEYS`, for earlier and clearer errors. That file is in my paths, but this round limited me to `infra/terraform/**`; route it back to me if wanted. Without it, Terraform itself still fails on the missing variables.
   - A rotated secret reaches a running container only after a new deployment or task (ECS docs).
   - The secrets must be plaintext strings. A JSON secret would inject the whole JSON as the env value.
   - `/V1/graph` and encoded-path variants get past the ALB rule (case-sensitive match, normalization UNVERIFIED). This relies on the service switch.
   - Enabling EMR is blocked by the release-label and Hadoop-application questions above, which involve infra-engineer, build-engineer and spark-engineer.
   - The terraform and github MCP servers failed to connect this session. I did not need them; docs came from aws-docs.
   - The AWS API MCP server is being deprecated; see the migration guide: https://github.com/awslabs/mcp/blob/main/src/aws-api-mcp-server/MIGRATION.md
<!-- END VERBATIM -->

### Follow-up message to agent, 2026-11-27T09:36:50.796Z (verbatim)

<!-- BEGIN VERBATIM -->
The coordinator sent a message while you were working:
Follow-up round (same rules: your paths only; fmt/validate/offline terraform test only; no plan, no AWS calls). The orchestrator decided:

A. Secret ARN variables: make the three secret ARNs required ONLY when the services/loader are actually deployed (i.e. when image_tag is set / local.deploy is true), validated as full ARNs when set, and refused (precondition/validation) if deploy is on and any is null. cleanup.sh, rollback.sh plan, and plan.sh with image_tag null must not need them. Tests for both cases.
B. scripts/deploy/lib/common.sh: add the three ARN keys to SC_LOCAL_ONLY_KEYS and ingress_allowed_cidr to SC_REQUIRED_KEYS (or to whatever key list fits the new conditional rule). Run the script's existing self-tests/shellcheck if present.
C. Loader arguments in the pipeline: the Step Functions loader step passes only SCHOLARCHAIN_RUN_ID, but LoaderMain needs `(--graph-run run-<64 hex> | --manifest-prefix <relative key prefix>/) --stages neptune,dynamodb,s3vectors [--neptune-confirm-polls n] [--neptune-poll-interval-ms ms]` (modules/storage/src/main/scala/LoaderMain.scala:41-95). Make the state machine pass the container command/args (ContainerOverrides Command) built from the execution input, with --stages from input (default: the stages the pipeline needs; note the DynamoDB stage currently refuses — "no DynamoDB manifest loader", LoaderMain.scala ~141 — so do not default to it), and exactly one of --graph-run / --manifest-prefix. Keep values from execution input passed as separate args (no shell interpolation). Also update scripts/reproduce/run-bounded-pipeline.sh `--run-loader` if it builds the loader input. Tests for the generated ASL if your test harness covers it.

Do NOT change deploy.sh's packaging path yet (build-engineer is about to define the image layout; I will send that separately). Report files changed, test results, and anything that needs the human.

Address this before completing your current task.
<!-- END VERBATIM -->

### Returned report, 2026-11-27T09:44:33.089Z (verbatim)

<!-- BEGIN VERBATIM -->
## Follow-up round A/B/C: secrets only needed when deploying, script key lists, loader arguments in the pipeline

A, B and C are done. `fmt`, `validate` and the offline `terraform test` all pass: 58 runs, up from 52. `jq` is not installed on this machine, so the script's new loader-JSON builder has never been run. No plan was run, so there is nothing to apply yet.

1. **STATUS:** COMPLETE. Plan and apply are BLOCKED-ON the human.

2. **REQUEST:**
   - A: the three secret ARNs are required only when something is deployed.
   - B: the `common.sh` key lists match that rule.
   - C: the pipeline passes LoaderMain's real arguments, and `run-bounded-pipeline.sh --run-loader` builds them.

3. **FILES CHANGED** (this round; all within my paths)
   - Terraform:
     - `C:\Users\kalvi\scholarchain\infra\terraform\variables.tf`
     - `C:\Users\kalvi\scholarchain\infra\terraform\main.tf`
     - `C:\Users\kalvi\scholarchain\infra\terraform\modules\identity\main.tf`
     - `C:\Users\kalvi\scholarchain\infra\terraform\modules\identity\variables.tf`
     - `C:\Users\kalvi\scholarchain\infra\terraform\modules\runtime\main.tf`
     - `C:\Users\kalvi\scholarchain\infra\terraform\modules\pipeline\main.tf`
   - Environment files:
     - `C:\Users\kalvi\scholarchain\infra\terraform\environments\dev.tfvars` (comment only)
     - `C:\Users\kalvi\scholarchain\infra\terraform\environments\dev.local.tfvars.example`
   - Tests:
     - `C:\Users\kalvi\scholarchain\infra\terraform\tests\root.tftest.hcl`
     - `C:\Users\kalvi\scholarchain\infra\terraform\tests\pipeline.tftest.hcl`
   - Scripts:
     - `C:\Users\kalvi\scholarchain\scripts\deploy\lib\common.sh`
     - `C:\Users\kalvi\scholarchain\scripts\deploy\plan.sh`
     - `C:\Users\kalvi\scholarchain\scripts\reproduce\run-bounded-pipeline.sh`
   - `deploy.sh` and `rollback.sh` are unchanged. Both plan through `plan.sh --image-tag`, so the new check covers them.
   - Earlier-round changes are still in the working tree, uncommitted. That includes the new `infra/terraform/environments/emr-proposal.tfvars.example`.

4. **COMMANDS RUN**
   - `terraform -chdir=infra/terraform fmt -recursive` (3 times) → exit 0. The final `fmt -recursive -check` → exit 0.
   - `terraform -chdir=infra/terraform validate -no-color` (3 times) → exit 0, "Success! The configuration is valid."
   - `terraform -chdir=infra/terraform test -no-color`:
     - first run → exit 0, "57 passed, 0 failed";
     - second run → exit 1, "Module not installed" (the new pipeline test needed a re-init);
     - final run → exit 0, "Success! 58 passed, 0 failed."
   - `terraform -chdir=infra/terraform init -backend=false -input=false -lockfile=readonly -no-color` → exit 0. It only installs local modules; no backend and no AWS.
   - `bash -n` on `run-bounded-pipeline.sh`, `common.sh` and `plan.sh` → 0, 0, 0.
   - A scratch harness for the local key-list checks (`scratchpad\lt\harness.sh`, no AWS, no Terraform):
     - the first run reported missing keys because the harness file lacked the other required keys;
     - the second run behaved as intended (see section 7);
     - its loader-JSON part exited 127 with `jq: command not found`.
   - A first harness attempt was refused by the guard, which needs a literal script path. I re-ran it with a literal path; I did not work around the guard.
   - No AWS calls. `shellcheck` and `bats` are not installed, and the scripts have no existing self-tests.

5. **PLAN:** NOT RUN, as ordered. Expected effects, INFERRED from the code:
   - With `image_tag` null (dev today), the execution-role policy has **no** secretsmanager statement.
   - The state machine definition changes only when `emr_enabled` is on, and dev has it off.
   - No destroys are expected.

6. **SECURITY AND COST** (for human approval)
   - The execution role gets `GetSecretValue` on exactly the three ARNs, and only while `image_tag` is set.
   - The loader task now receives arguments taken from the execution input. The `pipeline-operator` role can start executions, so anyone holding it chooses the source (`graphRun` or `manifestPrefix`), the stages and the poll bounds. All of these are allow-listed and bounded in ValidateInput, which still runs before any cluster.
   - No cost change.

7. **TESTS / VALIDATION**
   - **A (secrets only when deploying):**
     - `variables.tf`: the three ARNs now default to null. Each is validated as a full ARN when set, and a second validation refuses null while `image_tag` is set.
     - `main.tf`: `container_secrets` is empty while `image_tag` is null.
     - `identity/main.tf`: the execution-role statement only appears when there are ARNs, and the old "must not be empty" validation is gone.
     - `runtime/main.tf`: a precondition on the task definition refuses a secret with no ARN.
     - New tests:
       - `secret_arns_not_needed_without_image_tag` (all three null, plan succeeds)
       - `deploy_without_{voyage,anthropic,api_token}_secret_rejected`
       - `no_secret_grant_or_injection_without_image_tag`
     - The existing secret tests still pass.
   - **B (script key lists), `common.sh`:**
     - `SC_LOCAL_ONLY_KEYS` gains the three ARN keys. They are refused in the committed tfvars but no longer required everywhere.
     - New `SC_LOCAL_REQUIRED_KEYS="allowed_account_ids"`.
     - New `SC_DEPLOY_KEYS` holds the three ARN keys and is checked only by `sc_local_tfvars <env> deploy`. Any other mode is refused.
     - `SC_REQUIRED_KEYS` gains `ingress_allowed_cidr`. The committed `dev.tfvars` already sets it to null.
     - `plan.sh` calls deploy mode once the image tag is known, whether passed in or kept from state. So deploy and rollback plans need the ARNs, while `cleanup.sh` and a plan without an image tag do not.
     - The harness confirmed it:
       - plain mode passes without the ARNs;
       - deploy mode fails listing exactly the three ARN keys;
       - a bogus mode is refused;
       - with the ARNs, both modes pass.
     - The secret placeholders in `dev.local.tfvars.example` are now commented out, because uncommented `<...>` placeholders are refused by the scripts.
   - **C (loader arguments), `pipeline/main.tf`:**
     - ValidateInput now also requires, when `loader.run` is true:
       - exactly one of `graphRun` (`^run-[0-9a-f]{64}$`) or `manifestPrefix` (LoaderMain's pattern; no `..`, no `//`);
       - optional `stages`: 1 to 2 distinct values from {neptune, s3vectors};
       - optional integer `neptuneConfirmPolls` (1..1000) and `neptunePollIntervalMs` (1..600000). These bounds are LoaderMain's.
     - LoadStores is now a JSONata state. Its container `Command` is built as separate array elements: `--graph-run X` or `--manifest-prefix X`, then `--stages a,b` (default `neptune,s3vectors`), then the optional poll flags. `SCHOLARCHAIN_RUN_ID` is still set.
     - **dynamodb is neither the default nor accepted.** LoaderMain refuses that stage, so accepting it would only fail after the cluster had already run.
     - Tests: one existing assertion was rewritten for the JSONata form, and a new run, `loader_command_built_from_validated_input`, checks the command pieces, the default stages, the environment variable, the validation clauses, and that dynamodb is absent.
     - **The JSONata is not executed by these tests**, only checked as text. Step Functions behaviour is UNVERIFIED until the human runs the read-only `aws stepfunctions validate-state-machine-definition`.
   - **C (script), `run-bounded-pipeline.sh`:**
     - New flags: `--loader-graph-run`, `--loader-manifest-prefix` (`{{RUN_ID}}` is replaced by this run's ID), `--loader-stages`, `--loader-neptune-confirm-polls`, `--loader-neptune-poll-interval-ms`.
     - The script checks them locally first. Loader flags without `--run-loader` are refused.
     - The loader object is built with `jq --arg` only, never by pasting text into JSON.
     - Not run: it needs AWS and git-clean preconditions, and `jq` is missing locally.
   - `sbt check` was not run: no file covered by it changed.

8. **ROUTED OUT / BLOCKED-ON**
   - Plan and apply: the human.
   - Changing `deploy.sh`'s packaging path: on hold, as instructed.
   - Filling in the `--run-loader` placeholders in `docs/runbook.md`: documentation-engineer.

9. **RISKS AND FOLLOW-UPS**
   - **Image entrypoint (UNVERIFIED, build-engineer):** overriding `Command` replaces the image's CMD. This only works if the loader image's ENTRYPOINT starts LoaderMain and passes its arguments through. If the native-packager start script is the entrypoint, I believe it passes `--...` flags through, but that is UNVERIFIED.
   - **Graph run ID (owners spark-engineer and storage-engineer):** a `graphRun` ID has to be known before the execution starts. If the Spark steps produce it during the run, the operator should use `--loader-manifest-prefix` with `{{RUN_ID}}`, and the owners need to confirm the prefix layout.
   - The DynamoDB stage stays unavailable until storage-engineer adds a manifest loader; then add it to `loader_allowed_stages`.
   - The ARN validation is in Terraform. The script-side deploy check only confirms the keys are present.
   - The EMR proposal from the previous report is unchanged.
<!-- END VERBATIM -->

### Follow-up message to agent, 2026-11-27T09:56:21.237Z (verbatim)

<!-- BEGIN VERBATIM -->
The coordinator sent a message while you were working:
build-engineer defined the image layout. Update scripts/deploy/deploy.sh build-push (your path) accordingly; same rules (no AWS calls, no push, no plan). Layout: images are generated by sbt-native-packager; no packaging/docker/<image>/Dockerfile. Machine-readable table: packaging/images.tsv (columns image, sbt_project, context_dir, entrypoint; '#' lines are comments). Rows: query-api / services / modules/services/target/docker/stage ; loader / storage / modules/storage/target/docker/stage. Stage both with `sbt -batch -no-colors dockerStage` (or per project `<project>/Docker/stage`), then `docker build -t <repo url>:<sha> --label ... <context dir>` per image (no -f, context = staged dir). Base eclipse-temurin:17.0.21_9-jre. scripts/evidence/archive-evidence.sh still works (image-context.sha256 lines now prefixed <image>/) — confirm. Keep the existing safety checks (clean tree, commit tag, ECR repo per image). Validate with `bash -n` and any dry-run mode the script has. Report files changed and what was verified.

Address this before completing your current task.
<!-- END VERBATIM -->

### Returned report, 2026-11-27T09:59:36.973Z (verbatim)

<!-- BEGIN VERBATIM -->
## Image-layout round: `deploy.sh build-push` now builds from `packaging/images.tsv`

`build-push` now builds every image from build-engineer's table using sbt-native-packager staging. All the existing safety checks are kept. It has not been run end to end, because that needs AWS, a Docker daemon and an sbt staging run. What I could check locally is in section 7.

1. **STATUS:** COMPLETE. Running `build-push` is BLOCKED-ON deploy-engineer, after a recorded human approval.

2. **REQUEST:** update `scripts/deploy/deploy.sh build-push` for the new image layout and confirm `archive-evidence.sh` still works.

3. **FILES CHANGED**
   - `C:\Users\kalvi\scholarchain\scripts\deploy\deploy.sh`: the header usage and requirements lines, a new `read_images_tsv` function, and a rewritten `cmd_build_push`.
   - `C:\Users\kalvi\scholarchain\infra\terraform\modules\pipeline\main.tf`: comment only. The loader entrypoint was marked UNVERIFIED; it now points to the entrypoint declared in `images.tsv`.
   - `scripts/package.sh` also shows as modified in the working tree. It is build-engineer's file and I did not touch it. The rest of the tree still has my earlier rounds' changes, uncommitted.

4. **COMMANDS RUN**
   - `bash -n scripts/deploy/deploy.sh` → 0, run twice.
   - A scratch harness (`scratchpad\lt\tsv-harness.sh`) holding a verbatim copy of `read_images_tsv`. A `diff` against `deploy.sh` printed "copy identical". The harness exited 1 because its last case is a table that is supposed to be refused; every result was the intended one. A first attempt that sourced the function from a generated file was blocked by the guard; I switched to the copy-and-diff approach rather than working around it.
   - `terraform -chdir=infra/terraform fmt -recursive -check` → 0.
   - `terraform -chdir=infra/terraform validate -no-color` → "Success! The configuration is valid."
   - `terraform -chdir=infra/terraform test -no-color` → 0, "Success! 58 passed, 0 failed."
   - No AWS, docker or sbt commands were run, and nothing was pushed. `deploy.sh` has no dry-run mode, so there was none to run.

5. **PLAN:** NOT RUN. This round has no Terraform resource changes, only a comment.

6. **SECURITY AND COST:** none new. Build-push uses the same deployment role and the same ECR calls as before.

7. **TESTS / VALIDATION**
   - **What build-push now does:**
     1. Requires a clean tree, docker, sbt and sha256sum.
     2. Reads `packaging/images.tsv` with the same rules as `scripts/package.sh`. It also requires `context_dir` to sit under a `target/` directory, so the build context can only be a build output.
     3. Requires the table's image names to equal exactly the ECR repository keys in state, so every image has a repository and every repository has an image.
     4. Skips any image whose SHA tag already exists (the repositories are immutable).
     5. For the rest, runs one `sbt -batch -no-colors <project>/Docker/stage ...` and then checks the tree is still clean.
     6. Logs into ECR only if something needs building.
     7. For each image, requires `<context_dir>/Dockerfile`, prints the context SHA-256 in the same listing as `package.sh`'s `image-context.sha256` (paths prefixed `<image>/`), then runs `docker build --pull --label revision/source/title -t <url>:<sha> <context_dir>`. There is no `-f` and no repository-root context.
     8. Refuses to push if the built image's entrypoint (`docker image inspect`) differs from the table's `entrypoint` column.
     9. Pushes, then keeps the existing scan-on-push wait and the CRITICAL-findings check for every image.
   - **What the harness showed, run against the real `packaging/images.tsv`:**
     - Rows: `query-api | services | modules/services/target/docker/stage | /opt/docker/bin/query-api` and `loader | storage | modules/storage/target/docker/stage | /opt/docker/bin/loader --`.
     - The stage tasks come out as `services/Docker/stage storage/Docker/stage`.
     - The image set matches Terraform's `image_names` (`loader`, `query-api`).
     - The loader entrypoint string matches the joined form that `docker inspect` produces.
     - Five malformed tables were each refused with a specific message: a `..` path, a context outside `target/`, a missing column, an upper-case image name, and an extra column.
   - **`archive-evidence.sh`:** confirmed it still works. It only checks that `package-record.json`, `SHA256SUMS` and `image-context.sha256` exist, then copies each as-is apart from e-mail redaction (`need_file` around line 294, `copy_item` around line 366). It never parses the lines, so the `<image>/` prefix does not affect it. The script was not run.

8. **ROUTED OUT / BLOCKED-ON**
   - Running build-push: deploy-engineer, after a recorded human approval naming the environment and commit.
   - Plan and apply: the human.

9. **RISKS AND FOLLOW-UPS**
   - **Stale stage files (INFERRED):** I believe `Docker/stage` recreates the stage directory each time, so no leftover file from an earlier stage gets into an image. The printed context SHA-256 lets anyone compare what was built against `package.sh`'s record. If build-engineer knows otherwise, the script should clear `context_dir` first.
   - **sbt always required:** `sbt` is now required even when every image already exists and nothing will be built.
   - **Untested paths:** the docker, sbt and ECR parts of `build-push` have never been run; only the table parsing and comparisons were checked.
   - **Loader argument pass-through:** that the loader start script passes the arguments after `--` through unchanged is checked by `package.sh` (build-engineer), not by these Terraform tests.
<!-- END VERBATIM -->

### Follow-up message to agent, 2026-11-27T10:29:23.615Z (verbatim)

<!-- BEGIN VERBATIM -->
The coordinator sent a message while you were working:
Final review findings for your paths (same rules: fmt/validate/offline test only; no plan; no AWS calls):
- F2 MAJOR: infra/terraform/modules/pipeline/main.tf:166-167 and :206 use `$type($inp.steps) = 'array'` / `$type($inp.loader.stages) = 'array'`; JSONata unwraps single-element arrays, so 1-step runs and `--loader-stages neptune` would be refused. Make the checks robust to single-element arrays (e.g. keep-array `[]` syntax / `$count`), update the header comment, and add test assertions for 1-element steps and stages. Mark the runtime behaviour UNVERIFIED until the human's read-only validate/test-state.
- F1 (comment only): ingress.tf:80-86 calls a service-side switch the primary control; it does not exist yet (step 5, pending ratification). State that, and that percent-encoded paths (e.g. /v1/gr%61ph) are likely not matched by the ALB rule.
- F5: deploy.sh build-push checks only the entrypoint before push; also check .Config.User == "1001:0" and .Config.Cmd == [] (and anything else package.sh checks that is cheap via docker inspect).
- F6 (comment): the audit table "append-only" comment overstates IAM; say IAM allows PutItem overwrite and append-only is enforced by the app's conditional put. Retention (30-day TTL vs. PITR 35 days) is a human decision — note it.
- F7: ingress_allowed_cidr validation — require prefix length >= 16 (refuse /0../15). Tests.
- F10: common.sh / plan.sh deploy-key check should require a non-null, non-placeholder value, not just presence.
- F12: plan.sh security-change flagging should also flag IAM policy, security-group rule and listener-rule changes.
Findings 8 (per-task execution roles), 9 (egress 0.0.0.0/0), 11 (ARN region/account tie) stay as human items — do not change. Report files, test results.

Address this before completing your current task.
<!-- END VERBATIM -->

### Returned report, 2026-11-27T10:35:34.921Z (verbatim)

<!-- BEGIN VERBATIM -->
## Final review round: findings F1, F2, F5, F6, F7, F10, F12 addressed

All seven findings are fixed in my paths. `fmt`, `validate` and the offline `terraform test` pass (62 runs, up from 58). The two jq-based script checks (F5, F12) have not been executed, because `jq` and `docker` are not installed here. The F2 change is checked as text only; whether it behaves correctly at runtime is UNVERIFIED until you run a read-only `aws stepfunctions test-state`.

1. **STATUS:** COMPLETE. Plan and apply are BLOCKED-ON the human.

2. **REQUEST:** fix review findings F1, F2, F5, F6, F7, F10 and F12. F8, F9 and F11 stay as human items and were not touched.

3. **FILES CHANGED** (this round; all within my paths)
   - `C:\Users\kalvi\scholarchain\infra\terraform\modules\pipeline\main.tf` (F2)
   - `C:\Users\kalvi\scholarchain\infra\terraform\tests\pipeline.tftest.hcl` (F2)
   - `C:\Users\kalvi\scholarchain\infra\terraform\modules\runtime\ingress.tf` (F1, comment only)
   - `C:\Users\kalvi\scholarchain\infra\terraform\locals.tf` (F6, comment only)
   - `C:\Users\kalvi\scholarchain\infra\terraform\modules\identity\main.tf` (F6, comments only)
   - `C:\Users\kalvi\scholarchain\infra\terraform\variables.tf` (F7)
   - `C:\Users\kalvi\scholarchain\infra\terraform\tests\root.tftest.hcl` (F7)
   - `C:\Users\kalvi\scholarchain\scripts\deploy\deploy.sh` (F5)
   - `C:\Users\kalvi\scholarchain\scripts\deploy\lib\common.sh` (F10)
   - `C:\Users\kalvi\scholarchain\scripts\deploy\plan.sh` (F12)
   - `scripts/package.sh` also shows as modified. It is build-engineer's file and I did not touch it.

4. **COMMANDS RUN**
   - `terraform -chdir=infra/terraform fmt -recursive`, then `fmt -recursive -check` → 0 (checked twice).
   - `terraform -chdir=infra/terraform validate -no-color` → "Success! The configuration is valid." (3 runs).
   - `terraform -chdir=infra/terraform test -no-color`: the first run exited 1 with "Module not installed" because the new test needed a re-init. After `terraform -chdir=infra/terraform init -backend=false -input=false -lockfile=readonly -no-color` (exit 0; local modules only), the rerun exited 0 with "Success! 62 passed, 0 failed."
   - `bash -n` on `common.sh`, `plan.sh` and `deploy.sh` → 0 each.
   - A scratch harness (`scratchpad\lt\harness.sh`) that sources `common.sh` and runs only local checks; results in section 7.
   - No AWS calls, no docker, no sbt. `jq` and `docker` are not installed locally.

5. **PLAN:** NOT RUN. Expected effects, INFERRED from the code:
   - The state-machine definition changes, but only matters when `emr_enabled` is on; dev has it off.
   - The F7 validation narrows which values are accepted; it changes no resource.
   - No destroys are expected.

6. **SECURITY AND COST:** no new permissions. F7 narrows network exposure. F5 and F12 add checks only. No cost change.

7. **TESTS / VALIDATION, per finding**
   - **F2 (one-element arrays):**
     - `steps`, each step's `args` and `loader.stages` are now read with `$lookup(...)` instead of through a path, which would unwrap a one-element array. This applies in ValidateInput and in the loader command's stages.
     - The header and `input_rule` comments explain this. The runtime behaviour is marked UNVERIFIED, and the comment names the human's read-only `aws stepfunctions test-state` with a one-step input and a one-stage loader as the confirmation. If `$lookup` turns out to unwrap as well, those inputs are refused before any cluster is created.
     - Existing assertions were updated. A new run, `single_element_arrays_read_with_lookup`, asserts the `$lookup` forms are present and that no path-based array type check remains. These tests check the text only; they do not execute JSONata.
   - **F1 (comment):** now says the service-side switch does not exist yet (step 5, pending ratification). Until it does, the ALB rule is the only control in front of the graph API. Percent-encoded paths such as `/v1/gr%61ph/...` are likely not matched by the rule (INFERRED) and would be forwarded.
   - **F5 (image checks before push):** a new `check_image_contract` reads one `docker image inspect` of the built image before pushing. It requires:
     - the entrypoint (as JSON) to equal the `images.tsv` entrypoint;
     - Cmd to be `[]`;
     - User to be `1001:0`;
     - exposed ports `["8080/tcp"]` for query-api and none for any other image;
     - the revision label to equal the SHA.
     - Deviation from the finding: Cmd `null` is also accepted. Docker records an image with an ENTRYPOINT and no CMD as null, and both mean "no default arguments". Say if you want `[]` only.
     - Not executed: no docker or jq here.
   - **F6 (comments):** IAM `PutItem` can overwrite an item; append-only is enforced only by the app's conditional put. Retention is flagged as a HUMAN DECISION: the 30-day TTL versus PITR's recovery window (35 days, provider default, INFERRED).
   - **F7 (prefix length):** a CIDR wider than /16 (/0 to /15) is now refused, replacing the old /0-only check. New tests: `/15` and `/8` rejected, `/16` accepted. The earlier /0 and /32 tests still pass.
   - **F10 (deploy-key values):** deploy mode now requires each secret ARN to be an uncommented, quoted full Secrets Manager ARN with the 6-character suffix (new `sc_tfvars_secret_arn`, tolerant of Windows line endings), not just a line that sets the key. Harness results:
     - with a valid ARN, both plain and deploy mode pass;
     - null, a partial ARN, a commented line, an empty string and an SSM ARN each fail in deploy mode while plain mode still passes;
     - a bogus mode is refused;
     - a `<...>` placeholder fails both this pattern and the existing placeholder check.
   - **F12 (security flagging in `plan.sh`):** `plan.sh` had no security-change flagging before, only safety-reducing flags, so I added a new section:
     - It prints `==> SECURITY-CHANGE <address> actions=...` for any non-no-op change to an IAM, KMS or security-group resource (rules included).
     - The same applies to `aws_lb`, listeners, listener rules, target groups, Secrets Manager resources, the S3 public access block, and these resource policies: S3 bucket, SNS topic, S3 Vectors, ECR repository, CloudWatch log resource, SQS.
     - A task definition whose injected container secrets change is also flagged.
     - It ends with `==> PLAN SECURITY <n> ... human approval required`, or `none`.
     - Autoscaling and ECR lifecycle policies are deliberately not matched.
     - Not executed: no jq here.

8. **ROUTED OUT / BLOCKED-ON**
   - Plan and apply: the human.
   - F2 runtime check: the human's read-only `aws stepfunctions test-state`.
   - F6 retention period: human decision.
   - F8, F9, F11: human items, unchanged as instructed.
   - The `/v1/graph` switch inside query-api: service-engineer.

9. **RISKS AND FOLLOW-UPS**
   - The F5 and F12 jq programs need a first real run by deploy-engineer, or a review by code-reviewer, before anyone relies on them.
   - In a new deployment the task definition's container definitions may be unknown at plan time, so the F12 secrets comparison may flag new task definitions as well. That errs toward flagging too much.
   - F1: the ALB rule remains bypassable until the service-side switch exists.
<!-- END VERBATIM -->

### Follow-up message to agent, 2026-11-27T11:31:41.554Z (verbatim)

<!-- BEGIN VERBATIM -->
The coordinator sent a message while you were working:
New human order (same rules: your paths only; fmt/validate/offline terraform test only; NO plan, NO apply, no AWS calls).
1. Allow EMR release label `emr-spark-8.1.0` in the validation (it ships Spark 4.1.1 and Hadoop 3.4.2, per the human). Keep refusing EMR 7.x for the Spark jobs (Scala 2.12/Spark 3.5). Update emr-proposal.tfvars.example and the related comments; add tests for accepted/refused labels. Also check the earlier open question that the release page may list no "Hadoop" application while the pipeline requests Hadoop+Spark and runs MapReduce steps — adjust the requested application list if needed and mark anything you cannot confirm from docs as UNVERIFIED (aws-docs read-only is fine).
2. Read-only check (do not edit build files; they are build-engineer's): in build.sbt and project/Dependencies.scala, confirm the hadoop and spark modules' Spark and Hadoop dependencies are Provided scope (so the cluster's Spark 4.1.1 / Hadoop 3.4.2 are used at runtime), and that the jobs need no API that exists only in Spark 4.1.4 (compiled against 4.1.4). Grep modules/spark and modules/hadoop for APIs added after 4.1.1 if you can identify any; state what you checked and what is UNVERIFIED. Report the scopes per artifact with file:line.
Report files changed, test results, and the dependency findings.

Address this before completing your current task.
<!-- END VERBATIM -->

### Returned report, 2026-11-27T11:37:28.232Z (verbatim)

<!-- BEGIN VERBATIM -->
## EMR release label `emr-spark-8.1.0`: allowed, EMR 7.x refused; dependency scopes checked

`emr-spark-8.1.0` is now the only release label the validation accepts. EMR 7.x and every other classic `emr-X.Y.Z` label are refused, and so is the unreviewed `emr-spark-8.2.0`. `fmt`, `validate` and the offline `terraform test` pass (68 runs, up from 62).

The Release Guide page for `emr-spark-8.1.0` lists no "Hadoop" application, so the pipeline now requests only Spark for that label. Whether Hadoop and MapReduce are installed anyway, and whether MapReduce steps run, is UNVERIFIED (details in item 1).

1. **STATUS:** COMPLETE. Plan and apply are BLOCKED-ON the human.

2. **REQUEST:**
   - allow `emr-spark-8.1.0` and keep refusing EMR 7.x;
   - resolve the question of which applications to request;
   - add tests;
   - check read-only that Spark and Hadoop are Provided scope and that no API newer than Spark 4.1.1 is used.

3. **FILES CHANGED** (all `infra/terraform/**`)
   - `C:\Users\kalvi\scholarchain\infra\terraform\variables.tf`: `emr_release_label` description and validations.
   - `C:\Users\kalvi\scholarchain\infra\terraform\modules\pipeline\main.tf`:
     - new `local.emr_applications` with its explanatory comment;
     - `Applications = local.emr_applications`;
     - new precondition repeating the allowlist;
     - header comment.
   - `C:\Users\kalvi\scholarchain\infra\terraform\tests\pipeline.tftest.hcl`: module test label changed from `emr-7.0.0` to `emr-spark-8.1.0`, plus 2 new runs.
   - `C:\Users\kalvi\scholarchain\infra\terraform\tests\root.tftest.hcl`: 4 new runs.
   - `C:\Users\kalvi\scholarchain\infra\terraform\environments\emr-proposal.tfvars.example`: release-label section rewritten.
   - `C:\Users\kalvi\scholarchain\infra\terraform\environments\dev.tfvars`: comment only. The commented example now shows `emr-spark-8.1.0`; `emr_enabled` stays false.
   - No build files were edited.

4. **COMMANDS RUN**
   - `terraform -chdir=infra/terraform init -backend=false -input=false -lockfile=readonly -no-color` → 0 (local modules only).
   - `terraform -chdir=infra/terraform fmt -recursive`, then `fmt -recursive -check` → 0 (checked twice).
   - `terraform -chdir=infra/terraform validate -no-color` → "Success! The configuration is valid." (twice).
   - `terraform -chdir=infra/terraform test -no-color` → 0, "Success! 68 passed, 0 failed." (twice).
   - Read-only greps of `build.sbt`, `project/Dependencies.scala`, `modules/spark/src/main` and `modules/hadoop/src/main`.
   - aws-docs reads: `emr-spark810-release.html`, `emr-release-app-versions-7.x.html`, and two searches.
   - The `search_table` docs tool is not available in this session, so the truncated component table on the 8.1.0 page could not be read in full.
   - No AWS calls.

5. **PLAN:** NOT RUN. With `emr_enabled` off in dev, there is no resource change. The new validation only affects which values are accepted.

6. **SECURITY AND COST:** none new. EMR stays disabled; the proposal file is still all commented out.

7. **TESTS / VALIDATION**

   **1. Label and applications**
   - Validation is an allowlist: `["emr-spark-8.1.0"]`. It is checked whenever a label is set, plus "required when `emr_enabled`".
   - EMR 7.x (Scala 2.12 / Spark 3.5) and all older classic labels are refused.
   - `emr-spark-8.2.0` (Spark 4.1.3, also listed in the Release Guide) is refused until you add it.
   - The pipeline module repeats the allowlist as a precondition.
   - New tests:
     - root: `emr_release_label_emr_spark_8_1_0_accepted`, `emr_release_label_emr_7_refused` (`emr-7.14.0`), `emr_release_label_emr_6_refused_even_when_disabled`, `emr_release_label_unreviewed_8_2_0_refused`;
     - module: `emr_spark_8_1_0_requests_spark_only`, `emr_7_label_refused_by_module`.

   **Applications.** The `emr-spark-8.1.0` page lists AmazonCloudWatchAgent, Delta, Hudi, Iceberg, JupyterEnterpriseGateway, Livy and Spark, with no "Hadoop" application. So for `emr-spark-*` labels the pipeline now requests only `[{Name = "Spark"}]`; classic labels would keep Hadoop+Spark.
   - The same page lists Hadoop in its default-Java table, and its `core-site` classification restarts HDFS, YARN and the MapReduce-HistoryServer. From that I INFERRED that Hadoop, YARN, HDFS and MapReduce are installed as the release base rather than requested.
   - **UNVERIFIED:** whether CreateCluster would accept or reject "Hadoop" for this label, and whether hadoop-kind MapReduce JAR steps run.
   - To confirm: the read-only `aws emr describe-release-label --release-label emr-spark-8.1.0`, then a first bounded run whose hadoop step succeeds.
   - Hadoop 3.4.2 is your stated version; I did not see it in the part of the page I could read.

   **2. Dependency scopes** (read-only, file:line)
   - Spark: `project/Dependencies.scala:18` pins Spark 4.1.4. `:78-80` declares `spark-sql` as **Provided** (Scala 2.13 via `for3Use2_13`). Used only by the spark module (`build.sbt:79`).
     - The spark module also uses `org.apache.hadoop.fs` classes. They arrive transitively through the Provided `spark-sql`, so they are not bundled either.
   - Hadoop API: `Dependencies.scala:19` pins hadoop-client-api 3.4.3. `:83` declares it **Provided**; hadoop module at `build.sbt:54`.
   - Test scope only, not shipped: `hadoop-client-runtime` 3.4.2 (`Dependencies.scala:27, :89-91`; `build.sbt:55`), `slf4j-api` and `jcl-over-slf4j` (`Dependencies.scala:92-93`; `build.sbt:56-57`).
   - **Not Provided:** `logback-classic` is Runtime scope (`Dependencies.scala:95`; `build.sbt:58`), so it is bundled in the hadoop job assembly (`build.sbt:23` comment: "Provided dependencies are not bundled"). It may clash with the cluster's own SLF4J binding (UNVERIFIED). This is a build-engineer item.
   - `upickle` (`build.sbt:46`, core) and the Scala 3 library are compile scope and bundled. That is expected, since the cluster has no Scala 3 library.

   **API check**
   - Spark imports in `modules/spark/src/main`: only long-standing `org.apache.spark.sql` classes (SparkSession, DataFrame, Row, Column, SaveMode, functions, types, expressions.Window, api.java.UDF2).
   - A grep found no use of the newer 4.x function families (`try_*`, variant, collation, `st_*`).
   - Hadoop imports in `modules/hadoop/src/main`: the classic `mapreduce`, `io`, `fs`, `conf`, `metrics2` APIs.
   - I could not list exactly what changed between 4.1.1 and 4.1.4. That no public API was added in those patch releases is INFERRED from Spark's maintenance-release practice and not checked against Spark's docs. Compatibility of 4.1.4-compiled code on a 4.1.1 cluster, and of hadoop-client-api 3.4.3 on 3.4.2, is UNVERIFIED until a run.

8. **ROUTED OUT / BLOCKED-ON**
   - Plan and apply, `describe-release-label`, the first bounded run: the human.
   - The logback bundling in the hadoop job jar: build-engineer.
   - Spark version alignment or confirming the skew is fine: build-engineer, spark-engineer.
   - Adding `emr-spark-8.2.0` or any other label: a human decision.

9. **RISKS AND FOLLOW-UPS**
   - If `emr-spark-8.1.0` does not include MapReduce, the hadoop steps fail. That would happen on the first run, after the cluster has started and is billing. The bounded time budget limits the cost.
   - Even if they run, the compile-vs-cluster patch-version skew remains unproven until a real run.
<!-- END VERBATIM -->

### Follow-up message to agent, 2026-11-27T12:13:35.069Z (verbatim)

<!-- BEGIN VERBATIM -->
The coordinator sent a message while you were working:
Infra follow-up from step 5 (same rules; no plan/apply/AWS). service-engineer added services settings read from env:
- SCHOLARCHAIN_SERVICES_GRAPH_RUN_ID (required for /readyz; `run:` or `run-` + 64 hex) — the graph run the API and runtime serve;
- SCHOLARCHAIN_SERVICES_GRAPH_API_ENABLED (default false; keep it unset/false in dev — the graph API stays off, Phase 11b condition 1);
- SCHOLARCHAIN_CODE_VERSION must be a git commit (`[0-9a-f]{7,40}`); it currently receives var.image_tag.
Do: add a `services_graph_run_id` variable (no default, validated `^run[:-][0-9a-f]{64}$`, required only when deploying, like the secret ARNs) wired to the query-api container env; add `services_graph_api_enabled` (bool, default false) wired to the env only when true, with a validation/precondition that it cannot be true unless ingress is off OR you document why (prefer: refuse true in dev.tfvars); make SCHOLARCHAIN_CODE_VERSION the commit SHA (validate image_tag is a 7-40 hex commit, or add a separate code_version variable — pick the smallest and say why). Update dev.local.tfvars.example, the scripts' key lists if needed, and tests. Report files, tests.

Address this before completing your current task.
<!-- END VERBATIM -->

