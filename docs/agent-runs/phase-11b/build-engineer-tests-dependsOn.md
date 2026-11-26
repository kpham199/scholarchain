# Phase 11b: build-engineer (tests.dependsOn, the one approved build.sbt change)

build-engineer, delivered 2026-11-26T00:18:12.146Z (UTC). Transcribed: extracted mechanically from the agent's SubagentHandback call in the Phase 11b session transcript, and reproduced exactly between the rules below. Not byte-verified against an agent-written original; the agent wrote no file. SHA-256 of the body (UTF-8, between the rules, excluding the newline after each rule): `8b01a2ceff2c28f3328bc2613c90ca3a5f40531f7036b9d8a9f61c87630accad`.

---
1. **STATUS:** COMPLETE. This covers the approved one-block change and the compile check you asked for. Per your instruction I did not run the full `sbt check`.

2. **REQUEST:** Add `entityResolution` and `sparkAnalytics` to `tests.dependsOn` in build.sbt as plain compile dependencies, and change nothing else.

3. **FILES CHANGED:**
- C:\Users\kalvi\scholarchain\build.sbt (modified). Two lines added to the `tests` dependsOn list. The comment directly above it listed the dependencies, so I updated it and re-wrapped it to the 100-column line width. No other settings, versions, project/*, the check alias or any other file changed.

Exact `git diff build.sbt`:
```
@@ -104,9 +104,10 @@ lazy val services = (project in file("modules/services"))
     Universal / javaOptions += Packaging.dockerMemoryOption
   )
 
-// Top-level tests/ project: may depend on any module (CLAUDE.md). Core, hadoop, storage, rag and
-// services for now; add more with `.dependsOn(...)`. `hadoop % "compile->compile;test->test"`
-// also brings the Test-scope Hadoop jars (client-runtime, slf4j) for running MapReduce there.
+// Top-level tests/ project: may depend on any module (CLAUDE.md). Core, hadoop, storage,
+// entity-resolution, spark, rag and services for now; add more with `.dependsOn(...)`.
+// `hadoop % "compile->compile;test->test"` also brings the Test-scope Hadoop jars
+// (client-runtime, slf4j) for running MapReduce there.
 // `storage % "compile->compile;test->test"` brings storage's in-memory fakes and fixtures.
 // Never published, and not part of any assembly.
 lazy val tests = (project in file("tests"))
@@ -114,6 +115,8 @@ lazy val tests = (project in file("tests"))
     core,
     hadoop  % "compile->compile;test->test",
     storage % "compile->compile;test->test",
+    entityResolution,
+    sparkAnalytics,
     rag,
     services
   )
```

4. **COMMANDS RUN:** All were run one at a time from C:\Users\kalvi\scholarchain.
- `git diff build.sbt && sbt -Dsbt.color=false "tests/Test/compile" scalafmtSbtCheck 2>&1 | tail -40`: exit 0. This was the first version of the edit. The comment had one line over 100 columns, so I re-wrapped it.
- `git diff build.sbt && sbt -Dsbt.color=false "tests/Test/compile" scalafmtSbtCheck "show tests/Test/internalDependencyClasspath" 2>&1 | tail -40`: exit 0, on the final content.

5. **TESTS:** `sbt "tests/Test/compile"` on the final content: PASS (`[success] Total time: 4 s`). `scalafmtSbtCheck`, which only checks formatting and changes no files: PASS. `tests/Test/internalDependencyClasspath` now includes `modules/entity-resolution/.../classes` and `modules/spark/.../classes`.
- I did not run the full `sbt check`, as you instructed. tests/** fakes are failing for reasons owned by test-engineer, and you will run it later.
- The Stop hook will still need a successful `sbt check` on the current source content before completion.

6. **PROVENANCE:**
- sbt 1.13.1, Java 17.0.21.1, Scala 3.3.9 (from the sbt output and classpath paths).
- The approved scope is from the orchestrator task message.
- The coverage row cited is in docs/agent-runs/phase-11/human-gate.md. I did not read that file.
- The new edges tests -> entity-resolution and tests -> spark are allowed by CLAUDE.md: "Tests under `tests/` may depend on any module."
- The format hook (format-scala.sh) reported after each edit that the scalafmt CLI is not on PATH. I used `sbt scalafmtSbtCheck` instead. It passed, so the build.sbt formatting is correct.

7. **ROUTED OUT:** None.

8. **BLOCKED-ON:** None.

9. **RISKS AND FOLLOW-UPS:**
- **Spark tests may fail at runtime.** project/Dependencies.scala line 43 declares `spark-sql` as `% Provided`. Provided jars do not travel across dependsOn, so Spark classes are not on the `tests` classpath. Compiling works today only because no file in tests/** uses Spark APIs yet. If test-engineer writes tests that call Spark APIs or run the spark pipeline, they will fail to compile or throw NoClassDefFoundError at runtime.
- **Proposed fix, needs your approval:** in the `tests` project settings, add `libraryDependencies += Dependencies.sparkSql` (or whatever the ledger entry is called), the same way `hadoopClientApi` was repeated there. I did NOT make this change, because it is outside the single approved change.
- **Entity-resolution test fixtures are not included.** Both new edges are plain compile dependencies with no `test->test`, as you asked. Fixtures under modules/entity-resolution/src/test (for example P11bFixtures.scala) are not visible to tests/**. Using them would need a separate approved change.
---
