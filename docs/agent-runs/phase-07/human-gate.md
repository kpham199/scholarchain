# Phase 7 human gate: store adapters and loaders

Reviewer: Kalvin Pham
Date prepared: 2026-11-22
Status: ACCEPT WITH CONDITIONS

Paths are relative to `docs/agent-runs/phase-07/` unless they start with `modules/`, `tests/`, `project/`, `build.sbt`, `.claude/` or `docs/`. A claim with no filed evidence is marked UNBACKED. A claim that rests on something not checked is marked UNVERIFIED.

## Decision requested

I am asked to accept the Phase 7 deliverables:

- `modules/storage/**` (storage-engineer): ports, AWS SDK v2 adapters and loaders for S3, Neptune, DynamoDB and S3 Vectors, plus their fakes and contract tests. No OpenSearch. Evidence: `step4-storage-engineer.md`; `repair2-storage-engineer.md`.
- `modules/core/**` (domain-engineer): the pre-Phase-7 load-manifest fixes F1, F3 and F5, the F10 strict readers, and the 26 `storage.*` config keys with `ConfigLoader.storage`. Evidence: `step1-domain-engineer.md`; `repair1-domain-engineer-F10.md`; `step3b-domain-engineer-config.md`.
- `build.sbt` and `project/Dependencies.scala` (build-engineer): AWS SDK 2.57.11, the netty/apache/apache5 HTTP-client exclusions, and the `tests` → `storage` (test->test) dependency. Evidence: `step3-build-engineer.md`; `step3-build-engineer-addendum.md`; `step5a-build-engineer-tests-dep.md`.
- `tests/**` (test-engineer): the adversarial storage suites. Evidence: `step5b-test-engineer.md`; `repair3-test-engineer.md`.

Decision: ACCEPT WITH CONDITIONS

Conditions (recorded 2026-11-22 at the human's instruction):
1. storage-engineer fixes M-A and M-B before any live load. N-A, N-B and N-C are follow-ups.
2. No live AWS load until all of these are done: the human has applied the Terraform; the IAM read-only runtime policy is approved; real `storage.*` values are set; the UNVERIFIED limits and formats are checked against AWS docs; and the F-B clean rerun is done.
3. Pre-phase F2 (scheme-less paths) is fixed before EMR.
4. The deferred limitations stay recorded as known gaps.
5. `prompt.md` is filed to back the UNBACKED rows.
6. factory-engineer amends `docs/agents.md` §3 for the `docs/agent-runs/**` and `Versions.awsSdk` rulings.

Accepted commit: 3b32c8edad8f7745e0208387874ab38252200485

## Evidence

- Verbatim agent reports:
  - `step1-domain-engineer.md`
  - `step2-storage-engineer-dependency-note.md`
  - `step3-build-engineer.md`, `step3-build-engineer-addendum.md`
  - `step3b-domain-engineer-config.md`
  - `step4-storage-engineer.md`
  - `step5a-build-engineer-tests-dep.md`, `step5b-test-engineer.md`
  - `repair1-domain-engineer-F10.md`, `repair2-storage-engineer.md`, `repair3-test-engineer.md`
- Verbatim review reports: `review-report.md` (first review), `review-report-2.md` (re-review).
- `decisions-2026-11-22.md`: the human's decisions, verbatim, and the orchestrator's application of them.
- Raw logs in `logs/`:
  - `check-final.log`: an earlier full check, killed by the low-memory reaper before it finished. No marker was written.
  - `check-final-2.log`: the passing full `sbt check`.
  - `fmt.log`, `fmt-verification.md`: the one approved `sbt fmt` run and the check that it changed layout only.
  - `test-compile.log`, `test-compile-2.log`, `quick-final.log`.
  - `repair2-mutant.log`, `repair2-mutant-f12.log`: storage-engineer's mutation runs, copied from the session scratchpad and checked byte-identical with `cmp`.
- `gate-DRAFT.md`: the draft this file was made from.
- Not filed: `prompt.md` (the Phase 7 prompt) and `commit.txt`. See "For the human to write".

## Entry conditions from the Phase 6 gate

| Phase 6 condition | Evidence |
|---|---|
| 1. storage-engineer's four load-manifest conditions (code-review F4) are met before Phase 7 starts. | `docs/agent-runs/phase-06/review-report-contract.md` (review of the pre-Phase-7 contract work, `VERDICT: APPROVE`); `step1-domain-engineer.md` (the F1, F3, F5 fixes made at the start of Phase 7). Whether all four conditions are fully met was not re-checked condition by condition in this phase: UNVERIFIED. |
| 2. spark-engineer fixes N1 to N5 with the F4 adaptation. | `docs/agent-runs/phase-06/review-report-contract.md:57-62` (N1 to N5 rows, with test locations). |
| 3. The EMR run stays deferred. | No EMR run was made in Phase 7. UNBACKED (orchestrator statement). |
| 4. All parameter values stay PROVISIONAL. | Not changed in Phase 7. UNBACKED (orchestrator statement). |

## Human decisions (recorded verbatim in `decisions-2026-11-22.md`)

| Decision | How it was applied | Evidence |
|---|---|---|
| Pre-implementation 1: use `sbt quick` for intermediate checks. | Applied. One full `sbt check` was run at the end through the hook. | `decisions-2026-11-22.md:5`; `logs/check-final-2.log` |
| Pre-implementation 2: "Approve, no Bedrock". | No `bedrockruntime`. Storage defines an Embedder port with a local fake only. | `decisions-2026-11-22.md:6`; `step3-build-engineer.md` |
| Pre-implementation 3: "Row-source port only". | `TableRowSource` port; no Parquet reader (known gap). | `decisions-2026-11-22.md:7`; `step4-storage-engineer.md` §7 |
| Pre-implementation 4: "Upsert by stable key". | Same-runId reload skipped through `isIdempotentSkip`; ledger records the runId. | `decisions-2026-11-22.md:8` |
| Pre-implementation 5: domain-engineer adds the config keys. | Added. | `decisions-2026-11-22.md:9`; `step3b-domain-engineer-config.md` |
| Route F1 to F5 and the cheap minors to their owners; defer the expensive minors. | F1–F5, F7, F8, F9, F11 (part), F12, F13, F14 to storage-engineer; F10 to domain-engineer. | `decisions-2026-11-22.md:19,32`; `repair1-*.md`; `repair2-*.md` |
| F4: a table with rejected rows is not plain COMPLETED; a rerun must not skip it. | New ledger status `COMPLETED_WITH_REJECTIONS`; a rerun skips only COMPLETED. | `decisions-2026-11-22.md:20`; `review-report-2.md` (fix verification, F4) |
| F7: a same-run EntityLinkCache write with a different target is a conflict. | The write returns ConditionFailed; `SkippedSameRun` removed. | `decisions-2026-11-22.md:21`; `review-report-2.md` (fix verification, F7) |
| R1: accept if build-engineer documents the reason. | ACCEPTED: `apache5-client` excluded, reason documented. | `decisions-2026-11-22.md:22,29`; `step3-build-engineer.md` §9 |
| R2: accept, no TTL on EvidenceBundle. | ACCEPTED. | `decisions-2026-11-22.md:22,30` |
| R3: accept if table names come from configuration. | ACCEPTED: names come from `storage.table.*`. | `decisions-2026-11-22.md:22,31`; `step3b-domain-engineer-config.md` |
| `Versions.awsSdk`: build-engineer owns it now; dependency-updater owns later value changes. | Recorded. | `decisions-2026-11-22.md:23` |
| `docs/agent-runs/**`: the orchestrator assembles reports verbatim. | Applied. Drift with `docs/agents.md` §3 (pending ratification) remains; factory-engineer should amend it. | `decisions-2026-11-22.md:24`; `review-report-2.md` §6 |
| After the fixes: `sbt fmt` once, `Test/compile` once, re-enable skipped tests, one full `sbt check`, rerun code-reviewer. | Done in that order. | `decisions-2026-11-22.md:25`; `logs/fmt.log`; `logs/fmt-verification.md`; `logs/test-compile-2.log`; `repair3-test-engineer.md`; `logs/check-final-2.log`; `review-report-2.md` |

## Review

- **First review** (code-reviewer): REQUEST_CHANGES. Majors F1–F5, minors F6–F14, nits N1–N4, readings R1–R3. Evidence: `review-report.md`.
- **Repair:** domain-engineer (F10), storage-engineer (F1–F5, F7–F9, F11 part, F12–F14), test-engineer (re-enabled the skipped tests). Evidence: `repair1-domain-engineer-F10.md`, `repair2-storage-engineer.md`, `repair3-test-engineer.md`.
- **Re-review:** APPROVE ("APPROVE-RECOMMENDED; the human decides"). No blocking or major findings. Evidence: `review-report-2.md` (last line `VERDICT: APPROVE`). Open findings, none blocking:

| Finding | Severity | Owner | Summary |
|---|---|---|---|
| M-A | MINOR | storage-engineer | `confirm` overwrites the loader provenance (`loaderCodeVersion`, `loaderParameters`) of the load it confirms. |
| M-B | MINOR | storage-engineer | A partial same-run Neptune rerun re-ingests tables reported as skipped, because the staging prefix is shared. |
| N-A | NIT | storage-engineer; infra-engineer plus human for IAM | The bulk-load write path is still public outside storage. |
| N-B | NIT | storage-engineer | One F4 Neptune test has no fail-first evidence. |
| N-C | NIT | storage-engineer | The F12 visibility test can pass on stale classes. |

Source: `review-report-2.md` §4.

The reviewer found no ownership violation, no module-boundary violation, no secrets and no live AWS calls in tests (`review-report-2.md` §4, closing list).

## Tests

- The full `sbt check` ran through `bash .claude/hooks/verify-tests-ran.sh run` and PASSED: 1025 s, completed Nov 22, 2026 at 10:38:47 AM, `exit=0`. Evidence: `logs/check-final-2.log:1503-1507`.
- markTestRun reported that formatting, compilation and all tests passed, and the hook recorded the marker. Evidence: `logs/check-final-2.log:1504,1506`.
- Test totals, all with 0 failed:
  - Contract-test step: 374 and 64 succeeded (`logs/check-final-2.log:477,482`).
  - Full test step: 128, 73, 400, 57, 65 and 191 succeeded (`logs/check-final-2.log:1477-1502`).
  - The 191 group (`tests`) has 5 ignored and 1 pending.
- The 5 ignored tests are deferred limitations (`logs/check-final-2.log:1365,1374,1379,1418,1425`):
  - case-only column names, D7 (empty-table fingerprint), duplicate JSON keys, invisible Unicode in evidence IDs (domain-engineer);
  - F6, altered copies of the text in metadata keys (storage-engineer).
- The 1 pending test is the CDATA case (`logs/check-final-2.log:1328`). That it predates Phase 7 is UNVERIFIED (not checked against HEAD 66645fa).
- An earlier full check was killed by the low-memory reaper before it finished (`logs/check-final.log`, partial).
- `sbt fmt` changed layout only (`logs/fmt.log`; `logs/fmt-verification.md`). `Test/compile` was run after fmt (`logs/test-compile-2.log`).
- storage-engineer's mutation run (fixes disabled: 53 passed, 20 failed) supports fail-before evidence for the repair tests (`logs/repair2-mutant.log`; `logs/repair2-mutant-f12.log`; `repair2-storage-engineer.md` §5).
- test-engineer's three new tests have no fail-before evidence (`repair3-test-engineer.md` §7; `review-report-2.md` §5).
- `verify-tests-ran.sh check` exited 0 with no output during the follow-up. UNBACKED (run in session, not filed).
- No Phase 7 source file under `build.sbt`, `project/`, `modules/core`, `modules/storage` or `tests/src` was modified after `logs/check-final-2.log` was written (only `target/` build outputs were newer). UNBACKED (orchestrator `find -newer` check on 2026-11-22, not filed).
- A later full `sbt check` that also included the uncommitted Phase 8 rag code passed (`docs/agent-runs/phase-08/logs/check.log`, 887 s, exit 0). It is not the Phase 7 gate run.

## Known limitations deferred (not fixed in Phase 7)

| Item | Evidence |
|---|---|
| F6: altered copies of the text in metadata keys are not rejected; needs a config key and a length-bound design. | `decisions-2026-11-22.md:33`; `repair3-test-engineer.md` §5 |
| The rest of F11: re-reading after an ambiguous conditional write. | `decisions-2026-11-22.md:33` |
| N1–N4, including the maximum-backoff key, verifying limits and the fingerprint check tied to the Parquet gap. | `decisions-2026-11-22.md:33` |
| The optional AUTHORED-trace check on coauthor evidence. | `decisions-2026-11-22.md:33`; `step4-storage-engineer.md` §9 |
| Case-only column names, duplicate JSON keys, invisible Unicode and D7 (an empty table's fingerprint). | `step1-domain-engineer.md:82`; `repair3-test-engineer.md` §11 |
| Pre-phase F2: scheme-less paths resolve to `file:`; fix before EMR. (A different F2 from the review's F2, which is fixed.) | Listed as deferred in `review-report-2.md` §7. Its definition is UNBACKED in this folder (from the Phase 7 prompt; `prompt.md` is not filed). |
| F-B: a clean rerun is needed before any real load. | Listed in `review-report-2.md` §7. Definition UNBACKED in this folder (from the Phase 7 prompt). |
| The limitation on `match.*` keys. | Listed in `review-report-2.md` §7. Definition UNBACKED in this folder (from the Phase 7 prompt). |
| Re-review findings M-A, M-B, N-A, N-B and N-C. | `review-report-2.md` §4 |
| Gaps: no HAS_TOPIC, RESOLVES_TO, DERIVED_FROM or SUPPORTED_BY edges; no Community, Component, Path or Summary nodes; no source for paper-abstract-v1 or topic-institution-summary-v1; no Parquet reader; no production Embedder; no `storage.dynamoTablePrefix` export loader. | `step4-storage-engineer.md` §7 |
| Every service limit is UNVERIFIED, because the aws-docs MCP was unavailable. | `step4-storage-engineer.md:252-265`; `repair2-storage-engineer.md:123` |
| The scalafmt CLI is missing from PATH, so the per-file format hook cannot run. | `step4-storage-engineer.md` §7; `repair1-domain-engineer-F10.md` |

## MANUAL ACTION REQUIRED

Nothing below was run. Each item needs human approval. No live AWS or Bedrock call was made in Phase 7: UNBACKED as a whole-session statement; partly supported by `review-report-2.md` §4 ("Live AWS calls in tests: none").

| Item | Evidence |
|---|---|
| Terraform by infra-engineer (the human applies): the data bucket and prefixes; five DynamoDB tables (TTL on QuerySession `expiresAt` only); the S3 Vectors bucket and five indexes (distance metric needs a human decision); the Neptune cluster with a reader endpoint; the loader IAM role and an S3 VPC endpoint. | `step4-storage-engineer.md:268-276` |
| IAM (security escalation): a read-only runtime Neptune policy (action name UNVERIFIED), and no loader or writer permissions for the rag or services role. | `step4-storage-engineer.md:275`; `review-report-2.md` N-A, §7 |
| Real dev values for every `storage.*` config key. | `step4-storage-engineer.md:277` |
| Verify every UNVERIFIED limit, the openCypher CSV format, the Neptune loader status names and payload path, and the PutVectors overwrite semantics against AWS docs. | `step4-storage-engineer.md:278,294`; `review-report-2.md` §5 |
| One bounded live load through an approved script (infra-engineer authors, deploy-engineer runs after human approval). It must pass a clean storage commit as `loaderCodeVersion` and call `NeptuneLoader.confirm` until no table is SUBMITTED. | `step4-storage-engineer.md:278`; `review-report-2.md` §7 |
| The F-B clean rerun before any real load. | `review-report-2.md` §7; definition UNBACKED in this folder |
| The real-embedding path (no Bedrock in Phase 7). | `decisions-2026-11-22.md:6` |

## Disclosures and follow-ups

1. Nothing has been committed, pushed or staged. HEAD is 66645fa. UNBACKED (orchestrator observation of `git status`, not filed).
2. The dependency tree was not checked for netty, apache or apache5 clients (`sbt "storage/dependencyTree" "tests/dependencyTree"` not run). UNVERIFIED (`review-report-2.md` §5).
3. A line-by-line diff of the modified files against 66645fa, to confirm no test was weakened, was not done. UNVERIFIED (`review-report-2.md` §5).
4. Ownership drift: `docs/agents.md` §3 (pending ratification) still names documentation-engineer for `docs/agent-runs/**` and does not record the `Versions.awsSdk` ruling. Owner: factory-engineer plus human (`review-report-2.md` §6, §7).
5. Phase 8 (rag-engineer half) was started in the same session on top of this uncommitted, ungated tree. If this gate rejects or changes Phase 7, the rag code may need rework. Evidence: `docs/agent-runs/phase-08/deviations.md` D-1.
6. Phase 7 and Phase 8 changes share one working tree; the commit must use explicit paths. `build.sbt` is in the Phase 7 commit.

## Gate checklist

The first two boxes restate filed evidence and were ticked by Claude Code. The rest were ticked by Claude Code at the human's instruction on 2026-11-22.

- [x] code-reviewer re-review returned APPROVE, with M-A, M-B, N-A, N-B, N-C open (`review-report-2.md`)
- [x] The full `sbt check` passed through the hook after the repair round (`logs/check-final-2.log`, exit 0)
- [x] The Phase 7 deliverables above are implemented only in their owners' paths 
- [x] The application of the human decisions above is accepted
- [x] The known limitations and open re-review findings are accepted as deferred
- [x] The MANUAL ACTION REQUIRED items are accepted as not run
- [x] The UNBACKED and UNVERIFIED items above are accepted, or resolved

## For the human to write

- The Accepted commit field above, after the commit.
- `prompt.md`: the Phase 7 prompt as given. It is the missing backing for the UNBACKED rows that cite the Phase 7 prompt.
- `commit.txt`: the commit hash after the human commits.

## Signature

Name: Kalvin Pham, Date: 11/22/2026
Decision: ACCEPT WITH CONDITIONS
Conditions: as listed under Decision above.

