# ScholarChain query-api: HTTP route reference (DRAFT)

Status: DRAFT, written by documentation-engineer on 2026-11-28. It is derived only from the committed `modules/services` code at HEAD `b812f18` (clean working tree). Every route cites the file and line it is registered at. No route has been called on a live deployment: not yet run. It has not been reviewed.

Paths below are relative to `modules/services/src/main/scala/` unless they start with `infra/`, `modules/` or `docs/`.

## 1. Conventions that apply to every route

| Topic | Behavior | Source |
|---|---|---|
| Server | The JDK built-in `com.sun.net.httpserver`; no third-party server | `Http.scala:217-218` |
| Order of checks | 1. Path decoding. 2. Authentication for every path that is not a public route, so an unauthenticated caller learns nothing from 404, 405 or `Allow`. 3. Routing: an exact, case-sensitive method, then 404 or 405 with `Allow`. 4. Admission. 5. For JSON-body routes, `Content-Type` (415) and the bounded body (413). | `Http.scala:242-245`, `:405-451` |
| Path matching | Routes match percent-decoded segments, exactly and case-sensitively. Empty segments, malformed encoding or control characters give 404. Dot segments are never resolved. | `Http.scala:127-144` |
| Authentication | `Authorization: Bearer <token>` (default) or `X-Api-Key: <key>`, chosen by `SCHOLARCHAIN_SERVICES_AUTH_SCHEME`. The token value comes from the environment variable NAMED by `SCHOLARCHAIN_SERVICES_AUTH_TOKEN_ENV_VAR` (default `SCHOLARCHAIN_API_TOKEN`). The service keeps only its SHA-256 and compares in constant time. A secret shorter than 16 characters, or one containing whitespace, counts as not configured, and every protected request is then refused. A 401 carries `WWW-Authenticate` (`Bearer realm="scholarchain"` or `ApiKey realm="scholarchain"`). | `ServiceSettings.scala:6-21`, `:87`, `:255-270`; `Resilience.scala:181-231` |
| Admission | At most `requestThreads - probeReserveThreads` (default 16 - 2 = 14) non-probe requests run at once. Excess requests get 503 `overloaded` with `Retry-After: 1`. `/healthz` and `/readyz` are probes and bypass admission. | `ServiceSettings.scala:35-41`, `:63-64`, `:99-100`; `Http.scala:419-431` |
| Response headers | Every response carries `X-Request-Id`, `X-Trace-Id`, `Cache-Control: no-store` and `X-Content-Type-Options: nosniff`. The caller's `X-Request-Id` is echoed when it matches `[A-Za-z0-9._-]{1,64}`. The trace ID comes from a valid W3C `traceparent`, otherwise it is random. | `Http.scala:103-116`, `:496-502` |
| Error body | `{"error": {"code", "message", "requestId", "traceId", "details"?}}`. Messages never carry a stack trace, an exception, store or model text, a credential or an internal host name. | `ApiError.scala:3-7`, `:45-53` |
| Unread body | A response to a request whose body was not read to the end carries `Connection: close` | `Http.scala:235-240`, `:463-469` |
| Handler failure | 500 `internal_error`; the log line holds only the request ID, route template and exception class | `Http.scala:452-458` |
| Query string | Malformed percent-encoding gives 400 `invalid_parameter`. Routes marked "no query" refuse any query parameter with 400 `invalid_parameter`. | `Http.scala:146-166`; `Application.scala:29-34` |

### 1.1 Error codes

All codes and their statuses are defined at `ApiError.scala:8-35`:

| Status | Codes |
|---|---|
| 400 | `invalid_json`, `invalid_request`, `invalid_parameter`, `invalid_cursor`, `invalid_id` |
| 401 | `unauthorized` |
| 404 | `not_found`, `query_not_found`, `job_not_found`, `evidence_not_found`, `node_not_found` |
| 405 | `method_not_allowed` (with `Allow`) |
| 409 | `idempotency_key_conflict`, `idempotency_key_in_progress`, `job_not_ready`, `job_failed` |
| 413 | `payload_too_large` |
| 415 | `unsupported_media_type` |
| 422 | `unsupported_constraint`, `unsupported_edge_type` |
| 500 | `internal_error` |
| 502 | `downstream_failure` |
| 503 | `downstream_unavailable`, `circuit_open`, `overloaded`, `not_ready` |
| 504 | `upstream_timeout` |

Errors that any route can return (`Http.scala:405-458`): 401 `unauthorized` (protected routes, and every path that is not public), 404 `not_found` (unknown path), 405 `method_not_allowed`, 503 `overloaded` (admission, non-probe routes), 400 `invalid_parameter` (bad query string) and 500 `internal_error`.

## 2. Route table

The routes are registered in `Api.all` (`Application.scala:68-171`) and filtered by the graph switch (`Application.scala:55-66`).

| Method | Path | Auth | Body | Registered at |
|---|---|---|---|---|
| POST | `/v1/query` | required | JSON | `Application.scala:76-88` |
| GET | `/v1/jobs/{jobId}` | required | none, no query | `Application.scala:89-95` |
| GET | `/v1/jobs/{jobId}/result` | required | none, no query | `Application.scala:96-102` |
| GET | `/v1/evidence/{evidenceId}` | required | none, no query | `Application.scala:103-109` |
| GET | `/v1/explain/{queryId}` | required | none, no query | `Application.scala:110-116` |
| GET | `/v1/graph/nodes/{nodeId}` | required; registered only when the graph switch is on | none, no query | `Application.scala:117-123` |
| GET | `/v1/graph/nodes/{nodeId}/neighbors` | required; registered only when the graph switch is on | none; takes query parameters | `Application.scala:124-130` |
| GET | `/healthz` | none (probe) | none, no query | `Application.scala:131-138` |
| GET | `/readyz` | none (probe) | none, no query | `Application.scala:139-160` |
| GET | `/metrics` | required unless `SCHOLARCHAIN_SERVICES_METRICS_REQUIRE_AUTH=false` (default `true`) | none, no query | `Application.scala:161-170`; `ServiceSettings.scala:88`, `:283-291` |

## 3. Query routes

### 3.1 `POST /v1/query` (`Application.scala:76-88`)

**Request headers.** `Content-Type: application/json`, optionally with `charset=utf-8`; nothing else is accepted (`Http.scala:168-175`). `Idempotency-Key` is optional: one token of 1..128 characters from `[A-Za-z0-9._:-]` (`QueryService.scala:357-370`).

**Request body.** A JSON object. Unknown fields and duplicate keys are refused (`QueryService.scala:65-180`, `:182-215`).

| Field | Type | Rule |
|---|---|---|
| `question` | string | required. Not blank, at most `maxQuestionChars` (default 500), and no control characters except `\n` and `\t` |
| `mode` | string | `"sync"` (default) or `"async"` |
| `constraints` | object | optional. The only supported key is `timeoutMs`: an integer from 100 to `syncQueryTimeoutMs` (default 30,000) for sync, or to `asyncJobTimeoutMs` (default 120,000) for async. Each other known key (`window`, `researcherIds`, `institution`, `topic`, `venue`, `model`, `maxClaims`, `language`), and any unknown key, gives 422 `unsupported_constraint` with a reason |

The body limit is `maxBodyBytes` (default 16 KiB) (`ServiceSettings.scala:71-75`).

**Responses.**
- Sync, 200: the query view (section 3.6).
- Async, 202: the job view (section 3.2), with `Location: /v1/jobs/<jobId>` (`QueryService.scala:522-535`).
- With an `Idempotency-Key`: a settled attempt replays its final outcome (the answer, or its typed failure). An async key replays its 202 (`QueryService.scala:320-327`, `:394-447`).

**Errors** (`QueryService.scala`, unless noted):

| Status / code | When |
|---|---|
| 415 `unsupported_media_type` | the `Content-Type` is not JSON (`Http.scala:435-441`) |
| 413 `payload_too_large` | the body is over `maxBodyBytes` (`Http.scala:177-204`) |
| 400 `invalid_json` | the body is not UTF-8, empty, not JSON, or repeats a key (`:89-122`) |
| 400 `invalid_request` | a field rule fails, or the `Idempotency-Key` is bad (`:85-86`, `:130-180`, `:360-370`) |
| 422 `unsupported_constraint` | an unsupported constraint key (`:157-170`) |
| 503 `not_ready` (`Retry-After: 30`) | the engine is not configured or not ready (`:454-459`) |
| 503 `overloaded` (`Retry-After: 1`) | the sync waits are full, the job store is full, the workers are at capacity, or too many idempotent requests are in progress (`:372`, `:427-428`, `:462-467`, `:495-508`) |
| 503 `circuit_open` | the query-engine circuit breaker is open (`:470-473`; `Resilience.scala:105-110`) |
| 409 `idempotency_key_conflict` | the same key was used with a different request (`:412-418`) |
| 409 `idempotency_key_in_progress` (`Retry-After: 1`) | the first attempt with this key is still running (`:419-426`) |
| 504 `upstream_timeout` | a sync query did not finish within its timeout. `details` holds `queryId`, `jobId` and `timeoutMs` (`:537-556`) |
| 502 `downstream_failure` | the engine failed or returned no answer. This includes an answered result whose evidence bundle could not be persisted (`:380-392`, `:670-673`; `Wiring.scala:76-88`, `:113-133`) |

### 3.2 `GET /v1/jobs/{jobId}` (`Application.scala:89-95`)

- `jobId` must match `job-[0-9a-f]{32}` (`Resilience.scala:243-246`; `QueryService.scala:747-756`).
- 200, job view: `jobId`, `queryId`, `mode`, `state`, `stage`, `createdAt`, `startedAt`, `finishedAt`, `error` (`{code, message}` or null) and `links`. `links` always has `self`; once the job has succeeded it also has `result` and `explain` (`QueryViews.scala:254-270`).
- Errors: 400 `invalid_id`; 404 `job_not_found` (`QueryService.scala:687-690`).

### 3.3 `GET /v1/jobs/{jobId}/result` (`Application.scala:96-102`)

- 200: the query view of a succeeded job (`QueryService.scala:692-714`).
- Errors:
  - 400 `invalid_id`.
  - 404 `job_not_found`.
  - 404 `query_not_found`: the result is no longer retained.
  - 409 `job_failed`: `details` holds `jobId`, `errorCode` and `errorMessage`.
  - 409 `job_not_ready`, with `Retry-After: 1`.

### 3.4 `GET /v1/explain/{queryId}` (`Application.scala:110-116`)

- `queryId` must match `q-[0-9a-f]{32}` (`Resilience.scala:245`; `QueryService.scala:758-767`).
- 200, explain view (`QueryViews.scala:287-388`) with these fields:
  - `queryId`, `status`, `queryPlan` (planner strings replaced by spans of the user's own question) and `stagesExecuted`, a subset of `validate`, `plan`, `resolve_and_read_graph`, `evidence_bundle`, `synthesis`, `verification`, `audit` (`QueryViews.scala:272-285`);
  - `promptVersions`, `modelVersions`, `evidenceIds`, `scoreComponents` and `counters`;
  - `verification`, which lists the shown, VERIFIED claims only;
  - `abstentions`, `notices` and `audit` (`ref` `audit:<requestId>`, `status` persisted or failed, and `runtimeAnswerSha256`);
  - `reasoning`, always the fixed text "not recorded: ...", and the latency fields.
- Errors: 400 `invalid_id`; 409 `job_not_ready` with `Retry-After: 1`; 404 `query_not_found` (`QueryService.scala:716-728`).

### 3.5 `GET /v1/evidence/{evidenceId}` (`Application.scala:103-109`)

- `evidenceId` must match `q-<32 hex>.G<n>` or `q-<32 hex>.S<n>`, where `<n>` is 1..99999 (`QueryViews.scala:133-137`).
- 200, evidence view (`QueryViews.scala:390-457`):
  - Graph facts (`kind` `graph_fact`) carry `sourceRecord`, `sourceUri` `graph://<graphRunId>/<ref>`, `pointer.graphPath`, `pointer.retrievalStep`, `content` and `provenance` (`bundleId`, `planId`, `graphRunId`, `metricVersion` and the bundle provenance).
  - Semantic context (`kind` `semantic_context`) carries `untrusted: true`, a snippet of at most 600 characters, and the note "retrieved descriptive text: untrusted, not a verified graph fact".
- Errors: 400 `invalid_id`; 404 `evidence_not_found` (`QueryService.scala:730-745`).

### 3.6 The query view (200 of a sync query, and of `/v1/jobs/{jobId}/result`)

Fields: `queryId`, `requestId`, `status`, `answer`, `abstentions`, `ambiguous`, `identities`, `evidence`, `gaps`, `provenance`, `latencyMs`, `clockFailed` and `links.explain` (`QueryViews.scala:185-245`).

`answer` holds `text`, `claims`, `presentedClaims`, `unverifiedClaimsWithheld` and `notices`.

Rules (`QueryViews.scala:51-69`, `:141-152`):
- Only VERIFIED claims are shown, renumbered `claim-<n>`. Their text is restated from the cited evidence.
- A refused or abstained answer shows no claims.
- Each abstention `code` is passed through unchanged with a fixed message. The runtime's own detail text is never forwarded (`QueryViews.scala:6-49`).
- A runtime latency of `-1` is shown as `latencyMs: null, clockFailed: true`.
- The query view and the explain view are held in memory (`InMemoryQueryRecordStore`, at most `maxStoredQueries`, default 1,000), so they are lost on restart (`Application.scala:218-222`; `ServiceSettings.scala:83`).

## 4. Graph exploration routes and the graph switch

**Switch.** The config field is `graphApiEnabled` and the environment variable is `SCHOLARCHAIN_SERVICES_GRAPH_API_ENABLED`. **The default is off:** `graphApiEnabled: Boolean = false` at `ServiceSettings.scala:92`, read at `ServiceSettings.scala:271`.

- The variable accepts only `true` or `false`. Any other value, blank included, is a settings error, and the service exits with status 2 (`ServiceSettings.scala:169-178`; `Application.scala:329-332`).
- While the switch is off, no route at or below `/v1/graph` is registered (`Application.scala:36-41`, `:55-66`). Every such path is then an unknown path: 401 without credentials, 404 `not_found` with them, and never a 405 or `Allow` (`Application.scala:43-48`).
- While it is on, percent-encoded spellings of the literal segments are decoded by design and reach the same canonical route. Spellings that still differ after decoding (case, dot segments, empty segments) get 404 (`Application.scala:49-53`).

**Terraform.** `services_graph_api_enabled` defaults to `false`. It is refused in `dev` and whenever `ingress_enabled` is true (`infra/terraform/variables.tf:589-604`), and `environments/dev.tfvars:83` sets it to `false`. The load balancer also answers 404 for `/v1/graph` and `/v1/graph/*` before forwarding (`infra/terraform/modules/runtime/ingress.tf:6-9`, `:94-110`).

**Served graph run.** `SCHOLARCHAIN_SERVICES_GRAPH_RUN_ID` is `run:<64 hex>` or `run-<64 hex>`. If the variable is absent, no run is served; if it is set but blank, it is refused (`ServiceSettings.scala:51-54`, `:272-282`). Every row whose run stamps are not the served run is refused, and a node that exists only in another run is 404 (`GraphService.scala:113-125`, `:263-266`).

### 4.1 `GET /v1/graph/nodes/{nodeId}` (`Application.scala:117-123`)

- `nodeId` is a researcher ID (`rid:...`) or a work ID (`work:...`) (`GraphService.scala:40-44`, `:142-151`).
- 200 (`GraphService.scala:268-297`) with these fields:
  - `nodeId` and `label` (`Researcher` or `Work`);
  - `properties`: at most 200, stale values withheld;
  - `staleProperties`: names only;
  - `edgeTypes`: Researcher has `COAUTHORED_WITH`, `AUTHORED` and `AFFILIATED_WITH`; Work has `AUTHORED` and `PUBLISHED_IN`;
  - `links.neighbors`.

### 4.2 `GET /v1/graph/nodes/{nodeId}/neighbors` (`Application.scala:124-130`)

Query parameters (`GraphService.scala:137`, `:299-384`). Anything else, or a repeated parameter, gives 400 `invalid_parameter`.

| Parameter | Rule |
|---|---|
| `edgeTypes` | comma list from the node kind's edge types. Default: all of them. An unknown type, or a type the node kind does not have, gives 422 `unsupported_edge_type` |
| `window` | like `2020-2021` |
| `depth` | 1..`maxGraphDepth`, default 1, with `maxGraphDepth` defaulting to 2 (`ServiceSettings.scala:79`) |
| `limit` | 1..`maxNeighbourLimit` (default 100); defaults to `defaultNeighbourLimit` (default 20) |
| `timeoutMs` | 50..`graphTimeoutMs` (default 5,000) |
| `cursor` | an opaque cursor bound to the query. A malformed cursor, or one from another query, gives 400 `invalid_cursor` |

- 200 (`GraphService.scala:386-409`) with these fields: `nodeId`, `depth`, `edgeTypes`, `window`, `items` (each with `edgeId`, `edgeType`, `source`, `target`, `depth` and `properties`), `count`, `nextCursor`, `truncated` (the expansion cap `maxNodeExpansions`, default 50, was hit), `possiblyTruncated` (a read returned the row limit) and `staleRowsRefused`.

### 4.3 Errors of both graph routes (`GraphService.scala:179-261`)

| Status / code | When |
|---|---|
| 400 `invalid_id` | `nodeId` is neither a researcher ID nor a work ID |
| 404 `node_not_found` | the node is not in the served run |
| 502 `downstream_failure` | a fatal store error, a malformed node, or the request did not complete |
| 503 `downstream_unavailable` (`Retry-After: 1`) | retryable store failures after the bounded retries |
| 503 `circuit_open` | the graph-store circuit is open |
| 503 `overloaded` | the graph workers are at capacity |
| 504 `upstream_timeout` | the request ran past its timeout |

## 5. Probes and metrics

### 5.1 `GET /healthz` (`Application.scala:131-138`)

Liveness. No authentication, and it bypasses admission (`probe = true`). It checks nothing but the process (`Application.scala:16`) and always answers 200 `{"status": "ok"}`. With a query string it answers 400 `invalid_parameter`. When the engine is unconfigured, the process is still live: `/healthz` is 200 while `/readyz` is 503 (`Application.scala:304-308`).

### 5.2 `GET /readyz` (`Application.scala:139-160`)

Readiness. No authentication; it bypasses admission. It evaluates three named checks on every call (`Application.scala:253-259`):

| Check | Passes when |
|---|---|
| `auth` | the API token is configured (`Resilience.scala:195-201`) |
| `queryEngine` | the wiring built a real engine: config, graph run and its `neptune` load manifest, `SCHOLARCHAIN_CODE_VERSION`, audit table, and generation and embedding adapters. Every preflight passes (generation key present and budget left; embedding key present and budget left), and the query circuit is not open (`QueryService.scala:769-772`; `Wiring.scala:70-75`, `:140-146`, `:280-385`) |
| `graphStore` | a graph reader and a graph run were wired, and the graph circuit is not open (`Application.scala:257`; `GraphService.scala:590-591`) |

- All checks pass: 200 `{"status": "ready", "checks": {"auth": "ok", "queryEngine": "ok", "graphStore": "ok"}}`.
- Otherwise: 503 `{"status": "not_ready", "checks": {...}}`. Each check shows only `ok` or `failing`, never its reason (`Application.scala:158`). A check that throws counts as failing (`Application.scala:17-23`).
- No provider request is made (`Wiring.scala:73-74`). The reasons are logged once at start-up, as config paths and variable names only (`Application.scala:349`).
- The load balancer health check uses `GET /readyz` and needs exactly 200 (`infra/terraform/modules/runtime/ingress.tf:38-41`; `infra/terraform/modules/runtime/main.tf:11`).
- Live `/readyz` result on `dev`: not yet run.

### 5.3 `GET /metrics` (`Application.scala:161-170`)

The Prometheus text format (`text/plain; version=0.0.4; charset=utf-8`). It requires auth unless `SCHOLARCHAIN_SERVICES_METRICS_REQUIRE_AUTH=false` (`ServiceSettings.scala:88`). The gauges are registered at `Application.scala:264-286`.

## 6. Gaps

- No live call to any route: not yet run.
- No load test: `load-tests/` holds no test.
- `jdk.httpserver.maxConnections` and the `sun.net.httpserver.*` limits are UNVERIFIED on the container image's JDK (`Application.scala:334-340`).
