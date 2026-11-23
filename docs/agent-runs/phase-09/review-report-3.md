**1. STATUS:** COMPLETE

**2. REQUEST:** Third review. I checked the N1, N2, N3 and m2-remainder repairs against the current `C:\Users\kalvi\scholarchain\modules\rag\src\main\scala\Evidence.scala` and `Runtime.scala`, and against `C:\Users\kalvi\scholarchain\modules\rag\src\test\scala\CollabFixture.scala` and `CollabRepairSpec.scala`. I also checked that these edits did not undo the earlier fixes.

**3. VERDICT:** APPROVE-RECOMMENDED. All four repairs are in the files as claimed, and no earlier fix regressed. One NIT remains about the test seam. The human decides.

**4. FINDINGS**

- **N1 — budget check measured the wrong string: FIXED.**
  - `Evidence.scala:306` adds `estimateTextTokens(text) = (text.length + 3) / 4`. `estimateTokens` now delegates to it on `ujson.write` (line 312), so `fit` and the hard check use the same chars/4 rule.
  - `Runtime.scala:620` now measures the exact string sent.
  - The arithmetic holds. The sent string is the overhead object minus its empty `{}` plus the bundle JSON. So ceil(overhead/4) + ceil(bundle/4) ≥ ceil(sent/4), which means a bundle that `fit` accepted cannot fail the hard check at line 638.
  - The tests are no longer vacuous:
    - `CollabRepairSpec.scala:402-434` requires `Answered`, `context_budget` gaps, one synthesis request, the sent input within budget, at least one verified claim and at least one dropped fact for every budget in the sweep, plus one case within 5% of the budget.
    - `CollabRepairSpec.scala:386-398` now requires at least one `Answered`.
    - `CollabRepairSpec.scala:436-440` pins the measure itself.
- **N2 — synthesis call missing from internal-error audits: FIXED.** `Runtime.scala:656-658` puts the synthesis call into the trace right after synthesis. `CollabRepairSpec.scala:443-456` makes the verifier throw and asserts an `internal_error` abstention with no claims, both calls in the answer, and both calls in the single audit record.
- **N3 — verifier version: FIXED.** `Runtime.scala:221` is now `claim-verifier-v2`, and it is recorded in provenance at line 728. `CollabRepairSpec.scala:459-465` checks both the answer and the audit record. No test pins the old value.
- **m2 remainder — row limit could still be passed by hand: FIXED.**
  - `Runtime.scala:125` makes the constructor private. In Scala 3 that also makes the generated `apply` and `copy` private.
  - `fromSettings` (`Runtime.scala:141-148`) is the only way to build a config, and it takes the limit from `NeptuneSettings`.
  - `CollabRepairSpec.scala:608-612` checks with `assertTypeError` that `apply`, `new` and `copy` do not compile.
  - Every caller uses `fromSettings`: `CollabFixture.scala:459`, `AdversarialCollabAuditSpec.scala:46`, `AdversarialCollabModelOutputSpec.scala:336` and `CollabAdv.scala:551`.
- **NIT — the verifier test seam is acceptable. Owner: rag-engineer, no action required.**
  - `Runtime.scala:210-217`: the primary constructor taking a `verify` function is `private[rag]`. The public secondary constructor always passes `ClaimVerifier.verify`.
  - Code outside `scholarchain.rag` cannot substitute the verifier. `tests/**` and services use the public constructor.
  - Remaining risk: a file that declares `package scholarchain.rag` in another module could reach the seam. That would be deliberate circumvention, and review would catch it. Moving the seam behind a test-only factory is optional.
- **Earlier fixes: no regressions from these edits.** The only production lines touched are `Evidence.scala:305-312` and, in `Runtime.scala`, the config (117-148), the constructor and version (210-221), the budget measure (620) and the trace (658). The verification call at `Runtime.scala:672` still goes through `verify`, which outside tests is always `ClaimVerifier.verify`. The B1–B3, M1, M3–M5, m1, m3–m5, n1 and redaction fixes are in code these edits did not touch.

**5. UNVERIFIED**
- Whether the full gate passes. Command: `sbt check`, which you said you are running now.
- The reported counts (rag 179/179; `ragadv` 185 passed, 2 ignored). Command: `sbt "rag/test" "tests/testOnly scholarchain.adversarial.ragadv.*"`.
- That the N1 sweep fails when the old measure is restored. I accept it only because the sweep reaches budgets within 5% of the sent size. Check: temporarily revert line 620 to `estimateTokens(synthesizer.data(...))` and run `sbt "rag/testOnly scholarchain.rag.CollabRepairSpec"`.

**6. OWNERSHIP AUDIT**

| Path | Writer (per coordinator) | Owner (`docs/agents.md`) | OK? |
|---|---|---|---|
| `modules/rag/src/main/scala/{Evidence,Runtime}.scala` | rag-engineer | rag-engineer | Yes |
| `modules/rag/src/test/scala/{CollabFixture,CollabRepairSpec}.scala` | rag-engineer | rag-engineer (module tests, section 3) | Yes |

I can't run git, so I can't confirm that no other paths changed. The orchestrator should check `git status`.

**7. ROUTED OUT / BLOCKED-ON:** None. Acceptance still depends on the `sbt check` you are running.

APPROVE
