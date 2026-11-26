# Phase 11b human gate: repair of the deferred Phase 11 findings

Reviewer: Kalvin Pham
Date prepared: 2026/11/26
Status: **ACCEPT WITH CONDITIONS** The spec gate is NOT MET (N1 MAJOR open; five repairs PARTIAL); acceptance would be a recorded deviation with the conditions under Signature. Status, Decision and Conditions were filled, and completed items ticked, at the human's request on 2026-11-26. The decisions listed under "Human decisions needed" are still the human's. Paths are relative to `docs/agent-runs/phase-11b/` unless they start with `modules/`, `tests/`, `.claude/` or `docs/`. A claim with no filed evidence is marked UNBACKED.

## Scope

- **Phase:** 11b, the repair of the Phase 11 deferred MAJORs ER-1, ER-2, ER-3, SP-1, C-F1 and C-F2, plus the blocked adversarial test categories 6, 8 and 9. The prompt is in `prompt.md` (verbatim).
- **Baseline:** HEAD `959f7d6`, clean working tree. All changes are uncommitted; nothing was committed or pushed.
- **Not touched:** `.claude/**`, `.claude/.last-test-run` (written only by the hook's own `run` mode), `modules/core/**` (`git diff 959f7d6 -- modules/core` is empty), CLAUDE.md, docs/agents.md. No AWS, terraform or model call was made. Only one sbt ran at a time.
- **Out of scope and still open from Phase 11:** R-1 with RR2-F1 and RR2-F2 (semantic claim verification), A-F1, A-F2, A-F3, C-F5, P11D-1 and all MINORs not listed here.

### Files changed (writer = owner in every case; confirmed by the code-reviewer ownership audit)

| Owner | Files |
|---|---|
| entity-resolution-engineer | main: `Resolve.scala`, `Evaluation.scala`, `Runners.scala`. test: `ClusterSpec.scala` (line-74 expectation reversed, see ER-2), `RepairSpec.scala` (selector pinned, assertion unchanged), new `P11bFixtures.scala`, `ClusterRepairSpec.scala`, `ClusterEvalSpec.scala` |
| spark-engineer | main: `Canonical.scala`, `CoauthorGraph.scala`, `Metrics.scala` (doc), `Pipeline.scala`. test: `PipelineSpec.scala` |
| storage-engineer | main: `GraphRead.scala`, `Neptune.scala`. test: new `GraphRunStampSpec.scala`, `NeptuneRunStampSpec.scala` |
| rag-engineer | main: `GraphAccess.scala`, `Agents.scala`, `Resolver.scala`, `Runtime.scala`. test: new `StaleRunSpec.scala`; `CollabFixture.scala`, `CollabRepairSpec.scala`, `CollabRuntimeSpec.scala` (fakes emit stamps; one assertion strengthened) |
| service-engineer | test only: `modules/services/src/test/scala/ServiceFakes.scala`. **Not named in the phase prompt.** It was routed by the orchestrator because the new stamps made 6 services tests fail on a test fake that only service-engineer may edit. No services main code changed. |
| build-engineer | `build.sbt`: `entityResolution` and `sparkAnalytics` added to `tests.dependsOn`, and the comment above it re-wrapped (`logs/build-sbt.diff`). The comment re-wrap is the only text beyond the two approved lines. |
| test-engineer | `tests/src/test/scala/ragadv/CollabAdv.scala` (AdvNeptune fake), new `ragadv/AdversarialCollabStaleRunSpec.scala`, new `tests/src/test/scala/p11b/**` (3 files) |
| orchestrator | `docs/agent-runs/phase-11b/**` (prompt, transcribed reports, logs, this draft) |

## Evidence

| What | File |
|---|---|
| Transcribed agent reports (SHA-256 of each body in its header) | `repair-r1-entity-resolution-engineer.md`, `repair-r1-spark-engineer.md`, `repair-r1-storage-engineer.md`, `repair-r1-rag-engineer.md`, `repair-r1-service-engineer-fakes.md`, `build-engineer-tests-dependsOn.md`, `test-report-test-engineer.md`, `review-report-reread.md` |
| Fail-before / pass-after | `logs/sp1-*.log`, `logs/cf-storage-*.log`, `logs/cf-rag-*.log`, `logs/test-engineer-p11b-baseline-959f7d6.log`, `logs/test-engineer-p11b-repaired-tree.log` |
| ER fail-before | **No log file.** The failing and passing output lines are quoted in `repair-r1-entity-resolution-engineer.md` section 4 and 5 only. The p11b baseline log independently shows ER-1, ER-2 and ER-3 failing at `959f7d6` through the real `Resolver.run` and `EvalRunner.main`. |
| ER effect on the Phase 4 local sample (LocalEr, baseline vs repaired) | `logs/er-localer-summary-baseline-959f7d6.txt`, `logs/er-localer-summary-repaired.txt` |
| New ER evaluation (Phase 5 result kept, unchanged) | `evaluation-raw-11b.txt`, `evaluation-by-stratum-raw-11b.txt` |
| Preserved files, checksums before the phase and re-checked at the end (all OK) | `logs/preserved-eval-sha256-before.txt` |
| Intermediate full checks by agents (exit 0 except rag's, which failed on others' fakes as reported) | `logs/er-round1-sbt-check-filtered.log`, `logs/sp-round1-sbt-check.log`, `logs/storage-round1-sbt-check.log`, `logs/rag-round1-sbt-check-FAILED.log`, `logs/test-engineer-p11b-sbt-check.log` |
| Final full check | `logs/final-verify-run.log` |

## Tests

- **Final full check:** `bash .claude/hooks/verify-tests-ran.sh run`, started 2026-11-26T00:55:55Z, ended 04:45:20Z. **EXIT=0**, "verify-tests-ran: recorded a successful 'sbt check' run". Per-suite totals in log order: 375, 64, 401, 137 (entity-resolution, was 128), 81 (storage, was 73), 65, 226 (rag, was 217), 493 (tests, was 476; 7 ignored, 4 pending), 58 (spark, was 57), 111 (services). Module names are inferred from the per-owner deltas; the three unchanged suites (375, 64, 401) and 65 are not attributed here. **2011 succeeded, 0 failed.** The Stop-hook `check` mode returned 0 afterwards on the current content.
- **Anomaly:** that run took 13 728 s (3 h 49 min). The agents' runs of the same command took 880-941 s. The log contains Spark `NettyRpcEnv` heartbeat timeouts. The cause is not established (UNBACKED guess: host sleep or contention).
- **New tests:** ER 3 new specs; Spark 1; storage 8; rag 9; tests/** 17 (7 stale-run, 10 p11b, of which 4 are regression guards that pass on both trees and 6 fail at `959f7d6`).
- **No assertion was weakened**, per each owner. The reviewer checked ClusterSpec:74 (reversed on purpose, because it locked in the ER-2 contradiction) and found one tautological ER-3 test (N12).

## Repairs: what was done, per finding, with the re-read verdict

| Finding | Repair (summary) | Fail-before evidence | Re-read verdict |
|---|---|---|---|
| ER-1 transitive over-merge | Pairwise cannot-link for every undecided pair inside an accepted component (`transitive_name_incompatible`, `transitive_same_work_different_position`, `transitive_dblp_homonym_differs`); the component is split | ClusterRepairSpec (quoted); p11b baseline: "John and Jane merged" | **PARTIAL.** Still possible through a pair that already has an Unresolved `aligned_slot_name_mismatch` draft (N2), and for work clusters (N3) |
| ER-2 split component | Tiered split (exact-ID and deterministic edges first); every accepted draft cut by the split is demoted to conflict with `accepted_not_merged_component_split` + `original_outcome_accepted` | ClusterRepairSpec (quoted); p11b baseline: "exact-ID pair split" | **PARTIAL.** Both contradictions fixed; ORCID still lost silently through the duplicate-ID fallback (N5) |
| ER-3 evaluation | New CLUSTER LEVEL section scored from the output clusters; decision-level section unchanged | p11b baseline: no CLUSTER LEVEL, invented policy accept | **PARTIAL.** The decision-level HEADLINE still contains decisions the pipeline never made (5 of 26 work rows) without marking them (N4) |
| SP-1 split slot | One representative per split slot (source priority dblp, crossref, openalex, then smaller ID); others "shadowed" on that work only: not in teamSize, no pairs; authored edge kept. Counters `canonical.work.unresolvedSlotSplit`, `canonical.slot.openSplit*`, `canonical.authored.unresolvedSlotShadowed`, `pair.unresolvedSlotShadowed.dropped`, `canonical.work.teamSizeAboveMaxSourceTeam`; policy recorded as `graph.unresolvedSlotPolicy`; new rejects reason | `logs/sp1-fail-before.log`: "4 did not equal 3 teamSize" | **PARTIAL.** Window metrics closed. Shadowing can hide a real distinct coauthor (N6, attribution decision). `edges_authored` still lists both, so rag work summaries and the API still show 4 authors (N7) |
| C-F1 stale edges | storage: every template returns a stamp per edge and endpoint (`QueryTemplate.runStamps`). rag: every read goes through `readCurrent`; refused rows give a `stale_graph_data` gap, no fact, count or path; path search with a refusal makes no negative claim | `logs/cf-storage-fail-before.log` (0/5), `logs/cf-rag-fail-before.log` (0/9) | **PARTIAL.** rag closed. **services `GraphService` still returns stale rows and properties unmarked (N1, MAJOR)** |
| C-F2 stale per-window metrics | storage writes `P__loadRunId` next to every vertex-property value, only when the value is non-empty; rag uses `currentProperty`, fail closed, `stale_metric` gap | same logs | **CLOSED** for `vertex_properties`. Base vertex and edge properties have the same null-survival risk (N8) |
| Categories 6, 8, 9 (tests/**) | ER parts of 6 and 9 added in `p11b` through the real pipeline; stale-run adversarial tests added | p11b baseline 4 passed / 6 failed; repaired 10/10 | Category 8 and the Spark halves of 6 and 9 **BLOCKED** (see below) |
| C-F20 (tests part) | AdvNeptune has edge and run identity | n/a | CLOSED |

## New ER evaluation versus the preserved Phase 5 result

Same gold file (sha256 `dab52323…`), same inputs, same split seed 20261121, same DEV-chosen thresholds (accept 0.75, review 0.55). The Phase 5 files are unchanged (checksums OK).

**Count discrepancy:** the phase prompt says "the 217 labeled pairs". The filed record does not contain 217: the gold file has 306 labeled rows (142 same, 37 different, 127 unsure), giving 179 usable rows, split into dev 86 and test 93. The orchestrator treated the instruction as "keep the Phase 5 gold and evaluation unchanged". The human should confirm what 217 referred to.

HEADLINE, held-out TEST part, researcher identity:

| Measure | Phase 5 | Phase 11b | Change |
|---|---|---|---|
| all paths (rows), same → accepted / conflict | 45 / 8 | 40 / 13 | 5 same-labeled pairs became cannot-link conflicts |
| coverage | 0.881 | 0.806 | **worse** |
| decided precision | 1.000 | 1.000 | same |
| decided recall | 0.978 | 0.976 | **worse** |
| strict recall | 0.833 | 0.741 | **worse** |
| strict F1 | 0.909 | 0.851 | **worse** |
| per logical unit: strict recall | 0.824 | 0.745 | **worse** |
| path deterministic_bibliographic: strict recall | 0.933 | 0.867 | **worse** |
| path probabilistic: strict recall | 1.000 | 0.714 | **worse** |
| path exact_id | unchanged | unchanged | |
| CLUSTER LEVEL (new) | n/a | P 1.000, R 0.741, F1 0.851 (rows); 0 labeled pairs without a pipeline decision; 0 decision/cluster disagreements | |

Work resolution: decision-level numbers are identical to Phase 5. New CLUSTER LEVEL: P 1.000, R 0.333 (rows), 5 of 26 labeled pairs have no pipeline decision (N4).

Reading: the repair made the researcher side more conservative. No different-labeled pair was merged before or after (precision 1.000 both times), so the labeled set shows **no measured precision gain** and a measured recall and coverage loss. The over-merges the repair prevents (ER-1) are not represented in the labeled pairs. Thresholds and policy were not tuned against the labels.

LocalEr on the Phase 4 local sample (not gold): researcher clusters 682 → 671, multi-member clusters 635 → 641, `rid:orcid:` clusters 533 → 535, accepted probabilistic 179 → 157, `accepted_not_merged_component_split` 0 → 47, `transitive_name_incompatible` 0 → 0.

## Open findings after the time-box

One repair round was used. The time-box allowed a second round. It was not started: the prompt's sequence (repairs, full check, re-read, gate) puts the re-read last, and a second round would need another full check and re-read. The human decides whether to run it.

| ID | Severity | Summary | Owner |
|---|---|---|---|
| N1 | **MAJOR** | services `GraphService` (`GraphService.scala:157-202, 241-266, 427-536`) returns stale edges and per-window metrics from earlier runs unmarked over the public HTTP API | service-engineer |
| N2 | MINOR | ER-1 residual: transitive merge through an Unresolved aligned-slot draft (three-source DOI group) | entity-resolution-engineer |
| N3 | MINOR | Work clusters have no pairwise cannot-link for undecided pairs | entity-resolution-engineer |
| N4 | MINOR | ER-3 residual: decision-level HEADLINE scores invented policy decisions without marking them | entity-resolution-engineer, after a human decision |
| N5 | MINOR | ER-2 residual: silent ORCID drop through the duplicate-ID fallback | entity-resolution-engineer (counter); domain-engineer if a core field is wanted |
| N6 | MINOR | SP-1 shadowing can remove a real distinct coauthor (unequal author counts; two different ORCIDs) | human decision, then spark-engineer and entity-resolution-engineer |
| N7 | MINOR | Shadowed authorship is invisible in `edges_authored`; rag work summaries and the API still show the inflated author list | spark-engineer, then rag-engineer and service-engineer |
| N8 | MINOR | Base vertex and edge properties can survive a null across runs | storage-engineer and rag-engineer |
| N9 | MINOR | Stale rows use up the template LIMIT, so answers degrade to "incomplete" as runs accumulate | storage-engineer |
| N10 | MINOR | Counts with refused rows are still emitted; the "NOT complete" note is dropped by the rendered answer | human decision, then rag-engineer |
| N11 | NIT | Synthetic transitive conflicts recorded with path `exact_id` | entity-resolution-engineer |
| N12 | NIT | One ER-3 test is tautological (ClusterEvalSpec:84-92) | entity-resolution-engineer |
| N13 | NIT | Pairwise check is O(n²) per component | entity-resolution-engineer |
| N14 | NIT | A path bundle can carry both `path_search_incomplete` and `path_exists=false` | rag-engineer |
| T-1 | MINOR (carried) | ClusterSpec real-data test still guarded by `assume`; it ran in the final check | entity-resolution-engineer |
| T-2 | MINOR (carried) | No Spark empty-window or edgeless-graph test | spark-engineer |

## Blocked

- **Spark from tests/** (category 8 and the Spark halves of 6 and 9):** BLOCKED-ON build-engineer, needs a human decision. `spark-sql` is `Provided` (`project/Dependencies.scala`), and Provided jars do not travel across `dependsOn`. Evidence: `logs/test-engineer-p11b-spark-probe.log` ("value spark is not a member of org.apache"). Proposed second build change, **not made**: add `Dependencies.sparkSql` (and the Java 17 `--add-opens` options) to the `tests` settings, as was done for `hadoopClientApi`. Until then, Spark coverage is module-level only (GraphAlgosSpec, PipelineSpec including the SP-1 test).
- **Harness, stop-hook marker:** commands longer than 180 s are moved to the background, so the PostToolUse `record` step never sees a successful `sbt check`. Every subagent ended with a stale marker although its check passed. Owner: factory-engineer, with the human. Only the final `verify-tests-ran.sh run` recorded the marker.
- **Live verification:** the Neptune openCypher loader's empty-field semantics (C-F2, N8) remain UNVERIFIED. The storage design holds under both readings and is tested under both with fakes.

## Human decisions needed (none made)

1. Accept the ER trade-off shown above (measured recall and coverage loss on the labeled set, no measured precision change), or ask for a different split rule (`SplitTiers` is a one-line change per entity-resolution-engineer).
2. ER-3: remove, mark, or keep the decision-level fallback that scores pairs the pipeline never decided (N4).
3. SP-1: is the source-priority representative an acceptable attribution rule, and should conflict outcomes at an aligned slot be treated like unresolved ones (N6)?
4. rag: suppress counts entirely when rows were refused, or keep them with a note (N10)?
5. The second build change for Spark on the tests/** classpath.
6. Run a second repair round (N1 first), or record everything above as open.
7. Physically removing stale Neptune elements is a data-destruction decision; nothing deletes them today.
8. What "217 labeled pairs" referred to.
9. The service-engineer test-fake routing, which the prompt did not name.

## Spec gate versus this phase

| Gate item | Status |
|---|---|
| ER-1, ER-2, ER-3, SP-1, C-F1, C-F2 repaired | **Partly.** C-F2 closed for its scope; the other five PARTIAL per the re-read |
| No critical or major verified finding remains | **NOT MET.** N1 MAJOR (new); R-1, RR2-F1, RR2-F2 (Phase 11, out of scope) |
| Every behaviour change has a test that fails without it | **Met for the repairs** (fail-before evidence above; the ER evidence is quoted, not logged) |
| Blocked adversarial categories 6, 8, 9 covered | **Partly.** ER parts covered; Spark parts BLOCKED |
| Earlier ER evaluation preserved and the new one reported alongside, worse metrics included | Met |
| No frozen ID formula or core contract changed | Met (`git diff 959f7d6 -- modules/core` empty; the reviewer found the ID constructors unchanged) |
| `sbt check` through `verify-tests-ran.sh run` | Met (EXIT=0, marker recorded) |
| code-reviewer re-read | Done: CHANGES-REQUIRED |

## Effect on the Phase 11 conditions (for the human to restate or change)

- Condition 2 (no live ER or graph build for reported results until ER-1..3 and SP-1 are repaired and tested): the repairs and tests exist, but each is PARTIAL per the re-read.
- Condition 3 (C-F1 and C-F2 fixed before a second graph run is loaded into the same Neptune cluster): rag and storage are fixed. The HTTP graph routes are not (N1). Graphs loaded before this change carry no property stamps, so every per-window metric reads as `stale_metric` until a reload.

## Gate checklist

Completed items were ticked by the orchestrator at the human's request on 2026-11-26. A box is ticked only where filed evidence supports it, and each tick names its basis. Boxes that need a human decision or the human's own reading are left unticked.

Done:

- [x] Phase prompt filed verbatim. Basis: `prompt.md`
- [x] Every repair owner reported, and each report was transcribed with a SHA-256 header. Basis: `repair-r1-*.md`, `build-engineer-tests-dependsOn.md`, `test-report-test-engineer.md`
- [x] Every repair has a test that failed before the fix and passes after it. Basis: `logs/sp1-*.log`, `logs/cf-storage-*.log`, `logs/cf-rag-*.log`, `logs/test-engineer-p11b-baseline-959f7d6.log` (6 failed at `959f7d6`) and `logs/test-engineer-p11b-repaired-tree.log` (10/10). The ER module-level fail-before is quoted in its report only, not logged
- [x] The build.sbt change is limited to the approved `tests.dependsOn` lines plus the re-wrapped comment above them. Basis: `logs/build-sbt.diff`; the re-read confirmed it
- [x] No frozen ID formula or `modules/core` contract changed. Basis: `git diff 959f7d6 -- modules/core` is empty (checked 2026-11-26); the re-read found the ID constructors unchanged
- [x] The Phase 5 gold file and evaluation were preserved, and the new evaluation was filed next to them, worse metrics included. Basis: `logs/preserved-eval-sha256-before.txt` re-checked OK on 2026-11-26; `evaluation-raw-11b.txt` and `evaluation-by-stratum-raw-11b.txt`
- [x] The final full `sbt check` ran through `bash .claude/hooks/verify-tests-ran.sh run` and passed, and the marker was recorded. Basis: `logs/final-verify-run.log` (EXIT=0, 2011 succeeded, 0 failed); the Stop-hook `check` mode returned 0 on 2026-11-26. The 3 h 49 min run time is recorded under Tests as an unexplained anomaly
- [x] The code-reviewer re-read was completed. Basis: `review-report-reread.md` (CHANGES-REQUIRED)
- [x] Every writer stayed within its own paths. Basis: the ownership audit in `review-report-reread.md` section 6
- [x] No live AWS service, terraform or model call was used, so every result is fake-backed. Basis: each owner's PROVENANCE section; no aws or terraform command appears in this phase's logs

Checked by the orchestrator at the human's delegation on 2026-11-26 ("check it for me and then report back to me, that'll be me reviewing your report"). Each tick records the orchestrator's check or recommendation; the human's review of `orchestrator-review-of-open-items.md` and the signature below confirm or overturn it.

- [x] Repair reports, logs and the re-read read and cross-checked. Basis: orchestrator read every report and verified it against the logs and code (`orchestrator-review-of-open-items.md` section 1: no assertion weakened, no new skips, all fail-before and pass-after counts match, reviewer claims N1, N2, N4 and N5 confirmed in code). This is not a statement that the human read the underlying files
- [x] The new ER evaluation and its worse researcher metrics: recommended ACCEPT (decision 1). Basis: precision 1.000 unchanged; the loss is 5 same-labeled pairs that became cannot-link conflicts, reported in full; keep `SplitTiers` until N2 is fixed
- [x] Per-finding verdicts and open findings N1 to N14: recommended record as open, no second round now (decision 6). Basis: N1 is contained by condition 1 and N2 by condition 2; schedule N1, then N2, first in the next ER or graph phase
- [x] Spark on the tests/** classpath: recommended APPROVE in principle as a separate build-engineer change, with the diff shown to the human before it is applied (decision 5). Basis: `build.sbt` `sparkAnalytics` settings show it needs `sparkSql`, the `scala-xml_3` exclusion and 4 `--add-opens` options, not one line
- [x] Harness marker problem routed to factory-engineer: DONE. Basis: `routing-factory-engineer-marker-proposal.md` (proposal only; `git status` shows `.claude/`, CLAUDE.md, docs/agents.md and .mcp.json unchanged). Ratification of Part 1, and the separate Part 2, remain the human's
- [x] service-engineer test-fake routing: recommended ACCEPT (decision 9). Basis: test-only change in `ServiceFakes.scala`, no assertion weakened, no main code changed, written by the owner
- [x] Decisions 2, 3, 4, 7 and 8 handled. Basis, recommended: decision 2 MARK the policy-fallback rows; decision 3 ACCEPT as an interim rule; decision 4 SUPPRESS counts when rows were refused; decision 7 no deletion, reload under stamps. Decision 8 (what "217" referred to) cannot be answered from the record and is deferred to the human under condition 9

## Signature

Name: Kalvin Pham
Date: 11/26/26
Decision: ACCEPT WITH CONDITIONS
Conditions:
1. **N1 before any live graph API:** the `/v1/graph/**` routes are not exposed in any live deployment until `GraphService` applies the run-stamp checks (`GraphRunStamps.foreignStamps` and `currentProperty`), has a feature test with a foreign-stamp edge and a stale metric, and is re-reviewed. Owner: service-engineer.
2. **Replaces Phase 11 condition 2:** no live ER or graph build is used for reported results until N2 (transitive merge through an Unresolved aligned-slot draft) is fixed with a test, and decision 3 (the SP-1 representative rule, N6) is made. Owners: entity-resolution-engineer and spark-engineer.
3. **ER result reporting:** any reported ER accuracy cites both `docs/agent-runs/phase-05/evaluation-raw.txt` and `evaluation-raw-11b.txt`, and uses the CLUSTER LEVEL section as the description of the shipped clusters. Until decision 2 (N4) is made, the decision-level headline is labeled as including direct policy calls for pairs the pipeline never decided.
4. **Replaces Phase 11 condition 3:** before a second graph run is loaded into the same Neptune cluster:
   - the graph is reloaded under the stamped planner (graphs loaded earlier read every per-window metric as `stale_metric`);
   - N8 and N9 are fixed or accepted as residual risks.

   No stale element is deleted without a separate human data-destruction decision.
5. **Spark coverage:** category 8 and the Spark halves of categories 6 and 9 stay open. Decision 5 (spark-sql on the tests/** classpath) is made before any phase reports graph metrics from a live run.
6. **Harness:** the backgrounded-`sbt check` marker problem is routed to factory-engineer as a constitutional change for human ratification. Until then, each phase ends with one `verify-tests-ran.sh run`.
7. **Commit:** the Phase 11b logs are force-added at commit (`git add -f`), as in Phase 11 (P11D-1).
8. Phase 11 conditions 1, 4, 5, 6 and 7 stay in force unchanged. All Phase 11b results stay labeled fake-backed and UNVERIFIED against the real services, including the Neptune empty-field semantics.
9. Open findings N2 to N14, T-1 and T-2 are carried as open with the owners in the table above. Decision 8 (what "217 labeled pairs" referred to) is answered before the next ER evaluation.
