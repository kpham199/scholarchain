# Phase 12, full-scope review of production Terraform and scripts: code-reviewer report

Filed by the orchestrator, verbatim, as returned by code-reviewer on 2026-11-23. Nothing below the line was edited.

**Review scope (from the orchestrator brief):** this is a full review of the Phase 12 production change: `infra/terraform/*.tf`, `.terraform.lock.hcl`, `modules/**`, `environments/**` and `scripts/**`. It was requested because the earlier full-scope review (round 2, from a previous session) is not filed. The test files were excluded because `review-report-r3.md` and `review-report-r4.md` already cover them.

**Orchestrator note (not part of the agent's report):** the orchestrator checked with Grep that `modules/observability/dashboard.tf:10` builds the first widget's `metrics` from `flatten([for k, s in var.ecs_service_names : ...])`, as F1 states. The orchestrator did not check whether CloudWatch rejects an empty list (U1).

---

## Phase 12 infrastructure review (read-only, full scope)

**STATUS:** COMPLETE. I read every in-scope file. I ran nothing: I have no shell, and the GitHub, terraform and aws-api MCP servers did not connect. None of them was needed.

**REQUEST:** Full review of the untracked Phase 12 work on branch `phase-12-infra` (base 97c5115):
- `infra/terraform/*.tf` and `.terraform.lock.hcl`
- `infra/terraform/modules/**` (all 11 modules)
- `infra/terraform/environments/{dev.tfvars, dev.backend.hcl.example, dev.local.tfvars.example}`
- `scripts/deploy/{deploy.sh, plan.sh, rollback.sh, lib/common.sh}`, `scripts/smoke/smoke-test.sh`, `scripts/reproduce/run-bounded-pipeline.sh`, `scripts/cleanup/cleanup.sh`

I did not re-review the test files.

**VERDICT (recommendation only; the human decides):** CHANGES-REQUIRED. F1 is the one change I recommend before the first apply. Everything else is MINOR or NIT and can be tracked.

---

### Findings

**F1 — MAJOR — Correctness: the dashboard will probably fail the first apply at dev defaults**
- **Where:** `infra/terraform/modules/observability/dashboard.tf:6-14`, together with `modules/runtime/main.tf:17-18` and `outputs.tf:5`.
- **Evidence:**
  - At dev defaults `image_tag = null`, so `local.services = {}` and `module.runtime.service_names = {}`.
  - The first widget's `metrics = flatten([for k, s in var.ecs_service_names : ...])` is therefore `[]`.
  - My understanding of the CloudWatch dashboard body schema is that a metric widget needs at least one metric. PutDashboard then rejects the body with an error like "dataPath /widgets/0/properties/metrics … Should NOT have fewer than 1 items".
- **Why it matters:**
  - Plan cannot catch this, and neither can the mocked `terraform test` run.
  - The first apply would fail part-way, leaving the dashboard uncreated and the run reported as failed.
- **Fix:** only add the ECS widget when `length(var.ecs_service_names) > 0`, the same way the pipeline and ingress widgets are already conditional. Consider the same guard for any other widget whose metric list can be empty.
- **Confidence:** this comes from my knowledge of the dashboard schema and is not tested here. See UNVERIFIED U1.
- **Owner:** infra-engineer.

**F2 — MINOR — Correctness: ECS service and ALB listener rule are created in the wrong order when ingress is on**
- **Where:** `infra/terraform/modules/runtime/main.tf:242` (`depends_on = [aws_lb_listener.https]`).
- **Evidence:**
  - The service attaches `aws_lb_target_group.this[...]`.
  - That target group is linked to the load balancer only through `aws_lb_listener_rule.this` (`ingress.tf:60`), which the service does not depend on.
  - ECS CreateService can fail with "target group … does not have an associated load balancer" if the rule is created later.
- **Why it matters:** when ingress is first enabled, the first apply can fail. A second apply would succeed. Ingress is off by default.
- **Fix:** add `aws_lb_listener_rule.this` to `depends_on`.
- **Owner:** infra-engineer.

**F3 — MINOR — Provenance/correctness: `publish-jobs` overwrites a jar that has no checksum metadata**
- **Where:** `scripts/deploy/deploy.sh:141-147`.
- **Evidence:**
  - If an object already exists at `jobs/<sha>/<name>.jar` without `x-amz-meta-sha256`, `head-object` returns `None`.
  - The script then falls into the upload branch and overwrites the object. This contradicts the header ("a different one at the same key is refused", line 23).
  - The check-then-put sequence also leaves a race window.
- **Why it matters:** the pipeline's code-provenance claim ("only code published under jobs/<codeVersion>/ can run", `modules/pipeline/main.tf:25-27`) assumes those objects never change.
- **Fix:**
  - Refuse when `remote == "None"`.
  - Upload with `aws s3api put-object --if-none-match '*'`, which makes the write conditional.
- **Owner:** infra-engineer.

**F4 — MINOR — Provenance: nothing ties a published jar to the commit it is filed under**
- **Where:** `scripts/deploy/deploy.sh:122-148` and `scripts/reproduce/run-bounded-pipeline.sh:172-182`.
- **Evidence:**
  - `publish-jobs` uploads any local file at `--jar name=path` under `jobs/<HEAD sha>/`. The clean-tree check does not show the jar was built from HEAD.
  - `run-bounded-pipeline.sh` checks only that the object exists. It does not compare the recorded sha256 with anything, and the run record does not include jar checksums.
- **Why it matters:** CLAUDE.md requires the code version to be recorded for every data transformation. Here the code version is asserted by the object path, not proven.
- **Fix:**
  - Record each jar's sha256 (from object metadata) in the run record.
  - Ideally, require jars produced by the build-engineer packaging with an embedded revision.
- **Owner:** infra-engineer (scripts), with build-engineer for an embedded jar revision.

**F5 — MINOR — Provenance: the run record names no output locations**
- **Where:** `scripts/reproduce/run-bounded-pipeline.sh:200-230`.
- **Evidence:** the record includes inputs, code version, parameters (the rendered `executionInput`), status and the record's own URI. It has no explicit field for output locations; those appear only inside the free-form step args.
- **Why it matters:** CLAUDE.md lists the output location as a required provenance field.
- **Fix:** add an `outputs` field, for example the step args URIs under the data bucket's output prefixes, or a list declared in the steps file.
- **Owner:** infra-engineer.

**F6 — MINOR — Data safety: teardown keeps no final backup**
- **Where:** `modules/neptune/main.tf:63` (`skip_final_snapshot = var.cleanup_mode`), with the procedure in `scripts/cleanup/cleanup.sh:35-45`.
- **Evidence:**
  - The documented teardown applies `cleanup_mode = true` first, so the destroy never takes a Neptune final snapshot.
  - Neptune automated backups and DynamoDB PITR backups go away with their resources.
  - `force_destroy` empties the versioned buckets, including old versions.
- **Why it matters:** the human signs off on this data destruction. They should know that nothing is retained after teardown. The script lists this, at line 127, but only in passing.
- **Fix (choose one):** separate "skip final snapshot" from `cleanup_mode` (keeping a snapshot costs only storage), or state the consequence prominently in the cleanup output.
- **Owner:** infra-engineer.

**F7 — MINOR — Security: the plan-verify role is a broad denylist with no session hardening**
- **Where:** `modules/identity/operators.tf:33-64, 106-142`.
- **Evidence:**
  - The role combines AWS managed `ReadOnlyAccess` with a hand-written deny list. The author marks completeness as UNVERIFIED.
  - Its trust policy has no conditions: no MFA and no `sts:ExternalId`/`aws:PrincipalArn` narrowing beyond the principal list.
  - No operator role has a permissions boundary.
  - `ReadOnlyAccess` also lets the role list object keys in every bucket, including the data bucket (only `GetObject` is denied).
- **What is sound:** the role has no mutating action. It can write only `<key>.tflock` and cannot write state, so it cannot apply.
- **Why it matters:** this is an account-wide configuration read for whoever is listed in `plan_principal_arns`, and it is a security change that needs human escalation.
- **Fix:** the human approves the principal list explicitly. Consider adding MFA or source conditions to the trust policy.
- **Owner:** infra-engineer (draft); human (approval).

**F8 — MINOR — Reproducibility: the lock file covers one platform**
- **Where:** `infra/terraform/.terraform.lock.hcl:8`.
- **Evidence:** it has one `h1:` hash (windows_amd64). On linux or darwin, `terraform init` adds a hash, the tree becomes dirty, and `sc_require_clean_tree` (`common.sh:114-129`) refuses `plan.sh`. That refusal message is documented.
- **Fix:** the human runs `terraform providers lock` for all four platforms before committing.
- **Owner:** infra-engineer (lock file); human (run).

**F9 — MINOR — Security: runtime role cannot decrypt an LLM secret that uses a customer key**
- **Where:** `modules/identity/main.tf:239-246`.
- **Evidence:** the runtime role gets `GetSecretValue` on `llm_secret_arn`, but `kms:Decrypt` only on the data key.
- **Why it matters:** if the human encrypts the secret with a customer managed key, runtime reads fail. The aws/secretsmanager default key works. Also, an ARN without the 6-character suffix still passes the variable validation; for the IAM resource match the human should supply the full ARN.
- **Fix:** document it, or add an optional `llm_secret_kms_key_arn` variable.
- **Owner:** infra-engineer.

**F10 — MINOR — Supply chain/secrets: the image build context is the whole repository**
- **Where:** `scripts/deploy/deploy.sh:80-83` (`docker build … .`).
- **Evidence:** git-ignored local files go into the context, for example `infra/terraform/plans/*.tfplan`, which hold the account ID and alert emails from the local tfvars. A Dockerfile with `COPY . .` would bake them into images.
- **Fix:** add `.dockerignore` and keep Dockerfiles explicit, or use per-image context directories.
- **Owner:** build-engineer (packaging and `.dockerignore`), routed through the orchestrator.

**F11 — NIT — Hardening (all infra-engineer):**
- `data_lake/main.tf:211-224`: the S3 server-access-log grant has no `aws:SourceArn` condition.
- `data_lake/main.tf:266-274`: the `logdelivery.elasticloadbalancing` grant has no `aws:SourceAccount` condition.
- `network/main.tf:147-154`: the gateway endpoints have no endpoint policy (data perimeter).
- `messaging/main.tf`: the SQS queues have no TLS-only queue policy.
- `operators.tf:74-78, 226-232, 340-347`: the state-bucket `s3:ListBucket` grants have no `s3:prefix` condition.
- `scripts/deploy/plan.sh:142-182`: the SAFETY-REDUCING summary does not flag IAM, KMS-policy or security-group changes, which are escalation triggers. Consider a `==> SECURITY-CHANGE` line.
- `neptune/main.tf:64`: the fixed `final_snapshot_identifier` clashes if a second teardown follows a first one made without cleanup mode.
- `run-bounded-pipeline.sh:169`: the URI allowlist scans only `s3://`, so `s3a://` and `s3n://` are not checked. This is a convenience check; IAM is the real control.

**F12 — NIT — Cost:**
- `runtime/main.tf:86-89`: Container Insights is enabled. The cost is small, but it is non-zero.

---

### Checked and found sound

- **IAM**
  - Workload roles have no wildcard actions on data stores. Resource `*` appears only where the API offers nothing narrower, and those uses are justified.
  - `iam:PassRole` is scoped to exact role ARNs with `iam:PassedToService`.
  - Service trust policies carry `aws:SourceAccount` (ECS, EMR, Step Functions). The Neptune loader is the documented exception, behind an opt-in toggle.
  - RunJobFlow is tag-conditioned.
  - Deployment and pipeline-operator roles have no IAM, state-write or delete rights.
- **KMS**
  - Root administration is present, so there is no lockout risk. Rotation is on and the deletion window is 30 days.
  - Service grants are condition-scoped: S3 Vectors indexing, Logs, and the alarm publishers.
  - The data key covers S3 data and artifacts, DynamoDB, Neptune, S3 Vectors, SQS and EMR at rest. The ops key covers logs and SNS. The log bucket and ECR use SSE-S3; this is documented and required for ALB log delivery.
- **S3**
  - Public access is fully blocked, BucketOwnerEnforced is set, and there are TLS-only deny policies.
  - The data and artifacts buckets have versioning and noncurrent-version expiry. `force_destroy` is on only in `cleanup_mode`.
- **Network**
  - The default security group is emptied. Security groups reference each other; the only CIDR rules are HTTPS egress and optional ALB 443 from approved CIDRs.
  - The data subnets have no default route.
  - NAT defaults to a single gateway; interface endpoints are off.
- **Stateful resources**
  - DynamoDB and Neptune deletion protection, and the S3 Vectors deny-delete policy, are lifted only by `cleanup_mode`.
  - Neptune uses IAM auth, KMS, an audit log to a KMS-encrypted log group, and 7-day backups.
  - The ALB has TLS 1.2+, drops invalid headers, writes access logs and has deletion protection.
- **Pipeline**
  - JSONata input validation runs before any cluster is created.
  - Jars come only from `jobs/<sha>/`. There is no shell command or main class taken from the input.
  - Every failure path terminates the cluster, with retries, and EMR idle auto-termination is the backstop.
  - The loader runs a pinned task definition revision.
  - Step Functions logging excludes execution data.
- **Scripts**
  - All use `set -euo pipefail` and an ERR trap. Environment is restricted to `dev`. `TF_VAR_*`, `TF_CLI_ARGS*` and `TF_WORKSPACE` are refused, and only the default workspace is used.
  - Human-local files must be outside the repository, and leftover placeholders are refused.
  - The script checks the AWS account against state, and the provider's `allowed_account_ids` is required.
  - No script runs apply or destroy. `cleanup.sh` is human-only: it checks `CLAUDECODE`, prints the apply command (which the guard blocks for agents), requires three exact confirmations plus an applied `cleanup_mode`, and only writes a `plan -destroy` file.
  - Variables are quoted throughout, and there are no destructive AWS CLI calls.
- **Secrets**
  - A Grep for 12-digit IDs, email addresses, AKIA/ASIA keys and `secret=`/`password` found nothing in the in-scope paths. The only hit is `--password-stdin` in the ECR login, which is fine.
  - `.example` files contain only `<...>` placeholders. The LLM secret is referenced by ARN only.
- **Module boundaries:** N/A. There is no sbt module change, and Terraform/scripts sit outside the module table in CLAUDE.md.

---

### UNVERIFIED

- **U1 (F1):** I could not confirm that CloudWatch rejects an empty `metrics` array. Plan cannot show it and PutDashboard is a mutating call. It is confirmed only by a human apply at dev defaults, or by the human checking the CloudWatch dashboard body schema docs. Rendered body to inspect: `terraform -chdir=infra/terraform console` → `jsondecode(module.observability...)`, or `terraform show -json <plan>` and look at `dashboard_body`.
- **U2:** I could not confirm that `ReadOnlyAccess` includes S3 Vectors read actions (`s3vectors:GetVectorBucket`, `GetIndex`, `GetVectorBucketPolicy`, `ListIndexes`). If it does not, `plan.sh` (refresh) and `smoke-test.sh` (`get-index`) fail closed under the plan-verify role. Verify with `aws iam get-policy-version --policy-arn arn:aws:iam::aws:policy/ReadOnlyAccess --version-id $(aws iam get-policy --policy-arn arn:aws:iam::aws:policy/ReadOnlyAccess --query Policy.DefaultVersionId --output text)` and search for `s3vectors`.
- **U3:** I could not run `terraform plan`; it needs human credentials. Command: `bash scripts/deploy/plan.sh dev`.
- **U4:** The JSONata rules and the full state machine definition were not executed. Read-only check: `aws stepfunctions validate-state-machine-definition --definition file://<rendered>`.
- **U5:** These are the author's own open items; I could not confirm them from code:
  - whether EMR adds egress to the empty EMR-managed security groups
  - whether `PutManagedScalingPolicy` and tag conditions work during RunJobFlow
  - whether Neptune bulk load sends `aws:SourceAccount`
  - whether a vector bucket policy is evaluated for requests on its indexes
  - whether Neptune and ECS reuse the pre-created log groups
- **U6:** I did not re-run the guard behaviour for `cleanup.sh` (agents refused because of the printed "apply"). Per the errata it is INFERRED and untested. Test: an agent session running `bash scripts/cleanup/cleanup.sh dev` should be denied by `.claude/hooks/guard-dangerous.sh`.
- **U7:** No `sbt check` is needed, because no file it covers changed. The `terraform test` result (25 passed, 0 failed) is the human's run filed in `docs/agent-runs/phase-12/human-test-run.log`; I did not re-run it.

---

### OWNERSHIP AUDIT

| Path | Writer | Owner per docs/agents.md | Result |
|---|---|---|---|
| `infra/terraform/**` (root `.tf`, `modules/**`, `environments/**`, `.terraform.lock.hcl`) | infra-engineer | infra-engineer (section 2: `infra/terraform/**`) | OK |
| `scripts/deploy/**` (including `lib/common.sh`) | infra-engineer | infra-engineer (section 2 cell; path binding in section 3) | OK, with caveat below |
| `scripts/smoke/**`, `scripts/reproduce/**`, `scripts/cleanup/**` | infra-engineer | infra-engineer (same) | OK, with caveat below |

- **Caveat:** section 3, which binds the "deployment/smoke/reproduction/cleanup scripts" cell to the `scripts/**` paths, is still marked "proposed, pending ratification". Section 3 itself says an agent meeting such an artifact should return BLOCKED-ON (owner: human). Owner and writer match, but the human should ratify section 3, or record that this binding is accepted, at this gate.
- **Out of scope but noted:** `docs/agent-runs/phase-12/*` were filed by the orchestrator. The ownership of `docs/agent-runs/**` is still ambiguous (section 2 vs section 3), as repair4 already reported.
- **Mismatches:** none.

---

### Security and cost summary for the human

**Security changes that need your approval:**
- **IAM**
  - Workload roles: runtime, worker, loader, neptune-loader and ecs-execution.
  - With `emr_enabled`: the EMR service role (AWS managed `AmazonEMRServicePolicy_v2`), the EMR EC2 role, and the Step Functions role, which may call `iam:CreateServiceLinkedRole` for AWSServiceRoleForEMRCleanup only.
  - Operator roles, each created only when you list principals. Plan-verify is the broadest (account-wide ReadOnlyAccess minus a denylist; see F7).
  - No role has a permissions boundary.
- **KMS:** two customer managed keys with root administration.
- **Network**
  - An internet gateway and one NAT gateway. The app tier has HTTPS egress to `0.0.0.0/0`.
  - The ALB is internet-facing when enabled, with no WAF and no auth layer; it is limited only by `ingress_allowed_cidrs`. It is off by default.
- **Secrets:** only an LLM secret ARN that you create. Terraform never sees the value.

**Cost at dev defaults (INFERRED list prices from the author, not measured):**

| Item | Monthly estimate | Can it be turned off? |
|---|---|---|
| Neptune Serverless, min 1 NCU | about $117 | No; always on once applied |
| NAT gateway, plus EIP | about $33, plus about $3.65 for the EIP | Only with `nat_gateway_mode = "none"` |
| KMS, alarms, dashboard, Container Insights, flow logs | a few dollars | — |
| **Baseline total** | **about $155–170** | — |

- Off by default: EMR, ECS tasks (counts 0), ALB and interface endpoints.
- The budget is $25 per month for the whole account. It only sends alerts, so it will fire within days at this baseline. This is the cap you confirmed; plan to tear the stack down the same day you stand it up.
- Alert emails must be set in the local tfvars file. Without them, check blocks warn that the budget and the alarm topic notify nobody.

**Data destruction:** `cleanup.sh` never deletes anything itself. The teardown you apply removes all data with no final snapshot (F6).

---

### ROUTED OUT / BLOCKED-ON

- F10 (`.dockerignore` and build context): build-engineer, through the orchestrator.
- F4 (an embedded jar revision): build-engineer, as an optional part of the fix.
- Ratifying the section 3 path bindings: human, with factory-engineer for any amendment.
- `terraform plan` and apply: human.
- Unblocked dependencies from step 1 that are not defects of this change:
  - pipeline entry points: hadoop-engineer, entity-resolution-engineer, storage-engineer
  - `packaging/docker/*`: build-engineer
  - the services layout and metrics contract: service-engineer and rag-engineer
  - `SCHOLARCHAIN_VECTOR_INDEX`: domain-engineer and storage-engineer

Key paths:
- `C:\Users\kalvi\scholarchain-infra\infra\terraform\modules\observability\dashboard.tf`
- `C:\Users\kalvi\scholarchain-infra\infra\terraform\modules\runtime\main.tf`
- `C:\Users\kalvi\scholarchain-infra\scripts\deploy\deploy.sh`
- `C:\Users\kalvi\scholarchain-infra\scripts\reproduce\run-bounded-pipeline.sh`
- `C:\Users\kalvi\scholarchain-infra\infra\terraform\modules\neptune\main.tf`
- `C:\Users\kalvi\scholarchain-infra\infra\terraform\modules\identity\operators.tf`

VERDICT: REQUEST_CHANGES
