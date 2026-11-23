STATUS: COMPLETE for the code and test work. One block remains, on the `sbt check` marker. The Stop hook refuses completion because `sbt check` has not run. Per the human's instruction, I did not run it (see the last line).

REQUEST: Phase 7 Step 1. Fix F1, F3, F5a and F5b in the core load-manifest contract, test-first, with stricter reading and validation only.

FILES CHANGED (all inside modules/core/**):
- C:\Users\kalvi\scholarchain\modules\core\src\main\scala\LoadManifest.scala: new `private[core] object StrictPrimitives` (null-rejecting Int/Long/Boolean readers that keep uPickle's own writers). It is used as local givens in the `ColumnSpec`, `LoadTable` and `LoadManifest` companions. The contract scaladoc is updated.
- C:\Users\kalvi\scholarchain\modules\core\src\main\scala\LoadManifestChecks.scala: `outputRoot` adds the user-info, bucket-name, file-host and "." segment rules. New `locationKey` and `disjointPaths`, wired into `manifest`.
- C:\Users\kalvi\scholarchain\modules\core\src\test\scala\LoadManifestContractSpec.scala: 4 new tests.

The PostToolUse format hook reported that the scalafmt CLI is not on PATH. I formatted with `sbt core/scalafmt core/Test/scalafmt`, which reported "Reformatted 2 Scala sources".

F1: JSON null in a number or boolean field
- Rule: JSON `null` in `formatVersion`, `tables[i].schemaVersion`, `tables[i].rows` or `columns[i].nullable` is rejected on read.
  - The error is `MissingRequired`, path `$`, with the message "JSON null where a required <int|long|boolean> is expected (at input index N)".
  - `neptune.directed` is `Option[Boolean]`, so null still reads as `None`, as before. That is the uPickle encoding of `None`. For an edge, `None` is already rejected as "required for edge".
  - `provenance.schemaVersion` belongs to the shared `Provenance` record, which I left unchanged. Its null still decodes to 0, which `Provenance` validation rejects, so the manifest read fails. The test checks this.
- Test: "JSON null for a number or boolean field is rejected, never read as 0 or false".
- Failing evidence, before the fix. First run: `sbt "core/testOnly scholarchain.core.LoadManifestContractSpec"` (exit 1):
  `- JSON null for a number or boolean field is rejected, never read as 0 or false *** FAILED ***`
  `r.isLeft was false tables[0].rows was accepted: Right(LoadManifest(... LoadTable(nodes_researcher,1,nodes_researcher,Parquet,List(bucket),0, ...` (rows read as 0)
- The first run stopped at the first case, so I changed the assertion to collect every accepted case. Second run, same command (exit 1):
  `List("tables[0].rows", "tables[0].columns[1].nullable", "tables[0].columns[0].nullable") was not empty accepted with a JSON null: tables[0].rows, tables[0].columns[1].nullable, tables[0].columns[0].nullable`
  `Tests: succeeded 38, failed 1`
  - `schemaVersion`, `formatVersion` and `provenance.schemaVersion` were already rejected, safe by accident, as the review predicted.
- Passing evidence, after the fix. Same command (exit 0): `- JSON null for a number or boolean field is rejected, never read as 0 or false` / `Tests: succeeded 39, failed 0`.

F3: "." segment in outputRoot
- Rule: a "." segment in the percent-decoded path of `outputRoot` is rejected (InvalidValue, "must not contain a '.' segment"), the same as ".." and empty segments.
  - Because the path is decoded first, `%2e` is caught too. Names such as `.run` or `run.v1` stay valid.
- Test: "outputRoot with a '.' segment is rejected, also when percent-encoded".
- Failing evidence, before the fix: `sbt "core/testOnly scholarchain.core.LoadManifestContractSpec"` (exit 1): `- outputRoot with a '.' segment is rejected, also when percent-encoded *** FAILED *** ... was false List()`.
- Passing evidence: see the final run below.

F5a: user-info and authority in outputRoot
- The rule follows the existing OutputSchemes logic (s3, s3a, file).
  1. User-info is rejected for every scheme: `getRawUserInfo != null`, or `@` in the raw authority. This is checked first, and the error message never echoes the value, which may hold credentials.
  2. For s3 and s3a, the raw authority must be exactly a plain bucket name:
     - matches `[a-z0-9][a-z0-9.-]{1,61}[a-z0-9]` (3 to 63 characters, lower case);
     - no `..`;
     - not shaped like IPv4 (`n.n.n.n`).
     This also rejects a port, upper case and underscores.
  3. For file, there must be no authority at all. Only `file:/p` and `file:///p` are allowed. `file://host/...`, `file://localhost/...` and `file://C:/...` are rejected.
  - Bucket prefixes and suffixes reserved by AWS (for example `xn--`, `-s3alias`, `--x-s3`) are not checked.
- Test: "outputRoot rejects user-info, ports, non-bucket authorities and file hosts".
- Failing evidence, before the fix: same run (exit 1): `- outputRoot rejects user-info, ports, non-bucket authorities and file hosts *** FAILED *** ... was false List()`.

F5b: table paths are disjoint
- Rule: only paths that already pass `relativePath` are compared. Each comparison uses a location key, built per segment: Unicode NFC, then `toLowerCase(Locale.ROOT)`, then trailing `.` characters removed. On that key, a table path is rejected (InvalidValue at `tables[i].path`) when:
  - it equals, is nested inside, or contains another table's path. The error is reported on both tables.
  - it equals, contains, or is nested inside `runRecordPath`.
  - any of its segments is `_RUN.json`, in any case or trailing-dot variant, at any depth.
  - `.`, `..`, empty segments, `%`, `\`, `:`, `?` and `#` were already rejected by `relativePath`, so no other path tricks remain.
- Accepted: siblings such as `out/a` and `out/b`, and plain string prefixes such as `nodes_researcher` and `nodes_researcher_2`.
- Test: "table paths are disjoint from each other and from the run record".
- Failing evidence, before the fix: same run (exit 1): `- table paths are disjoint from each other and from the run record *** FAILED ***` / `Tests: succeeded 39, failed 3`.

Final targeted run after all fixes: `sbt core/scalafmt core/Test/scalafmt "core/testOnly scholarchain.core.LoadManifestContractSpec"` (exit 0). All four new tests passed: `Tests: succeeded 42, failed 0, canceled 0, ignored 0, pending 0` / `All tests passed.`

Final check, per the human's updated instruction. Before running it I confirmed that no sbt or java process was running. I did not run `sbt check`.
- Command: `sbt quick` (exit 0).
- Result lines:
  - `[success] Total time: 7 s` (Test/compile)
  - AdversarialLoadManifestSpec: `Tests: succeeded 31, failed 0, canceled 0, ignored 5, pending 0`
  - PipelineSpec: `Tests: succeeded 38, failed 0, canceled 0, ignored 0, pending 0`
  - `[success] Total time: 727 s (0:12:07.0)`
- testQuick re-ran only those two suites. LoadManifestContractSpec had already passed in the run above.
- The Spark PipelineSpec export test still passes with the new rules, so the manifests Spark actually produces are still valid.

Other commands I ran: git status/diff (no changes outside modules/core), tasklist process checks, and read-only greps.

WIRE FORMAT: unchanged. Field names, types, FormatName/manifestFormat and versions are the same, and the writers are uPickle's originals. The round-trip and frozen hand-written manifest tests pass.
- Previously valid manifests that are now rejected: yes, but only these:
  1. A JSON null in rows, nullable, schemaVersion or formatVersion. Before, these read as 0 or false.
  2. An outputRoot with user-info, a port, a bucket name that is not plain (upper case, underscores, legacy names, IPv4 shape), a file host or authority, or a "." segment.
  3. Table paths that are equal, nested or containing (ignoring case and trailing dots), or that alias `_RUN.json` or `runRecordPath`.
- A manifest written by the current Spark producer is not affected: its root is `File.toURI` with no authority, or the given URI, and its table paths are distinct table names. The new rules apply on read as well, because `LoadManifest.read` validates.

KNOWN LIMITATIONS (not fixed, as instructed):
- Column names that differ only in case (AdversarialLoadManifestSpec "column names differing only in case", still ignored).
- Duplicate JSON keys are not rejected on read (the last key wins), still ignored.
- Invisible Unicode in token-checked evidence IDs (AdversarialGraphIdSpec:147).
- D7: an empty table (rows = 0) is not required to have fingerprint 0, still ignored.
- Also open:
  - Case folding uses Locale.ROOT lowercase plus NFC, not full Unicode case folding or NFKC.
  - `Provenance.schemaVersion` null relies on version validation, not on a strict reader.
  - Reserved AWS bucket prefixes and suffixes are not checked.

ROUTED OUT:
- test-engineer (tests/**):
  - Un-ignore AdversarialLoadManifestSpec `:275` (user-info or file host) and `:333` (disjoint paths). Both should now pass under the rules above.
  - Add adversarial tests for F1 (primitive nulls) and F3 ("." in outputRoot).
- orchestrator or human: decide the remaining known limitations listed above.

BLOCKED-ON: sbt check marker (owner: human; the human replaced sbt check with sbt quick for this phase)
