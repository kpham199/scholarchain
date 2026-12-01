# ScholarChain

ScholarChain is a Scala 3 project. Hadoop MapReduce and Apache Spark build a scholarly knowledge graph. The graph is stored on AWS (S3, Neptune, DynamoDB, S3 Vectors), and a Graph-RAG runtime answers questions, citing the evidence for each claim ([CLAUDE.md](CLAUDE.md)).

> **Demo video:** [https://www.youtube.com/watch?v=w5vRUVyYzUs](https://www.youtube.com/watch?v=w5vRUVyYzUs) (link added after the recording; its visibility setting is not recorded in this repository).
>
> **Status, updated 2026-11-30: a `dev` stack was deployed, used and torn down.** The human applied the Terraform plans on 2026-11-30, and the services deploy ran. The graph was loaded into Neptune (12 tables, 12,153 rows, 0 rejected, on the ninth loader attempt; query-api was not exercised against it), and the stack was removed afterwards. See [live-evidence.md](docs/agent-runs/phase-17/live-evidence.md) and section 13 of [reports/final-report.md](reports/final-report.md). The rest of this paragraph was written on 2026-11-29, before the live window, and is kept for its history: where it says nothing is deployed or that no live service exists, this update supersedes it.
>
> **Status as written on 2026-11-29: nothing had been deployed.** `terraform apply` had not been run, and no live service, pipeline run or cloud experiment existed. Two `terraform plan`s for `dev` were made by the human through [scripts/deploy/run-prep.ps1](scripts/deploy/run-prep.ps1) on 2026-11-29. The first, at HEAD `eaba60f` (sha256 `a6c0bec4...d946`), is superseded. The current one, committed in `f29a82a`, is at HEAD `b8adf9d` (`b8adf9dd49bc5f0293b4f00ee9c171de3d7be8cc`), 2026-11-29T16:39:38Z: `plan_summary: add=130 change=0 delete=0 replace=0`, 0 destructive lines, 0 safety-reducing lines, 40 security-change lines, plan file sha256 `fb6107434be9b6eaf8c67382e401fe449b7f5f737141f96037d497a7a881471c` ([plan-checksum.txt](docs/agent-runs/phase-17/logs/plan-checksum.txt); [prep-run-summary.txt](docs/agent-runs/phase-17/logs/prep-run-summary.txt)). It was not reviewed at a gate, and the Phase 12 condition 2 "before a plan" list is not recorded as done (section 4). Every test result on file comes from fakes, fixtures and local runs ([Phase 12 gate](docs/agent-runs/phase-12/human-gate.md), [Phase 13 gate](docs/agent-runs/phase-13/human-gate.md), [Phase 11b gate](docs/agent-runs/phase-11b/human-gate.md)). The experiment runs on file are local and exploratory: two runs of `phase16-er-gold` (G1), approved in the [Phase 16 gate](docs/agent-runs/phase-16/human-gate.md) and filed under [docs/agent-runs/phase-16/er-gold-runs](docs/agent-runs/phase-16/er-gold-runs), and four attempts of the Group 2 graph fixture (G2), filed under [docs/agent-runs/phase-16/graph-fixture-runs](docs/agent-runs/phase-16/graph-fixture-runs) ([docs/results.md](docs/results.md); [needs-human.md](docs/agent-runs/phase-17/needs-human.md) items 16-17). Only one G2 attempt succeeded (`run2-SUCCEEDED-*`, 82 of 82 checks MATCH); attempts 1, 3 and 4 failed or timed out, and the second run for the byte-identical check is still open. `experiments/` and `load-tests/` also hold draft manifests and scripts for Experiments A (local substitute), D, F and G4. These are BUILT NOT RUN, so no result exists for them. **Experiment A on EMR and Experiment B are NOT RUN**: an organization service control policy denies `elasticmapreduce:DescribeReleaseLabel`, so no EMR cluster can be created from this account ([emr-describe-release-label.txt](docs/agent-runs/phase-17/logs/emr-describe-release-label.txt); [needs-human.md](docs/agent-runs/phase-17/needs-human.md) item 22). Experiments C and E and G3 are NOT RUN and NOT BUILT ([docs/results.md](docs/results.md)). `reports/deployments/` and `reports/releases/` hold only `.gitkeep`. Every live AWS path described below is **UNVERIFIED**. The Phase 17 deliverables and what is missing are listed in [docs/deliverables.md](docs/deliverables.md).

Conventions in this file. **UNVERIFIED** marks a claim that no file in this repository backs, or that the cited file itself marks as unchecked. **INFERRED** repeats a label from the cited file. All links are relative to the repository root.

## Contents

1. [Project summary](#1-project-summary)
2. [Agent catalog](#2-agent-catalog)
3. [Reproducing the agentic workflow](#3-reproducing-the-agentic-workflow)
4. [Build and run](#4-build-and-run)
5. [Limitations and known issues](#5-limitations-and-known-issues)
6. [Cost and Bedrock](#6-cost-and-bedrock)

---

## 1. Project summary

### What it does

- **Ingest and normalize.** Hadoop MapReduce jobs parse, clean and normalize raw bibliographic records into the `core` contracts ([.claude/agents/hadoop-engineer.md](.claude/agents/hadoop-engineer.md)). The datasets, samples and licence records are listed in [datasets/dataset-manifest.yaml](datasets/dataset-manifest.yaml).
- **Resolve entities.** The entity-resolution module resolves authors, papers and venues. It is evaluated against a labelled gold set ([.claude/agents/entity-resolution-engineer.md](.claude/agents/entity-resolution-engineer.md)).
- **Build the graph.** Spark jobs build a temporal coauthorship graph from the resolved entities and run graph analytics ([.claude/agents/spark-engineer.md](.claude/agents/spark-engineer.md)).
- **Store.** The `storage` module has the adapters and loaders for S3, Neptune, DynamoDB and S3 Vectors. It holds the build's only AWS SDK dependencies ([build.sbt](build.sbt)).
- **Answer.** The `rag` module plans queries, fuses graph and vector retrieval, builds evidence bundles, and verifies each claim against its cited evidence. A claim without evidence is reported as unsupported ([CLAUDE.md](CLAUDE.md), "Provenance"; [Phase 9 gate](docs/agent-runs/phase-09/human-gate.md)).
- **Serve.** The `services` module is the only HTTP layer. Its routes are `POST /v1/query`, `GET /v1/jobs/{id}`, `/v1/jobs/{id}/result`, `/v1/evidence/{id}`, `/v1/graph/nodes/{id}`, `/v1/graph/nodes/{id}/neighbors`, `/v1/explain/{id}`, `/healthz`, `/readyz` and `/metrics` ([Phase 10 gate](docs/agent-runs/phase-10/human-gate.md), "Service summary").

### Modules and dependency rules

The module table is taken from [CLAUDE.md](CLAUDE.md), and the project wiring is in [build.sbt](build.sbt). An arrow means "may depend on". Any dependency not listed is forbidden, and the graph has no cycles.

| Module | Path | sbt project | May depend on |
|---|---|---|---|
| core | [modules/core](modules/core) | `core` | nothing internal (shared records, stable IDs, serialization and config contracts) |
| hadoop | [modules/hadoop](modules/hadoop) | `hadoop` | core |
| entity-resolution | [modules/entity-resolution](modules/entity-resolution) | `entityResolution` | core |
| spark | [modules/spark](modules/spark) | `sparkAnalytics` | core, entity-resolution |
| storage | [modules/storage](modules/storage) | `storage` | core |
| rag | [modules/rag](modules/rag) | `rag` | core, storage |
| services | [modules/services](modules/services) | `services` | core, rag, storage |
| tests | [tests](tests) | `tests` | any module |

- `core` never depends on Hadoop, Spark, AWS SDKs or HTTP libraries.
- `hadoop` and `spark` never depend on `storage`, `rag` or `services`. Their outputs reach the stores only as files that follow the `core` contracts and are loaded by the `storage` loaders.
- `rag` never depends on HTTP transport.
- Nothing depends on `services`.
- Changing the table is a constitutional change ([docs/agents.md](docs/agents.md), section 6).

### Infrastructure as code

All AWS infrastructure is defined in Terraform under [infra/terraform](infra/terraform). Its modules are `data_lake`, `dynamodb`, `foundation`, `identity`, `neptune`, `network`, `observability`, `pipeline`, `runtime` and `vectors`. The resource types they declare include:

- S3 buckets and their policies; DynamoDB tables; a Neptune cluster and instance; an S3 Vectors bucket and indexes
- KMS keys; an AWS Budgets budget; IAM roles; a VPC with subnets, a NAT gateway, VPC endpoints and security groups
- ECR repositories, an ECS cluster and service, an ALB, a Step Functions state machine with an EMR security configuration, and CloudWatch alarms and a dashboard

No EMR cluster is declared as a standing resource. Each pipeline run creates a transient cluster through the state machine ([scripts/reproduce/run-bounded-pipeline.sh](scripts/reproduce/run-bounded-pipeline.sh) header). One first plan has been made and nothing has been applied (see the status note above). An organization service control policy denies `elasticmapreduce:DescribeReleaseLabel` in this account, so a transient EMR cluster cannot be created here ([emr-describe-release-label.txt](docs/agent-runs/phase-17/logs/emr-describe-release-label.txt)). Whether other services the design uses are also denied is UNVERIFIED ([needs-human.md](docs/agent-runs/phase-17/needs-human.md) item 22).

---

## 2. Agent catalog

Development uses 18 Claude Code subagents, defined in [.claude/agents](.claude/agents). Ownership comes from [docs/agents.md](docs/agents.md) sections 2 and 3, and the tools from each agent file's `tools:` line.

### Control rules ([docs/agents.md](docs/agents.md) section 1, [CLAUDE.md](CLAUDE.md))

- **One owner per artifact.** Each artifact class has exactly one writing agent. An agent declines anything outside its artifacts and names the owner.
- **No subagent calls another.** All routing passes through the orchestrator, the main session acting for the human. No agent has the `Task` or `Agent` tool.
- **Reviewers are read-only.** code-reviewer has no Write or Edit tool.
- **No agent runs `terraform apply` or `terraform destroy`.** Only the human applies.
- Deploy operators never author scripts. No agent approves its own work. A blocked agent returns `BLOCKED-ON` with evidence and the owner who is needed.

### Agents

| Agent | Owns | Tools (from the agent file) |
|---|---|---|
| [factory-engineer](.claude/agents/factory-engineer.md) | `CLAUDE.md`, `docs/agents.md`, `.claude/agents/*`, `.claude/hooks/*`, `.claude/commands/*`, `.claude/settings.json`, `.mcp.json` | Read, Grep, Glob, Write, Edit, Bash |
| [build-engineer](.claude/agents/build-engineer.md) | `build.sbt`, `project/*`, `.scalafmt.conf`, local compose files, `packaging/**`, `.gitignore`, `.gitattributes`, `scripts/check.sh`, `scripts/package.sh` | Read, Grep, Glob, Write, Edit, Bash |
| [domain-engineer](.claude/agents/domain-engineer.md) | `modules/core/**` | Read, Grep, Glob, Write, Edit, Bash |
| [dataset-engineer](.claude/agents/dataset-engineer.md) | `datasets/**` | Read, Grep, Glob, Write, Edit, Bash |
| [hadoop-engineer](.claude/agents/hadoop-engineer.md) | `modules/hadoop/**` | Read, Grep, Glob, Write, Edit, Bash |
| [entity-resolution-engineer](.claude/agents/entity-resolution-engineer.md) | `modules/entity-resolution/**` | Read, Grep, Glob, Write, Edit, Bash |
| [spark-engineer](.claude/agents/spark-engineer.md) | `modules/spark/**` | Read, Grep, Glob, Write, Edit, Bash |
| [storage-engineer](.claude/agents/storage-engineer.md) | `modules/storage/**` | Read, Grep, Glob, Write, Edit, Bash, aws-docs (read_documentation, search_documentation, recommend) |
| [rag-engineer](.claude/agents/rag-engineer.md) | `modules/rag/**` | Read, Grep, Glob, Write, Edit, Bash |
| [service-engineer](.claude/agents/service-engineer.md) | `modules/services/**` | Read, Grep, Glob, Write, Edit, Bash |
| [test-engineer](.claude/agents/test-engineer.md) | `tests/**` | Read, Grep, Glob, Write, Edit, Bash |
| [code-reviewer](.claude/agents/code-reviewer.md) | review reports, returned as messages only; it writes no file | Read, Grep, Glob, github read-only (get_file_contents, search_code, list_commits, get_commit, get_pull_request, get_pull_request_files, list_pull_requests) |
| [infra-engineer](.claude/agents/infra-engineer.md) | `infra/terraform/**`, `scripts/deploy/**`, `scripts/smoke/**`, `scripts/reproduce/**`, `scripts/cleanup/**`, `scripts/experiment/**`, `scripts/evidence/**`, `.github/workflows/**` | Read, Grep, Glob, Write, Edit, Bash, terraform registry (search_providers, get_provider_details, search_modules, get_module_details), aws-api read-only (call_aws, suggest_aws_commands), aws-docs (read_documentation, search_documentation, recommend) |
| [deploy-engineer](.claude/agents/deploy-engineer.md) | `reports/deployments/**`, `reports/releases/**` | Read, Grep, Glob, Write, Bash (no Edit) |
| [experiment-engineer](.claude/agents/experiment-engineer.md) | `experiments/**`, `load-tests/**` | Read, Grep, Glob, Write, Edit, Bash |
| [documentation-engineer](.claude/agents/documentation-engineer.md) | `README.md`, `docs/**` except `docs/agents.md` and `docs/incidents/**`; final report `docs/final-report/**`, diagrams `docs/diagrams/**`, demo `docs/demo/**`. It does not write the gate files. | Read, Grep, Glob, Write, Edit |
| [incident-responder](.claude/agents/incident-responder.md) | `docs/incidents/**` | Read, Grep, Glob, Write, Edit, Bash, aws-api read-only (call_aws, suggest_aws_commands) |
| [dependency-updater](.claude/agents/dependency-updater.md) | the version values in `project/Dependencies.scala`; `reports/dependency-updates/**` | Read, Grep, Glob, Write, Edit, Bash, github read-only (get_latest_release, list_releases, get_file_contents) |

The whole of [docs/agents.md](docs/agents.md), including sections 3 to 10 with the concrete path bindings above, the tools, the lifecycle and the environments, was ratified by the human on 2026-11-27 (its status header; [Phase 13b gate](docs/agent-runs/phase-13b/human-gate.md) line 4). The same gate line ratifies the two collector rows of section 7, which `docs/agents.md` itself still marks (PROPOSED); that drift is reported to factory-engineer.

### Slash commands ([.claude/commands](.claude/commands), [docs/agents.md](docs/agents.md) section 8)

| Command | Arguments (from `argument-hint`) | Routed to |
|---|---|---|
| [/deploy](.claude/commands/deploy.md) | `<environment> <commit> <approval-reference>` | deploy-engineer |
| [/run-pipeline](.claude/commands/run-pipeline.md) | `<environment> <dataset-id@version> <commit> [approval-reference]` | deploy-engineer |
| [/experiment](.claude/commands/experiment.md) | `<experiment-manifest-path> <environment> [approval-reference]` | experiment-engineer |
| [/incident](.claude/commands/incident.md) | `<environment> <symptom summary>` | incident-responder |
| [/rollback](.claude/commands/rollback.md) | `<incident-record-path> <target-release-or-commit> <approval-reference>` | incident-responder |

### MCP servers ([.mcp.json](.mcp.json), [docs/agents.md](docs/agents.md) section 9)

- `github`: read-only endpoint, used by code-reviewer and dependency-updater.
- `aws-api`: local process with `READ_OPERATIONS_ONLY=true`, used by infra-engineer and incident-responder.
- `terraform`: public registry docs only, no `TFE_TOKEN`; used by infra-engineer.
- `aws-docs`: public AWS docs, no credentials; used by infra-engineer and storage-engineer.

No token is stored in the repository. Each environment variable is set by the human in their own shell.

---

## 3. Reproducing the agentic workflow

### Roles

- **Human.** Ratifies constitutional changes. Reads and signs each phase gate. Approves deployments, cost and data destruction. Runs `terraform apply` personally ([docs/agents.md](docs/agents.md) section 6).
- **Orchestrator.** The main Claude Code session, acting for the human. It routes each piece of work to the owning agent, files the phase evidence, and drafts the gate.
- **Subagents.** Write only their own artifacts and return a report. code-reviewer returns findings only.

### Lifecycle and phase records

The lifecycle has stages 0 to 17, plus D (dependency maintenance) and I (incident response). Each stage has one owning agent ([docs/agents.md](docs/agents.md) section 5). Each phase leaves an evidence folder under [docs/agent-runs](docs/agent-runs), in the format given in [docs/agent-runs/README.md](docs/agent-runs/README.md):

| File | Content |
|---|---|
| `prompt.md` | The exact work order, verbatim |
| `agent-report.md` and other reports | Agent and reviewer reports. Many are transcribed from session transcripts and are not byte-verified, as each gate discloses. |
| `logs/` | Raw command output. `*.log` is git-ignored, so logs are force-added at commit (`git add -f`) |
| `human-gate.md` | The human decision, conditions, disclosures and signature |
| `commit.txt` | The accepted commit hash |

Phase folders on file:

| Phase | Subject | Gate |
|---|---|---|
| 0 | Seed / constitution | [human-gate.md](docs/agent-runs/phase-00/human-gate.md) |
| 1 | Control plane | [human-gate.md](docs/agent-runs/phase-01/human-gate.md) |
| 2 | sbt multi-project build and skeleton | [human-gate.md](docs/agent-runs/phase-02/human-gate.md) |
| 3 | Dataset manifest, data contracts, core configuration | [human-gate.md](docs/agent-runs/phase-03/human-gate.md) |
| 4 | Raw ingestion and Hadoop MapReduce | [human-gate.md](docs/agent-runs/phase-04/human-gate.md) |
| 5 | Entity resolution | [human-gate.md](docs/agent-runs/phase-05/human-gate.md) |
| 6 | Spark temporal coauthorship graph and analytics | [human-gate.md](docs/agent-runs/phase-06/human-gate.md) |
| 7 | Store adapters and loaders | [human-gate.md](docs/agent-runs/phase-07/human-gate.md) |
| 8 | Embeddings and S3 Vectors (rag-engineer half) | [human-gate.md](docs/agent-runs/phase-08/human-gate.md) |
| 9 | Runtime agentic workflow (Graph-RAG), ACCEPT WITH CONDITIONS | [human-gate.md](docs/agent-runs/phase-09/human-gate.md) |
| 10 | REST microservices, ACCEPT WITH CONDITIONS | [human-gate.md](docs/agent-runs/phase-10/human-gate.md) |
| 11 | Adversarial testing and full review, ACCEPT WITH CONDITIONS (spec gate NOT MET) | [human-gate.md](docs/agent-runs/phase-11/human-gate.md) |
| 11b | Repair of deferred Phase 11 findings, ACCEPT WITH CONDITIONS (spec gate NOT MET) | [human-gate.md](docs/agent-runs/phase-11b/human-gate.md) |
| 12 | Terraform (plan only) and deployment scripts, ACCEPT WITH CONDITIONS | [human-gate.md](docs/agent-runs/phase-12/human-gate.md) |
| 13 | Reproducible build, deployment and experiment automation, ACCEPT WITH CONDITIONS | [human-gate.md](docs/agent-runs/phase-13/human-gate.md) |
| 13b | Model-provider adapters, loader, packaging and wiring, ACCEPT WITH CONDITIONS (no `commit.txt` on file) | [human-gate.md](docs/agent-runs/phase-13b/human-gate.md) |
| 16 | Evaluation: approval of the local `phase16-er-gold` experiment only, Decision ACCEPT | [human-gate.md](docs/agent-runs/phase-16/human-gate.md) |

Stages 14 and 15 (deployment, data and elasticity experiments) have no phase folder yet. The Phase 17 folder ([docs/agent-runs/phase-17](docs/agent-runs/phase-17)) holds working records and no gate yet. The open items per phase, from the gate audit written on 2026-11-28, are in [phase-audit.md](docs/agent-runs/phase-17/phase-audit.md). Its verdicts are OPEN for phases 03, 07, 08, 09, 10, 11, 11b, 12 and 13, and DONE WITH DOCUMENTED LIMITATIONS for 01, 02, 04, 05, 06, 13b and 16. Its note that `phase-09/human-gate.md` and `phase-12/human-gate.md` still carry `Status: AWAITING HUMAN SIGNATURE` is stale for Phase 9 (line 5 now reads `Status: ACCEPT WITH CONDITIONS`); The Phase 12 line was not re-checked for this edit (UNVERIFIED). Phase 16 has no `prompt.md`, `agent-report.md` or `commit.txt`.

### Gate files

The amended rule is in [docs/agents.md](docs/agents.md) section 3. The orchestrator alone writes `docs/agent-runs/<phase>/gate-DRAFT.md` and states in it that an agent drafted it. Only the human writes `human-gate.md`: the human reads it, decides, ticks the boxes and signs. In Phases 9 to 13, which came before this amendment, the orchestrator drafted `human-gate.md` itself and the human signed it. Each of those files discloses this. The Phase 13b `human-gate.md` holds the human's scope, conditions and signature (lines 1-16 and 127-130) followed by the orchestrator's drafted text (lines 18-124); no separate `gate-DRAFT.md` exists for 13b. Of all phase folders, only Phase 7 has a `gate-DRAFT.md`, next to its `human-gate.md`.

### Starting a phase

Each phase ends with a gate file. A new session starts from that gate file plus the next phase's prompt, not from the old conversation ([CLAUDE.md](CLAUDE.md), "Working efficiently"). To reproduce the workflow:

1. Start a fresh Claude Code session at the repository root, so that [CLAUDE.md](CLAUDE.md), [docs/agents.md](docs/agents.md) and [.claude/settings.json](.claude/settings.json) load.
2. Give the orchestrator the previous phase's signed `human-gate.md` and the new phase's `prompt.md`.
3. The orchestrator routes work to the owning agents. code-reviewer reviews, and owners repair until review approves or the human escalates.
4. The orchestrator files the evidence and drafts the gate. The human decides and signs. The accepted commit goes in `commit.txt`.

### Definition of done: `sbt check`

`sbt check` is the repository's definition of done ([CLAUDE.md](CLAUDE.md)). The alias in [build.sbt](build.sbt) is:

```
scalafmtCheckAll; scalafmtSbtCheck; Test/compile; contractTest; markTestRun
```

`markTestRun` runs every module's tests exactly once. Agents must start the check as exactly this, from the repository root, as its own Bash call:

```
bash .claude/hooks/verify-tests-ran.sh run
```

The script runs `sbt check`. It records a marker only if sbt exits 0, the output shows success and no error, and the source fingerprint is the same at the start and end of the run ([docs/agents.md](docs/agents.md) section 10). A full check takes about 15 minutes ([CLAUDE.md](CLAUDE.md)). Filed runs took between 831 s ([Phase 9 gate](docs/agent-runs/phase-09/human-gate.md)) and 13 728 s; the 13 728 s run is recorded as an unexplained anomaly in the [Phase 11b gate](docs/agent-runs/phase-11b/human-gate.md). The harness moves any Bash command longer than about 180 s to the background, so a plain backgrounded `sbt check` is not recorded. Only the hook's `run` mode records it.

### Hooks ([.claude/settings.json](.claude/settings.json), [docs/agents.md](docs/agents.md) section 10)

- **PreToolUse** `guard-dangerous.sh` blocks secret reads, `terraform apply` and `destroy`, destructive AWS commands and force pushes. It fails closed. The guard is a safety net, not a sandbox.
- **PostToolUse** `format-scala.sh` formats the `.scala` or `.sbt` file just written. `validate-agent-files.sh` checks the agent files, roster and commands. `verify-tests-ran.sh record` records a plain foreground `sbt check`.
- **Stop and SubagentStop** `verify-tests-ran.sh check` refuses completion after a source change unless the marker matches the exact current source content.

---

## 4. Build and run

### Prerequisites

From the header of [scripts/check.sh](scripts/check.sh):

- bash 4.4 or later (Git Bash on Windows)
- git
- coreutils (GNU or uutils). `timeout` is tested by behaviour, so a Windows `timeout.exe` that comes first on `PATH` is refused.
- JDK 17
- sbt on `PATH`
- Terraform 1.10 or later on `PATH`
- one of jq, node or python3
- network access for the first sbt and `terraform init` downloads. The Phase 17 fresh-clone rehearsal did not exercise this path: the sbt/Coursier and Terraform caches were already warm, and no download line appears in its log ([fresh-clone rehearsal](docs/agent-runs/phase-17/fresh-clone-rehearsal.md), "Limits").

Deployment-side scripts also need `aws` and `jq`. `deploy.sh build-push` needs `docker`; `publish-jobs` and `run-bounded-pipeline.sh` need `sha256sum`; the smoke HTTP check needs `curl` (each script's header).

**Cloning on Windows (CC-1).** A default Windows clone with `core.autocrlf=true` failed `scripts/check.sh`, because CRLF line endings broke scalafmt and the dataset sample hashes ([Phase 13 gate](docs/agent-runs/phase-13/human-gate.md), `logs/clean-clone-check.log`).

Commit `c14a61f` ("chore: LF line endings repo-wide; phase-06 logs kept byte-exact") changed [.gitattributes](.gitattributes). As of that commit, the file sets `* text=auto eol=lf` repository-wide and marks the five Phase 6 CRLF or mixed logs `-text`, which keeps them byte-exact. The human closed CC-1 on that basis in [Phase 13b gate](docs/agent-runs/phase-13b/human-gate.md) condition 6 (line 12), with the clean-clone proof set as the fresh-clone build on Monday.

That proof is now on file for Windows. A default Git for Windows clone (`core.autocrlf=true`, no `-c` option) of `ba29d1f` passed every gate of `scripts/check.sh`, including `sbt check` (2,183 tests succeeded, 0 failed; `==> RESULT PASS every gate passed`, rc=0) ([fresh-clone rehearsal](docs/agent-runs/phase-17/fresh-clone-rehearsal.md); `docs/agent-runs/phase-17/logs/fresh-clone-check.log` lines 6511-6513). A plain `git clone` is enough on Windows. If a clone still shows CRLF problems, an optional fallback is to clone with LF line endings:

```
git clone -c core.autocrlf=input <repository-url>
```

Linux and macOS clones are expected to be unaffected (**UNVERIFIED**: no Linux or macOS clone run is on file).

### Approved environments ([docs/agents.md](docs/agents.md) section 7)

| Environment | Meaning |
|---|---|
| `local` | Developer machine: local Hadoop and Spark mode and local compose services |
| `dev` | The single AWS account and Region provisioned from `infra/terraform` by a human apply. [infra/terraform/environments/dev.tfvars](infra/terraform/environments/dev.tfvars) sets `aws_region = "us-east-2"`. |

The AWS scripts accept only `dev` (`SC_APPROVED_ENVS="dev"` in [scripts/deploy/lib/common.sh](scripts/deploy/lib/common.sh)). In `dev`, deploy-engineer runs only approved scripts, with a recorded human approval for each run.

### Terraform: only the human applies

Agents may run only `terraform fmt`, `validate` and `plan`. `terraform apply` and `terraform destroy` are denied to every agent and run only by the human, in their own terminal ([CLAUDE.md](CLAUDE.md), "Cloud infrastructure"). Every script below that touches AWS stops after writing a plan file and prints the apply command for the human. Phase 12 condition 2 says: no `terraform plan`, no apply and no AWS resource creation until the "before a plan" list in `docs/agent-runs/phase-12/repair3-infra-engineer.md` is done ([Phase 12 gate](docs/agent-runs/phase-12/human-gate.md)). The human has since made one plan (status note above). No file records that list as done, and no apply has been run.

### Local validation (no AWS)

**[scripts/check.sh](scripts/check.sh)** runs every non-cloud gate: constitution, json, hooks-syntax, shell-syntax, dataset-schema, terraform-fmt, terraform-init (`-backend=false`), terraform-validate, and `sbt -batch check`.

```
scripts/check.sh [--skip-sbt] [--skip-terraform] [--fail-fast] [--help]
```

| Exit status | Meaning |
|---|---|
| 0 | Every gate ran and passed |
| 1 | At least one gate failed |
| 2 | Usage error |
| 4 | PARTIAL: a gate was skipped by flag |

`check.sh` does not record the Stop-hook marker. Agents still finish with `bash .claude/hooks/verify-tests-ran.sh run` (finding N8 in the [Phase 13 gate](docs/agent-runs/phase-13/human-gate.md)). The same gates run in [.github/workflows/check.yml](.github/workflows/check.yml). A passing Linux runner result is **UNVERIFIED**: none is on file. The only clean-clone run on file is the Windows one ([fresh-clone rehearsal](docs/agent-runs/phase-17/fresh-clone-rehearsal.md)), and `check.sh` did not record the Stop-hook marker for that clone either.

Other sbt aliases in [build.sbt](build.sbt):

- `sbt fmt`: rewrites formatting.
- `sbt quick`: fast iteration. It is not the definition of done.
- `sbt packageJobs`: builds the Hadoop and Spark job jars.
- `sbt dockerStage`: writes both image build contexts (`query-api` from `services`, `loader` from `storage`) without Docker.
- `sbt dockerLocal`: builds both images (`services/Docker/publishLocal; storage/Docker/publishLocal`) into the local Docker daemon. It needs Docker.

### Packaging (no AWS)

**[scripts/package.sh](scripts/package.sh)** builds `scholarchain-hadoop-job.jar` and `scholarchain-spark-job.jar`, and stages the image context of every image in [packaging/images.tsv](packaging/images.tsv) through `<project>/Docker/stage`: `query-api` (sbt project `services`) and `loader` (sbt project `storage`) (`scripts/package.sh:28-36`, `:53-54`; `packaging/images.tsv:11-12`). It records SHA-256 checksums of the jars and of every staged file of every image. It runs `docker build` per image only when a Docker daemon answers; otherwise the images are recorded as UNVERIFIED (`scripts/package.sh:44-47`).

```
scripts/package.sh [--allow-dirty] [--skip-image] [--require-image] [--out <dir>] [--dry-run]
```

Exit 3 means `--require-image` was given and no Docker daemon was found. The default `--out` is under `target/`, which `sbt clean` empties. `package.sh` and `deploy.sh build-push` both build the same [packaging/images.tsv](packaging/images.tsv) rows through `<project>/Docker/stage` (`scripts/package.sh:208-231`; `scripts/deploy/deploy.sh:17-21`, `:103-107`). `deploy.sh` rebuilds and tags its own images and never pushes `package.sh`'s local image (`scripts/package.sh:12-14`). The Phase 12 condition 11 loader-image gap is closed in code: `packaging/images.tsv:12` defines the `loader` image (sbt project `storage`, ENTRYPOINT `/opt/docker/bin/loader --`) next to `query-api` (`:11`). The first local `docker build` of both images passed at HEAD `b1f1055` (2026-11-29): `docker image inspect` matches the image contract on entrypoint, user `1001:0`, port 8080 for `query-api` only, no default arguments and a revision label equal to HEAD. Nothing was pushed ([progress.md](docs/agent-runs/phase-17/progress.md) O2; logs `docs/agent-runs/phase-17/logs/task2-*.txt`). The first `query-api` build wrote only to the build cache and loaded no image, and re-running the same command loaded it. The cause is not diagnosed, so check `docker images` if `deploy.sh build-push` prints "No output specified" ([needs-human.md](docs/agent-runs/phase-17/needs-human.md) item 21). Pushing and running the images on AWS is UNVERIFIED.

### Deployment (`dev`, human approval required; only the first plan has been run)

**[scripts/deploy/run-prep.ps1](scripts/deploy/run-prep.ps1)** is a one-shot preparation script for the human, in their own Windows PowerShell 5.1 terminal. It refuses under Claude Code (`CLAUDECODE=1`). It runs steps 1-7a of [prep-commands.md](docs/agent-runs/phase-17/prep-commands.md): preflight, Voyage probe, state bucket and backend file, `dev.local.tfvars`, three secrets, `plan.sh dev` with a plan checksum, and the optional EMR label check. It refuses unless `-EmbeddingModelId` and `-EmbeddingDimensions` are passed, because `scholarchain-defaults.json` holds no embedding or generation model ([needs-human.md](docs/agent-runs/phase-17/needs-human.md) item 19; commands in [run-prep-commands.md](docs/agent-runs/phase-17/run-prep-commands.md)). It has offline tests, [test-run-prep-neptune.ps1](scripts/deploy/test-run-prep-neptune.ps1) (19 passed, 0 failed, rerun by the orchestrator, [progress.md](docs/agent-runs/phase-17/progress.md) O4) and [test-run-prep-cost-count.ps1](scripts/deploy/test-run-prep-cost-count.ps1) (13 passed, 0 failed, and 19 passed, 0 failed for the Neptune test, after the review fixes, orchestrator, Windows PowerShell 5.1; [final-check.md](docs/agent-runs/phase-17/final-check.md) section 1). Neither script is in `docs/agents.md` section 7, so neither is an approved script yet. The committed [prep-run-summary.txt](docs/agent-runs/phase-17/logs/prep-run-summary.txt) is the step-6-only rerun (2026-11-29T16:39:39Z): steps 1 and 6 PASS, steps 2 to 5 and 7a SKIP. The first full run's summary (steps 1, 4, 5 and 6 PASS, steps 2 and 3 SKIP, step 7a FAIL-EVIDENCE, the EMR denial) was replaced in that file; it survives only in the earlier commit `38bdef9`, which I did not re-read (UNVERIFIED here; the denial itself is in [emr-describe-release-label.txt](docs/agent-runs/phase-17/logs/emr-describe-release-label.txt)). No committed file shows the Voyage probe run, so the embedding dimension 1024 was not checked against the model. Whether step 5 created the secrets or reused existing ones is not stated (UNVERIFIED).

All of these scripts need the human-local files named by `SCHOLARCHAIN_BACKEND_CONFIG` and, for plans, `SCHOLARCHAIN_LOCAL_TFVARS`. Both are kept outside the repository; the templates are [infra/terraform/environments/dev.backend.hcl.example](infra/terraform/environments/dev.backend.hcl.example) and [infra/terraform/environments/dev.local.tfvars.example](infra/terraform/environments/dev.local.tfvars.example).

**[scripts/deploy/plan.sh](scripts/deploy/plan.sh)** produces a plan file for human review. It prints the full plan and summarizes every DESTRUCTIVE or SAFETY-REDUCING change.

```
scripts/deploy/plan.sh <env> [--image-tag <40-hex sha>]
```

**[scripts/deploy/deploy.sh](scripts/deploy/deploy.sh)** has four subcommands.

```
scripts/deploy/deploy.sh <env> build-push
scripts/deploy/deploy.sh <env> publish-jobs --jar <name>=<path> [--jar <name>=<path>]...
scripts/deploy/deploy.sh <env> plan
scripts/deploy/deploy.sh <env> verify [--sha <sha>]
```

Between `plan` and `verify`, the human reviews the plan and runs `terraform -chdir=infra/terraform apply plans/<file>.tfplan`.

**[scripts/deploy/rollback.sh](scripts/deploy/rollback.sh)** rolls back to images that already exist for an earlier commit. It never rolls back data.

```
scripts/deploy/rollback.sh <env> plan   --to <40-hex sha>
scripts/deploy/rollback.sh <env> verify --to <40-hex sha>
```

**[scripts/smoke/smoke-test.sh](scripts/smoke/smoke-test.sh)** is a read-only check of buckets, tables, vector indexes, Neptune, the ECS service, target health and HTTP `/healthz` and `/readyz`. It sends no query and reads no data (`scripts/smoke/smoke-test.sh:43-45`). `--cacert` and `--connect-to` pin the self-signed dev certificate (A9). Both need `--base-url`, and the file must contain a `BEGIN CERTIFICATE` line (`smoke-test.sh:11-22`).

```
scripts/smoke/smoke-test.sh <env> [--expect-sha <40-hex sha>] [--base-url https://<host>] \
    [--cacert <absolute pem path>] [--connect-to <host>:<port>:<target host>:<port>]
```

**[scripts/smoke/query-smoke.sh](scripts/smoke/query-smoke.sh)** is the end-to-end check: one real sync query with evidence citations, and its audit entry. It is run by the human only; it refuses unless `SMOKE_HUMAN_RUN=1` is set and refuses inside Claude Code (`query-smoke.sh:5-12`). The token comes from `SMOKE_API_TOKEN`, never the command line (`query-smoke.sh:20-26`, `:42-47`). The pinning flags work as in `smoke-test.sh` (`query-smoke.sh:33-40`). It has never been run against `dev`. Whether it meets every step of Phase 13 condition 4 (query, evidence, idempotency, error path) has not been reviewed at a gate.

```
SMOKE_HUMAN_RUN=1 scripts/smoke/query-smoke.sh <env> --base-url https://<host> \
    --question "<question>" [--auth-scheme bearer|api-key] \
    [--cacert <absolute pem path>] [--connect-to <host>:<port>:<target host>:<port>]
```

### Bounded pipeline reproduction (`dev`, approved cost required; never run)

**[scripts/reproduce/run-bounded-pipeline.sh](scripts/reproduce/run-bounded-pipeline.sh)** starts the Step Functions state machine. The state machine creates a transient EMR cluster and runs the committed job steps. The script writes a provenance run record locally and to S3.

```
scripts/reproduce/run-bounded-pipeline.sh <env>
    --steps-file <repo path to a committed JSON file>
    --dataset-id <id> --dataset-version <version>
    --approved-cost-ref <reference of the human approval>
    [--run-loader] [--timeout-minutes <n>]
```

### Experiments (`local` or `dev`; only local runs exist)

Status of each item, from [docs/results.md](docs/results.md) and [spec-feasibility.md](docs/agent-runs/phase-17/spec-feasibility.md):

| Item | Status |
|---|---|
| G1 entity resolution (`phase16-er-gold`) | DONE, exploratory: two local runs |
| G2 graph fixture (`experiments/phase16-graph-fixture/`) | One run SUCCEEDED (82 of 82 MATCH, `run2-SUCCEEDED-*`); attempts 1, 3 and 4 failed or timed out; byte-identical second run still open. Exploratory, hand-derived expected values. Run time 456 s in the run notes; `run-record.json` gives 03:54:25Z to 04:01:51Z, which is 446 s; the 10 s difference is unexplained ([results.md](docs/results.md)) |
| Exp A, local substitute (`experiments/phase15-a-local-baseline/`) | BUILT NOT RUN (draft) |
| Exp D and G5 (`load-tests/experiment-d/`) | BUILT NOT RUN (draft). The graph was loaded into Neptune on 2026-11-30 (loader exit 0 at 17:09, 12 tables, 12,153 rows, 0 rejected, ledger-verified; nine attempts, see [live-evidence.md](docs/agent-runs/phase-17/live-evidence.md)), but the dev ALB overlay was not done and the stack was torn down after the recording |
| Exp F, behaviour on fakes | BUILT NOT RUN (draft) |
| G4, fake-backed (`experiments/phase16-g4-answer-benchmark/`) | BUILT NOT RUN (draft). Measures mechanics, not model quality |
| Exp A on EMR, Exp B | NOT RUN (EMR denied by an organization policy; also blockers B1-B6) |
| Exp C, Exp E, G3 | NOT RUN, NOT BUILT |
| Phase 15 gate (a scale-out and a scale-in event) | NOT MET: no event has been shown |

**[scripts/experiment/run-experiment.sh](scripts/experiment/run-experiment.sh)** runs one committed, human-approved manifest under `experiments/` or `load-tests/`. It refuses to run (exit 3) unless the manifest hash matches `--approved-sha256` and `--approval-ref` names a committed, signed `docs/agent-runs/<phase>/human-gate.md`. That gate file must contain `APPROVED-EXPERIMENT <manifest path> sha256=<hex> env=<env>`. Reported results also need `CONDITIONS-CLEARED <manifest path> sha256=<hex>`.

```
scripts/experiment/run-experiment.sh <env> <manifest> --approved-sha256 <64-hex>
    --approval-ref <approval file> [--dry-run] [--record-dir <dir>]
```

`--dry-run` runs every check and executes nothing. The approval check now requires the Signature section's decision line to be exactly `Decision: ACCEPT`, with no conditions line (Phase 13 condition 1, finding F4; `scripts/experiment/run-experiment.sh:52-64`). This tightening has not yet been reviewed at a gate. The first approval under it is the [Phase 16 gate](docs/agent-runs/phase-16/human-gate.md) line 6 (`phase16-er-gold`, `env=local`).

### Evidence archiving (no AWS)

**[scripts/evidence/archive-evidence.sh](scripts/evidence/archive-evidence.sh)** copies the evidence of a session into a new, versioned local directory. It never uploads to S3.

```
scripts/evidence/archive-evidence.sh <env> [--label <name>] [--out <dir>]
    [--check-log <file>] [--package-record <dir|latest>]
    [--plan-log <file>] [--plan-file <file>] [--plan-summary]
    [--deploy-log <file>]... [--smoke-log <file>] [--run-record <file>]...
    [--experiment-run <dir>]... [--cloudwatch-export <file>]...
    [--release-notes <file>] [--dry-run]
```

### Teardown (human only)

**[scripts/cleanup/cleanup.sh](scripts/cleanup/cleanup.sh)** is run only by the human, in their own terminal. It refuses to start inside Claude Code (`CLAUDECODE=1`). It lists what a teardown would delete and, if asked, writes a destroy plan. It never applies it.

```
scripts/cleanup/cleanup.sh <env>
scripts/cleanup/cleanup.sh <env> --prepare-teardown-plan \
    --confirm-environment <env> --confirm-account <12-digit account id> \
    --confirm-data-loss I-UNDERSTAND-ALL-DATA-IS-LOST
```

**No backup is kept.** The teardown takes no Neptune final snapshot, and the versioned buckets are force-emptied, old versions included. Read the script header before giving any confirmation.

---

## 5. Limitations and known issues

**Live AWS paths are UNVERIFIED.** That covers deployment, the smoke test, the bounded pipeline, cloud experiments, CloudWatch exports and pushing the Docker images. All stay UNVERIFIED until Phases 14 and 15 run them with recorded human approval (Phase 13 condition 3). Two items moved on 2026-11-29: a plan with a checksum was recorded (second plan at `b8adf9d`, `add=130 change=0 delete=0`, status note above), and the first local `docker build` of both images passed (section 4). Neither is a live-AWS result. Every test result on file is fake-backed: a scripted fake LLM, fixture Neptune, and in-memory stores (Phase 9, 10, 11 and 11b gates).

### Open MAJOR findings

| ID | Finding | Owner | Gate condition | Source |
|---|---|---|---|---|
| R-1 | Claim verification can be bypassed by sentence splitting: an ellipsis or a dotted token such as "U.S." can make a negated description verify | rag-engineer | Phase 11 condition 1: semantic (description) claims are not shown to users in any live deployment until R-1, RR2-F1 and RR2-F2 are fixed and re-reviewed | [Phase 11 gate](docs/agent-runs/phase-11/human-gate.md) |
| RR2-F1 | The cue check reads the bundle snippet, cut at `maxSnippetChars = 600`, not the whole stored field | rag-engineer | as R-1 | [Phase 11 gate](docs/agent-runs/phase-11/human-gate.md) |
| RR2-F2 | Inflections of listed negation cues ("denying", "rejects") and `n't` written with other apostrophes are missed | rag-engineer | as R-1 | [Phase 11 gate](docs/agent-runs/phase-11/human-gate.md) |
| N1 | `GraphService` returns stale edges and per-window metrics from earlier runs, unmarked, over the public HTTP API | service-engineer | Phase 11b condition 1: the `/v1/graph/**` routes are not exposed in any live deployment until `GraphService` applies the run-stamp checks, has a feature test and is re-reviewed | [Phase 11b gate](docs/agent-runs/phase-11b/human-gate.md) |

Closed at the Phase 13b gate (condition 6, [human-gate.md](docs/agent-runs/phase-13b/human-gate.md) line 12): **M6** (script paths with no owner) by `00b58d5`, and **CC-1** (a default Windows clone fails `scripts/check.sh`) by `c14a61f`. The CC-1 clean-clone proof is now filed for Windows: a default clone of `ba29d1f` passed `scripts/check.sh` ([fresh-clone rehearsal](docs/agent-runs/phase-17/fresh-clone-rehearsal.md), "Result"). `core.autocrlf=input` is only an optional fallback now (section 4). Linux and macOS clones are UNVERIFIED.

### Selected open conditions and findings

- **N2 (MINOR, entity-resolution-engineer).** A transitive merge can still pass through an Unresolved aligned-slot draft. Under Phase 11b condition 2, no live entity-resolution or graph build is used for reported results until N2 is fixed with a test and the SP-1 representative rule (N6) is decided. Findings N3 to N14, T-1 and T-2 also stay open ([Phase 11b gate](docs/agent-runs/phase-11b/human-gate.md)).
- **Readiness on dev is not yet run.** Production adapters have existed in code since Phase 13b: the audit sink `DynamoAuditSink` and the researcher directory `GraphResearcherDirectory` ([modules/rag/src/main/scala/StorageBridges.scala](modules/rag/src/main/scala/StorageBridges.scala):29, :128), the model adapter `AnthropicLlm` (`modules/services/src/main/scala/AnthropicLlm.scala:146`), and the wiring, including the read-only Neptune reader ([modules/services/src/main/scala/Wiring.scala](modules/services/src/main/scala/Wiring.scala):159-385). `/readyz` returns 200 only when all three of its checks (`auth`, `queryEngine`, `graphStore`) pass (`modules/services/src/main/scala/Application.scala:253-259`). Whether it does on `dev` is not yet run. Gate history: Phase 10 condition 1 and Phase 12 condition 10 recorded "deployed, not serving" while no adapters existed.
- **One replica by default; state splits above one.** `dev` keeps `query_api_max_capacity = 1` (`infra/terraform/environments/dev.tfvars:92`), so every deploy or rollback has a short outage (Phase 10 condition 2; Phase 12 condition 9). Only the Experiment D overlay `infra/terraform/environments/dev.experiment-d.tfvars.example` raises the max to 3, for that window only (its lines 4-9; human decision D1, 2026-11-28). With more than one replica:
  - Idempotency keys, jobs and query records are held in memory per replica (`InMemoryIdempotencyStore`, `InMemoryJobStore` and `InMemoryQueryRecordStore` at `modules/services/src/main/scala/Stores.scala:52`, `:138`, `:185`, created at `Application.scala:220-222`). The load balancer target group sets no stickiness (`infra/terraform/modules/runtime/ingress.tf:30-59`). So `/v1/jobs/*`, `/v1/explain/*`, `/v1/evidence/*` and `Idempotency-Key` replays can fail when a request reaches another replica, and a scale-in loses the stopped task's records (`infra/terraform/main.tf:386`; `modules/runtime/main.tf:387`).
  - The LLM and embedding spend caps count per process (`modules/core/src/main/scala/Config.scala:603-605`). Worst-case spend multiplies by the task count, and a replaced task starts with a fresh budget (`infra/terraform/main.tf:386`; `load-tests/README.md:70`).
  - Every plan with max above 1 warns through the Terraform check `query_api_multi_replica_splits_state` (`infra/terraform/main.tf:383-388`).
  - The intended fix is a shared store, and it is **not implemented**. The DynamoDB `QuerySession` table exists in Terraform and has a storage adapter (`infra/terraform/modules/dynamodb/main.tf:1-9`; `modules/storage/src/main/scala/Dynamo.scala:119`, `:442`). The idempotency port names it as the production store (`Stores.scala:29-30`), but services still wires only the in-memory stores (`Application.scala:220-222`).
- **No live model or store from the runtime.** No live LLM, Bedrock, Neptune or S3 Vectors call is made from the runtime until a real-model smoke test is filed. The adapter-owner decision was ratified on 2026-11-27 ([docs/agents.md](docs/agents.md) section 3.1), and no real-model smoke test is on file ([phase-audit.md](docs/agent-runs/phase-17/phase-audit.md), Phase 9 condition 1). The Neptune response format of the read path has never been checked against a live endpoint (Phase 9 conditions 1, 2 and 6). The one live Neptune use so far is the bulk load by the loader task on 2026-11-30 (12 tables, 12,153 rows; [live-evidence.md](docs/agent-runs/phase-17/live-evidence.md)); query-api was not exercised against it.
- **Small benchmark.** The `collab-benchmark-v1` benchmark has 18 questions, run so far only with a fake model and fixture data ([modules/rag/src/test/resources/benchmark/collab-benchmark-v1.json](modules/rag/src/test/resources/benchmark/collab-benchmark-v1.json); [Phase 9 gate](docs/agent-runs/phase-09/human-gate.md) line 76). Phase 9 condition 5 originally required 30; the human amended it to keep 18 and document the size instead of extending it ([Phase 13b gate](docs/agent-runs/phase-13b/human-gate.md) signed condition 5, line 11).
- **Spark coverage from `tests/` is blocked.** Category 8 and the Spark halves of categories 6 and 9 are not covered from `tests/` (Phase 11b condition 5).
- **Stale graph data.** Before a second graph run is loaded into the same Neptune cluster, the graph is reloaded under the stamped planner, and N8 and N9 are fixed or accepted (Phase 11b condition 4).
- **Accepted residual risks L-1 to L-6** in claim verification (Phase 11 gate, "Limitations"). Because verification fails closed, most real description text will produce no verified semantic quote.
- **Dev TLS certificate outside Terraform (recorded exception, human decision A9, 2026-11-28; the orchestrator relayed it, and no gate file records it yet).** The ACM certificate and the DNS name of the dev load balancer are not managed by Terraform. This is an accepted exception to the `CLAUDE.md` rule that all AWS infrastructure is in Terraform. With no domain, the human makes a self-signed certificate with `scripts/deploy/make-selfsigned-cert.sh`, which is human-run only (`SELFSIGNED_CERT_HUMAN_RUN=1`) and keeps the key outside every git work tree. The human imports it with the `aws acm import-certificate` command the script prints and keeps the ARN aside until the Experiment D window, when it goes into the `ingress_certificate_arn` placeholder of the overlay, which is merged into the human-local tfvars (outside the repository, `SCHOLARCHAIN_LOCAL_TFVARS`). It is not added to that file beforehand: the overlay would then hold a duplicate key (header, lines 6-45; NEXT 2, lines 237-243). Clients pin it with `--cacert <pem> --connect-to <name>:443:<alb dns>:443` in `scripts/smoke/smoke-test.sh`, `scripts/smoke/query-smoke.sh` and `load-tests/experiment-d/run-load-d.sh` (their headers). Windows curl (Schannel) pinning against a real ALB is **UNVERIFIED**. See [docs/threat-model.md](docs/threat-model.md) section 3a and [docs/runbook.md](docs/runbook.md) 5.5.
- **Graph for the Sunday window (human decision A8(b), 2026-11-28; the orchestrator relayed it, and no gate file records it yet).** The live graph is a bounded load of an existing local pipeline run, not an EMR run: EMR steps after step 0 are BLOCKED by B1-B6 ([scripts/reproduce/steps/README.md](scripts/reproduce/steps/README.md)). The hand-derived G2 `expected.tsv` cannot be compared over HTTP, because `/v1/graph/*` is refused in dev and with ingress on (`infra/terraform/variables.tf:649-657`). The comparison is local only ([docs/runbook-sunday.md](docs/runbook-sunday.md), "A8(b) steps"). If the graph is not loaded and `/readyz` is not 200 by Sunday 12:00 local time, Experiment D and G5 are reported as NOT RUN.
- **Unchecked image and service behaviour.** Whether the container image has the `jdk.httpserver` module, and bash with `/dev/tcp` for the health check, is **UNVERIFIED**: the first local build's contract check does not list them ([progress.md](docs/agent-runs/phase-17/progress.md) O2). So are the ALB and ECS behaviour when `/readyz` fails (Phase 10 and Phase 12 gates).

### Accepted at the Phase 13b gate

The human signed the [Phase 13b gate](docs/agent-runs/phase-13b/human-gate.md) as ACCEPT WITH CONDITIONS on 2026-11-28. These items are accepted as known issues, not fixed.

- **Audit entry before evidence bundle (review-4 F2).** The runtime writes the audit entry, marked `answered` with a `bundleId`, before services stores the evidence bundle, so a failed bundle write leaves the audit pointing to a bundle that does not exist ([review 4](docs/agent-runs/phase-13b/reviews/review-4-a4b2ebf95696cb18d.md) F2; `modules/services/src/main/scala/Wiring.scala`). Accepted for the short single-user dev window only (gate signed condition 1, line 7; [open-items.md](docs/agent-runs/phase-13b/open-items.md) F2).
- **Shared ECS execution role (review-3 F8).** One execution role can fetch all three secrets, although the loader task needs only the Voyage key. Accepted for dev ([review 3](docs/agent-runs/phase-13b/reviews/review-3-a84fdfada0c1e2575.md) finding 8; gate signed condition 2, line 8).
- **Open HTTPS egress (review-3 F9).** The runtime and loader security groups allow HTTPS egress to `0.0.0.0/0`. Accepted for dev ([review 3](docs/agent-runs/phase-13b/reviews/review-3-a84fdfada0c1e2575.md) finding 9; gate signed condition 2, line 8).
- **Audit retention (review-3 F6).** Audit entries expire through a 30-day TTL, while point-in-time recovery covers 35 days (the 35 days is INFERRED as the provider default), and "append-only" is enforced only by the application's conditional put, not by IAM. Accepted for dev ([infra/terraform/locals.tf](infra/terraform/locals.tf):38-47; [review 3](docs/agent-runs/phase-13b/reviews/review-3-a84fdfada0c1e2575.md) finding 6; gate signed condition 2, line 8).
- **Intermittent Spark `PipelineSpec` hang on Windows.** Check run 10 hung in `modules/spark` `PipelineSpec` at 0 CPU for more than 10 minutes and was stopped; the single rerun (run 11) passed ([run 10 log](docs/agent-runs/phase-13b/logs/run10-b30se9uu0-hung.log); [decisions-13b.md](docs/agent-runs/phase-13b/decisions-13b.md) decision 102). It is accepted as an intermittent environment hang and will not be investigated unless it recurs in the final `sbt check` (gate signed condition 4, line 10).

### Timing-sensitive test

`scholarchain.services.Repair2Spec`, test "R2-1: a half-open trial read interrupted at its timeout reopens the breaker, 50 times over" ([modules/services/src/test/scala/Repair2Spec.scala](modules/services/src/test/scala/Repair2Spec.scala)), can fail under heavy machine load. Line 250 waits up to 2 seconds (`waitUntil(2000)`) for the breaker to open.

- **Observed:** on 2026-11-26 a full run failed once, with 2,010 of 2,011 tests passing and the assertion failing at `Repair2Spec.scala:250`. The next run of the same tree passed 2,011 of 2,011.
- **Source:** an orchestrator session observation. The logs are not in the repository, so this is **UNVERIFIED** from repository files.

---

## 6. Cost and Bedrock

### Cost (from repository files)

- **Budget.** [infra/terraform/environments/dev.tfvars](infra/terraform/environments/dev.tfvars) sets `budget_limit_usd = 25`, described as "the human-confirmed cap". An AWS budget only sends alerts; it does not stop spending.
- **Baseline.** The same file gives the dev baseline as "about 155-170 USD/month (INFERRED list prices)" and says to tear the stack down the same day it is stood up.
- **Running task.** The [Phase 12 gate](docs/agent-runs/phase-12/human-gate.md) (condition 9) says a running `query-api` task costs about 18 USD/month (INFERRED list prices). Condition 6 records the 25 USD alert-only budget, same-day teardown, and that the human tracks the course total.
- **Experiment D cost bound.** The manifest caps Experiment D at 7.81 USD worst case, an INFERRED figure from list prices recalled from memory, against the 25 USD course cap. It has 0.0013 USD of margin, and the real price of the generation model `claude-haiku-5-5` is in no file, so the bound is UNVERIFIED and holds only at or below 1.00 USD input and 5.00 USD output per MTok ([run-prep-commands.md](docs/agent-runs/phase-17/run-prep-commands.md) section 9; `load-tests/experiment-d/manifest.txt`).
- **Actual spend.** No verified cost is on file. In the 2026-11-30 live window Cost Explorer showed about 0.00 USD for 11-29 and 11-30 (data lag, UNVERIFIED), and the account monthly budget showed 1.824 USD of 25 at 17:58 local (UNVERIFIED as the project's own spend) ([live-evidence.md](docs/agent-runs/phase-17/live-evidence.md)). The stack was torn down after the recording on 2026-11-30; see live-evidence.md teardown section, to be added by the orchestrator.

### Bedrock

No Bedrock adapter exists. Phase 9 open item 1 records that the Bedrock adapter has no owner in [docs/agents.md](docs/agents.md) and that none was written ([Phase 9 gate](docs/agent-runs/phase-09/human-gate.md)).

The following was reported by the project owner. It is not recorded in any repository file and is **UNVERIFIED**:

- Five Support cases were opened: four denials plus one closed duplicate.
- Denials and blocks: Sonnet 5.5 (case 179541737000206), Haiku 4.5 (179541745600534), Cohere Embed V4 (179541816900270), and the account-level Bedrock block (179567622100216; type Account, "Amazon Bedrock blocked account", opened 2026-11-26 06:57 UTC).
- Closed duplicate: case 179541852200064 (type Account, "Bedrock quotas applied at 0").

Limitation, provider decision. The embedding provider is Voyage and generation uses an Anthropic Haiku-class model ([docs/agents.md](docs/agents.md) section 3.1). The values passed in the prep run were `voyage-4-lite`, dimensions 1024 and `claude-haiku-5-5` (`docs/agent-runs/phase-17/logs/prep-run-20261129T112713Z.log` lines 27-28, a git-ignored log). All three are **UNVERIFIED**: the code comments say so for the embedding model and dimension ([Embedders.scala](modules/storage/src/main/scala/Embedders.scala):64), no file lists valid Anthropic model IDs, and the Voyage probe was skipped in that run.
