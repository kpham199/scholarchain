# Phase 2: build-engineer report (verbatim)

Filed by the orchestrator at the human's direction. The text below the rule is the subagent's final report, unedited. The harness noted that the report matched an instruction-shaped pattern (`settings-json`) because it mentions `.claude/settings.json` as a thing that is NOT ignored; it contains no instructions to act on.

---

1. STATUS: COMPLETE (the build works. The other agents' empty directories were declined, see ROUTED OUT.)

2. REQUEST: Phase 2. Create the ScholarChain sbt multi-project build, `check`, `markTestRun` and the other aliases, `.scalafmt.conf` and `.gitignore`, and verify with `sbt Test/compile` and `sbt check`.

3. FILES CHANGED (all in my owned artifacts)
- Created `C:\Users\kalvi\scholarchain\build.sbt`.
- Created `C:\Users\kalvi\scholarchain\project\build.properties`, `plugins.sbt` and `Dependencies.scala`.
- Created `C:\Users\kalvi\scholarchain\.scalafmt.conf`.
- Modified `C:\Users\kalvi\scholarchain\.gitignore`. I preserved the original three patterns and the hs_err_pid comment.
- No compose file: nothing needs an emulator or test dependency, and Docker is not installed. There is no `packaging/` directory.
- I did not touch `.claude/**`, `CLAUDE.md`, `docs/agents.md` or any hook. I created no test sources.
- sbt wrote `target/` and `modules/*/target/` directories. They are ignored by `.gitignore` and absent from `git status -sb`.

4. COMMANDS RUN (real exit codes)
- `sbt Test/compile` with sbt 2.1.0: exit 1. The thin client could not start the server (see risk 1).
- `sbt Test/compile` with sbt 1.13.1, first try: exit 1. Conflicting cross-version suffixes for scala-xml in `sparkAnalytics`. I fixed it with an exclusion.
- `sbt Test/compile`: exit 0, run twice. The second run was the formal one.
- `sbt fmt`: exit 0.
- `sbt check`, plain command:
  - It succeeded.
  - It ran in this order: scalafmtCheckAll, scalafmtSbtCheck, Test/compile, test, contractTest, markTestRun.
  - The log shows `[success]` and `No tests to run for <module> / Test / testOnly` for all 7 modules.
  - The last line was `markTestRun: formatting, compilation and all tests passed.`, then `[success]`.
  - I ran it once more as `sbt check | tail`; the exit status I read was `check_exit=0`.
- `sbt check` in a throwaway copy of the build under the scratchpad (`...\scratchpad\throwaway`), with a deliberately failing `FailSpec` in its core module: exit 1.
  - The log shows `*** FAILED ***`, then `[error] (core / Test / test) sbt.TestsFailedException`.
  - There is no `markTestRun` line, so a failing test stops the chain before markTestRun.
  - The log is `...\scratchpad\fail.log`.
- `sbt "inspect markTestRun" "show root/alias"`: the inspect part succeeded. The `show root/alias` part errored because `alias` is not an sbt key, so I ignored it.
- `sbt projects`: exit 0. It lists 7 modules plus root.
- `sbt "show services/dockerBaseImage" "show services/Docker/daemonUser" "show services/Universal/javaOptions" "show sparkAnalytics/projectDependencies" "show services/projectDependencies" packageJobs`: all succeeded.
  - dockerBaseImage is `eclipse-temurin:17.0.21_9-jre`, daemonUser is `scholarchain`, and javaOptions is `-J-XX:MaxRAMPercentage=75.0`.
  - Dependencies: sparkAnalytics -> core, entityResolution; services -> core, rag, storage.
  - `packageJobs` built `modules\hadoop\target\scala-3.3.9\scholarchain-hadoop-job.jar` and `modules\spark\target\scala-3.3.9\scholarchain-spark-job.jar`, each about 8.8 MB. This is small because Provided dependencies are excluded.
- `git status -sb`: exit 0.
  - It lists ` M .gitignore`, `?? .scalafmt.conf`, `?? build.sbt` and `?? project/`.
  - No `target/` directory appears.
- A Glob (not Bash) showed the Stop hook created its marker file after the plain `sbt check`.
- Two Bash commands were blocked by guard-dangerous.sh. They were `git check-ignore` on `.env`/`.example` names, and a heredoc that mentioned `.env*`. I did not retry variations. I wrote `.gitignore` with the Write tool instead.
- The `.gitignore` rules for `.claude/settings.json`, hooks, `.mcp.json` and `*.example` are therefore not verified with `git check-ignore`. That check is for the orchestrator, as you said. By reading the patterns, none of those is ignored: `.claude/settings.local.json` is ignored but `.claude/settings.json` is not, and `!*.example` is present.

5. TESTS: `sbt check` - PASS. All 7 modules compile and have 0 tests. Formatting checks pass and the contract tests run with zero matches (`No tests to run`). `markTestRun` ran last. Zero tests do not cause a "No tests found" error with ScalaTest 3.2.20. I verified that a failing test blocks `markTestRun` only in the throwaway copy.

6. PROVENANCE
- Version availability came from `maven-metadata.xml` on repo1.maven.org, queried 2026-11-19. Compilation proved resolution.
- The Docker Hub tags API shows `17.0.21_9-jre` for eclipse-temurin. I could not pull the image because Docker is absent.
- Runner behaviour comes from reading `C:\Program Files (x86)\sbt\bin\sbt`.
- Hook behaviour comes from reading `.claude/hooks/verify-tests-ran.sh`.

Version ledger (where each version lives)

| Item | Version | Where |
|---|---|---|
| sbt | 1.13.1 | `project/build.properties` |
| Scala 3 (LTS line) | 3.3.9 | `Versions.scala3` |
| uPickle `com.lihaoyi %% upickle` | 4.4.3 | `Versions.upickle` |
| ScalaTest `org.scalatest %% scalatest` | 3.2.20 | `Versions.scalatest` |
| Spark `org.apache.spark %% spark-sql`, cross for3Use2_13 | 4.1.4 | `Versions.spark` |
| `org.apache.hadoop:hadoop-client-api` | 3.4.3 | `Versions.hadoopClient` |
| `ch.qos.logback:logback-classic` | 1.5.38 | `Versions.logback` |
| Base image | `eclipse-temurin:17.0.21_9-jre` | `Versions.javaBaseImage` |
| sbt-scalafmt plugin | 2.6.2 | `project/plugins.sbt` |
| sbt-assembly plugin | 2.5.0 | `project/plugins.sbt` |
| sbt-native-packager plugin | 1.13.0 | `project/plugins.sbt` |
| scalafmt-core | 3.11.5 | `.scalafmt.conf` |

- The ledger exceptions are the sbt version, the plugin versions and the scalafmt version.
  - sbt reads `build.properties` before any build code runs.
  - The plugin versions cannot live in `Dependencies.scala`. Plugins load in the meta-build before that file is compiled, so `plugins.sbt` holds them as plain named `val`s.
  - The scalafmt tool reads `.scalafmt.conf`.
- All other versions are in `project/Dependencies.scala`. No version is dynamic or `latest`.

Module dependency graph (matches the CLAUDE.md table)

| Module | Depends on |
|---|---|
| core | none |
| hadoop | core |
| entityResolution | core |
| sparkAnalytics | core, entityResolution |
| storage | core |
| rag | core, storage |
| services | core, rag, storage |

- Root aggregates all 7 and has `publish / skip := true`.
- Nothing depends on services, and there are no cycles.

Dependencies by module
- core: uPickle (Compile).
- hadoop: hadoop-client-api (Provided).
- sparkAnalytics: spark-sql 2.13 artifacts (Provided).
- services: logback (Runtime).
- Every module: ScalaTest (Test).
- I declared no HTTP library, because there is no code to justify one. service-engineer should choose one and route a ledger addition through me.
- No AWS SDK is declared. storage-engineer will route that need.

Environment input surface
- The build reads no environment variables, and it has no secrets, cloud endpoints or deployment procedures.
- The sbt launcher uses `JAVA_HOME` and `PATH`.

Packaging
- `packageJobs` is `hadoop/assembly; sparkAnalytics/assembly`. sbt-assembly excludes Provided dependencies and uses fixed jar names.
- `dockerLocal` is `services/Docker/publishLocal`. It was not run, because Docker is absent. It uses the sbt-native-packager Docker plugin on services only.
  - Base image is pinned at `eclipse-temurin:17.0.21_9-jre`.
  - Non-root user is `scholarchain`.
  - Memory is `-XX:MaxRAMPercentage=75.0`, with no absolute `-Xmx`.
- `fmt` is `scalafmtAll; scalafmtSbt`.
- `check` is `scalafmtCheckAll; scalafmtSbtCheck; Test/compile; test; contractTest; markTestRun`.
- Contract tests are selected by the name filter `*ContractSpec *ContractTest`, via the `contractTest` task. The convention is that contract tests must not need AWS. `test` also runs them, so nothing is skipped.

sbt version decision
- I pinned sbt 1.13.1, the latest stable 1.x. The runner 2.1.0 honoured it: the log says `welcome to sbt 1.13.1`.
- All three plugins do publish sbt 2 artifacts, so by your rule sbt 2.1.0 would have been the default. I tried it first.
- It failed on this machine. For sbt 2 the runner defaults to the thin client (sbtn). Its server start broke on `C:\Program Files (x86)\...` with `Cannot run program "C:/Program Files"... Access is denied`. The runner script replaces only the first space, `${sbt_script/ /%20}`, and this path has two.
- With 2.x the exact command `sbt check` therefore cannot work here without a `--server` flag or an extra config file. The hook only records the exact `sbt check`.
- With 1.x the runner uses the classic JVM launcher. Revisit sbt 2 when the runner is fixed.

markTestRun and the Stop hook
- Design chosen: markTestRun is a gate only. It writes no file and never touches the marker.
- Why I did not write the marker from sbt:
  - The hook's `record` mode already writes the marker. It does so only when the Bash command is exactly `sbt check` and the output has `[success]` and no `[error]`, `TestsFailedException` or `Compilation failed`.
  - The marker contains `recorded-by=.claude/hooks/verify-tests-ran.sh record`. A marker written by sbt would carry a false recorded-by and could race the hook's tmp+rename. That would be forged.
- Ordering:
  - The alias runs markTestRun last, and a failing step aborts the rest.
  - The task also depends on `Test/test` of every module via a `ScopeFilter`, so a failing test fails the task before its body runs. The throwaway failure run shows this.
- Compatibility:
  - The success line contains no `[error]` text, and the build files do not mention the marker path, so the guard has nothing to block.
  - After the plain `sbt check`, the hook did write the marker (seen by Glob).
  - The fingerprint covers `project/`, `*.sbt` and `.scalafmt.conf`, so any later edit to those makes the marker stale.
- So the marker is written by the hook only after `sbt check` passes, and the two are compatible.
- If you want sbt itself to write the marker, that would need a hook change. That is a constitutional change for factory-engineer, and I do not recommend it.

Compatibility risks
1. sbt 2 / runner: the space-in-path defect described under the sbt decision. Any machine setup that makes `sbt check` run the thin client breaks the hook flow.
2. Scala 3.3.9 LTS with Spark 4.1.4 Scala 2.13 artifacts through `for3Use2_13`:
   - Spark's 2.13 libraries are newer than what the 3.3 LTS compiler fully reads. Spark types may fail to read or some Spark Dataset APIs (implicit encoders) may fail to compile. Nothing compiles against Spark yet.
   - Mitigations: use the DataFrame or Java APIs, or move to a Scala 3 non-LTS line (3.7 or later) that reads newer 2.13 pickles.
3. Cross-version conflict: ScalaTest brings `scala-xml_3` and Spark brings `scala-xml_2.13`. The build excludes `scala-xml_3` in `sparkAnalytics` only. Any other module that adds Spark must do the same.
4. Scala library on a Spark cluster: the fat jar bundles Scala 3's `scala3-library_3` and the 2.13 library, while Spark provides its own 2.13 library. A mismatch is possible.
5. Hadoop: only `hadoop-client-api` is Provided. Local MapReduce tests will also need `hadoop-client-runtime` at Test scope, which is not declared. Spark and Hadoop on Java 17 need `--add-opens`, so I set them for Spark's forked tests only.
6. Logging: logback is Runtime in services only. Spark and Hadoop bring log4j2, so adding logback there would clash.
7. Spark deps are large. I measured free space on `C:` before and after:
   - 1.8G -> 1.5G -> 1011M after Spark resolved.
   - Later `df` showed 28G free, probably a cleanup elsewhere.
   - Disk use should be re-checked.
8. `-deprecation -feature -unchecked` are warnings only, with no `-Werror`.

7. ROUTED OUT: directories I declined to create.
- Reason: I must not write under `modules/**` or `tests/**`, which belong to other owners, and the same applies to other agents' top-level paths. Per `docs/agents.md`, the owners create their own.
- The build works without them. I proved that, because all runs passed while they were absent.
- Placeholders the orchestrator should create as a recorded exception, each with only a `.gitkeep`:
  - `modules/{core,hadoop,entity-resolution,spark,storage,rag,services}/src/main/scala` and `.../src/test/scala` (14 directories)
  - `datasets`
  - `experiments`
  - `load-tests`
  - `infra/terraform`
  - `scripts/deploy`, `scripts/smoke`, `scripts/reproduce`, `scripts/cleanup`
  - `reports/deployments`, `reports/releases`, `reports/dependency-updates`
  - `docs/incidents`, `docs/final-report`, `docs/diagrams`, `docs/demo`
- `tests` already exists and is untouched. `packaging/` and a compose file were not needed.

8. BLOCKED-ON: none.

9. RISKS AND FOLLOW-UPS
- Decision for the human or factory-engineer: if sbt 2 is wanted later, the runner path-with-spaces defect needs fixing first. The workaround would be a config file (`.sbtopts` with `--server`) or a hook-compatible command. I did not add a `.sbtopts`, because it is not in my owned list.
- `scalafmtCheckAll` and `scalafmtSbtCheck` cover the sbt files and `project/*.scala`. Module sources are formatted-checked as soon as they exist.
- A dependency-updater note: the Spark line moves in lockstep with Hadoop and with the Scala LTS choice (see risk 2).
- A later `sbt check` will pass only while test names needing AWS are excluded from `test`. I added no AWS exclusion filter. test-engineer must keep AWS-dependent tests out of `check`, for example in an integration configuration that I would add on request.
