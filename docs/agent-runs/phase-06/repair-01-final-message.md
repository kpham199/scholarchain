# spark-engineer closing message after the repair (the version the orchestrator read)

Author: spark-engineer (returned message). Filed verbatim by the orchestrator on 2026-11-22 under the human-owned docs/agent-runs/** rule; extracted mechanically from the subagent transcript (a250fda6641af5ffb/11-text.md), message timestamp 2026-11-22T04:11:34Z UTC. Nothing below the rule was edited.

---

All spark-owned review findings (F1–F3, F5–F14, F16–F22) are fixed in `modules/spark/**`, and `bash .claude/hooks/verify-tests-ran.sh run` passed on the final content. F4 was not touched, as instructed. The report did not reach the orchestrator, because `SubagentHandback` accepts one report per run, so I'm stopping.

**Verification:**
- The hook run exited 0 and printed "[success] Total time: 799 s" and "verify-tests-ran: recorded a successful 'sbt check' run in .claude/.last-test-run". No source changed after it.
- The last standalone `sbt scalafmtAll "sparkAnalytics/test"` passed, 44 Spark tests.
- I did not touch `modules/core`, `.claude/**` or `.claude/.last-test-run`, and did not commit.

**Label propagation non-convergence is fixed, not just flagged.**
- **Cause:** the per-round activation used `crc32`. CRC parities are affine, so they split the nodes into two fixed sets and some pairs swapped labels forever. A 7-node fixture graph never converged in 100 rounds.
- **Fix:** replaced with `xxhash64(id, round)`. The regression test is `CommunityConvergenceSpec`.
- **Real data after the fix (run 3):** it converged in 11, 9 and 11 rounds for windows 2020-2021, 2020 and 2021. Community counts are now 198, 141 and 60, with 77, 44 and 0 cross-community edges.
- **Stale numbers:** the community and bridge numbers in `real-run-1` and `real-run-2` predate the fix. Do not cite them; `real-run-3` replaces them.
- **Flag kept:** the F2 convergence flag stays for any future run that does not converge.

**Other bug found and fixed:** numbers and booleans in the load manifests and `run-details.json` were written as JSON strings ("rows": "1995"). They are now real JSON numbers and booleans.

**Finding to fix to test:**

| Finding | Fix | Test |
|---|---|---|
| F1 frontier cap | all reached nodes visited; hits tested on all reached nodes; new statuses `found_truncated` and `truncated_within_max_hops` | `GraphAlgosSpec`, two "paths: ... cut from the frontier" tests |
| F10 | `pathCountCapped` in `path_status` | `GraphAlgosSpec` "pathCountCapped says..." |
| F2 | `communitiesConverged` and `communityRounds` in five tables; caveat in summary text; convergence per window in `run-details.json`; load-manifest note | `PipelineSpec` "label propagation non-convergence is visible..." (limit of 1 round) |
| F3 | run 2 gets its own checkpoint dir; test checks the export's "already exists" error and that run 1's output digest is unchanged | `PipelineSpec` "an existing output directory is never overwritten..." |
| F5 | execution mode passed in; `spark.master`, version and partitions recorded; "no cluster run was made" only in local mode | `PipelineSpec` rerun/fingerprint test and "records its Spark environment" test |
| F6 | Hadoop work records and both cluster files must describe one dataset and one ER run; Hadoop and ER code versions recorded separately | `PipelineSpec` "input provenance must be consistent" and the mismatched-version run |
| F7 | components and k-core hitting their round limit fail the run; separate round limits | `PipelineSpec` "connected components that hit their round limit..." |
| F8 | a mention in several researcher clusters, or a work in several work clusters, fails | `PipelineSpec`, two tests |
| F9 | all 10 inputs checked for `schemaVersion`; IDs checked by the core parsers; the run fails | `PipelineSpec`, two tests |
| F11 | smoke test uses the shared session and no longer stops it | `SparkSmokeSpec` |
| F13 | window tables range-partitioned | `PipelineSpec` "a window table is spread over several tasks..." |
| F16 | negative counters fail | `PipelineSpec` "a negative counter fails..." |
| F17 | `--path-pair` validated | `PipelineSpec` "--path-pair needs two different valid researcher IDs..." |
| F21 | shipped config loaded through the core loader | `PipelineSpec` "the shipped provisional configuration loads..." |

F12 (cluster mode no longer defaults partitions), F14 (checkpoints under `<ckpt>/<runNonce>/`, with unpersist of earlier-round frames), F18, F19, F20 and F22 are done. Only the F14 nonce directory has a test, in the "records its Spark environment" test; the other items have no dedicated tests.

- **EMR:** still not run. `emr-spark-8.1.0` availability is unverified, so a cluster run is a manual action for the human.
- **F4:** left with domain-engineer.
