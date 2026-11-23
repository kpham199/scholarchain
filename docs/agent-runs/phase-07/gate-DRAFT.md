# Phase 7 gate — DRAFT

**Drafted by Claude Code (orchestrator session) on 2026-11-22 for the human to edit and sign. This is not the gate. It does not accept Phase 7. The human writes `human-gate.md` and `commit.txt`.**

Paths are relative to `docs/agent-runs/phase-07/` unless they start with `modules/`, `tests/`, `project/`, `build.sbt` or `.claude/`. A claim with no evidence path is marked UNBACKED. A claim that rests on something not checked in this session is marked UNVERIFIED.

## 1. Scope

| Claim | Evidence |
|---|---|
| Phase 7 delivers the storage layer (S3, Neptune, DynamoDB and S3 Vectors ports, adapters, loaders and tests) in `modules/storage/**`, with no OpenSearch. | `step4-storage-engineer.md`; `repair2-storage-engineer.md` |
| The pre-Phase-7 core fixes F1, F3 and F5 to the load-manifest contract landed in `modules/core`. | `step1-domain-engineer.md` |
| The F10 strict readers landed in `modules/core`. | `repair1-domain-engineer-F10.md` |
| The 26 storage config keys and `ConfigLoader.storage` landed in `modules/core`. | `step3b-domain-engineer-config.md` |
| The AWS SDK 2.57.11 dependencies, the HTTP-client exclusions and the `tests` → `storage` dependency landed in `build.sbt` and `project/Dependencies.scala`. | `step3-build-engineer.md`; `step3-build-engineer-addendum.md`; `step5a-build-engineer-tests-dep.md` |
| The adversarial suites landed in `tests/**`. | `step5b-test-engineer.md`; `repair3-test-engineer.md` |
| No live AWS or Bedrock call was made in this session. | UNBACKED (orchestrator statement). Partial support: `review-report-2.md` §3 "Live AWS in tests: none". |
| Nothing was committed, pushed or staged. HEAD is still 66645fa. | UNBACKED (orchestrator statement; observed in `git status` during the follow-up, which is not filed) |

## 2. Reviewer verdicts

| Review | Verdict | Evidence |
|---|---|---|
| First review | REQUEST_CHANGES. Majors F1–F5, minors F6–F14, nits N1–N4, readings R1–R3. | `review-report.md` |
| Re-review after the repair round | APPROVE ("APPROVE-RECOMMENDED; the human decides"). 0 blocking or major findings; 2 MINOR (M-A, M-B) and 3 NIT (N-A, N-B, N-C). | `review-report-2.md` (last line: `VERDICT: APPROVE`) |

Open re-review findings, none of them blocking:

| Finding | Severity | Owner | Summary |
|---|---|---|---|
| M-A | MINOR | storage-engineer | `confirm` overwrites the loader provenance (`loaderCodeVersion`, `loaderParameters`) of the load it confirms. |
| M-B | MINOR | storage-engineer | A partial same-run Neptune rerun re-ingests tables that the outcome reports as skipped, because the staging prefix is shared. |
| N-A | NIT | storage-engineer, plus infra-engineer and the human for IAM | The bulk-load write path is still public outside storage. |
| N-B | NIT | storage-engineer | One F4 test has no fail-first evidence. |
| N-C | NIT | storage-engineer | The F12 visibility test can pass on stale classes. |

## 3. `sbt check`

| Claim | Evidence |
|---|---|
| The full `sbt check` ran through `bash .claude/hooks/verify-tests-ran.sh run` and exited 0 in 1,025 s, completing Nov 22, 2026 at 10:38:47 AM. | `logs/check-final-2.log` (last lines: `[success] Total time: 1025 s`, `exit=0`) |
| markTestRun reported that formatting, compilation and all tests passed, and the hook recorded the marker. | `logs/check-final-2.log:1504`, `:1506` |
| Test totals per group are 128, 73, 400, 57, 65 and 191 succeeded, all with 0 failed. The `tests` group has 5 ignored and 1 pending. | `logs/check-final-2.log:1477-1502` |
| The 5 ignored tests are the deferred limitations F6, case-only column names, D7, duplicate JSON keys and invisible Unicode. | `repair3-test-engineer.md` §11; `review-report-2.md` §3 |
| The 1 pending test is the CDATA case (`(pending)`). It is pre-existing and not part of Phase 7. | `logs/check-final-2.log:1328`. "Pre-existing" is UNVERIFIED: it was not checked against HEAD. |
| An earlier full check was killed by the low-memory reaper before it finished. No marker was written then. | `logs/check-final.log` (partial) |
| `verify-tests-ran.sh check` exited 0 with no output after the run. | UNBACKED (run in this session, not filed) |
| `sbt fmt` changed layout only. | `logs/fmt.log`; `logs/fmt-verification.md` |
| `Test/compile` was run after fmt. | `logs/test-compile-2.log` |
| storage-engineer's mutation run (fixes disabled: 53 passed, 20 failed) supports fail-before evidence for the repair tests. | `logs/repair2-mutant.log`; `logs/repair2-mutant-f12.log`; `repair2-storage-engineer.md` §5. The logs were copied from the session scratchpad and verified with `cmp`. |
| test-engineer's three new tests have no fail-before evidence. | `repair3-test-engineer.md` §7 |

## 4. Human decisions (recorded verbatim in `decisions-2026-11-22.md`)

| Decision | How it was applied | Evidence |
|---|---|---|
| Route F1 to F5 and the cheap minors to their owners, one agent at a time. Defer the expensive minors as known limitations. | F1–F5, F7, F8, F9, F11 (part), F12, F13 and F14 went to storage-engineer; F10 went to domain-engineer. | `decisions-2026-11-22.md:19,32`; `repair1-*.md`; `repair2-*.md` |
| F4: a table with rejected rows is not plain COMPLETED. Use a distinct status with the reject count, or FAILED. A rerun must not skip it. | The ledger status `COMPLETED_WITH_REJECTIONS` was added. A rerun skips only COMPLETED. | `decisions-2026-11-22.md:20`; `review-report-2.md` (F4 row) |
| F7: a same-run EntityLinkCache write with a different target is a conflict. | The write returns ConditionFailed. `SkippedSameRun` was removed. | `decisions-2026-11-22.md:21`; `review-report-2.md` (F7 row) |
| R1: accept if build-engineer documents the reason. | ACCEPTED. `apache5-client` is excluded, and the reason is documented. | `decisions-2026-11-22.md:29`; `step3-build-engineer.md` §9 |
| R2: accept, no TTL on EvidenceBundle. | ACCEPTED | `decisions-2026-11-22.md:30` |
| R3: accept if table names come from config. | ACCEPTED. The names come from the `storage.table.*` keys. | `decisions-2026-11-22.md:31`; `review-report-2.md` §3 |
| `Versions.awsSdk`: build-engineer owns it now; dependency-updater owns later value changes. | Recorded | `decisions-2026-11-22.md:23` |
| `docs/agent-runs/**`: the orchestrator assembles reports verbatim; documentation-engineer does not write there. | Applied. The reviewer notes drift with `docs/agents.md` §3, which is pending ratification; factory-engineer should amend it. | `decisions-2026-11-22.md:24`; `review-report-2.md` §6 |
| Use `sbt quick` instead of `sbt check` for intermediate checks; later, one full `sbt check` through the hook. | Applied | UNBACKED (given in conversation; `prompt.md` is not filed) |
| Pre-implementation decisions 1–5: no Bedrock, row-source port only, upsert by stable key, domain-engineer adds the config keys. | Applied | `decisions-2026-11-22.md` (top section) |

## 5. Known limitations deferred (not fixed in Phase 7)

| Item | Evidence |
|---|---|
| F6: altered copies of the text in metadata keys are not rejected. It needs a config key and a design for the length bound. | `decisions-2026-11-22.md:33`; `repair3-test-engineer.md` §5 |
| The rest of F11: re-reading after an ambiguous conditional write. | `decisions-2026-11-22.md:33` |
| N1–N4, including the maximum-backoff key, verifying limits and the fingerprint check tied to the Parquet gap. | `decisions-2026-11-22.md:33` |
| The optional AUTHORED-trace check on coauthor evidence. | `decisions-2026-11-22.md:33`; `step4-storage-engineer.md` §9 |
| Case-only column names, duplicate JSON keys, invisible Unicode and D7 (an empty table's fingerprint). | `step1-domain-engineer.md:82`; `repair3-test-engineer.md` §11 |
| Pre-phase F2: scheme-less paths resolve to `file:`; fix before EMR. This is a different F2 from the review's F2, which is fixed. | UNBACKED in this folder (from the Phase 7 prompt; `prompt.md` is not filed) |
| F-B: a clean rerun is needed before any real load. | UNBACKED in this folder (from the Phase 7 prompt) |
| The limitation on `match.*` keys. | UNBACKED in this folder (from the Phase 7 prompt) |
| Re-review findings M-A, M-B, N-A, N-B and N-C (§2). | `review-report-2.md` §4 |
| Gaps: no HAS_TOPIC, RESOLVES_TO, DERIVED_FROM or SUPPORTED_BY edges; no Community, Component, Path or Summary nodes; no source for paper-abstract-v1 or topic-institution-summary-v1; no Parquet reader; no production Embedder; no `storage.dynamoTablePrefix` export loader. | `step4-storage-engineer.md` §7 |
| Every service limit is UNVERIFIED, because the aws-docs MCP was unavailable. | `step4-storage-engineer.md:252-265`; `repair2-storage-engineer.md:123` |
| The scalafmt CLI is missing from PATH, so the format hook cannot run. | `step4-storage-engineer.md` §7; `repair1-domain-engineer-F10.md` |

## 6. Needs live AWS and was not run

None of these were run. Each needs human approval.

| Item | Evidence |
|---|---|
| Terraform by infra-engineer (the human applies): the data bucket and prefixes; the five DynamoDB tables (TTL on QuerySession `expiresAt` only); the S3 Vectors bucket and five indexes (the distance metric needs a human decision); the Neptune cluster with a reader endpoint; the loader IAM role and an S3 VPC endpoint. | `step4-storage-engineer.md:268-276` |
| IAM, a security escalation: a read-only runtime Neptune policy (the action name is UNVERIFIED), and no loader or writer permissions for the rag or services role. | `step4-storage-engineer.md:275`; `review-report-2.md` N-A |
| Real dev values for every `storage.*` config key. | `step4-storage-engineer.md:277` |
| Verify every UNVERIFIED limit, the openCypher CSV format, the Neptune loader status names and payload path, and the PutVectors overwrite semantics against AWS docs. | `step4-storage-engineer.md:278,294`; `review-report-2.md` §5 |
| One bounded live load through an approved script: infra-engineer authors it, deploy-engineer runs it after human approval. The script must pass a clean storage commit as `loaderCodeVersion` and call `NeptuneLoader.confirm` until no table is SUBMITTED. | `step4-storage-engineer.md:278`; `review-report-2.md` §7 |
| The F-B clean rerun before any real load. | UNBACKED in this folder (from the Phase 7 prompt) |
| The real-embedding path (no Bedrock in Phase 7). | `decisions-2026-11-22.md` (decision 2) |

## 7. Not verified in this session

- That the dependency tree has no netty, apache or apache5 clients (`sbt "storage/dependencyTree" "tests/dependencyTree"` was not run). UNVERIFIED. See `review-report-2.md` §5.
- A line-by-line diff of the modified files against 66645fa, to confirm no test was weakened. UNVERIFIED by the reviewer (it has no git tools).

## 8. For the human to write

- `human-gate.md`: the decision (accept, accept with conditions, or reject) and the signature.
- `commit.txt`: the commit hash after the human commits.
- `prompt.md`: the Phase 7 prompt as given. Not filed by the orchestrator; it is the missing backing for the UNBACKED rows above.
