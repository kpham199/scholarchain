# Phase 8 human decisions, 2026-11-22 (repair round)

Recorded verbatim by the orchestrator from the human's message in the session.

- F2: give the rag documents their own key namespace so they cannot overwrite Phase 7's summary vectors; record the one-writer-per-index unification as deferred.
- D-2 and D-3: rag-engineer writes its own test doubles. Do not change build.sbt or any storage test fake. Then run test-engineer for the adversarial tests (no production edits).
- Text permission: embed text only where the dataset manifest's license fields record that reuse is permitted; keep paper-abstract-v1 limited to that and mark it limited if the manifest does not allow more. Do not invent license terms.
- Route F1, F3, F4, F5, F6, F7, F8 to rag-engineer. F1: cap the profile evidence and keep the full evidence in ordinary S3 with a reference. Defer the nits and record them.
- F13: deferred; do not change docs/agents.md.
- Also file check-after-fb.log verbatim into docs/agent-runs/phase-08/logs/.
- Then: sbt Test/compile once, sbt check once through the hook (after confirming no sbt or java process is running), code-reviewer rerun saved verbatim. Do not commit. Stop and wait for me.

## Deferred by these decisions

- One writer per S3 Vectors index (unifying the rag and Phase 7 vector schemas): deferred (F2).
- Nits F9, F10, F11, F12 from `review-report.md`: deferred.
- F13 (ownership drift on `docs/agent-runs/**` in `docs/agents.md` §3): deferred; `docs/agents.md` unchanged.

## Follow-up decision (same day)

The orchestrator pointed out that `tests` does not depend on `rag` (`build.sbt:112-117`), so test-engineer's adversarial tests in `tests/**` could not compile against rag without a build change. The human chose the option labelled: "Allow 1 build.sbt line (Recommended)". The option read: "build-engineer adds `rag` to `tests.dependsOn(...)` only (no storage test->test change). Then test-engineer writes adversarial rag tests in tests/**. One sbt-visible build change, reviewed by code-reviewer."

## Orchestrator notes

- `logs/check-after-fb.log` was copied from the session scratchpad and verified with `cmp` (OK). It is the full `sbt check` run through the hook after the Phase 7 F-B rerun: exit 0, 818 s, including the 36 rag tests.

## Human decisions for the Phase 8 fix batch (2026-11-22), recorded verbatim

- Fix the High finding (Scala 3 Mirror bypass of PermissionBasis); rag-engineer chooses a construction that generates no Mirror.
- Fix the Medium findings: recompute the chunk ID in retrieval (F7 coverage), dedupe duplicate hits, reject NaN distances.
- Permission policy: a quote does not count if its field also contains revocation or prohibition language (fail closed).
- Design confirmation: permission quotes come only from the committed dataset manifest through the config loader, never from user input or retrieved text. Record this as an explicit assumption.
- Low findings: fix only those rag-engineer calls trivial; defer the rest as recorded limitations.
- Also include any findings from the code-reviewer re-review that are critical or major.
- Mark repair1-rag-engineer.md, repair2-build-engineer.md and step2-test-engineer.md in deviations.md as transcribed from agent messages, not byte-verified.
- Then re-enable the matching ignored tests, run sbt Test/compile once, sbt check once through the hook, and code-reviewer once more, saved verbatim. Do not commit. Stop and wait for me.

### Explicit assumption (recorded at the human's instruction)

A-1. Permission quotes (the `license_*` field values that `TextPolicy` checks) come only from the committed dataset manifest, `datasets/dataset-manifest.yaml`, through the config loader. They never come from user input or retrieved text. The current rag code takes a caller-supplied `LicenseManifest` (`repair1-rag-engineer.md` §6; `step2-test-engineer.md`, Risks). The guarantee therefore rests on the caller honouring A-1 until the manifest reaches rag through the config loader. The loader is in `modules/core`, owned by domain-engineer.
