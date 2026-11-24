# Phase 11 prompt (verbatim)

The human's Phase 11 prompt (scope block plus spec work order), as pasted into the orchestrator session on 2026-11-24 (10:11 UTC). Filed by the orchestrator on 2026-11-24 at the human's instruction, extracted mechanically from the session transcript after the phase was committed. Only the paste wrapper added by the session was removed. Nothing below the rule was edited. The later Stage B and round-2 instructions were separate messages and are quoted in `human-gate.md`.

---

# PHASE 11: adversarial testing and full repository review — SCOPE BLOCK

Start from: CLAUDE.md, docs/agents.md, and the most recent human gates (docs/agent-runs/phase-09/human-gate.md and docs/agent-runs/phase-10/human-gate.md). The spec work order is below the line "SPEC WORK ORDER".

Hard limits:
- No live AWS. Do not run any aws command, terraform plan/apply/destroy, or call Bedrock or any model. The spec's "bounded AWS integration tests under the approved profile" are OUT OF SCOPE for this phase: there is no approved profile. Test Neptune timeout, DynamoDB conditional-write conflict, S3 Vectors throttling and transient failure, and similar cases as fault injection at the ports with the existing fakes, and label every such result "fake-backed, UNVERIFIED against the real service".
- test-engineer writes tests only (tests/**). Do not modify production code. Leave any production defect exposed by a failing test, and report it to the owner.
- code-reviewer is read-only.
- One sbt at a time. A full sbt check takes 16-50 minutes, so run targeted tests while working and ONE full check at the end of each stage.
- Do not touch .claude/ or .last-test-run. Do not commit or push. Do not write to docs/agent-runs/ (the orchestrator files transcribed reports there, the human writes and signs the gate).
- Format through sbt (the scalafmt CLI is not on PATH).

Before writing any test:
- Take inventory of the existing tests. Phases 9 and 10 already added adversarial tests (prompt injection, malformed model output, unsupported claims, API auth, malformed bodies, timeouts, idempotency, redaction). For each required category below, map it to the existing tests, and add tests ONLY for gaps or for weak tests that would pass even if the behavior were broken. Deliver a coverage-by-requirement matrix: category, existing tests, tests added, residual risk.

Stages:
STAGE A (this prompt): test-engineer adds the adversarial tests, then code-reviewer reviews the complete repository as it stands on main at the start of this phase. Then STOP. Do not start any repair. Group findings by owning agent, with severity, file and line, concrete failing input, impact, and which findings you recommend repairing first, and report to the human. The human decides what to repair, because each repair needs a full sbt check.
STAGE B (only when the human says so): the repair loop in the spec, limited to the findings the human approved.

Honesty rules:
- The reviewer verifies every finding against the actual files before reporting it, and must state which parts of the repository it did NOT review or only skimmed. Do not claim complete coverage that was not achieved.
- Report exact test counts and failures. Do not loosen or delete a test to make it pass.
- Phase 12's Terraform and scripts are in a separate branch (phase-12-infra). Review them only if they are already on main. Otherwise say they were out of scope.
- Final report with the standard fields. Do not sign the human gate.

---- SPEC WORK ORDER (verbatim from the spec) ----

Phase 11: adversarial testing and full repository review

Purpose: Attack the implementation before the cloud bill and grading process do it for you.

Why: Implementation agents optimize for satisfying their work orders. An independent test agent and a read-only reviewer are needed to search for assumptions, missing edge cases, ownership violations, security failures, and untested behavior.

TESTING WORK ORDER:
Use the test-engineer agent on the complete ScholarChain repository produced through Phase 10.
Add adversarial tests without modifying production code.
Required categories:
- Malformed and truncated DBLP XML.
- Unicode normalization and confusable characters.
- Duplicate and conflicting DOI records.
- Common author names and reordered author lists.
- Very large blocking groups.
- Coauthor edges with unresolved or conflicting researcher endpoints.
- Empty and disconnected graphs.
- Distinct-degree, component, shortest-path, bridge, and k-core known-graph cases.
- Large-team pair expansion and common-name researcher-resolution cases.
- Missing topic, institution, abstract, or researcher-profile metadata.
- Duplicate vector keys and stale model versions.
- Prompt injection in title, abstract, and full-text chunks.
- LLM malformed JSON and fabricated identifiers.
- Unsupported answer claims.
- Neptune timeout.
- DynamoDB conditional-write conflict.
- S3 Vectors throttling or transient failure.
- Replayed workflow and idempotency.
- API authentication, authorization, malformed bodies, and timeouts.
- Logging redaction.
- Configuration omissions.
Run all tests that do not require live AWS. Run bounded AWS integration tests only under the approved profile.
Leave any production defect exposed by a failing test. Report it to the owning agent instead of changing production code.
Report exact test counts, failures, coverage by requirement, and residual risks.

REVIEW WORK ORDER:
Use the code-reviewer agent to perform an adversarial read-only review of the complete repository and the full current diff.
Review in this order:
1. Correctness and data loss.
2. Contract and schema drift.
3. Artifact ownership violations.
4. Security, secrets, IAM assumptions, and injection risks.
5. Hadoop and Spark distribution mistakes.
6. Entity-resolution over-merging and unreported uncertainty.
7. Storage idempotency and provenance.
8. RAG grounding and unsupported claims.
9. API behavior and failure handling.
10. Tests that would pass even if the behavior were broken.
11. Documentation claims not supported by implementation.
12. Cost and cleanup risks.
Verify every candidate finding against the actual files before reporting it.
For each finding provide severity, file and line, concrete failure input, expected impact, and owning agent.
Return APPROVE or REQUEST_CHANGES. Do not edit any file.

REPAIR LOOP (Stage B only):
1. Orchestrator groups findings by owner.
2. Each owning agent receives only its findings plus necessary context.
3. Agent fixes its owned artifacts and runs its gate.
4. Test engineer reruns relevant adversarial tests.
5. Code reviewer rereads the complete diff.
6. Repeat until APPROVE or human escalation.

GATE:
- No critical or major verified finding remains.
- Every production behavior has a relevant test.
- All tests pass under their declared profiles.
- No reviewer wrote production code.
- Repair records identify owners and rerun evidence.
