# Phase 12, repair round 3 follow-up: infra-engineer budget report

Filed by the orchestrator, verbatim, as returned by infra-engineer on 2026-11-23. Nothing below the line was edited.

**Round scope (from the human, recorded as given):** set `budget_limit_usd` to 25 (the human's 25 USD cap) in the committed dev tfvars. Allowed: `terraform fmt -check` and `terraform validate` only. No test, plan, apply, destroy, init or aws commands; no commit.

**Orchestrator note (not part of the agent's report):** the agent flagged that `tests/root.tftest.hcl:61` still sets `budget_limit_usd = 100` although its header says it mirrors `environments/dev.tfvars`. It was left unchanged, so the test files stay exactly as they were in the human's green `terraform test` run. Routed to code-reviewer for a severity call.

---

1. **STATUS:** COMPLETE

2. **REQUEST:** Set `budget_limit_usd = 25` in `infra/terraform/environments/dev.tfvars` and rewrite the comment above it to record the human-confirmed 25 USD cap. Nothing else changes.

3. **FILES CHANGED:**
- Modified: `C:\Users\kalvi\scholarchain-infra\infra\terraform\environments\dev.tfvars` (the only file touched)

The file is untracked, so `git diff` shows nothing for it. This is the exact change:
```
-# Budget alert for the whole account (USD per month). HUMAN: confirm the amount. The alert
-# addresses (budget_notification_emails) go in dev.local.tfvars.
-budget_limit_usd = 100
+# Budget alert for the whole account (USD per month). 25 USD is the human-confirmed cap. An AWS
+# budget only sends alerts; it does not stop spending. The dev baseline is about 155-170
+# USD/month (INFERRED list prices), so tear the stack down the same day it is stood up. The
+# alert addresses (budget_notification_emails) go in dev.local.tfvars.
+budget_limit_usd = 25
```
The setting is now on line 25, not line 23, because the comment grew from 2 lines to 4. The file is plain ASCII: a `grep -P '[^\x00-\x7F]'` found nothing (exit 1).

4. **COMMANDS RUN:**
- `terraform -chdir=infra/terraform fmt -check -recursive`: exit 0, no output.
- `terraform -chdir=infra/terraform validate -no-color`: exit 0. Output: `Success! The configuration is valid.` It ran for more than 120 s, so it moved to the background and finished there.
- Read-only checks, all exit 0 except the non-ASCII grep (exit 1 = no match): Grep and Read calls, plus `sed`, `find` and `grep` in Bash. The same Bash call also ran `git diff --no-index /dev/null /dev/null`, which was a leftover and did nothing. I also started a `timeout 400 tail -f <output file> | grep ...` loop to wait for validate. It went to the background, never matched, and stops by itself at the 400 s timeout. It touches nothing.
- I ran no init, test, plan, apply, destroy or aws commands, and made no commit.

5. **PLAN:** NOT RUN. The task allowed only fmt and validate.

6. **SECURITY AND COST:** No IAM, KMS or network changes. The change only lowers the budget alert threshold to 25 USD. With the existing 50/80/100% notifications in `modules/foundation/main.tf`, alerts should go out at 12.50, 20 and 25 USD. It does not change any spending. The cap is set, but the dev baseline (about 155-170 USD/month, INFERRED) is above it, so staying under it depends on tearing the stack down the same day. The human is deciding the cap here, so no further approval is needed for this edit.

7. **TESTS / VALIDATION:**
- fmt -check: pass.
- validate: pass.
- terraform test: not run (not allowed).
- `sbt check`: not relevant, since no file it covers was touched.

8. **ROUTED OUT / BLOCKED-ON:**
- Apply is BLOCKED-ON (owner: human).

9. **RISKS AND FOLLOW-UPS:**
- **Does anything else depend on the old 100? No, functionally.**
  - `terraform test` does not load `environments/dev.tfvars`. It only auto-loads `terraform.tfvars` and `*.auto.tfvars`, and neither exists here; the only tfvars files are `environments/dev.tfvars` and `environments/dev.local.tfvars.example`.
  - `tests/root.tftest.hcl:61` sets its own `budget_limit_usd = 100`, and no assertion checks that amount. The budget tests only check that a budget with no subscribers gets flagged (line 234) and that a value of 0 creates no budget (line 251).
  - The other `100` matches are unrelated: the 100% notification threshold, an ingress rule priority, and a name-length regex.
  - The `allowed_account_ids` value and the check block in `main.tf:312` work for any value above 0.
- **Comment drift in the test file:** the header at `tests/root.tftest.hcl:9-11` says its variables "mirror environments/dev.tfvars" and should be kept in step. Line 61 still says 100. This file is in my paths, but I was told to change nothing else, so I left it. If you want it aligned, setting line 61 to 25 is a one-line follow-up. Tests pass either way.
- **Plan scope:** these items only take effect once the human plans with both var files:
  - the budget amount goes to 25.00 USD (`limit_amount` is formatted to two decimals);
  - alerts reach nobody until `budget_notification_emails` is set in `dev.local.tfvars`.
- **MCP notices:**
  - The terraform and github MCP servers failed to connect this session. I did not need them.
  - The aws-api MCP server is being retired; see the migration guide at https://github.com/awslabs/mcp/blob/main/src/aws-api-mcp-server/MIGRATION.md.
