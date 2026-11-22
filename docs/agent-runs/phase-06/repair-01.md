# spark-engineer repair report after review round 1 (handback refused by the harness; text as the agent wrote it)

Author: spark-engineer (returned message). Filed verbatim by the orchestrator on 2026-11-22 under the human-owned docs/agent-runs/** rule; extracted mechanically from the subagent transcript (a250fda6641af5ffb/09-handback.md), message timestamp 2026-11-22T04:11:23Z UTC. Nothing below the rule was edited.

---

STATUS: COMPLETE. All spark-owned review findings were repaired in modules/spark/** only. `bash .claude/hooks/verify-tests-ran.sh run` passed on the final content: exit 0, "[success] Total time: 799 s", "verify-tests-ran: recorded a successful 'sbt check' run in .claude/.last-test-run". No source changed after the passing run. I did not touch core, .claude/** or .claude/.last-test-run, and did not commit. F4 not done, as instructed.

NEW ROOT CAUSE FOUND (affects the human's "accept non-convergence" decision): label propagation did not converge because the per-round activation used crc32, and CRC parities are affine. They split the nodes into two fixed sets, so pairs in the same set swapped labels forever. A 7-node fixture graph never converged in 100 rounds. Fixed with a non-linear hash (xxhash64(id, round)). Real data after the fix (run 3, 50-round limit): label propagation converged in 11 / 9 / 11 rounds for windows 2020-2021 / 2020 / 2021 (it did not converge before, even at 200 rounds). New community counts are 198 / 141 / 60, with 77 / 44 / 0 cross-community edges (previously 197 / 139 / 62 communities, 56 / 24 / 3 cross edges). The old community and bridge numbers from real-run-1 and real-run-2 are stale (those runs predate this fix). The non-convergence flag (F2) remains for any future non-converged run.

BUG ALSO FOUND AND FIXED: in the load manifests and run-details, numbers and booleans were written as JSON strings ("rows": "1995"). They are now JSON numbers and booleans.

FINDING -> FIX -> TEST (all in modules/spark; tests are in src/test/scala)
- F1 frontier cap: nodes reached at a hop are all marked visited, hits are tested on all reached nodes, and a per-pair truncated status was added (`found_truncated`, `truncated_within_max_hops`). Test: GraphAlgosSpec "paths: a target cut from the frontier at its own hop is still found, and flagged" and "...a missing path is reported as truncated" (cap 1, target cut at hop 2).
- F10 pathCountCapped flag in path_status. Test: GraphAlgosSpec "paths: pathCountCapped says that the per-node path cap dropped paths".
- F2 community convergence visible downstream: communitiesConverged and communityRounds are columns of communities, community_stats, bridge_measures, researcher_metrics and window_summary; the researcher and community summary texts get "Caveat: community assignment did not converge after N rounds."; run-details gets algorithms.convergence per window plus a limitation; load manifests carry a note that bridge measures depend on communities. Test: PipelineSpec "label propagation non-convergence is visible in the data, the summaries and the manifest" (lpaMaxRounds=1 shared run). The ROOT CAUSE fix above is covered by CommunityConvergenceSpec.
- F3 overwrite test: run 2 uses a separate checkpoint dir; the test asserts the failure text is the export's "already exists", that run 2 reached export (its ckpt dir exists) and that the run 1 directory digest is unchanged. Test: PipelineSpec "an existing output directory is never overwritten (the failure comes from the export)".
- F5 execution mode: Pipeline.run takes a mode; spark.master, spark.version, mode and effective shuffle partitions are recorded in provenance parameters and run-details; the "no cluster run was made" text appears only in local mode. Tests: PipelineSpec "a rerun ... identical table fingerprints" (also runs a cluster-mode copy) and "the run records its Spark environment and writes checkpoints under the run nonce".
- F6 provenance: Hadoop work records and both cluster files are checked to describe one dataset (one ER run required; composite ER form supported); Hadoop and ER code versions recorded separately. Tests: PipelineSpec "input provenance must be consistent" and "a run whose Hadoop work records have another dataset version fails before computing". Verified on real data (run 3 passed).
- F7 components or k-core hitting the round limit fail the run; separate limits componentsMaxRounds / kcoreMaxRounds / lpaMaxRounds. Test: PipelineSpec "connected components that hit their round limit fail the run".
- F8 a mention in several researcher clusters, or a work in several work clusters, now fails. Tests: PipelineSpec "a mention in two researcher clusters fails the run" and "a work in two work clusters fails the run".
- F9 schemaVersion checked on all 10 inputs and IDs checked by the core parsers on pair, authorPaper, work, mention and both cluster files; decision: fail (documented in code). Tests: PipelineSpec "a record with another schemaVersion fails the run" and "an ID rejected by the core parsers fails the run".
- F11 SparkSmokeSpec uses TestKit.spark and no longer stops it. Test: SparkSmokeSpec itself.
- F12 cluster mode no longer defaults partitions; the effective value is read from the session. Code only, no test (needs a cluster session).
- F13 export range-partitions window tables (repartitionByRange on window and first sort key). Test: PipelineSpec "a window table is spread over several tasks, not one task per window".
- F14 checkpoints go under <checkpointDir>/<runNonce>/; sym frames and previous-round frames are unpersisted. Test: PipelineSpec "the run records its Spark environment and writes checkpoints under the run nonce" (nonce directory). The unpersist part has no test.
- F16 negative counters fail instead of being clamped. Test: PipelineSpec "a negative counter fails instead of being clamped".
- F17 --path-pair is validated (two different valid researcher IDs, canonical order). Test: PipelineSpec "--path-pair needs two different valid researcher IDs, returned in canonical order".
- F18 the P=0 / minScore 0.0 isBridge case is documented in run-details limitations. No test.
- F19 min_by calls got total-order tie-breaks (whole record for works, mention ref for names, name+issns for venues). No dedicated test.
- F20 Describe skips window_transitions when absent. No test.
- F21 the shipped config is loaded through the core ConfigLoader. Test: PipelineSpec "the shipped provisional configuration loads through the core loader" (2020 / 2021 / 3 / 0.0 / v1).
- F22 run-details states that Provenance.outputLocation is the output root and table paths are in tables/outputs. No test.

COMMANDS RUN (observed)
- `sbt scalafmtAll "sparkAnalytics/Test/compile"`: exit 0.
- `sbt "sparkAnalytics/testOnly *GraphAlgosSpec *SparkSmokeSpec"`: exit 0, 15 passed.
- `sbt "sparkAnalytics/testOnly *PipelineSpec"` (several): early runs failed (missing scalar key, ujson stringified numbers, then the LPA non-convergence assertion). Fixed in that order.
- `sbt "sparkAnalytics/testOnly *DiagSpec"`: showed no fixpoint in 100 rounds before the fix and a fixpoint in 13 rounds after it. DiagSpec was deleted and became CommunityConvergenceSpec.
- `sbt scalafmtAll "sparkAnalytics/test"` on the final content: exit 0, "Tests: succeeded 44, failed 0" (44 spark tests).
- Real-data `sparkAnalytics/Test/runMain scholarchain.spark.Main --local ... --code-version be035fa-dirty` (run 3): success, 387 s. Output: modules/spark/target/real-run-3/ (git-ignored). Provenance check passed on the real inputs; invariants and violations unchanged at 0 (path pairs: 13 found and 2 not found within 3 hops in the full window; 15 and 15 found in the yearly slices).
- `SBT_OPTS="-Dsbt.server.forcestart=true" bash .claude/hooks/verify-tests-ran.sh run`: exit 0, last lines: "[success] Total time: 799 s (0:13:19.0), completed Nov 21, 2026, 10:10:53 PM" and "verify-tests-ran: recorded a successful 'sbt check' run in .claude/.last-test-run".

RISKS AND FOLLOW-UPS
- Real-run-1 and real-run-2 output (community, bridge, summary tables) predates the LPA fix and is superseded by real-run-3. Do not cite the old community counts.
- The EMR run is still not done (MANUAL ACTION REQUIRED, emr-spark-8.1.0 availability unverified).
- F4 (core contracts for windowed edges, metric values, load manifest) is left with domain-engineer as instructed.
- F12, F14 (unpersist), F18-F20 and F22 have no dedicated tests.
