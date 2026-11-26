# Phase 11b: orchestrator review of the gate's open items (delegated)

Written by the orchestrator on 2026-11-26. The human asked the orchestrator to check the unticked gate items and report back, and said the human would review this report. Every recommendation below is the orchestrator's. **None is a human decision until the human signs the gate.**

## 1. Checks made

| Check | Method | Result |
|---|---|---|
| No test assertion weakened | `git diff -U0` of every `src/test` and `tests/` file, searching removed lines for assert, should, must, fail and expect | Only 2 removed: `ClusterSpec` `count(Accepted) == 2` (reversed on purpose for ER-2, declared) and the `CollabRuntimeSpec` metric assertion (replaced by a stricter `Left(MetricRefusal.Malformed(_))`, declared) |
| No test skipped or hidden | search of added lines for `ignore(`, `pending`, `assume(` and `cancel(`; count in every new spec | 0 in every new or changed file |
| Fail-before and pass-after counts match the reports | `Tests: succeeded` lines of each log | All match: SP-1 0/1 then 39/39; storage 0/5 then 81/81; rag 0/9 then 226/226; p11b at `959f7d6` 4 passed, 6 failed (the six named `[fail-before]` tests), then 10/10 and 7/7; services 111/111 |
| Reviewer claims N1, N2, N4, N5 | code read | All confirmed. `modules/services/src/main` has no use of `foreignStamps`, `currentProperty`, `runStamps` or `loadRunId` (N1). `Resolve.scala` runs the pairwise check only `if !decided(k)` (N2). The duplicate-ID fallback assigns `uniqueOf(c)` with no record (N5). `Runners.scala` still calls `ResearcherPolicy.decide` or `WorkPolicy.decide` when no draft exists (N4) |
| Spark build change scope | `build.sbt` `sparkAnalytics` settings, `project/Dependencies.scala:41-43` | Not one line. Mirroring `sparkAnalytics` needs `Dependencies.sparkSql`, the `scala-xml_3` exclusion and four `--add-opens` test options in the `tests` settings |
| Constitutional files untouched | `git status --short -- .claude CLAUDE.md docs/agents.md .mcp.json` | empty |

## 2. Unticked items: verdict and recommendation

1. **Reports, logs and the re-read read.** The orchestrator read every filed report and cross-checked them against the logs and the code (section 1). The human's reading is this report. Ticked on that basis; the tick does not say the human read the underlying files.
2. **ER evaluation and its worse researcher metrics (decision 1). Recommendation: ACCEPT.**
   - Precision is 1.000 before and after.
   - The recall and coverage loss comes from 5 same-labeled pairs turned into cannot-link conflicts. That is the expected cost of refusing transitive merges, and it is reported, not hidden.
   - Keep the current split rule (`SplitTiers`) until N2 is fixed. Re-evaluate then.
   - The 217 question stays open (item 8).
3. **Per-finding verdicts and N1 to N14 (decision 6). Recommendation: no second round now; record them as open.**
   - N1 (MAJOR) is contained by condition 1: the graph routes stay off any live deployment.
   - N2 is contained by condition 2.
   - Schedule N1, then N2, as the first work of the next ER/graph-facing phase. Each needs a fail-before test, the full check and a re-read.
   - The time-box allowed a second round. Skipping it is a choice, not an exhaustion of the time-box.
4. **Spark on the tests/** classpath (decision 5). Recommendation: APPROVE in principle, as its own scoped build-engineer change.**
   - The exact diff is to be shown to the human before it is applied. It mirrors `sparkAnalytics`: `sparkSql`, the `scala-xml_3` exclusion and the `--add-opens` options.
   - test-engineer then adds category 8 and the Spark halves of 6 and 9.
   - Not done in this phase: the prompt approved exactly one build change.
5. **Harness marker problem routed to factory-engineer. DONE.**
   - Routed on 2026-11-26. The proposal is in `routing-factory-engineer-marker-proposal.md` (no file written; `.claude/`, CLAUDE.md and docs/agents.md were confirmed unchanged).
   - Recommendation: ratify Part 1, which makes `bash .claude/hooks/verify-tests-ran.sh run` the sanctioned agent command and adds guard rules 8b and 8 (scripts). Decide Part 2 (the allow rule that removes the prompt) separately, because it widens autonomy.
   - Follow-ups it raised: a stale comment at `build.sbt:143-145` (build-engineer), and the 3 h 49 min run, possibly host sleep or orphan JVMs (hypothesis only).
6. **service-engineer test-fake routing (decision 9). Recommendation: ACCEPT.** The change is test-only (`ServiceFakes.scala`), no assertion was weakened, no main code changed, and the owner made it. It was necessary for `sbt check`.
7. **Remaining decisions:**
   - **Decision 2 (N4). Recommendation: MARK, do not remove.** Label decision-level rows that came from a direct policy call, so the section stays comparable with Phase 5. Owner: entity-resolution-engineer, later. Condition 3 covers it meanwhile.
   - **Decision 3 (SP-1 representative and conflicts). Recommendation: ACCEPT as an interim rule.** It is deterministic and counted, and every shadowing is listed in rejects. Revisit with N6 before any live result reports collaboration metrics (condition 2).
   - **Decision 4 (N10). Recommendation: SUPPRESS the count when any row was refused.** The rendered answer drops the "NOT complete" note (Verification.scala:309), so a stated count would read as complete. Fail closed, consistent with the path-search rule. Owner: rag-engineer.
   - **Decision 7 (stale Neptune elements). Recommendation: no deletion now.** Reload under the stamped planner (condition 4). Deletion stays a separate human data-destruction decision.
   - **Decision 8 ("217 labeled pairs"). Cannot be resolved by the orchestrator.** The number is not in the repository record (306 labeled rows; 179 usable; dev 86, test 93). Deferred under condition 9; the human answers it.

## 3. What is still the human's

- Signing (Name, Date) and confirming or changing the Decision and Conditions.
- Ratifying factory-engineer's Part 1, and deciding Part 2.
- Approving the Spark build change once build-engineer shows the diff.
- Answering decision 8.
- Any recommendation above that the human disagrees with.
