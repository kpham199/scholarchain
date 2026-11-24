# Phase 11 code-reviewer part A: core, hadoop, datasets, build (REQUEST_CHANGES)

code-reviewer (part A), delivered 2026-11-24T10:23:57.037Z (UTC). Transcribed: extracted mechanically from the agent's SubagentHandback call in the Phase 11 session transcript, and reproduced exactly between the rules below. Not byte-verified against an agent-written original; the agent wrote no file. SHA-256 of the body (UTF-8, between the rules, excluding the newline after each rule): `276d396cf078f6272abf2735886579496a8a1dbf9f4fc21275e9e7d0fb9f2c95`.

---
STATUS: COMPLETE

REQUEST: Phase 11 part A read-only adversarial review of the current working tree (p11adv/** and new tests/** files excluded). Scope: modules/core/**, modules/hadoop/**, datasets/** (manifest, schemas and scripts; samples only grepped), build.sbt, project/*.scala, project/*.sbt, project/build.properties, .scalafmt.conf, .gitignore, and the baseline tests that cover these areas.

VERDICT: CHANGES-REQUIRED. This is a recommendation only; the human decides. I found 3 MAJOR issues and no CRITICAL or BLOCKING ones.

## Module boundaries (checked, no violation)

- **Dependencies match the CLAUDE.md table:**
  - core has no internal dependency.
  - hadoop and entity-resolution depend only on core.
  - spark depends on core and entity-resolution.
  - storage depends on core.
  - rag depends on core and storage.
  - services depends on core, rag and storage.
  - tests depends on core, hadoop, storage, rag and services.
  - There are no cycles, and nothing depends on services.
- **core libraries:** core's only library is upickle/ujson (`build.sbt:32`). It pulls in no Hadoop, Spark, AWS or HTTP library. `java.net.URI` in LoadManifestChecks is not HTTP.
- **hadoop libraries:** hadoop-client-api is Provided. hadoop-client-runtime, slf4j and jcl are Test scope. logback is Runtime. There is no AWS SDK.

## FINDINGS

**F1. MAJOR. Provenance records the wrong dataset version and does not identify the input bytes**
- **Where:**
  - `modules/hadoop/src/main/scala/Pipeline.scala:182-195`: the version comes only from the `snapshot:` line of each manifest entry.
  - `Pipeline.scala:80-81` and `modules/hadoop/src/main/scala/Common.scala:115`: `p.datasetVersions.getOrElse(datasetId, "UNKNOWN")`.
  - `datasets/dataset-manifest.yaml:609` and `:621-629`.
- **Evidence:**
  - The orcid entry has `snapshot: "ORCID Public Data File 2026, figshare DOI 10.23640/07243.34697766.v1, ..."`.
  - Its only sample is `orcid-SYNTHETIC-from-dblp-sample.xml` ("SYNTHETIC, NOT ORCID DATA").
  - The crossref and openalex snapshots say "Live API on 2026-11-19", but the second-sample files were fetched on 2026-11-20 and get the same version.
  - `RunReport.inputs` holds only paths (`Pipeline.scala:142`). The manifest's `sample_sha256` is never recorded.
- **Failing input:** `LocalPipeline --manifest datasets/dataset-manifest.yaml --orcid datasets/samples/orcid/orcid-SYNTHETIC-from-dblp-sample.xml ...`. Every `researcher` record then carries datasetId `orcid` and the real Public Data File version.
- **Impact:** Synthetic stubs derived from dblp are cited as real ORCID Public Data File data. Runs over the first and second samples cannot be told apart, and a live-API input is not reproducible from its provenance. This breaks the CLAUDE.md provenance rule (input dataset ID and version).
- **Owners:**
  - hadoop-engineer: record per-input sha256 and sample identity in RunReport and provenance parameters.
  - dataset-engineer: give each sample its own version id, with synthetic samples marked as such.
- **Suggested test:** run the pipeline on the synthetic ORCID sample. Assert that `researcher.provenance.datasetVersion` (or a parameter) names the synthetic sample and sha `e0f43796...`, and does not name the figshare Public Data File. Assert that `RunReport.inputs` carries the sha256 of each input file.

**F2. MAJOR. DynamoDB table naming contradicts itself inside core**
- **Where:**
  - `modules/core/src/main/scala/LoadManifest.scala:236-241`: "The table name is `<prefix> + tableSuffix`; the prefix comes from the storage configuration".
  - `modules/core/src/main/scala/Config.scala:246`: "full table names (not suffixes of storage.dynamoTablePrefix)".
  - `Config.scala:809-812`: `ConfigLoader.storage` "does not read ... `storage.dynamoTablePrefix`".
  - `modules/spark/src/main/scala/Export.scala:422` writes the prefix+suffix note into dynamodb.json.
  - `LoadManifestChecks.scala:43`: `SuffixPattern = "[A-Za-z0-9_.-]{1,200}"`.
- **Evidence:**
  - The only reader of `storage.dynamoTablePrefix` is `ConfigLoader.deployment` (F3), and that has no production caller.
  - Nothing in `modules/storage/src/main` uses `DynamoDbKeys` or `tableSuffix`.
  - prefix + suffix is never checked against the DynamoDB name rules (3 to 255 characters).
- **Failing input:** a spark `dynamodb.json` with `tableSuffix "researcher_metrics"`. No storage settings object can resolve its table name. A prefix of 60 characters plus a suffix of 200 characters passes validation but is not a legal table name.
- **Impact:** No consistent DynamoDB loader can be written against the core contracts. Any loader must either read the dead `deployment()` section, which also requires unrelated keys, or invent a naming rule.
- **Owner:** domain-engineer.
- **Suggested test:** a core contract test where `ConfigLoader.storage` (or a dedicated reader) exposes the prefix, and where prefix + suffix is validated as a DynamoDB table name. Include an over-length case that must fail.

**F3. MAJOR. Known config gap, confirmed and refined**
- **Where:** `Config.scala:705-742`, `:712`, `:714-717` and `:12`. Also `modules/rag/src/main/scala/RuntimeSettings.scala:116` and `modules/services/src/main/scala/ServiceSettings.scala:24-29`.
- **Confirmed:**
  - `deployment()` requires `storage.vectorIndex`, `storage.dynamoTablePrefix`, `models.embeddingModelId` and `models.generationModelId`.
  - core has no `services.*` keys.
- **Refinements:**
  - (a) `ConfigLoader.settings` and `ConfigLoader.deployment` have no production caller anywhere (core tests only). `RuntimeModels.fromDeployment` has no caller either. So no production module obtains `models.generationModelId` through the core contract, even though `Runtime.scala:117` says model IDs come from configuration through `fromDeployment`.
  - (b) `storage.vectorIndex` (singular) has no consumer anywhere; storage uses the five `storage.vectorIndexes.*` keys. It is a dead required key.
  - (c) `storage.dynamoTablePrefix` is the reverse case: it is needed (F2) but reachable only through the dead `deployment()`.
  - (d) services reads `SCHOLARCHAIN_SERVICES_*` directly, which bypasses core's closed key set, layering, config file and credential check (`checkValue`).
- **Owner:** domain-engineer, with service-engineer and rag-engineer as consumers.
- **Suggested test:** a contract test that every key in `ConfigKeys.all` is read by at least one section reader that has a production caller. Also a test that `services.*` keys load through `ConfigLoader` with bounds.

**F4. MINOR. Integer overflow in the whole-file JSON reader**
- **Where:** `modules/hadoop/src/main/scala/InputFormats.scala:373-374`.
  ```scala
  val limit = maxB.toLong * 64
  val bytes = in.readNBytes((limit + 1).toInt.min(Int.MaxValue - 8))
  ```
  `Config.scala:761` checks this setting only for `>= 1`.
- **Failing input:** `hadoop.input.maxRecordBytes = 33554432`. Then (limit + 1).toInt = -2147483647, so `readNBytes` throws IllegalArgumentException, and every OpenAlex and Crossref map task (non-.jsonl files) fails the job.
  - Lower values near this bound already allocate up to about 1 GiB per mapper.
- **Owners:** hadoop-engineer (clamp the length computation); domain-engineer (add an upper bound in the config).
- **Suggested test:** `JsonRecordReader` with `scholarchain.maxRecordBytes=33554432` on a 2-element envelope returns 2 elements.

**F5. MINOR (security, test gap). The XXE and entity-expansion hardening is never exercised**
- **Where:**
  - `tests/src/test/scala/AdversarialXmlSpec.scala:75-94` and `:135`.
  - `modules/hadoop/src/test/scala/UnitSpec.scala:68`.
  - Protected code: `DblpParser.scala:96-102` and `Normalizers.scala:670-676`.
- **Evidence:**
  - The record reader cuts each record out of the file, so the file-level DOCTYPE never reaches StAX.
  - In the existing tests, the in-record DOCTYPE (`x/inlinedoctype`) and the trailing DOCTYPE (UnitSpec:68) are malformed XML under any factory settings.
  - So every test would still pass if `SUPPORT_DTD=false` or `IS_SUPPORTING_EXTERNAL_ENTITIES=false` were removed.
- **Owners:** test-engineer for tests/**; hadoop-engineer for UnitSpec.
- **Suggested test:** call `DblpParser.parse` directly with a leading `<!DOCTYPE article [<!ENTITY x SYSTEM "file:<canary>">]><article key="k"><title>&x;</title><year>2020</year></article>`. Assert a Left, no canary text in the output, and no loopback connection. Do the same for `OrcidNormalizer.texts`.

**F6. MINOR. Tests and the cluster may use different StAX implementations (UNVERIFIED)**
- **Where:** `DblpParser.scala:97` and `Normalizers.scala:671` use `XMLInputFactory.newInstance()`. `AdversarialXmlSpec.scala:250` asserts the JDK-specific message "Maximum Element Depth limit".
- **Concern:** on an EMR classpath, unshaded woodstox-core (a Hadoop dependency) would likely be chosen through ServiceLoader. Tests run with the JDK's built-in parser, so depth limits, entity handling and error text in production are untested.
- **Owner:** hadoop-engineer. Pin the implementation, or test against Woodstox.

**F7. MINOR. Unknown `SCHOLARCHAIN_*` environment variables are silently ignored**
- **Where:** `Config.scala:12` says "Unknown keys in any layer are rejected (fail closed)". But `Config.scala:586-591` only looks up known names.
- **Failing input:** `SCHOLARCHAIN_HADOOP_PARTITION=8` (a typo) produces no error, and the file value is used.
- **Owner:** domain-engineer. This needs a decision on the `SCHOLARCHAIN_SERVICES_` namespace (F3d).
- **Suggested test:** `resolve` with that environment entry must return `Left(UnknownConfigKey)`.

**F8. MINOR. DOIs are not percent-decoded, so cross-source joins can miss**
- **Where:** `modules/core/src/main/scala/Ids.scala:148-152`: lower-case and strip the prefix only.
- **Failing input:** `normalizeDoi("https://doi.org/10.1002/(SICI)1097-4571(199806)49:8%3C693::AID-ASI4%3E3.0.CO;2-0")` differs from `normalizeDoi("10.1002/(SICI)1097-4571(199806)49:8<693::AID-ASI4>3.0.CO;2-0")`.
- **Impact:** a dblp `ee` DOI and the Crossref DOI fail to join in exact-ID groups. The committed samples contain no such ee (I grepped and found 0), so how often this happens in the full dump is UNVERIFIED.
- **Owner:** domain-engineer. Changing a frozen ID formula needs versioning.
- **Suggested test:** the equality above.

**F9. MINOR. `/>` inside a start-tag attribute value ends the record early, and its children become records**
- **Where:** `InputFormats.scala:229-234` (self-closing detection is `inStart && b == '>'` with `prev == '/'`, without quote awareness) and `:169-176` (in depthBased mode, every element start after the root is treated as a record).
- **Failing input:** `<dblp>\n<article key="x/a" note="a/>b"><author>A</author><title>t</title><year>2020</year></article>\n</dblp>`.
- **Result:** the valid record is lost. It produces one malformed reject plus three `unsupported_record_type` rejects (author, title, year). This is loud, not silent.
- **Related:** the same class of problem as the open pendingUntilFixed at `AdversarialXmlSpec.scala:403-416`.
- **Owner:** hadoop-engineer.
- **Suggested test:** the input above must yield one work `x/a`, or exactly one reject.

**F10. MINOR. Reducer output depends on shuffle value order**
- **Where:** `Ingest.scala:251-260` and `ExactIds.scala:41-47`. A previously evicted value that arrives again is added and evicted again.
- **Already reported:** phase-04 `review-report.md:234,247` covers the counter double-counting.
- **New:** for non-shared kinds (for example `researcher`), `conflictReject` is written again on each re-eviction. Example with 16 small variants and two copies of a larger variant X:
  - Order [16 small, X, X] writes 2 identical rejects and conflict = 17.
  - Order [X, X, 16 small] writes 1 reject and conflict = 16.
  - Hadoop does not guarantee value order within a key, so the reject output itself is not reproducible.
- **Owner:** hadoop-engineer.
- **Suggested test:** feed the same multiset in both orders and require identical reject sets and counters.

**F11. MINOR. One work group is buffered without a bound**
- **Where:** `Ingest.scala:220`: `values.asScala.map(...).toVector`. The design elsewhere bounds every reducer.
- **Failing input:** one dblp or OpenAlex record repeated N times. All N copies times their records are held in memory, so a large N causes an out-of-memory failure.
- **Related:** `WorkGroups.resolve` keeps the copy with the smallest signature, not the newest. With an OpenAlex snapshot in which a work appears in several updated_date partitions, a stale copy can win and the newer one becomes `duplicate_conflict`.
- **Owner:** hadoop-engineer.

**F12. MINOR. Provenance `outputLocation` names a path that never exists**
- **Where:**
  - `Pipeline.scala:93`: `s"$root/$slug/$jobName"`.
  - `Common.scala:118`: `s"${p.logicalRoot}/$kind"`.
  - The actual output is `<root>/run-<hex>/<slug>/<kind>` (`Pipeline.scala:102-104`).
- **Context:** this is documented as intentional (`Pipeline.scala:44-46`), but a record's provenance alone cannot locate its raw output. Only `_RUN.json` can.
- **Owners:** hadoop-engineer, or domain-engineer to redefine the field.

**F13. MINOR. `-dirty` misses untracked files**
- **Where:** `Pipeline.scala:231`: `git status --porcelain --untracked-files=no`.
- **Failing input:** a new, untracked `.scala` file that changes behaviour still produces a clean commit hash as `codeVersion`.
- **Owner:** hadoop-engineer.

**F14. MINOR. `.gitignore` hygiene gaps**
- **Where:** `.gitignore:23-24`: `.env*` followed by `!*.example` re-includes `.env.example`, which CLAUDE.md says must never be the placeholder name. `.gitignore:29-34` has no `*.tfvars`, `*.pem`, `*.key` or credentials patterns, and Phase 12 Terraform is next.
- **Owner:** build-engineer.
- **Verify with:** `git check-ignore -v .env.example terraform.tfvars x.pem`.

**F15. NIT. The DblpNormalizer comment claims all DTD record types are recognised**
- **Where:** `Normalizers.scala:70` says "All record types of the DTD are recognised". But `person` is in `dblp.dtd:32-33` and not in `DblpParser.scala:80-90`, so every `<person>` record becomes an `unsupported_record_type` reject.
- **Owner:** hadoop-engineer.

**F16. NIT. The dblp sampler stores the prefix it says it never stores**
- **Where:** `datasets/scripts/sample-dblp.sh:5` says "Nothing but the filtered sample is written to disk", and `:14` and manifest line 53 say "never stored". But `:26` writes the 40 MB prefix to `$W/part.gz`; it is a temp file, deleted on exit.
- **Owner:** dataset-engineer.

**F17. NIT. Contract suites run twice in `sbt check`**
- **Where:** `build.sbt:150-158`. `check` runs `contractTest` (testOnly `*ContractSpec`) and then `markTestRun` (`Test/test`), so the contract suites run twice. The comment says "exactly once". UNVERIFIED.
- **Owner:** build-engineer.

**F18. NIT. The dblp venue-ID formula is not one-to-one**
- **Where:** `ExternalIds.scala:121-130` replaces `/` with `-`.
- **Failing input:** keys `conf/a-b/X` and `conf/a/b/X` both give `venue:dblp:conf-a-b`.
- **Owner:** domain-engineer. The formula is frozen, so a fix needs a version bump.

**F19. NIT. `featureVersion` is set from the pipeline policy label**
- **Where:** `BlockingJobs.scala:119` sets `MatchCandidate.featureVersion = p.settings.policyVersion`. This mixes the feature-definition label (`PipelineRecords.scala:164-166`) with the Hadoop pipeline policy label.
- **Owner:** hadoop-engineer.

**F20. NIT. Config parsing inconsistencies**
- File values are not trimmed (`Config.scala:545-560`), but environment values are (`:589`).
- `deployment()` rejects a blank `aws.accountId` from the file (`:709`), while `storage()` treats it as absent (`:818`).
- `configVersion` 1.9 is accepted, because `_.num.toInt` gives 1 (`:525`).
- Duplicate keys in a config file: the last value wins silently. Compare the pending `AdversarialLoadManifestSpec.scala:593`.
- **Owner:** domain-engineer.

**Known and still open (not counted as new findings):**
- Shared kinds (venue, institution, topic) drop variant content, including ISSNs, with no counter (phase-04 review 205-209). `RepairBoundedSpec` still asserts only `conflict == 0`.
- The driver is local-only (phase-04 m5). New angle: `LocalPipeline` forces `mapreduce.framework.name=local`, so running the jar on an EMR master would execute every job in one JVM while the cluster idles. That is a cost risk until a cluster driver exists. `LocalFs.scala:13` says "Cluster runs use the stock classes", but no cluster driver exists.
- logback is inside the hadoop assembly jar (phase-04 m11).
- Pending: `Validation.token` accepts invisible Unicode (`AdversarialGraphIdSpec:147`); this also affects dblp keys and work IDs.
- Pending: `<![CDATA[` inside an attribute value (`AdversarialXmlSpec:403`).

## UNVERIFIED
- Whether `sbt check` passes on the current tree: `sbt check`.
- Whether the manifest is consistent with the samples on disk: `bash datasets/scripts/validate-manifest.sh`. It is not part of `sbt check`.
- F6 (which StAX implementation EMR uses):
  - `hadoop classpath | tr ':' '\n' | grep -i woodstox` on an EMR node.
  - Inspect `META-INF/services/javax.xml.stream.XMLInputFactory`.
- F8 (how often dblp ee DOIs are percent-encoded): `zcat dblp.xml.gz | grep -c 'doi.org/10[^<]*%'`. This needs the full dump and a human decision; I did not suggest running it.
- F17 (contract suites run twice): look in the `sbt check` log for two runs of each `*ContractSpec`.
- F4 (overflow): a unit test with `-Dscholarchain.maxRecordBytes=33554432` via `sbt "hadoop/testOnly *"`.
- The `build.sbt` diff (staged `M`): `git diff --cached -- build.sbt`.
- I used no GitHub MCP. It failed to connect (bad Authorization header).

## OWNERSHIP AUDIT
- In my area, the git status snapshot shows only `build.sbt` as staged-modified. Its owner is build-engineer. Its writer is presumably build-engineer, per `docs/agent-runs/phase-10/step2-build-engineer.md`, but I could not confirm this with a diff.
- The snapshot is truncated after `tests/src...`, so I cannot rule out other changed paths in my area.
- I found no mismatch between writer and owner among the paths I could see. I wrote nothing.

## ROUTED OUT / BLOCKED-ON
- Outside my area but connected to F2 and F3: `spark/Export.scala:422` (spark-engineer); `rag/RuntimeSettings.scala:116` and `Runtime.scala:117` (rag-engineer); `services/ServiceSettings.scala` (service-engineer).
- No blockers.

## Not reviewed, or only skimmed
- **core:** not read: GraphIds.scala, ResolutionRecords.scala, Enums.scala, Records.scala lines 160-570. Skimmed: LoadManifestChecks.scala. Not read: core tests other than parts of ConfigContractSpec, and the frozen JSON files.
- **hadoop:** Normalizers.scala lines 274-660 (OpenAlex and Crossref normalizers) seen only through grep. Not read: PipelineIntegrationSpec, IngestIntegrationSpec, IngestHarness, most of UnitSpec, RepairSpec and Repair2Spec, DiskChecker.java, logback-test.xml. I did not compare dblp-entities.tsv against the DTD.
- **tests:** not read: AdversarialUnicodeSpec, AdversarialMissingFieldsSpec, AdversarialDuplicateIdSpec, Fixtures.scala, AdvHarness.scala, CommonNameBlockSpec, GiantTeamSpec, CrossCuttingSpec.
- **datasets:** not read: README, schemas/*.md, the dblp-filter*.sh scripts, the openalex, crossref and orcid samplers, build-orcid-synthetic.sh, and manifest lines 415-593. Samples were not opened, only grepped.

## Findings grouped by owner
- **domain-engineer:** F2, F3, F7, F8, F18, F20, plus part of F4 (config upper bound) and part of F12.
- **hadoop-engineer:** F1 (version derivation and input hashes), F4, F6, F9, F10, F11, F12, F13, F15, F19.
- **dataset-engineer:** F1 (per-sample and synthetic version ids), F16.
- **test-engineer:** F5 (tests/**). UnitSpec belongs to hadoop-engineer.
- **build-engineer:** F14, F17.

## Top 3 to repair first
1. **F1:** downstream answers and reports would cite the real ORCID Public Data File and the wrong live-API dates for data that came from synthetic and second samples. This breaks the constitutional provenance rule, and the fix is cheap (record input sha256 and a per-sample version).
2. **F2 and F3 together:** one owner (domain-engineer) can resolve the dead `deployment()` section, the unconsumed `storage.vectorIndex`, the DynamoDB prefix/full-name contradiction and the missing `services.*` keys at once. These block a consistent DynamoDB loader and the phase-10 gate condition.
3. **F5:** the XML hardening that guards against XXE and entity expansion has no regression protection. A one-line change to factory defaults would pass every current test.

REQUEST_CHANGES
---
