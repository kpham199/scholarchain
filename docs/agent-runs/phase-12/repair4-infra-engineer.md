# Phase 12, repair round 4: infra-engineer report (review-r3 F1, F3, F5)

Filed by the orchestrator, verbatim, as returned by infra-engineer on 2026-11-23. Nothing below the line was edited.

**Round scope (approved by the human, recorded as given):** fix code-reviewer findings F1, F3 and F5 from `review-report-r3.md` in `infra/terraform/tests/root.tftest.hcl` only. Allowed: `terraform fmt -check` and `terraform validate`. No test, plan, apply, destroy, init or aws commands; no commit.

**Orchestrator note (not part of the agent's report):** these edits came after the human's earlier green `terraform test` run. The human reruns `terraform test` on the final files, and that raw output is filed separately (review-r3 F2).

---

1. **STATUS:** COMPLETE

2. **REQUEST:** Fix review round 3 findings F1, F3 and F5 in `infra/terraform/tests/root.tftest.hcl` only, using comment and value edits. No assertion, `expect_failures` or run-order changes.

3. **FILES CHANGED:**
- Modified: `C:\Users\kalvi\scholarchain-infra\infra\terraform\tests\root.tftest.hcl` (the file is untracked, so there is no git diff; the exact diff is below)

No other file was touched. No production `.tf` changed, and nothing under `docs/**` changed.

Exact diff:
```
@@ header, after line 11 (F3)
 # dev.tfvars when that file changes.
+#
+# Policy document contents are NOT asserted: aws_iam_policy_document is mocked with a fixed
+# placeholder, so IAM, KMS key, bucket and topic policy contents are covered only by review and
+# the human's reading of a real plan.

@@ variables block (F1)
-  budget_limit_usd           = 100
+  budget_limit_usd           = 25

@@ run "neptune_1_10_0_0_accepted" (F5)
   command = plan
+  # The file-level neptune_parameter_group_family is kept unchanged on purpose; nothing
+  # validates the engine/family pairing, so it is not an intended real-world pairing.
   variables {
     neptune_engine_version = "1.10.0.0"
   }
```

**F1 drift check:** I compared every file-level variable listed under "# environments/dev.tfvars" with `environments/dev.tfvars`. Only `budget_limit_usd` had drifted (it was 100, dev.tfvars has 25). These all match: environment "dev", aws_region "us-east-2", cleanup_mode false, az_count 2, nat_gateway_mode "single", interface_endpoints [], neptune_min_ncu 1, neptune_max_ncu 4, neptune_instance_count 1, ingress_enabled false, emr_enabled false, emr_core_capacity 2, emr_task_max_spot_capacity 0, emr_max_capacity 4.

4. **COMMANDS RUN:** All four were in one Bash call. That call went past the 120 s foreground limit and finished in the background with exit 0.
- `terraform -chdir=infra/terraform fmt -check -recursive`: exit 0, no output
- `terraform -chdir=infra/terraform validate -no-color`: exit 0, output "Success! The configuration is valid."
- `grep -nP '[^\x00-\x7F]' infra/terraform/tests/root.tftest.hcl` (ASCII check, read-only): exit 1, meaning no non-ASCII characters
- `sed -n` to print the edited ranges (read-only)

I ran no test, plan, init, apply, destroy or aws command, and committed nothing.

5. **PLAN:** NOT RUN. This round allows only fmt and validate, and the change touches only test comments and a test input value.

6. **SECURITY AND COST:** None. No IAM, KMS, network or cost change. The F3 line only documents an existing limit of the tests.

7. **TESTS / VALIDATION:**
- fmt -check: PASS (exit 0)
- validate: PASS (exit 0, "Success! The configuration is valid.")
- ASCII: PASS
- `terraform test`: NOT RUN (not allowed this round). The values do not change any result: per the review, the check and the budget count only test whether the budget is greater than 0, and no assertion reads the amount. The human should still rerun it and file the output, as review item F2 already asks.
- `sbt check`: not relevant, because no file it covers changed.

8. **ROUTED OUT / BLOCKED-ON:**
- `terraform apply`: BLOCKED-ON (owner: human).
- F2 and F4 (filing the raw `terraform test` output and the gate note): orchestrator.
- The `docs/agent-runs/**` ownership ambiguity: human, with factory-engineer for any amendment.

9. **RISKS AND FOLLOW-UPS:**
- These variables are labelled "human-local values (dummies)" in the test: `neptune_engine_version`, `neptune_parameter_group_family`, `embedding_dimensions`, `vector_distance_metric`. `dev.tfvars` says to prefer setting them there, but today they are only commented out, so there is no drift now. If the human later sets real values in `dev.tfvars`, the test variables and their label should be brought in line. I did not change anything for this.
- The human should rerun `terraform test` after this edit (expected: "Success! 25 passed, 0 failed.").
- Two MCP servers (github and terraform) failed to connect this session. They were not needed. The aws-api MCP server is being retired; migration guide: https://github.com/awslabs/mcp/blob/main/src/aws-api-mcp-server/MIGRATION.md
