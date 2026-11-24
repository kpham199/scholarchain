# Phase 11 Stage B round 2 code-reviewer re-review of R-1 (REQUEST_CHANGES)

code-reviewer (round 2), delivered 2026-11-24T15:19:05.397Z (UTC). Transcribed: extracted mechanically from the agent's last SubagentHandback call in the Phase 11 session transcript, and reproduced exactly between the rules below. Not byte-verified against an agent-written original; the agent wrote no file. SHA-256 of the body (UTF-8, between the rules, excluding the newline after each rule): `d162ad09c718b7ff65f6df7866969b167b7d01137c582f5f782c439af1a85e83`.

---
## Phase 11 Stage B round 2: re-review of the R-1 repair (read-only)

1. **STATUS:** COMPLETE

2. **REQUEST:** Read-only re-review of the R-1 repair only: `modules/rag/src/main/scala/Verification.scala` (ClaimVerifier: `semantic`, `cues`, `sentences`, `wholeSentence`) and the tests that go with it (SemanticCueSpec, SemanticCueUnitSpec, the one changed Phase11OutputIntegritySpec test, and p11adv/AdversarialP11SentenceBypassSpec).

3. **VERDICT:** CHANGES-REQUIRED. This is a recommendation; the human decides.
   - **What holds:** the repair closes the exact R-1 inputs (a) and (b). Because the cue check runs on the whole field, any over-split is now harmless whenever the field also contains a listed cue.
   - **What fails:**
     - **F1:** the "whole stored field" check actually runs on the truncated bundle snippet.
     - **F2:** the negation detector misses inflections of words already on its list, and misses "n't" written with other apostrophes.
   - Both F1 and F2 let a negated field back a VERIFIED quote. The human's rule requires both to be caught.

4. **FINDINGS** (each quoted from the file; nothing was executed)

**F1. MAJOR. The cue check reads the truncated snippet, not the stored field. R-3 can be bypassed with a long description.**
- **Where:**
  - Verification.scala:364 `val cued = matched.flatMap(s => cues(s.text).map(...))`. Here `s.text` is the bundle text.
  - Evidence.scala:378-386 `val cut = d.text.length > limits.maxSnippetChars` … `if cut then d.text.take(limits.maxSnippetChars) else d.text, cut,`
  - RuntimeSettings.scala:101 `maxSnippetChars = 600`
  - `SemanticEvidence.truncated` (Evidence.scala:103) is never read by the verifier.
- **Failing input:** a stored description of more than 600 chars. It contains "Lee coauthored with the Acme lab." inside the first 600 chars, and "That report was retracted." after char 600. Value: "Lee coauthored with the Acme lab". The snippet holds no cue, so the claim is VERIFIED and quoted.
- **Variant:** the cut falls inside the negation word ("… That report was retr"). That variant needs no special placement.
- **Why it matters:**
  - The human's rule is about "the stored field". The rag report (§5) says the check runs "on the whole stored field", and that is not true when the field is cut.
  - Profile and community documents over 600 chars are reachable; round-1 R-2 already established this.
- **Fix:** fail closed when any matched `s.truncated` is true. Add a feature test, for example using `RagLimits.default.copy(maxSnippetChars = 40)`, the way CollabRuntimeSpec.scala:333 does.
- **Owner:** rag-engineer.

**F2. MAJOR. The negation detector misses inflections of its own listed words and "n't" with other apostrophes.**
- **Where:**
  - Verification.scala:246-279: a closed list of exact word forms.
  - :281 whole-word match `(?![\p{L}\p{N}])`.
  - :282 `NtContraction = """(?iu)\p{L}n['’]t(?![\p{L}\p{N}])"""`, which accepts only U+0027 and U+2019.
- **Failing inputs** (R-3 form; value "Lee coauthored with the Acme lab", which matches the first sentence; none of these fields contains another cue):
  - "Lee coauthored with the Acme lab. Acme is denying this." The list has "deny/denies/denied/denial" but not "denying".
  - "… The lab disputes this." The list has only "disputed".
  - "… Acme rejects this." The list has only "rejected".
  - "… Later work is refuting it." The list has "refute/refutes/refuted" but not "refuting".
  - Same pattern: "retracting", "withdrawing", "disprove(s)", "unverified".
  - "… That isn´t true." with U+00B4, which is common from European keyboards. U+00B4 is not a letter, so neither regex matches.
  - "… That isnʼt true." with U+02BC, which is category Lm, so "isnʼt" is one letter-word and is not matched.
  - The same miss with U+FF07, U+2018 or a backtick, and with no apostrophe at all ("isnt", "didnt").
  - "… This is untrue." / "… This is incorrect." / "… Lee failed to coauthor."
- **Required by the human's rule?**
  - **Yes:** the inflections of listed words and the apostrophe variants. The human named "n't" itself, and "and similar" covers different spellings of a cue that is already listed.
  - **Arguably yes:** plain negators such as "untrue", "incorrect", "failed to" and "hardly".
- **Fix:**
  - Match stems (`deni\w*`, `disput\w*`, `reject\w*`, `refut\w*`, `retract\w*`, `withdr[ae]w\w*`, `disprov\w*`, `un(confirm|verifi)\w*`).
  - Accept `n[\p{Pi}\p{Pf}\p{Sk}\p{Lm}'＇`]?t\b` after a letter.
  - Add each of these as a test row.
- **Owner:** rag-engineer.

**F3. MINOR (residual; the human decides). Negators and qualifiers that are not on the list.**
- Words: "hardly", "barely", "allegedly", "reportedly", "unlikely", "contrary to", "former", "ex-", "debunked", "hoax", "misattributed", "erratum", "corrigendum", "false claim". The last one is already caught through "false".
- Example: "Lee coauthored with the Acme lab. This was later debunked." is VERIFIED.
- "misattributed", "erratum" and "corrigendum" matter in this domain (scholarly data). I recommend adding them; whether "and similar" requires them is the human's call.
- Non-English negations are also not caught. The rag report §9 discloses this.
- **Owner:** human decides; rag-engineer implements.

**F4. MINOR (residual; the human decides). A question or exclamation becomes an assertion.**
- **Where:**
  - :209 `SentenceEnd = """[.!?]+…\s+"""`
  - :213 `sentenceKey` strips the trailing `[\s.!?;:,]`
  - The quote renders the claim value (:519), not the stored sentence.
- **Failing input:** "Lee coauthored with the Acme lab? Unclear." with value "Lee coauthored with the Acme lab". No cue fires, so it is VERIFIED and quoted without the "?".
- This also works with no second sentence: "Lee coauthored with the Acme lab?" on its own is VERIFIED.
- This behaviour comes from round 1; it is not a regression. The human's three cue classes do not name it.
- **Fix:** treat "?" as a cue, or keep the stored sentence's end punctuation in the quote.
- **Owner:** rag-engineer, if the human wants it.

**F5. MINOR (residual by the rule's letter; pre-existing). Unmatched cited descriptions are not checked, and the quote is attributed to the first cited ID.**
- **Where:**
  - :361-364: the cue check covers `matched` only.
  - :347 `if v == Verdict.Verified then cited.map(_.id) else Nil` (this was not in the round-1 diff hunk, so it predates this round).
  - :514 `semanticQuote` attributes the quote to `v.supportingIds.headOption`.
- **Failing input:**
  - evidenceIds `[S2, S1]`.
  - S1 is "Lee coauthored with the Acme lab." (clean, and matched).
  - S2 is "Lee never coauthored with the Acme lab." (not matched, so not checked).
  - Result: VERIFIED, rendered as `retrieved … description S2 of … says: "Lee coauthored with the Acme lab" [S2, S1]`. The positive quote is attributed to the description that negates it.
- **Does the rule require it?**
  - **Not by its letter:** the human's rule covers only "the stored field that the value matches". The rag report §9 discloses this residual.
  - **Provenance:** the misattribution breaks the CLAUDE.md provenance rule (a claim cites the evidence it rests on). That part should be fixed regardless.
- **Fix:**
  - `supportingIds = matched.map(_.id)`, and attribute the quote to a matched ID.
  - Optionally fail closed on a cue in any cited description.
- Every matched field is checked, not only the first one: `matched.flatMap` at :364. That part is correct.
- **Owner:** rag-engineer.

**F6. MINOR (residual). Unicode obfuscation and unlisted abbreviations.**
- **Obfuscated negation words:**
  - Examples: "ne​ver", "fal­se", "nevér" (a combining mark inside the word), Cyrillic "nеver", fullwidth "ｎｅｖｅｒ". None is caught, because there is no NFKC normalisation and no stripping of Cf/Mn.
  - "no​t" happens to be caught, through "no".
  - Case variation is handled: `(?iu)` at :281-282, and DOESN'T and NEVER are tested.
- **Ellipsis look-alikes:**
  - U+2025, U+22EF, U+FE19, U+FF0E/U+3002 runs and U+FE52 are not caught by `Ellipsis` (:283).
  - They also do not cause a split, because `SentenceEnd` is ASCII only. So the value must contain them verbatim, which means no fragment bypass. This is a gap against the letter of the rule only.
- **Unlisted abbreviations:**
  - "Intl.", "Assoc.", "Bldg." and similar, followed by a capitalised word, are not cues and still cause a split.
  - Example: "Per gossip from Acme Intl. Lee coauthored with the Beta lab." VERIFIES "Lee coauthored with the Beta lab".
  - This bypass also needs an unlisted qualifier (F3), because any listed negation in the field refuses the claim.
- **Realism:** honest text rarely contains zero-width or combining characters inside a word, and an attacker who controls the field could simply leave the negation out.
- **Owner:** human decides; rag-engineer implements. A cheap hardening: NFKC normalisation, strip Cf, and fail closed on Mn/Cf/mixed-script inside a word.

**F7. NIT. A unit test that can never fail.**
- **Where:** SemanticCueUnitSpec.scala:37 `assert(ClaimVerifier.cues("x [G1]... y").forall(c => !c.contains("[G1]")))`.
- **Why it cannot fail:** no cue regex can match a substring containing "[G1]", so the test passes even without `AnswerText.quote`.
- **Where escaping does matter:** `DotThenLowercase` (:290) can capture `"` and `]` (for example "x.] y").
- **Owner:** rag-engineer.

**F8. NIT. A no-quote check that cannot fail for one value.**
- **Where:** SemanticCueSpec.scala:58. The no-quote check uses the raw `value`.
- **Effect:** for the value `"Lee coauthored with the Acme lab."` (line 117), the rendered quote escapes `"`, so this check can never fail. The verdict and the "fail closed" reason are still asserted, so coverage holds. The p11adv spec checks both forms (:72).
- **Owner:** rag-engineer.

**F9. NIT. Two code-hygiene items in Verification.scala.**
- The `wholeSentence` scaladoc (:238-242) is now orphaned above the `NegationCues` doc.
- "dept" appears in both `Abbreviations` (:162) and `ExtraAbbreviations` (:198).
- **Owner:** rag-engineer.

**Checks 2, 3 and 4 of the brief**
- **Check 2, paths that can verify a semantic value:** only `ClaimVerifier.semantic` produces VERIFIED for `ClaimType.Semantic` (:333). `compose` renders a quote only for `verdict == Verified` and the semantic type (Runtime.scala:758-760 and :787), as does `coreText` (:529). The runtime uses the real verifier, except for a package-private test seam (Runtime.scala:213-217). No path skips the cue check, apart from the truncation gap (F1).
- **Check 3, would the tests fail if the cue check were removed?** Yes:
  - SemanticCueSpec: every `refused` case except the first line-break row. Each value is a whole sentence by the splitter, and the "fail closed" reason is asserted.
  - p11adv: a, b, c, d, e, f, g(2) and i. The splitter still cuts at "... " and after "U.S.".
  - The changed Phase11 test.
  - h, and the first line-break row, depend on the splitter change instead; that is legitimate.
  - The control tests keep a positive path alive.
  - Apart from F7 and F8, no test is vacuous.
  - **Missing tests:** truncation (F1), inflections and apostrophe variants (F2), several cited descriptions (F5).
- **Changed Phase11OutputIntegritySpec test (:142-160): legitimate, not a weakening.**
  - The description "Dr. Lee has never coauthored with the Acme lab." holds "Dr." and "never". The human's rule forbids VERIFIED here, so the round-1 positive assertion contradicts the rule.
  - The new assertions are stricter: UNSUPPORTED for all three claims, the reason "fail closed" for two, and no quote.
  - Clean sentences that still verify are covered by the controls (SemanticCueSpec:66-69, p11adv j).
  - The fragment test at :132-140 is unchanged.
- **Check 4, scope:** I cannot confirm from files alone that nothing outside Verification.scala changed this round (see UNVERIFIED). Within Verification.scala, the changes I see are limited to the cue lists, `cues`, the line-break handling in `sentences`, and the `semantic` branch. `graphClaim`, `sameValue`, the R-4 reason strings and ClaimRendering look like the round-1 versions. No other finding (R-2, R-4 to R-13) appears to be addressed.

**Check 5, over-refusal impact (not counted against the verdict)**
- These now refuse any semantic quote:
  - initials ("J. Smith"), which are pervasive in scholarly names;
  - "et al.", through "al";
  - "Plan B.", "Vitamin C." and "type I.", through `Initial` (:289);
  - "no longer", "not only", "without funding";
  - "false discovery rate", which is a common topic phrase;
  - "Acme Co.", "Ed.", "e.g.", "U.S.", "Ph.D.", and any ellipsis;
  - lines without end punctuation in multi-line documents.
- Expect most real profile and community descriptions to produce no VERIFIED semantic quote. Graph facts are unaffected. Phase 16 evaluation numbers for semantic context will drop. The rag report §9 says the same.

5. **UNVERIFIED**
- **F1-F6:** traced by reading only. To verify, add the inputs to SemanticCueSpec, then run `sbt "rag/testOnly scholarchain.rag.SemanticCueSpec scholarchain.rag.SemanticCueUnitSpec"`.
- **Round-2 scope:** that no other file changed. To verify, run `git diff --stat` and `git status --porcelain`, and compare each modified file with its state at the round-1 review (for example `git diff -- modules/rag/src/main/scala/Agents.scala modules/rag/src/main/scala/Runtime.scala` against the Stage B snapshot `docs/agent-runs/phase-11/logs/stageb-tracked.diff`).
- **Old wording of the changed Phase11 test:** I could not see it, because the file is untracked; I relied on rag report §8.
- **Test results:** the only result I cite is checkR2.log.
  - :5569 rag `Tests: succeeded 217, failed 0`
  - :5584 `Tests: succeeded 476, failed 0, canceled 0, ignored 7, pending 4`
  - :5587 `[success] Total time: 873 s`
  - :5588 the hook recorded the run
  - I did not check how the other suites map to modules. The fail-before claims in both agent reports are unverified; `logs/r2-bypass-before.log` was not read.
- **Not read:**
  - Phase11OutputIntegritySpec beyond lines 100-160
  - CollabFixture, CollabAdv, FakeLlm
  - Render.scala, SemanticContext.scala beyond the case class
  - the scratchpad before-logs
  - checkR2.log beyond the grep matches.

6. **OWNERSHIP AUDIT** (writers taken from the agent reports; files are uncommitted, so there is no git authorship)
- modules/rag/src/main/scala/Verification.scala: writer rag-engineer, owner rag-engineer. OK.
- modules/rag/src/test/scala/{SemanticCueSpec, SemanticCueUnitSpec, Phase11OutputIntegritySpec}.scala: writer rag-engineer, owner rag-engineer. These are module test trees, so they belong to the module owner per docs/agents.md §3 (pending ratification). OK.
- tests/src/test/scala/p11adv/AdversarialP11SentenceBypassSpec.scala: writer test-engineer, owner test-engineer. OK.
- docs/agent-runs/phase-11/{test-report-round2, repair-round2-rag-engineer}.md: transcribed by the orchestrator. The owner under the pending §3 reading is documentation-engineer. Same possible mismatch as round 1, outside this repair.
- No mismatch in the repair set.

7. **ROUTED OUT / BLOCKED-ON**
- **rag-engineer:** F1 and F2 (required); F5 (the supportingIds/attribution part); F7, F8, F9.
- **Human decision:** F3 (which extra negators "and similar" covers), F4 (question marks), F5 (checking unmatched cited descriptions), F6 (Unicode obfuscation, ellipsis look-alikes, unlisted abbreviations).
- Not blocked.

REQUEST_CHANGES
---
