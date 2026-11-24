# Phase 12, review of repair round 7: code-reviewer report

Filed by the orchestrator, verbatim, as returned by code-reviewer. Nothing below the line was edited.

**Review scope (from the orchestrator brief):** `repair7.diff` checked against the files on disk, against the human's four round-7 requirements, and against the Phase 10 layout (`docs/agent-runs/phase-10/agent-report.md`, sections 6 and 9, in the main checkout).

**Orchestrator note on NIT-4 (not part of the agent's report):** the deleted `modules/messaging/*.tf` files were untracked and are gone, so no deletion hunks can be produced for them now. `repair7-infra-engineer.md` (FILES CHANGED, DELETED) lists the three deleted files. This gap is recorded in the gate's evidence gaps.

---

1. **STATUS:** COMPLETE

2. **REQUEST:** Phase 12 repair round 7 (infra-engineer). I checked C:\Users\kalvi\scholarchain-infra\docs\agent-runs\phase-12\repair7.diff against the current files on disk under C:\Users\kalvi\scholarchain-infra\infra\terraform\ and C:\Users\kalvi\scholarchain-infra\scripts\, and cross-checked them against Phase 10's ServiceSettings.scala, Application.scala, build.sbt, project/Dependencies.scala and the Phase 10 agent report (sections 6 and 9).

3. **VERDICT:** APPROVE-RECOMMENDED. Nothing blocking or major was found. This is a recommendation only and depends on the UNVERIFIED `terraform test` run below. The human decides.

**Requirements**
- **R1 (met):** There is one query-api service on port 8080, with desired, min and max count set to 1 by default (C:\Users\kalvi\scholarchain-infra\infra\terraform\variables.tf:434-445). Validations reject anything else:
  - exactly one entry, and it must be named query-api (:447-450);
  - role must be runtime and port must be 8080 (:452-458);
  - desired_count <= 1 and max_count <= 1 (:460-466).
  - None of these validations can fail with an evaluation error: `port` is optional, so it may be null, and `null == 8080` is simply false. Nothing reads an attribute of a null value. Setting a count to 0 is still allowed; see MINOR-3.
- **R2 (met):**
  - The target group checks `local.readiness_path` ("/readyz") with matcher "200", protocol HTTP, port traffic-port and a 5 s timeout (modules/runtime/ingress.tf:33-42).
  - The container health check probes /healthz (modules/runtime/main.tf:152-163).
  - A 503 is never accepted. The root check block warns at plan time, deploy.sh verify fails when rolloutState is not COMPLETED, and smoke-test.sh reports FAIL with an explicit "not ready" note. When ingress is off, both readiness checks report SKIP and say so.
- **R3 (met):** These are all gone: the messaging module (directory deleted), the worker IAM role and policy, the worker SG and its rules, the EnqueueJobs grant, both SQS alarms, the SQS dashboard widget, the jobs_queue_url and dlq_name outputs, the smoke test's DLQ check, the SQS wording in the KMS key, and sqs in interface_endpoints. A search for worker, sqs, dlq, jobs_queue, messaging, health_check_path and ingress_health_paths across infra/** and scripts/** finds only explanatory comments, tests asserting absence, and the `sqs:ReceiveMessage` deny in modules/identity/operators.tf:122. That deny is a harmless Deny on the plan role and can stay. No variable or output still points at the messaging module.
- **R4 (met):** I counted the runs myself: identity_operators 6, pipeline 4, root 23, total 33. This matches the report.

**Checks that passed**
- **Expect-failures runs:**
  - Both count-2 runs fail validation 3. The old code allowed counts up to 4, so these runs would have failed on it.
  - Port 8081 fails validation 2. The old code accepted any port.
  - The worker entry fails validations 1 and 2. The old validation accepted exactly this layout (it was the old default).
  - `check.query_api_not_ready_behind_alb` fails at the default settings plus ingress on and an image_tag. On the old code that check did not exist, so the run errors.
  - None of these can pass vacuously.
- **Container health check:**
  - It uses exec form `CMD /bin/bash -c`.
  - HCL `\\r\\n` turns into literal `\r\n`, which printf then expands.
  - `$line` (no braces) is not interpolated by HCL.
  - `[[ $line == 'HTTP/1.'?' 200'* ]]` correctly matches "HTTP/1.1 200 OK\r".
  - jsonencode escapes `<`, `>` and `&` as \u003c and similar, which is valid JSON.
  - The for-expression filter `if s.port != null` stops the loader's null port from being interpolated.
  - The probe uses loopback 127.0.0.1. That works because bindHost defaults to 0.0.0.0 (ServiceSettings.scala:49).
  - /healthz requires no auth and always returns 200 (Application.scala:99-106).
  - SCHOLARCHAIN_SERVICES_PORT is the correct variable name (ServiceSettings.scala:135,166).
- **ECS service settings:**
  - min 0 % / max 100 % keeps a single task at a time, including during a deployment.
  - The circuit breaker has rollback enabled.
  - wait_for_steady_state is false (the default, now stated explicitly).
  - The 120 s grace period is set only when the service is behind the load balancer.
  - Autoscaling with min = max = 1 cannot conflict with these settings.
- **Scripts:**
  - deploy.sh: `${rollout%%$'\t'*}` correctly pulls the state out of the text output `COMPLETED\t<reason>`. jq parses `.x.value // {} | length` as `(.x // {}) | length`, which is correct.
  - smoke-test.sh:
    - `! grep -qv '^healthy'` is correct ("unhealthy" does not match `^healthy`), and an empty target list is a FAIL.
    - Each `$(...)` that can fail is either inside `if !` or has `|| true`, so `set -e` does not cut the script short.
    - The `${TGS[@]+...}` expansion is safe under `set -u`.
- **Round-6 work:** no regressions. The dashboard shape asserts, budget_limit_usd = 25 and the mock_data placeholders are unchanged.
- **Non-ASCII and secrets:** none found in the changed trees.

4. **FINDINGS**

- **MINOR-1:** a dead self-referencing network rule remains.
  - **Where:** C:\Users\kalvi\scholarchain-infra\infra\terraform\modules\network\security_groups.tf:107-116 and :130-138 (`runtime_internal`, ingress and egress), fed by `runtime_internal_ports` from C:\Users\kalvi\scholarchain-infra\infra\terraform\main.tf:35,118.
  - **Evidence:** the rule still opens tcp 8080 from the runtime SG to itself ("internal calls between runtime services").
  - **Why it matters:** with exactly one runtime service, which never calls itself over the network, this rule has no consumer. That goes against the spirit of R3 ("no dead resources granting permissions without a consumer"). Cloud Map registration of query-api (modules/runtime/main.tf:228-243) also has no in-VPC client now. It grants no permission, so it is only worth a note.
  - **Fix:** remove the rule, or document who calls it.
  - **Owner:** infra-engineer. The fix is a security-group change, so the human must approve it.

- **MINOR-2:** the stated reason /readyz returns 503 is incomplete.
  - **Where:** C:\Users\kalvi\scholarchain-infra\infra\terraform\main.tf:313-318 (check message), modules/runtime/main.tf:14-25, and the header comments of deploy.sh, smoke-test.sh and rollback.sh.
  - **Evidence:** readiness also requires `"auth" -> auth.configured` (Application.scala:212-218). The token comes from env `SCHOLARCHAIN_API_TOKEN` (Application.scala:256-257). The container definition passes no `secrets` and no token (modules/runtime/main.tf:186-217).
  - **Why it matters:** /readyz will keep returning 503 even after the production adapters exist, until the API token secret is wired into the task. The check message "Remove this check once production adapters exist" points the human at the wrong trigger.
  - **Fix:** mention the auth token in the message and comments. Track wiring the secret into the task as a security change for human approval.
  - **Owner:** infra-engineer.

- **MINOR-3:** a count of 0 is allowed, which is a looser reading of R1.
  - **Where:** variables.tf:460-471.
  - **Evidence:** the validations accept min = desired = max = 0 ("off") as well as 1. R1 says "Desired and max count 1".
  - **Why it matters:** this is a reasonable reading, since setting image_tag to null also gives "off", and the default is 1. It is still looser than the literal requirement.
  - **Fix:** the human should confirm that 0 is acceptable, or ask for `desired_count == 1 && max_count == 1`.
  - **Owner:** human decision, then infra-engineer.

- **NIT-1:** `use_spot = true` is still accepted for the single query-api.
  - **Where:** variables.tf:431.
  - **Why it matters:** a Spot interruption drops the in-memory jobs and idempotency records.
  - **Fix:** consider rejecting it.
  - **Owner:** infra-engineer.

- **NIT-2:** negative counts are accepted.
  - **Where:** variables.tf:460-471.
  - **Evidence:** min_count = -1 with desired = max = 0 passes all validations. This gap existed before this round.
  - **Owner:** infra-engineer.

- **NIT-3:** a comment about the grace period is inaccurate.
  - **Where:** modules/runtime/main.tf:284-286.
  - **Evidence:** the comment says health_check_grace_period_seconds is valid only for services behind a load balancer. Current ECS documentation says the grace period also applies to container health checks. The behaviour is unaffected because startPeriod = 60.
  - **Owner:** infra-engineer.

- **NIT-4:** the filed diff is incomplete.
  - **Where:** C:\Users\kalvi\scholarchain-infra\docs\agent-runs\phase-12\repair7.diff.
  - **Evidence:** it has no deletion hunks for modules/messaging/{main,outputs,variables}.tf. The deletion is confirmed on disk, and the report (line 77) mentions it.
  - **Fix:** a complete diff should be filed for provenance.
  - **Owner:** orchestrator.

- **NIT-5:** a cached file still lists the deleted module.
  - **Where:** C:\Users\kalvi\scholarchain-infra\infra\terraform\.terraform\modules\modules.json.
  - **Evidence:** it still lists `messaging`.
  - **Fix:** re-run init before `terraform test`.
  - **Owner:** orchestrator or human.

- **NIT-6 (process):** infra-engineer deleted a directory outside the worktree.
  - **Where:** report line 142.
  - **Evidence:** it ran `rm -r` on C:\Users\kalvi\AppData\Local\scratch-old-tf, which it says it had created by mistake.
  - **Why it matters:** this deletion was outside its artifact paths and outside the scratchpad.
  - **Fix:** the orchestrator should confirm nothing else was affected.

5. **UNVERIFIED**
- **Do all 33 runs pass?** In particular:
  - `ingress_probes_readyz_and_container_probes_healthz` passes even though the check fails without expect_failures (I expect a warning only).
  - `t.health_check[0].path` is known at plan time under the mock provider.
  - Command: `terraform -chdir=infra/terraform init -backend=false -input=false && terraform -chdir=infra/terraform test`. Expect 6 + 4 + 23 = 33 passed and 0 failed.
- **Formatting and validation:** `terraform -chdir=infra/terraform fmt -check -recursive` and `terraform -chdir=infra/terraform validate`. I only have infra-engineer's report of exit code 0 for these.
- **Script syntax:** `bash -n scripts/deploy/deploy.sh scripts/deploy/rollback.sh scripts/smoke/smoke-test.sh`.
- **Image assumptions:** that the eclipse-temurin:17.0.21_9-jre-based services image has /bin/bash built with /dev/tcp support. Command: `sbt dockerLocal`, then `docker run --rm --entrypoint /bin/bash scholarchain-services:<tag> -c 'exec 3<>/dev/tcp/127.0.0.1/1 ; echo $?'`. The connection error message must not say "No such file or directory".
- **Live behaviour (circuit breaker, rolloutState, target health):** this needs a human-approved deployment and cannot be checked offline.

6. **OWNERSHIP AUDIT**

| Path | Writer | Owner per docs/agents.md | Match |
|---|---|---|---|
| infra/terraform/{variables,main,outputs}.tf | infra-engineer | infra-engineer | OK |
| infra/terraform/environments/dev.tfvars | infra-engineer | infra-engineer | OK |
| infra/terraform/modules/{runtime,identity,network,observability,foundation}/** | infra-engineer | infra-engineer | OK |
| infra/terraform/modules/messaging/** (deleted) | infra-engineer | infra-engineer | OK |
| infra/terraform/tests/{root,identity_operators}.tftest.hcl | infra-engineer | infra-engineer | OK |
| scripts/deploy/{deploy,rollback}.sh | infra-engineer | infra-engineer (section 3, pending ratification) | OK |
| scripts/smoke/smoke-test.sh | infra-engineer | infra-engineer (section 3, pending ratification) | OK |
| docs/agent-runs/phase-12/repair7*.{diff,md} | orchestrator or infra-engineer (not established) | documentation-engineer under the proposed section 3 reading; ambiguous in the ratified cell | Not a code change. Ownership of agent-run records is still pending human ratification. |
| C:\Users\kalvi\AppData\Local\scratch-old-tf (deleted) | infra-engineer | none (outside the repo) | Flagged under NIT-6 |

7. **ROUTED OUT / BLOCKED-ON**
- MINOR-3 (whether a count of 0 is acceptable): the human decides.
- MINOR-1 and MINOR-2: security-group and secret wiring are security changes. infra-engineer drafts them and the human approves.
- NIT-4, NIT-5 and NIT-6: the orchestrator.
- I am not blocked.

VERDICT: APPROVE
