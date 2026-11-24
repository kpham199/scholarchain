# Phase 10 code-reviewer round 2 (REQUEST_CHANGES)

code-reviewer, delivered 2026-11-24T00:24:16.343Z (UTC). Transcribed: extracted mechanically from the agent's SubagentHandback call in the Phase 10 session transcript, and reproduced exactly between the rules below. Not byte-verified against an agent-written original; the agent wrote no file. SHA-256 of the body (UTF-8, between the rules, excluding the newline after each rule): `ff0a3c4b0fd36d967914ff772f180bc2e62d7b6dbee8bbddf7773871dde74cf6`.

---
1. **STATUS:** COMPLETE

2. **REQUEST:** Phase 10 review, round 2. I reread all 9 main files and all 7 test files under `modules/services/src/` in full, including the new `Repair1Spec.scala` and `QuestionSpans` in `QueryViews.scala`. I also checked `build.sbt` lines 88-127, and for the institution note the rag sources `Agents.scala:612`, `Planner.scala` and `Resolver.scala`. I ignored `tests/**` as instructed.

3. **VERDICT:** CHANGES-REQUIRED. This is a recommendation; the human decides.

The repair is good work. The query-side breaker accounting (`Attempt.settle` plus permit generations), the time-based `effectiveState`, the sync-wait cap, the idempotency store, settings coverage, the row limit via `GraphStore.of`, and the duplicate-key scanner are all correct. Most new tests would really fail without their fix.

Two issues remain at MAJOR:
- The graph path can permanently lose its half-open trial permit through a race.
- The human's MINOR-7 decision is not fully applied: a model-written institution string still reaches the evidence API.

4. **FINDINGS**

**MAJOR-R2-1: a graph read interrupted at its timeout can lose its breaker permit, and if that permit was the half-open trial, the graph breaker refuses every call from then on.**
- **Where:** `GraphService.scala:166-169` (read) and `:210-214` (`bounded`).
- **Evidence:** in `read`, the `catch` matches only `NonFatal`, so an InterruptedException passes through. Its `finally` then clears `inFlight` with `compareAndSet(slot, null)` and nothing settles the slot. In `bounded`, the timeout handler runs `abandoned.set` → `ft.cancel(true)` → `ctx.inFlight.get()`.
- **The race:** `cancel(true)` interrupts the worker. If the worker reaches the `finally` before the waiter calls `inFlight.get()`, the waiter sees null. Neither side then settles the permit. The same loss happens if the timeout fires between `acquire()` (line 159) and `inFlight.set` (line 165).
- **Failure scenario:**
  1. The graph store throttles, so the breaker opens, and `openMs` later the half-open trial read starts.
  2. The read gets a retryable error, and the storage `Retry` is sleeping in its interruptible `Thread.sleep` backoff when the request timeout fires.
  3. The permit is lost, so `trialInFlight` stays true and `acquire()` returns None for good. Every graph call answers 503 `circuit_open` until a restart.
  4. `effectiveState` reports `half_open`, so `/readyz` says the service is **ready** and hides the outage.
- **Test gap:** `Repair1Spec:82-94` (graph late success) cannot show the round-1 bug. `FakeGraph` sleeps with an interruptible `Thread.sleep`, so the read dies on the interrupt and never returns late. The test passes on the round-1 code too. It also runs into this race: if the reader wins, `consecutiveFailures` is 0 and the test fails intermittently.
- **Fix:** in `read`, settle any outcome not already settled, including non-`NonFatal` throwables (settle as a failure, then rethrow). Re-check `abandoned` right after `acquire`, and `release` the permit if set. Read `inFlight` before calling `cancel`.
- **Tests needed:**
  - a graph reader that ignores interrupts (like `stubbornSleep`) for the late-success case;
  - a half-open trial read interrupted at its timeout, asserting the breaker reopens rather than sticking.
- **Owner:** service-engineer.

**MAJOR-R2-2: the human's MINOR-7 decision is only partly applied: the planner's institution string still reaches the evidence API as the model wrote it.**
- **Where:** `QueryViews.scala:407-413`. The source is `modules/rag/src/main/scala/Agents.scala:612`.
- **Evidence:** the `coauthors_at_institution` fact note embeds `plan.institution`: "...whose stored affiliation name contains '$institution'...". `QuestionSpans.note` replaces only identity and ambiguous names (`b.identities.map(_.name) ++ ambiguous.map(_.name)`), not the institution. So `GET /v1/evidence/{q}.G<n>` returns the model's spelling in `content.note`.
- **Why it matters:** the human decided that planner strings are re-derived from the question span, or omitted. The practical risk is low, because rag bounds the string to 120 characters and checks it against the question after normalisation, but the binding decision is not met.
- **Tests:** the existing MINOR-7 tests cover names and plan JSON only.
- **Fix:** pass `plan.institution` (and topic and venue, in case notes ever carry them) into `QuestionSpans.note`, or add a quoted-substring re-derivation for every planner string. Add an institution-filter evidence test with a model spelling such as `"NORTHWIND u"`.
- **Owner:** service-engineer.

**MINOR-R2-1: the probe reserve can be taken by slow clients before admission control ever runs.**
- **Where:** `Http.scala:198-208` and `:321-336`; `ServiceSettings.scala:34-37`.
- **Evidence:** the JDK runs request-line and header parsing on the pool worker before `handle()` starts. Admission (the semaphore) applies only after that. So `requestThreads` idle connections that each send a partial request line occupy every worker, the "reserved" probe workers included, without authenticating.
  - `/healthz` and `/readyz` then queue in the unbounded `LinkedBlockingQueue` until `maxReqTime` (30 s in `ServiceMain`, unset in tests).
  - The docstring's claim that `probeReserveThreads` "stay free" holds only for requests that were admitted.
- **Test:** `Repair1Spec:133-144` opens one partial socket, which a free worker absorbs. Two partial sockets with `small` settings would hang `/healthz`. The test also never saturates the pool the way that sent work onto the dispatcher in the old code, so it does not discriminate the MAJOR-3 change.
- **Ask:** the human accepts this as a stated residual, or infra-engineer confirms a buffering ALB in front. Either way, correct the docstring and settings comment.
- **Owner:** service-engineer (documentation); human or infra-engineer (acceptance or mitigation).

**MINOR-R2-2: there is no limit on queued connections.**
- **Where:** `Http.scala:255-263`.
- **Evidence:** this is the residual service-engineer stated. Every accepted connection becomes a queued `Exchange`. `requestQueueCapacity` is only the TCP backlog.
- **Suggestion:** set `sun.net.httpserver.maxConnections` in `ServiceMain` (UNVERIFIED that the deployed JDK supports it), or add a connection-count guard. Add a `scholarchain_http_queue_depth` alarm in the runbook.
- **Owner:** service-engineer; human for acceptance.

**MINOR-R2-3: the admission permit leaks on fatal errors.**
- **Where:** `Http.scala:307-379`.
- **Evidence:** `admitted = true` is set inside the first `try`, but `admission.release()` sits in the `finally` of the second `try`, which wraps only the response write. A non-`NonFatal` throwable from a handler (StackOverflowError, LinkageError, a stray InterruptedException) escapes `handle` before that `finally` runs. The permit leaks, and the exchange is never closed.
- **Failure scenario:** after `admissionPermits` such leaks, every non-probe request is shed with 503 for good. This is the same class of bug as round-1 M9, fixed in `execute` but not here.
- **Fix:** wrap the whole of `handle` in one try/finally.
- **Owner:** service-engineer.

**NIT-R2-1:** an in-progress idempotency record can still be dropped, because TTL expiry ignores whether the request is running (`Stores.scala:60-61`). `ServiceSettings.errors` allows `idempotencyTtlMs` (minimum 1000) to be lower than `syncQueryTimeoutMs` (up to 600000). Require the TTL to exceed both timeouts. Owner: service-engineer.

**NIT-R2-2:** `timedOut` can count a failure for a job that never reached the engine (`QueryService.scala:511`). This happens when `execute` has set `started=true` but has not yet moved the job to Running (lines 530-540). The effect is harmless (one extra failure count). Owner: service-engineer.

**NIT-R2-3:** `QuestionSpans.find` drops a name written with a decomposed combining mark (for example `José`). The tokenizer splits off the `\p{M}` mark, so the span never matches rag's NFKC form, and the name is omitted. This fails safe (nothing leaks), but the identity name disappears. Normalising `question` with NFKC before tokenizing would fix it. Repeated names, names that differ only in case (the first occurrence wins, and it is the user's own text), and overlapping spans are all handled safely. The span is always a substring of the user's question. Owner: service-engineer.

**NIT-R2-4:** the drain executor (`Http.scala:237-253`) is effectively unreachable. `stop()` calls `server.stop` before `pool.shutdown`, so the dispatcher has stopped before the pool can reject anything. It is harmless, but it is untested code. Owner: service-engineer.

**Duplicate-key scanner** (`QueryService.scala:185-215`): I found no bypass for text that ujson has accepted.
- String escapes are skipped correctly.
- Keys are decoded with `ujson.read`, so `"question"` and `"question"` collide as they should.
- Arrays, and strings inside values, are not mistaken for keys.
- A nested value's frame is popped before the parent's comma.

5. **CLOSURE TABLE (round-1 findings)**

| Round 1 | Status | Fix verified | Test fails without the fix? |
|---|---|---|---|
| MAJOR-1 late result resets or closes the breaker | **Query: CLOSED. Graph: OPEN** (MAJOR-R2-1) | Query: `Attempt.settle` plus generations is correct. Graph: same design, but the permit can be lost. | Query yes (`Repair1Spec:37`, `:60`; `OpsAndUnitSpec:95`). Graph **no**: `:82` is vacuous because the fake is interruptible. |
| MAJOR-2 readiness stuck at 503 | CLOSED | `effectiveState` is time-based | Yes (`Repair1Spec:97`, `OpsAndUnitSpec:118`) |
| MAJOR-3 exchanges run on the dispatcher | CLOSED, with residuals MINOR-R2-1 and R2-2 | Unbounded queue; rejection happens only after shutdown and goes to the drainer | Partly: the shed 503 is tested, but nothing tests the dispatcher stall itself |
| MAJOR-4 health probes share the pool with sync waits | CLOSED, with residual MINOR-R2-1 | `maxSyncWaits` plus probe routes that skip admission | Yes (`Repair1Spec:151`) |
| MAJOR-5 build.sbt | CLOSED as an approved deviation | Lines 107-119 show only `services` added to `tests.dependsOn`, plus the comment | n/a. Diff UNVERIFIED (see 6). |
| M1 queue time counted as failure | CLOSED | Query: `started` check. Graph: only an in-flight read counts. | Yes (`:223`, `:239`) |
| M2 answered with 0 claims | CLOSED | `presentedClaims`, `notices`, `no_claim_presented` | Yes (`:257`) |
| M3 deadline timers never cancelled | CLOSED | `setRemoveOnCancelPolicy` plus `cancelDeadline`, with the ordering race handled | Yes (`:275`) |
| M4 graphRowLimit set separately | CLOSED | `GraphStore.of(reader, NeptuneSettings)` | Yes (`:287`) |
| M5 pagination recomputes everything | CLOSED (documented cost) | Documented in the doc comment | n/a |
| M6 missing tests | MOSTLY CLOSED | Idempotency race, half-open recovery, semantic claims added | The graph late-success test and the dispatcher test do not discriminate |
| M7 model strings in responses | **OPEN** (MAJOR-R2-2) | Names and plan JSON done; institution in the fact note missing | Names yes; institution untested |
| M8 idempotency eviction and O(n) expiry | CLOSED (NIT-R2-1 remains) | Never evicts in-progress records; `Full` → 503; expiry stops at the first live record | Yes (`:415`) |
| M9 fatal errors leave job and trial stuck | Query CLOSED; same bug class remains in graph (R2-1) and HTTP admission (R2-3) | `execute` resolves every outcome in `finally` | Yes (`:442`) |
| M10 settings not all read from env | CLOSED | All 30 fields, round-trip tested | Yes (`:474`) |
| NITs: auth before routing, readyz ok/failing, case-sensitive methods, late answers not in metrics, duplicate keys | CLOSED | Verified | Yes (`:535`, `:551`, `:563`, `:572`; metrics checked at `:55`) |
| NITs: replay pointing to an evicted job; retry running beside a zombie after 504 | Not addressed | — | Acceptable as known limits |

6. **UNVERIFIED**
- **Definition of done:** run `bash .claude/hooks/verify-tests-ran.sh run`, which runs `sbt check`. No passing run is filed for round 2.
- **build.sbt diff:** run `git diff -- build.sbt`. I could read only the current file; lines 107-119 match the stated change.
- **MAJOR-R2-1 reproduction:** add a test to `Repair1Spec` with `breakerFailureThreshold = 1`:
  1. Open the graph breaker.
  2. Advance a `StepClock` by `breakerOpenMs`.
  3. Send a neighbours request whose `FakeGraph` sleeps longer than `timeoutMs`.
  4. Repeat about 50 times, asserting the breaker returns to `open` and never stays `half_open` with every request refused.

  Run it with `sbt "services/testOnly scholarchain.services.Repair1Spec"`.
- **MINOR-R2-1:** open two raw sockets, each sending `"GET /heal"`, with the `small` settings while two sync waits are running, then time `/healthz`. Same command.
- **JDK behaviour:** whether `sun.net.httpserver.maxReqTime` and `maxConnections` behave as assumed on the deployed JDK.

7. **OWNERSHIP AUDIT**

| Path | Writer | Owner | Status |
|---|---|---|---|
| `modules/services/src/main/scala/*` (9 files) | service-engineer (per orchestrator) | service-engineer | OK |
| `modules/services/src/test/scala/*` (7 files, including `Repair1Spec.scala`) | service-engineer | service-engineer | OK |
| `build.sbt` (adds `services` to `tests.dependsOn`) | build-engineer, human-approved in this session | build-engineer | OK (approved deviation) |
| `docs/agent-runs/phase-10/prompt.md` | orchestrator | documentation-engineer (section 3 reading, pending ratification) | Drift already noted in round 1; record it in the deviations file |

Module boundaries are unchanged: services depends on core, rag and storage. `tests` depending on services is allowed by CLAUDE.md. No new library, no secrets, no IAM or infrastructure changes.

8. **ROUTED OUT / BLOCKED-ON**
- **MINOR-R2-1 and MINOR-R2-2** (the slow-header and connection-flood residuals): routed to the human to accept, and to infra-engineer to confirm whether a buffering ALB or a connection limit sits in front of the service.
- **`tests/**`:** not reviewed, as instructed. I will reread it in round 3.

REQUEST_CHANGES
---
