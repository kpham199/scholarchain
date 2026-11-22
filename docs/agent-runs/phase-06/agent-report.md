# spark-engineer final report, Phase 6 implementation (handback was refused by the harness, one report per run; text as the agent wrote it)

Author: spark-engineer (returned message). Filed verbatim by the orchestrator on 2026-11-22 under the human-owned docs/agent-runs/** rule; extracted mechanically from the subagent transcript (a250fda6641af5ffb/06-handback.md), message timestamp 2026-11-21T21:25:03Z UTC. Nothing below the rule was edited.

---

FINAL REPORT (replaces the earlier interim INCOMPLETE report)

1. STATUS: COMPLETE for the local scope. sbt check passed and the Stop-hook marker was recorded. NOT done: the EMR run (MANUAL ACTION REQUIRED below). Open quality item: label propagation did not converge in 2 of 3 windows even at 200 rounds.

2. REQUEST: Implement the ScholarChain Spark collaboration-analysis pipeline (jobs 1-11) under modules/spark/** from the phase-05 gate and the phase-06 handoff (e2a640b), with the human's provisional parameters (window 2020-2021, bridge.maxHops 3, bridge.minScore 0.0, policy v1, entity links from er-run-combined-a).

3. FILES CHANGED (all created, all under C:\Users\kalvi\scholarchain\modules\spark\)
- src/main/scala/: LocalCompat.scala, Inputs.scala, Canonical.scala, CoauthorGraph.scala, GraphAlgos.scala, Metrics.scala, Summaries.scala, Export.scala, Pipeline.scala, Main.scala, Describe.scala
- src/test/scala/: SparkSmokeSpec.scala, TestKit.scala, GraphAlgosSpec.scala, PipelineSpec.scala
- src/test/resources/log4j2.properties
- config/spark-values.PROVISIONAL.json (PROVISIONAL config values: window 2020-2021, bridge.maxHops 3, minScore 0.0, policy v1, match.* copied from the ER config)
- Not mine: .claude/settings.json shows as modified in git status. I did not touch it; it was clean at session start.

4. COMMANDS RUN (observed)
- sbt "sparkAnalytics/testOnly *SparkSmokeSpec": exit 0, 1 test passed.
- sbt sparkAnalytics/compile: exit 0.
- Several `sbt scalafmtAll "sparkAnalytics/test..."` runs during development. Failures found and fixed: test method name clash with ScalaTest `execute`; Spark planner out-of-memory and stall (cause in section 9); executor stall in Spark codegen/RPC class loader under sbt on Windows; empty-table schema inference. A few runs were killed by my own `timeout` and produced no result.
- Final `sbt scalafmtAll "sparkAnalytics/testOnly *PipelineSpec"`: exit 0, 15 of 15 passed. `sbt scalafmtAll "sparkAnalytics/test"` earlier: GraphAlgosSpec 11 of 11 passed.
- Real-data run 1: `sbt 'set sparkAnalytics / Test / run / fork := true' 'set ...javaOptions ++= add-opens' "sparkAnalytics/Test/runMain scholarchain.spark.Main --local --teams <hadoop teams run dir> --ingest <hadoop ingest run dir> --er C:/Users/kalvi/scholarchain/modules/entity-resolution/target/er-run-combined-a --out .../modules/spark/target/real-run-1 --config-file .../modules/spark/config/spark-values.PROVISIONAL.json --code-version 1b89fdafb80f1bd59839ac7c99241d8a7148fd36-dirty --checkpoint-dir ..."`: succeeded, 385 s.
- sbt with `sparkAnalytics/Test/runMain scholarchain.spark.Describe --run <run-1 dir>`: succeeded (distributions below).
- Real-data run 2: same inputs, `--max-rounds 200`, out real-run-2: succeeded (761 s for the Describe plus this run).
- `sbt check` from the repository root, exit 0, "markTestRun: formatting, compilation and all tests passed.", Total time 776 s. Per-module totals observed: 89 (1 pending), 128, 27 (spark), 65, 317 succeeded, 0 failed. This run did not update the Stop-hook marker (it was started via a redirect/timeout wrapper).
- A second plain `sbt check` (background): exit 0; the marker was still not updated.
- `bash .claude/hooks/verify-tests-ran.sh run` (runs sbt check): exit 0, Total time 784 s, then printed "verify-tests-ran: recorded a successful 'sbt check' run in .claude/.last-test-run". No source file changed after it.

5. TESTS: `sbt check`: PASS. Spark module: 27 tests (SparkSmokeSpec 1, GraphAlgosSpec 11, PipelineSpec 15), all passed. Each behavior has a test with hand-computed expectations:
- degree and weighted degree (isolated node 0)
- components (ids, sizes, chain needing several rounds, singleton, round-limit gives converged=false)
- k-core (K4 plus pendant, triangle, path, isolated)
- communities (two triangles joined by one edge; community stats; modularity 5/14; single edge converges)
- bridges (cross-community degree, participation coefficient 4/9, minScore filter)
- paths (all shortest paths, hop bound, node_missing, same_node, path cap with dropped counts, evidence edge IDs, weights and works)
- Pipeline on an 18-mention fixture written with core records: self-pair drop, duplicate-work merge via cluster, conflict pair kept unmerged, rejected authorship counted, windows, P/C/T/A/M/W for one researcher, summaries cite evidence, aggregated edges validate as core CoauthorEdge with the core edge ID, RunReport reads back, identical table fingerprints across two runs, an existing output directory is never overwritten.

6. PROVENANCE / INPUTS (all schemaVersion 1; paths under C:/Users/kalvi/scholarchain/)
- Hadoop teams-and-pairs (job teams-and-pairs): modules/hadoop/target/local-run-both/run-3a69bd338d2d7d759c992a9a1843be9ae0b6cee9a901936405f1ae74e65bdb73/crossref-dblp-openalex-orcid-e66777f4/{authorPaper 2799 rows, pair 6904}
- Hadoop ingest: .../run-38a63da66be02c579cee3cf5df9ff562555f7deb7d543bf4e5a737c4dc9f05d8/crossref-dblp-openalex-orcid-e66777f4/{work 614, mention 2799, venue 31, institution 255, link 1019 (all mention_institution, no work_topic)}
- Phase 5 accepted-links export: modules/entity-resolution/target/er-run-combined-a/{researcherCluster 1015 clusters, workCluster 223, researcherDecision 17669}; ER code version 8f0704e76453d3777f874d194ddbd9cba1a3412e, policy v1 (read from the file provenance; dataset ID/version in the manifest come from it).
- Phase 3 core contracts used unchanged (WorkRecord, AuthorPaperRecord, CoauthorPairRecord, ResolvedCluster, ResolutionDecision, CoauthorEdge, RunManifest, RunReport, config loader). No change needed, no domain-engineer blocker.
- Code version recorded: 1b89fdafb80f1bd59839ac7c99241d8a7148fd36-dirty (work uncommitted).
- Parameters (PROVISIONAL; recorded in every manifest): window 2020-2021 plus yearly slices 2020 and 2021, maxHops 3, minScore 0.0, policy v1, partitions 4, buckets 4, checkpointEvery 1, pathTopK 6, maxPathsPerNode 5, maxFrontierPerPair 10000, maxRounds 50 (run 1) and 200 (run 2), summary top 3.
- Windows and inclusion rule: configured 2020-2021 first, then one slice per year. A canonical work is in a window when its canonical year (preferred source dblp, then crossref, then openalex) is in [start,end] inclusive. Slices are subsets of the full window. Edge counts, components and communities are not additive across windows. First and last collaboration years are computed inside the window. Works outside 2020-2021 (years 2015-2019, 2022, 2024, 2026) are in no window. This rule is written to run-details.json.

7. RESULTS (real data)
Output paths (target/ is git-ignored and regenerable):
- Run 1: C:/Users/kalvi/scholarchain/modules/spark/target/real-run-1/run-16e6c75705b64ad7e605fc1e00b2b8ff2d4dde83a351598c5640d49fdc049802
- Run 2: C:/Users/kalvi/scholarchain/modules/spark/target/real-run-2/run-d929baffd67ba7158ef52a5648cb62b3b0e44def5ffaf68c733584b8b9fdeef2
- Each contains the Parquet tables, `_RUN.json` (core RunReport with all counters), `run-details.json`, and `load-manifests/{neptune,dynamodb,s3vectors,s3}.json`. Logs and counters: scratchpad real1.txt and real2.txt.

Canonical tables:
- Researcher nodes 1015 (850 multi-mention; 204 with open unresolved/conflict pairs).
- Work nodes 223 (3 with disagreeing source years; 4 without venueId).
- Authorship edges 1089 (916 merged from several mentions).
- Venues 31, institutions 255, topics 0 (no Topic records or work_topic links in Phase 4).
- Affiliation edges 949, published_in edges 219, mention_resolution 2799 (all via cluster, 0 provisional-ID fallback).
- unlinked_mention_pairs 616 (570 unresolved + 46 conflict, kept unmerged). Of the 570 unresolved pairs, 315 have both mentions inside one cluster anyway; reported, not repaired. Conflict pairs inside one cluster: 0.

Rejected / integrity violations (all counted; rejects table has 0 rows):
- authorship work node missing 0, researcher node missing 0
- institution node missing 0, venue node missing 0
- mentions without identity 0, mention unmapped in pairs 0
- core ID parser failures on pairs 0, unsupported schemaVersion 0
- self-pairs after resolution 0 (the drop path is covered by the fixture test)
- pairs: 6904 raw, 2832 distinct (a,b,work), 4072 duplicates merged (three sources of the same work), 16 pairs whose source year differs from the canonical year
- works with team size >1 but no pair records: 1 (full window), 0 (2020), 1 (2021)
- hard invariants (edge order, weight equals work count, years inside window, row counts, degree handshake, coreness not above degree): 0 failures in every window.

Graph counts per window:
| window | works | nodes | edges | components | largest | fraction | singletons | maxCoreness | modularity |
| 2020-2021 | 215 | 992 | 2696 | 182 | 55 | 0.0554 | 16 | 19 | 0.957 |
| 2020-2020 | 154 | 715 | 2029 | 130 | 31 | 0.0434 | 14 | 19 | 0.955 |
| 2021-2021 | 61 | 288 | 671 | 60 | 16 | 0.0556 | 2 | 13 | 0.945 |
- Components converged in 6/4/3 rounds, k-core in 47/43/30 rounds (all converged).
- Transition 2020 to 2021: 11 researchers and 4 edges in both.

Communities and bridges:
- Run 1 (50 rounds): not converged in any window. Communities 197/139/62, cross-community edges 56/24/3.
- Run 2 (200 rounds): 2020-2021 193 communities (NOT converged), 2020-2020 137 communities (NOT converged), 2021-2021 60 communities converged at round 102 (0 cross-community edges).
- Communities are nearly the components (few large teams), so isBridge flags are few: 65/28/5 for 2020-2021/2020/2021 (minScore 0.0).

Metric distributions, full window 2020-2021 (min / median / p90 / max / mean):
- p_r 1/1/1/5/1.07
- c_r 0/4.5/10/26/5.44
- t_r 1/6/12/35/6.98
- a_r 1/6/11/22/6.45
- m_r 1/6/11/22/6.53
- w_r 0/4.5/10/33/5.61
- coreness 0/4/8/19/4.88
- componentSize 1/7/16/55/10.27
- communitySize 1/6/14/27/7.64
- participationCoefficient 0/0/0/0.667/0.021
- Slice distributions are in real2.txt (Describe output).

Path results (selected pairs: top 6 by weighted degree in the largest component, all 15 pairs; bridge.maxHops 3):
- 2020-2021: 13 found, 2 not_found_within_max_hops; paths: 6 with 1 hop, 4 with 2 hops, 3 with 3 hops.
- 2020-2020: 15 found (7/4/4 by hops). 2021-2021: 15 found (all 1 hop).
- No pair dropped by the path cap or frontier cap.

Partition counts (Parquet partition-column values, part files):
- Canonical tables: partitionBy(bucket), 4 buckets and 4 files each. Empty tables (nodes_topic, rejects) have 0 files.
- Window tables: partitionBy(window), 3 partitions and 3 files each; window_transitions has 1.
- Spark shuffle partitions in the run: 4 (local[2]).
- Row counts: nodes_researcher 1015, nodes_work 223, nodes_venue 31, nodes_institution 255, edges_authored 1089, edges_affiliated 949, edges_published_in 219, mention_resolution 2799, unlinked_mention_pairs 616, edges_coauthored 5396, researcher_metrics 1995, components 1995, communities 1995, community_stats 398, bridge_measures 1995, path_evidence 43, path_status 45, summaries 2436, temporal_metrics 15960, window_summary 3.

Stage DAG / shuffle notes (also in code documentation):
- Scan and explode of clusters, then mention join (shuffle on mentionRef), then work-map join (shuffle on workId).
- Canonical group-bys per researcher and per (work, researcher). Pair rows join to mentions (two shuffles) and the work map, then a distinct on (a,b,work).
- Per window: group by (a,b) for edges. Each iterative algorithm round (components, k-core, label propagation, path BFS) is one join on node id plus one group by, followed by a Parquet checkpoint.
- Nothing collects the graph on the driver; the driver sees only scalar counts and at most a few rows (provenance check, per-status counts).

8. ROUTED OUT
- Load-manifest contract (format `scholarchain-spark-load-v1`, defined in this module, no core contract exists): domain-engineer and storage-engineer.
- Algorithm parameter keys (rounds, path caps, top-K) cannot be Phase 3 config keys (closed set, domain-engineer): currently explicit job parameters recorded in the manifest. Suggest `spark.*` keys.
- build.sbt not edited; no build change was needed.

9. RISKS AND FOLLOW-UPS
MANUAL ACTION REQUIRED: the bounded EMR Spark run was NOT run; no cluster result is claimed. Target emr-spark-8.1.0 (Spark 4.1.1) availability for the intended cluster type is UNVERIFIED. A cluster run needs human approval and an approved script (infra-engineer/deploy-engineer). Shuffle volume, skew, iteration counts and S3 checkpoint behaviour at scale are unmeasured.

1. Planner problem found and fixed: `Dataset.checkpoint()` keeps an exploding join size estimate, which caused an OutOfMemoryError in Spark's optimizer (jstack: BigInteger multiplication in the planner). Checkpointing now writes each round to Parquet and reads it back. Local sessions also disable broadcast, runtime filters and codegen because a jstack showed executor threads stuck in the RPC class loader under sbt on Windows; these settings are in `SparkSessions.local` only, not in the cluster session.
2. Label propagation did not converge within 50 rounds in any window and within 200 rounds in 2 of 3. Results are reported with converged=0. Human to decide: accept, raise rounds (cost grows), or choose another algorithm.
3. P_r, C_r, T_r, A_r, M_r, W_r were not defined in the brief. Definitions used (Metrics.scala): P publications, C distinct coauthors (graph degree), T total team size, A average, M maximum with its work IDs, W weighted degree. Human to confirm; W may have meant something else.
4. Yearly slices are derived from the one configured window; no separate window-list config key exists. All values stay PROVISIONAL until ratified.
5. The sample is mostly disjoint small teams (median 1 publication per researcher, communities nearly equal components), so bridge and community results are weakly informative.
6. Manifests carry a `-dirty` code version because the work is uncommitted; rerun after commit for a clean version. Reproducibility (equal fingerprints) is tested on the fixture only; the two real runs used different parameters.
7. ER gaps from the handoff still open (thresholds not in ER provenance; ER outputLocation is logical). Mention refs were checked: 0 unmapped.
8. `.claude/settings.json` is modified in the working tree by someone else.

BLOCKED-ON: nothing.
