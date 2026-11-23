## 1. STATUS
**BLOCKED-ON.** Deliverables 1 to 4 are done. All 36 rag tests pass, and the rag sources pass the scalafmt check. Deliverable 5, the end-to-end retrieval smoke test against the Phase 7 fakes, is not written. Two things block it:
- **build-engineer:** storage's test fakes are not on rag's test classpath.
- **storage-engineer:** `InMemoryVectorStore.query` returns `metadata = Map.empty` and ignores the filter. My retriever correctly rejects every such hit, so even with the classpath fixed the smoke test could only show zero results.

I did not copy the fakes, and I wrote no rag doubles for storage ports. As instructed, `sbt check` was not run (owner: orchestrator; one full check is scheduled). If the SubagentStop hook refuses completion: BLOCKED-ON: sbt check marker (owner: orchestrator; single full check scheduled).

## 2. REQUEST
Phase 8, rag half:
- deterministic templates
- chunking with a permission gate
- embedding versioning and the vector metadata schema
- the semantic-context format
- retrieval smoke tests against the Phase 7 fakes

## 3. FILES CHANGED
All new, all under `C:\Users\kalvi\scholarchain\modules\rag\`. Nothing else was touched; the other entries in `git status` were already there.

Main (`src\main\scala\`):
- `Render.scala`: `DocKind`, `TemplateVersions`, `Field`, `RenderedDoc`, `Fmt`, the Spark row inputs, `TemplateParams`, `Templates`
- `Chunking.scala`: `TextPermission`, `SourceText`, `ChunkPolicy`, `ChunkProvenance`, `Chunk`, `ChunkRefusal`, `Chunker`
- `VectorDocs.scala`: `EmbeddingVersion`, `RagVectorMetadata`, `EmbeddableDoc`, `DocIds`, `PlannedVector`, `VectorDocPlanner`
- `SemanticContext.scala`: `GraphFact`, `SemanticDescription`, `SemanticContext`
- `Retrieval.scala`: `SemanticQuery`, `HitRejection`, `RetrievalResult`, `Retrieval` (pure checks), `SemanticRetriever`

Tests (`src\test\scala\`): `RagFixtures.scala`, `RenderSpec.scala`, `ChunkingSpec.scala`, `VectorDocsSpec.scala`, `SemanticContextSpec.scala`, `RetrievalSpec.scala`.

## 4. DESIGN
**Templates**
- There are four templates, each with a version: `researcher-profile-tpl-v1`, `community-profile-tpl-v1`, `collaboration-path-tpl-v1` and `work-summary-tpl-v1`.
- Inputs are only Spark export rows, modelled with the real column sets I read in `modules/spark`:
  - `researcher_metrics`: p_r, c_r, t_r, a_r, m_r, m_work_ids, w_r, component, coreness, community, bridge measures, communitiesConverged and communityRounds
  - `edges_coauthored`, `community_stats`, `communities`, `path_evidence` (with status and pathCountCapped), `nodes_work`, `edges_authored`, `nodes_venue` and `nodes_researcher`
- Output is a header line plus one `label: value` line per `Field(attribute, label, value: Option, evidenceIds)`. The text and the facts therefore cannot disagree.
- A missing value (None, NaN or infinity) is rendered as `not recorded` and kept as `value = None`. Nothing is guessed.
- Names come from `nodes_researcher`, not from the Spark `nodeNames` column, because Spark puts the ID in place of a missing name.
- Decimals are locale-free, HALF_UP to 3 places, with trailing zeros stripped.
- Source strings are flattened to one line, so a name or title cannot add a line.
- Inputs are sorted (IdOrder), so input order does not change the output, which is byte-identical.
- Inputs that contradict each other are refused:
  - an unparseable ID, or an ID of the wrong kind
  - an edge from another window
  - a path ID that does not match the recomputed `PathId.of(nodes)`, or hop arrays of the wrong length
- A `found_truncated` path is never called "shortest".
- Every ID in the text is in `evidenceIds`; a test checks this for all four templates.
- The work summary is bibliographic only. No source record has an abstract, and no ranking of "representative" works exists, so the template does not choose which works are representative.

**Chunking**
- There is no license or permission flag in any source record, and no abstract either: the Crossref samplers deselect abstracts, and the Crossref terms say abstracts may be copyrighted.
- So permission is an explicit `TextPermission` argument: `Permitted(basis)`, `Denied` or `Unknown`. **`Unknown` is refused like `Denied`**, which means the default is not to embed.
- Text is normalized (whitespace collapsed), then cut in code points at most `maxChars` long, preferring the last space before the limit. A cut never splits a surrogate pair. Overlap is optional and always restarts at a word start.
- Chunk ID: `ChunkId.of(workId, sourceVersion, docType + "@" + policyVersion, ordinal, text)`, using the core formula.
- `ChunkProvenance` records offsets, the source SHA-256, the permission basis and the policy.
- No config key exists for `maxChars` or `overlapChars`, so the caller passes them and every chunk records them. The S3 Vectors metadata limits do not bound chunk size, because chunk text is never metadata.

**Versioning and metadata schema**
- `EmbeddingVersion.resolve`: model ID and dimensions must equal the config values (`models.embeddingModelId` and `models.embeddingDimensions` via `VectorSettings`). The model version comes from the embedder and is required. The label is `modelId@modelVersion`.
- `DocKind` maps document kinds to indexes, and index names come only from `storage.vectorIndexes.*`:

| DocKind | Index |
|---|---|
| researcher | ResearcherProfile |
| community | CollaborationCommunity |
| path | CollaborationPath |
| work, abstract-chunk | PaperAbstract |

- Nothing goes to TopicInstitutionSummary: no source exists for it.
- Metadata has 9 keys or fewer and reuses storage's `VectorMetadata` and `S3VectorsLimits`, with no copies:
  - shared with Phase 7: `kind`, `entityId`, `window`, `evidenceIds`, `textKey`, `textSha256`, `runId`
  - added by rag: `embeddingModel` and `template`
  - filterable: kind, entityId, window, embeddingModel, template
- Vector key:
  - SummaryId for window-scoped documents (the same key as the Phase 7 summaries, so a re-render upserts)
  - WorkId for work summaries
  - ChunkId for chunks
- The text goes to `S3Keys.semanticText`, and `VectorMetadata.errors` is applied to the metadata.
- `DocIds.of` is a content ID that includes the template version and the input run.
- `VectorDocPlanner` produces a `PlannedVector`. It does not write: the write path belongs to storage (see section 8).

**Semantic-context format** (`scholarchain-semantic-context-v1`)
- Deterministic JSON with these keys in order: `format`, `graphFacts[]`, `semanticDescriptions[]`, `provenance{}` (sorted).
- Each fact has: `id`, `subject`, `attribute`, `value` (or null), `window`, `evidence`, `step`.
- Each description has: `untrusted: true`, `key`, `kind`, `entity`, `window`, `evidence`, `step`, `distance`, `textSha256`, `text`.
- Text is a JSON string, so it cannot add facts. Anything without parseable evidence or a step is refused.

**Retrieval**
- `SemanticRetriever` embeds the query and makes one query per index with a filter on kind, embeddingModel, window and entityId. The filter syntax is UNVERIFIED.
- Every hit is then re-checked in `Retrieval.accept`: kind and index, model label, window, entity, evidence, that `textKey` is the derived S3 key, and that the text matches its SHA-256.
- Hits are re-ranked by distance, then key. Each kept hit gets the step `vector:<index>:rank-NNNNNN`.
- The result carries provenance: model ID, version and dimensions, topK, bucket, kinds, window, entities, indexes, filters and the context format.

## 5. TESTS
All 6 test files are in `modules/rag/src/test/scala`. Fixtures:
- dummy config, read through `ConfigLoader.storage`
- the fixture graph: r1, r2 and r3, edges e12 and e23, works w1 and w2, path r1→r2→r3
- a fixed stub `EmbeddingVersion`

No model and no AWS are called anywhere. The 36 tests by suite:

- **RenderSpec (11):**
  - golden researcher, path and work texts
  - byte-identical output under permuted inputs
  - missing values shown as "not recorded" and kept as None facts
  - every rendered ID is evidence and parses
  - contradictory inputs refused
  - a truncated path is never called "shortest"
  - community ranking and convergence caveat
  - control characters cannot add a line
  - locale-free decimals
- **ChunkingSpec (8):**
  - unknown permission refused
  - denied permission or a blank basis refused
  - chunks bounded and covering the text
  - stable IDs from the core formula; an edit at the end keeps earlier IDs; a policy change changes every ID
  - provenance recorded
  - surrogate pairs kept whole
  - overlap restarts at a word start
  - invalid policy or inputs refused
- **VectorDocsSpec (7):**
  - index names come from config
  - kind-to-index map matches `VectorIndexKind.forSummary`; no TopicInstitution kind
  - embedding version must match config
  - metadata schema keys within the Phase 7 bounds; text not in metadata; textKey from `S3Keys`
  - key, kind and window must agree
  - storage's own check refuses oversized metadata
  - content-ID inputs
- **SemanticContextSpec (4):**
  - facts and descriptions kept apart; an injection string cannot add a fact
  - null for missing values
  - deterministic JSON
  - anything without evidence is refused
- **RetrievalSpec (6, pure):**
  - filter shape
  - a valid hit is accepted
  - hits are re-checked: wrong model, window, kind, entity or evidence is rejected
  - text key and SHA-256 checks
  - ranking
  - query validation

The comment at the top of RetrievalSpec says these tests check plumbing and filtering, not semantic quality, and that a real-embedding smoke test is still needed.

**Fail-first evidence** (logs in the scratchpad folder `C:\Users\kalvi\AppData\Local\Temp\claude\34076d5e59219357\148064fc-3f11-4488-844d-028e8c55d5b2\scratchpad\`):
- **Natural failure (`rag3.log`):** "same input gives byte-identical output…" failed on my first draft. Per-field evidence lists followed input order. I fixed this by sorting them in `build`, and added an assertion that each field's evidence is sorted.
- **Mutation run 1 (`mutant.log`), 9 failed and 27 passed.** The mutations were: Unknown permission treated as permitted, `Missing="0"`, name cleaning removed, truncated path called shortest, embedding check removed, window metadata dropped. Failing tests: the unknown-permission test, the valid-hit test, the text-key/SHA test, the missing-values test, the truncated-path test, the community test, the work golden test, the control-character test, and the metadata schema test.
- **Mutation run 2 (`mutant2.log`), embedding check removed alone:** "hits are re-checked…" failed (1 failed, 35 passed). In run 1 the window mutation had hidden it.
- Both times I restored the sources from the backup and confirmed with `diff -q`.

## 6. COMMANDS RUN
Before every sbt call I ran `tasklist | grep -i -E "java|sbt"`. It printed nothing each time.

| Command | Exit | Result |
|---|---|---|
| `sbt -batch -no-colors "rag/compile"` | 0 | success |
| `sbt -batch -no-colors "rag/scalafmt" "rag/Test/scalafmt" "rag/test"` | 1 | test compile error: `SummaryKind` not imported |
| `sbt -batch -no-colors "rag/Test/scalafmt" "rag/test"` | 1 | 35 passed, 1 failed (the natural failure above) |
| `sbt -batch -no-colors "rag/scalafmt" "rag/Test/scalafmt" "rag/test"` | 0 | 36 passed |
| mutation run 1, `sbt -batch -no-colors "rag/test"` | 1 | 9 failed, as expected |
| mutation run 2, `sbt -batch -no-colors "rag/test"` | 1 | 1 failed, as expected |
| `sbt -batch -no-colors "rag/scalafmtCheck" "rag/Test/scalafmtCheck" "rag/test"` (final content) | 0 | Suites: completed 5; Tests: succeeded 36, failed 0 |
| `git status --short ...` | 0 | |

I also used `grep`, `sed`, `cp` and `diff` for edits, backups and restores. The format hook reported "scalafmt CLI not on PATH" after each write, so I formatted with `sbt rag/scalafmt` instead.

**TESTS:** `sbt "rag/scalafmtCheck" "rag/Test/scalafmtCheck" "rag/test"`: PASS (36 of 36). `sbt check` was NOT RUN, per your instruction.

## 7. PROVENANCE
- **Models:** none were called. Tests use the fixed `EmbeddingVersion("example-embedding-model", "stub-sha256-v1", 8)`, with values from dummy config.
- **Template versions:** the four `*-tpl-v1` versions and the context format `scholarchain-semantic-context-v1`.
- **Chunk policy:** fixtures use `chunk-policy-v1`.
- **Fixtures:** `RagFixtures.scala` (synthetic IDs, no source data).
- **Inputs read:**
  - storage: `Vectors.scala`, `ObjectStore.scala`, `Errors.scala`, `test/Fakes.scala`, `test/StorageFixtures.scala`
  - core: `Config.scala`, `GraphIds.scala`, `Ids.scala`, `Records.scala`, `Validation.scala`
  - spark: `Summaries.scala`, `Pipeline.scala`, `Metrics.scala`, `GraphAlgos.scala`, `Export.scala`
  - `docs/agent-runs/phase-07/step4-storage-engineer.md`, `docs/agent-runs/phase-08/deviations.md`, `datasets/dataset-manifest.yaml` (license and abstract notes)

## 8. ROUTED OUT
- **build-engineer:** in `build.sbt`, change `rag.dependsOn(core, storage)` to `.dependsOn(core, storage % "compile->compile;test->test")`. This puts `InMemoryVectorStore`, `InMemoryObjectStore` and `DeterministicEmbedder` on rag's test classpath for the smoke test.
- **storage-engineer:**
  - (a) `InMemoryVectorStore.query` should return the stored metadata as `ujson`, give a deterministic distance (for example squared L2 to the query), sort by it, and apply the `$and`/`$eq`/`$in` filter subset. Without this every hit is rejected.
  - (b) A write path for rag `PlannedVector`s, or a manifest entry for them, for SummaryId, WorkId and ChunkId keys. `VectorLoader.summaryChecks` accepts only SummaryId keys. The paper-abstract index has no loader.
  - (c) Consider adding `embeddingModel` (`modelId@modelVersion`) to the Phase 7 summary-vector metadata (9 keys → 10, which is the UNVERIFIED maximum). Rag retrieval rejects vectors that lack it, so the Phase 7 Spark-summary vectors are not retrievable today.
- **domain-engineer:** add config keys for chunking (`rag.chunk.maxChars`, `rag.chunk.overlapChars`, `rag.chunk.policyVersion`), template list bounds (topCoauthors, topMembers, maxAuthors) and retrieval `topK`. All of these are caller-supplied today and recorded in provenance.
- **spark-engineer / dataset-engineer:** sources for abstracts and for topic-institution summaries; a per-record text permission or license field; and a computed "representative works" ranking, if wanted.
- **human:**
  - who may grant `TextPermission.Permitted`, and on which basis (Crossref abstracts may be copyrighted)
  - whether bibliographic work summaries may go into `paper-abstract-v1`
- **infra-engineer:** set `embeddingModel` and `template` as filterable on all five indexes (`evidenceIds`, `textKey`, `textSha256` and `runId` remain non-filterable).

## 9. BLOCKED-ON
- Retrieval smoke test (deliverable 5). Evidence: `build.sbt` has `lazy val rag = (project in file("modules/rag")).dependsOn(core, storage)` with no test→test mapping. `Fakes.scala` `InMemoryVectorStore.query` builds `VectorHit(k, None, Map.empty)` and ignores `filter`. Owners: **build-engineer** (classpath) and **storage-engineer** (fake semantics). The suite to add afterwards is `RetrievalSmokeSpec`. It plans the fixture documents, writes texts with `InMemoryObjectStore.putIfAbsent`, embeds with the labelled `DeterministicEmbedder`, puts the vectors, runs `SemanticRetriever.retrieve`, and checks filtering, rejections and provenance. Its comment must say it checks plumbing only.
- `sbt check` marker (owner: orchestrator; single full check scheduled).

## 10. RISKS AND FOLLOW-UPS
- **A smoke test with a real embedding model is still needed.** Nothing here measures semantic quality. No production Embedder or Bedrock adapter exists.
- The S3 Vectors filter syntax and every `S3VectorsLimits` value are UNVERIFIED.
- Chunk vectors are keyed by content-hash ChunkIds, and there is no delete. When source text changes, old chunk vectors stay in the index, and `runId` is non-filterable, so retrieval cannot exclude them. This needs a cleanup or versioning decision (human, since deletion is data destruction).
- Rag profile vectors share SummaryId keys with the Phase 7 Spark-summary vectors, so in the same index they overwrite each other (by design, but the human should confirm). They also use different text: the rag templates versus the Spark `Summaries` text.
- Template parameters and chunk bounds are caller-supplied until config keys exist.
- `SemanticRetriever` (the shell that calls the ports) has no end-to-end test until it is unblocked. Its pure parts are covered.
