1. **STATUS:** COMPLETE (read-only step. No edits, no sbt, no AWS calls.)

2. **REQUEST:** A dependency-requirements note for implementing `modules/storage` in Phase 7 Step 4.

3. **FILES CHANGED:** none.

4. **COMMANDS RUN:** none. I used only the Read, Grep and Glob tools.

5. **TESTS:** NOT RUN. This step is read-only and the task said not to run sbt.

6. **PROVENANCE:**
- Repository files read: `C:\Users\kalvi\scholarchain\project\Dependencies.scala`, `C:\Users\kalvi\scholarchain\build.sbt` (storage is at lines 77-79: `dependsOn(core)` with only commonSettings), `C:\Users\kalvi\scholarchain\modules\core\src\main\scala\LoadManifest.scala` (working-tree version, which has uncommitted changes), `C:\Users\kalvi\scholarchain\modules\core\src\main\scala\Config.scala`, and a grep of `GraphIds.scala`.
- aws-docs MCP: the harness reported it as failed (`CONNECTION_CLOSED`). No `mcp__aws-docs__*` tool was available in this session, so I could not try a call. **I retrieved no AWS documentation.** Every AWS API, artifact or version statement below comes from my own knowledge and is UNVERIFIED unless it is marked as coming from a repository file.

---

## Design premise: what stays dependency-free

Most of storage needs nothing beyond `core` (upickle/ujson) and scalatest:
- **Ports** (Scala traits): `ObjectStore`, `GraphBulkLoader`, `GraphReader` (read-only openCypher), `KeyValueTables` (conditional put/get/update with TTL), `VectorIndex` (batch put and query), `Embedder`, and `TableRowSource` (reads exported table rows).
- **Domain logic:** manifest-driven planning, idempotency through `LoadManifest.isIdempotentSkip`, Neptune CSV rendering, item mapping and TTL calculation, batching and backoff policy, query templates and the read-only guard, and the provenance records.
- **In-memory fakes** for every port, in `src/test`.

This means all behavior tests need no new dependencies. The AWS SDK appears only in thin adapter classes. Adapter wiring tests can use a hand-written `SdkHttpClient` stub or an `ExecutionInterceptor` that captures requests. That needs no LocalStack, no DynamoDB Local (whose sqlite4java native libraries I'd avoid) and no network.

## Dependency table

| # | group:artifact | Purpose / port-adapter | Scope (why narrowest) | Transitive weight / exclusions | Scala 3 |
|---|---|---|---|---|---|
| 1 | `software.amazon.awssdk:s3` | `ObjectStore` adapter: reads manifests and `_RUN.json`, writes Neptune bulk-load CSVs and the ArtifactRegistry blobs | Compile (adapter code calls `S3Client`) | Pulls sdk-core, aws-core, regions (the endpoint metadata is several MB), auth/http-auth, and **shaded** Jackson (`third-party-jackson-core`), so no Jackson conflict. Service POMs also declare `apache-client` and `netty-nio-client` at runtime: **exclude both** (see #6). UNVERIFIED | Java, fine |
| 2 | `software.amazon.awssdk:dynamodb` | `KeyValueTables` adapter for RunLedger, EntityLinkCache, QuerySession, EvidenceBundle and ArtifactRegistry: `PutItem`/`UpdateItem` with `ConditionExpression`, `BatchWriteItem` with retry of unprocessed items, and the TTL attribute written as epoch seconds | Compile | Same core as #1. **Do not add `dynamodb-enhanced`**: its bean/immutable schemas are a poor fit for Scala 3 case classes and add reflection. A low-level `AttributeValue` mapper is small. Enabling TTL on a table (`UpdateTimeToLive`) belongs to infra/Terraform, not to the adapter | Java, fine |
| 3 | `software.amazon.awssdk:neptunedata` | `GraphBulkLoader` (`StartLoaderJob`, `GetLoaderJobStatus`) and `GraphReader` (`ExecuteOpenCypherQuery` with `parameters`) | Compile | Same core. API names are UNVERIFIED | Java, fine |
| 4 | `software.amazon.awssdk:s3vectors` | `VectorIndex` adapter: `PutVectors` in batches, `QueryVectors`, `GetVectors`. No delete calls | Compile | Same core. **Whether the artifact exists, from which SDK release, and the per-call batch limit are all UNVERIFIED** | Java, fine |
| 5 | `software.amazon.awssdk:bedrockruntime` | `Embedder` adapter (`InvokeModel` with `models.embeddingModelId`). Only if the human confirms storage owns embedding calls; Stage 8 and the LoadManifest doc ("embedding is storage's job") say it does | Compile | Same core. UNVERIFIED | Java, fine |
| 6 | `software.amazon.awssdk:url-connection-client` | Sync HTTP client, built explicitly in the adapters so the SDK never discovers one through the classpath | Compile (we call `UrlConnectionHttpClient.builder()`; that choice is deterministic). Runtime would be enough only if we relied on SPI discovery, which I do not recommend | Smallest option and JDK-only. Alternatives: `apache-client` (connection pooling, a few httpclient/httpcore jars, a fine fallback if throughput needs it) or `netty-nio-client` (async only, heavy, and it would put Netty on the services classpath). **Exclude `netty-nio-client` and `apache-client` from #1-#5** via `exclude(...)` or `excludeDependencies` on the storage project | Java, fine |
| 7 | `software.amazon.awssdk:sts` | Lets the default credential provider chain do web-identity/IRSA and assume-role profiles | **Runtime** (the chain loads it reflectively and our code never references it). UNVERIFIED | Small | Java, fine |
| 8 | (open question) Parquet reader, e.g. `org.apache.parquet:parquet-hadoop` plus a Hadoop runtime | `TableRowSource` adapter: export tables are `TableFormat.Parquet` (repository fact), so loaders for Neptune CSV, DynamoDB items and S3 Vectors must read Parquet rows | Compile, if adopted | **Heaviest item.** parquet-hadoop still expects Hadoop `Configuration` and FileSystem classes. The ledger already has the shaded `hadoop-client-api`/`hadoop-client-runtime`, but a Hadoop runtime in services/rag through storage would be large. See open question Q1 | Java, fine |
| — | scalatest (present), upickle/ujson (via core) | Tests. JSON for the openCypher `parameters` string and for mapping the SDK `Document` results | Test / via core | none new | present |

**Not needed:** the Neo4j/Bolt driver, a standalone SigV4 signer or HTTP library, `secretsmanager` (Neptune and DynamoDB use IAM auth, and storage reads no secret values), OpenSearch clients, the S3 Transfer Manager or CRT, and any Scala 2-only AWS wrapper (zio-aws and similar). **No Scala 2-only artifact is required.**

## How openCypher reaches Neptune, and how read-only is enforced

**Recommendation: AWS SDK v2 `neptunedata` `ExecuteOpenCypherQuery`, with `openCypherQuery` plus a JSON `parameters` string.** It does SigV4 signing for IAM auth through the provider chain, needs no extra library, and supports parameters natively.
- **Bolt (Neo4j Java driver)** needs a custom SigV4 auth token and brings its own (possibly shaded) Netty stack. Rejected.
- **Hand-signed HTTP** would reimplement neptunedata. Rejected.

Read-only defense in depth (layers 1 and 2 are outside storage):
1. IAM: the runtime role gets only `neptune-db:ReadDataViaQuery`, without `WriteDataViaQuery` or `DeleteDataViaQuery`. This is infra-engineer's job and the human approves it as a security change. Action names are UNVERIFIED.
2. Use the cluster **reader** endpoint for runtime reads. Config has a single `storage.neptuneEndpoint` (repository fact), so it needs a separate reader endpoint key (Q3).
3. In storage: `GraphReader` exposes only a closed set of named query templates, and values are passed only as parameters, never interpolated. A lexical guard rejects any template containing `CREATE|MERGE|SET|DELETE|DETACH|REMOVE|CALL|LOAD CSV|FOREACH`. Results are size- and time-bounded. The bulk loader is a separate port and adapter instance that the runtime never sees.

## BOM, overrides and conflict risks

- **No native BOM in sbt.** Use one ledger value (`Versions.awsSdk`) for every `software.amazon.awssdk` artifact. To be safe, add `dependencyOverrides` pinning sdk-core, aws-core, regions, http-client-spi, auth, utils and the like to the same value, so mixed versions cannot arise.
- **slf4j:** the SDK depends on `slf4j-api` (I believe a 1.7.x line, UNVERIFIED). services puts logback 1.5.x on its runtime classpath, which needs slf4j 2.x. Recommend `dependencyOverrides += "org.slf4j" % "slf4j-api" % Versions.slf4j` on storage, rag and services. Note that the existing `Dependencies.slf4jApi` is Test-scoped, so the override needs a scope-free form.
- **Jackson/Netty and Spark:** classpaths are per project. storage, rag and services never share a classpath with spark or hadoop. The SDK's Jackson is shaded, and Netty is excluded under #6. The remaining risk is `tests`: if it later does `dependsOn(storage, hadoop % "test->test")`, check for slf4j and commons-logging clashes there (jcl-over-slf4j is already used).
- **Assembly/Docker:** `META-INF/services` concat already exists for job jars. services uses native-packager, not assembly, so the SDK's SPI files are safe there.

## Exact list to hand build-engineer (versions to be pinned by build-engineer and dependency-updater)

1. `Versions.awsSdk`: one value for all `software.amazon.awssdk` artifacts.
2. Compile, storage: `software.amazon.awssdk:s3`, `dynamodb`, `neptunedata`, `s3vectors`, `url-connection-client`, and `bedrockruntime` (pending Q2).
3. Runtime, storage: `software.amazon.awssdk:sts`.
4. Exclusions on storage: `software.amazon.awssdk:netty-nio-client` and `software.amazon.awssdk:apache-client`.
5. `dependencyOverrides` on storage, rag and services: `org.slf4j:slf4j-api` = `Versions.slf4j`, plus the SDK core artifacts = `Versions.awsSdk`.
6. Parquet reader: hold until Q1 is decided.
7. No new Test dependencies (scalatest only).

## Open questions for the human

- **Q1 (Parquet):** storage must read Parquet exports, and Neptune's bulk loader does not read Parquet (UNVERIFIED). Options:
  - (a) storage takes parquet-hadoop plus a Hadoop runtime (heavy, and it flows into rag and services);
  - (b) spark also emits loader-ready files (Neptune openCypher CSV, JSONL for DynamoDB and vectors). This is a core `TableFormat` change for domain-engineer and spark-engineer;
  - (c) a separate loader-only module or CLI that holds the Parquet dependency. That changes the module boundary table, so it is a constitutional change for factory-engineer.
  
  I lean toward (b).
- **Q2:** Confirm storage owns the Bedrock embedding adapter, with rag reusing the `Embedder` port at query time.
- **Q3 (core config, domain-engineer):** add a Neptune reader endpoint and port, the Neptune loader IAM role ARN (`StartLoaderJob` requires one), and a bulk-load staging prefix. None of these are in `ConfigKeys.all` today.
- **Q4:** S3 Vectors `PutVectors` overwrites an existing key (UNVERIFIED). The contract says "new runId means upsert by key", but my role invariant forbids overwrites without approval. Either the human approves key-upsert semantics for vectors and DynamoDB items, or keys must include the runId.
- **Q5:** Should local SSO profiles be supported? That would add `sso` and `ssooidc` at Runtime.

## UNVERIFIED items (no documentation retrieved, aws-docs MCP failed)

- That `software.amazon.awssdk:s3vectors` exists, and from which SDK release (I believe it came after the July 2025 S3 Vectors preview launch). Also its operation names (`PutVectors`, `QueryVectors`, `GetVectors`) and its batch-size limit.
- The `neptunedata` operations `ExecuteOpenCypherQuery` (the `parameters` field, results as `Document`), `StartLoaderJob` and `GetLoaderJobStatus`, and the release that added them.
- The IAM actions `neptune-db:ReadDataViaQuery`, `WriteDataViaQuery` and `DeleteDataViaQuery`.
- That the Neptune bulk loader formats (csv, opencypher, RDF formats) exclude Parquet.
- That SDK service POMs pull `apache-client` and `netty-nio-client` at runtime, that the SDK shades Jackson, the SDK's slf4j-api line, and that `sts` is loaded reflectively by the credential chain.
- The `bedrockruntime` `InvokeModel` request shape for the configured embedding model.

7. **ROUTED OUT:**
- Ledger and build entries: build-engineer (versions by dependency-updater).
- Config keys in Q3 and any `TableFormat` change: domain-engineer (`modules/core`).
- Spark-side loader-ready exports: spark-engineer.
- IAM read-only role, reader endpoint, TTL enablement and the S3 VPC endpoint for the loader: infra-engineer, with human approval.
- A module-boundary change (Q1 option c): factory-engineer, with human ratification.

8. **BLOCKED-ON:** none for this step. Step 4 implementation of the Parquet-reading loaders is blocked until Q1 is decided (owner: human).

9. **RISKS AND FOLLOW-UPS:**
- Every version and API existence claim above must be verified once aws-docs works or build-engineer resolves the artifacts.
- The working tree has uncommitted changes to `LoadManifest.scala` and `LoadManifestChecks.scala`. This note reflects the working-tree content.
