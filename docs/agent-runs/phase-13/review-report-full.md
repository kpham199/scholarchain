# Phase 13 code-reviewer adversarial review of the full diff

code-reviewer (full review), delivered 2026-11-24T23:36:45.756Z (UTC). Transcribed: extracted mechanically from the agent's SubagentHandback call in the Phase 13 subagent transcript, and reproduced exactly between the rules below. Not byte-verified against an agent-written original; the agent wrote no file. SHA-256 of the body (UTF-8, between the rules, excluding the newline after each rule): `d1c6bfbd98a4158ac692b606a30753c24807074e8373b79fdc5efbda79a3843a`.

---
STATUS: COMPLETE

REQUEST: Adversarial read-only review of the untracked Phase 13 diff. Files: scripts/check.sh, scripts/package.sh, scripts/experiment/run-experiment.sh, scripts/evidence/archive-evidence.sh and .github/workflows/check.yml. Scope is docs/agent-runs/phase-13/prompt.md. The Phase 12 scripts and the phase-11 and phase-12 gates were read for context.

VERDICT: CHANGES-REQUIRED. On your scale this is **REJECT for this round, and it is repairable**. There is no BLOCKER and no destructive path. But M1 and M2 break the "execute only approved manifests" requirement, and M3 and M4 break the "plan checksum archived" and "no secrets in evidence" guarantees. ACCEPT WITH CONDITIONS becomes reachable once M1, M3, M4 and M5 are repaired, and M2 and M6 are either repaired or recorded by the human as accepted limitations. The human decides.

What holds up:
- No new script runs `aws` directly. A dev experiment reaches AWS only through the Phase 12 run-bounded-pipeline.sh, and only after the experiment's approval checks pass.
- Terraform in check.sh uses only fmt -check, init -backend=false into a private TF_DATA_DIR, and validate. The claim that the human's infra/terraform/.terraform is left untouched holds.
- The only `rm -rf` deletes the script's own mktemp directory (check.sh:86).
- Every output directory refuses to overwrite an existing one. Nothing is retried, so the "retry only idempotent actions" rule is met.
- check.sh covers every gate the prompt lists, and each one can fail. The exit codes are 0, 1, 2 and 4 (PARTIAL), and none of them is masked by `|| true`.
- Phase 12 scripts are unmodified; git status shows no tracked changes.
- The plan.sh markers that archive-evidence parses ("    commit", "    caller account", "==> PLAN SUMMARY", "==> PLAN FILE", "==> DESTRUCTIVE", "==> SAFETY-REDUCING") and the deploy.sh CHECK names (image-*, service-*-revision, state-image-tag) match the Phase 12 sources.

FINDINGS

M1. MAJOR: the experiment approval binds only the manifest bytes, not the code it runs (scripts/experiment/run-experiment.sh:174-177, 274, 288; header 27-33)
- Evidence: `--approved-sha256` is compared only against the manifest file.
- The `script` (local runs) and `steps_file` (dev runs) only have to be "committed at the current HEAD and unmodified". HEAD is not part of the approval.
- `committed_unmodified` uses `git diff --quiet HEAD`, which trusts the `assume-unchanged` and `skip-worktree` index flags.
- Symlinks are followed: `-f`, `sha256sum` and `bash <script>` all follow the link, while git compares only the link text.
- Failure scenario A: the human approves manifest M, whose hash is H. Someone then commits a new version of experiments/x.sh. M still hashes to H, so the approval check passes and the new, unapproved script runs.
- Failure scenario B: someone edits experiments/x.sh locally and runs `git update-index --assume-unchanged experiments/x.sh`. The check passes and the modified script runs.
- Failure scenario C: experiments/x.sh is committed as a symlink to an untracked file. The link text matches HEAD, so whatever the target contains runs.
- Why it matters: the spec gate says "Execute only approved experiment manifests". An approved manifest can run unapproved code.
- Fix:
  - Add required manifest fields `script_sha256` (or `steps_file_sha256`) and `approved_commit`, so that the approved manifest hash also binds the code.
  - Check the git file mode with `git ls-files -s` and refuse mode 120000 (symlink).
  - Compare `git hash-object <path>` with `git rev-parse HEAD:<path>` instead of using `git diff`.
- Owner: infra-engineer.

M2. MAJOR: the approval is self-asserted and the script cannot verify it (run-experiment.sh:148-149, 253; header item 1)
- Evidence: `--approval-ref` is any string of 3-200 characters that is never resolved.
- The `approval: human-approved` line sits in experiments/**, which experiment-engineer writes.
- `conditions_ref` (Phase 11 condition 2) is also free text (line 295).
- Failure scenario: an agent writes a manifest marked human-approved, computes its hash, and passes `--approval-ref x/y`. Every check passes and no human was involved.
- The header (lines 27-30) says the script refuses unless the human recorded an approval. In fact the script only checks that the operator typed something.
- Context: this matches Phase 12's `--approved-cost-ref`. The header should still not claim more than the code does.
- Fix, either:
  - require `--approval-ref` to name a committed file in a human-written path that contains both the manifest path and the SHA-256, and grep for both; or
  - reword the header to say that this is an operator attestation, and have the human record that as an accepted limitation.
- Owner: infra-engineer (the code or the wording); human (whether to accept it as a limitation).

M3. MAJOR: the plan record can name one plan file and checksum a different one, and it reports zero destructive changes when it actually does not know (scripts/evidence/archive-evidence.sh:273-327, especially 282-283, 312 and 319-320)
- Evidence:
  - `"planFile"` is taken from the plan log's `==> PLAN FILE` line (`${P_FILE:-$PLAN_FILE}`).
  - `"planSha256"` is the hash of whatever file `--plan-file` points to.
  - Nothing checks that the two are the same file.
  - `destructiveLines` and `safetyReducingLines` default to `0` when no `--plan-log` is given, and also when the log is not recognised. That happens with a UTF-16 log from a PowerShell `>` redirect, or with CRLF line endings for the anchored sed patterns.
- Failure scenario: a plan log from run A and a plan file from run B produce a record that names A's file next to B's checksum. The human compares `planSha256` before applying it, as the record's own note tells them to.
- Failure scenario: a destructive plan archived without its log, or with an unrecognised log, is recorded as `"destructiveLines": 0`. That looks safe but means "unknown".
- Why it matters: this is the Phase 13 gate "plan checksum is archived", and the record feeds a human apply decision.
- Fix:
  - Refuse unless `basename(--plan-file)` equals the basename on the log's PLAN FILE line.
  - When a log is given, refuse it if it has no `==> PLAN FILE` marker.
  - Without a log, write `null` or `"UNKNOWN"` instead of 0.
  - Strip `\r` before parsing.
- Owner: infra-engineer.

M4. MAJOR: secret screening can be bypassed (archive-evidence.sh:141, 151-155, 210-214)
- Evidence:
  - `grep -I` treats binary files as non-matching. That includes any file with a NUL byte, such as UTF-16LE text, which is what PowerShell 5.1 writes for `>` and `Out-File` on this machine. Such a file is neither screened nor e-mail-redacted: copy_item's `grep -I -q ''` sends it to a plain `cp`.
  - The pattern is case-sensitive: `aws_secret_access_key` does not match `AWS_SECRET_ACCESS_KEY=...`, which is what an `env` dump prints.
  - `AWS_SESSION_TOKEN` / `aws_session_token`, GitHub PATs (`ghp_`, `github_pat_`), `Authorization: Bearer`, and LLM API keys (the project has an LLM secret) are not covered.
  - A failed grep (exit 2) counts as "clean".
- Failure scenario: `scripts/smoke/smoke-test.sh dev > smoke.log` run from PowerShell, or a check log containing an `env` dump, is archived with its secrets.
- Why it matters: CLAUDE.md says "No secrets in ... command output". The header (lines 49-52) says the screen covers these cases.
- Fix:
  - Refuse any non-text input other than an explicit allowlist, or decode UTF-16 before screening.
  - Use `grep -a -i -E`.
  - Add the token patterns listed above.
  - Treat a grep exit of 2 as a refusal.
- Owner: infra-engineer.

M5. MAJOR: a local experiment's provenance records the HEAD SHA for a dirty tree (run-experiment.sh:312, 353; no clean-tree check on the local path)
- Evidence: only the manifest and the script must be unmodified. Any other file the experiment uses (sources it loads, the sbt modules it builds, datasets) may be dirty. The run record then gives `"commit": "<HEAD>"` with no dirty flag.
- Why it matters: CLAUDE.md requires every transformation to record the code version, and reported results to point to the raw run. This record would misstate the code version.
- Fix: refuse a dirty tree when `results_use: reported`. Always record `treeDirty` and the list from `git status --porcelain`.
- Owner: infra-engineer.

M6. MAJOR (ownership and constitution): four new paths have no owner binding (docs/agents.md section 3)
- Evidence: section 3 binds only `scripts/deploy/**`, `scripts/smoke/**`, `scripts/reproduce/**` and `scripts/cleanup/**` to infra-engineer. That leaves four new paths unbound:
  - scripts/check.sh
  - scripts/package.sh. Section 2 gives "packaging" to build-engineer, so this one overlaps.
  - scripts/experiment/**. Section 2 gives experiment-engineer "manifests, raw result collectors".
  - scripts/evidence/**
- The human's phase prompt assigns these files to infra-engineer, so the writer acted on instruction. The matrix still does not say so.
- Concrete consequence: section 7 defines an approved script as "one under the infra-engineer paths in section 3". So scripts/experiment/run-experiment.sh is NOT an approved script, and deploy-engineer may not run it in dev, even though its header (lines 5-6) says deploy-engineer runs it.
- Fix: amend section 3 to bind the four paths, then have the human ratify it.
- Owner: factory-engineer (the amendment); human (ratification).

m1. MINOR: `timeout` can resolve to Windows `C:\Windows\System32\timeout.exe` (package.sh:146, check.sh:226, run-experiment.sh:397/404)
- Evidence: `command -v timeout` only checks that some `timeout` exists. If System32 comes before /usr/bin on PATH, which happens when bash is started from PowerShell or cmd with an altered PATH, `timeout 20 docker info` fails.
- Effects:
  - package.sh reports "no Docker daemon answered", marks the image UNVERIFIED and exits 0. The reason it records is wrong.
  - check.sh fails the terraform-init gate (it fails closed).
  - run-experiment.sh: the local run fails.
- Fix: check that `timeout --version` reports GNU coreutils in the preflight.
- Owner: infra-engineer.

m2. MINOR: line endings on a clean Windows checkout (.gitattributes:1-7; run-experiment.sh:197 and header line 33)
- Evidence: .gitattributes does not pin `*.sh text eol=lf`. With `core.autocrlf=true`, every script is checked out with CRLF and bash fails on `set -euo pipefail\r`. That contradicts "works from a clean checkout".
- Separately, the manifest SHA-256 is computed over the working-tree bytes. Under autocrlf those are CRLF while the HEAD blob is LF. The approved hash therefore depends on the platform, and header line 33 ("the approved bytes are the reviewed bytes at HEAD") is false.
- Fix: add `*.sh text eol=lf`, and also for experiment manifests. Hash `git cat-file blob HEAD:<path>` instead of the working file.
- Owner: .gitattributes has no owner in the matrix; route to factory-engineer or the human. The hashing change belongs to infra-engineer.

m3. MINOR: default output directories are under the root `target/`, which a routine `sbt clean` is expected to wipe (package.sh:71, run-experiment.sh:123, archive-evidence.sh:84)
- Evidence: the root project is `file(".")`, so `target/package`, `target/experiment-runs` and `target/evidence` sit in its clean scope (UNVERIFIED, command below).
- Why it matters: the experiment run records and the evidence archives are the raw outputs that reported results must point to.
- Fix: use a default outside the sbt target, for example an ignored `evidence/` or `runs/` directory at the repo root, or document the risk prominently.
- Owner: infra-engineer. The location may need a build-engineer `.gitignore` entry.

m4. MINOR: the output-directory guards are inconsistent or easy to bypass (package.sh:92-94, 268; run-experiment.sh:150-152; archive-evidence.sh:118-120)
- Evidence:
  - package.sh and run-experiment.sh refuse only `.claude`. `--out docs` or `--record-dir modules/core` is accepted, which means writing into another owner's tree.
  - package.sh then overwrites `<out>/LATEST` in that directory.
  - archive-evidence's `.claude|docs` guard is a plain string match, so `/c/Users/.../scholarchain/docs` or `target/../docs` gets through.
- Fix: resolve the path to an absolute one with `pwd -P`. Refuse it if it is inside the repo but outside a git-ignored output root, or if it is inside `.claude/`, `docs/` or `modules/`.
- Owner: infra-engineer.

m5. MINOR: comments that claim more than the code does
- run-experiment.sh:64: "enforced with ... --timeout-minutes (dev)". That flag only limits the wait; the cloud execution keeps running. The code comment at lines 401-403 says so.
- run-experiment.sh:62: dataset_id is "from datasets/dataset-manifest.yaml", but this is never checked for local runs. Only the pipeline checks it, in dev.
- run-experiment.sh:70-71: the metrics location is "an s3:// prefix of this project". The regex accepts any bucket.
- package.sh:11-12: "deploy.sh only accepts a clean tree and a plain 40-hex SHA tag". `deploy.sh build-push` takes no tag at all. It rebuilds HEAD from `packaging/docker/<image>/Dockerfile`, so the image package.sh builds is never the one deployed. Lines 36-39 disclose this; lines 11-12 should agree with them.
- Fix: correct the text, or add the checks.
- Owner: infra-engineer.

m6. MINOR: the Phase 11 condition 2 check covers only `dev:bounded-pipeline` (run-experiment.sh:294-300)
- Evidence: a `local:local-script` manifest with `results_use: reported` that runs the ER or graph build locally on real samples is not gated.
- Fix: apply the `conditions_ref` requirement to every `reported` run, or refuse `reported` for local runs until the condition is cleared.
- Owner: infra-engineer.

m7. MINOR: evidence copies can be silently overwritten inside the destination, and a redacted copy cannot be traced to its source (archive-evidence.sh:351, 366, 211, 216)
- Evidence: `runs/$(basename f)` and `metrics/$(basename f)` collide when two inputs share a basename. The second copy overwrites the first, the index lists both, and SHA256SUMS has only the last.
- The redacted copy's SHA-256 is recorded, but the source's is not.
- Fix: refuse an existing destination file, or add an index prefix to each name. Record `sourceSha256` and a `redacted` flag.
- Owner: infra-engineer.

m8. MINOR: a local experiment inherits the operator's AWS environment (run-experiment.sh:386-397)
- Evidence: a "local" manifest declaring `max_cost_usd: 0` can call aws or run-bounded-pipeline.sh dev. That bypasses the rule that cloud runs go through deploy-engineer (section 4).
- Fix: for local runs, use `env -u AWS_PROFILE -u AWS_ACCESS_KEY_ID -u AWS_SECRET_ACCESS_KEY -u AWS_SESSION_TOKEN ...`, or set `AWS_CONFIG_FILE=/dev/null`.
- Owner: infra-engineer.

m9. MINOR: JUnit reports are collected regardless of age (archive-evidence.sh:181)
- Evidence: stale reports from an earlier commit are archived under the current commit's directory with no timestamp.
- Fix: record each report's mtime, or collect only reports newer than the check log.
- Owner: infra-engineer.

N1. NIT: package.sh:270-273 is unreachable. `--require-image` without Docker already exits at line 155, and a failed build calls die.

N2. NIT: the ERR trap from common.sh still fires under `set +e` (run-experiment.sh:397, 410, 412). Line 412 prints a spurious "==> FAIL" whenever pipeline/*.json is absent, even though the script continues. Greppable markers become misleading. Fix: add `|| true` inside the region pipeline, or run `trap - ERR` around the block.

N3. NIT: the shell-syntax and json gates pass with 0 files (check.sh:191, 161). Fix: fail when n=0, as the hooks-syntax gate already does.

N4. NIT: `usage()` uses `sed '/^set -euo pipefail$/'`. With CRLF line endings the anchor never matches and `--help` prints the whole file (all four scripts).

N5. NIT: the workflow pins actions by major tag, not by commit SHA (check.yml:24-33). The impact is low because the token is contents:read and no secrets are used. `terraform_version: "1.17.2"` is UNVERIFIED (see below).

N6. NIT: run-experiment.sh:197 hashes and prints the SHA-256 of any `-f` path, for example `../.env`, before the location check at line 203 refuses it. Fix: run the location check first.

N7. NIT: `declare -A` and empty arrays under `set -u` need bash 4.4 or later. This is not stated in the run-experiment.sh "Requires" line. macOS /bin/bash 3.2 fails with an unclear error.

N8. NIT: running `bash scripts/check.sh` does not satisfy the Stop hook. The marker regex in .claude/hooks/verify-tests-ran.sh:104 accepts only `sbt check`. Agents must still run `sbt check` separately, which can add another 15-50 minutes. This is informational for the orchestrator and factory-engineer.

N9. NIT: check.sh:223 exports a POSIX `TF_DATA_DIR=/tmp/...` to a native Windows terraform.exe. This works only if MSYS converts the environment variable (UNVERIFIED). If it is not converted, providers land in `C:\tmp\...` and the EXIT trap never removes them. Fix: `export TF_DATA_DIR="$(cygpath -m ... 2>/dev/null || ...)"`, or use sc_native_path.

N10. NIT: json_str (in all three scripts) escapes only `\ " \t \r \n`. Any other control character in manifest text produces invalid JSON.

N11. NIT: archive-evidence.sh:359 mis-nests the layout when `--experiment-run` ends with `/`. It stays inside the destination.

UNVERIFIED
1. Whether `sbt clean` removes the root `target/` subdirectories (m3):
   `sbt "show cleanFiles" "show cleanKeepGlobs"`
   or create `target/evidence/x`, run `sbt clean`, then `ls target/evidence`.
2. Whether `terraform show -json <plan>` (archive-evidence --plan-summary) contacts the S3 backend or AWS when infra/terraform is initialised with the S3 backend:
   `AWS_PROFILE=none AWS_ACCESS_KEY_ID= terraform -chdir=infra/terraform show -json plans/<file>.tfplan >/dev/null`
   This must run in the human's terminal, after a plan exists.
3. Whether MSYS converts TF_DATA_DIR (N9). In Git Bash:
   `TF_DATA_DIR=/tmp/x cmd //c "echo %TF_DATA_DIR%"`
4. Whether `timeout` resolves to GNU (m1):
   `command -v timeout; timeout --version | head -1`
5. The full check.sh end-to-end result and exit code on a clean checkout:
   `git clone <repo> /tmp/sc && cd /tmp/sc && bash scripts/check.sh; echo rc=$?`
6. CRLF breakage on a Windows checkout (m2):
   `git -c core.autocrlf=true clone <repo> sc-crlf && cd sc-crlf && bash scripts/check.sh --help`
7. Whether Terraform 1.17.2 exists (check.yml:35):
   `curl -sI https://releases.hashicorp.com/terraform/1.17.2/`
8. package.sh real build, jar locations and stage directory:
   `bash scripts/package.sh --allow-dirty --skip-image; echo rc=$?`
   Then `docker build` is UNVERIFIED until a daemon is available.
9. Every dev path (run-experiment dev, archive-evidence with real plan and deploy logs) needs live AWS. Only `--dry-run` and `--help` can be exercised locally.
10. The GitHub MCP server failed to connect (bad Authorization header), so no PR or commit context was read. The review is based on the working-tree files only.

OWNERSHIP AUDIT
| Path | Writer | Owner per docs/agents.md | Status |
|---|---|---|---|
| scripts/check.sh | infra-engineer | none bound in section 3 | GAP (M6); assigned by the human's phase prompt |
| scripts/package.sh | infra-engineer | none bound; section 2 "packaging" is build-engineer's | GAP and possible conflict (M6) |
| scripts/experiment/run-experiment.sh | infra-engineer | none bound; experiment-engineer owns experiments/** | GAP (M6); not an "approved script" under section 7 |
| scripts/evidence/archive-evidence.sh | infra-engineer | none bound | GAP (M6) |
| .github/workflows/check.yml | infra-engineer | infra-engineer (section 3, proposed) | OK |
| docs/agent-runs/phase-13/prompt.md | orchestrator (filing) | documentation-engineer (section 3, proposed) | Same filing practice as earlier phases (phase-12 evidence gap 5); not a code change |
| Phase 12 scripts | not modified | infra-engineer | OK |

At runtime the scripts write only to their own `--out`/`--record-dir` directories (default under the git-ignored `target/`) and to mktemp files. See m4 for overrides that can reach other owners' trees.

ROUTED OUT / BLOCKED-ON
- M6 matrix amendment binding scripts/check.sh, scripts/package.sh, scripts/experiment/** and scripts/evidence/**: factory-engineer drafts it, the human ratifies it.
- The m2 `.gitattributes` rule (`*.sh text eol=lf`): the file has no owner in the matrix; route to factory-engineer or the human to assign one.
- m3 if a new git-ignored output root is chosen: a `.gitignore` entry from build-engineer.
- Phase 12 gate condition 11 (package.sh builds an image that deploy.sh never uses; there is no loader image): build-engineer, already routed.
- Accepting M2 as a documented limitation instead of repairing it is a human decision.
- Everything else goes to infra-engineer.
---
