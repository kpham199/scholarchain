# Phase 12, re-check after repair round 6: code-reviewer report

Filed by the orchestrator, verbatim, as returned by code-reviewer. Nothing below the line was edited.

**Review scope (from the orchestrator brief):** the four files changed in repair round 6 (`repair6-infra-engineer.md`), checked against R5-1, R5-2 and R5-3 in `review-report-r5.md`.

---

## Phase 12 re-check after repair round 6 (code-reviewer, read-only)

Round 6 fixes all three round-5 findings: R5-1, R5-2 and R5-3. I found no new problems in the four changed files. The only open items are things nobody has run yet, listed under UNVERIFIED. The main one is `terraform test`, which the human will run.

1. **STATUS:** COMPLETE
2. **REQUEST:** re-check of repair round 6 on branch `phase-12-infra` (files untracked), limited to `infra/terraform/modules/observability/dashboard.tf`, `infra/terraform/tests/root.tftest.hcl` (the two dashboard runs), `scripts/cleanup/cleanup.sh` (the printed WARN block) and `infra/terraform/variables.tf` (the `llm_secret_arn` description).
3. **VERDICT:** APPROVE-RECOMMENDED (recommendation only; the human decides).

### 4. Findings

None at CRITICAL, MAJOR, MINOR or NIT.

**R5-1 is fixed.**

- **Metric shape.** Both widgets now build `metrics` with `concat` of for-expressions (`dashboard.tf:19-22` for ECS, `:56-61` for DynamoDB). `concat` joins its arguments one level only, and each for-expression produces a list of 6-element (ECS) or 4- or 5-element (DynamoDB) rows. So `metrics` is a list of rows in both widgets.
- **yAxis objects.** The `{ yAxis = "right" }` object is still the last element of both DynamoDB throttle rows (`:59-60`).
- **No `flatten(` calls remain.** A Grep over `infra/terraform/**/*.tf` and `*.hcl` matches only the three comments that explain why `flatten` is not used.
- **Every other widget is a non-empty list of rows**, at dev defaults and with one service:
  - SQS: 3 rows. Neptune: 5 rows. Both API and LLM application widgets: 3 and 5 rows. All are literal.
  - EMR: 3 rows, each `[{expression, id, label}]`. That is a list holding one object, which is the documented form for a metric-math row.
  - Pipeline and ingress widgets: not rendered in either run, because `emr_enabled` and `ingress_enabled` are false (`main.tf:301-302`). When they are rendered, they have 3 literal rows each.
- **DynamoDB 20-row count.**
  - `main.tf:298` passes `module.dynamodb.table_names` to the observability module.
  - That output is `{ for k, t in aws_dynamodb_table.this : k => t.name }` (`modules/dynamodb/outputs.tf:1`).
  - The table resource uses `for_each = var.tables`, and `var.tables` is `local.dynamo_tables` (`main.tf:120`), which has 5 entries (`locals.tf:31-37`).
  - So the widget has 5 x 4 = 20 rows in both runs, since neither run changes the tables.
- **ECS 2-row count.** With one service (`query-api`), the result is concat of [CPU row] and [memory row], which is 2 rows. The assertion checks only the count, so the CPU-then-memory order cannot affect it.
- **The shape predicate `can(m[0]) && !can(tostring(m))`**, applied to `jsondecode` output:
  - A JSON array decodes to a tuple. `m[0]` succeeds and `tostring` fails, so the predicate is true. This includes the EMR rows and rows that end with an object.
  - A string cannot be indexed, so `can(m[0])` is false (and `tostring` would also succeed). The predicate is false.
  - An object indexed with `0` fails with an invalid index, so the predicate is false. Numbers are handled the same way.
  - Both parts are wrapped in `can()`, so neither part can raise an error, and it does not matter whether `&&` short-circuits.
  - `alltrue` receives a tuple of bools, which converts to `list(bool)`. Both assertions evaluate to a bool.
  - The multi-line for and `if` clauses sit inside brackets, so the line breaks are valid HCL. `validate` passed, as reported by infra-engineer.
- **The new assertions would have failed on the round-5 code.** That code produced a flat DynamoDB list (80 strings and 10 objects, 90 entries), so the shape check fails and the 20-row filter matches 0 widgets. In the with-service run, the ECS list was 12 strings, so the 2-row and shape checks also fail. This depends on U-a below.
- **Title and length comparisons are not unknown at plan.** Every input to the body comes from configuration:
  - the cluster and service names (`aws_ecs_*.name`) and the table names (`aws_dynamodb_table.name`), all of which are configured
  - the namespace and environment
  - the region, from the mocked `aws_region` data source
  - the SQS and Neptune names, which the round-5 review already found known
  - `dashboard_body` itself, a required configured attribute that the mock provider does not change
  - Every widget has a `properties.title`, so the `if` filter never reads a missing attribute.
- **Type unification.** The `cond ? [] : [{...}]` pattern inside the outer `concat` is unchanged from round 5, and `validate` passed.

**R5-2 is fixed** (`cleanup.sh:147-150`).

- The printed text now says "one system backup per PITR-enabled table" and states that QuerySession has PITR off and gets no system backup at all.
- That matches the configuration: `locals.tf:34` sets `query_session` to `pitr = false`, the other four tables have `pitr = true`, and `modules/dynamodb/main.tf:46-48` applies the setting per table.
- The heredoc is still quoted (`<<'WARN'`, line 142), so `$DeletedTableBackup` stays literal.
- The warning still prints after the data-at-risk listing and before both the list-only exit (line 158) and the confirmations (line 163). The header comment (lines 28-31) agrees with it.

**R5-3 is fixed** (`variables.tf:372`).

- The description now says "a secret under any other customer managed key cannot be read", right after "kms:Decrypt only on the data key".
- This matches the wording in `modules/identity/main.tf:244-245`. Only the description changed: there is no IAM change.

**Regressions, non-ASCII and secrets:**

- I found no regressions.
- A Grep found no non-ASCII characters in the four files.
- A Grep found no AKIA, private-key, `password =` or `secret_key` patterns in `infra/terraform` `.tf`/`.hcl` files or in `cleanup.sh`.
- The DynamoDB rows are now grouped by metric instead of by table. That changes only the display order, and the order is deterministic because for-expressions over a map iterate keys in lexical order.

### 5. UNVERIFIED

- **U-b: test totals.** Expected 27 passed: root 17, pipeline 4, identity 6. The run counts come from infra-engineer's grep and were not re-counted here. To verify: `terraform -chdir=infra/terraform init -backend=false -input=false` then `terraform -chdir=infra/terraform test`.
- **U-a: whether `flatten` is recursive.** This no longer affects the current code, which does not call `flatten`. It only supports the claim that the new assertions would have failed on the round-5 code. To verify: `terraform -chdir=infra/terraform console`, then `length(flatten([[["a","b"],["c","d"]]]))`. Expect 4.
- **U-c: whether CloudWatch PutDashboard accepts the body.** The body now matches the documented array-of-arrays schema, but this is not confirmed. It can only be confirmed by a human-reviewed plan and apply in `dev`.
- **fmt, validate and `bash -n` passes.** These were reported by infra-engineer, and I did not run them. To verify: `terraform -chdir=infra/terraform fmt -check -recursive`, `terraform -chdir=infra/terraform validate`, and `bash -n scripts/cleanup/cleanup.sh`.

### 6. OWNERSHIP AUDIT

| Path | Writer | Owner per docs/agents.md | Match |
|---|---|---|---|
| infra/terraform/modules/observability/dashboard.tf | infra-engineer | infra-engineer (infra/terraform/**) | yes |
| infra/terraform/tests/root.tftest.hcl | infra-engineer | infra-engineer (infra/terraform/**) | yes |
| infra/terraform/variables.tf | infra-engineer | infra-engineer (infra/terraform/**) | yes |
| scripts/cleanup/cleanup.sh | infra-engineer | infra-engineer (scripts/cleanup/**, section 3 reading, pending ratification) | yes |

No mismatches.

### 7. ROUTED OUT / BLOCKED-ON

- Running `terraform test` and confirming U-a and U-c: the human.
- `terraform apply`: the human only.
- F7, F8, F10, F11 and F12 from the full review were out of scope, as instructed.

Files referenced:
- C:\Users\kalvi\scholarchain-infra\infra\terraform\modules\observability\dashboard.tf
- C:\Users\kalvi\scholarchain-infra\infra\terraform\tests\root.tftest.hcl
- C:\Users\kalvi\scholarchain-infra\scripts\cleanup\cleanup.sh
- C:\Users\kalvi\scholarchain-infra\infra\terraform\variables.tf
- C:\Users\kalvi\scholarchain-infra\infra\terraform\locals.tf
- C:\Users\kalvi\scholarchain-infra\infra\terraform\main.tf
- C:\Users\kalvi\scholarchain-infra\infra\terraform\modules\dynamodb\outputs.tf
- C:\Users\kalvi\scholarchain-infra\infra\terraform\modules\identity\main.tf

VERDICT: APPROVE
