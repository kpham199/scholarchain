# Phase 10 code-reviewer round 3 (REQUEST_CHANGES)

code-reviewer, delivered 2026-11-24T02:26:45.981Z (UTC). Transcribed: extracted mechanically from the agent's SubagentHandback call in the Phase 10 session transcript, and reproduced exactly between the rules below. Not byte-verified against an agent-written original; the agent wrote no file. SHA-256 of the body (UTF-8, between the rules, excluding the newline after each rule): `c218725b85c6688d5b7c07386bba980c275c1fcf1f9410ea0361ae08f8c591c9`.

---
1. **STATUS:** COMPLETE

2. **REQUEST:** Phase 10 review, round 3. I reread all 9 main and 8 test files under `modules/services/src/**` in full, including the new `Repair2Spec.scala`; all 7 files under `tests/src/test/scala/svcadv/**` (`SvcAdv.scala` and the six `AdversarialSvc*Spec` files); `build.sbt` lines 88-127; and the base image pin in `project/Dependencies.scala:26` (`eclipse-temurin:17.0.21_9-jre`).

3. **VERDICT:** CHANGES-REQUIRED. This is a recommendation; the human decides.

All round-2 findings and D3, D4, NIT-R2-1 to R2-4 are fixed correctly, each with a test that fails without the fix. D2 is properly recorded as an accepted residual. One MAJOR remains: the new D1 abort trades one problem for another, and it is worst in exactly the deployment the human just required (behind an ALB). Either fix it or have the human explicitly accept the trade-off. The test-quality items are MINOR.

4. **FINDINGS**

**MAJOR-R3-1: closing the connection without draining the body can reset it, so the client may never see its 401, 413, 415 or 503. Behind the required ALB this likely shows up as a 502. (UNVERIFIED)**
- **Where:** `modules/services/src/main/scala/Http.scala:372-391` (and `AbortConnection`, `:195-202`).
- **Evidence:** for any request that declares a body the server did not read to its end, `handle` flushes the response, skips `ex.close()`, and throws `AbortConnection`. In JDK 17, `ServerImpl.Exchange.run` catches that exception and calls `closeConnection` with request bytes still unread in the kernel receive buffer. Closing a TCP socket with unread received data sends a reset (RST), not a normal close (FIN).
  - On Windows clients (this repo's development and `sbt check` platform), and in many client stacks, a reset discards response bytes that arrived but were not yet read. The caller then gets "connection reset" instead of the status code.
  - An AWS ALB that gets a reset from its target usually returns 502 to the client. Human decision (a) now requires a buffering ALB in front of the service.
- **Which requests are hit:** every unauthenticated POST with a body, every oversized body, every request shed while it carries a body, and every 415 with a body. Small bodies that the JDK has already pulled into its own buffer close normally, so the effect depends on body size and timing.
- **Why it matters:**
  - The work order asks for "clear 4xx errors". Unauthenticated POSTs and oversized bodies are common real cases.
  - Gate tests become timing-dependent:
    - `QueryApiSpec` 413 test: about 3 KB of a 4 KB chunked body is unread;
    - `AdversarialSvcBodySpec:334`: about 3 KB chunked body, read through `Raw.send(...).only`;
    - `Repair2Spec:74` and `AdversarialSvcBodySpec:268`: only a few bytes unread, so lower risk.
  - D1's threat (a stalled body pinning a worker) is the very thing the required buffering ALB absorbs.
- **Options:**
  1. Abort only when the declared or remaining body is larger than a small threshold (for example `sun.net.httpserver.drainAmount`, default 64 KB), and close normally otherwise.
  2. Do a short drain with a deadline, using a watchdog that closes the exchange after N ms.
  3. The human explicitly accepts reset-instead-of-4xx as a residual next to D2.
- **Owner:** service-engineer for the fix; the human for the trade-off decision.

**MINOR-R3-1: aborted exchanges probably leak the JDK's in-flight exchange count, which slows shutdown. (UNVERIFIED)**
- **Where:** `Http.scala:389-391` and `:407-410`.
- **Evidence:** `write` flushes the response body but never closes it, so the JDK never records that the response finished. In the JDK 17 source as I recall it, finishing a response is what decrements the server's in-flight exchange count. If so, each abort leaves the count one too high. `HttpServer.stop(delay)` returns early only when the count reaches 0, so after any abort the shutdown hook's `app.stop(5)` always waits the full 5 s. Tests use `stop(0)` and cannot see this.
- **Fix:** close the response body stream before throwing (the connection is still closed by the exception), or confirm against the JDK 17.0.21 source.
- **Owner:** service-engineer.

**MINOR-R3-2: test-quality gaps in `tests/src/test/scala/svcadv/**`.**
- (a) **Probes never checked while the slow requests actually hold workers.** `AdversarialSvcLoadSpec:43-56` and `:58-73` probe `/healthz` right after `hold()` returns. They never wait for the partial requests to occupy workers, so if `/healthz` is dispatched first, both tests pass without testing anything. Add `waitUntil(a.server.inFlight == small.admissionPermits)` before probing, as `Repair2Spec:98` does.
- (b) **Loops that pass when no response comes back.** `AdversarialSvcHeaderSpec:80`, `:113` and `:353`, and `AdversarialSvcRoutingSpec:182`, assert only inside `r.responses.foreach`. A server that closes without answering passes them. Assert `responses.nonEmpty`, or state which cases are allowed to close silently.
- (c) **A test title claims coverage it lacks.** `AdversarialSvcBodySpec:141-147` is titled "including escaped spellings" and has a comment about a unicode escape, but the body is a plain duplicate `"question"`. No test sends `{"question":"a","question":"b"}`. The scanner handles it (`ujson.read(lit)`), but no test proves it.
- (d) **A JVM-wide thread-count check can fail intermittently.** `AdversarialSvcLoadSpec:188-192` asserts `mx.getThreadCount <= before + 2` across the whole forked JVM, which other suites' daemon threads affect. The check by thread group at `:183-187` is the real one; drop or loosen the JVM-wide assertion.
- (e) **No keep-alive regression test.** Nothing checks that a fully read POST followed by a GET on the same connection returns two responses, or that two pipelined GETs do. That matters after the D1 change. `Repair2Spec:113` uses HttpClient and only counts aborts.
- (f) **Coverage against the work order is otherwise good:** malformed, oversized, deeply nested and non-UTF-8 JSON; wrong, lower-case and unknown methods; unknown paths; traversal, encoding and look-alike IDs; header abuse (CR, folding, duplicates, huge values, every auth variant, Content-Type, Idempotency-Key); injection with the real runtime; slow, saturated and concurrent requests; leaked threads. All waits are bounded, every server is stopped in `finally`, and the log-capture test asserts it captured something, so it is not empty.
- **Owner:** test-engineer.

**NITs:**
- **D4 replays failures for 24 h.** `QueryService.scala:441-446` stores any outcome of an attempt that reached the engine, including a 502 `downstream_failure`, and replays it for the key's TTL. This matches decision (b) as written, but a transient 502 now uses up the key. Confirm the human meant this for all failures, not only the sync 504. An engine call that never returns holds its key in progress until the TTL. Owner: human to confirm.
- **Leftover background pools.** `Repair1Spec:21` and `Repair2Spec:19` create cached `bg` pools that are never shut down. They are daemon threads, so harmless. Owner: service-engineer.

5. **CLOSURE TABLE**

| Item | Status | Verified | Would the test fail without the fix? |
|---|---|---|---|
| R2-1 graph permit lost at timeout | CLOSED | `read` settles any throwable as a failure and rethrows. It sets `inFlight` then rechecks `abandoned`, while the waiter sets `abandoned` then reads `inFlight` before cancelling. Both use volatile fields, so one side always sees the other and the permit is either failed or released, never stranded. | Yes. `Repair2Spec:220` uses a reader that ignores interrupts, which the round-1 code fails. `:235` runs the half-open timeout 50 times and asserts `trialOutstanding` clears. |
| R2-2 planner strings in notes | CLOSED | `plannerStrings` covers names, institution, topic and venue (longest first). Notes rewrite them or replace them with "[omitted]". | Yes (`Repair2Spec:261`, the institution evidence note) |
| R2-3 admission permit leak | CLOSED | A single try/finally covers the whole `handle` | Yes (`Repair2Spec:323`, a LinkageError in a handler) |
| MINOR-R2-1 / R2-2 (slow clients, connection flood) | CLOSED as accepted residual (decision a) | Docstrings corrected; `jdk.httpserver.maxConnections` set from the new `maxConnections` setting (UNVERIFIED on the image); new `scholarchain_http_admitted_in_flight` gauge; ALB routed to infra-engineer | n/a. D2 is recorded with `pendingUntilFixed` (`AdversarialSvcLoadSpec:83`). |
| NIT-R2-1 TTL vs timeouts | CLOSED | `ServiceSettings.scala:122` | Yes (`Repair2Spec:341`) |
| NIT-R2-2 queued vs started | CLOSED | `timedOut` now decides on the state it replaced. The Queued→Running step is atomic in `transition`, and the racy `started` flag is gone. | No direct test (the reason given is accepted); verified by reading |
| NIT-R2-3 decomposed marks | CLOSED | The tokenizer now includes `\p{M}` | Yes (`Repair2Spec:354`) |
| NIT-R2-4 drain thread | CLOSED | Removed; a rejection after shutdown is now only counted | n/a |
| D1 stalled or oversized body pins the worker | **FIXED, but introduces MAJOR-R3-1** | Abort without drain via `AbortConnection` | Yes (`Repair2Spec:74`, `:91`; `AdversarialSvcBodySpec:268`; `AdversarialSvcLoadSpec:58`) |
| D2 slow request line or headers | ACCEPTED residual | Kept pending | Pending, by design |
| D3 stores evicting in-flight records | CLOSED | `JobStore.put` returns false rather than evict an unfinished job, and a full store gives 503 `overloaded`. A sync waiter reads its answer or failure from its `Attempt`, never from the bounded stores. Settings require both store sizes ≥ `jobThreads + jobQueueCapacity`. | Yes (`Repair2Spec:122-162`; `AdversarialSvcLoadSpec:249`, `:264`) |
| D4 key after a sync 504 | CLOSED (decision b) | A key is freed only if its engine call never ran (`whenFinished(ran = false)`: never started, shed, or timed out while queued); otherwise it is held until the attempt settles, then the final outcome is stored. An async 202 is stored at once. | Yes (`Repair2Spec:165`, `:200`; `AdversarialSvcHeaderSpec:450`) |

**build.sbt:** lines 107-119 show only `services` added to `tests.dependsOn`, plus the comment. The services module block is unchanged. This matches the approved change (exact diff UNVERIFIED; see 6).

**pendingUntilFixed:** reread at the end of the review. The only remaining wrapper is D2 (`AdversarialSvcLoadSpec:83`). The D1, D3 and D4 regression tests are unwrapped.

6. **UNVERIFIED**
- **Definition of done:** run `bash .claude/hooks/verify-tests-ran.sh run`, which runs `sbt check`. No passing round-3 run is filed.
- **build.sbt:** run `git diff -- build.sbt`.
- **MAJOR-R3-1:** add a test that POSTs a 200 KB body without credentials and a 200 KB body with credentials, through `Raw.exchange`, 50 times each, asserting a 401 and a 413 are parsed every time. Run it on Windows and on Linux with `sbt "tests/testOnly scholarchain.adversarial.svcadv.AdversarialSvcBodySpec"`. Behind an ALB in `dev`, this needs deploy-engineer with human approval.
- **MINOR-R3-1:** after one aborted request, time `app.stop(5)`, or read the JDK 17.0.21 `ServerImpl` source to see where the in-flight exchange count is decremented.
- **`jdk.httpserver.maxConnections`:** whether `eclipse-temurin:17.0.21_9-jre` reads that property name.

7. **OWNERSHIP AUDIT**

| Path | Writer | Owner | Status |
|---|---|---|---|
| `modules/services/src/main/scala/*` | service-engineer | service-engineer | OK |
| `modules/services/src/test/scala/*` (including `Repair2Spec.scala`) | service-engineer | service-engineer | OK |
| `tests/src/test/scala/svcadv/**` | test-engineer | test-engineer | OK |
| `build.sbt` | build-engineer, human-approved | build-engineer | OK (approved deviation) |
| `docs/agent-runs/phase-10/**` | orchestrator | documentation-engineer (section 3 reading, pending ratification) | Drift noted in earlier rounds; record it in the deviations file |

Module boundaries are unchanged. `tests` depending on services and on rag's adversarial fixtures (`ragadv.CollabAdv`, which sits in `tests/` itself) is allowed. No new library, no secrets (all tokens are labelled dummies), no IAM or infrastructure changes.

8. **ROUTED OUT / BLOCKED-ON**
- **MAJOR-R3-1 trade-off:** to the human (accept, or ask for one of the fixes), then service-engineer.
- **Buffering ALB with connection limits:** to infra-engineer, already routed under decision (a). Its 502-on-reset behaviour should be considered together with MAJOR-R3-1.
- **MINOR-R3-2:** to test-engineer.
- **D4 failure-replay scope (NIT):** to the human to confirm.

REQUEST_CHANGES
---
