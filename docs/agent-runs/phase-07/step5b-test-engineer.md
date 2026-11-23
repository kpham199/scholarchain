## Phase 7 Step 5: test-engineer report

1. **STATUS:** COMPLETE for the requested tests. Test work is in `tests/**` only. I made no production edits and no commits, and nothing calls AWS. I did not run `sbt check` or `sbt quick`, as you instructed.
BLOCKED-ON: sbt check marker (owner: human; replaced by sbt quick for this phase)

2. **REQUEST:** Add adversarial tests for the Phase 7 core load-manifest contract (F1, F3, F5) and for storage (dirty-run guard, Neptune IDs and evidence, the read-only guard, vectors, DynamoDB, manifest tampering). Un-ignore the two fixed core tests.

3. **FILES CHANGED** (all inside `tests/**`):
- Modified: `C:\Users\kalvi\scholarchain\tests\src\test\scala\AdversarialLoadManifestSpec.scala`
- Created:
  - `C:\Users\kalvi\scholarchain\tests\src\test\scala\StorageAdv.scala` (shared helpers: the `NeptuneWorld` and `VectorWorld` in-memory worlds, and counting `NonFake*` port wrappers that deliberately do not extend `LocalFake`)
  - `C:\Users\kalvi\scholarchain\tests\src\test\scala\AdversarialLoadGuardSpec.scala`
  - `C:\Users\kalvi\scholarchain\tests\src\test\scala\AdversarialNeptuneSpec.scala`
  - `C:\Users\kalvi\scholarchain\tests\src\test\scala\AdversarialGraphReadSpec.scala`
  - `C:\Users\kalvi\scholarchain\tests\src\test\scala\AdversarialVectorSpec.scala`
  - `C:\Users\kalvi\scholarchain\tests\src\test\scala\AdversarialDynamoSpec.scala`

4. **COMMANDS RUN:** before each sbt command I ran `tasklist | grep -i -E "java|sbt"`. It printed nothing each time.
- `sbt -batch -no-colors "tests/Test/compile"`: exit 1. `value validate is not a member of scholarchain.core.LoadManifest`, so the extension import was missing. I added `import scholarchain.core.Validation.validate` with sed.
- `sbt -batch -no-colors "tests/Test/compile"`: exit 0. `[success] Total time: 32 s`
- `sbt -batch -no-colors "tests/testOnly <the six specs>"`: exit 1. This was the verification run, with every FINDING test temporarily switched to `test`.
  - `Tests: succeeded 81, failed 9, canceled 0, ignored 3, pending 0`
  - All 8 FINDING tests failed as expected, plus one unexpected failure (the F1 wrong-types test, finding 9).
- I set them back to `ignore` with sed and edited the F1 wrong-types test to `ignore`.
- `sbt -batch -no-colors "tests/Test/scalafmt" "tests/Test/scalafmtCheck" "tests/testOnly <the six specs>"`: exit 0.
  - `scalafmt: Reformatted 7 Scala sources`, then `[success]` for scalafmtCheck
  - `Suites: completed 6, aborted 0`
  - `Tests: succeeded 81, failed 0, canceled 0, ignored 12, pending 0`
  - `All tests passed.`
  - `[success] Total time: 33 s, completed Nov 22, 2026, 4:29:30 AM`
- Other commands: read-only grep, sed and git status/diff, plus perl to restore `\uXXXX` escapes. The Write tool had decoded them into raw characters; the files are now pure ASCII.
- One heredoc write was blocked by `guard-dangerous.sh` as a "secret read" false positive. I wrote that file with the Write tool instead and did not retry the heredoc.

5. **TESTS:** `sbt "tests/testOnly scholarchain.adversarial.AdversarialLoadGuardSpec scholarchain.adversarial.AdversarialNeptuneSpec scholarchain.adversarial.AdversarialGraphReadSpec scholarchain.adversarial.AdversarialVectorSpec scholarchain.adversarial.AdversarialDynamoSpec scholarchain.adversarial.AdversarialLoadManifestSpec"`. **PASS:** 81 succeeded, 0 failed, 12 ignored. The 12 ignored are the 9 findings below plus the 3 known-limitation tests in AdversarialLoadManifestSpec. `sbt check` was NOT RUN, per instruction.

**Tests added, by name and what each attacks:**

A. Core contract, in AdversarialLoadManifestSpec. Both un-ignored tests now pass:
- "outputRoot with user-info or a file host is rejected" (was about line 275; F5a).
- "table paths are disjoint and never alias runRecordPath" (was about line 333; F5b).

New:
- "F1: JSON null in formatVersion, schemaVersion, rows or nullable is rejected on read": null in formatVersion, `tables[0]/[3].schemaVersion`, `tables[0]/[2].rows`, three `columns[i].nullable`, `provenance.schemaVersion`, and neptune `directed` on an edge.
- "PENDING domain-engineer: wrong JSON types in rows, nullable, versions are rejected" (IGNORED, finding 9): string, float and boolean type confusion.
- "F3: a '.' segment in outputRoot is rejected, also when percent-encoded": `/./`, a trailing `/.`, `%2e`, `%2E` and `.%2f`, under s3, s3a and file.
- "F3: dotted names such as '.run' and 'run.v1' stay valid outputRoot segments": guards against over-rejection.
- "F5a: user-info in any form, ports, odd bucket names and file hosts are rejected": also checks that the error message never echoes the user-info.
- "F5b: table paths aliasing by case, trailing dots or _RUN.json at depth are rejected"

B1. AdversarialLoadGuardSpec:
- "dirty-run refusal: no near-miss code version is clean, and production refuses each": 24 variants, all refused with zero writes on both loaders: `-dirty`, `-DIRTY`, double `-dirty`, upper-case and mixed-case hex, 41 and 6 characters, space, newline, tab, CRLF, NBSP and ZWSP padding, Arabic-Indic, full-width and math-bold digits, full-width hex letters, an empty string, `unknown`, `uncommitted`, null.
- "dirty-run refusal: the reason is DirtyCodeVersion or a codeVersion validation error"
- "local-fake test mode admits only '<hex>-dirty' and nothing else, even with all fakes"
- "local-fake test mode with any non-fake port is refused before the port is touched": every port position of both loaders (objects, bulk, kv, source, vectors, embedder) gives `UnsafeTestMode`, and the port records zero calls.
- "no SDK adapter class carries the LocalFake marker"
- "manifest tampering: a Neptune manifest failing core validation causes zero writes" and "... a vector manifest ...": 13 tamperings each. The fakes record 0 puts, 0 conditions, 0 bulk requests, 0 vector puts and 0 embed calls.
- "manifest tampering: JSON the core reader rejects is refused by admitJson": F1 nulls, a swapped target, a dirty or upper-case codeVersion, a credential root.
- "manifest tampering: a row count that disagrees with the source is refused before writes"
- "a manifest for another target is refused by each loader before writes"

B2. AdversarialNeptuneSpec:
- "ID equality: every vertex and coauthor edge ID in the CSV text is the export ID verbatim": the rendered CSV is parsed back with RFC 4180 rules.
- "ID equality: IDs with CSV metacharacters survive the CSV round trip unchanged": `,` and `"` inside a dblp work ID.
- "tampered vertex IDs (case, padding, other kind, lookalike) are rejected, never loaded"
- "tampered edge endpoints are rejected as malformed or dangling, never loaded"
- "tampered COAUTHORED_WITH edge IDs are rejected as malformed"
- "forged evidence: a work ID that is not a Work vertex of the load is rejected"
- "forged evidence: non-work evidence kinds are rejected"
- "forged evidence: an empty or null evidence list is rejected"
- "forged pairs: a self-loop and a reversed pair are rejected"
- "forged attributes: count < 1, inverted years and a bad window are rejected"
- "a replayed COAUTHORED_WITH row (duplicate edge ID) is rejected in every copy"
- "loader: a forged coauthor edge is absent from the staged CSV and present in the report"
- IGNORED (findings 1 to 3):
  - "FINDING storage-engineer: duplicated evidence or a count above the evidence is rejected"
  - "... a coauthor edge ID replayed onto another pair is rejected"
  - "... edges whose endpoints have the wrong vertex label are rejected"

B3. AdversarialGraphReadSpec:
- "write-clause guard: case, comment and whitespace tricks are still detected": 18 queries, covering mixed case, `/* */` and `//` comments, `/**/` gluing, tab, CRLF, VT, NBSP, U+2028, `CALL{}`, UNWIND...CREATE, FOREACH, LOAD CSV, `;CREATE`, UNION...DELETE, DROP.
- "every closed template is read-only and contains no literal into which a value could fall"
- "a parameter value containing Cypher stays a parameter and never enters the query": the query text is the template byte for byte, and the payload is unchanged in the JSON parameters.
- "the caller cannot set or override the row limit under any key spelling": `limit`, `LIMIT`, `Limit`, `limit `, and misspelled ID keys. The port is never called.
- "the row limit is enforced on the result even when the port ignores LIMIT": 1000 rows truncated to 3 in order, non-object padding, and a non-array result.
- "the reader endpoint can never be the writer endpoint"

B4. AdversarialVectorSpec:
- "long text: the verbatim text in another metadata column, or the text column, is rejected"
- "oversized metadata: long filterable value, huge evidence list, too many keys are rejected"
- "duplicate keys across batches: every copy is rejected and none is written": copies at positions 0 and 4 with batch size 2.
- "a summaryId that disagrees with kind, window or entityId metadata is rejected": 12 cases.
- "evidenceIds with forged prefixes are rejected before any write": 14 forged IDs, each alone and mixed with a valid ID, plus an empty list.
- "reserved metadata keys from the export never override the loader's values": textKey, textSha256, runId.
- IGNORED (findings 4 to 6):
  - "FINDING storage-engineer: altered copies of the text in any metadata key are rejected"
  - "... a vector rejected for metadata bounds writes no text object"
  - "... the same vector key in two tables of one load is rejected"

B5. AdversarialDynamoSpec. The race tests use a `RacingKv` that commits the other writer between this writer's read and its conditional put.
- "race: EvidenceBundle writers with the same ID and different content; the loser conflicts"
- "race: identical EvidenceBundle content from two writers is an idempotent skip"
- "race: ArtifactRegistry writers with the same (runId, key) and different hashes conflict"
- "race: two RunLedger starts for one run and table with different content; one conflicts"
- "race: two QuerySession updates from the same version; the second never overwrites"
- "same runId with a different table fingerprint: Neptune reload is a conflict, no writes": S3 objects, DynamoDB items and bulk requests are all unchanged.
- "same runId with a different table fingerprint: vector reload is a conflict, no writes"
- "same runId: a STARTED entry is never resumed with different table content"
- "EvidenceBundle overwrite attempts all conflict and leave the stored item unchanged"
- IGNORED (findings 7 and 8):
  - "FINDING storage-engineer: same-run EntityLinkCache writes with different targets conflict"
  - "... a stored bundle that does not match its sha256 is refused"

6. **PROVENANCE:**
- **Inputs read:**
  - phase-07 `step1-domain-engineer.md`, `step3b-domain-engineer-config.md`, `step4-storage-engineer.md`, `step5a-build-engineer-tests-dep.md`
  - storage main: `LoadGuard`, `Errors`, `Rows`, `Neptune`, `GraphRead`, `Vectors`, `Dynamo`, `ObjectStore`, `Retry`
  - storage test: `Fakes`, `StorageFixtures`, and the contract specs
  - core: `GraphIds`, `Ids`, `Records` (Provenance, EvidenceItem), `LoadManifest`
  - spark: `CoauthorGraph.scala:162-168`, `Pipeline.scala:129` and `:532`
- **Fixtures:** all data is synthetic, from `StorageFixtures` (dummy config, the 123456789012 account, `.invalid` hosts, synthetic IDs) and the existing AdversarialLoadManifestSpec fixtures.
- **Determinism:** FixedClock, zero jitter, RecordingSleeper. No network, AWS or wall clock.
- **Logs:** in the scratchpad, `C:\Users\kalvi\AppData\Local\Temp\claude\34076d5e59219357\148064fc-3f11-4488-844d-028e8c55d5b2\scratchpad\t2.log`, `t3.log` (the verification run with the findings enabled) and `t4.log` (the final run).

7. **DEFECTS FOUND.** Every one was confirmed failing in the t3.log run and is now ignored with a FINDING comment that names the owner.
1. **MEDIUM, storage-engineer, NeptunePlanner.coauthorEvidence.** Test: "FINDING storage-engineer: duplicated evidence or a count above the evidence is rejected".
   - What happens: workIds `[w1, w1]` with count 2, and `[w1]` with count 5, are both loaded. Evidence: `p.rejected ... was false duplicated work ID, count 2: List()`.
   - Why it matters: Spark builds workIds with `collect_set`, and its invariant is weight == size(workIds) (`CoauthorGraph.scala:162-168`, `Pipeline.scala:129`).
2. **MEDIUM, storage-engineer.** Test: "FINDING storage-engineer: a coauthor edge ID replayed onto another pair is rejected".
   - What happens: when two rows swap their edge IDs, both load. Evidence: `Set((cae:2a30..., rid:orcid:0000-0002-1825-0097, rid:sc:552a...), ...) contained (cae:2a30..., ...)`.
   - Cause: the edgeId is only shape-parsed and never recomputed as `CoauthorEdgeId.of(a, b, window, graph.policyVersion)`.
   - Fix may need spark-engineer to carry `graph.policyVersion` in the manifest provenance.
3. **MEDIUM, storage-engineer, NeptunePlanner.plan (`allVertexIds.contains`).** Test: "FINDING storage-engineer: edges whose endpoints have the wrong vertex label are rejected".
   - What happens: a COAUTHORED_WITH edge between two Work vertices is loaded. Evidence: `... was true COAUTHORED_WITH between two Work vertices was loaded; rejected=List()`.
4. **LOW-MEDIUM, storage-engineer, VectorMetadata.errors.** Test: "FINDING storage-engineer: altered copies of the text in any metadata key are rejected".
   - What happens: the 600-character text, with a trailing space, upper-cased, trimmed, or as an array element, is stored as metadata. Evidence: `List("trailing space", "upper case", "trimmed", "array element") was not empty`.
   - Cause: the only check is exact equality with the text.
5. **LOW, storage-engineer, VectorLoader.storeTexts.** Test: "FINDING storage-engineer: a vector rejected for metadata bounds writes no text object".
   - What happens: a semantic-context text object is written before the metadata-bounds rejection. Evidence: `noTextObject(...) was false orphan text object: List(semantic-context/researcher-profile-v1/...)`.
6. **MEDIUM, storage-engineer, VectorLoader.candidates.** Test: "FINDING storage-engineer: the same vector key in two tables of one load is rejected".
   - What happens: duplicates are detected per table only, so the same key in two tables of one load is written. Evidence: `0 did not equal 2 List()`.
7. **MEDIUM, storage-engineer, EntityLinkCache.put.** Test: "FINDING storage-engineer: same-run EntityLinkCache writes with different targets conflict".
   - What happens: a same-run write with a different targetId is silently skipped. Evidence: `reported as Right(SkippedSameRun)`.
   - This contradicts the intended behavior asserted in `modules/storage` DynamoContractSpec, so it needs a design decision.
8. **LOW, storage-engineer, EvidenceBundles.get and put.** Test: "FINDING storage-engineer: a stored bundle that does not match its sha256 is refused".
   - What happens: the stored sha256 is never checked against the stored bundle, so an altered bundle is returned as authentic. Evidence: `got.isLeft was false altered bundle returned as authentic: Right(Some((EvidenceBundle(1,b-tamper,...,0.99,...`.
9. **LOW-MEDIUM, domain-engineer, LoadManifest StrictPrimitives.** Test: "PENDING domain-engineer: wrong JSON types in rows, nullable, versions are rejected".
   - What happens: the lenient uPickle forms are still accepted. `"formatVersion": "1"`, `1.5` (silently truncated to 1), `"rows": "1015"` and `"nullable": "false"` are read. Evidence: `List("formatVersion=\"1\"", "formatVersion=1.5", "rows=\"1015\"", "nullable=\"false\"") was not empty`.
   - The null cases (F1 proper) are all rejected, and that test passes.

**Still ignored (known limitations, left as instructed):**
- AdversarialLoadManifestSpec:
  - "PENDING domain-engineer: column names differing only in case are rejected"
  - "PENDING domain-engineer: an empty table must have fingerprint 0" (D7)
  - "PENDING domain-engineer: duplicate JSON keys are rejected on read"
- Invisible Unicode (AdversarialGraphIdSpec:147): untouched, still ignored.

8. **ROUTED OUT / BLOCKED-ON:**
- Findings 1 to 8 go to storage-engineer (finding 2 may also need spark-engineer). Finding 9 goes to domain-engineer.
- Finding 7 needs a human or storage-engineer decision first, because the storage contract spec asserts the opposite behavior.
- BLOCKED-ON: sbt check marker (owner: human; replaced by sbt quick for this phase)

9. **RISKS AND FOLLOW-UPS:**
- **LocalFake marker is public.** Any class can mix in `LocalFake`, so a wrapper around a real adapter would count as a fake. The real barrier is `LocalFakeOptIn`, whose constructor is `private[storage]`. That is public in bytecode, so reflection can build one. This is defense in depth only, and I wrote no failing test for it.
- **Guard false positive.** `guard-dangerous.sh` blocked a harmless heredoc as a "secret read". This is the known limitation in docs/agents.md section 10. Owner: factory-engineer, if it recurs.
- **Format hook.** The PostToolUse format hook cannot run because the scalafmt CLI is not on PATH. I formatted with `sbt tests/Test/scalafmt` instead, and scalafmtCheck passed.
- **Next step.** The orchestrator's `sbt quick` will run these suites again. AdversarialLoadManifestSpec changed, so testQuick will re-run it.
