# Phase 11b repair round 1: rag-engineer (C-F1, C-F2 rag part)

rag-engineer, delivered 2026-11-26T00:13:45.137Z (UTC). Transcribed: extracted mechanically from the agent's SubagentHandback call in the Phase 11b session transcript, and reproduced exactly between the rules below. Not byte-verified against an agent-written original; the agent wrote no file. SHA-256 of the body (UTF-8, between the rules, excluding the newline after each rule): `8b9781f0fb1b581893251e804d6f66d08384528dcb6c26ab334f472d370aa8e2`.

---
1. **STATUS:** BLOCKED-ON. The rag repair is implemented and the rag suite passes (226 of 226). The repository `sbt check` exits 1, and every failure comes from test fakes I don't own. Those fakes don't emit the new storage stamp columns, so the runtime now refuses their rows, as specified. Owners: test-engineer (`tests/**`) and service-engineer (`modules/services/src/test/**`).

2. **REQUEST:** Phase 11b repair round 1. Repair the rag part of C-F1 and C-F2: refuse graph rows and per-window metrics from other graph runs, failing closed, and record a stale-data gap for each, following storage's handoff rules B and C.

3. **FILES CHANGED** (all inside `modules/rag/**`):
   - Modified `C:\Users\kalvi\scholarchain\modules\rag\src\main\scala\GraphAccess.scala`
     - New `StaleCodes` object. `ReadResult` gains `stale: Int = 0`.
     - New `BoundedGraph.readCurrent(t, params, runId)`. It keeps a row only when `GraphRunStamps.foreignStamps(t, row, runId)` is empty, counts the refused rows, and records one `stale_graph_data` gap per read in `staleGaps`.
     - New enum `MetricRefusal` (`Stale`, `Malformed`).
     - `GraphDecode.metric` now takes `runId` and uses `GraphRunStamps.currentProperty`. The vertex `loadRunId` no longer counts as freshness for per-window properties.
   - Modified `C:\Users\kalvi\scholarchain\modules\rag\src\main\scala\Agents.scala`
     - `GraphLookups`: `researcher`, `coauthors` and `work` read through `readCurrent`. `coauthors` returns a new `CoauthorList(rows, truncated, stale, step)`.
     - Path search: stale rows are never traversed. Any refusal adds a reason and marks the search incomplete, so no path, no absence of a path and no shortest-length claim rests on stale rows.
     - `joint_publications` facts and the `coauthors_listed` count use current rows only. The count's note says "NOT complete" when rows were refused.
     - `atInstitution`: `AffiliationsOf` reads go through `readCurrent`. Refused rows give no affiliation fact and are not counted, and the count's note says so.
     - Community and ranking scopes treat refused rows as incomplete.
     - Metrics: a stale property gives no fact (not even "not stored"), only a `stale_metric` gap.
   - Modified `C:\Users\kalvi\scholarchain\modules\rag\src\main\scala\Resolver.scala`: the vertex check, `CoauthorsOf` and `AffiliationsOf` all use `readCurrent`. Candidate context shows only current-run rows.
   - Modified `C:\Users\kalvi\scholarchain\modules\rag\src\main\scala\Runtime.scala`: the bundle gaps now include `graph.staleGaps`.
   - Created `C:\Users\kalvi\scholarchain\modules\rag\src\test\scala\StaleRunSpec.scala` (9 feature tests).
   - Modified `C:\Users\kalvi\scholarchain\modules\rag\src\test\scala\CollabFixture.scala`, `CollabRepairSpec.scala` and `CollabRuntimeSpec.scala` (details under TESTS).

4. **COMMANDS RUN:**
   - `sbt -Dsbt.supershell=false "rag/scalafmtAll" "rag/testOnly scholarchain.rag.StaleRunSpec"` (before the fix, first try): exit 1. It was a compile error in my own spec (wrong import of `CoauthorEdgeId`), which I fixed. This is not the fail-before evidence.
   - Same command (before the fix): exit 1, 9 of 9 failed. Log: `C:\Users\kalvi\AppData\Local\Temp\claude\34076d5e59219357\ac348c43-04fa-425a-8bf7-8b9c1bbbece1\scratchpad\rag-before.log`
   - `sbt -Dsbt.supershell=false "rag/scalafmtAll" "rag/test"` (after the fix, first try): exit 1, a test compile error. `CollabRuntimeSpec` called the old 3-argument `GraphDecode.metric`, so I updated that test.
   - Same command again: exit 0, 226 succeeded, 0 failed. Log: `C:\Users\kalvi\AppData\Local\Temp\claude\34076d5e59219357\ac348c43-04fa-425a-8bf7-8b9c1bbbece1\scratchpad\rag-after.log`
   - `sbt -Dsbt.supershell=false check` at the repo root, started in the foreground: the harness moved it to the background after 180 s. I waited for it to finish: exit 1. Log: `C:\Users\kalvi\AppData\Local\Temp\claude\34076d5e59219357\ac348c43-04fa-425a-8bf7-8b9c1bbbece1\scratchpad\sbt-check-rag.log`
   - I also ran read-only grep, awk and git status commands.

5. **TESTS:**
   - **Fail before** (`rag-before.log`): `Tests: succeeded 0, failed 9`. Key lines:
     - F1, A–B edge: the bundle listed `joint_publications of rid:orcid:0000-0002-1825-0097 and rid:sc:7355… (Fatima) in 2018-2019: 1 [G5]` and `coauthors_listed … 3`.
     - F1, path: `shortest_path … path_length … 1`, `path_exists … true`.
     - F1, stale coauthor vertex: `facts(a).exists(joint_publications with bruno) was true (StaleRunSpec.scala:106)`.
     - Work: `title of work:dblp:conf/fixture/W4 … [G6]` was present.
     - Institution: `aff.exists(… bruno.rid) was true edge (StaleRunSpec.scala:144)`.
     - Resolver: `List("Westfield University (inst:ror:04west0000)") was not empty`.
     - F2: `facts(a).exists(distinct_coauthors … alice) was true R1 (StaleRunSpec.scala:179)`, and the null-with-current-stamp case gave `… was true (StaleRunSpec.scala:197)`.
     - F2, component: the "different connected components" `path_exists false` fact was present.
   - **Pass after** (`rag-after.log`): all 9 `StaleRunSpec` tests pass, and the rag suite passes 226 of 226.
   - **The 9 tests** (FixtureNeptune behind the real `ReadOnlyGraphReader`; request run R2 = `CollabFixture.run`, foreign run R1 = `run:000…0`):
     1. The reviewer's F1 case: an R1 edge Alice–Fatima in 2018-2019, with Fatima current and with Fatima stale. No fact or verified claim rests on the edge ID or on Fatima, `coauthors_listed`=2 ("NOT complete"), and a `stale_graph_data` gap is recorded.
     2. Path: through R1's edge directly, and through an R1 Bruno–Goran shortcut. No hop, `shortest_path`, `path_length=1` or `path_exists` fact; `path_search_incomplete` and a stale gap are recorded.
     3. A current edge to a coauthor vertex of R1: the whole row is refused.
     4. Work: an R1 W4 vertex gives no title or year fact and a gap, with a current-run control.
     5. Institution: an R1 affiliation edge and an R1 institution vertex. Neither gives a fact or is counted (count 1 and 0, with a note), and a gap is recorded, with a control count of 2.
     6. Resolver: candidate context drops R1 affiliations and coauthors.
     7. F2: `c_r__w2020_2021` stamped R1, unstamped, or blank under R2. It is not reported, a `stale_metric` gap is recorded, and the other metrics are still reported.
     8. F2: a current stamp with a null value gives no "not stored" fact, only a gap.
     9. F2: a stale `componentId` never proves "no path".
   - **Existing rag tests changed** (no assertion weakened):
     - `CollabFixture.FixtureNeptune`: it now emits every `runStamps` column for `ResearcherById`, `WorkById`, `CoauthorsOf`, `CoauthorsInWindow` and `AffiliationsOf`, plus `P__loadRunId` next to each metric property, as storage's planner writes them. `staleIds` now stamps that researcher's rows and properties as R1, matching storage's shape. I added knobs for the new tests (`extraEdges`, `staleEdges`, `staleWorks`, `staleAffiliationsOf`, `staleInstitutions`, `propStamps`, `propValues`). Without the stamps, every fixture row would now be refused.
     - `CollabRepairSpec.NonResearcherCoauthor`: the injected rows now carry current-run stamps. This keeps the test refusing them for the non-researcher ID, which is its purpose, instead of passing trivially as stale. Assertions are unchanged.
     - `CollabRuntimeSpec`, test "fixture: edge IDs, evidence and metrics follow the storage contracts": `GraphDecode.metric` gained `runId`. I added a current stamp so the type check is still reached, and strengthened the assertion from `.isLeft` to `Left(MetricRefusal.Malformed(_))`.
   - **Repository `sbt check`:** FAIL, exit 1, `[error] Total time: 937 s (0:15:37.0)`. Per-suite totals in log order:
     - 375, 64, 401, 65, 137, 81 (storage) and 226 (rag), each with 0 failed; then 58 with 0 failed.
     - services: 105 succeeded, **6 failed**.
     - tests: 402 succeeded, **74 failed**, 7 ignored, 4 pending.
   - **Cause of the failures:** the log shows, for example, `directory candidates for 'Alice Archer' are not usable: vertex rid:orcid:0000-0002-1825-0097 is not from graph run run:5a58291a…`, 13 times. The fakes return `ResearcherById` rows without the `researcherLoadRunId` column (and also lack the edge and property stamps), so storage rule B refuses them, and the answers abstain with `identity_not_found`. In storage-engineer's run on the same tree, before this change, these suites passed (services 111, tests 476).

6. **PROVENANCE:**
   - Findings: `docs/agent-runs/phase-11/review-report-c-storage-rag.md` lines 16-48.
   - Handoff: `docs/agent-runs/phase-11b/repair-r1-storage-engineer.md`, section "Handoff for rag-engineer" A, B and C. API: `QueryTemplate.runStamps`, `GraphRunStamps.foreignStamps`, `currentProperty` and `propertyStamp`.
   - No model was called: `FakeLlm` and `ScriptedFake` are deterministic stubs. Fixtures are the `CollabFixture` synthetic graph plus planted R1 leftovers. Prompt versions are unchanged (the registry test passes). No AWS calls.
   - Code: working tree on `main` at HEAD 959f7d6 plus uncommitted changes.
   - New gap reason codes: `stale_graph_data` (`StaleCodes.Row`, a row refused for a foreign, missing, null or blank stamp column; one per read) and `stale_metric` (`StaleCodes.Metric`, a per-window property whose own stamp is not the request run, or a current stamp with no value).

7. **ROUTED OUT:**
   - **test-engineer:** the `tests/**` fakes need the storage stamp columns. They are `tests/src/test/scala/ragadv/CollabAdv.scala` (`AdvNeptune`: `researcherNode`, coauthor rows, `WorkById`, `AffiliationsOf`) and the wrappers that use it in `p11adv`. The 74 failing tests are in these suites (exact names are in the log via `*** FAILED ***`):
     - AdversarialCollabVerificationSpec (11)
     - AdversarialCollabIdentitySpec (10)
     - AdversarialCollabModelOutputSpec (23)
     - AdversarialCollabBudgetSpec (6)
     - AdversarialCollabInjectionSpec (4)
     - AdversarialCollabAllowlistSpec (1)
     - AdversarialCollabAuditSpec (1)
     - AdversarialP11RuntimeSpec (4)
     - AdversarialP11FaultSpec (4)
     - AdversarialP11SentenceBypassSpec (10)
   - **service-engineer:**
     - `modules/services/src/test/scala/ServiceFakes.scala` (`FakeGraph`) needs stamp columns and `P__loadRunId` properties. It causes 6 failures: Repair2Spec (R2-2), Repair1Spec (MINOR-7), EvidenceExplainSpec (full lifecycle), GateConditionsSpec (condition 4), and QueryApiSpec (sync and async query).
     - Separately, `GraphService` decodes the same templates without checking stamps (storage's follow-up).

8. **BLOCKED-ON:**
   - `sbt check` cannot pass until test-engineer updates `tests/**` fakes and service-engineer updates `ServiceFakes.scala`. Evidence: the `sbt-check-rag.log` path above; the failing suites are listed at its lines 5835-5858.
   - The Stop-hook marker was not recorded, both because the check failed and because of the known move to the background.

9. **RISKS AND FOLLOW-UPS:**
   - **Search and counts fail closed.** Any refused row in a path frontier makes the search incomplete, so no negative path is stated. Lists with refusals are marked NOT complete. Because the loader never deletes, stale elements build up across re-runs, and negative and complete answers will degrade until the human decides to remove stale data (a data-destruction escalation).
   - **Counts are still emitted.** `coauthors_listed` and `coauthors_at_institution` are still given over current rows, with a "NOT complete" or "may be low" note and a gap. Human decision: should a count be suppressed entirely whenever rows were refused?
   - **Graphs loaded before storage's change have no property stamps**, so every per-window metric becomes a `stale_metric` gap until the graph is reloaded. Row stamps are not affected, because vertices and edges already carry `loadRunId`.
   - **Gap details carry a stored string.** `stale_metric` passes through storage's reason, which contains the stored stamp. I pass it through `Redact.short(…, 200)`, which strips control characters but still echoes the bounded text. This relates to C-F3's untrusted-text concern. `stale_graph_data` details name only the template, the parameters and the stamp column names.
   - **Out of scope:** null survival of base vertex and edge properties, which storage flagged. The R-1, RR2-F1 and RR2-F2 findings were not touched.
---
