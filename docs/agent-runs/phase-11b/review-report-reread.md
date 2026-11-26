# Phase 11b code-reviewer re-read (CHANGES-REQUIRED)

code-reviewer, delivered 2026-11-26T04:53:01.971Z (UTC). Transcribed: extracted mechanically from the agent's SubagentHandback call in the Phase 11b session transcript, and reproduced exactly between the rules below. Not byte-verified against an agent-written original; the agent wrote no file. SHA-256 of the body (UTF-8, between the rules, excluding the newline after each rule): `3ff906fdb2035f80813199a5cd853d85950a532acdf32d794efc5656ed72c928`.

---
1. STATUS: COMPLETE

2. REQUEST: Adversarial read-only re-review of the Phase 11b repair. The baseline is HEAD 959f7d6 and the repair is the uncommitted working tree: ER, Spark, storage, rag, services test fakes, the build.sbt tests.dependsOn block, and tests/ragadv plus tests/p11b. It covers original findings ER-1, ER-2, ER-3, SP-1, C-F1 and C-F2, with T-1, T-2 and F20 as side checks.

3. VERDICT: CHANGES-REQUIRED. This is a recommendation; the human decides. Most repairs are real, and the code has fail-before evidence, but three gaps remain. GraphService is an unguarded path to stale graph data. ER-1 still over-merges through unresolved drafts. The ER-3 headline still scores decisions the pipeline never made.

## Per-finding verdicts

**ER-1: PARTIAL**
- **Fixed for the reported input.**
  - `mentionClusters` (Resolve.scala:165-200) now runs a pairwise cannot-link for every component pair that has no draft (lines 177-184, via `mentionCannotLink` at 152-158).
  - `form` re-checks every part produced by a split tier (lines 87-103: `resolve` recomputes `violations(c)` on each part). So no final cluster contains a rejected or conflict pair, an ORCID clash, or a name-incompatible pair that has no decision.
  - ClusterRepairSpec and P11bErClusterSpec prove this with the real policy and real `Resolver.run`.
- **Still possible case 1: pairs that already have an Unresolved draft.**
  - These are skipped (Resolve.scala:167 `decided = drafts.map(_.key).toSet` and 182 `if !decided(k)`), and an Unresolved draft is not a cannot-link (lines 78-83).
  - The only Unresolved outcome between name-incompatible mentions is `aligned_slot_name_mismatch` (Policy.scala:241-248). The probabilistic path rejects name-incompatible pairs (Policy.scala:249-255).
  - Failing input: one DOI group with three sources.
    - dblp W1 slot 0 "J. Smith" (a), crossref W1' slot 0 "John Smith" (b), openalex W1'' slot 0 "Jane Smith" (c).
    - a–b and a–c are accepted, deterministic_bibliographic, `aligned_position_name_compatible`. b–c is Unresolved, `aligned_slot_name_mismatch`.
    - The component {a, b, c} has no cannot-link draft, and the pairwise check skips b–c. The output is one cluster holding John and Jane.
  - That contradicts the repair claim that no output cluster holds name-incompatible members. Spark will count it in `decision.open.unresolvedInsideOneCluster` (Canonical.scala:255-258), so it is visible but not prevented.
  - DeterministicBibliographic edges kept in the first tier are not the problem on their own: every tier-1 part is re-checked. They are the edges that carry this case.
- **Still possible case 2: work clusters.**
  - `workClusters.violations` (Resolve.scala:208-215) checks only DOI clashes. It has no pairwise check for undecided work pairs.
  - Failing input: W1–W2 accepted and W2–W3 accepted (probabilistic or `title_year_first_author_equal`), and W1–W3 never generated because their shared title tokens are all over the 40-work posting cap. W1 and W3 differ in year beyond `maxDoiGroupYearDelta` or in first author, and none has a DOI. They merge with no check.

**ER-2: PARTIAL**
- **Both contradictions are fixed.**
  - The exact-ID pair stays merged: tier 1 keeps ExactId and DeterministicBibliographic edges (Resolve.scala:46-49), and the ORCID id is kept.
  - No accepted decision is left unmerged: `notMerged` (Resolve.scala:132-140) demotes every accepted draft whose endpoints end in different clusters. Accepted drafts that are already violation keys are demoted through `updated` (lines 117-131).
  - The final tiers never keep an edge that contradicts a known cannot-link, because each part is re-checked. The exception is the Unresolved-draft gap under ER-1.
- **The ORCID can still be lost silently.**
  - The duplicate-ID fallback (Resolve.scala:141-145) gives every output cluster that computes the same `rid:orcid:X` a `rid:sc` ID. Nothing is recorded, and Spark derives `orcid` only from the ID prefix (Canonical.scala:287-290).
  - Failing input: m1 "John Smith" with ORCID X on W1, and m3 "Jon Smith" with ORCID X on W2. `givenCompatible([john],[jon])` is false, so the pair becomes a Conflict with `orcid_equal_name_mismatch` (Policy.scala:164-171). That gives two singletons, both get rid:sc, and X disappears from every researcher node.
  - The ER engineer disclosed this risk. A counter in the ER summary or provenance needs no core change.

**ER-3: PARTIAL**
- **The cluster level is real.**
  - `EvalRunner.evalRows` (Runners.scala:252-284) indexes `out.mentionClusters` and `out.workClusters`, the actual pipeline output, and `ClusterPrediction.sameCluster` is cluster equality.
  - `ClusterLevel.report` (Evaluation.scala:194-223) scores it, and the headline prints it (Runners.scala:289-295).
  - The fail-before (P11bEvalRunnerSpec through the real `EvalRunner.main`) is credible.
- **The decision-level fallback is still presented as a pipeline decision.**
  - Runners.scala:268-273 still calls `ResearcherPolicy.decide` or `WorkPolicy.decide` for pairs that have no draft. The rows go into the unchanged `Metrics.report` under "HEADLINE (held-out TEST part only)".
  - That section does not mark them. Only a sentence in the cluster section discloses them.
  - Measured evidence: docs/agent-runs/phase-11b/evaluation-raw-11b.txt:105 shows "work resolution ... labeled pairs with no pipeline decision: 5" of 26 rows. The decision-level work headline therefore contains 5 invented decisions (19%).
  - The baseline P11b log shows the same thing for researchers ("different -> accepted 1": an invented policy accept).
  - The agent deferred this to the human. It should at least be labeled or excluded in the decision section.

**SP-1: PARTIAL**
- **Window metrics: closed.**
  - Shadowing is in Canonical.scala:337-407. Pairs are dropped in CoauthorGraph.scala:131-137 and team size is reduced in CoauthorGraph.scala:158-162.
  - Determinism: the representative is `min_by(researcherId, struct(prio(source), researcherId))` (Canonical.scala:388), a total order, so it is deterministic.
  - Counters: they go into RunReport.counters in `_RUN.json`, and the policy string is the provenance parameter `graph.unresolvedSlotPolicy` (Pipeline.scala:539). Both are asserted in PipelineSpec.scala:523-529. The counters are in the run record, not in `Provenance.parameters`, which is acceptable.
- **Shadowing can hide a real, distinct coauthor.**
  - Input A: the sources list different author counts. crossref has [Hans, Ann, Bo] and dblp has [Hans, Bo]. Slot 1 pairs crossref Ann with dblp Bo, which gives `aligned_slot_name_mismatch`, so the slot is split. Bo (dblp) represents the slot and Ann's researcher is shadowed, because she has no other slot on the work. Ann loses her pairs and her team membership on that work.
  - Input B: one slot has `orcid_differs_strong_evidence` (two different ORCID iDs, Policy.scala:172-183). One authoritative identity is shadowed.
  - Both cases are counted and listed in rejects, so they are not silent. It is an attribution policy question for the human.
- **Downstream consumers still see the inflation.**
  - `edges_authored` still lists both identities and has no shadow flag (Pipeline.scala:572).
  - rag `Render.workSummary` (modules/rag/src/main/scala/Render.scala:695-711) lists authors from `edges_authored`, so the work summary loaded into S3 Vectors shows 4 authors.
  - services GraphService `AuthorsOfWork` neighbours (GraphService.scala:446-447, 518-536) also return both.
  - The shadowed researcher keeps an AUTHORED edge but has no `p_r` for that work.

**C-F1: PARTIAL**
- **rag: closed.**
  - Every rag graph read goes through `BoundedGraph.readCurrent` (GraphAccess.scala:81-100). I grepped: no direct `.read(` outside BoundedGraph. That covers `researcher`, `coauthors`, `work`, path search, `atInstitution` and Resolver `vertex`/`context` (Agents.scala:42, 62, 82, 635; Resolver.scala:68, 111, 118).
  - Truncation is computed on the unfiltered rows (GraphAccess.scala:127), so stale rows filling the LIMIT still mark the read as truncated.
  - A path search that sees a refused row is incomplete and makes no negative claim (Agents.scala:235-236, 332-336).
  - I found no rag path that turns a foreign-stamp row into a VERIFIED fact or a negative claim.
- **services GraphService: open.**
  - modules/services/src/main/scala/GraphService.scala:157-202 and 241-266 return raw node properties, including stale per-window metric values. Lines 427-455 and 461-536 decode neighbour rows and drop the stamp columns, so a client cannot tell stale rows apart. See N1.

**C-F2: CLOSED for vertex_properties, the finding's scope.**
- The planner writes `P__loadRunId` only when P is non-empty: Neptune.scala:288-290 `List(v, if v.isEmpty then "" else run)`. No stamp is written for a null value.
- `GraphRunStamps.currentProperty` (GraphRead.scala:160-172) fails closed, and rag uses it (GraphAccess.scala:253-264; Agents.scala:138-144).
- Storage tests cover both empty-field readings.
- Residual (N8): base vertex and edge properties have the same null-survival risk.

**Side checks**
- T-1: still open in form. ClusterSpec.scala:251-255 still cancels through `assume`; it now prints a SKIPPED banner. Its invariant (lines 278-284) does not catch the Unresolved-inside-cluster case above. The final log has "canceled 0" in every suite, so it probably ran (UNVERIFIED by test name).
- T-2: the ER chain is now tested. Spark empty-window and edgeless-graph tests are still absent. Cross-module Spark tests are BLOCKED-ON the spark-sql classpath change (test-engineer item 8).
- F20: closed for tests/**. AdvNeptune now has edge and run identity.

**Frozen IDs, core and boundaries**
- `git status` (final-check-tree-status.txt) lists no `modules/core` path.
- Resolve.scala still calls the same `ResearcherId.fromOrcid` and `fromCluster` (lines 186-192) and `WorkId.fromDoi` and `fromContent` (lines 216-227). The Spark edge IDs still use `EdgeIdUdf` (CoauthorGraph.scala:170).
- Membership changes alter `rid:sc` anchors, but the ID formulas are unchanged.
- No new forbidden imports. rag→storage (`GraphRunStamps`) and tests→entityResolution/sparkAnalytics are allowed.
- The build.sbt diff (logs/build-sbt.diff) is exactly the two `dependsOn` lines plus the re-wrapped comment.

**Test evidence**
- The fail-before and pass-after logs are consistent with the claims:
  - cf-storage: 0/5 before, 81/81 after.
  - cf-rag: 0/9 before, 226/226 after.
  - sp1: 1 failed before, 39/39 after.
  - p11b: 6 failed and 4 guards passed on the baseline, 10/10 on the repaired tree.
  - final-verify-run.log ends with "markTestRun: formatting, compilation and all tests passed." and tests 493, 0 failed.
- The p11b baseline worktree carried the build.sbt change, which it needs to compile, and the 3 p11b files.

## 4. FINDINGS (new, by severity)

- **N1 MAJOR: GraphService is an unguarded path to stale data.**
  - Where: modules/services/src/main/scala/GraphService.scala:241-266 (node) and 427-536 (neighbours).
  - Evidence: `read` (lines 157-202) passes rows straight from `ReadOnlyGraphReader`. `decode` drops `edgeLoadRunId` and the vertex stamps.
  - Failing input: R1 left edge cae:H1 (rid:A–rid:B, 2018-2019) in Neptune, and the current run is R2. `GET /v1/graph/nodes/rid:A/neighbors?window=2018-2019` returns B with `jointPublicationCount`, unmarked. `GET /v1/graph/nodes/rid:X` returns R1's `c_r__w2018_2019` beside its R1 `__loadRunId`, with no current-run judgement.
  - Why it matters: this is the public HTTP API, with the same root cause as F1.
  - Owner: service-engineer. Use `GraphRunStamps.foreignStamps` and `currentProperty`, which services may use since it can depend on storage. Add a feature test with a foreign-stamp edge.
- **N2 MINOR (ER-1 residual): transitive merge through Unresolved aligned-slot drafts.**
  - Where: Resolve.scala:167, 182. Input as under ER-1.
  - Owner: entity-resolution-engineer. Option: treat Unresolved pairs as subject to `mentionCannotLink` too, and add a ClusterRepairSpec case.
- **N3 MINOR: work clusters have no pairwise cannot-link for undecided pairs.**
  - Where: Resolve.scala:208-215. Input as under ER-1.
  - Owner: entity-resolution-engineer.
- **N4 MINOR (ER-3 residual): the decision-level HEADLINE still includes invented decisions.**
  - Where: Runners.scala:268-273. Evidence: evaluation-raw-11b.txt:105 (5 of 26 work rows).
  - Owner: entity-resolution-engineer. Mark or exclude these rows; the human decides.
- **N5 MINOR (ER-2 residual): silent ORCID drop through the duplicate-ID fallback.**
  - Where: Resolve.scala:141-145. Input as under ER-2.
  - Owner: entity-resolution-engineer. Add a counter or a reason in the ER summary. A ResolvedCluster field would be domain-engineer's.
- **N6 MINOR (human decision): slot shadowing can remove a real, distinct coauthor from the window graph.**
  - Where: Canonical.scala:354-403. Inputs A and B under SP-1.
  - Owner: spark-engineer for the mechanism, entity-resolution-engineer for the slot policy, the human for the attribution choice.
- **N7 MINOR: shadowed authorship is invisible to export consumers.**
  - Where: `edges_authored` has no flag (Pipeline.scala:572). Consumers: Render.scala:695-711 and GraphService.scala:446-447.
  - Failing input: the SP-1 Müller/Mueller work. The work summary and the API both list 4 authors.
  - Owners: spark-engineer (an export flag or a shadow table, which touches the storage manifest), then rag-engineer and service-engineer.
- **N8 MINOR: base vertex and edge properties can survive null across runs.**
  - Where: Neptune.scala:208-211 (vertex rows: `Cell.Null` becomes "" with `loadRunId` = R2) and Agents.scala:82-111. `work()` checks only the vertex `loadRunId`, then emits `title` and `year` facts.
  - Failing input: R1 W title "A". R2 W has a null title or year. If the loader keeps a property on an empty field (UNVERIFIED), `title="A"` is a fact under R2.
  - Owners: storage-engineer and rag-engineer. Storage already disclosed this.
- **N9 MINOR (availability and cost): stale rows use up the row LIMIT.**
  - Where: GraphRead.scala:53, 67, 87, 97, 116 (`ORDER BY ... LIMIT $limit` with no run predicate).
  - Effect: as stale elements accumulate, current-run reads hit the limit, are marked truncated, and answers degrade permanently to incomplete.
  - Owner: storage-engineer. Option: a `$runId` parameter with `WHERE e.loadRunId = $runId ...` so the limit applies to current rows, while still re-checking on read.
- **N10 MINOR: counts with refused rows are still emitted.**
  - Where: Agents.scala:601-612 (`coauthors_listed`) and 680-689 (`coauthors_at_institution`). They say "NOT complete" or "may be low" only in the note, which the rendered answer drops (prior F17, Verification.scala:309).
  - Owner: rag-engineer. The human decides whether to suppress them; rag already raised this.
- **N11 NIT: synthetic transitive conflicts are recorded with path `exact_id`.**
  - Where: Resolve.scala:121-130. This applies to `transitive_name_incompatible`, `transitive_same_work_different_position` and `transitive_dblp_homonym_differs`.
  - Why it matters: it is misleading provenance and pollutes the "conflict / exact_id" statistics.
  - Owner: entity-resolution-engineer.
- **N12 NIT: one ER-3 test is tautological.**
  - Where: ClusterEvalSpec.scala:84-92 derives `same` from the same `out` it checks, so it passes for any clustering. It checks the wiring only.
  - Owner: entity-resolution-engineer.
- **N13 NIT (cost): the pairwise check is O(n²) per component.**
  - Where: Resolve.scala:177-184, recomputed for every tier part at line 92. It runs on every component, conflicted or not.
  - Owner: entity-resolution-engineer.
- **N14 NIT: a path bundle can carry both `path_search_incomplete` and `path_exists=false`.**
  - The `false` comes from the component IDs and is valid, but the two read as a contradiction (test-engineer item 7).
  - Owner: rag-engineer.

## 5. UNVERIFIED
- That none of the frozen ID formulas or core contracts changed: I have no diff. Commands:
  - `git diff 959f7d6 -- modules/core`
  - `git diff 959f7d6 -- modules/entity-resolution/src/main/scala/Resolve.scala modules/spark/src/main/scala/CoauthorGraph.scala`
- That the Stop-hook marker matches the final content: `bash .claude/hooks/verify-tests-ran.sh check`
- That the ClusterSpec real-data test ran rather than cancelled in the final run: `sbt "entityResolution/testOnly scholarchain.er.cluster.ClusterSpec -- -z \"real Phase 4\""`
- The N2 input reproduced: add a three-source group fixture to ClusterRepairSpec, then `sbt "entityResolution/testOnly scholarchain.er.cluster.ClusterRepairSpec"`
- How the Neptune openCypher loader treats an empty field (N8, C-F2): needs a live dev endpoint, human approval, and deploy-engineer.
- That `Provenance.parameters.values` is a Map, so PipelineSpec.scala:529 checks for the key. This is inferred from ClusterSpec.scala:294-295.
- I read Resolve, Runners and Evaluation in full or in the relevant ranges. Of Canonical and CoauthorGraph I read only the changed regions. I did not read Metrics.scala, Runtime.scala, StaleRunSpec, CollabFixture, CollabAdv, AdversarialCollabStaleRunSpec, P11bErClusterSpec, ServiceFakes or the storage specs in full.

## 6. OWNERSHIP AUDIT
The writers come from each agent's account and `git status` (final-check-tree-status.txt matches the snapshot).
- modules/entity-resolution/** (3 main files and 5 test files): writer entity-resolution-engineer, owner entity-resolution-engineer. OK.
- modules/spark/** (4 main files and PipelineSpec): writer spark-engineer, owner spark-engineer. OK.
- modules/storage/** (GraphRead, Neptune and 2 new specs): writer storage-engineer, owner storage-engineer. OK.
- modules/rag/** (4 main files and 4 test files): writer rag-engineer, owner rag-engineer. OK.
- modules/services/src/test/scala/ServiceFakes.scala: writer service-engineer, owner service-engineer. OK.
- build.sbt (the tests.dependsOn block only): writer build-engineer, owner build-engineer. OK.
- tests/src/test/scala/ragadv/{CollabAdv, AdversarialCollabStaleRunSpec} and tests/src/test/scala/p11b/**: writer test-engineer, owner test-engineer. OK. The temporary SparkProbe.scala was created and deleted inside tests/**.
- docs/agent-runs/phase-11b/**: written by the orchestrator (transcriptions and filed logs). The ratified section 2 excludes docs/agent-runs/** from documentation-engineer, and the section 3 binding is still unratified. This is the known matrix gap and the established filing pattern, not a new mismatch.
- No writer outside its paths was found. No agent writing modules/core, .claude/** or CLAUDE.md was found.

## 7. ROUTED OUT / BLOCKED-ON
- N1 goes to service-engineer, plus a GraphService feature test.
- N2, N3, N4, N5, N11, N12 and N13 go to entity-resolution-engineer. Removing or labeling the ER-3 fallback needs the human's decision.
- N6 needs a human decision, then spark-engineer and entity-resolution-engineer.
- N7 goes to spark-engineer first, then rag-engineer and service-engineer.
- N8: storage-engineer and rag-engineer.
- N9: storage-engineer.
- N10 needs a human decision, then rag-engineer.
- N14: rag-engineer.
- Physically deleting stale Neptune elements is a data-destruction escalation for the human.
- The Spark classpath for tests/** (spark-sql and add-opens) is BLOCKED-ON build-engineer and needs human approval.
- Not blocked.
---
