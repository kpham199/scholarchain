# Wire formats and record shapes reported in session d822baaf (Phase 13b)

Every block below is quoted verbatim from the named message. Agent report files in this folder were extracted verbatim from the subagent transcripts; orchestrator text is from the main transcript. Nothing inside the BEGIN/END markers is paraphrased; headings and Source lines are added by the extractor.

Status stated in the session: both provider wire formats (Anthropic Messages, Voyage embeddings) are UNVERIFIED against the providers' official documentation (no network in the session).

NOT FOUND verbatim in any agent or orchestrator message: a field-by-field EvidenceBundle DynamoDB item schema (attribute names); a literal Anthropic or Voyage JSON request/response example. The anthropic-version value appears only in review 4 ("2023-06-01").

## Anthropic Messages (AnthropicLlm) and Voyage embeddings (VoyageEmbedder) wire formats, orchestrator summary

Source: orchestrator report to the human, main transcript, 2026-11-27T21:49:53.372Z, section 3 Wire formats (stated there as UNVERIFIED against the providers' docs)

<!-- BEGIN VERBATIM -->
## 3. Wire formats
Both are UNVERIFIED against the providers' official docs, since there was no network this session. These are names only; no header values are shown.

**AnthropicLlm**
- **Method and URL:** `POST` to the configured `models.generationEndpoint`. The default is `https://api.anthropic.com/v1/messages`. The only hosts allowed are https `api.anthropic.com` or a loopback address. Redirects are never followed.
- **Request headers:** `content-type`, `anthropic-version`, `x-api-key`.
- **Request fields:**

  | Field | Type |
  |---|---|
  | `model` | string |
  | `max_tokens` | integer |
  | `system` | string (the instructions) |
  | `messages` | array with exactly one object: `role` (string, `"user"`) and `content` (string, the untrusted data) |

- **Response fields parsed:**
  - `content[]`: every block with `type == "text"` contributes its `text` string, and the texts are joined.
  - `stop_reason`: `"max_tokens"` is refused.
  - `usage.input_tokens` and `usage.output_tokens`: optional, must be non-negative integers.
  - On an error response, only `error.type` is read, and only when it is a short lower-case token.
- **Error handling:**
  - **Caps:** a call is reserved from the budget before each attempt. If a cap is reached, the result is Fatal `CapReached` and no request is sent.
  - **4xx other than 429:** Fatal, with the message `anthropic HTTP <code> (<error.type>)`.
  - **429 and 5xx (including 529):** Retryable. Up to `maxRetries + 1` attempts are made, then a Fatal "after N attempts".
  - **Timeouts:** the connect timeout, the request timeout and the new total deadline all give a Retryable "timed out after N ms". Other I/O errors are also Retryable.
  - **Other failures:** an oversized body, non-JSON, no text block or a malformed usage value is Fatal. An interrupted call is also Fatal.

**VoyageEmbedder**
- **Method and URL:** `POST` to the configured `models.embeddingEndpoint`. The default is `https://api.voyageai.com/v1/embeddings`. Redirects are never followed.
- **Request headers:** `Content-Type`, `Authorization`.
- **Request fields:**

  | Field | Type |
  |---|---|
  | `input` | array of strings |
  | `model` | string |
  | `input_type` | string, `"document"` or `"query"` |
  | `output_dimension` | integer |

- **Response fields parsed:**
  - `data[]`: the count must equal the number of inputs.
  - `data[].index`: an integer in range, with no duplicates.
  - `data[].embedding`: an array of finite numbers whose length equals the configured dimension.
  - `usage.total_tokens`: optional, must be a non-negative integer.
  - Any parse or validation failure is Fatal for the whole batch.
- **Error handling:**
  - **4xx other than 429** (400, 401, 403, 422 and every other non-2xx outside 429/5xx): Fatal, with a redacted excerpt of the body.
  - **429 and 5xx:** Retryable, with up to `maxRetries + 1` attempts, then a Fatal "after N attempts".
  - **Timeouts:** the connect and request timeouts cover only the wait for headers. **There is no deadline on reading the body** (review finding E1). Other I/O errors are Retryable.
  - **Other failures:** an oversized body is Fatal, and so is an interrupted call.
<!-- END VERBATIM -->

## AnthropicLlm design (transport, request, model, key, caps, response limit, retries)

Source: service-engineer ab87cd76c22b82e6a, returned report 2026-11-27T12:12:56.652Z (Step 5), Task 1

<!-- BEGIN VERBATIM -->
**Task 1: `AnthropicLlm`** (implements the rag `LlmPort`, plus an `LlmPreflight` check)
- **Transport:** JDK `HttpClient` only, no new library. Redirects are never followed. The endpoint is re-checked in the adapter: https to exactly `ModelClientSettings.AnthropicHost`, or a loopback host over http or https. No user info, query or fragment is allowed.
- **Request:** `instructions` goes only into `system`. `untrustedData` goes only into the single user message.
- **Model:** the ID comes from `models.generationModelId` only. A request naming a different model is refused Fatal. The configured ID must contain "haiku" (any case), or the adapter refuses to build.
- **API key:** read at call time from the env var named by `models.generationApiKeyEnvVar`. It is never stored or logged, and is scrubbed with storage `Redact`. Failure messages carry only the HTTP status and the provider's `error.type` token, never body text, because rag copies these messages into the audit. `toString` shows only the key variable's name.
- **Spend caps:** one `GenerationBudget` per process, mirroring `CappedEmbedder`.
  - Before each `complete`: the input estimate (ceil(UTF-8 bytes / 3)) and the output reservation (`maxOutputTokens`) are reserved atomically.
  - One model call is reserved before every HTTP attempt, retries included.
  - After a success, provider-reported usage replaces the estimate. The cap is soft by at most one call, as documented.
- **Response limit:** 64 KiB plus 32 bytes per output token, at most 8 MiB.
- **Output checks:** `stop_reason` `max_tokens` is refused, and so is malformed usage.
- **Retries:** 429 and 5xx (529 included), I/O errors and timeouts are retried through storage `Retry`, with `models.maxRetries + 1` attempts. When retries run out the failure is returned as Fatal, so rag's `BoundedLlm` doesn't retry on top.
- **Bedrock:** `FailClosedLlm` makes no network call and its preflight fails.
- **Wire format:** it is UNVERIFIED against Anthropic's docs; there was no network.
- **Tests (`AnthropicLlmSpec`, 12):** request shape, call-time key, redaction, retry and status classes, no redirect, response limit, malformed output, model check, call cap, token caps with soft semantics, the Bedrock switch, the endpoint allowlist.
<!-- END VERBATIM -->

## Service wiring inputs and env settings (graph run ID, code version)

Source: service-engineer ab87cd76c22b82e6a, returned report 2026-11-27T12:12:56.652Z, Task 2

<!-- BEGIN VERBATIM -->
**Task 2: wiring** (`ServiceWiring.build` and `ServiceMain.application` in `Wiring.scala` and `Application.scala`)
- **Inputs:** config through `ConfigLoader.storage`, `ConfigLoader.modelClients` and `DynamoAuditSink.fromConfig`.
- **Graph run:** new setting `SCHOLARCHAIN_SERVICES_GRAPH_RUN_ID`, accepted as `run:` or `run-` plus 64 hex. The service reads that run's `neptune` load manifest from S3, checks it is for the same run, and builds `GraphRunContext.fromManifest`. The code version comes from `SCHOLARCHAIN_CODE_VERSION`.
- **Model adapters:** `Llms.fromSettings`, and a capped Voyage embedder for query-type inputs.
- **Graph readers:** two read-only readers, so retries never multiply. The runtime's reader uses `storage.retry.*`; the graph API's uses one attempt, because `GraphService` retries itself.
- **Researcher directory:** `GraphResearcherDirectory(port, neptune, once, runId)` over a services shim, `ReaderQueryPort`. Storage keeps the raw Neptune port private (F12), so this was the only way to build the bridge. The shim accepts only exact closed-template text.
- **Readiness:** `/readyz` is ready only when everything above is present and the live preflights pass (generation key and budget, embedding key and budget). Any missing piece leaves the engine unconfigured and is logged by config path or variable name, never a value.
- **No network in tests:** every port is injected, and building the wiring makes no network call.
- **Tests (`WiringSpec`, 7):**
  - A fully configured world is ready.
  - A real end-to-end answer runs over a loopback fake provider.
  - Each missing piece (graph run, manifest, wrong-run manifest, code version, non-Haiku model, audit table) leaves the service not ready.
  - A missing key, or Bedrock, gives 503 with no provider call.
  - No secret value appears in readiness output or problems.
  - `ReaderQueryPort` accepts only closed templates.
<!-- END VERBATIM -->

## Graph API: N1 response fields and graph switch setting

Source: service-engineer ab87cd76c22b82e6a, returned report 2026-11-27T12:12:56.652Z, Tasks 3 and 4

<!-- BEGIN VERBATIM -->
**Task 3: N1 fix** (`GraphService`)
- **Rows:** every row is checked with `GraphRunStamps.foreignStamps` against the served run. A foreign row is never returned and never expanded. A node that exists only in another run is 404 on both node endpoints. The neighbourhood response adds `staleRowsRefused`.
- **Properties:** `GraphService.currentProperties` applies `GraphRunStamps.currentProperty` to every property that has its own `P__loadRunId` stamp or a per-window name. A stale or stamped-but-empty value is withheld, and only its name is listed in the new `staleProperties`.
- **No run:** with a blank run, every row is refused. The old 2-argument `GraphStore.of` is kept but deprecated, and it fails closed this way.
- **Tests (`GraphRunStampSpec`, 5):** the mutation check above showed 3 of them fail without the filter. The property tests also fail without the change by construction, because the stale values would be served.

**Task 4: graph switch**
- **Setting:** `graphApiEnabled`, env `SCHOLARCHAIN_SERVICES_GRAPH_API_ENABLED`, default false. It is services-local, read through the existing `ServiceSettings` contract, so I didn't need to block on domain-engineer.
- **When OFF:** `Api.routes` registers no route at or below `/v1/graph`, so every graph path is literally an unknown path: 401 without credentials, then 404 `not_found`, with no 405 or `Allow` header.
- **Matching rules I chose:**
  - Matching runs on the already percent-decoded segments, so `/v1/gr%61ph` counts as `/v1/graph`.
  - Matching is exact and case-sensitive, so `/v1/GRAPH` is unknown.
  - Empty segments (`//`, a trailing `/`) are 404.
  - Dot segments are never resolved. `/v1/./graph`, `/v1/x/../graph` and `%2e` forms match no literal segment, so they are 404.
- **Dot segments as rejection:** I first rejected dot segments outright. I reverted that because it would change the ratified `tests/` expectation that `/v1/jobs/..` returns 400 `invalid_id`, and it added no safety.
- **Tests (`GraphSwitchSpec`, 6):** OFF is the default; every encoded graph path gives exactly the unknown-path 404 or 401, and the fake store sees 0 calls; ON serves the decoded canonical path only; dot segments in a parameter position give `invalid_id`; the run setting is validated; the route table has no graph route while OFF.
<!-- END VERBATIM -->

## Evidence bundle storage (persistence to storage.table.evidenceBundle)

Source: service-engineer ab87cd76c22b82e6a, returned report 2026-11-27T12:12:56.652Z, Task 5

<!-- BEGIN VERBATIM -->
**Task 5: evidence bundle persistence** (`RuntimeEngine`)
- **How:** after `rt.answer`, the bundle goes through `RagBundle.toCore`, with provenance built as `RagAnswer.toCore` does (`audit:<requestId>`). It is then written to the `storage.table.evidenceBundle` table through `EvidenceBundles.put`.
- **Failure policy:** fail closed for an answered result. A bundle that can't be converted or stored withholds the answer, and the client gets 502 `downstream_failure`. Abstained and refused results are logged and still returned.
- **Tests:** the end-to-end test checks that the audit entry's `bundleId` resolves to the stored bundle, that the bundle names `Fx.alice`, and that its provenance points back to the audit entry. A failing bundle table returns 502 and does not leak the answer.
<!-- END VERBATIM -->

## API contract changes and unverified wire format note

Source: service-engineer ab87cd76c22b82e6a, returned report 2026-11-27T12:12:56.652Z, section 9

<!-- BEGIN VERBATIM -->
**9. RISKS AND FOLLOW-UPS** (decisions for the human or orchestrator)
- **API contract changes:**
  - `/v1/graph/**` is now OFF by default.
  - Node responses add `staleProperties`; neighbourhood responses add `staleRowsRefused`.
  - Stale nodes now return 404.
  - Infra-engineer has to set `SCHOLARCHAIN_SERVICES_GRAPH_RUN_ID` (and `..._GRAPH_API_ENABLED` if the graph API is wanted) in the task definition, or `/readyz` stays 503.
  - `SCHOLARCHAIN_CODE_VERSION` currently gets `var.image_tag`. The runtime requires a git commit format (`[0-9a-f]{7,40}`).
- **Withheld answers already audited:** the runtime writes its audit entry (status `answered`) before the bundle is persisted. A withheld answer therefore still has an audit entry whose bundle may be missing. The request ID is logged.
- **Caps are per process**, not a global limit, as the core doc states. The provider-side spend limit is the true hard cap.
- **Haiku check:** enforcing "haiku" in the model ID is my reading of §3.1. Say if you'd rather drop it.
- **Unstamped base properties:** properties that come from the vertex row (not vertex-properties tables) have no stamp of their own, so they rely on the vertex `loadRunId`. A value that was empty in the current run but set in an earlier one cannot be detected. That would need a storage or planner change (storage-engineer).
- **Constitution text:** the edited `CLAUDE.md` and `docs/agents.md` §3.1 in the working tree still say "proposed, pending human ratification". You reported that the human ratified them. A session restart is required before they take effect.
- **Unverified wire formats:** the Anthropic wire format and the `anthropic-version` value are UNVERIFIED against the vendor's docs.
<!-- END VERBATIM -->

## Blank-vs-absent settings rule (final step-5 report)

Source: service-engineer ab87cd76c22b82e6a, final report 2026-11-27T12:37:48.201Z (complete message)

<!-- BEGIN VERBATIM -->
## Follow-up report: blank `GRAPH_RUN_ID` defect (service-engineer)

**1. STATUS:** COMPLETE for this fix. Both runs you asked for pass: `services/test` and `tests/testOnly ...AdversarialP11ConfigSpec`. The repository `sbt check` was not run, as you instructed. The earlier BLOCKED-ON still stands: test-engineer has to update the `tests/src/test/scala/svcadv/**` graph cases for the graph switch default and the run stamps.

**2. REQUEST:** Refuse `SCHOLARCHAIN_SERVICES_GRAPH_RUN_ID` (and `..._GRAPH_API_ENABLED`) when the variable is set but blank. Add feature tests for both. Document and test that encoded spellings reach only the canonical graph route when the switch is on.

**3. FILES CHANGED** (all within my artifacts):

**`C:\Users\kalvi\scholarchain\modules\services\src\main\scala\ServiceSettings.scala`** (the fix)
- **:274-282, the `GRAPH_RUN_ID` field.** A blank or whitespace value is now refused with `SCHOLARCHAIN_SERVICES_GRAPH_RUN_ID is set but blank`, and the value is never echoed. Before, line 272 turned a blank value into `None`. An absent variable still means unset, so the service is not ready.
- **:183-188, `Field`.** It gets a new `unset` predicate.
- **:298-299, `toEnv`.** `toEnv` now leaves out an optional setting that is unset. Without this, the default settings would write `GRAPH_RUN_ID=""`, and the test-engineer control (default settings round-trip through the environment) would then be refused.
- **`GRAPH_API_ENABLED`.** It does not have the same pattern: it uses the `bool` field, which already refuses anything other than `true` or `false`, blank included. No change was needed; the new test covers it.

**`C:\Users\kalvi\scholarchain\modules\services\src\main\scala\Application.scala`**
- Doc comment on `Api.routes`. While the switch is on, percent-encoded spellings of the literal segments (for example `/v1/gr%61ph/...` or `/%76%31/graph/...`) are decoded by design before matching. They reach exactly the same canonical graph route and nothing else. Spellings that still differ after decoding (case, dot segments, empty segments) match no route and get 404.

**`C:\Users\kalvi\scholarchain\modules\services\src\test\scala\GraphSwitchSpec.scala`**
- **New test, "Phase 11 contract: both new variables SET blank or whitespace are refused, unechoed".** For both variables and each of `""`, `" "` and `"\t "`, it checks that the value is refused and that the error names the variable. It also checks that a marker value is refused and never echoed. Against the old code, the `GRAPH_RUN_ID` part fails.
- **Updated test, "graph run setting".** The old assertion that a blank value means `None` is gone. It now checks that an absent variable means no graph run, and that the defaults round-trip through `toEnv` without the variable.
- **Strengthened ON test.** Three encoded spellings (`/v1/gr%61ph/nodes/<id>`, `/%76%31/%67%72%61%70%68/nodes/<id>`, `/v1/graph/n%6Fdes/<id>`) each return 200 with a JSON body equal to the canonical path's. Exactly the two canonical graph routes are registered.

**4. COMMANDS RUN** (from the repo root, one sbt at a time):
- `sbt -batch services/scalafmtAll services/Test/scalafmtAll services/scalafmtCheckAll services/Test/scalafmtCheckAll services/test`: exit 0.
- `sbt -batch "tests/testOnly scholarchain.adversarial.p11adv.AdversarialP11ConfigSpec"`: exit 0.

**5. TESTS**
- `services/test`: PASS, `Tests: succeeded 142, failed 0` (12 suites).
- `tests/testOnly scholarchain.adversarial.p11adv.AdversarialP11ConfigSpec`: PASS, `Tests: succeeded 11, failed 0`. This includes the line-136 test "every SCHOLARCHAIN_SERVICES_* variable set blank is refused, never defaulted".

**6. PROVENANCE:** The pass lines in section 5 are copied from the output of the two commands above.

**7. ROUTED OUT:** None this time. The svcadv graph-case updates from my earlier report are still owed by test-engineer.

**8. BLOCKED-ON:** None for this fix. The earlier BLOCKED-ON test-engineer item for `tests/src/test/scala/svcadv/**` is unchanged.

**9. RISKS AND FOLLOW-UPS:** `toEnv` no longer emits optional settings that are unset. Only `GRAPH_RUN_ID` is optional; every other variable is still emitted as before.
<!-- END VERBATIM -->

## AnthropicLlm F1: total-deadline exchange (sendAsync + BoundedBody)

Source: service-engineer a20eab4eb9647fa64, final report 2026-11-27T21:26:10.573Z

<!-- BEGIN VERBATIM -->
**Behavior, F1:**
- `attemptOnce` no longer uses `send` with `ofInputStream`. It now uses `http.sendAsync` with a new `AnthropicLlm.BoundedBody` body subscriber, then `fut.get(models.requestTimeoutMs)`.
- The subscriber completes only when the body ends, so this one deadline covers the whole exchange: send, headers and every body byte. `.timeout(timeout)` stays on the request.
- When the deadline passes (or the call is interrupted or cancelled), the future is cancelled and the body subscription is dropped. The timeout produces the same failure as before: `StoreFailure.Retryable("anthropic request timed out after N ms")`. That means the usual retries, then Fatal "after N attempts".
- The key is still redacted.
- Budget semantics are unchanged: one call is reserved per attempt, and a failed attempt's token reservation stays charged.
- The size bound is kept. The subscriber cancels and returns `None` as soon as `maxResponseBytes` is passed, which still gives Fatal `ResponseTooLarge`.
- I/O errors in the exchange stay Retryable, and an `IllegalArgumentException` stays Fatal.
- The old `AnthropicLlm.readBounded` was only used here, so the subscriber replaced it. The class doc now describes the deadline.
<!-- END VERBATIM -->

## F3: answered result without evidence bundle gives 502

Source: service-engineer a20eab4eb9647fa64, final report 2026-11-27T21:26:10.573Z

<!-- BEGIN VERBATIM -->
**Behavior, F3:**
- In `RuntimeEngine.persistBundle`, an Answered result with `bundle = None` now throws `RuntimeEngine.BundleNotPersisted`. This follows the existing pattern when the bundle store fails: the service answers 502 `downstream_failure`. It logs only the request ID and a fixed message.
- An Answered result with no bundle store configured is withheld the same way. Production always passes `Some(bundles)`, so this only closes the gap. This part goes beyond the literal order.
- Abstained and refused results without a bundle are still returned (200).
- Test seam: the primary constructor is now `private[services]` and takes `(String, String) => RagAnswer`. A public auxiliary constructor takes `CollaborationRuntime`, so the production call site is unchanged.
- F2 is untouched. Its "Residual" note in the RuntimeEngine doc comment is kept word for word.
<!-- END VERBATIM -->

## VoyageEmbedder E1: total deadline and BoundedBody

Source: storage-engineer adf549fcc56eebb2b, final report 2026-11-27T22:33:06.904Z

<!-- BEGIN VERBATIM -->
   **Behavior:**
   - `attemptOnce` now uses `http.sendAsync(req, info => VoyageEmbedder.BoundedBody(limit))` and then `fut.get(settings.requestTimeoutMs, MILLISECONDS)`. That single deadline covers connecting, the response headers and every body byte.
   - On a timeout, an interrupt, a cancellation or an execution exception, `abort()` cancels both the future and the subscription.
     - A timeout becomes an `HttpTimeoutException`, which is Retryable with the same message prefix: "voyage request timed out after N ms: ...".
     - An interrupt is Fatal ("voyage request interrupted") and the thread is re-interrupted.
     - A wrapped IOException is Retryable. A wrapped IAE is Fatal. Any other cause becomes an IOException naming only its class.
   - New `VoyageEmbedder.BoundedBody`, a `BodySubscriber[Option[Array[Byte]]]`:
     - It completes `Some(bytes)` only when the body ends. If the body goes over the limit, it cancels the subscription and completes `None`, which is reported as Fatal `ResponseTooLarge`.
     - It fixes the race the reviewer found in the F1 version. An `AtomicBoolean cancelled` flag is set first in `cancel()`, before it cancels any subscription already stored. `onSubscribe` stores the subscription first, then checks the flag, and calls `s.cancel()` instead of `request` if it is already cancelled. `onNext` ignores data after cancellation.
   - Unchanged: the 429/5xx Retryable and other non-2xx Fatal classes, the size bound, key redaction, never following redirects, `Retry` and the "after N attempts" Fatal wrapping, and `CappedEmbedder` (not touched).
   - I removed `VoyageEmbedder.readBounded`, since nothing in the repo uses it any more (I checked with grep). `HttpSupport.readBounded` in services is a different function and is untouched.
   - The class doc now has a "Deadline" paragraph, and its failure-class list includes the IAE and interrupt cases.
<!-- END VERBATIM -->

## Parquet decompressed bound (MINOR 1), embed cap semantics (MINOR 3), Voyage response size bound (MINOR 4), heap (MINOR 2)

Source: storage-engineer a279f9add91c70e45, returned report 2026-11-27T08:59:09.252Z (review-fix round)

<!-- BEGIN VERBATIM -->
   - New limit `ParquetLimits.maxUncompressedBytes`, default `DefaultMaxUncompressedBytes` = 1 GiB at :93.
   - In `decode` (:278-285), after the codec check and before any page is read, the reader sums `getTotalUncompressedSize` over every column chunk of every row group. The sum saturates instead of overflowing. Over the limit gives `DecodedTooLarge`; a negative size in the footer gives `Corrupt`.
   - Why 1 GiB: it is 8 times the 128 MiB object limit. A normal Spark snappy part file decodes to about 1.5 to 4 times its size, so it stays well under.
   - Residual risk, written into the doc: parquet-mr allocates each page from its own page header, which this check does not see. A crafted file whose page headers disagree with its footer is not caught. `OutOfMemoryError` still escapes, by design.

2. **Embed cap can be exceeded by one batch (MINOR 3)**, `Embedders.scala`
   - I chose the documented soft-cap option.
   - Doc (`CappedEmbedder`): it now says the estimate is NOT an upper bound on provider tokens (non-Latin scripts, digits and punctuation can produce more than one token per 3 bytes). It no longer calls the estimate "conservative". It states the cap is soft by at most one batch's (reported − estimate), after which every later call and `preflight` is refused.
   - Code (:449): `embedWithUsage` now refuses when `budget.remaining <= 0` before reserving. Before this, a zero-estimate call (empty texts) still reached the provider once the budget was exactly at the cap.

3. **Unbounded Voyage response (MINOR 4)**, `Embedders.scala`
   - `attemptOnce` (:193) now uses `BodyHandlers.ofInputStream()` and `VoyageEmbedder.readBounded`, which reads at most limit+1 bytes and always closes the stream.
   - A longer body, 2xx or error, is refused as `StoreFailure.Fatal` starting with `VoyageEmbedder.ResponseTooLarge` (:236). It is not retried.
   - The limit is `maxResponseBytes(n, dims)` (:251): 64 KiB + n × (256 + 32 × dims), capped at Int.MaxValue − 8. That allows 64 KiB for the envelope or an error body, 256 bytes per embedding object, and 32 bytes per value (a JSON double is at most about 24 characters plus a separator). For example, 128 texts × 1024 dims is about 4.3 MB.
   - The class doc now describes this bound.

4. **Whole-manifest heap (MINOR 2)**, docs only, no limit
   - The `ParquetRowSource` doc (Parquet.scala:145) gives the per-file transient bound (`maxObjectBytes` + `maxUncompressedBytes`) and says retained memory is about `table.rows` × the decoded row size.
   - The `LoadGuard.readTables` doc (LoadGuard.scala:109) says all tables are held at once: about the sum of `rows` × decoded row size over all tables, plus the per-file transient bound. It says to size the loader task from the manifests' `rows`.
<!-- END VERBATIM -->

## Parquet reader formats: table layout, size limits, type mapping, codecs, errors

Source: storage-engineer a279f9add91c70e45, returned report 2026-11-27T08:23:22.610Z (first report), section DESIGN

<!-- BEGIN VERBATIM -->
DESIGN
- **How bytes are read:** `ObjectStore.list` finds the files under the table location, and `ObjectStore.get` fetches each one (both go through `Retry`). The fetched bytes are wrapped in `ByteArrayInputFile`. Its stream is a `DelegatingSeekableInputStream` over a `ByteArrayInputStream` subclass that exposes the position and checks seek bounds. Records are read with the Parquet example API: a `ParquetReader.Builder[Group](InputFile)` subclass that returns `GroupReadSupport`. No Avro, no Hadoop FileSystem, no hadoop-aws.
- **Why a list operation was needed:** Spark writes each table as a directory of part files, so the existing get-only port could not find them. I added a read-only `list` to the existing port rather than a new port.
- **Table layout** (taken from `modules/spark/Export.scala`):
  - The location is `LoadManifest.resolve`, which must be `s3://` or `s3a://` in the allowed bucket. Production allows `storage.dataBucket` only.
  - Partition directories follow the Hive scheme, one `col=value` per entry of `partitionColumns`, in order (`window=2020-2021`, `bucket=3`). Spark's `%XX` escaping is decoded strictly, `__HIVE_DEFAULT_PARTITION__` reads as null, and partition values are taken from the path. A partition column that also appears inside the file is refused.
  - Data files must end in `.parquet`. Hidden segments (`.x`, or `_x` with no `=`) and zero-byte keys ending in `/` are skipped. Files are read in key order.
- **Size limits:**
  - `ParquetLimits.DefaultMaxObjectBytes` is 128 MiB. That is Parquet's and Spark's default row-group size (`parquet.block.size`), so a normal one-row-group part file fits, and only one object is held in memory at a time.
  - The size is checked from the listing for every file before any fetch, then again on the fetched bytes.
  - At most 10,000 objects per table.
  - Decoded rows are capped at the manifest's `rows` (`TooManyRows`, checked against footer row counts before decoding).
- **Type mapping** (Spark 4, non-legacy format):

| Column type | Parquet type accepted |
|---|---|
| string | BINARY with the STRING annotation |
| long | INT64, no annotation or signed INT(64) |
| int | INT32, no annotation or signed INT(32) |
| double | DOUBLE, no annotation |
| boolean | BOOLEAN, no annotation |
| array<T> | 3-level LIST group (`repeated group list { element }`) with an element of the scalar mapping above |

  Legacy 2-level lists, DATE, JSON, float and other types are refused. A value missing from a record becomes `Cell.Null`, and `RowChecks` then enforces nullability. A null array element is refused.
- **Codecs:** only UNCOMPRESSED and SNAPPY are accepted. The check runs on the footer before any page is decompressed. ZSTD is refused because zstd-jni is excluded from the build; GZIP, LZ4, LZ4_RAW, LZO and BROTLI are refused because nothing tests them with these jars.
- **Errors:** every failure is a typed `ParquetReadError` and the table returns no rows. The cases are `UnsupportedLocation`, `ListFailed`, `TooManyObjects`, `UnexpectedObject`, `BadPartitionValue`, `ObjectTooLarge`, `ObjectMissing`, `GetFailed`, `UnsupportedCodec`, `MissingColumn`, `UndeclaredColumn`, `PartitionColumnInFile`, `UnsupportedColumnType`, `NullArrayElement`, `TooManyRows`, `Corrupt` (any exception, including a footer/record count mismatch) and `MissingRuntimeClass` (`LinkageError`). `rows()` turns the error into a message ending "nothing loaded", and `LoadGuard.readTables` then refuses before any write.
<!-- END VERBATIM -->

## Audit store constructors and TTL item attribute

Source: storage-engineer a279f9add91c70e45, returned report 2026-11-27T08:24:38.669Z

<!-- BEGIN VERBATIM -->
  - New companion `object DynamoAuditStore` with two constructors:
    - `fromSettings(store: KeyValueStore, audit: AuditTableSettings, retry: Retry, clock: Clock): DynamoAuditStore`
    - `fromConfig(cfg: ResolvedConfig, store: KeyValueStore, retry: Retry, clock: Clock): Either[List[ValidationError], DynamoAuditStore]`, which is `ConfigLoader.auditTable(cfg).map(fromSettings(...))`.
  - The class itself and its constructor are unchanged, so the existing callers and tests still work.
- `C:\Users\kalvi\scholarchain\modules\storage\src\test\scala\AuditStoreSpec.scala`: one new test (below).

TEST ADDED: "fromConfig: the store from ConfigLoader.auditTable writes the configured table and TTL". It resolves the shipped `scholarchain-defaults.json` plus the fixture values plus `storage.table.audit=example-audit-cfg`, then builds the store with `fromConfig`.
- **Valid config:** appending one entry writes to the configured table with `expiresAt = 1_700_000_000 + 2592000`, which is the shipped default TTL applied to `createdAtMs/1000`. The put carries `NotExists(auditId)`.
- **Invalid config yields `Left` and no store, in three cases:** the audit table name is missing; the name equals the run-ledger table; the TTL is 0. No extra item is written.
- It fails without the change because `fromConfig` did not exist before.
<!-- END VERBATIM -->

## Graph read row limit / non-object row counting (readCounted)

Source: storage-engineer a279f9add91c70e45, final report 2026-11-27T10:24:10.289Z

<!-- BEGIN VERBATIM -->
FIX: `modules/storage/src/main/scala/GraphRead.scala:273-274`, in `ReadOnlyGraphReader.readCounted`.
- The reader keeps object rows first, then applies the limit, as before F3: `objs = xs.toList.collect { case o: ujson.Obj => o }`, and it returns `objs.take(resultRowLimit)`.
- `nonObject` is now `xs.size - objs.size`, so it counts every non-object row in the full raw result, including rows past the cut.
- Effects:
  - Junk rows no longer use up limit slots.
  - A truncated result again has exactly `resultRowLimit` rows, so rag's truncation check keeps working.
  - `ResearcherNames.lookup` still reports non-object rows as invalid.
- The doc comment at :259-262 now describes this.
<!-- END VERBATIM -->

## Audit sink item shape (auditId rag:+requestId, payload, payloadSha256, createdAtMs, expiresAt) and researcher directory mapping

Source: rag-engineer a543e9922b75d767b, returned report 2026-11-27T09:28:21.450Z (first report)

<!-- BEGIN VERBATIM -->
**Design: `DynamoAuditSink(store: DynamoAuditStore) extends AuditSink`**
- **Audit ID:** `"rag:" + record.requestId`. The prefix keeps rag entries from colliding with IDs from other writers to the same table.
- **Payload:** `record.json`, the audit record body unchanged. The store sets `payloadSha256`, `createdAtMs` and the TTL field `expiresAt`.
- **Pre-check before any put:** the body's `requestId`, `answerSha256` and `status` (as its wire value) must match the record's own fields, and the request ID must not be blank. If any of these fail, the sink returns `Fatal` and writes nothing.
- **Write semantics are the store's, unchanged:**
  - Every put is conditional on the entry not existing (`attribute_not_exists`), so an existing entry is never overwritten.
  - Re-persisting the identical record is reported by the store as already written, and the sink returns success.
  - A different payload under the same ID returns the store's `ConditionFailed` as a `Left`.
  - Any other store failure, after the store's own bounded retry, is also returned as a `Left`.
  - The existing runtime then refuses the answer with the abstention code `audit_failed`.
- **Constructors:** `DynamoAuditSink.fromSettings(kv, AuditTableSettings, retry, clock)` and `DynamoAuditSink.fromConfig(ResolvedConfig, kv, retry, clock)`. The second reads the audit table settings through `ConfigLoader.auditTable` and returns `Either[List[ValidationError], DynamoAuditSink]`.

**Design: `GraphResearcherDirectory(reader: GraphReader, runId: RunId, rowLimit: Int) extends ResearcherDirectory`**
- **Lookup:** it calls `ResearcherNames.lookup` with the run ID, which uses the fixed `ResearcherByNormalizedName` query template. The name travels only as a query parameter.
- **Mapping from each name row:**
  - `researcherId`, `nameVariants` and `displayName` are copied. If the vertex has no display name, the researcher ID is used instead.
  - The name index has no entity-resolution statistics, so `sourceIds` is empty, `resolutionConfidence` is `None`, and both pair counts are 0. Nothing is made up.
- **The bridge returns a failure instead of a list when:**
  - the lookup key is not already in `Names.normalize` form, or `limit` is below 1;
  - the lookup dropped any stale row (from another graph run) or invalid row, so a partial list is never passed off as complete;
  - the reader's row limit is below the requested `limit` and the results reached it, so the list may have been cut short;
  - the store fails. The store's failure is passed through unchanged.
- **Otherwise:** it returns at most `limit` entries. The resolver still re-checks every entry against the graph vertex.
- **Constructor:** `GraphResearcherDirectory(reader, runId, neptune: NeptuneSettings)`, which takes the row limit from `resultRowLimit`.
<!-- END VERBATIM -->

## Audit sink test assertions (item fields)

Source: rag-engineer a543e9922b75d767b, returned report 2026-11-27T09:28:21.450Z

<!-- BEGIN VERBATIM -->
**Audit sink:**
- **Configured table and TTL:** the record is written to the configured table (`example-audit`) under `rag:<requestId>`. The payload equals `record.json`, `payloadSha256` is correct, `createdAtMs` equals the clock, and `expiresAt` equals now/1000 + 600. The put condition is `NotExists("auditId")`.
- **`fromConfig`:** it uses `storage.table.audit` and `storage.ttl.auditSeconds` (TTL 120), and returns validation errors when no table is configured.
- **Identical re-persist:** succeeds, two puts are made, one item is stored, and the payload is unchanged.
- **Conflicting re-append:** returns a `Left(ConditionFailed)` containing "not overwritten", and the first entry is kept.
- **Store failure is passed back:** `Fatal` is returned unchanged after exactly one put. `Retryable` is returned after 3 puts and 2 backoff sleeps. Nothing is stored in either case.
- **Inconsistent record:** a mismatched requestId, answerSha256 or status, or a blank ID, is refused with no put.

**Audit sink inside the real `CollaborationRuntime`:**
- **Answered:** the stored payload equals `answer.audit.json`.
- **Conflict or store down:** with a conflicting entry already in the table, or with the store down, the answer is Refused with `audit_failed` and has no claims or evidence bundle. The existing item is unchanged.
<!-- END VERBATIM -->

## Directory entry counts after F1 fix (Option[Long], not recorded)

Source: rag-engineer a543e9922b75d767b, final report 2026-11-27T10:02:13.271Z (complete message)

<!-- BEGIN VERBATIM -->
1. **STATUS:** COMPLETE. The rag-scoped checks pass. I did not run `sbt check`, as instructed; you still need to run `bash .claude/hooks/verify-tests-ran.sh run`.

2. **REQUEST:** Fix review findings F1, F2, F4, F5 and F6 on the rag storage bridges, editing only modules/rag/**. F3 belongs to storage-engineer.

3. **FILES CHANGED** (all inside modules/rag):
- `C:\Users\kalvi\scholarchain\modules\rag\src\main\scala\StorageBridges.scala` (new)
- `C:\Users\kalvi\scholarchain\modules\rag\src\main\scala\RuntimePorts.scala`
- `C:\Users\kalvi\scholarchain\modules\rag\src\main\scala\Resolver.scala`
- `C:\Users\kalvi\scholarchain\modules\rag\src\main\scala\Evidence.scala`
- `C:\Users\kalvi\scholarchain\modules\rag\src\main\scala\Runtime.scala`
- `C:\Users\kalvi\scholarchain\modules\rag\src\test\scala\StorageBridgesSpec.scala` (new)
- `C:\Users\kalvi\scholarchain\modules\rag\src\test\scala\CollabFixture.scala`
- `C:\Users\kalvi\scholarchain\modules\rag\src\test\scala\CollabRepairSpec.scala`
- `C:\Users\kalvi\scholarchain\modules\rag\src\test\scala\CollabRuntimeSpec.scala`

   The three Collab* test files only change from `0, 0` to `Some(0L), Some(0L)`, plus `Some(2L)` and `Some(3L)` in two `.copy` calls.

**Neptune column finding.** Yes, the Neptune load carries the counts onto the Researcher vertex:
- The Spark export registers `nodes_researcher` as a Researcher vertex table (`modules/spark/src/main/scala/Export.scala:308,356`).
- That export's columns include `unresolvedPairCount` and `conflictPairCount`. Spark fills missing values with 0 (`Canonical.scala:292-293`).
- The storage planner writes every column that is not a key as a vertex property (`Neptune.scala:152-158` and the vertex section from `:169`). So the vertex gets `unresolvedPairCount:Long` and `conflictPairCount:Long`. The storage test fixture `StorageFixtures.scala:122-123` shows these columns.
- There is no `resolutionConfidence` column anywhere. `sources` holds source names, not source IDs, so it is not mapped to `sourceIds`.

   Storage gap (owner storage-engineer): vertex-file properties carry only the vertex-level `loadRunId`. They get no per-property run stamp; only the separate vertex-properties files get those (`Neptune.scala:300-316`). If a later export ever wrote an empty count, Neptune would keep the old run's value under the new vertex stamp. Today this cannot happen, because Spark never writes null for these columns. It is a latent stale-value risk, not a current defect.

**Fixes:**

- **F1 (MAJOR):** pair counts are now optional end to end, and "not recorded" is never shown as 0.
  - Types: `DirectoryEntry` counts (`RuntimePorts.scala:74-75`), `Candidate` counts (`Resolver.scala:16-17`, with JSON `null` when unknown at `:27-28`) and `ResolvedIdentity.unresolvedPairCount` (`Evidence.scala:118`) are now `Option[Long]`. `None` means not recorded.
  - The directory returns `None` for both counts (`StorageBridges.scala:157-164`).
  - The resolver reads the counts from the confirmed vertex it already loads (`Resolver.scala:114-126`, used at `:157-158`). If the directory and the vertex both have a value, the larger one wins. A present but malformed vertex value (not a non-negative whole number) makes the count unknown.
  - The ORCID path no longer invents `0, 0`; it passes `None, None` and the vertex fills them (`Resolver.scala:173`).
  - Unknown conflict count makes the identity Ambiguous, with reason "...conflict pairs are not recorded..." (`Resolver.scala:244`). This is the fail-closed choice: a known positive conflict count is already Ambiguous, so a count that might be positive must not let a person be picked silently.
  - Unknown unresolved count adds the identity_uncertain gap ("...are not recorded...") (`Runtime.scala:443-450`). This is the worst case of that rule, because a known positive unresolved count only adds the gap.
  - Rendering at `Runtime.scala:439` and `:814-815` now prints "unresolved mention pairs not recorded" when the count is unknown.
- **F2 (MINOR):** the primary constructor is private (`StorageBridges.scala:128`). The only factory, `GraphResearcherDirectory(port, neptune, retry, runId)` (`:171`), builds the read-only graph reader itself and takes the row limit from the same `NeptuneSettings`.
- **F4 (MINOR):** added the requested tests (listed under TESTS).
- **F5 (NIT):** the `DirectoryEntry` and `ResearcherDirectory` scaladoc now matches the code (`RuntimePorts.scala:58-87`).
- **F6 (NIT):** the audit body is serialised once in `DynamoAuditSink.payload` (`StorageBridges.scala:51`). That text is parsed back and checked (`consistent`, `:68`), and the same text is stored (`persist`, `:36`).

4. **COMMANDS RUN:**
- `sbt -batch rag/scalafmtAll rag/test`: exit 0.
- `sbt -batch rag/scalafmtCheckAll`: exit 0.
- Apart from these, only read-only grep, sed and git status commands, plus perl and sed edits to my own files.

5. **TESTS:** `sbt -batch rag/scalafmtAll rag/test`: **PASS**. "Total number of tests run: 246, Suites: completed 19, aborted 0, Tests: succeeded 246, failed 0". All existing tests still pass, including the ORCID tests.

   New tests in `StorageBridgesSpec`:
   - **`:286`** (F4): row limit 3, requested limit 4, two rows returned. The list is returned, not refused as truncated.
   - **`:299`** (F1): a single match whose vertex has `conflictPairCount = 2` comes back Ambiguous through `GraphResearcherDirectory`. The code is `identity_ambiguous`, the candidate shows `Some(2)`, and the reason says "2 conflicting mention pairs".
   - **`:308`** (F1): a vertex with no counts, a null count, the string "zero", or -1 is Ambiguous. The candidate's `conflictPairCount` is `None`, its JSON value is `null` (not 0), and the reason says "not recorded".
   - **`:324`** (F1): an unknown unresolved count still answers. The identity has `None`, the text says "unresolved mention pairs not recorded" and never "...0", and there is exactly one identity_uncertain gap saying "not recorded".
   - **`:341`** (F1): a vertex count of 3 is used and rendered as measured ("unresolved mention pairs 3", plus the gap). With measured 0 counts, the answer shows 0 and has no gap.
   - Updated: the found-name test now expects `None` counts, and the runtime fixtures give vertices counts of 0, as the Spark export does.

   Without the fix, `:299` fails (the vertex count was ignored, so the name resolved), and `:308` and `:324` fail (0 was shown).

6. **PROVENANCE:** `FakeLlm` stub only. Fixtures are `CollabFixture` (with `FixtureNeptune` vertex counts set through `propValues`) and `RagFixtures.configValues`. Storage code is real at HEAD 3ca528f, faked only at the lowest ports (`MemKv`, `NamePort`). No AWS or model calls.

7. **ROUTED OUT:**
- F3 (rows that are not JSON objects are dropped without being counted, `GraphRead.scala:250`) goes to storage-engineer.
- The missing per-property stamp on Researcher vertex-file properties (above) also goes to storage-engineer.

8. **BLOCKED-ON:** None.

9. **RISKS AND FOLLOW-UPS:**
- **Directory counts still trusted:** a directory other than the production one can still supply counts. When both the directory and the vertex have a value, the larger wins, so a directory can make a candidate stricter but never more permissive than the vertex. If the vertex has no count, though, a test-style directory's `Some(0)` is trusted. The production directory always passes `None`.
- **No confidence column:** `resolutionConfidence` stays not recorded in production because no column exists. The rule that makes a low-confidence match Ambiguous therefore never fires in production. Adding a confidence column is a spark-engineer and storage-engineer decision.
- **ORCID path:** an ORCID-resolved identity with an unknown conflict count is still Resolved. The conflict rule never applied to the ORCID path, so this is unchanged behaviour; it now renders "not recorded" plus a gap.
- **Signature change:** `GraphResearcherDirectory.apply` is now `(port, neptune, retry, runId)`, which matters for future wiring in services (service-engineer).
- **Next step:** the human or orchestrator should run `bash .claude/hooks/verify-tests-ran.sh run`.
<!-- END VERBATIM -->

## Core config keys: audit table, ceilings, env var name rule, endpoint keys

Source: domain-engineer a1bb1827f4b16e60d, final report 2026-11-27T08:13:09.981Z

<!-- BEGIN VERBATIM -->
- **1. Audit keys: done, with one change from the requested pattern.**
  - Added `storage.table.audit` (env `SCHOLARCHAIN_DYNAMO_TABLE_AUDIT`) and `storage.ttl.auditSeconds` (env `SCHOLARCHAIN_DYNAMO_TTL_AUDIT_SECONDS`).
  - The TTL default is `2592000`, in the defaults file. It must be >= 1.
  - The table name is required and has no default, like the other table names. It must follow the DynamoDB name rule, and it must differ from any other `storage.table.*` name that is set.
  - Change from the pattern: I did not add the keys to `DynamoTables` or `storage()`. They are read only by a new `ConfigLoader.auditTable(cfg): Either[List[ValidationError], AuditTableSettings(tableName, ttlSeconds)]`. Making the table key required in `storage()` would have broken the full-config fixtures in `modules/rag` (RagFixtures), `tests/` (RagAdv) and `modules/storage` (StorageFixtures), none of which are mine. This is the same approach as `modelClients`, and it leaves `StorageSettings` unchanged.
  - Storage needs to call `ConfigLoader.auditTable` to feed `DynamoAuditStore`.
- **2. Ceilings: done.**
  - The ceilings are now 600 / 3_000_000 / 600_000 / 50_000_000. The defaults are unchanged.
  - The doc comment now says the ceilings are 2x / 2x / 2x / 2.5x the defaults, human-approved on 2026-11-27. It also says the caps are counted per process and are not a global limit, and that the spend limit set with each provider is the true hard cap.
- **(a) `pa-` pattern: done.**
  - A `pa-` token is now treated as a credential only if it also contains an upper-case letter or `_`. A lower-case hyphenated label (a-z, 0-9 and `-`, the repo's naming style) can therefore never be rejected. Mixed-case keys and the existing canaries are still caught. `sk-ant-` is unchanged.
  - Trade-off: an all-lower-case Voyage key would no longer be caught. I have not checked Voyage's key format against vendor docs (UNVERIFIED), and the doc comment says so.
- **(b) Weak negative test: done.**
  - I chose the `isLeft`-only assertion in ModelClientConfigSpec's "modelClients reads no aws, storage…" test. Its bad `limits.maxModelCalls` value made the loader return early, so the other four bad values were never checked, and removing any single check still passed.
  - That was the only `isLeft`-only negative test in the 13b work. The other one, at ConfigContractSpec:128, existed before 13b.
  - It now asserts the exact error code and the exact set of failing keys. A separate check covers the cap error.
- **(c) Env var name allowlist: done.** Names must match `[A-Z][A-Z0-9_]{2,63}`, and the `AWS_` / `SCHOLARCHAIN_` denylist still applies. I updated an existing test value from `_EXAMPLE_GEN_KEY_VAR_2` to `EXAMPLE_GEN_KEY_VAR_2`.
- **(d) Bedrock endpoint: done, because the fix was small.** An endpoint key is now read only when its provider is selected (new `Extract.strIf`). If voyage or anthropic is selected and its endpoint is missing, loading still fails with MissingRequired.
<!-- END VERBATIM -->

## Terraform Audit table key/TTL, IAM, env var

Source: infra-engineer ad2bbbf6332af10e7, returned report 2026-11-27T09:36:16.595Z (first report), Per-item summary

<!-- BEGIN VERBATIM -->
1. **Audit table:** I added `audit` to `local.dynamo_tables` with name `scholarchain-dev-Audit`, hash key `auditId` (S), no sort key, and TTL on `expiresAt`. Like the other tables it is on-demand with deletion protection unless `cleanup_mode`, and is encrypted with the same data key. PITR is **on**: audit entries are evidence, not disposable state like QuerySession. A test asserts the keys, TTL, PITR and billing mode.

2. **Runtime IAM:** a new `AuditAppend` statement grants only `dynamodb:PutItem` and `dynamodb:GetItem` on the Audit table ARN. The loader gets nothing.

3. **Env var:** `SCHOLARCHAIN_DYNAMO_TABLE_AUDIT` is set. `SCHOLARCHAIN_DYNAMO_TTL_AUDIT_SECONDS` is deliberately not set, so the app default of 2592000 s applies; a test asserts it is absent.
<!-- END VERBATIM -->

## Loader CLI args as required by LoaderMain (orchestrator follow-up to infra-engineer)

Source: orchestrator follow-up message to infra-engineer ad2bbbf6332af10e7, 2026-11-27T09:36:50.796Z, item C

<!-- BEGIN VERBATIM -->
C. Loader arguments in the pipeline: the Step Functions loader step passes only SCHOLARCHAIN_RUN_ID, but LoaderMain needs `(--graph-run run-<64 hex> | --manifest-prefix <relative key prefix>/) --stages neptune,dynamodb,s3vectors [--neptune-confirm-polls n] [--neptune-poll-interval-ms ms]` (modules/storage/src/main/scala/LoaderMain.scala:41-95). Make the state machine pass the container command/args (ContainerOverrides Command) built from the execution input, with --stages from input (default: the stages the pipeline needs; note the DynamoDB stage currently refuses — "no DynamoDB manifest loader", LoaderMain.scala ~141 — so do not default to it), and exactly one of --graph-run / --manifest-prefix. Keep values from execution input passed as separate args (no shell interpolation). Also update scripts/reproduce/run-bounded-pipeline.sh `--run-loader` if it builds the loader input. Tests for the generated ASL if your test harness covers it.
<!-- END VERBATIM -->

## Step Functions loader input validation and container Command

Source: infra-engineer ad2bbbf6332af10e7, returned report 2026-11-27T09:44:33.089Z, item C

<!-- BEGIN VERBATIM -->
   - **C (loader arguments), `pipeline/main.tf`:**
     - ValidateInput now also requires, when `loader.run` is true:
       - exactly one of `graphRun` (`^run-[0-9a-f]{64}$`) or `manifestPrefix` (LoaderMain's pattern; no `..`, no `//`);
       - optional `stages`: 1 to 2 distinct values from {neptune, s3vectors};
       - optional integer `neptuneConfirmPolls` (1..1000) and `neptunePollIntervalMs` (1..600000). These bounds are LoaderMain's.
     - LoadStores is now a JSONata state. Its container `Command` is built as separate array elements: `--graph-run X` or `--manifest-prefix X`, then `--stages a,b` (default `neptune,s3vectors`), then the optional poll flags. `SCHOLARCHAIN_RUN_ID` is still set.
     - **dynamodb is neither the default nor accepted.** LoaderMain refuses that stage, so accepting it would only fail after the cluster had already run.
     - Tests: one existing assertion was rewritten for the JSONata form, and a new run, `loader_command_built_from_validated_input`, checks the command pieces, the default stages, the environment variable, the validation clauses, and that dynamodb is absent.
     - **The JSONata is not executed by these tests**, only checked as text. Step Functions behaviour is UNVERIFIED until the human runs the read-only `aws stepfunctions validate-state-machine-definition`.
   - **C (script), `run-bounded-pipeline.sh`:**
     - New flags: `--loader-graph-run`, `--loader-manifest-prefix` (`{{RUN_ID}}` is replaced by this run's ID), `--loader-stages`, `--loader-neptune-confirm-polls`, `--loader-neptune-poll-interval-ms`.
     - The script checks them locally first. Loader flags without `--run-loader` are refused.
     - The loader object is built with `jq --arg` only, never by pasting text into JSON.
     - Not run: it needs AWS and git-clean preconditions, and `jq` is missing locally.
   - `sbt check` was not run: no file covered by it changed.
<!-- END VERBATIM -->

## Loader image ENTRYPOINT argument pass-through

Source: build-engineer ae00a7915b7373131, returned report 2026-11-27T09:56:00.184Z

<!-- BEGIN VERBATIM -->
**Argument pass-through.**
- Without `--`, the start script swallows some of the arguments meant for LoaderMain (I read the staged start script's `process_args`):
  - it treats `-h`, `-v`, `-d`, `-main`, `-java-home` and `-jvm-debug` as its own options;
  - it hands `-D*`, `-XX*` and `-J*` to the JVM;
  - `--` stops this, and everything after it goes to the app unchanged.
- The `CMD` that Step Functions overrides is appended after the `--` in ENTRYPOINT, so every argument reaches LoaderMain.
- `package.sh` proves this on every run (step `loader-args`):
  - it merges the staged bin/ and conf/ layer directories the way the image does;
  - it runs the ENTRYPOINT exactly as written in `images.tsv`, under a stand-in `java` that prints its argv;
  - it requires the exact argv: application.ini options, then `-cp`, the classpath, `scholarchain.storage.LoaderMain`, and then all 13 test arguments unchanged.
- The 13 test arguments are `--graph-run run-<64hex> --stages neptune,s3vectors -h -d -Dx=y -main Other -J-Xmx1g -- "a b" ""`.
- Result: `CHECK loader-args PASS`.
- Manual comparison:
  - without `--`, `-d` disappeared and `-Dx=y` went to the JVM;
  - with `--`, both reached LoaderMain unchanged.
<!-- END VERBATIM -->

## LoaderMain CLI (orchestrator read-only check)

Source: orchestrator report to the human, main transcript, 2026-11-27T07:33:15.589Z (table row)

<!-- BEGIN VERBATIM -->
| `--manifest-prefix` design | **Yes** | `LoaderMain.scala:41-79`: exactly one of `--graph-run` or `--manifest-prefix`, and the prefix must be relative, end in `/`, and contain no `..` or `//`. |
<!-- END VERBATIM -->

## Review note on --manifest-prefix

Source: code-reviewer aac6dd43949655cab (review 1), final report 2026-11-27T08:51:31.562Z, finding 8

<!-- BEGIN VERBATIM -->
8. **NIT: `--manifest-prefix` skips the run-ID match.** C:\Users\kalvi\scholarchain\modules\storage\src\main\scala\LoaderMain.scala:196-199
   - With `--manifest-prefix`, no check ties the manifest's runId to anything. This matches the spec; it is noted for the provenance record.
   - LoadGuard still records the manifest provenance.
<!-- END VERBATIM -->

## Reviewer statement of the Anthropic request format to verify

Source: code-reviewer a4b2ebf95696cb18d (review 4), final report 2026-11-27T12:41:48.688Z

<!-- BEGIN VERBATIM -->
2. The Anthropic request format (headers `x-api-key`, `anthropic-version: 2023-06-01`, the response fields, 529 as overloaded). The author marked it UNVERIFIED; it needs a human check against the official Anthropic Messages API documentation.
<!-- END VERBATIM -->

## Reviewer F2: audit entry vs bundle ordering

Source: code-reviewer a4b2ebf95696cb18d (review 4), final report 2026-11-27T12:41:48.688Z, F2

<!-- BEGIN VERBATIM -->
- **F2 MINOR.** This is the residual the author flagged. `C:\Users\kalvi\scholarchain\modules\services\src\main\scala\Wiring.scala:83-86,96-118`.
  - Evidence: rag writes the audit entry (status `answered`, with `bundleId`) before `persistBundle`. When the bundle put fails, the client gets a 502, but the audit still says `answered` and points to a bundle that does not exist.
  - Why it matters: no unsupported claim is released, but the audit trail no longer matches what was served, and a provenance check would find a dangling `bundleId`.
<!-- END VERBATIM -->

## E2E audit entry contents and audit traceability gap

Source: test-engineer ac969a90d326cb616, returned report 2026-11-27T10:21:50.833Z

<!-- BEGIN VERBATIM -->
- **E2E-1:** Parquet load, then a `direct_coauthors` question, gives Answered. Claims are verified and cite both loaded coauthor edges and their works. There is exactly one audit entry, `rag:req-e2e-1`; its payload equals the audit record and its SHA matches. `createdAtMs` is the fixed clock, and `expiresAt` is now/1000 + 600, the TTL attribute. The audit body carries the status, answer hash, bundle ID, graph run ID and the evidence IDs of the verified claims. A measured zero is rendered as "0".

- **Audit traceability gap.** My first E2E-1 assertion, that the durable audit names the cited graph edge, failed. The audit payload lists only bundle-local evidence IDs (`G1`..`G7`) plus a content-hashed `bundleId`; it holds no graph node or edge IDs. That matches the documented AuditRecord contract ("evidence IDs"), so I changed the assertion to that contract. However, nothing in the wiring tested here persists the evidence bundle. From the DynamoDB entry alone, a claim cannot be traced to graph IDs, which matters for the provenance rule in CLAUDE.md. The bundle persistence owner (rag-engineer or service-engineer, presumably the EvidenceBundle table) should decide; a human decision may be needed.
<!-- END VERBATIM -->

## Pre-batch-2 gap analysis: app-side Audit table shape and loader args

Source: Explore a2ae30aa8d5229d58, final report 2026-11-27T08:56:50.414Z

<!-- BEGIN VERBATIM -->
| Audit DynamoDB table with TTL on `expiresAt`, plus IAM for it | **No.** The module supports a TTL per table, but `local.dynamo_tables` has only 5 tables (RunLedger, EntityLinkCache, QuerySession, EvidenceBundle, ArtifactRegistry). The runtime role's DynamoDB grants cover only `query_session` and `evidence_bundle` (Get/Put) and three tables read-only. The app side expects table `Audit`, hash key `auditId`, TTL `expiresAt`. | `infra/terraform/locals.tf:31-37`; `modules/dynamodb/main.tf:38-44`; `modules/identity/main.tf:181-190`; `modules/storage/src/main/scala/Dynamo.scala:126`; `Audit.scala:16-35` |
| No loader image or build definition, although an ECR repo and task definition for `loader` exist. The Step Functions loader step passes only `SCHOLARCHAIN_RUN_ID`, but `LoaderMain` needs `--graph-run`/`--manifest-prefix` and `--stages` arguments | `package.sh:319-321`; `pipeline/main.tf:315-320`; `LoaderMain.scala:41-44` | build-engineer, infra-engineer, storage-engineer | yes, for loading stores | no |
<!-- END VERBATIM -->
