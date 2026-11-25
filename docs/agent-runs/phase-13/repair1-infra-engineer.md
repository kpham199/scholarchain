# Phase 13 repair round 1: infra-engineer report

infra-engineer (repair round 1), delivered 2026-11-25T00:11:46.784Z (UTC). Transcribed: extracted mechanically from the agent's SubagentHandback call in the Phase 13 subagent transcript, and reproduced exactly between the rules below. Not byte-verified against an agent-written original; the agent wrote no file. SHA-256 of the body (UTF-8, between the rules, excluding the newline after each rule): `66dbf991355ba670fd1696ff51597209c0097372fca381f9b2b6e0ba86e9bd23`.

---
## Phase 13 repair round 1: infra-engineer

I fixed all 5 MAJOR findings and every MINOR and NIT finding. N5 is only partly fixed: the workflow actions are still not pinned by SHA. A few scenarios could not be exercised: a symlinked manifest, an approved dev pipeline run, and `--plan-summary` (no jq here). The final `check.sh --skip-sbt` exited 4 (every gate that ran passed, sbt skipped on purpose), and the bare `sbt check` exited 0.

Only these files changed: `scripts/check.sh`, `scripts/package.sh`, `scripts/experiment/run-experiment.sh` and `scripts/evidence/archive-evidence.sh`. `.github/workflows/check.yml`, the Phase 12 scripts, `.gitignore`, `.claude/` and `docs/` were not touched. Nothing was committed in the project repository.

To test the committed-file paths I built a standalone git repository in my scratch area: no remote, unrelated to the project, holding copies of `run-experiment.sh` and `common.sh` plus fixture manifests. It was rebuilt by `scratchpad\make-xrepo.sh`. I made fixture commits in that scratch repository only. The copy I tested there is byte-identical to the final `run-experiment.sh`.

### Findings

**M1 (FIXED), run-experiment.sh**
- New required manifest fields `script_sha256` or `steps_file_sha256`. The hash check is in `code_hash_check()` at :433.
- New required field `approved_commit`, checked at :403-416. It must be HEAD or an ancestor of HEAD, and no committed file outside `experiments/`, `load-tests/` and `docs/` may differ between that commit and HEAD.
  - This departs from what the reviewer asked for. "Must equal HEAD" cannot work, because a manifest cannot name the commit that contains it.
- Symlinks are refused: git mode 120000 in the tree or the index, and `-L` in the working tree, in `committed_unmodified()` at :243.
- `git diff --quiet` is replaced by comparing `git hash-object` with `git rev-parse HEAD:<path>`.
- Tested in the scratch repository:
  - a bad script hash is refused (exit 3);
  - a script hidden from `git status` with `assume-unchanged` and then edited is refused by the hash comparison (exit 3).

**M2 (FIXED, enforcement option chosen)**
- `--approval-ref` must now be a committed, unmodified file outside `experiments/`, `load-tests/` and `scripts/`, and it must contain both the manifest path and its SHA-256 (`approval_record_check()` at :334).
- `conditions_ref` follows the same rule and must contain the manifest SHA-256.
- The header states the remaining limit: git cannot prove that the human wrote the record (:44-45). Whether to accept that is the human's decision.
- Tested: an approval file under `experiments/` and an approval file missing the SHA are both refused.

**M3 (FIXED), archive-evidence.sh**
- A `--plan-file` whose base name differs from the PLAN FILE line in the log is refused (:283).
- A log with no `==> PLAN FILE` line is refused (:273).
- Without a log, the destructive and safety-reducing counts are `null` and commit, account and summary are `UNKNOWN`. A real run confirmed the null counts.
- CR characters are stripped before parsing. A CRLF fixture log was parsed correctly.
- A UTF-16 log is refused, not decoded.

**M4 (FIXED), archive-evidence.sh secret screen** (`SECRET_CONTENT` :207, `screen_content()` :217)
- Files with NUL bytes or a UTF-16 byte-order mark are refused before anything is copied. Binary files are therefore never archived, and the header says so.
- The screen uses `grep -a -i -E`.
- New patterns: aws_session_token, `ghp_`, `github_pat_`, `Authorization: Bearer`, and `*_API_KEY=` / `*_TOKEN=` values.
- A grep exit of 2 is treated as a refusal.
- The header now matches the code.
- Every copy is screened.
- Tested refusals (exit 1): an uppercase AWS_SECRET_ACCESS_KEY line, a bearer token, an `*_API_KEY` value, a UTF-16 file, and a NUL-containing file. The 116 current JUnit reports pass the stricter screen.

**M5 (FIXED), run-experiment.sh**
- The run record always includes `treeDirty` and `treeStatus` (the porcelain list), at :306.
- A `reported` run refuses a dirty tree (:491).

**MINOR**
- **m1 (FIXED):** `timeout --version` must report GNU coreutils. Checked in run-experiment.sh at preflight, in check.sh :218 and in package.sh :190.
- **m3 (FIXED, warning only):**
  - `sbt "show cleanFiles"` returns an empty list. The root `cleanKeepGlobs` keeps only `target/global-logging`, `target/task-temp-directory` and `target/.history3`.
  - Inferred from sbt's documented clean behaviour, not by running `sbt clean`: a clean empties the root `target/`, which would include `target/package`, `target/evidence` and `target/experiment-runs`.
  - A WARNING is now in the headers and `--help` of package.sh (:22), archive-evidence.sh and run-experiment.sh.
- **m4 (FIXED):** `resolve_out_dir()` resolves `--out` and `--record-dir` with `pwd -P`. It refuses `..`, `.claude/`, `docs/`, `modules/`, `.git/`, the repository root, and any in-repo path git does not ignore (package.sh :111, archive-evidence.sh :157, run-experiment.sh :210). Tested: `docs/x`, `modules/y` and `scripts/x` are refused (exit 2).
- **m5 (FIXED):**
  - run-experiment.sh: `max_runtime_minutes` for dev only bounds how long the script waits; `max_cost_usd` and `resource_limits` are recorded only; the Region from the pipeline record is UNVERIFIED; the pipeline record exists only once the execution has started.
  - package.sh :11: `deployable=false` is advice to the operator; nothing reads it.
- **m6 (FIXED):** `conditions_ref` is required for every `reported` run, local runs included. Tested.
- **m7 (FIXED):** an existing destination path is refused, and repeatable inputs get an index prefix (`1-…`). The index now records `sourceSha256` and a `redacted` flag.
- **m8 (FIXED):** a local experiment runs under `env -u AWS_PROFILE -u AWS_ACCESS_KEY_ID -u AWS_SECRET_ACCESS_KEY -u AWS_SESSION_TOKEN`, with `AWS_CONFIG_FILE` and `AWS_SHARED_CREDENTIALS_FILE` set to /dev/null (:595). In a real fixture run, an `AWS_PROFILE` set by the caller was not visible to the experiment.
- **m9 (FIXED):** every copied item records `sourceMtimeUtc` (`mtime_utc()` :204).

**NIT**
- **N1 (FIXED):** removed the unreachable `--require-image` block at the end of package.sh.
- **N2 (FIXED):** the experiment runs inside `if …; then` instead of `set +e`, so the ERR trap no longer prints a spurious FAIL.
- **N3 (FIXED):** the json and shell-syntax gates FAIL when they find zero files (check.sh :167, :197). The hooks gate already did.
- **N4 (FIXED):** all four `usage()` functions are CRLF-safe.
- **N5 (PARTIAL):** actions are not pinned by SHA, because I cannot verify the SHAs without network access. That Terraform 1.17.2 exists is confirmed offline by the local `terraform version`, which reports v1.17.2.
- **N6 (FIXED):** the location check now runs before any read or hash and exits 3 immediately.
- **N7 (FIXED):** bash >= 4.4 is stated in all four headers and checked at startup.
- **N9 (FIXED):** `TF_DATA_DIR` is converted with `cygpath -m` when cygpath is present (check.sh :234).
- **N10 (FIXED):** `json_str` escapes every control character as `\u00XX` in all three scripts that build JSON.
- **N11 (FIXED):** trailing slashes are stripped from `--experiment-run`. Tested with a trailing `/`.

**Not mine, recorded as open:** M6 (factory-engineer and the human), m2 (no owner), N8 (hook design).

### Commands and exit codes
- `sbt -batch -no-colors "show cleanFiles"`, `"show root/cleanKeepGlobs" "show root/target"` and `"show cleanKeepGlobs"`: all succeeded (read-only).
- `bash -n` on all four scripts: 0.
- In the scratch repository:
  - bad script hash: 3
  - good manifest `--dry-run`: 0
  - approval file under `experiments/`: 3
  - approval file without the manifest SHA: 3
  - reported run without `conditions_ref`: 3
  - reported run with `conditions_ref`, `--dry-run`: 0
  - REAL local run of the good manifest: 0 (record status SUCCEEDED, `treeDirty` false)
  - `assume-unchanged` tamper: 3
  - `--record-dir` set to `docs/x`, `modules/y`, `scripts/out` or a path with `..`: 2
- In the project repository:
  - run-experiment with a manifest outside the trees, or missing: 3
  - archive-evidence refusals (M3, M4 and `--out`): 1 or 2
  - `archive-evidence.sh local --dry-run`: 0
  - real archives: `dev --label r1` (CRLF plan log, plan file, experiment run, run record, package record): 0; `local --label noplanlog --plan-file`: 0
  - package.sh: `--out docs/x` and `--out scripts/x`: 2; `--dry-run --allow-dirty`: 0; `--allow-dirty --require-image`: 3
- `bash scripts/check.sh --skip-sbt` (final content): **exit 4**. Every gate that ran passed; the result line is `==> RESULT PARTIAL every gate that ran passed; skipped: sbt`.
- Bare `sbt check` (final content, no redirect): **exit 0**. Its output includes `[info] markTestRun: formatting, compilation and all tests passed.`

### Log paths
All are under `C:\Users\kalvi\AppData\Local\Temp\claude\34076d5e59219357\04b303cc-5160-4f46-a9f2-4e4c096ad5b1\`:
- `scratchpad\check-r1-skip-sbt.log`
- `tasks\bpew6xnxc.output` (the sbt check output)
- `scratchpad\archive-r1.log`
- `scratchpad\archive-r1-nolog.log`
- `scratchpad\evidence-r1\` (archive outputs)
- `scratchpad\xrepo-1795563814\` (scratch repository, including the real local run record under `target\experiment-runs\`)

### Changes to the earlier report
- **Section 2 (command lines):** `run-experiment.sh --approval-ref` now takes a repository-relative path to the committed approval record.
- **Section 3 (environment variables):** no new variables. The documented requirements now include bash >= 4.4 and GNU coreutils `timeout`. Local experiment runs strip the AWS credential variables.
- **Section 4 (human approval points):**
  - Experiment approval now means a committed record naming the manifest path and its SHA-256, plus manifest fields `approved_commit` and `script_sha256` or `steps_file_sha256`.
  - Every `reported` run needs a committed `conditions_ref` record and a clean tree.
- **Section 5 (evidence):**
  - Index items now carry `sourceSha256`, `sourceMtimeUtc` and `redacted`.
  - Plan-record counts are null without a log.
  - Experiment records add `approvedCommit`, `treeDirty`, `treeStatus`, `codeFile` and `codeFileSha256`.
  - The default output locations under `target/` are wiped by `sbt clean` (inferred).
- **Section 8 (what ran):** the run-experiment accepted local path now ran for real, but only in the scratch repository, not the project.
- **Section 9 (UNVERIFIED), additions:**
  - symlink refusal (no symlink fixture on Windows);
  - the dev `bounded-pipeline` accepted path;
  - `--plan-summary` (no jq);
  - the m3 conclusion that `sbt clean` empties `target/` (inferred, not run);
  - SHA pinning of the workflow actions.
- **Open limitation (human decision):** binary experiment outputs are refused by archive-evidence, by design (M4).
---
