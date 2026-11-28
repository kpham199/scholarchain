# Phase 13b gate

## Scope accepted
Phase 13b work commits 3ca528f, 80925d1, ba3fc81, 9a9dfdb, plus the later constitution commits 00b58d5 and c14a61f and the Phase 16 script commit f06d131. The constitution text (CLAUDE.md and the whole of docs/agents.md) was ratified on 2026-11-27; this ratification covers the whole file, not only the drafted sections. The two collector rows proposed in docs/agents.md section 7 are ratified now.

## Conditions
- [x] 1. Carried open items accepted as documented known issues, listed in the README limitations section. F2 (audit entry written before the evidence bundle) is accepted for the short single-user dev window only, and must be listed as a limitation.
- [x] 2. Shared ECS execution role, HTTPS egress to 0.0.0.0/0 and 30-day audit TTL against 35-day PITR are accepted for dev and documented as limitations.
- [x] 3. Unverified items acknowledged. Before the live run I will do: aws emr describe-release-label for emr-spark-8.1.0, aws stepfunctions test-state for the JSONata check, the first docker build, and confirm the Voyage host from the key's own documentation. Results are filed in docs/agent-runs.
- [x] 4. The PipelineSpec hang is accepted as an intermittent Windows environment hang, with no investigation unless it recurs in the final sbt check, and it is documented in README limitations.
- [x] 5. Phase 9 condition 5 is amended: the benchmark stays at 18 questions and this is documented, not extended to 30.
- [x] 6. M6 is closed by 00b58d5. CC-1 is closed by c14a61f; the clean-clone proof is the fresh-clone build on Monday.
- [x] 7. Gold-set hash confirmed as dab52323a9d9f929d9cc57c24befa75d6a910112be367ada75b5db705a92915a. Group 1 manifest is still a draft and needs review before any experiment approval. The dataset_id gap is accepted.

## Not part of this gate
No experiment is approved by this file. Experiment approval, if any, goes in the Phase 16 gate with its own APPROVED-EXPERIMENT line.

### Scope

- Phase 13b: model-provider adapters, Parquet loader, rag bridges, packaging, Terraform updates, service wiring, E2E tests.
- Work commits (all titled "gate pending"): `3ca528f3b33a52bc7e28258de1936357bb6dec86`, `80925d10d22599f56a7e969a9d92bee6a559fa14`, `ba3fc816d8000a9f1d75f796bc666d5a1f7858fa`, `9a9dfdb51cf4286d97dfb9ad276572dc872f1faf` (HEAD at drafting).
- The constitution edit is **not committed**: `CLAUDE.md` (3 lines) and `docs/agents.md` (26 lines) are modified in the working tree. Their header says the text was ratified on 2026-11-27. That edit takes effect only after you ratify it and restart the session (`final-orchestrator-report.md`).
- Not part of 13b: `README.md` (412 lines changed) and the five untracked `docs/*.md` drafts. They need documentation-engineer and a review first.

### Evidence filed

| File | What it is |
|---|---|
| `decisions-13b.md` | Orchestrator decisions 1–102, copied byte-exact from the session scratchpad (sha256 `0ab120f8adcbe9f9ccfe5894c99eef21a1c9551b205c5cddfa1135d71aeeb474`) |
| `checks.md` | All 11 `verify-tests-ran.sh run` runs, with the sbt summary lines quoted, times and test counts |
| `logs/run03…run11-*.log` | Raw outputs of the backgrounded check runs 3–11. Runs 1 and 2 ran in the foreground and exist only in the transcript (quoted in `checks.md`) |
| `logs/scratch-*.log` | Module-scoped test runs, the Terraform test, packaging and adversarial logs from the scratchpad |
| `reviews/review-1…6-*.md` | The six code-reviewer reports, verbatim, with each header naming the round and the commit reviewed |
| `agent-reports/*.md` | The other 21 subagent reports, verbatim |
| `wire-formats.md` | 28 verbatim wire-format and record-shape summaries (Voyage, Anthropic, audit item, evidence bundle, Parquet, loader CLI) |
| `open-items.md` | Open and closed items, each with its ID, severity, owner and source |
| `final-orchestrator-report.md` | The last report to the human, verbatim (2026-11-27T23:47:46Z) |
| `sha256.txt`, `logs/SHA256SUMS` | Hashes of the filed files |

`*.log` is git-ignored, so stage the logs with `git add -f`.

**Check results.** Runs 3, 4, 5, 7, 8, 9 and 11 passed. The last passing run is run 11 (`logs/run11-b6xmuiinc.log`):
- 2,180 tests in all summary lines: 0 failed, 7 ignored, 4 pending (1,741 in the full-suite step).
- 32 min 36 s, ended 17:46:43 local time, marker recorded at the end of the run.
- The marker fingerprint is not printed by the hook, so it was not found.

The failed runs:
- Run 1 failed at `scalafmtSbtCheck`.
- Run 2 failed on a storage compile error.
- Run 6 failed to compile in services and tests.
- Run 10 hung (see condition 6).

The 7 ignored and 4 pending tests predate 13b (decision 29).

### Recommended decision (drafted; the human decides)

Agent recommendation: **ACCEPT WITH CONDITIONS**. Basis:
- The last review (`reviews/review-6-*.md`) is APPROVE-RECOMMENDED, with no BLOCKING or MAJOR finding.
- Run 11 passed.
- Live use stays gated by the conditions below.

### Conditions for the human to tick

#### 1. Carried open items (from `open-items.md` section A; owners as named there)

- Round-3 MINOR 1–3 and NIT 1–3: the Voyage pre-header cancel, unexpected exceptions now retried, the missing race test, the no-op connection assertion, the A3 late-connection gap, and the line-48 scope. Owners: storage-engineer, service-engineer, factory-engineer.
- A1: AnthropicLlm cancel/onSubscribe race. A2: no connection-release test. A4: a throwing bundle store gives 502 for abstained and refused results. Owner: service-engineer.
- Review-4 F2: the audit entry is written before the evidence bundle, so a dangling `bundleId` is possible. **This gates live use.** Owners: rag-engineer and service-engineer.
- Review-4 F4: token caps can be overrun by in-flight calls. F8: no concurrent cap-reservation test. F7: loopback accepted in production config.
- Review-4 F5, re-review R2 and decision 54: no per-property run stamp, so a stale value can survive. Owner: storage-engineer.
- Re-review R1: the production Researcher vertex counts are unproven and need a human-approved read on dev. R3: an ORCID in the question skips the conflict rule (design decision). R4: there is no `resolutionConfidence` column, so the low-confidence rule cannot fire. R5: the default `readCounted` counts nothing.
- Review-3 F4: base image pinned by tag, not digest. F11: the secret ARN regex has no region or account tie. F13: wrong object named in the `Dependencies.scala` header.
- Review-1 MINOR 2: the whole-manifest heap is unbounded (sizing is a human decision). NIT 7 and NIT 8. Decision 6: an all-lower-case `pa-` key is not caught.
- Decision 22: build-engineer wrote the ledger values for parquet, snappyJava and aircompressor. Read-only sign-off from dependency-updater is requested.
- Follow-ups:
  - Owner rag-engineer: remove the `ReaderQueryPort` shim (decision 86).
  - Owner domain-engineer: `services.*` core keys (decision 83).
  - Owner storage-engineer, then infra-engineer: the DynamoDB manifest loader.
  - Owner documentation-engineer: the Phase 7 Parquet-gap text and the runbook placeholders.
  - Owner build-engineer: the loader has no slf4j provider (decision 48).

#### 2. Infrastructure security items (human decisions; infra-engineer drafts)

- **Shared execution role** (review-3 F8; decisions 41, 67): one ECS execution role can fetch all three secrets, while the loader container gets only Voyage. Decide: split the roles per task, or accept.
- **HTTPS egress to `0.0.0.0/0`** (review-3 F9) for the runtime and loader security groups. Decide: restrict (VPC endpoints or a prefix list), or accept.
- **Audit retention** (review-3 F6; decision 36): 30-day TTL against 35-day PITR. "Append-only" is enforced only by the app's conditional put. Decide the retention.

#### 3. Unverified items (no live call was made)

- **F6 (review 4):** MapReduce/Hadoop availability on `emr-spark-8.1.0` is UNVERIFIED. The release page lists Spark only (decision 79). Human action: a read-only `describe-release-label` before the first EMR run.
- **Voyage endpoint host and wire formats:**
  - The configured Voyage host and the request and response shapes are not checked against official docs. The same applies to the Anthropic Messages shape and the `anthropic-version` value.
  - Decision 6 also rests on the unverified Voyage key format.
  - See `wire-formats.md`.
- **Spark/Hadoop patch skew** (decision 81): the jobs are compiled against Spark 4.1.4 and hadoop-client-api 3.4.3, but the cluster runs 4.1.1 and 3.4.2. Unproven until a bounded run.
- **EMR release label** (decisions 42, 78): only `emr-spark-8.1.0` is allowed. EMR 7.x is Spark 3.5/Scala 2.12. The EMR proposal is not enabled, at an INFERRED cost of ~$0.74/h.
- Also UNVERIFIED: JSONata Step Functions execution, the first real `docker build`, the deploy-script `jq` checks, and `jdk.httpserver.maxConnections` on the container JDK.

#### 4. Suspected Spark hang in `PipelineSpec`

- Run 10 (`logs/run10-b30se9uu0-hung.log`; decision 102) hung in `modules/spark` `PipelineSpec`:
  - An executor task was blocked in a NettyRpcEnv FileDownloadChannel socket read.
  - A second task was waiting on its codegen lock.
  - The run sat at 0 CPU for more than 10 minutes. It was stopped and rerun once, and the rerun (run 11) passed.
  - Recorded as an intermittent environment hang on Windows. Code unrelated to this round.
- Decide whether spark-engineer investigates (for example a test timeout, or local-mode settings for file serving). A recurrence would block the definition of done.

#### 5. Evaluation benchmark size

- The benchmark has **18 questions; Phase 9 condition 5 requires 30**. Decide: extend it to 30 (owner: experiment-engineer, with independent question authorship) before Phase 16 runtime evaluation, or amend the condition.

#### 6. Phase 13 conditions closed by commits

- **M6** (Phase 13 condition 2, the matrix binding for `scripts/check.sh`, `scripts/package.sh`, `scripts/experiment/**` and `scripts/evidence/**`): closed by `00b58d5` ("constitution: script ownership, gate-file writers, test-run marker"). The bindings are in `docs/agents.md` section 3. Confirm closed.
- **CC-1** (Phase 13 condition 8, line endings): closed by `c14a61f` (".gitattributes": repo-wide `* text=auto eol=lf`, with the phase-06 logs kept byte-exact). No default-Windows-clone run of `scripts/check.sh` was filed in 13b, so the clean-clone proof is UNVERIFIED. Confirm closed, or ask for that run.

#### 7. Phase 16 offline experiment scripts (added after 13b, same session; for information)

experiment-engineer wrote `experiments/README.md`, `experiments/phase16-er-gold/**` and `experiments/phase16-graph-fixture/**`. None of them has been run, so there are no results. Its report is in the orchestrator's reply of 2026-11-27 and is not filed here.

- **Gold-set hash:** pinned `dab52323a9d9f929d9cc57c24befa75d6a910112be367ada75b5db705a92915a`, the labeled CSV on disk. The orchestrator's order wrongly gave `8ae58225…`, which is the unlabeled queue v2 file. Confirm `dab52323…`.
- **Group 1 (ER metrics, 179 usable pairs):** the manifest is a draft. Running it needs your `APPROVED-EXPERIMENT` line in a signed gate (`experiments/README.md`, "Approval sequence"). Phase 13 F4 (the runner accepts any `Decision:` line) is still open with infra-engineer.
- **Group 2 (hand-checkable graph):** BLOCKED-ON spark-engineer. The fixture is only test code in `PipelineSpec`, and a fixture writer main has been requested. The expected values are hand-derived in `expected.tsv` and `derivation.md`, 82 checks.
- **Manifest format gap:** `dataset_id` cannot name the gold set or the synthetic fixture (`dblp` recorded). Owner: infra-engineer.


## Signature
Name: Kalvin Pham
Decision: ACCEPT WITH CONDITIONS
Date: 2026/11/28
