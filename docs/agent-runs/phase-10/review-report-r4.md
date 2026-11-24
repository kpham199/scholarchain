# Phase 10 code-reviewer round 4 (APPROVE)

code-reviewer, delivered 2026-11-24T03:27:24.732Z (UTC). Transcribed: extracted mechanically from the agent's SubagentHandback call in the Phase 10 session transcript, and reproduced exactly between the rules below. Not byte-verified against an agent-written original; the agent wrote no file. SHA-256 of the body (UTF-8, between the rules, excluding the newline after each rule): `083f44ae8c36d15660bfd027ca54976bed06df5ed09ff19ca1ef01f3cc5314ac`.

---
1. **STATUS:** COMPLETE

2. **REQUEST:** Phase 10 review, round 4 (final). I reread `Http.scala` and `ServiceSettings.scala` in full, the new `Repair3Spec.scala`, and the background-pool changes in `Repair1Spec`/`Repair2Spec`. I rechecked the gate-condition code in `QueryViews.scala`. Last, as instructed, I reread test-engineer's fixes in `tests/src/test/scala/svcadv/**`.

3. **VERDICT:** APPROVE-RECOMMENDED. This is a recommendation; the human decides.

The repair implements the human's decision ("abort only large bodies") correctly. No BLOCKING, MAJOR or MINOR findings remain. The NITs below are open items, not blocking. Approval assumes a passing `sbt check` is filed (see 6).

4. **FINDINGS** (NIT only)

**Repair 3 checked against what the coordinator asked me to scrutinise:**
- **Race between the worker timeout and the drain task:** none that corrupts a response.
  - The worker waits on `drained` with a deadline, then writes the response once.
  - The drain task never writes. In the abort case it only closes the response stream, once the worker has completed `decision`.
  - On a clean close only the worker calls `ex.close()`, and the finisher does nothing because `decision` is false.
  - A drain that times out keeps blocking in `readToEnd` until the worker's `AbortConnection` makes the JDK close the channel. The blocked read then fails, and the task finishes.
- **Drain pool as a denial-of-service path:** bounded.
  - The pool is a `SynchronousQueue` with at most 2×`requestThreads` threads.
  - When it is full, `settleUnreadBody` returns abort at once. It degrades to the round-3 behaviour (a reset) and never queues.
- **Thread leaks at stop:** none found.
  - `ApiServer.stop` calls `drainPool.shutdownNow()` after the request pool ends. `server.stop` has already closed every connection, so blocked reads fail.
  - `decision.get` exits on the interrupt.
  - All drain threads are daemon threads.
- **D1 guarantee:** still holds, with a stated relaxation. A declared body over 64 KiB is aborted at once (`Repair3Spec:91`, `Repair2Spec:74`). A small or chunked body that stalls holds a worker for at most `drainTimeoutMs` (200 ms), as `Repair3Spec:102` and the docstring at `Http.scala:227-232` say.
- **Does the 50-round test discriminate?** Yes, deterministically, through its counters: `Repair3Spec:73-74` asserts `drained == 100` and `aborted == 0`, and the round-3 code aborts every one of those requests. Whether a reset really loses the 4xx depends on the platform; the counter assertions do not.
- **MINOR-R3-1 (the stop delay):** `Repair3Spec:153` fails on the old code: `stop(5)` waits the full 5 s while the aborted exchange is still counted as in flight.

**NIT-R4-1: when the drain pool is full, the abort has no finisher.**
- **Where:** `Http.scala:366-368`.
- **Effect:** under drain-pool saturation, an aborted exchange is never finished, so it stays counted as in flight and `stop(grace)` waits its full grace period again. Bounded and rare.
- **Owner:** service-engineer.

**NIT-R4-2: the abort finisher can run just before the JDK closes the connection. (UNVERIFIED)**
- **Where:** `Http.scala:357-360` and `:476-480`.
- **Evidence:** the worker completes `decision` in `finally` and only then throws. The drain thread can call `getResponseBody.close()` first. Assuming JDK 17's internals (unverified), that close briefly drains the live connection, up to 64 KiB of an oversized body, until the JDK closes the channel a moment later. Nothing is written twice and no live keep-alive exchange is closed.
- **Fix:** have the finisher wait a few milliseconds or check whether the channel is closed, or simply document the behaviour.
- **Owner:** service-engineer.

**NIT-R4-3: unauthenticated stalled-body requests now hold a worker for up to 200 ms each, without admission control.**
- **Where:** `Http.scala:455-459`.
- **Effect:** at about `requestThreads / 0.2 s` new connections per second, an attacker can keep the pool busy. This is no worse than the accepted D2 residual (16 idle connections suffice for that), and `maxConnections` plus the required buffering ALB mitigate it.
- **Ask:** add it to the D2 residual record.
- **Owner:** human to note; documentation-engineer for the evidence file.

**NIT-R4-4: 200 ms is tight in two places.**
- `Repair3Spec:74` (`aborted == 0` over 100 drains of about 64 KB each) could fail if a GC or CI pause exceeds 200 ms during a drain.
- In production, a client on a slow link uploading about 64 KB takes longer than 200 ms and still gets a reset. Behind the ALB this does not apply.
- **Ask:** raise `drainTimeoutMs` for that test, or accept the risk.
- **Owner:** service-engineer.

**NIT-R4-5: a stale comment.**
- **Where:** `AdversarialSvcLoadSpec:68-70`.
- **Evidence:** it still says shed requests are closed "without draining". They are now drained for up to 200 ms, then aborted. The test itself stays valid.
- **Owner:** test-engineer.

**NIT carried from round 3: confirm the scope of D4's replay.** Every outcome of an attempt that reached the engine, including a 502, is replayed for the key's 24 h TTL. Owner: the human to confirm.

5. **CLOSURE TABLE**

| Item | Status | Evidence |
|---|---|---|
| MAJOR-R3-1 (a reset swallows the 4xx) | **CLOSED** | Bodies up to 64 KiB are drained, then the connection closes cleanly. Larger declared bodies are aborted. The tests fail on the round-3 code (`Repair3Spec:58`, `:78`, `:91`, `:102`). |
| MINOR-R3-1 (in-flight count leak, slow stop) | **CLOSED** (except under drain-pool saturation, NIT-R4-1) | The drain thread closes the aborted exchange's response stream. `Repair3Spec:153` passes. |
| MINOR-R3-2 (a) probes checked before the slow requests held workers | **CLOSED** | `AdversarialSvcLoadSpec:51-60` and `:75-84` wait for `inFlight == admissionPermits` and assert it still holds after the probe |
| MINOR-R3-2 (b) loops that passed with no response | **CLOSED** | `HeaderSpec:80`, `:114`, `:136`, `:140`, `:357` and `RoutingSpec:182` now assert exactly one response |
| MINOR-R3-2 (c) escaped duplicate keys | **CLOSED** | `BodySpec:149-151`: `question`, `mode` and `timeoutMs`, with the backslash built separately so the source holds the escape |
| MINOR-R3-2 (d) JVM-wide thread count | **CLOSED** | `LoadSpec:203` now only reports it with `info`; the check by thread group is the assertion |
| MINOR-R3-2 (e) keep-alive regression test | **CLOSED** (covered by service-engineer) | `Repair3Spec:132` (POST then GET on one connection) and `:143` (two pipelined GETs). No duplicate in `svcadv` is needed. |
| NIT: `bg` pools never shut down | **CLOSED** | `Repair1Spec:22-24` and `Repair2Spec:20-22` shut them down in `afterAll` |
| NIT: D4 replay scope | OPEN (human confirms) | — |
| NIT-R4-1 to R4-5 | OPEN (non-blocking) | See 4 |

**Earlier findings stay closed.** I checked the unchanged code: `QueryViews`, `QueryService`, `GraphService`, `Stores` and `Resilience`. The generation-stamped breaker permits, the graph-permit settling, the idempotency handling, the store bounds and the readiness logic are as verified in round 3. `build.sbt` is unchanged since round 3.

**Phase 9 gate conditions 1-4 still hold.**
1. Abstention codes are copied unchanged and in order, with fixed messages (`QueryViews.scala:157`).
2. Claims are shown only for answered queries (`shownClaims`, `:142`).
3. A clock failure is reported as `latencyMs: null, clockFailed: true` (`latencyFields`, `:149`).
4. Only verified text restated from evidence is shown, and planner strings are re-derived from the question (`:322`, `:425`).

Their tests (`GateConditionsSpec`, `AdversarialSvcGateSpec`, `AdversarialSvcInjectionSpec`) are unchanged.

6. **UNVERIFIED**
- **Definition of done:** run `bash .claude/hooks/verify-tests-ran.sh run`, which runs `sbt check`. My APPROVE assumes a passing run is filed for this exact content.
- **JDK internals:** JDK 17.0.21 `ServerImpl` and `ExchangeImpl` behaviour (the in-flight count, the finisher-ordering race in NIT-R4-2, the `Connection: close` response handling). Check the JDK source, or run `sbt "services/testOnly scholarchain.services.Repair3Spec"` repeatedly on Windows and Linux.
- **`jdk.httpserver.maxConnections`:** whether the `eclipse-temurin:17.0.21_9-jre` image honours this property.
- **The ALB's handling of resets above 64 KiB:** this needs a `dev` run by deploy-engineer with human approval.

7. **OWNERSHIP AUDIT**

| Path | Writer | Owner | Status |
|---|---|---|---|
| `modules/services/src/main/scala/{Http,ServiceSettings}.scala` | service-engineer | service-engineer | OK |
| `modules/services/src/test/scala/{Repair1Spec,Repair2Spec,Repair3Spec}.scala` | service-engineer | service-engineer | OK |
| `tests/src/test/scala/svcadv/**` | test-engineer | test-engineer | OK |
| `build.sbt` | build-engineer, human-approved | build-engineer | OK (approved deviation, unchanged since round 3) |

No new module dependency, no new library, no secrets, no IAM or infrastructure changes.

8. **ROUTED OUT / BLOCKED-ON**
- **D4 replay scope:** to the human to confirm.
- **NIT-R4-3:** add to the accepted D2 residual record (human, then documentation-engineer).
- **NIT-R4-5:** to test-engineer.
- **NIT-R4-1, R4-2, R4-4:** to service-engineer, optional.
- **Buffering ALB with connection limits:** still with infra-engineer under decision (a).

APPROVE
---
