## Phase 7 step 3b: storage config keys in modules/core (domain-engineer)

1. **STATUS:** COMPLETE for the requested work. `sbt quick` passed. BLOCKED-ON: sbt check marker (owner: human; replaced by sbt quick for this phase). As instructed, I did not run `sbt check`. The Stop hook kept refusing completion because the marker is stale.

2. **REQUEST:** Additively add every storage-loader config key that is still missing (the Neptune reader endpoint, port, loader role ARN and bulk-load staging prefix approved in decision 5, plus the S3, DynamoDB, S3 Vectors, retry, TTL and Neptune-bound keys) and expose a typed `StorageSettings` reader.

3. **FILES CHANGED** (all inside modules/core):
- Modified: `C:\Users\kalvi\scholarchain\modules\core\src\main\scala\Config.scala` (26 new keys in `ConfigKeys.all`, new case classes, the new reader `ConfigLoader.storage`, and the env var list in the doc comment). scalafmt reformatted it through sbt.
- Created: `C:\Users\kalvi\scholarchain\modules\core\src\test\scala\StorageConfigSpec.scala`
- Not touched: `scholarchain-defaults.json` (no new defaults ship), and every other module's files.
- Already modified before this step and not touched by me: `LoadManifest.scala`, `LoadManifestChecks.scala` and `LoadManifestContractSpec.scala` in core (step 1); `build.sbt` and `project/Dependencies.scala` (build-engineer). `core/scalafmt` checked all core sources but reformatted only `Config.scala` and the new spec.

4. **COMMANDS RUN:**
- `tasklist | grep -i -E "java|sbt"`: no java or sbt process was running before I started (exit 0).
- `sbt -batch "core/scalafmt; core/Test/scalafmt; core/testOnly scholarchain.core.StorageConfigSpec scholarchain.core.ConfigContractSpec scholarchain.core.ErConfigSpec"`: exit 0.
- `sbt -batch quick` (filtered through grep, run in the background): exit 0.
- A PowerShell process inspection was denied by the permission classifier. I did not retry it.

5. **TESTS:**
- Targeted run, lines observed: `Total number of tests run: 41`, `Suites: completed 3, aborted 0`, `Tests: succeeded 41, failed 0, canceled 0, ignored 0, pending 0`, `All tests passed.`, `[success] Total time: 64 s`.
- `sbt quick`, lines observed:
  - `Tests: succeeded 59, failed 0` (13 suites)
  - `succeeded 38, failed 0` (1 suite)
  - `succeeded 94, failed 0` (6 suites)
  - `succeeded 89, failed 0, ... pending 1` (8 suites)
  - five `Passed: Total 0` lines
  - `[success] Total time: 1136 s (0:18:56.0), completed Nov 22, 2026, 3:34:44 AM`
- Result: PASS.
- Caveat: `testQuick` skips tests that already passed and are unchanged. The core config suites are covered by the targeted run above, which ran on the final formatted content.

New tests in `StorageConfigSpec`:
- storage: every new key resolves into typed StorageSettings
- storage: env vars alone supply every value; overrides beat env vars
- storage: numbers in files are accepted as text
- storage: each missing required key is rejected, naming the key and env var
- storage: a bad role ARN is rejected (also covers a mismatch with `aws.accountId`)
- storage: non-positive or non-integer numeric values are rejected (covers `vectorWriteBatchSize=0` and port 65536)
- storage: secret-shaped values are rejected in every layer (an AKIA key and a PEM header, in the file, env and override layers)
- storage: bad bucket names, hosts, prefixes, table and index names are rejected
- storage: prefixes must not overlap; tables and indexes must be distinct
- configurations without the storage keys still load for every other reader (settings, policy, deployment, hadoop)
- the new keys are additive: every pre-Phase-7 key keeps its name and env var

These tests reference new symbols, so they cannot pass without the change.

### New keys

All are strings in the config wire format. All are required by `ConfigLoader.storage` only. None has a code default or a shipped default. Every env var is `SCHOLARCHAIN_` followed by the suffix shown.

| Key | Env var suffix | Type | Validation | Purpose |
|---|---|---|---|---|
| `storage.prefix.raw` | `S3_PREFIX_RAW` | prefix | prefix rule (P) | raw inputs |
| `storage.prefix.curated` | `S3_PREFIX_CURATED` | prefix | P | curated tables |
| `storage.prefix.graph` | `S3_PREFIX_GRAPH` | prefix | P | graph exports |
| `storage.prefix.semanticContext` | `S3_PREFIX_SEMANTIC_CONTEXT` | prefix | P | semantic-context docs |
| `storage.prefix.reports` | `S3_PREFIX_REPORTS` | prefix | P | run reports |
| `storage.prefix.logs` | `S3_PREFIX_LOGS` | prefix | P | logs |
| `storage.prefix.bulkLoadStaging` | `S3_PREFIX_BULK_LOAD_STAGING` | prefix | P | Neptune bulk-load staging (decision 5) |
| `storage.neptuneReaderEndpoint` | `NEPTUNE_READER_ENDPOINT` | host | DNS host, at least one dot, no scheme, port or path, at most 253 chars | read-only queries (decision 5) |
| `storage.neptunePort` | `NEPTUNE_PORT` | int | 1..65535 | port shared by writer and reader; the existing endpoint key has no port (decision 5) |
| `storage.neptuneLoaderRoleArn` | `NEPTUNE_LOADER_ROLE_ARN` | ARN | `arn:aws(-x)*:iam::<12 digits>:role/<path/name>`; the account must equal `aws.accountId` when that is set | bulk-loader role (decision 5) |
| `storage.neptuneQueryTimeoutMs` | `NEPTUNE_QUERY_TIMEOUT_MS` | int | >= 1 | read query timeout |
| `storage.neptuneResultRowLimit` | `NEPTUNE_RESULT_ROW_LIMIT` | int | >= 1 | result row bound |
| `storage.table.runLedger` | `DYNAMO_TABLE_RUN_LEDGER` | table | `[A-Za-z0-9_.-]{3,255}`; the five names must be distinct | RunLedger |
| `storage.table.entityLinkCache` | `DYNAMO_TABLE_ENTITY_LINK_CACHE` | table | same | EntityLinkCache |
| `storage.table.querySession` | `DYNAMO_TABLE_QUERY_SESSION` | table | same | QuerySession |
| `storage.table.evidenceBundle` | `DYNAMO_TABLE_EVIDENCE_BUNDLE` | table | same | EvidenceBundle |
| `storage.table.artifactRegistry` | `DYNAMO_TABLE_ARTIFACT_REGISTRY` | table | same | ArtifactRegistry |
| `storage.ttl.querySessionSeconds` | `DYNAMO_TTL_QUERY_SESSION_SECONDS` | int | >= 1 | QuerySession item TTL |
| `storage.vectorIndexes.researcherProfile` | `VECTOR_INDEX_RESEARCHER_PROFILE` | index | `[a-z0-9][a-z0-9.-]{1,61}[a-z0-9]`, no `..`; the five names must be distinct | researcher-profile-v1 (proposed) |
| `storage.vectorIndexes.collaborationCommunity` | `VECTOR_INDEX_COLLABORATION_COMMUNITY` | index | same | collaboration-community-v1 |
| `storage.vectorIndexes.paperAbstract` | `VECTOR_INDEX_PAPER_ABSTRACT` | index | same | paper-abstract-v1 |
| `storage.vectorIndexes.collaborationPath` | `VECTOR_INDEX_COLLABORATION_PATH` | index | same | collaboration-path-v1 |
| `storage.vectorIndexes.topicInstitutionSummary` | `VECTOR_INDEX_TOPIC_INSTITUTION_SUMMARY` | index | same | topic-institution-summary-v1 |
| `storage.vectorWriteBatchSize` | `VECTOR_WRITE_BATCH_SIZE` | int | >= 1 | vectors per put call |
| `storage.retry.maxAttempts` | `STORAGE_RETRY_MAX_ATTEMPTS` | int | >= 1 | retry attempts |
| `storage.retry.baseBackoffMs` | `STORAGE_RETRY_BASE_BACKOFF_MS` | int | >= 1 | base backoff |

**Prefix rule (P):**
- 1 to 256 characters from `[A-Za-z0-9!_.*'()/-]`.
- Ends with `/` and does not start with `/`.
- No empty, `.` or `..` segment.
- No prefix may equal another prefix or be a parent of one.

**Existing keys reused, not added:** `aws.region`, `aws.accountId`, `storage.dataBucket` (the single bucket that holds every prefix), `storage.vectorBucket`, `storage.neptuneEndpoint` (the writer), `models.embeddingModelId` and `models.embeddingDimensions`. The storage reader applies new checks to them: bucket-name shape for both buckets, host shape for the writer endpoint, and dimensions >= 1. The region and account checks are the same as in `deployment`. `DeploymentSettings` and `ConfigLoader.deployment` are unchanged. The existing `checkValue` credential rule applies to every new key in every layer.

### StorageSettings shape and reader
Reader: `ConfigLoader.storage(cfg: ResolvedConfig): Either[List[ValidationError], StorageSettings]`. It is not part of `Settings`, so `settings`, `policy`, `deployment`, `hadoop` and `entityResolution` are unchanged.

```scala
StorageSettings(awsRegion: String, awsAccountId: Option[String], s3: S3Layout, neptune: NeptuneSettings,
  dynamo: DynamoTables, vectors: VectorSettings, retry: RetrySettings)
S3Layout(dataBucket, rawPrefix, curatedPrefix, graphPrefix, semanticContextPrefix, reportsPrefix, logsPrefix, bulkLoadStagingPrefix)
NeptuneSettings(writerEndpoint, readerEndpoint, port: Int, loaderRoleArn, queryTimeoutMs: Int, resultRowLimit: Int)
DynamoTables(runLedger, entityLinkCache, querySession, evidenceBundle, artifactRegistry, querySessionTtlSeconds: Int)
VectorSettings(bucket, indexes: VectorIndexes, embeddingModelId, embeddingDimensions: Int, writeBatchSize: Int)
VectorIndexes(researcherProfile, collaborationCommunity, paperAbstract, collaborationPath, topicInstitutionSummary)  // .all
RetrySettings(maxAttempts: Int, baseBackoffMs: Int)
```

### Wire format
- The change is purely additive. `ConfigKeys.ContractVersion` stays 1.
- No existing key name, env var or value encoding changed, and a test asserts this for the pre-Phase-7 keys.
- `scholarchain-defaults.json` is unchanged, so the existing test that asserts its exact key set still passes.
- Existing config files, including `modules/spark/config/spark-values.PROVISIONAL.json` and `modules/entity-resolution/config/er-values.PROVISIONAL.json`, still parse, because no key was removed. The spark and entity-resolution suites passed in `sbt quick`.
- No stable ID or record serialization changed.

6. **PROVENANCE:**
- Inputs read: `docs/agent-runs/phase-07/decisions-2026-11-22.md` (decision 5), `step2-storage-engineer-dependency-note.md` (Q3 and the design), `Config.scala` and `scholarchain-defaults.json` in the working tree on HEAD 66645fa, `Validation.scala`, `ConfigContractSpec.scala`, and `Records.scala` (`EvidenceBundle`).
- The test results above are the lines I observed. Previous Spark report timings (PipelineSpec about 719 s) explain the 19-minute `quick` run.
- Validation shapes for S3 Vectors index names, bucket names and Neptune hosts come from my own knowledge, not from AWS documentation. They are UNVERIFIED and deliberately conservative.

7. **ROUTED OUT:**
- **EvidenceBundle TTL:** not added. Bundles carry provenance and are cited by answers, so I do not consider them disposable without a decision. Owner: human. If approved, domain-engineer adds `storage.ttl.evidenceBundleSeconds`.
- **Real values** for the region, buckets, endpoints, role ARN, table names, sizes and timeouts in the dev environment config, and enabling TTL on the QuerySession table: infra-engineer (Terraform), with human approval for the IAM role.
- **Using `StorageSettings`** in the loaders: storage-engineer, Step 4.

8. **BLOCKED-ON:** sbt check marker (owner: human; replaced by sbt quick for this phase). The human can refresh it with `bash .claude/hooks/verify-tests-ran.sh run`.

9. **RISKS AND FOLLOW-UPS:**
- **Table names are full names.** They are not suffixes of the existing `storage.dynamoTablePrefix`, and the reader does not check that they start with it. The human should confirm this reading.
- **Proposed index names** (researcher-profile-v1 and so on) are documented next to the keys but are not shipped as defaults, because they are deployment values. Shipping them as defaults would mean changing the defaults resource and its test.
- **Unverified naming rules.** If AWS rules for index or bucket names turn out to differ from my conservative regexes, the validation needs adjusting, and storage-engineer or infra-engineer should verify them. `vectorWriteBatchSize` has no upper bound because the S3 Vectors per-call limit is unverified.
- **Overlap rejection.** The reader rejects overlapping prefixes, for example staging under `graph/`. A layout that nests staging inside another area would need this rule relaxed.
- **Stricter checks for storage than for deployment.** The storage reader validates the existing `storage.dataBucket`, `storage.vectorBucket` and `storage.neptuneEndpoint` more strictly than `deployment` does. A config that `deployment` accepts could still fail `storage`, but only for the storage reader.
