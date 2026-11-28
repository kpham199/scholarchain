# Phase 17 task 7: fresh-clone rehearsal

Run and filed by the orchestrator (Claude Code main session) on 2026-11-28, after tasks 1-6. C: had 17 GB free before the run (more than the required 8 GB). No other java or sbt process was running (`Get-Process java`: 0).

## Result

**PASS.** A default Git for Windows clone (`core.autocrlf=true`, no `-c` option) of the pushed `origin/main` at `ba29d1f52d32e53ae020b5607d70c657b7d4d936` passed every gate of `scripts/check.sh`, including one `sbt check`: `==> RESULT PASS every gate passed`, rc=0 (`logs/fresh-clone-check.log` lines 6511-6513, sha256 `44a29e010258ea732a36525838ad2ca03218a68234995ab9f9a5e918fe17df9d`). No step failed, and nothing outside the README was needed.

This is the clean-clone proof that the 13b gate (condition 6, `docs/agent-runs/phase-13b/human-gate.md` line 12) set for "the fresh-clone build on Monday": it shows that after `c14a61f` a default Windows clone no longer needs the CC-1 workaround. Scope: the clone holds only what was pushed (`ba29d1f`). None of the uncommitted Phase 17 work is in it.

## Steps, as run

| # | Step (README section 4) | Command | Result |
|---|---|---|---|
| 1 | Clone | `git clone https://github.com/kpham199/scholarchain.git fresh-scholarchain` (from `C:\Users\<user>`, 17:50:28Z) | OK, 976 files, HEAD `ba29d1f`, `git status --porcelain` empty. Effective `core.autocrlf=true` (system default). **Deviation from the README:** README.md:220-224 says to clone with `-c core.autocrlf=input`. The human's order was Git for Windows defaults, which tests whether that workaround is still needed. |
| 2 | Line endings | `git ls-files --eol` | 851 `w/lf`, 117 `w/none`, 3 `w/-text`, 1 `w/crlf`, 4 `w/mixed`. The 5 CRLF/mixed files are exactly the five `docs/agent-runs/phase-06/logs/*` files kept byte-exact by `.gitattributes`. |
| 3 | Prerequisites (README.md:205-216) | `bash --version`, `git --version`, `timeout --version`, `java -version`, `command -v sbt`, `terraform version`, `jq --version`, `command -v node python3` | GNU bash 5.3.9 (x86_64-pc-cygwin); git 2.54.0.windows.1; GNU coreutils timeout 8.32 at `/usr/bin/timeout`; OpenJDK 17.0.21.1; sbt at `/c/Program Files (x86)/sbt/bin/sbt`; Terraform v1.17.2; jq-1.8.2; node present. All met. |
| 4 | Local validation (README.md:241-247) | `bash scripts/check.sh` (in the clone, 17:50:56Z to 18:12:14Z, about 21 min) | constitution PASS (18 agent files); json PASS (100 files); hooks-syntax PASS (4); shell-syntax PASS (38 scripts); dataset-schema PASS (0 errors); terraform-fmt PASS; terraform-init PASS (`-backend=false -lockfile=readonly`); terraform-validate PASS; sbt PASS (`markTestRun: formatting, compilation and all tests passed`, 989 s). |
| 5 | After the run | `git status --porcelain` in the clone | Empty: the check wrote nothing that git tracks. |

sbt test summary lines (log): 10 `Tests:` lines, totalling 2,183 succeeded, 0 failed, 2 canceled, 7 ignored, 4 pending. No `[error]` or `*** FAILED` line; 12 `[warn]` lines.

## Limits (what this does not prove)

- **Not a clean machine.** The sbt/Coursier and Terraform caches in the user profile were already warm, so the "network access for the first sbt and `terraform init` downloads" path (README.md:216) was not exercised. No download line appears in the log.
- **Windows only.** A Linux or macOS clone, and the `.github/workflows/check.yml` runner, are still UNVERIFIED (README.md:226, :256).
- **The Stop-hook marker** was not recorded for the clone (`check.sh` never records it; README.md:256). This run is evidence, not the main repository's definition of done.
- The 2 canceled tests were not investigated here. Check the log before relying on them.

## README fixes (listed for documentation-engineer; not applied)

1. README.md:220-226 ("Cloning on Windows (CC-1)"): replace the "Clone with LF line endings" instruction and the UNVERIFIED sentence. A default Windows clone at `ba29d1f` passes `scripts/check.sh` (this file; `logs/fresh-clone-check.log`). Keep `-c core.autocrlf=input` only as an optional fallback. Keep Linux/macOS as UNVERIFIED.
2. README.md:216: say that the first-download path was not exercised by this rehearsal (warm caches).
3. README.md:256 and the 13b CC-1 notes in `docs/runbook.md` section 2.1, `docs/results.md` (G7) and `docs/deliverables.md`: the clean-clone proof now exists for Windows. Update "pending" to cite this file.

The clone is left in place for the human to remove (`needs-human.md`, task 7).
