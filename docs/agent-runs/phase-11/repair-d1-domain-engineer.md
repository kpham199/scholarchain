# Phase 11 Stage B domain-engineer repair (D1)

domain-engineer, delivered 2026-11-24T12:12:21.379Z (UTC). Transcribed: extracted mechanically from the agent's SubagentHandback call in the Phase 11 session transcript, and reproduced exactly between the rules below. Not byte-verified against an agent-written original; the agent wrote no file. SHA-256 of the body (UTF-8, between the rules, excluding the newline after each rule): `bbf0b7ee2c737c349e8755a96127f7d8ec6863630b3bc63a003d830c0c16dbf9`.

---
STATUS: COMPLETE. I fixed D1 only. I did not run the full `sbt check`, as you instructed; the orchestrator runs it. The SubagentStop hook did not refuse completion during this run.

REQUEST: Phase 11 Stage B repair D1. A blank `secrets.llmSecretName` from the config file or an override must never be accepted as a configured secret name.

FILES CHANGED
- `C:\Users\kalvi\scholarchain\modules\core\src\main\scala\Config.scala` (modified, 1 line changed plus 1 comment line)
- `C:\Users\kalvi\scholarchain\modules\core\src\test\scala\ConfigContractSpec.scala` (modified, 1 new test)

THE CHANGE
In `ConfigLoader.deployment`, the secret name is now read as:
```scala
// A blank secret NAME (file or override) counts as unset, like a blank env var.
x.opt("secrets.llmSecretName").filter(_.trim.nonEmpty)
```
I chose "treat as absent" because it follows the module's existing conventions for blanks:
- A blank environment variable already counts as unset.
- `ConfigLoader.storage` already reads `x.opt("aws.accountId").filter(_.trim.nonEmpty)`.

The adversarial test passes either way. Its `Right` branch passes when the value is `None`.

BEHAVIOR CHANGE
- Only key affected: `secrets.llmSecretName`, and only in `ConfigLoader.deployment`. This is the only call site that reads it.
- Before: a blank file value or a blank override (`""` or whitespace) gave `llmSecretName = Some("")`. A whitespace-only file value was rejected with InvalidValue ("must not contain whitespace").
- After: all of those give `None`, the same as leaving the key unset.
- Unchanged: a blank env var (already unset), a non-blank name, and a name with whitespace inside it (still rejected with InvalidValue).
- I did not change `Extract.opt` itself, so no other optional key changes. `aws.accountId` behaves exactly as before: `deployment` still rejects a blank value from the file or an override with "must be 12 digits", and `storage` still treats it as absent.

COMMANDS RUN
1. Fix temporarily reverted, new test in place, to confirm it fails without the fix:
   `sbt -batch core/scalafmt core/Test/scalafmt "core/testOnly scholarchain.core.ConfigContractSpec"`. Exit 1.
   - `Tests: succeeded 15, failed 1, canceled 0, ignored 0, pending 0`
   - The failure was `Some("") was not empty file '' gave llmSecretName=Some() (ConfigContractSpec.scala:103)`, the same symptom as the original finding.
2. Fix restored:
   `sbt -batch core/scalafmt core/Test/scalafmt core/test "tests/testOnly scholarchain.adversarial.p11adv.AdversarialP11ConfigSpec"`. Exit 0.
   - `core/test`: `Tests: succeeded 401, failed 0, canceled 0, ignored 0, pending 0`
   - `AdversarialP11ConfigSpec`: `Tests: succeeded 11, failed 0, canceled 0, ignored 0, pending 0`. This includes "core: a blank optional secret NAME is never accepted as a configured secret name".

Both commands piped sbt through grep. The exit codes are sbt's own, taken from `PIPESTATUS[0]`. Formatting was done only through `core/scalafmt` and `core/Test/scalafmt`. The PostToolUse format hook reported that the scalafmt CLI is not on PATH; sbt then formatted the files.

NEW TEST: `scholarchain.core.ConfigContractSpec`, "a blank secrets.llmSecretName in the file or an override counts as unset". It covers a file value of `''` and `'  '`, an override of `''` and `'  '`, and a positive case where a non-blank file value is kept.

ROUTED OUT: none.

RISKS AND FOLLOW-UPS
- A whitespace-only file value used to fail closed with InvalidValue. It now quietly means "no secret". This matches how blank env vars and `storage`'s `aws.accountId` are handled, but a deployment that needs the secret will no longer fail at config load. It will rely on its own later checks for a missing secret name.
- `deployment` and `storage` still handle a blank `aws.accountId` differently. Not changed, because it is out of scope.
- Still deferred, as you instructed: A-F2, A-F3, A-F7, A-F20, D5 and the rest. I did not review them.
- I did not commit, and I touched nothing outside `modules/core/**`.
---
