# Phase 17 overnight report (2026-11-29, written by the orchestrator)

1. **Task 1 (prep script): DONE, NOT RUN.** `scripts/deploy/run-prep.ps1` (sha256 `d4e0e057…`) runs steps 1-7a of `prep-commands.md`. It parses with 0 errors and passed two code-review rounds (last fixes not re-reviewed). It is not at `scripts/prep/`, because `docs/agents.md` binds no owner there. Run `-DryRun` first.
2. **It refuses without three values from you.** `scholarchain-defaults.json` has no embedding model, no embedding dimensions and no generation model, and the script never guesses. Pass `-EmbeddingModelId`, `-EmbeddingDimensions` and `-GenerationModelId` (the last only warns if missing).
3. **Task 2 (first docker build): PASSED.** At HEAD `b1f1055`, `sbt services/Docker/stage storage/Docker/stage` succeeded (rc 0, 34 s of sbt time). Both `docker build` runs succeeded, and `docker image inspect` matches the image contract on every point: entrypoint, user 1001:0, port 8080 for query-api only, no default arguments, and a revision label equal to HEAD. Nothing was pushed.
4. **One oddity:** the first query-api build wrote only to the build cache and loaded no image. Re-running the identical command loaded it. Not diagnosed (`needs-human.md` item 21).
5. **Task 3 (graph-fixture rerun): REFUSED, nothing ran.** The runner exited 3 after all other checks passed. It refused because 38 evidence files you committed changed since the approved commit `94cc5d7`, and because this session's own `progress.md` edit was an uncommitted tracked change.
6. **To run Task 3:** commit everything, set the manifest's `approved_commit` to that HEAD, re-record the approval, commit only those two files, then give the run order with nothing else modified (`needs-human.md` item 18). The memory state before the attempt: free commit space 10.9 GB, pagefile 5.6 GB in use, no java process, C: 341 GB free.
7. **Nothing failed in a run.** No AWS call, no provider call, no key read, no commit, no terraform command was made. No second sbt ran at the same time, and C: never dropped below 330 GB.
8. **Needs you** (`needs-human.md` items 14-21, plus the earlier 1-13):
   - Decide the model values for the script.
   - Re-approve the Group 2 manifest before any rerun.
   - Clean up `modules/spark/hs_err_pid35076.log`, and handle the long `checkpoints/` paths under `run2-*` and `run3-*` in `docs/agent-runs/phase-16/graph-fixture-runs/`.
   - Ratify the two PROPOSED rows in `docs/agents.md` section 7 (the new prep script needs a row too).
   - Keep the machine plugged in and Roblox Studio closed before the next experiment run.
9. **Paths to stage:**
```
git add scripts/deploy/run-prep.ps1
git add docs/agent-runs/phase-17/overnight-report.md docs/agent-runs/phase-17/progress.md docs/agent-runs/phase-17/needs-human.md
git add docs/agent-runs/phase-17/logs/task2-sbt-docker-stage.txt docs/agent-runs/phase-17/logs/task2-docker-build-query-api-attempt1.txt docs/agent-runs/phase-17/logs/task2-docker-build-query-api-attempt2.txt docs/agent-runs/phase-17/logs/task2-docker-build-loader.txt docs/agent-runs/phase-17/logs/task2-inspect-query-api.json.txt docs/agent-runs/phase-17/logs/task2-inspect-loader.json.txt
```
