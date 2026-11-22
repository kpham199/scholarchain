# Human decisions, 2026-11-22 (pre-Phase-7 repair)

Recorded verbatim by the orchestrator. The human's words follow, unedited.

---

Decisions (set 1):
1. Do NOT ratify section 3. Keep the ratified section 2: docs/agent-runs/** is human-owned; the orchestrator assembles agent final reports there verbatim. documentation-engineer must not write there again. Record the deviation for the file it already wrote (hash-verified identical) and for Phases 0 to 5 so I can disclose it.
2. File the missing Phase 6 evidence (round-1 and round-2 reviews, storage-engineer sign-off, build review, spark-engineer repair report) by verbatim extraction yourself, and write commit.txt with the real hashes. Do not rewrite or summarize them.
3. Proceed to Step 3 with the contract work. spark-engineer should also fix F-C, F-D (if cheap), F-E, F-F, F-H, F-I. Defer F-G and F-J and record them as known limitations. Do not rerun the F-B rerun yet.
4. Then Step 4 as planned. Do not commit. In the final report, list which claims in the Phase 6 gate are not backed by filed evidence so I can amend it.

Decisions (set 2):
1. Approved: run sbt fmt once. Afterwards confirm with git diff -w that only whitespace changed, and record that fmt touched files owned by several agents.
2. Then run sbt Test/compile once (after confirming no sbt or java process is running). Route any compile errors to the owning agent, one owner at a time, then recompile.
3. domain-engineer fixes D1, D2, D3, D4, D5, D6, D8, D9 and enables the ignored tests for them. D7 is deferred and recorded as a known limitation.
4. spark-engineer removes the unused match.* keys from spark-values.PROVISIONAL.json.
5. Record, don't implement: loads into dev or AWS must refuse runs built from uncommitted code. This becomes a Phase 7 loader precondition.
6. The docs/agents.md section 3 alignment is deferred; log it as an open constitutional item to do before the documentation phase.
7. After everything compiles, run the single sbt check via bash .claude/hooks/verify-tests-ran.sh run, then code-reviewer on the Step 3 diff, saved verbatim as review-report-contract.md. Do not commit. Stop and wait for me.

---

## Standing records derived from these decisions (orchestrator)

- Known limitations (deferred, not implemented): F-G (checkpoint unpersist and cleanup at scale), F-J (LPA tie-breaking assumes integer weights), D7 (an empty table may carry a non-zero fingerprint; the contract says it should be 0).
- Phase 7 loader precondition: loads into dev or AWS must refuse runs whose recorded code version is uncommitted (`-dirty`).
- Open constitutional item, before the documentation phase (Phase 17): align `docs/agents.md` section 3 and documentation-engineer's agent file with the ratified section 2 reading (`docs/agent-runs/**` is human-owned). Owner: factory-engineer drafts, human ratifies.
- Order note: the D-fixes and the `match.*` removal are done before the single `sbt fmt`, so fmt runs once over the final hand-written code.
