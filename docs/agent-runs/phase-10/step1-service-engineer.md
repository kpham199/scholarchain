# Phase 10 step 1: service-engineer report

service-engineer, delivered 2026-11-23T22:27:56.825Z (UTC). Transcribed: extracted mechanically from the agent's SubagentHandback call in the Phase 10 session transcript, and reproduced exactly between the rules below. Not byte-verified against an agent-written original; the agent wrote no file. SHA-256 of the body (UTF-8, between the rules, excluding the newline after each rule): `1d431cc8429b6e659c560ca15680a1bf41c7366ec8b5d13a8079c196f90c8f30`.

---
## Phase 10 step 1 report (service-engineer)

The REST service layer is built and `sbt check` passes. The Stop-hook marker is now recorded, and the hook's `check` returns 0.

**1. STATUS:** COMPLETE

**2. REQUEST:** Implement the ScholarChain REST service layer in `modules/services/**` (main code and tests), reusing the Phase 9 runtime and its ports. Satisfy the four Phase 9 gate conditions and the required tests from the work order.

**3. FILES CHANGED** (all new, all inside `modules/services/**`)
- Main code, in `C:\Users\kalvi\scholarchain\modules\services\src\main\scala\`:
  - `ServiceSettings.scala`: services-local settings and auth settings.
  - `ApiError.scala`: the typed error model.
  - `Resilience.scala`: circuit breaker, Prometheus metrics, authenticator, random IDs.
  - `Http.scala`: the JDK HTTP server, the bounded pool, the router, and request parsing (405, 415 and 413).
  - `Stores.scala`: ports plus bounded in-memory stores for idempotency, jobs and query records.
  - `QueryViews.scala`: every query, job, explain and evidence JSON view, and the fixed abstention messages. The gate conditions are enforced here.
  - `QueryService.scala`: the `QueryEngine` port, request validation, sync and async execution, and the worker pools.
  - `GraphService.scala`: graph exploration.
  - `Application.scala`: the route table, readiness, wiring, and the `ServiceMain` entry point.
- Tests, in `C:\Users\kalvi\scholarchain\modules\services\src\test\scala\`:
  - `ServiceFakes.scala` (the fakes and the loopback test harness)
  - `QueryApiSpec.scala`, `GateConditionsSpec.scala`, `EvidenceExplainSpec.scala`, `GraphApiSpec.scala`, `OpsAndUnitSpec.scala`
- Not touched: `build.sbt`, `project/**`, `docs/agent-runs/**`, and the `.claude/` files. The hook's own `run` mode wrote `.claude/.last-test-run`; I never edited it.

**4. COMMANDS RUN**

| Command | Exit status |
|---|---|
| Read-only `cat`, `grep`, `sed`, `ls`, `wc` on repo files | 0 |
| `java -version` (OpenJDK 17.0.21.1, Microsoft build) | 0 |
| A `python3` patch attempt (Python is not installed; I used the Edit tool instead) | 49 |
| `sbt -batch "services/compile"` (no warnings) | 0 |
| `sbt -batch "services/scalafmtAll" "services/test"` (63 passed, 0 failed) | 0 |
| `sbt check`, run as a background task (2958 s; the hook did not record this run) | 0 |
| `bash .claude/hooks/verify-tests-ran.sh run`, which runs `sbt check` (2987 s; printed "recorded a successful 'sbt check' run") | 0 |
| `bash .claude/hooks/verify-tests-ran.sh check` | 0 |
| `tasklist`, `git status --short`, polling loops | 0 |

No aws, terraform or docker commands were run. The only network traffic was to the loopback test server (127.0.0.1, port 0). Only one sbt or java process ran at a time.

**5. TESTS:** `sbt check` **PASS**, through the hook's `run` mode.
- Last lines of the output:
  ```
  [info] Tests: succeeded 376, failed 0, canceled 0, ignored 7, pending 1
  [info] markTestRun: formatting, compilation and all tests passed.
  [success] Total time: 2987 s (0:49:47.0), completed Nov 23, 2026, 4:26:41 PM
  verify-tests-ran: recorded a successful 'sbt check' run in .claude/.last-test-run
  ```
- Totals in the order sbt printed them. sbt does not print module names next to the totals.
  - contractTest step: 64, 374.
  - markTestRun step: 400, 73, 65, 128, 57, 179, 63, 376 (7 ignored, 1 pending).
  - All had 0 failed.
- **services = 63** in 5 suites, which matches my 5 spec classes.
- rag = 179 and tests = 376 is my inference from the Phase 9 gate's attribution of the same numbers.

**Route table** (JSON throughout, versioned under `/v1`; "auth" means a token is required)

| Method | Path | Auth | Calls |
|---|---|---|---|
| POST | `/v1/query` | yes, JSON body | `QueryService.submit` (`mode` sync or async; `Idempotency-Key` supported) |
| GET | `/v1/jobs/{jobId}` | yes | `QueryService.job` |
| GET | `/v1/jobs/{jobId}/result` | yes | `QueryService.jobResult` |
| GET | `/v1/evidence/{evidenceId}` | yes | `QueryService.evidence` (ID form `q-<32hex>.G<n>` or `.S<n>`) |
| GET | `/v1/explain/{queryId}` | yes | `QueryService.explain` |
| GET | `/v1/graph/nodes/{nodeId}` | yes | `GraphService.node` |
| GET | `/v1/graph/nodes/{nodeId}/neighbors` | yes | `GraphService.neighbours` (`edgeTypes`, `window`, `depth`, `limit`, `cursor`, `timeoutMs`) |
| GET | `/healthz` | no | liveness only |
| GET | `/readyz` | no | checks auth, query engine, graph store and breakers |
| GET | `/metrics` | yes (configurable) | Prometheus text |

**Status-code mapping.** The error body is `{"error":{"code","message","requestId","traceId","details"?}}`.

| Status | Codes |
|---|---|
| 200 | answered, abstained and refused answers (an abstention is an answer, not an error) |
| 202 | async query accepted, with a `Location` header |
| 400 | `invalid_json`, `invalid_request`, `invalid_parameter`, `invalid_cursor`, `invalid_id` |
| 401 | `unauthorized`, with `WWW-Authenticate` |
| 404 | `not_found`, `query_not_found`, `job_not_found`, `evidence_not_found`, `node_not_found` |
| 405 | `method_not_allowed`, with an `Allow` header |
| 409 | `idempotency_key_conflict`, `idempotency_key_in_progress`, `job_not_ready`, `job_failed` |
| 413 | `payload_too_large` |
| 415 | `unsupported_media_type` |
| 422 | `unsupported_constraint`, `unsupported_edge_type` |
| 500 | `internal_error` |
| 502 | `downstream_failure` |
| 503 | `downstream_unavailable`, `circuit_open`, `overloaded`, `not_ready` (with `Retry-After`) |
| 504 | `upstream_timeout` |

Error bodies never carry stack traces, exception or store messages, internal host names or secrets. Tests plant such strings and check they don't come back.

**Timeout, retry and breaker policy**
- **HTTP requests:**
  - They run on a bounded pool, 16 threads and a queue of 64 by default.
  - When the pool is saturated, the request gets an immediate 503 `overloaded` and its body is not read.
  - `ServiceMain` also sets `sun.net.httpserver.maxReqTime=30` and `maxRspTime=120` (seconds).
- **Queries:**
  - A sync query waits `constraints.timeoutMs` (30 s by default), then returns 504 and cancels the job.
  - An async job is failed with `upstream_timeout` after 120 s by default.
  - The query pool has 4 threads and a queue of 32. When it is full, new queries get 503 `overloaded`.
- **Retries:**
  - The service does not retry queries, because model calls and audit writes are not idempotent. The Phase 9 runtime already retries model calls (`llmMaxAttempts`) and store reads.
  - Graph API reads use the storage `Retry`: 3 attempts, 100 ms base backoff with jitter, retryable failures only.
  - Graph requests have a 5 s deadline on a bounded pool, then 504.
- **Breakers:** there are two, `query-engine` and `graph-store`.
  - 5 consecutive failures open a breaker for 30 s, then one trial call is allowed (half-open).
  - These count as query failures: an engine exception, a timeout, or an abstention with `internal_error` or `audit_failed`. Other abstentions are answers and don't count.

**Dependency graph:** services depends on core, rag and storage only. No dependency was added. The server is the JDK's `com.sun.net.httpserver`. JSON uses ujson, which comes from upickle and reaches services through core's compile dependency.

**Authentication**
- Configuration-driven:
  - Bearer token by default (`Authorization: Bearer`), or an API key (`X-Api-Key`) when `SCHOLARCHAIN_SERVICES_AUTH_SCHEME=api-key`.
  - The token value is read once from the environment variable whose NAME is configured: `SCHOLARCHAIN_SERVICES_AUTH_TOKEN_ENV_VAR`, default `SCHOLARCHAIN_API_TOKEN`. The task definition should fill it from Secrets Manager.
- Handling of the token:
  - Only its SHA-256 is kept.
  - Comparison is constant-time: `MessageDigest.isEqual` on two fixed-length digests.
  - A missing token, one under 16 characters, or one containing whitespace fails closed: every protected route returns 401 and `/readyz` returns 503.
- In tests:
  - The dummy token is injected through a function, not a real environment variable.
  - A test confirms the token never appears in logs, and logs carry only IDs, route templates, status and duration.

**Phase 9 gate conditions** (each has named tests in `GateConditionsSpec`)
1. **Every abstention code reaches the client unchanged.**
   - The test reads all codes from `AbstainCodes` by reflection (17 today), so a code added later is covered automatically.
   - For each code it checks the query response, the async job result, explain, and metrics.
   - It also covers an unknown future code, several codes in one answer, and real-runtime `identity_not_found` and `audit_failed`.
   - The runtime's free-text detail is replaced by a fixed message per code.
2. **Refused or abstained answers carry no claims.** Tested with a stub answer that still holds verified claims, and with a real-runtime refusal when the audit store fails.
3. **`latencyMs = -1` means the clock failed.** It is shown as `latencyMs: null, clockFailed: true`. The metrics histogram refuses negative values, and a separate `scholarchain_query_clock_failures_total` counter records the failure. Tested with a stub and with the real runtime on a failing clock.
4. **Only verified, evidence-restated text reaches the client.**
   - Only VERIFIED claims are shown, using rag's `ClaimRendering.coreText`.
   - The real-runtime test confirms each shown text equals the attribute and stored value from the evidence record.
   - Model wording, model claim IDs (claims are renumbered `claim-<n>`), verifier reasons, LLM error strings and the runtime's composed `text` never appear in query, job, job result, explain or evidence responses.
   - The fake model also emits one UNSUPPORTED and one PARTIALLY_SUPPORTED claim, and the test confirms neither leaks.

**Reused Phase 9 components and ports**
- `CollaborationRuntime.answer` is called unchanged through the `QueryEngine.runtime` port.
- Also reused from rag:
  - `RuntimeDeps`, `RuntimeConfig.fromSettings`
  - `RagAnswer`, `AbstainCodes`, `Verdict`, `ClaimRendering`
  - `MetricGlossary`, `Prompts`, `RagPlan.toJson`
  - `GraphDecode`
  - the `LlmPort`, `ResearcherDirectory`, `AuditSink` and `SemanticSource` ports
- From storage: `GraphReader` with the fixed `QueryTemplate` set (no query text is built), `Retry`, `Clock`, `Sleeper`, `Jitter`, `StoreFailure`.
- From core: `ResearcherId`, `WorkId`, `WindowLabel`, `Hashing`, `IdOrder`, `RetrySettings`.

**Which tests used which fakes.** All fakes are in `ServiceFakes.scala`. The rag test doubles are not on the services test classpath (the build has no `rag % "test->test"` edge), so I wrote services-local ones.
- **The real Phase 9 runtime over fakes:** `FakeModel` (scripted planner and synthesis), `FakeGraph` (stands in for Neptune), `FakeDirectory`, `EmptySemantic`, `MemoryAudit` (with an optional failure), `StepClock`, `FailingClock`. Used by:
  - the sync success, async and lifecycle tests
  - explain
  - missing evidence
  - the real-runtime tests for gate conditions 1 to 4
  - the window abstention test
- **`StubEngine` with hand-built `RagAnswer`s:** idempotency, invalid JSON, unsupported constraint, timeouts, downstream failure, breaker, unauthorized, HTTP behaviour, and the stub gate tests.
- **`FakeGraph` directly behind `GraphService`:** all of `GraphApiSpec`, including its delay and failure-queue options.

**Not exercised against anything real:**
- Neptune, S3, S3 Vectors, DynamoDB, the embedder, the researcher directory, the audit store
- Bedrock or any LLM
- Secrets Manager, ECS/ALB, and the container image

Nothing in this phase shows real-AWS or real-model behaviour.

**6. PROVENANCE**
- Test counts and timings: `C:\Users\kalvi\AppData\Local\Temp\claude\34076d5e59219357\e4ef9945-9647-479d-abd3-2cf005af0689\scratchpad\check-hook.log`, lines 475-2625.
- The earlier `sbt check` and the services-only run: task output `b0a6rk2b2.output` and `scratchpad\test1.log`.
- The Config claim: `modules/core/src/main/scala/Config.scala`, `ConfigLoader.deployment`, about lines 711-716.
- The build facts (no `rag % "test->test"` edge; upickle declared in core): `build.sbt`.
- No Neptune query adapter exists: `grep` found no `GraphQueryPort` implementation in `modules/storage`.

**7. ROUTED OUT**
- domain-engineer: add `services.*` keys to the core config, and address the Config point under follow-ups below.
- build-engineer, optional: add `rag % "test->test"` so services tests can reuse the rag fakes instead of copies.

**8. BLOCKED-ON:** none.

**9. RISKS AND FOLLOW-UPS**
- **Config gap (domain-engineer).** `modules/core/src/main/scala/Config.scala` (about lines 711-716) requires `storage.vectorIndex` (`SCHOLARCHAIN_VECTOR_INDEX`), `models.embeddingModelId` and `models.generationModelId`. The container environment does not set them. I did not fix this. The server starts without them through the services-local `ServiceSettings` (`SCHOLARCHAIN_SERVICES_*` variables).
- **Service layout: I recommend one `query-api` container for now, not "query-api + worker".**
  - Jobs, idempotency records and query records are in memory, bounded and per process. A separate worker container could not share them, and only one replica works correctly.
  - A worker split needs durable stores (for example the DynamoDB QuerySession table, storage-engineer) and a queue (infra-engineer).
  - Entry point: `ServiceMain`, packaged by native-packager. The expected script, `/opt/docker/bin/services`, is UNVERIFIED because no image was built.
  - Port 8080, bound to 0.0.0.0.
  - Load-balancer health check: `GET /readyz`. Container liveness: `GET /healthz`.
  - `infra/terraform/` is empty, so nothing assumes any of this yet.
- **Production readiness.** No production LLM, researcher-directory, audit or Neptune query-port adapter exists (Phase 9 open items; the Bedrock adapter owner is still undecided; storage-engineer for the rest). `ServiceMain` therefore starts live but never ready: `/readyz` returns 503 and queries return 503 `not_ready`.
- **Image module, UNVERIFIED.** I did not check whether `eclipse-temurin:17.0.21_9-jre` includes the `jdk.httpserver` module, and I did not pull any image. The `sun.net.httpserver.*` properties are JDK-specific.
- **API contract decisions for review:**
  - Partially supported claims are withheld and only counted. This is stricter than rag's `toCore`, which presents them at confidence 0.5.
  - The runtime's abstention details are replaced with fixed messages.
  - Unknown or unsupported constraints are refused with 422, never ignored.
  - Explain includes `queryPlan`, and responses include the identity `name`. These hold strings the planner chose, but rag guarantees they appear word for word in the user's question. A reviewer should confirm this is acceptable under gate condition 4.
- **Graph neighbours:**
  - Depth-2 expansion skips nodes already reached, so edges between two depth-1 nodes are not listed.
  - The cursor is stateless and recomputes the neighbourhood on every page.
  - `graphRowLimit` must equal `storage.neptuneResultRowLimit`, or the `possiblyTruncated` flag will be wrong.
- **Overload behaviour.** On saturation, the 503 for a shed request is written on the JDK dispatcher thread, so a slow client could briefly stall it.
- **Breaker accounting.** A timeout followed by a late failure can count twice toward the breaker.
- **Build time.** `sbt check` now takes about 49 minutes, against 831 s in Phase 9; most of the time is in the Spark tests. The cause is unknown, so build-engineer may want to look.
- **No review yet.** code-reviewer has not reviewed this work. I do not approve my own work.
---
