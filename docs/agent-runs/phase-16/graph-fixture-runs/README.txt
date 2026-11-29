Run 1 of the approved graph-fixture experiment FAILED at the fixture-writer step (exit 1, about 86 s). It is filed unedited, as a failed run must not be discarded. Run 2 was not run (stopped per order). No MATCH / MISMATCH / MISSING / UNEXPECTED / NOT_COMPARED counts exist.
Failure: sbt received `sparkAnalytics\Test\runMain ...` (backslashes in the sbt command) and answered `Not a valid command: sparkAnalytics`. Cause (Git Bash argument conversion of an argument that contains a Windows path) is stated in docs/agent-runs/phase-17/progress.md.
Approval: docs/agent-runs/phase-16/human-gate.md:10, manifest sha256 c48516d2e0af43a8cbc198cd3d07a67ea7f4d14c0f0886f2a220ae5a8926fd95, HEAD 4ac9249.
Fixed afterwards (Phase 17, 2026-11-28): the run_sbt change in experiments/phase16-graph-fixture/run-graph-fixture.sh. The manifest pin (script_sha256) changed, so a rerun needs a fresh APPROVED-EXPERIMENT hash.

Directory numbers run1 to run4 are the order in which the directories were copied here. They are not the runner's attempt counter. Mapping of directory to attempt:
run1-FAILED-* : attempt 1, failed at the fixture writer, exit 1, sbt command mangled by Git Bash path conversion.
run2-SUCCEEDED-* : attempt 2, succeeded, 456 s, 82 MATCH.
run3-TIMED_OUT-* : attempt 3, timed out at the 45-minute limit, exit 124, no derived tables.
run4-FAILED-* : attempt 4, FAILED, exit 1, 212 s (07:19:48Z to 07:23:20Z), no derived tables. The pipeline JVM aborted: "There is insufficient memory for the Java Runtime Environment to continue ... The paging file is too small for this operation to complete (DOS error 1455)". Filed raw/, manifest.txt, run-record.json and run.log only; no checkpoints/ or fixture-input/.
