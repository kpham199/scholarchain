STATUS: COMPLETE for the code and the targeted test. No full `sbt check` was run, as instructed. If the SubagentStop hook refuses completion: BLOCKED-ON: sbt check marker (owner: human; single full sbt check scheduled after all fixes).

REQUEST: Phase 7 F10 (test-engineer finding 9). Make the load-manifest Int, Long and Boolean readers reject strings, non-integral or out-of-range numbers, non-booleans, and null.

FILES CHANGED (all inside modules/core):
- C:\Users\kalvi\scholarchain\modules\core\src\main\scala\LoadManifest.scala: `StrictPrimitives` rewritten, and the contract scaladoc bullet extended.
- C:\Users\kalvi\scholarchain\modules\core\src\test\scala\LoadManifestContractSpec.scala: one test added at the end. scalafmt reformatted both files through `core/scalafmt` and `core/Test/scalafmt`.

THE RULE (in `StrictPrimitives`):
- The readers are now custom `SimpleReader`s, and every visit method is overridden.
- **Int and Long:** accept only a JSON number whose value is a whole number in range. `1`, `1.0` and `10e-1` read as 1.
  - Rejected: `1.5`, `1e-1`, `4294967297` for an Int (before the fix it silently wrapped to 1), `9223372036854775808`, `1e19`, NaN and Infinity.
  - The range is checked before the whole-number check, so a huge exponent such as `1e1000000000` never expands.
- **Long, one extra form:** also accepts a canonical decimal JSON string, but only when its magnitude is above 2^53 or it is `Long.MinValue`. uPickle 4.4.3's own writer emits exactly that form. I confirmed it in `ujson.BaseCharRenderer.visitInt64` with javap: it compares against `9007199254740992L` and `Long.MinValue` and writes such values quoted. So `"rows":"1015"`, `"9007199254740992"` and `"09007199254740993"` are rejected.
- **Boolean:** accepts JSON `true` or `false` only.
- **Error codes:** JSON null gives `MissingRequired`, as before. Any other wrong type or value gives `InvalidValue`, thrown as a `ContractViolation`.
- **Writers:** unchanged. They are still uPickle's `readwriter[Int|Long|Boolean]`, combined through `ReadWriter.join`.

TEST NAME: `LoadManifestContractSpec` - "wrong JSON types, non-integral and out-of-range numbers are rejected in number fields"
- It feeds 19 bad literal edits to `formatVersion`, `tables[0].schemaVersion`, `tables[0].rows` and `columns[0].nullable`.
- It checks that integral forms still read: `rows` written as `1015.0`, and `formatVersion` written as `1.0` and as `10e-1`.
- It checks that rows of 2^53, 2^53+1 and `Long.MaxValue` round-trip byte-identically.
- It asserts the emitted wire forms: `"rows":"9007199254740993"` is quoted and `"rows":9007199254740992` is bare.

FAILING RUN (test added, fix not yet applied). No sbt or java process was running beforehand.
`sbt "core/testOnly scholarchain.core.LoadManifestContractSpec"`, exit 1:
```
[info] - wrong JSON types, non-integral and out-of-range numbers are rejected in number fields *** FAILED ***
... accepted: formatVersion string, formatVersion 1.5, formatVersion 1e-1, formatVersion 2^32 + 1, schemaVersion string, schemaVersion 1.25, rows string, rows big but small-enough string, rows non-canonical big string, rows 1015.5, nullable string (LoadManifestContractSpec.scala:836)
[info] Tests: succeeded 42, failed 1, canceled 0, ignored 0, pending 0
```

PASSING RUN (after the fix). No sbt or java process was running beforehand.
`sbt "core/scalafmt" "core/Test/scalafmt" "core/testOnly scholarchain.core.LoadManifestContractSpec"`, exit 0:
```
[info] - wrong JSON types, non-integral and out-of-range numbers are rejected in number fields
[info] Tests: succeeded 43, failed 0, canceled 0, ignored 0, pending 0
[info] All tests passed.
```

WIRE FORMAT: unchanged. Only the readers changed; the writers are still uPickle's.
- The existing tests still pass: "frozen hand-written manifest reads to the expected value and is written identically" and "every manifest round-trips and re-serializes byte-identically".
- The new test asserts that a valid manifest's output is the same as before, including uPickle's quoted form for a Long beyond 2^53.
- Inputs that used to be accepted leniently (strings, fractions, wrapped integers, a string as a boolean) are now rejected. That makes the contract stricter but leaves valid manifests unchanged.

ROUTED OUT: re-enabling the PENDING adversarial test in tests/** belongs to test-engineer, and the orchestrator re-routes it.

RISKS AND FOLLOW-UPS:
- A full `sbt check` is still required (owner: human or orchestrator, scheduled).
- Integral values written with a fraction or exponent (`1.0`, `10e-1`) are accepted on purpose. That matches the "integral number" rule and is needed because ujson.Value trees carry numbers as Doubles.
- The PostToolUse format hook said the scalafmt CLI is not on PATH. I formatted with sbt scalafmt for core only.
