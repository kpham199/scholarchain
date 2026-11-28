# Review 4: code-reviewer a4b2ebf95696cb18d

- Agent id: a4b2ebf95696cb18d
- Agent type: code-reviewer
- Task description (meta.json): Final review: step 5 and infra follow-up
- Start time (first prompt, UTC): 2026-11-27T12:38:08.678Z
- Final report time (UTC): 2026-11-27T12:41:48.688Z
- Commit(s) named in prompt: HEAD 80925d1
- Round reviewed (as stated in prompt): Batch 3 final review - step 5 services (AnthropicLlm, Wiring, N1, graph switch), tests/** svcadv, infra follow-up (uncommitted, HEAD 80925d1)
- Number of returned reports (SubagentHandback calls): 1
- Source: subagents/agent-a4b2ebf95696cb18d.jsonl, last SubagentHandback message

## Prompt, first 40 lines (verbatim)

> Review uncommitted ScholarChain work at HEAD 80925d1 (repo root C:\Users\kalvi\scholarchain). A full `sbt check` is running on exactly this content; services/test 142/0 and the tests/** svcadv + p11adv suites passed module-scoped; Terraform fmt/validate/offline test 76/76 passed; no plan was run. The human ratified the CLAUDE.md outbound-HTTP rule (generation calls only in services via the JDK HTTP client) and docs/agents.md §3.1 (service-engineer owns AnthropicLlm) — note the working-tree copies of CLAUDE.md/docs/agents.md still say "proposed, pending human ratification"; out of scope to review their text.
> 
> In scope:
> 1. modules/services/** (service-engineer): new AnthropicLlm.scala, Wiring.scala; changed Application.scala, GraphService.scala, ServiceSettings.scala, Http.scala (doc); tests AnthropicLlmSpec, GraphRunStampSpec, GraphSwitchSpec, WiringSpec, P13bFakes, and changes in ServiceFakes, Repair1Spec, Repair3Spec. Intent: AnthropicLlm (JDK HttpClient; host allowlist api.anthropic.com https or loopback; no redirects; Haiku-class model ID from config only; per-process caps reserved before each call incl. retries, soft by one call; key read at call time from the configured env var name, redacted, never in errors/logs/toString; bounded response; Bedrock fails closed); ServiceMain wiring with /readyz ready only when fully configured; N1 fix (GraphRunStamps.foreignStamps / currentProperty: foreign-run rows refused, stale/unstamped per-window properties withheld, run-less store fails closed); /v1/graph/** switch OFF by default (no graph routes registered; matching on decoded segments, exact case-sensitive, empty/dot segments 404); evidence bundle persisted after answer (answered results fail closed with 502 if bundle store fails); blank-but-set GRAPH_RUN_ID refused; ReaderQueryPort shim accepting only closed templates.
> 2. tests/** (test-engineer): tests/src/test/scala/svcadv/{SvcAdv,AdversarialSvcRoutingSpec,AdversarialSvcGraphSwitchSpec}.scala.
> 3. infra (infra-engineer): infra/terraform/** changes for emr-spark-8.1.0 allowlist and Spark-only application list (modules/pipeline/main.tf, variables.tf, tests, environments/*), services_graph_run_id / services_graph_api_enabled / code version wiring (main.tf, modules/runtime/*, variables.tf, tests/root.tftest.hcl, environments/*), scripts/deploy/lib/common.sh, scripts/deploy/plan.sh.
> 
> Focus: secret exposure (key in logs/errors/audit/toString), SSRF/host allowlist bypass (userinfo, IDN, IP literals, redirects, scheme), cap bypass (retries, concurrent calls), prompt-injection boundary (instructions vs untrusted data), fail-open readiness, any remaining percent-encoding/normalization bypass of the graph switch, stale-data leaks over HTTP (N1), audit/bundle consistency (audit written before bundle — the author flagged that a withheld answer leaves an audit entry without a bundle), module boundaries (services is the only place for generation calls), tests that would pass without the change, IAM/network changes in Terraform. Severity BLOCKING/MAJOR/MINOR/NIT with file:line, UNVERIFIED list, ownership audit, final verdict. Be concise.

## Final returned message (verbatim)

<!-- BEGIN VERBATIM -->
1. **STATUS:** COMPLETE

2. **REQUEST:** I reviewed the uncommitted work at HEAD 80925d1: modules/services/** (AnthropicLlm, Wiring, Application, GraphService, ServiceSettings, Http, plus the new and changed specs), tests/src/test/scala/svcadv/{SvcAdv,AdversarialSvcRoutingSpec,AdversarialSvcGraphSwitchSpec}.scala, the infra/terraform/** changes, and scripts/deploy/{lib/common.sh,plan.sh}. I had no git diff, so I read the current file contents. The github MCP server failed to connect (bad Authorization header), so I used local reads only.

3. **VERDICT:** APPROVE-RECOMMENDED, provided the running `sbt check` passes. Nothing I found is BLOCKING or MAJOR. Before live use there are two things to settle: the MINOR findings about the audit/bundle residual (F2) and the unbounded body read (F1), and the EMR application check (UNVERIFIED item 3). The human decides.

4. **FINDINGS**

- **F1 MINOR.** `C:\Users\kalvi\scholarchain\modules\services\src\main\scala\AnthropicLlm.scala:243,250-252`.
  - Evidence: `HttpRequest.timeout` plus `BodyHandlers.ofInputStream()`. With a streaming handler, the JDK timeout covers the wait for response headers only. After that, `readBounded` calls `in.readNBytes(limit+1)`, which has no deadline.
  - Why it matters: a slow-dripping body (from a proxy, a fake, or a degraded provider) can block a job thread indefinitely. The job timeout abandons the request but does not free that thread, so repeated stalls can drain the job pool. The size bound holds; the time bound does not.
  - Fix: put a deadline on the body read, for example `sendAsync` plus `orTimeout`, or a watchdog that closes the stream. Add a test with a fake that sends headers and then stalls.
  - Owner: service-engineer.

- **F2 MINOR.** This is the residual the author flagged. `C:\Users\kalvi\scholarchain\modules\services\src\main\scala\Wiring.scala:83-86,96-118`.
  - Evidence: rag writes the audit entry (status `answered`, with `bundleId`) before `persistBundle`. When the bundle put fails, the client gets a 502, but the audit still says `answered` and points to a bundle that does not exist.
  - Why it matters: no unsupported claim is released, but the audit trail no longer matches what was served, and a provenance check would find a dangling `bundleId`.
  - Fix, either way:
    - Preferred: rag-engineer moves the bundle put before the audit write, or gives the runtime a bundle sink.
    - Interim: service-engineer appends a compensating audit record (for example `withheld: bundle_not_persisted`), with a test.
  - Owners: rag-engineer (ordering); service-engineer (interim).

- **F3 MINOR.** `Wiring.scala:101-118`.
  - Evidence: the match `(Some(store), Some(b))` only fails closed when a bundle exists. An `AnswerStatus.Answered` result with `bundle = None` (or `bundles = None`) falls into `case _ => ()` and is released.
  - Why it matters: the doc's promise that "no answered claim is released whose evidence cannot be traced" holds only because rag currently always attaches a bundle. Nothing in services enforces it.
  - Fix: add `case (_, None) if a.status == Answered => throw BundleNotPersisted()`, and a test with a stub engine returning Answered without a bundle.
  - Owner: service-engineer.

- **F4 MINOR.** `AnthropicLlm.scala:109-119,196`.
  - Evidence: the doc says the token caps are "soft by at most one call". The reservation is atomic, but the correction to reported usage is applied only after each call finishes. With N concurrent calls (job threads, and several model calls per answer), each can go over by (reported − estimate), so the total overshoot is up to N calls.
  - Second issue: tokens are reserved once per `complete`, not once per HTTP attempt. A retried attempt that the provider bills (for example a timeout after processing) is not charged.
  - Why it matters: the call cap is hard and correct (atomic per attempt, checked inside the retry). The token caps are softer than documented.
  - Fix: correct the doc to "soft by the in-flight calls", or reserve per attempt. Add a concurrent test, which does not exist yet.
  - Owner: service-engineer.

- **F5 MINOR.** This is a stale-data residual of N1, outside services. The relevant code is `C:\Users\kalvi\scholarchain\modules\services\src\main\scala\GraphService.scala:120-124` and `C:\Users\kalvi\scholarchain\modules\storage\src\main\scala\GraphRead.scala:44-119`.
  - Evidence: edge properties (`jointPublicationCount`, `evidenceWorkIds`, first/last year) and vertex-row properties served on the neighbour path (`w.title`, `w.year`, `i.name`, `v.name`) are covered only by the element's `loadRunId`.
  - Why it matters: the loader only upserts. If the new run leaves such a value empty, an earlier run's value may survive on an element stamped with the current run. The services code follows the storage contract correctly; whether the planner writes those columns as non-empty in every run is unverified. The graph API is OFF and refused in dev by Terraform, so this is gated.
  - Owner: storage-engineer (confirm or add stamps), before the switch is ever turned on.

- **F6 MINOR.** `C:\Users\kalvi\scholarchain\infra\terraform\modules\pipeline\main.tf:106-118`.
  - Evidence: for `emr-spark-*` labels only `Spark` is requested. The comment says Hadoop/YARN/MapReduce is "INFERRED" to be the release base.
  - Why it matters: the hadoop module's MapReduce stage would fail at run time if MapReduce is not installed. This is a correctness risk for stage 4/15 on EMR. It does not change IAM or the network.
  - Owner: infra-engineer, to verify (see UNVERIFIED item 3).

- **F7 NIT.** `AnthropicLlm.scala:316-323` and core `Config.scala:1283-1286` (pre-existing core rule).
  - Evidence: any port on `api.anthropic.com` is accepted, and `http://localhost` / `127.0.0.1` are accepted in production config too.
  - Why it matters: in an ECS awsvpc task, a sidecar on loopback would get the key in plaintext if config were changed. Every bypass I tried is refused: userinfo, query/fragment, a suffix-domain host, a trailing dot, http to Anthropic, decimal or other IP literals, and IDN hosts (`getHost` returns null). Redirects are `NEVER`.
  - Optionally restrict loopback to non-production environments.
  - Owners: domain-engineer (core rule); service-engineer (adapter).

- **F8 NIT.** Missing tests (the behaviour is correct by reading):
  - concurrent cap reservation;
  - an abstained or refused result still being returned when the bundle store fails (`Wiring.scala:116`);
  - a slow response body (see F1).
  - Owner: service-engineer.

Areas checked with no finding:
- **Key exposure:** errors carry the status and the provider's `error.type` token only, scrubbed; the 401 echo test covers this. `toString` shows only the variable name. Log lines carry the prompt ID only. Readiness reports ok or failing only. Wiring problems carry names only.
- **Prompt boundary:** `system` holds the instructions; one user message holds the untrusted data; they are never concatenated.
- **Readiness fails closed:** a missing key, Bedrock, an exhausted budget, a missing run or manifest, or a missing code version all give 503, and a check that throws counts as failing.
- **Graph switch:** routes are filtered at registration and matched on `getRawPath` decoded once, exactly and case-sensitively. Empty segments are 404. `%2F` gives a segment-count mismatch. Dot segments are never resolved. Auth runs before routing, so OFF gives the same 401/404 as an unknown path with no `Allow` header.
- **N1 in services:** foreign rows are refused and not expanded, a node that exists only in another run is 404, a blank run refuses every row, and `run-` is canonicalised to `run:`.
- **Blank `GRAPH_RUN_ID`:** refused without echoing the value.
- **`ReaderQueryPort`:** accepts the closed templates only.
- **Module boundaries:** `services` uses core, rag and storage (including `storage.aws`), which is allowed. Generation HTTP is in services only.
- **Terraform:** no IAM, security-group or network changes. The graph switch is refused in dev and with ingress on. The run ID is validated and required only when `image_tag` is set. The code version is `image_tag`. No secrets are in tfvars or scripts, and the deploy key checks use regexes and never print file content.

5. **UNVERIFIED**

1. The full definition of done: `bash .claude/hooks/verify-tests-ran.sh run`, from the repository root. It is running; the verdict depends on it passing.
2. The Anthropic request format (headers `x-api-key`, `anthropic-version: 2023-06-01`, the response fields, 529 as overloaded). The author marked it UNVERIFIED; it needs a human check against the official Anthropic Messages API documentation.
3. The EMR applications (F6): `aws emr describe-release-label --release-label emr-spark-8.1.0`, run by the human or by infra-engineer with the read-only profile. Confirm that Hadoop MapReduce is available without requesting it.
4. Whether the planner writes edge and vertex-row properties as non-empty in every run (F5): storage-engineer to show it from the `NeptunePlanner` code or tests, for example `sbt "storage/testOnly *Neptune*"`.
5. The `sun.net.httpserver.*` / `jdk.httpserver.maxConnections` properties on the container JDK (pre-existing UNVERIFIED note): `docker run --rm <image> java -XshowSettings:properties -version`.
6. A Terraform plan: none was run. `bash scripts/deploy/plan.sh dev` (human or infra-engineer, with the human-local tfvars).

6. **OWNERSHIP AUDIT**

| Changed path | Writer (as stated by orchestrator) | Owner per docs/agents.md | Match |
|---|---|---|---|
| modules/services/src/main/scala/{AnthropicLlm,Wiring,Application,GraphService,ServiceSettings,Http}.scala | service-engineer | service-engineer (§2; AnthropicLlm §3.1, ratified per orchestrator) | yes |
| modules/services/src/test/scala/{AnthropicLlmSpec,GraphRunStampSpec,GraphSwitchSpec,WiringSpec,P13bFakes,ServiceFakes,Repair1Spec,Repair3Spec}.scala | service-engineer | service-engineer (§3: module tests belong to the module owner) | yes |
| tests/src/test/scala/svcadv/{SvcAdv,AdversarialSvcRoutingSpec,AdversarialSvcGraphSwitchSpec}.scala | test-engineer | test-engineer | yes |
| infra/terraform/** (main.tf, variables.tf, modules/pipeline/main.tf, modules/runtime/{main,outputs,variables}.tf, tests/*.tftest.hcl, environments/*) | infra-engineer | infra-engineer | yes |
| scripts/deploy/lib/common.sh, scripts/deploy/plan.sh | infra-engineer | infra-engineer (§3 `scripts/deploy/**`) | yes |
| CLAUDE.md, docs/agents.md | not stated | factory-engineer | not reviewed (out of scope). Drift: the working-tree text still says "proposed, pending human ratification" although the orchestrator reports ratification. factory-engineer should bring the text in line. |
| README.md, docs/{data-lineage,deliverables,factory-statistics,runbook,threat-model}.md | not stated | documentation-engineer | not reviewed; outside the requested scope. The writer should be confirmed before commit. |

AnthropicLlmSpec.scala:239 also mentions `.claude`-adjacent concerns in no way; no changed path is outside its writer's artifacts.

7. **ROUTED OUT / BLOCKED-ON**

Not blocked. Items for other owners, through the orchestrator:
- **rag-engineer:** audit-before-bundle ordering (F2), and a reader-based `GraphResearcherDirectory` factory so the `ReaderQueryPort` shim can go.
- **storage-engineer:** stale-value survival of unstamped properties (F5).
- **domain-engineer:** loopback over http accepted in production config (F7), and adding `services.*` keys to core (follow-up the author noted).
- **infra-engineer:** verify the EMR applications (F6).
- **factory-engineer:** update the ratification status text in CLAUDE.md and docs/agents.md.
- **human:** Anthropic API format check, and the decision to accept the MINOR findings before live use.

<!-- END VERBATIM -->
