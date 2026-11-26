# Phase 11b repair round 1: entity-resolution-engineer (ER-1, ER-2, ER-3)

entity-resolution-engineer, delivered 2026-11-25T22:39:11.769Z (UTC). Transcribed: extracted mechanically from the agent's SubagentHandback call in the Phase 11b session transcript, and reproduced exactly between the rules below. Not byte-verified against an agent-written original; the agent wrote no file. SHA-256 of the body (UTF-8, between the rules, excluding the newline after each rule): `73bb13fcd01c10765fd468d78ade33719b11646c026cba3b1a95bf0b2dc50370`.

---
1. STATUS: COMPLETE

2. REQUEST: Phase 11b repair round 1 for ER-1 (transitive over-merge), ER-2 (a split component contradicting accepted decisions and dropping the ORCID identity) and ER-3 (evaluation must score the output clusters). Findings are from docs/agent-runs/phase-11/review-report-b-er-spark.md lines 14-51; baseline HEAD 959f7d6.

3. FILES CHANGED (all inside modules/entity-resolution/**)
- Modified: C:\Users\kalvi\scholarchain\modules\entity-resolution\src\main\scala\Resolve.scala
- Modified: C:\Users\kalvi\scholarchain\modules\entity-resolution\src\main\scala\Evaluation.scala
- Modified: C:\Users\kalvi\scholarchain\modules\entity-resolution\src\main\scala\Runners.scala
- Modified: C:\Users\kalvi\scholarchain\modules\entity-resolution\src\test\scala\ClusterSpec.scala (the line-74 expectation, plus one new invariant in the guarded real-data test)
- Modified: C:\Users\kalvi\scholarchain\modules\entity-resolution\src\test\scala\RepairSpec.scala (M5 test: its selector is pinned to the rejected pair's key; the assertion is unchanged)
- Created: C:\Users\kalvi\scholarchain\modules\entity-resolution\src\test\scala\P11bFixtures.scala
- Created: C:\Users\kalvi\scholarchain\modules\entity-resolution\src\test\scala\ClusterRepairSpec.scala
- Created: C:\Users\kalvi\scholarchain\modules\entity-resolution\src\test\scala\ClusterEvalSpec.scala
- Untouched: gold/**, docs/**, earlier evaluation outputs, modules/core, .claude/. No commits.

4. COMMANDS RUN (exit status)
- `sbt -batch "entityResolution/testOnly scholarchain.er.cluster.ClusterRepairSpec scholarchain.er.cluster.ClusterSpec"`: exit 1. This was the fail-before run for ER-1 and ER-2.
- `sbt -batch "entityResolution/testOnly scholarchain.er.eval.ClusterEvalSpec"`: exit 1. This was the fail-before run for ER-3 (the test does not compile without the fix).
- `sbt -batch "entityResolution/scalafmtAll" "entityResolution/test"`: exit 1. 136/137 passed; RepairSpec M5 failed (explained below) and I fixed it.
- In a scratchpad copy of the baseline made with `git archive 959f7d6 build.sbt project modules/core modules/entity-resolution | tar -x -C <scratchpad>/base` (exit 0): `MSYS_NO_PATHCONV=1 sbt -batch "entityResolution/runMain scholarchain.er.run.LocalEr <args> --out <scratchpad>/out-base"`: exit 0. Two earlier attempts failed on Windows path quoting (exit 1).
- In the repo: `MSYS_NO_PATHCONV=1 sbt -batch "entityResolution/runMain scholarchain.er.run.LocalEr <same args> --out <scratchpad>/out-new"`: exit 0. Both runs used only the Phase 4 local sample, not the gold file and not EvalRunner.
- `sbt -batch "entityResolution/scalafmtAll" "entityResolution/testOnly ...ClusterRepairSpec ...ClusterEvalSpec ...ClusterSpec ...RepairSpec"`: exit 0, 33/33 passed.
- `sbt check` at the repo root: exit 0.
- Also run: read-only git status and diff, file inspection, and a few zcat/grep counts on the scratchpad outputs.

5. TESTS: `sbt check` (repo root) PASS, exit 0, `[success] Total time: 880 s`.
- Per-module totals as printed: 375, 401, 73, 137 (entity-resolution, 12 suites), 65, 111, 57, 217, and 476 for the tests project (41 suites, 7 ignored, 4 pending).
- Total: 1912 tests run, 0 failed.
- `sbt check` was started in the foreground and the harness moved it to the background after 180 s. If the Stop hook did not record the marker, re-run `sbt check`; no source changed after it started.

Per finding:

ER-1 (transitive over-merge)
- Fail-before (ClusterRepairSpec):
  - `ER-1: a chain of accepted pairs never merges John Smith and Jane Smith *** FAILED *** ... equaled ClusterOut(Mention, "rid:sc:72dfdd84...", List(".../P1#0", ".../P2#0", ".../10.9/p1#0", ".../10.9/p2#0")) John and Jane were merged`
  - The same-work/different-position and dblp-homonym cases also failed: one cluster {E21#0, X1#0, X1#1} and one cluster {E21#0, X1#0, Y1#0}.
  - The fixture is the reviewer's input. The two aligned accepts come from the real ResearcherPolicy (verified by a precondition test); the J. Smith–J. Smith link is a hand-built score accept at 0.90.
- Fix (Resolve.scala, `Clusters.mentionCannotLink` and `mentionClusters`):
  - For every pair of component members that has no decision at all, a deterministic cannot-link check now runs, in this order:
    - same work at a different position gives `transitive_same_work_different_position`;
    - two different dblp homonym numbers give `transitive_dblp_homonym_differs`;
    - `!Norm.nameCompatible` gives `transitive_name_incompatible`.
  - Each hit becomes a violation, so the pair gets a new `conflict` draft with that single reason, and the component is split.
- Pass-after: all four ER-1 tests pass. John's cluster is {P1#0, John}, Jane's is {P2#0, Jane}, the John–Jane pair is a conflict with `transitive_name_incompatible`, and no output cluster contains name-incompatible members.

ER-2 (split component)
- Fail-before:
  - `ER-2: ... *** FAILED *** List("mref:work:dblp:conf/x/A20#0") did not contain "mref:work:doi:10.1/aaa#0" exact-ID pair split`
  - ClusterSpec line 74 (old expectation, changed in the same step): `2 did not equal 0`.
- Fix (Resolve.scala, `Clusters.form`, shared by researcher and work clusters):
  - A conflicted component is no longer turned straight into singletons. It is split in tiers:
    - first, keep only its accepted ExactId and DeterministicBibliographic edges;
    - any part that still has a violation keeps only its ExactId edges;
    - any part that still has a violation becomes singletons.
  - After clustering, every accepted draft whose endpoints are in different output clusters becomes `conflict` with reasons `<original reasons> + accepted_not_merged_component_split + original_outcome_accepted`. An LLM-adjudicated path is handled as before. So no accepted decision contradicts the clusters.
  - The ORCID-equal pair now stays merged and keeps `rid:orcid:X`. No ID formula changed: `idOf`, `fromAnchor`, `uniqueOf` and core are untouched.
- Why ClusterSpec:74 changed: it asserted `count(Accepted) == 2 // evidence kept` while the same test asserts that all three mentions are singletons. That locked in accepted decisions that contradict the clusters. It now asserts 0 accepted, and that both cut drafts are conflicts that keep `test_reason` plus `original_outcome_accepted`, so the evidence is still kept.
- RepairSpec M5 change: it picked `ds.find(_.outcome == Conflict)`, which now returns a demoted accept first. I pinned it to the rejected pair's key; its expected reasons are unchanged.
- Pass-after:
  - The ER-2 test passes: {m1, m2} is one cluster with resolvedId `rid:orcid:0000-0002-1825-0097`, m1–m2 stays accepted, m2–m3 is a conflict with `[score_at_or_above_accept, accepted_not_merged_component_split, original_outcome_accepted]`, and m1–m3 is a conflict with `transitive_cannot_link`.
  - The guarded real-data test ran (it did not skip) and now also asserts that no accepted decision is unmerged. It passes.

ER-3 (evaluation scores the output clusters)
- Fail-before: compilation failed, e.g. `value clusterLevel is not a member of scholarchain.er.eval.EvalRow`, `Not found: ClusterLevel`, `value headline is not a member of object scholarchain.er.eval.EvalRunner` (6 errors).
- Fix:
  - `EvalRow` has a new defaulted field `clusterLevel: Option[ClusterPrediction(sameCluster, pipelineDecision)]`.
  - `EvalRunner.evalRows` fills it from `out.mentionClusters` and `out.workClusters`. The decision-level `prediction` is unchanged, including the existing direct-policy fallback (see RISKS).
  - New `ClusterLevel.report` prints, per kind:
    - TP, FP, FN and TN;
    - precision, recall and F1 with Wilson intervals, per row and per logical unit;
    - `labeled pairs with no pipeline decision: N (scored at cluster level only)`;
    - `decision and cluster disagree: K (...)`;
    - rows that have no cluster.
  - New `EvalRunner.headline(testR, testW)` prints each kind's unchanged `Metrics.report` followed by its `CLUSTER LEVEL` section; `main` uses it.
- Pass-after: all four ClusterEvalSpec tests pass.
  - ER-1 shape: the decision level says rejected, the cluster level says same cluster with no pipeline decision, giving "false positive 1".
  - ER-2 shape: the decision level says accepted, the cluster level says not same, giving "false negative 1" and "decision and cluster disagree: 1".

6. PROVENANCE
- Gold-set version: not evaluated. You said not to run EvalRunner on the gold file, so I have no precision, recall or F1 before or after; the orchestrator's re-run produces them. I did not tune any thresholds or policy values, and I did not read gold labels.
- What downstream consumers will see, measured with LocalEr on the Phase 4 local sample:
  - Inputs, all under modules/hadoop/target/local-run8:
    - matchCandidate from run-e04b6f1f.../crossref-dblp-openalex-orcid-e66777f4;
    - work and mention from run-a9319748.../same subdirectory;
    - exactIdGroup from run-799748db.../same subdirectory.
  - Values: config/er-values.PROVISIONAL.json; samples: datasets/samples.
  - Raw outputs: C:\Users\kalvi\AppData\Local\Temp\claude\34076d5e59219357\ac348c43-04fa-425a-8bf7-8b9c1bbbece1\scratchpad\out-base and ...\scratchpad\out-new.
  - Printed summaries: ...\scratchpad\base-summary.txt and ...\scratchpad\new-summary.txt.
- Baseline vs repaired (researcher pairs stay 7791; work decisions are unchanged):

| Measure | Baseline 959f7d6 | Repaired |
|---|---|---|
| accepted / deterministic_bibliographic | 1935 | 1910 |
| accepted / exact_id | 315 | 315 |
| accepted / probabilistic | 179 | 157 |
| conflict / deterministic_bibliographic | 0 | 25 |
| conflict / exact_id | 7 | 7 |
| conflict / probabilistic | 10 | 32 |
| cannot-link-only conflicts | 10 | 57 |
| reason `accepted_not_merged_component_split` | 0 | 47 |
| reason `transitive_name_incompatible` | 0 | 0 |
| researcher clusters | 682 | 671 |
| researcher clusters with more than 1 member | 635 | 641 |
| `rid:orcid:` clusters | 533 | 535 |
| total cluster members | 2103 | 2103 |

  - The 47 demoted accepts were previously plain "accepted" decisions between members that the old code had already split into singletons. Those parts are now partly re-merged along their strong edges, which is why there are fewer clusters and more multi-member ones, and why 2 ORCID identities are recovered.
- New reason codes: `transitive_name_incompatible`, `transitive_same_work_different_position`, `transitive_dblp_homonym_differs`, `accepted_not_merged_component_split`.
- Changed decision outcomes: accepted becomes conflict for cut accepts, and this also applies to work drafts in a split work component.
- Effect on Spark: Canonical.scala openPairs (`outcome in (unresolved, conflict)`) will count more conflicts, and the `decision.open.conflict` counter rises. No Spark code change is required.
- EvalRunner command for the orchestrator: unchanged; there are no new flags. Use the same command as the previous evaluation: `sbt "entityResolution/runMain scholarchain.er.eval.EvalRunner --gold <gold csv> --values modules/entity-resolution/config/er-values.PROVISIONAL.json --candidates <dir> --works <dir> --mentions <dir> --exact-groups <dir> [--strata-meta <meta.json> --samples <dir>]"`. The headline now prints a `<kind> / CLUSTER LEVEL` section right after each kind's decision-level block.

7. ROUTED OUT
- None required. Optional: spark-engineer (modules/spark/**) may want to surface or count the new `accepted_not_merged_component_split` and `transitive_*` reasons separately in Canonical.scala openPairs. I did not write this.

8. BLOCKED-ON: none.

9. RISKS AND FOLLOW-UPS (for the orchestrator or the human)
- Decision-level fallback still invents a decision: as instructed, I kept the pair/decision-level section in its current form, so a labeled pair with no draft still gets a direct `ResearcherPolicy.decide` / `WorkPolicy.decide` prediction there. The new cluster section counts and labels such rows as "no pipeline decision (scored at cluster level only)". Removing the fallback from the decision section would change its numbers against the old result; that is your call.
- Split tiers keep DeterministicBibliographic edges (aligned DOI slots) in the first tier, which is less conservative than going straight to singletons. That is what keeps John and Jane each with their own aligned J. Smith. If the human prefers a stricter rule, it is a one-line change to `SplitTiers`.
- Pairs that already have an unresolved draft (for example `aligned_slot_name_mismatch`) are not re-checked by the pairwise cannot-link, so transitive merges across them behave as before.
- The pairwise check is O(n²) per accepted component. That is fine on the sample (the full module test run takes about 57 s), but very large components at scale would be slow.
- ORCID can still disappear when two separate output clusters share one ORCID: the duplicate-ID fallback to `rid:sc` existed before this repair and is silent. Making it visible would need a field on the core ResolvedCluster contract, which belongs to domain-engineer; I did not do it.
- The cluster-level section scores the pipeline at the configured thresholds. If DEV picks different thresholds, the two sections describe different operating points, and the report says so.
- Scratchpad baseline copy and outputs are disposable and outside the repo.
---
