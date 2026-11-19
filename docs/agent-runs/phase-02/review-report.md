# Phase 2: code-reviewer report (verbatim)

Filed by the orchestrator at the human's direction. The text below the rule is the reviewer's final report, unedited. The harness noted an instruction-shaped match (`settings-json`) because the report names `.claude/settings.json` in the .gitignore check; it contains no instructions to act on.

---

STATUS: COMPLETE
REQUEST: Read-only review of the ScholarChain Phase 2 build (build.sbt, project/*, .scalafmt.conf, .gitignore, placeholder dirs) against CLAUDE.md, docs/agents.md and .claude/hooks/verify-tests-ran.sh.
VERDICT: APPROVE (no BLOCKING or MAJOR findings; the MINOR items are non-gating. Nothing was executed, so the build itself is unproven. See UNVERIFIED.)

Checks 1-11 against your list:
1. Module edges (build.sbt:31-91). All seven edges match the CLAUDE.md table exactly.
   - core has none, hadoop->core, entityResolution->core, spark->core+entityResolution, storage->core, rag->core+storage, services->core+rag+storage.
   - There are no cycles and nothing depends on services.
   - core has only uPickle. No Hadoop, Spark, AWS or HTTP library appears in core, rag or storage.
   - The Hadoop and Spark libraries sit only in hadoop and spark. No HTTP library is declared anywhere (build.sbt:73-74).
2. Versions (Dependencies.scala:14-22).
   - Every version is a literal, with no latest, no `+` and no ranges.
   - The exceptions are documented and justified at Dependencies.scala:8-12 and plugins.sbt:1-2. They are sbt.version in build.properties, the plugin versions in plugins.sbt, and the scalafmt version in .scalafmt.conf:1.
   - The Docker base image tag is in the ledger.
3. Libraries and scoping.
   - uPickle is the only JSON library. ScalaTest is the only test framework, scoped Test (Dependencies.scala:43).
   - Spark and Hadoop are Provided, so they are excluded from the fat jars but still on the test classpath. logback is Runtime.
   - The scala-xml_3 exclusion on the spark module (build.sbt:55) is a reasoned fix for a Scala 2.13 / Scala 3 clash.
4. check alias (build.sbt:107-111). It runs scalafmtCheckAll, scalafmtSbtCheck, Test/compile, test, contractTest and then markTestRun last.
   - It is not weakened, and it needs no Docker or AWS. dockerLocal is separate (build.sbt:115).
   - It should pass with zero tests. sbt reports "No tests to run" as success, and testOnly with no matching class also succeeds.
5. markTestRun (build.sbt:98-101).
   - It writes no file and does not reference the marker path. Only prose comments mention the marker.
   - It cannot forge the marker. The hook writes the marker itself and requires `[success]` with no `[error]` in the output (hook lines 102-103).
   - A failing test aborts the alias before markTestRun runs.
6. Secrets and cloud. None found. build.sbt:3 says it reads no environment variables, and that is true. There are no endpoints, no AWS references and no deployment procedures.
7. .gitignore.
   - It ignores `.claude/.last-test-run`, `.claude/.last-test-run.tmp.*`, `.claude/settings.local.json`, `target/`, `.env*`, `*.tfstate*`, `.terraform/` and `*.tfplan`.
   - It does not ignore settings.json, agents, hooks, commands, .mcp.json or `*.example`. The `!*.example` rule is fine.
   - I could not run `git diff HEAD`, so I read the final file rather than the diff.
8. Packaging (Dependencies.scala:24-28, build.sbt:76-85).
   - The Java base image is pinned to a tag (`eclipse-temurin:17.0.21_9-jre`). The Docker user is `scholarchain`, non-root. Memory is `-J-XX:MaxRAMPercentage=75.0`, with no absolute -Xmx.
   - dockerLocal and packageJobs are defined. packageJobs builds the hadoop and spark assemblies.
9. No application logic and no test sources. A search of modules, datasets, experiments, load-tests, infra, scripts and reports found no .scala, .java, .tf, .sh, .md, .json, .yaml or .conf files.
10. All 29 placeholder directories contain only `.gitkeep`. The modules/*/target and project/target directories are build output and are git-ignored.
11. Ownership. See the ownership audit.

FINDINGS
- MINOR: Dependencies.scala:15-21. Column alignment may fail scalafmt. `.scalafmt.conf` sets `align.preset = more`, and `javaBaseImage` is longer than the other names, so the `=` and comment columns are not aligned across the block. If scalafmtSbtCheck covers project/*.scala (it should), check could fail on this file. Owner: build-engineer. Fix by running `sbt fmt`.
- MINOR: build.sbt:95-101. The comment says "the task graph runs the tests first". In fact `(Test / test).all(...)` runs every module's tests a second time after the earlier `test` and `contractTest` steps. That is harmless, only slower. The log text "formatting, compilation and all tests passed" overstates what this task checks, since it runs only tests. Owner: build-engineer. Correct the comment and message.
- MINOR: build.sbt:22-29. `case _ => MergeStrategy.first` silently hides duplicate-class conflicts in the fat jars. Prefer an explicit strategy per path, or `deduplicate`. Owner: build-engineer.
- MINOR: Dependencies.scala:21. The base image is pinned by tag, not by digest, so it is not fully immutable. Digest pinning is optional hardening. Owner: build-engineer.
- MINOR (ownership gap, not a build defect): the matrix gives dependency-updater only the values in `project/Dependencies.scala`. The sbt version, the plugin versions in plugins.sbt and the scalafmt version in `.scalafmt.conf` have no update owner. Route this to factory-engineer for a matrix amendment, via the orchestrator.
- NIT: hadoop has only `hadoop-client-api` (Dependencies.scala:39). That is fine for compiling. Local MapReduce tests will need a runtime jar, so hadoop-engineer will have to ask for one to be added to the ledger.
- NIT: the project version `0.1.0-SNAPSHOT` (build.sbt:7) sits outside the ledger. It is not a dependency version, so this is acceptable.

UNVERIFIED (I have no shell and ran nothing)
- Whether `sbt check` actually passes. Run `sbt check` from the repository root. The hook must record the marker from the real output.
- Whether the pinned versions exist: sbt 1.13.1, Scala 3.3.9, uPickle 4.4.3, ScalaTest 3.2.20, Spark 4.1.4, hadoop-client-api 3.4.3, logback 1.5.38, sbt-scalafmt 2.6.2, sbt-assembly 2.5.0, sbt-native-packager 1.13.0, scalafmt 3.11.5, and the image tag eclipse-temurin:17.0.21_9-jre. `sbt check` resolves everything except the image tag. Check the tag with `docker manifest inspect eclipse-temurin:17.0.21_9-jre`.
- Formatting of Dependencies.scala: `sbt scalafmtSbtCheck scalafmtCheckAll`.
- Packaging: `sbt dockerLocal` (needs Docker) and `sbt packageJobs`.
- The .gitignore change against HEAD: `git diff HEAD -- .gitignore`.

OWNERSHIP AUDIT
- build.sbt: build-engineer, owner build-engineer. OK.
- project/build.properties, project/plugins.sbt, project/Dependencies.scala: build-engineer, owner build-engineer. The structure is build-engineer's and the version values are dependency-updater's. OK.
- .scalafmt.conf: build-engineer, owner build-engineer. OK.
- .gitignore: build-engineer, owner build-engineer. OK.
- The `.gitkeep` files are the orchestrator-recorded empty-directory exception. They sit under paths with other owners:
  - modules/* belongs to the module owners.
  - datasets/ to dataset-engineer.
  - experiments/ and load-tests/ to experiment-engineer.
  - infra/terraform/ and scripts/* to infra-engineer.
  - reports/deployments and reports/releases to deploy-engineer.
  - reports/dependency-updates to dependency-updater.
  - docs/incidents to incident-responder.
  - docs/final-report, docs/diagrams and docs/demo to documentation-engineer.
  These are acceptable only under that recorded exception.
- No other mismatch found. Nothing in .claude, docs/agents.md or CLAUDE.md was changed.

ROUTED OUT / BLOCKED-ON
- The update-ownership gap for plugin, sbt and scalafmt versions goes to factory-engineer (a matrix amendment, human ratification required).
- Everything else goes to build-engineer.

Verdict: APPROVE
