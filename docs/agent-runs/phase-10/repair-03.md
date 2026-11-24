# Phase 10 repair 3: service-engineer report

service-engineer, delivered 2026-11-24T03:17:42.660Z (UTC). Transcribed: extracted mechanically from the agent's SubagentHandback call in the Phase 10 session transcript, and reproduced exactly between the rules below. Not byte-verified against an agent-written original; the agent wrote no file. SHA-256 of the body (UTF-8, between the rules, excluding the newline after each rule): `935ecffb475f822ee82f7b6bce7e8c0554c9396b043522acd67c5135ae8a31ed`.

---
## Phase 10 repair 3 report (service-engineer)

All repair-3 findings are fixed inside `modules/services/**`, and `sbt check` passed through the hook's `run` mode. The hook recorded its marker and `verify-tests-ran.sh check` returns 0. No svcadv test needed changing.

**1. STATUS:** COMPLETE

**2. REQUEST:** Phase 10 repair 3: MAJOR-R3-1 with the human decision "abort only large bodies", MINOR-R3-1 (JDK in-flight exchange count leak), and the NIT to shut down the `bg` pools. All inside `modules/services/**`.

### Per-finding table

| Finding | Fix | Test(s) |
|---|---|---|
| **MAJOR-R3-1** Any unread body was aborted, so a TCP reset could hide the 401/413/415/503 (human: abort only large bodies) | Two new settings, with env vars and validation: `drainLimitBytes` (default 64 KiB, range 0..1 MiB, `SCHOLARCHAIN_SERVICES_DRAIN_LIMIT_BYTES`) and `drainTimeoutMs` (default 200, range 10..10000, `SCHOLARCHAIN_SERVICES_DRAIN_TIMEOUT_MS`).<br>When a request's body was not read to its end, `ApiServer.settleUnreadBody` decides:<br>• a declared `Content-Length` over `drainLimitBytes` is aborted at once, as before;<br>• otherwise, including chunked bodies, up to `drainLimitBytes` more bytes are read on a bounded drain pool (off the request worker; `SynchronousQueue`, at most `2 × requestThreads` threads). The worker waits at most `drainTimeoutMs`;<br>• reaching end-of-body in time gives a clean close: the response is written with `Connection: close` and the exchange is closed normally, so there is no reset;<br>• too much data, too slow, a read error, or a full drain pool gives the existing `AbortConnection` path.<br>D1 still holds: a stalled upload holds a worker for at most `drainTimeoutMs`. New metrics: `scholarchain_http_drained_unread_body_total` and `scholarchain_http_drain_pool_full_total`. | New `Repair3Spec`:<br>• "R3-1: 401 and 413 for bodies just under the drain limit are received reliably (50 rounds)": raw sockets, a body of about 64 KiB − 200 bytes; each round asserts exactly one parsed 401 (unauthenticated) and one 413 (over `maxBodyBytes`), then 100 drained and 0 aborted.<br>• "R3-1: a chunked body over the limit is drained when small, so the 413 arrives" (20 rounds).<br>• "R3-1: a declared body over the drain limit is still aborted at once".<br>• "R3-1: a stalled small body is aborted after the drain deadline; /healthz stays up": one stalled unauthenticated upload gets its 401 and is closed after about `drainTimeoutMs`; then `requestThreads + 2` stalled uploads at once while `/healthz` returns 200.<br>• "R3-1 keep-alive: a fully read POST then a GET on the same connection give two responses".<br>• "R3-1 keep-alive: two pipelined GETs give two responses". |
| **MINOR-R3-1** Aborted exchanges leak the JDK in-flight exchange count | Confirmed in the JDK 17.0.21 source (extracted to my scratchpad). `exchangeCount` is decremented only by the `WriteFinished` event (`ServerImpl.java:451`). That event is posted only by closing the response stream (`FixedLengthOutputStream.close`). `stop(delay)` waits on `finishedLatch` until the count reaches 0 (`ServerImpl.java:246-263`, `:436`). So every abort made `stop(5)` wait the full 5 s.<br>Closing the response stream also drains the input (`LeftOverInputStream.close`), so it can't safely run on the worker for a stalled client. Fix: the drain-pool task, once told the exchange was aborted, closes the response stream itself. That close blocks only until the JDK has closed the connection: the channel is blocking (`ServerImpl.java:572`) and `HttpConnection.close` closes it without the read lock. The exchange then finishes and the count drops. | "R3-1 minor: after an aborted request, stop with a grace period returns quickly": after an aborted 10 MiB-declared request, `stop(5)` returns in under 3 s. |
| **NIT** Cached `bg` pools never shut down | `Repair1Spec` and `Repair2Spec` now mix in `BeforeAndAfterAll` and run `bg.shutdownNow()` plus `awaitTermination` in `afterAll`. | n/a (test hygiene) |
| **Recorded, not changed** | D4 replays every final outcome (502 included) for the key TTL, per the human decision. | n/a |

**3. FILES CHANGED** (all inside `modules/services/**`)
- Modified, main code:
  - `modules/services/src/main/scala/Http.scala`: drain pool, `readToEnd`, `settleUnreadBody`, the changes to `handle`, `stop` now shuts down the drain pool, and doc updates.
  - `modules/services/src/main/scala/ServiceSettings.scala`: `drainLimitBytes` and `drainTimeoutMs`, with env vars and validation.
- Modified, tests:
  - `modules/services/src/test/scala/Repair1Spec.scala`: M10 round trip now covers 33 env names with the new fields; `bg` shutdown.
  - `modules/services/src/test/scala/Repair2Spec.scala`: `bg` shutdown.
- Created: `modules/services/src/test/scala/Repair3Spec.scala` (7 tests).
- Not touched: `tests/**`, `build.sbt`, `project/**`, `docs/**`, `.claude/**`. The hook's own `run` mode wrote `.claude/.last-test-run`. Nothing was committed.

**4. COMMANDS RUN**

| Command | Exit |
|---|---|
| Read-only `grep`/`sed -n` on the JDK sources already extracted to my scratchpad, and on services sources | 0 |
| `sed -i` and Edit-tool changes to services files | 0 |
| `sbt -batch "services/scalafmtAll" "services/test"` (111 passed, 0 failed) | 0 |
| `bash .claude/hooks/verify-tests-ran.sh run` (runs `sbt check`) | 0 |
| `bash .claude/hooks/verify-tests-ran.sh check` | 0 |

No aws or terraform, loopback only, one sbt at a time.

**5. TESTS:** `sbt check` **PASS** in 1014 s. Log: `C:\Users\kalvi\AppData\Local\Temp\claude\34076d5e59219357\e4ef9945-9647-479d-abd3-2cf005af0689\scratchpad\check-r3.log`.

- Counts in the order sbt printed them (sbt prints no module names):
  - contractTest step: 64 (6 suites), 374 (7 suites).
  - markTestRun step: 400 (9), 128 (10), 73 (8), **111 (8 suites)**, 65 (15), 179 (12), 57 (4), 427 (35 suites; 7 ignored, 2 pending).
  - All had 0 failed.
- **services = 111** in 8 suites, up from 104.
- The tests module now has 427 tests in 35 suites, including the unwrapped svcadv D1, D3 and D4 regression tests, which pass. Its 2 pending: SVC-P10-D2 (the accepted residual) and the one pending test from earlier phases.
- Last lines of the check output:
  ```
  [info] Tests: succeeded 427, failed 0, canceled 0, ignored 7, pending 2
  [info] markTestRun: formatting, compilation and all tests passed.
  [success] Total time: 1014 s (0:16:54.0), completed Nov 23, 2026, 9:16:54 PM
  verify-tests-ran: recorded a successful 'sbt check' run in .claude/.last-test-run
  exit=0
  ```

**6. PROVENANCE**
- Counts come from `check-r3.log`, lines 478-5466, and `scratchpad\r3t.log` (services run).
- The JDK claims come from JDK 17.0.21 `src.zip`, `jdk.httpserver`:
  - `ServerImpl.java:246-263` (`stop`), `:436` and `:451` (exchange accounting), `:572` (blocking channel)
  - `ServerImpl.java:1032-1045` (`startExchange`/`endExchange`)
  - `ExchangeImpl.java:98` (`startExchange` on creation)
  - `FixedLengthOutputStream.close` (drains the input, then posts `WriteFinished`)
  - `HttpConnection.close`
- "Fails without the fix" is argued from what each test asserts, not from mutation runs:
  - the 50-round test asserts `aborted == 0` and an exact parsed status each round, while the old code aborted every unread body;
  - the stop test asserts under 3 s, while the old code waited the full 5 s grace.

**7. ROUTED OUT:** none. No svcadv test needs adjusting: all 427 tests-module tests pass, and the svcadv 413 tests use declared bodies over 64 KiB, which still abort.

**8. BLOCKED-ON:** none.

**9. RISKS AND FOLLOW-UPS**
- **Small bodies now cost more.** A small unread body costs up to `drainTimeoutMs` (200 ms) of worker time plus one drain thread. A stalled small upload is aborted after that deadline, so it can still get a TCP reset; only bodies that arrive in time get a clean close.
- **Full drain pool.** When the drain pool is full (2 × `requestThreads`), unread bodies are aborted immediately and no finisher is attached for that exchange. Only in that case does the JDK exchange-count leak, and therefore the slow `stop(grace)`, come back; it is counted in `scholarchain_http_drain_pool_full_total`.
- **The finisher depends on JDK behaviour.** It closes the aborted exchange's response stream after the JDK closes the connection. This was verified against JDK 17.0.21 source and tests only; UNVERIFIED on the image JDK.
- **Contract additions:** two new env vars, `SCHOLARCHAIN_SERVICES_DRAIN_LIMIT_BYTES` and `SCHOLARCHAIN_SERVICES_DRAIN_TIMEOUT_MS`.
- **No review yet.** code-reviewer has not reviewed repair 3, and I do not approve my own work.
---
