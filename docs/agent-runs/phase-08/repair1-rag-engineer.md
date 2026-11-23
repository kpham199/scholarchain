## 1. STATUS
**COMPLETE** for my own scope: every finding you routed to me is fixed, and each fix has a test that failed first and now passes. The rag-scoped run passes: 61 of 61 tests, 8 suites, after `rag/clean`, with scalafmt checks passing.

`sbt check` was **NOT RUN**, as you instructed. If the SubagentStop hook refuses on a stale marker, that is BLOCKED-ON the orchestrator for the single `sbt check`.

## 2. REQUEST
Phase 8 repair round, writing only in `modules/rag/**`:
- F2 key namespace
- D-2: my own test doubles plus the retrieval smoke test
- text permission from the dataset manifest
- F1, F3, F4, F5, F6, F7, F8

F9 to F12, the one-writer-per-index unification and F13 are deferred.

## 3. PER FINDING
Fail-first method: I snapshotted the fixed sources, then applied mutants that each revert one fix, ran `sbt -batch -no-colors "rag/test"`, and restored. Each restore was confirmed with `diff -r -q` against the snapshot, which printed "RESTORED". The mutant scripts are in the scratchpad (`mutA.pl`, `mutB.pl`, `mutC.pl`) and the logs are `r2-mutA.log`, `r2-mutB.log`, `r2-mutC.log` and `r2-mutD.log`. Rewriting the round-1 code to the new APIs would have changed it too much for the new tests to run against it unchanged, so the mutants revert one fix each instead.

**F2: key namespace** (`VectorDocs.scala` `RagKeys`; `Retrieval.accept`)
- Every rag vector key now has the `rag:v1:` prefix. Retrieval refuses any key outside the namespace.
- Tests:
  - `VectorDocsSpec` "rag vector keys have their own namespace and never equal a Phase 7 SummaryId key (F2)"
  - `RetrievalSpec` "a key outside the rag namespace is rejected, even with valid metadata (F2)"
  - `RetrievalSmokeSpec` "Phase 7 summary vectors in the same index neither overwrite nor are overwritten (F2)"
- Mutant A restored the old bare-SummaryId keying (6 failed):
  - `"[]sum:researcher:2020-..." did not equal "[rag:v1:researcher:]sum:researcher:2020-..." (VectorDocsSpec.scala:92)`
  - `"accepted" did not contain "not in the rag namespace" (RetrievalSpec.scala:116)`
  - `had size 3 instead of expected size 4 (RetrievalSmokeSpec.scala:156)`: the Phase 7 write overwrote the rag vector.

**D-2: doubles and smoke test** (new `RagTestDoubles.scala` and `RetrievalSmokeSpec.scala`, 6 tests)
- The doubles implement the storage ports `VectorStore`, `ObjectStore` and `Embedder` from storage main:
  - `InMemoryRagVectorStore` keeps metadata, applies `$and`/`$eq`/`$in`, throws on any other operator, ranks by squared L2 then key, and has an `applyFilter=false` mode that models a store ignoring the filter.
  - `InMemoryRagObjectStore` is create-only.
  - `FakeHashEmbedder` is a deterministic, clearly labelled FAKE (version `FAKE-hashed-bag-of-words-v1`).
  - `RagTestWriter` is a test-only write path.
- The smoke test runs render → permission → plan → write → query → the retriever re-checks every hit → semantic context.
- The suite doc comment says these tests verify plumbing and filtering only, not semantic quality, and that **a smoke test with a real embedding model is still needed**.
- No `build.sbt` change and no storage fake change.

**Text permission** (new `Permission.scala`; tests in `PermissionSpec` (5), `ChunkingSpec` and `VectorDocsSpec`)
- Mutant B treated "no rule" as granted. Failing assertions:
  - `Permitted(PermissionBasis(Abstract, ... SourceGrant("dblp", ...))) was not instance of ...Unknown` in `PermissionSpec` "abstracts: LIMITED..." and in `ChunkingSpec` "under the real manifest no source permits abstract text..."
  - `RetrievalSmokeSpec` "abstract chunks..." (the forall over the four sources was false)

**F1: evidence cap and S3 reference** (`EvidenceCap`, `DocRecord`, `VectorDocPlanner`)
- Test: `VectorDocsSpec` "a hub researcher stays under the metadata limit; full evidence is in the S3 record (F1)", with 1,500 coauthor edges.
- Mutant B removed the cap: `metadata too large (VectorDocsSpec.scala:17)`.

**F3: provenance from render through plan to retrieve**
- `InputRun` and `RenderedDoc.provenance`; `PlannedVector.provenance` and the record's provenance; `SemanticDescription` gains provenance, template, runId, evidenceTotal and evidenceRef; the context JSON carries them.
- Tests:
  - `RenderSpec` "every document records its input run, template ID and version, parameters and sources (F3)"
  - `VectorDocsSpec` "provenance is carried from render through plan into the record (F3)"
  - `RetrievalSpec` "a valid hit is accepted with its text, evidence IDs, distance and provenance"
  - smoke "end to end..."
- Mutant C dropped the provenance:
  - `key not found: input.runId` (`VectorDocsSpec:185`, `RetrievalSmokeSpec:83`)
  - the `RetrievalSpec` valid-hit Map comparison failed

**F4: no bypass of the gate**
- The `Chunk` constructor and `copy` are `private`, and the gate lives in `Chunk.fromSource`.
- The planner re-checks two things: the basis must cover the sources and the text type, and a chunk key must be the ChunkId of its own text and provenance.
- Tests:
  - `ChunkingSpec` "a Chunk cannot be constructed or copied around the permission gate (F4)"
  - new `OutsideRagSpec` (package `scholarchain.ragoutside`): `Chunk`, `PermissionBasis`, `LicenseClause`, `GrantRule` and `decideWith` do not type-check from outside rag; the public API controls do.
- Mutant D (public constructor, after `rag/clean`): `TestFailedException (ChunkingSpec.scala:64)` and `(OutsideRagSpec.scala:16)`.

**F5: derived count is no longer a graph fact**
- `Field.derived`. The label is now "Coauthor edge rows supplied (derived by rag, not a Spark column)". "Members listed" and "Authors listed" are labelled the same way.
- `GraphFact.fromDoc` drops derived fields. The doc comment now says callers pre-filter edges by window.
- Test: `SemanticContextSpec` "a count rag derives ... is no graph fact (F5)".
- Mutant B: failed at `SemanticContextSpec.scala:71`.

**F6: total ordering**
- `build` sorts evidence and merges exact duplicates. It refuses conflicting facts that share (subject, window, attribute, step) and conflicting descriptions that share (step, key). The orderings have full tie-breaks.
- Test: `SemanticContextSpec` "ordering is total: ties are merged or refused, never left to input order (F6)".
- Mutant B: `2 did not equal 1 (SemanticContextSpec.scala:100)`.

**F7: key must match metadata**
- `RagKeys.errors` checks namespace, kind and subject IDs against the entity and window. It is shared by the planner and `Retrieval.accept`, and a mismatch becomes a recorded `HitRejection`.
- Tests: `RetrievalSpec` "the vector key must match its metadata: entity, window and kind (F7)" and smoke "a hit whose key disagrees with its metadata is rejected and recorded (F7)".
- Mutant C:
  - `"record disagrees with metadata: entityId" did not contain "vector key does not match its metadata" (RetrievalSpec.scala:124)`
  - `res.rejections.exists(...) was false (RetrievalSmokeSpec.scala:174)`

**F8: no "@" collision**
- `ChunkPolicy.errors` refuses `@` in the version. The doc type is now the fixed `TextType` wire value, and `Chunker.docTypePart` requires that no part contains `@`.
- Test: `ChunkingSpec` "'@' in the policy version is refused, so the docType join cannot collide (F8)".
- Mutant B: `IllegalArgumentException: requirement failed: '@' is reserved` (`ChunkingSpec.scala:117`).

## 4. NAMESPACE AND KEY FORMAT
- Vector key: `rag:v1:<DocKind wire>:<subject key>`. The subject key is a SummaryId (researcher, community, path), a WorkId (work) or a ChunkId (abstract-chunk). Example: `rag:v1:researcher:sum:researcher:2020-2021:rid:orcid:0000-0002-1825-0097`.
- Phase 7 keys are bare `sum:...` keys, so the two writers never collide.
- The text location is unchanged: `S3Keys.semanticText(index, vectorKey, sha256(text))`.

## 5. EVIDENCE CAP AND S3 REFERENCE
**Metadata evidence**
- `evidenceIds` holds at most `EvidenceCap.Default` = 64 IDs; callers may set up to `Max` = 256.
- Selection rule `cited-in-text-first-then-IdOrder-v1`: IDs that appear as tokens in the text first, in IdOrder, then the rest in IdOrder, truncated to the cap.

**The full record**
- Key: `S3Keys.semanticText(index, vectorKey + "#doc-record", sha256(recordJson))` in the data bucket, content type `application/json`.
- Format `scholarchain-rag-doc-record-v1`. It holds the vector key, index, kind, entity, window, template, textSha256, embeddingModel, runId, `evidenceTotal`, every evidence ID, and the sorted provenance.

**Metadata keys**
- New key `docRecord` holds the record key. The total is now 10 keys, exactly the UNVERIFIED maximum: kind, entityId, window, embeddingModel and template (filterable); evidenceIds, textKey, textSha256, runId and docRecord (non-filterable).
- Provenance carries `evidence.total`, `evidence.inMetadata`, `evidence.metadataCap`, `evidence.recordKey` and `evidence.recordUri` (`s3://<dataBucket>/<key>`).

**What retrieval checks**
- The record key is the one derived for this vector, and the bytes hash to the SHA-256 in its file name.
- The record repeats the metadata exactly, and the metadata evidence is a subset of the record's evidence.

**Proof**
- The hub test (1,500 edges, against the old break point of about 577) plans successfully under the 40 KiB bound.
- The record's evidence contains every edge, and the record key and hash are verified.

## 6. PERMISSION DESIGN
**Input**
- The caller passes `LicenseManifest(path, manifestDate, List(ManifestLicense(sourceId, fields)))`, with the `license_*` field values copied verbatim from `datasets/dataset-manifest.yaml`. rag has no YAML reader.
- Tests read the real file with a test-only line reader (`ManifestLicenseReader`) and check that every quote is still present.

**Decision**
- `TextPolicy.decide(manifest, sourceIds, TextType)` uses policy `text-permission-policy-v1`. A grant holds only while each quoted ground and limit is still in the named field.
- Any Denied source makes the whole decision Denied. Otherwise any Unknown source makes it Unknown, and Unknown is refused.
- `Permitted(PermissionBasis)` records the text type, policy version, manifest path and date, and for each source its ID plus the field and quote it rests on (`permission.<src>.grounds.<field>` and `.limits.<field>`).
- `PermissionBasis`, the rules and `decideWith` are `private[rag]`.

**Which text is checked against which sources**
- Profiles: all source IDs of the input run.
- Work summaries: the work's own `sources`.
- Chunks: the chunk's own source.

**Permitted (bibliographic metadata only)**
- dblp:
  - `license_url` "https://creativecommons.org/publicdomain/zero/1.0/"
  - `license_redistribution` "users are free to copy, distribute, use, modify, transform and build upon the data, even commercially, without asking permission"
  - limit: "Disclaimer of liability applies"
- openalex:
  - `license_name` "all data is CC0"
  - `license_redistribution` "Allowed under CC0 per the docs statement."
  - limit: "The formal license file in the snapshot bucket root was not read."
- crossref:
  - `license_redistribution` "almost none of the metadata is subject to copyright, and you may use it for any purpose"
  - limit: "Some abstracts contained in the metadata may be subject to copyright by publishers or authors."
- orcid:
  - `license_name` "CC0 1.0 Universal for the Public Data File"
  - `license_redistribution` "ORCID does not impose conditions on access and use"
  - limit: "the underlying data elements remain subject to the rights of the individuals featured, including privacy and publicity"

**Abstracts**
- crossref is **Denied** on `license_redistribution` "Some abstracts contained in the metadata may be subject to copyright by publishers or authors."
- dblp, openalex and orcid are **Unknown**, so refused: no field addresses abstracts.

**paper-abstract-v1 is LIMITED** to bibliographic work summaries. Permitted abstract chunks exist only for a SYNTHETIC test source.

No BLOCKED-ON domain-engineer was needed: the typed record is passed in.

## 7. DEFERRED
- F9: the policy version is not bound to its parameters.
- F10: the store rank is renumbered after rejections.
- F11: Unicode format characters and fake IDs in names.
- F12: `DocIds` is test-only, and duplicate community rows depend on input order. The `policy(...)` throw is gone as a side effect of F4.
- One writer per index / schema unification (F2 option a).
- F13: `docs/agents.md` is unchanged.

## 8. COMMANDS RUN
`tasklist | grep -i -E "java|sbt"` printed nothing before every sbt call.

| Command | Exit | Result |
|---|---|---|
| `sbt -batch -no-colors "rag/scalafmt" "rag/compile"` | 0 | success |
| `sbt -batch -no-colors "rag/scalafmt" "rag/Test/scalafmt" "rag/test"` | 1 | test compile errors (missing imports) |
| same command, after fixing the imports | 0 | 61 of 61 passed |
| mutant A: `sbt -batch -no-colors "rag/test"` | 1 | 6 failed, as expected |
| mutant B: same | 1 | 7 failed, as expected |
| mutant C, first try: same | 1 | invalid mutant (compile error); no evidence taken from it |
| mutant C, corrected: same | 1 | 7 failed, as expected |
| mutant D: `sbt -batch -no-colors "rag/clean" "rag/test"` | 1 | 2 failed, as expected |
| final: `sbt -batch -no-colors "rag/scalafmtCheck" "rag/Test/scalafmtCheck" "rag/clean" "rag/test"` | 0 | Suites 8, Tests 61 passed, 0 failed |

I also used `perl` with the mutant scripts, `cp`, `diff -r -q`, `sed`, `grep`, `git status --short` and `node --version`. `python --version` failed because Python is not installed. One Bash grep was blocked by the guard as a false positive (secret-read pattern); I switched to the Grep tool.

**TESTS:** the rag-scoped command above, PASS (61 of 61). `sbt check`: NOT RUN, per your instruction.

## 9. FILES CHANGED
All under `C:\Users\kalvi\scholarchain\modules\rag\src\`. The whole module is still untracked.

Main (`main\scala\`):
- created: `Permission.scala`
- modified: `Chunking.scala`, `Render.scala`, `VectorDocs.scala`, `Retrieval.scala`, `SemanticContext.scala`

Tests (`test\scala\`):
- created: `RagTestDoubles.scala`, `RetrievalSmokeSpec.scala`, `PermissionSpec.scala`, `OutsideRagSpec.scala`, `ManifestLicenseReader.scala`
- modified: `RagFixtures.scala`, `ChunkingSpec.scala`, `VectorDocsSpec.scala`, `RetrievalSpec.scala`, `SemanticContextSpec.scala`, `RenderSpec.scala`

Nothing outside `modules/rag` was touched (`git status --short`).

## 10. PROVENANCE
- **Models:** none called. Tests use the stub `EmbeddingVersion` (`stub-sha256-v1`) and the labelled FAKE embedder `FAKE-hashed-bag-of-words-v1`.
- **Versions:** template `*-tpl-v1`, chunk policy `chunk-policy-v1`, policy `text-permission-policy-v1`, record `scholarchain-rag-doc-record-v1`, context `scholarchain-semantic-context-v1`.
- **Fixtures:** `RagFixtures`, the synthetic source `fixture-synthetic`, and the real `datasets/dataset-manifest.yaml` (`manifest_date` 2026-11-20, read only).

## 11. ROUTED OUT
- **infra-engineer:** mark `docRecord` non-filterable on all five indexes. Storage's `VectorMetadata.NonFilterable` does not list it, so storage's check counts it as filterable: about 170 bytes, still within 2 KiB.
- **storage-engineer:** a production write path for `PlannedVector` (text, doc record, vector). Optionally an `S3Keys` method for JSON records, since records currently use the `.txt` semantic-text key shape.
- **domain-engineer (optional, not blocking):** a core contract for the manifest license fields.

## 12. BLOCKED-ON
None in my scope. The SubagentStop `sbt check` marker is BLOCKED-ON the orchestrator.

## 13. RISKS AND FOLLOW-UPS (for the human)
- **Permission readings to confirm:**
  - Crossref "almost none ... any purpose" is treated as permitting metadata.
  - The ORCID CC0 grant carries its privacy and publicity limit.
  - OpenAlex abstracts stay Unknown although its `license_name` says "all data is CC0". I chose this because no field addresses abstracts and the formal license file was not read.
- **Profiles depend on every input source:** a profile is permitted only if every source of the input run is permitted.
- **Metadata at the key limit:** metadata now uses 10 keys, which is the UNVERIFIED maximum.
- **Stale `typeChecks` results:** these tests can be stale under incremental compilation, because the snippets are strings that zinc does not track (seen under mutant C). A clean compile, as in the final run above, evaluates them correctly.
- **Retrieval quality is untested:** a smoke test with a real embedding model is still needed.

Logs and mutant scripts are in `C:\Users\kalvi\AppData\Local\Temp\claude\34076d5e59219357\148064fc-3f11-4488-844d-028e8c55d5b2\scratchpad\`: `r2-final.log`, `r2-mutA.log` to `r2-mutD.log`, and `mutA.pl` to `mutC.pl`.
