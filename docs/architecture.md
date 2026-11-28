# ScholarChain architecture (DRAFT)

Status: DRAFT, written by documentation-engineer on 2026-11-28. It is derived from the committed code at HEAD `b812f18` (clean working tree), from `CLAUDE.md` ("Module dependency boundaries") and from `infra/terraform/`. Nothing shown here has run on AWS: every cloud path is not yet run. It has not been reviewed.

The HTTP route reference is a separate file: [`docs/api-routes.md`](api-routes.md).

## 1. Module dependencies (from `CLAUDE.md`)

An arrow means "may depend on". The edges below are exactly the ones in the `CLAUDE.md` table. Any edge not drawn is forbidden. `tests/` may depend on any module and is not drawn.

```mermaid
flowchart BT
  core["core<br/>records, stable IDs, serialization and config contracts"]
  hadoop["hadoop"] --> core
  er["entity-resolution"] --> core
  spark["spark"] --> core
  spark --> er
  storage["storage"] --> core
  rag["rag"] --> core
  rag --> storage
  services["services"] --> core
  services --> rag
  services --> storage
```

Boundary rules that shape the two diagrams below (`CLAUDE.md`, "Module dependency boundaries"):

- `hadoop` and `spark` never depend on `storage`, `rag` or `services`. Their outputs reach the stores only as files that follow `core` contracts, loaded by `storage` loaders.
- `storage` makes outbound HTTP only to the configured embedding-provider host, only through `java.net.http`, with spend caps and key redaction. The code allowlists `api.voyageai.com` or a loopback host (`modules/core/src/main/scala/Config.scala:651-652`; `modules/storage/src/main/scala/Embedders.scala:134-140`).
- Generation calls happen only in `services` (`AnthropicLlm`, allowlisted host `api.anthropic.com`: `Config.scala:654-656`; `modules/services/src/main/scala/AnthropicLlm.scala:89-91`, `:361-368`).
- `services` is the only inbound HTTP layer. `rag` has no HTTP transport.

## 2. Build-time data flow

```mermaid
flowchart LR
  subgraph DS["datasets/** (dataset-engineer)"]
    M["dataset-manifest.yaml<br/>+ samples (SHA-256 pinned)"]
  end
  subgraph EMR["Bounded cloud pipeline: Step Functions + transient EMR (emr_enabled, human-applied)"]
    H["modules/hadoop<br/>five MapReduce jobs"]
    E["modules/entity-resolution<br/>clusters and decisions"]
    S["modules/spark<br/>canonical tables, temporal coauthorship graph, analytics"]
  end
  F["core-contract files in the S3 data bucket<br/>Parquet tables, _RUN.json,<br/>load-manifests/{neptune,dynamodb,s3vectors,s3}.json<br/>(core LoadManifest v1)"]
  subgraph LD["modules/storage LoaderMain (loader ECS task, Step Functions state LoadStores)"]
    LN["stage neptune"]
    LV["stage s3vectors<br/>(Voyage document embeddings, capped)"]
    LX["stage dynamodb: REFUSED<br/>(no DynamoDB manifest loader)"]
  end
  NEP[("Neptune<br/>bulk load from the S3 staging prefix")]
  S3V[("S3 Vectors<br/>5 indexes")]
  DDB[("DynamoDB<br/>RunLedger: LoaderProvenance")]
  VOY["api.voyageai.com<br/>(called from storage only)"]

  M --> H --> E --> S --> F
  F --> LN --> NEP
  F --> LV --> S3V
  LV -. "HTTPS, java.net.http" .-> VOY
  LN --> DDB
  LV --> DDB
  F -.-> LX
```

Notes and sources:

- **Datasets:** `datasets/dataset-manifest.yaml`; validation in `datasets/scripts/validate-manifest.sh` (`docs/data-lineage.md` section 2).
- **Order hadoop, then entity resolution, then Spark:** this is the logical lineage (`docs/data-lineage.md` sections 3-5). Spark depends on entity-resolution as a library (`CLAUDE.md`).
- **Cloud steps:** the state machine runs only `spark` and `hadoop` steps from published jars (`scripts/reproduce/run-bounded-pipeline.sh:34-43`). No committed steps file defines the cloud step layout for entity resolution, and no cloud run exists: not yet run.
- **State machine:** `ValidateInput`, `CreateCluster`, `RunSteps`, `TerminateCluster`, `MaybeLoad`, then `LoadStores`, then `Succeeded`. On failure it runs `TerminateClusterOnFailure` and then `PipelineFailed` (`infra/terraform/modules/pipeline/main.tf:276-451`).
- **EMR release label:** MapReduce availability on `emr-spark-8.1.0` is UNVERIFIED (`docs/agent-runs/phase-13b/human-gate.md` signed condition 3, line 9).
- **Handoff:** the core `LoadManifest` (`modules/core/src/main/scala/LoadManifest.scala:332-346`).
- **Loader:**
  - stages, order and exit codes: `modules/storage/src/main/scala/LoaderMain.scala:126-150`;
  - manifest location: `LoaderMain.scala:18-24`, `:174-200`;
  - Parquet bounds: `modules/storage/src/main/scala/Parquet.scala:46-93`;
  - the dynamodb stage is refused: `LoaderMain.scala:141-142`, `:384`;
  - document embeddings: `LoaderMain.scala:448-471`.
- **Neptune bulk load:** the neptune-loader role is assumed by Neptune and reads the bulk-load staging prefix only (`infra/terraform/modules/identity/main.tf:10`, `:382-395`).
- **S3 Vectors indexes:** the five index names are passed to the containers (`infra/terraform/main.tf:64-68`).
- **Measured:** every stage above has been run locally on committed samples only (`docs/data-lineage.md`). The loader, embeddings and all cloud stages: not yet run.

## 3. Runtime request flow

```mermaid
flowchart TB
  C["Client"]
  ALB["Optional HTTPS load balancer<br/>(ingress_enabled = false in dev;<br/>/v1/graph and /v1/graph/* answered 404)"]
  subgraph SVC["modules/services: query-api (ECS service)"]
    API["ApiServer + Router<br/>auth, admission, routes"]
    QS["QueryService<br/>sync/async jobs, idempotency, breaker"]
    GS["GraphService<br/>(routes only if graphApiEnabled; default off)"]
    RE["RuntimeEngine<br/>readiness preflights,<br/>evidence bundle persistence"]
    LLM["AnthropicLlm<br/>(implements the rag LlmPort)"]
  end
  subgraph RAG["modules/rag"]
    RT["CollaborationRuntime<br/>validate, plan, resolve and read graph,<br/>evidence bundle, synthesis, verification, audit"]
    PORTS["ports and bridges:<br/>LlmPort, GraphResearcherDirectory,<br/>SemanticRetriever, DynamoAuditSink"]
  end
  subgraph STO["modules/storage adapters"]
    GR["ReadOnlyGraphReader<br/>(closed query templates)"]
    EMB["VoyageEmbedder input_type=query<br/>+ CappedEmbedder"]
    VS["S3VectorsAdapter"]
    OS["S3ObjectStore"]
    KV["DynamoKeyValueStore<br/>DynamoAuditStore, EvidenceBundles"]
  end
  NEP[("Neptune reader endpoint")]
  S3V[("S3 Vectors")]
  S3[("S3 data bucket")]
  DDB[("DynamoDB<br/>Audit, EvidenceBundle")]
  VOY["api.voyageai.com"]
  ANT["api.anthropic.com"]
  SM["Secrets Manager<br/>(injected by ECS at task start)"]

  C --> ALB --> API
  C -. "direct, when no load balancer" .-> API
  API --> QS --> RE --> RT
  API --> GS --> GR
  RT --> PORTS
  PORTS -->|"LlmPort"| LLM
  LLM -->|"HTTPS, java.net.http"| ANT
  PORTS --> GR --> NEP
  PORTS --> EMB -->|"HTTPS, java.net.http"| VOY
  PORTS --> VS --> S3V
  PORTS --> OS --> S3
  PORTS --> KV --> DDB
  RE --> KV
  SM -. "VOYAGE_API_KEY, ANTHROPIC_API_KEY,<br/>SCHOLARCHAIN_API_TOKEN as env vars" .-> SVC
```

Notes and sources:

- **Route table, auth and probes:** `modules/services/src/main/scala/Application.scala:28-171`; details in `docs/api-routes.md`.
- **Graph switch:** off by default (`modules/services/src/main/scala/ServiceSettings.scala:92`, read at `:271`). Terraform refuses it in `dev` and with ingress (`infra/terraform/variables.tf:589-604`). The load balancer denies `/v1/graph` paths (`infra/terraform/modules/runtime/ingress.tf:6-9`, `:94-110`). Ingress defaults to off and stays off in dev (`infra/terraform/variables.tf:606-610`; `infra/terraform/environments/dev.tfvars:74`).
- **Wiring:** `modules/services/src/main/scala/Wiring.scala:159-385`.
  - The AWS ports are built with no Neptune writer (`Wiring.scala:187-204`).
  - There are two read-only graph readers, so retries never multiply (`Wiring.scala:176-180`, `:288-292`).
  - The query-time Voyage embedder is wrapped in `CappedEmbedder` (`Wiring.scala:319-331`).
  - Evidence bundles go to the EvidenceBundle table (`Wiring.scala:332`).
- **Runtime stages:** derived from the answer record (`modules/services/src/main/scala/QueryViews.scala:272-285`).
- **Bridges:**
  - `DynamoAuditSink` writes `rag:<requestId>`: `modules/rag/src/main/scala/StorageBridges.scala:29-43`.
  - `GraphResearcherDirectory`: `StorageBridges.scala:128-171`.
  - The services shim `ReaderQueryPort` accepts closed templates only (`Wiring.scala:28-68`); its removal is a rag-engineer follow-up (`docs/agent-runs/phase-13b/open-items.md` section A7).
- **Runtime IAM** (`infra/terraform/modules/identity/main.tf:195-277`):
  - `s3:GetObject` on the published `semantic_context`, `graph` and `curated` prefixes, and `s3:ListBucket` on the data bucket limited to those prefixes (`:198-212`).
  - Get and Put on QuerySession and EvidenceBundle (`:213-217`). Put and Get on Audit (`:223-227`).
  - GetItem on `entity_link_cache`, `run_ledger` and `artifact_registry` (`:228-232`).
  - S3 Vectors queries (`:233-237`). Read-only on Neptune: `neptune-db:connect`, `ReadDataViaQuery` and `GetQueryStatus` (`:238-242`).
  - A conditional `BedrockInvoke` statement, present only when a runtime model ARN is configured (Bedrock selected) (`:243-250`).
  - No secretsmanager grant (`:275-276`).
- **Secrets:**
  - The secret ARN mapping is in `infra/terraform/main.tf:82-110`.
  - query-api receives all three variables; the loader receives `VOYAGE_API_KEY` only.
  - The adapters read the key at call time from the variable named in config (`Config.scala:354-358`).
- **Ordering residual:** the runtime writes the audit entry before services stores the bundle (review-4 F2; `Wiring.scala:86-88`). Accepted for the short single-user dev window only (`docs/agent-runs/phase-13b/human-gate.md` signed condition 1, line 7).
- **Live runtime on dev:** not yet run. Live latency: not yet run. Live cost: not yet run.

## 4. Mismatches found (reported, not changed here)

| Where | What the text says | What the committed code shows | Owner |
|---|---|---|---|
| `infra/terraform/modules/runtime/ingress.tf:90-93` (comment) | "There is NO service-side switch yet" for `/v1/graph/*` | The service-side switch exists and defaults to off (`ServiceSettings.scala:92`; `Application.scala:55-66`) | infra-engineer |
| `infra/terraform/main.tf:351-358` (check `query_api_not_ready_behind_alb`), `infra/terraform/modules/runtime/ingress.tf:38`, `scripts/smoke/smoke-test.sh:26-29`, `:123` | `/readyz` answers 503 "until production adapters exist" | The production wiring exists (`Wiring.scala:159-385`). `/readyz` is 200 when all three checks pass. Live result: not yet run | infra-engineer |

The module diagram in section 1 matches the `CLAUDE.md` table edge for edge. I found no committed Terraform resource that contradicts the module boundaries.
