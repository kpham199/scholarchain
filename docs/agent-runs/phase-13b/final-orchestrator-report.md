<!-- Source: main transcript d822baaf-cb8d-47f8-9e13-dcd794612098.jsonl, assistant message uuid 31f59d17-3bfa-4f5e-bc44-0630ee7868d0, timestamp 2026-11-27T23:47:46.481Z (UTC). Last long (>1500 chars) assistant text in the session. Body below is verbatim. -->

# Final round: E1, A3 and the three docs/agents.md sentences

All three fixes are in. `sbt check` passed: 2,180 tests, 0 failed, and the test marker was recorded at 17:46:43. The code review came back APPROVE-RECOMMENDED, with no BLOCKING or MAJOR findings. Nothing is staged or committed, and I'm stopping here as you asked.

## What was done
1. **docs/agents.md (factory-engineer):** only these three texts changed.
   - **Line 3 now reads:** "The ratified text takes effect from the session restart that follows ratification. Any future edit to this file needs human ratification and a session restart before it takes effect."
   - **Line 48 now reads:** "These readings and bindings are ratified and binding. An artifact that is covered neither by section 2 nor by these readings is an ambiguous-ownership case under section 6."
   - **Section 3 table header:** "Proposed concrete reading" is now "Concrete reading".
2. **E1, Voyage embedding calls (storage-engineer):**
   - One deadline (`models.requestTimeoutMs`) now covers the whole call: connecting, the response headers and every byte of the body. It uses the same approach as the F1 fix in the Anthropic adapter.
   - It also closes the cancel-before-subscribe race that A1 describes in the Anthropic version.
   - Error handling, the response size limit, key redaction, no-redirects, retries and spend caps are unchanged.
   - **New test:** "E1: a slow-dripping body after prompt headers is cut at the total deadline". Without the fix it fails: the call waited out the whole 6 s drip and returned a "not JSON" error. With the fix it passes, and all 139 storage tests pass.
3. **A3 (service-engineer):** the F1 test now waits for the test server to confirm it received the connection (up to 5 s) before checking the connection count. 13 of 13 tests pass in that spec.
4. **Check and review.**
   - **First check run hung.** It sat at 0 CPU for more than 10 minutes inside a Spark test (`PipelineSpec`). One Spark task was stuck on a local network read, and a second was waiting on a lock the first one held.
     - That code wasn't touched this round, so I stopped the run, ended its two leftover java processes and ran the check again once.
     - **Treat this as an intermittent Spark-on-Windows hang:** the rerun passed but took 32 min 36 s.
   - **Review:** findings below.

## Open items
**From this round's review** (none fixed; you said "one more round, then stop"):

| Severity | Issue | Owner |
|---|---|---|
| MINOR | If the Voyage deadline fires before the response headers arrive, the body reader is never cancelled. The connection is then closed only because JDK 16+ aborts it; CI runs JDK 17. The calling thread is not held. | storage-engineer |
| MINOR | Unexpected exceptions in a Voyage call (for example a programming error) are now retried as network failures; they should fail immediately. | storage-engineer |
| MINOR | No unit test covers the cancel-before-subscribe race the E1 code closes. | storage-engineer |
| NIT | The E1 test's "exactly one connection" check can never fail, because the test server accepts only one connection. | storage-engineer |
| NIT | After the A3 change the F1 test can't fail when it shouldn't, but it would still miss a second connection that arrives late. | service-engineer |
| NIT | The new line-48 sentence covers only the "no owner" case; section 6 also covers "more than one owner" and "unclear owner". It doesn't contradict section 6, and it's the wording you ordered. | factory-engineer |

**Carried from earlier reviews**
- **A1:** in the Anthropic adapter, if the deadline fires before the response body reader starts, the body can keep being read in the background.
- **A2:** the F1 test doesn't check that the connection is actually released.
- **A4:** for abstained or refused results, a bundle store that throws gives a 502 instead of the documented "logged and still returned".
- **F2:** the audit entry is written before the evidence bundle. This stays a gate condition.
- **F4:** token caps can be exceeded by however many calls are in flight.
- **F5:** edge and vertex-row properties carry no per-property run stamp.
- **F7 (NIT):** loopback addresses are accepted in production config.
- **F8:** no test yet for concurrent cap reservation.

**Also still open**
- F6: MapReduce availability on EMR release `emr-spark-8.1.0` is unverified.
- **Wire formats:** neither the Anthropic nor the Voyage request and response format has been checked against the official docs.
- **Carried earlier decisions:**
  - the shared execution role;
  - outbound traffic open to `0.0.0.0/0`;
  - audit retention;
  - ORCID matches skipping the conflict rule;
  - no confidence column;
  - logback bundled in the Hadoop job jar;
  - Spark and Hadoop patch-version skew.

## Paths to stage
These are uncommitted changes relative to `ba3fc81`:
```
modules/storage/src/main/scala/Embedders.scala
modules/storage/src/test/scala/VoyageEmbedderSpec.scala
modules/services/src/main/scala/AnthropicLlm.scala
modules/services/src/main/scala/Wiring.scala
modules/services/src/test/scala/AnthropicLlmSpec.scala
modules/services/src/test/scala/WiringSpec.scala
CLAUDE.md
docs/agents.md
```
- **Constitution:** stage `CLAUDE.md` and `docs/agents.md` after you've read their diff. By the new line-3 rule, this round's `docs/agents.md` edit takes effect after you ratify it and restart the session.
- **Leave unstaged:** `README.md` (412 lines changed, not by this work) and the five untracked `docs/*.md` drafts. They need documentation-engineer and a review first.

## Decisions log
Entries 1–97 are as in the earlier reports.

| # | Decision | Options considered | Chosen | Reason |
|---|---|---|---|---|
| 98 | How to schedule this round's three fixes | one after another; in parallel | in parallel, then one full check | they touch separate files |
| 99 | Line-48 wording | only drop the "until ratified" clause; point to section 6 | point to section 6's ambiguous-ownership rule | consistent with section 6 and adds no new rule |
| 100 | E1 body reader | copy the F1 version as is; copy it and add a cancelled flag | add the cancelled flag | closes the race in storage instead of copying it there |
| 101 | This round's review findings | fix them; carry them | carry them, owners named | you said one more round, then stop |
| 102 | First check run hung in Spark | keep waiting; stop and rerun | stopped it, ended its leftover java processes, reran once | the code involved wasn't changed this round; the rerun passed |

The full log is at `C:\Users\kalvi\AppData\Local\Temp\claude\34076d5e59219357\d822baaf-cb8d-47f8-9e13-dcd794612098\scratchpad\decisions-13b.md`.

The AWS API MCP server is deprecated. The migration guide is at https://github.com/awslabs/mcp/blob/main/src/aws-api-mcp-server/MIGRATION.md.
