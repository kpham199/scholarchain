# Review 3: code-reviewer a84fdfada0c1e2575

- Agent id: a84fdfada0c1e2575
- Agent type: code-reviewer
- Task description (meta.json): Review packaging, Terraform, E2E, storage fix
- Start time (first prompt, UTC): 2026-11-27T10:24:31.847Z
- Final report time (UTC): 2026-11-27T10:28:56.841Z
- Commit(s) named in prompt: HEAD 3ca528f
- Round reviewed (as stated in prompt): Batch 2 final review - packaging, Terraform + scripts, E2E tests, storage regression fix (uncommitted, HEAD 3ca528f)
- Number of returned reports (SubagentHandback calls): 1
- Source: subagents/agent-a84fdfada0c1e2575.jsonl, last SubagentHandback message

## Prompt, first 40 lines (verbatim)

> Review uncommitted ScholarChain work (repo root C:\Users\kalvi\scholarchain, HEAD 3ca528f) that has not been reviewed yet. A full `sbt check` is running on exactly this content now; Terraform `fmt`/`validate`/offline `terraform test` (58/58) passed; no plan was run (human runs plan/apply). Out of scope: CLAUDE.md and docs/agents.md (constitutional drafts pending ratification), docs/**, README.md, and modules/rag/** + modules/storage GraphRead first-round changes (already reviewed).
> 
> In scope:
> 1. Packaging (build-engineer): build.sbt, project/Dependencies.scala (object Packaging), packaging/images.tsv, .dockerignore, scripts/package.sh. Intent: sbt-native-packager images query-api (services) and loader (storage, ENTRYPOINT `/opt/docker/bin/loader --` so Step Functions CMD args reach LoaderMain verbatim), eclipse-temurin:17.0.21_9-jre, non-root USER 1001:0, JVM `-XX:InitialRAMPercentage=25 -XX:MaxRAMPercentage=70 -XX:+ExitOnOutOfMemoryError`, a build-time bash /dev/tcp check for the ECS health check; Docker not available locally (images never built).
> 2. Terraform + scripts (infra-engineer): infra/terraform/** (audit DynamoDB table hash auditId, TTL expiresAt, PITR on; runtime role PutItem+GetItem on it only; SCHOLARCHAIN_DYNAMO_TABLE_AUDIT env; ECS secrets VOYAGE_API_KEY (query-api, loader), ANTHROPIC_API_KEY and SCHOLARCHAIN_API_TOKEN (query-api) from Secrets Manager ARN variables required only when image_tag is set; execution role GetSecretValue on exactly those ARNs; old llm_secret_arn design removed; provider variables separate from Bedrock grants; single-CIDR ingress variable with no default, /0 refused; ALB listener rule priority 10 returning fixed 404 for /v1/graph and /v1/graph/*; pipeline loader Command built from validated execution input; EMR proposal only in environments/emr-proposal.tfvars.example), scripts/deploy/lib/common.sh, scripts/deploy/plan.sh, scripts/deploy/deploy.sh (build-push from packaging/images.tsv, entrypoint check before push), scripts/reproduce/run-bounded-pipeline.sh.
> 3. E2E tests (test-engineer): tests/src/test/scala/e2e13b/{E2eWorld,P13bEndToEndSpec}.scala, edits in tests/src/test/scala/ragadv/{CollabAdv,AdversarialCollabIdentitySpec}.scala and AdversarialGraphReadSpec.scala.
> 4. Storage regression fix (storage-engineer): modules/storage/src/main/scala/GraphRead.scala readCounted (filter object rows, then take resultRowLimit; nonObject counted over the full raw result) and modules/storage/src/test/scala/ResearcherNameSpec.scala; plus services fixture modules/services/src/test/scala/ServiceFakes.scala:127.
> 
> Focus: security (IAM least privilege, secret handling, network exposure, injection via Step Functions input / shell in scripts, image hardening), fail-open paths, guard/denylist bypass in scripts, provenance rules, ownership (path vs. owner per docs/agents.md sections 2-3), tests that would pass without the change or weakened assertions, and anything contradicting the intent above. Severity BLOCKING/MAJOR/MINOR/NIT with file:line evidence, list UNVERIFIED items, final verdict. Be concise.

## Final returned message (verbatim)

<!-- BEGIN VERBATIM -->
STATUS: COMPLETE

REQUEST: Review of uncommitted work at HEAD 3ca528f, covering packaging (build-engineer), infra/terraform and scripts (infra-engineer), the e2e13b and ragadv tests (test-engineer), and the GraphRead readCounted fix with its specs (storage-engineer).

VERDICT: CHANGES-REQUIRED. This is a recommendation only; the human decides.

FINDINGS

1. MAJOR: the ALB refusal of /v1/graph can likely be bypassed with percent-encoding.
   - Where: infra/terraform/modules/runtime/ingress.tf:8 and :87-106, together with modules/services/src/main/scala/Http.scala:127-136 and :401-405.
   - Evidence: `HttpSupport.segments(getRawPath)` percent-decodes every segment, including the literal ones. `router.resolve(method, segs)` then matches on the decoded segments. So `/v1/gr%61ph/nodes/x` reaches the GraphService route whenever the ALB path pattern does not decode `%61` first. The ALB comment (ingress.tf:80-86) itself says that whether ALB normalizes percent-encoding is UNVERIFIED.
   - Why it matters: this rule is the only control named for Phase 11b N1 (GraphService serving stale data). The comment calls a "service-side switch" the primary control, but that switch does not exist. Today's mitigations are that ingress is off and the routes require the token.
   - Owner: service-engineer for the primary fix (reject percent-encoded literal segments, or add the graph-route switch). infra-engineer should correct the comment.

2. MAJOR (UNVERIFIED; fails closed): JSONata unwraps single-element arrays, so valid inputs may be rejected.
   - Where: infra/terraform/modules/pipeline/main.tf:166-167 (`$type($inp.steps) = 'array'`) and :206 (`$type($inp.loader.stages) = 'array'`).
   - Evidence: in JSONata, a path that selects a single-element array returns the bare element. That is the documented reason the `[]` keep-array syntax exists. So `steps:[{...}]` would be typed 'object' and `stages:["neptune"]` would be typed 'string', and both would go to InvalidInput. The header (main.tf:151-156) relies on an INFERRED reading of the opposite behaviour.
   - Why it matters: one-step runs and `--loader-stages neptune` (run-bounded-pipeline.sh) would always be refused. That contradicts the stated contract of "1..10 steps, 1..2 stages". No cluster is created, so it fails closed.
   - Owner: infra-engineer.

3. MAJOR (ownership): `/.dockerignore` has no owner.
   - Evidence: docs/agents.md section 3 binds build-engineer's "packaging" only to `packaging/**` (plus the compose files). No row names `.dockerignore`, and it does not appear anywhere in CLAUDE.md, docs/agents.md or .claude/agents/*.
   - Why it matters: section 6 ("Ambiguous ownership") says the agent does not write the file; it reports the gap instead.
   - Owner: factory-engineer, to propose a matrix amendment (for example binding it to build-engineer), followed by human ratification. Until then the file is unowned.

4. MINOR: the base image is pinned by tag, not by digest, and deploy pulls it fresh.
   - Where: project/Dependencies.scala:28 (`eclipse-temurin:17.0.21_9-jre`) and scripts/deploy/deploy.sh:189 (`docker build --pull`).
   - Evidence: the base layers can change between `package.sh` and `build-push`. The context SHA-256 does not cover the base, so the package record and the pushed image can differ silently.
   - Fix: pin `@sha256:...` in Versions.javaBaseImage and record the base digest.
   - Owner: build-engineer for the structure, dependency-updater for the value.

5. MINOR: build-push only checks the entrypoint before pushing.
   - Where: scripts/deploy/deploy.sh:194-198.
   - Evidence: package.sh:326-389 also checks `USER 1001:0`, `CMD []`, EXPOSE or no EXPOSE, the bash-dev-tcp RUN, and loader argv pass-through. build-push builds from its own fresh stage and does not repeat any of these. It could inspect `.Config.User` and `.Config.Cmd`, or run the package.sh checks.
   - Owner: infra-engineer.

6. MINOR (human decision): audit retention, and "append-only" is enforced only by the application.
   - Where: infra/terraform/locals.tf:37-40, main.tf:74-75, modules/identity/main.tf:217-223.
   - Evidence: TTL `expiresAt` with the 30-day app default deletes audit evidence, and PITR only covers 35 days. The runtime role's PutItem can overwrite an existing auditId, because IAM cannot require `attribute_not_exists`. The comment "Append-only" overstates what IAM enforces.
   - Owner: the human decides retention. infra-engineer should correct the comment.

7. MINOR (network exposure, human approval): the ingress CIDR check only refuses /0.
   - Where: infra/terraform/variables.tf:588-591.
   - Evidence: `0.0.0.0/1` and `128.0.0.0/1` (half the internet each) and any /2-/8 pass. Suggest a minimum prefix length, for example /16 or longer.
   - Owner: infra-engineer, with human approval.

8. MINOR (IAM, human approval): one execution role can read all three secrets.
   - Where: infra/terraform/modules/identity/main.tf:172-183.
   - Evidence: the loader task definition uses an execution role that can read ANTHROPIC_API_KEY and SCHOLARCHAIN_API_TOKEN. This is documented, and no operator role can register task definitions (checked operators.tf). Per-task execution roles would be least privilege.
   - Owner: infra-engineer, with human approval.

9. MINOR (network, human approval): HTTPS egress to 0.0.0.0/0 for both the runtime and loader security groups.
   - Where: infra/terraform/modules/network/security_groups.tf:135-143.
   - Evidence: this is documented as the path to Voyage and Anthropic, and it is also an exfiltration path for the loader. It needs explicit human acceptance.
   - Owner: the human; infra-engineer drafts.

10. NIT: the deploy-key check tests that the key is present, not that it has a value.
    - Where: scripts/deploy/lib/common.sh:176 and scripts/deploy/plan.sh:115-117.
    - Evidence: `voyage_api_key_secret_arn = null` passes the check. Terraform validation still refuses it, so this is not fail-open. Separately, deploy.sh:284 calls `sc_local_tfvars` without `deploy`; plan.sh covers that later.
    - Owner: infra-engineer.

11. NIT: the secret ARN regex (variables.tf:427, 443, 459) does not tie the region or account to `allowed_account_ids` or the region in use. Owner: infra-engineer.

12. NIT: plan.sh:148-194 flags deletion-safety changes but not IAM, security-group or listener-rule changes, even though section 6 treats those as security changes. Owner: infra-engineer.

13. NIT: the header comment at project/Dependencies.scala:12 says the base image is "named in [[Packaging]]", but it is in `Versions.javaBaseImage` (line 28). Owner: build-engineer.

14. NIT: the loader-args sandbox in scripts/package.sh:354-387 is not removed when the script dies. Owner: build-engineer.

Checked with no finding:
- GraphRead.readCounted (GraphRead.scala:263-279). The tests ResearcherNameSpec:148-166 and AdversarialGraphReadSpec:142-153 would fail on take-then-filter.
- P13bEndToEndSpec. Assertions are substantive (it includes contrast cases 4b and 5d), and I found no `ignore`, `pending`, `assume` or `|| true` in the in-scope tests.
- Pipeline Command and Step Functions input: every value is regex- or type-checked; the Command is an argv array (no shell); the task definition ARN is bound to the loader family prefix plus a numeric revision.
- run-bounded-pipeline.sh: all JSON is built with `jq --arg`.
- Runtime role: PutItem and GetItem only on the Audit table.
- Bedrock grants are gated on the provider.
- The deny_graph rule has priority 10, below 100; the listener default is 404.
- The health check uses exec-form bash with /dev/tcp, matching the build-time RUN check in build.sbt:37-43.
- No secret values appear in tfvars, the examples or the scripts.

UNVERIFIED
- Definition of done: `bash .claude/hooks/verify-tests-ran.sh run`. The orchestrator reports it is running; I have not seen the output.
- Generated Dockerfile contract and loader `--` pass-through (no Docker needed): `bash scripts/package.sh --allow-dirty --skip-image`.
- Image build, the bash /dev/tcp RUN, and USER 1001:0 in the real image (needs Docker): `bash scripts/package.sh --allow-dirty --require-image`, or `sbt dockerLocal`.
- JSONata behaviour for finding 2 (human, read-only): `aws stepfunctions validate-state-machine-definition --definition file://<rendered>`, then `aws stepfunctions test-state` on ValidateInput with `{"runId":"r1","codeVersion":"<40hex>","steps":[{"name":"a","kind":"spark","job":"j"}]}` and with `loader.stages:["neptune"]`.
- Finding 1, without AWS: a services test (service-engineer or test-engineer) asserting that `GET /v1/gr%61ph/nodes/x` does not reach GraphService. Live check, human only after ingress is approved: `curl -s -o /dev/null -w '%{http_code}' -H 'Authorization: Bearer <token>' https://<alb>/v1/gr%61ph/nodes/x`.
- That the storage fix is load-bearing: revert only the readCounted hunk, then run `sbt "storage/testOnly *ResearcherNameSpec" "tests/testOnly *AdversarialGraphReadSpec"`, and expect failures.
- Terraform offline tests (58/58 as reported): `terraform -chdir=infra/terraform test`.
- That sbt-native-packager Docker/stage clears stale files from the stage directory (comment at deploy.sh:162-165): compare `find modules/*/target/docker/stage -type f` before and after `sbt dockerStage`.

OWNERSHIP AUDIT
I could not see who actually wrote each file, so each writer below is the one the brief claimed.

| Path | Claimed writer | Owner per docs/agents.md | Match? |
|---|---|---|---|
| build.sbt, project/Dependencies.scala (Packaging object, plus the new `Versions.javaBaseImage` val, which counts as structure), scripts/package.sh | build-engineer | build-engineer (Versions values belong to dependency-updater) | yes |
| packaging/images.tsv | build-engineer | build-engineer (`packaging/**`, section 3) | yes |
| .dockerignore | build-engineer | no owner in sections 2 or 3 | MISMATCH (finding 3) |
| infra/terraform/** (including tests and environments) | infra-engineer | infra-engineer | yes |
| scripts/deploy/**, scripts/reproduce/** | infra-engineer | infra-engineer (section 3) | yes |
| tests/src/test/scala/** (e2e13b, ragadv, AdversarialGraphReadSpec) | test-engineer | test-engineer | yes |
| modules/storage/src/main/scala/GraphRead.scala, modules/storage/src/test/scala/ResearcherNameSpec.scala | storage-engineer | storage-engineer | yes |
| modules/services/src/test/scala/ServiceFakes.scala | listed under the storage-engineer item | service-engineer (`modules/services/**`; per section 3, module test trees belong to the module owner) | MISMATCH if storage-engineer or anyone other than service-engineer wrote it; the orchestrator should confirm |

ROUTED OUT / BLOCKED-ON
- Finding 1, primary control: service-engineer. Comment fix: infra-engineer.
- Finding 3 (matrix gap for .dockerignore): factory-engineer, then human ratification.
- Findings 6-9 (retention, ingress CIDR breadth, shared execution role, egress): need explicit human approval as security or network changes. infra-engineer drafts.
- Base image digest value (finding 4): dependency-updater.
- Out of scope and not reviewed: CLAUDE.md, docs/agents.md, docs/**, README.md, modules/rag/**, and the first-round GraphRead changes.
- The github MCP server failed to connect in this session ("Authorization header is badly formatted"); the review used only the local files.
<!-- END VERBATIM -->
