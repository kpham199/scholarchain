# Phase 12, focused review after repair round 4: code-reviewer report

Filed by the orchestrator, verbatim, as returned by code-reviewer on 2026-11-23. Nothing below the line was edited.

**Review scope (from the orchestrator brief):** re-read the three test files, including the repair-4 edits to `root.tftest.hcl`. Answer the human's question: can the fixed policy placeholder make any assertion pass vacuously? Also check the reverse: can the mock hide a failure the real provider would raise?

**Orchestrator note (not part of the agent's report):** finding F4 cites `repair4-infra-engineer.md` line 7 as saying the green run came *before* the round-4 edits. That line is an orchestrator note about the human's first green run. The human's later report (`human-test-run.md`) does not say which file content it covered. The question is still open with the human.

---

1. **STATUS:** COMPLETE

2. **REQUEST:** A read-only re-review of the round-4 edits to `infra/terraform/tests/root.tftest.hcl`. I also audited all three test files for assertions that could pass only because of the mocks: `C:\Users\kalvi\scholarchain-infra\infra\terraform\tests\root.tftest.hcl`, `C:\Users\kalvi\scholarchain-infra\infra\terraform\tests\identity_operators.tftest.hcl` and `C:\Users\kalvi\scholarchain-infra\infra\terraform\tests\pipeline.tftest.hcl` (branch phase-12-infra, untracked).

3. **VERDICT:** APPROVE-RECOMMENDED. This is a recommendation; the human decides.

**Answer to the human's question:** No. The fixed policy placeholder cannot make any assertion or `expect_failures` in the three files pass when the code is broken. No assertion reads a policy document's `json`/`minified_json`, directly or indirectly. No production precondition, check block or variable validation reads policy JSON either. The placeholder only lets the plan finish: the provider's JSON-syntax validation on `assume_role_policy`, `policy` and `source_policy_documents` needs valid JSON. The other mocked values (caller_identity, partition, region, availability_zones, elb_service_account) feed only `local.account_id`/`partition`/`region`, bucket names, `network` AZs and the ELB log principal, and no assertion reads any of those.

How each test depends on the mocks, and whether it still catches broken code (I read the code; I did not run it):
- **root `dev_defaults_create_no_services_no_emr_no_alb`:** `ecs_service_names` comes from `local.deploy = var.image_tag != null`. `pipeline_state_machine_arn` and `ingress_dns_name` are `try(...[0].x, null)`. The role ARNs are `try(aws_iam_role.X[0].arn, null)`, and each role's count comes from its principal-list length. `project`/`name_prefix` come from `var.project`/`var.environment` (locals.tf:2) and do not use any mocked data. None depends on a mock. If any of these resources existed, its ARN or DNS name would be computed and unknown under a mock plan, so `== null` could not be evaluated and the run would error rather than pass. They catch broken code.
- **root `neptune_1_2_0_0_rejected`, `_1_1_1_0_rejected` and `_three_part_version_rejected`:** These are `expect_failures` on `var.neptune_engine_version`. The validation (variables.tf:224-230) reads only the variable. They catch broken code.
- **root `neptune_1_2_0_1_accepted` and `neptune_1_10_0_0_accepted`:** `output.neptune.cluster_identifier` comes from `module.neptune` → `aws_neptune_cluster.this.cluster_identifier = var.name_prefix` (modules/neptune/main.tf:46). The value is set in config and known at plan, and no mock is involved. If the validation rejected the version, the run would error before the assertion. 1.2.0.1 → 1002000001 sits exactly on the `>=` boundary, so a strict `>` would fail the test. A lexical comparison would reject 1.10.0.0. Both runs catch broken code.
- **root `ecs_service_that_may_run_needs_min_count_1` and `at_most_one_ingress_service`:** These are `expect_failures` on `var.ecs_services` validations (variables.tf:461-469), which read only the variable. They catch broken code.
- **root `ecs_service_running_with_min_count_1_accepted`:** The services come from `for_each = local.services`, and the service `name = each.key` (runtime/main.tf:192-194). Both the keys and the names are known at plan. The test depends on the policy placeholder only so that the IAM roles the services need can be planned; it does not read their contents. A wrong min_count validation would error the run, and a dropped `image_tag` gate or service would fail the length or contains check. It catches broken code.
- **root `allowed_account_ids_*` and `emr_enabled_requires_release_label`:** These target validations that read only variables (variables.tf:46-49 and 533-536). They catch broken code.
- **root `budget_without_subscribers_is_flagged` and `alarm_topic_without_subscribers_is_flagged`:** The check blocks (main.tf:310-322) read only variables. They catch broken code.
- **root `budget_zero_needs_no_subscribers`:** `module.foundation.budget_name = try(aws_budgets_budget.monthly[0].name, null)`, and the budget has `count = var.budget_limit_usd > 0 ? 1 : 0` and a set name (foundation/main.tf:133-135). If a budget were wrongly created, the output would be the known `scholarchain-dev-monthly-cost` and the test would fail. It catches broken code.
- **identity, all 6 runs:** The assertions are `length(...)` of resources whose count is driven by `local.plan_enabled`/`deployment_enabled`/`pipeline_operator_enabled`/`state_configured`. All are derived from variables (identity/main.tf:59-63). The `max_session_duration` value is set in config (operators.tf:48, 169). The `expect_failures` preconditions (operators.tf:51, 172, 270) read only `local.state_configured`. Under a mock, an unset optional attribute stays null rather than taking the provider default of 3600, so deleting the setting would fail the test. All 6 catch broken code.
- **pipeline, all 4 runs:** `modules/pipeline` has no data sources and no policy documents, so its placeholder block is unused (as its comment says). The definition assertions read a string built from module variables, and the account and Region come from test variables, not mocks. If the definition contained a computed value, `strcontains` would be unknown and the run would error, so the negated assertion cannot pass by accident either. The preconditions (pipeline/main.tf:394-401) read only variables. All 4 catch broken code.

**The reverse question: can the mock hide a failure the real provider would raise?** Yes, in two narrow ways. Neither is an assertion passing by accident (see F2):
(a) A mocked `aws_iam_policy_document` is never actually evaluated. Errors raised while building a document are therefore not exercised, for example conflicting Sids when merging `source_policy_documents` (identity/main.tf:164, 263, 286; data_lake/main.tf:209). I grepped the Sids in identity/main.tf and found them all unique, so I see no such defect today.
(b) In a mock plan the real provider does not compute the plan. Plan-time checks that run inside the provider's own planning step are skipped. Policy size limits and the KMS key-policy lockout check are enforced only at apply, so a real plan would not catch them either.
No production precondition, check or validation reads policy JSON content. I grepped for `jsondecode`, `strcontains`, `regex(` and `can(` across `modules/**` and found 0 matches. All preconditions read only variables or locals.

**Round-4 edits:** They match the description. Line 65 is now `budget_limit_usd = 25`, which matches environments/dev.tfvars:25. Lines 13-15 add the header paragraph and lines 159-160 add the comment. No assertion, `expect_failures`, run order or other value changed. The 100 → 25 change does not alter any result. The budget count and the `budget_has_subscribers` check only test whether the limit is above 0, `budget_zero_needs_no_subscribers` overrides it to 0, and no assertion reads the amount.

4. **FINDINGS**
- **F1 (NIT)** `infra/terraform/tests/root.tftest.hcl:13-15` and `identity_operators.tftest.hcl:3-6`. Evidence: the header says only that policy *contents* are not asserted. Why it matters: the mock also skips evaluating the policy-document data source, so errors raised while building a document (such as Sid conflicts across `source_policy_documents`) are caught only by a real `terraform plan`. Suggestion: add one clause such as "and the data source is not evaluated, so document-construction errors surface only in a real plan." Owner: infra-engineer.
- **F2 (NIT, informational)**: the coverage limits in (a) and (b) above. The human's real `terraform plan` is the only check before apply that evaluates the policy documents. Nothing to fix; it is recorded so the gate note does not claim more than the tests cover. Owner: orchestrator (gate note).
- **F3 (NIT)** `infra/terraform/tests/identity_operators.tftest.hcl:187-190`. Evidence: the one-hour session check covers the plan and deployment roles only. The pipeline-operator role also sets 3600 (operators.tf:267) but is not asserted. Why it matters: a later change to that role's session length would go undetected. It is outside round-4 scope and does not block. Owner: infra-engineer.
- **F4 (MINOR, carried from r3 F2)**: There is no filed raw `terraform test` output. Evidence: the "25 passed" figure is reported by the human only. repair4-infra-engineer.md line 7 states that this green run came *before* the round-4 edits. Why it matters: the final file content has no recorded test evidence. Owner: human runs the test; orchestrator files the output.

5. **UNVERIFIED**
- None of the reasoning above has been executed. Verify the final files with `terraform -chdir=infra/terraform init -backend=false -input=false` followed by `terraform -chdir=infra/terraform test` (expected: 25 passed, 0 failed), and file the raw console output.
- That all four new assertions catch broken code (my static reasoning). To confirm, temporarily change the validation threshold or `local.deploy` in a scratch copy and rerun `terraform test`. Only the owner may do this, and it is optional.
- That a mock plan leaves unset optional attributes null and passes resource validation to the real provider (based on Terraform test behavior as I know it, not observed this session). The `terraform test` run above covers this indirectly.
- Whether the policy documents evaluate without error for real: `terraform -chdir=infra/terraform plan -var-file=environments/dev.tfvars -var-file=<human-local tfvars> -out=<file>`, run by the human.

6. **OWNERSHIP AUDIT**
- `infra/terraform/tests/root.tftest.hcl`: written by infra-engineer; owner infra-engineer (`infra/terraform/**`). OK.
- `identity_operators.tftest.hcl` and `pipeline.tftest.hcl`: not changed this round; owner infra-engineer. OK.
- `docs/agent-runs/phase-12/repair4-infra-engineer.md`: filed by the orchestrator. The ownership of `docs/agent-runs/**` is still ambiguous (section 3 is pending ratification), as previously reported. Owner: human / factory-engineer.

7. **ROUTED OUT / BLOCKED-ON**
- Running `terraform test` and `plan`, and filing the raw output: human and orchestrator.
- The `docs/agent-runs/**` ownership ruling: human, with factory-engineer for any amendment.
- The github and terraform MCP servers failed to connect this session. They were not needed; all review was done on local files.

VERDICT: APPROVE
