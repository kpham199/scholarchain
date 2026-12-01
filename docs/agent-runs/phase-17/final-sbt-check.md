# Final `sbt clean check` (2026-11-30)

Run by the orchestrator: `sbt clean`, then `bash .claude/hooks/verify-tests-ran.sh run` (which runs `sbt check`), started 19:03 local on commit `cce9306`, finished 19:33 (total 1,406 s).

**Result: passed.** Last line of sbt: `markTestRun: formatting, compilation and all tests passed.` Ten test summaries, totalling 2,184 succeeded, 0 failed, 2 canceled, 7 ignored, 4 pending (the last project alone: 512 succeeded). No `[error]` and no `FAILED` line in the output. The intermittent Spark `PipelineSpec` hang (README limitations) did not recur in this run; it did occur once earlier the same evening (a run stopped after more than 13 minutes with the JVMs idle and rerun once, which passed all tests).

**The Stop-hook marker was not written**, for a different reason: the hook reported "source files changed during the run; no marker written". Commits were made while the check ran (two pointer READMEs and the release manifest, all under `docs/agent-runs/`). The test gates themselves finished clean. The earlier run of the same evening (on the same source) also ended with `formatting, compilation and all tests passed` (its last project: 512 succeeded, 0 failed; I did not total the others) but also wrote no marker, because of the teardown commit made during it. No marker exists for the final HEAD; do not read this file as one.

Two source commits of this evening were checked only by this run and by targeted tests: `1fef90d` and `67701af` (storage and build changes), plus the scalafmt alignment in `build.sbt` (`6eb5d86`). The `deploy.sh` scan-gate fix has an offline test (`scripts/deploy/test-deploy-scan-gate.sh`, 7 cases) that `sbt check` does not run.
