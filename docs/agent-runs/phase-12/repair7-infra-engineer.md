# Phase 12, repair round 7: infra-engineer report (service layout aligned with Phase 10)

Filed by the orchestrator, verbatim, as returned by infra-engineer. Nothing below the line was edited.

**Round scope:** align `infra/terraform` and the scripts with the Phase 10 service layout (`docs/agent-runs/phase-10/agent-report.md`, sections 6 and 9, in the main checkout): one `query-api` container on port 8080, at most 1 replica (enforced), ALB health check `/readyz`, container health check `/healthz`, no worker, deliberate handling of `/readyz` returning 503, updated tests and docs. Limits (human, verbatim): "Validate-level checks only: no plan/apply/destroy/aws, do not commit, do not sign the gate."

**Full diff:** `repair7.diff` in this folder (1128 lines), copied by the orchestrator from the agent's scratchpad. SHA-256 `61102bec2806b724ab1c110bb0560ec10349b1fb610c66b23d43c81cda255a99`.

**Orchestrator check (not part of the agent's report):**
- `grep -c '^run '`: identity_operators 6, pipeline 4, root 23 (total 33).
- `infra/terraform/modules/` no longer has `messaging`.
- `C:\Users\kalvi\AppData\Local\scratch-old-tf`, which the agent says it created by mistake and then removed, does not exist now. The orchestrator cannot confirm what it contained.

---

**STATUS: COMPLETE** (validate-level only. `terraform test` was not run, so the test counts below are counted from the files with `grep -c`, not observed passing.)

**REQUEST:** Phase 12 repair round 7. Bring infra/terraform and the scripts in line with the Phase 10 layout: one `query-api` container on port 8080, at most 1 replica (enforced), ALB health check `/readyz`, container health check `/healthz`, no worker, deliberate handling of `/readyz` returning 503, updated tests and comments.

---

### Decision on the worker resources: REMOVED, not kept as optional
The worker IAM role and policy, the worker security group and every rule using it, the whole `modules/messaging` module (jobs queue, DLQ, redrive policy), both SQS alarms (DLQ not empty, oldest-message age), the SQS dashboard widget, the runtime role's `EnqueueJobs` grant (`sqs:SendMessage`/`GetQueueAttributes`), the root outputs `jobs_queue_url` and `dlq_name`, the smoke test's DLQ check, and the `sqs` example in `interface_endpoints` are all gone.

Why:
- No code produces or consumes the queue. Keeping it optional would need a new toggle plus `count` across 4 modules. That is a bigger change than removal.
- Off-by-default copies would still be dead grants waiting for a consumer, which the human forbids.
- A worker split needs durable job and idempotency stores first. That is a new layout decision, not a switch. This is recorded in comments in `main.tf` and `variables.tf`.
- KMS: the data key policy never had an SQS-specific statement. Only the key description and a comment changed.

Kept on purpose: `sqs:ReceiveMessage` in the plan-verify role's `DenyDataPlaneReads` (`modules/identity/operators.tf:122`). It is a Deny that hardens reads across the whole account and grants nothing.

Final `grep -rn -i "worker\|jobs_queue\|job_queue\|oldest" infra/terraform scripts --exclude-dir=.terraform`: the only hits are explanatory comments (`main.tf:17-20`, `identity/main.tf:6`, `variables.tf:402-404,449`, `smoke-test.sh:17`) and the tests that assert the worker is absent. No resources, grants or outputs match.

### How `/readyz` returning 503 is handled (deliberate, no accommodation)
- **Target group:** `path = "/readyz"` and `matcher = "200"`, exactly. Before this round it was path `/` with `200-399`. 503 is never accepted. There is no switch to widen the matcher or skip the check.
- **Container health check:** probes `GET /healthz` on 127.0.0.1:8080 (details below). Only containers with a port get it; the loader does not.
- **ECS service:**
  - `health_check_grace_period_seconds = 120` only when the service is attached to the ALB, otherwise `null`.
  - `wait_for_steady_state = false`, set explicitly, so apply never blocks on or fails because of health.
  - Circuit breaker unchanged (enable + rollback).
  - New: `deployment_minimum_healthy_percent = 0` and `deployment_maximum_percent = 100`, so two tasks never run at once, even during a deployment.
- **Ingress off (dev default):** nothing probes `/readyz`. The task stays healthy on `/healthz`, the deployment completes, and verify can pass. Readiness is not verified in this mode, and the scripts say so.
- **Ingress on (INFERRED from ECS behaviour, not observed):**
  - The target is unhealthy, and ECS stops and replaces the task after the 120 s grace period.
  - The circuit breaker marks the deployment FAILED and rolls back to the last COMPLETED deployment, if there is one.
  - Apply itself succeeds.
  - A new root `check "query_api_not_ready_behind_alb"` warns at plan time. It is a warning so the plan stays producible; remove it once `/readyz` returns 200.
- **`deploy.sh verify`:**
  - Prints which mode it is in.
  - New check `service-<svc>-rollout`: FAIL unless the PRIMARY deployment's `rolloutState` is COMPLETED.
  - The existing services-stable wait and image-tag checks also catch a rollback.
- **`smoke-test.sh`:**
  - New `target-health` check (`aws elbv2 describe-target-health` on the new `ingress_target_group_arns` output). FAIL unless every target is healthy, with "not ready: /readyz answers 503 until production adapters exist" in the evidence. SKIP when ingress is off.
  - The HTTP checks now probe `/healthz` and `/readyz` separately, and each needs exactly 200 (it was 2xx/3xx before).
- **`rollback.sh`:** the header now explains that with ingress on, every revision fails `/readyz`, so neither automatic nor scripted rollback can pass. It also notes the stop-before-start outage and that the stopped task's in-memory jobs are lost.

### Container health check command
`["CMD","/bin/bash","-c","exec 3<>/dev/tcp/127.0.0.1/8080 && printf 'GET /healthz HTTP/1.1\r\nHost: localhost\r\nConnection: close\r\n\r\n' >&3 && IFS= read -r -t 4 line <&3 && [[ $line == 'HTTP/1.'?' 200'* ]]"]` with interval 30, timeout 5, retries 3, startPeriod 60.

It uses only bash built-ins, with no curl or wget. It uses the exec form because Ubuntu's `/bin/sh` is dash, which has no `/dev/tcp`.

- **UNVERIFIED:** that `eclipse-temurin:17.0.21_9-jre` ships `/bin/bash` built with `/dev/tcp`. No image was pulled or built.
- **INFERRED:** bash is present because `build.sbt` uses sbt-native-packager (JavaAppPackaging + DockerPlugin, no AshScriptPlugin), whose start script is bash. The JDK HttpServer replies with an `HTTP/1.1 <code>` status line, and `bindHost` defaults to 0.0.0.0 (read in `ServiceSettings.scala`).

The task definition also now sets `SCHOLARCHAIN_SERVICES_PORT=8080`. I verified that variable name in `ServiceSettings.scala:166`.

### ALB connection limits (item 5, out of scope, unchanged)
The current ALB terminates TLS and HTTP. It has `drop_invalid_header_fields = true` and provider defaults for idle timeout and desync mitigation. It has no connection-limit setting. That an ALB buffers request headers away from the target is INFERRED. This is now documented in a comment in `modules/runtime/ingress.tf`.

---

**FILES CHANGED** (all untracked, all in owned paths; nothing in docs/**)

Full unified diff, 1128 lines: `C:\Users\kalvi\AppData\Local\Temp\claude\949d0a6e10dc418b\2a3b82ab-0ea9-4d3e-bf49-ada9e5573bb7\scratchpad\round7.diff`. Hand-written summary of the hunks:

- **DELETED:** `C:\Users\kalvi\scholarchain-infra\infra\terraform\modules\messaging\{main.tf,outputs.tf,variables.tf}` and the directory.
- **`infra/terraform/variables.tf`** (`ecs_services`):
  ```
  - default = { query-api = {... desired/min/max = 0 ...}, worker = { role="worker", use_spot=true, 0/0/0 } }
  + default = { query-api = { role="runtime", cpu=512, memory=1024, port=8080, desired_count=1, min_count=1, max_count=1, ingress=true } }
  - health_check_path = optional(string)        (removed from the object type)
  - validation: role runtime|worker, min<=desired<=max<=4
  - validation: at most one ingress; validation: 'loader' reserved     (now implied)
  + validation: length(var.ecs_services)==1 && contains(keys(...),"query-api")
  + validation: s.role=="runtime" && s.port==8080
  + validation: min<=desired<=max && desired_count<=1 && max_count<=1
    validation: min_count>=1 || max_count==0     (kept)
  ```
  The description was rewritten for the Phase 10 layout. Line 152 drops `sqs` from the endpoint examples.
- **`infra/terraform/main.tf`:**
  ```
  - "#   messaging     jobs queue and DLQ"; - module "messaging" {...}
  - identity: jobs_queue_arn, dlq_arn;  - observability: jobs_queue_name, dlq_name
  + comment: no worker / no SQS queue, and why
  + check "query_api_not_ready_behind_alb" { condition = !(ingress_enabled && image_tag != null && anytrue(ingress && max_count > 0)) }
  ```
- **`infra/terraform/outputs.tf`:**
  ```
  - output jobs_queue_url, dlq_name
  - output ingress_health_paths (from var health_check_path)
  + output ingress_probe_paths = { for k,hc in module.runtime.target_group_health_checks : k => { readiness = hc.path, liveness = module.runtime.probe_paths.liveness } }
  + output ingress_target_group_arns = module.runtime.target_group_arns
  ```
- **`modules/runtime/main.tf`:**
  ```
  header: probes + /readyz-503 handling documented
  - role_sg.worker
  + locals readiness_path="/readyz", liveness_path="/healthz", health_check_grace_period_seconds=120
  + local container_health_checks (command above; only for task_specs with a port)
  container_definitions: merge(base, {for k,hc in container_health_checks : "healthCheck"=>hc if k==each.key})
  + env SCHOLARCHAIN_SERVICES_PORT when port != null
  aws_ecs_service: + deployment_minimum_healthy_percent=0, + deployment_maximum_percent=100,
    + health_check_grace_period_seconds = (ALB-attached ? 120 : null), + wait_for_steady_state=false
  ```
- **`modules/runtime/ingress.tf`:**
  ```
  - path = coalesce(each.value.health_check_path, "/"), matcher = "200-399"
  + path = local.readiness_path, matcher = "200", protocol="HTTP", port="traffic-port", timeout=5
  + comment on ALB connection handling; listener-rule comment says "exactly ONE service"
  ```
- **`modules/runtime/outputs.tf`:** adds `target_group_arns`, `target_group_health_checks` (path, matcher, port read from `aws_lb_target_group.this`), `container_health_checks` and `probe_paths`.
- **`modules/runtime/variables.tf`:** removes `health_check_path` from the `services` type and adds a description.
- **`modules/identity/main.tf`:** removes the `EnqueueJobs` statement and the worker role, policy and policy document; the header comment is updated. `outputs.tf`: removes `task_role_arns.worker`. `variables.tf`: removes `jobs_queue_arn` and `dlq_arn`.
- **`modules/network/security_groups.tf`:** removes `aws_security_group.worker` and `workload_sgs.worker`. That removes the worker's HTTPS egress and Neptune egress rules, the Neptune ingress-from-worker rule and the endpoints ingress-from-worker rule. The Neptune SG description changes from `"...from runtime, worker and loader only"` to `"...from runtime and loader only"`. `outputs.tf`: removes `security_group_ids.worker`.
- **`modules/observability/main.tf`:** removes `aws_cloudwatch_metric_alarm.dlq_not_empty` and `.jobs_backlog_age`. The CPU alarm description is now "(a single replica by design: it cannot scale out)". `dashboard.tf`: removes the "SQS jobs queue and DLQ" widget. `variables.tf`: removes `jobs_queue_name` and `dlq_name`.
- **`modules/foundation/main.tf`:** removes "SQS" from a comment and from the data key description.
- **`environments/dev.tfvars`:** the runtime comment covers the single query-api task, its cost, and why `ingress_enabled` stays false.
- **`tests/identity_operators.tftest.hcl`:** removes `jobs_queue_arn`, `dlq_arn` and the worker entries in `image_names`, `log_group_names` and `task_families`. Adds an assert to the existing run `no_operator_roles_by_default`: `task_role_arns` has exactly `runtime` and `loader`. I folded it into that run because a new `run` with a `module {}` block needs `terraform init` to register it, and `terraform validate` failed with "Module not installed" until I folded it.
- **`tests/root.tftest.hcl`:** see TESTS.
- **`scripts/smoke/smoke-test.sh`:** header rewritten; DLQ step removed; new `target-health` step; HTTP step reads `ingress_probe_paths` and checks liveness and readiness separately with exactly 200.
- **`scripts/deploy/deploy.sh`:** verify header documents the readiness behaviour; prints the mode; new rollout-state check.
- **`scripts/deploy/rollback.sh`:** header updated.

**COMMANDS RUN** (exit codes as observed)
- `terraform version` → 0 (v1.17.2, aws v6.73.0)
- `terraform fmt -check -recursive` (in infra/terraform) → 0 on each of 3 runs
- `terraform validate` → 1 on the intermediate state ("Module not installed" for the new identity run block); → 0 after folding it in; → 0 on the final content
- `bash -n` on deploy.sh, rollback.sh, plan.sh, lib/common.sh, smoke-test.sh, cleanup.sh, run-bounded-pipeline.sh → 0 each
- `grep -c '^run '` on the test files, and the grep above
- Read-only grep, sed and cat of the main checkout (Phase 10 report, `ServiceSettings.scala`, `Application.scala`, `build.sbt`, `project/Dependencies.scala`)
- `rm` of the 3 messaging module files plus `rmdir`. Also `rm -r C:\Users\kalvi\AppData\Local\scratch-old-tf`: a stray copy of infra/terraform that a mistaken `cp` of mine created minutes earlier, outside the repo, so I removed it.
- No init, test, plan, apply, console, aws command or git commit.

**PLAN:** NOT RUN (human limit: validate-level checks only).

Expected if planned against a state that already holds the earlier layout (INFERRED):
- **Destroys:** `aws_sqs_queue.jobs`, `aws_sqs_queue.dlq`, `aws_sqs_queue_redrive_allow_policy.dlq`, the worker IAM role and policy, `aws_security_group.worker` plus its rules, 2 SQS alarms, and the worker ECR repository, log group, task definition, service and scaling resources (those exist only if image_tag was set).
- **REPLACE:** `aws_security_group.neptune`, because its description changed and a description change forces replacement (INFERRED).
- **In-place updates:** the KMS data key description, the CPU alarm description, the target group health check, and ECS service deployment settings.

I believe nothing has been applied yet, so these are probably moot, but I have not verified that.

**SECURITY AND COST** (each needs human approval)
- **IAM:** privileges shrink. The worker role and its SQS consume grants are removed, and `sqs:SendMessage`/`GetQueueAttributes` are removed from the runtime role.
- **Network:** the worker SG and its rules are removed (egress 443 to 0.0.0.0/0, Neptune egress, Neptune and endpoint ingress from worker). The Neptune SG description change forces a replace. Exposure is unchanged: `ingress_enabled` stays false.
- **KMS:** description text only.
- **Health checks:** the target group check is stricter. The container health check is new.
- **Cost:**
  - The query-api default goes from 0 to 1 task. It applies only while image_tag is set. About 18 USD/month: 0.5 vCPU × 0.04048 + 1 GiB × 0.004445 per hour × 730 h, us-east-2 Fargate on-demand (INFERRED list prices).
  - Saves 2 alarms (about 0.20 USD/month) and an idle SQS queue pair (about 0).
  - Stop-before-start deployments mean a short outage on every deploy and rollback.

**TESTS / VALIDATION**
- fmt -check: 0. validate (includes the test files): 0. `bash -n`: 0 on all 7 scripts. `sbt check`: not relevant (no files it covers).
- Expected `terraform test` totals, verified with `grep -c '^run '`:
  - `identity_operators`: **6** (unchanged count, plus 1 new assert)
  - `pipeline`: **4**
  - `root`: **23**
  - **Total 33** (baseline was 27)
- New root runs, and why each fails on the old code:
  1. `query_api_desired_and_max_count_2_rejected` (desired 2, max 2): the old validation accepted up to 4, so the expected failure never happens.
  2. `query_api_max_count_2_rejected` (1/1/2): same reason.
  3. `query_api_port_other_than_8080_rejected` (8081): the old code had no port rule.
  4. `worker_service_entry_rejected` (old default query-api + worker): the old code allowed role `worker` and several services.
  5. `ingress_with_running_query_api_is_flagged_not_ready` (expects `check.query_api_not_ready_behind_alb` to fail): the check does not exist in the old code.
  6. `dev_defaults_single_query_api_no_worker_no_queue`: asserts 1 service, port 8080, desired = max = 1, no worker key in `module.identity.task_role_arns` or `module.network.security_group_ids`, and no dashboard widget whose title contains "SQS". The old defaults had a worker, counts of 0 and an SQS widget.
  7. `ingress_probes_readyz_and_container_probes_healthz`: asserts target group path `/readyz`, matcher `"200"`, port 8080, `ingress_probe_paths`, and that the container command contains `"GET /healthz "` and `"/dev/tcp/127.0.0.1/8080 "` and has no loader entry. On the old code these outputs did not exist, the path was `/` and the matcher was 200-399.
- Changed root runs:
  - `ecs_service_running_with_min_count_1_accepted` and `dashboard_with_service_renders_ecs_widget`: max_count 2 → 1.
  - `at_most_one_ingress_service`: replaced by run 4, because a single-service rule makes it redundant.
- Identity assert: the old module's `task_role_arns` had 3 keys, and the old module required `jobs_queue_arn`.
- The existing `mock_data` placeholders are unchanged. No production .tf was weakened for the tests.
- **UNVERIFIED (not executed):**
  - Whether all 33 runs pass.
  - Whether `target_group_health_checks[...]` values are known at plan time under the mock. I expect they are, because they are configured values.
  - Whether run 7 passes while the check it does not list fails as a warning. I expect warnings not to fail a run.
  - `.terraform/modules/modules.json` still lists `messaging`. Validate tolerated that, but the orchestrator should run `terraform init -backend=false` before `terraform test`.

**ROUTED OUT / BLOCKED-ON**
- `terraform apply`: BLOCKED-ON the human (always).
- `terraform init -backend=false` plus `terraform test`, to confirm the 33-run total: orchestrator or human (outside this round's limits).
- Container image contents (bash and `/dev/tcp`): build-engineer to confirm.
- Production adapters so that `/readyz` returns 200: storage-engineer and the adapter owner.

**RISKS AND FOLLOW-UPS**
1. Pre-existing drift (build-engineer and orchestrator): `deploy.sh build-push` expects `packaging/docker/<image>/Dockerfile` for each ECR repo (`query-api`, `loader`). The build actually produces the image with sbt-native-packager (`services/Docker/publishLocal`, package name `scholarchain-services`), and no loader image exists. `build-push` will fail until this is reconciled.
2. Security follow-up for the human: `ServiceMain` reads its API token from the env var named by `SCHOLARCHAIN_SERVICES_AUTH_TOKEN_ENV_VAR`, by default `SCHOLARCHAIN_API_TOKEN`, which is meant to be "filled from Secrets Manager by the task definition". No such secret and no `secrets` entry exist in Terraform. Adding them is an IAM and secrets change.
3. Decisions for the human:
   - Default count of 1 (cost) versus 0.
   - Stop-before-start deployments (outage) versus overlap (two replicas briefly split in-memory state).
   - `use_spot` is still allowed and defaults to false; a Spot interruption loses in-memory jobs.
4. Doc drift (documentation-engineer): section 9 of the Phase 10 report says "`infra/terraform/` is empty", which is stale for this branch.
5. Remove `check "query_api_not_ready_behind_alb"` once `/readyz` returns 200 in production.
6. ALB connection limits from the Phase 10 routing are still open and were left unchanged.

---

## Human-run result after round 7, and repair round 7b

Added by the orchestrator. The round-7 report above is unchanged.

### Human-run result (`human-test-run-r7.log`)

The human ran `terraform test` on the round-7 files: **31 passed, 1 failed, 1 skipped**, against the 33 passed expected above.
- **Failed:** `ingress_probes_readyz_and_container_probes_healthz` (`tests/root.tftest.hcl`). It sets `ingress_enabled = true` with a running query-api, so `check "query_api_not_ready_behind_alb"` (`main.tf:315`) fires, and the run did not list it in `expect_failures`.
- **Skipped:** `budget_zero_needs_no_subscribers`, the last run in the file, because of that failure.
- **Cause:** the round-7 report expected an unlisted check failure to be "a warning only" (TESTS, UNVERIFIED). `terraform test` fails a run on an unexpected check failure, so that expectation was wrong.

### Fix (round 7b, test file only)

Human limits: fix the test only, not the check and not production code. Do not weaken or remove any assertion. Do not commit or sign.

**Orchestrator check (not part of the agent's report):**
- `tests/root.tftest.hcl` sha256 is `7560af053c6c7b1e4108bb88be1888996138f3028353e020f45d462cf0b1010f`, which matches the agent's report.
- `expect_failures = [check.query_api_not_ready_behind_alb]` is now on line 424 (the fixed run) as well as on line 257 (`ingress_with_running_query_api_is_flagged_not_ready`).
- `grep -c '^run '`: identity_operators 6, pipeline 4, root 23.

infra-engineer's round-7b report, verbatim. Nothing below the line was edited.

---

## Phase 12, repair round 7b: infra-engineer report

I added the missing `expect_failures` line to the one failing run and left every assertion as it was. Nothing else needed fixing. I did not run `terraform test`, so the expected total of 33 passed, 0 failed, 0 skipped is a prediction.

**1. STATUS:** COMPLETE. Limited to fmt and validate as instructed, so the `terraform test` result is UNVERIFIED.

**2. REQUEST:** Round 7b: fix the failing run `ingress_probes_readyz_and_container_probes_healthz` in the test file only, explain whether its asserts still run, show each probe assert would catch a wrong path, re-check the other round-7 runs, and state the expected totals.

**3. FILES CHANGED** (one file, in my own paths, still untracked; nothing in docs/**, no production .tf, the check block unchanged)
- Modified: `C:\Users\kalvi\scholarchain-infra\infra\terraform\tests\root.tftest.hcl` (sha256 after the edit: `7560af053c6c7b1e4108bb88be1888996138f3028353e020f45d462cf0b1010f`)

Hand-written diff (the run starts at line 416; the new line is 424):
```
-# The check query_api_not_ready_behind_alb fails here too (a warning; asserted by its own run).
+# This configuration (ingress on, running query-api) also trips check
+# query_api_not_ready_behind_alb. terraform test fails a run on an unexpected check failure, so it
+# is listed in expect_failures. A check block does not halt the plan, so the asserts below still
+# run (unlike an expected variable validation failure, which stops the plan before any assert).
 run "ingress_probes_readyz_and_container_probes_healthz" {
   command = plan
   variables {
     ...unchanged...
   }
+  expect_failures = [check.query_api_not_ready_behind_alb]

   assert { ...all 7 asserts unchanged... }
```
No assertion was removed, reworded or weakened, and no other run changed.

**4. COMMANDS RUN**
- `terraform fmt -check -recursive` (in infra/terraform): exit 0
- `terraform validate` (in infra/terraform; this also parses the test files): exit 0, "Success! The configuration is valid."
- `terraform version`: exit 0, Terraform v1.17.2, aws provider v6.73.0
- Read-only: `grep -c '^run '` on each test file, `grep -c expect_failures` / `grep -c 'assert {'`, greps for check/precondition/validation blocks, `sed -n` reads, `sha256sum`, `git status --porcelain`: all exit 0
- Not run: `terraform init`, `test`, `plan` and `apply`, any aws command, any git commit (human limits).

**5. PLAN:** NOT RUN (human limit: fmt and validate only).

**6. SECURITY AND COST:** None. Only the test file changed: no IAM, KMS, network or cost change.

**7. TESTS / VALIDATION**

**Expected totals** (`grep -c '^run '`; UNVERIFIED because `terraform test` was not run):

| File | Runs | Passed | Failed | Skipped |
|---|---|---|---|---|
| `identity_operators.tftest.hcl` | 6 | 6 | 0 | 0 |
| `pipeline.tftest.hcl` | 4 | 4 | 0 | 0 |
| `root.tftest.hcl` | 23 | 23 | 0 | 0 |
| **Total** | **33** | **33** | **0** | **0** |

`budget_zero_needs_no_subscribers` should run again. It was skipped only because the run before it failed, it was not changed in round 7, and it passed in the round-6 run (27 passed). Its own settings (`budget_limit_usd = 0`, empty `budget_notification_emails`) do not trip `budget_has_subscribers`, because that check's condition starts with `var.budget_limit_usd == 0 ||`.

**Item 2: do the asserts still run when `expect_failures` lists a check block?**

INFERRED (my reasoning, not executed): yes, they run.
- The Terraform test docs say, in the section on expecting failures, that assertions may be written next to `expect_failures`, but that every custom condition except check-block assertions halts Terraform. So asserts that sit next to an expected validation or precondition failure may never run. I am citing this from memory: the aws-docs and terraform MCP servers failed to connect this session, so I could not fetch the page.
- A check block's assert is checked after the plan is built, and a failure is reported as a warning, never as an error that stops the plan. The plan finishes, the run's own `assert` blocks are evaluated against it, and the test framework then accepts the check failure because it is listed.
- Indirect evidence from your round-7 run: the only failure in this run was the unlisted check. If a check stopped the plan, the target-group asserts below would not have been evaluated. That shows they were reachable; it does not prove each one was evaluated.
- Contrast with a variable validation: an `expect_failures = [var.x]` failure stops evaluation before a plan exists, so asserts in that run would never execute. Resource preconditions behave the same way. That is why every validation or precondition run in all three files has no asserts.

Remaining doubt: I have not watched a failing assert in this exact run. You can confirm it with a one-off mutation and revert:
1. In `infra/terraform/tests/root.tftest.hcl`, change the first assert of this run from `== "/readyz"` to `== "/readyz-MUTANT"`.
2. Run `terraform -chdir=infra/terraform test -filter=tests/root.tftest.hcl`.
3. Expected: this run FAILS with "the load balancer target group must health-check GET /readyz." That proves the asserts run despite `expect_failures`. If it passes instead, the asserts are not running. Root would show 21 passed, 1 failed, 1 skipped (the last run is skipped after a failure, as you saw).
4. Revert the change and check `sha256sum infra/terraform/tests/root.tftest.hcl` equals `7560af053c6c7b1e4108bb88be1888996138f3028353e020f45d462cf0b1010f`.

**Item 3: would each probe assert catch a wrong path?**

All values are configured literals, so they are known at plan time even with the mocked provider (INFERRED; your round-7 run is consistent with this).
- **(a) Target group path == "/readyz".** Compares `module.runtime.target_group_health_checks["query-api"].path`, read from `aws_lb_target_group.this` `health_check[0].path`, which is set from `local.readiness_path` (modules/runtime/main.tf:46).
  - A wrong path such as "/healthz" or "/" gives "/healthz" == "/readyz", which is false, so the run fails.
  - If the path were left unset (the old code), the value would come from the provider and be unknown or different. Either way the assert does not pass (INFERRED for the unknown case).
- **(b) Matcher == "200".** Not a path, but a widened matcher such as "200-399" (the old code) or "200,503" is false.
- **(c) Port == 8080.** Any other port is false.
- **(d) `ingress_probe_paths` readiness == "/readyz" and liveness == "/healthz".**
  - readiness is the same target-group path as (a), so a wrong readiness path fails here too.
  - liveness is `module.runtime.probe_paths.liveness`, which is `local.liveness_path` (main.tf:47). A wrong liveness path such as "/readyz" makes it false.
- **(e) Container command contains "GET /healthz ".** The command is joined as `CMD /bin/bash -c exec 3<>/dev/tcp/127.0.0.1/8080 && printf 'GET ${local.liveness_path} HTTP/1.1...`.
  - With the correct path it contains "GET /healthz HTTP/1.1", so it matches.
  - "/readyz" gives "GET /readyz " and "/" gives "GET / ", so both fail.
  - The trailing space in the expected text also makes near-misses fail: "/healthzz" gives "GET /healthzz " and "/healthz/x" gives "GET /healthz/x ".
- **(f) Command contains "/dev/tcp/127.0.0.1/8080 ".** A wrong port such as 8081 gives ".../8081 ", which is false.
- **(g) No `loader` key in `container_health_checks`.** Not a path check. It would fail if the loader got a health check.

**Item 4: the other round-7 runs.** The only check whose condition can fire is `query_api_not_ready_behind_alb`, and only when ingress is on, an image tag is set and query-api may run. Every other check, validation and precondition was compared against each run's settings.
- `query_api_desired_and_max_count_2_rejected`, `query_api_max_count_2_rejected`, `query_api_port_other_than_8080_rejected`, `worker_service_entry_rejected`: each trips only `var.ecs_services` validations, all listed. No asserts, so nothing is hidden. No image tag, so the check is not tripped.
- `ingress_with_running_query_api_is_flagged_not_ready`: trips the check, which is listed, and has no asserts. It uses the same settings as the fixed run and passed in your run, which is evidence that these settings trip nothing else (e.g. the ingress certificate validation or the ingress precondition in modules/runtime/ingress.tf:91).
- `dev_defaults_single_query_api_no_worker_no_queue`: no image tag and ingress off, so nothing is tripped. Asserts only; passed in your run.
- `ecs_service_running_with_min_count_1_accepted` and `dashboard_with_service_renders_ecs_widget` (changed in round 7): image tag set but ingress off at file level, so the check holds. Both passed.
- `identity_operators` run `no_operator_roles_by_default` (the new task-role assert): no principals, so none of the three preconditions in operators.tf fires. Passed.
- The reverse problem (an expected validation or precondition failure placed next to asserts that could never run): none in any file. Every run that expects a validation, precondition or check failure has no asserts, except the fixed run, whose listed item is a check block (see item 2).

Result: nothing else needed fixing.

`sbt check`: not relevant (no file it covers was touched).

**8. ROUTED OUT / BLOCKED-ON**
- Running `terraform init -backend=false` and `terraform test`, plus the optional mutation check in item 2: human.
- `terraform apply`: BLOCKED-ON the human (always).

**9. RISKS AND FOLLOW-UPS**
- Round 7 predicted that an unlisted check failure would only warn and not fail the run. That was wrong, and your run disproved it. The item-2 reasoning is also unexecuted until you run the test, ideally with the mutation check.
- `expect_failures` on the check adds a guard: if the check stopped firing for this configuration, the run would now fail ("expected failure did not occur").
- When `/readyz` is ready and the check is removed (as the main.tf comment says), this run and `ingress_with_running_query_api_is_flagged_not_ready` must lose that `expect_failures` entry or be removed, or they will fail.
- Round 7 noted that `.terraform/modules/modules.json` may still list `messaging`. Run `terraform init -backend=false` before `terraform test`.
