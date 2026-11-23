## 1. STATUS
**COMPLETE** for my own scope. All eight items are done, or deferred with a reason. Every behaviour change has a test in `modules/rag/src/test`, and each test failed against a single-fix mutant. The final clean run (`rag/clean`, `rag/test`, `rag/scalafmtCheck`, `rag/Test/scalafmtCheck`) exited 0: 9 suites, 78 of 78 passed.

`sbt check` was **NOT RUN**, as you instructed. If the SubagentStop hook refuses on a stale marker, that is BLOCKED-ON the orchestrator for the single `sbt check`.

**Heads-up for test-engineer:** `tests/Test/compile` now **fails with 12 errors**. All 12 come from the N1 sealing you asked for, which removed public construction and `copy` of `RenderedDoc` and `EmbeddableDoc`. Section 6 says exactly what to change.

## 2. REQUEST
Phase 8 fix batch in `modules/rag/**` only: TE-1, N1, TE-2, TE-4, TE-5, TE-3, A-1, and the low and minor items TE-6 to TE-9 and N2 to N4. F9 to F12, one-writer-per-index and F13 stay deferred. No commit, and no AWS or Bedrock calls.

## 3. PER ITEM
**Fail-first method.**
- I snapshotted the fixed tree (`scratchpad\r3-fixed\`). Each mutant is one Perl script under `scratchpad\r3-mut\` that reverts exactly one fix; the scripts die if the pattern does not match.
- The runner `scratchpad\r3-mut\run.sh` applies the script and writes the diff against the fixed tree into the log. It then runs `sbt -batch -no-colors "rag/clean" "rag/test"` and restores from the snapshot.
- Every log ends with `== RESTORED (diff -r -q clean)`.
- All logs are `C:\Users\kalvi\AppData\Local\Temp\claude\34076d5e59219357\148064fc-3f11-4488-844d-028e8c55d5b2\scratchpad\r3-mut-<name>.log`.

**Item 1. TE-1: Mirror bypass** (`Permission.scala`, `Chunking.scala`)
- **Change:** `PermissionBasis`, `Chunk`, `LicenseClause`, `GrantRule` and `DenyRule` are now plain `final class`es, not case classes. Their constructors are `private[rag]` (`Chunk`: `private`). Accessors are `val`s, and `equals`, `hashCode` and `toString` are hand-written over the same fields. Scala 3 synthesizes no Mirror for a non-case class, so there is no `fromProduct`, `apply`, `copy` or `unapply`. `LicenseClause`, `GrantRule` and `DenyRule` keep `private[rag] def apply` in their companions, so in-rag fixtures still work.
- **Tests:**
  - `OutsideRagSpec.scala:48` "no Mirror: PermissionBasis, Chunk and the policy rules cannot be built via fromProduct (TE-1)". It checks `summon[Mirror.ProductOf[...]]` for all five types, `summon[...].fromProduct(...)`, a direct `PermissionBasis.fromProduct(...)` and `Chunk.fromProduct(...)`. The control is that `Mirror.ProductOf[SourceGrant]` does type-check.
  - `OutsideRagSpec.scala:28` gains `new LicenseClause`, `new GrantRule` and `new DenyRule` negatives.
  - `GateTypesSpec.scala:41` "no Mirror is synthesized for the gate types, even inside rag (TE-1)".
  - `GateTypesSpec.scala:23` controls: the same constructor calls do type-check inside rag, so each outside negative fails only on access.
  - `GateTypesSpec.scala:52`: value equality is kept.
- **Fail-first:**
  - `r3-mut-TE1a.log` (`PermissionBasis` back to a case class): 2 failed, `(GateTypesSpec.scala:43)` and `(OutsideRagSpec.scala:53)`.
  - `r3-mut-TE1b.log` (`Chunk` back to a case class): 2 failed, `(GateTypesSpec.scala:44)` and `(OutsideRagSpec.scala:62)`.

**Item 2. N1: sealed RenderedDoc and EmbeddableDoc** (`Render.scala`, `VectorDocs.scala`)
- **Sealing:** both are plain `final class`es with `private[rag]` constructors: no public `apply`, `new`, `copy` or Mirror.
  - `RenderedDoc` is built only by `Templates.build`.
  - `EmbeddableDoc` is built only by `EmbeddableDoc.of(RenderedDoc, LicenseManifest)` and `EmbeddableDoc.of(Chunk)`.
  - Both keep a `private[rag] def copy(...)` so rag's own tests can still build inconsistent documents.
- **Gate binding (my addition):** `EmbeddableDoc` carries `private[rag] val gateDigest`, a SHA-256 over the text, the sorted text sources and `permission.asMap` as the gate saw them. `copy` keeps the old digest. `VectorDocPlanner` refuses any document whose current values no longer match, with "text, text sources or permission changed after the permission gate". So even rag-internal code cannot attach other text to a permitted basis by accident.
- **Tests:**
  - `OutsideRagSpec.scala:69` "RenderedDoc and EmbeddableDoc: no apply, new, copy or Mirror outside rag (N1)". It covers `new`, apply-style creator application (with correctly typed arguments), `copy`, Mirror and `gateDigest`. The controls are the `of` entry points.
  - `GateTypesSpec.scala:62` "a document whose text, sources or basis changed after the gate cannot be planned (N1)". A work summary whose text is swapped for abstract-like text plans to `Left(List(<that one error>))`. Changed text sources or a changed basis are also refused, and a change to evidence order alone still plans.
- **Fail-first:**
  - `r3-mut-N1seal.log` (constructors public): `(OutsideRagSpec.scala:76)`.
  - `r3-mut-N1digest.log` (digest check removed): `(GateTypesSpec.scala:72)`. Under that mutant the swapped text planned as `Right(PlannedVector("paper-abstract-v1", "rag:v1:work:...", "An abstract sentence ..."))`.

**Item 3. TE-2: ChunkId recomputed at retrieval** (`VectorDocs.scala`, `Retrieval.scala`)
- **Change:** new shared `RagKeys.chunkKeyErrors(subjectKey, entityId, template, text, provenance)`, the former body of the planner's `chunkErrors`, which now calls it. `Retrieval.accept` calls it for `AbstractChunk` hits with the record's provenance, the loaded text and the metadata `entityId`. A mismatch is a recorded `HitRejection`: "vector key does not match its chunk: ...".
- **Test:** `RetrievalSpec.scala:280` "an abstract-chunk key must be the ChunkId of its text and recorded provenance (TE-2)". The control is an honest chunk. It rejects:
  - a chunk of w1 consistently relabelled as w2;
  - the same with the record's `chunk.workId` rewritten;
  - a bogus `chk:aaaa…` key;
  - other text under the key.
- **Fail-first:** `r3-mut-TE2.log`: `(RetrievalSpec.scala:291)`.

**Item 4. TE-4: duplicate hits** (`Retrieval.scala`)
- **Change:** new `Retrieval.dedupe(index, ranked)` runs after `rank(...).take(topK)` and before acceptance and numbering.
  - If every copy of a key has the same metadata, the first (best-ranked) copy is kept and each extra copy becomes `HitRejection(.., "duplicate hit of a key already returned")`.
  - If the copies' metadata differ, every copy is rejected.
- **Test:** `RetrievalSmokeSpec.scala:252` "a duplicate hit (same key twice) yields one description and a recorded rejection (TE-4)". It uses a duplicating wrapper around the rag-owned in-memory store and checks distinct keys, steps numbered once per document, one recorded rejection, and the conflicting-copy case.
- **Fail-first:** `r3-mut-TE4.log`: `(RetrievalSmokeSpec.scala:262)`.

**Item 5. TE-5: distances** (`Retrieval.scala`, `SemanticContext.scala`)
- **Change:**
  - `accept` rejects `Some(d)` when d is NaN, infinite or `< 0`: "distance d is not a finite number >= 0".
  - `SemanticContext.build` refuses such descriptions.
  - `toJson` writes any non-finite distance as JSON `null`, never as `"NaN"`.
- **Tests:**
  - `RetrievalSpec.scala:313` "a NaN, infinite or negative distance is rejected and recorded (TE-5)". Controls: 0.0, 1e300 and None are accepted.
  - `SemanticContextSpec.scala:147` "a description distance must be finite and >= 0; JSON never carries "NaN" (TE-5)".
- **Fail-first:** `r3-mut-TE5.log` (all three distance checks reverted together, one fix): `(SemanticContextSpec.scala:149)` and `(RetrievalSpec.scala:316)`.

**Item 6. TE-3: revocation, fail closed** (`Permission.scala`)
- **Change:** the policy is now `TextPolicy.Version = "text-permission-policy-v2"`, with the phrase list `TextPolicy.RevocationPhrasesVersion = "revocation-phrases-v1"`.
  - A grant clause (ground or limit) counts only if its field contains none of `TextPolicy.RevocationPhrases`.
  - Matching is case-insensitive (`Locale.ROOT`), after runs of whitespace or `\p{Z}`, NBSP included, are collapsed to one space.
  - A hit makes that source Unknown, with the reason "a quoted field also contains revocation or prohibition language (revocation-phrases-v1): <field>: "<phrase>"".
  - Deny clauses are not weakened.
  - `PermissionBasis.asMap` now also records `permission.revocationPhrases`.
- **Phrase list** (exact, lower case, substring match): `withdraw`, `revoke`, `revocation`, `rescind`, `retract`, `terminated`, `superseded`, `no longer`, `not permitted`, `not allowed`, `not granted`, `not licensed`, `not free`, `not cc0`, `not http://`, `not https://`, `prohibit`, `forbid`, `may not`, `must not`, `shall not`, `cannot`, `without permission`, `all rights reserved`, `do not use`, `do not reuse`, `do not copy`, `do not distribute`, `do not redistribute`.
- **Why these phrases:** none of them occurs in any field the policy quotes in today's committed manifest. The existing negations are not matched:
  - orcid "does not impose", "does not cover", "do not modify", "no unsolicited", "no warranty";
  - openalex "was not read";
  - crossref "do not select abstracts";
  - dblp "without asking permission".
  A test asserts this, and the decisions are unchanged: the `PermissionSpec` positive control stays green. No license term is invented: the list only removes grants.
- **Full-field pinning: not done.** Pinning each field's whole value would also turn any harmless edit (for example a typo fix outside the quote) into Unknown. That goes beyond the human's rule, and it would break test-engineer's ratified oracle ("every quote still present ⇒ Permitted", `AdversarialRagPermissionSpec.scala:80-108`). The human can still choose it.
- **Tests:**
  - `PermissionSpec.scala:114`: "revocation (policy v2): no quoted field of the committed manifest contains a revocation phrase". This is the positive control on the real manifest.
  - `PermissionSpec.scala:133` "revocation (policy v2): a quoted field that also revokes or prohibits fails closed (TE-3)". Four appended revocations, including "UPDATE: the statement above was withdrawn; reuse is NOT permitted." and an NBSP variant, are tried in every quoted field of every source. Each yields Unknown, joint text is refused, and other sources are unaffected. Also: dblp `license_url` "NOT https://creativecommons.org/publicdomain/zero/1.0/" yields Unknown; a revocation in an unquoted field changes nothing; crossref abstracts stay Denied.
- **Fail-first:** `r3-mut-TE3.log`: `(PermissionSpec.scala:148)`.
- **Recorded limitation:** a phrase list detects wording, not meaning. A revocation worded outside the list, or written with homoglyphs, is not detected.

**Item 7. A-1** (`Permission.scala`, doc comments only)
- `LicenseManifest` now states assumption A-1:
  - the field values come only from the committed `datasets/dataset-manifest.yaml` through the config loader, never from user input or retrieved text;
  - rag cannot check this;
  - until core's config loader delivers the fields, the guarantee rests on the caller.
- The `TextPolicy` doc points to it. No core change. There is no behaviour change, so there is no test and no mutant.

**Item 8. Low and minor items**
- **TE-6 (fixed):** `accept` rejects metadata keys outside `RagVectorMetadata.AllKeys`.
  - Test: `RetrievalSpec.scala:322` "metadata outside the rag schema is rejected and recorded (TE-6)".
  - Fail-first: `r3-mut-TE6.log`: `(RetrievalSpec.scala:323)`.
- **TE-7 (fixed):** the record's evidence IDs must be distinct, as well as `evidenceTotal == size`.
  - Test: `RetrievalSpec.scala:333` "a record with duplicate evidence IDs (inflated evidenceTotal) is rejected (TE-7)".
  - Fail-first: `r3-mut-TE7.log`: `(RetrievalSpec.scala:340)`.
- **TE-8 (fixed):** `SemanticContext.build` runs `WindowLabel.parse` on every fact and description window, so `Some("")` and malformed labels are refused and `None` cannot tie with `Some("")`.
  - Test: `SemanticContextSpec.scala:133`.
  - Fail-first: `r3-mut-TE8.log`: `(SemanticContextSpec.scala:138)`.
- **TE-9 (fixed):** new `Chunker.isBlank` treats text made only of whitespace, space separators (U+00A0, U+2007, U+202F), ISO controls or format characters (Cf: U+200B, U+FEFF, U+00AD, U+2060) as blank. The chunk gate and the planner both use it. Normalization is unchanged, so chunk text and chunk IDs of other text do not change.
  - Test: `ChunkingSpec.scala:173`.
  - Fail-first: `r3-mut-TE9.log`: `(ChunkingSpec.scala:184)`.
- **N2 (fixed):** a work summary's `textSources` is now `input.sourceIds`, as for profiles.
  - Tests: `VectorDocsSpec.scala:258` "a work summary is permitted over every input source, not only the work's own (N2)": a run reads dblp and orcid, the work is dblp-only, and a manifest without orcid refuses it. `RenderSpec.scala:72-73` was updated to expect all four sources for every template.
  - Fail-first: `r3-mut-N2.log`: `(RenderSpec.scala:73)` and `(VectorDocsSpec.scala:266)`.
- **N4 (fixed, test robustness):** `OutsideRagSpec` and `GateTypesSpec` reference every guarded type through `classOf[...]` outside string literals, so zinc recompiles them when a guarded type changes. There is no behaviour change, so there is no mutant. Every mutant run used `rag/clean`.
- **N3 (deferred):** rag has no source for its own git commit. That needs a build-info value or a core config key, which belong to build-engineer and domain-engineer. Adding a required `codeVersion` parameter to `plan` would also break every caller for an input nobody can supply yet. Routed out.

## 4. DEFERRED (unchanged, as instructed)
F9, F10, F11, F12, one-writer-per-index, and F13. Also N3 (see item 8).

## 5. REVOCATION POLICY SUMMARY
- Policy version: `text-permission-policy-v2`. Phrase-list version: `revocation-phrases-v1`.
- The phrase list is exactly the one in item 6. Matching is case-insensitive substring matching after whitespace and `\p{Z}` runs are collapsed.
- It applies to grant clauses only. Deny clauses always count.

## 6. INSTRUCTIONS FOR TEST-ENGINEER (tests/** only)
**A. Compile errors to fix first** (`scratchpad\r3-tests-compile.log`, 12 errors, all `[E173] Reference Error`, private[rag]):
1. `RagAdv.scala:195` (`profileDoc`) and `RagAdv.scala:209` (`workDoc`): `EmbeddableDoc(...)` can no longer be constructed. Build the documents through the public path instead: `Templates.researcherProfile(...)` or `Templates.workSummary(...)` with `given InputRun`, then `EmbeddableDoc.of(rendered, manifest)`. Free text with a permitted basis is exactly the N1 bypass, so there is no public replacement.
   - Note for `workDoc`: a work summary now draws its text sources from the input run (N2). It needs every source of `inputRun` to be permitted, and its `permission.sourceIds` is the run's sources, not `List("dblp")`.
2. `AdversarialRagKeySpec.scala:262-267`: `d.copy(subjectKey = ...)` on `EmbeddableDoc`. There is no public `copy`. Either replace the cases with `assertDoesNotCompile("d.copy(subjectKey = ...)")`, or build invalid subjects through rendered rows (for example a different window or entity).
3. `AdversarialRagPermissionSpec.scala:250` and `:252`: `doc.copy(permission = ...)` and `doc.copy(textSources = Nil)`. Replace them with `assertDoesNotCompile`. The planner re-checks remain covered inside rag (`VectorDocsSpec`, `GateTypesSpec`).
4. `AdversarialRagPermissionSpec.scala:288` (and the `rendered.copy` calls at `:304-305`): `RenderedDoc(...)` and `copy`. Use `Templates.workSummary(...)` under a `given InputRun` whose `sourceIds` are `List("dblp", "orcid")`. Its `textSources` are then `dblp, orcid`. For the "unlisted" or empty cases, use an input run that includes an unlisted source, or drop them as no longer constructible.
5. `AdversarialRagContextSpec.scala:166`: `d.copy(fields = ...)` on `RenderedDoc`. A caller can no longer forge `derived = true`. Replace with `assertDoesNotCompile("""d.copy(fields = Nil)""")`. `GraphFact.fromDoc` still drops derived fields.
- **Policy version:** `TextPolicy.Version` is now `"text-permission-policy-v2"`. The `"text-permission-policy-v1"` literal in `AdversarialRagPermissionSpec.scala:226/229` is inside `assertDoesNotCompile`, so it is harmless.
- **Your field-mutation oracle** (`AdversarialRagPermissionSpec.scala:80-108`): I checked it. No mutation that keeps every quote introduces a revocation phrase, so it should stay green.

**B. Ignored tests to re-enable** (the `ignore(` line, then the test name). They should pass once section A compiles:
- `AdversarialRagChunkingSpec.scala:153`: "FINDING rag-engineer: unspecified, safe outcome asserted: text of only no-break spaces or zero-width/format characters is refused as blank" (TE-9).
- `AdversarialRagChunkingSpec.scala:275`: "FINDING rag-engineer: a Chunk cannot be fabricated outside rag through a Mirror (type-check)" (TE-1).
- `AdversarialRagContextSpec.scala:255`: "FINDING rag-engineer: unspecified, safe outcome asserted: a fact with an empty or malformed window label is refused, so order stays total" (TE-8).
- `AdversarialRagKeySpec.scala:219`: "FINDING rag-engineer: an abstract-chunk key that is not the ChunkId of its work, text and provenance is rejected (F7 for chunks)" (TE-2). It relies on `workDoc(w1)` from section A item 1. `chunkHit` keeps the same 10 metadata keys, so the TE-6 check does not interfere.
- `AdversarialRagPermissionSpec.scala:141`: "FINDING rag-engineer: unspecified, safe outcome asserted: a field that keeps the quote but adds a revocation is not Permitted" (TE-3).
- `AdversarialRagPermissionSpec.scala:312`: "FINDING rag-engineer: a PermissionBasis cannot be fabricated outside rag through a Mirror (type-check)" (TE-1; all four snippets).
- `AdversarialRagRetrievalSpec.scala:125`: "FINDING rag-engineer: unspecified, safe outcome asserted: metadata outside the 10-key rag schema is rejected and recorded" (TE-6).
- `AdversarialRagRetrievalSpec.scala:207`: "FINDING rag-engineer: unspecified, safe outcome asserted: a record with duplicate evidence IDs (inflated evidenceTotal) is rejected" (TE-7).
- `AdversarialRagRetrievalSpec.scala:274`: "FINDING rag-engineer: unspecified, safe outcome asserted: a duplicate hit (same key twice) yields one description and a recorded rejection" (TE-4).
- `AdversarialRagRetrievalSpec.scala:314`: "FINDING rag-engineer: unspecified, safe outcome asserted: a hit with a NaN, infinite or negative distance is rejected and recorded" (TE-5).
- `AdversarialRagRetrievalSpec.scala:325`: "FINDING rag-engineer: a context built from accepted hits keeps distance a finite number or null (NaN is rendered as the string "NaN")" (TE-5).

**Keep ignored:** `AdversarialRagChunkingSpec.scala:247` (F9, deferred).

**C. Suggested new adversarial cases** (N1, N4):
- `assertDoesNotCompile` for `EmbeddableDoc`/`RenderedDoc` `copy`, `new` and Mirror.
- Reference the guarded types with `classOf[...]` in the ragadv type-check suites (N4 for `tests/**`).

## 7. COMMANDS RUN (exit codes)
`tasklist | grep -i -E "java|sbt"` printed nothing (grep exit 1) before every sbt call.

| Command | Exit | Result / log |
|---|---|---|
| `sbt -batch -no-colors "rag/scalafmt" "rag/Test/scalafmt" "rag/test"` | 0 | 78 of 78 passed (`r3-first.log`) |
| `run.sh TE1a Permission.scala` (mutant, `rag/clean` + `rag/test`) | sbt 1 | 76 passed, 2 failed, restored (`r3-mut-TE1a.log`) |
| `run.sh TE1b Chunking.scala` | sbt 1 | 76 passed, 2 failed, restored |
| `run.sh N1seal Render.scala VectorDocs.scala` | sbt 1 | 77 passed, 1 failed, restored |
| `run.sh N1digest VectorDocs.scala` | sbt 1 | 77 passed, 1 failed, restored |
| `run.sh TE2 Retrieval.scala` | sbt 1 | 77 passed, 1 failed, restored |
| `run.sh TE3 Permission.scala` | sbt 1 | 77 passed, 1 failed, restored |
| `run.sh TE4 Retrieval.scala` | sbt 1 | 77 passed, 1 failed, restored |
| `run.sh TE5 Retrieval.scala SemanticContext.scala` | sbt 1 | 76 passed, 2 failed, restored |
| `run.sh TE6 Retrieval.scala` | sbt 1 | 77 passed, 1 failed, restored |
| `run.sh TE7 Retrieval.scala` | sbt 1 | 77 passed, 1 failed, restored |
| `run.sh TE8 SemanticContext.scala` | sbt 1 | 77 passed, 1 failed, restored |
| `run.sh TE9 Chunking.scala` | sbt 1 | 77 passed, 1 failed, restored |
| `run.sh N2 Render.scala` | sbt 1 | 76 passed, 2 failed, restored |
| `sbt -batch -no-colors "tests/Test/compile"` | 1 | 12 compile errors, all N1 (`r3-tests-compile.log`) |
| `sbt -batch -no-colors "rag/clean" "rag/test" "rag/scalafmtCheck" "rag/Test/scalafmtCheck"` | 0 | Suites 9, Tests 78 passed, 0 failed, both format checks succeeded, no warnings (`r3-final.log`) |

**Notes on commands:**
- **First mutant attempt:** a `for` loop that ran `run.sh` through a shell variable was blocked by the guard, which could not resolve the script path. Nothing ran. I re-ran it with the literal path.
- **Guard false positives:** two heredoc appends to test files were blocked as secret reads. Nothing ran; I used the Edit tool instead.
- **Other tools:** `perl` (mutant scripts and two in-place edits), `cp`, `diff -r -q`, `sed`, `grep`, `git status --short`, `python3 --version` (not installed).

**TESTS:** `sbt -batch -no-colors "rag/clean" "rag/test" "rag/scalafmtCheck" "rag/Test/scalafmtCheck"`: **PASS** (78 of 78). `sbt check`: NOT RUN, per your instruction.

## 8. FILES CHANGED
All are under `C:\Users\kalvi\scholarchain\modules\rag\src\`. The module is still untracked, and `git status --short` shows nothing new outside `modules/rag`.
- **main\scala, modified:** `Permission.scala`, `Chunking.scala`, `Render.scala`, `VectorDocs.scala`, `Retrieval.scala`, `SemanticContext.scala`.
- **test\scala, created:** `GateTypesSpec.scala`.
- **test\scala, modified:** `OutsideRagSpec.scala`, `PermissionSpec.scala`, `RetrievalSpec.scala`, `RetrievalSmokeSpec.scala`, `SemanticContextSpec.scala`, `ChunkingSpec.scala`, `VectorDocsSpec.scala`, `RenderSpec.scala`.

## 9. PROVENANCE
- **Models:** none called. The stub `EmbeddingVersion` is `stub-sha256-v1`, and the labelled FAKE embedder is `FAKE-hashed-bag-of-words-v1`.
- **Versions:**
  - policy: `text-permission-policy-v2` (was v1) with `revocation-phrases-v1`;
  - templates: `*-tpl-v1`;
  - chunk policy: `chunk-policy-v1`, normalization `whitespace-collapse-v1` (unchanged);
  - record: `scholarchain-rag-doc-record-v1`;
  - context: `scholarchain-semantic-context-v1`.
- **Fixtures:** `RagFixtures`, the SYNTHETIC source `fixture-synthetic`, and the real `datasets/dataset-manifest.yaml` (`manifest_date` 2026-11-20, read only).

## 10. ROUTED OUT
- **domain-engineer:** deliver the manifest license fields (`license_*` per source, plus path and `manifest_date`) through the core config loader as a typed value. That would let A-1 be enforced rather than assumed. Optionally, a core config key for rag's code version (N3).
- **build-engineer:** a build-info value for the rag module's git commit, so that `plan` can record rag's own code version (N3).
- **test-engineer:** section 6.
- **infra-engineer** (carried over): mark `docRecord` non-filterable on all five indexes.
- **storage-engineer** (carried over): the production write path for `PlannedVector`.

## 11. BLOCKED-ON
None in my scope. If the SubagentStop marker is stale, that is BLOCKED-ON the orchestrator for the single `sbt check`.

## 12. RISKS AND FOLLOW-UPS (for the human)
- **The revocation detector is a phrase list (fail closed only for listed wording).** The alternative is pinning each quoted field's full value, which fails closed on any edit. I did not pin, for the reasons in item 6. The human decides.
- **The N1 sealing breaks test-engineer's `RagAdv` document helpers.** Their adversarial suites must build documents through `Templates` plus `EmbeddableDoc.of`. This is intended: any public way to pair free text with a permitted basis is the bypass.
- **N2 is more conservative.** A work summary is now refused unless every source the input run read is permitted. Today all four real sources are permitted, so there is no change in outcomes.
- **`private[rag]` is package-level.** Code compiled into package `scholarchain.rag` from another module could still reach the constructors. No other module does today, and code review covers it.
