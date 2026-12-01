# Phase 15: data and elasticity experiments (pointer)

Phase 15 (data and elasticity experiments) was **not executed live**. This folder holds no run files of its own; it only points to the status records.

Status per experiment: [`../phase-17/phase15-16-status.md`](../phase-17/phase15-16-status.md) (written 2026-11-28; its update note supersedes the rows for A, F and G4), with the current statuses in [`../../results.md`](../../results.md) and [`../phase-17/spec-feasibility.md`](../phase-17/spec-feasibility.md).

| Experiment | Status (from those files) |
|---|---|
| A: Hadoop and Spark baseline | local-mode substitute built as an `approval: draft` manifest (`experiments/phase15-a-local-baseline/`); it is not EMR and was not run. The EMR run is blocked |
| B: burst | not built |
| C: embedding backlog | not built |
| D: query load and elasticity | built (`load-tests/experiment-d/`, `approval: draft`), **not run** |
| E: retrieval modes | not built |
| F: failure and recovery | behaviour tests against fakes only, a draft (`experiments/phase15-f-failure-behaviour/`), not run; no dead-letter queue or recovery time exists |

EMR is blocked by an organization policy: evidence is in [`../phase-17/needs-human.md`](../phase-17/needs-human.md) item 22 and `../phase-17/logs/emr-describe-release-label.txt`.

Because Experiment D was not run, no scale-out or scale-in event was measured (an inference from the status above, not a separate measurement).
