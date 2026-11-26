# Phase 11b repair round 1: spark-engineer (SP-1)

spark-engineer, delivered 2026-11-25T23:19:10.958Z (UTC). Transcribed: extracted mechanically from the agent's SubagentHandback call in the Phase 11b session transcript, and reproduced exactly between the rules below. Not byte-verified against an agent-written original; the agent wrote no file. SHA-256 of the body (UTF-8, between the rules, excluding the newline after each rule): `f687d593afba8ebbb2ad7b047265e62cfe40c54fb82d70c427e77dc584dc231b`.

---
1. **STATUS:** BLOCKED-ON (only the Stop-hook marker is missing). The SP-1 repair is written and tested. `sbt check` at the repository root exited 0 with every test passing. The hook still did not record a marker for it, so `verify-tests-ran.sh check` still exits 2 ("marker is stale"). Details are in section 8.

2. **REQUEST:** Repair SP-1. An open (unresolved) cross-source author slot must not raise teamSize, c_r or the edge count, and a counter must flag every affected work. Spark must not merge any identities.

3. **FILES CHANGED** (all under modules/spark, all modified, none created or deleted):
- C:\Users\kalvi\scholarchain\modules\spark\src\main\scala\Canonical.scala: new field `slotShadow` on `Canonical` (columns workId, researcherId), the split-slot detection, the counters, and a new rejects reason.
- C:\Users\kalvi\scholarchain\modules\spark\src\main\scala\CoauthorGraph.scala: `pairWork` drops pairs whose endpoint is shadowed on that work. `forWindow` leaves shadowed researchers out of the window authorship, which is what teamSize is computed from.
- C:\Users\kalvi\scholarchain\modules\spark\src\main\scala\Metrics.scala: the metric definitions in the doc comment now describe the slot rule.
- C:\Users\kalvi\scholarchain\modules\spark\src\main\scala\Pipeline.scala: new constant `UnresolvedSlotPolicy`, recorded as the provenance parameter `graph.unresolvedSlotPolicy`, plus one new sentence in the run-details.json limitations.
- C:\Users\kalvi\scholarchain\modules\spark\src\test\scala\PipelineSpec.scala: new fixture option `FixtureOpts.slotSplit` with the reviewer's case, and the test "SP-1: an unresolved cross-source author slot does not inflate team size, C_r or edges".
- I did not edit any ER file. The ER diffs in the tree are entity-resolution-engineer's uncommitted work.

4. **COMMANDS RUN:**
- `sbt -batch "sparkAnalytics/Test/scalafmt" "sparkAnalytics/testOnly scholarchain.spark.PipelineSpec -- -z SP-1"` (run before the main-code change): exit 1.
- `sbt -batch "sparkAnalytics/scalafmtAll" "sparkAnalytics/testOnly scholarchain.spark.PipelineSpec"` (run after the fix): exit 0. The harness moved it to the background after 180 s; I waited for it to finish before starting anything else, so only one sbt ran at a time.
- `sbt check` at the repository root: exit 0 ("[success] Total time: 936 s", completed 17:16:05). It too was moved to the background after 180 s. I started it in the foreground and polled until it finished.
- `bash .claude/hooks/verify-tests-ran.sh check`: exit 2 (stale marker).
- Read-only commands: `git status`, `git diff --stat`, `tasklist`, `date`, and `tail`/`grep` polls of the log files.
- One attempt to run `python` for a scripted edit failed (exit 49, Python is not installed). The edits were then made with the Edit tool.

5. **TESTS:**
- **Fail before:** "SP-1 … *** FAILED ***", "4 did not equal 3 teamSize of the split-slot work (PipelineSpec.scala:483)", "Tests: succeeded 0, failed 1". Log: C:\Users\kalvi\AppData\Local\Temp\claude\34076d5e59219357\ac348c43-04fa-425a-8bf7-8b9c1bbbece1\scratchpad\fail-before.log
- **Pass after:** "[info] - SP-1: an unresolved cross-source author slot does not inflate team size, C_r or edges", "Tests: succeeded 39, failed 0" for the whole PipelineSpec, so all existing fixture expectations are unchanged. Log: C:\Users\kalvi\AppData\Local\Temp\claude\34076d5e59219357\ac348c43-04fa-425a-8bf7-8b9c1bbbece1\scratchpad\pass-after.log
- **`sbt check`: PASS.** Exit 0. The per-run ScalaTest totals were 64, 375, 65, 73, 401, 137, 111, 217, 58 and 476: 1977 succeeded, 0 failed, 7 ignored, 4 pending, all in the last block. There were no `[error]` lines. The run included the uncommitted ER changes. Full output: C:\Users\kalvi\AppData\Local\Temp\claude\34076d5e59219357\ac348c43-04fa-425a-8bf7-8b9c1bbbece1\tasks\b1x83qiei.output

**How the fix works.** Spark makes no identity decision: both researcher IDs and both `edges_authored` rows stay.
- **Which slots count:** an open decision (unresolved or conflict) on two mentions that are on the same canonical work, come from different source records, sit at the same position, and map to different researchers. This uses the same position-alignment assumption ER uses for `aligned_slot_name_mismatch`.
- **One representative:** on that work, one researcher stands for the slot in the window graph. It is the researcher whose mention comes from the preferred source (dblp, then crossref, then openalex), with the smaller researcher ID breaking ties. This is the same source order Spark already uses to pick a canonical work's title and year.
- **Shadowing:** every other researcher in the slot is "shadowed" on that work only. They are not a team member there and form no pairs from that work. A researcher who also holds an unshadowed slot on the same work is not shadowed.

**Metric definitions, and what downstream will see:**
- **teamSize, T_r, A_r, M_r:** a split slot counts once. In the reviewer's case teamSize is 3, not 4.
- **C_r:** still the degree in the window coauthor graph, i.e. the number of distinct coauthor IDs. Each split slot adds one ID per work. In the reviewer's case Ann's c_r is 2, the work has 3 edges, and W_r is 2.
- **The shadowed researcher (HansC):** keeps the authored edge to the work and stays in `nodes_researcher`. If that work is their only one, they are not a window node and have no `researcher_metrics` row.
- **Storage loaders and rag:** no exported table schema, ID formula or core contract changed. Metric values and edges on affected works change. `edges_authored` still lists both identities for the slot, so a consumer counting authors from `edges_authored` will still see 4.
- **New data:** a `rejects` row with reason `authorship_unresolved_slot_shadowed` (entity = the shadowed researcher; detail = work, position, representative, "the authored edge is kept"), the provenance parameter `graph.unresolvedSlotPolicy`, and one new limitations sentence.

**Counters added.** All are in RunReport.counters in `_RUN.json` and in `RunResult.counters` (printed as COUNTER lines by Main):
- `canonical.work.unresolvedSlotSplit`: works that have a split slot.
- `canonical.slot.openSplit`, `canonical.slot.openSplit.unresolved`, `canonical.slot.openSplit.conflict`: split slots in total and by outcome.
- `canonical.authored.unresolvedSlotShadowed`: shadowed (work, researcher) rows.
- `pair.unresolvedSlotShadowed.dropped`: pairs dropped because an endpoint was shadowed.
- `canonical.work.teamSizeAboveMaxSourceTeam`: a safety net for splits that no open decision names. It counts works whose team, after shadowing, is larger than the largest team of any of their source records.

The test checks these values: SP-1 fixture 1/1/1/0/1/2/0 in the order above; the shared fixture 0 for both work-level counters.

6. **PROVENANCE:** All results come from local-mode Spark on the in-test fixtures (Provenance("dblp", "v-test", "abcdef1", …), PolicySettings(TimeWindow(2020, 2021), graphPolicyVersion "v1", …), partitions=2, buckets=2). The working tree is HEAD 959f7d6 plus the uncommitted ER and Spark changes. No cluster, AWS, Terraform or model calls were made.

7. **ROUTED OUT:**
- Whether the slot policy itself is right (position alignment, and whether to merge or keep the two identities) belongs to entity-resolution-engineer.
- Separate counters for ER's new reason codes were optional, and I did not add them. Owner: spark-engineer, if wanted later.
- The hook/harness problem in section 8 goes to factory-engineer and the human.

8. **BLOCKED-ON:** The human or factory-engineer owns `.claude/hooks/verify-tests-ran.sh` and the harness settings. `sbt check` succeeded (exit 0, "[success] Total time: 936 s"), but the harness moves any Bash command longer than 180 s to the background. The PostToolUse `record` step evidently never saw a successful foreground `sbt check`, and `verify-tests-ran.sh check` still prints "the source files changed after the last recorded successful 'sbt check' run (the marker is stale)" (exit 2). The hook's alternative, `bash .claude/hooks/verify-tests-ran.sh run`, is described as "in a normal terminal", and the order was to finish with exactly `sbt check`, so I did not run it. I did not touch the marker. The fix is either for the human to run `bash .claude/hooks/verify-tests-ran.sh run`, or for factory-engineer to make the record step work with commands the harness moves to the background.

9. **RISKS AND FOLLOW-UPS:**
- **Human decision: is choosing the representative an attribution choice?** The representative is picked by source priority. If the crossref identity is in fact a different, real person, their credit for that work is missing from the window metrics, though their authored edge is kept. The alternative would be to keep both identities and still count the slot once, but then C_r would no longer equal the graph degree.
- **Human decision: conflict outcomes.** I treated conflict outcomes at an aligned slot the same way as unresolved ones, because a slot is one team position either way. They are counted separately (`canonical.slot.openSplit.conflict`).
- **Team undercount risk:** the slot rule relies on position alignment across sources. ER's own comment calls this brittle when sources list different author counts, so in that case a team could be undercounted.
- **Splits with no open decision** are only flagged by `teamSizeAboveMaxSourceTeam`, not repaired.
- **Run time:** PipelineSpec gained one extra end-to-end fixture run, about 1 to 2 minutes.
---
