# Phase 13 prompt (verbatim)

The human's Phase 13 prompt (scope block plus spec work order), as pasted into the orchestrator session on 2026-11-24. Filed by the orchestrator at the start of the phase. Only the paste wrapper added by the session was removed. Nothing below the rule was edited.

---

# PHASE 13: reproducible build, deployment and experiment automation (infra-engineer) — SCOPE BLOCK

Start from: CLAUDE.md, docs/agents.md, docs/agent-runs/phase-12/human-gate.md, docs/agent-runs/phase-11/human-gate.md and docs/agent-runs/phase-10/human-gate.md. The spec work order is below the line "SPEC WORK ORDER".

State of the repository (main):
- Phase 12 already created scripts/deploy/{plan.sh,deploy.sh,rollback.sh,lib/common.sh}, scripts/smoke/smoke-test.sh, scripts/reproduce/run-bounded-pipeline.sh and scripts/cleanup/cleanup.sh. They were reviewed and committed. Do NOT move or rename them and do not rewrite them. Only change one if a real defect blocks this phase, and then say exactly why.
- The spec names scripts at top level (scripts/plan.sh and so on). The spec allows "equivalent commands". Keep the existing layout and add a short mapping table (spec name to actual path) in the report, so the README can cite the real paths.
- Still to create: scripts/check.sh, scripts/package.sh, scripts/experiment/run-experiment.sh (manifest-driven) and scripts/evidence/archive-evidence.sh. Use the layout that matches the existing directories.

Hard limits:
- No live AWS. No aws commands. No terraform plan, apply, destroy, or init with a real backend. Allowed Terraform checks are validate-level only: fmt -check, init -backend=false, validate. The agent does NOT run terraform test (the human runs it). Scripts may CALL these, but you must not execute anything that needs AWS credentials.
- Do not use any wording chosen to dodge the guard hook. Scripts contain honest commands. terraform apply is run only by the human, outside agent sessions.
- Never hardcode account IDs, ARNs or secrets. Default region us-east-2. No secrets in output.
- Mark everything that needs a live environment as UNVERIFIED: the Terraform plan checksum, the deployment path, the smoke test against a real service, a real bounded pipeline run, experiments, and archiving of CloudWatch exports. Provide dry-run or --help modes where possible so they can be exercised locally, and say which paths were only dry-run.
- package.sh: build the Hadoop and Spark artifacts (sbt assembly), stage the service image context with sbt-native-packager, record SHA-256 checksums, and derive tags from the Git commit SHA. Run `docker build` only if a Docker daemon is available. If it isn't, say so and mark the image build UNVERIFIED. Do not install Docker.
- scripts/check.sh must work from a clean checkout after documented prerequisites and must exit nonzero on any failed gate. It runs: constitution and JSON validation, hook syntax checks (bash -n), scalafmt check through sbt (the scalafmt CLI is not on PATH), sbt Test/compile, sbt test, contract and schema validation, bash -n on all scripts, terraform fmt -check and validate. A full sbt run takes 15-50 minutes, so run scripts/check.sh ONCE at the end, and use targeted pieces while developing.
- One sbt at a time. Do not touch .claude/ or .last-test-run. Do not commit or push. Do not write to docs/agent-runs/ (the orchestrator files transcribed reports there, the human writes and signs the gate).
- Each script: bash strict mode, greppable step markers, explicit exit codes, timeouts on cloud operations, retries only for safe idempotent actions, required environment variables documented by name only.

Workflow: infra-engineer builds. The code-reviewer then does an adversarial read-only review of the full diff (secrets, destructive paths, a script that could delete outside the project's resources, quoting and path bugs on Windows and Git Bash, wrong exit codes, claims in comments that the code does not back). Route findings to the owner, rerun, and have the reviewer reread. Time-box: at most TWO repair rounds, then record anything left as an open finding. Do not sign the human gate and do not tick any boxes.

Final report with the standard fields, including command lines, required environment variables by name, the human approval points, the generated evidence, rollback behavior, the spec-to-path mapping table, every UNVERIFIED item, and which gate items cannot be met without a live AWS environment.

---- SPEC WORK ORDER (verbatim from the spec) ----

Phase 13: create reproducible build, deployment, and experiment automation

Purpose: Provide source-controlled commands that reproduce validation, packaging, Terraform planning, deployment, bounded pipeline execution, smoke testing, experiments, evidence archiving, and cleanup without depending on a separately administered CI or CD server.

Why: A project is not reproducible when its successful deployment depends on undocumented commands remembered by one student. The authoritative procedures must live in the repository as inspectable scripts that a grader can run directly.

Use this work order:
Use the infra-engineer agent to create or finalize the source-controlled automation under scripts/ and any optional GitHub Actions workflows that call those scripts.

Required scripts or equivalent commands:

1. scripts/check.sh
- Validate agent constitution files and JSON configuration.
- Run hook syntax checks.
- Run scalafmt check, sbt Test/compile, sbt test, contract validation, schema validation, and shell syntax checks.
- Run Terraform format and validate.
- Exit nonzero on any failed gate.

2. scripts/package.sh
- Build Hadoop and Spark artifacts.
- Build required service images.
- Record checksums and image tags derived from the Git commit SHA.

3. scripts/plan.sh
- Run Terraform plan for the selected environment.
- Record plan file, plan checksum, commit SHA, target account and Region, and a summary of add, change, destroy, IAM, and stateful-resource actions.
- Never apply automatically.

4. scripts/deploy.sh
- Refuse a dirty tree.
- Require an explicitly approved plan checksum or the documented human-approval mechanism.
- Apply or invoke the approved deployment path exactly as documented.
- Record deployed image digests and revisions.

5. scripts/smoke-test.sh
- Check health and readiness.
- Run a bounded researcher query.
- Fetch evidence for at least one returned claim.
- Verify idempotency and one expected error path.

6. scripts/run-bounded-pipeline.sh
- Run or submit the approved bounded Hadoop and Spark pipeline.
- Record dataset snapshot, run IDs, configuration, and output locations.

7. scripts/run-experiment.sh or an equivalent manifest-driven command
- Execute only approved experiment manifests.
- Record commit SHA, resource limits, start and end times, Region, and metric locations.

8. scripts/archive-evidence.sh
- Gather test reports, plan checksum, image digests, run manifests, selected CloudWatch metric exports, experiment outputs, and release metadata into a versioned evidence directory or approved S3 prefix.

9. scripts/cleanup.sh
- List resources targeted for removal.
- Require the documented human confirmation for destructive actions.
- Preserve required state, logs, or final reports according to the cleanup policy.

Automation requirements:
- Bash strict mode or an equivalently strict scripting language configuration.
- No secrets in source control or command output.
- Timeouts on cloud operations.
- Retry only safe idempotent actions.
- Greppable step markers and explicit exit codes.
- Commands must work from a clean checkout after documented prerequisites are installed.
- Optional GitHub Actions may call these scripts, but the scripts remain the authoritative reproducibility interface.

Run every non-destructive script in the bounded non-production environment.
Report command lines, required environment variables by name, human approval points, generated evidence, and rollback behavior.

Gate:
- A clean checkout can run all non-cloud validation through the documented script.
- Terraform planning is reproducible and the plan checksum is archived.
- Deployment cannot proceed without the documented human approval.
- Smoke tests exercise a real bounded collaboration query.
- The same scripts are used in the README reproduction instructions and final demonstration.
