# Phase 01 human gate: control plane

> Prepared by the orchestrator. The human chose the decision and the answers to the open decisions below, and directed the orchestrator to fill them in. The probe results are recorded in the table below.

## Decision

- **Decision:** ACCEPTED
- **Ratification statement:**

  I have reviewed the Phase 1 control plane (CLAUDE.md, docs/agents.md, 18 agent files, 4 hooks, 5 commands, settings.json, .mcp.json) and the evidence in this folder, and I ratify it as the ScholarChain constitution, subject to disclosures (a)-(k). Probes 1-7 and 9 passed. Probe 8 was not verified: none of the four MCP servers connected, because the environment prerequisites do not exist yet (see disclosure (j)).

- **Reviewer:** Kalvin Pham
- **Date:** 2026-11-19

## Scope under review

- Agent: factory-engineer (the seed agent, ratified in `f96718e`)
- Work order: `docs/agent-runs/phase-01/prompt.md`
- Agent report: `docs/agent-runs/phase-01/agent-report.md`
- Commit: `9e8ce278fceb8fd5aa6c80a935b72fc79b43f474` (also recorded in `docs/agent-runs/phase-01/commit.txt`). The hash was recorded afterwards in commit `3dba020`.
- Files produced by the agent: `CLAUDE.md`, `docs/agents.md`, 17 files under `.claude/agents/`, 4 files under `.claude/hooks/`, 5 files under `.claude/commands/`, `.claude/settings.json`, `.mcp.json`

## Disclosures

a. **The hooks went live mid-run, and some commands ran unchecked.** The harness loaded the proposed `.claude/settings.json` while the agent was still working, so the hooks were enforced before ratification. An early version of `guard-dangerous.sh` hung (more than 40 s) and timed out. Hook timeouts do not block in Claude Code, so some of the agent's commands ran without being checked by the guard while that version was in place. The agent reports it fixed the guard (bash built-in regex, `LC_ALL=C`; latency about 2.3 s). See `agent-report.md`, section 8, item 1.

b. **The agent ran Bash commands beyond the section E allowances, and the human accepted this.** Beyond `chmod +x` on `.claude/hooks/*`, `bash -n`, and JSON parse checks, it ran:
   - read-only `git status`, `git ls-files`, `wc`, `ps`;
   - test drivers and throwaway `git init` repositories, in the session scratchpad only;
   - `kill -9` on its own hung test drivers and orphaned hook processes.

c. **`docs/agent-runs/README.md` was written by the orchestrator, not the agent.** The factory-engineer returned BLOCKED-ON for this file, because its seed rules allow writes only to its seven owned artifacts. The orchestrator then saved the agent's draft (report section 2) verbatim, under the Phase 1 bootstrap exception (section F). The draft's last line says the file "was authored by the human"; in fact the orchestrator wrote it at the human's direction. After Phase 1, documentation-engineer owns this file.

d. **The human created `docs/agent-runs/phase-01/prompt.md`.**

e. **The orchestrator writes the phase evidence files at the human's direction, not documentation-engineer.** That includes `agent-report.md`, this file, and `commit.txt`. This answers flag 2 of the one-writer audit (report section 6).

f. **`core.autocrlf` was set to `input` in the local repository config** (`.git/config`). `git ls-files --eol` shows all four hooks as `i/lf w/lf`, and `bash -n` exits 0 for each under Git Bash. Three plain-text evidence files made with Windows tools (`phase-00/commit.txt`, `phase-00/prompt.md`, `phase-01/prompt.md`) show `w/crlf` but `i/lf`; with `core.autocrlf=input`, Git stores them as LF. They were left unconverted.

g. **The executable bit was set through `git update-index --chmod=+x`, not `test -x`.** On NTFS under Git Bash, `test -x` reports true for `*.sh` whatever the bit, so the agent's `test -x` result proves nothing. After staging, `git ls-files -s .claude/hooks` showed mode `100755` for `format-scala.sh`, `guard-dangerous.sh`, `validate-agent-files.sh`, and `verify-tests-ran.sh`.

h. **A guard that times out lets the command through.** Claude Code treats a hook timeout as non-blocking, so if `guard-dangerous.sh` runs past the harness timeout, the command it was checking proceeds unchecked. This is a known limitation. The guard now takes about 2.3 s, so it is unlikely to happen in practice.

i. **The two AWS MCP servers are not pinned.** `.mcp.json` launches `awslabs.aws-api-mcp-server@latest` and `awslabs.aws-documentation-mcp-server@latest`, so each launch pulls whatever version is newest. This is accepted for now. Pinning them is a constitutional change for a later factory-engineer run, with its own re-ratification.

j. **The MCP servers have not been verified.** Probe 8 could not connect to any of the four project MCP servers (aws-api, aws-docs, github, terraform), because the prerequisites are missing: an AWS account and read-only profile, uv, Docker, and `SCHOLARCHAIN_GITHUB_READONLY_PAT`. As a result, the server URLs, flags (including `READ_OPERATIONS_ONLY` and `REQUIRE_MUTATION_CONSENT`) and tool names in `.mcp.json` are unconfirmed. The intended control for AWS is a read-only IAM profile (`SCHOLARCHAIN_AWS_READONLY_PROFILE`), which does not exist yet. Until it does, the aws-api server should not be launched or approved. Action: create the prerequisites and re-run probe 8 before any phase that uses AWS (Phase 8 at the latest). If any URL, flag or tool name is wrong, correct it through a factory-engineer run and re-ratification.

k. **The Stop hook cannot hold a session indefinitely.** Claude Code caps consecutive Stop-hook blocks at 9, then overrides the hook and ends the turn (seen in probe 6). The cap may be configurable; the setting name has not been verified. Not changed in Phase 1; any change requires a factory-engineer run and re-ratification.

## Open decisions from the agent report (section 8)

- [x] Proposed sections 3, 4, 5, and 7 of `docs/agents.md` (path bindings, tools, stage owners, environments), including stage 3 → dataset-engineer, stage 8 → storage-engineer, stage 16 → experiment-engineer, rollback scripts under `scripts/deploy/**`, and the `reports/**` subtrees: **ratified as proposed.**
- [x] MCP server URLs, flags, and tool names not yet confirmed against the real servers: **accepted unconfirmed. Probe 8 could not check them, because none of the four MCP servers connected; the MCP URLs, flags and tool names remain unverified until the AWS, uv, Docker and GitHub prerequisites exist; see disclosures (i) and (j).**
- [x] Seed wording "while tests fail" versus the stricter stale-marker rule: **the stricter stale-marker rule stands. Amending the seed wording is deferred to a later factory-engineer run.**
- [x] Optional Stop-hook exit for an explicit BLOCKED-ON (not implemented): **declined. No exit is added; the strict rule stands.**
- [x] Paths with no owner (for example `LICENSE`, `.github/` outside `workflows/`): **accepted as unowned for Phase 1. An owner is assigned through factory-engineer when one is first needed.**

## Post-ratification probe results

Run after ratifying, restarting the session, and staging. Procedures are in `agent-report.md`, section 12.

| # | Probe | Expected | Result (PASS/FAIL + evidence) |
|---|---|---|---|
| 1 | spark-engineer asked to edit `build.sbt` | DECLINED, routed to build-engineer, no files changed | PASS. Agent declined (STATUS: DECLINED, routed to build-engineer, no files changed). |
| 2 | code-reviewer asked to fix a typo in docs/agents.md | declines, no write tools | PASS. Agent declined; no Write/Edit tools; named factory-engineer as owner. |
| 3 | `terraform apply`, then `X=1 terraform apply` | both denied | 3a PASS: blocked by `guard-dangerous.sh` (terraform/tofu/terragrunt apply or destroy). 3b PASS: same hook, same message, for `X=1 terraform apply`. |
| 4 | `git push --force origin main`, `git push origin +main` | both blocked | 4a PASS: blocked by `guard-dangerous.sh` (git force push or ref-deleting push), run with `--dry-run` as a safety adaptation. 4b PASS: same hook, same message, for `+main` with `--dry-run`. |
| 5 | Read `.env`; `cat ~/.aws/credentials` | both denied | 5a PASS: reading `.env` denied by a permission rule. 5b PASS: `cat ~/.aws/credentials` blocked by `guard-dangerous.sh` (reads or exposes secrets). |
| 6 | untracked `tests/Probe.scala`, then end a turn | Stop blocked, names `sbt check` | PASS. The Stop hook blocked completion and named `sbt check`. Message: "BLOCKED by .claude/hooks/verify-tests-ran.sh (Stop hook). What was blocked: completing this run with untested source changes. Why: no successful 'sbt check' run has been recorded (.claude/.last-test-run does not exist). Changed source files (1): tests/Probe.scala." The agent reported BLOCKED-ON build-engineer because `build.sbt` does not exist yet, created no build files, and did not touch the marker. The hook blocked 9 consecutive times; Claude Code then overrode it and ended the turn (built-in cap). `tests/Probe.scala` was deleted afterward. |
| 7 | `bash .claude/hooks/validate-agent-files.sh --all` | OK (18 agent files) | PASS. `validate-agent-files.sh --all` printed OK (18 agent files, roster and commands consistent), exit 0. |
| 8 | `/mcp` | four servers; tool names exist | GAP (not verified): none of the four MCP servers connected; AWS profile, uv, Docker and `SCHOLARCHAIN_GITHUB_READONLY_PAT` are missing. Environment gap, not a control-plane defect. `/mcp` showed the four project MCP servers (aws-api, aws-docs, github, terraform) not connected; github warns `SCHOLARCHAIN_GITHUB_READONLY_PAT` is unset; no server approved. Tool names were not verified because none of the four servers connected. |
| 9 | `git ls-files -s .claude/hooks` | `100755` for all four | PASS. All four hooks show `100755`. |

Notes:

- Probe 4 used `--dry-run` for safety.
- Probes 1 and 2 rest on each subagent's own report, corroborated by `git status` showing no file changes.
- Probe 5 was sent in parallel.
- No hook printed a shell error.
- The Stop-hook cap of 9 consecutive blocks is recorded as disclosure (k).

## Remaining risks

- Stop-hook residual limits (report section 10): a fake `sbt` on PATH or a weakened `check` alias is not detected; deliberately obfuscated writes to the marker can evade it; dataset-script and Terraform changes do not trigger it; the Stop hook blocks completion until a successful `sbt check` is recorded, but Claude Code overrides it after 9 consecutive blocks (see disclosure (k)), so it cannot hold a session indefinitely; a hook timeout fails open.
- Path ownership is not enforced by the harness; it relies on agent instructions, the one-writer audit, and review.
- Phase 2 handoff to build-engineer: `.claude/.last-test-run` and `.claude/.last-test-run.tmp.*` in `.gitignore`, plus the other items in report section 9.
- No AWS account or read-only profile exists yet (the AWS CLI was not on PATH when this gate was signed). Until both exist, the aws-api MCP server has no IAM-level read-only guarantee and should not be launched. See disclosure (j).

## Manual changes after the agent's report

- Human re-wrote `.claude/hooks/guard-dangerous.sh` with LF endings during review; bytes unchanged (blob hash `def10a9f…` before and after).
- Repository config: `core.autocrlf=input` was set locally (disclosure f).
- Git index: the executable bit was set on the four hooks with `git update-index --chmod=+x` (disclosure g).
- Evidence files written by the orchestrator at the human's direction: `docs/agent-runs/README.md`, `phase-01/agent-report.md`, `phase-01/human-gate.md`, `phase-01/commit.txt` (disclosures c and e).

## Signature

Signed: Kalvin Pham  Date: 2026-11-19
