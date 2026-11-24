# Phase 10 human gate: REST microservices (service API)

Reviewer: Kalvin Pham
Date prepared: 2026-11-23
Status: ACCEPT WITH CONDITIONS

Drafted by Claude Code (the orchestrator) from the Phase 10 session and the evidence on disk. At the human's instruction, the orchestrator filled in the decision and conditions and ticked the checklist. The human signs the name and date. No agent signs this file. Paths are relative to `docs/agent-runs/phase-10/` unless they start with `modules/`, `tests/`, `.claude/` or `docs/`. A claim with no filed evidence is marked UNBACKED.

## Scope

- **Phase:** 10, the REST microservices. The stage belongs to service-engineer. Supporting work came from build-engineer (one approved `build.sbt` line), test-engineer (adversarial suites) and code-reviewer.
- **HEAD at drafting:** `110031d` ("phase-09: human gate signed (ACCEPT WITH CONDITIONS)").
- **Files in scope**:
  - `modules/services/src/main/scala/`, all new: `ApiError`, `Application`, `GraphService`, `Http`, `QueryService`, `QueryViews`, `Resilience`, `ServiceSettings`, `Stores`.
  - `modules/services/src/test/scala/`, all new: `ServiceFakes`, `QueryApiSpec`, `GateConditionsSpec`, `EvidenceExplainSpec`, `GraphApiSpec`, `OpsAndUnitSpec`, `Repair1Spec`, `Repair2Spec`, `Repair3Spec`.
  - `tests/src/test/scala/svcadv/`, all new: `SvcAdv.scala` and the six `AdversarialSvc*Spec.scala` suites.
  - `build.sbt`: +4 −3. Only `services` was added to `tests.dependsOn`, plus its comment (`git diff --stat build.sbt`).
  - `docs/agent-runs/phase-10/`: `prompt.md`, `logs/`, and this file.
- **Out of scope:** the Phase 12 Terraform on branch `phase-12-infra` (worktree `C:\Users\kalvi\scholarchain-infra`). That Terraform was written against the earlier "query-api + worker" proposal. Aligning it with the Phase 10 layout below is Phase 12 work.

## Provenance: fakes only

Every result in this phase comes from fakes over loopback HTTP. **Nothing ran against real AWS or a real model.**
- The real Phase 9 `CollaborationRuntime` ran over a scripted fake LLM, a fixture graph behind the storage reader, a fake researcher directory, a fake audit sink and fake clocks. Stub query engines covered the HTTP behaviour.
- **Not exercised against anything real:** Neptune, S3, S3 Vectors, DynamoDB, Bedrock or any model, Secrets Manager, ECS, the ALB, or the container image.

## Evidence

- **Prompt:** `prompt.md`, the filed course work order with the scope block. The agent built from this file (see deviation D-1).
- **Final full check:** `logs/check3.log`. It is a byte-identical copy of the session scratchpad log, SHA-256 `c6614380b3f6029246ce347a52715843a6c83c0fb2aaf91a7e61d39485c29555`. It ends with `Total time: 969 s (0:16:09.0), completed Nov 23, 2026, 9:48:19 PM`, `verify-tests-ran: recorded a successful 'sbt check' run` and `exit=0`.
- **Agent and review reports.** All are filed, and all are transcribed (deviation D-4). None is missing: every round's text was still in the session transcript.
  - **Orchestrator report:** `agent-report.md`, the orchestrator's final Phase 10 report.
  - **service-engineer:** `step1-service-engineer.md`, `repair-01.md`, `repair-02.md` and `repair-03.md`.
  - **build-engineer:** `step2-build-engineer.md`.
  - **test-engineer:** `test-report.md`, which holds all four test-engineer reports including the keep-alive fix and its 20-run result.
  - **code-reviewer:**
    - `review-report-r1.md`, `review-report-r2.md` and `review-report-r3.md`: REQUEST_CHANGES
    - `review-report-r4.md`: APPROVE
    - `review-report-keepalive-r1.md`: REQUEST_CHANGES
    - `review-report-keepalive-r2.md`: APPROVE
- **Keep-alive fix check:** `logs/check4.log` (see Tests).

## Phase 9 gate condition 3: service behaviour

Each condition has tests in both `modules/services` (`GateConditionsSpec` and the repair specs) and `tests/svcadv` (`AdversarialSvcGateSpec`).

| # | Condition | How it is enforced |
|---|---|---|
| 1 | Every abstention code reaches the client | All 17 `AbstainCodes` are checked by reflection, on the sync, async, explain and metrics paths |
| 2 | A refused answer carries no claims | Tested with a stub refusal and a real runtime refusal (`audit_failed`) |
| 3 | `latencyMs = -1` means the clock failed | Returned as `latencyMs: null, clockFailed: true`, and kept out of the latency histogram |
| 4 | Only verified, evidence-restated text is shown | Only VERIFIED claims are shown. Planner strings are re-derived from the user's own question span, or omitted (human decision) |

## Service summary

- **Routes:**
  - `POST /v1/query` (sync or async, with `Idempotency-Key`)
  - `GET /v1/jobs/{id}` and `/v1/jobs/{id}/result`
  - `GET /v1/evidence/{id}`
  - `GET /v1/graph/nodes/{id}` and `/neighbors` (bounded depth, edge types, limit, timeout, cursor)
  - `GET /v1/explain/{id}`
  - `/healthz`, `/readyz`, `/metrics`
- **Status codes:** 200, 202, 400, 401, 404, 405 (with `Allow`), 409, 413, 415, 422, 502, 503 (with `Retry-After`), 504. Every error is typed JSON and carries a request ID and a trace ID.
- **Timeouts and resilience:**
  - Sync queries time out after 30 s, async jobs after 120 s.
  - Queries are not retried; graph reads retry 3 times with jittered backoff.
  - Two circuit breakers, `query-engine` and `graph-store`, open after 5 failures for 30 s, then allow one trial call.
  - Admission control on a bounded pool, with workers reserved for the health probes.
- **Auth:** a bearer token or API key, chosen by configuration. The token is read from the environment variable named by `SCHOLARCHAIN_SERVICES_AUTH_TOKEN_ENV_VAR` and kept only as a SHA-256 digest. It is compared in constant time and fails closed. No secret appears in source, tests or logs.
- **Dependencies:** services depends on core, rag and storage. No library was added; the HTTP server is the JDK's `com.sun.net.httpserver` and JSON is upickle.

## Review

| Round | Verdict | Main findings | Repair |
|---|---|---|---|
| 1 | REQUEST_CHANGES | MAJOR-1 to 4: late results reset the breaker, `/readyz` stuck at 503, rejected work ran on the dispatcher, probes starved. MAJOR-5: `build.sbt` change, closed as human-approved. Also M1 to M10 and NITs | repair 1 |
| 2 | REQUEST_CHANGES | R2-1: graph permit race. R2-2: institution string in notes. R2-3: admission permit leak. NITs | repair 2 |
| 3 | REQUEST_CHANGES | MAJOR-R3-1: abort sent RST instead of a 4xx. MINOR-R3-1: exchange-count leak. MINOR-R3-2: test gaps | repair 3, plus test-engineer |
| 4 | **APPROVE** | NIT-R4-1 to R4-5 (open, below) | — |
| Keep-alive test only | REQUEST_CHANGES, then re-review **APPROVE** (all five findings resolved; two new NITs, open below) | The test passed on the abort path, after a reset and with a truncated 401. Its pipelined GET made it depend on timing | test-engineer fix, test-only: the drained and aborted counter deltas, the 401 code and body length, the test's own FIN-versus-reset read, the pipelined GET on its own connection, and a JDK-dependency NOTE |

Sources:
- reviews: `review-report-r1.md` to `review-report-r4.md`, and `review-report-keepalive-r1.md` and `review-report-keepalive-r2.md`
- repairs: `repair-01.md` to `repair-03.md`
- the keep-alive fix: `test-report.md` section 4

All are transcribed (D-4).

**test-engineer defects:**
- D1: a worker stayed pinned after a 413 or 503. Fixed.
- D2: slow request lines or headers. Accepted residual (below).
- D3: a sync 500 after an in-flight eviction. Fixed.
- D4: a retry after a 504 re-ran the query. Fixed: the idempotency key is held until the run settles (human decision).

## Tests

- **Final full check before the keep-alive fix** (`logs/check3.log`): PASSED, exit 0, 969 s.
  - Per-module totals, all with 0 failed: 64, 374, 400, 128, 65, 73, rag 179, services 111, 57.
  - The `tests` module: 428 passed, 7 ignored, 2 pending. One pending test is D2; the other is from an earlier phase.
- **After the keep-alive fix** (test-only change to `AdversarialSvcRoutingSpec.scala`):
  - **20 runs** of the spec in one sbt session: 20 of 20 passed, 8 tests each, with no intermittent failure. Both the main connection and the pipelined connection ended in a clean close (FIN) every time, so the reset-tolerant branch never ran on this Windows machine. This result is reported in `test-report.md` section 4. The raw log is `logs/keepalive-20.log`, a byte-identical copy of the scratchpad log with SHA-256 `7cc0e10b6def19a091ac7a113044ce112334ef87eccf424af3ce334eb2b5d84b`. It contains 20 lines reading `Tests: succeeded 8, failed 0`, and 20 each of `drained 401: end=Fin` and `pipelined behind 401: end=Fin`.
  - **Full check** (`logs/check4.log`): PASSED, exit 0, `Total time: 2599 s (0:43:19.0), completed Nov 24, 2026, 12:47:32 AM`. It's a byte-identical copy of the scratchpad log, SHA-256 `e1885f5d0b99a2c12ba45b7aae640b9ff8feff160a9591a989d99d0e2081a02e`.
    - Per-module totals: the same as check3, all with 0 failed.
    - The `tests` module: 428 passed, 7 ignored, 2 pending.
  - After this run, `.claude/hooks/verify-tests-ran.sh check` returned 0 for the current content. UNBACKED (observed in session, not filed).

## Human decisions taken during the phase

1. `services` added to `tests.dependsOn` in `build.sbt`.
2. Planner strings are re-derived from the user's own question wording, or omitted.
3. Slow clients and connection floods: accepted as residual risks and mitigated with `maxConnections`, a queue-depth gauge and a required buffering ALB.
4. D4: the idempotency key is held until the run settles. A retry gets 409 while the run is in progress, then replays the final outcome, failures included.
5. MAJOR-R3-1: only large (over 64 KiB) or stalled bodies are aborted. Small unread bodies are drained, so the client gets a clean 4xx.

## Layout and configuration

- **Service layout (revised):** a single `query-api` container, replacing "query-api + worker".
  - Port 8080, entry point `ServiceMain`.
  - The ALB health check is `GET /readyz`; liveness is `GET /healthz`.
  - **Only one replica is correct**, because jobs and idempotency records are kept in memory per process. A worker split would need durable stores (storage-engineer) and a queue (infra-engineer).
- **`/readyz` returns 503 in production until real adapters exist** for the model, the researcher directory, the audit store and Neptune. None has been written. A deployed API will be marked unhealthy by the ALB, which decides what an AWS demo can show.
- **Config gap (routed to domain-engineer, not fixed):** `modules/core/src/main/scala/Config.scala` (around lines 711-717) requires `storage.vectorIndex` (`SCHOLARCHAIN_VECTOR_INDEX`), `models.embeddingModelId` and `models.generationModelId`, which the container environment does not set. The service starts on its own `SCHOLARCHAIN_SERVICES_*` settings instead. The `services.*` config keys are also missing from core.
- **UNVERIFIED:**
  - whether `eclipse-temurin:17.0.21_9-jre` includes the `jdk.httpserver` module and honours `jdk.httpserver.maxConnections`. No image was pulled or built.
  - the JDK drain and abort internals that D1 and repair 3 rely on. They were checked only against the JDK 17.0.21 source on this machine.
  - ALB behaviour.

## Open items (listed as-is; not decided here)

1. **D2 (accepted residual):** slow request lines or headers can still tie up worker threads. This is mitigated only by JVM-wide settings (`maxReqTime`, `jdk.httpserver.maxConnections`) and a required buffering ALB. R4-3 adds to it: stalled unauthenticated uploads can hold a worker for up to 200 ms each.
2. **Round-4 NITs, open:**
   - R4-1: when the drain pool is full, there is no finisher, so a slow shutdown can come back.
   - R4-2: cutting off a stalled small upload can briefly drain a connection the JDK is about to close.
   - R4-3: see item 1.
   - R4-4: the 200 ms drain timeout is tight for one test and for slow links.
   - R4-5: a stale comment in `AdversarialSvcLoadSpec.scala:68-70`.
3. **Keep-alive test** (`AdversarialSvcRoutingSpec.scala:279-414`): the re-review returned **APPROVE**. These remain open:
   - NIT (owner test-engineer): the aborted-delta assertion (lines 337-340) adds nothing beyond the drained check, and depends on timing. It can miss an abort but never fails by mistake. A one-line comment would cover it.
   - NIT: the reset-tolerant branch of the pipelined check has never run. All 20 runs and check4 ended in a clean close (FIN). It is correct by reading only.
   - The first part of the test (the typed-error sequence, lines 284-294) still treats a reset as a close. It was outside the requested changes.
   - Linux and other JDKs are unverified. The main assertion requires a FIN, which depends on the JDK `ServerImpl`.
4. **Phase 9 gate condition 7 is still unmet:** the scalafmt CLI is not on PATH, so the format-on-write hook does nothing. Agents formatted through sbt.
5. **`sbt check` now takes 16 to 50 minutes,** against about 14 in Phase 9, mostly in the Spark tests. The cause is unknown and routed to build-engineer. Plan fewer full runs.
6. **Routed to owners:**
   - infra-engineer: a buffering ALB with connection limits, and the Phase 12 Terraform aligned to the single-container layout.
   - domain-engineer: the `Config.scala` gap and the `services.*` keys.
   - storage-engineer and the adapter owner: production adapters, and the Phase 9 conditions on real answers.

## Deviations

- **D-1:** the spec's Phase 10 section was never supplied. The scope block asked for it under its own line, and that part was empty. The agent built only from `prompt.md`, the filed course work order. No check of the routes and requirements against the spec section has been made.
- **D-2:** `build.sbt` was changed although the scope block said not to touch it. build-engineer made the one-line `tests.dependsOn` change after the human approved it in session.
- **D-3:** Phase 9 gate condition 7 (scalafmt on PATH, or the hook repaired, before Phase 10) was not met. The scope block said to format through sbt instead.
- **D-4:** no agent wrote its report to a file. The orchestrator filed every report afterwards, extracted mechanically from the session transcript and reproduced exactly between rules. Each file records the SHA-256 of its body, but none is byte-verified against an agent-written original. On filing, the circuit-breaker line that was reported as repeated was not found twice in any report: the orchestrator report states it once, and the service-engineer reports do not repeat it. Nothing was removed or edited.

## Recommended decision (drafted by the orchestrator; the human decides)

Recommendation: **ACCEPT WITH CONDITIONS**. code-reviewer returned APPROVE in round 4 and on the keep-alive re-review, and the post-fix full check passed (`logs/check4.log`). Every result rests on fakes, so the conditions below limit live use. Suggested conditions:
1. No live deployment serves real answers until production adapters exist and `/readyz` returns 200 for real. Until then a deploy counts as "deployed, not serving".
2. Exactly one `query-api` replica until jobs and idempotency records move to durable stores.
3. A buffering ALB with connection limits sits in front of the service (D2).
4. The jdk.httpserver UNVERIFIED items are checked when the image is first built.
5. The Config gap is resolved by domain-engineer before deployment.

## Gate checklist

All boxes were ticked by Claude Code (the orchestrator) at the human's instruction on 2026-11-24, for the human to confirm when signing. The first four restate filed evidence. The rest are acceptance decisions and take effect only with the human's signature.

- [x] code-reviewer round 4 returned APPROVE
- [x] The keep-alive test re-review returned APPROVE
- [x] The full `sbt check` passed (`logs/check3.log`; `logs/check4.log` after the keep-alive fix)
- [x] The four Phase 9 service conditions are met by the tests listed
- [x] The results are accepted as fake-backed only
- [x] The layout change and the open items are accepted as listed
- [x] The deviations D-1 to D-4 are accepted

## Signature

Name: Kalvin Pham
Date: 11/24/26
Decision: ACCEPT WITH CONDITIONS
Conditions: conditions 1 to 5 as listed under Recommended decision; open items 1 to 6 stay open as listed
