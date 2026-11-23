# Phase 9 human gate: runtime agentic workflow (Graph-RAG)

Reviewer: Kalvin Pham
Date prepared: 2026-11-23
Status: AWAITING HUMAN SIGNATURE

Drafted by Claude Code (the orchestrator) from the Phase 9 evidence on disk, at the human's instruction. The human signs; no agent signs this file. Paths are relative to `docs/agent-runs/phase-09/` unless they start with `modules/`, `tests/`, `.claude/` or `docs/`. A claim with no filed evidence is marked UNBACKED.

## Scope

- **Phase:** 9, the runtime collaboration-analysis workflow. It is rag-engineer's stage; test-engineer and code-reviewer supported it.
- **HEAD at drafting:** `97c5115778d95963f2b2d51be4658ffeb7e0d9ec` ("phase-08: record accepted commit hash").
- **Files in scope** (all new, untracked at drafting):
  - `modules/rag/src/main/scala/`:
    - new: `GraphAccess`, `Evidence`, `Resolver`, `Agents`, `Synthesis`, `Verification`, `Runtime`
    - kept from the interrupted runs: `Planner`, `Prompts`, `RuntimePorts`, `RuntimeSettings`
  - `modules/rag/src/test/scala/`: `CollabFixture`, `FakeLlm`, `CollabRuntimeSpec`, `CollabBenchmarkSpec`, `CollabRepairSpec`.
  - `modules/rag/src/test/resources/benchmark/collab-benchmark-v1.json`.
  - `tests/src/test/scala/ragadv/`: `CollabAdv.scala` and the seven `AdversarialCollab*Spec.scala` suites.
  - `docs/agent-runs/phase-09/`: this folder. `docs/agent-runs/phase-10/` is out of scope and was not touched.

## Interrupted runs

- **What happened:** earlier Phase 9 runs were interrupted before this session. Two rag-engineers ran at the same time after the `/clear`. The prompt as run says one orchestrator session was cleared while its rag-engineer was still working, and a second rag-engineer was stopped mid-run (`prompt-as-run.md`). This session cannot observe those runs; the account is the human's. UNBACKED beyond the four partial files below.
- **Handling:** the partial files were handled under the prompt's interruption bullet: inspect first, then keep, change or replace, and list each one. rag-engineer read them before writing anything. None was replaced or deleted (`step1-rag-engineer.md` FILES CHANGED; `deviations.md` D-5).

| Pre-existing partial file | Outcome |
|---|---|
| `Planner.scala` | **Kept, changed.** Ranking and topic-filter operations widened; repair 1 added a shared bridge-measure list. |
| `RuntimeSettings.scala` | **Kept, changed.** `defaultWindow` ties now go to the latest window (a behaviour change). |
| `Prompts.scala` | **Kept.** scalafmt only in step 1. Repair 1 added a null-reply guard and redaction. The prompt text is unchanged. |
| `RuntimePorts.scala` | **Kept.** scalafmt only. |

## Provenance: fakes and fixtures only

Every result for this phase comes from fakes and fixture data. **Nothing ran against real AWS or a real model.**
- The model is a scripted fake LLM, not a model.
- Neptune is a fixture behind the real storage `ReadOnlyGraphReader`.
- The researcher directory, semantic store, audit sink and clock are fakes.
- The benchmark runs on `CollabFixture`, a synthetic dataset: 11 researchers, 10 works, windows 2018-2019 and 2020-2021.
- **Not exercised against anything real:** Neptune, S3 Vectors, S3, the embedder, the researcher directory, the audit store, and Bedrock or any LLM.

## Evidence

- **Prompts:** `prompt.md` (filed earlier) and `prompt-as-run.md` (the prompt this session acted on; see `deviations.md` D-2).
- **Orchestrator report:** `agent-report.md`, with the standard fields and the kept/changed/replaced list, plus corrections.
- **Agent reports:**
  - rag-engineer: `step1-rag-engineer.md`, `repair1-rag-engineer.md`, `repair2-rag-engineer.md`
  - test-engineer: `step2-test-engineer.md`, `step3-test-engineer.md`
  - **All transcribed**, mechanically extracted from the session transcript and NOT byte-verified against an agent-written original (`deviations.md` D-1).
- **Test report:** `test-report.md`.
- **Review reports:** `review-report.md` (REQUEST_CHANGES), `review-report-2.md` (REQUEST_CHANGES), `review-report-3.md` (last line `APPROVE`). All transcribed (D-1).
- **Raw logs:** `logs/`, byte-verified copies of the scratchpad logs. The name mapping is in `deviations.md` D-3.
- **Deviations:** `deviations.md` D-1 to D-6.

## Review

| Round | Verdict | Findings | Repair |
|---|---|---|---|
| 1 | REQUEST_CHANGES | B1 to B3, M1 to M5, m1 to m5, n1, redaction; this round confirmed test-engineer's defects D1 to D6 | `repair1-rag-engineer.md` |
| 2 | REQUEST_CHANGES | N1 (MAJOR: the budget check measured an escaped JSON string, so every trimmed bundle abstained), N2, N3, rest of m2 | `repair2-rag-engineer.md` |
| 3 | **APPROVE** | One NIT open: a package-private seam for swapping the claim verifier in tests | — |

Sources: `review-report.md`, `review-report-2.md`, `review-report-3.md`.

## Tests

- **Gate run:** the full `sbt check` ran through `bash .claude/hooks/verify-tests-ran.sh run` and PASSED.
  - 831 s, exit 0, completed Nov 23, 2026, 5:32:25 AM.
  - Last lines: "markTestRun: formatting, compilation and all tests passed." and "verify-tests-ran: recorded a successful 'sbt check' run".
  - Source: `logs/check-3.log`.
- **Per-module totals, all 0 failed:** 64, 374, 400, 128, 65, 73, rag 179, 57, and `tests` 376. The `tests` module has 7 ignored and 1 pending, all from earlier phases.
- **Prompt injection** (the spec's Phase 9 gate): `tests/src/test/scala/ragadv/AdversarialCollabInjectionSpec.scala`, 6 tests, all passed in the gate run (`test-report.md`).
- **All Phase 9 adversarial suites:** 101 tests, 101 passed (`test-report.md`).
- **test-engineer found six defects, RAG-P9-D1 to D6.** All were fixed by rag-engineer, and each test now runs as a regression test (`step2-test-engineer.md`, `step3-test-engineer.md`, `logs/test-adv-step2-unwrapped.log`, `logs/rag-repair1-adv-info.log`).
- **Benchmark `collab-benchmark-v1`:** 18 questions, FAKE model, FAKE stores, FIXTURE data (18 `BENCHMARK` lines in `logs/check-3.log`).
  - 13 answered, with every expected fact verified.
  - 5 abstained as expected: `topic_filter_unsupported`, `identity_ambiguous`, `identity_not_found`, `global_ranking_unsupported`, `window_not_computed`.
- **No source changed after the gate run.** At drafting, `.claude/hooks/verify-tests-ran.sh check` returned 0 for the current content. UNBACKED (observed in session, not filed).

## Open items (listed as-is; not decided here)

1. **Bedrock adapter owner.** No owner in `docs/agents.md`; no adapter was written.
2. **storage-engineer:**
   - the researcher name lookup (production `ResearcherDirectory` adapter)
   - the audit store (production `AuditSink` adapter)
   - graph templates for global rankings and topic filters. Until they exist, the runtime abstains on those questions.
3. **domain-engineer:** the CONFLICTING verdict is mapped to "unsupported" in core `VerificationStatus`; the `rag.*` config keys are missing.
4. **infra-engineer:** Terraform for the audit store.
5. **Benchmark size:** 18 questions, against the spec's recommended 30.
6. **scalafmt CLI:** it isn't on PATH, so the format-on-write hook (`.claude/hooks/format-scala.sh`) does nothing. Agents formatted through sbt instead.

## Known limits

From `review-report-3.md` and `agent-report.md`:
- The Neptune response format is assumed and was never checked against a live endpoint.
- The checks for invented names only catch capitalized names. Model wording is never shown to the user either way.
- Rankings never span the whole graph.
- The prompts are untested against a real model.
- The test seam for the claim verifier is package-private (NIT).

## Recommended decision (drafted by the orchestrator; the human decides)

Recommendation: **ACCEPT WITH CONDITIONS**. Phase 9 meets its gate: code-reviewer APPROVE, a full passing `sbt check`, and passing prompt-injection tests. Every result rests on fakes, though, so the conditions below limit live use.

Recommended conditions:
1. **No live runtime use without the adapter decision.** No live LLM, Bedrock, Neptune or S3 Vectors call from the runtime until the human ratifies the adapter-owner decision (one "LLM and embedding adapters" change to `docs/agents.md`) and a real-model smoke test is filed. Until then, nothing is claimed about answer quality with a real model.
2. **No real answers until the audit store exists.** storage-engineer delivers the `ResearcherDirectory` and `AuditSink` adapters, and infra-engineer the audit-store Terraform, before the runtime serves real questions. The runtime refuses unaudited answers (`audit_failed`), so it cannot run live without a real audit sink.
3. **Phase 10 (service-engineer) keeps the runtime's behaviour:**
   - every abstention code reaches the client
   - refused answers carry no claims
   - `latencyMs = -1` means the clock failed
   - only verified, evidence-restated text is shown
4. **CONFLICTING stays mapped to "unsupported"** in core `VerificationStatus` until domain-engineer adds it. Global rankings and topic filters keep abstaining until storage-engineer adds their graph templates.
5. **The benchmark grows from 18 to the recommended 30 questions** before any Phase 16 evaluation result is reported.
6. **storage-engineer verifies the Neptune response format** against a live endpoint before deployment.
7. **The scalafmt CLI is installed on PATH, or the format hook is repaired** by factory-engineer, before Phase 10 starts.
8. **`prompt-as-run.md` is the authoritative Phase 9 prompt** (`deviations.md` D-2).

## Gate checklist

All boxes were ticked by Claude Code (the orchestrator) at the human's instruction on 2026-11-23, to be reviewed and confirmed by the human when signing. The first three restate filed evidence. The rest are acceptance decisions that take effect only with the human's signature.

- [x] code-reviewer round 3 returned APPROVE (`review-report-3.md`)
- [x] The full `sbt check` passed through the hook (`logs/check-3.log`, exit 0)
- [x] The prompt-injection tests in retrieved text pass (`AdversarialCollabInjectionSpec.scala`, `test-report.md`)
- [x] The handling of the interrupted runs and the partial files is accepted
- [x] The results are accepted as fake- and fixture-backed only
- [x] The open items above are accepted as open
- [x] The transcribed (not byte-verified) reports are accepted (`deviations.md` D-1)
- [x] The deviations D-1 to D-6 are accepted

Accepted commit: recorded in `commit.txt`.

## Signature
Name: Kalvin Pham, Date: 11/23/26
Decision: ACCEPT WITH CONDITIONS
Conditions: as listed under Recommended decision
