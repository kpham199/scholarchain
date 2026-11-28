# ScholarChain

ScholarChain is a Scala 3 project. It builds a scholarly knowledge graph with Hadoop MapReduce and Apache Spark, stores it on AWS, and answers questions with a Graph-RAG runtime. The roster of agents, who owns which artifact, the lifecycle routing, and the escalation rules are in the authority matrix imported at the end of this file.

## Module dependency boundaries

The sbt build has these modules. An arrow means "may depend on". Any dependency not listed is forbidden. There must be no cycles.

| Module | Path | May depend on |
|---|---|---|
| core | `modules/core` | nothing internal (shared records, stable IDs, serialization and config contracts) |
| hadoop | `modules/hadoop` | core |
| entity-resolution | `modules/entity-resolution` | core |
| spark | `modules/spark` | core, entity-resolution |
| storage | `modules/storage` | core |
| rag | `modules/rag` | core, storage |
| services | `modules/services` | core, rag, storage |

- `core` never depends on Hadoop, Spark, AWS SDKs or HTTP libraries.
- `hadoop` and `spark` never depend on `storage`, `rag` or `services`. Their outputs reach the stores only as files that follow `core` contracts and are loaded by `storage` loaders.
- Outbound HTTP (ratified by the human on 2026-11-27; a constitutional change under the escalation rules in `docs/agents.md`): `storage` may make outbound calls only to the configured embedding-provider host, only through the JDK HTTP client (`java.net.http`, no new library), and only with spend caps and API-key redaction. AWS service calls through the AWS SDK remain permitted in storage, as before. Generation calls stay in `services`. No other module makes outbound HTTP. `rag` never depends on HTTP transport.
- `services` is the only inbound HTTP layer and the only place for generation calls.
- Nothing depends on `services`.
- Tests under `tests/` may depend on any module.
- Changing this table is a constitutional change (see the escalation rules in `docs/agents.md`).

## Definition of done

- `sbt check` is the repository definition of done. It must pass at the repository root before any agent reports implementation work as complete. The `check` command alias is defined in the sbt build by build-engineer, and it must cover formatting checks, compilation of every module, and all tests.
- The Stop hook enforces this. After any source change, completion is refused until a successful `sbt check` has been recorded against the exact current source content.
- Run the check as exactly `bash .claude/hooks/verify-tests-ran.sh run`, from the repository root, as its own Bash call. It runs `sbt check` and records the result itself. A full check takes about 15 minutes, and the harness moves any Bash command longer than about 180 s to the background: wait for it to finish, start no other sbt, and edit no source file until it ends. A plain `sbt check` is not recorded once it has been moved to the background.
- Every behavior change needs a feature test that fails without the change and passes with it. A change without such a test is not done.

## Ownership

- One owner per artifact. Each artifact class has exactly one writing agent, listed in `docs/agents.md`. An agent writes only its own artifacts. Anything else is declined and routed through the orchestrator to the owner.
- Subagents never invoke one another. All routing passes through the orchestrator.
- No agent approves its own work. Constitutional changes take effect only after human ratification and a session restart.

## Provenance

- Every data transformation records provenance: input dataset ID and version (from the dataset manifest), the code version (git commit), parameters, and output location.
- Every runtime claim produced by the Graph-RAG runtime cites the evidence it rests on (graph node or edge IDs, document or chunk IDs, and the retrieval step). A claim without evidence is reported as unsupported, never presented as fact.
- Every reported result (experiments, evaluation, final report) points to the raw output and run record it came from. Results are never invented or estimated in place of a measurement.

## Secrets

- Secrets come only from AWS Secrets Manager at runtime, or from approved local placeholder files that hold dummy values. Placeholder files end in `.example` and are never named `.env*`, for example `local.env.example`. They live inside the owning agent's artifact paths.
- Never commit, print, log, or read real secrets in an agent session. Reads of `.env*`, credential files and private keys are denied by `.claude/settings.json` and by the dangerous-command guard.

## Cloud infrastructure

- All AWS infrastructure is defined in Terraform under `infra/terraform/`.
- Agents only run `terraform fmt`, `validate` and `plan`. `terraform apply` and `terraform destroy` are denied for every agent. The human reviews the plan and applies it.
- Direct mutation through the AWS console, or ad-hoc CLI or SDK calls that create, change or delete infrastructure, is never an implementation path. If something exists only because someone clicked it in a console, it is a defect to be brought under Terraform.
- Destructive AWS operations (delete, terminate, remove, bucket removal, IAM mutation, key deletion, unreviewed EMR scale changes) are denied by the harness.

## Working efficiently

These rules reduce cost and noise. They never replace a gate, a review, an ownership rule or a human approval.

- Run `sbt check` once per batch of edits, at the end, on the final content. The definition of done above is unchanged: it must still pass, and the Stop hook still requires it for the exact current source content.
- Read only the ranges you need. The orchestrator may delegate wide read-only exploration to read-only subagents. This moves no write and no review: owners still write their own artifacts, and reviewers still review.
- When blocked, return `BLOCKED-ON` once, with the exact command and its output as evidence and the required owner, then make no more tool calls.
- Each phase ends with a gate file. A new session starts from that gate file plus the phase prompt, not from the old conversation.
- Reports use a short fixed format. This never overrides the report contract in a role's own agent file.
- Mechanical work may use a cheaper model. This changes no ownership and no review requirement.

## Authority matrix

@docs/agents.md
