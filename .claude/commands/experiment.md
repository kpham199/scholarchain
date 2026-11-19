---
description: Run a manifest-defined ScholarChain data-scale, elasticity or evaluation experiment via experiment-engineer
argument-hint: <experiment-manifest-path> <environment> [approval-reference]
---

# /experiment

Responsible agent: `experiment-engineer`
Lifecycle stages: 15 (data and elasticity experiments) and 16 (evaluation)
Arguments: $ARGUMENTS

You are the orchestrator. Do not run experiments yourself. Check the gates, then route the work.

## Gates (all must pass before experiment-engineer is invoked)

1. **G1 Manifest exists:** the manifest is under `experiments/` or `load-tests/`. It states the hypothesis, dataset version, commit, parameters, environment, repetitions, metrics, and expected cost.
2. **G2 Production code unchanged:** the experiment uses a committed production commit on which `sbt check` passed. Any code change the experiment needs goes to its owner first.
3. **G3 Scale and cost approval:** for any environment other than `local`, or any run that creates or resizes clusters or capacity, a recorded human approval covers the size, duration, and cost. Cloud execution is routed to deploy-engineer through approved scripts, not run by experiment-engineer.
4. **G4 Raw outputs kept:** the run writes raw outputs to a new versioned location next to the manifest. Results without raw outputs are not reported.

If any gate fails, do not invoke experiment-engineer. Report `BLOCKED-ON`, naming the failed gate and its owner.

## Routing

Invoke experiment-engineer with the manifest path, the environment, and the approval reference. For cloud runs, experiment-engineer prepares the run and returns, and you then route execution to deploy-engineer using `/run-pipeline`-style gates.

## After

- Results go to documentation-engineer only with their raw-output paths and manifests.
- The human accepts or rejects the results.
