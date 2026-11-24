# Phase 12, review after repair round 3: code-reviewer report

Filed by the orchestrator, verbatim, as returned by code-reviewer on 2026-11-23. Nothing below the line was edited.

**Review scope (from the orchestrator brief):** only what changed since the earlier code-reviewer APPROVE: the three test files changed in repair round 3 and the `budget_limit_usd` change in `infra/terraform/environments/dev.tfvars`. The round-1 and round-2 review reports are not filed in this directory; the reviewer was told so.

---

1. **STATUS:** COMPLETE

2. **REQUEST:** Phase 12 repair round 3 (uncommitted, branch phase-12-infra). I reviewed three test files: `infra/terraform/tests/root.tftest.hcl`, `identity_operators.tftest.hcl` and `pipeline.tftest.hcl`. I also reviewed the budget change in `infra/terraform/environments/dev.tfvars`. Context: the reports `docs/agent-runs/phase-12/repair3-infra-engineer.md`, `repair3b-infra-engineer-budget.md` and `step1-infra-engineer.md`.

3. **VERDICT:** APPROVE-RECOMMENDED. The human decides. No finding blocks. Two conditions before the gate closes:
   - The raw `terraform test` output must be filed.
   - Line 61 of root.tftest.hcl should be aligned. That change needs a fresh test run, so it is cheapest to fix it before filing that output.

4. **FINDINGS**

**F1. MINOR.** `infra/terraform/tests/root.tftest.hcl:61` (`budget_limit_usd = 100`) does not match the file header.
- Evidence: lines 9-11 say the file-level variables "mirror environments/dev.tfvars" and tell the reader to "Keep them in step". `environments/dev.tfvars:25` is now `budget_limit_usd = 25`.
- No behavior changes. Every test result is the same for any positive value:
  - The check at `main.tf:312` only distinguishes 0 from greater than 0.
  - The budget count at `modules/foundation/main.tf:133` is `> 0`.
  - No assertion reads the amount.
- Why it matters: the header's claim is now false, and nothing enforces it. The next reader may trust the test file as a record of dev values. It is not MAJOR because no test result or deployed value depends on it. It is not a NIT because the comment explicitly tells people to keep the two in step.
- Fix: set line 61 to 25, rerun `terraform test` and file that output. Alternatively, weaken the header to say the values are "representative" rather than mirrored.
- Owner: infra-engineer.

**F2. MINOR (evidence gap, not a code defect).** The 25 passed / 0 failed / 0 skipped result is reported by the human, and the raw output is not filed under `docs/agent-runs/phase-12/`.
- Residual risks (a), (b) and (c) can only be closed by that output. Static reading supports all three (details below), but none is proven.
- Owner: orchestrator files the output, from the human's run.

**F3. NIT.** The root file header (`root.tftest.hcl:1-11`) does not say that policy contents are not tested.
- `identity_operators.tftest.hcl:3-6` says plainly that statement contents (for example the plan-verify Deny list) are not asserted, and points to review and the human's plan reading.
- The repair3 report says the same at line 171.
- In root, the statement appears only inside the mock block (`root.tftest.hcl:38-41`, "statement CONTENTS are not asserted by these tests").
- That is accurate but easy to miss. Mocking also covers the KMS key policies (`modules/foundation/main.tf:65,122`) and the bucket and topic policies at root level. So none of the root tests guards a key-policy or bucket-policy regression.
- Suggest one header line in root. Owner: infra-engineer.

**F4. NIT.** `docs/agent-runs/phase-12/repair3-infra-engineer.md:184` still says "`budget_limit_usd = 100` is below the estimated dev baseline".
- `repair3b-infra-engineer-budget.md` supersedes it. The file is a verbatim record and should not be edited.
- The gate file should note that repair3b supersedes item 6 of the pre-plan list. Owner: orchestrator (gate file) or documentation-engineer.

**F5. NIT.** In `root.tftest.hcl:153-157`, the `neptune_1_10_0_0_accepted` run keeps the file-level `neptune_parameter_group_family = "neptune1.4"` together with engine 1.10.0.0.
- Nothing validates that the two match, so the test is still correct.
- A reader may take it for an intended pairing. Optional comment. Owner: infra-engineer.

**F6. NIT (informational, dev.tfvars).** With a 25 USD limit and a baseline of about 155-170 USD/month, the FORECASTED 100% notification (`modules/foundation/main.tf:152-160`) will probably fire soon after stand-up.
- That is consistent with the comment's advice to tear down the same day, and arguably what is wanted. It may surprise the human, so it is worth one line in the pre-plan list.

**Checks with no finding**
- **Mock policy JSON:** the defaults for `json` and `minified_json` are identical in all three files: `root.tftest.hcl:42-47`, `identity_operators.tftest.hcl:14-19` and `pipeline.tftest.hcl:13-18`.
  - The literal is well-formed IAM policy JSON (Version, and one Statement with Sid, Effect, Action and Resource), and the HCL escaping is correct.
  - It has no Principal, so it is not a semantically valid trust policy. That is irrelevant at plan, where the provider validator checks syntax only, and it never reaches AWS.
  - Each file has exactly one `mock_provider "aws"`, and no aliases exist (matches the report).
- **No production weakening:** by modification time, the three test files and `dev.tfvars` are the newest under `infra/terraform`, and every production `.tf` file is older. That is consistent with "no production .tf changed". Because the files are untracked, there is no git diff to prove it (see UNVERIFIED).
- **ELB mock (`root.tftest.hcl:48-53`):** the ARN `arn:aws:iam::123456789012:root` uses the standard documentation dummy account and is commented as not real. It is harmless.
- **R2-N1:** every run now has an assert or an `expect_failures`.
  - **Neptune accepted runs (`root.tftest.hcl:146-149` and `159-162`):** `output.neptune.cluster_identifier` comes from `modules/neptune/outputs.tf:1`, which comes from `aws_neptune_cluster.this.cluster_identifier = var.name_prefix` (`modules/neptune/main.tf:46`). It is known at plan.
    - It discriminates only weakly: a rejected version would already fail the run as an unexpected validation error.
    - It does give positive evidence that the cluster was planned. Acceptable.
  - **ECS run (`root.tftest.hcl:177-191`):**
    - Services exist only when `image_tag` is set (`modules/runtime/main.tf:17-18`), and the 40-hex dummy satisfies `variables.tf:392`.
    - `output.ecs_service_names` is `{for k, s in aws_ecs_service.this : k => s.name}` (`modules/runtime/outputs.tf:5`). Its keys are known at plan, so the `length` and `contains(keys(...))` checks evaluate.
    - The assertion would fail if the service were not planned. Meaningful.
    - `ingress = true` with root `ingress_enabled = false` gives empty `ingress_services`, so the ALB path is not exercised. That is fine for this run.
  - **Budget zero run (`root.tftest.hcl:251-263`):**
    - `module.foundation.budget_name` is `try(aws_budgets_budget.monthly[0].name, null)` (`modules/foundation/outputs.tf:3`).
    - With a limit above 0 the name is the configured, known string `${name_prefix}-monthly-cost`, so the assertion discriminates.
    - With a limit of 0 the check at `main.tf:312` passes, so no unexpected check warning arises.
    - Moving the run to the end only isolates risk (b); it changes no semantics under `command = plan`.
- **expect_failures targets match real rules:**
  - Identity `aws_iam_role.plan`, `.deployment` and `.pipeline_operator` match the preconditions at `modules/identity/operators.tf:51`, `:172` and `:270`.
  - Pipeline `aws_sfn_state_machine.this` matches `modules/pipeline/main.tf:394` (max >= core) and `:398` (release_label).
  - Root `var.neptune_engine_version` matches `variables.tf:224-230`. The arithmetic is correct: 1.2.0.0, 1.1.1.0 and the 3-part "1.2.0" all fail, and 1.2.0.1 and 1.10.0.0 pass.
  - Root `var.ecs_services` matches `:461` (min_count) and `:466` (single ingress).
  - Root `var.allowed_account_ids` matches `:46`, and `var.emr_release_label` matches `:533-535`.
  - Root `check.budget_has_subscribers` and `check.alarm_topic_has_subscribers` match `main.tf:310` and `:317`.
- **Residual risk (a), `emr_enabled_requires_release_label`:** this is a real structural concern.
  - `module.pipeline` gets `release_label = var.emr_release_label` (`main.tf:258`) and has its own precondition at `modules/pipeline/main.tf:398`.
  - The run passes only if a failed root variable validation stops that resource from being evaluated. A child-module resource cannot be named in a root `expect_failures`.
  - The human-reported green run implies it does, but it is unverified (F2).
  - If it ever regresses on a Terraform upgrade, an alternative is to set `emr_release_label = "bad"`. That keeps the root validation failing, while the child precondition (non-null) is satisfied.
- **Residual risk (b):** a child-module output reference is valid in the assertion scope (root-module scope). `terraform validate` accepted it per the report, and the human-reported run passed. Unverified pending F2.
- **Residual risk (c):** about 10 extra runtime resources are planned. Their ARN and image inputs come from resource attributes, which are unknown at plan under the mock, so validation is skipped. Static reading finds no plan-time validation they would trip. Unverified pending F2.
- **dev.tfvars:**
  - Value 25 at `:25`. The comment at `:21-24` is accurate:
    - The budget has no cost filters, so it is account-wide (`modules/foundation/main.tf:132-162`).
    - It has no budget actions, so it alerts only and does not stop spending.
    - 155-170 USD/month matches `step1-infra-engineer.md:226` and is labeled INFERRED.
    - Emails are kept in `dev.local.tfvars`.
  - Provenance of the 25 USD decision is recorded in `repair3b-infra-engineer-budget.md:5`.
  - The text I read is plain ASCII (ASCII hyphen in "155-170"), and the agent reports a non-ASCII grep with exit 1. No secrets, account IDs or emails.
  - The new limit yields alerts at 12.50, 20 and 25 USD (ACTUAL) plus a 100% FORECASTED alert.
- **Security / IAM / network:** only test files and a budget threshold changed. There is no IAM, KMS, network or apply-path change, so nothing needs human escalation. The mocks do not touch AWS.

5. **UNVERIFIED**
- The full test result, closing F2 and risks (a), (b) and (c). Run `terraform -chdir=infra/terraform init -backend=false -input=false` then `terraform -chdir=infra/terraform test -no-color`, with the expected result "Success! 25 passed, 0 failed." Rerun after the F1 fix if it is applied, and file the raw output under `docs/agent-runs/phase-12/`.
- Formatting and validation after any F1 edit: `terraform -chdir=infra/terraform fmt -check -recursive` and `terraform -chdir=infra/terraform validate -no-color`.
- That no production `.tf` changed in round 3 or 3b. The files are untracked, so there is no git diff. Modification-time order is consistent but not proof. A snapshot comparison against the round-2 approved tree would prove it, for example a hash listing such as `git hash-object` over `infra/terraform/**/*.tf` compared with any hashes recorded at round 2. No round-2 hash record is filed.
- That `dev.tfvars` is entirely ASCII. Verify with `grep -nP '[^\x00-\x7F]' infra/terraform/environments/dev.tfvars` (expect exit 1). The agent reported this. I checked visually only.
- The round-1 and round-2 review reports, including the exact R2-N1 text, are not filed. So I cannot confirm that R2-N1 meant the runs the agent changed.

6. **OWNERSHIP AUDIT**
| Path | Writer | Owner per docs/agents.md | Match |
|---|---|---|---|
| infra/terraform/tests/root.tftest.hcl | infra-engineer (repair3) | infra-engineer (infra/terraform/**) | yes |
| infra/terraform/tests/identity_operators.tftest.hcl | infra-engineer (repair3) | infra-engineer | yes |
| infra/terraform/tests/pipeline.tftest.hcl | infra-engineer (repair3) | infra-engineer | yes |
| infra/terraform/environments/dev.tfvars | infra-engineer (repair3b) | infra-engineer | yes |
| docs/agent-runs/phase-12/repair3-infra-engineer.md, repair3b-infra-engineer-budget.md | orchestrator (filed verbatim) | documentation-engineer under the proposed section 3 reading; section 2 as ratified excludes `docs/agent-runs/**` from documentation-engineer and names no other owner | Pre-existing ambiguity (section 3 pending ratification), not introduced by this change. Flagged for the human. |

7. **ROUTED OUT / BLOCKED-ON**
- F1, F3, F5 go to infra-engineer, routed by the orchestrator.
- F2 and F4 go to the orchestrator: file the human's raw `terraform test` output, and note in the gate that repair3b supersedes the old budget item.
- The `docs/agent-runs/**` ownership ambiguity goes to the human for ratification of section 3, with factory-engineer for any amendment.
- Apply remains with the human.
- MCP note: the github and terraform MCP servers failed to connect this session. I did not need them. The aws-api MCP server is being retired; see https://github.com/awslabs/mcp/blob/main/src/aws-api-mcp-server/MIGRATION.md.

VERDICT: APPROVE
