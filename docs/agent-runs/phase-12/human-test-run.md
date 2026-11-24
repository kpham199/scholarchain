# Phase 12: human-run terraform test result

Filed by the orchestrator on 2026-11-23, from the human's message, recorded as given.

**Run by:** the human, locally, in the phase-12-infra worktree, with no AWS credentials in use. No agent ran `terraform test` in Phase 12.

**Commands (as reported):**
```
terraform -chdir=infra/terraform init -backend=false
terraform -chdir=infra/terraform test
```

**Result (as reported by the human):** `Success! 25 passed, 0 failed, 0 skipped`

| File | Passed / runs |
|---|---|
| tests/identity_operators.tftest.hcl | 6 / 6 |
| tests/pipeline.tftest.hcl | 4 / 4 |
| tests/root.tftest.hcl | 15 / 15 |

**Earlier human run (before repair round 3), as reported:** 4 passed, 2 failed, 19 skipped. Both failures were "invalid JSON" on `data.aws_iam_policy_document.*.json`. See `repair3-infra-engineer.md`.

**Evidence limits:**
- This is the human's summary. The raw console output is not filed. If it is available, file it next to this record as `human-test-run.log`.
- The record does not say whether this run came before or after repair round 4 (`repair4-infra-engineer.md`: one test input value and two comments in `root.tftest.hcl`). Round 4 changed no assertion, `expect_failures` entry or run order, so the expected result is the same. The gate should still state which file content the run covered.

## Update: final run on the post-round-4 files (raw output filed)

Added by the orchestrator on 2026-11-23. This supersedes the evidence limits above.

- **Raw output:** `human-test-run.log`. The human pasted it into the session after repair round 4 and the review-r4 report. The orchestrator copied it verbatim, keeping trailing spaces as pasted.
- **Commands:** `terraform -chdir=infra/terraform init -backend=false -input=false`, then `terraform -chdir=infra/terraform test`. Provider: hashicorp/aws v6.73.0, from the lock file.
- **Result:** `Success! 25 passed, 0 failed.` All 25 runs are listed as `pass`: identity_operators 6, pipeline 4, root 15. Terraform prints no "skipped" count, and no run is listed as skipped.
- **Files covered:** the orchestrator recorded the following after the paste. A file's last modification is the latest of rounds 3, 3b and 4, and every one comes before the paste.

| File | Last modified (local, -0600) | git hash-object |
|---|---|---|
| infra/terraform/tests/identity_operators.tftest.hcl | 2026-11-23 13:15:16 (round 3) | 4c776b59602b5649fa96d1ac6b89fa78f612a71c |
| infra/terraform/tests/pipeline.tftest.hcl | 2026-11-23 13:15:17 (round 3) | ee42ad27a6996a57d16c5108913fe8d95985b986 |
| infra/terraform/tests/root.tftest.hcl | 2026-11-23 15:12:10 (round 4) | 0fa479cb63f45018d1d112e7a658848afb96b01d |
| infra/terraform/environments/dev.tfvars | 2026-11-23 14:54:57 (round 3b) | 03842276d130ae51e156d987fbb091e371f92e4f |

- **Limit:** the run order in the log matches the round-3/4 file, where `budget_zero_needs_no_subscribers` is last. The log cannot by itself prove the run happened after 15:12:10. It rests on the human pasting it after round 4. `terraform test` does not read `dev.tfvars`.
- The tests run against a mocked AWS provider with `command = plan`. They check structure, variable validations, preconditions and checks. They do not check policy document contents (see the header of `tests/root.tftest.hcl`).
