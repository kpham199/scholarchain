# Ownership deviations in docs/agent-runs/** (for the human's disclosure)

Recorded by the orchestrator on 2026-11-22 at the human's instruction.

## Rule in force

The human decided on 2026-11-22 NOT to ratify the section 3 reading of `docs/agents.md`. The ratified section 2 cell stands: documentation-engineer owns "docs/** except docs/agents.md, docs/agent-runs/**, docs/incidents/**". So `docs/agent-runs/**` is human-owned. The orchestrator assembles agent final reports there verbatim. documentation-engineer must not write there again.

## Phase 6: files written by documentation-engineer (deviation)

| File | What documentation-engineer did | Evidence |
|---|---|---|
| `docs/agent-runs/phase-06/human-gate.md` | Drafted the gate (session of 2026-11-21), filled in the sbt check result and the build-review verdict, and recorded the human's decision, status and ticks at the human's instruction. The human signed it and edited the Reviewer and Decision wording. Committed in bc08968 and 70a2612. | Line 3 of the file ("Drafted by Claude Code (documentation-engineer, orchestrated session)…"); working-tree sha256 prefix 70b5644b04c82c22. |
| `docs/agent-runs/phase-06/review-report.md` | Copied the code-reviewer's report verbatim, with a 6-line header naming documentation-engineer as filer. Not committed. | The body (from line 7) is byte-identical to the reviewer's returned message as extracted from the subagent transcript: `tail -n +7 … \| diff -q` printed nothing; body sha256 prefix 3f68d2351b51873b; whole-file sha256 prefix af89d5f57b5f46f8. |

`docs/agent-runs/phase-06/prerequisites.md` (commit e2a640b, refined in 1b89fda) says it was "Prepared … by the orchestrator". Its writer is not recorded beyond that line.

Every other Phase 6 evidence file (review-round1.md, review-round2.md, review-build.md, storage-signoff.md, agent-report.md, repair-01.md, repair-01-final-message.md, build-engineer-report.md, commit.txt, this file) was written by the orchestrator, verbatim from the subagent transcripts, on 2026-11-22.

## Phases 0 to 5: writer not recorded in the repository

Git does not record which agent wrote a file, and this session holds no transcript for Phases 0 to 5. The files are:

- phase-00: agent-report.md, commit.txt, human-gate.md, prompt.md
- phase-01: agent-report.md, commit.txt, human-gate.md, prompt.md
- phase-02: agent-report.md, commit.txt, human-gate.md, prompt.md, review-report.md
- phase-03: agent-report.md, commit.txt, human-gate.md, prompt.md, repair-01.md, review-report.md, test-report.md
- phase-04: agent-report.md, commit.txt, human-gate.md, prompt.md, repair-01.md, repair-02.md, review-report.md, test-report.md
- phase-05: agent-report.md, commit.txt, decisions-while-away.md, evaluation-by-stratum-raw.txt, evaluation-raw.txt, human-gate.md, labeling/ (11 files), prompt.md, repair-01.md, review-report.md, second-sample.md, test-report.md

The Phase 6 code-reviewer audit states that "Phases 0 to 5 follow the same pattern", meaning they were written under the unratified section 3 reading (documentation-engineer or the orchestrator, not the human). This was NOT verified file by file. To verify, check the earlier sessions' transcripts under `~/.claude/projects/C--Users-kalvi-scholarchain/` for Write calls to these paths.

## `sbt fmt` run by the orchestrator across several owners' files (2026-11-22)

At the human's approval ("run sbt fmt once"), the orchestrator ran `sbt fmt` once at 01:37 on 2026-11-22, after snapshotting all 17 changed or new `.scala` files. scalafmt rewrote 4 files, owned by two agents:

| File | Owner | Check |
|---|---|---|
| `modules/core/src/main/scala/Ids.scala` | domain-engineer | identical after removing all whitespace and scaladoc `*` margins (comment re-wrap) |
| `modules/core/src/main/scala/LoadManifest.scala` | domain-engineer | same (comment re-wrap) |
| `modules/core/src/main/scala/LoadManifestChecks.scala` | domain-engineer | same (comment re-wrap; one expression re-wrapped onto one line) |
| `modules/spark/src/test/scala/GraphAlgosSpec.scala` | spark-engineer | `diff -w` reports no difference, so whitespace only |

`diff -w` alone flagged the three core files because it treats moved line breaks as changes. A token comparison (all whitespace and scaladoc margin `*` removed) shows they are identical. No file outside the 17-file snapshot changed. The other 13 files (test-engineer's two adversarial specs among them) were already formatted.

## Follow-ups

- Constitutional: `docs/agents.md` section 3 still says documentation-engineer owns `docs/agent-runs/**`, and documentation-engineer's agent file follows that reading. Aligning both with the human's decision is a factory-engineer diff for human ratification.
