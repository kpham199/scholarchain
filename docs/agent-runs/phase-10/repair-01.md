# Phase 10 repair 1: service-engineer report

service-engineer, delivered 2026-11-24T00:19:35.407Z (UTC). Transcribed: extracted mechanically from the agent's SubagentHandback call in the Phase 10 session transcript, and reproduced exactly between the rules below. Not byte-verified against an agent-written original; the agent wrote no file. SHA-256 of the body (UTF-8, between the rules, excluding the newline after each rule): `5967b83955d506cafad870d4408cd0baeca6cc50cea1745c38e10d2485b04cb1`.

---
## Phase 10 repair 1 report (service-engineer)

All review findings are fixed inside `modules/services/**`, and `sbt check` passes through the hook's `run` mode. The hook marker is recorded and `verify-tests-ran.sh check` returns 0.

**1. STATUS:** COMPLETE

**2. REQUEST:** Phase 10 repair 1: fix code-reviewer round 1 (REQUEST_CHANGES) inside `modules/services/**`. That covers MAJOR 1–4, the human decision on MINOR-7, M1–M4, M6, M8–M10, documentation of M5, and the NITs. Every behaviour fix needs a test that fails without it.

### Per-finding table

| Finding | Fix | Test(s) |
|---|---|---|
| **MAJOR-1** Late result resets or closes the breaker | The breaker now issues generation-stamped `BreakerPermit`s from `acquire()`. Outcomes reported with a permit from an older generation are ignored, and only the half-open trial's own success closes the breaker. Each query `Attempt` and each graph `ReadSlot` reports its outcome once: whichever comes first of completion, failure or timeout. A late answer is not published, not counted in metrics and not reported to the breaker. | `Repair1Spec`: "MAJOR-1: a late success after a sync timeout changes neither the breaker nor the metrics", "MAJOR-1: a late success cannot close a breaker that opened meanwhile", "MAJOR-1: a graph read that returns after its request timed out is not counted twice". `OpsAndUnitSpec`: "circuit breaker: a stale success never closes an open breaker or a half-open one". I made `FakeGraph`'s delay ignore interrupts so the graph test can't pass by accident. |
| **MAJOR-2** `/readyz` stays 503 forever once a breaker opens | New `CircuitBreaker.effectiveState`: open only until `openMs` has elapsed, then half-open, with no traffic needed. Readiness and the breaker gauges use it. | "MAJOR-2: readiness recovers once openMs has elapsed, with no traffic". "circuit breaker: the effective state turns half-open by time alone (readiness)". |
| **MAJOR-3** Exchanges run on the JDK dispatcher when the pool is saturated | Exchanges never run on the dispatcher. The request pool's queue is an unbounded `LinkedBlockingQueue`, so it never rejects in normal operation. Admission control runs on the worker: an in-flight `Semaphore` of `requestThreads - probeReserveThreads` permits sheds excess requests with 503 `overloaded` and `Retry-After`, before the body is read. An exchange rejected after shutdown goes to a separate drain thread (not the dispatcher), which answers 503 and closes it. | "MAJOR-3/4: saturated workers shed with 503, probes still answer, a partial request stalls nothing". It holds a raw socket open with the partial request line `GET /heal`, and `/healthz` from another client still answers 200 within 3 s. |
| **MAJOR-4** Health probes share the pool with blocking sync waits | `/healthz` and `/readyz` are `probe` routes that skip admission, so `probeReserveThreads` workers (default 2) always stay available for them. Concurrent sync waits are capped by a new `maxSyncWaits` semaphore, which must be ≤ `requestThreads - probeReserveThreads`; extra sync queries get 503 `overloaded`. | The MAJOR-3/4 test above, plus "MAJOR-4: sync waits are capped below the request threads; the rest are shed". |
| **MINOR-7 (human decision)** Planner-chosen strings in responses | New `QuestionSpans` re-derives each planner string from the user's own question, using rag's `PlanSchema.fold` normalisation; if no exact span exists, the string is omitted. This applies to `queryPlan.researcherNames`, `topic`, `venue` and `institution`, to `identities[].name` and `ambiguous[].name` (the field is omitted when no span exists), and to the identity fact note "resolved from '<name>'" in evidence. `QueryRecord` now keeps the question. Enum-validated and format-validated plan fields (operations, metric, windows, ORCID iDs, templates) are kept unchanged. | "MINOR-7: planner names are shown as the question's own span, never the model's spelling". The real runtime runs with a fake planner name `alice  ARCHER`; the query, explain and evidence bodies show `Alice Archer` and never contain `ARCHER` or `alice  `. Also "MINOR-7: span derivation uses rag's normal form, and omits what the question lacks". |
| **M1** Queue wait counted as a dependency failure | A query job that timed out while still `Queued` releases its permit instead of failing it. A graph timeout only fails the read that is actually in flight. | "M1: a sync query that times out while still queued is not a dependency failure". "M1: a graph request that times out while queued for a worker is not a dependency failure". |
| **M2** Answered with 0 presented claims | The answer gets `presentedClaims` and `notices: ["no_verified_claims_presented"]`, plus fixed text saying no finding is presented. Explain now includes `notices`, and `verification.status` is `no_claim_presented`, not `verified`. The contract is documented in the `QueryViews` scaladoc (rule 4). | "M2: an answered query with no verified claim says so explicitly". |
| **M3** Async deadline timers never cancelled | The scheduler is a `ScheduledThreadPoolExecutor` with `setRemoveOnCancelPolicy(true)`. The timer is cancelled when the job ends, including when it finished before the timer was stored. | "M3: an async job's deadline timer is cancelled and removed when the job finishes". It asserts the scheduler queue is empty. |
| **M4** `graphRowLimit` independent of storage's limit | I removed the setting. A new `GraphStore.of(reader, neptune: NeptuneSettings)` (private constructor) takes `rowLimit = neptune.resultRowLimit`, the same pattern as Phase 9's `RuntimeConfig.fromSettings`. `Application` now takes `Option[GraphStore]`. | "M4: possiblyTruncated follows the Neptune row limit of the graph store" (limit 2 gives true, 50 gives false). |
| **M5** Pagination recompute | Documented in the `GraphService` scaladoc. Every page re-reads and re-sorts the whole bounded neighbourhood (up to `maxNodeExpansions` × `rowLimit` rows per edge type) and slices it, and pages stay consistent only while the graph run does not change. No behaviour change, as asked. | n/a (documentation only) |
| **M6** Missing tests | Tests added; no code change was needed. | "M6: concurrent requests with the same Idempotency-Key: the second gets 409 in progress". "M6: breaker half-open recovery end to end". "M6: a VERIFIED semantic claim is an attributed, untrusted quote; its evidence view is complete": it checks quote text, `semantic_context`, `untrusted`, `sourceUri`, `docKind`, pointers, snippet, and score 0.8 at distance 0.25. |
| **M8** Idempotency store evicts in-progress keys; O(n) expiry | In-progress records are never evicted. When the store is full of them, `begin` returns `IdempotencyBegin.Full` and the service answers 503 `overloaded`. When full, only the oldest completed record is evicted. Expiry walks from the oldest record and stops at the first one that has not expired. | "M8: in-progress idempotency records are never evicted; a full store sheds with 503" (unit level and over HTTP). I updated the old store unit test, whose last assertion expected in-progress eviction. |
| **M9** InterruptedException or a fatal error leaves a job Running | `execute` resolves every outcome in `finally`: the job ends `failed` and the permit is settled. `await` also handles `ExecutionException`, which answers 502. A half-open trial that dies with a fatal error reopens the breaker instead of leaving the trial slot stuck. | "M9: an InterruptedException or a fatal error from the engine ends the job and frees the trial" (uses `InterruptedException`, then `LinkageError`, including as the half-open trial). |
| **M10** `fromEnv` reads 14 of 27 settings | A single field table drives all 30 `SCHOLARCHAIN_SERVICES_*` variables, covering every field including `graphRetry.*`, `auth.*` and the new `probeReserveThreads` and `maxSyncWaits`. Each value is validated, then the cross-field bounds are checked. New `ServiceSettings.envNames` and `toEnv`. | "M10: every setting is read from the environment". Every field is set to a non-default value, `fromEnv(toEnv(t)) == t`, and there are 30 names. |
| NIT: authenticate before routing | Every path that isn't a public route is authenticated before routing, so unauthenticated callers never see 404, 405 or `Allow`. `/healthz`, `/readyz` and `/metrics` (when `metricsRequireAuth=false`) stay public. | "NIT: unauthenticated callers learn nothing from 404, 405 or Allow" |
| NIT: internal reasons on public `/readyz` | Checks report only `ok` or `failing`. | "NIT: unauthenticated /readyz reports ok or failing, never the internal reason". I updated three older assertions that read the old reason strings. |
| NIT: lower-case methods | The method is no longer upper-cased; matching is exact and case-sensitive, so `get` gets 405 with `Allow: GET`. | "NIT: lower-case methods are not accepted" |
| NIT: late answers in metrics | Answer metrics are recorded only when the job actually transitions to `succeeded`. | Covered by the first MAJOR-1 test (`answers_total` 0, histogram count 0). |
| NIT: duplicate JSON keys | New `JsonStrict.duplicateKey` scans the request JSON (after ujson accepts it) for a repeated key at any object level, and refuses it with 400 `invalid_json`. | "NIT: duplicate JSON keys are refused" (top-level, nested and escaped keys; braces inside strings are not false positives). |

**3. FILES CHANGED** (all inside `modules/services/**`)
- Modified, main code:
  - `modules/services/src/main/scala/Resilience.scala`
  - `modules/services/src/main/scala/ServiceSettings.scala`
  - `modules/services/src/main/scala/Stores.scala`
  - `modules/services/src/main/scala/QueryService.scala`
  - `modules/services/src/main/scala/QueryViews.scala`
  - `modules/services/src/main/scala/GraphService.scala`
  - `modules/services/src/main/scala/Http.scala`
  - `modules/services/src/main/scala/Application.scala`
- Modified, tests:
  - `modules/services/src/test/scala/ServiceFakes.scala`
  - `modules/services/src/test/scala/OpsAndUnitSpec.scala`
  - `modules/services/src/test/scala/QueryApiSpec.scala`
- Created: `modules/services/src/test/scala/Repair1Spec.scala` (23 tests).
- All other files were reformatted by scalafmt only.
- I did not edit `build.sbt` (build-engineer's change is the ` M` in git status), `project/**`, `docs/**` or `.claude/**`. The hook's `run` mode wrote `.claude/.last-test-run` itself.
- Nothing was committed.

**4. COMMANDS RUN**

| Command | Exit |
|---|---|
| Read-only `git status`, `grep`, `sed -n`, `head` and `tail` on services sources | 0 |
| Shell rewrites of services files (`sed -i`, head/tail assembly with scratchpad fragments) | 0 |
| One heredoc attempt (bash quote error; I wrote the fragments with the Write tool instead) | 2 |
| `sbt -batch "services/compile"` | 0 |
| `sbt -batch "services/scalafmtAll" "services/test"`, run 1 (7 compile errors: stale `ServiceSettings.Env` refs in a test) | 1 |
| Same, run 2 (87 passed, 1 failed: the old eviction assertion) | 1 |
| Same, run 3 (88 passed, 0 failed) | 0 |
| `bash .claude/hooks/verify-tests-ran.sh run` (runs `sbt check`) | 0 |
| `bash .claude/hooks/verify-tests-ran.sh check` | 0 |
| Polling loops on the log files | 0 |

No aws, terraform or docker commands. The only network traffic was to the loopback test server (127.0.0.1, port 0) and one raw loopback socket. Only one sbt process ran at a time.

**5. TESTS:** `sbt check` **PASS** (1557 s). Log: `C:\Users\kalvi\AppData\Local\Temp\claude\34076d5e59219357\e4ef9945-9647-479d-abd3-2cf005af0689\scratchpad\check-r1.log`.

- Exact counts in the order sbt printed them (sbt does not print module names):
  - contractTest step: 374 (7 suites), 64 (6 suites).
  - markTestRun step: 400 (9), 128 (10), 179 (12), 73 (8), 57 (4), 376 (29 suites; 7 ignored, 1 pending), 65 (15), **88 (6 suites)**.
  - All had 0 failed.
- **services = 88** in 6 suites, up from 63. The 6 suites are `EvidenceExplainSpec`, `Repair1Spec`, `GateConditionsSpec`, `GraphApiSpec`, `OpsAndUnitSpec` and `QueryApiSpec`.
- The separate `services/test` run: 88 passed, 0 failed, no compiler warnings, and the test token did not appear in the log.
- Last lines of the check output:
  ```
  [info] Tests: succeeded 88, failed 0, canceled 0, ignored 0, pending 0
  [info] markTestRun: formatting, compilation and all tests passed.
  [success] Total time: 1557 s (0:25:57.0), completed Nov 23, 2026, 6:18:02 PM
  verify-tests-ran: recorded a successful 'sbt check' run in .claude/.last-test-run
  exit=0
  ```

**6. PROVENANCE**
- The test counts and the last lines above come from `check-r1.log`, lines 476-2841.
- The services-only results come from `scratchpad\r1t.log`.
- "Fails without the fix" is argued from how each test is built, not from mutation runs, which I did not do. Each test asserts the exact behaviour the old code got wrong:
  - the old breaker's unconditional `onSuccess`
  - the old saturated pool with no admission limit
  - old queue timeouts calling `onFailure`
  - the old scheduler keeping timers queued
  - old eviction of in-progress keys
  - an `InterruptedException` the old code did not catch
  - `Env` reading only 14 variables
  - the old upper-casing of methods
  - routing before auth
  - reason strings in `/readyz`
  - last-wins duplicate keys

**7. ROUTED OUT:** none new. Still open from step 1: `services.*` config keys and the Config requirements belong to domain-engineer.

**8. BLOCKED-ON:** none.

**9. RISKS AND FOLLOW-UPS**
- **API and settings contract changes** for orchestrator and human awareness:
  - New settings: `probeReserveThreads` (default 2) and `maxSyncWaits` (default 8). `requestThreads` must now be at least 2. `graphRowLimit` is gone; the row limit comes from `NeptuneSettings` through `GraphStore.of`.
  - `requestQueueCapacity` is now only the TCP accept backlog, because the executor queue is unbounded and load is limited by admission instead.
  - Response changes:
    - `/readyz` checks show `ok` or `failing`.
    - Unauthenticated callers get 401 for every non-public path.
    - Answers gain `answer.presentedClaims` and `answer.notices`, and explain gains `notices`.
    - Explain `queryPlan` free-text fields, and identity/ambiguous `name`, show the question's own span or are omitted (`venue`/`topic`/`institution` become `null`).
- **Slow clients.** A slow client still holds one request worker while the JDK reads its request line and headers, because that read happens inside `Exchange.run` on the worker. Only `ServiceMain`'s `sun.net.httpserver.maxReqTime=30` bounds this. Probes remain answerable as long as no more than `probeReserveThreads` slow clients arrive at once. A per-connection header timeout is not available in `com.sun.net.httpserver` beyond that property.
- **Unbounded request queue.** The executor queue is unbounded by design, so it never rejects. Each queued exchange is answered quickly once a worker reaches it (shed or served), but a connection flood grows the queue until workers drain it. Infra-side connection limits (load balancer) are recommended.
- **Graph timeout accounting.** A graph request's in-flight read is counted as one failure on timeout. A request that times out between reads is not counted.
- **No review yet.** code-reviewer has not reviewed this repair, and I do not approve my own work.
---
