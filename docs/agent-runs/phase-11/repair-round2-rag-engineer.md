# Phase 11 Stage B round 2 rag-engineer repair (R-1)

rag-engineer, delivered 2026-11-24T14:40:59.809Z (UTC). Transcribed: extracted mechanically from the agent's last SubagentHandback call in the Phase 11 session transcript, and reproduced exactly between the rules below. Not byte-verified against an agent-written original; the agent wrote no file. SHA-256 of the body (UTF-8, between the rules, excluding the newline after each rule): `1d2f3744187f8032bcf3df49550cee87ea9ffcbb82a0b73ea66b1efdae455449`.

---
## 1. STATUS
**COMPLETE** (R-1 only). All 10 tests in `AdversarialP11SentenceBypassSpec` pass. The targeted run passes in rag, tests (p11adv, ragadv, svcadv) and services. I did not run the full `sbt check`, as instructed; the orchestrator runs it. Nothing was committed.

## 2. REQUEST
Make semantic-claim verification fail closed on any ellipsis, abbreviation or negation cue in the cited description (R-1, which also covers R-3), with rag feature tests.

## 3. FILES CHANGED
All are under `C:\Users\kalvi\scholarchain\modules\rag\`. This round:
- **Modified:** `src/main/scala/Verification.scala` (the only production change)
- **Modified:** `src/test/scala/Phase11OutputIntegritySpec.scala` (one test changed; see section 8)
- **New:** `src/test/scala/SemanticCueSpec.scala`, `src/test/scala/SemanticCueUnitSpec.scala`

I did not touch `tests/**`. The `tests/**` entries in git status belong to test-engineer.

## 4. The rule and where it is applied
It lives in `ClaimVerifier.semantic` (rule 3, documented in the header comment) and `ClaimVerifier.cues(text)`:
- **Order of checks:**
  1. The value must still be a whole sentence of the description, or the whole description. This existing rule stays as an extra condition.
  2. If it is, then every cited description it matches is checked as a whole field. If any of them has a cue, the claim is UNSUPPORTED with the reason `the cited description contains <S-id>: <cue kind> "<cue>"; ... (fail closed)`.
- **Cue token in the reason:** it goes through `AnswerText.quote`, so `[` and `]` stay escaped.
- **Ellipsis:** `..`, `. .` or `…`.
- **Abbreviation that could end a sentence:**
  - any token with a dot between letters (U.S., e.g., i.e., Ph.D.);
  - a listed abbreviation followed by `.`. The list is the existing `Abbreviations` (dr, mr, mrs, ms, prof, sr, jr, st, vs, etc, al, e.g, i.e, cf, fig, no, inc, ltd, co, dept, univ, approx) plus the new `ExtraAbbreviations` (corp, jan, feb, mar, apr, jun, jul, aug, sep, sept, oct, nov, dec, mt, ft, gen, gov, rev, sen, rep, vol, ed, eds, pp, ca, est, assn, bros, phd, dept, lt, col, capt, sgt, hon, pres, ave, rd, blvd);
  - a single-letter initial such as `J.`;
  - any `.` followed by a lowercase word, which catches unlisted abbreviations such as "Zork. labs".
- **Negation cue (`ClaimVerifier.NegationCues`):**
  - The list: never, not, no, nor, neither, none, nobody, nothing, nowhere, without, cannot, deny, denies, denied, denial, false, falsely, refute, refutes, refuted, retract, retracts, retracted, retraction, withdraw, withdraws, withdrawn, withdrew, disputed, disproved, rejected, unconfirmed.
  - Matching is whole-word and case-insensitive.
  - Any `n't` or `n’t` contraction also counts.
- **Decimals** (`3.5`) are not cues and do not end a sentence.
- **Splitter change:** a line break is now plain whitespace, never a sentence end. The doc comment says plainly that the splitter alone is not the defence.

## 5. R-3 coverage
The cue check runs on the whole stored field, not only on the matched sentence. So a negation anywhere in the description refuses the quote, including in the next sentence ("Lee coauthored with the Acme lab. That report was retracted.") or around a quotation ("... Lee denied this."). This is covered by `AdversarialP11SentenceBypassSpec` i) and g), and by `SemanticCueSpec` "R-3: every negation cue in the NEXT sentence of the field fails closed", which loops over all 32 cues.

## 6. New tests and fail-before evidence
**`SemanticCueSpec`** runs end to end through the real runtime over fakes. It uses only APIs that existed before this round.
- Tests:
  - control: clean sentence(s) still VERIFY and are quoted
  - ellipsis (`...`, `. .`, `…`)
  - dotted abbreviation (U.S., Ph.D., e.g., i.e.)
  - listed abbreviations, initials, and an unlisted dot before a lowercase word (Dr., Corp., Jan., J., "Zork. labs")
  - R-3 next-sentence negation, all cues
  - `n't` contractions (ASCII, typographic, upper case)
  - negation in the same sentence
  - decimal: refused next to a negation, still verified when clean
  - quote with a denial
  - line break
- **Before** (round-1 `Verification.scala` from my scratchpad backup, then restored and checked with `cmp`): `Tests: succeeded 1, failed 9`. Only the control passed. Each failure was "Verified did not equal Unsupported", for example "'coauthored with the Acme lab' of 'Lee has never\ncoauthored with the Acme lab.'".
- One correction: the first before-run had a fake that copied line breaks into the claim text. That made the line-break test fail for the wrong reason (schema rejection). I fixed the fake to send only FakeLlm's graph claims plus the scripted claim, and re-ran the before-run. The evidence quoted above is from that re-run.

**`SemanticCueUnitSpec`** (5 tests, using the new API):
- the cue list equals the documented list;
- clean text and decimals give no cue, and words such as "notable" or "Nora" are not cues;
- each cue class is reported;
- the cue in the reason is escaped;
- line breaks and decimals never cut a sentence.

**`Phase11OutputIntegritySpec`** "C-F4 / R-1: even the whole negated sentence is refused (fail closed), never quoted" fails against the round-1 verifier (in the same before-run, which was `Tests: succeeded 3, failed 11` across the two specs).

## 7. COMMANDS RUN
- `sbt "rag/testOnly scholarchain.rag.SemanticCueSpec scholarchain.rag.Phase11OutputIntegritySpec"` on the round-1 verifier: exit 1, `Tests: succeeded 3, failed 11` (the fake artifact described above).
- `sbt "rag/testOnly scholarchain.rag.SemanticCueSpec"` on the round-1 verifier, with the fixed fake: exit 1, `Tests: succeeded 1, failed 9`.
- `sbt rag/scalafmt rag/Test/scalafmt rag/scalafmtCheck rag/Test/scalafmtCheck rag/test "tests/testOnly scholarchain.adversarial.p11adv.* scholarchain.adversarial.ragadv.* scholarchain.adversarial.svcadv.*" services/test`:
  - 1st run: exit 1, rag `Tests: succeeded 216, failed 1` (the line-break fake artifact).
  - 2nd run: exit 1, rag `Tests: succeeded 216, failed 1`. My new line-break test expected the "fail closed" reason, but that fragment is now refused earlier as "not a whole sentence". The test now asserts that reason for the fragment and adds the whole negated field as a separate fail-closed case.
  - 3rd run, final: exit 0.
    - **rag:** `Tests: succeeded 217, failed 0`
    - **tests:** `Tests: succeeded 285, failed 0, canceled 0, ignored 2, pending 3`, including all 10 of `AdversarialP11SentenceBypassSpec`
    - **services:** `Tests: succeeded 111, failed 0`

## 8. Existing tests affected
- **Changed assertion in my own round-1 test:** `Phase11OutputIntegritySpec` "C-F4: the whole cited sentence still verifies and is quoted in full, negation kept".
  - Description: "Dr. Lee has never coauthored with the Acme lab."
  - Old assertion: values "whole" and "nopunct" are VERIFIED and quoted.
  - New verdict: UNSUPPORTED (fail closed on "Dr." and "never"). This is exactly what the human's rule requires, so the old assertion could not stand.
  - The test is renamed "C-F4 / R-1: even the whole negated sentence is refused (fail closed), never quoted". It now asserts UNSUPPORTED, the "fail closed" reason, and no quote. Please confirm this change is acceptable.
- **No rag fixture description was changed.**
- **No other test failed.** The honest descriptions in the fixtures, ragadv, the benchmark and svcadv have no cues.

## 9. Risks
- **Over-refusal (deliberate, fail closed):**
  - Any honest description that contains a negation ("not only", "no longer", "without funding"), an abbreviation (Dr., Prof., Inc., U.S., e.g.), an initial ("J. Smith"), or an ellipsis can no longer back a VERIFIED semantic quote.
  - Short listed words at a sentence end ("Acme Co.", "with Ed.") are refused too.
  - Real rendered profile and community documents probably contain names with initials and words like "no" or "not". Expect far fewer VERIFIED semantic quotes in production. Graph facts are unaffected.
- **Cue list is English-only:** negations in other languages are not detected. Fail-closed coverage is limited to the documented list.
- **Claims from multi-line documents are refused:** because line breaks no longer split, a value taken from one line of a document whose lines lack end punctuation is no longer a whole sentence.
- **R-3 is covered within one stored field only:** a negation in a different retrieved description is not considered.
- **Still deferred:** R-2 and R-4 to R-13 were not touched.
---
