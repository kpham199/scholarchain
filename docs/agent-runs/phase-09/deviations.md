# Phase 9 deviations

Recorded by the orchestrator (Claude Code), 2026-11-23.

## D-1. Agent reports were transcribed from the session transcript, not copied from agent-written files

- **What:** none of the Phase 9 agents wrote a report file. Each report reached the orchestrator only as a returned message (a "subagent hand-back" in the session transcript). These files were produced from those messages:

  | File | Agent | Transcript time (UTC) |
  |---|---|---|
  | `step1-rag-engineer.md` | rag-engineer | 2026-11-23T08:36:12Z |
  | `step2-test-engineer.md` | test-engineer | 2026-11-23T10:19:27Z |
  | `review-report.md` | code-reviewer | 2026-11-23T10:23:43Z |
  | `repair1-rag-engineer.md` | rag-engineer | 2026-11-23T10:49:24Z |
  | `step3-test-engineer.md` | test-engineer | 2026-11-23T10:58:15Z |
  | `review-report-2.md` | code-reviewer | 2026-11-23T11:00:16Z |
  | `repair2-rag-engineer.md` | rag-engineer | 2026-11-23T11:17:41Z |
  | `review-report-3.md` | code-reviewer | 2026-11-23T11:18:43Z |
  | `agent-report.md` (the body between the rules) | orchestrator | 2026-11-23T11:33:06Z |

- **How:** at the human's instruction, after the fact, on 2026-11-23. Unlike Phase 8 D-4, nothing was retyped. A script read the session transcript (`~/.claude/projects/.../4631e084-8256-427c-931f-ff0ef6b66e2b.jsonl`) and took the text between the harness frame ("The report follows:") and the closing tag. It removed the two-space indent the harness adds to every line, and wrote the result to the scratchpad. The orchestrator copied each file into this folder and checked the copy with `cmp`.
- **What this proves:** only that each file here equals the mechanical extract. No agent wrote these files, so there is no agent-written original to compare against. They are NOT byte-verified against an agent original. code-reviewer has no write tools, so its reports can never have one.
- **What is byte-verified (`cp` then `cmp`):** the files in `logs/`. These are raw command output that the agents' or the orchestrator's commands wrote to the session scratchpad. D-3 has the name mapping.

## D-2. The filed `prompt.md` is not the prompt this session ran

- **What:** `prompt.md` was filed before this session (01:25 local) by an earlier orchestrator session, and it says it is "the complete second paste". The prompt the human pasted into this session at 07:38:36Z differs from it in three places:
  1. An extra scope bullet on the interrupted earlier runs, which says to inspect and then keep, change or replace the partial files.
  2. An extra scope bullet saying not to write to `docs/agent-runs/` and not to touch `phase-10`.
  3. A "Required evidence" line that also asks which partial files were kept, changed or replaced.
- **Action:** the prompt as run is filed verbatim as `prompt-as-run.md` (extracted from the transcript; the body was checked with `cmp` against the extract). `prompt.md` was left as it was.

## D-3. Log files renamed when filed

| `logs/` | Scratchpad source | What it is |
|---|---|---|
| `rag-step1-check-timeout.log` | `sbt-check.log` | rag-engineer step 1, `timeout 598 sbt check`, killed (EXIT 124) before the end; incomplete |
| `check.log` | `sbt-check-run.log` | first full `sbt check` via `verify-tests-ran.sh run`, before review; passed at 3:36:24 AM, marker recorded |
| `test-adv-step2-unwrapped.log` | `run2.log` | test-engineer step 2, the 8 defect tests unwrapped; fails as intended |
| `test-adv-step2-final.log` | `run3.log` | test-engineer step 2 final `ragadv` run: 172 passed, 8 pending, 2 ignored |
| `rag-repair1-test.log` | `ragtest.log` | rag-engineer repair 1, `rag/test`: 175 passed |
| `rag-repair1-adv-info.log` | `adv.log` | rag-engineer repair 1, informational `ragadv` run. The defect tests fail only with "pendingUntilFixed did not throw", meaning the defects were fixed. |
| `test-adv-step3-final.log` | `run1.log` | test-engineer step 3 final `ragadv` run: 185 passed, 0 pending, 2 ignored |
| `check-2.log` | `sbt-check-run2.log` | second full `sbt check`. The orchestrator stopped the task, but sbt ran on and passed (5:13:10 AM). The hook wrote no marker because sources changed during the run. Not the gate run. |
| `check-3.log` | `sbt-check-run3.log` | **gate run**: full `sbt check` via `verify-tests-ran.sh run`, exit 0, completed 5:32:25 AM, marker recorded |

No log was filed for rag-engineer repair round 2. Its commands printed to the tool output only. The rag module test counts are in `check-3.log` (rag 179 passed).

**Line endings:** some scratchpad logs use CRLF. Git may normalize them at staging, so committed blobs can differ from the `cmp`-checked copies in line endings only (as in Phase 8).

## D-4. The orchestrator wrote into `docs/agent-runs/phase-09/` after the prompt said not to

- **What:** the prompt as run (`prompt-as-run.md`) says "Do not write to docs/agent-runs/". After the phase work, the human explicitly told the orchestrator to file the evidence and write `human-gate.md` here for the human to sign. All files in this folder except `prompt.md` were written under that later instruction.
- **Ownership note:** `docs/agents.md` §3 (pending ratification) reads `docs/agent-runs/**` as documentation-engineer's. This is the same F13 drift that was deferred in Phase 8. `docs/agent-runs/phase-10/` was not touched.

## D-5. Interrupted earlier runs

- **What:** before this session, earlier Phase 9 runs were interrupted. The prompt as run puts it as "one orchestrator session was cleared while its rag-engineer was still working, and a second rag-engineer was stopped mid-run". The human describes it as two rag-engineers running at once after the `/clear`. Neither run is observable from this session; the account is the human's.
- **Observed at session start (07:39Z):** four untracked partial files in `modules/rag/src/main/scala/`, modified 01:32:12 to 01:33:37 local: `Planner.scala`, `Prompts.scala`, `RuntimePorts.scala`, `RuntimeSettings.scala`. No other partial file was found.
- **Handling:** the prompt's interruption bullet applied. rag-engineer read the files first, and none was replaced or deleted (`step1-rag-engineer.md`, FILES CHANGED):
  - `Planner.scala`: kept, changed (ranking and topic-filter operations; later a shared bridge-measure list, `repair1-rag-engineer.md`).
  - `RuntimeSettings.scala`: kept, changed (`defaultWindow` ties now go to the latest window, a behaviour change).
  - `Prompts.scala`: kept. Only scalafmt in step 1. Repair 1 added a null-reply guard and redaction. The prompt text is unchanged, so the prompt version hashes still hold.
  - `RuntimePorts.scala`: kept, scalafmt only.

## D-6. The rag-engineer step 1 report is BLOCKED-ON, and its gate check was run by the orchestrator

- **What:** rag-engineer could not record `sbt check` for the Stop hook, because agent Bash calls over 180 s are moved to the background and the hook's `record` mode never sees their output. It returned BLOCKED-ON (`step1-rag-engineer.md`).
- **Action:** at the human's instruction ("run it for me"), the orchestrator ran `bash .claude/hooks/verify-tests-ran.sh run`, the script's documented human path. The hook wrote the marker only after its own success checks (`logs/check.log`, `logs/check-3.log`).
