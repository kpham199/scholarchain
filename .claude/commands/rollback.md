---
description: Route an approved rollback or bounded recovery for an open ScholarChain incident to incident-responder
argument-hint: <incident-record-path> <target-release-or-commit> <approval-reference>
---

# /rollback

Responsible agent: `incident-responder`
Lifecycle stage: I (incident response)
Arguments: $ARGUMENTS

You are the orchestrator. Do not roll anything back yourself. Check the gates, then route the work.

## Gates (all must pass before incident-responder acts)

1. **G1 Open incident:** an incident record exists under `docs/incidents/`, and it contains a diagnosis that recommends this rollback.
2. **G2 Human approval:** a recorded human approval names this incident, this environment, and the target release or commit.
3. **G3 Approved script:** the rollback runs through an approved, committed rollback script under the infra-engineer script paths, unmodified in the working tree.
4. **G4 Bounded:** the rollback does not change schemas, does not delete, truncate, or overwrite stored data, and does not apply Terraform. Anything beyond this goes back to the human as `BLOCKED-ON`.
5. **G5 Target known-good:** the target release has a release record showing a passing smoke test.

If any gate fails, do not invoke incident-responder for the action. You may still route it for read-only diagnosis. Report `BLOCKED-ON`, naming the failed gate.

## Routing

Invoke incident-responder with the incident record, the target, the approval reference, and the script path. incident-responder runs the script, re-runs the smoke script, and updates the incident record.

## After

- Route root-cause fixes to the owning agents from `docs/agents.md`.
- The human closes the incident.
