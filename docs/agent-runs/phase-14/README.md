# Phase 14: deployment after approval (pointer)

Phase 14 (deployment after approval) was executed on 2026-11-30 inside the phase-17 session. This folder holds no run files of its own; it only points to the evidence.

Evidence:

- [`../phase-17/live-evidence.md`](../phase-17/live-evidence.md): the services deploy, the ECS rollout, the loader attempts and the Neptune load, the ECR scan counts, and the Teardown section.
- [`../phase-17/progress.md`](../phase-17/progress.md): the step-by-step progress notes of the live chain.
- [`../phase-17/logs/plan-checksum.txt`](../phase-17/logs/plan-checksum.txt): the checksum of the second plan (made at `b8adf9d`), recorded before the live window.

Commits deployed, as listed in `live-evidence.md`:

| Commit | Role |
|---|---|
| `c72988e` | first services plan and apply (image tag `c72988ef829e`): 6 added, 2 changed, 0 destroyed |
| `1fef90d` | loader image ships the snappy native library; six storage settings added to the Terraform container environment |
| `ae648d7` | ignores provider drift on the Cloud Map service's empty `health_check_custom_config` block |
| `67701af` | the Neptune bulk-loader client waits up to 180 s; the image tag the successful loader run used |
| `bf32c6e` | one outbound HTTPS rule from the Neptune security group to the S3 gateway endpoint prefix list |

Who ran what: every Terraform apply and the teardown were run by the human. The guard hook blocks agents from running them, and `cleanup.sh` refuses to run inside a Claude Code session.

Not in the evidence, and not claimed here: image digests are **not recorded** (only ECR scan counts are); the raw output of the destroy is not committed; a real query against query-api, `/readyz` and a direct Neptune count were NOT RUN (see `live-evidence.md`).
