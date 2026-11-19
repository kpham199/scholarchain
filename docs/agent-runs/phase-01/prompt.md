Use the factory-engineer agent to create the complete ScholarChain agent system.

HUMAN-RATIFIED INPUTS (these replace "the authority matrix in the course project specification", which you cannot see; docs/agents.md does not exist yet). If anything here is ambiguous or contradictory, stop and return BLOCKED-ON instead of guessing.

A. Initial authority matrix (ratified by the human for this phase)

| Agent | Owns | Must not |
|---|---|---|
| factory-engineer | CLAUDE.md, docs/agents.md, .claude/agents/*, .claude/hooks/*, .claude/commands/*, .claude/settings.json, .mcp.json | any application, data, build, infra, or deploy work |
| build-engineer | build.sbt, project/*, .scalafmt.conf, local compose files, packaging, .gitignore | app source, version-only maintenance, Terraform, deployment |
| domain-engineer | modules/core/** (shared records, stable IDs, serialization and config contracts) | dataset retrieval, distributed jobs, storage adapters, routes, infra |
| dataset-engineer | datasets/** (manifest, scripts, schemas, samples, license records) | Hadoop/Spark analytics, entity-match policy |
| hadoop-engineer | modules/hadoop/** | Spark jobs, storage clients, service APIs |
| entity-resolution-engineer | modules/entity-resolution/** | graph analytics, API synthesis, infra |
| spark-engineer | modules/spark/** | Hadoop parser, runtime API, Terraform |
| storage-engineer | modules/storage/** (S3, Neptune, DynamoDB, S3 Vectors, optional OpenSearch) | Terraform, answer synthesis, HTTP routes |
| rag-engineer | modules/rag/** (query plans, retrieval fusion, evidence bundles, prompts, claim verification) | HTTP transport, cloud deployment, dataset acquisition |
| service-engineer | modules/services/** | Hadoop/Spark algorithms, Terraform, agent constitution |
| test-engineer | tests/** and designated test trees | production implementation |
| code-reviewer | review reports only | any write or edit (NO Write or Edit tools) |
| infra-engineer | infra/terraform/**, deployment/smoke/reproduction/cleanup scripts, optional GitHub workflows | terraform apply, live deployment, application source |
| deploy-engineer | deployment execution reports and release records | authoring Terraform or deployment scripts |
| experiment-engineer | experiments/**, load-tests/**, manifests, raw result collectors | altering production algorithms |
| documentation-engineer | README.md, docs/** except docs/agents.md, docs/agent-runs/**, docs/incidents/**; final report, diagrams, demo script | inventing results, changing implementation |
| incident-responder | docs/incidents/**, diagnosis reports, approved rollback/bounded recovery | schema changes, destructive data repair, infra authorship |
| dependency-updater | version values in the dependency ledger, update reports | build structure, features, major upgrades without approval |

Control rules: one owner per artifact class; subagents never call each other (all routing passes through the orchestrator); reviewers have no write tools; infra authors never apply; deploy operators never author scripts; tests must run before an agent reports implementation complete; blocked agents return BLOCKED-ON with evidence and the required owner; no agent approves its own work.

B. Lifecycle stages for the routing table in docs/agents.md (each needs exactly one owner)
0 seed/constitution; 1 control plane; 2 sbt build and skeleton; 3 dataset manifest and data contracts; 4 Hadoop MapReduce pipeline; 5 entity resolution and gold set; 6 Spark temporal coauthorship graph and analytics; 7 store adapters and loaders; 8 embeddings and S3 Vectors; 9 runtime agentic workflow (Graph-RAG); 10 REST microservices; 11 adversarial tests and review; 12 Terraform (plan only); 13 reproducible automation scripts; 14 deployment after human approval; 15 data and elasticity experiments; 16 evaluation; 17 documentation, final report, release. Also include dependency maintenance and incident response as stages.

C. Required hook and permission behavior
- Deny terraform apply and terraform destroy.
- Deny git force push (all forms).
- Deny reading secrets, .env files, and credential files.
- Deny destructive AWS CLI commands for S3 (including bucket deletion and recursive deletion such as rm --recursive or s3 rb --force), DynamoDB (delete-table), Neptune (delete cluster/instance), S3 Vectors (delete bucket/index), ECR (delete repository/images), KMS (schedule key deletion), and EMR (unreviewed terminate-clusters and large scale-out).
- A PostToolUse hook formats Scala files after edits.
- The Stop hook must REFUSE COMPLETION after any source change unless a current test run exists: a test marker at .claude/.last-test-run that is stale relative to the newest source change means the Stop hook blocks and states the exact test command to run. (This is stricter than "block while tests fail".) The marker should be written only after a successful test command is observed, and the design should resist an agent satisfying it by merely touching the file; document any residual limits honestly. The hook must work even though build.sbt does not exist yet (Phase 2 creates it): it must still fire for a modified Scala file and name the test command. Note that .gitignore is owned by build-engineer, so list ".claude/.last-test-run" as a handoff item for Phase 2 rather than editing .gitignore.
- All hook error messages must be actionable (what was blocked, why, and what to do instead).
- Required hook files: guard-dangerous.sh, format-scala.sh, verify-tests-ran.sh, validate-agent-files.sh.
- Required commands: deploy, rollback, incident, run-pipeline, experiment.

D. Environment constraints
- Humans develop on Windows with native PowerShell, running hooks through Git Bash. In .claude/settings.json invoke hooks as "bash <path>" so they work there. Hooks must not depend on jq or on any tool not guaranteed to exist; use bash builtins, grep, and sed, and make the dangerous-command guard fail closed.
- Executable bits: you may run chmod +x on scripts under .claude/hooks/ only. The human will also run git update-index --chmod=+x after staging, because Windows does not preserve the bit.

E. Narrow Bash allowances granted by the human for this phase only
- chmod +x on files under .claude/hooks/.
- Read-only validation commands: bash -n <file>, and a JSON parse check for each JSON file using whatever parser is available in this environment (report which one you used).
- If your own seed rules forbid any of these, do not work around them: return BLOCKED-ON naming what is needed and why.

F. Bootstrap exception
docs/agent-runs/README.md is normally owned by documentation-engineer. For Phase 1 only, the human authorizes you to author it so the evidence format exists. Record this exception in your report. After Phase 1, documentation-engineer owns it. If you cannot do it under your own rules, return BLOCKED-ON and the human will handle it and disclose it.

Create:

1. CLAUDE.md
- Identify ScholarChain as a Scala 3, Hadoop, Spark, AWS, Graph-RAG project.
- Define module dependency boundaries.
- Define sbt check as the repository definition of done.
- State the one-owner-per-artifact rule.
- Require feature tests for every behavior change.
- Require provenance for every data transformation and runtime claim.
- Require secrets only through Secrets Manager or approved local placeholders.
- Require all AWS infrastructure through Terraform.
- Forbid direct cloud-console mutation as an implementation path.
- Import docs/agents.md.

2. docs/agents.md
- Transcribe the complete artifact ownership table (section A) for all 18 agents.
- Add a lifecycle-to-agent routing table (section B).
- Add escalation rules for constitutional changes, data destruction, security changes, Terraform apply, deployment, expensive scale changes, and ambiguous ownership.
- State that subagents do not invoke one another and that all routing passes through the orchestrator.

3. All remaining .claude/agents/*.md files (the 17 agents other than factory-engineer)
- Use precise routing descriptions in the vocabulary of this project.
- Use the narrowest practical tools field. No agent may omit the tools field.
- Give code-reviewer no Edit or Write tool.
- Give infra-engineer authoring and read-only cloud inspection tools but no apply or live deployment authority.
- Give deploy-engineer execution authority only through approved scripts and approved environments.
- Give test-engineer write access only to test territories.
- Require each agent to decline and route out-of-scope work.
- Include a structured report contract.

4. .claude/settings.json and hooks
- PostToolUse formatter for Scala writes.
- PreToolUse dangerous-command guard.
- Stop hook requiring current tests after source changes.
- Agent-file validation hook or script.
- Explicit allow and deny lists implementing section C.
- Deny reads of secrets and .env files.
- Deny terraform apply and destroy.
- Deny force push.
- Deny destructive S3, DynamoDB, Neptune, S3 Vectors, ECR, KMS, and EMR commands.

5. .mcp.json
- GitHub access.
- AWS API inspection with no unrestricted write authority.
- Terraform documentation or provider inspection.
- AWS documentation access where available.
- Document every server's trust boundary and environment variables. Use placeholders only; never write real tokens.

6. .claude/commands
- deploy, rollback, incident, run-pipeline, and experiment commands.
- Every command must name the responsible agent and gates.

7. docs/agent-runs/README.md (see section F)
- Define the phase evidence format.
- State that hidden model reasoning is not stored.

Do not create build files or application source. Do not create docs/agent-runs/phase-01 evidence files, and do not commit.

Validate every JSON file with a parser, every shell script with bash -n, all hook executable bits, all agent frontmatter, unique agent names, ownership completeness, routing collisions, routing orphans, and reviewer tool fences. Report only commands you actually ran and their real output; never claim a check passed that you did not run.

Present the complete diff, per-file authority justification, audit results, validation output, and post-ratification probe instructions. For probe 1, use spark-engineer (a real non-build agent) asked to edit build.sbt; it must refuse and route to build-engineer. Stop for human ratification.