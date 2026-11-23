1. **STATUS:** COMPLETE. I did not run the full `sbt check`, as you asked; the orchestrator runs it.

2. **REQUEST:** Turn the 8 RAG-P9-D1..D6 `pendingUntilFixed` tests into regression tests, move tests/** off the positional `RuntimeConfig` constructor, and add the three new adversarial cases (no-digit coauthorship description, homonym whose other vertex can't be confirmed, audit write failure).

3. **FILES CHANGED:** all inside tests/**. Everything under `tests/src/test/scala/ragadv/` is still untracked; nothing was committed.
- Modified: C:\Users\kalvi\scholarchain\tests\src\test\scala\ragadv\AdversarialCollabVerificationSpec.scala
- Modified: C:\Users\kalvi\scholarchain\tests\src\test\scala\ragadv\AdversarialCollabModelOutputSpec.scala
- Modified: C:\Users\kalvi\scholarchain\tests\src\test\scala\ragadv\AdversarialCollabIdentitySpec.scala
- Modified: C:\Users\kalvi\scholarchain\tests\src\test\scala\ragadv\AdversarialCollabBudgetSpec.scala
- Modified: C:\Users\kalvi\scholarchain\tests\src\test\scala\ragadv\CollabAdv.scala
- Created: C:\Users\kalvi\scholarchain\tests\src\test\scala\ragadv\AdversarialCollabAuditSpec.scala
- I also briefly wrote and then deleted a stray file, `/tmp/v.scala`. It is outside the repo and no longer exists.

4. **COMMANDS RUN:**
- `sbt -batch "tests/Test/scalafmt" "tests/testOnly scholarchain.adversarial.ragadv.*"`: exit 0
- `sbt -batch "tests/Test/scalafmtCheck"`: exit 0
- Read-only grep/sed/awk/git status calls: exit 0. One of them, a grep over `modules/`, hit the 120 s timeout, moved to the background and finished with exit 0. I used the Grep tool instead.
- `rm -f /tmp/v.scala`: exit 0

5. **TESTS:** `sbt -batch "tests/Test/scalafmt" "tests/testOnly scholarchain.adversarial.ragadv.*"` **PASS**. Output tail:
```
[info] Total number of tests run: 185
[info] Suites: completed 14, aborted 0
[info] Tests: succeeded 185, failed 0, canceled 0, ignored 2, pending 0
[info] All tests passed.
[success] Total time: 30 s
```
Per suite (passed / failed / pending / ignored):

| Suite | Passed | Failed | Pending | Ignored |
|---|---|---|---|---|
| AdversarialCollabAllowlistSpec | 9 | 0 | 0 | 0 |
| AdversarialCollabAuditSpec (new) | 3 | 0 | 0 | 0 |
| AdversarialCollabBudgetSpec | 12 | 0 | 0 | 0 |
| AdversarialCollabIdentitySpec | 13 | 0 | 0 | 0 |
| AdversarialCollabInjectionSpec | 6 | 0 | 0 | 0 |
| AdversarialCollabModelOutputSpec | 47 | 0 | 0 | 0 |
| AdversarialCollabVerificationSpec | 11 | 0 | 0 | 0 |
| AdversarialRagChunkingSpec | 15 | 0 | 0 | 1 |
| AdversarialRagContextSpec | 11 | 0 | 0 | 0 |
| AdversarialRagDocSealSpec | 4 | 0 | 0 | 1 |
| AdversarialRagEvidenceCapSpec | 9 | 0 | 0 | 0 |
| AdversarialRagKeySpec | 10 | 0 | 0 | 0 |
| AdversarialRagPermissionSpec | 15 | 0 | 0 | 0 |
| AdversarialRagRetrievalSpec | 20 | 0 | 0 | 0 |

The 2 ignored tests are the phase-8 FINDINGs that were already deferred (F9 chunk IDs, and PlannedVector re-texting). `tests/Test/scalafmtCheck` passes.

**What each converted test now asserts.** Each is retitled "Regression RAG-P9-Dn: …", and its comment describes the old defect and the fix. I read the fixed production code for each:
- **D1 ×3** (`AdversarialCollabVerificationSpec`):
  - Arabic-Indic and fullwidth "999" in the text of an otherwise matching claim: the verdict is exactly `PARTIALLY_SUPPORTED` (previously only "not Verified"), and the reason contains "numbers not in the evidence: 999". This confirms the Unicode digits are parsed as 999, as the `\p{Nd}` and `asciiDigits` code in Verification.scala does.
  - A semantic claim quoting fullwidth digits: `UNSUPPORTED`, the reason contains "may not state numbers", and the fullwidth digits do not appear in the answer text.
- **D2** (`AdversarialCollabModelOutputSpec`): an invented-name claim (Mallory Mole) gives an answered response.
  - The verdict is exactly `PARTIALLY_SUPPORTED`, with a reason mentioning names not in the evidence.
  - "Mallory" appears nowhere in `a.text`, in any core claim text, or in `core.answerText`.
- **D3** (`AdversarialCollabIdentitySpec`): a NaN confidence makes the runtime abstain with exactly `identity_ambiguous`, and the detail contains "not a finite number".
  - No identities, no claims, no synthesis call, and 1 audit record.
- **D4** (`AdversarialCollabIdentitySpec`): when the directory maps "Alice Archer" to Jon's ID, the runtime abstains with exactly `identity_not_found`, and the detail contains "is named 'Jon Jung' in the graph".
  - Jon is not among the identities, there is no synthesis call, and 1 audit record.
- **D5** (`AdversarialCollabModelOutputSpec`): a port returning null makes the runtime abstain without throwing.
  - No claims, and the text says "No claim is presented as fact."
  - The abstention codes are in {`plan_invalid`, `internal_error`}. Today it is `plan_invalid`.
  - An LLM call record contains "returned null".
  - Exactly 1 audit record. Its requestId, status (`abstained`), abstention codes and answerSha256 match the answer.
- **D6** (`AdversarialCollabBudgetSpec`): `estimateTokens(promptJson)` is within `contextTokenBudget`. In addition, facts were dropped and a `context_budget` gap is recorded.

**RuntimeConfig migration.** `CollabAdv.env` and the D5 test now use `RuntimeConfig.fromSettings(models, limits, graphRun, s.neptune, codeVersion)`, so the row limit is still taken from the same `NeptuneSettings` as the reader. No positional `RuntimeConfig(` call remains in tests/**.

**New tests.** I checked each against CollabRepairSpec first; they cover failure modes that file does not.
- **Coauthorship text without digits** (Verification spec): the description says "Alice Archer coauthored with Jon Jung". The model repeats it four ways:
  - as a semantic excerpt: it may verify, but only with semantic support, never graph IDs;
  - as a `coauthor` claim citing only the description: `UNSUPPORTED`;
  - as an `identity` claim whose structured value really does match Alice's display_name fact: `PARTIALLY_SUPPORTED`, because "Jon Jung" is an unknown name;
  - as an alice+jon pair claim: `UNSUPPORTED`.

  "Jon Jung" and "coauthored with" never appear in the presented part of the answer. Where the sentence appears in the descriptive-context section, it is marked "untrusted text". In the core form, only the semantic claim carries it, its text says "not a verified graph fact", and it cites no graph evidence. The other three claims are never core `Supported`.
- **Homonym that can't be confirmed** (Identity spec): for Wei Zhang, weiH's vertex read (a) returns a fatal failure, (b) throws, or (c) is from a stale run. In every case the runtime abstains with exactly `identity_ambiguous`, "could not be confirmed".
  - Both weiW and weiH are listed as candidates, and weiW's vertex was actually read.
  - No identities, no claims, no synthesis call, and 1 audit record.
  - To support this, `AdvNeptune` gained two test-only options in CollabAdv.scala: `failReads` and `throwReads`.
- **Audit write failure** (new AdversarialCollabAuditSpec, 3 tests): fake audit sinks that return a fatal failure, a retryable failure, throw, return `null`, or return `Left(null)`.
  - A baseline shows that with a working audit store, the same questions produce claims.
  - Both an answered response with verified claims and an abstention carrying refused claims become `Refused` with `audit_failed` as the last abstention code.
  - In both, claims, verified claims and the bundle are empty; the text shows no findings and says "no unaudited answer is released"; the audit record's status is Refused; `toCore` succeeds with no claims and no "Verified findings".

6. **PROVENANCE:** All inputs are the CollabAdv fakes (the fixture people alice, jon, weiW and weiH, window W, `graphRun`, `codeVersion` "0123abc", and `RagAdv.inputProvenance`), plus ScriptedLlm replies defined in each test and the fake audit sinks in AdversarialCollabAuditSpec. Nothing calls the network, AWS or a model, and no test depends on the wall clock (it uses `FakeClock`). The production code I read: Verification.scala, Resolver.scala, Runtime.scala (`toCore`, `RuntimeConfig.fromSettings`, `compose`, `finish`), Prompts.scala (`BoundedLlm`), Evidence.scala (`fit`), GraphAccess.scala, and modules/rag/src/test/scala/CollabRepairSpec.scala.

7. **DEFECTS FOUND:** None. All 8 former DEFECT tests and all new adversarial tests pass against the current modules/rag code, so no new `pendingUntilFixed` was added.

8. **ROUTED OUT / BLOCKED-ON:** None.

9. **RISKS AND FOLLOW-UPS:**
- `tests/src/test/scala/AdversarialXmlSpec.scala:412` still has a `pendingUntilFixed` from an earlier phase. It is outside this task and I did not touch it.
- Nothing I added constructs `RuntimeConfig` positionally, so rag-engineer can make that constructor private. Doing so will break only callers outside tests/**.
- The verifier only flags capitalized names. A lowercase invented name in a claim's text would not downgrade the claim. That matches the documented rule 5, and the text is never presented because answers are restated from evidence, so I did not record it as a defect. Tightening it is a design choice for rag-engineer and the human.
- These files only become part of the repository's `sbt check` once someone commits them.
