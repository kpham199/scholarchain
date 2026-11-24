# Phase 10 repair 2: service-engineer report

service-engineer, delivered 2026-11-24T02:21:43.357Z (UTC). Transcribed: extracted mechanically from the agent's SubagentHandback call in the Phase 10 session transcript, and reproduced exactly between the rules below. Not byte-verified against an agent-written original; the agent wrote no file. SHA-256 of the body (UTF-8, between the rules, excluding the newline after each rule): `a3ef24fb0a75783041416e870b7f9d3eb83d60425195d0519be2d4fbf0778676`.

---
## Phase 10 repair 2 report (service-engineer)

All repair-2 items are fixed inside `modules/services/**`, and the 104 services tests pass. As you asked, I did not run the full `sbt check`. I'm blocked only on test-engineer removing four `pendingUntilFixed` wrappers, which now fail because their defects are fixed.

**1. STATUS:** BLOCKED-ON test-engineer (wrapper removal; see 8).

**2. REQUEST:** Phase 10 repair 2. Fix the code-reviewer round 2 findings, the test-engineer defects SVC-P10-D1 to D4, and the human decisions, all inside `modules/services/**`. Then run `services/test` and the svcadv suites instead of the full check.

### Per-finding table

| Finding | Fix | Test(s), all in the services module |
|---|---|---|
| **MAJOR-R2-1** A graph read interrupted at its timeout can lose its breaker permit | In `GraphService.read`, every permit is settled exactly once. A throwable of any kind (including `InterruptedException` and fatal errors) settles it as a failure and is rethrown. `abandoned` is re-checked right after the permit is published, and the permit is released if the request was abandoned. In `bounded`, the waiter sets `abandoned`, reads `inFlight` **before** `cancel(true)`, and settles it as a failure. New `CircuitBreaker.trialOutstanding`. | `Repair2Spec`: "R2-1: a graph read that ignores interrupts and succeeds late is not reported to the breaker". "R2-1: a half-open trial read interrupted at its timeout reopens the breaker, 50 times over": a `FakeGraph(interruptible = true)` whose read throws `InterruptedException`; each round asserts no stuck trial and the state back to `open`, then `/readyz` 200 after `openMs`. `FakeGraph`'s default delay ignores interrupts, so the Repair1 late-success test is no longer vacuous. |
| **MAJOR-R2-2** Planner strings inside notes | New `QuestionSpans.plannerStrings(answer)` collects identity, candidate and plan names plus the plan's institution, topic and venue. Every graph-fact note in the evidence view goes through `QuestionSpans.note`: each quoted planner string becomes the question's own span, or `[omitted]` when the question has no such span. | "R2-2: an institution the planner spelled differently is shown as the question's span": the real runtime runs `institution_filter` with the model spelling `NORTHWIND u`. The `coauthors_at_institution` evidence note contains `'Northwind U'`, explain shows `institution: "Northwind U"`, and no body contains `NORTHWIND`. Also "R2-2: every planner string in a note is re-derived, or omitted…" (unit test). |
| **MINOR-R2-3** Admission permit leaks on fatal errors | All of `ApiServer.handle` is one `try`/`finally` that releases the admission permit and closes the exchange (or aborts the connection). | "R2-3: a fatal error in a handler never leaks the admission permit": a `LinkageError` thrown from `engine.readiness` on more requests than there are permits, then `inFlight == 0` and the next query gets 200. |
| **NIT-R2-1** Idempotency TTL vs timeouts | `ServiceSettings.errors` now requires `idempotencyTtlMs > max(syncQueryTimeoutMs, asyncJobTimeoutMs)`. | "NIT-R2-1: the idempotency TTL must exceed both query timeouts" |
| **NIT-R2-2** Extra failure counted between started=true and Running | `timedOut` now decides from the job state it replaced. `transition` returns the previous state, atomically with the Queued→Running step. Only a timeout of a job that was Running counts as a failure; a Queued one releases its permit. The `started` flag is gone. | No deterministic test: the window between a worker picking up the task and its Queued→Running step cannot be paused from outside. The neighbouring cases are covered by Repair1 "M1 … still queued" and the D4 queued-key test. |
| **NIT-R2-3** Decomposed marks | `QuestionSpans` tokens now include combining marks (`[\p{L}\p{M}\p{N}]+`). A decomposed name stays one token, and the span returned is always a substring of the user's own text. Comparison still uses rag's NFKC-based `PlanSchema.fold`. | "NIT-R2-3: a name written with decomposed marks is found, as the user's own characters" |
| **NIT-R2-4** Unreachable drain executor | Removed it and the `draining` flag. The pool's rejection handler only counts `scholarchain_http_rejected_after_shutdown_total`: the queue is unbounded, and `server.stop` closes connections before the pool shuts down. | n/a (code removed) |
| **Human: probe-reserve doc** | `ServiceSettings` and `ApiServer` docs now say the reserve holds **only against admitted requests**. The JDK reads request lines and headers before admission with no per-server deadline, and an admitted request that stalls its body also holds its worker. A buffering ALB with connection limits is required. | n/a (documentation) |
| **Human: maxConnections** | New setting `maxConnections` (default 512, env `SCHOLARCHAIN_SERVICES_MAX_CONNECTIONS`). `ServiceMain` sets it after reading the settings, together with `maxReqTime`/`maxRspTime`. **Property name:** this JDK (17.0.21, `ServerConfig.java:97-98`) reads `jdk.httpserver.maxConnections`, not `sun.net.httpserver.maxConnections`, so that is the one set. It is UNVERIFIED on the image JDK. | Repair1 M10 test updated: 31 env names, round trip `fromEnv(toEnv(t)) == t`. |
| **Human: queue-depth gauge** | `scholarchain_http_queue_depth` already existed. Added `scholarchain_http_admitted_in_flight`. | n/a |
| **Human: per-server read deadline** | **Not possible.** `com.sun.net.httpserver` reads `maxReqTime`, `maxRspTime`, idle time, `maxReqHeaders`, `drainAmount` and `maxConnections` into static `ServerConfig` fields once per JVM, and `ServerImpl.MAX_REQ_TIME` is `static final` (JDK 17 source, `ServerConfig.java:84-126`, `ServerImpl.java:106-113`). Only system properties work, so I did not set them in `Application`; `ServiceMain` sets them. | D2 stays pending (below). |
| **SVC-P10-D1** Connection held after 413 or a 503 shed | Root cause, confirmed in the JDK source: `ExchangeImpl.close` → `FixedLengthOutputStream.close` → `LeftOverInputStream.close` drains the unread body on the worker. Fix, per exchange with no global property: when a request declares a body (Content-Length > 0 or any Transfer-Encoding) that was not read to its end, the response gets `Connection: close` and is written and **flushed**. The handler then throws a private `AbortConnection` before the stream is closed. `ServerImpl.Exchange.run` answers that with `closeConnection` and **no drain** (`ServerImpl.java:944-947`; `writefinished` is false). This covers 413, shed 503, 401, 415 and any other early answer to a request with a body. | "D1: a 413 from a declared Content-Length closes the connection without waiting for the body". "D1: shed requests with stalled bodies free their worker; /healthz keeps answering" (requestThreads+2 stalled uploads). "D1: a normal keep-alive request still reads its whole body and answers 200". |
| **SVC-P10-D2** Slow request line or headers starve `/healthz` | Accepted residual (human decision). Cannot be fixed per server; see the row above. **Left pending**, and it still reports `(pending)`. | none |
| **SVC-P10-D3** Sync waiter gets 500 after its running job is evicted | Three changes:<br>1. `ServiceSettings.errors` requires `maxStoredJobs` and `maxStoredQueries` ≥ `jobThreads + jobQueueCapacity`.<br>2. `InMemoryJobStore.put` returns `false` instead of evicting a queued or running job; the service sheds with 503 `overloaded` and counts `scholarchain_job_store_full_total`.<br>3. A sync waiter reads its answer or typed failure from its own `Attempt`, never from the bounded stores. Its fallback is 502, never 500. | "D3: the stores must hold every job that can be in flight". "D3: the job store never evicts a queued or running job". "D3: a full job store sheds a new query with 503, never evicting an unfinished job". |
| **SVC-P10-D4** (human decision) Hold the Idempotency-Key until settled | The key stays bound to the first attempt until its engine call has returned or thrown (`Attempt.finish` / `whenFinished`). A retry before then gets 409 `idempotency_key_in_progress`. Afterwards a retry replays the **final** outcome: 200 with the answer, or the typed failure (504 `upstream_timeout`, 502 `downstream_failure`). An async key replays its 202. A key whose request never reached the engine (refused, shed, or timed out while still queued) is released. `QueryService` scaladoc updated. | "D4: after a sync 504 the key stays bound: 409 while it runs, then its final outcome replays". "D4: a keyed sync request that timed out while still QUEUED releases its key". The QueryApiSpec test "a failed request does not consume its Idempotency-Key" is now "a request that reached the engine and failed keeps its Idempotency-Key: a retry replays the failure": the human decision reverses the repair-1 behaviour. |
| **Observation: `Bearer<TAB>token` accepted** | A presented credential (Bearer token or API key) may now contain no whitespace at all; there is no more `trim`. | "observation: a Bearer credential with whitespace after the scheme is refused" |
| **Observation: JDK HTML 400 without X-Request-Id** | Not fixable here. Malformed request lines and headers are rejected by `ServerImpl.Exchange.run` before any handler runs. | Known limit |

**3. FILES CHANGED** (all inside `modules/services/**`)
- Modified, main code:
  - `modules/services/src/main/scala/Http.scala`
  - `modules/services/src/main/scala/QueryService.scala`
  - `modules/services/src/main/scala/GraphService.scala`
  - `modules/services/src/main/scala/QueryViews.scala`
  - `modules/services/src/main/scala/Stores.scala`
  - `modules/services/src/main/scala/ServiceSettings.scala`
  - `modules/services/src/main/scala/Resilience.scala`
  - `modules/services/src/main/scala/Application.scala`
- Modified, tests:
  - `modules/services/src/test/scala/ServiceFakes.scala`
  - `modules/services/src/test/scala/QueryApiSpec.scala`
  - `modules/services/src/test/scala/Repair1Spec.scala`
- Created: `modules/services/src/test/scala/Repair2Spec.scala` (18 tests).
- Not touched: `tests/**`, `build.sbt`, `project/**`, `docs/**`, `.claude/**`. Nothing was committed.
- I extracted the JDK's own `jdk.httpserver` sources from `src.zip` into my scratchpad (`...\scratchpad\jdksrc`) to read them. That is outside the repo.

**4. COMMANDS RUN**

| Command | Exit |
|---|---|
| Read-only `grep`, `sed -n`, `ls` and `git status` on services and `tests/src/test/scala/svcadv` | 0 |
| Locating the JDK and `unzip` of `jdk.httpserver/sun/net/httpserver/*` from the JDK's `src.zip` into the scratchpad | 0 |
| Shell edits to services files (`sed -i`, head/tail assembly) | 0 |
| `sbt -batch "services/compile"` | 0 |
| `sbt -batch "services/scalafmtAll" "services/test"` | 0 |
| `sbt -batch "tests/testOnly scholarchain.adversarial.svcadv.*"` (only the 4 wrapper tests below fail) | 1 |

No full `sbt check`, per your change. No aws or terraform, loopback only, one sbt at a time.

**5. TESTS**
- **services:** `sbt -batch "services/scalafmtAll" "services/test"` passes. 104 succeeded, 0 failed, 0 ignored, 0 pending (up from 88), in 7 suites. No compiler warnings.
- **svcadv:** `tests/testOnly scholarchain.adversarial.svcadv.*` gave 46 succeeded, **4 failed**, 1 pending. All 4 failures are fixed-defect signals:
  1. `AdversarialSvcBodySpec`: "DEFECT SVC-P10-D1 (service-engineer): after a 413 the server does not wait for the refused body". Output: "A block of code that was marked pendingUntilFixed did not throw an exception … (AdversarialSvcBodySpec.scala:275)". Observed 413 with `connection: close`.
  2. `AdversarialSvcLoadSpec`: "DEFECT SVC-P10-D1 (service-engineer): partial bodies past the admission limit starve /healthz". `pendingUntilFixed` did not throw (`AdversarialSvcLoadSpec.scala:66`); observed `/healthz` 200.
  3. `AdversarialSvcLoadSpec`: "DEFECT SVC-P10-D3 (service-engineer): a sync query whose job record is evicted is a 500". The assertion outside the wrapper now fails, as its own message predicts: `List("maxStoredJobs must be >= jobThreads + jobQueueCapacity (67), was 1") was not empty the settings refuse this configuration (then this defect is fixed) (AdversarialSvcLoadSpec.scala:258)`.
  4. `AdversarialSvcHeaderSpec`: "DEFECT SVC-P10-D4 (service-engineer): a retry after a sync 504 re-runs a still-running query". `pendingUntilFixed` did not throw (`AdversarialSvcHeaderSpec.scala:470`); observed retry 409 `idempotency_key_in_progress`, engine runs started 1.
- **Still pending, as expected:** "DEFECT SVC-P10-D2 (service-engineer): partial request lines and headers starve /healthz" (the accepted residual).
- There were no other failures; the other 46 svcadv tests pass against the new code.

**6. PROVENANCE**
- Test results: `...\scratchpad\r2t.log` (services) and `...\scratchpad\r2adv.log` (svcadv, lines 145-156, 472-473, 1073-1075, 1339-1341, 1903).
- The JDK behaviour claims come from JDK 17.0.21 `src.zip`:
  - `ServerImpl.java:440-470` (WriteFinished handling) and `:944-951` (handler exception path)
  - `ExchangeImpl.java:125-150` (close) and `:265-280` (`Connection: close`)
  - `FixedLengthOutputStream.close` (drains via `LeftOverInputStream.close`, lines 60-70)
  - `ServerConfig.java:84-126` (static properties, including `jdk.httpserver.maxConnections`)
- "Fails without the fix" is argued from what each test asserts against the old code. I did not run mutation tests.

**7. ROUTED OUT:** none new. Still open: `services.*` config keys belong to domain-engineer.

**8. BLOCKED-ON:** **test-engineer.** Remove the `pendingUntilFixed` wrappers on these four tests (and rework D3's own pre-check, which now asserts the old accepted configuration), then run the full `sbt check` on the combined content:
- `AdversarialSvcBodySpec` "DEFECT SVC-P10-D1 … after a 413 the server does not wait for the refused body"
- `AdversarialSvcLoadSpec` "DEFECT SVC-P10-D1 … partial bodies past the admission limit starve /healthz"
- `AdversarialSvcLoadSpec` "DEFECT SVC-P10-D3 … a sync query whose job record is evicted is a 500" (its `assert(s.errors.isEmpty, …)` at line 258 now fails by design)
- `AdversarialSvcHeaderSpec` "DEFECT SVC-P10-D4 … a retry after a sync 504 re-runs a still-running query"

Evidence is the svcadv log lines above. The Stop hook marker is stale for this content until that full check runs.

**9. RISKS AND FOLLOW-UPS**
- **API contract changes:**
  - D4 changes idempotency semantics: a keyed request that reached the engine now replays its failure (502 or 504) instead of releasing the key.
  - New settings `maxConnections`; new validation rules for `maxStoredJobs`, `maxStoredQueries` and `idempotencyTtlMs`, which may refuse configurations that were accepted before.
  - Notes may now contain `[omitted]`.
- **D1 depends on JDK internals.** The fix relies on `ServerImpl.Exchange.run` closing the connection without draining when a handler throws before closing the response stream (verified only on JDK 17.0.21 source, UNVERIFIED on the image JDK). Side effect: the JDK's internal exchange counter is not decremented for an aborted exchange, so `server.stop(grace)` may wait its full grace period; `ServiceMain` uses 5 s. Closing with unread bytes in the kernel buffer can make the client see a TCP reset instead of the 413 or 503. The existing chunked-413 HttpClient test still passes.
- **D2 stays open.** Slow request lines or headers still pin workers. It is mitigated only by the JVM-wide `maxReqTime=30` and `maxConnections` in `ServiceMain`, and by the ALB the human was told is required.
- **NIT-R2-2 has no direct test**; the reason is in the table.
- **No review yet.** code-reviewer has not reviewed repair 2, and I do not approve my own work.
---
