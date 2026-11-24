# Phase 12, repair round 3: infra-engineer report

Filed by the orchestrator, verbatim, as returned by infra-engineer on 2026-11-23. Nothing below the line was edited.

**Round scope (from the human, recorded as given):** fix the `terraform test` "invalid JSON" failures (human run: 4 passed, 2 failed, 19 skipped) in `infra/terraform/tests/**` only, without weakening production .tf files; look ahead at the 19 skipped runs; fix R2-N1; re-send report sections 4 and 7 and the human pre-plan list. Forbidden: plan, apply, destroy, any aws command, committing. The agent was not allowed to run `terraform test`.

**Orchestrator notes (not part of the agent's report):**
- The orchestrator checked with Grep that `mock_data "aws_iam_policy_document"` is present in all three test files (identity_operators.tftest.hcl:14, pipeline.tftest.hcl:13, root.tftest.hcl:42).
- R2-N1 was applied from the orchestrator's description, not from the round-2 reviewer report, because no round-1 or round-2 review report is filed in this directory. See "Evidence gaps" in the gate.
- The human's post-repair `terraform test` result has not yet been filed as raw output.

---

1. STATUS: COMPLETE (test-file repair only). The fix is not proven yet: `terraform test` was not run in this round, so the expected result in item 6 is a prediction. Apply is BLOCKED-ON the human, as always.

2. REQUEST: Phase 12 repair round 3. Find out why `terraform test` fails with "invalid JSON", fix it in infra/terraform/tests/** only, look ahead at the 19 runs that never ran, fix R2-N1, run fmt and validate, and re-send report sections 4 and 7 plus the list of what the human must do before a plan.

3. FILES CHANGED (all modified, all inside infra-engineer artifacts, nothing committed):
- C:\Users\kalvi\scholarchain-infra\infra\terraform\tests\root.tftest.hcl
- C:\Users\kalvi\scholarchain-infra\infra\terraform\tests\identity_operators.tftest.hcl
- C:\Users\kalvi\scholarchain-infra\infra\terraform\tests\pipeline.tftest.hcl

No production .tf file was changed. docs/agent-runs/** was not touched.

4. COMMANDS RUN: see "Section 4 (re-sent)" below.

5. PLAN: NOT RUN. It is forbidden this round and there are no credentials.

6. SECURITY AND COST: none. Only test files changed. There is no IAM, KMS, network or cost change.

7. TESTS / VALIDATION: see "Section 7 (re-sent)" below.

8. ROUTED OUT / BLOCKED-ON: terraform apply is BLOCKED-ON the human. Running `terraform test` was not in my allowed commands this round, so the human needs to run it (item 6).

9. RISKS AND FOLLOW-UPS: see the end of this report.

---

## Task 1: Cause (your hypothesis is CONFIRMED)

**What goes wrong**
- With `mock_provider "aws"`, data sources whose inputs are all known are "read" during plan. Terraform fills their computed attributes with random strings. The provider marks `json` and `minified_json` on `aws_iam_policy_document` as computed only. VERIFIED: I dumped the aws 6.73.0 provider schema in a scratch directory, and both attributes are flagged computed.
- During plan, Terraform core still calls the real provider's ValidateResourceConfig on each resource, with the evaluated config. The provider's policy-JSON validator (verify.ValidIAMPolicyJSON) then rejects the random string. That produces errors like "invalid character 'q' looking for beginning of value". INFERRED: from my memory of Terraform and provider internals. It matches the error text the human saw.
- Where the random JSON lands:
  - identity: `modules/identity/main.tf:134` (assume_role_policy from trust_ecs_tasks, whose inputs are all known variables)
  - identity: `main.tf:164`, `:263`, `:286` (source_policy_documents)
  - root: those same identity lines, plus the KMS key policy from `data.aws_iam_policy_document.data_key` (`modules/foundation/main.tf:21`, built from account ID and partition, both known)

**Why the mocks were missing**
- Before this round, `tests/identity_operators.tftest.hcl:9` and `tests/pipeline.tftest.hcl:10` used a bare `mock_provider "aws" {}`.
- `tests/root.tftest.hcl:13-38` mocked caller_identity, partition, region and availability_zones, but not `aws_iam_policy_document`.
- No provider aliases exist anywhere. `providers.tf` has a single provider, and a search for `configuration_aliases` or `alias =` across all .tf files found nothing. So each file has exactly one mock provider to fix.

**Why pipeline passes**
- `modules/pipeline` declares no data sources at all. The search for `data "` finds none under modules/pipeline.
- Its only JSON-checked attribute is `definition = jsonencode(local.definition)` (`modules/pipeline/main.tf:381`), and Terraform renders that as valid JSON.

**The skip arithmetic is CONFIRMED**
- Run counts per file (counted from the files): identity_operators 6, pipeline 4, root 15, total 25.
- In each failing file the first run fails: identity `no_operator_roles_by_default` and root `dev_defaults_create_no_services_no_emr_no_alb`. The remaining 5 and 14 runs are skipped.
- 5 + 14 = 19 skipped, 2 failed, 4 passed (pipeline), 25 total. The arithmetic is VERIFIED.
- That the test runner skips the rest of a file after a run errors is INFERRED (from memory of the test runner), but it is consistent with the numbers.

## Task 2: Fix (tests only)

- I added `mock_data "aws_iam_policy_document"` to the mock provider in all 3 files.
- `json` and `minified_json` default to a fixed, valid policy:
  `{"Version":"2012-10-17","Statement":[{"Sid":"TestMock","Effect":"Allow","Action":"sts:GetCallerIdentity","Resource":"*"}]}`
- It is written as an escaped string literal, not `jsonencode()`, because mock defaults may not allow function calls. That restriction is INFERRED; the literal works either way.
- In root I also added `mock_data "aws_elb_service_account"` with a dummy `arn:aws:iam::123456789012:root`. It feeds a principal at `modules/data_lake/main.tf:262`. It is harmless and keeps the value well formed.

## Task 3: Look-ahead at the 19 runs that never ran (none of this could be run)

- **Other mocked data sources:**
  - root covers caller_identity, partition, region, availability_zones and elb_service_account.
  - identity and pipeline use no data sources other than policy documents. They take every ARN as a variable with a well-formed literal.
  - No data sources for `aws_kms_*`, `aws_ecr_*`, `aws_ssm_*` or `aws_secretsmanager_*` exist in the configuration.
- **ARN-validated arguments:**
  - The `policy_arn` values are literals built from the partition: `operators.tf:63` and `pipeline_roles.tf:36`. They are well formed.
  - Every other ARN argument (`kms_key_arn`, role ARNs, `log_destination`) comes from a resource attribute. INFERRED: those are unknown at plan under a mock, because mock values are only applied during apply unless `override_during = plan` is set. Unknown values skip validation.
- **for_each and count keys:** all keys are known at plan. They come from configured maps or sets, or from mocked AZ names: `data_lake :39`, `network :55-139` and `observability :95/:111/:176` iterate over maps with known keys. Nothing needed fixing.
- **Assertions:** every assertion reads either values set in config (names, `max_session_duration`, `cluster_identifier`) or `try(...[0].x, null)` on a resource with count 0. Both are known at plan.
- **expect_failures targets:**
  - identity `aws_iam_role.plan`, `.deployment` and `.pipeline_operator` match the preconditions at `operators.tf:51`, `:172` and `:270`.
  - root `check.*` and `var.*` targets match `main.tf:310/317` and the validations in `variables.tf`.
  - pipeline `aws_sfn_state_machine.this` matches `modules/pipeline/main.tf:394/398`.
  - All are correct.
- **Residual risks I could not remove without running the tests** (each INFERRED):
  - (a) `emr_enabled_requires_release_label`: with `emr_enabled = true`, `module.pipeline` would also hit its own precondition on `release_label != null`. The run passes only if the failed root variable validation stops dependent nodes from being evaluated. I believe Terraform 1.9 and later does this. If it does not, the run fails on an unexpected precondition, and `expect_failures` cannot name a child-module resource.
  - (b) The new `module.foundation.budget_name` reference in an assertion, under R2-N1 below.
  - (c) The `image_tag`-enabled ECS run, under R2-N1 below.

## Task 4: R2-N1 fix

The round-2 finding text is not in `docs/agent-runs/phase-12` (a search for "R2-N1" found nothing). I therefore applied your definition: a run with neither an assert nor `expect_failures`. Identity runs 99, 110 and 121 all have `expect_failures`. Root had 4 runs with neither, and all 4 now have an assertion:

- `neptune_1_2_0_1_accepted` and `neptune_1_10_0_0_accepted`: assert `output.neptune.cluster_identifier == "scholarchain-dev"`. This shows the Neptune module was planned with that version.
- `ecs_service_running_with_min_count_1_accepted`: now also sets a dummy 40-hex `image_tag`, so the service is actually planned (services exist only when `image_tag` is set, `modules/runtime/main.tf:17-18`). It asserts that `output.ecs_service_names` has exactly 1 entry and that the entry is `query-api`.
  - Risk (c): this plans about 10 more runtime resources under the mock. I read them and found nothing validated that is known at plan, but this is INFERRED.
- `budget_zero_needs_no_subscribers`: asserts `module.foundation.budget_name == null`. I moved this run to the end of the file, so if a child-module output reference is not allowed in a test assertion, only this run is affected.
  - Risk (b): that such a reference is allowed is INFERRED. `terraform validate`, which also validates test files, accepted it.

## Task 5: fmt and validate (exact output)

- `terraform -chdir=infra/terraform fmt -check -recursive` printed no output and exited 0.
- `terraform -chdir=infra/terraform validate -no-color` printed "Success! The configuration is valid." and exited 0.
  - No init was needed or run in the repository; the existing `.terraform` directory was used.
  - `validate -help` lists `-no-tests`, so validate covers the .tftest.hcl files by default (VERIFIED).

## Task 6: Command for the human, and the expected result (an EXPECTATION, not a measurement)

```
terraform -chdir=infra/terraform init -backend=false -input=false
terraform -chdir=infra/terraform test
```

Expected: `Success! 25 passed, 0 failed.` with 0 skipped.

| File | Runs | Expected passed |
|---|---|---|
| tests/identity_operators.tftest.hcl | 6 | 6 |
| tests/pipeline.tftest.hcl | 4 | 4 |
| tests/root.tftest.hcl | 15 | 15 |

If root fails, the likeliest causes are risks (a), (b) and (c) in task 3. Please send the exact error text back.

---

## Section 4 (re-sent): Commands run, repair round 3

All results below are VERIFIED, as observed in this session.

Inspection:
- Reading with cat, sed, grep and wc under infra/terraform: exit 0.
- `terraform version`: Terraform v1.17.2, provider aws v6.73.0. Exit 0.

Provider schema probe:
- `terraform providers schema -json` in infra/terraform: exit 1, "Backend initialization required". Nothing was changed.
- A scratch-directory command that included a Python snippet was BLOCKED by guard-dangerous.sh. The word "import" was matched as state mutation. I did not work around it; I dropped Python and used node instead.
- In the scratch directory under the session scratchpad (not the repository):
  - `terraform init -input=false -plugin-dir=<repo>/infra/terraform/.terraform/providers`: exit 0. This was an offline install from the existing provider cache, with no backend.
  - `terraform providers schema -json`: exit 0.
  - `which jq`: exit 1 (jq is not installed).
  - `node -e <read schema.json>`: exit 0. This confirmed `aws_iam_policy_document.json` and `minified_json` are computed only, `aws_elb_service_account.arn` is computed, and `aws_region.region` is optional and computed.

Checks:
- `terraform -chdir=infra/terraform fmt -check -recursive`: exit 0, no output.
- `terraform -chdir=infra/terraform validate -no-color`: exit 0, "Success! The configuration is valid."
- `terraform validate -help`: exit 0. It shows `-no-tests`, so test files are validated by default.
- `git status --short infra/terraform/tests`, and grep counts of `run "` per file: exit 0. The counts are 6, 4 and 15.

Not run:
- `terraform test`: not in my allowed list this round. The human runs it.
- `terraform plan`, apply and destroy: forbidden.
- Any aws CLI or aws-api call: forbidden.
- sbt: no covered files were touched.

## Section 7 (re-sent): Tests and validation, repair round 3

| Check | Result |
|---|---|
| `terraform fmt -check -recursive` | PASS (exit 0) |
| `terraform validate` (includes test files) | PASS: "Success! The configuration is valid." |
| `terraform test` | NOT RUN by the agent. Previous human run: 4 passed, 2 failed, 19 skipped. Expected after this round: 25 passed, 0 failed, 0 skipped (EXPECTATION). |
| `bash -n` on scripts | Not re-run; no script changed this round |
| Scanners (tfsec, trivy, checkov, shellcheck) | Not available |
| `sbt check` | Not applicable; no covered files changed |

Test design notes:
- All runs use `command = plan` against the mock provider, so they need no credentials.
- Policy statement contents are not asserted. Mock policy documents return a fixed placeholder, so IAM statement contents are covered only by review and by the human reading the real plan.

## Human actions before a plan (re-sent)

1. Run the two commands in task 6 and confirm 25 passed, 0 failed, 0 skipped.
2. Create the S3 state bucket.
3. Write `infra/terraform/environments/dev.backend.hcl` from `dev.backend.hcl.example`. Keep it local; it is not committed.
4. In the human-local tfvars file named by `SCHOLARCHAIN_LOCAL_TFVARS` (template: `environments/dev.local.tfvars.example`), set:
   - `allowed_account_ids` (your real 12-digit account)
   - `neptune_engine_version` (at least 1.2.0.1) and the matching `neptune_parameter_group_family`
   - `embedding_dimensions` and `vector_distance_metric`
   - `budget_notification_emails` and `alarm_emails`. If they are empty, the plan warns through the two check blocks.
5. Set the model IDs (`embedding_model_id`, `generation_model_id`) if they are wanted now.
6. Confirm the budget amount. `budget_limit_usd = 100` is below the estimated dev baseline of about 155 to 170 USD per month (INFERRED list prices).
7. Only if operator roles are wanted: set `terraform_state_bucket_name` and `terraform_state_key`. Otherwise the operator-role preconditions fail by design.

---

## Risks and follow-ups

- Risks (a), (b) and (c) in task 3 are the only places I expect a test could still fail. All are INFERRED.
- The R2-N1 finding text was not available to me. If it pointed at a different run, tell me which one.
- The aws-api MCP server reports that it is entering end of development; see its migration guide: https://github.com/awslabs/mcp/blob/main/src/aws-api-mcp-server/MIGRATION.md. I did not use it. The terraform MCP server failed to connect this session, so I used a local provider schema dump instead.
