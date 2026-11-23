# Phase 8 human gate: embeddings and S3 Vectors (rag-engineer half)

Reviewer: Kalvin Pham
Date prepared: 2026-11-22
Status: ACCEPT WITH CONDITIONS

Drafted by Claude Code (the orchestrator) from the Phase 8 evidence on disk. Paths are relative to `docs/agent-runs/phase-08/` unless they start with `modules/`, `tests/`, `build.sbt`, `.claude/` or `docs/`. A claim with no filed evidence is marked UNBACKED. A claim that rests on something not checked is marked UNVERIFIED.

## Scope

- Phase: 8, embeddings and S3 Vectors. Only the rag-engineer half (query-time embedding use, the vector document schema, retrieval). The storage-engineer half (real embedding generation and a live S3 Vectors load) was not done.
- HEAD at drafting: `3a68f72641647687304fadc0ac8f5b261576f69d` ("phase-07: file the F-B clean rerun record"). The orchestrator did not make this commit (`deviations.md`, status update to D-4).
- Nothing in Phase 8 is committed. UNBACKED (orchestrator `git status`, not filed).
- Files in scope (from `git status --short` at drafting, not filed):
  - `build.sbt` (modified): one line, `rag` added to `tests.dependsOn` (`repair2-build-engineer.md`).
  - `modules/rag/src/main/scala/`: `Permission.scala`, `Chunking.scala`, `Render.scala`, `VectorDocs.scala`, `Retrieval.scala`, `SemanticContext.scala` (new).
  - `modules/rag/src/test/scala/`: `ChunkingSpec`, `GateTypesSpec`, `ManifestLicenseReader`, `OutsideRagSpec`, `PermissionSpec`, `RagFixtures`, `RagTestDoubles`, `RenderSpec`, `RetrievalSmokeSpec`, `RetrievalSpec`, `SemanticContextSpec`, `VectorDocsSpec` (new, `.scala`).
  - `tests/src/test/scala/ragadv/` (new): `RagAdv.scala` and the `AdversarialRag*Spec.scala` suites.
  - `docs/agent-runs/phase-08/` (new): this folder.

## Decision requested
- `modules/rag/**` (rag-engineer): templates, chunking, embedding versioning with the vector metadata schema (`rag:v1:<kind>:<subject>` keys, evidence cap plus an S3 doc record), text permission from manifest license fields (`text-permission-policy-v2`, `revocation-phrases-v1`), retrieval with acceptance checks, and the semantic-context format. Evidence: `step1-rag-engineer.md`, `repair1-rag-engineer.md`, `repair3-rag-engineer.md`.
- `build.sbt` (build-engineer): `rag` in `tests.dependsOn`. Evidence: `repair2-build-engineer.md`.
- `tests/src/test/scala/ragadv/**` (test-engineer): the adversarial rag suites. Evidence: `step2-test-engineer.md`, `step3-test-engineer.md`.

Decision: ACCEPT WITH CONDITIONS

Conditions (recorded 2026-11-22 at the human's instruction, following the recommendations in `review-report-3.md` §5 and §8):
1. rag-engineer seals `PlannedVector` and `DocRecord` (R3-1) and test-engineer re-enables `AdversarialRagDocSealSpec.scala:214`, before any live write of `rag:v1:` vectors.
2. No live S3 Vectors, Neptune or Bedrock call until the MANUAL ACTION REQUIRED items below and the Phase 7 gate conditions are done.
3. N3 (rag's own code version) is resolved before any live load that records rag provenance.
4. No claim about semantic retrieval quality until a real-embedding smoke test is run and filed.
5. A-1 and A-2 hold. The revocation scope (R3-3) and the crossref license reading stay conservative (fail closed) until the human decides otherwise.
6. The deferred limitations stay recorded as known gaps.
7. `deviations.md` D-4 is extended to list `step1-rag-engineer.md` and `review-report.md` as transcribed.

Accepted commit: (not yet committed; fill in after the commit)

## Evidence

- `prompt.md`: the Phase 8 prompt, filed 2026-11-22 at the human's instruction. It was extracted from the session transcript, and its body was checked with `cmp` against the extract.
- `decisions-2026-11-22.md`: the human's decisions, recorded verbatim, including the A-1 assumption.
- `deviations.md`: D-1 (same session as Phase 7), D-2 (smoke test, resolved), D-3 (adversarial step, resolved), D-4 (transcribed reports), with status updates.
- Agent reports: `step1-rag-engineer.md`, `repair1-rag-engineer.md`, `repair2-build-engineer.md`, `repair3-rag-engineer.md`, `step2-test-engineer.md`, `step3-test-engineer.md`.
- Review reports: `review-report.md` (REQUEST_CHANGES), `review-report-2.md` (REQUEST_CHANGES), `review-report-3.md` (APPROVE, last line `VERDICT: APPROVE`).
- Raw logs in `logs/`, including `check.log`, `check-after-fb.log`, `check-2.log`, `check-3.log`, `test-compile*.log`, `build-tests-compile.log`, `rag-*.log`, `test-adv-*.log`, `test-t3-*.log`.

### Byte-verified versus transcribed

**Byte-verified (`cp` then `cmp`):** the agent wrote the file to the session scratchpad, and the orchestrator copied it and checked the copy.
- `repair3-rag-engineer.md`
- `step3-test-engineer.md`
- All files in `logs/`. These are raw command output copied from the scratchpad.

**Transcribed from agent messages, NOT byte-checked against anything the agent wrote:**
- `repair1-rag-engineer.md`, `repair2-build-engineer.md`, `step2-test-engineer.md` (`deviations.md` D-4).
- `review-report-2.md`, `review-report-3.md` (`deviations.md` D-4). code-reviewer has no write tools.
- `step1-rag-engineer.md` and `review-report.md`. **Correction to the earlier record:** these two were described in the session as "verbatim, checked with `cmp`". The session transcript shows the orchestrator itself wrote the scratchpad copies (`p8-step1-rag-engineer.md`, `p8-review-report.md`) with the Write tool before copying them. The `cmp` therefore only compared the orchestrator's transcription with itself. Treat both as transcribed. `deviations.md` D-4 does not yet list them.

## Human decisions (verbatim in `decisions-2026-11-22.md`)

| Decision | How it was applied | Evidence |
|---|---|---|
| F2: separate rag key namespace | rag keys are `rag:v1:<kind>:<subject>`; one writer per index deferred | `repair1-rag-engineer.md`; `review-report-2.md` |
| D-2/D-3: rag-engineer writes its own doubles; one `build.sbt` line | `RagTestDoubles.scala`, `RetrievalSmokeSpec.scala`; `rag` added to `tests.dependsOn` | `repair1-rag-engineer.md` §3; `repair2-build-engineer.md` |
| Text permission only from manifest license fields; `paper-abstract-v1` limited | `TextPolicy` decides from license fields; `paper-abstract-v1` LIMITED | `repair1-rag-engineer.md`; `repair3-rag-engineer.md` |
| Route F1, F3 to F8; defer nits; F13 deferred | F1 evidence cap 64 (max 256) plus S3 doc record; F3 to F8 fixed | `repair1-rag-engineer.md`; `review-report-2.md` §2 |
| Fix batch: Mirror bypass, TE-2/TE-4/TE-5, fail-closed revocation, critical and major re-review findings, trivial lows | Fixed, each with a single-fix mutant log | `repair3-rag-engineer.md`; `logs/rag-r3-mut-*.log`; `review-report-3.md` §2 |
| Record A-1 | Recorded | `decisions-2026-11-22.md` "Explicit assumption" |
| Re-enable ignored tests, Test/compile, check, code-reviewer | Done in that order | `step3-test-engineer.md`; `logs/test-compile-3.log`; `logs/check-3.log`; `review-report-3.md` |

## Review

- Round 1: REQUEST_CHANGES (`review-report.md`, line 155).
- Round 2, after the repair round: REQUEST_CHANGES, which confirmed the test-engineer findings and raised MAJOR N1 (`review-report-2.md`, line 173).
- Round 3, after the fix batch: **APPROVE** (`review-report-3.md`, line 205). Open findings R3-1 to R3-7, none blocking (`review-report-3.md` §5).

## Tests

- The full `sbt check` ran through `bash .claude/hooks/verify-tests-ran.sh run` and PASSED: 812 s, completed Nov 22, 2026 at 10:10:51 PM, `exit=0`. markTestRun reported that formatting, compilation and all tests passed, and the hook recorded the marker. Evidence: `logs/check-3.log:1689-1692`.
- Test totals, all with 0 failed (`logs/check-3.log:1657-1687`): 400, 65, 73, 128, 57, rag 78, and tests 275. The `tests` group has 7 ignored and 1 pending.
- The rag ignored tests include the open "PlannedVector not sealed" test (`step3-test-engineer.md`; `review-report-3.md` §8, `AdversarialRagDocSealSpec.scala:214`) and F9.
- No source file was changed after `check-3.log`. UNBACKED (not filed). The final `verify-tests-ran.sh check` ran past the tool timeout and its exit code was not observed. UNVERIFIED.

## Accepted assumptions

- **A-1.** Permission quotes (the `license_*` values `TextPolicy` checks) come only from the committed dataset manifest, `datasets/dataset-manifest.yaml`, through the config loader, never from user input or retrieved text. Evidence: `decisions-2026-11-22.md` "Explicit assumption".
- **A-2.** Input rows (and the input run) come only from Spark exports. They are trusted, so a title that holds abstract text would be embedded under a bibliographic permission. Proposed by code-reviewer as R3-2 (`review-report-3.md` §5, R3-2). Not yet in `decisions-2026-11-22.md`: it takes effect when the human signs this gate.

## Deferred limitations

| Item | Evidence |
|---|---|
| R3-1 (MINOR): `PlannedVector` and `DocRecord` are unsealed. The ignored test `AdversarialRagDocSealSpec.scala:214` ("PlannedVector not sealed") stays open. | `review-report-3.md` §5, §8 |
| R3-3 (MINOR): revocation detection covers only the quoted field. Unlisted wording and Cf (zero-width) characters are not folded. | `review-report-3.md` §5 |
| R3-4 (NIT): dedupe before acceptance can hide the honest hit. | `review-report-3.md` §5 |
| R3-5 (NIT): any negative distance is rejected, including float rounding. | `review-report-3.md` §5 |
| R3-6 (NIT): stale "policy v1" text. | `review-report-3.md` §5 |
| R3-7 (NIT): two adversarial assertions pass vacuously. | `review-report-3.md` §5 |
| N3: rag has no code version of its own. Owners: build-engineer and domain-engineer. | `review-report-2.md`; `review-report-3.md` §8 |
| F9 to F12 (nits from round 1). F9 stays as an ignored test. | `decisions-2026-11-22.md` "Deferred" |
| One writer per S3 Vectors index (unifying the rag and Phase 7 vector schemas). | `decisions-2026-11-22.md` "Deferred" |
| F13: ownership drift on `docs/agent-runs/**` in `docs/agents.md` §3. | `decisions-2026-11-22.md` "Deferred" |
| N5: stale comment above the `tests` project in `build.sbt`. | `repair2-build-engineer.md`, Risks |
| The crossref license reading ("almost none … any purpose"): kept conservative. Not confirmed by a human. | `repair1-rag-engineer.md` |

## Not done

No live AWS run was made in Phase 8. There was no live S3 Vectors write or query, no Neptune call, no Bedrock call and no real-embedding smoke test. All retrieval tests use fake embedders and in-memory doubles. Statement UNBACKED as a whole-session claim; partly supported by `review-report-3.md` §7.

## MANUAL ACTION REQUIRED

Nothing below was run. Each item needs human approval.

| Item |
|---|
| Terraform by infra-engineer, applied by the human: the data bucket, five DynamoDB tables, the S3 Vectors bucket and five indexes (`embeddingModel` and `template` filterable, `docRecord` non-filterable), the Neptune cluster with a reader endpoint, the loader role and the S3 VPC endpoint. |
| IAM (security escalation): a read-only Neptune runtime policy, and no writer permissions for the rag and services roles. |
| Real `storage.*` config values. |
| AWS docs verification: S3 Vectors limits (10 metadata keys, 40 KiB metadata, 2 KiB filterable), filter syntax, distance behaviour, Neptune loader formats and statuses. The aws-docs MCP was unavailable all session. |
| One bounded live load through an approved script. |
| A real-embedding smoke test. No Embedder or Bedrock connection exists yet. |

## Disclosures

1. `prompt.md` was filed after this gate was first drafted (see Evidence).
2. `step1-rag-engineer.md` and `review-report.md` are transcribed (see above). `deviations.md` D-4 should be extended to list them.
3. Phase 8 ran in the same session as Phase 7 (D-1).
4. Three `hs_err_pid*.log` JVM crash files sit in the repo root. They are git-ignored and were not deleted.

## Gate checklist

The first two boxes restate filed evidence. All boxes were first ticked by Claude Code at the human's instruction on 2026-11-22, then reviewed and confirmed by the human.

- [x] code-reviewer round 3 returned APPROVE, with R3-1 to R3-7 open (`review-report-3.md`)
- [x] The full `sbt check` passed through the hook (`logs/check-3.log`, exit 0)
- [x] The Phase 8 deliverables are implemented only in their owners' paths
- [x] The application of the human decisions above is accepted
- [x] Assumptions A-1 and A-2 are accepted
- [x] The deferred limitations are accepted
- [x] The MANUAL ACTION REQUIRED items are accepted as not run
- [x] The transcribed (not byte-checked) reports are accepted
- [x] The UNBACKED and UNVERIFIED items above are accepted, or resolved

## Signature
Name: Kalvin Pham, Date: 11/22/2026
Decision: ACCEPT WITH CONDITIONS
Conditions: as listed under Decision above.
