# Phase 10 code-reviewer, keep-alive test review (REQUEST_CHANGES)

code-reviewer, delivered 2026-11-24T05:57:00.595Z (UTC). Transcribed: extracted mechanically from the agent's SubagentHandback call in the Phase 10 session transcript, and reproduced exactly between the rules below. Not byte-verified against an agent-written original; the agent wrote no file. SHA-256 of the body (UTF-8, between the rules, excluding the newline after each rule): `172d4d320baae99a9734805b2befd5c08c0d61ebcf8af1b7b8a3d94fa1b27fb2`.

---
1. **STATUS:** COMPLETE

2. **REQUEST:** I reviewed only `test("keep-alive: typed errors keep the connection; a refused unread body closes it cleanly")` at C:\Users\kalvi\scholarchain\tests\src\test\scala\svcadv\AdversarialSvcRoutingSpec.scala:279-313. This is a recommendation; the human decides.

3. **VERDICT:** CHANGES-REQUIRED. The first half is sound. The second half does not prove what the test name says: it passes on the abort path, after a connection reset (RST), and with a truncated 401.

4. **FINDINGS**

- **MAJOR: it passes on the abort path, so it does not pin the drained 401** (lines 302-308).
  - Evidence: `Http.handle` adds `Connection: close` whenever the body was not read, whether it drains or aborts (Http.scala:461). It writes the 401 before it throws `AbortConnection` (Http.scala:462, 480). If the drain fails or times out, the client still gets `List(401)`, `connection: close`, and a closed socket.
  - Why it matters: the name claims the drained path, but every assertion here also holds when the body is aborted. If the drain regressed into always aborting, this test would still pass.
  - Fix, inside this test: assert `a.metrics.counter("scholarchain_http_drained_unread_body_total") == 1` and `a.metrics.counter("scholarchain_http_aborted_unread_body_total") == 0`. Repair3Spec.scala:73-74 already uses these counters.
  - Owner: test-engineer.

- **MAJOR: an RST counts as a clean close, and a truncated response is not detected** (lines 306-308).
  - Evidence for the RST: `Raw.readAll` sets `closed = true` on any `IOException` ("reset by peer counts as closed", SvcAdv.scala:337). So `p.closed && !p.timedOut` cannot tell a FIN from an RST, but the failure message says "closed cleanly".
  - Evidence for truncation: `Raw.parse` copies `min(len, data.length - p)` body bytes (SvcAdv.scala:391-394). A 401 whose body is cut off still parses as a `RawResp(401, ...)`, and the test never checks the body.
  - Why it matters: the brief asks the test to prove a full 4xx with no RST or truncation. Neither is asserted.
  - Fix, inside this test:
    - Assert `p.only.code == "unauthorized"`. A truncated JSON body then fails to parse.
    - Assert `p.only.body.getBytes(UTF_8).length == p.only.header("content-length").head.toInt`.
    - To check "no RST", do the read in this test with your own loop, and fail if `read` throws instead of returning -1. I did not suggest editing the shared harness, as you asked.
  - Owner: test-engineer.

- **MAJOR: the pipelined GET after the 401 makes the test depend on timing and can cause the RST it claims is absent** (lines 298-301, 306).
  - Evidence: after the drain, the bytes of the trailing `GET /healthz` are still unread when the server closes the connection. The JDK `ServerImpl` reads from the channel into its own 8 KiB buffer.
    - If the whole client write arrived in one loopback segment, those bytes are already in the JDK buffer, and closing the channel sends a FIN.
    - If the write was split, unread bytes stay in the kernel receive buffer, and closing the socket then sends an RST on both Windows and Linux.
    - On Windows, an RST can also throw away response bytes the client has not read yet. Then `responses` may come back as `Nil` and the test fails intermittently.
  - Why it matters: this outcome depends on how the bytes were split on the wire and on JDK and OS behaviour. With the current `readAll`, the RST case passes silently. Once you add an RST check (finding above), it becomes a flaky test.
  - Fix:
    - Option 1: drop the trailing GET from the clean-close check, and prove "the next request is never processed" in a separate assertion that tolerates a reset.
    - Option 2: keep it, but add a comment that it relies on the JDK reading the pipelined bytes into its own buffer, and on the JDK honouring `Connection: close`.
  - Owner: test-engineer.

- **MINOR: the JDK behaviour this test relies on is not marked** (lines 295-296, 306).
  - Evidence: "the request pipelined behind it is never processed" relies on JDK `ServerImpl` closing the connection when a response carries `Connection: close`. "Keep the connection" for 400, 404 and 401 GETs relies on JDK keep-alive defaults. The comment presents both as service behaviour. Http.scala:199-203 does cite `ServerImpl.Exchange.run` for the same kind of dependency.
  - Why it matters: a JDK upgrade could change this, and the failure would look like a service bug.
  - Fix: add a one-line comment naming the JDK dependency.
  - Owner: test-engineer.

- **MINOR: `eng.started.get == 0` adds little** (line 311).
  - Evidence: none of the requests reaches the engine. The GETs go to jobs, unknown paths and healthz, and the POST is refused with a 401 before the handler runs. The assertion does not show that the pipelined GET went unprocessed; only `responses == List(401)` shows that.
  - Fix: keep it, but do not count it as evidence for the "never processed" claim.
  - Owner: test-engineer.

- **NIT: the `info(...)` line is only diagnostic** (lines 303-305). It is harmless. The assertion messages already include `p`.

**Your other questions:**
- **First half (lines 284-294):** sound and not vacuous. Four requests go out in one write, and the server must return exactly `List(400, 404, 401, 200)`. If any error response closed the connection, fewer responses would come back. The final `Connection: close` request ends the connection with no unread bytes, so the EOF it tests for does not depend on timing.
- **Determinism:** ports are not fixed. The settings use port 0 (SvcAdv.scala:39), and the test uses `a.port`. Reads stop at EOF, or after 4000 ms of silence. The 200 ms drain deadline is far below that 4000 ms window. Apart from the pipelined-GET issue above, the test is deterministic.
- **Duplication with Repair3Spec:** none. Repair3Spec covers a 200 POST followed by a GET (Repair3Spec.scala:132), two 200 GETs (:143), and 401 and 413 each on their own connection (:58). Error responses on one keep-alive connection, and a request pipelined behind a drained 401, are new.

5. **UNVERIFIED**
- I did not see this test pass, and I did not confirm the 400 for `GET /v1/jobs/nope`. To check: `sbt "tests/testOnly *AdversarialSvcRoutingSpec"`, then `sbt check`.
- The RST-on-split-write risk comes from reading the code and from how the JDK and operating systems handle sockets. I did not observe it. To check (Windows host): repeat `sbt "tests/testOnly *AdversarialSvcRoutingSpec -- -z keep-alive"` about 50 times, with a temporary probe that tells a reset apart from EOF.

6. **OWNERSHIP AUDIT**
- `tests/src/test/scala/svcadv/AdversarialSvcRoutingSpec.scala`: written by test-engineer, owned by test-engineer (`tests/**`). This matches.
- `tests/src/test/scala/svcadv/SvcAdv.scala`: I read it only for context. Owner is test-engineer, and no change is proposed.

7. **ROUTED OUT / BLOCKED-ON:** None. All findings are for test-engineer. I made no suggestions outside this test.

REQUEST_CHANGES
---
