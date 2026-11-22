# Phase 6 code review, round 1 (pre-commit working tree)

Author: code-reviewer (returned message). Filed verbatim by the orchestrator on 2026-11-22 under the human-owned docs/agent-runs/** rule; extracted mechanically from the subagent transcript (a0ad2976ca0dc8cda/01-handback.md), message timestamp 2026-11-22T02:40:40Z UTC. Nothing below the rule was edited.

---

## Phase 6 Spark change review (all untracked files under `modules/spark/**`)

1. **STATUS:** COMPLETE

2. **REQUEST:** Review of the untracked Phase 6 files under `C:\Users\kalvi\scholarchain\modules\spark\` (11 main sources, 4 test sources, `src/test/resources/log4j2.properties`, `config/spark-values.PROVISIONAL.json`), checked against CLAUDE.md and docs/agents.md. I did not look at `target/**`.

3. **VERDICT:** CHANGES-REQUIRED, i.e. **REQUEST CHANGES**. This is a recommendation only; the human decides.

**What passed:**
- **Module boundaries:** `build.sbt:59-60` has `sparkAnalytics.dependsOn(core, entityResolution)`. No imports of storage, rag, services or AWS SDKs.
- **Phase 3 contracts:** `modules/core` is unchanged according to git status.
- **No large data collected to the driver:** only scalars, distinct provenance rows, and at most 4 status rows are collected.
- **Secrets:** none in code, config, fixtures or logs.
- **Local settings:** they are confined to `SparkSessions.local`. `SparkSessions.cluster` sets only the shuffle partition count.
- **No overwrites:** exports, checkpoints and text files all use ErrorIfExists or `create(p, false)`.
- **Algorithms:** min-label components, k-core peeling, LPA tie rule, participation coefficient and modularity are all correct as written. The hand-computed tests match my own working (two triangles Q = 5/14, P_C = 4/9, K4 coreness).

---

4. **FINDINGS**

**F1 — MAJOR — `modules/spark/src/main/scala/GraphAlgos.scala:403-424` (shortestPaths frontier cap).** Owner: spark-engineer.
- **Evidence:** `bounded` keeps at most `maxFrontierPerPair` rows per pair, ordered by `(node, pathText)`. Only `bounded` nodes are added to `visited` (line 420). Target hits are tested only against `bounded` (line 411).
- **Failure scenario:**
  - A node X is reached at hop h but cut by the cap. It is never marked visited.
  - At hop h+1 it is reachable again through other frontier nodes, so it gets a longer path.
  - If X is the target, the pair is reported `found` with `hops = h+1`. The path summary then says "Shortest path ... h+1 hop(s)" when the true distance is h.
  - If the frontier dies out instead, the status is `not_found_within_max_hops` even though a path exists.
  - `dropped.frontierCap` is one global counter, so the affected pair is not identified. This stays hidden at sample scale and shows up with hubs at scale (default cap 10000).
- **Fix:**
  - Add every node reached at hop h to `visited`, taken from `capped` before the per-pair cut, and test hits against `capped`.
  - Record a per-pair `truncated` flag and report status `truncated_within_max_hops` (or `found_truncated`) whenever a pair lost frontier rows.
  - Add a test with `maxFrontierPerPair = 1` where the target is cut at hop 2.

**F2 — MAJOR — Label-propagation non-convergence is not carried into the exported data.** Owner: spark-engineer.
- **Where:**
  - `Pipeline.scala:142-143`: the only place convergence is recorded (counters in `_RUN.json`).
  - `Pipeline.scala:265-277`: `window_summary` scalars have no converged or rounds field.
  - `Pipeline.scala:491-505`: run-details describes the algorithm generically. The limitation "communities and bridge measures depend on it" does not say which windows failed to converge.
  - `GraphAlgos.scala:303-339` and `Pipeline.scala:183-192`: `bridge_measures` and the `researcher_metrics` columns `participationCoefficient` / `isBridge` carry no flag.
  - `Summaries.scala:175-183, 243-258`: researcher and community summary texts state the community and participation coefficient as plain fact.
  - `Export.scala:194-212, 241-249`: the load manifests ship communities, metrics and summaries to Neptune, DynamoDB and S3 Vectors without any caveat.
- **Failure scenario:**
  - In the 2 of 3 windows that do not converge, the final labels are a mid-oscillation state cut off at `maxRounds`. The last moves are not checked afterwards.
  - The RAG runtime will index the summaries and cite `com:` IDs and bridge flags as evidence. Nothing in the evidence tables shows the partition is unconverged.
  - This does not meet the "surfaced honestly" requirement for anything downstream of `_RUN.json`.
- **Fix:**
  - Add `communitiesConverged` (bool) and `communityRounds` to `window_summary`, `communities`, `community_stats`, `bridge_measures` and `researcher_metrics`.
  - Add a caveat to the summary text when not converged, e.g. "community assignment did not converge after N rounds".
  - In run-details, add a per-window `algorithms.convergence` object with the rounds and converged flag for components, kcore and communities.
  - Add a line to the load manifests saying the bridge measures depend on communities.
  - Test it: force `maxRounds = 1` on a graph that cannot converge in one round, and assert the flag reaches the exported tables and the summary text.

**F3 — MAJOR — `modules/spark/src/test/scala/PipelineSpec.scala:547-555` (the "never overwritten" test passes for the wrong reason).** Owner: spark-engineer.
- **Evidence:** both runs use the same `root/ckpt`. A fresh `Checkpointer` restarts its counter, so the second run fails at `ck-1` during `Canonical.build` (`GraphAlgos.scala:25-26`). It never reaches the export.
- **Failure scenario:** changing `Export.windowTable` / `bucketTable` / `writeText` to `SaveMode.Overwrite` or `create(p, true)` would still pass this test. The test also never checks that the first run's output is intact.
- **Fix:**
  - Give the second run a separate checkpoint dir.
  - Assert that the exception comes from the export path (e.g. a message containing the run directory or "already exists").
  - Assert that the first run's `_RUN.json` and table fingerprints are unchanged afterwards.

**F4 — MAJOR — The exported files do not follow core contracts.** Owner: domain-engineer (core contracts) and storage-engineer (loader contract), routed by the orchestrator; spark-engineer adapts afterwards.
- **Where:** `Pipeline.scala:407-431`, `Metrics.scala:51`, `Export.scala:119-124, 141`.
- **Evidence:**
  - CLAUDE.md says spark outputs reach the stores "only as files that follow `core` contracts". Core defines `CoauthorEdge` and `ResearcherMetrics` (`modules/core/src/main/scala/Records.scala:281-340`).
  - `edges_coauthored` has no `schemaVersion`, `policyVersion` or `provenance`. Its `window` is the string label rather than a `TimeWindow`, and `weight` is a Double where core uses Int.
  - `researcher_metrics` uses ad-hoc columns `p_r…w_r` rather than `MetricValue` / `CollaborationMetric`, and that enum has no P/T/A/M members.
  - The load-manifest format `scholarchain-spark-load-v1` is defined in the spark module only. The author flags this openly as an open item.
- **Failure scenario:** Phase 7 loaders either couple to spark-private schemas, which defeats the boundary rule, or reject the files.
- **Fix:** do not change core from spark. Route to domain-engineer to add or extend core contracts: metric enum values, a windowed edge and metrics row shape, and a load-manifest record. Then spark-engineer maps the output to them. Alternatively the human explicitly accepts this as a gate open item.

**F5 — MAJOR — `modules/spark/src/main/scala/Pipeline.scala:472, 499` (a false statement hard-coded into every run record).** Owner: spark-engineer.
- **Evidence:**
  - Every run's `limitations` includes the literal "Sample scale only; no cluster run was made."
  - `status` says "local-mode or cluster run as recorded by the caller", but the caller records nothing. `Main.scala:89-91` knows about `--local` and does not pass it to `Pipeline.run`.
- **Failure scenario:** the Phase 15 EMR run produces a run record that says no cluster run was made. The execution mode, Spark master and Spark version are missing from provenance.
- **Fix:** pass the execution mode into `Pipeline.run`. Record `spark.master`, `spark.version`, mode and the effective shuffle partitions in provenance parameters and run-details. Write the scale limitation only when the mode is local.

**F6 — MAJOR — `modules/spark/src/main/scala/Pipeline.scala:309-323, 376` (input provenance comes from the ER output only).** Owner: spark-engineer.
- **Evidence:**
  - Dataset ID and version are taken only from distinct `researcherCluster.provenance` rows.
  - Hadoop inputs carry provenance (`Inputs.scala:44-47, 80` reads `work.provenance`), but it is never checked or recorded.
  - The `workCluster` and `researcherDecision` provenance is not checked either.
  - The Hadoop code version is not recorded.
- **Failure scenario:** Hadoop outputs from dataset version X combined with ER output from version Y are silently mixed. The manifest claims a single dataset version.
- **Fix:** collect the distinct `(datasetId, datasetVersion, codeVersion)` from the Hadoop `work` records and from both cluster files. Require one consistent `(datasetId, datasetVersion)` across all of them, or fail. Record the Hadoop and ER code versions as separate parameters. Add a test with a mismatched version that must fail.

**F7 — MINOR — `Pipeline.scala:138-139` / `GraphAlgos.scala:104` (connected components may stop unconverged, and the run still exports).** Owner: spark-engineer.
- **Scenario:** a component diameter greater than `maxRounds` (default 50, a value shared with k-core and LPA) produces split components with wrong `componentSize`, `largestComponentFraction` and summaries. Only a counter records it. Components are an exact algorithm, unlike LPA.
- **Note:** k-core non-convergence is effectively caught by the `corenessRowsNotNodes` invariant.
- **Fix:** treat `ccInfo.converged == false` as a hard invariant failure, or at least flag it in tables like F2. Give components, k-core and LPA separate round limits.

**F8 — MINOR — `Canonical.scala:132-133, 144-147, 277-279` (a mention in several researcher clusters is only counted).** Owner: spark-engineer.
- **Scenario:**
  - The left join duplicates the mention row, so `mentionMap` has two researcher IDs for one `mentionRef`.
  - `mentionCount` is inflated and pairs are duplicated across both researchers.
  - The graph is silently wrong while the counter is greater than 0.
  - The same problem exists for a work in several work clusters, which has no counter at all.
- **Fix:** fail the run when `violation.researcherCluster.mentionInSeveralClusters > 0`. Add a work-cluster duplicate check and fail on it as well.

**F9 — MINOR — `Inputs.scala:114-115` / `Pipeline.scala:324-344` (core validators are bypassed on read).** Owner: spark-engineer.
- **Evidence:**
  - Reads use `spark.read.json` with a partial schema, so `Wire.checked` validation never runs.
  - Schema-version checks cover only 4 of the 10 inputs.
  - Core-parser ID checks cover only `pair`.
  - Violations are counted, but the run continues and the rows are used.
- **Fix:** check the schema version of all inputs. Validate the IDs used as graph keys (researcherId in clusters, workId in work and authorPaper, mentionRef) with `IdValidUdf`. Either fail or exclude invalid rows into `rejects`, and document which.

**F10 — MINOR — `GraphAlgos.scala:403, 448-450` (`pathCount` is a lower bound but is reported as a count).** Owner: spark-engineer.
- **Evidence:** the doc says "all shortest paths", but `maxPathsPerNode` truncates them. `dropped.pathCap` is global.
- **Fix:** add a per-pair `pathCountCapped` boolean to `path_status`.

**F11 — MINOR — `SparkSmokeSpec.scala:10, 16` with `LocalCompat.scala:82` (latent test-order failure).** Owner: spark-engineer.
- **Scenario:**
  - `getOrCreate()` returns the shared `TestKit.spark` if it already exists. `s.stop()` then stops it, and later suites fail with "stopped SparkContext".
  - It passes today only because suite order puts SparkSmokeSpec last.
  - The `tmpDir` argument is also silently ignored when a session already exists.
- **Fix:** use `TestKit.spark` in the smoke test and do not stop it, or call `SparkSession.clearActiveSession` / `clearDefaultSession` and create a separate session.

**F12 — MINOR — `Main.scala:75` / `LocalCompat.scala:85-90` (the sample-scale default carries into cluster sessions).** Owner: spark-engineer.
- **Evidence:** `--partitions` defaults to 4 in cluster mode too. It sets `spark.sql.shuffle.partitions = 4`, overriding the submit configuration, and also sets the export repartition count.
- **Fix:** in cluster mode, require `--partitions`, or leave shuffle partitions to the submit configuration when the flag is absent.

**F13 — MINOR — `Export.scala:88, 111` (export skew at scale).** Owner: spark-engineer.
- **Evidence:** `repartition(partitions, window)` puts all rows of a window into one task (3 windows means 3 busy tasks), and that task sorts the whole window. Bucket tables use 4 tasks.
- **Fix:** repartition by `(window, sortKey)`, or use `repartitionByRange`, and then sort within partitions.

**F14 — MINOR — `GraphAlgos.scala:28` and `Main.scala:76` (Checkpointer resource handling).** Owner: spark-engineer.
- **Evidence:**
  - In non-checkpoint rounds, `persist()` is never unpersisted. The `sym` frames (lines 78, 175, 368) are also never unpersisted, so cache grows over iterations.
  - Reusing `--checkpoint-dir` makes a rerun fail at `ck-1`. That is safe, but surprising.
- **Fix:** unpersist the previous round's frames. Put checkpoints under `<checkpointDir>/<runNonce>/`.

**F15 — MINOR — no test for LPA non-convergence or path truncation.** Owner: spark-engineer.
- **Evidence:** `GraphAlgosSpec.scala` covers component non-convergence only. No test would fail if `communities` reported `converged = true` wrongly, or if the frontier cap gave wrong hops.
- **Fix:** add the tests described in F1 and F2.

**F16 — NIT — `Pipeline.scala:457`.** `math.max(v, 0L)` silently clamps negative counters (for example `before - after` differences), which hides anomalies. Fail instead. Owner: spark-engineer.

**F17 — NIT — `Main.scala:84-85`.** `--path-pair a` with no comma throws `ArrayIndexOutOfBoundsException`. Validate the input and parse both IDs with `ResearcherId.parse`. Owner: spark-engineer.

**F18 — NIT — `GraphAlgos.scala:299, 336-339`.** With the approved `bridge.minScore = 0.0`, a node whose only neighbour sits in another community gets `isBridge = true` with P = 0. That is consistent with the formula, but the doc line "A node with a single neighbour has P = 0" invites misreading. State it in run-details. Owner: spark-engineer.

**F19 — NIT — `Canonical.scala:104, 327`.**
- Line 104: the `min_by` tie keys are not unique when input has duplicate `workId` records, which gives a nondeterministic title or year.
- Line 327: `min_by(issns, name)` has the same problem.
- Fix: add a full-row tiebreak. Owner: spark-engineer.

**F20 — NIT — `Describe.scala:28, 71`.**
- Line 28: Describe always uses a local session.
- Line 71: it reads `window_transitions` unconditionally, but that table is not written when only one yearly slice exists.
- Owner: spark-engineer.

**F21 — NIT — `modules/spark/config/spark-values.PROVISIONAL.json`.** No code or test references or loads this file. Add a test that resolves it through `ConfigLoader` and asserts the approved values (2020-2021, maxHops 3, minScore 0.0, v1). Owner: spark-engineer.

**F22 — NIT — `Pipeline.scala:376`.** Provenance `outputLocation` is the output root, not the run directory. This is unavoidable because the run ID is computed from provenance. The table paths are in `RunReport.outputs`; consider noting this in run-details. Owner: spark-engineer.

---

5. **UNVERIFIED**
- **Definition of done:** `sbt check` at `C:\Users\kalvi\scholarchain`. I have no shell, so I have not seen a pass.
- **Spark tests in isolation and suite order (F11):** `sbt "sparkAnalytics/test"` and `sbt "sparkAnalytics/testOnly scholarchain.spark.SparkSmokeSpec scholarchain.spark.PipelineSpec"`.
- **F3 root cause:** temporarily change `Export.windowTable` to `SaveMode.Overwrite` and run `sbt "sparkAnalytics/testOnly *PipelineSpec -- -z \"never overwritten\""`. I expect it to still pass.
- **Actual LPA non-convergence and `dropped.frontierCap` values for the real run** (input `modules/entity-resolution/target/er-run-combined-a`): run `sbt "sparkAnalytics/runMain scholarchain.spark.Main --local ..."` and look for the `COUNTER window.*.communities.converged` and `COUNTER window.*.paths.dropped.frontierCap` lines.
- **Who wrote the files:** they are untracked, so there is no commit to attribute. Check with `git status --porcelain modules/spark` and the orchestrator's session record.

6. **OWNERSHIP AUDIT**

| Path | Writer | Owner (docs/agents.md) | Match |
|---|---|---|---|
| `modules/spark/src/main/scala/*.scala` (11 files) | presumed spark-engineer (UNVERIFIED) | spark-engineer (§2 `modules/spark/**`) | yes, if the writer is confirmed |
| `modules/spark/src/test/scala/*.scala` (4 files) | presumed spark-engineer | spark-engineer (§3: module unit and feature tests belong to the module owner; §3 is pending ratification) | yes, if the writer is confirmed |
| `modules/spark/src/test/resources/log4j2.properties` | presumed spark-engineer | spark-engineer | yes, if the writer is confirmed |
| `modules/spark/config/spark-values.PROVISIONAL.json` | presumed spark-engineer | spark-engineer (`modules/spark/**`) | yes. The values are human-approved provisional values; the file is not a secret placeholder. |

No mismatches found. No file outside `modules/spark/**` was changed. No drift found between my agent file and docs/agents.md.

7. **ROUTED OUT / BLOCKED-ON**
- **F4 core contracts** for windowed edges, P/C/T/A/M/W metrics and the load manifest go to **domain-engineer**, and the loader-side agreement on `scholarchain-spark-load-v1` goes to **storage-engineer**. Both are routed by the orchestrator; spark-engineer must not edit `modules/core`.
- **Scale and cost** of any cluster run that checks F1, F12 or F13 at scale needs human approval and deploy-engineer.
- Nothing blocked this review.

Files reviewed: `C:\Users\kalvi\scholarchain\modules\spark\src\main\scala\GraphAlgos.scala`, `Pipeline.scala`, `Canonical.scala`, `CoauthorGraph.scala`, `Metrics.scala`, `Summaries.scala`, `Export.scala`, `Inputs.scala`, `LocalCompat.scala`, `Main.scala`, `Describe.scala`; `C:\Users\kalvi\scholarchain\modules\spark\src\test\scala\PipelineSpec.scala`, `GraphAlgosSpec.scala`, `SparkSmokeSpec.scala`, `TestKit.scala`; `C:\Users\kalvi\scholarchain\modules\spark\config\spark-values.PROVISIONAL.json`; `C:\Users\kalvi\scholarchain\modules\spark\src\test\resources\log4j2.properties`. For reference only: `C:\Users\kalvi\scholarchain\build.sbt` and `C:\Users\kalvi\scholarchain\modules\core\src\main\scala\Records.scala`.

**Verdict: REQUEST CHANGES**
