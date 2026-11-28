# Review 1: code-reviewer aac6dd43949655cab

- Agent id: aac6dd43949655cab
- Agent type: code-reviewer
- Task description (meta.json): Review Phase 13b core/storage/build diff
- Start time (first prompt, UTC): 2026-11-27T08:48:01.219Z
- Final report time (UTC): 2026-11-27T08:51:31.562Z
- Commit(s) named in prompt: HEAD c14a61f
- Round reviewed (as stated in prompt): Batch 1 (first 13b review) - uncommitted Phase 13b working-tree changes against HEAD c14a61f; scope build.sbt, project/Dependencies.scala, modules/core/**, modules/storage/**
- Number of returned reports (SubagentHandback calls): 1
- Source: subagents/agent-aac6dd43949655cab.jsonl, last SubagentHandback message

## Prompt, first 40 lines (verbatim)

> Review the uncommitted Phase 13b working-tree changes in ScholarChain (repo root C:\Users\kalvi\scholarchain) against HEAD c14a61f. Scope: build.sbt, project/Dependencies.scala, modules/core/**, modules/storage/** (modified and untracked files; list them with Glob/Read — you have no shell). Out of scope: README.md and docs/** (docs drafts, not part of this review). A full `sbt check` passed on exactly this content (2,102 tests, 0 failed).
> 
> What the changes are meant to do (human-approved spec):
> - build: parquet-hadoop 1.16.0 (Spark 4.1.4's version) for storage only; no Avro, no hadoop-aws; zstd-jni, commons-pool, javax.annotation-api excluded; hadoop-client-api 3.4.3 + hadoop-client-runtime 3.4.2 (intransitive) + jcl-over-slf4j reused from the ledger at compile scope; snappy-java 1.1.10.8 / aircompressor 2.0.3 pinned. The human approved parquet-hadoop as the ONLY new library — flag anything beyond its closure and the already-pinned project artifacts.
> - storage: Parquet-backed TableRowSource (`Parquet.scala`) reading via the existing S3 client (new read-only `ObjectStore.list` + `S3ObjectStore.list` via ListObjectsV2), 128 MiB object cap, 10,000 objects/table, row cap = manifest rows, codecs UNCOMPRESSED+SNAPPY only, fail-closed typed errors; LoaderMain production wiring (gap source removed), `--manifest-prefix`/`--graph-run` CLI; DynamoAuditStore (append-only, conditional put, TTL attribute) with `fromSettings`/`fromConfig`; Voyage embedder and embed cap (`Embedders.scala`); Neptune researcher name template; GraphRead/Dynamo changes.
> - core: model client config (`models.*`: Voyage embeddings, Anthropic Haiku-class generation, model ID from config only, Bedrock selectable but fails closed, no bedrockruntime dependency), API keys only as env-var NAMES (allowlist `^[A-Z][A-Z0-9_]{2,63}$` + AWS_/SCHOLARCHAIN_ denylist), per-process spend caps (defaults 300 / 1.5M / 300k / 20M; ceilings 600 / 3M / 600k / 50M), credential-shape detection (`pa-` narrowed to require an upper-case letter or `_`; `sk-ant-` unchanged), endpoints required only for the selected provider, audit keys `storage.table.audit` (required, no default) and `storage.ttl.auditSeconds` (default 2592000) via separate `ConfigLoader.auditTable`.
> - Standing constraints: CLAUDE.md module table (storage → core only; core no Hadoop/Spark/AWS/HTTP); no live AWS/API calls in tests; secrets never read, logged or echoed; provenance rules; every behavior change has a feature test that fails without it.
> 
> Review for: correctness bugs; module-boundary and ownership violations (who wrote what is not visible to you — judge only paths vs. modules); secret exposure or credential echo; fail-open paths (any way a load partially writes, an oversized/corrupt/unsupported Parquet loads, a cap is bypassed, Bedrock silently works, an audit entry is overwritten); weak or missing tests (tests that would pass without the change); resource/memory bounds; IAM/permission implications (S3 ListBucket); anything contradicting the spec above. Severity labels: BLOCKING / MAJOR / MINOR / NIT. Give file:line evidence for every finding and a final verdict (APPROVE or CHANGES-REQUIRED). Be concise.

## Final returned message (verbatim)

<!-- BEGIN VERBATIM -->
STATUS: COMPLETE

REQUEST: Phase 13b uncommitted working tree against HEAD c14a61f. Scope was build.sbt, project/Dependencies.scala, modules/core/** and modules/storage/**. README.md and docs/** were out of scope.

VERDICT: APPROVE-RECOMMENDED. This is a recommendation; the human decides. I found no BLOCKING and no MAJOR findings. The MINOR items below can be fixed now or recorded as conditions.

Method limit: I have no shell, so I could not produce a diff against HEAD. I read the full current content of the key files (Parquet.scala, LoaderMain.scala, Audit.scala, Embedders.scala, ObjectStore.scala, S3ObjectStore.list, the Config.scala model/audit/caps sections, the defaults JSON, build.sbt, Dependencies.scala). For the modified files (GraphRead, Neptune, Dynamo) I read only the relevant sections. I did not read Rows.scala; its row-count check (lines 82-83) is the only part I relied on. See UNVERIFIED.

## Spec conformance (confirmed)

- **Build:** storage depends only on core (build.sbt:79-89).
- **Parquet dependency:** parquet-hadoop 1.16.0 excludes parquet-avro, org.apache.avro, zstd-jni, commons-pool and javax.annotation-api (Dependencies.scala:102-110). snappy-java 1.1.10.8 and aircompressor 2.0.3 are pinned. hadoop-client-api 3.4.3, hadoop-client-runtime 3.4.2 (intransitive) and jcl-over-slf4j are at compile scope (lines 120-132). There is no hadoop-aws and no bedrockruntime. Core has no new dependency.
- **Parquet reading fails closed:**
  - Location must be in an allowed bucket (Parquet.scala:159-164).
  - Listing is bounded at maxKeys+1 (AwsAdapters list and Parquet.scala:145-152).
  - Objects over 128 MiB are refused from the listed size before fetch, and again on the fetched bytes (166-169, 236-238).
  - The codec is checked on the footer before any page is decoded (254-257).
  - Footer rows are checked against the manifest budget (260-261), and the record count must equal the footer count (282, 292).
  - Wrong-shape, missing, extra or partition columns are refused (297-326).
  - LoadGuard.readTables reads every table before any write, and RowChecks requires rows == manifest rows (Rows.scala:82). Neither a short listing nor a partial read can load.
- **Bedrock fails closed:** FailClosedEmbedder fails preflight and every call (Embedders.scala:307-319), and LoaderMain refuses the stage at preflight (LoaderMain.scala:315-319).
- **Audit is append-only:** writes use `attribute_not_exists` plus a hash readback, and a payload conflict is never overwritten (Audit.scala:105-119). Audit keys are read by a separate `ConfigLoader.auditTable`: the table name is required, the TTL default 2592000 is in the defaults file, and the table name must differ from the other tables (Config.scala:1333-1346).
- **Model client config:**
  - API keys are env var NAMES only, with the allowlist plus an AWS_/SCHOLARCHAIN_ denylist (Config.scala:1258, 1376-1381).
  - Caps default to 300 / 1.5M / 300k / 20M with ceilings 600 / 3M / 600k / 50M (scholarchain-defaults.json:17-20, Config.scala:607-610).
  - The `pa-` credential shape is narrowed (Config.scala:693-696).
  - An endpoint is checked only for the provider that is selected (Config.scala:1384-1396).
- **Secrets:** the key is read at call time and scrubbed from every excerpt and log. Redirects are never followed. toString shows only the env var name.
- **No live calls in tests:** the Voyage tests use a loopback HttpServer (VoyageEmbedderSpec.scala:19-20), and productionPorts is tested with `env = _ => None` (LoaderMainSpec.scala:304).
- **IAM:** the loader role already has s3:ListBucket on the data bucket, limited to the curated/graph/... prefixes (infra/terraform/modules/identity/main.tf:281-290). The new list call needs no new IAM.

## FINDINGS

1. **MINOR: no bound on decompressed size (decompression bomb).** C:\Users\kalvi\scholarchain\modules\storage\src\main\scala\Parquet.scala:250-265
   - The 128 MiB cap applies to compressed bytes only. A crafted SNAPPY file can declare very large uncompressed pages and cause an OutOfMemoryError.
   - `NonFatal` and `LinkageError` do not catch an OutOfMemoryError (lines 267-269), so the process dies.
   - This still fails closed (crash before any write), but it gives a denial of service from a single object.
   - Fix: sum `ColumnChunkMetaData.getTotalUncompressedSize` over the footer blocks and refuse above a limit, with a test.
   - Owner: storage-engineer.

2. **MINOR: memory for a whole manifest is unbounded.** C:\Users\kalvi\scholarchain\modules\storage\src\main\scala\Parquet.scala:216-227 together with LoadGuard.scala:112-122
   - Every table of a manifest is held in memory as `Seq[Row]` before writing. The only bound is the manifest row counts: up to 10,000 objects of 128 MiB per table, decoded.
   - The fail-closed ordering is correct, but the heap needed is not bounded by bytes.
   - Fix: add a per-table or per-manifest byte or row limit, or document the loader task heap sizing.
   - Owner: storage-engineer (sizing decision: human).

3. **MINOR: the embed cap can be exceeded by one batch.** C:\Users\kalvi\scholarchain\modules\storage\src\main\scala\Embedders.scala:399-405, 414-415
   - The reservation uses the estimate ceil(bytes/3). The provider-reported `total_tokens` then replaces it through `adjust`, with no cap check.
   - A batch whose real usage is above its estimate (for example emoji or CJK-heavy text) pushes `used` past `maxEmbedTokens`.
   - Without a reported usage, an underestimate stays charged at the lower value.
   - The class doc calls the estimate "conservative", which is UNVERIFIED for non-Latin text.
   - The EmbedCapSpec "never exceed" test passes only because its fake reports usage at or below the estimate.
   - Fix: document the cap as soft by up to one batch's (actual − estimate), or reserve with a stricter estimate. Add a test where usage is above the estimate.
   - Owner: storage-engineer.

4. **MINOR: the Voyage response body has no size limit.** C:\Users\kalvi\scholarchain\modules\storage\src\main\scala\Embedders.scala:189
   - `BodyHandlers.ofString` reads the whole body into memory with no limit.
   - Expected size is about 4 bytes × dimensions × batch, so a limited body handler is cheap.
   - Owner: storage-engineer.

5. **MINOR (escalate to human / factory-engineer): CLAUDE.md wording on HTTP.** C:\Users\kalvi\scholarchain\modules\storage\src\main\scala\Embedders.scala:3, 113-119
   - storage now makes outbound HTTP calls with the JDK java.net.http client to the Voyage API. CLAUDE.md says "services is the only HTTP layer".
   - The build edge is legal (JDK only, no new library) and the human-approved spec names this embedder. Still, the wording should say whether outbound model-provider clients in storage are allowed (storage already uses url-connection-client for AWS), so that later reviews do not flag it as drift.
   - Owner: factory-engineer (constitution wording), ratified by the human.

6. **NIT: stale comments in the version ledger.** C:\Users\kalvi\scholarchain\project\Dependencies.scala:21, 25
   - Both say "Test scope (only)" for slf4j and hadoopClientRuntime. jcl-over-slf4j and hadoop-client-runtime 3.4.2 are now compile scope in storage.
   - They therefore ship in the services container next to the 3.4.3 API jar. The "may align later" note is now a production runtime mismatch, which the human approved.
   - Owner: build-engineer (comments). Any alignment of the version: dependency-updater.

7. **NIT: the key env var name can point at any secret.** C:\Users\kalvi\scholarchain\modules\core\src\main\scala\Config.scala:1376-1381
   - The allowlist accepts any variable name that is not AWS_ or SCHOLARCHAIN_, for example GITHUB_TOKEN. That value would then be sent as a Bearer token.
   - The risk is limited because the endpoint host is allowlisted (Voyage, Anthropic or loopback only).
   - This is acceptable as specified. Optionally add a name-pattern hint such as `*_API_KEY`.
   - Owner: domain-engineer.

8. **NIT: `--manifest-prefix` skips the run-ID match.** C:\Users\kalvi\scholarchain\modules\storage\src\main\scala\LoaderMain.scala:196-199
   - With `--manifest-prefix`, no check ties the manifest's runId to anything. This matches the spec; it is noted for the provenance record.
   - LoadGuard still records the manifest provenance.
   - Owner: storage-engineer (no action required).

On tests: every behavior listed in the spec has a targeted test that would fail without the change:
- Parquet bounds: the lying-size refetch check, codec, corrupt, layout, location, too many objects and too many rows.
- Audit conflict.
- Cap refusal with no HTTP request.
- Bedrock preflight.
- Ceilings at value and value + 1.
- `pa-` narrowing in both directions.
- Endpoint only for the selected provider.
- Key redaction.

The only test gaps are the ones tied to findings 1, 3 and 4.

## UNVERIFIED

- The dependency closure: is parquet-hadoop's closure (plus the hadoop-client jars) the only new set, with no Avro, hadoop-aws, zstd-jni or commons-pool?
  - Verify with `sbt "show storage/Runtime/fullClasspath" "show services/Runtime/fullClasspath" "storage/evicted"`.
- The exact line-level changes in the modified files Rows.scala, GraphRead.scala, Neptune.scala, Dynamo.scala, AwsAdapters.scala, Fakes.scala and ConfigContractSpec.scala. I reviewed current content only. Verify with:
  - `git diff c14a61f -- modules/storage modules/core build.sbt project/Dependencies.scala`
- The `sbt check` pass (2,102 tests, 0 failed). I am relying on the orchestrator's statement. Verify from the recorded marker or log of `bash .claude/hooks/verify-tests-ran.sh run`.
- The Voyage and Anthropic wire shapes, the key prefixes, and the 1024-dimension default are UNVERIFIED in the code itself; no vendor docs were available.

## OWNERSHIP AUDIT

I cannot see who wrote each path; I judged paths against modules only.

| Path | Owner per docs/agents.md |
|---|---|
| build.sbt | build-engineer |
| project/Dependencies.scala, structure and new `val`s | build-engineer |
| project/Dependencies.scala, the values in `Versions` (parquet, snappyJava, aircompressor) | dependency-updater |
| modules/core/** (Config.scala, the defaults JSON, ConfigContractSpec, AuditTableConfigSpec, ModelClientConfigSpec) | domain-engineer |
| modules/storage/** (all main and test files listed in git status) | storage-engineer |

On Dependencies.scala: adding a new pinned entry touches both owners (section 3 binding). Confirm that the agent that wrote the new `val`s and their values is recorded, or route the values to dependency-updater for sign-off.

I saw no out-of-module paths and no new module edge. Core still has no Hadoop, Spark, AWS or HTTP dependency.

## ROUTED OUT / BLOCKED-ON

- **infra-engineer (security change, human approval):**
  - An Audit DynamoDB table with TTL on `expiresAt`, and IAM `dynamodb:PutItem`/`GetItem` on it for whichever role writes audit entries. Neither is in Terraform yet; no audit table matched in infra/terraform.
  - Delivery of VOYAGE_API_KEY / ANTHROPIC_API_KEY from Secrets Manager into the loader and services tasks.
- **Human / factory-engineer:** CLAUDE.md wording on outbound HTTP in storage (finding 5).
- Nothing is BLOCKED-ON.
<!-- END VERBATIM -->
