Phase 2: build-engineer creates the ScholarChain sbt multi-project build and repository skeleton.

You are the orchestrator in a fresh session. Use the build-engineer subagent for all build files. Subagents never call each other; you route. Do not commit or push (the human commits). Do not weaken or edit any hook.

CONTEXT
- Windows; hooks run in Git Bash. Installed: Microsoft OpenJDK 17.0.21.1 and the sbt RUNNER 2.1.0. The runner only launches whatever sbt version project/build.properties declares. Docker, uv and the AWS CLI are NOT installed, and C: disk space is tight. Nothing in this phase may need Docker, AWS or large downloads.
- The Stop hook (.claude/hooks/verify-tests-ran.sh) blocks ending the session while source files are modified until a real `sbt check` has succeeded and written .claude/.last-test-run. There is no BLOCKED-ON exit. Read that hook (read-only; factory-engineer owns it) and make markTestRun write exactly what it expects. If the two cannot be made compatible, return STATUS: BLOCKED-ON factory-engineer with evidence. Do not edit the hook.
- STATUS values: COMPLETE | BLOCKED-ON | FAILED.

REQUIRED PROJECTS
core, hadoop, entityResolution, sparkAnalytics, storage, rag, services. The dependency graph must have no cycles.

REQUIRED PRINCIPLES
- Scala 3 everywhere. Use the Hadoop and Spark Java or DataFrame APIs where that avoids unsupported Scala binary assumptions.
- Pin every dependency and plugin version in ONE ledger: project/Dependencies.scala. build-engineer owns its structure; the dependency-updater agent owns the version values later. No floating or "latest" versions. Pick versions that really resolve; prove it by compiling.
- sbt version: pin it in project/build.properties. The installed runner is 2.1.0, but many plugins target sbt 1.x. Choose the sbt version deliberately: the latest stable 1.x unless every plugin you need (scalafmt, packaging) supports 2.x. State the choice and the reason in the report.
- One JSON library for the whole codebase (prefer uPickle unless a documented compatibility problem requires another). One test framework (ScalaTest or MUnit), used consistently.
- Hadoop and Spark dependencies are Provided when the runtime supplies them. Test-only libraries are Test scope. The logging implementation is Runtime scope.
- scalafmt with the Scala 3 dialect.
- markTestRun task: updates .claude/.last-test-run only after tests pass.
- Aliases: fmt, check, packageJobs, dockerLocal.
- check runs: format check, compile, tests, contract tests that need no AWS, then markTestRun. check must NOT depend on Docker or AWS.
- dockerLocal and packageJobs must be defined and documented, but do not run dockerLocal (Docker is not installed). Container images (defined, not built) use a pinned Java runtime, a non-root user and percentage-based memory limits.
- Build behavior may depend only on explicitly documented environment variables. No secrets, cloud endpoints or deployment procedures in the build definition.

TESTS
Do not create test source files (tests/** belongs to test-engineer). `sbt check` and markTestRun must succeed with zero tests present and must still write the marker only after the test task passes. Demonstrate this.

CREATE
- build.sbt, project/build.properties, project/plugins.sbt, project/Dependencies.scala, .scalafmt.conf
- .gitignore including at least: .claude/.last-test-run, .claude/.last-test-run.tmp.*, .claude/settings.local.json, target/, project/target/, .env*, *.tfstate*, *.tfstate.backup, IDE and OS junk. Do NOT ignore .claude/settings.json, agents, hooks, commands or .mcp.json.
- A local compose file only if justified (emulators or test dependencies only).
- Empty module source roots and the empty required top-level directories from the approved ownership map (docs/agents.md). Add a .gitkeep to each empty directory and put nothing else in them. These paths belong to other agents. If build-engineer's rules block creating them, it returns BLOCKED-ON with the list, and you may create only the empty directories with .gitkeep yourself, recorded as an exception in human-gate.md.
- No application logic anywhere.

VERIFY (in Git Bash, clean state)
1. `sbt Test/compile` succeeds.
2. `sbt check` succeeds and .claude/.last-test-run exists afterward.
3. `git check-ignore -v .claude/.last-test-run` shows it ignored.
4. `git status -sb` shows no unexpected files (target/ not listed).
If the Stop hook blocks you, fix the cause by running a real `sbt check`. Never fake the marker.

BUILD-ENGINEER REPORT MUST INCLUDE
Complete version ledger, module dependency graph, environment input surface, packaging choices, the sbt version decision, any compatibility risk involving Scala 3, Hadoop, Spark or sbt, and exactly how markTestRun matches the Stop hook.

AFTER build-engineer returns COMPLETE
1. Invoke code-reviewer (read-only) on the build files. It must return APPROVE. If not, route the findings back to build-engineer and record docs/agent-runs/phase-02/repair-01.md.
2. Save build-engineer's report verbatim to docs/agent-runs/phase-02/agent-report.md and the reviewer's to review-report.md. Write these evidence files as the orchestrator at my direction.
3. Draft docs/agent-runs/phase-02/human-gate.md for me to read and sign: decision, disclosures (including any exception above and the Stop-hook 9-block cap), and the gate checklist unsigned:
   - no application logic is present
   - sbt Test/compile succeeds
   - sbt check has a stable definition
   - module graph has no cycles
   - dependency versions appear in one ledger
   - code review returned APPROVE
4. Do not commit. Finish with `git status -sb` and the exact list of files I should stage by explicit path (never git add -A).