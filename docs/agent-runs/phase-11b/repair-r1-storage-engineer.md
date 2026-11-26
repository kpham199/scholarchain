# Phase 11b repair round 1: storage-engineer (C-F1, C-F2 storage part)

storage-engineer, delivered 2026-11-25T23:44:50.986Z (UTC). Transcribed: extracted mechanically from the agent's SubagentHandback call in the Phase 11b session transcript, and reproduced exactly between the rules below. Not byte-verified against an agent-written original; the agent wrote no file. SHA-256 of the body (UTF-8, between the rules, excluding the newline after each rule): `b6d57e12b82687b3555e1004018e74e89d36f7914b880fe3b5863577e09cf869`.

---
1. **STATUS:** COMPLETE. `sbt check` passed with exit 0. The harness moved it to the background after 180 s, so the Stop-hook marker was probably not recorded. This is the known issue you described. I did not try to work around it.

2. **REQUEST:** Phase 11b repair round 1. Fix the storage part of C-F1 (every read template returns run stamps for each edge and endpoint vertex) and of C-F2 (a null or missing per-window metric in R2 can never be read as current under R2). No delete path and no change to `core`.

3. **FILES CHANGED** (all inside `modules/storage/**`):
   - Modified: `C:\Users\kalvi\scholarchain\modules\storage\src\main\scala\GraphRead.scala`
     - `QueryTemplate` gains a third field, `runStamps: List[String]`.
     - Every template now returns the stamp columns.
     - New object `GraphRunStamps`.
   - Modified: `C:\Users\kalvi\scholarchain\modules\storage\src\main\scala\Neptune.scala`
     - The `vertex_properties` rendering now writes one stamp property per value property.
     - A table with a column that collides with a stamp name is refused.
     - The doc comment is updated.
   - Created: `C:\Users\kalvi\scholarchain\modules\storage\src\test\scala\GraphRunStampSpec.scala`
   - Created: `C:\Users\kalvi\scholarchain\modules\storage\src\test\scala\NeptuneRunStampSpec.scala`
   - Nothing was deleted.
   - The other changes in `git status` (`entity-resolution`, `spark`, `docs/agent-runs/phase-11b/`) were already there before this run, and I did not touch them.

4. **COMMANDS RUN:**
   - `sbt -Dsbt.supershell=false "storage/testOnly scholarchain.storage.GraphRunStampSpec scholarchain.storage.NeptuneRunStampSpec"` (before the fix): exit 1. Log: `C:\Users\kalvi\AppData\Local\Temp\claude\34076d5e59219357\ac348c43-04fa-425a-8bf7-8b9c1bbbece1\scratchpad\before.log`
   - `sbt -Dsbt.supershell=false "storage/scalafmtAll" "storage/testOnly ...same two specs..."`: exit 1. One assertion in my own test was wrong: it expected `Right(None)` for the missing-row case under the "empty field clears" reading, but the code correctly returns `Left` (stale), because a missing row writes nothing that could clear the old value. I corrected the test. Log: `...\scratchpad\after.log`
   - `sbt -Dsbt.supershell=false "storage/scalafmtAll" "storage/test"`: exit 0, 81 of 81 passed. Log: `...\scratchpad\after2.log`
   - `sbt -Dsbt.supershell=false check` from the repository root, started in the foreground and moved to the background by the harness (task bvga0lopq): exit 0.
   - I also ran some read-only grep, tail and git commands.

5. **TESTS:** `sbt check` from the repository root: **PASS**, exit 0.
   - It ended with `[success] Total time: 941 s (0:15:41.0)` and `[info] markTestRun: formatting, compilation and all tests passed.`
   - Per-suite totals, in log order: 375, 64, 401, 65, 81 (storage), 137, 217, 58, 111, and 476 (tests: 476 succeeded, 7 ignored, 4 pending). Every suite had 0 failed.
   - Log: `C:\Users\kalvi\AppData\Local\Temp\claude\34076d5e59219357\ac348c43-04fa-425a-8bf7-8b9c1bbbece1\scratchpad\sbt-check.log`
   - **Failing before the fix** (`before.log`, `Tests: succeeded 0, failed 5`). Key lines:
     - `C-F1: every template returns the loadRunId ... *** FAILED ***` with `"MATCH (w:Work)-[e:PUBLISHED_IN]->(v:Venue) ... RETURN id(v) AS venueId, v.name AS name, id(e) AS edgeId LIMIT $limit" did not contain "e.loadRunId AS edgeLoadRunId"`
     - `C-F1: the reader passes the stamp columns through unchanged ... *** FAILED ***`
     - `C-F2: every vertex-property value column has its own run stamp column ... *** FAILED ***` with `List(":ID", ":LABEL", "componentId__w2020_2021:String", "componentSize__w2020_2021:Long", "loadRunId:String") did not contain "componentSize__w2020_2021__loadRunId:String"`
     - `C-F2 (KeepsOld) ... *** FAILED ***` with `None did not contain "run:653e..." ...and keeps R1's stamp`. The assertion just before it passed. That assertion says R1's value survives on a vertex whose `loadRunId` is R2, which is exactly the bug in the finding.
     - `C-F2 (Clears) ... *** FAILED ***` with `currentFor(g, r1, componentId__w2020_2021, R2).isDefined was false`
   - **Passing after the fix** (`after2.log`, storage suite 81 of 81): the 3 GraphRunStampSpec tests and the 5 NeptuneRunStampSpec tests all pass. The extra tests cover the decoder, `currentProperty` and the collision refusal.
   - Only fakes were used: `FakeGraphQueryPort`, plus an upsert-only property store inside the test that applies the planner CSVs under both readings of an empty field. No endpoint was contacted.

6. **PROVENANCE:**
   - Findings: `docs/agent-runs/phase-11/review-report-c-storage-rag.md` lines 16-48.
   - AWS documentation: https://docs.aws.amazon.com/neptune/latest/userguide/bulk-load-tutorial-format-opencypher.html
     - A typed column such as `age:Int` "would then have to contain either an integer or an empty value in every row".
     - Property names cannot contain space, comma, CR or LF, so `__` is allowed.
     - The page does not say what an empty field does to an existing property. That stays UNVERIFIED, and the design does not depend on it.
   - Code version: working tree on `main`, HEAD 959f7d6, plus the uncommitted changes. No models, datasets or AWS calls were used.

**Handoff for rag-engineer (the stable shape to check against)**

**A. Template result columns (C-F1).** `QueryTemplate.runStamps` lists them in this exact order:

| Template | Stamp columns |
|---|---|
| ResearcherById | `researcherLoadRunId` (= `r.loadRunId`) |
| WorkById | `workLoadRunId` (= `w.loadRunId`) |
| CoauthorsOf | `edgeLoadRunId` (`e`), `researcherLoadRunId` (`r`, the queried researcher), `coauthorLoadRunId` (`c`) |
| CoauthorsInWindow | same three as CoauthorsOf |
| CoauthorEdgeById | `edgeLoadRunId`, `aLoadRunId`, `bLoadRunId` |
| WorksOf | `edgeLoadRunId`, `researcherLoadRunId`, `workLoadRunId` |
| AuthorsOfWork | `edgeLoadRunId`, `researcherLoadRunId`, `workLoadRunId` |
| VenueOfWork | `edgeLoadRunId`, `workLoadRunId`, `venueLoadRunId` |
| AffiliationsOf | `edgeLoadRunId`, `researcherLoadRunId`, `institutionLoadRunId` |

All existing columns and aliases are unchanged. `researcher` and `work` are still returned as whole nodes, and `~properties.loadRunId` is still inside them. The test asserts that every variable bound in each template's MATCH clause has a stamp.

**B. Row rule.** Refuse a row unless `GraphRunStamps.foreignStamps(template, row, run.runId.value)` is empty.
- That means every stamp column must be a non-blank JSON string exactly equal to the run ID.
- Missing, null, blank, non-string or differently cased values count as foreign (fail closed).
- This applies to `coauthors()`, the path search (which uses CoauthorsInWindow), `work()` (`workLoadRunId`), `atInstitution` (AffiliationsOf: both edge and institution) and Resolver's CoauthorsOf and AffiliationsOf reads.
- A refused row should become a stale-data gap. No fact, count or path may rest on it.

**C. Property rule (C-F2).** For a vertex-property value `P` written from a `vertex_properties` table:
- `P` is `<column>__w<start>_<end>` for windowed tables, for example `c_r__w2018_2019`, and `<column>` for global tables.
- Its own stamp property is `P__loadRunId` (`GraphRunStamps.propertyStamp(P)`, suffix `GraphRunStamps.PropertySuffix = "__loadRunId"`).
- Use `GraphRunStamps.currentProperty(nodeProps, P, run.runId.value)`:
  - `Right(Some(v))`: current, so use `v`.
  - `Right(None)`: not stored.
  - `Left(reason)`: stale, or a stamp with no value. Never use the value. Treat it as not stored in this run and record a stale-metric gap.
- The vertex `loadRunId` alone must no longer be treated as the freshness of these properties. This replaces the assumption at GraphAccess.scala:188-191 and Agents.scala:29/121-123.

**New load properties.** These are storage-owned CSV output only. There is no new input column and no change to `core`.
- For every value property `P` of every `vertex_properties` table, the planner writes `P__loadRunId:String` immediately after `P` in the header.
- It is filled with the run ID when the rendered `P` field is non-empty, and left empty otherwise. That covers a null cell, a non-finite double, an empty string, and a vertex or window row missing from this run.
- In the fixture this gives `componentId__w2020_2021__loadRunId` and `componentSize__w2020_2021__loadRunId`. Real exports get one per metric column per window.
- The existing `loadRunId` columns on vertices and edges are unchanged.
- New refusal: a `vertex_properties` table that has a column named `loadRunId`, or a column ending in `__loadRunId`, gets `TableInvalid`.

**Why per-property stamps rather than one stamp per window suffix:**
- **Null values:** a single per-window stamp written in the row would still put R2's stamp next to a null metric whose R1 value survived. A per-property stamp is written only when that value is written.
- **Several tables:** two `vertex_properties` tables can share a window suffix on the same label. A shared stamp would be overwritten by whichever loaded last.
- **Dropped columns:** a column dropped from the schema keeps its old stamp, so the old value reads as stale.
- **Empty-field handling:** the scheme holds whether the bulk loader keeps or clears a property on an empty field. Both readings are tested.
- **Cost:** twice as many property columns in vertex-property files.

7. **ROUTED OUT:**
   - rag-engineer: apply rules B and C in Agents.scala (`researcher`, `coauthors`, `work`, the path search, `atInstitution`), in Resolver.scala, and in `GraphDecode.metric`. Add the rag tests: a fake edge with a foreign `loadRunId`, and a per-window stamp.
   - test-engineer: the `tests/**` fakes (CollabAdv `staleIds`, AdvNeptune, any graph fixtures) do not yet emit the new stamp columns. They will need to once rag enforces the rules.
   - service-engineer (possible follow-up): `GraphService` decodes the same templates without checking stamps.

8. **BLOCKED-ON:** none.

9. **RISKS AND FOLLOW-UPS:**
   - **Base vertex and edge properties have the same null-survival risk** (Neptune.scala:69). Examples are a work `title` or an edge's `firstCollaborationYear` that is null in R2 under a vertex or edge `loadRunId` of R2. The repair covers only `vertex_properties` (the scope of F2). Decide whether to extend per-property stamps to vertex and edge files.
   - **Data loaded before this change has no property stamps.** Under rule C every such per-window metric reads as stale or unstamped. That is fail-closed, but metrics disappear until a graph is reloaded.
   - **Stale elements still accumulate in Neptune.** Physically removing them is a data-destruction decision for the human, and no delete path was added.
   - **The empty-field semantics of the openCypher loader remain UNVERIFIED against the live service.** The design is correct under either reading.
   - **Stop-hook marker:** `sbt check` was moved to the background after 180 s, so the marker was probably not recorded. This is the known harness issue. Exit code, totals and log path are above.
---
