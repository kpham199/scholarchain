# Phase 13 code-reviewer final reread after repair round 2

code-reviewer (final reread), delivered 2026-11-25T00:50:13.843Z (UTC). Transcribed: extracted mechanically from the agent's SubagentHandback call in the Phase 13 subagent transcript, and reproduced exactly between the rules below. Not byte-verified against an agent-written original; the agent wrote no file. SHA-256 of the body (UTF-8, between the rules, excluding the newline after each rule): `ed7a818cf38b36e3f0ea964c456d47908ff56691ab8d3d0e444c01d4200ade0b`.

---
STATUS: COMPLETE

REQUEST: Final reread after repair round 2 of scripts/check.sh, scripts/package.sh, scripts/experiment/run-experiment.sh and scripts/evidence/archive-evidence.sh. I read run-experiment.sh and archive-evidence.sh in full, and the changed sections of check.sh and package.sh. I ran nothing.

VERDICT: **ACCEPT WITH CONDITIONS** (contract verdict: APPROVE-RECOMMENDED with conditions). The human decides.
- No MAJOR or BLOCKER remains.
- The R2-1 and R2-2 approval bypasses are closed. What is left needs deliberate tampering with git, a value the human can see in the manifest they approve, or a gate file that a human signed.
- The R2-4 change has one new gap: a UTF-16 or compressed file inside an experiment run directory is copied without an effective secret screen. That gap sits behind the run-experiment approval checks, and local runs have no AWS credentials, so I rate it MINOR.

## Round-2 findings: status

| ID | Status | Evidence |
|---|---|---|
| R2-1 | **PARTIAL** | Fixed:<br>- drift is limited to the manifest and the two gate files (run-experiment.sh:448-461)<br>- a failed `git diff` refuses with exit 3 (:448-452)<br>- every run refuses tracked modifications and untracked files under experiments/ and load-tests/ (:534-541)<br>Residuals: F1, F2, F3 below. |
| R2-2 | RESOLVED, with residual F4 | A committed `docs/agent-runs/<phase>/human-gate.md` is required, with the exact line `APPROVED-EXPERIMENT … env=…`, a `Decision:` line and no AWAITING HUMAN SIGNATURE (:365-393). A filed report that merely quotes the hash no longer works. The header labels this as a proposal awaiting the human (:46-49). |
| R2-3 | RESOLVED, with residual NIT F9 | archive-evidence.sh:237 |
| R2-4 | RESOLVED, with regressions F5, F6 and NIT F10 | archive-evidence.sh:242-289 and 366-394. A refused named input still ends the run with exit 1 (:269-274). A refused gathered item is not copied, and the index records only its path, source hash and reason. No secret content is printed. |
| R2-5 | RESOLVED | Lower-cased `cygpath -m` comparison, backslashes refused, datasets/ and .terraform/ refused. Identical in all three copies: run-experiment.sh:226-261, archive-evidence.sh:173-208, package.sh:115-145. |
| R2-6 | RESOLVED for credential leakage; see F7 | `env -i` with an allowlist, `AWS_EC2_METADATA_DISABLED=true`, AWS config and credential files pointed at /dev/null (run-experiment.sh:657-665). |
| R2-7 | RESOLVED | Header :41-49 |
| m5 remainder | RESOLVED | dataset_id is checked against datasets/dataset-manifest.yaml, CR-tolerant (run-experiment.sh:466-470) |
| N-R2-1 | RESOLVED | run-experiment.sh:204, check.sh:226, package.sh:207 |
| N-R2-2 | RESOLVED | check.sh:219-229. fmt always runs; init and validate say "NOT RUN". |
| N-R2-3 | RESOLVED | archive-evidence.sh:76-77 |
| N-R2-4 | RESOLVED | run-experiment.sh:598 (137 recorded as KILLED) |
| N-R2-5 | RESOLVED | run-experiment.sh:448-452 |

## Remaining and new findings (all MINOR or NIT)

**F1. MINOR (R2-1 residual): index flags can still hide edits to helper files** (run-experiment.sh:534)
- Evidence: `git status --untracked-files=no` respects assume-unchanged and skip-worktree. The hash-object check covers only the manifest, the gate files and the script itself.
- Scenario: an edited `experiments/lib.sh` that the approved script sources, with `git update-index --assume-unchanged` set, runs unapproved code. This needs deliberate tampering with the git index.
- Fix: refuse when `git ls-files -v` lists a lowercase tag (assume-unchanged) or an `S` tag (skip-worktree).
- Owner: infra-engineer.

**F2. MINOR (R2-1 residual): an exploratory run can exempt any file from the drift check** (run-experiment.sh:454 vs :543)
- Evidence: `conditions_ref` is added to the drift allowlist whenever the field is present. It is validated as a gate file only for reported runs.
- Scenario: an exploratory manifest sets `conditions_ref: experiments/lib.sh`, and that file may then change after approved_commit. The value is visible to the human in the manifest they approve, but no check catches it.
- Fix: validate the gate-path regex whenever conditions_ref is present, or add it to the allowlist only for reported runs.
- Owner: infra-engineer.

**F3. MINOR (R2-1 residual): untracked files outside experiments/ and load-tests/ are allowed in exploratory runs** (run-experiment.sh:535, 550)
- Scenario: an untracked `modules/**/X.scala` is compiled when an approved script runs sbt.
- Fix: refuse every untracked, non-ignored file for all runs.
- Owner: infra-engineer.

**F4. MINOR (R2-2 residual): the Decision value is not checked, and signed gates in this project's format are refused** (run-experiment.sh:377-391)
- `^Decision:` matches `Decision: REJECT`.
- The agent that drafts gate files (the orchestrator) can write the APPROVED-EXPERIMENT line. That limitation is already stated in the header.
- This project's signed gates keep `Status: AWAITING HUMAN SIGNATURE` in their header (docs/agent-runs/phase-12/human-gate.md:5). A genuinely signed gate is therefore refused unless the human edits that line. This fails closed.
- Fix: require `^Decision: ACCEPT` and a `Name:` signature line. Check only the Signature section.
- Owner: infra-engineer, with the human confirming the format.

**F5. MINOR (R2-4 regression): an unscreened experiment file is copied as text without screening** (archive-evidence.sh:367)
- Evidence: `screen="${ITEM_SCREEN[$2]:-}"` treats an unknown file as cleared text. Experiment files are screened by one `find` (:305) and copied by a second `find` (:539).
- Scenario: a file created, or replaced, in the run directory between the two passes, for example while the experiment is still writing, is copied without the secret screen.
- Fix: treat a missing entry as `REFUSED (not screened)`, or screen again at copy time.
- Owner: infra-engineer.

**F6. MINOR (R2-4 regression): UTF-16 or compressed files in experiment directories bypass the screen** (archive-evidence.sh:254-264)
- Evidence: inside `--experiment-run`, a file with a UTF-16 BOM or NUL bytes is classed BINARY and copied verbatim.
- `grep -a` cannot match ASCII patterns in UTF-16 text, where every other byte is NUL, or in gzip, snappy or zip data. The round-1 M4 UTF-16 bypass is therefore back for experiment outputs. A PowerShell-written log in the run directory is a realistic case on this machine.
- Fix: in experiment directories too, refuse files with a BOM or NUL-interleaved text, or convert them to UTF-8 and screen them. Keep BINARY for formats that are not text.
- Owner: infra-engineer.

**F7. MINOR, UNVERIFIED: the env -i allowlist may break local runs on Windows** (run-experiment.sh:659)
- Evidence: USERPROFILE, LOCALAPPDATA, APPDATA, COMSPEC, PATHEXT, WINDIR and PROGRAMDATA are dropped.
- sbt and coursier (whose cache defaults to `%LOCALAPPDATA%\Coursier`) and some native tools may fail, or download into unexpected locations, under Git Bash.
- No credential leaks: HOME is kept, but the AWS config and credentials files are nulled and instance metadata is disabled. HOME still exposes non-AWS credential files such as ~/.git-credentials and ~/.docker/config.json to the hash-bound script, which is acceptable (NIT).
- Owner: infra-engineer.

**F8. NIT: any later commit voids the approval** (run-experiment.sh:448-461)
- Evidence: every commit after approved_commit other than the three allowed files voids the approval, including the orchestrator filing reports.
- This fails closed. The procedure must be: commit the approval, then run, with no commits in between.

**F9. NIT: patterns that could match ordinary text** (archive-evidence.sh:237)
- `sk-[a-z0-9_-]{20,}` can match inside words such as `task-…` or `risk-…` when 20 or more characters follow.
- `(password|passwd|secret)[=:]` is not anchored to a word start.
- I grepped the repository for both patterns and found no current matches. These would be refusals (fail-closed), not leaks.

**F10. NIT: refused gathered items still exit 0** (archive-evidence.sh:568)
- When gathered items are refused, the exit status is still 0. A caller that checks only the exit code sees a complete archive.
- This is documented, but a distinct PARTIAL status (as check.sh uses exit 4) would be clearer.

**F11. NIT: case-sensitive comparison without cygpath** (resolve_out_dir, all three copies)
- Without cygpath, on a case-insensitive filesystem such as macOS, the comparison is still case-sensitive.

## Your specific questions
- **Can "continue on refusal" let a secret file through, or turn a failed gate into exit 0?**
  - A refused item is never copied. Named inputs still exit 1.
  - The one fail-open path is F5: an item never screened is treated as clean.
  - Exit 0 with refused gathered items is deliberate and documented (F10). No validation gate becomes exit 0.
- **Does the binary copy skip a screen it should not?** The name screen and `grep -a` do run on binary files, but the grep is ineffective on UTF-16 and compressed content (F6).
- **Does `env -i` break the run or leak?** No leak of AWS credentials (R2-6 resolved). Possible breakage on Windows (F7, UNVERIFIED).
- **Exit codes:** unchanged in meaning and correct in all four scripts. Approval refusals exit 3, including git diff failure. check.sh never exits 0 with a FAIL.

## UNVERIFIED
1. F7: create a committed local-script experiment that runs `sbt -batch about`, then:
   `scripts/experiment/run-experiment.sh local <manifest> --approved-sha256 <h> --approval-ref docs/agent-runs/<p>/human-gate.md`
   from Git Bash, and look in run.log for coursier or JVM errors.
2. F6: put a UTF-16LE file containing `AKIA` followed by 16 characters into a run directory, then run:
   `scripts/evidence/archive-evidence.sh local --experiment-run <dir> --dry-run`
   Expect no REFUSED line, which confirms the gap.
3. Carried over: whether `sbt clean` empties target/ (`sbt "show cleanFiles"`); whether `terraform show -json` touches the backend; the full check.sh run; package.sh with real sbt and Docker; every dev and live path.

## OWNERSHIP AUDIT
- Only the four scripts changed. Writer: infra-engineer.
- None of the four paths is bound in docs/agents.md section 3 (M6, still open). There are no other writes.

## Conditions and open items (with owners)
1. **M6** (MAJOR, constitutional): bind scripts/check.sh, scripts/package.sh, scripts/experiment/** and scripts/evidence/** in section 3. Until then, run-experiment.sh is not an "approved script" for deploy-engineer in dev. Owners: factory-engineer drafts, the human ratifies.
2. **R2-2 binding proposal**: the human confirms or rejects using `APPROVED-EXPERIMENT` / `CONDITIONS-CLEARED` lines in human-gate.md as the experiment approval record, and the F4 format. No approved experiment runs before that. Owner: human.
3. **m2**: `.gitattributes` `*.sh text eol=lf`, and hashing from git blobs rather than working-tree bytes. Owner: unassigned; factory-engineer or the human must assign one.
4. **N8**: check.sh does not satisfy the Stop hook marker. Owner: factory-engineer (harness).
5. **N5**: pin workflow actions by commit SHA. Owner: infra-engineer.
6. **m3**: default output directories sit under target/, which `sbt clean` may wipe. Only a warning was added. Owner: the human accepts this; infra-engineer if it is changed.
7. **F1, F2, F3, F5, F6, F7** (MINOR) and **F8, F9, F10, F11** (NIT). Owner: infra-engineer, to fix in a later round.
8. Carried from Phase 12: condition 11, the image built by package.sh is not the deployed image, and there is no loader image. Owner: build-engineer.
9. Everything that needs live AWS or Docker stays UNVERIFIED: plan checksum archiving with a real plan, deployment, smoke tests, the bounded pipeline, experiments, CloudWatch exports and the image build.

ROUTED OUT / BLOCKED-ON: as listed in the conditions above. Not blocked.
---
