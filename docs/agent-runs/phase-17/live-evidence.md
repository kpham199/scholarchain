# Phase 17 live evidence (2026-11-30)

Written by the orchestrator from commands run in the human's AWS session (region us-east-2). Account ID, secret values and token contents are not recorded. Times are local (CST) unless marked UTC.

## Summary

| Step | Result |
|---|---|
| Base stack (130 resources, applied earlier by the human) | present; `terraform state list` showed 161 entries at 15:10 |
| Graph stage and upload (sunday-commands 3.1-3.6) | **done**: 129 files staged from `real-run-fb/run-9e270fd8e601...b53d`, 129 of 129 uploaded to `s3://<data bucket>/graph/runs/run-9e270fd8...b53d/`. `services_graph_run_id` set once in the local tfvars |
| Services deploy (human-run applies) | first apply `dev-c72988ef829e` 6 added / 2 changed / 0 destroyed; later applies at image tag `67701af` (see attempts). query-api: ACTIVE, 1 running, rollout COMPLETED |
| **Loader, `--graph-run run-9e270fd8... --stages neptune`** | **SUCCEEDED, exit 0, at 17:09 (task `9ea48235`, task definition `scholarchain-dev-loader:3`, image tag `67701af2355e`)**: `loader stage=neptune status=OK ... written=12153 rejected=0`, 12 tables loaded. The 9th attempt; the earlier 8 failed for the causes below |
| Load verification | DynamoDB `RunLedger`: 12 entries, all `COMPLETED`, 0 rejected, `written` summing to 12,153. Vertices 1,524 (Researcher 1,015, Institution 255, Work 223, Venue 31, Topic 0); edges 7,653 (COAUTHORED_WITH 5,396, AUTHORED 1,089, AFFILIATED_WITH 949, PUBLISHED_IN 219); vertex-property rows 2,976 (992 each in communities, components, researcher_metrics). 1,524 + 7,653 + 2,976 = 12,153. **A direct vertex or edge count query against Neptune was NOT run** (see below) |
| 3.11 re-plan after the load | `PLAN SUMMARY add=0 change=0 delete=0 replace=0`, "plan reports no changes" |
| query-api restart to read the Neptune manifest | `aws ecs update-service --force-new-deployment` at 17:09; new task `96aa9fab` read `graph/runs/run-9e270fd8.../load-manifests/neptune.json` from S3 at start-up (request in the task's debug log) and answers `GET /healthz` 200; service back to 1 deployment, rollout COMPLETED, running 1 |
| Neptune cluster | `available`, engine 1.4.8.1, serverless instance `scholarchain-dev-0` available |
| ECR scans | tags `c72988e` and `67701af`: CRITICAL none; HIGH 40, MEDIUM 61, LOW 6 for both images |
| Real query through query-api, `/readyz`, token smoke | **NOT RUN.** Ingress is off, ECS Exec is off (`enableExecuteCommand` false), and the ALB overlay (sunday-commands 5.1-5.7: self-signed certificate, ACM import, /32 rule, plan and apply) was not done in the time available |
| Direct Neptune vertex/edge count query | **NOT RUN.** Neptune has no path from outside the VPC |
| Cost so far | Cost Explorer returned about 0.00 USD for 2026-11-29 and 2026-11-30 (data lags up to 24 h). **UNVERIFIED as a real figure.** Cap 25 USD |

## Loader attempts (log group `/scholarchain/dev/ecs/loader`)

| # | Task (short) | Exit | Cause and fix |
|---|---|---|---|
| 1 | `ed6dae16` | 2 | `storage config:` required keys missing from the container environment. Fixed by commit `1fef90d` (six keys added to Terraform `container_environment`: Neptune query timeout and row limit, query-session TTL, vector batch size, retry attempts and backoff; dev values chosen by the orchestrator, awaiting human confirmation) |
| 2 | `94198121` | 1 | `snappy-java` could not extract `libsnappyjava.so` to `/tmp` (`Permission denied`): non-root user, read-only root, Fargate `/tmp` volume not writable (one-off overrides on the run, not infrastructure) |
| 3 | `e7d2c9e4` | 1 | `-Dorg.xerial.snappy.tempdir=/dev/shm`: file extracted but `UnsatisfiedLinkError` (`/dev/shm` is noexec; UNVERIFIED) |
| 4 | `b7df4c4c` | 1 | `-Dorg.xerial.snappy.purejava=true` is ignored by Parquet's snappy path; same `/tmp` error. Real fix in `1fef90d`: the loader image ships the library at `/opt/docker/native` and loads it with `-Dorg.xerial.snappy.lib.path` |
| 5 | `965366ac` | 1 | First run on the fixed image: staged 12 CSVs, then `POST /loader` reached Neptune (audit log: authenticated) but the reply took longer than the SDK 30 s socket timeout. Fixed by commit `67701af` (180 s for the Neptune writer client only) |
| 6 | `5096245f` | 1 | Rerun: S3 403 on the idempotent re-check of the already-written staging objects path. Staging keys cleared by the human |
| 7 | `837eb030` | 1 | Neptune answered `400: Unable to connect to s3 endpoint`. Cause: the Neptune security group had no egress rule. Fixed by commit `bf32c6e` (one rule, tcp 443 to the S3 gateway endpoint prefix list; human-applied) |
| 8 | `6f17f938` | 1 | S3 403 on the report object `load-run-5eecfe4564751011.json` left by attempt 7 at the same code version: the loader role has `s3:GetObject` on `bulk-load-staging/` but not on `reports/`, so its idempotent head-check is refused. The human deleted that one object |
| 9 | `9ea48235` | **0** | Succeeded |

## Findings carried to the report (not fixed)

1. **Reruns are not idempotent in this deployment.** The loader role has no `s3:GetObject` on the `reports/` prefix, so any rerun at the same code version fails on the head-check of its own earlier report object (attempt 8). Owner: infra-engineer (IAM, a security change) or storage-engineer (do not head-check, or tolerate 403). The human removed the staged objects and one report object by hand to get past it.
2. **The six storage keys and the snappy library were missing from the shipped design** (attempts 1-4). Fixed in `1fef90d`. The six values are dev defaults, not human-approved values.
3. **Neptune's security group had no egress** (attempt 7). Fixed in `bf32c6e`.
4. **The Cloud Map service showed a perpetual replacement** because the provider reads the empty `health_check_custom_config` block back as absent. Fixed in `ae648d7` with `ignore_changes`.
5. **deploy.sh scan gate** fails on an image with no CRITICAL key (treated as None). Known, to be fixed after teardown; scan counts were verified by hand.
6. **docker login via the Windows credential store** failed ("stub received bad data"); the known-good setup is the `.docker-ecr` helper config.
7. **The full `sbt check` has not run on commits `1fef90d` and `67701af`** (only targeted tests: `AwsAdapterSpec` 10 of 10 and `storage/Docker/stage`).

## What this means for the report

Live and shown: the services deploy from reviewed plans, the staged graph, a successful Neptune bulk load of 12,153 rows with 0 rejected (ledger-verified), the query-api task reading the load manifest at start-up and answering `/healthz`. Not shown: any answer from query-api, `/readyz`, a Neptune count query, Experiment D, the S3 Vectors stage, embeddings, or generation. All of those are NOT RUN.

## Teardown (2026-11-30, human-run; AWS CLI checks by the orchestrator at 18:53-18:55 local)

| Step | Result |
|---|---|
| Safeguard change (human-run, plan `dev-f25e703eace3`) | 0 added, 13 changed, 1 removed (the S3 Vectors deny-delete bucket policy); `cleanup_mode = true` live; Neptune deletion protection off, `skip_final_snapshot` true |
| Stack removal (human, own terminal: `cleanup.sh` refuses inside Claude Code) | done; the human reports `terraform state list` empty |
| Secrets Manager | the three `scholarchain/dev/*` secrets deleted by the human with no recovery window; `list-secrets` for the prefix returns none |
| Revert | the `cleanup_mode` commit was reverted (`1f5f377`); `dev.tfvars` has `cleanup_mode = false` again |
| Neptune snapshot | the human reports one automated snapshot (`rds:scholarchain-dev-2026-11-30-08-21`, 1-day retention) that expires on its own and was deliberately not deleted. **Not CLI-verified**: the Neptune and RDS snapshot listings returned nothing in the orchestrator's session |

CLI checks after the removal (all empty unless noted): NAT gateways (pending, available, deleting) none; Elastic IPs none; Neptune clusters none; ECS clusters none; ECR repositories none; DynamoDB tables none; scholarchain VPCs none; CloudWatch log groups with `scholarchain` none; KMS aliases with `scholarchain` none; security groups named `scholarchain-dev-*` none; active ECS task definitions none; S3: only the Terraform state bucket `scholarchain-tfstate-<acct>-use2` remains (1 object, kept on purpose as the state history; remove it by hand if wanted).

Not empty, and why: the KMS key `6de2e217...` is `PendingDeletion` (date 2026-12-30, the AWS minimum waiting period). **The resource-tagging query (`Project=scholarchain`) is NOT empty: at 18:59 local it returned 29 entries** (1 NAT gateway, 1 security group, 13 security-group rules, 2 VPC endpoints, 1 VPC flow log, 1 ECS cluster, 1 ECS service, 1 ECS task, 6 ECS task-definition revisions, 2 KMS keys). The services behind them report none: the direct queries above (NAT gateways, security groups, ECS clusters) return nothing, the task definitions are INACTIVE (AWS keeps those), and the 2 KMS keys are pending deletion. So these are lagging index entries and INACTIVE or pending-deletion records, not running resources. Re-check the tagging query later; it should drain on its own.

Cost: Cost Explorer lags up to 24 hours, so the final spend is **UNVERIFIED**; the 18:00 account budget reading was 1.824 USD of the 25 USD limit (UNVERIFIED as this project's own spend).
