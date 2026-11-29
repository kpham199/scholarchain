# Pre-flight checklist before the Sunday deploy (DRAFT)

Status: DRAFT, written by documentation-engineer on 2026-11-28. **Not run.** The human runs every command, from the repository root, in their own terminal, with their own read-only AWS profile (Region `us-east-2`, `infra/terraform/environments/dev.tfvars:15`). Every command below only reads, except where a row says otherwise (T5 and W2 write local files; W3 executes a state). File the results in `docs/agent-runs/` (13b condition 3, `docs/agent-runs/phase-13b/human-gate.md:9`), **redacted**: replace account IDs, ARNs, secret names, IP addresses and e-mail addresses with `<redacted>` before filing, because raw AWS output is account-identifying.

Rule: one NO-GO stops the deploy until it is fixed or the human records a decision to proceed.

## 1. Repository state

| # | Command | Expected | GO / NO-GO |
|---|---|---|---|
| R1 | `git status --porcelain` | empty | NO-GO if anything is listed: `deploy.sh` refuses a dirty tree except for `verify` (`scripts/deploy/deploy.sh:60`), `plan.sh` refuses uncommitted `infra/terraform` changes (`plan.sh:27`) |
| R2 | `git rev-parse HEAD` | the commit named in the deployment approval and in the tested run record | NO-GO if different (`.claude/commands/deploy.md:16,19`) |
| R3 | `sha256sum load-tests/experiment-d/manifest.txt` | the `sha256=` value in the signed `APPROVED-EXPERIMENT ... env=dev` gate line | NO-GO if different or no gate line (`needs-human.md:23`) |
| R4 | `sha256sum load-tests/experiment-d/run-load-d.sh load-tests/experiment-d/collect-load-d.sh load-tests/experiment-d/questions.txt`, then `grep -E '^(script_sha256\|collector_sha256\|dataset_sha256):' load-tests/experiment-d/manifest.txt` | each file's hash equals the matching value in the **committed, approved** manifest (`script_sha256`, `collector_sha256`, `dataset_sha256`) | NO-GO on any difference. Do not compare against hashes copied into this document: the collector and manifest are still changing (uncommitted at writing) |
| R5 | (a) `git log --all -p \| grep -ciE "aws_secret_access_key\|secret_access_key *="`; (b) `git log --all -p \| grep -iE "secret_access_key *= *[A-Za-z0-9/+]{40}"`; (c) `git ls-files \| grep -iE "(^\|/)\.env\|credentials\|\.pem$\|\.key$\|id_rsa\|\.p12$\|\.pfx$"` | (a) NOT 0: the name appears on purpose (guard patterns, redaction lists, test canaries, reports, these checklists); review each hit. (b) prints nothing. (c) empty, or `*.example` placeholders only (`needs-human.md:15-18`) | NO-GO if an (a) hit is a value rather than a pattern, name or dummy, if (b) prints anything, or if (c) lists a non-placeholder file. Add the result to `docs/agent-runs/phase-17/secret-scan.md` |

(In the table, `\|` stands for a plain `|`.)

## 2. Terraform

| # | Command | Expected | GO / NO-GO |
|---|---|---|---|
| T1 | `terraform version` | 1.10 or later | NO-GO below 1.10 (`scripts/check.sh:46`; S3 lock files need 1.10, `infra/terraform/backend.tf:11`) |
| T2 | `terraform -chdir=infra/terraform fmt -check -recursive` | no output, exit 0 | NO-GO on any file listed |
| T3 | `bash scripts/check.sh --skip-sbt` | `==> CHECK terraform-fmt PASS`, `terraform-init PASS`, `terraform-validate PASS`; overall exit 4 (PARTIAL, because sbt is skipped) | NO-GO on any FAIL (`check.sh:27-30,40-41`). Uses `init -backend=false` in a throw-away directory (`check.sh:5-7`) |
| T4 | `aws s3api head-bucket --bucket <state bucket from your backend.hcl>` | exit 0 | NO-GO: the state bucket is not managed by this Terraform (`cleanup.sh:59`) |
| T5 | `scripts/deploy/plan.sh dev` (**the human runs it**) | `==> PLAN FILE` line; full plan; summary of DESTRUCTIVE and SAFETY-REDUCING lines (`plan.sh:26-40`) | NO-GO on any unexpected DESTRUCTIVE or SAFETY-REDUCING line, or on the account check. Not purely read-only: it does not change state or infrastructure, but it runs `terraform init` (writes `infra/terraform/.terraform/`), takes an S3 lock file in the state bucket for the plan's duration (`use_lockfile = true`, `environments/dev.backend.hcl.example:15`), and writes a git-ignored plan file under `infra/terraform/plans/` (`plan.sh:35,42`) |

## 3. AWS (read-only)

| # | Command | Expected | GO / NO-GO |
|---|---|---|---|
| W1 | `aws sts get-caller-identity` | the dev account and your intended role | NO-GO on the wrong account (`plan.sh:30-32`) |
| W2 | `aws emr describe-release-label --release-label emr-spark-8.1.0 --region us-east-2 > docs/agent-runs/phase-17/logs/emr-describe-release-label.txt 2>&1` (EMR step 0, human decision 2026-11-28; force-add the file). **Not purely read-only:** the AWS call only reads, but the redirect writes a log file into the repository | an application list in the log file | A failed or unavailable label is recorded evidence, not a blocker. If Hadoop is not listed, record that MapReduce availability on this label is UNVERIFIED (`docs/agent-runs/phase-13b/human-gate.md:9,90`). EMR steps after step 0 are BLOCKED by B1-B6 (`scripts/reproduce/steps/README.md:13-22`). Not a blocker for Experiment D, which uses A8(b) |
| W3 | `aws stepfunctions test-state ...` | **flagged: not read-only.** | Listed in `phase-13b/human-gate.md:9`. It is not a get or describe call. It executes the state definition it is given; for a Task state it calls the integrated service for real (INFERRED from the AWS API description, not checked against current docs here). It is expected to be refused by a read-only profile and by the read-only `aws-api` server (INFERRED). Recommended: run it only on Pass or Choice states that hold the JSONata validation (no Task state), with your own credentials, or leave the JSONata check UNVERIFIED. The exact arguments are not in any repository script: UNVERIFIED |
| W4 | `aws service-quotas list-service-quotas --service-code fargate --region us-east-2` | an On-Demand vCPU quota of at least 1.5 (3 tasks x 0.5 vCPU, overlay `:5`; `load-tests/README.md:114`) | NO-GO if lower. The quota name is INFERRED |
| W5 | `aws service-quotas list-service-quotas --service-code elasticloadbalancing --region us-east-2` | room for 1 more Application Load Balancer | NO-GO if at the limit. Quota name INFERRED |
| W6 | `aws budgets describe-budgets --account-id <id>` | before the first apply: no ScholarChain budget (Terraform creates it, `modules/foundation/main.tf:132-137`); after: limit 25 USD (`dev.tfvars:25`) | NO-GO if an existing budget already shows spend that leaves less than the 7.81 USD run bound (INFERRED worst case) under the 25 USD course cap (`load-tests/README.md:27,138`) |
| W7 | `aws secretsmanager describe-secret --secret-id <arn> --region us-east-2`, once per ARN (Voyage, Anthropic, API token) | name and ARN; no `DeletedDate` | NO-GO if missing or scheduled for deletion. Never run `get-secret-value`; the read-only role has no `secretsmanager:GetSecretValue` (`docs/agents.md` section 9). The guard may block this command for agents; the human runs it |
| W8 | `aws acm describe-certificate --certificate-arn <arn> --region us-east-2`, for the self-signed certificate imported in runbook-sunday A9 C2 | `Status: ISSUED` (for an imported certificate this is INFERRED), and the domain name equal to the `--name` given to `make-selfsigned-cert.sh` (default `scholarchain-dev.internal`, `make-selfsigned-cert.sh:32-33`) | NO-GO if not issued or the name differs: the window needs it (`dev.experiment-d.tfvars.example:76`). The certificate and DNS name are outside Terraform by the human's A9 exception (`make-selfsigned-cert.sh:6-12`) |
| W8b | Confirm the Voyage host from the key's own documentation (no command; read the provider's documentation for your key) | the documented API host equals the embedding-provider host in the committed config | NO-GO for any query or loader step if different: the host and wire formats are UNVERIFIED (`phase-13b/human-gate.md:9,91-94`). Record where you checked, redacted |
| W9 | `aws --version` | AWS CLI v2 | NO-GO if `put-object --if-none-match` is unsupported (`deploy.sh:33-34`); the minimum version is UNVERIFIED |
| W10 | Your own principal's permissions for A8(b) S5 and S9 (no command; check your IAM policy) | `s3:PutObject` on the data bucket's `graph/` prefix, `kms:GenerateDataKey` on the data-bucket key (`modules/data_lake/main.tf:63-71`), and `ecs:RunTask` for the loader (INFERRED) | NO-GO for A8(b) if any is missing. No Terraform operator role grants the graph-prefix write (`modules/identity/operators.tf:201-205`, `:321-325`) |

## 4. Local tools

| # | Command | Expected | GO / NO-GO |
|---|---|---|---|
| L1 | `docker version` | both Client and Server sections (daemon running) | NO-GO for `build-push` (`deploy.sh:61`). First real build UNVERIFIED (`phase-13b/human-gate.md:9`) |
| L2 | `df -h .` | free space for sbt, Docker images and staged contexts | no figure is recorded in the repository: human judgment |
| L3 | `java -version` | JDK 17 (the er-gold runs used 17.0.21.1, `docs/agent-runs/phase-16/er-gold-runs/*/raw/evaluation-raw.txt:1`) | NO-GO if not 17 (`scripts/check.sh:45`) |
| L4 | `sbt --version` | sbt 1.13.1 for this project (`project/build.properties`) | NO-GO if sbt is missing |
| L5 | `jq --version` | prints a version | NO-GO: `plan.sh`, `deploy.sh`, `rollback.sh`, `smoke-test.sh`, `cleanup.sh` all require jq (headers); jq was missing on the local machine earlier (`docs/runbook.md` step 5.3) |
| L6 | `bash --version`, `curl --version`, `date --version`, `timeout --version` | bash 4.4 or later; curl present; GNU date; GNU or uutils timeout | NO-GO otherwise (`check.sh:43-45`; `load-tests/README.md:17`) |
| L7 | `echo "${CLAUDECODE:-unset}"` in the terminal you will use | `unset` | the human-only scripts refuse when `CLAUDECODE=1` (`collect-scale-window.sh:7-8`; `query-smoke.sh:5-6`; `cleanup.sh:9-10`) |
