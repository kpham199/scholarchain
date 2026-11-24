# Phase 12, re-check after repair round 5: code-reviewer report

Filed by the orchestrator, verbatim, as returned by code-reviewer. Nothing below the line was edited.

**Review scope (from the orchestrator brief):** re-check the round-5 changes (F1, F2, F3, F4 infra part, F5, F6, F9 from `review-report-full.md`) in the 10 files listed in `repair5-infra-engineer.md` section 3. F7, F8, F10, F11 and F12 are out of scope.

**Orchestrator check (not part of the agent's report):**
- Read `modules/observability/dashboard.tf:15-18` and `:51-56`. Both widgets build `metrics` with `flatten([for ... : [[row], [row], ...]])`, as R5-1 states.
- Read `locals.tf:34`. `query_session` has `pitr = false`, as R5-2 states.
- That Terraform's `flatten` is recursive (U-a) has not been run in this session.

---

## Phase 12 repair round 5 re-check (code-reviewer, read-only)

The F1 fix is incomplete. Both widgets it touched still render the wrong shape, and one of the two new test runs will fail. F2, F3, F4 (infra part), F5 and F9 are fixed correctly. F6 is fixed, but the printed warning has one inaccuracy.

1. **STATUS:** COMPLETE
2. **REQUEST:** re-check of round 5 (F1, F2, F3, F4 infra part, F5, F6, F9) on branch `phase-12-infra`, in the 10 files listed in section 3 of `docs/agent-runs/phase-12/repair5-infra-engineer.md`.
3. **VERDICT:** CHANGES-REQUIRED (recommendation only; the human decides).

### 4. Findings

**R5-1, MAJOR: F1 is not fully fixed. `flatten` turns the metrics of the ECS and DynamoDB widgets into one flat list, and the new run `dashboard_with_service_renders_ecs_widget` will fail.**
- **Where:**
  - `infra/terraform/modules/observability/dashboard.tf:16-19` (ECS widget)
  - `infra/terraform/modules/observability/dashboard.tf:52-57` (DynamoDB widget)
  - `infra/terraform/tests/root.tftest.hcl:288-291`
- **Evidence:**
  - Terraform's `flatten` flattens nested lists all the way down, not one level. The docs give `flatten([[["a","b"], []], ["c"]])` = `["a","b","c"]`.
  - `flatten([for k, s in ... : [[...cpu...], [...mem...]]])` is therefore not a list of two metric arrays. For one service it is a flat list of 12 strings.
  - The DynamoDB widget is present at dev defaults (five tables). Its metrics become a flat list of 90 elements: 80 strings and 10 `{yAxis}` objects.
- **Consequences:**
  - **(a) The new run fails.** The ECS widget has 12 metrics, not 2, so `length(w.properties.metrics) == 2` is false. Expect 26 of 27 tests to pass, not 27.
  - **(b) The F1 goal is still not met.** CloudWatch expects `metrics` to be an array of arrays, so the DynamoDB widget will very likely make PutDashboard reject the body on the first apply at dev defaults. That is the failure F1 was meant to prevent (INFERRED, same schema basis as U1).
  - **(c) The dev-defaults run passes, but only by accident.** The DynamoDB list is long and non-empty, and the assertions do not check its shape.
  - This bug was already there before round 5. My full-scope review missed it, and I am raising it now because it is in the exact lines F1 changed.
- **Fix (owner: infra-engineer):**
  - Build each metric entry as its own list element without `flatten`. Examples: `concat([for ... : [cpu-row]], [for ... : [mem-row]])`, or `[for p in setproduct(values(var.ecs_service_names), ["CPUUtilization","MemoryUtilization"]) : ["AWS/ECS", p[1], "ClusterName", var.ecs_cluster_name, "ServiceName", p[0]]]`.
  - Do the same for DynamoDB, which has four rows per table, two of them with the `{yAxis}` object.
  - Add a shape assertion to both dashboard runs: every metric entry is an array, e.g. `alltrue([for w in widgets : alltrue([for m in w.properties.metrics : can(m[0])])])`.
  - Assert the DynamoDB widget has 20 entries at dev defaults (5 tables x 4).
  - Without these assertions, the tests cannot catch this class of bug.

**R5-2, MINOR: the F6 warning printed at run time says every DynamoDB table gets a 35-day system backup. One table gets none.**
- **Where:** `scripts/cleanup/cleanup.sh:147-148` (the printed block). The header at lines 28-31 is correct ("per PITR-enabled table").
- **Evidence:**
  - PITR is set per table (`modules/dynamodb/main.tf:47`, `enabled = each.value.pitr`).
  - `infra/terraform/locals.tf:34` sets `query_session` to `pitr = false`, so that table gets no system backup.
  - The repair report's statement "I confirmed PITR is enabled in `modules/dynamodb/main.tf:46`" is true only for four of the five tables.
- **Why it matters:** the warning overstates what survives the teardown, which is the unsafe direction for a data-loss notice.
- **Fix (owner: infra-engineer):** change line 148 to say "one system backup per PITR-enabled table (all except QuerySession)", or similar.

**R5-3, NIT: `infra/terraform/variables.tf:372` is slightly too broad.**
- It says a secret "under a customer managed key cannot be read".
- A secret encrypted with the data key itself could be read, given a suitable key policy.
- `modules/identity/main.tf:245` gets this right ("any other customer managed key"). Align the variable description with it. Owner: infra-engineer.

### Checked and found sound

- **F1, dev-defaults run:**
  - It would fail on the pre-fix code: `flatten([])` is `[]`, so the ECS widget had 0 metrics and the title assertion also fails. It passes now.
  - `dashboard_body` is plausibly known at plan under the mock. It is a required configured attribute, and every input is a configured name: SQS, ECS cluster and service names, Neptune ID, DynamoDB table names, namespace and environment.
  - The pipeline and ingress widgets are off in both runs, because the condition is known false. So `state_machine_arn` and `alb_arn_suffix` are not used.
  - Apart from R5-1, every other widget has a literal, non-empty metrics list.
  - The `cond ? [] : [{...}]` inside `concat` follows the pattern already used for the pipeline and ingress widgets, and `validate` passed.
- **F2:** `aws_lb_listener_rule.this` (`ingress.tf:60-82`) refers only to the listener and the target group, so the new `depends_on` creates no cycle. A `depends_on` on an empty for_each resource is valid when ingress is off.
- **F3 (`scripts/deploy/deploy.sh:60-78, 158-178`):**
  - When `sc_die` runs inside `$(remote_jar_sha256 ...)`, it exits the subshell with 1. The plain assignment then fails, and `set -e` stops the parent. The 412 re-check (line 166) runs inside a then-body, where errexit applies.
  - Each case is refused, never overwritten:
    - object without metadata (`None` or empty)
    - head-object errors other than 404, including 403
    - 409 ConditionalRequestConflict
    - a CLI that does not know `--if-none-match`
  - The old `aws s3 cp` fallback is gone. Quoting is correct.
- **F4 (infra part, `run-bounded-pipeline.sh:179-195`):**
  - The sha256 must match `^[0-9a-f]{64}$`, so a missing (`None`) or malformed value fails.
  - `sc_die` runs in the main shell, because the while loop reads from process substitution.
  - `jobJars` is recorded.
- **F5 (`run-bounded-pipeline.sh:203-213, 245-246`):**
  - `OUT_PREFIXES`: `,` binds tighter than `|`, so the five prefixes are collected correctly. `jq -e` with an empty `select` exits 4, which triggers `sc_die`, and a missing `data_prefixes` value does the same.
  - The prefixes are validated to end in `/` (`variables.tf:190`), so `startswith` cannot match a sibling prefix.
  - The `any(gen; cond)` usage is correct.
  - `OUTPUTS` and `JARS` are set before the EXIT trap is installed, so `--argjson` in the record is always valid.
  - The "superset" limitation is stated in the record.
- **F6:**
  - The warning is a quoted heredoc, so `$DeletedTableBackup` stays literal.
  - It prints in both modes, after the data-at-risk listing and before any confirmation is checked.
  - `cleanup_mode` handling, the confirmations, and the plan-only path are unchanged. No apply or destroy is run.
  - The S3 statements match `force_destroy = var.cleanup_mode` (`data_lake/main.tf:34`, `vectors/main.tf:22`) and the versioning on data and artifacts.
- **F9:** the variable description and comments change only. The `LlmSecret` statement is unchanged, so there is no IAM change.
- **Secrets and non-ASCII:** a Grep found no non-ASCII characters in the changed files, and no key or password patterns in `infra/terraform/**` or `scripts/**`.

### 5. UNVERIFIED

- **U-a: whether `flatten` is recursive (R5-1).** I am relying on the Terraform docs and go-cty behaviour. To confirm: `terraform -chdir=infra/terraform console`, then `length(flatten([[["a","b"],["c","d"]]]))`. Expect 4, not 2.
- **U-b: the test totals.** Run `terraform -chdir=infra/terraform init -backend=false -input=false` then `terraform -chdir=infra/terraform test`. On the current code I expect `dashboard_with_service_renders_ecs_widget` to fail its first assertion (26 passed, 1 failed). The report's expected 27 passed is not supported.
- **U-c: whether CloudWatch rejects empty or flat `metrics`.** This is U1 from the full review, and still not confirmed.
- **U-d: the AWS CLI error text.** I did not confirm the exact `PreconditionFailed` and 404 wording or the CLI version that supports `--if-none-match`. This is safe either way, because a mismatch makes the script stop.
- **U-e: script syntax.** `bash -n scripts/deploy/deploy.sh scripts/reproduce/run-bounded-pipeline.sh scripts/cleanup/cleanup.sh` was reported passing by infra-engineer. I did not run it.

### 6. OWNERSHIP AUDIT

| Path | Writer | Owner per docs/agents.md | Match |
|---|---|---|---|
| infra/terraform/modules/observability/dashboard.tf | infra-engineer | infra-engineer | yes |
| infra/terraform/modules/observability/outputs.tf | infra-engineer | infra-engineer | yes |
| infra/terraform/tests/root.tftest.hcl | infra-engineer | infra-engineer (infra/terraform/**) | yes |
| infra/terraform/modules/runtime/main.tf | infra-engineer | infra-engineer | yes |
| infra/terraform/variables.tf | infra-engineer | infra-engineer | yes |
| infra/terraform/modules/identity/main.tf | infra-engineer | infra-engineer | yes |
| infra/terraform/environments/dev.local.tfvars.example | infra-engineer | infra-engineer | yes |
| scripts/deploy/deploy.sh | infra-engineer | infra-engineer (scripts/deploy/**, section 3 reading, pending ratification) | yes |
| scripts/reproduce/run-bounded-pipeline.sh | infra-engineer | infra-engineer (scripts/reproduce/**) | yes |
| scripts/cleanup/cleanup.sh | infra-engineer | infra-engineer (scripts/cleanup/**) | yes |

No mismatches. The temporary `tests/observability.tftest.hcl` that infra-engineer created and deleted does not exist now.

### 7. ROUTED OUT / BLOCKED-ON

- R5-1, R5-2 and R5-3: infra-engineer, through the orchestrator.
- F4, embedded jar revision: build-engineer (unchanged).
- F7, F8, F10, F11, F12: out of scope as instructed. Round 5 did not make them worse.
- Running `terraform test` and confirming U-a and U-c: the human.

Files referenced:
- C:\Users\kalvi\scholarchain-infra\infra\terraform\modules\observability\dashboard.tf
- C:\Users\kalvi\scholarchain-infra\infra\terraform\tests\root.tftest.hcl
- C:\Users\kalvi\scholarchain-infra\scripts\cleanup\cleanup.sh
- C:\Users\kalvi\scholarchain-infra\infra\terraform\locals.tf
- C:\Users\kalvi\scholarchain-infra\infra\terraform\variables.tf

VERDICT: REQUEST_CHANGES
