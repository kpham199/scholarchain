# Review of the build.sbt check/quick alias change

Author: code-reviewer (returned message). Filed verbatim by the orchestrator on 2026-11-22 under the human-owned docs/agent-runs/** rule; extracted mechanically from the subagent transcript (a0ad2976ca0dc8cda/05-handback.md), message timestamp 2026-11-22T04:39:16Z UTC. Nothing below the rule was edited.

---

## Review of the build.sbt `check` / `quick` alias change

The new `check` still covers everything it must, a failing test still fails it, and the Stop hook is not weakened. **Verdict: APPROVE** (recommendation only; the human decides). There is one minor maintenance risk in how `allModules` is listed.

1. **STATUS:** COMPLETE

2. **REQUEST:** Review of the uncommitted change to `C:\Users\kalvi\scholarchain\build.sbt` (lines 112-145): the `check` alias without its standalone `test` step, and the new `quick` alias.

3. **VERDICT:** APPROVE-RECOMMENDED

### Answers to your questions

- **What `check` covers:** `scalafmtCheckAll; scalafmtSbtCheck; Test/compile; contractTest; markTestRun`.
  - **Formatting:** `scalafmtCheckAll` covers sources and tests, aggregated from root. `scalafmtSbtCheck` covers the build definition.
  - **Compilation of every module:** `Test/compile` is aggregated by root (line 118) over all 8 modules, including `tests`. Compiling Test also compiles Compile.
  - **Contract tests:** `contractTest` (line 18) is defined in every module and reaches them through root's aggregation.
  - **All tests:** come from `markTestRun`'s dependency `(Test / test).all(allModules)` (line 126).
  - The 5 core contract suites running twice is expected: once in `contractTest`, once in the full run. That matches the 43 suites you observed (38 once, 5 twice).
- **Does a failing test still fail `check`?** Yes, judging by sbt's rules; I have not run it.
  - `.value` makes `(Test / test).all(...)` a task dependency of `markTestRun`.
  - A failing suite raises `TestsFailedException`, so `markTestRun` fails without running its body.
  - The alias stops at the first failing command, and sbt exits non-zero.
- **Is `allModules` truly every module including `tests/`?** Today, yes. Line 114 lists `core, hadoop, entityResolution, sparkAnalytics, storage, rag, services, tests`. That equals the root aggregate (line 118) and every `project in file(...)` in the build apart from root.
- **Is the Stop hook weakened?** No. `.claude/hooks/verify-tests-ran.sh:38` sets `TEST_CMD="sbt check"`. The regex at line 104 only accepts `sbt [flags] [clean] check`, so `sbt quick` can never satisfy the hook. `quick` is documented as not the definition of done (lines 141-145) and never runs `markTestRun`.

4. **FINDINGS**

**B1 — MINOR — `build.sbt:112-115` (the module list can drift).** Owner: build-engineer.
- **Problem:** `allModules` is a hand-kept copy of the aggregate list at line 118.
- **Scenario:** a module added to the aggregate but not to `allModules` would still be format-checked, compiled and contract-tested. Its ordinary tests would be skipped without any warning, and `check` would still pass. That quietly breaks the "all tests" part of the definition of done.
- **Fix:** derive the filter from the aggregate inside root's settings: `(Test / test).all(ScopeFilter(inAggregates(ThisProject, includeRoot = false))).value`. Or add a guard in `markTestRun` that fails when the two lists differ.

**B2 — NIT — `build.sbt:139`.** Owner: build-engineer.
- Contract suites run twice: about 5 extra suite runs out of the 1088 s total.
- This is acceptable as a fail-fast step. If time matters, exclude `*ContractSpec` from the full run, or drop the separate `contractTest` step.

5. **UNVERIFIED**
- **Failing test fails `check`:** I have not seen this run. To check: temporarily add an always-failing suite under `tests/`, run `sbt check` at `C:\Users\kalvi\scholarchain`, and expect a non-zero exit with no "markTestRun: formatting, compilation and all tests passed." line. Then remove the suite. The suite is test-engineer's to write; the run is the orchestrator's.
- **The 1088 s pass:** that comes from your report; I could not run it myself.
- **scalafmt-sbt scope:** that `scalafmtSbtCheck` also checks `project/*.scala`. Introduce a format violation in `project/Dependencies.scala`, run `sbt scalafmtSbtCheck`, expect a failure, then revert.

6. **OWNERSHIP AUDIT**

| Path | Writer | Owner (docs/agents.md) | Match |
|---|---|---|---|
| `build.sbt` | build-engineer (per orchestrator; UNVERIFIED) | build-engineer | yes |

7. **ROUTED OUT / BLOCKED-ON:** none.

**Verdict: APPROVE**
