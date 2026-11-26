# Phase 11b: test-engineer (stamp fakes, categories 6, 8 and 9)

test-engineer, delivered 2026-11-26T00:55:31.087Z (UTC). Transcribed: extracted mechanically from the agent's SubagentHandback call in the Phase 11b session transcript, and reproduced exactly between the rules below. Not byte-verified against an agent-written original; the agent wrote no file. SHA-256 of the body (UTF-8, between the rules, excluding the newline after each rule): `eb235dcf49c4f263ce3646d572ebbcb2cb6a70512ac03e9c22544c5dbf6f60d6`.

---
**Phase 11b test-engineer: both tasks done, `sbt check` passes at the repo root (exit 0)**

All 74 previously failing tests/** tests pass again with no assertion weakened. 17 new tests are added: 7 for the run stamps in Task A, and 10 in the new `p11b` package for Task B. Six of the p11b tests fail on baseline 959f7d6 and pass on the repaired tree. Anything that needs Spark to run is blocked, because Spark classes are not on the tests/** classpath (details under item 8).

1. **STATUS:** COMPLETE. The Spark-executing part of categories 6 and 8 is BLOCKED-ON build-engineer (see item 8).

2. **REQUEST:** Task A: make the tests/** fakes emit the run stamps and add adversarial stale-run tests. Task B: cover categories 6, 8 and 9 in `tests/src/test/scala/p11b/**`, show they fail on the baseline and pass on the repaired tree, then run `sbt check`.

3. **FILES CHANGED** (all inside tests/**):
   - Modified: `C:\Users\kalvi\scholarchain\tests\src\test\scala\ragadv\CollabAdv.scala` (only the `AdvNeptune` fake and a new `foreignRunId` value)
   - Created: `C:\Users\kalvi\scholarchain\tests\src\test\scala\ragadv\AdversarialCollabStaleRunSpec.scala` (7 tests)
   - Created: `C:\Users\kalvi\scholarchain\tests\src\test\scala\p11b\P11bErFixtures.scala`
   - Created: `C:\Users\kalvi\scholarchain\tests\src\test\scala\p11b\P11bErClusterSpec.scala` (8 tests)
   - Created: `C:\Users\kalvi\scholarchain\tests\src\test\scala\p11b\P11bEvalRunnerSpec.scala` (2 tests)
   - The test run writes scratch files under `tests/target/p11b/` (build output).
   - A temporary probe file, `tests/src/test/scala/p11b/SparkProbe.scala`, was created and deleted again.
   - In the baseline worktree I copied only the 3 p11b files to `tests/src/test/scala/p11b/`. `git status` there shows only `M build.sbt` and that new folder.

   **Task A fake changes (`AdvNeptune`)**
   - Every template row now carries its storage stamp columns, set to the current run by default:
     - `ResearcherById`: `researcherLoadRunId`
     - `WorkById`: `workLoadRunId`
     - `CoauthorsOf` and `CoauthorsInWindow`: `edgeLoadRunId`, `researcherLoadRunId`, `coauthorLoadRunId`
     - `AffiliationsOf`: `edgeLoadRunId`, `researcherLoadRunId`, `institutionLoadRunId`
   - Every per-window metric property `P` now has a `P__loadRunId` stamp next to it.
   - This mirrors rag's `FixtureNeptune`.
   - New settings that plant data from an earlier run (R1):
     - `extraEdges` and `staleEdges`: edges with their own edge ID and stamp (this closes C-F20)
     - `staleWorks`
     - `staleAffiliationsOf` and `staleInstitutions`
     - `propStamps` and `propValues`
   - `staleIds` now stamps the vertex, every row column that refers to it, and its metric stamps as R1.
   - The order of existing rows is unchanged; planted edges are added after them.
   - The p11adv wrappers pass rows through from `AdvNeptune`, so they needed no change.
   - **No assertion was weakened, deleted or loosened.** `git diff tests/` touches only `CollabAdv.scala`, and none of its removed lines is an assertion.

4. **COMMANDS RUN:**
   - Probe compile of `tests/Test/compile` with the Spark probe file: exit 1, as expected. Log: `C:\Users\kalvi\AppData\Local\Temp\claude\34076d5e59219357\ac348c43-04fa-425a-8bf7-8b9c1bbbece1\scratchpad\p11b-spark-probe.log`
   - `sbt "tests/scalafmtAll" "tests/testOnly ...p11b.* ...ragadv.* ...p11adv.*"`: exit 1. All 74 old failures were gone. One new stale-run test failed because my own assertion was too strict (see item 9).
   - `sbt "tests/testOnly ...ragadv.AdversarialCollabStaleRunSpec"`: exit 1. This was a diagnostic run.
   - In the baseline worktree: `sbt "tests/testOnly scholarchain.adversarial.p11b.*"`: exit 1, as expected.
   - In the real repo: `sbt "tests/scalafmtAll" "tests/testOnly scholarchain.adversarial.p11b.*" "tests/testOnly ...AdversarialCollabStaleRunSpec"`: exit 0.
   - `sbt check` at the repo root: exit 0. The harness moved it to the background after 180 s and I waited for it to finish.
   - Also run: read-only git, grep and tail commands, and log-wait loops.

5. **TESTS:** `sbt check`: **PASS**, exit 0.
   - It ended with `[success] Total time: 938 s` and `markTestRun: formatting, compilation and all tests passed.`
   - Per-suite totals: 375, 64, 137, 401, 81, 226, 58, 65, 111 (services), and 493 for tests (7 ignored, 4 pending). 0 failed anywhere.
   - The tests total is 476 + 7 + 10 = 493.
   - Log: `C:\Users\kalvi\AppData\Local\Temp\claude\34076d5e59219357\ac348c43-04fa-425a-8bf7-8b9c1bbbece1\scratchpad\p11b-sbt-check.log`
   - Because the harness moved it to the background, the Stop-hook marker may not be recorded (the known issue).

   **Fail-before and pass-after (p11b)**

   Logs:
   - Baseline: `C:\Users\kalvi\AppData\Local\Temp\claude\34076d5e59219357\ac348c43-04fa-425a-8bf7-8b9c1bbbece1\scratchpad\p11b-baseline-959f7d6.log` (4 succeeded, 6 failed)
   - Repaired tree: `C:\Users\kalvi\AppData\Local\Temp\claude\34076d5e59219357\ac348c43-04fa-425a-8bf7-8b9c1bbbece1\scratchpad\p11b-repaired-tree.log` (10 of 10 passed)
   - The p11b files are byte-identical in both trees (checked with `diff -r`).

   | Test | Baseline 959f7d6 (key line) | Repaired tree |
   |---|---|---|
   | ER-1: John Smith and Jane Smith are never merged by the real `Resolver.run` | FAILED: `sameCluster(out, john, jane) was true John and Jane merged` (one cluster of s0P#0, s1P#0, 10.77/s0p#0, 10.77/s1p#0) | passed |
   | ER-1: the three-group W. Zhang chain (Wei, Wen, Wu) | FAILED: `sameCluster(out, a, b) was true mref:work:doi:10.77/z0p#0 and ...z1p#0 merged` | passed |
   | ER-1 / category 6: two Wei Zhangs on one paper | FAILED: `sameCluster(out, t.x0, t.x1) was true two slots of one paper merged` (tX#0, tX#1, tY#0) | passed |
   | ER-2 / category 6: an ORCID chain across two iDs | FAILED: `sameCluster(out, o.m1, o.m2) was false exact-ID pair split` | passed |
   | Categories 6 and 9: Spark-facing contract on all fixtures together | FAILED: `2: accepted ...uO0#0 ~ ...uO1#0 (orcid_equal) is not inside one cluster`, `4: cluster ... joins 'John Smith' and 'Jane Smith'`, `3: cluster ... holds 2 slots of work:dblp:conf/p11b/uX` | passed |
   | ER-3: the real `EvalRunner.main` reports the cluster level and the labeled pair with no pipeline decision | FAILED: the headline has no `researcher identity / CLUSTER LEVEL`. It shows only the decision level, with `different -> accepted 1, rejected 1`: an invented policy accept, a hidden false positive (P11bEvalRunnerSpec.scala:135) | passed |
   | [guard] ER-1 precondition: the real policy accepts every link | passed | passed (regression guard, not fail-before) |
   | [guard] SP-1 Müller/Mueller: an open, unresolved decision and 4 researchers for a team of 3 | passed | passed (regression guard) |
   | [guard] 120-author paper: 120 researchers, the common-name slots stay apart | passed | passed (regression guard) |
   | [guard] ER-3 fixture: 4 labeled rows, split 2 and 2 | passed | passed (regression guard) |

   - Task A stale-run spec on the repaired tree: 7 of 7 pass. It covers:
     - a foreign-run Alice–Jon edge cited by an adversarial model
     - the path and component case
     - near-miss edge stamps: upper case, trailing space, prefix only, blank, null, number, array, missing
     - a stale c_r=999 under five stamp variants
     - a control
     - a stale edge and a stale metric together
   - I did not run the Task A tests on the baseline. They use the new stamp behavior, and the baseline fake has no planting settings, so the evidence is the 74 old tests passing again plus these new tests.

6. **PROVENANCE:**
   - All fixtures are made up and built in code:
     - `P11bErFixtures.scala`: J. Smith and W. Zhang chains, Wei Zhang twins, an ORCID chain with X = 0000-0002-1825-0097 and Y = 0000-0001-5109-3700, the Müller slot, and the 120-author team
     - Phase 11 review inputs for ER-1, ER-2, ER-3 and SP-1
     - `CollabAdv` with planted R1 data
   - ER thresholds come from `modules/entity-resolution/config/er-values.PROVISIONAL.json`, which is unchanged.
   - Gold labels in P11bEvalRunnerSpec are fixture labels, not human gold. No real gold file was read.
   - No AWS, no model, no network and no clock. ScriptedLlm is not a model.
   - Code: working tree HEAD 959f7d6 plus the uncommitted Phase 11b repairs. The baseline is the provided worktree.

7. **DEFECTS FOUND:** No failing test is left in the tree.
   - **Observation for rag-engineer (minor, not failing):** on a path question where the search hit a refused stale row, the bundle has both a `path_search_incomplete` gap ("absence of a path is NOT established") and a `path_exists=false` fact. The fact is drawn from current-run component IDs, so it is valid, but the two statements read as a contradiction.

   **Coverage by requirement**

   | Category | Existing coverage | Added here | Remaining risk |
   |---|---|---|---|
   | 6: unresolved or conflicting coauthor endpoints | Spark PipelineSpec has an SP-1 test and conflict-mention tests (module level). ER has ClusterRepairSpec for ER-1 and ER-2 using hand-built drafts | Through the real ER pipeline: ER-2 ORCID chain, same-work twins, a contract on all fixtures (an accepted decision always sits inside one cluster, unique IDs, no two slots of one work, compatible names, no rejected decision inside a cluster), and a guard on the SP-1 input | Spark's handling of these outputs (SP-1 shadowing, team size, C_r) cannot run from tests/**. It is covered only by PipelineSpec inside the spark module |
   | 8: Spark known-graph cases | GraphAlgosSpec: degree, components including a long chain and the round limit, k-core (K4 with a pendant, triangle, path, isolated node), communities, bridges, paths. PipelineSpec: components, coreness, degree on its fixture | None: blocked | Everything cross-module. Also no empty-window or edgeless-graph test anywhere (T-2), which is spark-engineer's area |
   | 9: large teams and common-name resolution | GiantTeamSpec and CommonNameBlockSpec (Hadoop only). ER ClusterRepairSpec and ClusterEvalSpec (hand-built drafts, `headline` called directly) | ER-1 two-link and three-link chains through the real `Resolver.run`; the ER-3 end-to-end run of `EvalRunner.main` over gzip NDJSON input and a gold CSV; a 120-author two-source team | No full Hadoop → ER chain (Hadoop blocking output fed into ER). ER-4, ER-5 and ER-6 are not tested (minor, not repaired). The split of a large team as seen by Spark is blocked |

8. **ROUTED OUT / BLOCKED-ON:**
   - **BLOCKED-ON build-engineer, needs human approval for a second build change:** Spark is not on the `tests` classpath. `spark-sql` is `Provided` in `project/Dependencies.scala` and is not repeated in the `tests` project.
     - Exact error (probe log above): `[error] -- [E008] Not Found Error: ...\tests\src\test\scala\p11b\SparkProbe.scala:5:23 ... value spark is not a member of org.apache`
     - Every entry point in `modules/spark/src/main` (GraphAlgos, Pipeline, Canonical and so on) takes Spark types.
     - Uncovered from tests/** as a result: category 8 completely; the Spark half of category 6 (SP-1 team size, C_r and edges, and Canonical's open-pair counting of ER outputs); the Spark half of category 9.
     - The fix is the one build-engineer already proposed: add `libraryDependencies += Dependencies.sparkSql` to the `tests` settings, together with the Java 17 `--add-opens` options. I did not edit or request it.
   - **rag-engineer:** the observation in item 7.

9. **RISKS AND FOLLOW-UPS:**
   - I first asserted "no `path_exists=false` at all" after a refused edge. That was wrong: rag's design lets current-run component IDs establish no-path. The test now requires that any negative rests on exactly two `cc:` refs and never on the stale edge. It also adds a case where the component stamp is stale too, and then no `path_exists` fact may appear.
   - The ER-3 fail-before test checks the new report text (`researcher identity / CLUSTER LEVEL` and `labeled pairs with no pipeline decision: 1`). If entity-resolution-engineer rewords that text, this test must be updated.
   - The ER-1 and ER-2 fixtures model missing Phase 4 candidates (the oversize-block case) by leaving pairs out of the candidate list, not by running Hadoop.
   - Stop-hook marker: `sbt check` was moved to the background, so the marker may not be recorded (the known harness issue). A human can run `bash .claude/hooks/verify-tests-ran.sh run`.
   - The baseline worktree now holds the 3 copied p11b files. It is disposable.
---
