# Phase 10 orchestrator report (standard fields)

The orchestrator's final Phase 10 report as delivered to the human in chat. Delivered 2026-11-24T03:49:32.539Z (UTC). Transcribed: extracted mechanically from the orchestrator's chat message in the Phase 10 session transcript, and reproduced exactly between the rules below. Not byte-verified against an agent-written original; the agent wrote no file. SHA-256 of the body (UTF-8, between the rules, excluding the newline after each rule): `024c3f863ce3881cff960b1faa7399b4a92f59920aa6921d7b59e697a570359e`.

---
# Phase 10 final report: service API

Phase 10 is finished, apart from your signature on the gate. Code-reviewer's last round (round 4) returned **APPROVE**, and the final full `sbt check` passed (exit 0, 969 s, 0 failures). The hook check returns rc=0 for the current files. Nothing is committed, and I didn't write anything under `docs/agent-runs/`.

**1. STATUS:** COMPLETE. The human gate is still unsigned.

**2. REQUEST:** Phase 10 (service-engineer): REST microservices over the Phase 9 workflow, on the JDK's built-in `com.sun.net.httpserver` with no new dependency. The required tests, the four Phase 9 gate conditions, adversarial tests and an adversarial review were all part of it. The full work order came from `docs/agent-runs/phase-10/prompt.md`, because the pasted SPEC section was empty.

**3. FILES CHANGED** (none committed)

| Path | Owner | Notes |
|---|---|---|
| `modules/services/src/main/scala/` (9 files) | service-engineer | `ApiError`, `Application`, `GraphService`, `Http`, `QueryService`, `QueryViews`, `Resilience`, `ServiceSettings`, `Stores` |
| `modules/services/src/test/scala/` (9 files) | service-engineer | 111 tests |
| `tests/src/test/scala/svcadv/` (7 files) | test-engineer | 52 passing, 1 pending (D2) |
| `build.sbt` (+4 −3) | build-engineer | Your approved one-line change: `services` added to `tests.dependsOn`, plus its comment |

**4. Tests:** the final `sbt check` passed (exit 0, 969 s, completed 9:48 PM).
- Per module, all with 0 failed: 64, 374, 400, 128, 65, 73, rag 179, services 111, 57.
- `tests`: 428 passed, 7 ignored, 2 pending (D2, and 1 from an earlier phase).
- Log: `C:\Users\kalvi\AppData\Local\Temp\claude\34076d5e59219357\e4ef9945-9647-479d-abd3-2cf005af0689\scratchpad\check3.log`. The scratchpad can be cleared, so copy it into the phase evidence if you want to keep it.

**5. Phase 9 gate conditions.** Each one has tests in both the services module and `tests/svcadv`.

| # | Condition | How it is enforced |
|---|---|---|
| 1 | Every abstention code reaches the client | All 17 `AbstainCodes` are checked by reflection, in sync, async, explain and metrics |
| 2 | A refused answer carries no claims | Tested with a stub refusal and a real runtime refusal (`audit_failed`) |
| 3 | A latency of -1 means the clock failed | Shown as `latencyMs: null, clockFailed: true`, never as a latency, and kept out of the latency histogram |
| 4 | Only verified text is shown | Only VERIFIED claims are shown. Planner strings come from your own question's wording or are omitted (your decision) |

**6. Routes, status codes, timeouts and auth**
- **Routes:**
  - `POST /v1/query` (sync or async, `Idempotency-Key`)
  - `GET /v1/jobs/{id}` and `GET /v1/jobs/{id}/result`
  - `GET /v1/evidence/{id}`
  - `GET /v1/graph/nodes/{id}` and `GET /v1/graph/nodes/{id}/neighbors` (bounded depth, edge types, limit, timeout, cursor)
  - `GET /v1/explain/{id}`
  - `/healthz`, `/readyz`, and `/metrics` (auth can be turned on for metrics)
- **Status codes:**
  - 200: answered, abstained or refused (an abstention is an answer, not an error)
  - 202: async query accepted
  - 400 (invalid input), 401, 404, 405 (with `Allow`), 409 (idempotency or job state), 413, 415, 422 (unsupported constraint)
  - 502 (downstream failure), 503 (overloaded, breaker open, not ready; with `Retry-After`), 504 (timeout)
  - Every error body is a typed JSON error with a request ID and trace ID.
- **Limits and resilience:**
  - The request pool uses admission control and keeps worker threads reserved for the health probes.
  - Sync queries time out after 30 s, async jobs after 120 s.
  - The service doesn't retry queries, because model calls aren't idempotent. Graph reads retry 3 times with jittered backoff.
  - Two circuit breakers, `query-engine` and `graph-store`, open after 5 failures for 30 s, then allow one trial call.
- **Auth:** a bearer token or API key, chosen by configuration. The token is read from an environment variable whose name is configured, kept only as a SHA-256 digest, and compared in constant time. It fails closed and never appears in logs.
- **Dependencies:** services depends only on core, rag and storage, and no library was added.

**7. Fakes and what was not exercised.** All tests ran on fakes over loopback HTTP.
- The real Phase 9 `CollaborationRuntime` ran over a scripted fake model, a fake graph, a fake directory, a fake audit store and fake clocks. Stub engines covered the HTTP behaviour.
- **Nothing was exercised against anything real:** Neptune, S3, S3 Vectors, DynamoDB, Bedrock or any model, Secrets Manager, ECS, the load balancer, or the container image.

**8. Your decisions this phase**
1. `services` added to `tests.dependsOn` in `build.sbt`.
2. Planner strings come from your own question's wording, or are omitted.
3. Slow clients and connection floods: accepted as residual risks and mitigated (`maxConnections`, a queue-depth gauge, and a buffering load balancer required in front).
4. D4: an Idempotency-Key is held until its run settles. A retry gets 409 while it runs, then replays the final result, failures included.
5. MAJOR-R3-1: only large bodies (over 64 KiB) or stalled ones are cut off; small leftovers are read off so the client gets a clean 4xx.

**9. Required report sections**
- **Service layout:** revised from "query-api + worker" to a **single `query-api` container**. Jobs and idempotency records are in memory per process, so only one replica behaves correctly. A worker split would need durable stores (storage-engineer) and a queue (infra-engineer).
  - Port 8080, entry point `ServiceMain`. Load-balancer health check `GET /readyz`, liveness `GET /healthz`.
  - `infra/terraform/` is empty, so no Terraform assumes the earlier layout yet.
  - `/readyz` returns 503 in production until real adapters exist. That's expected, because no production model, directory, audit or Neptune adapter has been written yet.
- **Config gap (routed to domain-engineer, not fixed):** `modules/core/src/main/scala/Config.scala`, about lines 711–717, requires `storage.vectorIndex` (`SCHOLARCHAIN_VECTOR_INDEX`), `models.embeddingModelId` and `models.generationModelId`. The container environment does not set them. The service starts on its own `SCHOLARCHAIN_SERVICES_*` settings instead.
- **UNVERIFIED:** whether `eclipse-temurin:17.0.21_9-jre` includes the `jdk.httpserver` module, and whether it reads `jdk.httpserver.maxConnections`. The D1 drain and abort behaviour was checked only against the JDK 17.0.21 source on this machine. No image was pulled or built.

**10. Open items**
- **D2 (your accepted residual):** slow request lines or headers can still tie up workers. It is mitigated only by JVM-wide `maxReqTime`/`maxConnections` and the required load balancer.
- **Round-4 NITs (non-blocking):**
  - When the drain pool is full, a slow shutdown can come back (R4-1).
  - Cutting off a stalled small upload can briefly drain a connection that is about to close (R4-2).
  - Unauthenticated stalled uploads can hold a worker for up to 200 ms each; this should be added to the D2 record (R4-3).
  - The 200 ms drain timeout is tight in one test and for slow links (R4-4).
  - A stale comment in `AdversarialSvcLoadSpec:68-70` (R4-5).
- **Not reviewed:** test-engineer's final keep-alive test (`AdversarialSvcRoutingSpec`) was added after code-reviewer's round 4. It passed in the final check but has had no review.
- **Routed to other owners:**
  - infra-engineer: the buffering load balancer with connection limits.
  - domain-engineer: the `Config.scala` gap and `services.*` config keys.
  - storage-engineer and the adapter owner: production adapters and the Phase 9 conditions on real answers.
  - build-engineer: `sbt check` now takes 16–50 minutes, against about 14 in Phase 9. Most of the time is in the Spark tests, and the cause is unknown.
- **For the deviations file:**
  - The pasted SPEC section was empty, so the filed `prompt.md` was used instead.
  - The `build.sbt` change was approved during the phase.
  - Phase 9 gate condition 7 (scalafmt on PATH, or the format hook repaired) was not met. The scope block said to format through sbt instead.
  - Every agent report is a transcript of the session, not a byte-verified file.

**11. BLOCKED-ON:** nothing. I recommend you accept, with the open items above as conditions; the decision and the signature are yours.
---
