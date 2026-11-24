# Phase 12, repair round 5: infra-engineer report (review-full F1, F2, F3, F4 partial, F5, F6, F9)

Filed by the orchestrator, verbatim, as returned by infra-engineer. Nothing below the line was edited.

**Round scope (approved by the human: "F1 + cheap MINORs"):** fix F1, F2, F3, F4 (the infra-engineer part only), F5, F6 and F9 from `review-report-full.md`, in `infra/terraform/**` and `scripts/**`. Allowed: `fmt -check`, `validate`, `bash -n` and read-only commands. Not allowed: test, plan, apply, destroy, init and aws commands, and committing. F7, F8, F10, F11 and F12 were left out of scope.

---

## Phase 12 repair round 5: F1, F2, F3, F4 (my part), F5, F6 and F9 fixed

1. **STATUS:** COMPLETE. The fixes are done. `fmt -check` and `validate` pass, and `bash -n` passes on all three changed scripts. The new terraform test runs were not run, because `terraform test` is forbidden this round.

2. **REQUEST:** fix review findings F1, F2, F3, F4 (infra-engineer part only), F5, F6 and F9 from `docs/agent-runs/phase-12/review-report-full.md`, in `infra/terraform/**` and `scripts/**` only.

3. **FILES CHANGED** (all inside my artifacts; none of these files is tracked by git yet, so the diffs below are against copies I took before editing)
- `C:\Users\kalvi\scholarchain-infra\infra\terraform\modules\observability\dashboard.tf` (F1)
- `C:\Users\kalvi\scholarchain-infra\infra\terraform\modules\observability\outputs.tf` (F1: new module output used by the test)
- `C:\Users\kalvi\scholarchain-infra\infra\terraform\tests\root.tftest.hcl` (F1: 2 new runs)
- `C:\Users\kalvi\scholarchain-infra\infra\terraform\modules\runtime\main.tf` (F2)
- `C:\Users\kalvi\scholarchain-infra\scripts\deploy\deploy.sh` (F3)
- `C:\Users\kalvi\scholarchain-infra\scripts\reproduce\run-bounded-pipeline.sh` (F4, F5)
- `C:\Users\kalvi\scholarchain-infra\scripts\cleanup\cleanup.sh` (F6)
- `C:\Users\kalvi\scholarchain-infra\infra\terraform\variables.tf` (F9: description of `llm_secret_arn` only)
- `C:\Users\kalvi\scholarchain-infra\infra\terraform\modules\identity\main.tf` (F9: comment only)
- `C:\Users\kalvi\scholarchain-infra\infra\terraform\environments\dev.local.tfvars.example` (F9: comment only)

I also created `infra/terraform/tests/observability.tftest.hcl` and deleted it in the same session. A run with a `module {}` block made `validate` fail with "Module not installed" until `terraform init` is run, and init is forbidden. It does not exist now.

### Diffs

**F1: `modules/observability/dashboard.tf`.** The ECS widget and the DynamoDB widget each became their own conditional list inside `concat`, the same pattern as the pipeline and ingress widgets. A header comment explains why.
```
+# Every metric widget must carry at least one metric: CloudWatch PutDashboard rejects a metric
+# widget whose metrics list is empty. ... (7 comment lines)
 locals {
   region = var.region
   widgets = concat(
+    length(var.ecs_service_names) == 0 ? [] : [{
+      type = "metric", width = 12, height = 6
+      properties = {
+        title = "ECS CPU and memory by service", region = local.region, stat = "Average", period = 300
+        metrics = flatten([for k, s in var.ecs_service_names : [ ...CPU..., ...Memory... ]])
+      }
+    }],
     [
-      { ...ECS widget (unconditional)... },
       { SQS }, { Neptune },
-      { ...DynamoDB widget (unconditional)... },
+    ],
+    length(var.dynamodb_table_names) == 0 ? [] : [{ ...DynamoDB widget, metrics unchanged... }],
+    [
       { EMR }, { App latency }, { App LLM },
     ],
     pipeline (unchanged), ingress (unchanged))
```
- I checked every widget. Only the ECS widget (around line 10) and the DynamoDB widget (line 44) build their metrics with a for-expression. All the others are literal lists, or are already conditional (pipeline, ingress).
- Widget order is unchanged.

**F1: `modules/observability/outputs.tf`**
```
+# Rendered dashboard JSON. Exposed for tests/root.tftest.hcl (the root module does not re-export
+# it), which decodes it at plan time to check that no widget has an empty metrics list.
+output "dashboard_body" { value = aws_cloudwatch_dashboard.this.dashboard_body }
```

**F1: `tests/root.tftest.hcl`.** Two runs were inserted before `budget_zero_needs_no_subscribers`, which stays last. Its "Kept last" comment was updated to "Kept last (with the dashboard runs above): it references a child-module output in an assertion."
```
+run "dashboard_dev_defaults_has_no_empty_metric_widget" {
+  command = plan
+  assert {
+    condition     = alltrue([for w in jsondecode(module.observability.dashboard_body).widgets : length(w.properties.metrics) > 0])
+    error_message = "every dashboard widget must have at least one metric (CloudWatch PutDashboard rejects an empty metrics list)."
+  }
+  assert {
+    condition     = !contains([for w in jsondecode(module.observability.dashboard_body).widgets : w.properties.title], "ECS CPU and memory by service")
+    error_message = "with no ECS services (dev default, image_tag null) the ECS widget must be omitted."
+  }
+}
+run "dashboard_with_service_renders_ecs_widget" {
+  command = plan
+  variables { image_tag = "0000...0000" (40 zeros), ecs_services = { query-api = { ..., desired_count = 1, min_count = 1, max_count = 2, ingress = true } } }
+  assert { exactly one widget titled "ECS CPU and memory by service" with 2 metrics }
+  assert { every widget has >= 1 metric }
+}
```
There is also a 5-line section comment.

**F2: `modules/runtime/main.tf`, around line 242**
```
-  depends_on = [aws_lb_listener.https]
+  # The target group is associated with the load balancer only through the listener rule, and
+  # CreateService fails ("target group ... does not have an associated load balancer") if the
+  # rule does not exist yet. Both resources are count/for_each and empty when ingress is off;
+  # a depends_on on an empty resource is valid and orders nothing.
+  depends_on = [aws_lb_listener.https, aws_lb_listener_rule.this]
```
- The listener rule references only the listener and the target group, never the service, so this adds no cycle. `validate` passes.

**F3: `scripts/deploy/deploy.sh`**
- The header paragraph for `publish-jobs` now says:
  - the object gets metadata `sha256` and `commit`;
  - an object with a different sha256, or with no sha256 metadata, is refused and never overwritten;
  - the upload is a conditional PUT (`put-object --if-none-match '*'`);
  - the AWS CLI must support `--if-none-match`.
- New helper `remote_jar_sha256 <bucket> <key> <errf>`:
  - prints the object's sha256, or `<absent>` on a 404;
  - stops the script on any other head-object error;
  - stops the script when the object exists but its sha256 is empty or `None`.
- New loop body:
```
remote="$(remote_jar_sha256 "$bucket" "$key" "$errf")"
if [ "$remote" = "$JAR_ABSENT" ]; then
  if ! aws s3api put-object --bucket "$bucket" --key "$key" --body "$(sc_native_path "$path")" \
    --if-none-match '*' --metadata "sha256=$sum,commit=$sha" >/dev/null 2>"$errf"; then
    if grep -qE 'PreconditionFailed|\(412\)' "$errf"; then
      remote="$(remote_jar_sha256 "$bucket" "$key" "$errf")"
      [ "$remote" = "$sum" ] || sc_die "... written concurrently with sha256 '$remote', local is $sum (refusing)"
      sc_info "skip: ... published concurrently with the same sha256 $sum"
    else cat "$errf" >&2; sc_die "upload of $path to s3://$bucket/$key failed (evidence above)"; fi
  fi
else
  [ "$remote" = "$sum" ] || sc_die "... exists with sha256 '$remote', local is $sum (refusing to overwrite)"
  sc_info "skip: ... already published (sha256 $sum)"
fi
```
- The old fallback `aws s3 cp ... --metadata` was removed.

**F4 (my part only): `scripts/reproduce/run-bounded-pipeline.sh`**
- The jar check now reads `--query 'Metadata.sha256' --output text` and requires a value matching `^[0-9a-f]{64}$`.
- If the value is missing (`None`) or malformed, the script stops before start-execution with: `s3://.../jobs/<sha>/<job>.jar has no valid sha256 metadata (got '<value>'); republish it with deploy.sh publish-jobs after a human removes it`.
- Each jar is collected into `JARS` as `{<job>: {uri, sha256}}`. The run record gets a new field `jobJars: $jars`.
- The header's "Code version" and "Provenance" paragraphs were updated. They now say the commit is asserted by the object path only, and that an embedded revision is build-engineer work that was not done here.

**F5: same script.** Before the execution input is built, the script derives the outputs list:
```
OUT_PREFIXES="$(jq -ce '[.data_prefixes.value | .curated, .graph, .semantic_context, .bulk_load, .reports] | select(all(.[]; type == "string"))' <<<"$SC_OUTPUTS")" || sc_die ...
OUTPUTS="$(jq -c --arg db "$DATA_BUCKET" --argjson pfx "$OUT_PREFIXES" '
  [ .[] as $s | ($s.args[] | scan("s3://[^ ,;\"]+")) as $u
    | select($u | startswith("s3://" + $db + "/"))
    | ($u | ltrimstr("s3://" + $db + "/")) as $k
    | select(any($pfx[]; . as $p | $k | startswith($p)))
    | {step: $s.name, uri: $u} ] | unique' <<<"$STEPS")"
```
- If the list is empty the script prints a WARN and continues.
- The run record gets `outputs: $outputs` and an `outputsSource` text that states the derivation and its limits.
- **Why step args rather than a list declared in the steps file:**
  - The args are exactly what the jobs receive, so the list cannot drift from the run.
  - Declaring outputs in the steps file would change the steps-file contract. Both this script's validator and the state machine reject extra keys, and the job owners author steps files.
- **Limitation:** the list is a superset. A URI under an output prefix that a step only reads is also listed. `raw/` and `logs/` are excluded.

**F6: `scripts/cleanup/cleanup.sh`.** Text only; `cleanup_mode` behaves exactly as before.
- New header block "NO BACKUP IS KEPT", placed before the data-at-risk text. It covers:
  - **Neptune:** no final snapshot when `cleanup_mode` is true; automated backups go with the cluster.
  - **DynamoDB:** the point-in-time recovery window is lost.
  - **S3:** the data and artifact buckets (versioned) are force-emptied, including noncurrent versions and delete markers. The log bucket and the S3 Vectors bucket and indexes go the same way.
- The script now prints a framed `==> WARNING NO BACKUP IS KEPT BY THIS TEARDOWN.` block in both modes, right after the data-at-risk listing and before any confirmation is checked.
- **Correction to the brief:** the DynamoDB text does not say "PITR backups are lost" without qualification. The AWS DynamoDB developer guide says that deleting a PITR-enabled table creates a system backup, `<table>$DeletedTableBackup`, kept for 35 days at no extra cost (https://docs.aws.amazon.com/amazondynamodb/latest/developerguide/PointInTimeRecovery_Howitworks.html, "Delete a table with PITR enabled"). The text says the PITR window is lost and only that one 35-day system backup remains. I confirmed PITR is enabled in `modules/dynamodb/main.tf:46`.

**F9: documentation only, no IAM change**
- **`variables.tf`, `llm_secret_arn` description, appended:** "REQUIREMENTS (not checked by the validation below): (1) give the FULL ARN including the 6-character suffix ... (...:secret:<name>-AbCdEf); the runtime role's GetSecretValue grant matches this exact ARN, so a partial ARN grants nothing usable. (2) Encrypt the secret with the AWS managed key aws/secretsmanager (the default); the runtime role has kms:Decrypt only on the data key, so a secret under a customer managed key cannot be read."
- **`modules/identity/main.tf`:** a 7-line comment above the `LlmSecret` dynamic statement says the same and points to `data_key_use`.
- **`dev.local.tfvars.example`:** 4 comment lines say the same; the placeholder now reads `"<full arn of a Secrets Manager secret the human created>"`.

4. **COMMANDS RUN** (final state)
- `terraform -chdir=infra/terraform fmt -check -recursive`: exit 0, no output.
- `terraform -chdir=infra/terraform validate -no-color`: exit 0, "Success! The configuration is valid."
  - An earlier run, with the since-deleted `tests/observability.tftest.hcl`, exited 1 with three `Error: Module not installed` errors, one for each `module {}` run block in that file. That is why I deleted the file.
- `bash -n scripts/deploy/deploy.sh`: exit 0.
- `bash -n scripts/reproduce/run-bounded-pipeline.sh`: exit 0.
- `bash -n scripts/cleanup/cleanup.sh`: exit 0.
- Read-only commands: `grep`, `sed -n`, `cat`, `cp` of the original files into the scratchpad (for the diffs), `diff -u`, `grep -c '^run '`, and a non-ASCII `grep -P` over every changed file, which found nothing (exit 1), so the files are plain ASCII.
- One AWS documentation lookup through aws-docs (`search_documentation` and `read_documentation`) for the DynamoDB statement above.
- Not run: no `terraform` test, plan, init, apply or destroy; no `aws` command; no commit.

5. **PLAN:** NOT RUN, because plan and init were forbidden this round. Expected effect on a real plan (INFERRED):
- **F1:** an in-place update of `module.observability.aws_cloudwatch_dashboard.this` (`dashboard_body`) if the dashboard already exists. On a first apply it is created without the ECS widget. Whenever services exist, the DynamoDB widget now sits after the SQS and Neptune widgets as before; the order of the remaining widgets is unchanged.
- **F2:** `depends_on` changes the dependency graph only. No resource diff.
- **F9:** the variable description change gives no resource diff.
- I expect no destroy or replace.

6. **SECURITY AND COST**
- No IAM, KMS or network change. F9 changes only a variable description and comments; no grant was added.
- F3 changes the S3 write path of a script run under the deployment role: `put-object` with a conditional header. `s3:PutObject` is the same action `aws s3 cp` used, so no new permission is expected (INFERRED). The human should still note it.
- Cost: none.

7. **TESTS / VALIDATION**
- `fmt -check`: pass. `validate`: pass. `bash -n` on all three scripts: pass.
- **New runs, both in `tests/root.tftest.hcl`:**
  - `dashboard_dev_defaults_has_no_empty_metric_widget`. **It fails without the fix:** at dev defaults `image_tag` is null, so `module.runtime.service_names` is `{}`. Before the fix the ECS widget was rendered with `"metrics": []`, so `length(w.properties.metrics) > 0` is false for that widget and the first assertion fails. The second assertion, "ECS widget absent", also fails. With the fix the widget is omitted and both pass.
  - `dashboard_with_service_renders_ecs_widget` passes both with and without the fix. It guards against an over-broad fix that drops the widget permanently.
- **Expected `terraform test` totals per file** (INFERRED, not run):

| File | Runs before | Runs after |
|---|---|---|
| `tests/root.tftest.hcl` | 15 | 17 |
| `tests/pipeline.tftest.hcl` | 4 | 4 |
| `tests/identity_operators.tftest.hcl` | 6 | 6 |
| Total | 25 | 27 (all expected to pass) |

- **Whether the body is known at plan** (INFERRED): every value in the body is a configured value, so it should be known even under the mock. That covers the queue names, cluster name, Neptune identifier, table names, service names, region and namespace. If it were unknown, the assertions would fail with an unknown-value error rather than pass silently.
- **Fallback if that happens:** put the same assertions in a module-level test file using `module { source = "./modules/observability" }`. That needs the human to run `terraform init` once so the module is registered.
- **DynamoDB guard not tested:** the root module always passes five fixed tables, so the empty case cannot be reached from the root test. It could only be tested at module level, which is blocked on init as above. Treat that guard as defensive.
- `sbt check`: not relevant; no Scala or sbt files were touched.
- Scripts: syntax only. No behavioural test exists for the shell scripts, and they need live AWS.

8. **ROUTED OUT / BLOCKED-ON**
- **F4, embedded jar revision:** owner build-engineer, through the orchestrator. Not done.
- **Out of scope as instructed:** F7 (human approval needed), F8 (human runs `terraform providers lock`), F10 (build-engineer), F11 and F12.
- **Applying these changes:** BLOCKED-ON the human (owner: human).
- **Running the new test runs:** `terraform test` needs to be run by the human or in a round where it is allowed.

9. **RISKS AND FOLLOW-UPS**
- VERIFIED: `fmt` and `validate` pass, and `bash -n` passes on all three scripts.
- VERIFIED: the AWS docs page cited in F6 says a deleted PITR-enabled table leaves a 35-day system backup.
- VERIFIED: an earlier review records that a child-module output used in a root test assertion was accepted by validate and passed in a run the human reported (`review-report-r3.md:84`). The new runs rely on the same thing.
- INFERRED: `module.observability.dashboard_body` is known at plan under the mock provider (see section 7 for the fallback).
- INFERRED: CloudWatch PutDashboard rejects an empty metrics list. This is the reviewer's U1 and is not tested here. The fix is harmless either way.
- INFERRED: `put-object --if-none-match` needs AWS CLI v2 from about mid-2024 or later. An older CLI fails with an unknown-option error, and the script then stops ("upload ... failed"); it never falls back to an overwrite. Single-PUT uploads are limited to 5 GB, which jars are well under.
- INFERRED: the conditional PUT works against a versioned bucket and under the bucket's SSE and TLS policy, the same as `aws s3 cp` did. No server-side-encryption header requirement was found in the bucket policies.
- INFERRED: the 412 detection pattern (`PreconditionFailed|(412)`) matches the CLI's error text. If it does not, the script still stops rather than overwriting.
- INFERRED: Neptune automated backups are deleted with the cluster. I took this from the reviewer's evidence and did not check it against AWS docs this round.
- **Follow-up (human decision):** tightening the `llm_secret_arn` validation to require the `-XXXXXX` suffix. It is a behaviour change and needs a test, so I left it out of this documentation-only round.
- **Follow-up:** the F5 outputs list is a superset of what is written. If exact outputs are wanted, it needs a steps-file contract change, coordinated through the orchestrator with the job owners and the state-machine validation (mine).
- Nothing is committed. All changes are untracked files on branch `phase-12-infra`.
