# Open items carried by session d822baaf (Phase 13b)

Compiled from the six code-review final messages (`reviews/`), the agent reports (`agent-reports/`), the orchestrator reports to the human (main transcript) and the decisions log (`decisions-13b.md`, context only). IDs are as named in the session. The ID namespaces overlap: "F1" means a different finding in review 2, review 3 and review 4, so every row names its review.

"Status at end" is the state after the last orchestrator report (2026-11-27T23:47:46Z, `final-orchestrator-report.md`). Severity and owner are as the source message states them. One-line issue texts are short summaries. The verbatim wording is in the cited source file.

## A. Open at session end (carried to the gate or to an owner)

### A1. Round-3 review (review 6, a1a88b1b69e54d0d4, APPROVE-RECOMMENDED). None fixed (decision 101: "one more round, then stop")

| ID (as named) | Severity | Issue | Owner | Source |
|---|---|---|---|---|
| round-3 MINOR 1 (`Embedders.scala:223-225`) | MINOR | Body subscriber missed when the deadline hits before headers. Connection close relies on JDK 16+ abort (CI is JDK 17) | storage-engineer | review-6, final orchestrator report |
| round-3 MINOR 2 (`Embedders.scala:243-244`) | MINOR | Unexpected exceptions are now Retryable (should fail immediately) | storage-engineer | review-6 |
| round-3 MINOR 3 (`VoyageEmbedderSpec.scala`) | MINOR | No unit test for the cancel-before-subscribe race | storage-engineer | review-6 |
| round-3 NIT 1 (`VoyageEmbedderSpec.scala:296-300, 346`) | NIT | "exactly one connection" assertion cannot fail | storage-engineer | review-6 |
| round-3 NIT 2 (`AnthropicLlmSpec.scala:140-146, 196-201`, A3 follow-up) | NIT | A3 test would miss a late second connection | service-engineer | review-6 |
| round-3 NIT 3 (`docs/agents.md:48`) | NIT | New line-48 sentence covers only the "no owner" case of section 6 | factory-engineer | review-6 |

### A2. Review 5 (a4c227cf5b7387a7f, CHANGES-REQUIRED) items still open

| ID | Severity | Issue | Owner | Status at end | Source |
|---|---|---|---|---|---|
| A1 | MINOR | `cancel()`/`onSubscribe` race in AnthropicLlm BoundedBody. A timed-out body can keep being read in the background | service-engineer | carried (fixed only in the storage copy, E1) | review-5; orchestrator reports 21:49Z, 23:47Z |
| A2 | MINOR | F1 test does not check that the connection is released | service-engineer | carried | review-5; orchestrator reports |
| A4 | NIT | For Abstained or Refused results, a throwing bundle store gives a 502 instead of "logged and still returned" (fails closed) | service-engineer | carried | review-5; orchestrator reports |

### A3. Review 4 (a4b2ebf95696cb18d, batch-3 final review, APPROVE-RECOMMENDED) items still open

| ID | Severity | Issue | Owner | Status at end | Source |
|---|---|---|---|---|---|
| F2 | MINOR | Audit entry (status answered, with bundleId) is written before the bundle. A failed bundle put leaves a dangling bundleId. Also decision 84 residual | rag-engineer (ordering), service-engineer (interim) | carried; "stays a gate condition" | review-4; orchestrator reports 13:01Z, 21:49Z, 23:47Z |
| F4 | MINOR | Token caps can be exceeded by the number of in-flight calls. A billed retried attempt is not charged | service-engineer | carried | review-4; orchestrator reports |
| F5 | MINOR | Edge and vertex-row properties have no per-property run stamp (stale value may survive). Same as R2 and decision 54 | storage-engineer | carried; gated (graph API off, refused in dev) | review-4; orchestrator reports |
| F6 | MINOR | MapReduce availability on `emr-spark-8.1.0` is UNVERIFIED (Spark-only application list, decision 79) | infra-engineer, after the human's read-only `describe-release-label` | carried | review-4; orchestrator reports |
| F7 | NIT | Loopback over http accepted in production config | domain-engineer (core rule), service-engineer (adapter) | carried | review-4; orchestrator reports |
| F8 | NIT | Missing tests: concurrent cap reservation (the slow-body part now exists) | service-engineer | carried (partly closed) | review-4; orchestrator report 21:49Z |

### A4. Review 3 (a84fdfada0c1e2575, batch-2 final review, CHANGES-REQUIRED) items still open

| ID | Severity | Issue | Owner | Status at end | Source |
|---|---|---|---|---|---|
| F4 | MINOR | Base image pinned by tag, not by digest | build-engineer (structure), dependency-updater (value) | carried (decision 65, needs registry access) | review-3; decisions 65 |
| F6 | MINOR (human decision) | Audit retention: 30-day TTL against 35-day PITR. "Append-only" is enforced only by the app's conditional put | human; infra-engineer fixed the comment | retention carried for the human (decision 67) | review-3; orchestrator reports 10:42Z onward ("audit retention") |
| F8 | MINOR (IAM, human approval) | One execution role can read all three secrets | infra-engineer, with human approval | carried for the human (decisions 41, 67) | review-3; orchestrator reports ("shared execution role") |
| F9 | MINOR (network, human approval) | HTTPS egress to 0.0.0.0/0 for runtime and loader SGs | human; infra-engineer drafts | carried (decision 67) | review-3; orchestrator reports |
| F11 | NIT | Secret ARN regex does not tie region or account | infra-engineer | carried for the human (decision 67) | review-3; orchestrator report 10:42Z item 3 |
| F13 (NIT 13) | NIT | `project/Dependencies.scala:12` header comment names the wrong object | build-engineer | carried (decision 72, to avoid another full check) | review-3; decision 72 |

### A5. Review 2 re-review residuals (a0dd26cc937bc8854, APPROVE-RECOMMENDED; F1-F6 of the first review closed)

| ID | Severity | Issue | Owner | Status at end | Source |
|---|---|---|---|---|---|
| R1 | MINOR (UNVERIFIED) | Production availability depends on Researcher vertex properties (pair counts) that nothing proves exist | storage-engineer, with dataset/spark to confirm | carried. Needs a human-approved read on dev (decision 58) | review-2; orchestrator report 10:42Z item 4 |
| R2 | MINOR | Stale count from an earlier run could be read as current (same latent gap as decision 54 and review-4 F5) | storage-engineer, then rag-engineer | carried | review-2; decision 58 |
| R3 | MINOR | An ORCID in the question skips the conflict rule | human design decision; owner rag-engineer | carried ("ORCID matches skipping the conflict rule") | review-2; orchestrator reports |
| R4 | MINOR | Low-confidence rule cannot fire in production (no resolutionConfidence column; decisions 34, 53) | rag-engineer (docs); data owner entity-resolution-engineer | carried ("no confidence column") | review-2; orchestrator reports |
| R5 | NIT | Default `readCounted` counts nothing | storage-engineer | carried | review-2; decision 58 |

### A6. Review 1 (aac6dd43949655cab, batch-1, APPROVE-RECOMMENDED) items still open

| ID | Severity | Issue | Owner | Status at end | Source |
|---|---|---|---|---|---|
| MINOR 2 | MINOR | Whole-manifest heap unbounded (documented only; loader heap set by decisions 30, 47) | storage-engineer (sizing decision: human) | carried as open MINOR (decision 18) | review-1; decision 18; storage report 08:59Z item 4 |
| NIT 7 | NIT | Key env var name can point at any non-AWS secret | domain-engineer | carried, no action (decision 21) | review-1; decision 21 |
| NIT 8 | NIT | `--manifest-prefix` has no runId tie | storage-engineer (no action required) | carried, no action (decision 21) | review-1; Checkpoint 1 report 08:53Z |
| decision 6 (finding (a) `pa-` pattern) | MINOR | An all-lower-case `pa-` key would not be caught. Voyage key format UNVERIFIED | domain-engineer | carried to gate as open MINOR | decisions 6; domain-engineer report 08:13Z |

### A7. Other carried items, decisions and UNVERIFIED points (orchestrator and agent reports)

| Item (as named) | Kind | Owner | Source |
|---|---|---|---|
| Wire formats (Anthropic Messages, Voyage embeddings) not checked against official docs | UNVERIFIED | human (read-only check) | service-engineer ab87 report; review-1 UNVERIFIED; review-4 UNVERIFIED item 2; orchestrator 21:49Z, 23:47Z |
| `anthropic-version` value | UNVERIFIED | human | service-engineer ab87 section 9; review-4 |
| Spark 4.1.4-compiled vs 4.1.1 cluster; hadoop-client-api 3.4.3 vs 3.4.2 ("patch-version skew") | UNVERIFIED (decision 81) | carried | decisions 81; orchestrator 13:01Z onward |
| logback-classic bundled in the Hadoop job jar (possible SLF4J clash) | carried (decision 80) | build-engineer | decisions 80; orchestrator reports |
| Loader has slf4j-api but no provider (SDK/Parquet logs dropped) | carried (decision 48; adding logback would be a new dependency) | build-engineer / human | decisions 48 |
| EMR proposal blocked by release label; INFERRED cost ~$0.74/h | carried (decision 42) | human + infra/build/spark | decisions 42; orchestrator 10:42Z item 8 |
| JSONata Step Functions behaviour not executed (`aws stepfunctions test-state` / `validate-state-machine-definition`) | UNVERIFIED | human (read-only) | infra-engineer report 09:44Z; orchestrator 10:42Z item 4, 13:01Z item 2 |
| First real `docker build`; deploy-script `jq` checks never run locally (decision 71) | UNVERIFIED | human / deploy-engineer | build-engineer ae00 report; decisions 71; orchestrator 10:42Z |
| `sun.net.httpserver.*` / `jdk.httpserver.maxConnections` on the container JDK | UNVERIFIED (pre-existing) | human | review-4 UNVERIFIED item 5 |
| Graph run to serve: set `services_graph_run_id` from a published graph run | human action | human | orchestrator 13:01Z item 3 |
| Create the 3 secrets and put full ARNs in `dev.local.tfvars` before any plan | human action | human | orchestrator 10:42Z item 7 |
| Ingress prefix minimum `/16` (review-3 F7, stricter rule) | human approval | human | orchestrator 10:42Z item 3 |
| `ReaderQueryPort` shim in services; rag factory follow-up to remove it | follow-up (decision 86) | rag-engineer | decisions 86; service-engineer ab87 report section 7 |
| `services.*` core keys (graph switch and run ID now services-local env) | follow-up (decision 83) | domain-engineer | decisions 83; service-engineer ab87 report section 7 |
| LoaderMain.productionPorts builds its own Retry with random jitter / thread sleeper | NIT (decision 61) | storage-engineer | decisions 61 |
| New Versions values (parquet, snappyJava, aircompressor) written by build-engineer; dependency-updater owns ledger values | disclosure, read-only sign-off requested (decision 22) | dependency-updater | decisions 22; review-1 OWNERSHIP AUDIT |
| Phase 7 docs still describe the Parquet gap ("decision 3") | docs (decision 13) | documentation-engineer | decisions 13; storage-engineer a279 report |
| `docs/runbook.md` `--run-loader` placeholders | docs | documentation-engineer | infra-engineer report 09:44Z section 8 |
| DynamoDB loader stage unavailable until storage-engineer adds a manifest loader | follow-up | storage-engineer, then infra-engineer | infra-engineer report 09:44Z section 9 |
| Graph run ID known before execution / manifest-prefix layout confirmation | follow-up | spark-engineer, storage-engineer | infra-engineer report 09:44Z section 9 |
| `README.md` (412 lines changed, not by this work) and five untracked `docs/*.md` drafts | leave unstaged; need documentation-engineer and review | documentation-engineer / human | final orchestrator report; review-5 ROUTED OUT |
| This round's `docs/agents.md` edit takes effect only after human ratification and a session restart | constitutional | human | final orchestrator report |
| Intermittent Spark PipelineSpec hang (run 10, decision 102) | environment issue, recorded, not a test failure | none named | decisions 102; final orchestrator report; checks.md run 10 |

## B. Raised in the session and closed before the end (for traceability)

| ID | Review | Severity | Closure |
|---|---|---|---|
| MINOR 1 (decompressed-size bound) | review 1 | MINOR | fixed: 1 GiB footer sum (decision 25) |
| MINOR 3 (embed cap exceeded by one batch) | review 1 | MINOR | fixed as documented soft cap (decision 26) |
| MINOR 4 (unbounded Voyage body) | review 1 | MINOR | fixed: size bound (decision 27) |
| MINOR 5 (CLAUDE.md HTTP wording) | review 1 | MINOR (escalate) | reported (decision 19); constitution amended and ratified by the human |
| NIT 6 (stale ledger comments) | review 1 | NIT | fixed by build-engineer (decision 20) |
| F1 (directory zeroes ER signals) | review 2 first | MAJOR | fixed (decision 51), closed in re-review |
| F2-F6 | review 2 first | MINOR/NIT | closed in re-review. F3's fix regressed truncation and was re-fixed (decision 59) |
| F1 (ALB /v1/graph bypass) | review 3 | MAJOR | carried to step 5, closed by the service-side graph switch (decisions 62, 82) |
| F2 (JSONata single-element arrays) | review 3 | MAJOR | fixed by infra-engineer (decision 63); execution still UNVERIFIED (A7) |
| F3 (.dockerignore owner) | review 3 | MAJOR | binding drafted (decision 64), ratified by the human |
| F5, F10, F12, F7, F14 | review 3 | MINOR/NIT | fixed (decisions 66, 70, 71, 73) |
| F1 (no Anthropic body deadline) | review 4 | MINOR | fixed in round 2 (decision 93) |
| F3 (answered without bundle released) | review 4 | MINOR | fixed in round 2 (decision 94) |
| D1 (added AWS SDK sentence) | review 5 | MAJOR | dismissed: the human dictated the sentence (decision 95) |
| D2 (three stale docs/agents.md sentences) | review 5 | MINOR | fixed in round 3 by factory-engineer |
| A3 (counter read without wait) | review 5 | NIT | fixed in round 3 by service-engineer |
| E1 (Voyage slow-drip) | review 5 | MAJOR | fixed in round 3 by storage-engineer (decision 100) |
| Audit traceability gap (test-engineer) | test-engineer report | provenance | resolved by bundle persistence (decision 84); residual = review-4 F2 |
| Blank `SCHOLARCHAIN_SERVICES_GRAPH_RUN_ID` accepted | test-engineer finding | defect | fixed (decision 89) |

## Not found

- No verbatim, item-by-item "gate list" of open conditions was filed in this session. The gate file is pending (the commits are titled "gate pending"). The list above is compiled from the cited messages.
- Review 2's first-round findings F2, F4, F5 and F6 have no individually named owner text in the orchestrator reports. They are in `reviews/review-2-a0dd26cc937bc8854.md` under "Earlier rounds".
