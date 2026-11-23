## Phase 7 code re-review after the repair round (code-reviewer)

1. **STATUS:** COMPLETE

2. **REQUEST:** I re-reviewed the whole uncommitted Phase 7 working tree against HEAD 66645fa (core LoadManifest/Config, build.sbt, project/Dependencies.scala, modules/storage/** main and test, tests/** adversarial specs). I checked that F1, F3, F4, F5, F7, F8, F9, F10, F11 (the I/O-or-timeout part), F12, F13 and F14 are fixed and tested, and looked for new defects. I could not run `git diff`, so I reviewed the current content.

3. **VERDICT:** APPROVE-RECOMMENDED, which corresponds to the APPROVE verdict you asked for. This is a recommendation only; the human decides. None of the new findings is BLOCKING or MAJOR. There are 2 MINOR and 3 NIT findings, all listed below.

### Fix verification

| Finding | Fixed in code | Test that would fail without the fix |
|---|---|---|
| F1 | Yes. `modules/storage/src/main/scala/Neptune.scala:419-425` rejects repeated workIds and `count != ids.size`. Because of that check, `evidenceCount` (`:318-325`) now always equals the count. | `modules/storage/src/test/scala/NeptuneLoadContractSpec.scala:261-286`, plus re-enabled `tests/src/test/scala/AdversarialNeptuneSpec.scala:255`. Mutant run failed (repair2 §5). |
| F2 (also fixed) | Yes. `Neptune.scala:289-304`: a missing or blank `graph.policyVersion` refuses the table. `:435-469` recomputes `CoauthorEdgeId.of` and also checks that `window` agrees with `windowStart`/`windowEnd`. | `NeptuneLoadContractSpec.scala:288-335`; `AdversarialNeptuneSpec.scala:302,385`. Mutant run failed. |
| F3 | Yes. `Neptune.scala:32-38` defines the endpoint table. `:169-177` refuses an unknown edge label. `:343-366` rejects `wrong_endpoint_label` separately from `dangling_endpoint`. | `NeptuneLoadContractSpec.scala:337-380`; `AdversarialNeptuneSpec.scala:362`. Mutant run failed. |
| F4 (ruling) | Yes, as ruled. `modules/storage/src/main/scala/Dynamo.scala:151-163` adds the distinct status `COMPLETED_WITH_REJECTIONS`. `:302-313` refuses COMPLETED when rejected > 0. `:339-342` skips only COMPLETED. Neptune now confirms jobs (`Neptune.scala:600-643`) and refuses a reload while a job is pending (`:580-593`). Vectors finish each table with its own written and rejected counts (`Vectors.scala:377-381`). A rerun never skips COMPLETED_WITH_REJECTIONS, FAILED, STARTED or SUBMITTED. | `DynamoContractSpec.scala:174-209`; `NeptuneLoadContractSpec.scala:431-500`; `VectorLoadContractSpec.scala:241-281`; `AdversarialNeptuneSpec.scala:419`. The mutant run failed for all of these except `NeptuneLoadContractSpec.scala:460-476`. That test checks the new `confirm` API, so a mutant that keeps the API cannot show a failure first (NIT N-B). |
| F5 | Yes. The new constructor argument `loaderCodeVersion` is checked by `LoadGuard.admitLoader` (`LoadGuard.scala:69-74`) before any write (`Neptune.scala:569,603`; `Vectors.scala:224`). It is recorded with the effective parameters (`LoaderProvenance.scala:10-55`) in the run record (`Neptune.scala:794`), the ledger detail, and `EmbeddingRun` (`Vectors.scala:157-170,344-357`). `LedgerEntry.codeVersion` stays the input producer's commit. | `LoadGuardContractSpec.scala:91`; `NeptuneLoadContractSpec.scala:502-529`; `VectorLoadContractSpec.scala:283-309`; `AdversarialLoadGuardSpec.scala:268`. |
| F7 (ruling) | Yes, as ruled. `Dynamo.scala:386-406`: when the condition fails, the stored link is read back. Identical content returns SkippedIdentical; a different target or policy is ConditionFailed. `SkippedSameRun` is removed, and nothing in modules/ refers to it. | `DynamoContractSpec.scala:87-112`; `AdversarialDynamoSpec.scala:134`. |
| F8 | Yes. `Vectors.scala:306-325,337-339` detects duplicates across tables by (index, key) before any write. | `VectorLoadContractSpec.scala:311-332`; `AdversarialVectorSpec.scala:188`. |
| F9 | Yes. `Vectors.scala:398-423` runs `VectorMetadata.errors` on the planned metadata before writing any text. | `VectorLoadContractSpec.scala:334-352`; `AdversarialVectorSpec.scala:154`. |
| F10 | Yes. `modules/core/src/main/scala/LoadManifest.scala:32-119`: strict readers override every visit method. Writers are unchanged (`ReadWriter.join`). The range check runs before the whole-number check. A Long arrives as a string only in uPickle's own form. | `LoadManifestContractSpec` (repair1 shows the failing run, then the passing run); `AdversarialLoadManifestSpec.scala:745`. |
| F11 (I/O and timeout part) | Yes. `startLoad` is not wrapped in a retry (`Neptune.scala:705-730`). `AwsAdapters.scala:139-166` makes `SdkClientException` retryable only when an API-call or attempt timeout, `IOException` or `UncheckedIOException` is in its cause chain. | `NeptuneLoadContractSpec.scala:531-547`; `AwsAdapterSpec.scala:207-231`. |
| F12 | Yes. `NeptuneQueryAdapter`, `AwsClients.neptuneWriter` and `AwsClients.neptuneReader` are `private[storage]` (`AwsAdapters.scala:108,121,344`). | `StorageVisibilitySpec.scala:11-16`, compiled outside the storage package; it ran in check-final-2 (log line 642). |
| F13 | Yes. Duplicate keys are sorted (`Neptune.scala:250,384-386`). Rejections are sorted with `Rejection.ordering` (`Errors.scala:48`; `Neptune.scala:404`; `Vectors.scala:343`). | `NeptuneLoadContractSpec.scala:382-397`. |
| F14 | Yes. `Dynamo.scala:543-557` returns Fatal when the stored sha256 does not match. A `put` over altered content then fails. | `DynamoContractSpec.scala:162-172`; `AdversarialDynamoSpec.scala:252`. |

Other checks:
- **Rulings R1 and R3:** implemented. The `apache5-client` reason is in `step3-build-engineer.md:93-96` and the addendum. The DynamoDB table names come from the `storage.table.*` config keys (`Config.scala:246-256,838-842`).
- **Module boundaries:** unchanged and allowed (`build.sbt:78-126`).
- **Live AWS in tests:** none. The SDK adapters use `StubHttpClient` with anonymous credentials (`AwsAdapterSpec.scala:22-55`). The loaders use `LocalFake` ports.
- **Secrets:** none. The only key-like strings are obviously fake (`AKIAX`, `AKIAEXAMPLE`).
- **Hardcoded config:** none new. The loader parameters are read from `StorageSettings`.
- **Recorded `sbt check`:** `docs/agent-runs/phase-07/logs/check-final-2.log:1502-1506`. tests/ reports 191 succeeded, 0 failed, 5 ignored, 1 pending. The 5 ignored tests are the deferred limitations (F6, case-only column names, D7, duplicate JSON keys, invisible Unicode). markTestRun passed, and the hook recorded the marker.

### 4. FINDINGS

**M-A. MINOR (new): `confirm` overwrites the loader provenance of the load it confirms**
- **Where:** `modules/storage/src/main/scala/Neptune.scala:619-627`, combined with the detail merge at `Dynamo.scala:326`.
- **Evidence:** the confirm step advances each entry with `loader.ledgerDetail + ("loadStatus" -> ...)`. That replaces `loaderCodeVersion` and `loaderParameters` with the values of whichever loader instance happens to poll.
- **Failure scenario:**
  1. Storage commit X renders and stages the CSVs.
  2. A later commit Y runs `confirm` or a same-run `load`.
  3. The ledger now names Y as the loader that produced the COMPLETED table.
  4. The run record in S3 still says X, so the two provenance records disagree. CLAUDE.md requires every transformation to record its code version.
- **Fix:** on confirm, keep the existing `loaderCodeVersion` and `loaderParameters`, and record the poller under a separate key such as `confirmedByLoaderCodeVersion`. Add a test that confirms with a different `loaderCommit`.
- **Owner:** storage-engineer.

**M-B. MINOR (new, exposed by the F4 rerun rule): a partial same-run Neptune rerun re-ingests tables the outcome reports as skipped**
- **Where:**
  - `Neptune.scala:713-714`: the job source is `bulkLoadStagingRoot(runId) + part + "/"`.
  - `ObjectStore.scala:173-178`: every table's CSV is staged under that same per-run, per-part prefix.
  - `Neptune.scala:573,655`: only the tables still to load are staged and advanced.
- **Evidence:** in `NeptuneLoadContractSpec.scala:453-457`, the rerun loads only `edges_coauthored`. The new edges job still reads every edges CSV left under the prefix by the first attempt.
- **Failure scenario:**
  - `LoadOutcome.tablesSkipped` and the ledger say a COMPLETED table was not touched, but Neptune re-ingests it. That is a provenance mismatch.
  - If that job fails, only the tables still to load are marked FAILED, even though the job also carried the others.
  - Data stays safe because the load is an upsert by ID (`updateSingleCardinalityProperties`). With COMPLETED_WITH_REJECTIONS never skipped, this happens on every rerun of a table whose rejections recur on every run.
- **Fix:** stage under a per-attempt prefix (for example the attempt's ledger version), or submit per table. Alternatively, document the behaviour and record the source prefix in the ledger detail.
- **Owner:** storage-engineer.

**N-A. NIT: a bulk-load write path is still public outside storage**
- **Where:** `AwsAdapters.scala:314` (`NeptuneBulkLoaderAdapter` is public) and `:420-426` (`AwsStorage.ports` returns it over the writer client).
- **Evidence:** rag or services can still call `AwsStorage.ports(s).bulkLoader.startLoad(...)`. This is not arbitrary openCypher, so F12 as scoped is fixed.
- **Why it matters:** the real control is still the runtime IAM policy (no loader or writer permissions for the rag or services role).
- **Owner:** storage-engineer (optionally narrow visibility); infra-engineer plus human for IAM (security escalation).

**N-B. NIT: one F4 Neptune test has no fail-first evidence**
- **Where:** `NeptuneLoadContractSpec.scala:460-476`, per repair2 §5.
- **Evidence:** it is a valid regression test of the FAILED mapping. The other F4 tests and `AdversarialNeptuneSpec.scala:419` did fail in the mutant run.
- **Why it matters:** low impact. No action needed beyond noting it.
- **Owner:** storage-engineer.

**N-C. NIT: the F12 test can pass on stale classes**
- **Where:** `StorageVisibilitySpec.scala:12-15`.
- **Evidence:** zinc does not track `typeChecks`. repair2 saw a stale pass.
- **Why it matters:** a future change that makes the adapter public again might not be caught by an incremental `sbt check`. It is reliable after a clean compile.
- **Fix:** consider also asserting through reflection, for example on the `private[storage]` constructor's bytecode visibility, or run `clean` in CI.
- **Owner:** storage-engineer.

No defect found in:
- **Ownership:** no one-writer violation.
- **Module boundaries:** no violation.
- **Secrets:** none found.
- **Live AWS calls in tests:** none found.

### 5. UNVERIFIED
- **The modified files contain only the intended changes, and no test was weakened.** Verify with `git diff 66645fa -- build.sbt project/Dependencies.scala modules/core tests/src/test/scala/AdversarialLoadManifestSpec.scala`. The new untracked test files have no pre-repair baseline to diff against. test-engineer states that the re-enabled tests kept their names and assertions (repair3 §3).
- **Fail-before evidence for storage-engineer's mutation run.** The logs are only in the session scratchpad (`C:\Users\kalvi\AppData\Local\Temp\claude\34076d5e59219357\148064fc-3f11-4488-844d-028e8c55d5b2\scratchpad\mutant.log` and `mutant-f12.log`) and are not filed with the phase evidence. Recommend copying them into `docs/agent-runs/phase-07/logs/`.
- **Fail-before evidence for test-engineer's three new tests** (`AdversarialLoadGuardSpec.scala:268`, `AdversarialNeptuneSpec.scala:385,419`): none was produced (repair3 §7).
- **Neptune loader status names and payload path** (`overallStatus.status`, `LOAD_COMPLETED`, `LOAD_IN_QUEUE`, and the others at `Neptune.scala:500-526`), plus every `*Unverified` service limit. aws-docs was unavailable. Verify against AWS documentation, then with a bounded live load through an approved script after human approval.
- **The dependency tree has no netty, apache or apache5 clients.** Verify with `sbt "storage/dependencyTree" "tests/dependencyTree"`.

### 6. OWNERSHIP AUDIT
| Path | Writer | Owner (docs/agents.md) | Status |
|---|---|---|---|
| `modules/core/src/main/scala/{LoadManifest,LoadManifestChecks,Config}.scala`; `modules/core/src/test/scala/{LoadManifestContractSpec,StorageConfigSpec}.scala` | domain-engineer | domain-engineer | OK |
| `build.sbt`, `project/Dependencies.scala` (structure, exclusions, `Versions.awsSdk`) | build-engineer | build-engineer; human ruled build-engineer owns `Versions.awsSdk` now | OK (ruling) |
| `modules/storage/src/main/scala/**`, `modules/storage/src/test/scala/**` | storage-engineer | storage-engineer | OK |
| The 13 storage files reformatted by `sbt fmt` | orchestrator | storage-engineer | OK by explicit human approval ("approved to run sbt fmt once"). `fmt-verification.md` shows layout-only changes. |
| `tests/src/test/scala/{StorageAdv,AdversarialDynamoSpec,AdversarialNeptuneSpec,AdversarialVectorSpec,AdversarialLoadManifestSpec,AdversarialLoadGuardSpec,AdversarialGraphReadSpec}.scala` | test-engineer | test-engineer | OK |
| `docs/agent-runs/phase-07/**` | orchestrator | human ruling: the orchestrator assembles reports verbatim | OK (ruling). Drift: section 3 of `docs/agents.md`, pending ratification, still names documentation-engineer for `docs/agent-runs/**`. factory-engineer should amend it before ratification. |

### 7. ROUTED OUT / BLOCKED-ON
- **storage-engineer:** M-A, M-B, N-A (visibility), N-B, N-C. These can be done in a later phase or before commit, as the human decides.
- **infra-engineer plus human (security escalation):** IAM policies for the read-only Neptune runtime and loader-only access (N-A, the real control behind F12). The approved load scripts must pass a clean storage commit as `loaderCodeVersion` and keep calling `NeptuneLoader.confirm` until no table is SUBMITTED.
- **factory-engineer plus human:** update section 3 of `docs/agents.md` to match the `docs/agent-runs/**` and `Versions.awsSdk` rulings.
- **orchestrator:** copy the mutation-run logs from the scratchpad into the phase evidence.
- **Deferred limitations, not re-raised:** F6, F11 rest, N1–N4, the AUTHORED-trace check, D7, F2 (scheme-less paths), case-only column names, duplicate JSON keys, invisible Unicode, the F-B clean rerun, and the match.* keys.
- **Not blocked.**

VERDICT: APPROVE
