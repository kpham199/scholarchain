# Phase 10 code-reviewer, keep-alive test re-review (APPROVE)

code-reviewer, delivered 2026-11-24T06:51:35.532Z (UTC). Transcribed: extracted mechanically from the agent's SubagentHandback call in the Phase 10 session transcript, and reproduced exactly between the rules below. Not byte-verified against an agent-written original; the agent wrote no file. SHA-256 of the body (UTF-8, between the rules, excluding the newline after each rule): `0f19772c3d3d7f36d669104d503d9ab220c9a005429268168684ba9299ecd3ec`.

---
1. STATUS: COMPLETE

2. REQUEST: A narrow re-review of the test `keep-alive: typed errors keep the connection; a refused unread body closes it cleanly` and its helpers `SocketEnd` and `readToEnd`, in C:\Users\kalvi\scholarchain\tests\src\test\scala\svcadv\AdversarialSvcRoutingSpec.scala:279-414. To check the timing claims I also read the code the test depends on: Http.scala:345-480, Resilience.scala:116-127, and `Raw` in SvcAdv.scala:296-397.

3. VERDICT: APPROVE-RECOMMENDED. This is a recommendation only; you decide.

4. FINDINGS

All five findings from the previous round are resolved:
- **MAJOR (passed on the abort path): resolved.** Lines 311-312 and 333-340 now assert that the drained counter rose by 1 and the aborted counter by 0. The drained check is reliable. Http.scala:374 increments the counter before the response is written at :462, and the client only sees the close after :477, so the increment always happens before the test reads the counter. It also rules out the abort path, because `abort = !ok` at Http.scala:375.
- **MAJOR (a reset counted as a clean close; a truncated 401 went undetected): resolved.**
  - `readToEnd` (lines 389-414) does the read inside the test. It reports `Fin` only when `read` returns -1, and any other `IOException` becomes `Reset`.
  - Line 316 requires `Fin`.
  - Lines 326-329 require exactly one Content-Length and require the bytes after the head to match its length exactly, so a truncated or padded body fails.
  - Line 331 checks `error.code == "unauthorized"`.
- **MAJOR (the pipelined GET made the result depend on timing): resolved.** The pipelined case now uses its own connection (lines 356-358). It accepts a clean close or a reset and fails only on a timeout (line 362). It allows at most one response, which must be a 401, and at most one status line (lines 364-366). It also checks that the `GET /healthz` 200 counter did not move (line 367). `Raw.parse` stops cleanly at the end of truncated data (SvcAdv.scala:361, 392), so a reset that cuts off the 401 cannot make it throw.
- **MINOR (the JDK behaviour was not marked): resolved.** The note at lines 296-299 names `sun.net.httpserver.ServerImpl`.
- **MINOR (`eng.started.get == 0` was presented as evidence of more than it shows): resolved.** The comment at lines 372-373 now limits the claim to what it shows.

New issues, none of them blocking:
- **NIT, line 337-340 (owner: test-engineer):** The aborted-delta check adds nothing and depends on timing.
  - **Adds nothing:** the drained-delta check already rules out an abort, because `abort = !ok`.
  - **Depends on timing:** Http.scala:479 increments the aborted counter after the `finally` block, by which time the connection may already be closed. On a real abort, the test could read the counter before that increment. The check can therefore miss an abort, but it can never fail by mistake.
  - **Fix:** this is harmless as it stands. A one-line comment saying the drained check is the decisive one would be enough.
- **NIT, lines 346-366 (owner: test-engineer):** The reset branch of the pipelined case has never run. The log you supplied shows `end=Fin` in all 20 runs, and check4.log line 5374 shows the same. The reset tolerance is correct by reading, but no run has exercised it. No action is needed.
- **Checked, no issue:** `healthz200() == hz0 + 1` at line 371 does not depend on timing. `Raw.get` sends `Connection: close` and reads until the server closes. The server increments the request counter (Http.scala:464) before it closes the exchange (:477).

Evidence I checked:
- `keepalive-20.log`: 60 matches for `end=` or `Tests: succeeded`, which fits 20 runs with 3 lines each. No `Reset`, `Timeout`, `FAILED` or `[error]` lines.
- `docs/agent-runs/phase-10/logs/check4.log`: the test passes at lines 5372-5374, with `drained 401: end=Fin bytes=520` and `pipelined behind 401: end=Fin statuses=List(401)`. Every module reports `failed 0`, and the run ends with `[success]` at line 5484.

5. UNVERIFIED
- I did not run anything. Running the spec repeatedly would recheck stability: `sbt "tests/testOnly svcadv.AdversarialSvcRoutingSpec"` (I assumed the sbt project id is `tests`). The full gate is `sbt check`. The supplied logs fit a passing result, but I cannot confirm that they came from the current source.
- I did not read keepalive.diff, because it was out of scope. I cannot confirm that the first part of the test (the `Raw.exchange` sequence, lines 284-294) is unchanged, beyond the fact that it reads as before.

6. OWNERSHIP AUDIT
- tests/src/test/scala/svcadv/AdversarialSvcRoutingSpec.scala: written by test-engineer, owned by test-engineer (`tests/**`). No mismatch.

7. ROUTED OUT / BLOCKED-ON: none.

APPROVE
---
