---
description: Open and diagnose a ScholarChain incident with incident-responder (read-only diagnosis; actions need approval)
argument-hint: <environment> <symptom summary>
---

# /incident

Responsible agent: `incident-responder`
Lifecycle stage: I (incident response)
Arguments: $ARGUMENTS

You are the orchestrator. Route the incident. Do not diagnose or repair it yourself.

## Gates

1. **G1 Environment named:** the environment is one of the approved environments in `docs/agents.md`. If it is not, stop and ask the human.
2. **G2 Read-only first:** the first invocation is for diagnosis only. incident-responder opens the record under `docs/incidents/` and inspects without changing state.
3. **G3 No destructive action:** data deletion, data repair, schema changes, scale changes, and Terraform apply are not part of this command. Each one goes to the human as `BLOCKED-ON`.
4. **G4 Recovery needs approval:** any rollback or bounded recovery goes through `/rollback` with a recorded human approval.

## Routing

Invoke incident-responder with the environment, the symptoms, the detection time, and any evidence you already have, such as the smoke-test output or the failing command.

## After

- Present the diagnosis and the recommended action to the human.
- Route fixes to their owners from `docs/agents.md`. Each fix follows the normal path: owner implements, `sbt check` passes, code-reviewer reviews, the human approves, and `/deploy` releases it.
