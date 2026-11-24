# Phase 11 code-reviewer part D: services, svcadv, documentation claims, control plane (REQUEST_CHANGES)

code-reviewer (part D), delivered 2026-11-24T10:21:31.111Z (UTC). Transcribed: extracted mechanically from the agent's SubagentHandback call in the Phase 11 session transcript, and reproduced exactly between the rules below. Not byte-verified against an agent-written original; the agent wrote no file. SHA-256 of the body (UTF-8, between the rules, excluding the newline after each rule): `5f8ea1cc46fa7c21c6ccff7994c86d4355722fedc98110a897332523be99676a`.

---
## Phase 11 adversarial review, part D: services, svcadv, documentation claims and control plane

1. **STATUS:** COMPLETE
2. **REQUEST:** Read-only review of four things: the staged Phase 10 diff in `modules/services/**` (main and test) plus the `build.sbt` `tests.dependsOn` line; `tests/src/test/scala/svcadv/**`; documentation claims against the implementation; and the repository's ownership and control plane. `tests/src/test/scala/p11adv/**` was ignored as instructed.
3. **VERDICT:** REQUEST_CHANGES. This is a recommendation; the human decides.
   - I found no CRITICAL or MAJOR defect in the services code.
   - The one MAJOR is provenance: the raw logs the Phase 10 human gate relies on are not staged and would be left out of the commit.

### Summary of what checked out

- **Module boundaries:** `build.sbt:96` has `services.dependsOn(core, rag, storage)` and `build.sbt:113-119` adds `services` to `tests`. Both are allowed by the table in CLAUDE.md, and nothing else depends on `services`.
  - The services main code imports only `scholarchain.core`, `scholarchain.rag`, `scholarchain.storage`, the JDK and ujson.
  - No module other than services uses `com.sun.net.httpserver`. The only other match for those package names is a forbidden-import string in `entity-resolution/.../LeakageSpec.scala:135`.
- **Phase 9 gate conditions 1 to 4:** the implementation and the tests are consistent with them. Details are in the next section.
- **Agent frontmatter:** the `tools:` line of all 18 files in `.claude/agents/*.md` matches docs/agents.md section 4 exactly. code-reviewer has no write tools.

### Contract checks (no finding)

- **Abstention codes:** `QueryViews.scala:154-159` copies every code unchanged. `AbstentionMessages` has all 17 codes from `rag/Runtime.scala:16-32`. The tests list the codes by reflection: `GateConditionsSpec.scala:16-31` and `AdversarialSvcGateSpec.scala:31-36`.
- **Refused or abstained answers carry no claims:** `shownClaims` returns Nil unless the status is Answered (`QueryViews.scala:142-147`).
- **Clock failure:** any negative `latencyMs` becomes `latencyMs: null, clockFailed: true` (`QueryViews.scala:149-152`) and is never observed as a duration (`Resilience.scala:130-131`).
- **Planner strings:** `RagPlan.toJson` (`rag/Planner.scala:243-260`) contains no question text. Names, topic, venue and institution are overwritten with spans of the user's question (`QueryViews.scala:108-113`). The note texts that embed planner strings (`rag/Agents.scala:612`, `rag/Runtime.scala:439`) quote them, so `QuestionSpans.note` rewrites them.
- **Semantic quotes:** `semanticQuote` (`rag/Verification.scala:311-317`) shows only a value that was checked to be a verbatim part of a cited description (`Verification.scala:177`).

### FINDINGS

**P11D-1 — MAJOR (provenance): the Phase 10 gate's raw logs are ignored by git and not staged**
- **Where:** `.gitignore:4` has `*.log`. The ignored files are `docs/agent-runs/phase-10/logs/check3.log`, `check4.log` and `keepalive-20.log`.
- **Evidence:**
  - A content search of the current `.git/index` finds 59 log paths, from `phase-06/logs/` through `phase-09/logs/`, so earlier phases' logs were force-added. There is no `phase-10/logs/` entry.
  - The session's git-status snapshot also lists no `phase-10/logs/*`.
  - The human gate cites these three files by SHA-256 as its evidence (`phase-10/human-gate.md:30, 101-102`).
- **Failing input:** commit the staged diff as it is. The accepted commit then has no raw outputs for its test claims. This breaks the rule in CLAUDE.md that every reported result points to its raw output.
- **Owner:**
  - The orchestrator (the filer) should run `git add -f docs/agent-runs/phase-10/logs/*.log` before committing.
  - If a permanent exception is wanted, build-engineer would add `!docs/agent-runs/**/logs/*.log` to `.gitignore`.
- **Suggested check:** a pre-commit or gate-checklist step running `git ls-files docs/agent-runs/phase-NN/logs`, which must list every log the gate cites.

**P11D-2 — MINOR (security, request smuggling): unusual `Transfer-Encoding` values are not refused**
- **Where:** `modules/services/src/main/scala/Http.scala:300-302` and `:344`.
  - `declaresBody` and `chunked` treat any `Transfer-Encoding` header as "has a body".
  - Nothing refuses a value other than exactly `chunked`, or a request that sends both `Transfer-Encoding` and `Content-Length`.
- **JDK assumption (UNVERIFIED):** JDK 17's `ServerImpl` frames the body as chunked only when TE equalsIgnoreCase `chunked`. Otherwise it uses Content-Length, with 0 when absent.
- **Failing input** (raw socket, valid token):
  ```
  POST /v1/query HTTP/1.1\r\nHost: x\r\nAuthorization: Bearer <token>\r\nContent-Type: application/json\r\nTransfer-Encoding: gzip, chunked\r\n\r\n2c\r\n{"question":"..."}\r\n0\r\n\r\n
  ```
  1. The JDK hands over a 0-byte body, so `readBounded` returns `Right(empty)`.
  2. `bodyRead` is true, so the 400 `invalid_json` goes out without `Connection: close`.
  3. The rest of the bytes are then parsed as a second request on the kept-alive connection.
- **Impact:** a front end that pools backend connections and reads that TE as chunked would be desynchronised (TE.CL). A valid token is needed: without one the 401 path marks the body unread and closes the connection. ALB desync mitigation would probably block this, but that is UNVERIFIED.
- **Owner:** service-engineer, to answer 400 with `Connection: close` when TE is not exactly `chunked` or when TE and Content-Length are both present.
- **Suggested test (test-engineer):** in svcadv, send the request above and assert a 400, `Connection: close`, and no second HTTP response on the socket. The same for `Transfer-Encoding: chunked` together with `Content-Length: 5`.

**P11D-3 — MINOR (data-loss risk, control plane): `git checkout *` runs without a prompt and nothing blocks it**
- **Where:**
  - `.claude/settings.local.json:7` allows `Bash(git checkout *)` with no prompt.
  - `guard-dangerous.sh:270-278` blocks `git checkout`, `restore`, `clean` and `stash` only when they touch constitutional paths.
  - `.claude/settings.json:93-98` denies `git reset --hard` but not `git checkout -f`, `git checkout HEAD -- <path>`, `git restore --staged --worktree` or `git clean -fd`.
- **Failing input:** any agent with Bash runs `git checkout HEAD -- modules/services tests/src/test/scala/svcadv` without a prompt. That discards the staged, uncommitted Phase 10 work.
- **Unowned file:** `settings.local.json` is not owned by anyone in docs/agents.md section 2, which mentions it only as a deny target.
- **Owner:** the human for the local allow; factory-engineer to propose deny or guard rules.
- **Suggested test:** guard self-test cases for `git checkout HEAD -- modules/x` and `git restore --worktree modules/x`, each expected to be blocked or sent to ask.

**P11D-4 — MINOR (documentation claims not supported by the evidence)**
- **"Every error is typed JSON and carries a request ID and a trace ID"** (`phase-10/human-gate.md:63`):
  - Requests the JDK rejects before `ApiServer.handle` runs never get the typed body. Examples are a malformed request line (`printf 'GARBAGE\r\n\r\n' | nc 127.0.0.1 8080`) and a `maxReqTime` expiry.
  - The JDK's own response format is UNVERIFIED.
- **"graph reads retry 3 times"** (`phase-10/human-gate.md:66`): `RetrySettings(3, 100)` (`ServiceSettings.scala:64`) means at most 3 calls in total (`storage/Retry.scala:29`). That is 2 retries.
- **"Full check (`logs/check4.log`): PASSED, exit 0"** (`human-gate.md:102`):
  - `check4.log` has no `exit=` line. It ends at line 5485 with the `verify-tests-ran: recorded ...` line.
  - `check3.log:5481` does have `exit=0`.
  - Success is still evidenced by `[success]` at line 5484, so this claim is only partly backed.
- **"Each condition has tests in both ... and `tests/svcadv` (`AdversarialSvcGateSpec`)"** (`human-gate.md:45`): `AdversarialSvcGateSpec.scala:16` covers conditions 1 to 3 only. Condition 4 is in `AdversarialSvcInjectionSpec.scala:21, 173`.
- **Phase 9 gate status line:** `phase-09/human-gate.md:5` still reads "Status: AWAITING HUMAN SIGNATURE" although it is signed at lines 136-137.
- **Owner:** documentation-engineer or the orchestrator as the filer. These gate files are human-signed, so any correction is an addendum for the human.

**P11D-5 — MINOR (cost): the in-memory stores are bounded by count, not by bytes**
- **Where:** `ServiceSettings.scala:71-74`, `Stores.scala:52-99` and `Stores.scala:185-192`.
  - Up to 10,000 `StoredResponse` bodies, each a full answer JSON, are kept for 24 h.
  - Up to 1,000 `QueryRecord`s are kept, each holding the whole `RagAnswer`: the bundle, the audit record body and the question.
- **Impact:** heap use is unbounded by size, under `-XX:MaxRAMPercentage=75.0` (`project/Dependencies.scala:35`) on a task size that is not yet defined. Out-of-memory risk at sustained load is UNVERIFIED.
- **Owner:** service-engineer (a byte budget, or measured sizing); infra-engineer for the task memory.
- **Suggested test:** fill the store with maximum-size answers and assert that heap stays under a budget, or that byte-based eviction kicks in.

**P11D-6 — NIT: integer overflow in the neighbour cursor's page arithmetic**
- **Where:** `GraphService.scala:79-83` and `:361-363`.
- **Failing input:** `GET /v1/graph/nodes/<rid>/neighbors?cursor=<base64url("v1|2147483647|"+fp)>`
  - `fp` is computed from public data: `sha256Hex("<rid>|AFFILIATED_WITH,AUTHORED,COAUTHORED_WITH||1").take(16)`, with edge types in `EdgeType` ordinal order.
  - `offset + limit` overflows to a negative number. The response is 200 with `count: 0` and a non-null `nextCursor` carrying a negative offset, which then fails with 400 `invalid_cursor`.
  - Cursors are unsigned, so the offset can be forged. This is harmless beyond the overflow.
- **Owner:** service-engineer.
- **Suggested test:** that cursor gives 200, empty items and `nextCursor: null`, or a 400.

**P11D-7 — NIT: stale comment in `build.sbt`**
- **Where:** `build.sbt:92-93` still says "No HTTP library is declared yet: service-engineer chooses one". The JDK `jdk.httpserver` was chosen in Phase 10.
- **Owner:** build-engineer.

**P11D-8 — NIT: the idempotency TTL can expire a key that is still in progress**
- **Where:** `Stores.scala:60-61`, where `expire` removes the oldest records by age, including in-progress ones.
- **Contradictions:**
  - The doc at `Stores.scala:47-50` says an in-progress record is never evicted.
  - `ServiceSettings.scala:45-46` assumes that a TTL longer than the timeouts covers the run. Under D4, though, the key is held until the engine call returns, and that is not bounded by the timeout.
- **When it happens:** only if an engine call ignores interruption for longer than `idempotencyTtlMs` (24 h by default).
- **Owner:** service-engineer.
- **Suggested test:** a fake clock with TTL 1000 and an engine that blocks without honouring interrupts. Advance past the TTL and assert that a retry gets 409, not a second run.

**P11D-9 — MINOR (control plane): ownership rules relied on but still unratified**
- `docs/agents.md:3` says sections 3 to 10 are pending ratification. Phases 2 to 10 nonetheless relied on the section 3 bindings: `docs/agent-runs/**`, test trees, and the dependency ledger.
- The ratified section 2 cell excludes `docs/agent-runs/**` from documentation-engineer. That path therefore has no ratified owner.
- The Phase 10 reports and the gate were written there by the orchestrator (`phase-10/human-gate.md` D-4).
- Section 3's own rule says such an artifact should get BLOCKED-ON rather than being written.
- **Owner:** factory-engineer to propose the amendment; the human to ratify.

### UNVERIFIED (with the exact command that would verify each)

- **Logs missing from the index (P11D-1):**
  - `git ls-files docs/agent-runs/phase-10/logs`
  - `git check-ignore -v docs/agent-runs/phase-10/logs/check4.log`
- **JDK framing for P11D-2:** read `sun/net/httpserver/ServerImpl.java` (`Exchange.run`, the Transfer-encoding branch) in the JDK 17.0.21 `src.zip`. Or run the raw-socket request above against a local `ApiServer`.
- **P11D-4 JDK error format:** `printf 'GARBAGE\r\n\r\n' | nc 127.0.0.1 <port>` against a running service.
- **P11D-5 heap use:** a load test with heap measurement (experiment-engineer, Phase 15).
- **The gate's test results:** I did not run `sbt check` and took the counts from the filed `check4.log` only.

### OWNERSHIP AUDIT (the Phase 10 diff)

| Path | Writer (from the filed reports) | Owner per docs/agents.md | Match |
|---|---|---|---|
| `modules/services/src/main/scala/*` | service-engineer | service-engineer | OK |
| `modules/services/src/test/scala/*` | service-engineer | service-engineer (section 3: module test trees belong to the module owner) | OK |
| `tests/src/test/scala/svcadv/*` | test-engineer | test-engineer | OK |
| `build.sbt` | build-engineer (`step2-build-engineer.md`) | build-engineer | OK (D-2 approved by the human) |
| `docs/agent-runs/phase-10/*` | orchestrator | no ratified owner (proposed: documentation-engineer) | MISMATCH, see P11D-9 |

**Repository tree:**
- Every top-level path maps to a section 2 or 3 owner, except two git-ignored local files with no owner: `.claude/settings.local.json` (see P11D-3) and `.claude/.last-test-run`, which the hook writes.
- `target/` directories are build output and are ignored.
- I found no evidence in the Phase 10 reports of an agent writing outside its paths. The FILES CHANGED sections of `step1-service-engineer.md`, `repair-01.md` to `repair-03.md` and `step2-build-engineer.md` all stay within each agent's own paths.

### ROUTED OUT / BLOCKED-ON

None blocked. Fixes route as follows:

- **service-engineer:** P11D-2, 5, 6, 8
- **test-engineer:** the tests for P11D-2 and P11D-6
- **build-engineer:** P11D-7, and the `.gitignore` exception if chosen for P11D-1
- **orchestrator / documentation-engineer:** P11D-1 (staging) and P11D-4
- **factory-engineer and the human:** P11D-3 and P11D-9
- **infra-engineer:** task memory sizing for P11D-5

### Coverage: what I did NOT review, or only skimmed

- **Read fully:** all nine files in `modules/services/src/main/scala`, `build.sbt:92-128`, `.claude/settings.json`, `.claude/settings.local.json`, and both gates.
- **Skimmed:** `GateConditionsSpec.scala` (lines 1-120) and `AdversarialSvcGateSpec.scala` (lines 1-140).
- **Searched only:** the remaining service tests, the other five svcadv specs, and `SvcAdv.scala`, for pending, ignore, sleep and Transfer-Encoding.
- **Not read:**
  - `QueryApiSpec`, `EvidenceExplainSpec`, `GraphApiSpec`, `OpsAndUnitSpec`, `Repair1Spec`, `Repair2Spec`, `Repair3Spec` and `ServiceFakes` in full
  - most of the svcadv suites
  - the hook scripts other than parts of `guard-dangerous.sh`
  - `.mcp.json`
  - the bodies of the agent files (I read frontmatter only)
  - `docs/agent-runs/**` beyond the Phase 9 and 10 gates, a search of the Phase 10 reports, and spot-checks of `check3.log` and `check4.log`
- **JDK `ServerImpl` source:** not available to me, so the JDK side of P11D-2 is not verified.
- **README.md** is a single line, `# scholarchain`, and the only files under `docs/` outside `agent-runs` are `agents.md` and `.gitkeep`s. So area (c) came down to the gate claims.
- I do not claim to have checked whether these tests would still pass if the behaviour were broken, except for the Gate spec and a few searches.

### Findings grouped by owner

- **service-engineer:** P11D-2 (MINOR), P11D-5 (MINOR), P11D-6 (NIT), P11D-8 (NIT)
- **test-engineer:** the tests for P11D-2 and P11D-6
- **build-engineer:** P11D-7 (NIT), and the optional `.gitignore` exception for P11D-1
- **orchestrator / documentation-engineer:** P11D-1 (MAJOR), P11D-4 (MINOR)
- **factory-engineer and the human:** P11D-3 (MINOR), P11D-9 (MINOR)

### Top 3 to repair first

1. **P11D-1:** a one-command fix, and without it the accepted commit loses the gate's raw evidence for good.
2. **P11D-2:** the only reachable protocol-level security gap in the HTTP layer. It is cheap to close: refuse non-`chunked` TE, and TE together with CL.
3. **P11D-3:** prompt-free, unguarded `git checkout` can destroy staged but uncommitted phase work, which is the state Phase 10 is in now.

REQUEST_CHANGES
---
