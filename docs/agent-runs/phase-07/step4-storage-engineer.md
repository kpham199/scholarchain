## Phase 7 Step 4: storage-engineer report

### 1. STATUS
**BLOCKED-ON**, for the `sbt check` marker only. The implementation is done. The full storage suite passed (52 tests) on the final, formatted content, and `sbt quick` exited 0. As instructed, I did not run `sbt check`.

BLOCKED-ON: sbt check marker (owner: human; replaced by sbt quick for this phase)

### 2. REQUEST
Phase 7 Step 4: implement storage ports, SDK 2.57.11 adapters, loaders and contract tests for S3, Neptune, DynamoDB and S3 Vectors. Every test uses local fakes and nothing calls AWS.

### 3. FILES CHANGED
All files are new and all are inside `modules/storage/**`. The two existing `.gitkeep` files are unchanged.

**Main** (`C:\Users\kalvi\scholarchain\modules\storage\src\main\scala\`):
- `Rows.scala`: the `Cell` and `Row` types, the `TableRowSource` port, and row checks against the `LoadTable` columns, nullability and row count.
- `Errors.scala`: `StoreFailure` (Retryable, Fatal, ConditionFailed), `LoadRefusal`, the `Rejection` record (JSON lines), and `LoadOutcome`.
- `Retry.scala`: injectable `Clock`, `Sleeper` and `Jitter`, plus `Retry` (bounded attempts, exponential backoff, full jitter).
- `LoadGuard.scala`: the `LocalFake` marker, `LocalFakeOptIn`, `LoadMode`, and `LoadGuard`. The guard calls the core validator, checks the target, and refuses dirty runs.
- `ObjectStore.scala`: the `ObjectStore` port, `ObjectMeta` (SHA-256, source refs, runId), `ObjectWriter` (immutable, hash-stamped writes) and `S3Keys` (the key layout).
- `Dynamo.scala`: the `Attr` mapper types, `Condition`, the `KeyValueStore` port, `DynamoSchemas`, and `RunLedger`, `EntityLinkCache`, `QuerySessions`, `EvidenceBundles` and `ArtifactRegistry`.
- `Neptune.scala`: `SparkExportColumns`, `NeptuneCsv`, `NeptunePlanner` (IDs and evidence checks), the `GraphBulkLoader` port, `NeptuneEndpoints`, `NeptuneLoader`, and the shared `Loaders` steps.
- `GraphRead.scala`: `WriteClauseGuard`, the closed `QueryTemplate` set, `ParamValue`, the `GraphQueryPort` and `GraphReader` ports, and `ReadOnlyGraphReader`.
- `Vectors.scala`: `VectorIndexKind`, `MetaValue`, `VectorRecord`, the `VectorStore` and `Embedder` ports, `S3VectorsLimits` (UNVERIFIED), `VectorMetadata`, `EmbeddingRun` and `VectorLoader`.
- `aws\AwsAdapters.scala`: `AwsWiring`, `AwsClients` (explicit `UrlConnectionHttpClient`, default credential chain, SDK retries off), and `S3ObjectStore`, `AttributeValues`, `DynamoKeyValueStore`, `NeptuneBulkLoaderAdapter`, `NeptuneQueryAdapter`, `S3VectorsAdapter` and `AwsStorage`.

**Test** (`C:\Users\kalvi\scholarchain\modules\storage\src\test\scala\`):
- `StorageFixtures.scala`: settings come only through `ConfigLoader.resolve` and `ConfigLoader.storage`, with dummy values. Table columns and IDs mirror the Spark exports.
- `Fakes.scala`: in-memory fakes for every port (all extend `LocalFake`), a deterministic embedder, a recording sleeper and a fixed clock.
- Suites: `LoadGuardContractSpec.scala`, `NeptuneLoadContractSpec.scala`, `GraphReaderContractSpec.scala`, `DynamoContractSpec.scala`, `VectorLoadContractSpec.scala`, `ObjectStoreRetryContractSpec.scala` and `AwsAdapterSpec.scala` (stub `SdkHttpClient`).

### 4. COMMANDS RUN
Before every sbt command I ran `tasklist | grep -i -E "java|sbt"`. It printed nothing each time.
- `javap` and `unzip -l` on the local coursier-cached SDK 2.57.11 jars (s3vectors, neptunedata, s3, aws-core, sdk-core, auth), to confirm API signatures: exit 0.
- `sbt -batch -no-colors "storage/compile"`: `[success]`.
- `sbt -batch -no-colors "storage/test"`: exit 1. Test compile failed with `Not found: type RunId` (a missing import).
- Fixed the import with `sed`, then `sbt -batch -no-colors "storage/test"`: exit 1. Two assertion failures in `AwsAdapterSpec`: the Neptune wire field is `query`, and `updateSingleCardinalityProperties` is a JSON boolean.
- A `python` edit attempt failed ("Python was not found"). The following `sbt -batch -no-colors "storage/testOnly scholarchain.storage.AwsAdapterSpec"` exited 1 with the same two failures, because the edit had not been applied. I then fixed both with the Edit tool.
- `sbt -batch -no-colors "storage/scalafmt" "storage/Test/scalafmt" "storage/scalafmtCheck" "storage/Test/scalafmtCheck" "storage/test"`: exit 0.
- `sbt -batch -no-colors quick`: exit 0.
- `git status --short`: exit 0.

### 5. TESTS
**Storage suite** (last run above, after formatting; no edits since):
- `scalafmt: Reformatted 8 Scala sources` and `Reformatted 9 Scala sources`; both `scalafmtCheck` tasks reported `[success]`.
- `Suites: completed 7, aborted 0`
- `Tests: succeeded 52, failed 0, canceled 0, ignored 0, pending 0`
- `All tests passed.`
- `[success] Total time: 53 s, completed Nov 22, 2026, 4:00:44 AM`

**`sbt quick`**:
- `[success] Total time: 8 s, completed Nov 22, 2026, 4:01:28 AM` (Test/compile of every module)
- `[info] Passed: Total 0, Failed 0, Errors 0, Passed 0`, nine times
- `[success] Total time: 2 s, completed Nov 22, 2026, 4:01:30 AM`

`testQuick` selected 0 tests because the storage tests had just passed and nothing changed afterwards. Result: PASS. `sbt check` was NOT RUN, per the human's decision 1.

**Test names, by required category:**
- Serialization:
  - "serialization: AttributeValue mapping round-trips every attribute type"
  - "serialization: openCypher CSV headers, types, evidence pointer and run ID"
  - "serialization: stable keys, index routing and compact metadata per index"
  - "S3 user metadata round-trips; source refs are percent-encoded ASCII"
- Idempotent reload:
  - "idempotent reload: same runId is skipped; a new runId loads again (upsert by ID)" (Neptune)
  - "idempotent reload: same runId skipped; a new runId upserts by the same stable key" (vectors)
  - "EntityLinkCache: same runId is skipped, a new runId overwrites by stable key"
  - "same runId with different table content is a conflict, not an overwrite"
- Missing or malformed metadata:
  - "missing and malformed metadata are rejected, not written"
  - "ArtifactRegistry: immutable per (runId, key); missing and malformed metadata are errors"
- Duplicate vector keys: "duplicate vector keys: every copy is rejected and reported to S3"
- Neptune endpoint and evidence validation:
  - "Neptune endpoint validation: reads use the reader endpoint, never the writer"
  - "evidence validation: a coauthor edge whose work evidence is missing or empty is rejected"
  - "evidence validation: non-work evidence, zero count, bad years are rejected"
  - "edges: malformed edge ID, dangling endpoint and non-canonical pair are rejected"
  - "vertices: malformed and duplicate IDs are rejected; IDs of another kind are rejected"
- DynamoDB conditional writes:
  - "conditions render to DynamoDB expressions and agree with the reference semantics"
  - "RunLedger: create-only start, resume of the same content, conflict on other content, version check"
  - "QuerySession: TTL from config, create-only, optimistic version updates"
  - "EvidenceBundle: no TTL, immutable; identical re-put is skipped, different content conflicts"
  - "items above the item size bound are refused before any put"
  - "DynamoDB put carries the condition expression; ConditionalCheckFailed maps to ConditionFailed"
- Long text never in vector metadata: "long text never in vector metadata: it is in S3 under semantic-context with key and hash"
- Dirty-run refusal:
  - "dirty-run refusal: every loader refuses a -dirty code version in production mode"
  - "local-fake test mode accepts a dirty version only when every port is a local fake"
  - "clean code versions are exactly 7 to 40 lower-case hex digits"
- Manifest validation refusal:
  - "manifest validation failure refusal: the core validator's errors are returned"
  - "manifest JSON that the core reader rejects is refused (null runId, wrong format name)"
  - "a manifest for another store is refused"
  - "tables whose rows break the column contract or the row count are refused"
- ID equality with Spark:
  - "ID equality: vertex :ID values are the Spark export ID columns verbatim"
  - "ID equality: COAUTHORED_WITH :ID is the export edgeId; other edges use derivedEdgeId"
- Other:
  - "vertex properties keep one attribute set per window under distinct property names"
  - "loader: CSVs to the staging prefix, nodes then edges, role and region from config"
  - Graph reader templates, guard, parameters and row limit (4 tests)
  - Batch sizing, embedding provenance, embedder mismatch, retries with split-on-failure
  - S3 key layout; object hash, idempotency and conflict; retry policy
  - SDK adapters: UrlConnection wiring; S3 `If-None-Match` and 412; DynamoDB get; Neptune reader and writer hosts; S3 Vectors put body

### 6. PROVENANCE
- **Inputs read:**
  - phase-07 `decisions-2026-11-22.md`, `step2-storage-engineer-dependency-note.md`, `step3-build-engineer.md` and its addendum, `step3b-domain-engineer-config.md`
  - core `LoadManifest.scala`, `LoadManifestChecks.scala`, `GraphIds.scala`, `Ids.scala`, `Records.scala`, `Config.scala` and `Validation.scala` (working tree)
  - spark `Export.scala` (`LoadManifests.build`), `Canonical.scala`, `CoauthorGraph.scala`, `Pipeline.scala` and `Summaries.scala` (read-only)
- **SDK:** AWS SDK v2 2.57.11. API shapes were confirmed by `javap` on the local jars:
  - `PutVectorsRequest` and `QueryVectorsRequest` builders
  - neptunedata `Format` (CSV, OPENCYPHER, ...), `StartLoaderJobRequest` fields and `ExecuteOpenCypherQueryRequest(openCypherQuery, parameters)`
  - S3 `PutObjectRequest.ifNoneMatch` and `checksumSHA256`
  - `AwsRetryStrategy.doNotRetry`

  The stub tests also observed the wire shapes: the Neptune query body is `{"query","parameters"}`, and the loader flags are JSON booleans.
- **aws-docs MCP:** it failed to connect this session (`CONNECTION_CLOSED`), and no `aws-docs` tool was available, so I could not try a call. No AWS documentation was retrieved.
- **Environment and logs:** sbt 1.13.1, Java 17.0.21.1. Logs are in the scratchpad: `st1.log` to `st4.log` and `quick-step4.log`.

### Ports and adapters
| Port | Purpose | SDK adapter | Fake |
|---|---|---|---|
| `TableRowSource` | exported table rows | **none** (Parquet gap, decision 3) | `MapRowSource` |
| `ObjectStore` | `putIfAbsent`, `head`, `get` (no delete) | `S3ObjectStore` (`If-None-Match: *`, `x-amz-checksum-sha256`, `sc-*` metadata, `expectedBucketOwner` from `aws.accountId`) | `InMemoryObjectStore` |
| `KeyValueStore` | conditional `put`, consistent `get` (no delete or scan) | `DynamoKeyValueStore` with the low-level `AttributeValues` mapper | `InMemoryKeyValueStore` (evaluates `Condition.holds`) |
| `GraphBulkLoader` | `startLoad`, `loadStatus` on the **writer** | `NeptuneBulkLoaderAdapter` | `FakeBulkLoader` |
| `GraphQueryPort` and `GraphReader` | read-only openCypher on the **reader** | `NeptuneQueryAdapter` plus `ReadOnlyGraphReader`; wired by `AwsStorage.graphReader` | `FakeGraphQueryPort` |
| `VectorStore` | `putVectors` (upsert), `query` | `S3VectorsAdapter` | `InMemoryVectorStore` |
| `Embedder` | modelId, version, dimensions, `embed` | **none** (no Bedrock, decision 2) | `DeterministicEmbedder` (SHA-256 based) |

- Every adapter is built by `AwsClients` with an explicit `UrlConnectionHttpClient`, `Region.of(storage awsRegion)`, `DefaultCredentialsProvider`, and SDK retries disabled. The Neptune reader client also sets `apiCallTimeout = storage.neptuneQueryTimeoutMs`.
- Tests inject a stub `SdkHttpClient` and `AnonymousCredentialsProvider`. No network is used.
- No AWS integration test was written, so none can run.

### S3 key layout
Everything lives in `storage.dataBucket`, and every prefix comes from config. `<run-seg>` is `RunId.pathSegment` (`run-<64 hex>`).

| Prefix | Key under it |
|---|---|
| raw | `<datasetId>/<datasetVersion>/<relative path>` |
| curated | `runs/<run-seg>/<table>/<relative path>` |
| graph | `runs/<run-seg>/run-manifest.json` and `runs/<run-seg>/load-manifests/<target>.json` |
| semanticContext | `<index>/<sha256(vector key)>/<sha256(text)>.txt` |
| reports | `<target>/<run-seg>/load-run-<sha16>.json` and `rejected-<target>-<sha16>.jsonl` (content-addressed) |
| logs | `<component>/<run-seg>/<name>` |
| bulkLoadStaging | `<run-seg>/nodes/<table>.csv` and `<run-seg>/edges/<table>.csv` |

- Every object carries user metadata `sc-sha256`, `sc-run-id` and `sc-source-refs` (percent-encoded), plus the S3 SHA-256 checksum.
- Writes are create-only. The same SHA-256 under a key is a no-op. A different SHA-256 is a conflict and is never overwritten.
- Each object a loader writes is also registered in ArtifactRegistry.
- Key builders only provide `raw`, `curated`, `graph` and `logs` keys. No loader writes there yet.

### Neptune schemas
- **Format:** openCypher CSV. Vertex files use `:ID,:LABEL,<prop>:<Type>…,loadRunId:String`. Edge files use `:ID,:START_ID,:END_ID,:TYPE,…,loadRunId:String`.
  - Column types map as String, Long, Int, Double and Bool.
  - Array columns become one String property holding a JSON array.
  - `schemaVersion` and the `bucket` partition column are dropped.
  - Null and non-finite values become empty fields.
  - Fields are RFC 4180 quoted.
- **Bulk-load jobs:** two jobs, nodes first, then edges with `dependencies=[nodesLoadId]`. Each job uses `format=opencypher`, `iamRoleArn=storage.neptuneLoaderRoleArn`, `s3BucketRegion=aws.region`, `failOnError=true`, `updateSingleCardinalityProperties=true` and `queueRequest=true`.

| Label | Source table | ID source | Properties |
|---|---|---|---|
| Researcher | nodes_researcher | `researcherId` verbatim (parsed as a core ResearcherId) | displayName, nameVariants (JSON), sources (JSON), mentionCount, clusterSize, viaCluster, orcid, unresolvedPairCount, conflictPairCount |
| Work | nodes_work | `workId` (WorkId) | title, year, yearMin, yearMax, doi, venueId, sources, memberWorkIds, yearsDisagree |
| Venue | nodes_venue | `venueId` (`venue:` evidence ID) | name, issns |
| Institution | nodes_institution | `institutionId` (`inst:`) | name, rorId |
| Topic | nodes_topic | `topicId` (`topic:`) | label. **The Spark export is always empty.** |
| Researcher vertex properties | researcher_metrics, communities, components (perWindow) | `researcherId` | each non-key column becomes `<col>__w<start>_<end>`, one attribute set per window, never overwritten |

| Edge | Table | ID | Properties |
|---|---|---|---|
| AUTHORED (Researcher→Work) | edges_authored | `LoadManifest.derivedEdgeId` | position, role, mentionRefs, sourceWorkIds |
| PUBLISHED_IN (Work→Venue) | edges_published_in | derivedEdgeId | none |
| AFFILIATED_WITH (Researcher→Institution) | edges_affiliated | derivedEdgeId | mentionCount, mentionRefs |
| COAUTHORED_WITH (undirected, stored a→b with a<b) | edges_coauthored | `edgeId` verbatim (core CoauthorEdgeId) | jointPublicationCount, firstCollaborationYear, lastCollaborationYear, window, windowStart, windowEnd, weight, **evidenceWorkIds** (JSON array of work IDs, which is the evidence pointer), evidenceCount |

**Checks.** Each failure is recorded as a Rejection and written to S3 reports:
- malformed, wrong-kind or duplicate vertex IDs
- properties for a vertex that is not in the load
- malformed edge IDs, dangling endpoints, non-canonical undirected pairs, duplicate edge IDs
- **COAUTHORED_WITH** edges are rejected unless all of these hold: `workIds` is non-empty, every entry is a Work evidence ID present as a Work vertex in this load, count >= 1, first year <= last year, and the window is valid

**Read path:**
- Nine closed templates: ResearcherById, WorkById, CoauthorsOf, CoauthorsInWindow, CoauthorEdgeById, WorksOf, AuthorsOfWork, VenueOfWork, AffiliationsOf.
- Parameters are passed only as JSON. `$limit` always comes from `storage.neptuneResultRowLimit`, and results are truncated to it.
- The lexical guard rejects `CREATE|MERGE|SET|DELETE|DETACH|REMOVE|CALL|LOAD|FOREACH|DROP` both at template initialization and on every call.
- The reader endpoint must differ from the writer endpoint.

**Gaps (no data invented):**
- **HAS_TOPIC:** there is no work–topic export, and `nodes_topic` is empty (Canonical.scala says the Phase 4 output has no Topic record).
- **RESOLVES_TO:** `mention_resolution` appears only in `s3.json` with no Neptune role, and Mention is not a node label.
- **DERIVED_FROM and SUPPORTED_BY:** no export table backs them.
- **Context nodes Community, Component, Path and Summary:** not in `neptune.json`. Only their per-window attributes are loaded, as Researcher properties.
- Bulk-load completion is not polled into the ledger. The ledger stays at SUBMITTED; `NeptuneLoader.status(loadId)` is available.

### DynamoDB schemas
All key attributes are type S. Every write is conditional. Items are checked against the UNVERIFIED 400 KB bound before a put.

| Table (config key) | PK | SK | Attributes | Condition | TTL |
|---|---|---|---|---|---|
| RunLedger (`storage.table.runLedger`) | runId | entry = `<target>#<table>` | status (STARTED, SUBMITTED, COMPLETED, FAILED), loadTable (core JSON), written, rejected, codeVersion, datasetId, datasetVersion, detail (M), version, updatedAtMs | create with `attribute_not_exists(#pk)`; advance with `#a = :v` on `version` | none |
| EntityLinkCache | sourceRef | linkType | targetId, policyVersion, runId, updatedAtMs | `attribute_not_exists(#pk) OR #a <> :v` (runId): same run is skipped, a new run overwrites | none |
| QuerySession | sessionId | none | version, state, createdAtMs, updatedAtMs, expiresAt | create with `attribute_not_exists`; update on `version` | **expiresAt** = now in seconds + `storage.ttl.querySessionSeconds` |
| EvidenceBundle | bundleId | none | schemaVersion, bundle (core wire JSON), sha256, codeVersion, createdAtMs | `attribute_not_exists`; same SHA-256 is skipped, a different one is a conflict | **none** (R2) |
| ArtifactRegistry | runId | artifactKey (S3 key) | bucket, sha256, kind, sourceRefs (L), createdAtMs | `attribute_not_exists`; same SHA-256 is skipped, a different one is a conflict | none |

- **ResearcherMetricCache:** not built. See the export-table gap below.
- **`dynamodb.json` export tables are not loaded:** researcher_metrics, summaries, community_stats, path_evidence and researchers. Their names are `<storage.dynamoTablePrefix> + tableSuffix`, and that prefix is not part of `StorageSettings` (`ConfigLoader.storage`).
- **EntityLinkCache** has a runtime repository only, with no bulk loader. No exported table has a dynamodb role for it.

### S3 Vectors
- **Indexes:** `VectorIndexKind` maps to the five `storage.vectorIndexes.*` names. Summary kind `researcher` goes to researcherProfile, `community` to collaborationCommunity, and `path` to collaborationPath. **paperAbstract and topicInstitutionSummary have no exported source (gap).**
- **Key:** `summaryId` verbatim, a core SummaryId. It must agree with the `kind`, `window` and `entityId` metadata.
- **Metadata** (9 keys, the same for all three populated indexes):
  - filterable: `kind`, `entityId`, `window`, `communitiesConverged`, `communityRounds`
  - intended non-filterable: `evidenceIds` (each parsed by the core EvidenceId parser), `textKey`, `textSha256`, `runId`
- **Long text:** stored only in ordinary S3 under the semantic-context prefix. The metadata must not contain the text column or the text value, and is bounded by total and filterable byte size.
- **Embedding provenance** (`EmbeddingRun`): model ID, model version, dimensions, datasetId and version, codeVersion, index names and counts. It goes to the reports run record and the RunLedger `detail`.

### Batch sizes
- `storage.vectorWriteBatchSize` sets both the embedding batch and the PutVectors batch. The test checks batches of 2, 2 and 1.
- There is no hardcoded upper bound, because the service limit is UNVERIFIED.
- If a batch still fails after retries, the loader retries each vector on its own, and each one that fails becomes a `put_failed` rejection.

### Retry policy
- At most `storage.retry.maxAttempts` calls in total.
- Before retry n, the loader sleeps `floor(jitter × baseBackoffMs × 2^(n-1))` ms, with jitter in [0, 1). The ceiling saturates instead of overflowing.
- Only Retryable failures are retried: throttling, 5xx, 409, `retryable()`, and client errors.
- Clock, sleeper and jitter are all injectable. SDK-level retries are off, and a test shows a single HTTP call on throttling.

### Idempotency strategy
1. Before loading a table, the loader checks the RunLedger. If the same runId already has the table in SUBMITTED or COMPLETED and `LoadManifest.isIdempotentSkip` holds, the table is skipped. If every table is skipped, nothing is written.
2. A new runId upserts by stable key:
   - Neptune by `:ID` with `updateSingleCardinalityProperties`
   - S3 Vectors by key (PutVectors overwrite)
   - EntityLinkCache through the runId-differs condition
3. If the same runId arrives with different table content, the ledger reports a Conflict and the load is refused.
4. S3 objects are create-only and versioned by run or content.
5. A run left in STARTED is resumed, because every write is an idempotent upsert.

### Dirty-run guard
`LoadGuard.admit` runs first in every loader, before any write. It accepts a code version only if it matches exactly `[0-9a-f]{7,40}`. Anything ending in `-dirty`, or any other shape such as `unknown` or `uncommitted`, is refused with `DirtyCodeVersion`.

Test mode cannot be enabled from production config by accident, for three reasons:
1. Test mode needs a `LoadMode.LocalFakeTest(optIn)` value. `LocalFakeOptIn` has a `private[storage]` constructor, so rag and services (other packages) cannot build one.
2. No config key maps to it, and the core loader rejects unknown keys.
3. Even with an opt-in, the guard refuses unless **every** port passed to the loader extends `LocalFake`. Only the in-memory test classes do; SDK adapters never do. A test confirms that a non-fake port gives `UnsafeTestMode`.

### Service limits
**All are UNVERIFIED.** The aws-docs MCP failed to connect and no documentation was retrieved.

| Limit | Constant or source | Value |
|---|---|---|
| S3 Vectors metadata total | `S3VectorsLimits.MaxMetadataBytesUnverified` | 40 KB |
| S3 Vectors filterable metadata | `MaxFilterableMetadataBytesUnverified` | 2 KB |
| S3 Vectors metadata keys | `MaxMetadataKeysUnverified` | 10 |
| S3 Vectors dimensions | `Min/MaxDimensionUnverified` | 1 to 4096 |
| S3 Vectors key length | `MaxKeyLengthUnverified` | 1024 |
| S3 Vectors put batch size | config `storage.vectorWriteBatchSize` | no code bound |
| PutVectors overwrites by key | decision 4 assumes it | |
| DynamoDB item size | `DynamoLimits.MaxItemBytesUnverified` | 400 KB |
| S3 user metadata | `ObjectMeta.MaxUserMetadataBytesUnverified` | 2 KB |
| Neptune openCypher CSV header syntax, empty field means absent, merging properties-only rows for an existing `:ID` | | UNVERIFIED |
| Loader formats | `Format.OPENCYPHER` exists in the SDK 2.57.11 model (javap), which is not documentation | |

### MANUAL ACTION REQUIRED (live AWS: human or infra-engineer, then deploy-engineer)
- **Terraform (infra-engineer, human applies):**
  - The data bucket and prefixes.
  - The five DynamoDB tables with the keys above (all S), and TTL enabled on QuerySession `expiresAt` only.
  - The S3 Vectors bucket and five indexes. Dimension = `models.embeddingDimensions`; the distance metric needs a human decision; `evidenceIds`, `textKey`, `textSha256` and `runId` set as non-filterable.
  - The Neptune cluster with a reader endpoint.
  - The loader IAM role with read access to the staging prefix, and an S3 VPC endpoint.
  - A runtime read-only Neptune policy (`ReadDataViaQuery` only, UNVERIFIED action name).
  - IAM changes are security escalations that need human approval.
- **Config:** real dev values for every `storage.*` key.
- **Verification:** check every UNVERIFIED limit and format item against AWS docs once aws-docs connects, and confirm with one bounded live load through an approved script (infra-engineer authors it, deploy-engineer runs it after human approval).
- **Marker:** the human refreshes the `sbt check` marker with `bash .claude/hooks/verify-tests-ran.sh run`.

### 7. ROUTED OUT
- **domain-engineer (`modules/core`):** add `storage.dynamoTablePrefix` to `StorageSettings`. This unblocks the `dynamodb.json` export loader and ResearcherMetricCache.
- **spark-engineer:** exports for HAS_TOPIC, RESOLVES_TO, DERIVED_FROM and SUPPORTED_BY, and for the Community, Component, Path and Summary nodes, if the human wants them in Neptune. Also sources for paper abstracts and topic/institution summaries.
- **human:**
  - a Parquet `TableRowSource` adapter (decision 3 gap)
  - a production `Embedder` (no Bedrock, decision 2)
- **infra-engineer:** the Terraform and IAM items above.
- **factory-engineer / human:** the scalafmt CLI is missing from PATH, so the format hook cannot run. I formatted with `sbt storage/scalafmt` instead.

### 8. BLOCKED-ON
sbt check marker (owner: human; replaced by sbt quick for this phase)

### 9. RISKS AND FOLLOW-UPS
- The openCypher CSV details and the PutVectors overwrite semantics are UNVERIFIED and need a live check first.
- A Retryable failure on `startLoad` could submit the same load job twice. Consider no retry, or checking job status first.
- The Neptune ledger stays at SUBMITTED. A status-polling `confirm` step that advances it to COMPLETED or FAILED is not built.
- Vector puts that fail after retries are recorded as rejections, and the ledger entry is still marked COMPLETED with a rejected count. The human may prefer FAILED.
- The coauthor evidence check confirms that the works are present in the load. It does not check that both endpoints AUTHORED each work; that check could be added.
- Non-finite doubles are written as empty Neptune fields.
- An EvidenceBundle over 400 KB is refused; there is no S3 offload.
- The in-memory `TableRowSource` loads whole tables into memory. The real Parquet adapter should stream.
- Readings R1 to R3 are still pending human confirmation. The code follows them: no EvidenceBundle TTL, and full table names.
