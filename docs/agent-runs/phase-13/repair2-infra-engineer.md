# Phase 13 repair round 2 (final): infra-engineer report

infra-engineer (repair round 2), delivered 2026-11-25T00:47:56.662Z (UTC). Transcribed: extracted mechanically from the agent's SubagentHandback call in the Phase 13 subagent transcript, and reproduced exactly between the rules below. Not byte-verified against an agent-written original; the agent wrote no file. SHA-256 of the body (UTF-8, between the rules, excluding the newline after each rule): `d1b01468996d426c0b8d4201c6b7881d7f1741ee6d911909af89557bb6ca354d`.

---
## Phase 13 repair round 2 (final): infra-engineer

All round-2 findings are fixed. The final checks passed: `check.sh --skip-sbt` exited 4 (every gate that ran passed; sbt was skipped on purpose) and a bare `sbt check` exited 0. Two paths were not exercised: the exit-3 branch for a failing `git diff`, and the dev `bounded-pipeline` run.

Only my four scripts changed: `scripts/check.sh`, `scripts/package.sh`, `scripts/experiment/run-experiment.sh` and `scripts/evidence/archive-evidence.sh`. Nothing else was touched (Phase 12 scripts, `check.yml`, `.claude/`, `docs/`, `.gitignore`), and nothing was committed in the project repository. The tests ran in a standalone scratch git repository (no remote), built by `scratchpad\make-xrepo2.sh`. Its copy of `run-experiment.sh` is byte-identical to the final file.

### Findings

**R2-1 (MAJOR): FIXED** (run-experiment.sh :440-462 and :534-541)
- **Drift exclusion:** only three paths may differ between `approved_commit` and HEAD: the manifest, the `--approval-ref` gate and the `conditions_ref` gate. Everything else, including the rest of `experiments/**`, must be identical.
- **N-R2-5:** if `git diff` fails, the run is refused with exit 3 (:448). An `approved_commit` that is missing from the clone is already refused earlier, by `merge-base --is-ancestor`.
- **Every run** is now refused if there are tracked modifications (`git status --porcelain --untracked-files=no`) or untracked files under `experiments/` or `load-tests/`.
- **Reported runs** also refuse any untracked file anywhere.
- **Reviewer's scenario (a.sh calls lib/b.sh):** a b.sh change committed after approval is refused (exit 3). An uncommitted b.sh change and an untracked `experiments/lib/new.sh` are also refused (exit 3).

**R2-2 (MAJOR): FIXED** (run-experiment.sh :365-393 and :546; header :41-50)
- The approval record must be at `docs/agent-runs/<phase>/human-gate.md`, committed and unmodified.
- It must contain a `Decision:` line and must not contain `AWAITING HUMAN SIGNATURE`.
- It must contain the exact line `APPROVED-EXPERIMENT <path> sha256=<hex> env=<env>`. `conditions_ref` follows the same rules with `CONDITIONS-CLEARED <path> sha256=<hex>`.
- The header calls this a PROPOSAL pending human confirmation and the M6 matrix amendment, and states that git cannot prove who wrote the file.
- R2-7: the header now names the real location.
- Tests:
  - accepted (dry run, exit 0): a signed gate with the structured line; a reported run with CONDITIONS-CLEARED
  - refused (exit 3): a plain docs file that only quotes the hash; a gate-named file with only the quote (no Decision:, no structured line); a gate that still says AWAITING HUMAN SIGNATURE

**R2-3 (MINOR): FIXED** (archive-evidence.sh :237)
- Added patterns: `x-api-key:`, `sk-…`, the AWS JSON keys `"SecretAccessKey"` / `"SessionToken"` / `"AccessKeyId"` / `"SecretString"`, `Authorization: Basic`, and `password` / `passwd` / `secret` assignments.
- Measurement: 0 of the 116 current JUnit reports match the full pattern set.
- New refusal test: an AWS JSON credentials fixture is refused (exit 1).

**R2-4 (MINOR): FIXED** (archive-evidence.sh :242-290 and :366, header :81-89)
- A refused test report or experiment file now becomes a `REFUSED (<reason>)` entry in the index, and the archive continues with exit 0.
- Binary experiment outputs are copied byte for byte and flagged `binary: true`. They still go through the name screen and the secret-pattern screen.
- A refused named input still exits 1.
- Test (exit 0): an experiment run directory with a binary `output.bin` was copied byte-identical and flagged `binary: true`. A `password=` file and a `local.tfvars` file in the same directory were listed as REFUSED. The index had 133 items: 2 refused, 1 binary.

**R2-5 (MINOR): FIXED** (`resolve_out_dir` at package.sh :114, archive-evidence.sh :173, run-experiment.sh :226)
- Measured first: `cd /c/USERS/kalvi/SCHOLARCHAIN && pwd -P` prints `/c/USERS/kalvi/SCHOLARCHAIN`. MSYS keeps whatever case was typed.
- Paths are now compared in lower case in `cygpath -m` form.
- Backslashes are refused.
- `datasets/` and any `.terraform/` directory are refused.
- A failing `cd` now fails the script.
- Tests (all exit 2): `--out /c/USERS/…/DOCS/x`, `--out …/Modules/x` (package.sh), `datasets/x`, `infra/terraform/.terraform/x` and a backslash path are refused, and `…/scripts/x` is refused as not ignored by git. `…/target/x` is accepted.

**R2-6 (MINOR): FIXED** (run-experiment.sh :662; header local-run section)
- Local runs use `env -i` with an allowlist: PATH, HOME, JAVA_HOME, TMP, TEMP, TMPDIR, LANG, SYSTEMROOT (added because the Windows JVM needs it) and SCHOLARCHAIN_RUN_*.
- They also set `AWS_EC2_METADATA_DISABLED=true` and point `AWS_CONFIG_FILE` and `AWS_SHARED_CREDENTIALS_FILE` at /dev/null.
- Real run: the caller set `AWS_PROFILE` and `EXTRA_VAR`, and the experiment saw both as `<unset>`.

**Smaller items: all FIXED**
- **m5 remainder:** `dataset_id` is now checked against the `- id:` entries in `datasets/dataset-manifest.yaml` (:466).
- **N-R2-1:** the `[[ "$(timeout --version)" == *"GNU coreutils"* ]]` form is used in check.sh :226, package.sh :207 and run-experiment.sh :204.
- **N-R2-2:** terraform-fmt always runs. Without GNU timeout, terraform-init and terraform-validate FAIL as "NOT RUN".
- **N-R2-3:** `redacted=true` is defined in the header (:76) and next to `copy_item`.
- **N-R2-4:** exit 124 is recorded as TIMED_OUT and 137 as KILLED (:598).

### Commands and exit codes
- MSYS case check (`pwd -P`): see R2-5.
- `bash -n` on all four scripts: 0. None contains CR bytes.
- Scratch-repo experiment tests (`run-r2-tests.sh`): the results listed under R2-1, R2-2 and R2-6. The real local run exited 0 with status SUCCEEDED.
- archive-evidence:
  - refusals: upper-case `AWS_SECRET_ACCESS_KEY` 1, AWS JSON 1, bearer 1, UTF-16 1, mismatched plan file and log 1, log without a PLAN FILE line 1, `--out` refusals 2
  - accept run (CRLF plan log, plan file, experiment directory with binary and refused items): 0
- JUnit secret-pattern count: 0 of 116.
- `bash scripts/check.sh --skip-sbt`: exit 4. Every gate that ran passed: constitution, json (96 files), hooks-syntax (4), shell-syntax (25), dataset-schema, terraform-fmt, terraform-init, terraform-validate.
- `sbt check` (bare): exit 0, `[info] markTestRun: formatting, compilation and all tests passed.`

### Log paths
All are under `C:\Users\kalvi\AppData\Local\Temp\claude\34076d5e59219357\04b303cc-5160-4f46-a9f2-4e4c096ad5b1\`:
- `scratchpad\check-r2-skip-sbt.log`
- `tasks\bs8bmn286.output` (sbt check)
- `scratchpad\r2-experiment-tests.log`
- `scratchpad\r2-archive-refusals.log`
- `scratchpad\archive-r2.log`
- `scratchpad\evidence-r2\dev\20261125T002944Z-ae9973684680-r2\`
- `scratchpad\xrepo2-1795566251\` (scratch fixture repository)

### Changes to the approval and evidence description in my earlier reports
- **Approval:**
  - The approval record is now the signed human gate `docs/agent-runs/<phase>/human-gate.md`, with a `Decision:` line, no AWAITING HUMAN SIGNATURE, and the exact `APPROVED-EXPERIMENT` line. Reported runs also need a `CONDITIONS-CLEARED` line.
  - This binding is a proposal pending human confirmation and the M6 matrix amendment.
  - Between `approved_commit` and HEAD only the manifest and the two gate files may change.
  - Every run refuses tracked modifications and untracked experiment files.
- **Local experiment environment:** `env -i` with the allowlist above.
- **Evidence:**
  - The index status can now be `REFUSED (<reason>)`, and items carry a `binary` flag.
  - Binary experiment outputs are archived unredacted.
  - A refused gathered item no longer aborts the archive; a refused named input still does.
- **Still UNVERIFIED or not run:** the exit-3 branch for a failing `git diff` (a shallow clone was not built), symlink refusal, the dev `bounded-pipeline` accepted path, `--plan-summary`, and SHA pinning of the workflow actions.
- **Still open (not mine):** M6, m2 and N8.
---
