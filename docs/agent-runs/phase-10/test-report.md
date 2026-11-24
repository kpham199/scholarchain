# Phase 10 test-engineer reports

The four test-engineer reports from Phase 10, in delivery order, each reproduced exactly between its own rules. Nothing was summarized or edited. The keep-alive 20-run result is in section 4.

## 1. Step 3: adversarial suites

test-engineer, delivered 2026-11-24T01:41:02.112Z (UTC). Transcribed: extracted mechanically from the agent's SubagentHandback call in the Phase 10 session transcript, and reproduced exactly between the rules below. Not byte-verified against an agent-written original; the agent wrote no file. SHA-256 of the body (UTF-8, between the rules, excluding the newline after each rule): `fc4439be715ba128dcf30b79cd93cff631f7df6a20e1e13c2b2a455fb5880218`.

---
1. **STATUS:** COMPLETE

2. **REQUEST:** Phase 10 step 3: write adversarial tests for the services REST layer in `tests/**` only, over a real loopback server with deterministic fakes, and route any defects to service-engineer.

3. **FILES CHANGED** (all new, all inside `tests/**`):
- `C:\Users\kalvi\scholarchain\tests\src\test\scala\svcadv\SvcAdv.scala`
  - The harness: the real `Application` on 127.0.0.1 port 0, deterministic query and job IDs, and a dummy token.
  - FAKE `StubEngine` (can block on a latch and ignores interrupts), FAKE `NodeGraph`, and hand-built `Answers` containing marker strings.
  - A raw-socket HTTP/1.1 client `Raw`, and `LogCapture` (a JUL handler on `scholarchain.services`).
- `C:\Users\kalvi\scholarchain\tests\src\test\scala\svcadv\AdversarialSvcBodySpec.scala`: 15 tests, 1 pending (defect).
- `C:\Users\kalvi\scholarchain\tests\src\test\scala\svcadv\AdversarialSvcRoutingSpec.scala`: 7 tests.
- `C:\Users\kalvi\scholarchain\tests\src\test\scala\svcadv\AdversarialSvcHeaderSpec.scala`: 12 tests, 1 pending (defect).
- `C:\Users\kalvi\scholarchain\tests\src\test\scala\svcadv\AdversarialSvcInjectionSpec.scala`: 4 tests.
- `C:\Users\kalvi\scholarchain\tests\src\test\scala\svcadv\AdversarialSvcLoadSpec.scala`: 8 tests, 3 pending (defects).
- `C:\Users\kalvi\scholarchain\tests\src\test\scala\svcadv\AdversarialSvcGateSpec.scala`: 5 tests.

Total: 51 tests in 6 suites. 46 pass and 5 are `pendingUntilFixed` defect tests. Each pending test fails today and records its observed result with `info(...)`. Once the defect is fixed the test will pass, `pendingUntilFixed` will then fail it, and the wrapper must be removed.

4. **COMMANDS RUN:**
- `sbt -batch "tests/Test/compile"`: exit 0
- `sbt -batch "tests/testOnly scholarchain.adversarial.svcadv.*"`, run 4 times while iterating:
  - run 1: exit 1 (11 failures; 6 were test bugs or JDK behaviour, then fixed or reclassified)
  - run 2: exit 1 (1 failure, a test-case error)
  - run 3: exit 0 (46 passed, 4 pending)
  - run 4: exit 0 (46 passed, 5 pending)
- `sbt -batch "tests/Test/scalafmt" "tests/Test/scalafmtCheck"`: exit 0. This reformatted only my 7 files; no other module was formatted.
- `bash .claude/hooks/verify-tests-ran.sh run` (background, full `sbt check`): exit 0, 2893 s.
- Read-only status commands: `git status`, `grep`, `tail`, `jcmd` thread dump of the forked Spark test JVM to confirm it was progressing, not hung.

5. **TESTS:** `bash .claude/hooks/verify-tests-ran.sh run`, which runs `sbt check`: **PASS**.
- Per module, 0 failed in each: 374, 64, 73, 57, rag 179, 65, 128, 88.
- `tests`: 422 succeeded, 7 ignored, 6 pending. 1 pending and the 7 ignored are from earlier phases; 5 pending are the new defect tests.

Last lines of the log:
```
[info] markTestRun: formatting, compilation and all tests passed.
[success] Total time: 2893 s (0:48:13.0), completed Nov 23, 2026, 7:39:51 PM
verify-tests-ran: recorded a successful 'sbt check' run in .claude/.last-test-run
exit=0
```

6. **PROVENANCE:**
- **Fakes only.** No AWS, no model, no network beyond 127.0.0.1.
- **Server:** the real `scholarchain.services.Application` and `ApiServer` (JDK `com.sun.net.httpserver`), port 0. Settings are `SvcAdv.settings`: requestThreads 6, maxBodyBytes 1024, sync and async timeouts 3000 ms. Load tests use `small`: requestThreads 4, probeReserve 1, maxSyncWaits 3.
- **Stub engine and graph:** FAKE `StubEngine` and FAKE `NodeGraph`, from `SvcAdv.scala`.
- **Real Phase 9 runtime tests** (gate and injection suites): the real `CollaborationRuntime`, wrapped with `QueryEngine.runtime`, over the existing test-engineer fakes in `tests/src/test/scala/ragadv/CollabAdv.scala`: scripted LLM (not a model), FAKE Neptune behind the real `ReadOnlyGraphReader`, FAKE directory, FAKE audit, and a FAKE or failing clock.
- **Evidence:** the iteration log is `...\scratchpad\run4.log` and the full check log is `...\scratchpad\check.log`, both in the session scratchpad `C:\Users\kalvi\AppData\Local\Temp\claude\34076d5e59219357\e4ef9945-9647-479d-abd3-2cf005af0689\scratchpad\`.

**Coverage, mapped to the work order:**
1. **Malformed and oversized JSON.**
   - Body content: truncated input, trailing garbage, two documents, NaN, comments, and a raw NUL. Also 8 invalid-UTF-8 byte patterns, a BOM, 7 non-object top levels, and 22 wrong-type cases (each typed 400 naming its field).
   - Duplicate keys, including the escaped spelling `\u0071uestion` and nested duplicates.
   - Nesting 200k deep in 4 forms, a 200 KB question, a 200 KB key, and control characters in keys and the question.
   - Body size: an honest Content-Length that is too big (413), exactly at the limit (200), one byte over (413), and a lying small Content-Length.
   - A smuggled request after the declared body needs its own credentials. Chunked bodies over the limit are 413.
   - Content-Length sent together with chunked, malformed values, and duplicate conflicting headers never give a 5xx.
2. **Wrong methods.** On all 10 routes, 9 other methods are 405 with `Allow`. Without credentials it is 401 with no `Allow`. Lower-case, mixed-case, overlong and odd methods are 405 with a bounded echo.
3. **Paths.**
   - 40 traversal and encoding tricks: `..`, `%2e%2e`, `%252e`, `%2F`, `%5c`, `%00`, CRLF in the path, trailing slashes, `//`, case, matrix parameters, and 9000-character IDs.
   - Raw bytes in the request line (NUL, space, tab, Latin-1, Cyrillic, `*`, absolute form).
   - 11 look-alike and invisible variants of a node ID and 4 of a job ID; malformed evidence IDs.
   - Neighbour query-string abuse, including injection-looking `edgeTypes` and `window` values that never reach the graph store.
   - Never a 5xx, and no internal path in any body.
4. **Headers.**
   - X-Request-Id and traceparent with bare CR, folding, NUL, DEL, duplicates and 20 KB values: never reflected, and the response IDs always match the safe patterns.
   - Huge header blocks never give a 5xx.
   - 25 bad Authorization variants (prefix, suffix, near miss, duplicates, wrong scheme, internal whitespace, Basic, cookie, Proxy-Authorization, 5000 characters) all give one indistinguishable 401. A token in the URL is refused.
   - With the API-key scheme, a Bearer header or duplicated keys are refused.
   - 19 refused Content-Type values and 5 accepted ones. A UTF-16 body is 400. Credentials and method are checked before media type.
   - Idempotency-Key: 11 malformed keys plus a duplicated header are 400 and never echoed. A different body with the same key is 409 conflict; a re-ordered identical body replays.
   - 8 concurrent sync requests with one key give exactly one engine run. 8 concurrent async requests give one job.
   - Timing: the 401 responses were checked to be indistinguishable in status, headers and body. I did not measure timing statistically, because the role requires deterministic tests.
5. **Injection** (12 payloads).
   - Routing, mode and auth never change, and the engine sees each payload verbatim.
   - Payloads are never echoed in error bodies. Injected field names are echoed only bounded and without control characters.
   - The logs never contain question text, engine exception messages or the token. The capture is checked to be non-empty.
   - Real runtime with an obedient scripted model: no model wording, no unverified value and no injected SQL or Gremlin text reaches any view (answer, explain, every evidence link). The graph store received only closed templates.
6. **Slow and concurrent.**
   - Partial bodies up to the admission limit leave `/healthz` and `/readyz` answerable.
   - Saturation gives 503 `overloaded` with Retry-After while the probes stay 200, then recovers. The shed counter rises and metrics carry no request text.
   - A burst of 120 queries: the app's ThreadGroup peak stays within its bound and drops to 0 after stop, and JVM threads end within +2 of the start.
   - A sync 504 followed by a late answer changes no job, record, explain, evidence or metric. The same holds for an async timeout.
7. **Gate conditions 1-3.**
   - Every `AbstainCodes` code, found by reflection (17), as refused and as abstained, is unchanged in sync, async result and explain. Unknown and repeated codes keep their order.
   - Refused and abstained answers with VERIFIED claims attached show no claims and 0 counts.
   - Latency of -1, `Long.MinValue` or -2 gives `latencyMs: null, clockFailed: true` in every view, the clock-failure metric reads 6 (3 cases × sync and async), and the histogram sum is never negative.
   - Real runtime: a failing clock gives clockFailed, and `audit_failed` arrives with no claims.

7. **DEFECTS FOUND** (all owned by **service-engineer**, code in `modules/services/src/main/scala/`):

- **SVC-P10-D1 (MAJOR): a stalled upload pins a request worker, even after a 413 or 503.**
  - Tests:
    - `AdversarialSvcBodySpec` "DEFECT SVC-P10-D1 ... after a 413 the server does not wait for the refused body"
    - `AdversarialSvcLoadSpec` "DEFECT SVC-P10-D1 ... partial bodies past the admission limit starve /healthz"
  - Repro:
    - Send POST `/v1/query` with Content-Length 1024000 and only 12 body bytes. The 413 arrives, but the connection is never closed: `RawResult(List(RawResp(413,...)),closed=false,timedOut=true)`.
    - With `small` settings, requestThreads + 2 connections each declaring 100 bytes and sending 10 make `/healthz` give no response within 2 s: `RawResult(List(),false,true)`.
  - Expected: a request shed with 503 or refused with 413 "without reading its body" (Http.scala doc) frees its worker at once, so the probe reserve keeps `/healthz` up.
  - Likely cause (needs confirming): the JDK `ExchangeImpl.close()` drains the unread declared body on the worker thread.
- **SVC-P10-D2 (MAJOR): slow-loris request lines and headers starve `/healthz`.**
  - Test: `AdversarialSvcLoadSpec` "DEFECT SVC-P10-D2 ...".
  - Repro: 4 connections send `GET /heal` and stall, and 2 more send partial headers. Then `/healthz` gives no response within 2 s: `RawResult(List(),false,true)`.
  - Cause: the JDK server reads the request line and headers on the request pool, before admission control. `Application` sets no read deadline; only `ServiceMain` sets `maxReqTime=30` s.
- **SVC-P10-D3 (MINOR): a sync query whose job record is evicted returns 500.**
  - Test: `AdversarialSvcLoadSpec` "DEFECT SVC-P10-D3 ...".
  - Repro: with `maxStoredJobs = 1` (accepted by `ServiceSettings.errors`), start a gated sync query, then submit an async one, then release the gate. Observed: `500 {"error":{"code":"internal_error","message":"the query did not complete",...}}`.
  - Expected: either the settings refuse `maxStoredJobs < jobThreads + jobQueueCapacity`, or an evicted in-flight job ends in a typed non-5xx answer.
  - Cause: `InMemoryJobStore.put` evicts a RUNNING job when none is finished.
- **SVC-P10-D4 (MAJOR, needs a design decision): a retry after a sync 504 re-runs a still-running query.**
  - Test: `AdversarialSvcHeaderSpec` "DEFECT SVC-P10-D4 ...".
  - Repro: POST with Idempotency-Key K and `timeoutMs` 200 gets 504. The same request again gets a second 504, and the observed "engine runs started" count is 2.
  - The QueryService doc says queries are not idempotent downstream and that "a client retries safely with an Idempotency-Key". In fact the 504 abandons the key while the first attempt is still running (it cannot be interrupted), so the retry starts a second workflow: duplicate model calls and audit writes.

**Observations, not failing tests:**
- The JDK server answers `//v1/query`, `/v1/jobs/%`, `/v1/jobs/%zz`, NUL in a header, and bare CR in headers with its own untyped HTML 400 (for example "Bad request URI" or "Invalid character in request header"). These responses have no `X-Request-Id` or `X-Trace-Id`. They never leak anything and are never a 5xx, but they are not typed JSON errors. service-engineer may decide whether this matters.
- `Authorization: Bearer<TAB><token>` is accepted. Harmless (it is the correct token), but RFC 7235 allows only SP there.
- A similar race likely exists when `maxStoredQueries` is small: a sync waiter can find its record evicted and return 500. I could not make it deterministic, so there is no test.

8. **ROUTED OUT / BLOCKED-ON:**
- The D1 to D4 fixes go to service-engineer through the orchestrator. Possible directions for D1 and D2 are closing the connection after a 413 or shed (or tuning the JDK drain and read timeouts) and a read deadline in `Application`; the owner decides.
- Nothing was blocked.

9. **RISKS AND FOLLOW-UPS:**
- D1 and D2 together mean one client with a few stalled connections can make the container fail liveness and readiness. Treat them as deployment blockers for Phase 14.
- D4 is a semantics decision for the human and service-engineer: hold the key until the attempt settles, or store the 504.
- The full `sbt check` took 48 minutes on this machine, against about 14 minutes in Phase 9. Most of the time was in the Spark PipelineSpec, which a thread dump showed was actively computing, not hung. The new svcadv suites take about 60 s together.
- Each `pendingUntilFixed` wrapper must be removed by test-engineer when its defect is fixed; ScalaTest will fail the test to signal this.
- I committed nothing and touched nothing outside `tests/**`. `.claude/` and the build files are unchanged.

---

## 2. Step 4: regression tests for D1, D3, D4; D2 pending

test-engineer, delivered 2026-11-24T02:52:19.523Z (UTC). Transcribed: extracted mechanically from the agent's SubagentHandback call in the Phase 10 session transcript, and reproduced exactly between the rules below. Not byte-verified against an agent-written original; the agent wrote no file. SHA-256 of the body (UTF-8, between the rules, excluding the newline after each rule): `15a51df25bbad2f96496af11e118dc347be24406d8f13afd4dfa1f4dec604381`.

---
1. **STATUS:** COMPLETE

2. **REQUEST:** Phase 10 step 4: turn the fixed defects SVC-P10-D1, D3 and D4 into regression tests, mark D2 as an accepted residual, and check the svcadv suites against service-engineer's new contracts. Work only in `tests/src/test/scala/svcadv`.

3. **FILES CHANGED** (all inside `tests/**`):
- `C:\Users\kalvi\scholarchain\tests\src\test\scala\svcadv\AdversarialSvcBodySpec.scala`
  - The D1 test is now a regular test: "regression SVC-P10-D1: after a 413 the server closes the connection without waiting for the body".
  - The `pendingUntilFixed` wrapper is removed.
  - It asserts: one 413, `Connection: close`, the connection closed (not timed out), and `/healthz` still 200.
- `C:\Users\kalvi\scholarchain\tests\src\test\scala\svcadv\AdversarialSvcLoadSpec.scala`
  - **D1:** "regression SVC-P10-D1: partial bodies past the admission limit leave /healthz answerable". `requestThreads + 2` stalled uploads; `/healthz` and `/readyz` both answer 200. The wrapper is removed.
  - **D2:** renamed "SVC-P10-D2 accepted residual (human decision): partial request lines and headers starve /healthz". It stays `pendingUntilFixed`. Its comment says the human accepted it as a residual because it cannot be fixed per server in com.sun.net.httpserver.
  - **D3:** the old test is replaced by two.
    - "regression SVC-P10-D3: stores smaller than the in-flight jobs are refused":
      - settings errors name `maxStored*` for `maxStoredJobs` or `maxStoredQueries` below `jobThreads + jobQueueCapacity`, and also for the default pool sizes with 1 slot short
      - `ServiceSettings.fromEnv(toEnv(bad))` is a `Left`
      - the smallest valid store size, 2 with 1 thread and a queue of 1, is accepted
    - "regression SVC-P10-D3: with the smallest valid job store a sync waiter never gets 500" (maxStoredJobs = maxStoredQueries = 2):
      - a gated sync job is running and an async job is queued, so the store is full of unfinished jobs
      - a third submission is shed with 503 `overloaded` and Retry-After
      - after release, the sync waiter gets 200 with 1 presented claim
      - the queued job succeeds and its result is 200
      - once both have finished, a new query is 200
- `C:\Users\kalvi\scholarchain\tests\src\test\scala\svcadv\AdversarialSvcHeaderSpec.scala`
  - The D4 test is now "regression SVC-P10-D4: a key is held until its attempt settles, then replays the final 504".
  - The first attempt gives 504 `upstream_timeout`.
  - While it is still running, a retry gives 409 `idempotency_key_in_progress` with Retry-After, and the engine has started only once.
  - After the gate is released, the retry is polled (bounded) and gets 504 `upstream_timeout`, `Idempotent-Replayed: true`, with the same jobId and queryId as the first. A further retry replays it again.
  - The engine started once and completed once in total. A different body with the same key still gives `idempotency_key_conflict`.
- I ran `tests/Test/scalafmt`, which reformatted 1 of the 3 edited files.

**Contradiction check** against service-engineer's changes in `modules/services/src/main/scala` (read only, nothing edited there):
- **Keyed failures now replay.** The only svcadv test about not consuming a key uses an invalid body, which is refused before the key is reserved, so it still holds. The concurrent sync and async key tests are consistent with the new contract.
- **`[omitted]` in notes.** No svcadv test asserts note text.
- **Whitespace in Bearer credentials is refused.** svcadv already expected every whitespace variant to be refused. The earlier tab case was removed in step 3.
- **New settings validation.** Every svcadv settings object satisfies it:
  - the store sizes are 1000, at least 3+64 (default and `small` settings) and at least 2+8 (the services module's own test harness)
  - the idempotency TTL default is 24 h, above every timeout
  - `maxConnections` defaults to 512
- **Connection: close on abort.** It does not affect the smuggling or lying-Content-Length tests: those bodies are read in full. The chunked request over the limit expects a single 413, which is what happens.

4. **COMMANDS RUN:**
- read-only `grep` and `sed` over `modules/services/src/main/scala/*.scala`: exit 0
- `sbt -batch "tests/Test/scalafmt" "tests/testOnly scholarchain.adversarial.svcadv.*"`: exit 0
- `bash .claude/hooks/verify-tests-ran.sh run` (background, full `sbt check`): exit 0, 1523 s

5. **TESTS:**
- **svcadv only:** 51 passed, 1 pending (D2 accepted residual), 0 failed. Per suite:

| Suite | Tests | Pending |
|---|---|---|
| Body | 15 | 0 |
| Load | 9 | 1 |
| Header | 12 | 0 |
| Routing | 7 | 0 |
| Injection | 4 | 0 |
| Gate | 5 | 0 |

- **Full `sbt check`: PASS.**
  - Per module, 0 failed in each: 374, 64, 73, 400, 65, 128, 179, 57, services 104.
  - `tests`: 427 succeeded, 7 ignored, 2 pending. The 7 ignored and 1 pending are from earlier phases; the other pending is the D2 residual.

Last lines of the check:
```
[info] markTestRun: formatting, compilation and all tests passed.
[success] Total time: 1523 s (0:25:23.0), completed Nov 23, 2026, 8:51:47 PM
verify-tests-ran: recorded a successful 'sbt check' run in .claude/.last-test-run
exit=0
```

6. **PROVENANCE:**
- **Fakes only.** The real services `Application` on 127.0.0.1 port 0, with FAKE `StubEngine` and FAKE `NodeGraph` from `SvcAdv.scala`. No AWS, no model, no network beyond loopback.
- **Logs:** the svcadv run log is `...\scratchpad\run5.log` and the full check log is `...\scratchpad\check2.log`, both in the session scratchpad `C:\Users\kalvi\AppData\Local\Temp\claude\34076d5e59219357\e4ef9945-9647-479d-abd3-2cf005af0689\scratchpad\`.

7. **DEFECTS FOUND:** none new. D1, D3 and D4 are verified fixed by the regression tests above. D2 remains pending as an accepted residual.

8. **ROUTED OUT / BLOCKED-ON:** none.

9. **RISKS AND FOLLOW-UPS:**
- D2's `pendingUntilFixed` will fail if the server is ever changed in a way that removes the residual. Remove the wrapper at that point.
- The D3 and D4 regression tests poll with bounded waits (5 s) on a latch-gated stub. Their outcomes do not depend on timing, only on those waits not being exceeded.

---

## 3. Step 5: round-3 test-quality gaps (MINOR-R3-2)

test-engineer, delivered 2026-11-24T03:48:52.330Z (UTC). Transcribed: extracted mechanically from the agent's SubagentHandback call in the Phase 10 session transcript, and reproduced exactly between the rules below. Not byte-verified against an agent-written original; the agent wrote no file. SHA-256 of the body (UTF-8, between the rules, excluding the newline after each rule): `1d9ab7759ffefc8d11dbbe22e691acdda82ee985cf2a361ffde1806957c4d1e2`.

---
1. **STATUS:** COMPLETE

2. **REQUEST:** Phase 10 step 5: fix the code-reviewer round 3 test-quality gaps (MINOR-R3-2, items a to e) in `tests/src/test/scala/svcadv`.

3. **FILES CHANGED** (all inside `tests/**`):
- `C:\Users\kalvi\scholarchain\tests\src\test\scala\svcadv\SvcAdv.scala`
  - New helper `waitUntil(maxMs)(cond)`, a bounded poll.
- `C:\Users\kalvi\scholarchain\tests\src\test\scala\svcadv\AdversarialSvcLoadSpec.scala`
  - **(a)** Both partial-body probes now wait for the stalled uploads to hold the workers before probing.
    - Each asserts `waitUntil(3000)(a.server.inFlight == small.admissionPermits)` first. `Application.server.inFlight` is public, so this follows the Repair2Spec pattern.
    - After `/healthz` and `/readyz` answer 200, each asserts `inFlight` is still `admissionPermits`, so the probes were answered while the uploads still held their workers.
    - This applies to the admission-limit test and to the `requestThreads + 2` regression test (SVC-P10-D1).
  - **(d)** The JVM-wide thread-count assertion is removed and replaced by an `info` line. The ThreadGroup assertions (peak within bound, 0 threads left after stop) are unchanged.
- `C:\Users\kalvi\scholarchain\tests\src\test\scala\svcadv\AdversarialSvcHeaderSpec.scala`
  - **(b)** The X-Request-Id (:80), traceparent (:113) and Idempotency-Key (:353) loops now assert exactly one response per case before the per-response checks.
  - The huge-header test now lists its 2 silent-close cases explicitly. Both were observed as `responses=[] closed=true timedOut=false`:
    - 500 headers: over `sun.net.httpserver.maxReqHeaders`, default 200
    - one 500 KB header: over `sun.net.httpserver.maxReqHeaderSize`
  - For those 2 cases the test asserts no response, a closed connection and no timeout. They are the only cases in svcadv allowed to close without answering.
- `C:\Users\kalvi\scholarchain\tests\src\test\scala\svcadv\AdversarialSvcRoutingSpec.scala`
  - **(b)** The raw-bytes request-target loop (:182) now asserts exactly one response per case.
  - **(e)** New test "keep-alive: typed errors keep the connection; a refused unread body closes it cleanly". It covers ground that the Repair3Spec keep-alive tests (a successful POST then GET, two pipelined GETs) do not:
    - 400, 404 and 401 responses to GETs, then `/healthz`, all on one keep-alive connection: statuses exactly `[400, 404, 401, 200]`, then closed cleanly
    - an unauthenticated POST with a small body and a GET pipelined behind it: exactly `[401]` with `Connection: close`. The connection closes cleanly, the pipelined request is never processed on that connection, a new connection answers `/healthz` 200, and the engine is never called
- `C:\Users\kalvi\scholarchain\tests\src\test\scala\svcadv\AdversarialSvcBodySpec.scala`
  - **(c)** The duplicate-keys test now really sends escaped keys. A backslash is built from code point 92, so the source contains no escape processing.
  - Three cases:
    - `"question"` plus `"\u0071uestion"`
    - `"mode"` plus `"\u006dode"`
    - nested `"timeoutMs"` plus `"\u0074imeoutMs"`
  - All three expect 400 `invalid_json`. An added assertion checks that 3 of the cases really carry a backslash-u on the wire.
  - Background: the earlier version had the escape decoded into a plain `q` by my file-writing tool, so the title overstated what it tested.

4. **COMMANDS RUN:**
- read-only `sed` and `grep` over `modules/services/src/test/scala/Repair2Spec.scala`, `Repair3Spec.scala` and `modules/services/src/main/scala`: exit 0
- `sbt -batch "tests/Test/scalafmt" "tests/testOnly scholarchain.adversarial.svcadv.*"`: run 1 exit 1 (the 500-header case closed silently), run 2 exit 1 (the 500 KB header case closed silently), run 3 exit 0
- `sbt -batch "tests/testOnly ...AdversarialSvcLoadSpec ...AdversarialSvcHeaderSpec ...AdversarialSvcRoutingSpec"` (a stability rerun of the changed suites): exit 0, 28 passed, 1 pending
- `bash .claude/hooks/verify-tests-ran.sh run` (background, full `sbt check`): exit 0, 969 s

5. **TESTS:**
- **svcadv:** 52 passed, 1 pending (SVC-P10-D2, the accepted residual), 0 failed. Per suite:

| Suite | Tests | Pending |
|---|---|---|
| Body | 15 | 0 |
| Load | 9 | 1 |
| Header | 12 | 0 |
| Routing | 8 | 0 |
| Injection | 4 | 0 |
| Gate | 5 | 0 |

- **Full `sbt check`: PASS.**
  - Per module, 0 failed in each: 64, 374, 400, 128, 65, 73, 179, services 111, 57.
  - `tests`: 428 succeeded, 7 ignored, 2 pending (1 from an earlier phase, plus D2).

Last lines of the check:
```
[info] markTestRun: formatting, compilation and all tests passed.
[success] Total time: 969 s (0:16:09.0), completed Nov 23, 2026, 9:48:19 PM
verify-tests-ran: recorded a successful 'sbt check' run in .claude/.last-test-run
exit=0
```

6. **PROVENANCE:**
- **Fakes only.** The real services `Application` on 127.0.0.1 port 0, with FAKE `StubEngine` and `NodeGraph`. No AWS, no model, no network beyond loopback.
- **Logs:** the svcadv run logs are `run6.log` to `run9.log` and the full check log is `check3.log`, all in `C:\Users\kalvi\AppData\Local\Temp\claude\34076d5e59219357\e4ef9945-9647-479d-abd3-2cf005af0689\scratchpad\`.

7. **DEFECTS FOUND:** none new. The 2 silent closes in the huge-header test come from the JDK server's own limits, before any services handler runs. They close promptly and are recorded as allowed cases, not as defects.

8. **ROUTED OUT / BLOCKED-ON:** none.

9. **RISKS AND FOLLOW-UPS:**
- The (a) waits depend on `Application.server.inFlight` staying public. If service-engineer narrows it, these tests need the `scholarchain_http_admitted_in_flight` gauge from `/metrics` instead.
- The D2 accepted-residual test is still `pendingUntilFixed`, and it still probes right after `hold()` returns. That is harmless while it fails as intended. If the residual is ever fixed, add the same in-flight wait before removing the wrapper.

---

## 4. Keep-alive test fix, 20 runs and full check

test-engineer, delivered 2026-11-24T06:49:01.865Z (UTC). Transcribed: extracted mechanically from the agent's SubagentHandback call in the Phase 10 session transcript, and reproduced exactly between the rules below. Not byte-verified against an agent-written original; the agent wrote no file. SHA-256 of the body (UTF-8, between the rules, excluding the newline after each rule): `ae1aade8cb051b3e7978244cf30d6fdec3a49d48a7b8c5990cdcbab6f8e51db1`.

---
1. **STATUS:** COMPLETE. Both the 20-run loop and the full `sbt check` passed. The new main assertion (clean FIN) passed every time, and the pipelined check never saw a reset.

2. **REQUEST:** Rework the test `keep-alive: typed errors keep the connection; a refused unread body closes it cleanly` in `AdversarialSvcRoutingSpec.scala` to cover the five points from code-reviewer's REQUEST_CHANGES.

3. **FILES CHANGED:** one file, modified:
   - `C:\Users\kalvi\scholarchain\tests\src\test\scala\svcadv\AdversarialSvcRoutingSpec.scala`

   I changed only this test, and added two private helpers at the end of the class: an `enum SocketEnd` (Fin, Reset, Timeout) and `readToEnd`. Formatting went through sbt with `tests/Test/scalafmt`, and that touched no other file. I did not change `SvcAdv.scala`, `modules/**`, build files, `.claude/` or `.last-test-run`, and I did not commit.

4. **COMMANDS RUN:**
   - `cp` of the original spec to `<scratchpad>\AdversarialSvcRoutingSpec.orig.scala`, for the diff: exit 0.
   - `sbt -batch "tests/Test/scalafmt"` followed by 20 × `"tests/testOnly scholarchain.adversarial.svcadv.AdversarialSvcRoutingSpec"`, all in one sbt invocation: exit 0, 162 s. The spec's package is `scholarchain.adversarial.svcadv`, not `svcadv`, so I used the fully qualified name.
   - `bash .claude/hooks/verify-tests-ran.sh run`, run in the background: exit 0, 2660 s wall time. sbt reported `Total time: 2599 s (0:43:19.0)`.
   - Read-only commands: `git status`, `find`, `diff -u`, `grep`, `tail`, and wait loops that polled for the status file.

5. **TESTS:**
   - **20 runs:** log at `C:\Users\kalvi\AppData\Local\Temp\claude\34076d5e59219357\e4ef9945-9647-479d-abd3-2cf005af0689\scratchpad\keepalive-20.log`. Every run reported `Tests: succeeded 8, failed 0, canceled 0, ignored 0, pending 0`, so 20 of 20 runs passed with no failures. The info lines were identical in all 20 runs:
     - `drained 401: end=Fin bytes=520` (20 times)
     - `pipelined behind 401: end=Fin statuses=List(401)` (20 times)
     - There were no intermittent failures. The reset-tolerant branch was never exercised on this Windows machine, because the pipelined case ended in a FIN every time.
   - **Full check:** PASS. Log at `C:\Users\kalvi\AppData\Local\Temp\claude\34076d5e59219357\e4ef9945-9647-479d-abd3-2cf005af0689\scratchpad\check4.log`.
     - Per-run totals in log order (the log doesn't label the module): 64, 374, 400, 128, 65, 179, 73, 111, 428 (7 ignored, 2 pending) and 57. All have 0 failed and 0 aborted.
     - The target test is at log line 5372 and passed with the same two info lines.
     - Last lines:
       ```
       [info] All tests passed.
       [info] markTestRun: formatting, compilation and all tests passed.
       [success] Total time: 2599 s (0:43:19.0), completed Nov 24, 2026, 12:47:32 AM
       verify-tests-ran: recorded a successful 'sbt check' run in .claude/.last-test-run
       ```

6. **PROVENANCE:**
   - Fixtures are the `SvcAdv` FAKES: `StubEngine` and `NodeGraph`. The server is the real services `Application` on 127.0.0.1 with an ephemeral port.
   - The request body is `q("Who is Alice Archer?")`, well under 64 KiB, and the test asserts that size.
   - The counters behave as described in `Resilience.scala:116-127`: there is one `Metrics` per `Application`, and its counters are cumulative `LongAdder`s. So the test asserts deltas across the one exchange.
   - In `Http.scala:374`, the drained counter is incremented before the response is written. In `Http.scala:479`, the aborted counter is incremented before the abort closes the connection. Both counters are therefore settled by the time the client sees the connection end.
   - The route label `GET /healthz` comes from `Http.scala:62` (`name = s"$method $pattern"`). The test confirms the label is live: one fresh-connection GET must raise the counter by 1.

7. **DEFECTS FOUND:** none.

8. **ROUTED OUT / BLOCKED-ON:** none.

9. **RISKS AND FOLLOW-UPS:**
   - **Reset branch unverified.** The reset-tolerant branch of the pipelined check (`pEnd` is a Reset, and zero or one response is accepted) has never run. On this machine the pipelined connection always ended in a FIN, and I could not force a reset deterministically from test code.
   - **Other platforms unverified.** I have not observed FIN-versus-RST behaviour on Linux or on JDKs other than the one in use. The main assertion requires a FIN, which depends on the JDK `ServerImpl` `Connection: close` handling. The test's NOTE comment says so.
   - **Same issue left in the first part.** The first part of the test, the typed-error keep-alive sequence, still uses `Raw.exchange`, and its `r.closed` treats a reset as a close. That was out of scope for this request, and I left it unchanged.

**What changed in the test** (full unified diff: `C:\Users\kalvi\AppData\Local\Temp\claude\34076d5e59219357\e4ef9945-9647-479d-abd3-2cf005af0689\scratchpad\keepalive.diff`):

1. **Counters.** The test records the drained and aborted unread-body counters before the main POST and asserts deltas afterwards. The drained counter rises by exactly 1, and the aborted counter by 0.
2. **No truncated 401.** It asserts status 401, `Connection: close`, a JSON content type, and exactly one `Content-Length` header. The raw bytes after `\r\n\r\n` must have exactly that length, with nothing after them. It also asserts that the JSON `error.code` is `unauthorized` and that nothing leaked.
3. **Clean close versus reset.** The test's own `readToEnd` loop reads the socket. A read returning -1 is a FIN, a `SocketTimeoutException` is a timeout, and any other `IOException` is a reset. The main path sends only the POST and its small body, and asserts `mainEnd == SocketEnd.Fin`.
4. **Pipelined case.** It runs on its own connection: the POST and its body, then a `GET /healthz` behind them. It accepts either a FIN or a reset, but not a timeout. It asserts that at most one response comes back and that it is a 401, that there is no second `HTTP/1.1 ` status line, and that the `GET /healthz` requests counter did not move.
5. **Comments and the old check.**
   - Added a NOTE that the test relies on the JDK `com.sun.net.httpserver` (`sun.net.httpserver.ServerImpl`) keep-alive and `Connection: close` handling, as well as on service code.
   - Kept `eng.started.get == 0`, with a comment saying it proves only that neither unauthenticated POST reached the query engine, and nothing about the pipelined GET.

The helper that the main assertion depends on:
```scala
private def readToEnd(port: Int, bytes: Array[Byte], timeoutMs: Int): (Array[Byte], SocketEnd) =
  ...
        catch
          case _: java.net.SocketTimeoutException => SocketEnd.Timeout
          case e: java.io.IOException             =>
            SocketEnd.Reset(s"${e.getClass.getSimpleName}: ${e.getMessage}")
```
---
