# Phase 12, re-check after repair round 7b: code-reviewer report

Filed by the orchestrator, verbatim, as returned by code-reviewer. Nothing below the line was edited.

**Review scope (from the orchestrator brief):** the whole of `infra/terraform/tests/root.tftest.hcl` after round 7b, compared with `repair7.diff`, plus the production files and the other test files as needed. The round fixes the human-run failure in `human-test-run-r7.log` (31 passed, 1 failed, 1 skipped).

**Orchestrator notes (not part of the agent's report):**
- **U1:** `sha256sum infra/terraform/tests/root.tftest.hcl` gives `7560af053c6c7b1e4108bb88be1888996138f3028353e020f45d462cf0b1010f`, which matches the expected value.
- **U4:** round 7 recorded no hashes of the production files, so U4 cannot be checked retroactively. From now on, `tf-sources-sha256-r7b.txt` in this folder records the sha256 of every `infra/terraform` source file after round 7b, as a baseline for later rounds.
- **U2:** the reviewer's mutation check uses a scratch copy; infra-engineer's version edits the file and then reverts it. Either one confirms the same thing.

---

1. **STATUS:** COMPLETE

2. **REQUEST:** Phase 12, re-check after repair round 7b. I reviewed C:\Users\kalvi\scholarchain-infra\infra\terraform\tests\root.tftest.hcl, comparing it with docs/agent-runs/phase-12/repair7.diff. I also read main.tf, outputs.tf, modules/runtime/{ingress,main,outputs}.tf, tests/identity_operators.tftest.hcl and tests/pipeline.tftest.hcl.

3. **VERDICT:** APPROVE-RECOMMENDED. This is a recommendation only; the human decides.

**Answers to checks 1 to 6**

1) **Is the fix test-only?** Yes, as far as the files show. The current `check "query_api_not_ready_behind_alb"` (C:\Users\kalvi\scholarchain-infra\infra\terraform\main.tf:313-318) matches the round-7 diff exactly. The other production code I compared also matches the round-7 hunks:
   - the target group `health_check` (path `local.readiness_path`, matcher `"200"`, `traffic-port`) in modules/runtime/ingress.tf:22-43
   - the runtime locals (`readiness_path`, `liveness_path`, `container_health_checks`, grace period)
   - modules/runtime/outputs.tf
   - the root `ingress_probe_paths` output in outputs.tf:36-38

   In the test file, the only differences from the round-7 version are in run `ingress_probes_readyz_and_container_probes_healthz` (root.tftest.hcl:410-454): the comment was replaced and line 424 was added, `expect_failures = [check.query_api_not_ready_behind_alb]`. The files are untracked, so a full byte-level comparison is UNVERIFIED (see below).

2) **Was any assertion removed, reworded or weakened?** No. Every assert in every run matches the round-7 diff exactly, in both condition and error_message: dev_defaults_single_query_api_no_worker_no_queue (4), the ingress probe run (7), the dashboard runs, and identity_operators no_operator_roles_by_default (3). Runs that existed before round 7 are only shown as context in the diff and look unchanged. Nothing was dropped, and no condition was loosened.

3) **Do the asserts still run when expect_failures lists a check block?** Yes, I expect so, with high but not proven confidence. My basis:
   - A failing `check` assert is a warning-level diagnostic. It does not halt the plan. A failing variable validation or precondition does halt it, so later asserts are never evaluated.
   - terraform test evaluates a run's asserts against the finished plan, then compares the failed checkable objects with `expect_failures`.
   - The round-7 result supports this. Run `ingress_with_running_query_api_is_flagged_not_ready` uses identical variables and the same expect_failures, and it passed. So this configuration produces a complete plan, and listing this check satisfies terraform test.
   - The round-7 failure of the probe run was attributed only to the unexpected check. That suggests the 7 asserts were evaluated and passed, but the log is a human summary, not raw output, so that evidence is weak.

   What I cannot rule out without running it is that the asserts are silently skipped, which would make the run pass vacuously. The human can confirm with a one-off mutation (see UNVERIFIED U2).

4) **Would each probe assertion fail if the path or value were wrong?** Yes, all seven would.
   - `path == "/readyz"` is an exact match, and the target group path is wired from `local.readiness_path`.
   - `matcher == "200"` is an exact match, so the old `"200-399"` or a widened matcher fails.
   - `port == 8080`: the target group port is `each.value.port`. A hardcoded or other port fails.
   - `ingress_probe_paths`: readiness comes from the planned target group path, and liveness comes from `probe_paths.liveness`. Both are exact matches. The map is empty unless ingress is on and image_tag is set, so the index itself fails if the output is not wired.
   - `"GET /healthz "`: the trailing space rejects `/healthzz` and `/healthz/x`, and `/health` fails.
   - `"/dev/tcp/127.0.0.1/8080 "`: the trailing space, before `&&`, rejects `80800`, and any other port fails.
   - No loader health check: image_tag is set, so `local.deploy` puts the loader (port null) into `task_specs`. The `if s.port != null` filter is what is being tested, so the assertion has real content.

5) **Do any other runs have a mismatched expect_failures?** No problems found. I checked all three checks: `budget_has_subscribers` (`budget_limit_usd == 0 || emails > 0`), `alarm_topic_has_subscribers`, and `query_api_not_ready_behind_alb` (needs ingress_enabled, image_tag and a service with max_count > 0).
   - The query_api check fires only in the two runs that set ingress_enabled = true with an image_tag, and both list it.
   - `ecs_service_running_with_min_count_1_accepted` and `dashboard_with_service_renders_ecs_widget` set image_tag but leave ingress off, so the check does not fire.
   - Every runtime-default run has image_tag null, so the check does not fire.
   - The file-level emails are non-empty, so the budget and alarm checks fire only in `budget_without_subscribers_is_flagged` and `alarm_topic_without_subscribers_is_flagged`, which list them.
   - The validation-failure runs have no asserts, so the plan halting cannot hide anything. These runs are: neptune x3, ecs_services x5, allowed_account_ids x2, and emr_release_label. In the EMR run, the root variable validation fails before the module precondition is reached.
   - In identity_operators, the three precondition runs have no asserts. The other three runs have satisfied preconditions: no principals; principals with the state location set; pipeline_operator with emr off, so count is 0.
   - In pipeline.tftest.hcl, the two precondition runs have no asserts.
   - `budget_zero_needs_no_subscribers`: budget_limit_usd = 0 makes `budget_has_subscribers` true, alarm_emails is non-empty, and ingress is off, so it trips nothing. It last executed in round 6 (27/0). Round 7 did not touch the foundation budget logic (only the data-key description text), so I expect it to pass.

6) **Expected totals:**
   - identity_operators: 6 passed, 0 failed, 0 skipped
   - pipeline: 4 passed, 0 failed, 0 skipped
   - root: 23 passed, 0 failed, 0 skipped
   - Total: 33 passed, 0 failed, 0 skipped. This matches the human's expectation, and the round-7 total (31 + 1 + 1 = 33).

4. **FINDINGS:**
   - **NIT**, C:\Users\kalvi\scholarchain-infra\infra\terraform\tests\root.tftest.hcl:247-258 and 416-424. Evidence: run `ingress_with_running_query_api_is_flagged_not_ready` now uses the same variables and expect_failures as `ingress_probes_readyz_and_container_probes_healthz`, so it adds no coverage of its own. Why it matters: it is harmless redundancy. Keep it if the human wants a separate, named run for the check. No action is required. Owner: infra-engineer.

   No BLOCKING, MAJOR or MINOR findings.

5. **UNVERIFIED:**
   - **U1, file hash.** I could not confirm that root.tftest.hcl has sha256 7560af053c6c7b1e4108bb88be1888996138f3028353e020f45d462cf0b1010f, because I have no shell. Command: `Get-FileHash -Algorithm SHA256 C:\Users\kalvi\scholarchain-infra\infra\terraform\tests\root.tftest.hcl`
   - **U2, asserts execute alongside an expected check failure (check 3).** Confirm with a throwaway mutation outside the reviewed tree: in a scratch copy of the module, change `"/readyz"` in the first assert of the probe run to `"/readyzX"`, then run `terraform -chdir=<scratch-copy> test -filter=tests/root.tftest.hcl`. That run must FAIL on that assert. Revert or discard the copy.
   - **U3, the totals (check 6).** Command: `terraform -chdir=infra/terraform init -backend=false -input=false` then `terraform -chdir=infra/terraform test`. Expected: 33 passed, 0 failed, 0 skipped.
   - **U4, production .tf byte-identical to round 7.** All files are untracked and no production hashes were recorded in round 7, so I could only compare the touched hunks by content. To confirm, hash all `infra/terraform/**/*.tf` now and compare with any copy the orchestrator kept from round 7. Otherwise, the human should note that this cannot be established retroactively.

6. **OWNERSHIP AUDIT:**
   - infra/terraform/tests/root.tftest.hcl: writer infra-engineer (repair 7b), owner infra-engineer (infra/terraform/**). OK.
   - No other path changed in 7b, as far as the comparison shows.
   - docs/agent-runs/phase-12/human-test-run-r7.log: filed by the orchestrator. Under section 3's proposed (unratified) reading, docs/agent-runs/** belongs to documentation-engineer. This is the same pre-existing orchestrator-filing pattern as earlier rounds, not new drift from 7b.

7. **ROUTED OUT / BLOCKED-ON:** None.

VERDICT: APPROVE
