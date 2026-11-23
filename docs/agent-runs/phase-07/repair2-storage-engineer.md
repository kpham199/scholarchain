## Phase 7 repair: storage-engineer report

1. **STATUS:** BLOCKED-ON. Every fix in scope (F1, F2, F3, F4, F5, F7, F8, F9, F11 part, F12, F13, F14) is in place and `sbt storage/test` passes 73/73 on the final content. Two things stop me reporting COMPLETE:
   - **tests/** does not compile.** The new required loader argument breaks two lines in test-engineer's file (section 7).
   - **No `sbt check` has run.** BLOCKED-ON: sbt check marker (owner: human; single full sbt check scheduled after all fixes).

2. **REQUEST:** Fix review findings F1–F5, F7, F8, F9, F11 (no retry of `startLoad`; only I/O or timeout causes retryable), F12, F13 and F14 in `modules/storage/**`. Each fix gets a feature test that fails without it and passes with it. No AWS calls, no commit.

3. **FILES CHANGED** (all under `C:\Users\kalvi\scholarchain\modules\storage\`; nothing committed, nothing outside storage edited):
   - Main:
     - `src\main\scala\Errors.scala`
     - `src\main\scala\LoadGuard.scala`
     - `src\main\scala\Dynamo.scala`
     - `src\main\scala\Neptune.scala`
     - `src\main\scala\Vectors.scala`
     - `src\main\scala\aws\AwsAdapters.scala`
     - `src\main\scala\LoaderProvenance.scala` (new)
   - Test:
     - `src\test\scala\Fakes.scala`
     - `src\test\scala\StorageFixtures.scala`
     - `src\test\scala\NeptuneLoadContractSpec.scala`
     - `src\test\scala\VectorLoadContractSpec.scala`
     - `src\test\scala\DynamoContractSpec.scala`
     - `src\test\scala\LoadGuardContractSpec.scala`
     - `src\test\scala\AwsAdapterSpec.scala`
     - `src\test\scala\StorageVisibilitySpec.scala` (new; package `scholarchain.storagevisibility`)
   - **Formatting:** the PostToolUse hook reported "scalafmt CLI is not on PATH" on every edit, so these files are not formatted. Your scheduled `sbt fmt` covers this.

4. **COMMANDS RUN** (I checked with `tasklist` that no sbt or java process was running before each sbt command):
   - **`sbt -batch storage/test`, first run:** 72 passed, 1 failed (a scalatest clue was `null`). Exit status not captured because the output was piped to `tail`.
   - **`sbt -batch storage/test`, after fixing the clue:** 73/73 passed, `[success]`.
   - **Fail-without-fix evidence (one mutation run):**
     - I backed up the final main sources with sha256 checksums, then used sed to temporarily disable each fix while keeping the new APIs, so the new tests still compiled.
     - `sbt -batch storage/test` against that mutant: `Tests: succeeded 53, failed 20`.
     - `sbt -batch "storage/testOnly scholarchain.storagevisibility.StorageVisibilitySpec"`, first try: passed. This was a stale compile: `typeChecks` runs at compile time and zinc does not track it.
     - Same command after adding a temporary comment line to force recompilation: `failed 1`.
     - I then restored the sources byte for byte: `sha256sum -c` reported OK for all 11 main files, and the temporary comment was removed.
   - **Final `sbt -batch storage/test`:** exit 0. Recompiled 11 main and 2 test sources. `Tests: succeeded 73, failed 0`.
   - **`sbt -batch "tests/testOnly scholarchain.adversarial.AdversarialNeptuneSpec"`:** exit 1. Compile errors at `tests\src\test\scala\StorageAdv.scala:78:36` and `:97:34`: "missing argument for parameter loaderCodeVersion".
   - I did not run `sbt fmt`, `sbt quick` or `sbt check`.

5. **TESTS:** `sbt storage/test`: PASS (73/73, final content). tests/**: NOT RUN (does not compile; see section 7). `sbt check`: NOT RUN (left to you).

   **Findings: change, test, evidence.** Each "FAILED" line is what the mutant run printed (fix disabled). Every test listed passes in the final run.
   - **F1** (`coauthorEvidence`): rejects as `unsupported_coauthor_edge` when workIds repeat an ID, or when `jointPublicationCount` differs from the number of distinct workIds. `evidenceCount` now always equals the count.
     - Test: "F1: duplicated evidence work IDs or a count other than the distinct evidence are rejected" (NeptuneLoadContractSpec).
     - Mutant: FAILED, "... was false List() (NeptuneLoadContractSpec.scala:249)".
   - **F2** (`NeptunePlanner.plan`, new `coauthorIdErrors`):
     - The policy comes from `m.provenance.parameters("graph.policyVersion")`. If it is missing or blank, the COAUTHORED_WITH table is refused with `TableInvalid`.
     - Each row's edge ID is recomputed with `CoauthorEdgeId.of(ResearcherId.parse(a), ResearcherId.parse(b), WindowLabel.parse(window), policy)`. A mismatch is rejected as `edge_id_mismatch`.
     - A `window` that disagrees with `windowStart`/`windowEnd` is rejected as `window_mismatch`.
     - Tests:
       - "F2: a coauthor edge ID replayed onto another pair, window or policy is rejected". Mutant: FAILED; the swapped e23 ID was loaded on the r1-r2 pair.
       - "F2: a COAUTHORED_WITH table is refused when the provenance lacks graph.policyVersion". Mutant: FAILED, "expected the coauthor table to be refused, got Right(NeptunePlan(...".
   - **F3** (new `EdgeEndpoints.labels`):
     - COAUTHORED_WITH: Researcher to Researcher. AUTHORED: Researcher to Work. PUBLISHED_IN: Work to Venue. AFFILIATED_WITH: Researcher to Institution.
     - An endpoint that exists but has another label is rejected as `wrong_endpoint_label`. A missing endpoint is still `dangling_endpoint`.
     - An edge label not in the table refuses its table.
     - Tests:
       - "F3: edge endpoints must be vertices of the expected labels". Mutant: FAILED, "rejectedAs(co, e12, "wrong_endpoint_label") was false".
       - "F3: an edge label without expected endpoint labels refuses its table". Mutant: FAILED with `NoSuchElementException: key not found: CITES`. That is an error rather than a clean assertion failure, because disabling the refusal let the lookup run.
   - **F4** (ledger, Neptune confirm, vectors): the status set and skip rule are below.
     - **New:** `NeptuneLoader.confirm(manifest)` polls `loadStatus` once per bulk-load job and advances each entry.
     - **A rerun of `load` first reads every entry** (read only). Same-run entries with other content are a `Conflict` before any write. It then confirms SUBMITTED entries. A job that is still pending refuses the reload with a `Conflict` ("still pending ... call confirm"), so no duplicate job is started.
     - **Vectors:** `written` is now counted per table (it was run-wide), and each table finishes with `LedgerStatus.finished(rejected)`.
     - Tests:
       - "F4 RunLedger: status set, only COMPLETED is skipped, COMPLETED requires zero rejections". Mutant: FAILED, "Completed did not equal CompletedWithRejections (DynamoContractSpec.scala:181)".
       - "F4: confirm advances SUBMITTED to COMPLETED or COMPLETED_WITH_REJECTIONS; rejections are rerun". Mutant: FAILED, "Completed did not equal CompletedWithRejections (NeptuneLoadContractSpec.scala:373)".
       - "F4: a pending job keeps SUBMITTED; a same-run reload is refused, never skipped or duplicated". Mutant: FAILED; the reload was not refused.
       - "F4: per-table ledger status and written count; a table with rejections is never skipped". Mutant: FAILED.
       - "F4: a table whose puts all fail is COMPLETED_WITH_REJECTIONS with its count, not COMPLETED". Mutant: FAILED, "Completed did not equal CompletedWithRejections (VectorLoadContractSpec.scala:252)".
       - "F4: a failed bulk-load job marks its tables FAILED, and a same-run rerun loads them again". This one passes in both runs. It tests the new `confirm` API, which the mutant kept, so it is a feature test with no fail-before evidence.
   - **F5:** provenance fields are listed below.
     - Both loaders take a new last constructor argument, `loaderCodeVersion: String`.
     - `LoadGuard.admitLoader` checks it with the same clean-hex rule as the input guard, right after `admit` and before any write. Production mode refuses it with the new `LoadRefusal.DirtyLoaderCodeVersion`. Local-fake test mode accepts a dirty version only when every port is a fake.
     - Tests:
       - "F5: every loader refuses a dirty or malformed storage loader code version before any write" (LoadGuardContractSpec). Mutant: FAILED; the load returned `Right(LoadOutcome(...))`.
       - "F5: the storage loader's code version and parameters are recorded next to the input provenance" (Neptune). Mutant: FAILED, "key not found: codeVersion".
       - "F5: EmbeddingRun records the storage loader commit and parameters; the input commit apart" (Vectors). Mutant: FAILED, "key not found: codeVersion".
   - **F7** (`EntityLinkCache.put`): when the condition fails, the stored item is read back. Identical runId, targetId and policyVersion returns `SkippedIdentical`. Anything else is `ConditionFailed`. `WriteOutcome.SkippedSameRun` is removed; nothing in rag, services or core used it.
     - Test: "F7 EntityLinkCache: identical same-run write is skipped; other target or policy in the same run conflicts; a new runId overwrites". This replaces the old DynamoContractSpec test, as instructed. Mutant: FAILED at `cache.put(l1.copy(targetId = r2))`.
   - **F8** (`VectorLoader.crossTableDuplicates`): every copy of an (index, key) pair that appears in more than one table is rejected as `duplicate_vector_key`, before any write.
     - Test: "F8: the same vector key in two tables of one load is rejected in every copy, never written". Mutant: FAILED, "List() did not equal List((summaries, ..., duplicate_vector_key), (summaries_b, ...))".
   - **F9** (`storeTexts`): `VectorMetadata.errors` runs on the planned metadata first. Text is written only for accepted candidates.
     - Test: "F9: a vector rejected for metadata bounds writes no text object; accepted ones do". Mutant: FAILED; an orphan `semantic-context/...` object for the rejected key was found.
   - **F11 (part):**
     - `startLoad` is no longer wrapped in `retry.run`. A failed submission leaves entries STARTED, and a rerun resumes them.
     - `AwsClients.classify` treats an `SdkClientException` as Retryable only when `ApiCallTimeoutException`, `ApiCallAttemptTimeoutException`, `IOException` or `UncheckedIOException` appears in the cause chain. Every other client exception is Fatal.
     - Tests:
       - "F11: startLoad is never retried; a failed submission leaves the entries STARTED to resume". Mutant: FAILED; 3 BulkLoadRequests were sent instead of 1.
       - "F11: only I/O or timeout client failures are retryable; other client errors are fatal" (AwsAdapterSpec). Mutant: FAILED, "Retryable("Unable to load region ...") was not instance of ...Fatal".
   - **F12:** `NeptuneQueryAdapter`, `AwsClients.neptuneWriter` and `AwsClients.neptuneReader` are now `private[storage]`. Outside storage, the only read path is `AwsStorage.graphReader`.
     - Test: "F12: raw Neptune query adapter and Neptune clients are not visible outside storage". It is compiled in a package outside storage and uses `scala.compiletime.testing.typeChecks`. Mutant, after forced recompilation: FAILED.
   - **F13:** the planner sorts its duplicate keys and returns rejections sorted by (table, key, reason, detail) through the new `Rejection.ordering`. Vector rejections are sorted the same way.
     - Test: "F13: rejections are sorted, so identical inputs give the same report every time". Mutant: FAILED; duplicate keys came out in hash-set order.
   - **F14** (`EvidenceBundles.get`): returns Fatal when `sha256Hex(bundle)` differs from the stored `sha256`. `put` over altered content then fails instead of skipping.
     - Test: "F14 EvidenceBundle: a stored bundle that does not match its stored sha256 is refused". Mutant: FAILED, "eb.get(...).left.exists(... Fatal) was false (DynamoContractSpec.scala:170)".

   **New ledger status set and skip rule:**
   - **Statuses:** STARTED, SUBMITTED, COMPLETED, COMPLETED_WITH_REJECTIONS, FAILED. The distinct status works, so the FAILED-with-count fallback was not needed. The reject count is the entry's `rejected` attribute.
   - **Enforced in `RunLedger.advance`:** COMPLETED requires `rejected == 0` and COMPLETED_WITH_REJECTIONS requires `rejected > 0`; otherwise Fatal.
   - **Skip rule** (`RunLedger.skips` / `isSkip`): a same-run rerun skips a table only when its entry is COMPLETED and `LoadManifest.isIdempotentSkip` holds. STARTED, SUBMITTED, COMPLETED_WITH_REJECTIONS and FAILED are never skipped.
   - **Neptune:** after submission the status is SUBMITTED. `confirm` advances it on the job state:
     - `LOAD_COMPLETED` → COMPLETED or COMPLETED_WITH_REJECTIONS, depending on `rejected`.
     - `LOAD_NOT_STARTED`, `LOAD_IN_QUEUE`, `LOAD_IN_PROGRESS` → stays SUBMITTED.
     - Any other status, or a missing load ID → FAILED. Detail gets `loadStatus`.
   - **Vectors:** COMPLETED if the table had no rejections, otherwise COMPLETED_WITH_REJECTIONS.

6. **PROVENANCE:**
   - **Storage loader code version:** a constructor argument (`loaderCodeVersion`), not build info.
   - **Effective parameters** (`LoaderParameters`, from `StorageSettings` and the constants actually applied):
     - Common: `storage.retry.maxAttempts`, `storage.retry.baseBackoffMs`, `storage.vectorWriteBatchSize`, `storage.neptuneResultRowLimit`, `storage.neptuneQueryTimeoutMs`, `rowChecks.maxReportedErrors`, `unverified.dynamo.maxItemBytes`, `unverified.s3.maxUserMetadataBytes`.
     - Neptune adds: `neptune.bulk.format`, `failOnError`, `updateSingleCardinalityProperties`, `queueRequest`.
     - Vectors adds: `models.embeddingModelId`, `models.embeddingDimensions`, and `unverified.s3vectors.{maxMetadataBytes, maxFilterableMetadataBytes, maxMetadataKeys, minDimension, maxDimension, maxKeyLength}`.
   - **Where these are recorded:**
     - Run record: a `"loader": {"codeVersion", "parameters"}` object next to `"provenance"` (the input).
     - Ledger detail: `loaderCodeVersion` and `loaderParameters` (JSON). Vector entries also get `inputCodeVersion`.
     - `EmbeddingRun`: `codeVersion` is now the storage loader commit. New fields `inputCodeVersion` (the Spark commit) and `parameters`.
     - `LedgerEntry.codeVersion` is unchanged: it stays the input producer's commit, now documented as such.
   - **Policy version source:** `graph.policyVersion` as written by Spark at `modules/spark/src/main/scala/Pipeline.scala:532`. I read it, no change to spark. The core rules come from `Records.scala:298-311`.
   - **Fixtures:** `StorageFixtures.provenance` now carries `graph.policyVersion -> v1`, and there is a new `loaderCommit = "fedcba9876543210"` dummy.
   - **Logs** are in my scratchpad: `final1.log`, `mutant.log`, `mutant-f12.log`, `final2.log`, `tests-adv.log` under `C:\Users\kalvi\AppData\Local\Temp\claude\34076d5e59219357\148064fc-3f11-4488-844d-028e8c55d5b2\scratchpad\`.
   - **AWS documentation:** the aws-docs MCP failed to connect, so no AWS documentation was consulted. The Neptune loader status names and the `overallStatus.status` payload path are marked UNVERIFIED in code.

7. **ROUTED OUT:**
   - **test-engineer (tests/**), needed before tests/** can compile:**
     - `tests\src\test\scala\StorageAdv.scala:78`: change to `NeptuneLoader(settings, o, b, k, retry, FixedClock(0L), mode, loaderCommit)`.
     - `:97`: change to `VectorLoader(s, o, v, e, k, retry, FixedClock(0L), mode, loaderCommit)`.
     - `loaderCommit` comes from `StorageFixtures.*`, which the file already imports.
     - Evidence: `sbt "tests/testOnly scholarchain.adversarial.AdversarialNeptuneSpec"` exited 1 with "[E171] missing argument for parameter loaderCodeVersion" at exactly those two lines. No other compile errors were reported.
     - Because tests/** does not compile, I could not observe whether the ignored FINDING tests now pass.
   - **infra-engineer, plus human (security):** a read-only Neptune runtime IAM policy (the real control behind F12). The approved load scripts must also pass the storage build's clean git commit as `loaderCodeVersion`, and call `NeptuneLoader.confirm` repeatedly until no table is SUBMITTED.
   - **Deferred as instructed, not implemented:** F6, the rest of F11, N1–N4, and the optional AUTHORED-trace check.

8. **BLOCKED-ON:**
   - BLOCKED-ON: sbt check marker (owner: human; single full sbt check scheduled after all fixes).
   - The tests/** compile repair (owner: test-engineer, through you; evidence in section 7).

9. **RISKS AND FOLLOW-UPS:**
   - **Rejection order changed.** Rejections are now sorted (F13). An adversarial test that assumed row order could fail once tests/** compiles; that has not been checked.
   - **F12 test can go stale.** `typeChecks` is not tracked by incremental compilation, so the visibility test can pass on stale classes, as I saw. It is reliable on a full or clean compile (your `sbt check`).
   - **Confirm polls once per call** and has no wait or retry loop, so no new config key was needed. The caller loops. A bounded wait would need a domain-engineer config key (interval and attempts) if wanted.
   - **Duplicate nodes job possible.** `startLoad` is not retried. If the edges submission fails after the nodes job was accepted, a rerun submits the nodes job again. That is an idempotent upsert, but duplicate work. The rest of F11 (look up existing jobs) is deferred.
   - **Rejected tables reload on every rerun.** COMPLETED_WITH_REJECTIONS is never skipped, so a table with deterministic rejections is reloaded by every same-run rerun. It writes the same keys and reports and starts a new bulk job each time. This is the human's rule; noting the cost.
   - **API changes:** loader constructors (new last argument), `EmbeddingRun` fields, the removed `WriteOutcome.SkippedSameRun`, `Loaders.skips` replaced by `Loaders.inspect`. No other module referenced any of these (grep of `modules/`). No stored data exists yet.
   - **Formatting** is pending your `sbt fmt`; check it with `git diff -w`.
