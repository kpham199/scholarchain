STATUS: COMPLETE for the build.sbt edit and the requested compile check. `sbt check` was not run because you said the orchestrator runs it later. If the SubagentStop hook refuses because the marker is stale, treat this as BLOCKED-ON the orchestrator for `sbt check`.

REQUEST: Add plain `rag` (compile scope) to `tests.dependsOn(...)` in build.sbt and change nothing else, as recorded in the "Follow-up decision" section of docs/agent-runs/phase-08/decisions-2026-11-22.md.

FILES CHANGED: C:\Users\kalvi\scholarchain\build.sbt (modified). Nothing else changed and nothing was committed.

DIFF (`git diff build.sbt`):
```
diff --git a/build.sbt b/build.sbt
index 91ad2a0..c26bb58 100644
--- a/build.sbt
+++ b/build.sbt
@@ -113,7 +113,8 @@ lazy val tests = (project in file("tests"))
   .dependsOn(
     core,
     hadoop  % "compile->compile;test->test",
-    storage % "compile->compile;test->test"
+    storage % "compile->compile;test->test",
+    rag
   )
   .settings(
     commonSettings,
```
I did not change rag's or storage's own dependsOn, the check or quick aliases, or any dependencies.

COMMANDS RUN:
1. `tasklist | grep -i -E "java|sbt"`: exit 1 (no matches), so no java or sbt process was running.
2. `sbt -batch -no-colors "tests/Test/compile"` (run from the repo root, output saved to C:\Users\kalvi\AppData\Local\Temp\claude\34076d5e59219357\148064fc-3f11-4488-844d-028e8c55d5b2\scratchpad\tests-compile.log): exit 0. Last lines:
```
[info] welcome to sbt 1.13.1 (Microsoft Java 17.0.21.1)
[info] loading settings for project scholarchain-build from plugins.sbt...
[info] loading project definition from C:\Users\kalvi\scholarchain\project
[info] loading settings for project root from build.sbt...
[info] set current project to scholarchain (in build file:/C:/Users/kalvi/scholarchain/)
[success] Total time: 6 s, completed Nov 22, 2026, 8:32:46 PM
```
3. `git diff build.sbt`: exit 0 (output above).

TESTS: NOT RUN. You told me not to run `sbt check`; the orchestrator runs it once later. Only `tests/Test/compile` was run, and it succeeded.

PROVENANCE: The human decision is quoted from docs/agent-runs/phase-08/decisions-2026-11-22.md, line 21. CLAUDE.md allows the `tests` project to depend on any module, so this adds no forbidden edge. The compile result is from command 2.

ROUTED OUT: none.

RISKS AND FOLLOW-UPS:
- **Formatting was not checked by the hook.** The PostToolUse hook format-scala.sh reported "build.sbt was NOT formatted ... the scalafmt CLI is not on PATH". I think the edit already matches the file's style (one entry per line, trailing comma before the new last entry), but scalafmt has not confirmed it. If the formatting step in `sbt check` flags build.sbt, it is mine to fix. I did not run `sbt scalafmtAll` because I was told to run only one sbt command.
- **The compile proves little yet.** `tests/Test/compile` finished in 6 s with no compile lines in the log, so the tests project probably had nothing new to compile. It shows the build loads and the new dependency resolves, but nothing in tests/** uses rag yet.
- **An out-of-date comment.** The comment above the tests project in build.sbt (lines 107-108, "Core, hadoop and storage for now; add more with `.dependsOn(..., rag)`") no longer matches the code. I left it alone because I was told to change nothing else. It can be updated in a later build-engineer change if wanted.
- **No rag test helpers in tests/.** `rag` is compile scope only, so test-engineer cannot use rag's test fixtures or test doubles (for example `RagTestDoubles`, `RagFixtures`) from tests/**. This matches the human decision.
