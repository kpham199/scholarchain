# Phase 13 human gate: reproducible build, deployment and experiment automation

Reviewer: Kalvin Pham
Date prepared: 2026-11-25
Status: ACCEPT WITH CONDITIONS

Paths are relative to `docs/agent-runs/phase-13/` unless they start with `scripts/`, `.github/` or `docs/`. A claim with no filed evidence is marked UNBACKED. A claim that rests on something not checked is marked UNVERIFIED.

Note for the signer: `scripts/experiment/run-experiment.sh` refuses any approval file that still contains the status phrase above. If this gate is ever used as an experiment approval record, change the Status line when signing. It is not used as one now.

## Scope

- Phase 13, spec stage 13 (reproducible automation). Writer: infra-engineer. Reviewer: code-reviewer (read-only).
- Base: `ae99736` ("phase-11: file the phase prompt"). Phase work commit: `fa51cfaf16febf2d14f74c948d06705e3e088cea`.
- New files: `scripts/check.sh`, `scripts/package.sh`, `scripts/experiment/run-experiment.sh`, `scripts/evidence/archive-evidence.sh`, `.github/workflows/check.yml` (optional).
- Unchanged: every Phase 12 script (`scripts/deploy/**`, `scripts/smoke/smoke-test.sh`, `scripts/reproduce/run-bounded-pipeline.sh`, `scripts/cleanup/cleanup.sh`), `.claude/**`, `build.sbt`, `project/**` and `.gitignore`.
- Hard limits kept: no aws command, no terraform plan, apply, destroy or test, and no init against a real backend (`step1-infra-engineer.md` section 13; all three review reports).

## Spec name to actual path (for the README and demo)

| # | Spec name | Actual path |
|---|---|---|
| 1 | scripts/check.sh | `scripts/check.sh` |
| 2 | scripts/package.sh | `scripts/package.sh` |
| 3 | scripts/plan.sh | `scripts/deploy/plan.sh`. The checksum, Region and IAM/stateful summary are recorded by `scripts/evidence/archive-evidence.sh --plan-log --plan-file [--plan-summary]`. |
| 4 | scripts/deploy.sh | `scripts/deploy/deploy.sh` (+ `scripts/deploy/rollback.sh`) |
| 5 | scripts/smoke-test.sh | `scripts/smoke/smoke-test.sh`. PARTIAL: health, readiness and resources only. |
| 6 | scripts/run-bounded-pipeline.sh | `scripts/reproduce/run-bounded-pipeline.sh` |
| 7 | scripts/run-experiment.sh | `scripts/experiment/run-experiment.sh` |
| 8 | scripts/archive-evidence.sh | `scripts/evidence/archive-evidence.sh`. Local versioned directory only; no S3 upload. |
| 9 | scripts/cleanup.sh | `scripts/cleanup/cleanup.sh`. Human only. |

## Recommended decision (drafted by the orchestrator; the human decides)

**ACCEPT WITH CONDITIONS.** code-reviewer's final reread returned ACCEPT WITH CONDITIONS, with no BLOCKER or MAJOR left in the four scripts (`review-report-r2.md`). Three spec gate items cannot be met without live AWS and are recorded as deviations (see Spec gate status).

Conditions:
1. **Experiment approval format.** Adopt the format proposed in `scripts/experiment/run-experiment.sh`, and tighten it before the first approved experiment (F4):
   - The approval record is a committed, signed `docs/agent-runs/<phase>/human-gate.md` containing `APPROVED-EXPERIMENT <manifest path> sha256=<hex> env=<env>`.
   - Reported runs also need `CONDITIONS-CLEARED <manifest path> sha256=<hex>`.
   - The tightened check should require `Decision: ACCEPT` and a `Name:` line, and check only the Signature section.

   No approved experiment runs until this is done.
2. **M6 matrix amendment.** factory-engineer drafts a binding of `scripts/check.sh`, `scripts/package.sh`, `scripts/experiment/**` and `scripts/evidence/**` in `docs/agents.md` section 3, and the human ratifies it. Until then, `run-experiment.sh` is not an "approved script" for deploy-engineer in `dev` (section 7).
3. **Live paths stay UNVERIFIED** until Phases 14 and 15 run them with recorded human approval. These are: plan checksum archiving with a real plan, deployment, smoke tests, the bounded pipeline, experiments, CloudWatch exports, and the Docker image build.
4. **Smoke test.** The bounded collaboration query, evidence fetch, idempotency and error-path steps are added to the smoke test (infra-engineer) once the service can serve (Phase 10 condition 1). Until then the spec gate "Smoke tests exercise a real bounded collaboration query" is NOT MET.
5. **Accepted limitations:**
   - Default output directories sit under `target/`, which `sbt clean` probably wipes (m3; inferred, not run). Copy evidence elsewhere before cleaning.
   - Binary experiment outputs are archived unredacted. Name and pattern screens still run, but are ineffective on UTF-16 or compressed content (F6).
   - Git cannot prove who wrote the approval gate file.
6. **`.github/workflows/check.yml`.** Recommended: keep it. It has `contents: read` and no secrets. It is the only route to a clean-runner proof. Its actions are not pinned by commit SHA yet (N5).
7. **The open findings** are accepted or routed as listed below.
8. **CC-1 line endings.**
   - Assign an owner for `.gitattributes`, then add a repository-wide LF rule and confirm that a default Windows clone passes `scripts/check.sh`.
   - Until then, the README must tell readers to clone with `-c core.autocrlf=input`, and the spec gate "a clean checkout can run all non-cloud validation" is met only with that workaround.

## Evidence

| File | What it is |
|---|---|
| `prompt.md` | The human's Phase 13 prompt, verbatim |
| `step1-infra-engineer.md` | Build report (all standard fields, mapping table, UNVERIFIED list) |
| `review-report-full.md` | Adversarial review of the full diff: REJECT (repairable), M1–M6 |
| `repair1-infra-engineer.md` | Repair round 1 |
| `review-report-r1.md` | Reread after round 1: REJECT (repairable), R2-1 and R2-2 MAJOR |
| `repair2-infra-engineer.md` | Repair round 2 (final) |
| `review-report-r2.md` | Final reread: ACCEPT WITH CONDITIONS |
| `logs/check-full.log` | Full `scripts/check.sh` on pre-repair content: every gate passed, `==> RESULT PASS` |
| `logs/check-r2-skip-sbt.log` | `check.sh --skip-sbt` on final content: exit 4, every gate that ran passed |
| `logs/sbt-check-r2.log` | Bare `sbt check` on final content: exit 0, `markTestRun: formatting, compilation and all tests passed`, 843 s |
| `logs/package-run.log` | `package.sh --allow-dirty` run: jars built and checksummed; image UNVERIFIED (no Docker) |
| `logs/r2-experiment-tests.log`, `logs/r2-archive-refusals.log`, `logs/archive-r2.log` | Round-2 refusal and acceptance tests |
| `logs/clean-clone-check.log` | `scripts/check.sh` on a default fresh clone of `fa51cfa`: FAIL, rc=1 (CC-1) |
| `logs/clean-clone-lf-check.log` | `scripts/check.sh` on a fresh `core.autocrlf=input` clone of `fa51cfa` |
| `logs/SHA256SUMS` | Checksums of the logs as filed |

### Evidence gaps

1. Transcribed reports are extracted mechanically from the SubagentHandback calls and are not byte-verified against an agent-written original. Each one carries a body SHA-256.
2. `logs/check-full.log` ran before the repair rounds. The final content was verified by `check.sh --skip-sbt` plus a bare `sbt check` (the same gates in two parts) and by the clean-clone run.
3. The exit code of the first full `check.sh` run was not captured, because the orchestrator session exited mid-run. Only the `==> RESULT PASS` line is recorded.
4. Committed logs have CRLF converted to LF by git, so `logs/SHA256SUMS` matches the working copy at filing, not a fresh checkout (known `.gitattributes` gap).
5. Experiment acceptance paths ran only in a throw-away scratch git repository. That repository and its run records are not filed.

## Clean-clone proof

Two fresh clones of `fa51cfa` were made in the orchestrator's scratch area, and `bash scripts/check.sh` was run in each from Git Bash on this Windows machine.

1. **Default clone: FAIL (rc=1)** (`logs/clean-clone-check.log`).
   - This machine's system Git config (`C:/Program Files/Git/etc/gitconfig`) sets `core.autocrlf=true`. The repository's own `.git/config` sets `input`, but a clone does not inherit that.
   - Every text file is therefore checked out with CRLF line endings (`git ls-files --eol`: `i/lf w/crlf`).
   - Result:
     - `sbt check` fails at `scalafmtCheck`: about 150 files "must be formatted" across hadoop, spark, services, storage, rag and tests.
     - `datasets/scripts/validate-manifest.sh` fails 9 checks: the three sample files' SHA-256 and size no longer match the manifest.
   - All other gates passed: constitution, json, hooks-syntax, shell-syntax, and terraform fmt, init and validate.
   - `check.sh` correctly exited nonzero and named the failed gates.
2. **Clone with `-c core.autocrlf=input`: PASS (rc=0)**. Every gate passed: constitution, json (96), hooks-syntax (4), shell-syntax (25), dataset-schema, terraform fmt, init and validate, and sbt (`markTestRun: formatting, compilation and all tests passed`, 922 s). Run on 2026-11-25; a first attempt was cut off by a machine shutdown and rerun on a new clone. (`logs/clean-clone-lf-check.log`).

**Finding CC-1 (MAJOR, new in this gate, found by the orchestrator):** a clean checkout on a Windows machine with Git's default `core.autocrlf=true` cannot pass `scripts/check.sh`. This is the reviewer's m2 finding, and it reaches further than `*.sh`.
- Fix: a repository-wide `.gitattributes` rule such as `* text=auto eol=lf`, with binary exceptions as needed, followed by a renormalise check.
- `.gitattributes` has no owner in the matrix, so factory-engineer or the human must assign one first.
- Workaround until then: clone with `git clone -c core.autocrlf=input …` (document this in the README prerequisites).
- Linux and macOS clones are expected to be unaffected (UNVERIFIED; the workflow run would show it).

## Spec gate status

| Spec gate | Status |
|---|---|
| A clean checkout can run all non-cloud validation through the documented script | PARTIAL. A default Windows clone FAILS (CC-1, line endings). An LF clone: see Clean-clone proof. The Linux runner (workflow) is UNVERIFIED. |
| Terraform planning is reproducible and the plan checksum is archived | NOT MET here. The mechanism exists (`plan.sh` + `archive-evidence.sh`); it needs a live plan. Deviation. |
| Deployment cannot proceed without the documented human approval | Met by structure: apply is human-only and denied to agents by the harness. Not exercised. |
| Smoke tests exercise a real bounded collaboration query | NOT MET (condition 4). Deviation. |
| The same scripts are used in the README reproduction instructions and final demonstration | NOT MET yet. Routed to documentation-engineer, using the mapping table above. |

## Open findings (accepted or routed)

| ID | Sev | Finding | Owner | Disposition |
|---|---|---|---|---|
| CC-1 | MAJOR | A default Windows clone (`core.autocrlf=true`) fails `check.sh`: CRLF breaks scalafmt and the dataset sample hashes | owner of `.gitattributes` (unassigned): factory-engineer or human | Condition 8 |
| M6 | MAJOR | Four new script paths have no owner in `docs/agents.md` section 3 | factory-engineer, human | Routed (condition 2) |
| F4 | MINOR | Approval check accepts any `Decision:`; signed gates keep the AWAITING status phrase | infra-engineer, human | Condition 1 |
| m2 | MINOR | No `*.sh text eol=lf` in `.gitattributes`; approval hashes taken from working-tree bytes | unowned: factory-engineer or human to assign | Routed |
| m3 | MINOR | Default outputs under `target/` | human | Accepted (condition 5) |
| F1 | MINOR | assume-unchanged or skip-worktree can hide helper-file edits | infra-engineer | Open, later round |
| F2 | MINOR | `conditions_ref` on an exploratory run can exempt any file from the drift check | infra-engineer | Open, later round |
| F3 | MINOR | Untracked files outside experiments/ are allowed on exploratory runs | infra-engineer | Open, later round |
| F5 | MINOR | A file added between the screen and the copy is not screened | infra-engineer | Open, later round |
| F6 | MINOR | UTF-16 or compressed experiment outputs are not effectively secret-screened | infra-engineer | Accepted for now (condition 5); fix in a later round |
| F7 | MINOR | The `env -i` allowlist may break sbt or coursier in local runs on Windows (UNVERIFIED) | infra-engineer | Open, later round |
| N5 | NIT | Workflow actions pinned by tag, not commit SHA | infra-engineer | Open |
| F8–F11 | NIT | Any later commit voids an approval; broad patterns; refused items exit 0; case-sensitive paths without cygpath | infra-engineer | Accepted |
| N8 | NIT | `bash scripts/check.sh` does not satisfy the Stop hook (only a bare `sbt check` does) | factory-engineer | Routed |
| Smoke gaps | - | No query, evidence, idempotency or error-path steps in the smoke test | infra-engineer | Condition 4 |
| P12 cond. 11 | - | The image `package.sh` builds is not the one `deploy.sh build-push` deploys; no loader image | build-engineer | Routed (carried from Phase 12) |
| README | - | README and demo must cite the real script paths | documentation-engineer | Routed |
| Evidence home | - | No matrix path owns committed evidence archives | factory-engineer, human | Routed |

## Harness notes for factory-engineer

- **Guard false positive ("import"):** a `python -c "import json"` idiom in `check.sh` was blocked as state mutation (third occurrence across phases). It was replaced with `python3 -m json.tool`.
- **Guard false positive ("executing script"):** `ps | grep "check.sh"` was blocked as executing a script.
- **Stop hook marker (N8):** only a bare `sbt check` records the marker, so a full `check.sh` run costs a second 15-minute sbt run for the hook.
- **Session interruption:** the orchestrator exited mid-run once. The agent's background `check.sh` kept running and finished, but its exit code was lost (evidence gap 3).

## Gate checklist

Boxes were ticked by Claude Code (the orchestrator) at the human's instruction on 2026-11-25, to be reviewed and confirmed by the human when signing. The evidence boxes restate filed evidence. The rest are acceptance decisions that take effect only with the human's signature.

- [x] code-reviewer's final reread returned ACCEPT WITH CONDITIONS with no BLOCKER or MAJOR left in the scripts (`review-report-r2.md`)
- [x] Final content passes every non-cloud gate: `check.sh --skip-sbt` (all ran gates PASS) and bare `sbt check` exit 0 (`logs/check-r2-skip-sbt.log`, `logs/sbt-check-r2.log`)
- [ ] Clean-clone run of `scripts/check.sh` passes on a default checkout. NOT TICKED: the default Windows clone fails (CC-1, `logs/clean-clone-check.log`).
- [x] Clean-clone run of `scripts/check.sh` passes on an LF (`core.autocrlf=input`) checkout (`logs/clean-clone-lf-check.log`)
- [x] CC-1 is accepted as an open MAJOR with the clone workaround, and routed for a `.gitattributes` owner (condition 8)
- [x] Phase 12 scripts, `.claude/**` and build files are unchanged (`git show --stat fa51cfa`)
- [x] No aws command, terraform plan, apply, destroy or test, and no real-backend init was run in Phase 13 (reports; harness denies apply and destroy)
- [x] The experiment approval format is adopted, with F4 to be fixed before the first approved experiment (condition 1)
- [x] The M6 matrix amendment is routed to factory-engineer for human ratification (condition 2)
- [x] The live paths remain UNVERIFIED and the three unmet spec gate items are accepted as deviations (conditions 3 and 4)
- [x] The limitations in condition 5 are accepted
- [x] `.github/workflows/check.yml` is kept (condition 6)
- [x] The open findings are accepted or routed as listed (condition 7)
- [x] The evidence gaps listed above are accepted

Accepted commit: `fa51cfaf16febf2d14f74c948d06705e3e088cea` ("phase-13: reproducible build, packaging, experiment and evidence automation"), to be recorded in `commit.txt` after signing.

## Signature
Name: Kalvin Pham, Date: 11/25/26
Decision: ACCEPT WITH CONDITIONS
Conditions: as listed under Recommended decision (1-8)
