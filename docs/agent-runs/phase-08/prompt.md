# Phase 8 prompt (verbatim)

The human's Phase 8 prompt (rag-engineer half), as pasted into the orchestrator session on 2026-11-22. Filed by the orchestrator on 2026-11-22 at the human's instruction, extracted from the session transcript. Nothing below the rule was edited.

---

Phase 8, rag-engineer half only. Proceed only if Prompt A's condition held and its steps completed. Record in docs/agent-runs/phase-08/deviations.md that this ran in the same orchestrator session as Phase 7 and why. Route everything through the owning agent, one at a time. Do not commit. Do not touch modules/storage or Phase 7 files. Save agent reports verbatim under docs/agent-runs/phase-08/ yourself; documentation-engineer does not write there. Never run live AWS or Bedrock calls. Report only commands you actually ran.

Use the rag-engineer agent (modules/rag/** and its tests only) to:
- Define deterministic rendering templates for researcher profiles, community profiles, collaboration paths, and representative-paper summaries, generated only from computed Spark data and source records (no invented metrics).
- Define chunking policies for permitted abstracts or longer text.
- Define embedding model versioning and the vector metadata schema, consistent with the Phase 7 S3 Vectors adapter and the five indexes: researcher-profile-v1, collaboration-community-v1, paper-abstract-v1, collaboration-path-v1, topic-institution-summary-v1.
- Define a compact semantic-context format for the later synthesis agent, keeping deterministic graph facts separate from semantic description.
- Write retrieval smoke tests against the Phase 7 fakes. If a test needs embeddings, use a clearly labelled deterministic fake embedder; state in the report that these tests verify plumbing and filtering, not semantic quality, and that a real-embedding smoke test is still needed.
- If you need a dependency, report BLOCKED-ON build-engineer.

Then: sbt Test/compile once (route compile errors to owners), test-engineer for adversarial tests with no production edits, sbt check once through bash .claude/hooks/verify-tests-ran.sh run, and code-reviewer (read-only) on the Phase 8 diff, saved verbatim. Stop. Final report: status per step, files by owner, real commands and results, and under MANUAL ACTION REQUIRED everything for the storage half that needs AWS and was not run.
