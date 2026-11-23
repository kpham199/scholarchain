## 1. STATUS
COMPLETE

## 2. REQUEST
I reviewed the Phase 8 rag-engineer half: the new files in `modules/rag/src/main/scala/{Render,Chunking,VectorDocs,SemanticContext,Retrieval}.scala` and `modules/rag/src/test/scala/{RagFixtures,RenderSpec,ChunkingSpec,VectorDocsSpec,SemanticContextSpec,RetrievalSpec}.scala`, plus the accuracy of D-2 and D-3 in `docs/agent-runs/phase-08/deviations.md`. HEAD is 66645fa. I did not re-review the Phase 7 storage work.

## 3. VERDICT
CHANGES-REQUIRED. This is a recommendation only; the human decides. There are 3 MAJOR findings. Two are code fixes for rag-engineer (F1, F3). One is a design decision for the human (F2).

What holds up well:
- Module boundaries are clean. The imports are only `scholarchain.core.*`, `scholarchain.storage.*`, `java.*` and `ujson`. There is no HTTP library, no AWS SDK and no Bedrock call.
- Index names, the vector bucket, the model ID and the dimensions all come from `StorageSettings`.
- Decimal formatting does not depend on locale, and the rounding matches the Spark `round(…,3)` HALF_UP.
- Every template field I checked exists in the Spark exports: Metrics.scala:31-47, GraphAlgos.scala:246-269 and 335-351, GraphAlgos.scala:529-538, Summaries.scala:56-66, Canonical.scala:126-141, and CoauthorGraph.scala:162-164.
- The status label "found; shortest path" is correct. BFS stops a pair at its first hit hop (GraphAlgos.scala:483-486), so every path with status `found` is a shortest path.
- `Unknown` permission is refused (Chunking.scala:97).
- No storage types are duplicated. Metadata has 9 keys, within the UNVERIFIED limit of 10.
- Description text is serialized as a JSON string marked `untrusted:true`, so it cannot add a fact.

## 4. FINDINGS

**F1. MAJOR: researcher-profile evidence is unbounded, so the busiest researchers cannot be embedded.**
- Where: Render.scala:387-392 (`coauthorEdges` evidence `r ++ mine.map(_.edgeId)`, which is every edge), Render.scala:331 (every work ID of each listed coauthor), and Render.scala:355 (all `m_work_ids`). These become `RagVectorMetadata.EvidenceIds` at VectorDocs.scala:179-180.
- Evidence: the template parameters limit only the lines shown in the text, not the evidence. Spark bounds the same list to `topCollaborators` (Summaries.scala:136-137 and 159-160, then 205-214). A coauthor edge ID is 68 characters, about 71 bytes in the JSON array. About 577 coauthor edges in one window therefore pass `S3VectorsLimits.MaxMetadataBytesUnverified` (40 KiB). VectorDocsSpec.scala:144-149 confirms the planner then refuses with "metadata too large".
- Failure scenario: the most connected researchers, the hubs a Graph-RAG answer most needs, get no profile vector. Nothing in the render step warns about this.
- Fix: make vector-metadata evidence the IDs the text actually cites (the listed coauthors and their edges, `rid`, `cc`, `com`), bounded by `TemplateParams`. Keep the full evidence in the per-field `GraphFact`s or in the S3 text object. Add a test with more than 600 edges that must still plan.
- Owner: rag-engineer.

**F2. MAJOR (design decision, disclosed): rag profile vectors and Phase 7 summary vectors share a vector key in the same index.**
- Where: VectorDocs.scala:83-84 (vector key = `subjectKey` = SummaryId) and Render.scala:15-25 (`DocKind.wire` equals `SummaryKind.wire`). Phase 7 `VectorLoader` writes Spark `summaries` under the same SummaryId keys in the same three indexes (Vectors.scala:278-301, 466-467).
- Evidence: the two writers produce different text and different metadata. Phase 7 vectors have no `embeddingModel` or `template` key, and Retrieval.scala:87-89 rejects any hit without `embeddingModel`.
- Failure scenario: puts are upserts, so whichever loader runs last wins. If the Phase 7 loader runs after a rag write, every researcher, community and path hit is rejected and semantic retrieval returns nothing. If rag runs last, the Spark summary text is silently replaced. rag-engineer disclosed this (step1 §10, §8(c)); it is not yet decided.
- Fix: the human chooses one of two options:
  - (a) One schema and one writer per index. Either the Phase 7 summary vectors gain `embeddingModel` and `template`, or they are retired in favour of rag documents.
  - (b) Separate keys or kinds for rag documents, for example the `DocIds` content ID or a distinct `kind` value.
- Owner: human (decision), then rag-engineer and/or storage-engineer.

**F3. MAJOR: provenance is lost between render, plan and retrieve.**
- Where: Render.scala:57-67, VectorDocs.scala:121-128 and 156-187, Retrieval.scala:117-127.
- Evidence:
  - `RenderedDoc` records the template version and parameters. It does not record the input run, dataset ID or version, or the code version.
  - `PlannedVector` has no `parameters` field. `plan` ignores `EmbeddableDoc.parameters`, so the template parameters, the chunk policy map and the `ChunkProvenance` (permission basis, offsets, source SHA-256) are all dropped.
  - `Retrieval.accept` drops the hit's `runId` and `template` metadata from the `SemanticDescription`.
- Failure scenario: CLAUDE.md requires every transformation to record its inputs and versions, code version and parameters. Once a storage write path consumes `PlannedVector`, nothing downstream can record which permission basis allowed an abstract chunk to be embedded, and that is a licensing record. A retrieved description cannot be tied to the run that produced it, so stale chunk vectors (step1 §10) cannot be detected at query time either.
- Fix:
  - Carry the input `Provenance` (dataset ID and version, producer commit, run ID) into `RenderedDoc`.
  - Carry `parameters` and, for chunks, the permission basis and source SHA in `PlannedVector`, for the write path and the EmbeddingRun record.
  - Copy `runId` and `template` into `SemanticDescription` and into the context JSON.
- Owner: rag-engineer. Recording them is storage-engineer's job once a write path exists.

**F4. MINOR: the permission gate can be bypassed at the type level.**
- Where: Chunking.scala:66 (public `Chunk` constructor), VectorDocs.scala:97-107 and 153-154.
- Evidence: `EmbeddableDoc.of(c: Chunk)` and `VectorDocPlanner.plan` check only that the key parses as a ChunkId and the entity as a WorkId. A hand-built `Chunk` or `EmbeddableDoc(AbstractChunk, …)` with any text plans without ever passing `Chunker.chunk`.
- Failure scenario: future caller code embeds an abstract whose permission is `Unknown`.
- Fix: make the `Chunk` constructor `private[rag]`, or seal it behind `Chunker`. Have the planner require a non-blank permission basis for `AbstractChunk`, which follows from F3.
- Owner: rag-engineer.

**F5. MINOR: "Coauthor edges in window" is a count rag derives, presented as a graph fact.**
- Where: Render.scala:387-392, and the doc comment at Render.scala:287-288.
- Evidence: `mine.size` counts whatever edge list the caller passed. It is not a Spark column. It is never checked against `c_r` (`distinctCoauthors`).
- Failure scenario: a caller passes a partial edge list, and the profile states an edge count that contradicts `c_r`.
- Related doc problem: the comment says `edges` "may hold any coauthor edges", but an edge from another window is refused, and `edges_coauthored` spans all windows.
- Fix:
  - Refuse when the number of distinct coauthors in `mine` differs from `c_r` (when `c_r` is present), or relabel the line "edge rows supplied".
  - Fix the comment to say callers must pre-filter by window.
- Owner: rag-engineer.

**F6. MINOR: the semantic-context ordering is not total, so conflicting inputs are order-dependent.**
- Where: SemanticContext.scala:111-119 and 144-145.
- Evidence:
  - `factOrder` keys on (subject, window, attribute, step) only. Two facts that agree on those but differ in value or evidence both survive `.distinct`, in input order, and their `F<n>` IDs swap with input order.
  - `descriptions.distinctBy((step, key))` silently keeps whichever conflicting description comes first.
  - `build` does not sort fact evidence lists.
- Failure scenario: permuted inputs give different JSON, and a contradiction reaches the synthesis agent unflagged. The determinism test (SemanticContextSpec.scala:58-64) has no such ties.
- Fix: refuse conflicting duplicates with an error, sort evidence in `build`, and add a test that would fail without this.
- Owner: rag-engineer.

**F7. MINOR: the retrieval re-check does not tie the vector key to its metadata.**
- Where: Retrieval.scala:83-116.
- Evidence: the planner's `keyErrors` checks that the key's kind, entity and window agree (VectorDocs.scala:134-154). `accept` never applies that check, so a hit keyed `sum:researcher:W:ridA` with `entityId=ridB` passes an `entityIds=[ridB]` query. The textKey check binds the text to the key, not the key to the entity.
- Fix: reuse `keyErrors` in `accept`.
- Owner: rag-engineer.

**F8. MINOR: the docType and policy version are joined in a way that allows chunk-ID collisions.**
- Where: Chunking.scala:137, with validation at Chunking.scala:37 and 102.
- Evidence: the chunk ID hashes `s"${docType}@${version}"` as one part. `Validation.token` allows `@`, so (docType `a@b`, version `c`) and (`a`, `b@c`) hash identically.
- Fix: reject `@` in `docType` and `policy.version`, as EmbeddingVersion.scala:42-44 already does for model versions.
- Owner: rag-engineer.

**F9. NIT: the chunk policy version is not bound to its parameters.**
- Where: Chunking.scala:35-49 and VectorDocs.scala:103.
- Evidence: the same `version` with a different `maxChars` or `overlapChars` writes the same `template` metadata value.
- Fix: derive the label from the parameters, or check them against a registry.
- Owner: rag-engineer.

**F10. NIT: the rank in the retrieval step is renumbered after rejections, so the store rank is lost.**
- Where: Retrieval.scala:182-185.
- Fix: number before filtering, or record both ranks.
- Owner: rag-engineer.

**F11. NIT: source names can carry visual spoofing or fake IDs.**
- Where: Render.scala:92-99.
- Evidence: `Fmt.clean` does not remove Unicode format characters (bidi U+202E, zero-width). A name such as `Eve [rid:orcid:…]` puts an ID-shaped string in the text that is not in the evidence. The "IDs in text are evidence" invariant is checked only in RenderSpec, not at runtime.
- Fix: strip Unicode format characters (category Cf), and assert `idsIn(text) ⊆ evidenceIds` in `Templates.build`.
- Owner: rag-engineer.

**F12. NIT: small robustness items.**
- `DocIds` is used only by tests (VectorDocs.scala:112-116).
- `c.provenance.policy("chunk.policyVersion")` throws on a hand-built `Chunk` (VectorDocs.scala:103).
- In `communityProfile`, `metrics…toMap` keeps the last value when there are duplicate rows (Render.scala:430-432), so duplicate input rows make it depend on input order.
- Owner: rag-engineer.

**F13. NIT (ownership drift, standing): `deviations.md` was written by the orchestrator.**
- Where: `docs/agent-runs/phase-08/deviations.md`.
- Evidence: the ownership of `docs/agent-runs/**` is ambiguous in the ratified docs/agents.md §2 cell. The §3 reading (documentation-engineer) is still pending ratification.
- Fix: the human ratifies a reading.
- Owner: factory-engineer (amendment), human (ratification).

**Report-format drift:** my agent file's verdict values are APPROVE-RECOMMENDED, CHANGES-REQUIRED and BLOCKING. The orchestrator asked for APPROVE or REQUEST_CHANGES. I used my agent file's values and map CHANGES-REQUIRED to REQUEST_CHANGES on the last line.

**On D-2 and D-3:** both stated reasons are accurate.
- build.sbt:88-89: `rag.dependsOn(core, storage)` has no test→test mapping.
- Fakes.scala:90-102: `InMemoryVectorStore.query` returns `VectorHit(k, None, Map.empty)` and ignores the filter.
- build.sbt:112-117: `tests` does not depend on `rag`.

One alternative was not recorded. rag-engineer could have written a rag-owned in-memory `VectorStore` and `Embedder` double under `modules/rag/src/test/**`, which it owns. That needs no storage or build change, but it would not satisfy the brief's "against Phase 7 fakes" wording. It is a human choice.

## 5. UNVERIFIED
- **Full check.** I do not rely on the separate run. To verify: `sbt check` at the repo root. Its result will be filed at `C:\Users\kalvi\scholarchain\docs\agent-runs\phase-08\logs\check.log`.
- **The 36/36 rag tests and both mutation runs.** To verify: `sbt -batch -no-colors "rag/scalafmtCheck" "rag/Test/scalafmtCheck" "rag/test"`. The mutation logs are in the scratchpad only, which is not durable evidence.
- **That Phase 8 touched no Phase 7 file.** The tree is uncommitted and there is no Phase 7 snapshot to compare against. To verify: `git status --porcelain` and `git diff --stat -- build.sbt project modules/core modules/storage tests`, checked against the files approved in `docs/agent-runs/phase-07/review-report-2.md`.
- **The S3 Vectors metadata limits and the filter syntax (`$and`/`$eq`/`$in`).** The aws-docs MCP is not connected. This needs AWS documentation (infra-engineer or storage-engineer).
- **Writer identity for each file.** It is not visible in git. The orchestrator's dispatch record would confirm it.

## 6. OWNERSHIP AUDIT
| Path | Writer (as reported) | Owner per docs/agents.md | Match |
|---|---|---|---|
| modules/rag/src/main/scala/{Render,Chunking,VectorDocs,SemanticContext,Retrieval}.scala | rag-engineer | rag-engineer (§2 `modules/rag/**`) | yes |
| modules/rag/src/test/scala/*.scala (6 files) | rag-engineer | rag-engineer (§3: module tests belong to the module owner) | yes |
| docs/agent-runs/phase-08/step1-rag-engineer.md | orchestrator (rag-engineer report, verbatim) | ambiguous: §2 cell vs pending §3 reading (documentation-engineer) | standing drift (F13) |
| docs/agent-runs/phase-08/deviations.md | orchestrator | ambiguous, as above | standing drift (F13) |
| docs/agent-runs/phase-08/logs/* | orchestrator | ambiguous, as above | standing drift (F13) |

## 7. ROUTED OUT / BLOCKED-ON
- **Human:**
  - the F2 decision on vector key and schema
  - D-2 and D-3: allow the build.sbt and storage-fake changes, choose a rag-owned double, or defer
  - who may grant `TextPermission.Permitted`
  - whether bibliographic work summaries may go into `paper-abstract-v1`
  - ratify the `docs/agent-runs/**` ownership reading (F13)
- **storage-engineer** (only after the human decides): record the provenance fields from F3 on the write path; adjust the summary-vector schema if F2 goes with option (a).
- **build-engineer** (only after human approval): `rag.dependsOn(core, storage % "compile->compile;test->test")` and `tests.dependsOn(…, rag)`.
- **rag-engineer:** fix F1, F3 to F12.

VERDICT: REQUEST_CHANGES
