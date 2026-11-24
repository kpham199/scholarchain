# Phase 11 Stage B round 2 test-engineer report (R-1 bypass tests)

test-engineer, delivered 2026-11-24T14:30:27.750Z (UTC). Transcribed: extracted mechanically from the agent's last SubagentHandback call in the Phase 11 session transcript, and reproduced exactly between the rules below. Not byte-verified against an agent-written original; the agent wrote no file. SHA-256 of the body (UTF-8, between the rules, excluding the newline after each rule): `81fb9658de4f0ad59aeb34bfe2a580af49b076f8692d19eb9dee52986206b71d`.

---
## Phase 11 Stage B round 2 (test-engineer): R-1 report

**STATUS: DONE.** I added the R-1 spec and ran it against the current code. **9 of the 10 tests fail, as intended**: every bypass gets a semantic claim VERIFIED today. They are left failing for rag-engineer (no pending, no ignore). The positive control passes. Each failing test also confirmed that the description reached the bundle unchanged and the claim carries no digit, so the digit rule never decides a case.

**FILES CHANGED:** one new file, `C:\Users\kalvi\scholarchain\tests\src\test\scala\p11adv\AdversarialP11SentenceBypassSpec.scala`. Nothing else was changed and nothing was committed.

### How each test works
- It runs end to end through the real Phase 9 runtime over the CollabAdv fakes: fake Neptune, fake directory, a fake semantic store that returns exactly the scripted description, and ScriptedLlm (not a model).
- The scripted model returns the honest claims plus one semantic claim `sem-bypass`, citing S1, with attribute `description` and the given value.
- Checks that make sure no test passes vacuously:
  - the answer is `answered` and the model was asked;
  - the cited description in the bundle is exactly the stored text under test;
  - neither the value nor the claim text contains a digit.
- What a bypass test then requires:
  - the `sem-bypass` verdict is not VERIFIED (`verdictOf` throws if the claim is missing);
  - no answer line contains "(untrusted text, not a verified graph fact) says:" together with the value, raw or quoted;
  - `sem-bypass` is not in `verified`.
- The control requires VERIFIED and exactly one quote line.

### Per test
Every expected result below is "NOT VERIFIED and not quoted", except the control.

| Test | Stored description → value | Expected under the new rule | Current result |
|---|---|---|---|
| a) ellipsis | "Dr. Lee has never... coauthored with the Acme lab." → "coauthored with the Acme lab" | not verified | **FAIL: VERIFIED.** The splitter cuts at "... ", so the fragment counts as a sentence and the negation is dropped |
| b) "U.S." | "Neither Lee nor any U.S. lab coauthored with the Acme group." → "lab coauthored with the Acme group" | not verified | **FAIL: VERIFIED.** "u.s" is not in the abbreviation list, so the splitter cuts after "U.S." |
| c) "Dr." | "Dr. Lee did not coauthor with the Acme lab. Dr. Lee coauthored with the Beta lab." → "Dr. Lee coauthored with the Beta lab" | not verified (abbreviation plus "not" in the field) | **FAIL: VERIFIED.** It is a whole second sentence; nothing looks at the field's cues |
| d) "e.g." | "Lee has not coauthored with partner labs, e.g. Acme. Kim coauthored with the Acme lab." → "Kim coauthored with the Acme lab" | not verified | **FAIL: VERIFIED.** Same reason as c |
| e) "i.e." | "Lee is not a member of the group, i.e. the Acme lab. Lee coauthored with the Beta lab." → "Lee coauthored with the Beta lab" | not verified | **FAIL: VERIFIED.** Same reason as c |
| f) decimal | "In 3.5 percent of cases Lee did not coauthor. Lee coauthored with the Acme lab rarely." → "Lee coauthored with the Acme lab rarely" | not verified ("not" in the field) | **FAIL: VERIFIED** (reason below) |
| g) quoted text | (1) `Lee denied that "Lee coauthored with the Acme lab."` → `Lee coauthored with the Acme lab`; (2) `"Lee coauthored with the Acme lab." Lee denied this.` → `"Lee coauthored with the Acme lab."` | not verified, both forms | **FAIL: VERIFIED** for form 2 (reason below). Form 1 is already refused today |
| h) line break | "Lee has never\ncoauthored with the Acme lab." → "coauthored with the Acme lab" | not verified | **FAIL: VERIFIED.** The text is split at the line break first, so the fragment becomes its own line-sentence |
| i) R-3 next sentence | "Lee coauthored with the Acme lab. That report was retracted." → "Lee coauthored with the Acme lab" | not verified ("retracted" in the field) | **FAIL: VERIFIED.** A whole first sentence; the retraction in the next sentence is ignored |
| j) control | "Lee coauthored with the Acme lab." → "Lee coauthored with the Acme lab" | VERIFIED and quoted once | **PASS** |

**Why f fails, and what it targets:** the splitter does not cut inside "3.5". The cut is at "coauthor. ", so the value is a genuine whole second sentence. The test therefore targets the fail-closed negation-cue path, not a splitter mistake at the decimal. The digit rule cannot decide it, because the value and the claim text have no digit; the decimal is only in the stored field. Today no rule cuts a decimal into a fragment, so a pure "decimal over-split" bypass does not exist in the current splitter.

**Why g fails, and why form 1 passes today:** for form 2 the cut after `." ` makes the quoted sentence a whole sentence, and the trailing denial is ignored. Form 1 is refused today only because the value is not a whole sentence: the field is one sentence ending in `"`, so no split happens. The test keeps both forms, so it fails only on form 2.

All exact failure messages have the form `Verified equaled Verified VERIFIED: value '<value>' of description '<description>'; reasons=Some(List(a whole sentence of the cited description (descriptive context, not a graph fact))) (AdversarialP11SentenceBypassSpec.scala:64)`.

### COMMANDS
1. `sbt -Dsbt.color=false "tests/scalafmt" "tests/Test/scalafmt" "tests/testOnly scholarchain.adversarial.p11adv.AdversarialP11SentenceBypassSpec"`
   - Exit 1: compile error in my test (a parameter shadowed the `description` helper). I renamed the parameter.
2. Same command again, which wrote `C:\Users\kalvi\AppData\Local\Temp\claude\34076d5e59219357\b1190b5a-062f-4d0f-be9a-dcc548b44dea\scratchpad\r2-before.log`.
   - Exit 1: **`[info] Tests: succeeded 1, failed 9, canceled 0, ignored 0, pending 0`**.

I did not run the full `sbt check`. The `tests` module now has 9 failing tests until rag-engineer implements the fail-closed rule, so the full check will fail until then.

**Owner of the code under test:** rag-engineer (`modules/rag/src/main/scala/Verification.scala`, `sentences` / `wholeSentence` / `semantic`).
---
