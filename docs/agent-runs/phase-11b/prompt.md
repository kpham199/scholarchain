# Phase 11b prompt (verbatim)

The human's Phase 11b prompt, pasted into the orchestrator session on 2026-11-25. Filed by the orchestrator at the start of the phase. Only the paste wrapper added by the session was removed. Nothing below the rule was edited. Baseline: HEAD `959f7d6`, clean working tree.

---

Phase 11b: repair of the deferred Phase 11 findings. Start from docs/agent-runs/phase-11/human-gate.md and the filed Phase 11 reports (finding IDs below refer to them). Follow CLAUDE.md and docs/agents.md. No live AWS, no model calls, no terraform. One sbt at a time. Do not touch .claude/ or .last-test-run. Do not commit or push. The orchestrator files transcribed reports in docs/agent-runs/phase-11b/. Do not sign the gate or tick any box.

Repair, in this order, by owner:
1) entity-resolution-engineer: ER-1 (transitive over-merge in Resolve.scala), ER-2 (accepted decisions and ORCID IDs after a component split), ER-3 (evaluation must score output clusters, not only pair decisions).
2) spark-engineer: SP-1 (unresolved slots inflating teamSize, c_r and edges; add a counter that flags them).
3) storage-engineer then rag-engineer: C-F1 and C-F2 (stale coauthor edges and per-window metrics from earlier graph runs must not be accepted as VERIFIED evidence).
4) build-engineer: the human approves exactly one change to build.sbt: add entityResolution and sparkAnalytics to tests.dependsOn, the same way services was added, nothing else.
5) test-engineer: add the blocked adversarial tests (known-graph, over-merge, unresolved endpoints, categories 6, 8 and 9 of the Phase 11 work order), shown failing before each fix.

Rules: do not change a frozen ID formula or contract; if a fix needs one, stop and report. Do not overwrite or delete the earlier ER evaluation (the 217 labeled pairs); re-run the evaluation as a new result alongside it and report both, including any metric that gets worse. Time-box: at most two repair rounds, then record what is left as open findings. Then one full check through bash .claude/hooks/verify-tests-ran.sh run, then code-reviewer re-read, then an UNSIGNED orchestrator-drafted gate.
