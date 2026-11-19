---
description: Run the approved ScholarChain reproduction pipeline (Hadoop, entity resolution, Spark, loaders) in an approved environment via deploy-engineer
argument-hint: <environment> <dataset-id@version> <commit> [approval-reference]
---

# /run-pipeline

Responsible agent: `deploy-engineer`
Lifecycle stages: 13 (reproducible automation scripts, authored by infra-engineer) and 14 (execution)
Arguments: $ARGUMENTS

You are the orchestrator. Do not run the pipeline yourself. Check the gates, then route the work.

## Gates (all must pass before deploy-engineer is invoked)

1. **G1 Approved environment:** the environment is listed in `docs/agents.md`.
2. **G2 Human approval for cloud runs:** for any environment other than `local`, a recorded human approval names the environment, the commit, the dataset version, the cluster size, and the estimated cost. A cluster size or scale change beyond what was approved is denied.
3. **G3 Pinned inputs:** the dataset ID and version exist in the dataset manifest under `datasets/`, with a checksum and license record.
4. **G4 Tested commit:** `sbt check` passed on the commit, with evidence from a run record.
5. **G5 Approved script:** the reproduction script is under the infra-engineer script paths, committed, and unmodified in the working tree.
6. **G6 Non-destructive outputs:** the run writes to a new, versioned output location and does not overwrite or delete existing data.

If any gate fails, do not invoke deploy-engineer. Report `BLOCKED-ON`, naming the failed gate and its owner.

## Routing

Invoke deploy-engineer with the environment, the dataset version, the commit, the approval reference, and the exact script path. deploy-engineer runs the script and writes an execution report. The report records every stage's provenance: input version, commit, parameters, output location, and counters.

## After

- If the run fails, run `/incident` for cloud environments. For `local`, route to the owner of the failing stage.
- Hand the execution report to the human.
