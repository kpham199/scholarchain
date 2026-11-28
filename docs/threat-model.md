# ScholarChain threat model (DRAFT)

Status: DRAFT, written by documentation-engineer in early Phase 17 from the repository state of 2026-11-27 (HEAD `c14a61f` plus an uncommitted Phase 13b working tree). Nothing here has been reviewed or approved. The Phase 13b work is in progress and uncommitted: production storage adapters, `LoaderMain`, the Voyage and Anthropic model providers, secrets injection, and the DynamoDB audit table. Every place it affects is marked `<TO BE FILLED AFTER PHASE 13b>`.

Scope: the agent factory (Claude Code harness, hooks, agents), the data pipeline (datasets, Hadoop, entity resolution, Spark), the stores, the Graph-RAG runtime, the HTTP service, and the AWS infrastructure in `infra/terraform/`.

Notation: "Source" cites the file, and the line or section where useful. "UNVERIFIED" means the repository states it but no filed run exercises it.

## 0. Enforcement limits that apply to every threat

These limits come from `docs/agents.md` section 10 ("The harness does not enforce"). They bound every control listed below.

- Path ownership is not enforced by the harness. The `tools` field cannot restrict paths. Ownership rests on agent instructions, the one-writer audit and code review.
- The dangerous-command guard matches patterns. It cannot catch commands that are deliberately obfuscated (built from variables, encoded, or run through an interpreter). "The guard is a safety net, not a sandbox."
- The test marker proves only that `sbt check` printed success for the current content. It cannot prove that the `check` alias is meaningful or that `sbt`, `bash` or `git` on `PATH` are genuine, and it cannot see a user-profile `BASH_ENV`. The fingerprint stops reuse of a stale result, not a deliberate forgery.
- Hook timeouts fail open. A hook that runs past the Claude Code hook timeout (60 s by default) is treated as a non-blocking error.
- The guard splits commands without regard to quoting. This gives false positives (for example a plan file named `destroy.plan`), not false negatives.
- The Stop hook keeps blocking while untested source changes remain. An agent that cannot pass `sbt check` cannot finish until the human intervenes.

## 1. Prompt injection

| Field | Content |
|---|---|
| Assets at risk | Correctness of Graph-RAG answers; model call budget; agent sessions that read untrusted repository or dataset text |
| Attack paths | (a) Text stored in the graph or descriptions (titles, names, abstracts from DBLP, OpenAlex and Crossref) carries instructions to the synthesis model. (b) A user question carries instructions. (c) Text in a file an agent reads during development tries to steer the agent toward a forbidden action. |
| Existing controls (runtime) | The system prompt says the question, names, titles, descriptions and retrieved text are untrusted content (`modules/rag/src/main/scala/Prompts.scala:32`, `:63`). The model port separates fixed versioned prompt text (system role) from one `untrustedData` string (`modules/rag/src/main/scala/RuntimePorts.scala:26-39`). Semantic context is flagged `"untrusted" -> true` and is quoted, never treated as fact (`modules/rag/src/main/scala/SemanticContext.scala:37`, `:106`; `Evidence.scala:92`, `:272`). Stored strings are neutralised before they enter answer text (`modules/rag/src/main/scala/AnswerText.scala:3`). Untrusted model output and store messages get bounded, control-free rendering (`Prompts.scala:245`). Claim verification fails closed: a claim that cites no evidence, cites an ID not in the bundle, or names a non-canonical subject is UNSUPPORTED (`modules/rag/src/main/scala/Verification.scala:37-48`, `:327-329`). UNSUPPORTED and CONFLICTING both map to `unsupported`, never to supported (`Verification.scala:7`, `:18-19`). Synthesis output is schema-validated with bounded retries (`modules/rag/src/main/scala/Synthesis.scala:87`). Questions are capped at 500 characters and bodies at 16 KiB (`modules/services/src/main/scala/ServiceSettings.scala:59-60`). |
| Existing controls (factory) | PreToolUse guard on every Bash and `call_aws` call (`.claude/settings.json:152-161`). `permissions.deny` (`.claude/settings.json:39-149`). The one-writer rule and "subagents never call each other" (`docs/agents.md` section 1, rules 1-2). No agent message counts as human consent (agent instructions). |
| Residual risk | R-1, RR2-F1 and RR2-F2 are open MAJOR findings in semantic (description) claim verification. Sentence splitting can be bypassed with an ellipsis or a token such as "U.S."; the cue check reads only the first 600 characters (`maxSnippetChars = 600`, `modules/rag/src/main/scala/RuntimeSettings.scala:101`); inflected negation cues are missed (`docs/agent-runs/phase-11/human-gate.md` lines 113, 143-144). Condition 1 of that gate: semantic claims are not shown to users in any live deployment until these are fixed and re-reviewed (`phase-11/human-gate.md` line 351). The live model provider and its prompt handling: `<TO BE FILLED AFTER PHASE 13b>`. No live injection test against a real model: not yet run. |
| Enforcement limits | Section 0. The runtime controls are code paths tested with fakes only (`docs/agent-runs/phase-09/human-gate.md` checklist: "results are accepted as fake- and fixture-backed only"). |

## 2. Data poisoning

| Field | Content |
|---|---|
| Assets at risk | The knowledge graph (researcher identities, coauthor edges, metrics); entity-resolution clusters; answers derived from them |
| Attack paths | (a) Upstream source records (DBLP, OpenAlex, Crossref, ORCID) contain wrong or crafted values. (b) A committed sample is altered. (c) Entity resolution over-merges two people. (d) A stale run's edges or metrics get mixed with the current run. |
| Existing controls | Every sample has a SHA-256 and byte size in `datasets/dataset-manifest.yaml` (for example lines 46-49). `datasets/scripts/validate-manifest.sh` checks them, plus byte budgets and credential or e-mail patterns, as the `dataset-schema` gate of `scripts/check.sh` (lines 22-26). Byte budgets: 500,000 per sample and 2,000,000 total (`dataset-manifest.yaml:12-13`). New sources and licenses need human approval (`docs/agents.md` section 4, dataset-engineer). Entity resolution refuses ORCID conflicts and conflicting DOIs by design (`docs/agent-runs/phase-05/human-gate.md` line 182). The Phase 11b repairs add pairwise cannot-link inside accepted components (ER-1) and demote accepted drafts cut by a split (ER-2) (`docs/agent-runs/phase-11b/human-gate.md` lines 51-52). Stale-run protection: storage stamps each edge and endpoint, and rag reads only current rows; refused rows produce a `stale_graph_data` or `stale_metric` gap (`phase-11b/human-gate.md` lines 55-56). Thresholds and weights stay PROVISIONAL (`phase-05/human-gate.md` line 179). |
| Residual risk | The ER-1 and ER-2 repairs are PARTIAL (N2, N3, N5). N1 (MAJOR): services `GraphService` still returns stale edges and per-window metrics unmarked over the HTTP API (`phase-11b/human-gate.md` line 94). N8: base vertex and edge properties can survive a null across runs. `check.sh` does not validate sample content against the schema documents (`scripts/check.sh:25-26`). The LLM adjudication path is NOT EVALUATED (`phase-05/human-gate.md` line 175). Production store adapters and loader behaviour: `<TO BE FILLED AFTER PHASE 13b>`. |
| Enforcement limits | Section 0. Run-stamp semantics in live Neptune (the openCypher loader's empty-field handling) are UNVERIFIED (`phase-11b/human-gate.md` line 115). |

## 3. Credential exposure

| Field | Content |
|---|---|
| Assets at risk | AWS credentials and profiles, the LLM and embedding API keys, the service API token, GitHub tokens, Terraform state |
| Attack paths | (a) An agent reads or prints a secret file or environment variable. (b) A secret is committed. (c) A secret leaks into logs, experiment outputs or evidence archives. (d) A runtime role reads more secrets than it needs. |
| Existing controls | Secrets come only from AWS Secrets Manager at runtime, or from `.example` placeholder files with dummy values (`CLAUDE.md`, "Secrets"). `permissions.deny` blocks Read/Edit/Write of `**/.env*`, `~/.aws/credentials`, `~/.aws/sso/cache/**`, `~/.ssh/**`, private-key patterns, `.git-credentials`, `.netrc`, Docker, gh and kube configs, `credentials.json`, `**/secrets/**` and `*.tfstate*` (`.claude/settings.json:40-71`). It also denies `aws secretsmanager get-secret-value`, `aws configure get` and `export-credentials`, and `printenv` (`settings.json:144-148`). Guard rule 7 blocks shell reads of secrets and environment dumps; rule 6 blocks secret-value reads through the AWS CLI (`.claude/hooks/guard-dangerous.sh:24-27`). Terraform: the runtime role's LLM secret grant is `GetSecretValue` on one exact ARN only (`infra/terraform/modules/identity/main.tf:233-247`); the plan-verify role denies `secretsmanager:GetSecretValue` and data-plane reads (`infra/terraform/modules/identity/operators.tf:107-124`). The `aws-api` MCP server must use a read-only profile without `secretsmanager:GetSecretValue` (`docs/agents.md` section 9). The GitHub MCP server uses the read-only endpoint with a read-only PAT (`docs/agents.md` section 9). Deploy scripts read no secrets and take AWS credentials from the operator environment (`scripts/deploy/lib/common.sh:16-17`). Backend config and local tfvars live outside the repository (`scripts/deploy/plan.sh:17-24`). |
| Residual risk | F6: UTF-16 or compressed experiment outputs are not effectively secret-screened (`docs/agent-runs/phase-13/human-gate.md` line 128). F5: a file added between the screen and the copy is not screened (line 127). R-12 NIT: an NBSP-only secret name is accepted (`phase-11/human-gate.md` line 123). Secrets injection into the runtime and the model providers' key handling: `<TO BE FILLED AFTER PHASE 13b>`. |
| Enforcement limits | Section 0, obfuscation bullet: a read built from variables or run through an interpreter may not be caught. The MCP read-only scope rests partly on the human configuring the IAM profile (`docs/agents.md` section 9). |

## 4. Over-permission

| Field | Content |
|---|---|
| Assets at risk | AWS account resources; repository artifacts owned by other agents; the agent constitution |
| Attack paths | (a) An agent writes outside its owned paths. (b) An agent approves its own work. (c) An IAM role has more access than its job. (d) An MCP server can mutate. |
| Existing controls | One owner per artifact, no self-approval, reviewers without write tools (`docs/agents.md` section 1, rules 1, 3 and 8; section 2). Minimal tool grants per role (`docs/agents.md` section 4; documentation-engineer has no Bash). Constitutional changes need human ratification and a session restart (`docs/agents.md` section 6). Guard rule 8 blocks shell mutation of constitutional files (`guard-dangerous.sh:28`). PostToolUse `validate-agent-files.sh` checks frontmatter, tool fences and the roster (`settings.json:173`). IAM: separate runtime (read-only on stores), loader, neptune-loader, EMR, Step Functions, ecs-execution and three operator roles; none can write Terraform state or change infrastructure; no wildcard action on a data store (`infra/terraform/modules/identity/main.tf:1-20`, `operators.tf:1-20`). Each operator role is created only when its principal list is non-empty (`operators.tf:1-2`). `aws-api` runs with `READ_OPERATIONS_ONLY=true` and `REQUIRE_MUTATION_CONSENT=true`; the `terraform` MCP server has no `TFE_TOKEN` (`docs/agents.md` section 9). |
| Residual risk | The plan-verify role is ReadOnlyAccess minus a denylist, and the completeness of that denylist is UNVERIFIED (`operators.tf:6-8`). The S3 backend permissions are INFERRED from memory of the Terraform documentation (`operators.tf:22-24`). Phase 13 M6 (script paths with no owner) is now addressed by the `docs/agents.md` section 3 binding, which is still "pending ratification" there. IAM for the audit table and secrets injection: `<TO BE FILLED AFTER PHASE 13b>`. |
| Enforcement limits | Section 0, first bullet: path ownership is not harness-enforced. |

## 5. Denial of service and cost exhaustion

| Field | Content |
|---|---|
| Assets at risk | Availability of the query API; the AWS bill (EMR, model calls, embeddings) |
| Attack paths | (a) Large or many requests. (b) Deep graph expansion. (c) Unbounded model or embedding calls. (d) Launching or resizing EMR clusters. |
| Existing controls | Service limits (`modules/services/src/main/scala/ServiceSettings.scala:48-79`): 16 request threads with 2 reserved for probes, accept backlog 64, job queue 32, graph queue 32, body 16 KiB, question 500 characters, sync timeout 30 s, async timeout 120 s, graph timeout 5 s, circuit breaker after 5 failures for 30 s, graph depth 2, neighbour limit 100, node expansions 50, store caps of 1,000 queries, 1,000 jobs and 10,000 idempotency keys, max connections 512 (UNVERIFIED on the image JDK, line 41). Bearer auth with token variable `SCHOLARCHAIN_API_TOKEN`; metrics require auth (lines 75-76). Expensive scale changes need human approval (`docs/agents.md` section 6). EMR create, terminate and scaling calls are denied (`settings.json:124-131`), and guard rule 6 covers them. The bounded pipeline requires `--approved-cost-ref`; the cluster size is fixed by Terraform and its lifetime by `pipeline_timeout_seconds` (`scripts/reproduce/run-bounded-pipeline.sh:11-15`). The state machine validates its input (`operators.tf:16-17`). Model and embedding call, token and embed caps: `<TO BE FILLED AFTER PHASE 13b>` (the cap keys in `modules/core/src/main/resources/scholarchain-defaults.json` are part of the uncommitted 13b change). |
| Residual risk | Single replica: every deployment and rollback causes a short outage and drops in-memory jobs and idempotency records (`scripts/deploy/rollback.sh:13-15`). N9: stale rows use up the template LIMIT as runs accumulate (`phase-11b/human-gate.md` line 109). Load tests: not yet run (`load-tests/` holds only `.gitkeep`). |
| Enforcement limits | Section 0. Service limits are in code and are not load-tested. |

## 6. Destructive commands

| Field | Content |
|---|---|
| Assets at risk | Stored data (S3, DynamoDB, Neptune, S3 Vectors, OpenSearch); infrastructure; git history; the local machine |
| Attack paths | An agent or script runs `terraform apply` or `destroy`, a destructive AWS call, a force push or hard reset, or a recursive delete. |
| Existing controls | `terraform apply` and `destroy` are run only by the human (`CLAUDE.md`, "Cloud infrastructure"; `docs/agents.md` section 1, rule 4). `permissions.deny` denies Terraform, OpenTofu and Terragrunt apply, destroy and state mutation, force pushes, `git reset --hard`, and the destructive S3, DynamoDB, Neptune, S3 Vectors, OpenSearch, ECR, KMS, EMR, EC2, CloudFormation and IAM calls (`.claude/settings.json:77-147`). Guard rules 1-6 block the same classes and more (deployers such as CDK and Pulumi, ref-deleting pushes, recursive deletes of `/`, `~`, the repo root and `.git`, disk wipes, piping a download into a shell, `s3 sync --delete`), and they are applied to the contents of local scripts up to 3 levels deep (`guard-dangerous.sh:17-30`). The guard fails closed (`guard-dangerous.sh:10-12`; `settings.json:158`). Data destruction is a human decision (`docs/agents.md` section 6). `scripts/cleanup/cleanup.sh` is human-only, refuses to start when `CLAUDECODE=1`, writes only a destroy plan, and needs exact confirmations (`cleanup.sh:4-23`). Deploy scripts refuse a dirty tree, and `publish-jobs` never overwrites an object (`scripts/deploy/deploy.sh:21-27`, `:52`). |
| Residual risk | Teardown keeps no backup: no Neptune final snapshot, S3 versions force-emptied, only AWS's 35-day DynamoDB system backup (`cleanup.sh:25-34`). The `CLAUDECODE=1` refusal is "a heuristic, not a security boundary", and the guard's refusal of `cleanup.sh` for agents is INFERRED, not tested (`cleanup.sh:7-10`). |
| Enforcement limits | Section 0, obfuscation and timeout bullets. |

## 7. Provenance tampering

| Field | Content |
|---|---|
| Assets at risk | Trust in results, evaluations and the final report; approval records; the test marker |
| Attack paths | (a) A record claims the wrong code version or dataset version. (b) A forged or stale `sbt check` marker. (c) A forged approval gate file. (d) Edited evidence logs. |
| Existing controls | Every transformation records the dataset ID and version, code version, parameters and output location (`CLAUDE.md`, "Provenance"). The core `Provenance` record has exactly these fields, and `codeVersion` must match a 7-40 hex commit, optionally `-dirty` (`modules/core/src/main/scala/Records.scala:92-102`). Load manifests carry `runId`, `runRecordPath` and `provenance` (`modules/core/src/main/scala/LoadManifest.scala:332-342`). The test marker is written only by `verify-tests-ran.sh`, with a content fingerprint checked at the start and end of the run; agent writes to the marker are denied (`docs/agents.md` section 10; `settings.json:72-73`). `run-experiment.sh` requires a committed, unmodified manifest whose SHA-256 matches, and a committed human gate file with an `APPROVED-EXPERIMENT` line (`scripts/experiment/run-experiment.sh:34-50`). Plan checksums are archived without copying the plan (`scripts/evidence/archive-evidence.sh:22-30`). Phase gates file `logs/SHA256SUMS` and body SHA-256s for transcribed reports (`docs/agent-runs/phase-13/human-gate.md` lines 75, 79). |
| Residual risk | Git cannot prove who wrote an approval gate file (`run-experiment.sh:47-49`; `phase-13/human-gate.md` line 50). F4: the approval check accepts any `Decision:` value; it must be tightened before the first approved experiment (`phase-13/human-gate.md` lines 38-43). F1 and F2 (index flags, `conditions_ref`) are open (lines 124-125). The dataset manifest has no per-dataset version field, so the pipeline records an operator-supplied version (`run-bounded-pipeline.sh:47-48`). Jar provenance rests on the S3 object path; nothing in the jar proves its commit (`run-bounded-pipeline.sh:37-40`). Transcribed reports are not byte-verified (`phase-13/human-gate.md` line 79). Audit trail of runtime answers (DynamoDB audit table): `<TO BE FILLED AFTER PHASE 13b>`. |
| Enforcement limits | Section 0, marker bullet: the fingerprint can be recomputed by anyone with git. |

## 8. Open items for the owners

- Live verification of every control above that touches AWS: not yet run (`docs/agent-runs/phase-13/human-gate.md` condition 3).
- Every section marked `<TO BE FILLED AFTER PHASE 13b>`: storage-engineer, rag-engineer, domain-engineer and infra-engineer, after the Phase 13b gate.
