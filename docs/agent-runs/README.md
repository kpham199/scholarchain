# Agent run evidence (docs/agent-runs/)

Each lifecycle phase has a folder `docs/agent-runs/phase-NN/` containing:

| File | Content |
|---|---|
| `prompt.md` | The exact work order given to the agent(s), verbatim. |
| `agent-report.md` | The agent's final report, verbatim, followed by any post-hoc corrections listed under "Post-commit corrections". |
| `human-gate.md` | The human decision (ACCEPTED / REJECTED / ACCEPTED WITH CHANGES), reviewer, date, manual-change disclosure, and remaining risks. |
| `commit.txt` | The accepted commit hash, or `PENDING`. |

Rules
- Record only observable facts: prompts, tool calls, commands actually run with their real output, files changed, test results, and decisions. Never claim a check that was not run.
- Hidden model reasoning (chain-of-thought) is not stored. Reports contain conclusions and evidence, not private reasoning.
- No secrets, tokens, or credentials in any evidence file.
- Any human or orchestrator edit made after the fact is disclosed in `human-gate.md`.
- Owner: documentation-engineer (after Phase 1; this file was authored by the human under the Phase 1 bootstrap exception).
