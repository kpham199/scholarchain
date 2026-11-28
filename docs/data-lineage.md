# ScholarChain data lineage (DRAFT)

Status: DRAFT, written by documentation-engineer in early Phase 17 from the repository state of 2026-11-27 (HEAD `c14a61f` plus an uncommitted Phase 13b working tree). Every number below is quoted from a signed phase gate file and cites it. All runs cited are local runs on the committed samples. No cloud or full-scale run exists: not yet run. The stages that depend on Phase 13b work (section 6 and the Phase 13b config keys) were filled on 2026-11-28 from the committed code at HEAD `b812f18` (clean working tree) and from `docs/agent-runs/phase-13b/`. They rest on code and fake- or fixture-backed tests only. The human signed the Phase 13b gate as ACCEPT WITH CONDITIONS on 2026-11-28 (`docs/agent-runs/phase-13b/human-gate.md`, lines 127-130); no separate `gate-DRAFT.md` exists.

## 0. Flow

```
datasets/dataset-manifest.yaml + datasets/samples/**        (dataset-engineer)
        |  raw files, SHA-256 and size pinned in the manifest
        v
modules/hadoop: five MapReduce jobs                          (hadoop-engineer)
        |  partitioned gzip NDJSON + _RUN.json, core records
        v
modules/entity-resolution: clusters and decisions            (entity-resolution-engineer)
        |  researcherCluster, workCluster, researcherDecision
        v
modules/spark: canonical tables, temporal coauthorship
               graph, analytics, exports, load manifests     (spark-engineer)
        |  Parquet + _RUN.json + run-details.json + load-manifests/*.json
        v
modules/storage LoaderMain (loader ECS task)                 (storage-engineer)
        |  stages neptune, s3vectors (dynamodb refused: no manifest loader)
        |  -> Neptune (bulk load), S3 Vectors (Voyage document embeddings),
        |     DynamoDB RunLedger (LoaderProvenance)
        v
modules/rag Graph-RAG runtime -> modules/services HTTP API   (rag-engineer, service-engineer)
           audit -> DynamoDB Audit; evidence bundle -> DynamoDB EvidenceBundle
```

The module boundaries follow `CLAUDE.md` ("Module dependency boundaries"): `hadoop` and `spark` never depend on `storage`, `rag` or `services`. Their outputs reach the stores only as files that follow `core` contracts and are loaded by `storage` loaders.

## 1. Shared contracts (modules/core)

| Contract | Location | Role in lineage |
|---|---|---|
| `Provenance(schemaVersion, datasetId, datasetVersion, codeVersion, parameters, outputLocation)` | `modules/core/src/main/scala/Records.scala:92-99` | Carried by every record. `codeVersion` must match a 7-40 hex commit with optional `-dirty` (`Records.scala:102`). |
| Domain and pipeline records | `modules/core/src/main/scala/Records.scala`, `PipelineRecords.scala`, `ResolutionRecords.scala` | Hadoop, ER and Spark inputs and outputs |
| Stable IDs | `modules/core/src/main/scala/Ids.scala`, `GraphIds.scala`, `ExternalIds.scala` | Researcher, work and graph IDs (for example `ResearcherId.resolve`, `ResearcherId.fromCluster`: `docs/agent-runs/phase-04/human-gate.md` disclosure 1; `phase-05/human-gate.md` line 14) |
| `LoadManifest(manifestFormat, formatVersion, target, runId, outputRoot, runRecordPath, provenance, tables, notes)`, format `scholarchain-load-manifest` v1 | `modules/core/src/main/scala/LoadManifest.scala:332-346` | The Spark-to-storage handoff; created to meet the Phase 6 storage sign-off conditions (`phase-06/human-gate.md` lines 92-101) |
| Configuration loader and defaults | `modules/core/src/main/scala/Config.scala`, `modules/core/src/main/resources/scholarchain-defaults.json` | Parameters recorded in provenance. Phase 13b (committed) added the `models.*` keys for provider, endpoint, key variable NAME, request timeout and retries, the `limits.*` spend caps, and `storage.table.audit` with `storage.ttl.auditSeconds` (`Config.scala:341-384`, `:524-530`, `:1333-1346`; `scholarchain-defaults.json:9-21`) |

Frozen wire-format contract tests guard these shapes (`docs/agent-runs/phase-03/human-gate.md` line 12; `phase-04/human-gate.md` line 12).

## 2. Stage 3: dataset manifest (datasets/**)

- **Inputs:** DBLP (`dblp.xml.gz`, bounded HTTP Range prefix of 40,000,000 compressed bytes), OpenAlex, Crossref and ORCID (`datasets/dataset-manifest.yaml`, `datasets` entries; `sample_query` at lines 55 and 64).
- **Outputs:** committed samples under `datasets/samples/{dblp,openalex,crossref,orcid}/`, each with a `.meta` file and with SHA-256, size and record count in the manifest (for example the first DBLP sample: 152 records, 86,443 bytes, `dataset-manifest.yaml:46-49`). Schema notes are in `datasets/schemas/`.
- **Provenance recorded:** source URL, license and evidence URL, snapshot headers, retrieval time, sample query and byte cap per sample (`dataset-manifest.yaml:18-74`). `manifest_commit` is `UNKNOWN`, with a note pointing to the commit that filed it (`dataset-manifest.yaml:8-9`). There is no per-dataset version field. The bounded pipeline therefore records an operator-supplied version (`scripts/reproduce/run-bounded-pipeline.sh:55-56`).
- **Validation:** `datasets/scripts/validate-manifest.sh`, run as the `dataset-schema` gate of `scripts/check.sh` (lines 22-26).
- **Known limits:** the DBLP samples contain no journal articles (`phase-04/human-gate.md` disclosure 2). The ORCID sample is SYNTHETIC and ORCID stays UNVERIFIED (`phase-04/human-gate.md` disclosure 4).
- **Evidence:** `docs/agent-runs/phase-03/` (`human-gate.md`, commit `74756980`; `agent-report.md`, `repair-01.md`, `review-report.md`, `test-report.md`); the Phase 4 and Phase 5 sample revisions are in `phase-04/human-gate.md` and `phase-05/second-sample.md`.

## 3. Stage 4: Hadoop MapReduce (modules/hadoop)

- **Inputs:** the committed samples from section 2.
- **Processing:** five MapReduce jobs on the Hadoop Job API (LocalJobRunner locally). They ingest, normalize, group identifiers, build publication teams and coauthor pair candidates, and produce blocking candidates. The fifth job merges copies of candidate pairs (`phase-04/human-gate.md` lines 13 and disclosure 9). Sources: `modules/hadoop/src/main/scala/{Ingest,DblpParser,Normalizers,ExactIds,Teams,BlockingJobs,Matching,Jobs,Pipeline}.scala`. Local driver: `sbt "hadoop/Test/runMain scholarchain.hadoop.LocalPipeline ..."` (`phase-04/human-gate.md` disclosure 8).
- **Outputs:** partitioned gzip NDJSON per job with a `_RUN.json` (`phase-04/human-gate.md` disclosure 9). Record kinds used downstream: work, mention, venue, institution, link, authorPaper and pair (`phase-06/human-gate.md` lines 32-36).
- **Provenance recorded:** each record carries core `Provenance`. The run ID and nonce live only in `_RUN.json` and the run directory name (`phase-04/human-gate.md` disclosure 1, "Determinism").
- **Measured (local, Phase 4 sample):** identical sorted output for all 15 record kinds on two runs with the same output root; "every record of every kind I counted carries provenance" (`phase-04/human-gate.md` line 27). Row counts as consumed by Spark run 3: work 614, mention 2,799, venue 31, institution 255, link 1,019, authorPaper 2,799, pair 6,904 (`phase-06/human-gate.md` lines 34-35).
- **Known limits:** provisional researcher IDs collapse common names without an ORCID (`phase-04/human-gate.md` disclosure 1). The DBLP dump is one non-splittable gzip stream (disclosure 7). The Hadoop config values are PROVISIONAL (line 17, condition 2).
- **Evidence:** `docs/agent-runs/phase-04/` (`human-gate.md`, commit `0db1d787`; `agent-report.md`, `repair-01.md`, `repair-02.md`, `review-report.md`, `test-report.md`).

## 4. Stage 5: entity resolution (modules/entity-resolution)

- **Inputs:** Hadoop outputs (mentions, exact-ID groups, blocking candidates, `MatchFeatures` v1, frozen in Phase 4: `phase-04/human-gate.md` disclosure 12).
- **Processing:** normalization, exact-identifier rules, features, a versioned scoring policy with accept, reject and unresolved thresholds, conflict detection, and clusters. The LLM adjudication port has only a fake (`phase-05/human-gate.md` lines 13, 175). Sources: `modules/entity-resolution/src/main/scala/{Norm,ExactIds,Features,Policy,Resolve,Adjudication,Run,Runners}.scala`.
- **Outputs:** `researcherCluster`, `workCluster` and `researcherDecision` (core `ResolutionDecision`, `ResolvedCluster`, `AdjudicationTrace`: `phase-05/human-gate.md` line 14). Run used by Spark run 3: `modules/entity-resolution/target/er-run-combined-a/`, with researcherCluster 1,015, workCluster 223 and researcherDecision 17,669 (`phase-06/human-gate.md` line 36). This directory is git-ignored.
- **Gold set and evaluation:** `modules/entity-resolution/gold/review-queue-v2.csv`, 306 rows labeled by the human (sha256 `dab52323...`). Raw output is in `docs/agent-runs/phase-05/evaluation-raw.txt` and `evaluation-by-stratum-raw.txt` (`phase-05/human-gate.md` lines 169-176).
- **Phase 11b repair:** ER-1, ER-2 and ER-3 were repaired PARTIAL. The new evaluation is in `docs/agent-runs/phase-11b/evaluation-raw-11b.txt` and `evaluation-by-stratum-raw-11b.txt`, and the LocalEr sample comparison is in `phase-11b/logs/er-localer-summary-*.txt` (`phase-11b/human-gate.md` lines 34-35, 60-86). Thresholds and weights stay PROVISIONAL.
- **Provenance recorded:** ER code version `8f0704e7...` in Spark run 3's `_RUN.json` (`phase-06/human-gate.md` line 38).
- **Evidence:** `docs/agent-runs/phase-05/` (`human-gate.md`, `decisions-while-away.md`, `agent-report.md`, `review-report.md`, `test-report.md`, `second-sample.md`, `labeling/label-review.md`); `docs/agent-runs/phase-11b/`.

## 5. Stage 6: Spark temporal coauthorship graph and analytics (modules/spark)

- **Inputs:** Hadoop teams and pairs, Hadoop ingest, and ER clusters, all core `schemaVersion` 1 (`phase-06/human-gate.md` lines 30-38).
- **Processing:** Spark jobs 1 to 11: canonical tables; a temporal weighted coauthorship graph; researcher metrics P, C, T, A, M and W; connected components; bounded shortest paths; label-propagation communities; bridge measures; k-core; yearly windows; and evidence-citing summaries (`phase-06/human-gate.md` line 11). Sources: `modules/spark/src/main/scala/{Inputs,Canonical,CoauthorGraph,Metrics,GraphAlgos,Summaries,Export,Pipeline,Main}.scala`. Parameters: `modules/spark/config/spark-values.PROVISIONAL.json` (window 2020-2021, `bridge.maxHops` 3, `bridge.minScore` 0.0, policy v1; `phase-06/human-gate.md` lines 62-69).
- **Outputs:** Parquet exports, `_RUN.json`, `run-details.json` and `load-manifests/{neptune,dynamodb,s3vectors,s3}.json` (`phase-06/human-gate.md` lines 11, 26). Canonical table counts for run 3: nodes_researcher 1,015, nodes_work 223, nodes_venue 31, nodes_institution 255, nodes_topic 0, edges_authored 1,089, edges_affiliated 949, edges_published_in 219, edges_coauthored 5,396, unlinked_mention_pairs 616 (`phase-06/human-gate.md` line 56). Per-window graph results are in the table at `phase-06/human-gate.md` lines 46-50.
- **Provenance recorded:** `_RUN.json` `manifest.provenance.parameters.input.*.path` and the code versions of ER, Hadoop (`203525176368-dirty`) and Spark (`be035fa-dirty`) (`phase-06/human-gate.md` line 38). Both the Hadoop and the Spark code versions of run 3 are `-dirty`.
- **Phase 11b repair:** SP-1 (split-slot team size) was repaired PARTIAL, with new counters and policy `graph.unresolvedSlotPolicy`. N6 and N7 are still open (`phase-11b/human-gate.md` lines 54, 99-100).
- **Known limits:** the run-3 manifests had absolute local paths in `outputRoot` and `path` (`phase-06/human-gate.md` line 103). The EMR run is deferred until the human approves size and cost (`phase-06/human-gate.md` condition 3). A Spark run on EMR: not yet run.
- **Evidence:** `docs/agent-runs/phase-06/` (`human-gate.md` with the 2026-11-22 amendment, `prerequisites.md`, `agent-report.md`, `review-round1.md`, `review-round2.md`, `storage-signoff.md`, `deviations.md`, `logs/*`). The run record directory `modules/spark/target/real-run-3/run-26de72d1.../` is git-ignored and can be regenerated (`phase-06/human-gate.md` line 26).

## 6. Stage 7 onward: store loading, embeddings, Graph-RAG answers

| Stage | Lineage | Prior evidence (gate files only) |
|---|---|---|
| 7: Store adapters and loaders (`modules/storage`, `LoaderMain`) | **Inputs:** the Spark load manifests and Parquet tables in `storage.dataBucket`. They are found by `--graph-run` (`<graphPrefix>runs/<run-seg>/load-manifests/<target>.json`) or by `--manifest-prefix` (`<prefix><target>.json`) (`modules/storage/src/main/scala/LoaderMain.scala:18-24`, `:174-200`). **Processing:** the neptune and s3vectors stages run through the existing loaders under `LoadGuard`. `ParquetRowSource` reads the tables within bounded sizes and codecs (`Parquet.scala:46-93`). The dynamodb stage is refused because no DynamoDB manifest loader exists (`LoaderMain.scala:141-142`). **Provenance recorded:** `LoaderProvenance` goes to the run ledger and the run record: input dataset ID and version, input and loader code versions, parameters, output root and report keys (`LoaderMain.scala:133-136`; `LoaderProvenance.scala:6-10`). The loader's code version is `SCHOLARCHAIN_CODE_VERSION`, which must be a clean commit (`LoaderMain.scala:130-131`). **Gaps:** `--manifest-prefix` has no runId tie (review-1 NIT 8), and base properties have no per-property run stamp (review-4 F5) (`docs/agent-runs/phase-13b/open-items.md` sections A3 and A6). **Measured:** local tests with fakes and fixtures only, including the E2E-1 test (Parquet load, then a `direct_coauthors` question answered with verified claims) (`phase-13b/wire-formats.md`, "E2E audit entry contents"; last passing check: `phase-13b/checks.md` run 11). Live load: not yet run. | `docs/agent-runs/phase-07/human-gate.md`; `docs/agent-runs/phase-13b/` (gate signed ACCEPT WITH CONDITIONS) |
| 8: Embeddings and S3 Vectors | **Load time:** `LoaderMain.productionPorts` builds a Voyage embedder with `input_type=document`, capped by one `EmbedBudget` of `limits.maxEmbedTokens` per run (`LoaderMain.scala:448-471`). `VectorLoader` writes the vectors to S3 Vectors (`Vectors.scala:184`). If vectors are not embedded because the cap was reached, the stage fails with `CAP_REACHED` (`LoaderMain.scala:143-145`, `:338-348`). **Query time:** the service embeds with `input_type=query` (`modules/services/src/main/scala/Wiring.scala:319-331`). **Provider:** Voyage on `api.voyageai.com` only (loopback for tests), through the JDK HTTP client (`Config.scala:651-652`; `Embedders.scala:60-65`). The embedding model ID and dimensions are deployment values with no shipped default. The dimension 1024 for voyage-4-lite is UNVERIFIED, so vector length is checked at runtime (`Config.scala:620-624`). The wire format is UNVERIFIED (`phase-13b/wire-formats.md` line 5). Live embedding run: not yet run. | `docs/agent-runs/phase-08/human-gate.md`; `docs/agent-runs/phase-13b/` |
| 9: Graph-RAG answers (evidence bundles, claim verification) | **Processing:** rag `CollaborationRuntime` runs over a read-only graph reader, `GraphResearcherDirectory`, `SemanticRetriever` and `DynamoAuditSink` (`Wiring.scala:334-377`). **Graph run:** the served run is `SCHOLARCHAIN_SERVICES_GRAPH_RUN_ID`. Its `neptune` load manifest must be for that run, and it gives the `GraphRunContext`: windows, policy versions and input provenance (`Wiring.scala:209-236`). **Evidence bundle:** each answer's bundle is converted to the core `EvidenceBundle` and stored in the EvidenceBundle table. Its provenance holds the input dataset ID and version, the code version, the runtime provenance and the output `audit:<requestId>` (`Wiring.scala:113-133`). Claims cite bundle-local evidence IDs, and the stored bundle maps them to graph node and edge IDs (`phase-13b/wire-formats.md`, "Evidence bundle storage"). **Residual:** the audit entry is written before the bundle (review-4 F2). Tests with fakes only; live: not yet run. | `docs/agent-runs/phase-09/human-gate.md`; `docs/agent-runs/phase-13b/` |
| 10: HTTP API | `POST /v1/query` shows only VERIFIED claims. Each has `evidenceIds` of the form `q-<32 hex>.G<n>` or `q-<32 hex>.S<n>`, resolvable through `GET /v1/evidence/{evidenceId}`. That route returns the source record, `sourceUri` `graph://<graphRunId>/<ref>`, the retrieval step and the bundle provenance (`modules/services/src/main/scala/QueryViews.scala:51-69`, `:185-245`, `:390-457`). Query records, jobs and idempotency keys are held in memory only (`Application.scala:218-222`). Route reference: `docs/api-routes.md`. Live: not yet run. | `docs/agent-runs/phase-10/human-gate.md`; `docs/agent-runs/phase-13b/` |
| Audit trail (DynamoDB audit table) | rag `DynamoAuditSink` writes item `rag:<requestId>`. The payload is the audit record JSON, and the store adds `payloadSha256`, `createdAtMs` and `expiresAt` (`modules/rag/src/main/scala/StorageBridges.scala:29-43`; `modules/storage/src/main/scala/Audit.scala:8-24`). The put is conditional and never overwrites; if it fails, the answer is refused with `audit_failed` (`phase-13b/wire-formats.md`, audit sink sections). The payload carries the status, answer hash, bundle ID, graph run ID and the evidence IDs of the verified claims (test-engineer E2E-1, `wire-formats.md`). Terraform table `<prefix>-Audit`: hash key `auditId`, TTL on `expiresAt` (default 30 days), PITR on (`infra/terraform/locals.tf:37-47`). Residuals: audit before bundle (F2), and retention, accepted for dev by the human (review-3 F6; `phase-13b/human-gate.md` signed condition 2, line 8). Live: not yet run. | `docs/agent-runs/phase-13b/` (gate signed ACCEPT WITH CONDITIONS) |

## 7. Cloud lineage

The bounded cloud pipeline (`scripts/reproduce/run-bounded-pipeline.sh`) runs jars from `s3://<artifacts>/jobs/<HEAD sha>/` and writes a run record with the run ID, execution ARN, code versions and the S3 URI of each job jar (`run-bounded-pipeline.sh:45-69`). The commit is asserted by the object path only (lines 45-48). Planned raw prefixes are `s3://${SCHOLARCHAIN_DATA_BUCKET}/raw/<source>/<snapshot-date>/` (`dataset-manifest.yaml:41-44`, "Planned only. Not created."). A cloud run: not yet run.

## 8. Gaps

- No per-dataset version in the manifest (section 2).
- Local run records live under git-ignored `target/` directories, not in `docs/agent-runs/` (sections 4 and 5).
- Phase 9 `human-gate.md` line 5 still reads "AWAITING HUMAN SIGNATURE", but its Signature section is signed 11/23/26 with ACCEPT WITH CONDITIONS (lines 135-138). Phase 12 has the same mismatch (line 5; signature lines 187-189).
