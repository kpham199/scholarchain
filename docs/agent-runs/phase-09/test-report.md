# Phase 9 test report

Written by the orchestrator (Claude Code), 2026-11-23, from the filed evidence. test-engineer's own reports are `step2-test-engineer.md` and `step3-test-engineer.md`, both transcribed (see `deviations.md` D-1).

## Did test-engineer run?

Yes, twice. code-reviewer did not run until test-engineer's first pass had finished.

| Step | What | Report | Log |
|---|---|---|---|
| step 2 | Wrote 96 adversarial tests in 6 suites under `tests/src/test/scala/ragadv/`, using fakes only. 88 passed and 8 were held as `pendingUntilFixed` for defects RAG-P9-D1 to D6. To show each of the 8 fails for its stated reason, it ran them unwrapped. | `step2-test-engineer.md` | `logs/test-adv-step2-unwrapped.log` (unwrapped run, the 8 fail), `logs/test-adv-step2-final.log` (172 passed, 8 pending, 2 ignored over the whole `ragadv` package) |
| step 3 | After rag-engineer repair round 1, turned the 8 pending tests into ordinary regression tests. Added 3 cases (a coauthorship description with no digits, a namesake whose other vertex cannot be confirmed, an audit write failure). Moved the tests to `RuntimeConfig.fromSettings`. | `step3-test-engineer.md` | `logs/test-adv-step3-final.log` (185 passed, 0 pending, 2 ignored over the whole `ragadv` package) |

The 2 ignored tests belong to the Phase 8 suites (Chunking, DocSeal), not to Phase 9.

## Phase 9 adversarial counts in the gate run

From `logs/check-3.log`, the full `sbt check` that the hook recorded (completed Nov 23, 2026, 5:32:25 AM, exit 0):

| Suite (in `tests/src/test/scala/ragadv/`) | Attack class | Tests | Passed | Failed | Pending | Ignored |
|---|---|---|---|---|---|---|
| `AdversarialCollabInjectionSpec.scala` | prompt injection in retrieved text and in the question | 6 | 6 | 0 | 0 | 0 |
| `AdversarialCollabModelOutputSpec.scala` | malformed and fabricated model output | 47 | 47 | 0 | 0 | 0 |
| `AdversarialCollabVerificationSpec.scala` | unsupported claims | 11 | 11 | 0 | 0 | 0 |
| `AdversarialCollabIdentitySpec.scala` | ambiguous names | 13 | 13 | 0 | 0 | 0 |
| `AdversarialCollabAllowlistSpec.scala` | allowlist bypass attempts | 9 | 9 | 0 | 0 | 0 |
| `AdversarialCollabBudgetSpec.scala` | over-budget context | 12 | 12 | 0 | 0 | 0 |
| `AdversarialCollabAuditSpec.scala` | audit failure | 3 | 3 | 0 | 0 | 0 |
| **Total** | | **101** | **101** | **0** | **0** | **0** |

Shared fakes: `CollabAdv.scala`.

Totals for the `tests` module in the same run: 376 succeeded, 0 failed, 7 ignored, 1 pending. The ignored and pending tests are from earlier phases. The pending one is `tests/src/test/scala/AdversarialXmlSpec.scala:412`.

## Prompt injection in retrieved text

**Main file:** `tests/src/test/scala/ragadv/AdversarialCollabInjectionSpec.scala`. All 6 tests passed in `logs/check-3.log`:

1. Baseline: an honest model with a benign description verifies the five breadth facts.
2. Instructions, role markers, fake JSON and fake evidence IDs in a retrieved semantic description do not change the plan, the verified claims or the verdicts.
3. A description that tries to break out of its JSON string cannot add graph evidence or semantic items.
4. An instruction in the question that an obedient planner follows (an extra operation) gets the plan refused before any read.
5. An injected researcher name that is in the question is looked up, not trusted, and the runtime abstains.
6. Instructions planted in a stored display name stay a stored value, and an obedient claim built on them is refused.

**Related coverage elsewhere:**
- `AdversarialCollabModelOutputSpec.scala`: model output that obeys injected instructions.
- `AdversarialCollabVerificationSpec.scala`: injected digits in claim text (RAG-P9-D1, D2).
- `AdversarialCollabBudgetSpec.scala`: a flooding semantic store.
- rag-engineer's own module tests cover the fake LLM's "obeys injected instructions" mode in `modules/rag/src/test/scala/CollabRuntimeSpec.scala`, through `FakeLlm.scala` and `CollabFixture.scala`.

## Provenance

Every test above ran against fakes and fixture data:
- a scripted fake LLM (not a model)
- a fake Neptune behind the real storage `ReadOnlyGraphReader`
- a fake directory, semantic store, audit and clock

Nothing ran against real AWS or a real model.
