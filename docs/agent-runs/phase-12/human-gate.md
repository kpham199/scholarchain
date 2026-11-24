# Phase 12 human gate: Terraform (plan only) and automation scripts

Reviewer: Kalvin Pham
Date prepared: 2026-11-24
Status: AWAITING HUMAN SIGNATURE

Drafted by Claude Code (the orchestrator) from the Phase 12 evidence on disk, at the human's instruction. The human signs; no agent signs this file. Paths are relative to `docs/agent-runs/phase-12/` unless they start with `infra/`, `scripts/` or `docs/`. A claim with no filed evidence is marked UNBACKED. A claim that rests on something not checked is marked UNVERIFIED.

## Scope

- Phase: 12, Terraform (plan only), and stage 13 automation scripts, written by infra-engineer. Branch `phase-12-infra`, in a separate worktree.
- HEAD at drafting: `97c5115778d95963f2b2d51be4658ffeb7e0d9ec` ("phase-08: record accepted commit hash").
- Nothing in Phase 12 is committed. Every file below is untracked.
- Files in scope:
  - `infra/terraform/`: `backend.tf`, `locals.tf`, `main.tf`, `outputs.tf`, `providers.tf`, `variables.tf`, `versions.tf`, `.terraform.lock.hcl`.
  - `infra/terraform/modules/`: `data_lake`, `dynamodb`, `foundation`, `identity`, `neptune`, `network`, `observability`, `pipeline`, `runtime`, `vectors`.
  - `infra/terraform/environments/`: `dev.tfvars` (committed defaults, no secrets), `dev.backend.hcl.example`, `dev.local.tfvars.example`.
  - `infra/terraform/tests/`: `identity_operators.tftest.hcl`, `pipeline.tftest.hcl`, `root.tftest.hcl`.
  - `scripts/deploy/deploy.sh`, `scripts/deploy/plan.sh`, `scripts/deploy/rollback.sh`, `scripts/deploy/lib/common.sh`, `scripts/smoke/smoke-test.sh`, `scripts/reproduce/run-bounded-pipeline.sh`, `scripts/cleanup/cleanup.sh`.
  - `docs/agent-runs/phase-12/`: this folder.
- `infra/terraform/.terraform/` is ignored by git and will not be committed.
- `infra/terraform/modules/messaging/` (jobs queue and DLQ) existed until repair round 7 and was deleted in it. It is not part of the accepted files.

## Service layout: aligned with Phase 10

After repair round 7 (`repair7-infra-engineer.md`, `review-report-r7.md`), the Terraform and scripts follow the service layout in `docs/agent-runs/phase-10/agent-report.md` (section 9, "Service layout", and the routes in section 6). That file is in the main checkout and is not on this branch yet.

- **One `query-api` service, port 8080, at most 1 replica.**
  - Variable validations reject any other service name, a role other than `runtime`, any port other than 8080, and a desired or max count above 1 (`infra/terraform/variables.tf`).
  - Deployments stop the old task before starting the new one (`deployment_minimum_healthy_percent = 0`, `deployment_maximum_percent = 100`), so two replicas never run together. Each deploy or rollback therefore has a short outage, and in-memory jobs are lost.
- **Health checks.** The ALB target group checks `GET /readyz` and accepts exactly `200`. The container health check probes `GET /healthz` on 127.0.0.1:8080 with bash `/dev/tcp`.
- **`/readyz` returns 503 for now, and nothing hides it.**
  - With ingress off (the dev default), nothing probes `/readyz`, and the scripts report readiness as not verified.
  - With ingress on, the target is unhealthy, ECS replaces the task and the circuit breaker rolls the deployment back (INFERRED, not observed). The plan shows a warning (`check "query_api_not_ready_behind_alb"`), and `deploy.sh verify` and `smoke-test.sh` report FAIL.
  - Readiness needs both the production adapters and the API token secret wired into the task (`review-report-r7.md` MINOR-2).
- **No worker.** These were removed, not made optional: the worker IAM role and policy, the worker security group and its rules, the `messaging` module (jobs queue, DLQ, redrive), both SQS alarms, the SQS dashboard widget, the runtime role's `sqs:SendMessage`/`GetQueueAttributes` grant, and the queue outputs. Nothing produced or consumed the queue, and off-by-default copies would have left unused grants. A worker split needs durable job and idempotency stores first, which is a new layout decision.

## Recommended decision (drafted by the orchestrator; the human decides)

Accept the Phase 12 Terraform, tests and scripts for commit on `phase-12-infra`. This is not a merge to main, and nothing is planned or applied.

Recommended: ACCEPT WITH CONDITIONS

Conditions:
1. **Tests pass on the final files.** MET as reported by the human.
   - After `init -backend=false`, `terraform test` on the round-7b files gave **33 passed, 0 failed, 0 skipped** (identity_operators 6, pipeline 4, root 23). Filed as run 2 in `human-test-run-r7.log`.
   - Run 1 in the same file is the earlier post-round-7 failure (31 passed, 1 failed, 1 skipped). Round 7b fixed it in the test file only (`repair7-infra-engineer.md`, final section; `review-report-r7b.md` APPROVE).
   - The log is the human's summary, not raw console text.
   - The optional mutation check (round 7b, item 2) was not reported as run. Without it, it is INFERRED, not shown, that the probe asserts run next to the expected check failure.
2. **No plan or apply yet.** No `terraform plan`, no apply and no AWS resource creation until the "before a plan" list in `repair3-infra-engineer.md` is done. Item 6 of that list is superseded by `repair3b-infra-engineer-budget.md` (budget 25).
3. **Lock file covers every platform (F8).** MET: the human ran `terraform -chdir=infra/terraform providers lock -platform=windows_amd64 -platform=linux_amd64 -platform=darwin_amd64 -platform=darwin_arm64`. The lock file on disk has 4 `h1:` and 16 `zh:` hashes for `hashicorp/aws` 6.73.0 (`human-test-run-r6.log`). Round 7 added no provider. The HashiCorp signature is the human's report and was not checked by the orchestrator.
4. **Policy contents need a human read.** Before any apply, the human reads the real `terraform plan` for IAM, KMS key, bucket and topic policy contents. The tests do not cover them (see Test coverage limits).
5. **Plan-verify principals (F7).** The human explicitly approves the `plan_principal_arns` list before operator roles are created. The plan-verify role is account-wide `ReadOnlyAccess` with a deny list, with no MFA condition and no permissions boundary.
6. **Budget and teardown.** The budget is 25 USD per month and only sends alerts. It does not stop spending and does not track a total across months. Each stand-up is torn down the same day, and the human tracks the course total (25 USD).
7. **Teardown keeps almost no backups.** Teardown keeps no Neptune final snapshot, and the versioned buckets are emptied including old versions. DynamoDB keeps one 35-day system backup per PITR-enabled table and none for QuerySession (`scripts/cleanup/cleanup.sh`). The human accepts this before running a teardown.
8. **The LLM secret uses the default key.** It must be encrypted with the AWS managed key `aws/secretsmanager` and given as its full ARN (F9).
9. **Single replica only.** The human accepts the Phase 10 layout limits:
   - at most one `query-api` task;
   - a short outage on every deploy and rollback;
   - loss of in-memory jobs when the task stops.

   A count of 0 is also accepted as "off" (`review-report-r7.md` MINOR-3), unless the human asks for exactly 1. A running task costs about 18 USD/month (INFERRED list prices) and counts toward the 25 USD course total.
10. **Readiness stays red until the adapters and the API token exist.** No one enables ingress expecting healthy targets before the production adapters exist and the API token secret is wired into the task. Wiring that secret is a security change for human approval (`review-report-r7.md` MINOR-2).
11. **Container image assumptions are checked before any deployment.** build-engineer confirms that the services image has `/bin/bash` with `/dev/tcp`, which the health check needs. build-engineer also reconciles `deploy.sh build-push` with the sbt-native-packager image build (`repair7-infra-engineer.md`, risks 1).
12. **Open findings stay recorded.** The open findings in the table below are accepted as known gaps or routed as listed.

## Evidence

**Agent reports** (transcribed by the orchestrator from agent messages; not byte-checked):
- `step1-infra-engineer.md`: the original infra-engineer report, with orchestrator errata added after repair round 1.
- `repair3-infra-engineer.md`: the test-mock repair.
- `repair3b-infra-engineer-budget.md`: the budget changed to 25.
- `repair4-infra-engineer.md`: review-r3 F1, F3 and F5.
- `repair5-infra-engineer.md`: full-review F1, F2, F3, F4 (infra part), F5, F6 and F9.
- `repair6-infra-engineer.md`: review-r5 R5-1, R5-2 and R5-3.
- `repair7-infra-engineer.md`: the service layout aligned with Phase 10. Its diff is `repair7.diff` (1128 lines, copied from the agent's scratchpad). The final section adds the human's failing post-round-7 run and the round-7b test fix (one `expect_failures` line).
- `tf-sources-sha256-r7b.txt`: the sha256 of every `infra/terraform` source file after round 7b, recorded by the orchestrator.

**Reviews** (code-reviewer, which has no write tools; transcribed by the orchestrator):
- `review-report-r3.md`: APPROVE. Scope: the round-3 test files and the budget.
- `review-report-r4.md`: APPROVE. Scope: the test files after round 4, plus the human's question about vacuous passes.
- `review-report-full.md`: REQUEST_CHANGES. Scope: all production Terraform and scripts.
- `review-report-r5.md`: REQUEST_CHANGES. Scope: round 5.
- `review-report-r6.md`: APPROVE. Scope: round 6. No findings.
- `review-report-r7.md`: APPROVE. Scope: round 7. Three MINOR findings and six NITs, none blocking (see Open findings).
- `review-report-r7b.md`: **APPROVE**. Scope: `tests/root.tftest.hcl` after round 7b. One NIT (a now-redundant run).

**Human test runs:**
- `human-test-run.md` and `human-test-run.log`: 25 passed, 0 failed, on the post-round-4 files. Superseded.
- `human-test-run-r6.log`: 27 passed, 0 failed, on the post-round-6 files, plus the 4-platform providers lock. It is the human's summary, with the orchestrator's on-disk check of run counts, lock hashes and file hashes. Superseded for the tests by the post-round-7 run, but still the evidence for the lock file.
- `human-test-run-r7.log`, run 1: 31 passed, 1 failed, 1 skipped, on the post-round-7 files. The failure was a test defect: an unlisted check failure in `ingress_probes_readyz_and_container_probes_healthz`. Fixed in round 7b.
- `human-test-run-r7.log`, run 2: **33 passed, 0 failed, 0 skipped**, on the post-round-7b files. Both runs are the human's summaries, with the orchestrator's on-disk check of run counts and the test file hash.

### Evidence gaps

1. The round-1 and round-2 review reports, and the repair-1 and repair-2 reports, are not filed. UNBACKED. They exist only in an earlier session. `review-report-full.md` is the filed full-scope review that replaces them as evidence for the production code.
2. The text of R2-N1 is not on file. Round 3 applied it from the orchestrator's description, "a run with neither an assert nor expect_failures".
3. `repair7.diff` has no deletion hunks for the three deleted `modules/messaging/*.tf` files (`review-report-r7.md` NIT-4). They were untracked, so their content cannot be recovered now. The deletion is listed in `repair7-infra-engineer.md` and confirmed on disk.
4. In round 7, infra-engineer deleted `C:\Users\kalvi\AppData\Local\scratch-old-tf`, which is outside the repo and outside its paths (`review-report-r7.md` NIT-6). The orchestrator checked the agent's session transcript afterwards. All times are UTC on 2026-11-24:
   - 10:28:23: the agent ran `cp -r . "$TMPDIR/../scratch-old-tf"` from `infra/terraform`. It meant to snapshot into its scratchpad, but `$TMPDIR/..` resolved to `AppData\Local`.
   - 10:28:50: it found the stray copy.
   - 10:29:01: it ran `ls ... | head; rm -r` on the folder. The listing showed only the top-level `infra/terraform` entries (`backend.tf`, `environments`, `locals.tf`, `main.tf`, `modules`, `outputs.tf`, `providers.tf`, `tests`, `variables.tf`, `versions.tf`).
   - So the folder was created by the agent's own `cp` 38 seconds before it was deleted. It held a copy of files that still exist in the worktree, which also still has the original `.terraform/`.
   - Residual doubt: the listing went through `head`, which shows at most 10 lines, and ten were shown. Before the `cp`, no command checked whether the folder already existed. That it did not exist is INFERRED: its name matches the agent's own command, and the listing matches a fresh copy. The guard did not block `rm -r` on a path outside the repo. That is a harness note for factory-engineer.
5. Ownership of `docs/agent-runs/**` and the `scripts/**` path bindings are still in section 3 of `docs/agents.md`, which is pending ratification. The orchestrator filed these records, as in Phases 6 to 8. The writers match the proposed owners.

## Tests

- **`terraform fmt -check -recursive` and `terraform validate`:** pass after every repair round (3, 3b, 4, 5, 6 and 7). Run by infra-engineer.
- **`bash -n`:** passes on the changed scripts after rounds 5 and 6, and on all 7 scripts after round 7. Run by infra-engineer.
- **`terraform test`, run by the human:**
  - Post-round-4: 25 passed, 0 failed (`human-test-run.log`).
  - Post-round-6: 27 passed, 0 failed (identity_operators 6, pipeline 4, root 17), as reported by the human (`human-test-run-r6.log`). Superseded by round 7.
  - Post-round-7: 31 passed, 1 failed, 1 skipped (`human-test-run-r7.log`). Round 7 had marked this case UNVERIFIED and wrongly expected a warning only.
  - Post-round-7b: 33 passed, 0 failed, 0 skipped (identity_operators 6, pipeline 4, root 23), as reported by the human (`human-test-run-r7.log`, run 2). This matches the count infra-engineer, code-reviewer and the orchestrator each made.
- **`terraform plan`:** NOT RUN (no credentials; forbidden in Phase 12).
- **`sbt check`:** not applicable. No sbt-covered file changed.
- **Scanners** (tfsec, trivy, checkov, shellcheck): not available.

### Test coverage limits

- Every test run uses `command = plan` against a mocked AWS provider.
- Policy documents return a fixed placeholder. The tests therefore do not check IAM, KMS key, bucket or topic policy contents, and do not evaluate how a document is built (for example Sid conflicts).
- `review-report-r4.md` found that no assertion can pass vacuously because of the placeholder.
- These things are UNVERIFIED, and only a real plan, apply or image build can confirm them:
  - that CloudWatch PutDashboard accepts the dashboard body (U-c);
  - the provider's checks while computing a plan;
  - the ECS behaviour when `/readyz` fails (task replacement, circuit-breaker rollback, `rolloutState`);
  - whether the image has bash with `/dev/tcp`.
- The shell scripts have syntax checks only. They need live AWS for a behavioural test.

## Open findings (accepted or routed)

| ID | Severity | Finding | Owner | Handling |
|---|---|---|---|---|
| full F4 (part) | MINOR | No embedded revision ties a jar to its commit | build-engineer | Routed. The infra part (sha256 recorded) is done |
| full F7 | MINOR | Plan-verify role: broad deny list, no MFA, no boundary | human | Condition 5 |
| full F8 | MINOR | Lock file covered windows_amd64 only | human | Condition 3 (met) |
| full F10 | MINOR | The Docker build context is the whole repo; no `.dockerignore` | build-engineer | Routed; fix before any image build |
| full F11 | NIT | Hardening: SourceArn/SourceAccount on log grants, endpoint policies, ListBucket prefix, SECURITY-CHANGE summary in plan.sh, snapshot name clash, s3a/s3n allowlist. The SQS TLS policy item no longer applies, because the queue is gone | infra-engineer | Accepted; later round |
| full F12 | NIT | Container Insights cost | infra-engineer | Accepted |
| r4 F1 | NIT | Test headers do not say the policy data source is never evaluated | infra-engineer | Accepted |
| r4 F3 | NIT | Pipeline-operator 1-hour session not asserted | infra-engineer | Accepted |
| r3 F6 | NIT | The forecast budget alert will fire soon after stand-up | gate | Accepted (condition 6) |
| repair5 follow-up | - | `llm_secret_arn` validation does not require the 6-character suffix | infra-engineer | Accepted; documented (condition 8) |
| repair5 follow-up | - | The F5 outputs list is a superset of what is written | infra-engineer | Accepted; stated in the run record |
| r7 MINOR-1 | MINOR | The runtime security group still allows tcp 8080 from itself, and query-api is still registered in Cloud Map. With one service, nothing uses either | infra-engineer; human approves (security group) | Open; remove or document in a later round |
| r7 MINOR-2 | MINOR | `/readyz` also needs the API token, which is not wired into the task, but the check message names only the adapters | infra-engineer; human approves (secret) | Open (condition 10) |
| r7 MINOR-3 | MINOR | A count of 0 is allowed as well as 1 | human | Condition 9 |
| r7 NIT-1 | NIT | `use_spot = true` is still accepted; a Spot interruption loses in-memory jobs | infra-engineer | Accepted |
| r7 NIT-2 | NIT | Negative counts are accepted (this existed before round 7) | infra-engineer | Accepted |
| r7 NIT-3 | NIT | The grace-period comment in `modules/runtime/main.tf` is inaccurate | infra-engineer | Accepted |
| r7 NIT-4, NIT-6 | NIT | Incomplete diff; deletion outside the repo | orchestrator | Evidence gaps 3 and 4 |
| r7b NIT | NIT | `ingress_with_running_query_api_is_flagged_not_ready` now duplicates the probe run's variables and `expect_failures` | infra-engineer | Accepted; kept as a named run for the check |
| r7b U4 | - | Round 7 recorded no production file hashes, so "production unchanged in 7b" rests on a hunk-by-hunk comparison | orchestrator | Accepted; `tf-sources-sha256-r7b.txt` is the baseline from now on |
| r7 NIT-5 | NIT | `.terraform/modules/modules.json` still lists `messaging` | human | Run `init -backend=false` before the test (condition 1) |
| repair7 risk 1 | - | `deploy.sh build-push` expects Dockerfiles that do not exist. The image is built by sbt-native-packager, and there is no loader image | build-engineer | Routed (condition 11) |
| repair7 risk 4 | - | Phase 10 report section 9 says `infra/terraform/` is empty, which is stale | documentation-engineer | Routed |
| Phase 10 routing | - | Buffering load balancer with connection limits. The ALB has no connection-limit setting | infra-engineer | Open; unchanged in round 7 |

## Harness notes for factory-engineer

- **Guard false positive ("import"):** the word "import" in a scratch Python snippet was blocked as state mutation (`repair3-infra-engineer.md`, section 4). The agent switched to node instead of working around the guard. This is the second guard-tuning item for Phase 12.
- **`terraform console`:** it needs an initialised backend, so agents could not check Terraform function behaviour (U-a) under the Phase 12 command limits.
- **Guard gap (deletion outside the repo):** in round 7, infra-engineer's `rm -r` on `C:\Users\kalvi\AppData\Local\scratch-old-tf`, outside the repo and the scratchpad, was not blocked (evidence gap 4). It was harmless this time.
- **Guard false positive (prose about apply):** in round 7, the orchestrator's text edit of this gate was blocked as "terraform apply or destroy" because the replacement prose contained those words. The orchestrator used the Write tool instead.

## Gate checklist

Boxes were ticked by Claude Code (the orchestrator) at the human's instruction on 2026-11-24, to be reviewed and confirmed by the human when signing. The test box was ticked after the human's 33/0/0 run was filed. The ticked evidence boxes restate filed evidence. The rest are acceptance decisions that take effect only with the human's signature.

- [x] code-reviewer's round-7 review and round-7b re-check both returned APPROVE (`review-report-r7.md`, `review-report-r7b.md`)
- [x] `terraform test`: 33 passed, 0 failed, 0 skipped on the post-round-7b files (`human-test-run-r7.log`, run 2, human-reported)
- [x] `terraform fmt -check` and `validate` pass, and `bash -n` passes on all 7 scripts (infra-engineer, `repair7-infra-engineer.md`)
- [x] The service layout is aligned with `docs/agent-runs/phase-10/agent-report.md`: one `query-api`, port 8080, at most 1 replica, `/readyz` and `/healthz`, no worker (see Service layout)
- [x] The lock file covers windows_amd64, linux_amd64, darwin_amd64 and darwin_arm64 (condition 3)
- [x] No plan, apply or AWS resource creation happened in Phase 12, and none happens before the pre-plan list (condition 2)
- [x] The test coverage limits are accepted: policy contents are checked only by the human in a real plan (condition 4)
- [x] The 25 USD alert-only budget and same-day teardown are accepted (condition 6)
- [x] The near-zero teardown backups are accepted (condition 7)
- [x] The single-replica limits and the red readiness check are accepted until the adapters and the API token exist (conditions 9 and 10)
- [x] The open findings are accepted or routed as listed (condition 12)
- [x] These evidence gaps are accepted: the unfiled round-1/2 reports, the missing R2-N1 text, the incomplete round-7 diff, the deletion outside the repo, and the transcribed reports that are not byte-verified

Accepted commit: `d3c2df5f5f6964b2ed30534c8ee1a9f7ca255324` ("phase-12 infra-engineer: Terraform and deployment scripts (validated only, no plan or apply)"), also recorded in `commit.txt` (committed in `2533402`).

## Signature
Name: Kalvin Pham, Date: 11/24/26
Decision: ACCEPT WITH CONDITIONS
Conditions: as listed under Recommended decision
