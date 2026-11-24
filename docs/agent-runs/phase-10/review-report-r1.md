# Phase 10 code-reviewer round 1 (REQUEST_CHANGES)

code-reviewer, delivered 2026-11-23T22:36:22.772Z (UTC). Transcribed: extracted mechanically from the agent's SubagentHandback call in the Phase 10 session transcript, and reproduced exactly between the rules below. Not byte-verified against an agent-written original; the agent wrote no file. SHA-256 of the body (UTF-8, between the rules, excluding the newline after each rule): `8bb32b035f9b5515772713bbb73134f38628f9fb34f216c736689367be7cfc91`.

---
1. **STATUS:** COMPLETE

2. **REQUEST:** Phase 10 review, round 1. I read all 15 new untracked files in full: `modules/services/src/main/scala/` (ApiError, Application, GraphService, Http, QueryService, QueryViews, Resilience, ServiceSettings, Stores) and `modules/services/src/test/scala/` (ServiceFakes, QueryApiSpec, GateConditionsSpec, EvidenceExplainSpec, GraphApiSpec, OpsAndUnitSpec). I checked them against the work order (`docs/agent-runs/phase-10/prompt.md`), the Phase 9 gate (`docs/agent-runs/phase-09/human-gate.md`) and the Phase 9 runtime (Runtime.scala, Planner.scala, Verification.scala).

3. **VERDICT:** CHANGES-REQUIRED. This is a recommendation; the human decides.

Most of the layer is solid:
- **Gate conditions:** each of the four is enforced in `QueryViews` and has a test that would fail without the behaviour. The model-wording markers (`zebrawording`/`zebrabad`/`partialmarker`), the `RUNTIME-DETAIL-MARKER` check, the `latencyMs:null`/`clockFailed` assertions and the stub test with an abstained answer that still holds a VERIFIED claim are all real checks, not empty ones.
- **Body limit:** the size limit counts bytes actually read. A chunked body is caught (`QueryApiSpec:363`).
- **Auth:** a SHA-256 digest compared with `MessageDigest.isEqual`; it fails closed when no token is configured, and the token is never logged.
- **Headers:** request and trace IDs are allowlisted by regex, so CRLF cannot get into response headers. Nothing untrusted is echoed into a header.
- **Errors and logs:** error bodies and log lines carry only fixed text or exception class names.
- **Metrics:** labels are route templates and wire codes only.
- **Path parameters:** IDs are validated by regex or the core parsers after percent-decoding.

The changes needed are in circuit-breaker correctness, readiness recovery, overload behaviour, and an unexplained `build.sbt` modification.

4. **FINDINGS**

**MAJOR-1: a late result after a timeout resets or closes the circuit breaker.**
- **Where:** `QueryService.scala:448-452`, `Resilience.scala:40-44`, `GraphService.scala:136-139` and `:171-173`.
- **Evidence:**
  - `timedOut` calls `breaker.onFailure()` and `f.cancel(true)`. If the engine does not respond to the interrupt (for example a blocking HTTP call to a model), `execute` still finishes later and calls `breaker.onSuccess()`, with no check that the job already timed out.
  - `onSuccess` sets the state to `closed` unconditionally, even when the breaker is `open`.
  - The same happens in GraphService: `bounded` counts the timeout as a failure, then the abandoned `read` calls `onSuccess` when it returns.
- **Failure scenario:** Bedrock slows to 40 s against a 30 s sync timeout. Every request times out, but each late completion sets failures back to 0, so the breaker never opens. Or the breaker opens after 5 timeouts and the first zombie job that returns closes it again at once. The breaker fails in exactly the slow-dependency case it exists for.
- **Already visible in a test:** `QueryApiSpec:196-213` uses a stub that returns after the interrupt and goes through this exact path. Nothing asserts on the breaker there.
- **Fix:** ignore the outcome of any call whose job is already terminal (timed out). Only a half-open trial's own success may close an open breaker; for example, give each permit a generation number. Add a test.
- **Owner:** service-engineer.

**MAJOR-2: `/readyz` stays at 503 once a breaker opens, because the breaker only leaves `open` when a request calls `allow()`.**
- **Where:** `Resilience.scala:65`, `QueryService.scala:559-562`, `GraphService.scala:499-500`.
- **Evidence:** readiness checks `breaker.currentState != "open"`. `currentState` returns the stored state and never checks how long the breaker has been open. The move to half-open happens only inside `allow()`, which only a query or graph request calls.
- **Failure scenario:** the breaker opens and `/readyz` returns 503. The load balancer or orchestrator takes the task out of rotation, so no request ever calls `allow()`. The task stays not-ready forever, or it is killed and restarted, losing its state.
  - `QueryApiSpec:251` checks that readiness becomes 503. No test checks that it recovers.
- **Fix:** report not-ready only while the breaker is open and `openMs` has not elapsed, or keep breaker state out of readiness. Add a test that readiness recovers.
- **Owner:** service-engineer.

**MAJOR-3: when the request pool is full, rejected requests run on the JDK dispatcher thread, and that thread then does blocking socket reads.**
- **Where:** `Http.scala:221-227` and `:266-269`.
- **Evidence:**
  - The rejection handler calls `r.run()` on the thread that called `execute`. In `com.sun.net.httpserver` that is the server's single dispatcher thread.
  - That runnable (the JDK's internal `Exchange`) parses the request line and headers with blocking reads before the handler runs.
  - The `ex.close()` after the 503 also drains up to about 64 KB of unread body on the same thread.
- **Failure scenario:** with the pool saturated, one client sends its headers one byte per second. The dispatcher blocks on it, so the whole server stops accepting and polling connections, including `/healthz`.
  - In production, `ServiceMain` sets `sun.net.httpserver.maxReqTime=30`, which (UNVERIFIED) only limits each stall to about 30 s, and an attacker can repeat it.
  - Tests set no timeout, so there the stall has no limit.
- **Also:** while the pool is shutting down, the handler drops the exchange without closing it (`:224`).
- **Not tested:** the 503 shedding path of the HTTP pool has no test at all. The only saturation test covers the job pool (`QueryApiSpec:405`).
- **Fix:** never run exchanges on the dispatcher. For example, do admission control inside the handler on a worker thread (a semaphore on in-flight requests that sheds with 503), with a queue big enough that `execute` never rejects. Add tests for shedding and for a slow client during saturation.
- **Owner:** service-engineer.

**MAJOR-4: health probes share the bounded request pool with sync queries that block, so liveness fails under load.**
- **Where:** `Http.scala:229-237`, `QueryService.scala:367-370`.
- **Evidence:** a sync query holds an HTTP worker for up to `syncQueryTimeoutMs`, 30 s by default. There are 16 request threads, but the job pool admits up to 36 queries (4 threads plus a 32-slot queue). So sync queries alone can occupy every HTTP thread and fill its queue. `/healthz` and `/readyz` then go through the same pool and are shed with 503 `overloaded`, or stall (MAJOR-3).
- **Failure scenario:** a burst of slow sync queries makes the liveness probe fail, and the orchestrator restarts healthy tasks, which makes the load spike worse.
- **Fix:** cap concurrent sync waits below `requestThreads`, or reserve capacity for the ops routes.
- **Owner:** service-engineer.

**MAJOR-5 (UNVERIFIED, could be BLOCKING): `build.sbt` is modified in the working tree, against the binding decision to leave build.sbt and project/ untouched.**
- **Where:** `C:\Users\kalvi\scholarchain\build.sbt`. The git status at session start shows ` M build.sbt` after the Phase 9 commit `110031d`.
- **Evidence:** I cannot see the diff. The services project block (lines 92-105) shows no new dependency.
- **Why it matters:**
  - If Phase 10 changed it, the change breaks a binding human decision and possibly ownership: build.sbt belongs to build-engineer.
  - If it is left over from an earlier phase, it is unrecorded drift that would go into the Phase 10 commit.
- **Owner:** build-engineer for the file. The orchestrator must establish who wrote it.

**MINOR-1: time spent waiting in a queue is counted as a dependency failure.**
- **Where:** `QueryService.scala:392-406`, `GraphService.scala:171-173`.
- **Evidence:** `timedOut` calls `onFailure` even when the job is still `Queued` and never reached the engine. `bounded` does the same for a graph task that never started.
- **Failure scenario:** during a load spike, queue delay alone opens the breaker, and all queries are refused for 30 s while the dependency is healthy.
- **Owner:** service-engineer.

**MINOR-2: an answer whose usable claims are all PARTIALLY_SUPPORTED shows `status:"answered"` with zero claims.**
- **Where:** `QueryViews.scala:78-83`, `:106` and `:286-290`.
- **Evidence:** the runtime marks a query Answered when at least one claim is VERIFIED or PARTIALLY_SUPPORTED. Services shows only VERIFIED claims. The client therefore gets `answered`, "Verified findings (0)", and explain shows `verification.status:"verified"`.
- **Why it matters:** this is a misleading status. No gate is broken, but the contract should say what this state means, or report it differently (for example `no_claim_presented`).
- **Owner:** service-engineer. Whether to add a runtime code belongs to rag-engineer.

**MINOR-3: async deadline timers are never cancelled.**
- **Where:** `QueryService.scala:357-361`.
- **Evidence:** every async submit schedules a task for `asyncJobTimeoutMs` (120 s) and never cancels it when the job finishes. The scheduler's queue has no bound.
- **Effect:** the queue holds roughly request rate × 120 s tasks, each keeping a Job and a Future alive.
- **Fix:** cancel the timer when the job completes, and call `setRemoveOnCancelPolicy(true)`.
- **Owner:** service-engineer.

**MINOR-4: `graphRowLimit` is set independently of the storage reader's row limit.**
- **Where:** `ServiceSettings.scala:54` and `:159`, `GraphService.scala:400`.
- **Evidence:** Phase 9 made `RuntimeConfig` take its row limit only from `NeptuneSettings`, so that truncation could not be missed. Services instead has its own default (1000) and its own env var.
- **Failure scenario:** storage limits results to 500 rows, services' limit stays at 1000, and `possiblyTruncated` stays false on truncated results.
- **Owner:** service-engineer.

**MINOR-5: each page of neighbours recomputes the whole expansion, so pagination saves no work.**
- **Where:** `GraphService.scala:304-311` and `:329-373`.
- **Evidence:** every page re-reads up to 50 nodes × 3 edge types = 150 store reads, each retried up to 3 times. Pages can also disagree with each other if the store changes between calls.
- **Note:** the cursor is unsigned, so a client can forge the offset. That is harmless, because it only slices the result list.
- **Fix:** document the cost, or cache the expansion for a short time.
- **Owner:** service-engineer.

**MINOR-6: required behaviours with no test.** Each would fail silently if removed:
- the HTTP-pool shedding path (`Http.scala:223-227`, `:266`);
- two concurrent POSTs with the same Idempotency-Key over HTTP, where the second gets 409 in-progress (only the store is unit-tested);
- the breaker's half-open recovery and readiness recovery from end to end;
- a late success after a timeout (MAJOR-1);
- the rendering of VERIFIED semantic claims (`coreText` → `semanticQuote`) and semantic evidence views (all tests use `EmptySemantic`);
- the `maxReqTime`/`maxRspTime` request-time limit, which is set only in `ServiceMain`.
- **Owner:** service-engineer (module tests); test-engineer for adversarial tests under `tests/**`.

**MINOR-7 (needs a human decision): explain and evidence responses include strings the model emitted.**
- **Where:** `QueryViews.scala:247` (`queryPlan`), `:141-160` (`ambiguous[].name`, `identities[].name`) and `:345` (the identity fact `note`, "resolved from '<name>'").
- **Evidence:** these strings come from the planner model. `PlanSchema.parse` only checks that they match the question after normalisation (case folded, punctuation removed, at most 120 characters). So they are bounded and taken from the question, but the model wrote them.
- **Conflict:** gate condition 4 says raw model text never appears in any response, while the work order requires the QueryPlan in explain.
- **Ask:** the human confirms that plan fields checked against the question are acceptable, or services re-derives them from the question text.
- **Owner:** human (decision), then service-engineer.

**MINOR-8: the idempotency store can evict a key that is still in progress.**
- **Where:** `Stores.scala:51-63`.
- **Evidence:**
  - The size bound evicts the oldest record whether or not it is still running. A duplicate POST then gets `Started` and runs a second time.
  - `expire` scans the whole map under one global lock on every POST, which can be up to 1,000,000 entries (`maxIdempotencyKeys` allows 1e6). Records are in insertion order, so the scan could stop at the first record that has not expired.
- **Owner:** service-engineer.

**MINOR-9: an InterruptedException or fatal error from the engine bypasses `execute`'s exception handling.**
- **Where:** `QueryService.scala:432-434`.
- **Evidence:** the `catch` matches `NonFatal`, which excludes InterruptedException, LinkageError and VirtualMachineError. If one of these is thrown outside a timeout cancel, the job stays `Running` forever.
- **Failure scenario:** if that call was the half-open trial, `trialInFlight` stays true and `allow()` refuses every later call for good.
- **Fix:** handle every outcome in a `finally` block.
- **Owner:** service-engineer.

**MINOR-10: `ServiceSettings.fromEnv` reads only 14 of the 27 settings.**
- **Where:** `ServiceSettings.scala:123-165`.
- **Evidence:** a deployment cannot set the graph threads and queue, breaker thresholds, depth and limit bounds, store capacities, idempotency TTL or `maxQuestionChars`.
- **Owner:** service-engineer.

**NITs:**
- Routing runs before authentication, so unauthenticated callers can enumerate routes and methods through 404, 405 and `Allow` (`Http.scala:273-290`).
- Unauthenticated `/readyz` shows internal reasons, for example "not configured: no production LLM, researcher-directory or audit adapter exists" (`Application.scala:119`).
- Lower-case HTTP methods are accepted (`Http.scala:263`).
- A late answer from a timed-out job is still counted in `scholarchain_query_answers_total` (`QueryService.scala:449`).
- An idempotent replay of an async 202 can point to an evicted job: there are 1,000 job slots against 10,000 keys with a 24 h TTL.
- Duplicate JSON keys in the body are accepted, and the last one wins.
- After a sync 504 the key is released, so a retry can run alongside the zombie job that is still running.

5. **UNVERIFIED**
- **Definition of done:** run `bash .claude/hooks/verify-tests-ran.sh run`, which runs `sbt check`. I could not observe a pass, and I found no Phase 10 log on disk.
- **MAJOR-5 (build.sbt):** run `git diff -- build.sbt` and `git log -3 --format=%H%x20%s -- build.sbt`.
- **MAJOR-3 (dispatcher):** two points rest on my knowledge of the JDK's `ServerImpl`, not on a run:
  - that `Exchange.run` reads the request line and headers on whichever thread runs it;
  - that the `maxReqTime` timer closes stalled connections.

  To verify, write a test with `requestThreads=1` and `requestQueueCapacity=1`: hold the worker busy, fill the queue, open a raw socket that sends half a request line, then time a `/healthz` call from a second client. Run it with `sbt "services/testOnly scholarchain.services.*"`.
- **MAJOR-1:** extend `QueryApiSpec:196` to assert `h.app.queryBreaker` failures and state after the late return, then run `sbt "services/testOnly scholarchain.services.QueryApiSpec"`.
- **Which agent wrote the files:** I cannot tell from the tree. The orchestrator's transcript holds that.
- **GitHub MCP:** the server failed to connect (400, malformed Authorization header). I did not need it, because everything reviewed is local and untracked.

6. **OWNERSHIP AUDIT**

| Path | Writer | Owner per `docs/agents.md` | Status |
|---|---|---|---|
| `modules/services/src/main/scala/*.scala` (9 files) | presumably service-engineer (unverified) | service-engineer | OK |
| `modules/services/src/test/scala/*.scala` (6 files) | presumably service-engineer (unverified) | service-engineer (section 3: module tests belong to the module owner) | OK |
| `build.sbt` | UNKNOWN | build-engineer | **Flag:** it was meant to stay untouched this phase (MAJOR-5) |
| `docs/agent-runs/phase-10/prompt.md` | orchestrator, at the human's instruction | documentation-engineer (section 3 reading, pending ratification) | Same drift as in earlier phases. Record it in the deviations file. |

- **Module boundaries:** services imports only `scholarchain.core`, `scholarchain.rag` and `scholarchain.storage`, all allowed by CLAUDE.md. The HTTP server is the JDK's `com.sun.net.httpserver` and tests use `java.net.http`, so no new library was added. Nothing depends on services, and rag has no HTTP code.
- **Secrets:** none found. The test token is a labelled dummy, and the Neptune ARN uses an all-zero account. No IAM, network or infrastructure changes.

7. **ROUTED OUT / BLOCKED-ON**
- **MINOR-7:** routed to the human, who decides whether plan strings checked against the question meet gate condition 4.
- **MAJOR-5:** routed to the orchestrator to find who changed `build.sbt` and whether the change stays. The owner is build-engineer.
- **Adversarial HTTP tests under `tests/**`** (slow client, saturation, idempotency races): test-engineer, if the orchestrator wants them outside the module's own tests.

REQUEST_CHANGES
---
