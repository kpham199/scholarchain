# Phase 12, repair round 6: infra-engineer report (review-r5 R5-1, R5-2, R5-3)

Filed by the orchestrator, verbatim, as returned by infra-engineer. Nothing below the line was edited.

**Round scope:** this round finishes the human-approved round-5 scope (F1, F6 and F9). It fixes R5-1, R5-2 and R5-3 from `review-report-r5.md`. Allowed: `fmt -check`, `validate`, a read-only `console` for pure functions, `bash -n` and read-only commands. Not allowed: test, plan, apply, destroy, init and aws commands, and committing.

---

1. **STATUS:** COMPLETE

2. **REQUEST:** Phase 12 repair round 6. Fix R5-1 (flatten flattening the dashboard metric rows, plus shape tests), R5-2 (the cleanup.sh warning about DynamoDB backups) and R5-3 (the wording of the llm_secret_arn description). No new scope.

3. **FILES CHANGED:** all four are still untracked on `phase-12-infra`, so `git diff` shows nothing for them. The diffs below are written out by hand. All four are inside infra-engineer paths.
- C:\Users\kalvi\scholarchain-infra\infra\terraform\modules\observability\dashboard.tf
- C:\Users\kalvi\scholarchain-infra\infra\terraform\tests\root.tftest.hcl
- C:\Users\kalvi\scholarchain-infra\scripts\cleanup\cleanup.sh
- C:\Users\kalvi\scholarchain-infra\infra\terraform\variables.tf

**R5-1, dashboard.tf, ECS widget (was lines 16-19):**
```
-        metrics = flatten([for k, s in var.ecs_service_names : [
-          ["AWS/ECS", "CPUUtilization", "ClusterName", var.ecs_cluster_name, "ServiceName", s],
-          ["AWS/ECS", "MemoryUtilization", "ClusterName", var.ecs_cluster_name, "ServiceName", s],
-        ]])
+        # One row per (metric, service). concat joins the per-metric row lists one level only;
+        # flatten() must not be used here, because it is recursive and would merge the rows
+        # into one flat list of strings.
+        metrics = concat(
+          [for k, s in var.ecs_service_names : ["AWS/ECS", "CPUUtilization", "ClusterName", var.ecs_cluster_name, "ServiceName", s]],
+          [for k, s in var.ecs_service_names : ["AWS/ECS", "MemoryUtilization", "ClusterName", var.ecs_cluster_name, "ServiceName", s]],
+        )
```

**R5-1, dashboard.tf, DynamoDB widget (was lines 52-57):**
```
-        metrics = flatten([for k, t in var.dynamodb_table_names : [
-          ["AWS/DynamoDB", "ConsumedReadCapacityUnits", "TableName", t],
-          ["AWS/DynamoDB", "ConsumedWriteCapacityUnits", "TableName", t],
-          ["AWS/DynamoDB", "ReadThrottleEvents", "TableName", t, { yAxis = "right" }],
-          ["AWS/DynamoDB", "WriteThrottleEvents", "TableName", t, { yAxis = "right" }],
-        ]])
+        # One row per (metric, table), grouped by metric; see the ECS widget for why not flatten().
+        metrics = concat(
+          [for k, t in var.dynamodb_table_names : ["AWS/DynamoDB", "ConsumedReadCapacityUnits", "TableName", t]],
+          [for k, t in var.dynamodb_table_names : ["AWS/DynamoDB", "ConsumedWriteCapacityUnits", "TableName", t]],
+          [for k, t in var.dynamodb_table_names : ["AWS/DynamoDB", "ReadThrottleEvents", "TableName", t, { yAxis = "right" }]],
+          [for k, t in var.dynamodb_table_names : ["AWS/DynamoDB", "WriteThrottleEvents", "TableName", t, { yAxis = "right" }]],
+        )
```
- **Why this shape is correct (INFERRED from Terraform function semantics, not run):**
  - `concat` joins its list arguments one level only.
  - Each for-expression yields a list whose elements are row tuples, so every row stays its own element.
  - The `{ yAxis = "right" }` objects stay on both throttle rows.
- **Row order:**
  - ECS: all CPU rows, then all memory rows.
  - DynamoDB: grouped by metric (Read, Write, ReadThrottle, WriteThrottle), and by table within each group. Before, the order was per table.

**R5-1, root.tftest.hcl, run `dashboard_with_service_renders_ecs_widget`:** I kept the existing assertion that the ECS widget has exactly 2 metrics. Two assertions were added after its existing two:
```
+  # Same shape check as the dev-defaults run; here it also covers the ECS widget. Round-5 code
+  # failed it: the ECS metrics were one flat list of 12 strings.
+  assert {
+    condition = alltrue([
+      for w in jsondecode(module.observability.dashboard_body).widgets :
+      alltrue([for m in w.properties.metrics : can(m[0]) && !can(tostring(m))])
+    ])
+    error_message = "every metrics entry in every dashboard widget must be a list (one metric row), not a flat string or object."
+  }
+  assert {
+    condition = length([
+      for w in jsondecode(module.observability.dashboard_body).widgets : w
+      if w.properties.title == "DynamoDB consumed capacity and throttles" && length(w.properties.metrics) == 20
+    ]) == 1
+    error_message = "the DynamoDB widget must have exactly 20 metric rows (5 tables x 4 metrics)."
+  }
```

**R5-1, root.tftest.hcl, run `dashboard_dev_defaults_has_no_empty_metric_widget`:** the same shape assertion was added (its comment says round-5 DynamoDB metrics were "one flat list of 80 strings and 10 {yAxis} objects"). The same 20-row DynamoDB assertion was added, with the comment "Dev defaults: five DynamoDB tables x four metrics = 20 rows. Round-5 code gave 90 entries."

**R5-2, cleanup.sh, printed WARN heredoc:**
```
 ==> WARNING  - DynamoDB: the point-in-time recovery window is lost. AWS keeps only
-==> WARNING    one system backup per table (<table>$DeletedTableBackup) for 35 days.
+==> WARNING    one system backup per PITR-enabled table (<table>$DeletedTableBackup)
+==> WARNING    for 35 days. QuerySession has PITR off (infra/terraform/locals.tf),
+==> WARNING    so it gets NO system backup at all.
```
- I did not derive the wording from config. No Terraform output exposes the per-table `pitr` value, and adding one would be new scope.
- The heredoc is quoted (`'WARN'`), so `$DeletedTableBackup` stays literal.
- The header comment (lines 28-31) already said "per PITR-enabled table" and is unchanged.

**R5-3, variables.tf, description of `llm_secret_arn`:**
```
-... so a secret under a customer managed key cannot be read."
+... so a secret under any other customer managed key cannot be read."
```

4. **COMMANDS RUN:**
- `echo 'length(flatten([[["a","b"],["c","d"]]]))' | timeout 60 terraform -chdir=infra/terraform console`: exit 1. Output: "Error: Backend initialization required, please run "terraform init" ... Initial configuration of the requested backend "s3"". Per the limits, I skipped console and did not run init. Whether flatten is recursive is still unconfirmed by execution.
- `terraform -chdir=infra/terraform fmt -check -recursive`: exit 0, no output.
- `terraform -chdir=infra/terraform validate -no-color`: exit 0, "Success! The configuration is valid."
- `bash -n scripts/cleanup/cleanup.sh`: exit 0.
- `grep -c '^run ' infra/terraform/tests/*.tftest.hcl`: identity_operators 6, pipeline 4, root 17.
- `grep -rn "flatten(" infra/terraform --include=*.tf --include=*.hcl` and `grep -rn "flatten" infra/terraform --exclude-dir=.terraform`: exit 0. The only matches are the three comments I added (dashboard.tf:17, dashboard.tf:55, root.tftest.hcl:277). No `flatten(` call is left.
- `LC_ALL=C grep -nP '[^\x00-\x7F]'` on the four changed files: exit 1, meaning no non-ASCII characters.
- `git diff --stat`: empty, because the files are untracked.
- Read-only `grep` and `sed -n` on locals.tf, main.tf, modules/dynamodb/outputs.tf, modules/observability/variables.tf, modules/identity/main.tf and cleanup.sh.

5. **PLAN:** NOT RUN. The orchestrator's limits exclude plan and init for this round.

6. **SECURITY AND COST:** There are no IAM, KMS or network changes. The variables.tf edit changes description text only. There is no cost change: the dashboard is the same resource and only the body shape changes.

7. **TESTS / VALIDATION:**
- fmt: pass (VERIFIED).
- validate: pass (VERIFIED).
- `bash -n` cleanup.sh: pass (VERIFIED).
- `terraform test`: NOT RUN (excluded).
- `sbt check`: not relevant, since no file covered by sbt changed.

**Expected `terraform test` totals (INFERRED):**
- root.tftest.hcl: 17 runs, 17 pass.
  - Run count: 17 (VERIFIED by grep).
  - Dev defaults: the ECS widget is absent. Every remaining widget has literal rows or concat rows. DynamoDB has `module.dynamodb.table_names`, a map of the 5 tables in `locals.dynamo_tables`, giving 5 x 4 = 20.
  - The with-service run has one service (`query-api`), so the ECS widget has 2 rows. The DynamoDB widget still has 20.
  - Shape: every widget's entries are row tuples, including the EMR rows `[{expression...}]`, where `m[0]` is valid and `tostring` fails.
- identity_operators.tftest.hcl: 6 runs, 6 pass. Untouched this round; I am relying on the previous round's expectation.
- pipeline.tftest.hcl: 4 runs, 4 pass. Same basis.
- Total: 27 runs, 27 pass.

**Why each new assertion fails on the round-5 code (INFERRED, given recursive flatten as documented):**
- **Shape assertion, dev-defaults run:** the DynamoDB metrics were one flat list of 80 strings and 10 objects. For a string entry, `can(m[0])` is false (a string cannot be indexed) and `can(tostring(m))` is true. For an object entry, `m[0]` is an invalid index, so `can` is false. Either way the condition is false.
- **Shape assertion, with-service run:** the ECS metrics were 12 strings, so it fails the same way. The DynamoDB widget also fails it.
- **20-row DynamoDB assertion, both runs:** the round-5 DynamoDB list had 90 entries (5 x (4+4+5+5)), so the filter matched 0 widgets and 0 != 1.
- **Existing ECS assertion (2 rows), with-service run:** round 5 gave 12, so it failed, as the reviewer predicted. It passes now with 2.

8. **ROUTED OUT / BLOCKED-ON:**
- Terraform apply is always BLOCKED-ON the human.
- Running `terraform test` (which needs `init -backend=false`) to confirm the totals above: owner is the human or orchestrator.
- Confirming that flatten is recursive by execution (U-a): console needs an initialized backend, so this is also with the human or orchestrator.

9. **RISKS AND FOLLOW-UPS:**
- **U-c is still open:** I have not verified whether CloudWatch PutDashboard accepts the body. The rows now match the documented array-of-arrays metrics schema (INFERRED).
- **The shape test has a blind spot:** the predicate `can(m[0]) && !can(tostring(m))` rejects strings, objects and numbers. A list of lists would also pass it, which is acceptable because nothing in the module produces one.
- **Flatten audit:** besides the two fixed sites, no other `flatten(` is used anywhere in infra/terraform (VERIFIED by grep). Nothing else needed fixing.
- Do not commit was respected: nothing was committed, and docs/** was not touched.
