# Phase 6 review report (code-reviewer, independent adversarial review of commits bc08968 and 70a2612)

Filed verbatim by documentation-engineer at the orchestrator's request on 2026-11-21. The reviewer has no write tools; its returned message is reproduced below without edits.

---

STATUS: COMPLETE

REQUEST: Read-only adversarial review of Phase 6 commits bc08968 (modules/spark/**, gate draft) and 70a2612 (gate decision). I read the committed files in the working tree, which you said equals HEAD 70a2612, plus the git-ignored run-3 record (_RUN.json, run-details.json, load-manifests/neptune.json).

VERDICT (recommendation only; the human decides): CHANGES-REQUIRED

Severity mapping: you asked for critical/major/minor/nit. My contract uses BLOCKING/MAJOR/MINOR/NIT, and critical = BLOCKING. There are no critical findings.

## Summary
The Spark jobs are correct for every path I could trace. The graph algorithms are sound:
- min-label components, exact k-core peeling, semi-synchronous LPA with a real fixpoint test, the modularity formula, the participation coefficient and the bounded multi-pair BFS.
- No large data is collected to the driver.
- Module boundaries hold: spark imports only `scholarchain.core`, and build.sbt:60 has `dependsOn(core, entityResolution)`, which the table allows.
- Every numeric claim in human-gate.md that cites `_RUN.json` or `run-details.json` matches exactly. I also cross-checked the totals for consistency:
  - summaries: 992+198+13 = 1203, 715+141+15 = 871, 288+60+15 = 363, total 2437.
  - edges_coauthored: 2696+2029+671 = 5396.
  - metric, component and community rows: 1995. temporal_metrics: 1995 x 8 = 15960. path_status: 45 = 3 x C(6,2).
  - In every window the community count is at least the component count, and in 2021 it is equal with 0 cross-community edges, which is consistent.

Changes are required mainly because the gate's review and test evidence is not filed in the repo, unlike phases 2 to 5. There are also several hash-dependent tests and silent-drop paths.

## FINDINGS

**F-A (major): gate review and test evidence is missing from the repo**
- Where: docs/agent-runs/phase-06/ (human-gate.md:28, 80-82, 92-101, 109-120).
- Evidence: the gate rests on code-review rounds 1 and 2 (REQUEST CHANGES, then APPROVE with N1 to N5), the storage-engineer sign-off with conditions, and the build-change APPROVE. It says these "are filed by the orchestrator with the phase evidence". docs/agent-runs/phase-06/ contains only prerequisites.md and human-gate.md: no review-report.md, agent-report.md, repair-01.md, commit.txt or prompt.md. Phases 2 to 5 all have them, for example docs/agent-runs/phase-05/review-report.md.
- The sbt check results are also unbacked: 20:33/931 s, 22:11/799 s, 22:37/1088 s, "0 failed, 1 pending". No log or marker excerpt is cited.
- Scenario: a later auditor or Phase 7 owner cannot check that F1 to F3 and F5 to F22 were really fixed, what N1 to N5 and the F4 conditions say exactly, or that check passed on the final content. Three of the eight ticked checklist items depend on this missing evidence. This breaks the CLAUDE.md rule that every reported result points to its raw output and run record.
- Fix: file the round 1 and round 2 review reports, the storage-engineer review, the build review, the spark-engineer agent report (repair list) and the sbt check output or hook-marker evidence under docs/agent-runs/phase-06/. Add commit.txt.
- Owner: orchestrator files them; the path owner is documentation-engineer (see the ownership audit for the ambiguity).

**F-B (minor): run 3 was produced by uncommitted code**
- Where: `_RUN.json` `codeVersion` "be035fa-dirty"; human-gate.md:38, 130.
- Evidence: the real-data results in the gate came from a dirty tree before bc08968. The load manifests contain `communitiesConverged`, so the run is post-repair, but nothing ties run 3 to the committed bytes. Hadoop is also `203525176368-dirty`. The gate discloses this (disclosure 3).
- Scenario: if anything changed between run 3 and the commit (for example a formatting hook or a late edit), the quoted results describe code that is not in git. storage-engineer already proposes that dev loads refuse `-dirty`.
- Fix: rerun on a clean checkout of 70a2612 with `--code-version 70a2612`, compare the table fingerprints with run 3 and record the result. Do this before Phase 7 loads.
- Owner: spark-engineer (run). The Hadoop dirty version is hadoop-engineer's.

**F-C (minor): some violations neither fail the run nor go to rejects**
- Where: CoauthorGraph.scala:92-94, 113-114, 163-168; Pipeline.scala:126-154.
- Evidence:
  - `violation.pair.mentionUnmapped` and `violation.pair.canonicalWorkMissing` are only counted. The rows are filtered out and do not reach the `rejects` table.
  - `violation.window.*.edgeIdFailed` is only counted. A null `edgeId` would be exported into edges_coauthored, which is the Neptune `idColumn`.
  - These counters are not in the hard invariant list. `edgeEndpointNotInWindowNodes` is caught indirectly by `degreeHandshake`.
- Scenario: a broken Hadoop pair output silently loses coauthor edges, so C_r, W_r, components and communities are understated while the run reports success. The only trace is a non-zero counter. A null edge ID breaks the Phase 7 load. This contradicts the stated policy at Pipeline.scala:377-379: fail, do not silently drop.
- Fix: add `require(n == 0)`, or add them to `inv` so they fail. If dropping is intended, send the rows to rejects. Add a fixture test with an unmapped pair mention.
- Owner: spark-engineer.

**F-D (minor): unit tests depend on the LPA hash, which N4 only partly covers**
- Where: GraphAlgosSpec.scala:125-145 (two triangles, community stats, modularity 5/14) and 156-178 (bridge measures); PipelineSpec.scala:630.
- Evidence: two triangles has two LPA fixpoints, {ABC}/{DEF} and the whole graph as one community. Which one is reached depends on `xxhash64(id, round)`. N4 labels only the two-triangles test. The bridge test and the stats/modularity assertions get their partition from `GraphAlgos.communities` too, so the hand-computed 4/9 and 5/14 are only valid if the hash picks the split.
- Scenario: a Spark upgrade that changes xxhash64 seeding, or a change to the activation rule, fails the bridge, stats and modularity tests even though those functions are correct. Or it hides a bug behind a different partition.
- Fix: in the bridge, communityStats and modularity tests, build the `comm` DataFrame by hand: {A,B,C} -> com:A, {D,E,F} -> com:D. Keep one LPA test, labelled as a regression test.
- Owner: spark-engineer.

**F-E (minor): convergence reaches summaries and the S3 Vectors manifest only partly**
- Where: Summaries.scala:105-107; Export.scala:243-263; human-gate.md:76.
- Evidence: the gate says the convergence flags "are carried into summaries". The summaries table has no `communitiesConverged`/`communityRounds` columns. It gets a text caveat only when LPA did not converge, so a converged summary carries no state at all. The s3vectors.json manifest has neither the dependency note nor the flags in `metadataColumns`, and PipelineSpec.scala:701 checks neptune, dynamodb and s3 only.
- Scenario: the Graph-RAG runtime retrieves community and researcher summaries from S3 Vectors and cannot filter or cite convergence as metadata. It can only parse prose.
- Fix: add both columns to the summaries table, add them to s3vectors `metadataColumns` with the dependency note, extend the test, and correct the gate wording.
- Owner: spark-engineer (code); documentation-engineer or orchestrator (gate wording).

**F-F (minor): the P = 0 limitation text is false when LPA did not converge (confirms N2, with the exact failure)**
- Where: Pipeline.scala:655; run-details.json:339.
- Evidence: the text says "a node with P = 0 has no neighbour outside its community and is never a bridge". That is true at a fixpoint, because a node whose neighbours all sit in another community would move. It is false for an unconverged run: a degree-1 node whose only neighbour has another label has P = 1 - 1^2 = 0 and crossCommunityDegree = 1. With minScore 0.0 it gets isBridge = true.
- Run 3 converged everywhere, so the run-3 text is not wrong for run 3.
- Fix: make the sentence conditional on convergence, or drop the second clause.
- Owner: spark-engineer (part of N2).

**F-G (minor): checkpoints use more memory and storage than needed at scale**
- Where: GraphAlgos.scala:19-28, 215-221.
- Evidence: when `checkpointEvery > 1`, the non-checkpoint rounds call `persist()`, and the previous `labels`/`prop` are never unpersisted in `communities`. Checkpoint directories are never deleted. With the default every = 1, every round of every algorithm in every window writes Parquet: k-core alone took 47 + 43 + 30 rounds, with several writes per round.
- Scenario: on EMR, executor storage memory grows with `checkpointEvery > 1`, and S3/HDFS checkpoint objects pile up across runs, which costs money.
- Fix: unpersist superseded frames, and record a cleanup policy for the per-nonce checkpoint directory. The scale effect is not measurable until the EMR run.
- Owner: spark-engineer.

**F-H (nit): wrong comment on status rows**
- Where: Pipeline.scala:254.
- Evidence: the comment says "at most four rows", but `status` has six possible values. The collect is still bounded, so this is harmless.
- Owner: spark-engineer.

**F-I (nit): config file not recorded in provenance**
- Where: Main.scala:86; Pipeline.scala:462-491.
- Evidence: the `--config-file` path or hash is not in provenance. The effective values are recorded, so this is only an audit-trail gap. spark-values.PROVISIONAL.json also repeats the `match.*` thresholds (0.85/0.55) that Spark does not use, and they can drift from the ER run's policy.
- Owner: spark-engineer.

**F-J (nit): LPA tie-breaking assumes integer weights**
- Where: GraphAlgos.scala:187-189.
- Evidence: comparing scores with exact `max(score)` on summed doubles is deterministic only because weights are integer counts. Non-integer weights would make ties depend on partitioning.
- Fix: document the assumption or sum as long.
- Owner: spark-engineer.

Confirmed, and already tracked as follow-ups (no new finding):
- N1: the path summary says "Shortest path" for `found_truncated` (Summaries.scala:284).
- N3: the substring check at Pipeline.scala:349, and the authorPaper/pair provenance is never checked.
- N5: the frontier-cut test has no revisit assertion.

## Topic coverage
1. **Correctness:** traced every job. The convergence logic is right: LPA tests `pending` before applying moves, so `converged = true` means the result really is a fixpoint. Components and k-core fail the run at their round limit. Paths implement all-shortest-path BFS with deterministic caps. Defects: F-C, F-F, F-J.
2. **Graph tests:** degree, components, k-core, all the path tests, the metrics fixture (Ann P3, C3, T7, A 7/3, W4) and the CommunityConvergenceSpec graph are hand-computable. I checked them on paper. The CommunityConvergenceSpec graph has exactly one fixpoint partition (Ann = Bob is forced), so it is hand-computable. The tests would fail without the behaviour, except where F-D applies.
3. **No driver collect:** no violation. The only collects are scalar `.head()` aggregates, at most 6 status rows, distinct provenance rows, and Describe's aggregated output.
4. **Provenance:** dataset ID and version, Spark code version, ER and Hadoop code versions, all parameters including round limits and caps, input paths and output root are all recorded. Gaps: F-B (dirty), N3, F-I.
5. **Convergence:** honestly surfaced. Flag columns are on communities, community_stats, bridge_measures and researcher_metrics. window_summary has scalars, run-details.json has the convergence block plus a conditional limitation, and the summaries carry a text caveat. The unconverged case is still handled and tested: PipelineSpec.scala:666-707 with `lpaMaxRounds = 1`, which cannot converge. Gaps: F-E, F-F.
6. **Gate claims:** all row counts, window metrics, rounds, convergence flags, table counts, code versions, zero counters, `worksWithTeamOver1ButNoPairs`, parameter values, absolute manifest paths and the 44-test count (14 + 1 + 28 + 1) match the evidence. The gate itself says "team 613" is not confirmed. Unverifiable claims are listed below and in F-A.

## UNVERIFIED
- **sbt check passed on the final content** (timings, "0 failed, 1 pending", hook record). Verify with `sbt check` at the repo root on 70a2612, plus the hook marker from `bash .claude/hooks/verify-tests-ran.sh check`.
- **Review outcomes** (round 1 and 2 findings, APPROVE, N1 to N5, storage-engineer conditions, build-review APPROVE): not in the repo (F-A). Needs the filed reports.
- **CommunityConvergenceSpec fails with the old crc32 activation**, and crc32 parity was the root cause (gate line 73). Verify by temporarily restoring the crc32 activation at GraphAlgos.scala:211-214 in a scratch branch, then `sbt "sparkAnalytics/testOnly scholarchain.spark.CommunityConvergenceSpec"`. It should fail; with xxhash64 it should pass.
- **Run 3 matches the committed code.** Rerun on a clean 70a2612 with the same inputs and `--nonce c2abec44-7812-45b3-9717-72415050b3d7`, then compare the `run-details.json` fingerprints.
- **Modularity values in window_summary** (Parquet, which I cannot read). Verify with `sbt "sparkAnalytics/runMain scholarchain.spark.Describe --run <run-3 dir> --tmp <scratch>"`.
- **"Phase 3 core contracts unchanged"**, and **which files each commit touched**: I have no shell and the GitHub MCP failed to connect (auth header error). Verify with `git diff --stat 1b89fda..70a2612 -- modules/core` and `git show --stat bc08968 70a2612`.
- **EMR 8.2 ships Spark 4.1.3**: an external fact, which the gate itself marks UNVERIFIED. Check the EMR Release Guide.
- **Which test is pending.** Verify with `sbt check` output, grep "pending".

## OWNERSHIP AUDIT
The writers below are as stated in the gate. I could not read commit metadata, so I could not confirm commit authors.
- **modules/spark/src/main/scala/*.scala, src/test/scala/*.scala, src/test/resources/log4j2.properties, config/spark-values.PROVISIONAL.json:** writer spark-engineer, owner spark-engineer (section 2). OK. The unit tests in modules/spark/src/test/** belong to the module owner (section 3). OK.
- **docs/agent-runs/phase-06/human-gate.md:** writer is the orchestrator ("recorded by Claude Code at the human's instruction"). The ratified section 2 cell reads "docs/** except docs/agents.md, docs/agent-runs/**, docs/incidents/**", which literally excludes docs/agent-runs/** from documentation-engineer. The section 3 reading that assigns it to documentation-engineer is still pending ratification. MISMATCH/AMBIGUOUS: the orchestrator is not an artifact owner, and the path's owner is unresolved under the ratified text. Section 6 ("Ambiguous ownership") says to escalate to the human. Phases 0 to 5 follow the same pattern.
- **No change outside these paths was reported.** build.sbt (9879a20) is outside the reviewed commits.

## ROUTED OUT / BLOCKED-ON
- Filing the phase-06 evidence (F-A): orchestrator; path owner documentation-engineer, pending ratification of the docs/agent-runs reading (human).
- Fixes F-B to F-J and N1 to N5: spark-engineer. The Hadoop `-dirty` provenance: hadoop-engineer.
- Ratifying who owns docs/agent-runs/**: human, via a matrix amendment drafted by factory-engineer.
- No BLOCKED-ON items.

VERDICT: REQUEST_CHANGES
