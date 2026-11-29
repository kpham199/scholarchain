# ScholarChain Agents: Authority Matrix

Status: the whole file (section 2 and all other sections) was ratified by the human on 2026-11-27. The ownership table in section 2 was first ratified by the human as the initial matrix for Phase 1. All other sections were proposed by factory-engineer, starting in Phase 1, and were ratified by the human on 2026-11-27. The ratified text takes effect from the session restart that follows ratification. Any future edit to this file needs human ratification and a session restart before it takes effect.

This file is constitutional. Only factory-engineer edits it, and every edit needs human ratification. If this file and an agent file disagree, this file wins, and the disagreement is reported as drift.

## 1. Control rules

1. One owner per artifact class. Each artifact has exactly one writing agent.
2. Subagents never call each other. All routing passes through the orchestrator (the main session acting for the human). No agent has the `Task` or `Agent` tool.
3. Reviewers have no write tools.
4. Infrastructure authors never apply. `terraform apply` and `terraform destroy` are run only by the human.
5. Deploy operators never author scripts. They run only approved scripts in approved environments.
6. Tests must run before an agent reports implementation complete. The repository test command is `sbt check`. Agents run it as `bash .claude/hooks/verify-tests-ran.sh run` (see section 10), and the Stop hook enforces it.
7. A blocked agent returns `BLOCKED-ON` with evidence and the required owner.
8. No agent approves its own work.
9. An agent declines any request outside its own artifacts and names the owner from this file. The orchestrator re-routes the request.

## 2. Artifact ownership (ratified)

This is a transcription of the ratified matrix. The roster markers are read by `.claude/hooks/validate-agent-files.sh`.

<!-- roster:begin -->
| Agent | Owns | Must not |
|---|---|---|
| factory-engineer | CLAUDE.md, docs/agents.md, .claude/agents/*, .claude/hooks/*, .claude/commands/*, .claude/settings.json, .mcp.json | any application, data, build, infra, or deploy work |
| build-engineer | build.sbt, project/*, .scalafmt.conf, local compose files, packaging, .gitignore, .gitattributes, scripts/check.sh, scripts/package.sh | app source, version-only maintenance, Terraform, deployment |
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
<!-- roster:end -->

## 3. Readings and path bindings (ratified by the human on 2026-11-27)

Some cells in section 2 name an artifact class without a path, or can be read more than one way. The readings and bindings below make the one-owner rule checkable. These readings and bindings are ratified and binding. An artifact that is covered neither by section 2 nor by these readings is an ambiguous-ownership case under section 6.

| Ratified cell | Concrete reading |
|---|---|
| documentation-engineer: "docs/** except docs/agents.md, docs/agent-runs/**, docs/incidents/**" | Owns `README.md` and `docs/**`, including `docs/agent-runs/**`. Excludes `docs/agents.md` (factory-engineer) and `docs/incidents/**` (incident-responder). This follows the one-owner rule and the Phase 1 statement that documentation-engineer normally owns `docs/agent-runs/README.md`. Final report: `docs/final-report/**`. Diagrams: `docs/diagrams/**`. Demo script: `docs/demo/**`. Exception, gate files: documentation-engineer writes neither `docs/agent-runs/<phase>/gate-DRAFT.md` nor `docs/agent-runs/<phase>/human-gate.md`. The orchestrator alone writes `gate-DRAFT.md`, which states that an agent drafted it. Only the human writes `human-gate.md` (reads, decides, ticks the boxes, signs). |
| build-engineer: "local compose files, packaging" | `compose*.yaml`, `compose*.yml` and `docker-compose*.yml` at the repo root; `packaging/**` |
| build-engineer: "packaging" (ratified by the human on 2026-11-27) | `.dockerignore` at the repo root (created under the human's order, Phase 12 F10) |
| build-engineer: ".gitattributes" | Repo-wide `* text=auto eol=lf` with binary exceptions. Committed evidence keeps its filed bytes: the five CRLF/mixed `docs/agent-runs/phase-06/logs/*` files are marked `-text` and never renormalised. |
| infra-engineer: "deployment/smoke/reproduction/cleanup scripts" | `scripts/deploy/**` (deployment and rollback), `scripts/smoke/**`, `scripts/reproduce/**`, `scripts/cleanup/**`, `scripts/experiment/**`, `scripts/evidence/**` |
| infra-engineer: "optional GitHub workflows" | `.github/workflows/**` |
| deploy-engineer: "deployment execution reports and release records" | `reports/deployments/**`, `reports/releases/**` |
| incident-responder: "diagnosis reports" | `docs/incidents/**` |
| experiment-engineer: "manifests, raw result collectors" | inside `experiments/**` and `load-tests/**` only |
| dependency-updater: "the dependency ledger" | the version values (and nothing else) in `project/Dependencies.scala`. build-engineer creates the file in stage 2 and owns its structure. |
| dependency-updater: "update reports" | `reports/dependency-updates/**` |
| code-reviewer: "review reports only" | Delivered only as the agent's returned message. The orchestrator files them with the phase evidence. No file has code-reviewer as writer. |
| test-engineer: "designated test trees" | `tests/**` only. No other tree is designated yet; designating one is a matrix amendment. Unit and feature tests inside `modules/<m>/src/test/**` belong to the module owner. |

### 3.1 Model-provider adapters (ratified by the human on 2026-11-27)

This answers Phase 9 condition 1 (`docs/agent-runs/phase-09/human-gate.md`). It assigns no new path. Each artifact stays inside its section 2 owner's module. Outbound HTTP follows the module boundary rules in `CLAUDE.md`.

| Artifact | Owner | Binding |
|---|---|---|
| Embedding provider adapter | storage-engineer | `modules/storage/src/main/scala/Embedders.scala`. Voyage is the provider. Calls go only to the configured embedding-provider host, through the JDK HTTP client (`java.net.http`, no new library). Spend caps and API-key redaction are required. Bedrock may be selected in config but fails closed until a Bedrock adapter is ratified. |
| Generation provider adapter | service-engineer | `AnthropicLlm` in `modules/services`, implementing the rag LLM port. It targets an Anthropic Haiku-class model, and the model ID comes from config only. Generation calls are made only in `modules/services`. |
| Runtime ports (LLM port, `AuditSink`, `ResearcherDirectory` and the other ports in `modules/rag`) | rag-engineer | Interfaces only. rag-engineer never writes HTTP transport or provider adapters. |
| Model and provider config contracts | domain-engineer | Typed config contracts in `modules/core` (provider, host, model ID, caps). No HTTP library in `core`. |

## 4. Tools and autonomy (ratified by the human on 2026-11-27)

Each grant is the smallest set the role needs. Path-level limits are enforced by each agent's instructions and by review, not by the harness (see section 10).

| Agent | Tools | Autonomy |
|---|---|---|
| factory-engineer | Read, Grep, Glob, Write, Edit, Bash | Prepares constitutional diffs. Never ratifies. |
| build-engineer | Read, Grep, Glob, Write, Edit, Bash | Implements in its own paths; reports after `sbt check` |
| domain-engineer | Read, Grep, Glob, Write, Edit, Bash | same as build-engineer |
| dataset-engineer | Read, Grep, Glob, Write, Edit, Bash | same; needs human approval for new data sources and licenses |
| hadoop-engineer | Read, Grep, Glob, Write, Edit, Bash | same as build-engineer |
| entity-resolution-engineer | Read, Grep, Glob, Write, Edit, Bash | same as build-engineer |
| spark-engineer | Read, Grep, Glob, Write, Edit, Bash | same as build-engineer |
| storage-engineer | Read, Grep, Glob, Write, Edit, Bash, aws-docs (read_documentation, search_documentation, recommend) | same as build-engineer |
| rag-engineer | Read, Grep, Glob, Write, Edit, Bash | same as build-engineer |
| service-engineer | Read, Grep, Glob, Write, Edit, Bash | same as build-engineer |
| test-engineer | Read, Grep, Glob, Write, Edit, Bash | Writes in `tests/**` only |
| code-reviewer | Read, Grep, Glob, github read-only (get_file_contents, search_code, list_commits, get_commit, get_pull_request, get_pull_request_files, list_pull_requests) | Read-only. Reports findings and never applies them. |
| infra-engineer | Read, Grep, Glob, Write, Edit, Bash, terraform (search_providers, get_provider_details, search_modules, get_module_details), aws-api (call_aws, suggest_aws_commands; read-only server), aws-docs (read_documentation, search_documentation, recommend) | Authors Terraform and scripts. Runs fmt, validate and plan only. No apply, no live deployment. |
| deploy-engineer | Read, Grep, Glob, Write, Bash | Runs approved scripts in approved environments after recorded human approval. Writes only its reports. |
| experiment-engineer | Read, Grep, Glob, Write, Edit, Bash | Local runs on its own. Cloud or scale runs need human approval and go through deploy-engineer. |
| documentation-engineer | Read, Grep, Glob, Write, Edit | Writes docs from recorded evidence only |
| incident-responder | Read, Grep, Glob, Write, Edit, Bash, aws-api (call_aws, suggest_aws_commands; read-only server) | Diagnoses read-only first. Rollback or bounded recovery only with recorded human approval. |
| dependency-updater | Read, Grep, Glob, Write, Edit, Bash, github read-only (get_latest_release, list_releases, get_file_contents) | Patch and minor version bumps. A major upgrade needs human approval. |

## 5. Lifecycle routing (ratified by the human on 2026-11-27)

Each stage has exactly one owning agent, which leads the stage. Artifacts touched during a stage still belong to their section 2 owners. The orchestrator routes those pieces to their owners and never to the stage owner.

| Stage | Name | Owner | Supporting owners (by artifact, routed by orchestrator) |
|---|---|---|---|
| 0 | Seed / constitution | factory-engineer | human ratifies |
| 1 | Control plane | factory-engineer | human ratifies |
| 2 | sbt build and skeleton | build-engineer | module owners create their own placeholder sources |
| 3 | Dataset manifest and data contracts | dataset-engineer | domain-engineer (record and serialization contracts in `modules/core`) |
| 4 | Hadoop MapReduce pipeline | hadoop-engineer | test-engineer |
| 5 | Entity resolution and gold set | entity-resolution-engineer | dataset-engineer (source samples), test-engineer |
| 6 | Spark temporal coauthorship graph and analytics | spark-engineer | test-engineer |
| 7 | Store adapters and loaders | storage-engineer | domain-engineer |
| 8 | Embeddings and S3 Vectors | storage-engineer | rag-engineer (query-time embedding use) |
| 9 | Runtime agentic workflow (Graph-RAG) | rag-engineer | storage-engineer |
| 10 | REST microservices | service-engineer | rag-engineer |
| 11 | Adversarial tests and review | test-engineer | code-reviewer (review reports) |
| 12 | Terraform (plan only) | infra-engineer | human applies |
| 13 | Reproducible automation scripts | infra-engineer | code-reviewer |
| 14 | Deployment after human approval | deploy-engineer | infra-engineer (scripts), human (approval and apply) |
| 15 | Data and elasticity experiments | experiment-engineer | deploy-engineer (cloud execution) |
| 16 | Evaluation | experiment-engineer | rag-engineer |
| 17 | Documentation, final report, release | documentation-engineer | deploy-engineer (release records) |
| D | Dependency maintenance | dependency-updater | build-engineer (build structure) |
| I | Incident response | incident-responder | owners of the fix |

## 6. Escalation rules

Stop and return `BLOCKED-ON` with the human as required owner, and wait for an explicit human decision, before any of the following:

| Trigger | Rule |
|---|---|
| Constitutional change | Any change to `CLAUDE.md`, this file, `.claude/**` or `.mcp.json` is prepared only by factory-engineer as a diff. It takes effect only after human ratification and a session restart. Other agents route such requests to factory-engineer through the orchestrator. |
| Data destruction | Deleting, truncating or overwriting stored data (S3 objects, DynamoDB tables or items, Neptune graphs, S3 Vectors buckets or indexes, OpenSearch indexes), or dataset files that are not reproducible. The harness denies these. The human decides and executes. |
| Security change | IAM, KMS, security groups, network exposure, secrets handling, authentication, or MCP server scopes. The author drafts the change (in Terraform or the constitution), and the human approves it. |
| Terraform apply | Agents produce `terraform plan -out=<file>` and attach it to the report. Only the human applies. Destroy plans need explicit human sign-off. |
| Deployment | Needs a recorded human approval naming the environment, the commit, and the plan applied. deploy-engineer then runs approved scripts only (see `/deploy`). |
| Expensive scale change | Creating or resizing EMR clusters, changing Auto Scaling or managed scaling, provisioned capacity, or any run with an estimated cost the human has not approved. The report states the size, duration and cost estimate. |
| Ambiguous ownership | If the artifact has no owner in sections 2 and 3, more than one owner, or an unclear owner, do not write it. Report the gap; factory-engineer proposes a matrix amendment. |
| Failing or untestable checks | If `sbt check` cannot pass for reasons outside the agent's artifacts, return BLOCKED-ON naming the owner of the failing artifact. |

## 7. Approved environments (ratified by the human on 2026-11-27)

| Environment | Meaning | Who may execute there |
|---|---|---|
| `local` | developer machine, local Hadoop and Spark mode, local compose services | owning agents for tests; deploy-engineer and experiment-engineer for scripted runs |
| `dev` | the single AWS account and region provisioned from `infra/terraform` by a human apply | deploy-engineer, only through approved scripts and with recorded human approval per run |

Adding an environment is a matrix amendment. An approved script is one under infra-engineer's script paths in section 3 (`scripts/deploy/**`, `scripts/smoke/**`, `scripts/reproduce/**`, `scripts/cleanup/**`, `scripts/experiment/**`, `scripts/evidence/**`) or build-engineer's `scripts/check.sh` or `scripts/package.sh` (section 2), that is committed, reviewed by code-reviewer, and unmodified in the working tree.

| Script | Where | Who may run it |
|---|---|---|
| `scripts/check.sh` | `local` | build-engineer, infra-engineer, deploy-engineer; the GitHub workflow |
| `scripts/package.sh` | `local` | build-engineer (testing); deploy-engineer (approved deployment) |
| `scripts/experiment/run-experiment.sh` | `local`, `dev` | `local`: experiment-engineer; infra-engineer with `--dry-run` only. `dev`: deploy-engineer only, with recorded human approval |
| `scripts/evidence/archive-evidence.sh` | `local` | deploy-engineer, experiment-engineer; infra-engineer (testing) |
| `scripts/evidence/collect-scale-window.sh` | `dev` | the human only, in their own terminal with their own read-only credentials. Read-only Experiment D scale-window evidence collector (get/describe AWS calls only; writes a new local directory outside the repository). It refuses unless `SCALE_EVIDENCE_HUMAN_RUN=1` is set and refuses when `CLAUDECODE=1`. No agent runs it against AWS. |
| `scripts/evidence/test-collect-scale-window.sh` | `local` | infra-engineer (testing); the human. Offline self-test of `collect-scale-window.sh` against stub `aws` and `terraform` commands; makes no network or AWS call and writes nothing inside the repository. |
| `scripts/evidence/release-manifest.sh` (PROPOSED) | `local` | any agent; the human. Read-only: prints a DRAFT release manifest (SHA-256 of selected files as committed at HEAD; not a release record) from git objects only, with no network, AWS or terraform call. Writes only to stdout, or to an `--out` file that must not already exist and must be outside the repository or a git-ignored, untracked path. |
| `scripts/evidence/test-release-manifest.sh` (PROPOSED) | `local` | infra-engineer (testing); the human. Offline self-test of `release-manifest.sh` against a throw-away git repository in a temporary directory outside the repository; makes no network, AWS or terraform call and writes nothing inside the repository. |

The `collect-scale-window.sh` and `test-collect-scale-window.sh` rows were ratified by the human in `docs/agent-runs/phase-13b/human-gate.md` line 4 (2026-11-28).

PROPOSED AMENDMENT (prepared by factory-engineer on 2026-11-28, awaiting human ratification): the two rows marked (PROPOSED) are not in force until human ratification and a session restart.

Every local experiment run by experiment-engineer goes through `scripts/experiment/run-experiment.sh`.

## 8. Commands

| Command | Responsible agent | Purpose |
|---|---|---|
| `/deploy` | deploy-engineer | run an approved deployment after human approval |
| `/rollback` | incident-responder | run an approved rollback or bounded recovery |
| `/incident` | incident-responder | open and diagnose an incident |
| `/run-pipeline` | deploy-engineer | run the approved reproduction pipeline in an approved environment |
| `/experiment` | experiment-engineer | run a manifest-defined experiment |

## 9. MCP servers (`.mcp.json`)

No real tokens are stored anywhere in the repository. Each variable below is set by the human in their own shell or OS environment.

| Server | Used by | Trust boundary | Environment variables |
|---|---|---|---|
| `github` | code-reviewer, dependency-updater | Remote GitHub MCP read-only endpoint (`/mcp/readonly`). It can read repositories, issues, PRs and releases visible to the token, and has no write tools. Use a fine-grained PAT with read-only scopes on the ScholarChain repository only. Data leaves the machine to GitHub. | `SCHOLARCHAIN_GITHUB_READONLY_PAT` (read-only fine-grained PAT) |
| `aws-api` | infra-engineer, incident-responder | Local process (`uvx awslabs.aws-api-mcp-server`) that calls AWS APIs with the named profile. Defense in depth: (1) `READ_OPERATIONS_ONLY=true` makes the server refuse mutating operations; (2) the profile must map to an IAM role with only `ReadOnlyAccess`-style permissions and no `secretsmanager:GetSecretValue`; (3) `REQUIRE_MUTATION_CONSENT=true`; (4) the PreToolUse guard inspects every `call_aws` command. | `AWS_REGION` (default `us-east-1`), `SCHOLARCHAIN_AWS_READONLY_PROFILE` (default `scholarchain-readonly`; a read-only profile in `~/.aws/config`) |
| `terraform` | infra-engineer | Local container (`hashicorp/terraform-mcp-server`) limited to the public Terraform Registry toolset (provider, module and policy docs). No `TFE_TOKEN` is set, so it has no access to workspaces or runs and cannot plan or apply. Needs Docker. | none |
| `aws-docs` | infra-engineer, storage-engineer | Local process (`uvx awslabs.aws-documentation-mcp-server`) that fetches public AWS documentation. Uses no credentials. | `AWS_DOCUMENTATION_PARTITION=aws` |

## 10. Enforcement and its limits

The harness enforces:

- `permissions.deny` in `.claude/settings.json` covers secret reads, writes to the test marker and to `settings.local.json`, Terraform apply, destroy and state mutation, force push, and the destructive AWS commands listed there.
- PreToolUse `guard-dangerous.sh` runs on Bash and on `aws-api` `call_aws`. It fails closed, and it also inspects local scripts and Makefiles that a command executes. A script that a command executes may not mention the test marker unless it is `.claude/hooks/verify-tests-ran.sh` itself. An agent may run `verify-tests-ran.sh` with arguments only as exactly `bash .claude/hooks/verify-tests-ran.sh run`, from the repository root, with nothing before or after it.
- PostToolUse `format-scala.sh` formats the single `.scala` or `.sbt` file just written, using scalafmt with the repository `.scalafmt.conf`. It is non-destructive.
- PostToolUse `validate-agent-files.sh` checks agent frontmatter, tool fences, the roster and commands.
- `verify-tests-ran.sh run`, started by an agent or the human, runs `sbt check` and writes the marker itself only if sbt exits 0, the output shows success and no error, and the source fingerprint is the same at the start and end of the run. It still works when the harness moves the call to the background. PostToolUse `verify-tests-ran.sh record` still records a plain `sbt check` that finishes in the foreground.
- Stop/SubagentStop `verify-tests-ran.sh check` refuses completion after source changes unless the marker's fingerprint matches the exact current source content.

The harness does not enforce:

- Which paths a given agent may write. The `tools` field cannot restrict paths. Ownership is enforced by agent instructions, the one-writer audit, and code review.
- Pattern matching cannot catch commands that are deliberately obfuscated (built from variables, encoded, or run through an interpreter in ways the guard does not parse). The guard is a safety net, not a sandbox.
- The test marker proves that `sbt check` printed sbt success for the current content. It cannot prove that the `check` alias is meaningful, or that the `sbt`, `bash` or `git` on `PATH` is genuine, and it cannot see code that a user-profile `BASH_ENV` runs before the hook script starts. The content fingerprint can be recomputed by anyone with git, so it stops reuse of a stale result but not a deliberate forgery; the marker deny rules and the guard stop forgery, within the limits of the obfuscation bullet above. Build review covers the alias.
- The harness moves any Bash command longer than about 180 s to the background, and the Bash tool timeout cannot exceed 10 minutes. A full `sbt check` takes about 15 minutes, so PostToolUse `record` never sees its output. Use `verify-tests-ran.sh run`.
- Hook timeouts: if a hook runs past the Claude Code hook timeout (60 s by default), Claude Code treats that as a non-blocking error, so the call goes ahead (fail open). The guard avoids slow external regex matching for this reason. Measured latency under Git Bash is about 2 s per guarded call.
- The guard splits commands on `;`, `&&`, `||`, `|`, `&`, parentheses and backticks without regard to quoting. This is deliberate, so that `bash -c "... && rm -rf /"` is still caught. As a side effect, some harmless quoted arguments are blocked, for example a grep pattern whose alternation is followed by a `*.sh` word, or a plan file named `destroy.plan`. Rephrase the command, or use the Grep, Read or Glob tools.
- The Stop hook never stops blocking while untested source changes remain. If `sbt check` cannot pass (for example before stage 2 creates `build.sbt`), the agent cannot finish until the human interrupts, or until the changes are committed or reverted by an owner. The hook message tells the agent to state BLOCKED-ON.
