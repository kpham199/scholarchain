# Explore a2ae30aa8d5229d58

- Agent id: a2ae30aa8d5229d58
- Agent type: Explore
- Task description (meta.json): Read-only gap analysis Phases 14-17
- Start time (first prompt, UTC): 2026-11-27T08:52:46.769Z
- Final report time (UTC): 2026-11-27T08:56:50.414Z
- Commit(s) named in prompt: NOT FOUND (no "HEAD <sha>" in prompt)
- Number of returned reports (SubagentHandback calls): 1
- Source: subagents/agent-a2ae30aa8d5229d58.jsonl, last SubagentHandback message

## Prompt, first 40 lines (verbatim)

> Read-only gap analysis for ScholarChain (repo root C:\Users\kalvi\scholarchain). Do not write, edit or run anything except read-only search/reading (no sbt, no terraform, no AWS, no git writes). Breadth: very thorough.
> 
> Goal: for each of Phases 14–17 in docs/agents.md section 5 (14 Deployment after human approval — deploy-engineer; 15 Data and elasticity experiments — experiment-engineer; 16 Evaluation — experiment-engineer/rag-engineer; 17 Documentation, final report, release — documentation-engineer), list what the repository already has and what is missing before that phase can run. Sources: docs/agents.md (sections 5–8), docs/agent-runs/phase-12 and phase-13 gate files (human-gate.md) and their open conditions, infra/terraform/**, scripts/** (deploy, smoke, reproduce, cleanup, experiment, evidence), .claude/commands/{deploy,run-pipeline,experiment,rollback,incident}.md, experiments/**, load-tests/**, reports/**, docs/final-report, docs/diagrams, docs/demo, and the new drafts docs/deliverables.md, docs/runbook.md, docs/threat-model.md, docs/data-lineage.md, docs/factory-statistics.md. Also note Phase 13b items that block 14–17: the uncommitted Phase 13b work adds a Parquet reader and DynamoDB audit store in modules/storage, model-client config in modules/core; generation adapters are to live in modules/services; keys come as env vars injected from Secrets Manager; ALB ingress limited to one human-supplied CIDR with /v1/graph/** disabled; Bedrock selectable but fails closed. Check whether Terraform already defines: an audit DynamoDB table with TTL on `expiresAt` and IAM for it; Secrets Manager secrets and their injection into ECS/loader tasks for VOYAGE_API_KEY / ANTHROPIC_API_KEY; the SCHOLARCHAIN_DYNAMO_TABLE_AUDIT env var; ALB ingress CIDR variable; /v1/graph/** disabled.
> 
> Output: per phase, a table of gap | evidence (file:line, or "absent: searched X") | owner (from docs/agents.md section 2/3) | blocking? (yes/no) | needs human approval? (yes/no). Then a short ordered list of the minimum work to reach a deployable Phase 14. Never invent results; mark anything not checkable as UNVERIFIED.

## Final returned message (verbatim)

<!-- BEGIN VERBATIM -->
## ScholarChain gap analysis for Phases 14–17

I only read files and ran search commands. I ran no sbt, terraform or AWS commands and wrote nothing. Repository state: HEAD `c14a61f`, plus the uncommitted Phase 13b tree (16 modified files and new `Audit.scala`, `Embedders.scala`, `LoaderMain.scala`, `Parquet.scala` and their specs). There is no `docs/agent-runs/phase-13b` (or phase-14..17) directory.

**Bottom line:** Terraform has none of the five Phase 13b items you asked about. There is no audit table, no secret injection, no `SCHOLARCHAIN_DYNAMO_TABLE_AUDIT`, no limit of one CIDR, and no block on `/v1/graph/**`. The images and the loader cannot be built or deployed either. Phase 14 can therefore only reach "deployed, not serving" until 13b is finished and gated.

### The five Terraform items you asked about

| Item | Defined in Terraform? | Evidence |
|---|---|---|
| Audit DynamoDB table with TTL on `expiresAt`, plus IAM for it | **No.** The module supports a TTL per table, but `local.dynamo_tables` has only 5 tables (RunLedger, EntityLinkCache, QuerySession, EvidenceBundle, ArtifactRegistry). The runtime role's DynamoDB grants cover only `query_session` and `evidence_bundle` (Get/Put) and three tables read-only. The app side expects table `Audit`, hash key `auditId`, TTL `expiresAt`. | `infra/terraform/locals.tf:31-37`; `modules/dynamodb/main.tf:38-44`; `modules/identity/main.tf:181-190`; `modules/storage/src/main/scala/Dynamo.scala:126`; `Audit.scala:16-35` |
| Secrets Manager secrets and their injection as `VOYAGE_API_KEY` / `ANTHROPIC_API_KEY` into ECS and loader tasks | **No.** No `aws_secretsmanager_secret` exists, and the container definitions have no `secrets` block (only `environment`). The ECS execution role has no `secretsmanager:GetSecretValue`, which ECS secret injection needs. Instead, an older design passes one `llm_secret_arn` as `SCHOLARCHAIN_LLM_SECRET_NAME` and grants GetSecretValue on it to the runtime role only (the loader gets nothing). The service API token (`SCHOLARCHAIN_API_TOKEN`) is not injected either; that is Phase 12 condition 10. | `modules/runtime/main.tf:186-217`; `modules/identity/main.tf:137-153` and `:233-247`; `infra/terraform/main.tf:71-72`; `variables.tf:371-380`; app default key names in `modules/core/src/main/resources/scholarchain-defaults.json` and `Config.scala:354-355` |
| `SCHOLARCHAIN_DYNAMO_TABLE_AUDIT` environment variable | **No.** The container environment lists the five other table variables only. | `infra/terraform/main.tf:49-54` |
| ALB ingress CIDR variable | **Partly.** `ingress_allowed_cidrs` is a `list(string)`, required only to be non-empty when ingress is on. Nothing limits it to exactly one CIDR. The security group creates one rule per CIDR. Ingress also needs an ACM certificate ARN. Ingress is off in dev. | `variables.tf:492-507`; `modules/network/security_groups.tf:77-85`; `environments/dev.tfvars:66` |
| `/v1/graph/**` disabled | **No, in both places.** The ALB has a single listener rule forwarding `/*` to query-api. The service still registers both graph routes, and the services settings have no switch to turn them off. Phase 11b condition 1 forbids exposing these routes live. | `modules/runtime/ingress.tf:74-88`; `modules/services/src/main/scala/Application.scala:85-98`; `docs/agent-runs/phase-11b/human-gate.md`, Signature condition 1 |

Two related points:
- **Model IDs are tied to Bedrock grants.** `SCHOLARCHAIN_EMBEDDING_MODEL_ID` and `SCHOLARCHAIN_GENERATION_MODEL_ID` are only set when the Bedrock variables `embedding_model_id` / `generation_model_id` are set, and setting those also adds Bedrock InvokeModel grants (`main.tf:69-70`, `identity/main.tf:40-43`). No `SCHOLARCHAIN_EMBEDDING_PROVIDER` or `SCHOLARCHAIN_GENERATION_PROVIDER` is set, so the app defaults (voyage, anthropic) apply.
- **Outbound HTTPS to Voyage and Anthropic is already possible.** Both workload security groups allow port 443 to 0.0.0.0/0 through the single NAT (`security_groups.tf:120-128`, `dev.tfvars:29`). The rule's description says "AWS APIs", so calling third-party APIs is a network-exposure item for the human to approve.

---

### Phase 14: Deployment after human approval (owner: deploy-engineer)

**Already there:**
- `scripts/deploy/{plan,deploy,rollback}.sh`, `scripts/smoke/smoke-test.sh` and `scripts/evidence/archive-evidence.sh`.
- The `/deploy` command with gates G1–G6.
- `reports/deployments/` and `reports/releases/` (empty).
- Terraform for a single `query-api` with health probes and a circuit breaker, plus observability.
- The runbook draft.

| Gap | Evidence | Owner | Blocking? | Human approval? |
|---|---|---|---|---|
| No audit table, TTL or IAM (see above) | `locals.tf:31-37`, `identity/main.tf:181-190` | infra-engineer | yes (Phase 9 condition 2: no real answers without an audit store) | yes (IAM is a security change) |
| No secret injection for VOYAGE/ANTHROPIC/API token; execution role lacks GetSecretValue | `runtime/main.tf:186-217`, `identity/main.tf:137-153` | infra-engineer | yes | yes (secrets handling) |
| `SCHOLARCHAIN_DYNAMO_TABLE_AUDIT` missing from the container environment | `main.tf:39-73` | infra-engineer | yes | no |
| `/v1/graph/**` not blocked at the ALB or in the service | `ingress.tf:74-88`; `Application.scala:85-98` | infra-engineer (ALB rule) and/or service-engineer (route switch) | yes, if ingress is on | yes (network exposure) |
| CIDR variable not limited to one; certificate and DNS host needed for HTTPS and `--base-url` smoke checks; no Route 53 in Terraform | `variables.tf:492-507`; `smoke-test.sh:20-23` | infra-engineer; human supplies CIDR and certificate | yes, if ingress is on | yes |
| `ServiceMain` still starts with an unconfigured engine and no graph store, so `/readyz` returns 503. No production LLM adapter, no `ResearcherDirectory` or `AuditSink` bridge, no generation adapter (no Anthropic code exists under `modules/*/src/main`) | `Application.scala:254-282`; `rag/RuntimePorts.scala:79-84`; grep for "Anthropic" in main sources found only core config | service-engineer (generation adapter and wiring), rag-engineer (ports/bridges), storage-engineer | yes (Phase 10 condition 1: "deployed, not serving") | no (code), but the 13b gate is needed |
| Adapter-owner decision not ratified in `docs/agents.md` (Phase 9 condition 1); the file never mentions LLM adapters | `phase-09/human-gate.md:107`; grep "adapter" in `docs/agents.md` finds only lines 28 and 103 | factory-engineer | yes (no live LLM call before it) | yes (ratification) |
| `deploy.sh build-push` expects `packaging/docker/<image>/Dockerfile`, which does not exist (`packaging/` is absent). The image is built by sbt-native-packager instead | `deploy.sh:17,116`; `package.sh:44-46,316` | build-engineer (Phase 12 condition 11) and infra-engineer (script) | yes | no |
| No loader image or build definition, although an ECR repo and task definition for `loader` exist. The Step Functions loader step passes only `SCHOLARCHAIN_RUN_ID`, but `LoaderMain` needs `--graph-run`/`--manifest-prefix` and `--stages` arguments | `package.sh:319-321`; `pipeline/main.tf:315-320`; `LoaderMain.scala:41-44` | build-engineer, infra-engineer, storage-engineer | yes, for loading stores | no |
| The loader's DynamoDB stage refuses to run ("no DynamoDB manifest loader") | `LoaderMain.scala:141-142` | storage-engineer | partly (Neptune and S3 Vectors stages exist) | no |
| `.dockerignore` missing (Phase 12 F10) | `ls` shows it absent | build-engineer | no | no |
| Image assumptions not checked: bash with `/dev/tcp` for the health check, JDK httpserver properties | Phase 12 condition 11; Phase 10 condition 4; `runtime/main.tf:142-151` | build-engineer | yes (deploy fails if wrong) | no |
| Pre-plan human inputs not set: Neptune engine and family, `embedding_dimensions` (must match the Voyage model), distance metric, `allowed_account_ids`, emails, state bucket/key, principal ARNs | `dev.tfvars:33-48`; `dev.local.tfvars.example`; `phase-12/repair3-infra-engineer.md:173-185` | human | yes | yes |
| No real plan has been made, so no plan checksum is archived and IAM/KMS policy contents have not been read by a human | `phase-13/human-gate.md:110`; Phase 12 conditions 2, 4, 5 | infra-engineer (plan), human (review/apply) | yes | yes |
| The `query_api_not_ready_behind_alb` check still assumes `/readyz` returns 503 | `main.tf:313-318` | infra-engineer | no (warning only) | no |
| Smoke test is PARTIAL: no query, evidence, idempotency or error-path steps | Phase 13 condition 4; `smoke-test.sh:14-29` | infra-engineer | yes, for a "serving" deploy | no |
| The 13b work is not committed, reviewed or gated; `sbt check` has not been run on it | `git status` | storage-engineer and domain-engineer; code-reviewer; human | yes (`/deploy` G4/G5) | yes (gate) |
| Budget is 25 USD per month against an estimated 155–170 USD per month baseline, so the stack must be torn down the same day | `dev.tfvars:21-25`; Phase 12 condition 6 | human | no | yes |
| Default Windows clone not re-checked after the line-ending fix (`c14a61f`) | `docs/runbook.md:43` | build-engineer | no | no |
| Phase 11 condition 1: semantic claims must stay hidden in any live deployment (R-1 is open) | `phase-11/human-gate.md`, Signature | rag-engineer | yes, for serving answers | no |

### Phase 15: Data and elasticity experiments (owner: experiment-engineer; deploy-engineer runs cloud runs)

**Already there:**
- `scripts/experiment/run-experiment.sh`, which supports two runner types: `local-script` and `bounded-pipeline`.
- `scripts/reproduce/run-bounded-pipeline.sh`.
- The EMR pipeline module (off by default).
- The `/experiment` and `/run-pipeline` commands.

| Gap | Evidence | Owner | Blocking? | Human approval? |
|---|---|---|---|---|
| `experiments/` and `load-tests/` hold only `.gitkeep`: no manifest, steps file, driver or collector | `find` output | experiment-engineer | yes | yes (per-manifest approval) |
| Phase 13 condition 1 (F4) not done: the approval check accepts any `Decision:` line and does not require a `Name:` line or scope to the Signature section | `run-experiment.sh:377-386` | infra-engineer | yes ("No approved experiment runs until this is done") | yes |
| No runner for load tests against the deployed API. A local run removes every token and AWS variable, so it cannot authenticate to the service. The dev runner is the bounded pipeline only | `run-experiment.sh:83-84,114-120` | infra-engineer (runner), experiment-engineer | yes, for load and latency experiments | yes |
| Service elasticity cannot be tested: query-api is capped at 1 replica | `variables.tf:460-466` | human (layout decision); storage-engineer and infra-engineer for durable job stores | yes, for ECS elasticity | yes |
| EMR is off; `emr_release_label` is unset; no pipeline-operator principals; size and cost not approved | `dev.tfvars:69-73`; `variables.tf:519-533`; Phase 6 condition 3 | human; infra-engineer | yes, for cloud data-scale runs | yes (expensive scale change) |
| The dataset manifest has no version field, but `/run-pipeline` G3 needs "dataset ID and version exist in the manifest" | `docs/data-lineage.md:44`; `.claude/commands/run-pipeline.md` G3 | dataset-engineer | yes, for `/run-pipeline` | yes (new data or version records) |
| Reported results are barred until N2 is fixed and the N6 decision is made (Phase 11b condition 2). Graph metrics need the spark-sql-on-tests decision (condition 5). ORCID results need A-F1 (Phase 11 condition 4). A second graph load needs the condition 4 reload | `phase-11b/human-gate.md`, Signature | entity-resolution-engineer, spark-engineer, build-engineer, hadoop-engineer, dataset-engineer | yes, for `results_use: reported` | yes (CONDITIONS-CLEARED line) |
| Phase 7 condition 3 (F2 scheme-less paths) before EMR: UNVERIFIED whether fixed | `phase-07/human-gate.md:23` | storage-engineer | yes, for EMR | no |
| No tool exports CloudWatch metrics; the archive script only accepts files the operator saved | `archive-evidence.sh:38-40` | experiment-engineer (collector) | no | no |
| The bounded pipeline with `--run-loader` depends on the loader image and argument gaps from Phase 14 | above | as in Phase 14 | yes, for store-load experiments | no |

### Phase 16: Evaluation (owner: experiment-engineer, with rag-engineer)

**Already there:**
- ER gold-set evaluation: `docs/agent-runs/phase-05/evaluation-raw.txt` and `phase-11b/evaluation-raw-11b.txt`.
- The fake-backed benchmark `modules/rag/src/test/resources/benchmark/collab-benchmark-v1.json` with `CollabBenchmarkSpec.scala`.
- The factory statistics draft (`docs/factory-statistics.md`, unreviewed, hand counts).

| Gap | Evidence | Owner | Blocking? | Human approval? |
|---|---|---|---|---|
| The benchmark has 18 questions; Phase 9 condition 5 requires 30 before any Phase 16 result | `phase-09/human-gate.md:115` | rag-engineer | yes | no |
| No real-model smoke test is filed (Phase 8 condition 4, Phase 9 condition 1), and the live providers are unfinished 13b work | above | rag-engineer and service-engineer (after 13b) | yes | yes (adapter ratification; spend caps approved) |
| No Graph-RAG evaluation path, harness or manifest under `experiments/` | `docs/deliverables.md:53`; `experiments/` empty | experiment-engineer | yes | yes (manifest approval) |
| Semantic claim verification has open MAJOR findings R-1, RR2-F1 and RR2-F2 | Phase 11 condition 1 | rag-engineer | yes, for semantic-claim metrics | no |
| ER reporting rules: must cite both evaluation files and use the CLUSTER LEVEL section; decision 8 ("217") unanswered | Phase 11b conditions 3 and 9 | entity-resolution-engineer; human | yes, for the next ER evaluation | yes |
| "Group 6" and the other Phase 16 groups are not defined anywhere | `factory-statistics.md:16` | human; experiment-engineer | no | yes (definition) |
| Factory statistics not reviewed | `factory-statistics.md:3-4` | code-reviewer | no | no |

### Phase 17: Documentation, final report, release (owner: documentation-engineer; deploy-engineer writes release records)

**Already there:**
- Drafts: `docs/deliverables.md`, `docs/runbook.md`, `docs/threat-model.md`, `docs/data-lineage.md`, `docs/factory-statistics.md`.
- README rewrite (uncommitted, +412 lines).

| Gap | Evidence | Owner | Blocking? | Human approval? |
|---|---|---|---|---|
| `docs/final-report`, `docs/diagrams` and `docs/demo` hold only `.gitkeep` | `find` output | documentation-engineer | yes | no |
| Every draft carries `<TO BE FILLED AFTER PHASE 13b>` placeholders: secrets, audit trail, loader, providers, rollback of audit data, the IAM section of the threat model | e.g. `runbook.md:45,58-59,82,102,115`; `threat-model.md:28,48,58,67,88`; `data-lineage.md:21-23,83-87` | documentation-engineer (after the 13b gate) | yes | no |
| No release records or deployment reports | `reports/*/.gitkeep` | deploy-engineer | yes | yes (release acceptance) |
| The README and demo must use the real script paths (spec gate NOT MET) | `phase-13/human-gate.md:113,135` | documentation-engineer | yes | no |
| Phase 9 and Phase 12 gate status lines still read "AWAITING HUMAN SIGNATURE" although both are signed | `phase-12/human-gate.md:5`; `factory-statistics.md:191` | human (gate files are human-written) | no | yes |
| The `docs/agents.md` header still says sections 3–10 are "pending ratification", although commit `00b58d5` amended section 3. Whether they are ratified is UNVERIFIED | `docs/agents.md:3`; `git show 00b58d5` | factory-engineer; human | no | yes |
| No phase-14..17 run or evidence folders exist | `ls docs/agent-runs` | orchestrator files them | no | no |

---

### Minimum ordered work to reach a deployable Phase 14

1. **Finish and gate 13b.** The rag bridges (`AuditSink` to `DynamoAuditStore`, `ResearcherDirectory` to `ResearcherNames`) and the generation adapter in `modules/services` (owner: service-engineer) are needed. `ServiceMain` must be wired to the real ports, with Bedrock failing closed. Gate with `sbt check`, then code-reviewer, then `human-gate.md`. Get the human to ratify the adapter-owner amendment in `docs/agents.md` (factory-engineer drafts it; Phase 9 condition 1).
2. **Terraform changes (infra-engineer; the human approves each security change):**
   - an `audit` entry in `local.dynamo_tables` (hash key `auditId`, TTL `expiresAt`, PITR decided by the human);
   - `dynamodb:PutItem` + `GetItem` on that table for the runtime role;
   - `SCHOLARCHAIN_DYNAMO_TABLE_AUDIT` in the container environment;
   - ECS `secrets` entries for VOYAGE_API_KEY (runtime and loader), ANTHROPIC_API_KEY (runtime) and SCHOLARCHAIN_API_TOKEN (runtime), with execution-role GetSecretValue on those exact ARNs; then retire or reconcile `llm_secret_arn`;
   - provider variables set separately from the Bedrock model-ID grants;
   - `ingress_allowed_cidrs` validated to exactly one CIDR;
   - a higher-priority ALB rule answering `/v1/graph/*` with a fixed 404, and/or a service-side route switch (service-engineer);
   - an update to the readiness `check` block;
   - new `terraform test` cases, run by the human.
3. **Build and packaging (build-engineer, with infra-engineer for the script).** Make `deploy.sh build-push` use the sbt-native-packager images, or add `packaging/docker/*`. Add a loader image whose entry point is `scholarchain.storage.LoaderMain`, and give the loader a way to receive `--graph-run`/`--stages` (the state machine currently passes only `SCHOLARCHAIN_RUN_ID`). Add `.dockerignore`. Check bash with `/dev/tcp` in the image.
4. **Smoke test (infra-engineer).** Add the bounded query, evidence fetch, idempotency and error-path steps (Phase 13 condition 4), plus a check that `/v1/graph/**` is refused.
5. **Human pre-plan inputs.** Create the state bucket, backend file and local tfvars: account, Neptune version and family, `embedding_dimensions` matching the Voyage model, metric, emails, state key, principals. Create the Secrets Manager secrets under `aws/secretsmanager`. Provide the ACM certificate and the one CIDR if ingress will be on.
6. **Plan and approval.** Run `plan.sh` / `deploy.sh dev plan` and archive the plan checksum with `archive-evidence.sh`. The human reads the IAM/KMS/policy contents (Phase 12 condition 4), approves the principals (condition 5), applies, and records an approval naming environment, commit and plan (`/deploy` G1–G6).
7. **Deploy.** deploy-engineer runs `build-push`, then `verify` plus the smoke test, and writes `reports/deployments/**`. Semantic claims stay hidden (Phase 11 condition 1) and `/v1/graph/**` stays unexposed (Phase 11b condition 1).

**UNVERIFIED:**
- whether Phase 7 condition 3 (F2) is fixed;
- whether the `docs/agents.md` sections 3–10 are ratified;
- whether the 13b code passes `sbt check` (no run record);
- whether ECS secret injection from `aws/secretsmanager` secrets needs extra KMS grants (not checked against AWS docs).
<!-- END VERBATIM -->
