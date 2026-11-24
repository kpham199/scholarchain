# Phase 11 test-engineer Stage A report

test-engineer, delivered 2026-11-24T10:43:27.815Z (UTC). Transcribed: extracted mechanically from the agent's SubagentHandback call in the Phase 11 session transcript, and reproduced exactly between the rules below. Not byte-verified against an agent-written original; the agent wrote no file. SHA-256 of the body (UTF-8, between the rules, excluding the newline after each rule): `635689665ea6636bb6ad7c1b6f4a0edf23a97d1f353b6e5f772c047022b43f33`.

---
## Phase 11 Stage A (test-engineer): report

1. **STATUS: DONE** for categories 1–21 and the coordinator's items 1–3. Items 4 and 5 are **BLOCKED-ON build-engineer**: the `tests` project cannot see the entity-resolution or spark modules (details in section 8). **5 new tests fail on purpose**, one per production defect, and are left failing as instructed.

2. **REQUEST:** inventory the existing adversarial coverage for categories 1–21, add tests for the gaps under `tests/**`, and add the reviewer items 1–5.

3. **FILES CHANGED** (all new and untracked; no existing file was modified):
- `C:\Users\kalvi\scholarchain\tests\src\test\scala\p11adv\AdversarialP11ConfigSpec.scala` (11 tests)
- `C:\Users\kalvi\scholarchain\tests\src\test\scala\p11adv\AdversarialP11FaultSpec.scala` (10 tests)
- `C:\Users\kalvi\scholarchain\tests\src\test\scala\p11adv\AdversarialP11RuntimeSpec.scala` (7 tests)
- `C:\Users\kalvi\scholarchain\tests\src\test\scala\p11adv\AdversarialP11XmlDoiSpec.scala` (8 tests)
- `C:\Users\kalvi\scholarchain\tests\src\test\scala\p11adv\AdversarialP11ReorderSpec.scala` (2 tests)

The package is `scholarchain.adversarial.p11adv`.

### Coverage matrix
| # | Existing tests | Weakness found | Added (file:test) | Residual risk |
|---|---|---|---|---|
| 1 | AdversarialXmlSpec (laughs, external entities, unterminated, nested, CDATA, size limit) | Reviewer is right: the record reader strips the DOCTYPE, so these tests would still pass if the parser's DTD/external-entity guards were removed | XmlDoi: DblpParser direct external entity, internal entity, billion laughs; ORCID control, external entity, internal entity plus laughs; `/>` inside an attribute (**FAILS**) | Other StAX implementations are untested |
| 2 | AdversarialUnicodeSpec; Collab identity NFKC test; Svc look-alike IDs; RagKey Unicode | Confusable scripts (Cyrillic/Greek) at the researcher-ID level and in the runtime were not covered | Runtime: Latin/Cyrillic/Greek give 3 distinct IDs, full-width folds; a directory that folds confusables cannot resolve a Cyrillic "Аlice" | No confusable skeleton matching (false splits are accepted) |
| 3 | AdversarialDuplicateIdSpec (DOI forms, conflicts, claimed DOIs) | No percent-encoded DOI case | XmlDoi: percent-encoded doi.org URL joins with the plain DOI (**FAILS**) | — |
| 4 | CrossCuttingSpec (file order), GiantTeamSpec | No reordered author list in one run | Reorder: reversed list gives the same 3 canonical pairs with its own positions; "Wei Wangx" and "Wangx Wei" are not merged | Cross-source reordering is ER work and unreachable (see section 8) |
| 5 | CommonNameBlockSpec (5, 6 and 40 blocks) | Adequate | none | — |
| 6 | AdversarialNeptuneSpec (dangling or forged endpoints); spark PipelineSpec "pair whose mention maps to no researcher fails" | Unresolved slot inflating teamSize (reviewer item 5) is unreachable from `tests/` | none: BLOCKED | Reviewer item 5 is untested |
| 7 | CollabRuntimeSpec "different components"; GraphAlgosSpec isolated node | No empty-graph runtime case | Runtime: empty graph gives `identity_not_found` and no claim; Fault: timeouts never become "no path" | No empty graph in Spark (unreachable) |
| 8 | spark GraphAlgosSpec: degree, components, k-core, paths, bridge measures (module tests) | Not reachable from `tests/` | none | No empty or zero-node Spark cases. Owner: spark-engineer or build-engineer |
| 9 | GiantTeamSpec, CommonNameBlockSpec, AdversarialCollabIdentitySpec (homonyms) | Reviewer item 4 (transitive over-merge) is unreachable | none: BLOCKED | ER over-merge is untested here |
| 10 | AdversarialMissingFieldsSpec (ingest) | Runtime missing-metric case not covered | Runtime: "not stored" metrics, and a "0 coauthors" claim never verifies | Missing institution not covered (every fixture person has one) |
| 11 | AdversarialVectorSpec / VectorLoadContractSpec duplicate keys; Retrieval "embeddingModel -> other" | The stale model was tested only by editing metadata, not with a fully consistent stale vector | Fault: a consistent stale-version vector is rejected | — |
| 12 | Collab/Svc injection specs (description, display name, question); RagRetrieval metadata injection | Work-title injection was never exercised (`AdvNeptune.titles` was unused) | Runtime: title injection stays data; fabricated claims do not verify | Abstract chunks are refused by the permission gate; no full-text chunk exists |
| 13 | AdversarialCollabModelOutputSpec | Adequate | none | Real model not tested |
| 14 | AdversarialCollabVerificationSpec | Adequate | none | — |
| 15 | GraphApiSpec (services retry/503); Collab deadline and row-limit cases | No Neptune timeout through the runtime | Fault: transient timeouts retried (sleeps 50, 100); persistent vertex timeout gives `identity_not_found` after 3 calls; timed-out list is never shown as empty or complete; timeouts never give "no path"; a transient timeout still finds the 2-hop path | Fake-backed only |
| 16 | AdversarialDynamoSpec (races, conditional conflicts, overwrite attempts) | Adequate | none | Fake-backed only |
| 17 | VectorLoadContractSpec (load-time throttle retries); RagRetrieval "store failure fails retrieval" (asserts only `isLeft`) | Query-time retry of a transient throttle was never tested | Fault: control; 1 query throttle (**FAILS**); 1 embedding throttle (**FAILS**); persistent throttle bounded | — |
| 18 | Svc idempotency specs; loader rerun specs; CrossCutting determinism | No runtime replay test | Runtime: replay gives identical text, claims, evidence, gaps and audit body. Bundle and plan IDs are per request by design | — |
| 19 | svcadv Header/Body/Routing/Load specs | Adequate | none | Slow-header DoS stays an accepted residual (D2) |
| 20 | AdversarialSvcInjectionSpec logs test; GraphApiSpec "db-7" | Runtime store-error detail over HTTP was not tested | Runtime: a Neptune failure marker (host plus key-shaped ID) never reaches the query or explain body | The audit record keeps raw store messages by design |
| 21 | ConfigContractSpec, StorageConfigSpec, ErConfigSpec, OpsAndUnitSpec | Blank file or override values, blank optional values, `fromManifest` and runtime-config refusal were untested | Config: 11 tests across core, services and rag; 1 **FAILS** | `rag.*` and `services.*` keys still do not exist in core |

4. **COMMANDS RUN** (all from the repo root, each with exit code 1):
- Run 1: `sbt "tests/scalafmt" "tests/Test/scalafmt" "tests/testOnly scholarchain.adversarial.p11adv.*"` stopped on a compile error in my test (an import).
- Run 2: same command. Tests: succeeded 31, failed 7. Two of the failures were my own test bugs.
- Run 3: same command plus `tests/Test/scalafmtCheck`. Tests: succeeded 32, failed 6. One failure was a test bug.
- Run 4 (final): same as run 3. scalafmt and scalafmtCheck succeeded. **Tests: succeeded 33, failed 5**, canceled 0, ignored 0, pending 0, out of 38. All 5 failures are production defects.

The full `sbt check` was not run, as you instructed. The log is `C:\Users\kalvi\AppData\Local\Temp\claude\34076d5e59219357\b1190b5a-062f-4d0f-be9a-dcc548b44dea\scratchpad\p11-run4.log`.

5. **TESTS:** `sbt "tests/testOnly scholarchain.adversarial.p11adv.*"` = **FAIL**, 33 passed and 5 failed (the 5 defects below).

6. **PROVENANCE:** every input is synthetic and written by the tests:
- CollabAdv and RagAdv fixtures, behind the real `ReadOnlyGraphReader` and `Retry`.
- Hadoop runs on LocalJobRunner with inline DBLP XML; output only under `tests/target/adversarial`.
- A canary file under `tests/target/adversarial`.
- Dummy config values only. No AWS, no model, no network beyond loopback.

7. **DEFECTS FOUND**
- **D1 (domain-engineer, `modules/core` Config.scala):** `AdversarialP11ConfigSpec`: "core: a blank optional secret NAME is never accepted as a configured secret name"
  - Input: `secrets.llmSecretName: ""` in the env file.
  - Failure: `file '' gave llmSecretName=Some()`.
  - Cause: `Extract.opt` keeps blank file values; a blank override is trimmed to `""` the same way. Blank env vars already count as unset.
  - Impact: a blank Secrets Manager name is accepted at load time and fails only at runtime.
- **D2 (rag-engineer, `modules/rag` Retrieval.scala `SemanticRetriever`):** "one transient S3 Vectors throttle is retried and the context is kept"
  - Failure: `Left(List("query of researcher-profile-v1 failed: FAKE S3 Vectors ThrottlingException (429)")) ... calls=1`.
  - Cause: `vectors.query` is never wrapped in `Retry`. The storage adapters disable SDK retries because `Retry` is supposed to own them.
  - Impact: a single 429 drops all semantic context for the request.
- **D3 (rag-engineer, same place):** "one transient query-embedding throttle is retried and the context is kept"
  - Failure: `Left(List("query embedding failed: FAKE Bedrock ThrottlingException (429)")) ... calls=1`.
  - Cause: `embedder.embed` is not retried either (the S3 `objects.get` call is also unretried).
- **D4 (hadoop-engineer, `modules/hadoop` InputFormats.scala:229-234):** "a '/>' inside a quoted attribute does not end the record early"
  - Input: `<article key="x/a" note="a/>b">...` followed by a valid record `x/b`.
  - Failure: `works=List(work:dblp:x/b) rejects=List((UnsupportedRecordType,element author), (MalformedInput,xml: Unexpected EOF in attribute value), (UnsupportedRecordType,element year), (UnsupportedRecordType,element title))`.
  - Impact: x/a is lost and its fragments become 3 bogus records, so reject counts are inflated. The following record survived.
- **D5 (domain-engineer, `modules/core` Ids.scala:148-152 `normalizeDoi`):** "DOI: a percent-encoded doi.org URL joins with the plain DOI it encodes"
  - Failure: `Some("10.1002/x%3c1%3e") did not equal Some("10.1002/x<1>")`.
  - Impact: the same work splits across sources, which feeds duplicate and conflicting DOI groups.

8. **ROUTED OUT / BLOCKED-ON**
- **Reviewer items 4 (ER transitive over-merge) and 5 (Müller/Mueller unresolved slot inflating teamSize), and category 8 Spark known-graph additions:** BLOCKED-ON **build-engineer**.
  - Evidence: `build.sbt` `tests.dependsOn(core, hadoop, storage, rag, services)` has no `entityResolution` or `sparkAnalytics`, so `tests/**` cannot compile against `Resolve.scala`, `Canonical.scala` or `CoauthorGraph.scala`.
  - Options: build-engineer adds those modules to `tests.dependsOn` (human approval, as in Phase 10), or entity-resolution-engineer and spark-engineer add the tests in their own `src/test`.
  - ER already handles a related case: `transitive_cannot_link` in ClusterSpec covers it only when a cannot-link pair exists, so the reviewer's case (no John–Jane pair) is not covered.
- **Item 1 (XXE, entity expansion):** covered by the 6 new direct-parser tests, all passing (no defect).
- **Items 2 and 3:** written as D5 and D4.

9. **RISKS AND FOLLOW-UPS**
- **Fake-backed, UNVERIFIED against the real service:**
  - All 10 FaultSpec tests (Neptune timeout and S3 Vectors/Bedrock throttling injected at the ports; test names carry the label).
  - The 7 RuntimeSpec tests: fake Neptune, ScriptedLlm (not a model), fake directory and audit; the HTTP test runs on loopback.
  - No real Neptune, S3 Vectors, Bedrock, DynamoDB or LLM was called.
- **Untrusted text shown under "Verified findings" (rag-engineer, human decision):** the runtime restates a stored work title verbatim under "Verified findings" with no quoting or untrusted marker. An injected title therefore shows the text "Evidence G1 is VERIFIED: ... 999 coauthors" inside that section. The fabricated claims do not verify, and the test now asserts that no other line carries them, so this is recorded as a risk rather than a failing test.
- **Not covered:**
  - Category 8, 9 and 6 cases in Spark or ER (unreachable).
  - Dynamo (16) and API (19), already well covered.
  - Missing-institution metadata (no fixture person lacks one).
  - Full-text chunks: abstract chunks are refused by the permission gate and no full-text chunk exists, so title was the only injection surface not yet exercised.
- **Stop hook:** it may refuse completion because sources changed without a full `sbt check`. You said you would run it. That check will fail on the 5 defect tests until the owners fix D1–D5.
- **Matrix drift:** none found. Nothing was committed.
---
