# Phase 13 code-reviewer reread after repair round 1

code-reviewer (round 1 reread), delivered 2026-11-25T00:15:45.107Z (UTC). Transcribed: extracted mechanically from the agent's SubagentHandback call in the Phase 13 subagent transcript, and reproduced exactly between the rules below. Not byte-verified against an agent-written original; the agent wrote no file. SHA-256 of the body (UTF-8, between the rules, excluding the newline after each rule): `48e02cf64e38827eb10cd06a09357e680da9ec3f01e45b0a594b7b5ac55afb41`.

---
STATUS: COMPLETE

REQUEST: Re-review after repair round 1 of scripts/check.sh, scripts/package.sh, scripts/experiment/run-experiment.sh and scripts/evidence/archive-evidence.sh. I reread all four in full. .github/workflows/check.yml and the Phase 12 scripts were not changed.

VERDICT: CHANGES-REQUIRED. On your scale this is **REJECT for this round, repairable in round 2**. Most of round 1 is properly fixed. check.sh, package.sh and archive-evidence.sh are close to acceptable. Two MAJORs remain, and both are approval bypasses in run-experiment.sh (R2-1 and R2-2 below). They undermine the spec requirement "execute only approved experiment manifests".
- If round 2 fixes R2-1 and R2-2: ACCEPT WITH CONDITIONS, with M6, m2 and N8 open.
- If round 2 is not used, or does not fix them: the fallback is ACCEPT WITH CONDITIONS, with the extra condition that run-experiment.sh is not used for any approved local-script run until they are fixed.
- The human decides.

## Status of each round-1 finding

| ID | Status | Evidence |
|---|---|---|
| M1 | **PARTIAL** | Fixed:<br>- symlinks refused (run-experiment.sh:245-269)<br>- `git hash-object` compared with the HEAD blob, so assume-unchanged and skip-worktree no longer hide an edit (:270-281)<br>- the script or steps file is bound by its own SHA-256 (:432-462)<br>- `approved_commit` must be HEAD or an ancestor (:403-416)<br>Still open: the drift carve-out and dirty exploratory runs still let unapproved code run. See R2-1. |
| M2 | **PARTIAL** | Now enforced (:332-356). But any committed file outside the excluded trees that merely quotes the path and hash satisfies it. See R2-2. |
| M3 | RESOLVED | - The plan file's base name must equal the log's (archive-evidence.sh:282-284).<br>- A log with no PLAN FILE line is refused (:273).<br>- Counts are `null` without a log (:267-268, 424-425).<br>- CR is stripped (:271).<br>- UTF-16 is refused (:220). |
| M4 | **PARTIAL** | Improved: `grep -a -i`, NUL and BOM refusal, grep exit 2 counted as a refusal (:207, 217-230). New false negatives and false positives: see R2-3 and R2-4. |
| M5 | RESOLVED | `treeDirty` and `treeStatus` are recorded (run-experiment.sh:305-307, 546-547). A reported run refuses a dirty tree (:489-494). |
| M6 | OPEN (out of scope) | Matrix amendment: factory-engineer drafts it, the human ratifies it. |
| m1 | RESOLVED | GNU `timeout` check: check.sh:218-221, package.sh:190-191, run-experiment.sh:189. Robustness note in N-R2-1. |
| m2 | OPEN (out of scope) | No `*.sh eol=lf` rule. `sha256sum` still hashes working-tree bytes, so the manifest and script hashes still differ by platform under autocrlf (run-experiment.sh:325, 456). |
| m3 | PARTIAL, accepted as a warning | Warnings at package.sh:22-24, run-experiment.sh:29-32 and archive-evidence.sh:45-47. The defaults are unchanged. The statement that `sbt clean` empties target/ is still UNVERIFIED. |
| m4 | RESOLVED, with a residual | resolve_out_dir in all three scripts. Residual on Windows: see R2-5. |
| m5 | **PARTIAL** | Fixed: package.sh:10-14, and the max_runtime, cost and metrics wording in run-experiment.sh. Still wrong: run-experiment.sh:83 says the dataset_id comes "from datasets/dataset-manifest.yaml", but local runs never check it. |
| m6 | RESOLVED | conditions_ref is required for every reported run in any environment (run-experiment.sh:482-488). It has the same weakness as R2-2. |
| m7 | RESOLVED | Index prefixes and an existing-path refusal (archive-evidence.sh:316, 442, 461, 470, 482). `sourceSha256`, `redacted` and `sourceMtimeUtc` are recorded (:322). |
| m8 | **PARTIAL** | The four AWS_* credential variables are unset and the config and credential files are nulled (run-experiment.sh:595-596). See R2-6. |
| m9 | RESOLVED | Source mtime recorded (archive-evidence.sh:204, 322). This makes staleness visible; it does not prevent it. |
| N1 | RESOLVED | package.sh:315 |
| N2 | RESOLVED | `if`/`else` capture of the exit status (run-experiment.sh:595-601, 607-617). `|| true` inside the region lookup (:618). |
| N3 | RESOLVED | check.sh:167, 197 |
| N4 | RESOLVED | `tr -d '\r'`, and the anchor no longer uses `$` (all four scripts) |
| N5 | PARTIAL | Workflow not changed. Actions are still pinned by tag. |
| N6 | RESOLVED | The location check runs before any read (run-experiment.sh:312-317). |
| N7 | RESOLVED | bash 4.4 guard in all four scripts |
| N8 | OPEN (out of scope) | Harness and orchestrator matter |
| N9 | RESOLVED | check.sh:234 (`cygpath -m`) |
| N10 | RESOLVED | json_str escapes every control character (all three record writers). The manifest parser also refuses control characters (run-experiment.sh:372). |
| N11 | RESOLVED | archive-evidence.sh:141 |

## New findings (round 2)

**R2-1. MAJOR: the approved_commit carve-out and dirty exploratory runs still let unapproved code run** (scripts/experiment/run-experiment.sh:409, 489, header 46-50)
- Evidence: the drift check (`git diff --name-only $APPROVED_COMMIT HEAD -- . ':(exclude)experiments' ':(exclude)load-tests' ':(exclude)docs'`) ignores every later change under experiments/, load-tests/ and docs/.
- Only the single file named by `script` is hash-bound.
- An uncommitted tree is refused only for `results_use: reported`. For exploratory runs, dirty files anywhere are only recorded.
- Scenario A (committed): an approved `experiments/x.sh` (hash-bound) runs `bash experiments/lib/prep.sh`, `python3 experiments/analysis.py` or `source experiments/env.sh`. A later commit changes `experiments/lib/prep.sh`. The approved manifest still passes every check, and the new code runs.
- Scenario B (uncommitted, exploratory): `experiments/lib/prep.sh` is edited and not committed, or a modules/** source is edited and the approved script runs `sbt ...`. The run is accepted with `treeDirty: true` and executes code nobody approved.
- Dev runs are not affected: the steps file is hash-bound, the pipeline script refuses a dirty tree, and the jars are pinned to HEAD, whose code outside the excluded trees equals approved_commit.
- Fix:
  - Narrow the carve-out to exactly the manifest path and the approval and conditions record paths, i.e. `git diff --name-only A HEAD` minus {MANIFEST, APPROVAL_REF, conditions_ref}. Everything else, including the rest of experiments/**, must be identical to A.
  - Refuse tracked modifications (`git status --porcelain --untracked-files=no` not empty) and untracked files under experiments/ and load-tests/ for every run, not only reported runs.
- Owner: infra-engineer.

**R2-2. MAJOR: any committed file that quotes the path and the SHA-256 counts as an approval** (run-experiment.sh:334-356, 485)
- Evidence: the check is two `grep -F` substring tests, which can match anywhere in the file, even in different places.
- Any committed file outside experiments/, load-tests/ and scripts/ qualifies. Because of the R2-1 drift rule, in practice that means a file under docs/.
- Scenario:
  1. experiment-engineer's report says "manifest experiments/x.txt sha256 <hex>, ready for human approval".
  2. The orchestrator files that report as docs/agent-runs/phase-15/experiment-report.md, as it does every phase, and it is committed.
  3. Passing that file as `--approval-ref` satisfies the check, although no human approved anything.
- An unsigned gate draft marked "AWAITING HUMAN SIGNATURE" also passes.
- conditions_ref needs only the hash (:485), so the same applies to it.
- Header lines 44-45 admit that git cannot prove a human wrote the record. The problem here is different: an ordinary document that quotes the hash is enough.
- Fix:
  - Require a single structured line such as `APPROVED-EXPERIMENT <manifest path> sha256=<hex> env=<env>`, with the path, hash and environment on the same line.
  - Restrict the file to a designated human-signed location (for example `docs/agent-runs/*/human-gate.md`), and refuse it unless its Signature section contains `Decision:`.
  - Refuse a file containing `AWAITING HUMAN SIGNATURE`.
  - Optionally, check that the commit which introduced the line is authored by a configured approver identity (`git log -S`).
- Owner: infra-engineer. Note: this partly depends on M6 and on the human designating an approvals path.

**R2-3. MINOR: secret-screen false negatives** (archive-evidence.sh:207)
These are not matched:
- the `x-api-key: <key>` header (hyphens, not `_api_key`), which is the Anthropic header;
- bare LLM keys such as `sk-...` / `sk-ant-...`;
- the camelCase `"SecretAccessKey"` / `"SessionToken"` in AWS CLI JSON output. An `ASIA` key ID in the same output is usually caught, but `"SessionToken"` alone is not;
- Secrets Manager `"SecretString"`;
- `Authorization: Basic`;
- `password=` and `secret=` assignments.

The header (line 74) correctly calls the screen a safety net, so this is MINOR.
- Fix: add `x-api-key[[:space:]]*:`, `sk-[a-z0-9_-]{20,}`, `"(secretaccesskey|sessiontoken|secretstring)"[[:space:]]*:`, `authorization:[[:space:]]*basic` and `(password|passwd|secret)[[:space:]]*[=:]`.
- Owner: infra-engineer.

**R2-4. MINOR: false positives and binary inputs abort the whole archive** (archive-evidence.sh:223, 226, 242, 258-259)
- Evidence: every test report is always screened (:259), and any match calls sc_die. One matching JUnit XML therefore blocks all archiving, and there is no way to exclude it.
- The `*_token` / `*_API_KEY` patterns accept any value of 8 or more characters. That includes:
  - Terraform's masked `x_token = (sensitive value)`;
  - test output containing rendered URLs. tests/src/test/scala/svcadv/AdversarialSvcHeaderSpec.scala:195 builds `?access_token=$Token`.
- `need_dir` now screens every file, including jars, and refuses on any NUL byte. An experiment run directory holding a binary output (parquet, png, a jar) cannot be archived at all.
- These failures are closed, but they block the gate's "experiment outputs" item.
- Fix: for test reports and binary files, record a per-item `REFUSED (reason)` entry in the index instead of dying. Alternatively allowlist binary outputs to be copied unredacted and checksummed, and add `--skip-test-reports`.
- Owner: infra-engineer.

**R2-5. MINOR: resolve_out_dir can be bypassed with a differently-cased absolute path on Windows** (identical copies at package.sh:111-132, run-experiment.sh:210-231, archive-evidence.sh:157-178)
- Evidence: the in-repo test is a case-sensitive `case "$abs/" in "$REPO_ROOT_P"/*`. On NTFS, `--out /c/users/KALVI/scholarchain/docs/x` may come back from `pwd -P` with the casing as typed (UNVERIFIED). It would then be classed as "outside the repository" and accepted, writing into docs/.
- Relative case variants are safe, because the `git check-ignore` test refuses them.
- Other notes:
  - Backslash paths (`C:\x`) are accepted by the case pattern but then fail through `dirname` and are refused. That fails closed, but the accepted pattern is misleading.
  - Ignored in-repo trees are accepted, for example `infra/terraform/.terraform/…` (the human's Terraform data directory) and `datasets/local-untracked/`.
  - Inside `$(resolve_out_dir …)` errexit is off. If `cd "$base"` fails, `abs` becomes just `$rest` (for example `/x/y`) and is treated as an outside path.
- Fix:
  - Compare lower-cased paths when `cygpath` exists, or compare `cygpath -m` canonical forms.
  - Refuse backslash input outright.
  - Add `.terraform/` and `datasets/` to the refused list.
  - Check that the `cd` succeeded: `abs="$(cd "$base" && pwd -P)" || usage_die …`.
- The function is triplicated. A shared helper would need a sourced library, and the Phase 12 common.sh is not to be rewritten. That is acceptable, but every fix must go into all three copies.
- Owner: infra-engineer.

**R2-6. MINOR: removal of AWS credentials from local runs is incomplete** (run-experiment.sh:595-596; header 7-8, 101-103)
- Evidence: still inherited are:
  - `AWS_WEB_IDENTITY_TOKEN_FILE` + `AWS_ROLE_ARN`
  - `AWS_CONTAINER_CREDENTIALS_FULL_URI` / `_RELATIVE_URI`
  - EC2 instance metadata, on a CI runner or a cloud host
- Header line 7 says local runs have "none" for credentials.
- Fix: run under `env -i` with an allowlist (PATH, HOME, JAVA_HOME, TMP/TEMP, LANG, SCHOLARCHAIN_RUN_*), or also unset those variables and set `AWS_EC2_METADATA_DISABLED=true`.
- Owner: infra-engineer.

**R2-7. MINOR: the header points at approval locations that the drift check always refuses** (run-experiment.sh:41-43)
- Evidence: the approval record must contain the manifest's hash, and the manifest names approved_commit. So the record can only be committed after approved_commit. Any record outside docs/ is then listed as drift and refused (:409).
- In practice the record must live under docs/. The header says "OUTSIDE experiments/, load-tests/ and scripts/", which suggests other locations work.
- Fix: say "under docs/", or add the record paths to the drift exclusion, which the R2-1 fix does anyway.
- Owner: infra-engineer.

**N-R2-1. NIT:** `timeout --version | grep -q 'GNU coreutils'` runs under pipefail (check.sh:218, package.sh:190, run-experiment.sh:189). If grep exits before timeout finishes writing, SIGPIPE can make a GNU timeout look non-GNU. This is unlikely with the small output.
- Fix: `[[ "$(timeout --version 2>/dev/null)" == *"GNU coreutils"* ]]`.

**N-R2-2. NIT:** in check.sh:219, when the GNU timeout check fails, terraform-fmt is reported FAIL even though fmt needs no timeout and was not run. Run fmt anyway, or report it as "not run".

**N-R2-3. NIT:** the `redacted` flag (archive-evidence.sh:321) means "the copy differs from the source", not "an e-mail address was redacted". Any sed byte change would also set it. Document it that way.

**N-R2-4. NIT:** run-experiment.sh:536 maps exit 137 to TIMED_OUT. A SIGKILL from another cause (for example the OOM killer) is mislabelled.

**N-R2-5. NIT:** if the git diff at run-experiment.sh:409 fails (for example a shallow clone), the script exits with git's status through set -e, not with 3 (approval refused). Wrap it in the refusal path.

## Exit codes (rechecked)
- check.sh: 0 / 1 / 2 / 4, with nothing masked.
- package.sh: 0 / 1 / 2 / 3. A non-GNU timeout with docker present exits 1.
- run-experiment.sh:
  - 2 for usage errors, a bad record directory or bash older than 4.4
  - 3 for every approval refusal (apart from N-R2-5)
  - 1 when the run fails, with the record written by the EXIT trap
  - 0 otherwise
- archive-evidence.sh: 1 for any refused or missing input, 2 for usage.
- No gate exits 0 on failure, and no `|| true` hides a gate.

## Destructive-path recheck
- No new delete.
- `rm -rf` exists only in check.sh's own mktemp directory.
- No overwrite inside evidence or record directories.
- package.sh still overwrites `<out>/LATEST` by design. With `--out` outside the repository, that can be any directory the operator names (NIT, documented).

## UNVERIFIED
1. Whether MSYS `pwd -P` keeps the typed letter case (R2-5). From Git Bash:
   `cd /c/USERS/kalvi/SCHOLARCHAIN && pwd -P`
2. False positives of the R2-4 screen on the current test reports:
   `grep -a -i -l -E '[a-z0-9_]*_token[[:space:]]*[=:][[:space:]]*["'"'"']?[^[:space:]"'"'"']{8,}' modules/*/target/test-reports/*.xml tests/target/test-reports/*.xml`
3. The R2-1 bypass, to demonstrate it end to end:
   1. Commit `experiments/a.sh` (which calls `bash experiments/b.sh`) and the manifest.
   2. Record the approval under docs/.
   3. Commit a change to `experiments/b.sh`.
   4. Run `scripts/experiment/run-experiment.sh local <manifest> --approved-sha256 <h> --approval-ref <docs file> --dry-run` and expect `RESULT DRY-RUN every approval check passed`.
4. The R2-2 bypass:
   - Pass any committed docs/ file that only quotes the path and the hash as `--approval-ref` with `--dry-run`, and expect PASS.
5. Whether `sbt clean` removes `target/package`, `target/evidence` and `target/experiment-runs` (m3):
   `sbt "show cleanFiles" "show cleanKeepGlobs"`
6. Whether `terraform show -json <plan>` (`--plan-summary`) contacts the S3 backend. Carried over from round 1; human terminal only.
7. Still UNVERIFIED by nature (live AWS or Docker): the full check.sh run, package.sh with a real build, and every dev path. Only `--dry-run` and `--help` were in scope locally. I ran nothing.

## OWNERSHIP AUDIT
| Path | Writer | Owner per docs/agents.md | Status |
|---|---|---|---|
| scripts/check.sh | infra-engineer | not bound | M6 gap (open) |
| scripts/package.sh | infra-engineer | not bound; overlaps build-engineer "packaging" | M6 gap (open) |
| scripts/experiment/run-experiment.sh | infra-engineer | not bound | M6 gap (open); not an "approved script" under section 7 |
| scripts/evidence/archive-evidence.sh | infra-engineer | not bound | M6 gap (open) |
| .github/workflows/check.yml | unchanged this round | infra-engineer (section 3, proposed) | OK |
| Phase 12 scripts | unchanged | infra-engineer | OK |

The repair round wrote no other paths that I can see from these files. I cannot verify the working tree beyond the files I read.

## Must stay open (for the gate)
- M6: matrix amendment (factory-engineer drafts it, the human ratifies it).
- m2: `.gitattributes` `*.sh eol=lf` and blob-based hashing. The file has no owner; factory-engineer or the human must assign one.
- N8: check.sh does not satisfy the Stop hook (harness).
- N5: action SHA pinning (infra-engineer, NIT).
- m3: default output locations under target/ (warning only; the human accepts it or not).
- If round 2 does not fix them: R2-1 and R2-2 as open MAJORs, with the condition that run-experiment.sh is not used for an approved local-script run; R2-3 to R2-7 as MINORs.

## ROUTED OUT / BLOCKED-ON
- R2-1 to R2-7, N-R2-1 to N-R2-5, and the m5 remainder: infra-engineer.
- R2-2 also needs the human to name a designated approvals path or format. Doing this through the matrix depends on M6 (factory-engineer and the human).
- M6, m2 and N8: factory-engineer and the human.
- Not blocked.
---
