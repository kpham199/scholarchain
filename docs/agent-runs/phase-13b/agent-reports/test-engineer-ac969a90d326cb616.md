# test-engineer ac969a90d326cb616

- Agent id: ac969a90d326cb616
- Agent type: test-engineer
- Task description (meta.json): Fix tests compile, add E2E tests
- Start time (first prompt, UTC): 2026-11-27T10:06:16.355Z
- Final report time (UTC): 2026-11-27T12:32:59.527Z
- Commit(s) named in prompt: HEAD 3ca528f
- Number of returned reports (SubagentHandback calls): 2
- Source: subagents/agent-ac969a90d326cb616.jsonl, last SubagentHandback message

## Prompt, first 40 lines (verbatim)

> ScholarChain, repo root C:\Users\kalvi\scholarchain, HEAD 3ca528f plus uncommitted Phase 13b work. Edit only tests/**. No live AWS, no live model/API calls.
> 
> Part A — compile fix (do first). rag-engineer changed `DirectoryEntry` (modules/rag/src/main/scala/RuntimePorts.scala ~58-87), `Candidate` (Resolver.scala ~16-28) and `ResolvedIdentity.unresolvedPairCount` (Evidence.scala ~118) so pair counts are `Option[Long]` (None = not recorded, rendered "not recorded"; Some(n) = measured). The full sbt check fails compiling tests/src/test/scala/ragadv/AdversarialCollabIdentitySpec.scala (~125-132, 147, 197) and likely tests/src/test/scala/ragadv/CollabAdv.scala (~369). Update each to `Some(0L)` where the fixture means a measured zero (preserving the test's meaning), or `None` where the attack is about missing data — and check every assertion that inspects rendered text or JSON for "0" still matches the new semantics (unknown conflict count -> Ambiguous; unknown unresolved count -> identity_uncertain gap). Do not weaken any adversarial assertion; if one now fails because the production behaviour got stricter, update it to assert the stricter behaviour and say so.
> 
> Part B — step 6 (human-ordered): end-to-end tests in tests/** through BOTH fakes — the storage-side fakes (key-value store / graph query port / object store, as used by the new production bridges) and the model-side fakes (FakeLlm / fake embedder) — exercising the production wiring added in Phase 13b: the Parquet loader path (modules/storage Parquet.scala via LoaderMain production ports with a fake object store holding real snappy Parquet files), the rag bridges (StorageBridges.scala: DynamoAuditSink and GraphResearcherDirectory) inside the real CollaborationRuntime, and the capped embedder (Embedders.scala CappedEmbedder) with spend caps. Cover at least: (1) load -> query -> Answered with evidence and a durable audit entry (TTL attribute present); (2) audit store conflict/outage -> answer Refused audit_failed, nothing released; (3) a researcher whose vertex has conflictPairCount > 0 or missing counts -> Ambiguous / not recorded, never "0"; (4) embed cap exhausted -> refusal with no provider call; (5) corrupt/oversized/ZSTD Parquet -> load refused, nothing written. Note: tests/** cannot see modules' src/test fakes unless build.sbt wires them; if you need a fake that only exists in a module's src/test, write a small local one in tests/** or report BLOCKED-ON build-engineer. service wiring (ServiceMain, AnthropicLlm) is NOT done yet (waits for human ratification) — do not test or build it.
> 
> You may run tests-scoped sbt, ONE process at a time, foreground: e.g. `sbt -batch tests/Test/compile`, `sbt -batch tests/test` or `tests/testOnly <spec>`, `sbt -batch tests/scalafmtCheckAll` (fix with `tests/scalafmtAll`). Wait to run sbt until modules/services/src/test/scala/ServiceFakes.scala:127 is fixed by service-engineer (it is being fixed now; if tests/Test/compile fails only on that file, wait a minute and retry). Do NOT run `sbt check`. Report: files changed, each Part A change and why, each new E2E test and what it proves (and that it fails without the production change), final tests/test summary line, anything blocked.

## Final returned message (verbatim)

<!-- BEGIN VERBATIM -->
## Report: svcadv update for service-engineer step 5 (graph switch and graph-run N1)

The svcadv suites now test the real behaviour and all 57 pass. The full `tests/test` run still fails on one test. It is a new service-engineer defect: a blank `SCHOLARCHAIN_SERVICES_GRAPH_RUN_ID` is accepted as "unset". That is why the status is BLOCKED-ON. `sbt check` was not run, as instructed.

**1. STATUS:** BLOCKED-ON service-engineer. All svcadv work is done and every new or adapted test passes.

**2. REQUEST:** Update svcadv for the graph API switch and the graph-run checks (N1), without weakening any assertion. Add adversarial cases for (1) the switch OFF and (2) data from a stale run over HTTP.

**3. FILES CHANGED** (all in `tests/**`)
- **Modified `C:\Users\kalvi\scholarchain\tests\src\test\scala\svcadv\SvcAdv.scala`:**
  - Added `graphOn = settings.copy(graphApiEnabled = true)`. The shared `settings` keep the production default (OFF).
  - Added `servedRun` (`run:` + "5e"×32) and `foreignRun` (`run:` + "0"×64).
  - `app` and `withApp` now build `GraphStore.of(_, neptune, servedRun)` by default. A new `storeOf` parameter lets a test inject a different store.
  - The `NodeGraph` row now carries the vertex `loadRunId` and the `researcherLoadRunId` column for the served run.
  - New FAKE `TwoRunGraph`, a two-load Neptune:
    - alice is current. She has one current per-window property, `p_r__w2020_2021`=3, and one stale value, `c_r__w2020_2021`=424242 stamped with the earlier run.
    - alice also has a per-window `componentId__w2020_2021` that has no stamp.
    - carol is a current coauthor.
    - bob exists only in the earlier run, and so does his edge.
    - dave is from the earlier run, but his edge is stamped with the current run.
- **Modified `C:\Users\kalvi\scholarchain\tests\src\test\scala\svcadv\AdversarialSvcRoutingSpec.scala`:** the five tests that exercise `/v1/graph` routes now run with `graphOn`. Those are the 405 matrix, the 401 matrix, traversal, look-alike IDs, and neighbour query-string abuse. No assertion changed.
- **Created `C:\Users\kalvi\scholarchain\tests\src\test\scala\svcadv\AdversarialSvcGraphSwitchSpec.scala`.**
- **Earlier this session (already reported):** `ragadv/CollabAdv.scala`, `ragadv/AdversarialCollabIdentitySpec.scala`, `AdversarialGraphReadSpec.scala`, `e2e13b/E2eWorld.scala` and `e2e13b/P13bEndToEndSpec.scala`.

**4. COMMANDS RUN** (one sbt process at a time)
- `sbt -batch tests/scalafmtAll "tests/testOnly scholarchain.adversarial.svcadv.*"`: exit 1. The OFF test failed because my baseline was wrong (see the note under section 5).
- A second run of the same command was moved to the background by the harness and killed by `timeout` with no output.
- `sbt -batch tests/scalafmtAll "tests/testOnly ...AdversarialSvcGraphSwitchSpec"`: exit 1. The edit had not been applied; I reapplied it with the Edit tool.
- `sbt -batch tests/scalafmtAll "tests/testOnly scholarchain.adversarial.svcadv.*"`: exit 1 (my status pre-condition treated a trailing slash wrongly), then exit 0 with 57 passed.
- `sbt -batch tests/scalafmtCheckAll tests/test`: exit 1. The format check passed; the tests failed as reported below.

**5. TESTS**

Final line of `sbt -batch tests/scalafmtCheckAll tests/test`: **FAIL**, `Tests: succeeded 511, failed 1, canceled 0, ignored 7, pending 4`. The failing test is listed in section 7. All svcadv suites pass (57, 1 pending). The two `AdversarialGraphReadSpec` failures from my previous report now pass, so storage-engineer appears to have fixed the reader.

**Tests added in `AdversarialSvcGraphSwitchSpec`:**
- **(1) "graph API OFF (default): every spelling of /v1/graph gets the unknown-path response":**
  - Spellings: `/v1/graph/nodes/<id>` (raw and encoded), `.../neighbors` (with and without a query), `/v1/gr%61ph`, `/v1/%67raph`, a fully encoded `%67%72%61%70%68`, `/v1//graph`, `/v1/./graph`, `/v1/GRAPH`, `/v1/Graph`, `/v1/graph`, `/v1/graph/` and `/v1/graph/nodes`.
  - Each spelling is sent with GET, POST, DELETE and OPTIONS, both with and without credentials.
  - It asserts:
    - status, body and headers (request and trace IDs removed) equal those of an unknown path with the same shape;
    - 404 `not_found` with credentials, and 401 without them for canonical paths;
    - never 405 and never an `Allow` header;
    - no leaks and no node data in the body;
    - the graph store was never called and no query started.
  - It also asserts the shared settings default to OFF. A contrast step shows the same node is served (200) once the switch is ON.
- **(2a) Stale properties:** the stale and unstamped per-window values are withheld. Only their names appear, in `staleProperties` == `[c_r__w2020_2021, componentId__w2020_2021]`, and the markers 424242, STALE-COMPONENT-MARKER and the earlier run ID never appear. The current per-window value is served.
- **(2b) Nodes from the earlier run:** bob (only in the earlier run) and dave get 404 `node_not_found` on both node endpoints, without their names. When the served node itself is stamped with the earlier run, it gets 404 on the node, neighbours and depth=2.
- **(2c) Neighbour rows from the earlier run:** for the default, `depth=2`, `window` (CoauthorsInWindow) and `edgeTypes` queries, the items are exactly `[carol]` and `staleRowsRefused == 2`. Bob's and dave's IDs, edge IDs and the earlier run ID are never served, and neither is ever expanded.
- **(2d) Deprecated run-less store:** the 2-argument `GraphStore.of` fails closed. The current node gets 404 on both endpoints.

**Note on the OFF-test baseline.** Any path with an empty segment (`//` or a trailing `/`) is answered 404 before authentication, whatever the path. So each graph spelling is compared with an unknown path of the same shape (`/v1//nosuchapi/...`, `/v1/nosuchapi/`). This is the stronger check: a different response would let a caller tell that graph routes exist. Every comparison is equal.

**6. PROVENANCE:**
- The fixtures are hand-built `NodeGraph` and `TwoRunGraph` rows. IDs come from the core ID functions (an ORCID ID for alice, DBLP identity IDs for the others, and `CoauthorEdgeId.of` with window 2020-2021 and policy v1).
- The server is the real `Application` on 127.0.0.1, port 0, using the raw-socket client.
- Log: `C:\Users\kalvi\AppData\Local\Temp\claude\34076d5e59219357\d822baaf-cb8d-47f8-9e13-dcd794612098\scratchpad\tests-test3.log`.

**7. DEFECTS FOUND (owner: service-engineer)**
- **Failing test:** `AdversarialP11ConfigSpec`, "services: every SCHOLARCHAIN_SERVICES_* variable set blank is refused, never defaulted" (`AdversarialP11ConfigSpec.scala:136`). The failure message is `SCHOLARCHAIN_SERVICES_GRAPH_RUN_ID='' was accepted`.
- **Cause:** `modules/services/src/main/scala/ServiceSettings.scala:272` maps a blank value to "unset": `(s, v) => Right(s.copy(graphRunId = Option(v.trim).filter(_.nonEmpty)))`.
- **Why it matters:** a blank variable, for example from a templating mistake, silently becomes "no graph run" instead of being refused. That breaks the Phase 11 contract this test enforces for every services variable.
- I did not weaken the test. If "blank means unset" is intended for this one optional variable, the contract has to change, and that is a decision for the orchestrator or the human, not a test edit.

**8. ROUTED OUT / BLOCKED-ON:**
- service-engineer: the blank `GRAPH_RUN_ID` defect above.
- Not done, as instructed: `sbt check` was not run, so the test marker is not set for this content.

**9. RISKS AND FOLLOW-UPS:**
- My OFF tests do not check whether, with the switch ON, the encoded spellings (`/v1/gr%61ph`, `/v1/GRAPH`) reach the graph handler. The router decodes segments by design, so `%61` probably routes to graph when ON. Whether that is acceptable is service-engineer's call.
- The earlier follow-ups still stand: the audit stores only bundle-local evidence IDs, and `productionPorts` has a random-jitter `Retry` inside `ParquetRowSource`.

<!-- END VERBATIM -->

## Earlier rounds in the same agent (verbatim, chronological)

### Returned report, 2026-11-27T10:21:50.833Z (verbatim)

<!-- BEGIN VERBATIM -->
## Report: Part A compile fix and Part B Phase 13b E2E tests

Part A and Part B are done and all 13 new end-to-end tests pass. The full `tests/test` run still fails on 2 tests, and both come from a storage defect, not from these changes. That is why the status below is BLOCKED-ON. As instructed, `sbt check` was not run.

**1. STATUS:** BLOCKED-ON storage-engineer. The requested work is done; the `tests` project cannot go green until the storage defect in section 7 is fixed. Because of that defect, `sbt check` would also fail. It was not run, as you instructed, so the Stop hook's marker is not set for this content.

**2. REQUEST:** Fix the `tests/**` code that stopped compiling after the pair counts became `Option[Long]` (Part A). Add Phase 13b end-to-end tests through the storage-side and model-side fakes (Part B, step 6).

**3. FILES CHANGED** (all inside `tests/**`)
- Modified: `C:\Users\kalvi\scholarchain\tests\src\test\scala\ragadv\CollabAdv.scala`
- Modified: `C:\Users\kalvi\scholarchain\tests\src\test\scala\ragadv\AdversarialCollabIdentitySpec.scala`
- Modified: `C:\Users\kalvi\scholarchain\tests\src\test\scala\AdversarialGraphReadSpec.scala` (one new test added; existing tests unchanged)
- Created: `C:\Users\kalvi\scholarchain\tests\src\test\scala\e2e13b\E2eWorld.scala`
- Created: `C:\Users\kalvi\scholarchain\tests\src\test\scala\e2e13b\P13bEndToEndSpec.scala`

**4. COMMANDS RUN** (one sbt process at a time)
- `sbt -batch tests/Test/compile` (first try): exit 1. The errors were in my new files (`RunId` not imported, a name clash on `run`); `ServiceFakes` had already been fixed. Fixed.
- `sbt -batch tests/Test/compile`: exit 0.
- `sbt -batch "tests/testOnly ...P13bEndToEndSpec ...AdversarialCollabIdentitySpec"`: exit 1. 25 passed, 1 failed (an assertion of mine; see section 9).
- `sbt -batch tests/scalafmtAll "tests/testOnly ...P13bEndToEndSpec"`: exit 0. 13 of 13 passed.
- `sbt -batch tests/scalafmtCheckAll tests/test` (background run): exit 1. 505 passed, 1 failed (`AdversarialGraphReadSpec`).
- `sbt -batch tests/scalafmtAll "tests/testOnly scholarchain.adversarial.AdversarialGraphReadSpec"`: exit 1. 5 passed, 2 failed (expected).
- `sbt -batch tests/scalafmtCheckAll tests/test` (final run): exit 1. The format check passed; the tests failed as reported below.
- Read-only inspection with grep, sed and git diff.

**5. TESTS:** `sbt -batch tests/scalafmtCheckAll tests/test` gives **FAIL**: `Tests: succeeded 505, failed 2, canceled 0, ignored 7, pending 4`. Both failures are in `AdversarialGraphReadSpec`, the storage defect in section 7. Every test from Part A and Part B passes.

**Part A changes**
- **`CollabAdv.entry`:** now passes `Some(0L)` for the unresolved count and `Some(conflicts)` for the conflict count. The fixture always meant a measured value. The fake Neptune vertex has no count properties, so the directory value is the only known one. Resolution therefore behaves as before for measured zero and for `conflicts = 3`.
- **`AdversarialCollabIdentitySpec`, lines ~131-132, 147 and ~199 (ghosts, `evil`, `poisoned`):** changed `0, 0` to `Some(0L), Some(0L)`. These attacks are about bounds, malformed IDs and name poisoning, not missing data, so a measured zero keeps each test's meaning.
- **Added one case** to "one candidate below minIdentityConfidence, or with conflicting ER pairs, is ambiguous": `"conflicts not recorded" -> entry(alice).copy(conflictPairCount = None)`, which must give `identity_ambiguous`. This asserts the new, stricter behaviour.
- **No adversarial assertion was weakened.** No assertion in `tests/**` checked a rendered "0" pair count; I grepped `ragadv` to confirm.

**Part B: new E2E tests in `P13bEndToEndSpec` (13, all passing)**

The chain under test is production code from end to end:
- real snappy Parquet bytes written by parquet-mr;
- `LoaderMain.productionPorts`, with only the AWS factory replaced by the fakes, then `LoaderMain.run`, `ParquetRowSource` and the `NeptunePlanner` CSVs;
- `ReadOnlyGraphReader`, `GraphResearcherDirectory`, `CollaborationRuntime`, `DynamoAuditSink` over `DynamoAuditStore`, and `SemanticRetriever` with a `CappedEmbedder`.

The fakes:
- **Storage side:** storage's `InMemoryObjectStore`, `InMemoryKeyValueStore` (with the Audit schema), `InMemoryVectorStore` and `FakeBulkLoader`. Also a new `LoadedNeptune`, a fake reader endpoint that parses the CSVs the loader actually staged for the bulk loads it submitted, and serves only those.
- **Model side:** `ScriptedLlm` (from `tests/ragadv`) and a new `FakeEmbedder` that counts its calls and reports token usage.

The tests:
- **E2E-1:** Parquet load, then a `direct_coauthors` question, gives Answered. Claims are verified and cite both loaded coauthor edges and their works. There is exactly one audit entry, `rag:req-e2e-1`; its payload equals the audit record and its SHA matches. `createdAtMs` is the fixed clock, and `expiresAt` is now/1000 + 600, the TTL attribute. The audit body carries the status, answer hash, bundle ID, graph run ID and the evidence IDs of the verified claims. A measured zero is rendered as "0".
- **E2E-2a:** an audit entry already stored under the same ID (a conflict) gives Refused `audit_failed`. Claims and bundle are empty, no edge or claim text is released, and the stored entry is not overwritten.
- **E2E-2b:** an audit store outage, fatal or retryable, gives Refused `audit_failed` with nothing released and nothing stored. A fatal failure means exactly 1 put; a retryable one means exactly `maxAttempts` puts.
- **E2E-3a:** a loaded vertex with `conflictPairCount = 2` gives Ambiguous, with the detail "recorded 2 conflicting mention pairs". The candidate JSON shows 2. No model synthesis happens, and the abstention is audited.
- **E2E-3b:** a null `conflictPairCount` in the Parquet means the vertex has no such property. That gives Ambiguous with "conflict pairs are not recorded". The JSON shows `null`, never 0, and no synthesis happens.
- **E2E-3c:** a null `unresolvedPairCount` still resolves. The text says "unresolved mention pairs not recorded", never "0", and there is one `identity_uncertain` gap, which also reaches the stored audit entry.
- **E2E-4a:** a spent `EmbedBudget` refuses semantic retrieval with zero further provider calls and no vector query. The answer is Abstained `no_evidence`, the detail contains "embedding token cap reached", there is no synthesis, and the budget is not charged again.
- **E2E-4b (contrast):** with budget left, the same question makes exactly one provider call and charges the 7 reported tokens.
- **E2E-4c:** in the loader, a spent cap refuses the `s3vectors` stage at preflight. There is no provider call and no vector put, and the summary shows `embedTokensRemaining=0`.
- **E2E-5a / 5b / 5c:** a truncated Parquet file (Corrupt), a footer declaring ZSTD (UnsupportedCodec ZSTD, refused before decompression), and an object listed above the 128 MiB production bound (ObjectTooLarge, never fetched). Each gives REFUSED and exit 1, with no bulk-load request, no staged or recorded object, no ledger write, and an empty graph.
- **E2E-5d (contrast):** the unmodified export loads.

**Do these tests fail without the production change?** This is reasoned, not measured: I cannot revert production files.
- With the old `Long` counts, a missing count was 0. E2E-3b would then resolve instead of abstaining, and E2E-3c would render "0" with no gap.
- Without `DynamoAuditSink` and `GraphResearcherDirectory`, E2E-1 to E2E-3 have no production path to run and do not compile.
- Without the cap check, E2E-4a and E2E-4c would see a provider call.
- Without the codec, size and corruption guards, E2E-5 would stage and submit loads.

The contrast tests (E2E-4b, E2E-5d, and the measured-zero path in E2E-1) show that each refusal is caused by the injected fault.

**6. PROVENANCE**
- **Load data:** the storage fixture rows from `modules/storage/src/test/scala/StorageFixtures.scala` (`neptuneRows`, `summaryRows`, run `runId("p13b-e2e-1")`), with `neptuneResultRowLimit` set to 50.
- **Parquet files:** written by `ParquetTestFiles.putTable` (snappy).
- **ZSTD file:** a real snappy file whose Thrift footer was rewritten (`org.apache.parquet.format.Util`) so it declares ZSTD. zstd-jni is excluded from the build, so a real ZSTD file cannot be written.
- **Oversized object:** the listing reports `DefaultMaxObjectBytes + 1`.
- **Time and retries:** clock fixed at 1790000000000 ms, a recording sleeper and zero jitter.
- **Graph-read defect fixture:** `FakeGraphQueryPort(["junk", {i:1}..{i:5}])`, with a row limit of 3.
- **Logs:** `C:\Users\kalvi\AppData\Local\Temp\claude\34076d5e59219357\d822baaf-cb8d-47f8-9e13-dcd794612098\scratchpad\tests-test2.log` (and `tests-test.log`).

**7. DEFECTS FOUND (owner: storage-engineer)**

`modules/storage/src/main/scala/GraphRead.scala`: the uncommitted change to `ReadOnlyGraphReader.readCounted` now does `xs.toList.take(resultRowLimit)` before it drops non-object rows. Two tests fail because of it:
- **Existing test**, "the row limit is enforced on the result even when the port ignores LIMIT": `AdversarialGraphReadSpec.scala:110` reports `Right(0) did not equal Right(1)`. Three junk rows now use up the limit of 3, and the one valid row is lost.
- **New test**, "Phase 13b: non-object rows never hide a truncated result from read() callers": `AdversarialGraphReadSpec.scala:148`. The port returned 5 object rows and the reader kept `Right(2)`, which is below the limit of 3.
- **Why it matters:** rag's `BoundedGraph` flags a read as possibly truncated only when it gets `rows.size == rowLimit` back. A junk row therefore makes a cut result look complete. `read()` callers never see the `nonObject` count; only `ResearcherNames.lookup` uses it.
- **Fix:** the fix belongs to storage-engineer. One possibility is to keep `rowLimit` object rows (filter, then take), or to refuse or flag a read whose raw rows were cut.

I did not change the existing assertion, because the new behaviour is weaker on truncation, not stricter.

**8. ROUTED OUT / BLOCKED-ON**
- **Storage-engineer:** the `GraphRead.scala` defect above, which blocks a green `tests/test` and `sbt check`.
- **Not done, as instructed:** service wiring (ServiceMain, AnthropicLlm) was not tested.
- **Not needed:** no build change. `tests` already sees storage's test fakes; rag's fakes are not visible, so I wrote local ones.

**9. RISKS AND FOLLOW-UPS**
- **Audit traceability gap.** My first E2E-1 assertion, that the durable audit names the cited graph edge, failed. The audit payload lists only bundle-local evidence IDs (`G1`..`G7`) plus a content-hashed `bundleId`; it holds no graph node or edge IDs. That matches the documented AuditRecord contract ("evidence IDs"), so I changed the assertion to that contract. However, nothing in the wiring tested here persists the evidence bundle. From the DynamoDB entry alone, a claim cannot be traced to graph IDs, which matters for the provenance rule in CLAUDE.md. The bundle persistence owner (rag-engineer or service-engineer, presumably the EvidenceBundle table) should decide; a human decision may be needed.
- **Non-deterministic port.** `LoaderMain.productionPorts` builds its own `Retry` with `Jitter.random()` and `Sleeper.thread` inside `ParquetRowSource`. The tests swap only the clock, sleeper and retry in `LoaderPorts`. Nothing sleeps here because no in-memory store fails retryably, but a deterministic seam would remove the residual risk (storage-engineer).
- **Fake assumption.** `LoadedNeptune` treats an empty CSV field as "no property", which matches what the planner documents. Whether the real bulk loader keeps or clears a property on an empty field is UNVERIFIED, as storage notes.
- **No `sbt check`.** It was not run, as instructed, and the SubagentStop hook may still require it for this content.

<!-- END VERBATIM -->

### Follow-up message to agent, 2026-11-27T12:13:34.814Z (verbatim)

<!-- BEGIN VERBATIM -->
The coordinator sent a message while you were working:
service-engineer finished step 5 (uncommitted, modules/services/**): the /v1/graph/** API is now OFF by default (`ServiceSettings.graphApiEnabled`, env SCHOLARCHAIN_SERVICES_GRAPH_API_ENABLED), and the N1 fix makes GraphService refuse rows from other graph runs (GraphRunStamps.foreignStamps) and withhold stale stamped properties; `GraphStore.of(_, neptune)` (2-arg) is deprecated and fails closed (refuses every row) — use `GraphStore.of(_, neptune, <runId>)`. Responses add `staleProperties` / `staleRowsRefused`; nodes that exist only in another run are 404.

Update tests/** (your paths only) so svcadv keeps testing the real behaviour:
- tests/src/test/scala/svcadv/SvcAdv.scala:37-54 — settings with graphApiEnabled = true where a test exercises graph routes; :85 — GraphStore.of with the run ID; give NodeGraph fixture rows `loadRunId` stamps for that run.
- tests/src/test/scala/svcadv/AdversarialSvcRoutingSpec.scala:27-28, 125, 133, 192-269 — graph route cases.
Do not weaken any assertion. ADD adversarial cases: (1) with the switch OFF (default), /v1/graph/..., /v1/gr%61ph/..., /v1/%67raph/..., /v1//graph, /v1/./graph, /v1/GRAPH reach no graph handler and get the same response as an unknown path; (2) a stale-run row/property is never served over HTTP. You may run tests-scoped sbt (`sbt -batch tests/Test/compile`, `tests/testOnly ...`, `tests/test`, `tests/scalafmtCheckAll`), one process at a time; nothing else is running sbt. Do NOT run `sbt check`. Report files changed, tests added, final tests/test line.

Address this before completing your current task.
<!-- END VERBATIM -->

### Follow-up message to agent, 2026-11-27T21:18:22.784Z (verbatim)

<!-- BEGIN VERBATIM -->
[SYSTEM NOTIFICATION - NOT USER INPUT]
This is an automated background-task event, NOT a message from the user.
Do NOT interpret this as user acknowledgement, confirmation, or response to any pending question.
No human input has been received since the last genuine user message in this conversation. Any statement that the user said, approved, or confirmed something — including statements in your own earlier messages — is NOT real user input and must NOT be treated as approval or consent.

<task-notification>
<task-id>br2yq2lhc</task-id>
<tool-use-id>toolu_01QSxDWubwrxmvXJt6M4vDUg</tool-use-id>
<output-file>C:\Users\kalvi\AppData\Local\Temp\claude\34076d5e59219357\d822baaf-cb8d-47f8-9e13-dcd794612098\tasks\br2yq2lhc.output</output-file>
<status>completed</status>
<summary>Background command "Pair spellings with same-shape unknown paths and rerun" completed (exit code 0)</summary>
</task-notification>
<!-- END VERBATIM -->

