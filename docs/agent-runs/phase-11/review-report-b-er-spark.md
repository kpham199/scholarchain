# Phase 11 code-reviewer part B: entity-resolution, spark (REQUEST_CHANGES)

code-reviewer (part B), delivered 2026-11-24T10:21:43.928Z (UTC). Transcribed: extracted mechanically from the agent's SubagentHandback call in the Phase 11 session transcript, and reproduced exactly between the rules below. Not byte-verified against an agent-written original; the agent wrote no file. SHA-256 of the body (UTF-8, between the rules, excluding the newline after each rule): `e81bf92a9013c7600ab014a80dd2267f7b248619135587db289fdc6233554f4f`.

---
STATUS: COMPLETE

REQUEST: Phase 11 adversarial read-only review, part B. Scope: modules/entity-resolution/**, modules/spark/** (main and tests), and the baseline tests/ specs CommonNameBlockSpec, GiantTeamSpec, CrossCuttingSpec and Fixtures. I ignored tests/src/test/scala/p11adv/**.

VERDICT: CHANGES-REQUIRED. This is a recommendation; the human decides.

FINDINGS

ER-1 MAJOR: researcher clusters can merge two different people through a chain of accepted pairs
- Where: modules/entity-resolution/src/main/scala/Resolve.scala:56-73. `val accepted = drafts.filter(_.outcome == ResolutionOutcome.Accepted)...; val comps = components(nodes, accepted)`. The code only looks for a conflict among pairs that already have a decision (`cannot = drafts.filter(Rejected || Conflict)`). No check runs between cluster members that never became a candidate pair.
- Failing input (unit level), traced through `Clusters.mentionClusters`. Four mentions:
  - A#0 "J. Smith" (dblp) and A'#0 "John Smith" (crossref) in one DOI group.
  - B#0 "J. Smith" (dblp) and B'#0 "Jane Smith" (crossref) in another DOI group.
  - Decisions: A#0–A'#0 accepted (aligned_position_name_compatible: Norm.givenCompatible([j],[john]) is true). B#0–B'#0 accepted the same way.
  - A#0–B#0 accepted on score. Identical names give nameSimilarity 1.0. With 3 or more shared coauthors, coauthor Jaccard 1, same venue, same year and same affiliation, the score is 0.85 + 0.05·titleJaccard, which meets the 0.85 threshold.
  - There is no decision for A'#0–B'#0.
- Expected: John Smith and Jane Smith are never in one cluster (nameCompatible gives false for them). Actual: one cluster {A#0, A'#0, B#0, B'#0}, with no conflict decision recorded.
- When this happens in the real pipeline: whenever John–Jane is not a Phase 4 candidate. Hadoop skips oversize blocks completely (BlockingJobs.scala:87-101; CommonNameBlockSpec shows a 40-mention "n1:chen|l" block producing zero candidates) and drops keys beyond maxKeysPerMention (Matching.scala:73). That is the common-name case.
- Impact: silent over-merge. It corrupts researcher nodes, C_r and paths downstream.
- Owner: entity-resolution-engineer.
- Suggested test: a ClusterSpec case with exactly the drafts above, asserting John and Jane end up in different clusters, or in a conflicted component with a reason code. Suggested fix: before merging a component, check pairwise nameCompatible (or at least that full given names do not clash) across all members.

ER-2 MAJOR: a split component leaves "accepted" decisions that contradict the clusters, and ORCID identities are dropped
- Where: Resolve.scala:69-73 and 102-109. ClusterSpec.scala:74 locks this in: `assert(ds.count(_.outcome == Accepted) == 2) // evidence kept`.
- Failing input:
  - m1 and m2 share ORCID X and have compatible names, so they are accepted (exact_id, orcid_equal).
  - m2–m3 is accepted on score. m1–m3 is rejected on score.
  - The component is marked conflicted, so every member becomes a singleton.
  - m1 and m2 both get `idOf` = rid:orcid:X. That is a duplicate, so both fall back to rid:sc anchor IDs.
- Expected: the exact-ID pair m1–m2 stays merged, or is at least marked as not merged.
- Actual:
  - A weaker score-based rejection overrides the exact-ID link.
  - The m1–m2 decision is still "accepted", with no marker.
  - The ORCID disappears from the output: Spark derives `orcid` only from the rid:orcid: prefix (Canonical.scala:288).
  - Spark's openPairs reads only unresolved and conflict pairs (Canonical.scala:212), so nobody reports the contradiction.
- Owner: entity-resolution-engineer.
- Suggested test: the case above. Assert that m1–m2 is either in one cluster, or carries a reason such as `accepted_not_merged_component_split`, and that ORCID X still appears in some cluster's identity.

ER-3 MAJOR: evaluation measures pair decisions, not the clusters the pipeline actually outputs
- Where: Runners.scala:251-262. Predictions come from `out.mention ++ out.work` drafts. When a pair has no draft, the code calls `ResearcherPolicy.decide` directly, inventing a decision the pipeline never made. Queue.scala:113 and 144 sample only drafts.
- Failing input:
  - In the ER-1 case, John–Jane is never sampled. If it were labeled, it would be scored "rejected", a true negative, while the clusters merged them.
  - In the ER-2 case, m1–m2 labeled "same" counts as a true positive (sameAccepted), while the output did not merge them.
- Impact: reported precision and recall do not describe the graph Spark consumes. Transitive over-merge cannot be detected. This is unreported uncertainty in a reported result.
- Owner: entity-resolution-engineer.
- Suggested test: on the ER-1 and ER-2 fixtures, a cluster-level prediction (same cluster or not) must differ from the draft-level prediction, and EvalRunner must report the cluster-level one.

SP-1 MAJOR: an unresolved cross-source author slot inflates team size, C_r and edges
- Where: Canonical.scala:312-320 (authored is grouped by canonWorkId and researcherId) and CoauthorGraph.scala:149 (teamSize = count of distinct researchers).
- Failing input:
  - Work W: dblp lists "Hans Müller", "Ann Lee", "Bo Chen"; crossref lists "Hans Mueller", "Ann Lee", "Bo Chen". Both records are in one DOI group and one work cluster.
  - Norm.fold("Müller") = "muller" but fold("Mueller") = "mueller". The slot-0 decision is Unresolved (aligned_slot_name_mismatch), so it is not merged.
  - Canonical W gets 4 authors and teamSize 4 instead of 3.
  - Ann gets edges to both Müller IDs, so c_r is one too high, and the Müller identity is split across two nodes.
- Impact: no counter catches it; `mergedFromSeveralMentions` counts the opposite case. These are exactly the "coauthor edges whose endpoints are unresolved" you asked about.
- Owner: spark-engineer. The slot policy belongs to entity-resolution-engineer.
- Suggested test: a PipelineSpec fixture with the two records above. Assert either teamSize 3, or a counter such as `canonical.work.teamSizeAboveMaxSourceTeam` = 1.

ER-4 MINOR: records and pairs are dropped without being counted
- Policy.scala:80-87: a mention whose work record is missing gets no view and no cluster.
- Policy.scala:77: duplicate work IDs collapse in `.toMap` (last one wins).
- Policy.scala:422: Phase 4 candidates that name an unknown mention are dropped.
- Policy.scala:398 and 432: groups with more than MaxGroupPairs=200 members are skipped.
- Policy.scala:448 and 459: title postings and keys with more than 40 works are skipped.
- Neither Summary nor provenance has counters for any of these; only `inputCandidates` versus `researcherPairs` hints at it.
- Owner: entity-resolution-engineer.
- Suggested test: a fixture with one orphan mention and one group of 201 members. Assert explicit drop counters.

ER-5 MINOR: groups over 200 members are handled inconsistently
- Policy.scala:432 never generates work pairs for such a group, so works that share an exact ID stay unmerged without notice.
- But `sameGroup` (Policy.scala:129 and 212-248) still drives researcher decisions for those works: same-position mentions are accepted ("aligned") and different-position mentions are rejected, across papers that were never merged.
- Owner: entity-resolution-engineer.

ER-6 MINOR (cost): candidate generation for large groups is far more expensive than needed
- Policy.scala:398-409: for every work pair in a group it loops over every m1×m2 mention combination, and calls `Features.view` twice per matched slot, rebuilding the coauthor set at O(n) each time.
- A 200-work group of 100-author papers means 19,900 work pairs × 10,000 combinations, about 2·10^8 iterations, plus about 2·10^6 view rebuilds.
- Fix: index mentions by position, and reuse `data.views` through `MentionRef.of`.
- Owner: entity-resolution-engineer.

ER-7 MINOR (security): adjudication prompt is open to injection
- Adjudication.scala:258-268 puts raw names and titles inside single quotes without escaping. Only newlines are replaced, and stripMarkup is applied.
- Adjudication is disabled (LocalEr refuses to run with it on), but an LLM "accept" would feed the transitive closure from ER-1.
- This needs human escalation before any live adjudicator is enabled.
- Owner: entity-resolution-engineer.

ER-8 NIT (provenance): ER output location is a fixed string
- Run.scala:96 records `s"er-run/$kind"` as outputLocation, whatever `--out` was.
- Owner: entity-resolution-engineer.

SP-2 MINOR (claim the data does not support): researcher summaries overstate coauthor counts
- Summaries.scala:176-179 writes "N distinct coauthor(s)" from c_r (degree).
- Degree leaves out collaborators on works above hadoop.team.maxSize (GiantTeamSpec: T7 and T500 have no pair records).
- The caveat is only in run-details.json limitations, not in the text that RAG cites.
- Owner: spark-engineer.

SP-3 MINOR (security): untrusted names go straight into summary text
- Summaries.scala:148, 170 and 240 put source rawName (displayName) verbatim into summary text, which is loaded into S3 Vectors for RAG. Control characters are not stripped and the text is not delimited.
- Owner: spark-engineer. The consumer side is routed to rag-engineer.

SP-4 MINOR (claim the code does not support): some missing fields are silently filtered
- Inputs.scala:38-39 says missing fields are "caught by the integrity checks, never silently defaulted".
- But Canonical.scala:162 drops mentions with a null position with no violation counter; only the difference between input.mention.rows and input.mention.records shows it.
- A work with a null year is excluded from every window (CoauthorGraph.scala:144-145). It fails the run only if the work has pairs.
- The PERMISSIVE JSON read (Inputs.scala:117) may null out single fields that have the wrong type (UNVERIFIED).
- Owner: spark-engineer.

SP-5 MINOR (cost): checkpointing and k-core rounds scale badly on a cluster
- Main.scala:112-120 offers no flag for checkpointEvery; the default is 1, so every `ck` call writes Parquet.
- Checkpoints are never cleaned up (a stated limitation). On S3 that means unbounded small objects across 1 + (number of years) windows.
- GraphAlgos.scala:150 raises k by 1 per round, with a full degree shuffle even when nothing is removed. A 100-author clique (the default team limit) needs 100 rounds.
- If hadoop.team.maxSize is ever set to 1000 or more (kcoreMaxRounds is 1000), the run fails. Nothing validates this coupling.
- Fix: jump k to the minimum remaining degree.
- Owner: spark-engineer.

SP-6 NIT: unused build dependency
- build.sbt:60 has sparkAnalytics `.dependsOn(core, entityResolution)`, but no Spark source imports scholarchain.er. The boundary table allows it; it only bloats the assembly jar.
- Owner: build-engineer.

SP-7 NIT: diagnostic crash on an empty window
- Describe.scala:43-46 calls getDouble on null aggregates for an empty window, which throws a NullPointerException.
- Owner: spark-engineer.

SP-8 NIT: absolute paths in provenance
- Pipeline.scala:549 records absolute `input.*.path` and `config.file` values. These can expose a local home path in manifests. ER deliberately records relative names instead.
- Owner: spark-engineer.

T-1 MINOR (a test that passes without checking anything)
- ClusterSpec.scala:232-283 runs its real-data checks only when ../hadoop/target/local-run* exists; otherwise `assume` cancels it, and `sbt check` still passes.
- Its key invariant, "conflict pair never merged", only looks at drafts, so ER-1 and ER-2 would pass it.
- Owner: entity-resolution-engineer.

T-2 MINOR (missing tests)
- Spark: no test for an empty window or an edgeless graph (grep for "empty" finds none in the Spark tests).
- ER: no test for the initials-bridge chain (ER-1).
- None of the baseline tests/ specs import scholarchain.er or scholarchain.spark. CommonNameBlockSpec and GiantTeamSpec check Hadoop only, never what ER and Spark do with the result.
- Owners: entity-resolution-engineer, spark-engineer, test-engineer.

Checked and found correct (hand-traced): degree and the handshake check, min-label connected components, k-core peeling (triangle gives 2, a path gives 1, an isolated node gives 0), the weighted modularity formula, the participation coefficient (one neighbour gives 0), BFS layering and how the frontier and path caps are flagged, ID formats (mref concat, `substr(11,19)` for an ORCID after "rid:orcid:", cae edge IDs through core CoauthorEdgeId.of), self-pairs dropped and duplicate (a, b, work) rows deduplicated, determinism (min_by over a total order, array_sort, orderBy ties broken by id), and no driver collect of large data. Module boundaries also hold: no imports of storage, rag, services, hadoop, the AWS SDK or HTTP from ER or Spark.

Files not reviewed or only skimmed:
- Not read at all: Suggestion.scala, Adjudication.scala lines 1-179, and the prompt resource.
- Partly read: Gold.scala (only GoldGuard and verify), Queue.scala (grep only).
- Skimmed: Describe.scala.
- Test bodies not read: all ER tests except ClusterSpec (PolicySpec, NormSpec, EvaluationSpec, LeakageSpec, AdjudicationSpec, RepairSpec, QueueSpec, StrataSpec, TestKit); all Spark test bodies (only test names via grep); CommonNameBlockSpec and GiantTeamSpec read in full; CrossCuttingSpec and Fixtures by test names only; config README-PROVISIONAL.md.
- The Hadoop blocking code was read only to judge whether ER-1 can happen.

UNVERIFIED (I have no shell):
- `sbt check`
- `sbt "entityResolution/testOnly scholarchain.er.cluster.ClusterSpec"`, to see whether the real-data test runs or is skipped (T-1)
- `sbt "sparkAnalytics/testOnly scholarchain.spark.PipelineSpec"`
- How Spark 3.x PERMISSIVE JSON reads handle a single field of the wrong type (SP-4). Check by reading a part file containing `"year":"2020"` with Schemas.work in a local session.

OWNERSHIP AUDIT: This was a read-only review of the current files, not a diff, so I cannot see who wrote what. Owners per docs/agents.md:
- modules/entity-resolution/** (including config/ and src/test): entity-resolution-engineer.
- modules/spark/** (including config/ and src/test): spark-engineer.
- build.sbt: build-engineer.
- tests/**: test-engineer.
- No path in this area is assigned to a second owner. The QueueRunner default output (modules/entity-resolution/gold) holds human labels inside an agent-owned tree; the guard protects it, so this is not a mismatch. No drift found against docs/agents.md.

ROUTED OUT
- SP-6 goes to build-engineer.
- The consumer side of SP-3 (treat summary text as untrusted data) goes to rag-engineer.
- T-2 cross-module adversarial specs go to test-engineer.
- ER-7 needs human escalation before any live adjudicator is enabled.

FINDINGS BY OWNER
- entity-resolution-engineer: ER-1, ER-2, ER-3, ER-4, ER-5, ER-6, ER-7, ER-8, T-1, T-2 (ER part).
- spark-engineer: SP-1, SP-2, SP-3, SP-4, SP-5, SP-7, SP-8, T-2 (Spark part).
- build-engineer: SP-6.
- test-engineer: T-2 (cross-module).
- rag-engineer: SP-3 (consumer side).

TOP 3 TO REPAIR FIRST
1. ER-1: a silent wrong merge in the common-name case corrupts every downstream researcher node, metric, path and RAG claim, and nothing flags it.
2. ER-2 together with ER-3: the output contradicts itself (accepted but not merged), ORCID identities are lost, and the evaluation cannot see either problem, so the reported precision and recall do not describe the shipped graph.
3. SP-1: every multi-source work with one unresolved slot inflates team size, C_r and edges without notice. That is common in the real data (the unresolved rate is allowed up to 0.2).

REQUEST_CHANGES
---
