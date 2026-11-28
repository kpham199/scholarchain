# Phase 17: items that need a human decision or action

Written by the orchestrator (Claude Code main session), started 2026-11-28. Each item names the task it came from and the exact command where one applies. No agent has run any of these.

## From task 7 (fresh-clone rehearsal)

- **Remove the rehearsal clone** when you no longer need it. No agent deletes it. It is a default Git for Windows clone of `origin/main` at `ba29d1f`, made on 2026-11-28 at `C:\Users\<user>\fresh-scholarchain`. From Git Bash: `rm -rf /c/Users/<user>/fresh-scholarchain`.

## From task 1 (er-gold diagnosis)

- Decide whether to approve a diagnostic run that dumps the resolver drafts for the split researcher components. It would name the 5th demoted pair and the violation (`transitive_cannot_link` or `transitive_orcid_conflict`) that split each component. Owner: entity-resolution-engineer (it needs a debug output path; no command exists yet). The recommended option: not needed for the course deliverable, because Phase 11b already measured and accepted the shift. Cite the Phase 11b re-baseline in the results.

## From task 5 (secret and privacy scan; `docs/agent-runs/phase-17/secret-scan.md`)

No real credential was found, so no key rotation is needed. Decisions and actions:

1. Commit-author emails (finding 10): your gmail and uic.edu addresses are in the metadata of every commit. Recommended option: accept this, because rewriting history is destructive and needs a force push, which the harness denies. Set a GitHub no-reply address for future commits: `git config user.email "<id>+<user>@users.noreply.github.com"`.
2. Local username in committed evidence (finding 11, 261 files under `docs/agent-runs/**`): recommended option: accept it as low severity. Committed evidence keeps its filed bytes, and redacting it would break the logged SHA-256 sums.
3. Two scans the guard blocked (secret-scan.md, Gaps). Run them yourself in your own terminal from the repository root:
   - `git log --all -p | grep -ciE "aws_secret_access_key|secret_access_key *="`
   - `git ls-files | grep -iE "(^|/)\.env|credentials|\.pem$|\.key$|id_rsa|\.p12$|\.pfx$"`
   Expected: the first command is NOT 0. The literal variable name appears on purpose in tracked files: guard patterns (`.claude/hooks/guard-dangerous.sh`), redaction lists (`scripts/evidence/archive-evidence.sh:237`), test canaries (`modules/core/src/test/scala/ModelClientConfigSpec.scala`), Phase 1 and 13 reports, and these checklists. Review each hit and accept it only if it is a pattern, a name or a dummy, never a value. To see only lines that assign a value, run `git log --all -p | grep -iE "secret_access_key *= *[A-Za-z0-9/+]{40}"`, which should print nothing. The second command should print an empty list (only `*.example` placeholders are allowed). Anything else should be added to secret-scan.md.

## From task 3 (Phase 15/16 status; `docs/agent-runs/phase-17/phase15-16-status.md`)

1. Scope of the Sunday window. Only Experiment D (and G5) is built. Experiments A, B, C, E and F and groups G3 and G4 have no runner, manifest, collector or self-test, and A and B also need an EMR Terraform change that allows scaling. Recommended option: run only Experiment D on Sunday, and report A, B, C, E, F, G3 and G4 as "not run" limitations in `docs/results.md`. Building them before Sunday is new feature work with its own review rounds.
2. Experiment D. Under your decision D5 (`load-tests/README.md:26`), you run `run-load-d.sh` yourself against the dev ALB. It does not go through `scripts/experiment/run-experiment.sh` (`manifest.txt:3-5`, `runner: human-alb`, `manifest_version: 4`), so the shared runner's approval sequence does not apply, and a shared-runner dry-run refuses it by design (`load-tests/experiment-d/selftest/run-experiment-dry-run-2026-11-28.txt`). Before Sunday: commit the load-tests files, record your approval of `load-tests/experiment-d/manifest.txt` (`approval: draft` today) in the phase gate, apply the overlay `infra/terraform/environments/dev.experiment-d.tfvars.example` yourself, then follow `load-tests/README.md` "How the human runs it": first `bash load-tests/experiment-d/run-load-d.sh --target https://<alb host> --graph-run-id <served run id> --phases query,scale --dry-run`, then the same command without `--dry-run`. The cost cap is 7.81 USD worst case (INFERRED), against the 25 USD course cap.
3. G2 approval (local only, no AWS): the same sequence for `experiments/phase16-graph-fixture/manifest.txt`, after task 2's files are committed. The manifest sha256 changes when you set approval and approved_commit, so recompute it.
4. Phase 15/16 definitions are only in your course spec outside the repository. Recommended option: file the relevant lines as `docs/agent-runs/phase-15/prompt.md` and `docs/agent-runs/phase-16/prompt.md` (paste them, or tell the orchestrator to copy the lines), so results can cite them.
5. Constitution drift: `docs/agents.md:159-160` still marks the two scale-window collector rows "(PROPOSED)", although your 13b gate ratified them. Recommended option: factory-engineer edits the two markers and the amendment note; you ratify; restart the session.

## From task 4 (Phase 17 documents; `docs/runbook-sunday.md`, `docs/preflight-checklist.md`)

1. **Sunday blocker A8 (may block the window).** `/readyz` needs a published graph run and its `neptune` load manifest (`docs/runbook.md` step 3.7; `dev.tfvars:101`). But `emr_enabled = false` (`dev.tfvars:104`), and the only scripted Neptune load is `scripts/reproduce/run-bounded-pipeline.sh --run-loader`, which creates an EMR cluster and needs a cost approval and a committed steps file. No steps file is committed. With ingress on, a 503 from `/readyz` fails the deploy. Decide how the graph gets loaded before Sunday:
   - (a) approve a bounded EMR run (infra-engineer adds the steps file; you approve the cost);
   - (b) a loader run from the existing local pipeline outputs (storage-engineer and infra-engineer have to confirm a path exists);
   - (c) run only `--phases scale` (`GET /healthz`) and report query latency as not run.

   **Correction (orchestrator, after task 4 review): (c) does NOT avoid A8.** Experiment D needs ingress on (the ALB). With ingress on, the target group accepts only 200 from `/readyz`, and a 503 fails the deployment and rolls it back (`scripts/deploy/deploy.sh:48-53`). A deploying plan also needs the served graph run ID set (`scripts/deploy/plan.sh:113-117`). So every live Experiment D option needs a loaded graph first. The real choice:
   - (a) a bounded EMR pipeline run: you enable EMR and approve the cost; infra-engineer writes and reviews the steps file; you apply.
   - (b) a loader run from the existing local pipeline outputs: storage-engineer and infra-engineer must first confirm such a path exists (none is documented).
   - (d) skip the live Experiment D window, and report D and G5 as not run.

   Recommended option: route (b) to storage-engineer and infra-engineer for a read-only feasibility check first. Choose (a) only if you accept the EMR cost and a review round before Sunday, and fall back to (d) if neither is ready. `docs/runbook-sunday.md` records this as UNVERIFIED.
2. **Sunday blocker A9.** `infra/terraform` has no ACM or Route 53 resource, so the certificate (`ingress_certificate_arn`, overlay `:76`) and the DNS name (`smoke-test.sh --base-url`) come from outside Terraform. Under CLAUDE.md, a console-created resource is a defect to bring under Terraform. Recommended option: infra-engineer drafts an ACM certificate resource (with DNS validation, if you own a Route 53 zone) for you to review and apply. Otherwise, record the certificate as a known out-of-Terraform exception.
3. **`aws stepfunctions test-state` is not read-only.** It executes the state you pass, and a Task state calls the real service (INFERRED; not checked against AWS docs). Your 13b gate condition 3 lists it as a pre-flight check. Recommended option: run it only on a Pass or Choice state with the JSONata expression under test, never on a Task state. No script supplies its arguments yet.
4. **Rollback target on the first deploy** is UNVERIFIED: no earlier image exists, so `scripts/deploy/rollback.sh` has nothing to roll back to. On Sunday, the rollback is reverting the overlay plus tearing down the window resources with Terraform (you run both; agents cannot).
5. **Load-test evidence archiving:** no `scripts/evidence/archive-evidence.sh` flag is confirmed for a `run-load-d.sh` run directory (`--experiment-run` is for `run-experiment.sh` directories). infra-engineer is adding an offline test of handing the collector's output to `archive-evidence.sh --cloudwatch-export` (task 3). Archiving the load runs still needs a flag or a documented manual copy.
8. **Script rows in `docs/agents.md` section 7 (script-batch review F6).** `scripts/evidence/release-manifest.sh` and `test-release-manifest.sh` are new and have no row saying who may run them. The two collect-scale-window rows are still marked PROPOSED, although your 13b gate ratified them. Until the rows are in force, and the scripts are committed and reviewed, none of these is an "approved script". Recommended option: factory-engineer drafts the rows (release-manifest: local, anyone, read-only; its test: local, infra-engineer and the human) and the PROPOSED-marker fix in one amendment; you ratify it and restart the session.
9. **Regenerate the release manifest after you commit (F15).** `docs/agent-runs/phase-17/release-manifest-DRAFT.txt` is pinned at `ba29d1f` and contains none of today's uncommitted work. After committing, run `bash scripts/evidence/release-manifest.sh --out <path outside the repo>`, then copy the output over the draft. The generator is slow on Git Bash (over 2 minutes).

7. **13b `commit.txt` (found in task 6).** `docs/agent-runs/phase-13b/` has no `commit.txt`. Other phases record the one accepted work commit there (for example, `phase-13/commit.txt` is `fa51cfa…`). Your 13b gate accepts several commits. Recommended option: record the last 13b work commit, the HEAD at drafting: `printf '9a9dfdb51cf4286d97dfb9ad276572dc872f1faf\n' > docs/agent-runs/phase-13b/commit.txt`. Or tell the orchestrator which commit to record.

6. **`run-load-d.sh` has no approval check.** Your Experiment D approval is procedural only, because no script verifies a gate line. Recommended option: accept this; it is your own terminal run under D5.

