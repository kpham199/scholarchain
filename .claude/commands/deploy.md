---
description: Route an approved ScholarChain deployment to deploy-engineer (approved scripts, approved environment, recorded human approval)
argument-hint: <environment> <commit> <approval-reference>
---

# /deploy

Responsible agent: `deploy-engineer`
Lifecycle stage: 14 (deployment after human approval)
Arguments: $ARGUMENTS

You are the orchestrator. Do not deploy anything yourself. Check the gates, then route the work.

## Gates (all must pass before deploy-engineer is invoked)

1. **G1 Human approval:** the arguments include an approval reference. The approval is recorded and names this environment, this commit, and the scripts to run. If it is missing, stop and ask the human.
2. **G2 Approved environment:** the environment is listed in the approved environments section of `docs/agents.md`.
3. **G3 Infrastructure applied by the human:** any Terraform plan this deployment needs was produced by infra-engineer and applied by the human. No agent applies.
4. **G4 Tested commit:** `sbt check` passed on the commit being deployed, with evidence from a run record.
5. **G5 Reviewed:** a code-reviewer report for the commit has no `BLOCKING` findings.
6. **G6 Approved scripts:** the deployment and smoke scripts are under the infra-engineer script paths, committed, and unmodified in the working tree.

If any gate fails, do not invoke deploy-engineer. Report `BLOCKED-ON`, naming the failed gate and its owner.

## Routing

Invoke deploy-engineer with the environment, the commit, the approval reference, and the exact script paths. deploy-engineer runs the deployment script, then the smoke script, and writes the execution report and release record.

## After

- If the smoke test fails, run `/incident` for that environment. Do not retry or hand-patch.
- Hand the execution report to the human, who decides whether to accept the deployment.
