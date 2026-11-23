## Phase 7 code review (code-reviewer)

1. **STATUS:** COMPLETE
2. **REQUEST:** The full uncommitted Phase 7 working tree against HEAD 66645fa: core LoadManifest, LoadManifestChecks and Config; build.sbt and project/Dependencies.scala; modules/storage/** (main and test); and the tests/** adversarial specs. I read them directly. I could not run `git diff`, so pre-existing test files were not diffed line by line (see UNVERIFIED).
3. **VERDICT:** CHANGES-REQUIRED, meaning `REQUEST_CHANGES`. This is a recommendation only. The human decides.

Severity mapping: the orchestrator asked for critical, major, minor or nit, and my contract uses BLOCKING, MAJOR, MINOR or NIT. Critical maps to BLOCKING. I found no critical issue.

### Summary
The structure is sound in four areas:
- **Module boundaries:** storage depends only on core, and core has no AWS dependency.
- **Dirty-run guard:** it runs before any write in both loaders.
- **Test mode:** it cannot be reached from configuration.
- **Graph reads:** they are parameterized and use a closed template set.

The wire format of the existing contracts is unchanged.

The main gap is requirement 2. The Neptune planner does not enforce the invariants that core's own `CoauthorEdge` contract defines: weight equals the number of distinct workIds, and edgeId equals `CoauthorEdgeId.of(a, b, window, policyVersion)`. It also does not check endpoint labels. Test-engineer's findings 1 to 3 are real and I rate each MAJOR. The policy version needed for the finding 2 fix is already in the manifest provenance (`Pipeline.scala:532`), so spark-engineer does not need to change anything.

There are two more MAJOR issues:
- The ledger marks a table SUBMITTED or COMPLETED even when the store-side work failed. A same-run reload is then skipped forever.
- The storage code version and parameters are recorded nowhere. The embedding run is labelled with the Spark commit instead.

### Requirement coverage
| # | Requirement | Result | Evidence |
|---|---|---|---|
| 1a | Vertex :ID equals the Spark export ID verbatim | MET | `Neptune.scala:150-172`: the idColumn value is used verbatim and checked only by `EvidenceId.parse` with a kind check at `:110-117`. Spark columns: `Export.scala:356-360`. Test: `NeptuneLoadContractSpec.scala:17-25`, plus the adversarial CSV round-trip at `AdversarialNeptuneSpec.scala:79-90`. |
| 1b | COAUTHORED_WITH :ID equals the export `edgeId` | MET for valid input. A forged ID with the right shape is not detected (F2). | `Neptune.scala:283-288` only parses the shape. Spark builds it with `CoauthorEdgeId.of` at `CoauthorGraph.scala:15-24,157,167`. |
| 1c | derivedEdgeId for the other edges | CONSISTENT | `Neptune.scala:289-294` calls core `LoadManifest.derivedEdgeId` (`LoadManifest.scala:306-312`, policy `load-manifest-v1`). Spark emits no ID for AUTHORED, PUBLISHED_IN or AFFILIATED_WITH (`Export.scala:361-366`) and documents this rule (`Export.scala:413`). Spark deduplicates the pairs (`Canonical.scala:312-319,398-406`), so the derived IDs are unique. |
| 2 | Every COAUTHORED_WITH edge traces to work evidence | PARTIAL (F1, F2, F3) | `Neptune.scala:338-354` |
| 3a | Dirty-run refusal before any write, in every loader | MET for both loaders | `LoadGuard.scala:34-37,57-61`. Called first at `Neptune.scala:406` and `Vectors.scala:208-213`. No ledger, S3 or bulk call happens before `admit`. Runtime repositories (EntityLinkCache, EvidenceBundles) have no guard, which is acceptable because they are not loaders. |
| 3b | Test mode cannot be enabled from production | MET (defense in depth) | `LoadGuard.scala:13`: the `private[storage]` constructor. `:62-70`: every port must be a `LocalFake`. The only constructor call is in the test tree (`Fakes.scala:123`). No config key maps to it. |
| — | Module boundaries | MET | `build.sbt:31-32` (core: upickle only), `:78-86` (storage depends on core), `:112-117` (tests). |
| — | Parameterized openCypher and the read-only guard | MET in the reader, bypassable through public adapters (F12) | `GraphRead.scala:8-18,96-99,130-165` |
| — | No hardcoded bucket, endpoint, account or model ID | MET | Everything comes from `ConfigLoader.storage` (`Config.scala:814-945`). The service bounds are constants marked UNVERIFIED (NIT N3). |
| — | Secrets | MET | Only dummy values (123456789012, `.invalid` hosts, split `"AKIA"+...` literals). Credentials come from the default provider chain and are never read (`AwsAdapters.scala:66-67`). |
| — | Conditional-write idempotency | MET with caveats (F7, F11) | Every `KeyValueStore.put` takes a `Condition` (`Dynamo.scala:100-105`). S3 uses `If-None-Match: *` plus a SHA-256 check (`ObjectStore.scala:78-106`, `AwsAdapters.scala:174-192`). |
| — | TTL only on disposable data | MET (reading R2 pending) | Only QuerySession has a TTL (`Dynamo.scala:119,381`). EvidenceBundle has none (`:120`). |
| — | Long text never in vector metadata | PARTIAL (F4) | `Vectors.scala:117-130` |
| — | Retries bounded | MET | `Retry.scala:46-54`. SDK retries are off (`AwsAdapters.scala:70`). |
| — | Provenance | PARTIAL (F5) | |
| — | Wire format unchanged | MET | `LoadManifest.scala:24-41`: strict readers, with uPickle's own writers kept by `ReadWriter.join`. The config keys are additive (step3b). Provenance and the ID codecs are untouched. |
| — | No test weakened | NO EVIDENCE OF WEAKENING, not fully verified | 12 `ignore`s, all accounted for (9 findings plus 3 earlier PENDING tests). Two earlier ignores were removed. See UNVERIFIED. |

### 4. FINDINGS

**F1. MAJOR: duplicated evidence and a count above the evidence are loaded** (test-engineer finding 1)
- **Where:** `modules/storage/src/main/scala/Neptune.scala:338-354` and `:269-277`.
- **Evidence:**
  - `coauthorEvidence` checks that workIds is non-empty, that every entry is a Work ID present in the load, and that count >= 1.
  - It never checks that the IDs are distinct, or that `jointPublicationCount == workIds.distinct.size`.
  - `evidenceCount` is computed from the raw list size while `jointPublicationCount` is copied verbatim, so the two properties can disagree on one edge.
  - Core already defines this invariant: `Records.scala:298-306` requires `weight == workIds.distinct.size`.
  - Spark produces data that satisfies it: `CoauthorGraph.scala:129,160-166` counts deduplicated (a, b, work) rows and uses `collect_set`.
- **Failure scenario:** a corrupt or tampered export row with `[w1, w1]` and count 2, or `[w1]` and count 5, is loaded. The runtime then cites a collaboration strength that the evidence does not support.
- **Fix:** reject with `unsupported_coauthor_edge` when `ids.distinct.size != ids.size` or `count != ids.size`. Then un-ignore `AdversarialNeptuneSpec.scala:255`.
- **Owner:** storage-engineer.

**F2. MAJOR: a COAUTHORED_WITH edge ID is never recomputed, so a valid ID can be replayed onto another pair or window** (test-engineer finding 2)
- **Where:** `Neptune.scala:283-288`.
- **Evidence:** `CoauthorEdgeId.parse(v)` checks only the `cae:` plus 64-hex shape. Core's contract requires `edgeId == CoauthorEdgeId.of(a, b, window, policyVersion)` (`Records.scala:307-311`).
- **Failure scenario:**
  - Two rows swap their edge IDs and both load.
  - `CoauthorEdgeById` (`GraphRead.scala:56-63`) then resolves an ID cited by an evidence bundle or summary to the wrong pair. This breaks requirement 1's guarantee that evidence IDs point to the right element.
  - An edge whose row `window` disagrees with its ID's window is not detected either.
- **Fix:**
  - Recompute with `CoauthorEdgeId.of(ResearcherId.parse(a), ResearcherId.parse(b), WindowLabel.parse(row.window), policy)` and reject on mismatch.
  - `policy` is already in the manifest: `m.provenance.parameters("graph.policyVersion")`, written at `Pipeline.scala:532` and passed into Provenance at `:550`. Spark needs no change.
  - Refuse the table if the parameter is missing.
  - Optional follow-up (domain-engineer, with human approval): make `graph.policyVersion` a named field of the load-manifest contract instead of a free-form parameter.
- **Owner:** storage-engineer.

**F3. MAJOR: edge endpoints are not checked against their expected vertex labels** (test-engineer finding 3)
- **Where:** `Neptune.scala:300`.
- **Evidence:** `allVertexIds.contains(a)` accepts any vertex of any label.
- **Failure scenario:** a COAUTHORED_WITH edge between two Work vertices, or an AUTHORED edge from a Work to a Researcher, is loaded. The `CoauthorsOf` templates filter by label, so such edges become invisible but persistent graph corruption.
- **Fix:**
  - For COAUTHORED_WITH, the F2 fix covers this, because `ResearcherId.parse` on both ends enforces the label. Also check that `vertexIds("Researcher")` contains a and b.
  - For the other edge labels, keep an explicit endpoint-label table in storage (AUTHORED: Researcher to Work; PUBLISHED_IN: Work to Venue; AFFILIATED_WITH: Researcher to Institution), or ask domain-engineer to add endpoint labels to `NeptuneKeys`. Adding them would be a contract change and needs human approval.
- **Optional extra:** storage-engineer's own risk note says the planner does not check that both endpoints AUTHORED each evidence work. The AUTHORED rows are in the same load, so this check is cheap and is the real "traces to evidence" test. I recommend adding it.
- **Owner:** storage-engineer.

**F4. MAJOR: the ledger marks a table done even when the store-side work failed, so a same-run reload skips it forever**
- **Where:** `Neptune.scala:451-462`, `Vectors.scala:336-339`, `Dynamo.scala:230-235`.
- **Evidence:**
  - Neptune advances to `Submitted` right after `startLoad`, and the bulk job is never polled (step4 risk note).
  - Vectors advances to `Completed` even when every put failed and became a `put_failed` or `embedding_failed` rejection.
  - `isSkip` treats both `Submitted` and `Completed` as an idempotent skip.
- **Failure scenario:** the Neptune bulk job fails (`failOnError=true`), or vector puts are throttled until retries run out. A rerun of the same runId reports "skipped" and loads nothing. The only recovery is a new Spark run.
- **Fix:**
  - Skip only on `Completed`.
  - For Neptune, add a confirm step that polls `loadStatus` and advances to `Completed` or `Failed`.
  - For vectors, mark the entry `Failed` (or do not skip) when the table has rejections of kind `put_failed`, `embedding_failed` or `text_write_failed`.
  - Separately, `Vectors.scala:338` writes the run-wide `written._1` into every table's entry. Count per table instead.
- **Owner:** storage-engineer. The human decides the COMPLETED-with-rejections policy, which storage-engineer raised as a risk.

**F5. MAJOR: the storage transformation's own code version and parameters are not recorded**
- **Where:** `Vectors.scala:307-318` (`codeVersion = m.provenance.codeVersion`), `Neptune.scala:535-542`, `Dynamo.scala:241-255`.
- **Evidence:**
  - The run record, the ledger and `EmbeddingRun` carry only the Spark producer's commit.
  - The loader's own transformations (CSV rendering, metadata shaping, embedding) record no storage git commit.
  - They also record none of their parameters: batch size, retry settings, the UNVERIFIED limits, the row limit.
- **Failure scenario:** CLAUDE.md Provenance requires the code version and parameters for every data transformation. As it stands, the embedding provenance claims the embedding was produced by the Spark commit.
- **Fix:** inject the loader code version (a `codeVersion` constructor argument, or build info) and record it next to the input provenance, together with the effective `StorageSettings` parameters, in the run record and the ledger detail. If it comes from build info, build-engineer supplies it through the orchestrator.
- **Owner:** storage-engineer, with build-engineer only if build info is used.

**F6. MINOR: altered copies of the embedded text pass the long-text check** (test-engineer finding 4)
- **Where:** `Vectors.scala:117-130`.
- **Evidence:** only an exact match with the text is detected, so a trimmed, upper-cased or array-wrapped copy is stored.
- **Failure scenario:** this needs a manifest that declares a text-bearing metadata column. The Spark manifest's metadata columns are all non-textual (`Export.scala:389-400`), so the exposure is limited to tampered manifests.
- **Fix:** bound every string metadata value and string-list element to a small length. Take the bound from config (domain-engineer adds the key) instead of hardcoding it, or keep an allow-list of metadata columns per index.
- **Owner:** storage-engineer, plus domain-engineer for any config key.

**F7. MINOR (needs a human decision): a same-run EntityLinkCache write with a different target is silently reported as SkippedSameRun** (test-engineer finding 7)
- **Where:** `Dynamo.scala:337-342`.
- **Evidence:** a failed condition always maps to `SkippedSameRun`, without comparing `targetId` or `policyVersion`. RunLedger, EvidenceBundles and ArtifactRegistry all turn a same-key, different-content write into a conflict, so this is inconsistent with them.
- **Failure scenario:** the caller believes its link was stored, but the cache keeps the other target.
- **Fix:** on ConditionFailed, read the item. Identical content is `SkippedIdentical`; anything else is `ConditionFailed`. The storage `DynamoContractSpec` asserts the current behavior, so the human picks the semantics first.
- **Owner:** human decision, then storage-engineer.

**F8. MINOR: the same vector key in two tables of one load is written twice** (test-engineer finding 6)
- **Where:** `Vectors.scala:223-235,300`.
- **Evidence:** duplicate detection runs per table.
- **Failure scenario:** which copy is stored depends on batch order. A single PutVectors request may also carry duplicate keys. Spark currently emits one s3vectors table, so this takes a tampered or future manifest.
- **Fix:** detect duplicates across `perTable.flatMap(_._1)` grouped by (index, key).
- **Owner:** storage-engineer.

**F9. MINOR: a text object is written before the metadata bounds check, leaving orphan objects** (test-engineer finding 5)
- **Where:** `Vectors.scala:363-377`.
- **Failure scenario:** immutable objects accumulate, and deleting them is a human escalation.
- **Fix:** run `VectorMetadata.errors` on the planned metadata, which is known before the write, and write only accepted candidates.
- **Owner:** storage-engineer.

**F10. MINOR: lenient JSON number and boolean types are still accepted in the load manifest** (test-engineer finding 9)
- **Where:** `LoadManifest.scala:24-41`.
- **Evidence:** the strict readers override only `visitNull`. `"formatVersion":"1"`, `1.5` (truncated to 1), `"rows":"1015"` and `"nullable":"false"` are read.
- **Failure scenario:** a silently truncated version or count gets past validation.
- **Fix:** also override `visitString`, `visitFloat64*` with a non-integral value, and the type-mismatched visits, so they throw `ContractViolation`. Writers stay unchanged.
- **Owner:** domain-engineer.

**F11. MINOR: retrying an ambiguous success turns into a false conflict or a duplicate job**
- **Where:**
  - `Dynamo.scala:290-295`: `advance` with a version check.
  - `Dynamo.scala:425-430`: `QuerySessions.update`.
  - `Neptune.scala:491-493` with `AwsAdapters.scala:136`: `startLoad` is retried on `SdkClientException`, which also covers timeouts after the request was sent.
- **Failure scenario:**
  - A put that succeeded but whose response timed out is retried and gets ConditionFailed. The load or the update reports failure even though the data was written.
  - A bulk job can be submitted twice.
  - `SdkClientException` also covers non-transient client errors such as missing credentials or region, which are retried pointlessly (still bounded).
- **Fix:**
  - On ConditionFailed after a retry, re-read and compare with the intended item.
  - Do not retry `startLoad`, or look up the job before resubmitting.
  - Classify only I/O or timeout causes as retryable.
- **Owner:** storage-engineer.

**F12. MINOR: the read-only guarantee lives only in `ReadOnlyGraphReader`; the raw adapters are public**
- **Where:** `AwsAdapters.scala:103-111` (`neptuneWriter`) and `:310-322` (`NeptuneQueryAdapter.execute(query, params)`).
- **Failure scenario:** rag or services can build a `NeptuneQueryAdapter`, even over the writer client, and run arbitrary openCypher, bypassing the template set and the guard.
- **Fix:** make `NeptuneQueryAdapter`, `AwsClients.neptuneWriter` and `neptuneReader` `private[storage]`, and expose only `AwsStorage.graphReader`. The real control is the runtime IAM policy (read-only query access). That is a security change: infra-engineer drafts it and the human approves it.
- **Owner:** storage-engineer (visibility), infra-engineer plus human (IAM).

**F13. MINOR: the order of duplicate rejections is nondeterministic, so the report content and key vary between identical reruns**
- **Where:** `Neptune.scala:216-220` and `:319-320` (iteration over a `Set` with `foreach`). The report key is content-addressed at `:546`.
- **Failure scenario:** a same-run resume writes a second `rejected-*.jsonl` with a different name and registers an extra artifact.
- **Fix:** sort the duplicate keys (`IdOrder`) before rejecting, or sort `rejected` before rendering.
- **Owner:** storage-engineer.

**F14. MINOR: a stored EvidenceBundle is not checked against its stored sha256** (test-engineer finding 8)
- **Where:** `Dynamo.scala:476-485`.
- **Failure scenario:** an altered bundle item is returned as authentic. The impact is low because writes are IAM-controlled, and the check is cheap.
- **Fix:** compare `Hashing.sha256Hex(json)` with `sha` in `get`, and return Fatal on mismatch.
- **Owner:** storage-engineer.

**N1. NIT: the reader-differs-from-writer check is case-insensitive only.** `Neptune.scala:381`. A trailing-dot alias of the writer host would pass if the host regex allows it. The IAM read-only role is the real control. Owner: storage-engineer.

**N2. NIT: there is no maximum backoff.** `Retry.scala:37-44`. With a large `maxAttempts`, one sleep can grow to hours. Consider a `storage.retry.maxBackoffMs` key. Owner: domain-engineer (key), then storage-engineer.

**N3. NIT: service bounds are hardcoded constants marked UNVERIFIED.** `Vectors.scala:81-96`, `Dynamo.scala:129`, `ObjectStore.scala:27`. They are service limits, not tunables, and are labelled as such. Verify them once aws-docs connects. Owner: storage-engineer.

**N4. NIT: row content is never checked against the manifest fingerprint.** `Rows.scala:80-89`. Idempotency trusts the producer's fingerprint. This is a known consequence of the Parquet gap (decision 3). Record it with that gap. Owner: storage-engineer.

### 5. UNVERIFIED
- **Test results on the final content.** I read `docs/agent-runs/phase-07/logs/quick-final.log`, timestamped 4:33:05.
  - `Test/compile` reported `[success]`.
  - testQuick then printed `Passed: Total 0` nine times: no test ran in that invocation.
  - That log does not show that any test passed on the final content, and it may not be the run the orchestrator says is in progress.
  - `sbt check`, the definition of done, was not run. Formatting (`scalafmtCheckAll`, `scalafmtSbtCheck`), especially for `build.sbt` and core, is not shown by any gate.
  - Verify with `sbt check` at the repository root.
- **No pre-existing test was weakened.** Verify with `git diff 66645fa -- tests/src/test/scala/AdversarialLoadManifestSpec.scala modules/core/src/test/scala/LoadManifestContractSpec.scala`. Confirm that only additions were made and the two `ignore` to `test` flips, with no edited assertions.
- **Full core diff.** Verify with `git diff 66645fa -- modules/core build.sbt project/Dependencies.scala`. I reviewed the current content, not the hunks.
- **The findings fail before a fix and pass after it.** Verify with `sbt "tests/testOnly scholarchain.adversarial.AdversarialNeptuneSpec scholarchain.adversarial.AdversarialVectorSpec scholarchain.adversarial.AdversarialDynamoSpec scholarchain.adversarial.AdversarialLoadManifestSpec"` after flipping each FINDING `ignore` to `test`.
- **The storage fixtures' column names and types match a real Spark export.** No test joins `LoadManifests.build` output to `NeptunePlanner`. Verify with a tests/ spec that depends on `sparkAnalytics` and feeds a PipelineSpec-produced `neptune.json` to `LoadGuard.admitJson` and `NeptunePlanner` (test-engineer, plus a build-engineer edge `tests -> sparkAnalytics`).
- **AWS formats and limits.** The openCypher CSV header syntax, quoted multi-line fields, PutVectors overwrite semantics, and every limit marked UNVERIFIED were not checked against AWS documentation. Verify with a bounded live load through an approved script after human approval.
- **Dependency tree.** Verify with `sbt "storage/dependencyTree" "tests/dependencyTree"` that netty-nio-client, apache-client and apache5-client are absent.

### 6. OWNERSHIP AUDIT
| Path | Writer (per orchestrator and reports) | Owner (docs/agents.md) | Status |
|---|---|---|---|
| modules/core/src/main/scala/{LoadManifest,LoadManifestChecks,Config}.scala | domain-engineer | domain-engineer | OK |
| modules/core/src/test/scala/{LoadManifestContractSpec,StorageConfigSpec}.scala | domain-engineer | domain-engineer (module test tree, section 3) | OK |
| build.sbt | build-engineer | build-engineer | OK |
| project/Dependencies.scala (structure, exclusions, overrides) | build-engineer | build-engineer | OK |
| project/Dependencies.scala `Versions.awsSdk = "2.57.11"` (line 29, a new version value) | build-engineer | Section 3 (pending ratification): dependency-updater owns the version values. Section 2: build-engineer must not do "version-only maintenance". | **FLAG.** The owner is ambiguous for a new pin that arrives with a new dependency. The human approved the pin in decision 2, but under section 3 this reading needs ratification. Route to factory-engineer and the human. |
| modules/storage/src/main/scala/** and src/test/scala/** | storage-engineer | storage-engineer | OK |
| tests/src/test/scala/{AdversarialLoadManifestSpec, StorageAdv, AdversarialLoadGuardSpec, AdversarialNeptuneSpec, AdversarialGraphReadSpec, AdversarialVectorSpec, AdversarialDynamoSpec}.scala | test-engineer | test-engineer | OK |
| docs/agent-runs/phase-07/** (reports, decisions, logs) | not stated (presumably filed by the orchestrator) | Section 3 (pending): documentation-engineer owns `docs/agent-runs/**`. The section 2 cell is ambiguous. | **FLAG.** The writer is unknown and the reading is unratified. Recorded as drift for the human. |

### 7. ROUTED OUT / BLOCKED-ON
- **storage-engineer:** F1, F2, F3, F4, F5, F6 (code side), F8, F9, F11, F12 (visibility), F13, F14, N1, N3, N4. After fixing, un-ignore the matching FINDING tests in tests/** through test-engineer.
- **domain-engineer:** F10. A config key for the F6 bound and N2 if approved. Optionally, a contract field for `graph.policyVersion` and endpoint labels in `NeptuneKeys` (contract changes need human approval).
- **human:**
  - the F7 semantics
  - the F4 COMPLETED-with-rejections policy
  - readings R1, R2 and R3
  - the `Versions.awsSdk` ownership reading
  - the `docs/agent-runs/**` writer
  - running `sbt check`, then `bash .claude/hooks/verify-tests-ran.sh run`
- **infra-engineer, with the human (security escalation):** the read-only Neptune runtime IAM policy (F12).
- **test-engineer:** a Spark-to-storage integration spec (see UNVERIFIED), which needs build-engineer to add the `tests -> sparkAnalytics` edge.
- **Not blocked.**

VERDICT: REQUEST_CHANGES
