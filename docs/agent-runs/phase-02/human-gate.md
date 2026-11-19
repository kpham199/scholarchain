# Phase 2 human gate: sbt multi-project build and repository skeleton

Status: SIGNED by Kalvin Pham, 11/19/26. Phase 2 commit: f8ea69029bbf66d209abc1c82c028d76a02a7bc7.

## Decision requested

Accept the Phase 2 build (build-engineer, review verdict APPROVE) and the empty repository skeleton, so Phase 3 (dataset manifest and data contracts) can start. Accepting means you commit the files listed in the staging list.

## Evidence

- Build-engineer report: `docs/agent-runs/phase-02/agent-report.md` (STATUS: COMPLETE).
- Code-reviewer report: `docs/agent-runs/phase-02/review-report.md` (APPROVE, no blocking or major findings).
- Re-verification after the placeholder directories were added, in Git Bash from the repo root:
  - `sbt Test/compile`: exit 0.
  - `sbt check`: success. Order: scalafmtCheckAll, scalafmtSbtCheck, Test/compile, test (0 tests in 7 modules), contractTest, markTestRun. The Stop hook recorded `.claude/.last-test-run` (file exists).
  - `git status -sb --ignored` lists `!! .claude/.last-test-run`, so the marker is ignored. No `target/` appears in the tracked status.
  - `git check-ignore -v` on the marker could not be used: guard-dangerous.sh blocks any Bash command that names the marker. I did not work around it; `git status --ignored` was used instead.
  - Build-engineer showed, in a throwaway copy under the scratchpad, that a failing test stops `check` before markTestRun. No failing test was added to the repository.

## Disclosures

1. **Directory exception.** Build-engineer correctly declined to create directories owned by other agents. Only empty directories were created, each holding one empty `.gitkeep`, as authorized by the human. This is a recorded exception to the one-owner rule. Nothing else was placed in them. The 29 paths:
   - `modules/{core,hadoop,entity-resolution,spark,storage,rag,services}/src/{main,test}/scala` (14)
   - `datasets`, `experiments`, `load-tests`, `infra/terraform`
   - `scripts/deploy`, `scripts/smoke`, `scripts/reproduce`, `scripts/cleanup`
   - `reports/deployments`, `reports/releases`, `reports/dependency-updates`
   - `docs/incidents`, `docs/final-report`, `docs/diagrams`, `docs/demo`
   `tests/` already existed and was not touched.
2. **Evidence file ownership.** `agent-report.md` and `review-report.md` are verbatim copies of the subagent reports with a short provenance header. `docs/agent-runs/**` is normally documentation-engineer's; these files were written outside that owner at the human's direction.
3. **Stop-hook 9-block cap.** The Stop hook can block completion only a limited number of times (9, as you described) and has no BLOCKED-ON exit. It is a hard gate only while a real `sbt check` can pass. It does not by itself prove the build is meaningful; the review of the `check` alias covers that.
4. **DEVIATION from the assignment: markTestRun does not write `.claude/.last-test-run`.** The assignment said markTestRun should update the marker after tests pass. As built, it writes nothing and only gates on the tests passing. The Stop hook's `record` mode writes the marker after it sees a Bash `sbt check` succeed. Reasons: the marker carries `recorded-by=.claude/hooks/verify-tests-ran.sh record`, so a marker written by sbt would be falsely attributed and could race the hook's tmp+rename; and guard-dangerous.sh and settings.json deny agents any write to it. The end state matches the intent (marker exists only after a passing `sbt check`), but the mechanism differs from the text. Letting sbt write it would need a hook change: constitutional, factory-engineer plus your ratification. Not recommended.
5. **sbt is pinned to 1.13.1, not 2.1.0, and this was necessary here.** The 2.1.0 runner defaults to the thin client, whose server start failed on `C:\Program Files (x86)\...` with `Cannot run program "C:/Program Files"... Access is denied`, because the runner escapes only the first space in the path. Under 2.x the exact `sbt check` the hook recognises cannot run. All three plugins publish sbt 2 artifacts, so by the assignment's rule 2.x would otherwise have been preferred. With 1.13.1 the runner honoured `build.properties` and `sbt check` ran for real. Revisit when the runner or path is fixed.
6. **Ledger exceptions.** sbt version (`build.properties`), plugin versions (`plugins.sbt`) and scalafmt version (`.scalafmt.conf`) cannot live in `Dependencies.scala`. No agent owns updating them yet. The reviewer recommends a matrix amendment via factory-engineer. Not acted on.
7. **Compatibility risks (build-engineer's list).** Scala 3.3.9 LTS reading Spark 4.1.4 Scala 2.13 artifacts through `for3Use2_13` is unproven, because nothing compiles against Spark yet. The `scala-xml_3` clash is excluded in `sparkAnalytics` only. Fat jars bundle Scala 3 and 2.13 libraries while Spark supplies its own. Hadoop has only `hadoop-client-api` (Provided). Local MapReduce tests will need more.
8. **Not verified.** `dockerLocal` was not run (no Docker). The base image tag `eclipse-temurin:17.0.21_9-jre` was confirmed only through the Docker Hub tags API, not by pulling it. It is pinned by tag, not digest. `packageJobs` was run once and built two jars of about 8.8 MB each.
9. **Reviewer minor findings, not gating, not yet repaired.** (a) markTestRun re-runs all tests a second time and its success message says "formatting, compilation and all tests passed", which overstates what that task checks. (b) The assembly `MergeStrategy.first` fallback can hide duplicate-class conflicts. (c) Base image is not digest-pinned. (d) A possible scalafmt alignment concern in `Dependencies.scala` did not materialise: `scalafmtSbtCheck` and `scalafmtCheckAll` passed. No `repair-01.md` was created because the verdict was APPROVE. You may ask for these to be routed to build-engineer.
10. **Environment.** The build reads no environment variables. No compose file was justified, so none was created. Free disk on C: was tight during Spark resolution (about 1 GB at the low point per build-engineer).

## Risks and follow-ups carried forward

- **Spark and Hadoop versions vs EMR.** Spark 4.1.4 and hadoop-client-api 3.4.3 are Provided, so the runtime supplies them. Before Phase 6, check which Spark and Hadoop versions the target EMR release ships and align the ledger. A mismatch fails at runtime, not at compile time.
- **`MergeStrategy.first` in the assembly** can hide duplicate classes. Watch for it if the first Hadoop (Phase 4) or Spark (Phase 6) job jar misbehaves.
- **Reviewer minor findings** (disclosure 9) remain unrepaired; route to build-engineer when convenient.
- **Later factory-engineer item:** matrix amendment naming an owner for the sbt version (`build.properties`), plugin versions (`plugins.sbt`) and scalafmt version (`.scalafmt.conf`). Not urgent.
- **`prompt.md` was saved late:** `docs/agent-runs/phase-02/prompt.md` was saved after the session ran, from the text pasted into it, and committed with this phase. It was not saved before the run as the workflow requires.

## Gate checklist

- [x] No application logic is present
- [x] `sbt Test/compile` succeeds
- [x] `sbt check` has a stable definition
- [x] Module graph has no cycles
- [x] Dependency versions appear in one ledger (with the documented exceptions in disclosure 6)
- [x] Code review returned APPROVE

Signed: Kalvin Pham  Date: 11/19/26
