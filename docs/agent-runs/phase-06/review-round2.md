# Phase 6 code review, round 2 (after repairs)

Author: code-reviewer (returned message). Filed verbatim by the orchestrator on 2026-11-22 under the human-owned docs/agent-runs/** rule; extracted mechanically from the subagent transcript (a0ad2976ca0dc8cda/03-handback.md), message timestamp 2026-11-22T04:14:09Z UTC. Nothing below the rule was edited.

---

## Phase 6 Spark re-review (fixes to F1-F22)

Every claimed fix is in the code. Every re-test you asked about is solid. Five small issues remain (N1-N5, all minor or nit) and none blocks the gate. **Verdict: APPROVE** (recommendation only; the human decides).

1. **STATUS:** COMPLETE

2. **REQUEST:** Re-review of spark-engineer's repairs to my Phase 6 findings in `C:\Users\kalvi\scholarchain\modules\spark\**`, including the new `CommunityConvergenceSpec.scala`, the xxhash64 change and the JSON typing change. I did not look at `target/**`.

3. **VERDICT:** APPROVE-RECOMMENDED. F4 stays open as the gate item you described; it is not a Phase 6 blocker.

### The four items you asked about

- **xxhash64 change (`GraphAlgos.scala:211-214`)**
  - **Deterministic:** yes. Spark's `xxhash64` uses a fixed seed, `(id, round)` is a pure function of the graph, the tie rule is unchanged, and no randomness was added. Since outcomes now depend on Spark's hash, `spark.version` matters, and it is recorded (`Pipeline.scala:470`).
  - **Root cause:** the engineer's claim is sound. For inputs of fixed length, CRC is affine over GF(2), so the parity bit of `crc32(id#round)` splits the nodes into two fixed sets that take turns moving.
  - **New test:** the expectation in `CommunityConvergenceSpec` is hand-checkable and does not depend on the hash. That graph has only one fixpoint: Cy has to join the Ann/Bob label, and Dee, Gus1 and Gus2 follow their only neighbour.
  - **Old test:** the two-triangles expectations still hold, but that one depends on the hash (see N4).
- **F1 (frontier cap in path search)**
  - Every reached node is now marked visited (`GraphAlgos.scala:461`), and hits are tested on all reached nodes, not only the kept ones (`:427-433`). So a node is never revisited at a longer distance.
  - The `found_truncated` and `truncated_within_max_hops` statuses are set correctly. A cut at the last hop is rightly ignored (`:457`).
  - `pathCountCapped` is correct, and conservative before the hit hop.
  - **Tests:** `GraphAlgosSpec.scala:291-320` would fail on the old code; I traced both cut tests by hand.
- **F2 (convergence visible downstream)**
  - The `communitiesConverged` and `communityRounds` columns reach `communities`, `community_stats`, `bridge_measures` and `researcher_metrics`. They also appear in `window_summary`, in the per-window `algorithms.convergence` of run-details, and in a load-manifest note (`Export.scala:260`).
  - The caveat appears in researcher and community summary texts (`Summaries.scala:105-107, 193, 266`).
  - **Test:** `PipelineSpec.scala:666-707` runs with `lpaMaxRounds = 1` and checks all of these.
- **F6 (input provenance check)**
  - It is a hard failure: `require` runs before any computation (`Pipeline.scala:329-356, 449`).
  - **Tests:** a unit test (`PipelineSpec.scala:724-740`) and an end-to-end mismatch test (`:742-746`).

### Other fixes checked

- **F3 (no overwrite):** the second run uses a separate checkpoint dir, the failure is asserted to be "already exists", and run 1's digest is asserted unchanged (`:643-664`).
- **F5 (run record):** execution mode, master, Spark version and shuffle partitions are recorded, and the scale text depends on the mode.
- **F7 (round limits):** components and k-core stop with a hard failure at separate limits.
- **F8 (duplicate cluster membership):** a mention or work in several clusters is now a `require` failure (`Canonical.scala:85-88, 155-158`).
- **F9 (input checks):** schemaVersion and core ID checks now fail the run.
- **F11:** the smoke test uses the shared session.
- **F12:** cluster mode no longer forces 4 shuffle partitions.
- **F13:** window tables use `repartitionByRange`.
- **F14:** checkpoints go under `<dir>/<nonce>`, and the `sym` frames are unpersisted.
- **F16:** a negative counter now fails the run.
- **F17:** `--path-pair` input is validated.
- **F19:** tiebreaks are now full.
- **F20:** Describe tolerates a missing `window_transitions` table.
- **F21:** the provisional config is loaded through `ConfigLoader` in a test.
- **F22:** a note on `outputLocation` was added.

4. **FINDINGS (remaining)**

**N1 — MINOR — `Summaries.scala:284`.** Owner: spark-engineer.
- **Evidence:** every path summary starts "Shortest path in window ... N hop(s)". Neither `enrichPaths` nor `build` knows the pair's status.
- **Scenario:** for a `found_truncated` pair, `hops` is only an upper bound (as the doc says at `GraphAlgos.scala:362-363`). The text indexed into S3 Vectors still calls it the shortest path.
- **Context:** this is rare at the default cap of 10000, and `path_status` is correct.
- **Fix:** join `status` and `pathCountCapped` into `path_evidence`. When the status is `found_truncated`, the text should say "A path (search truncated; may not be shortest)". Add a test.

**N2 — MINOR — `Pipeline.scala:655` (F18 limitation text).** Owner: spark-engineer.
- **Evidence:** the run record says "a node with P = 0 has no neighbour outside its community and is never a bridge."
- **Why it is wrong:** P = 0 means all neighbours are in *one* community, not necessarily the node's own. At a label-propagation fixpoint the sentence holds. In an unconverged window, a node whose only neighbour sits in another community has P = 0 and `crossCommunityDegree` = 1, so it **is** flagged `isBridge`.
- **Fix:** limit the sentence to converged windows, or reword it: "P = 0 means all neighbours share one community; with minScore 0.0 any node with a cross-community neighbour is flagged."

**N3 — MINOR — `Pipeline.scala:349` and the `pair`/`authorPaper` schemas in `Inputs.scala`.** Owner: spark-engineer.
- **Substring match:** `ever.contains(s"$d=$v")` accepts Hadoop version `v1` against an ER version string containing `dblp=v10`. Fix: parse the composite version into a map and compare exactly.
- **Teams job not checked:** the work records (ingest job) are checked, but the provenance and code version of the teams-and-pairs job (`authorPaper`, `pair`) are neither read nor recorded. Fix: add `provenance` to those two schemas and include them in `checkProvenance`.

**N4 — NIT — `GraphAlgosSpec.scala:125-145`.** Owner: spark-engineer.
- Both "two triangles" and "one community" are fixpoints of that graph, so the asserted split depends on the activation hash. It cannot be derived by hand.
- It is fine as a regression test. Label it as such, or use a graph with a single fixpoint, as `CommunityConvergenceSpec` does.

**N5 — NIT — `GraphAlgosSpec.scala:303-313`.** Owner: spark-engineer.
- The test name says "nodes cut from the frontier are visited", but no assertion checks that a cut node is not reached again at a longer distance.
- Add a graph where a cut, non-target node X is reachable again one hop later on the way to the target, and assert the reported hops.

**F4 — OPEN ITEM (accepted by the human, not judged as a blocker).**
- Exported shapes and `scholarchain-spark-load-v1` are still not core contracts.
- Routed to domain-engineer and storage-engineer as a Phase 7 entry condition.

**Note for the gate evidence.** The xxhash64 change changes the community results. The earlier "LPA does not converge in 2 of 3 windows" limitation, and any modularity or community numbers quoted from the earlier real run, are now stale. Take them from a fresh run record; do not carry them forward.

5. **UNVERIFIED**
- **`sbt check` at `C:\Users\kalvi\scholarchain`:** you report a hook-recorded pass at 22:11. I cannot run commands, so I have not checked it myself.
- **Convergence on the real input** (`modules/entity-resolution/target/er-run-combined-a`) after the hash change: `sbt "sparkAnalytics/runMain scholarchain.spark.Main --local --teams <dir> --ingest <dir> --er modules/entity-resolution/target/er-run-combined-a --out <new dir> --checkpoint-dir <new dir> --code-version <commit>"`, then read the `COUNTER window.*.communities.converged` lines and `run-details.json` → `algorithms.convergence`.
- **Spark tests in isolation:** `sbt "sparkAnalytics/test"`.
- **Untested items** (per the engineer, confirmed by reading): F12, F14 (unpersist), F18, F19, F20, F22. I confirmed these by reading the code only.
- **Writer identity:** the files are untracked. Check with `git status --porcelain modules/spark` and the orchestrator's session record.

6. **OWNERSHIP AUDIT**

| Path | Writer | Owner (docs/agents.md) | Match |
|---|---|---|---|
| `modules/spark/src/main/scala/*.scala` | spark-engineer (per orchestrator; UNVERIFIED) | spark-engineer | yes |
| `modules/spark/src/test/scala/*.scala`, including the new `CommunityConvergenceSpec.scala` | spark-engineer | spark-engineer (§3, pending ratification) | yes |
| `modules/spark/src/test/resources/log4j2.properties` | spark-engineer | spark-engineer | yes |
| `modules/spark/config/spark-values.PROVISIONAL.json` | spark-engineer | spark-engineer | yes |

No mismatches. No path outside `modules/spark/**` was changed for these fixes.

7. **ROUTED OUT / BLOCKED-ON**
- **F4:** domain-engineer (core contracts) and storage-engineer (load-manifest contract), through the orchestrator, as the Phase 7 entry condition.
- **N1-N5:** spark-engineer. None blocks the gate.

**Verdict: APPROVE**
