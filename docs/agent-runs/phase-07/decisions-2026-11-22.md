# Phase 7 human decisions, 2026-11-22

Recorded by the orchestrator from the human's answers in this session.

1. Verification: run `sbt quick` instead of `sbt check` for this phase ("Instead of sbt check do sbt quick, my goal now is to finish as much as I can do a quick check then move onto the next phases"). The Stop hook still requires an `sbt check` marker, so the marker stays stale until the human runs `bash .claude/hooks/verify-tests-ran.sh run`.
2. Dependencies: "Approve, no Bedrock". Pin AWS SDK v2 s3, dynamodb, neptunedata, s3vectors, url-connection-client (Compile), sts (Runtime); exclude netty-nio-client and apache-client; slf4j-api override. bedrockruntime is not added. Storage defines an Embedder port with a local fake only.
3. Parquet: "Row-source port only". Storage defines a TableRowSource port, and loaders are tested with in-memory rows. The real Parquet reader is deferred and recorded as a known gap.
4. Reload semantics: "Upsert by stable key". A new runId overwrites S3 Vectors and DynamoDB items that have the same stable key. A same-runId reload is skipped through isIdempotentSkip. The run ledger records the runId of every write.
5. Config keys: "domain-engineer adds them". domain-engineer adds a Neptune reader endpoint, the Neptune loader IAM role ARN and a bulk-load staging prefix to the Phase 3 config loader before Step 4.

## Orchestrator readings (for the human to confirm)

- R1 (decision 2): the question the human approved said "Netty and Apache HTTP clients excluded". The orchestrator read this as covering `software.amazon.awssdk:apache5-client`, which SDK 2.57.11 declares at runtime, and routed that exclusion to build-engineer (see `step3-build-engineer-addendum.md`). PENDING HUMAN CONFIRMATION.
- R2 (TTL): EvidenceBundle has no TTL. Bundles carry provenance cited by answers, so they are not treated as disposable. Only QuerySession has a TTL. PENDING HUMAN CONFIRMATION.
- R3 (table names): the five DynamoDB table names are full names, not suffixes of `storage.dynamoTablePrefix` (domain-engineer's reading). PENDING HUMAN CONFIRMATION.

## Human decisions after the review (2026-11-22), recorded verbatim

- Route F1 to F5 and the cheap minors to their owners, one agent at a time. Defer the expensive minors and record them as known limitations in the final report.
- F4: a table with rejected rows must not be plain COMPLETED. Use a distinct status carrying the reject count if the ledger allows; otherwise FAILED with the count. A rerun must not skip it.
- F7: a same-run EntityLinkCache write with a different target is a conflict, not a silent skip.
- R1: accept if build-engineer's report documents the reason. R2: accept, no TTL on EvidenceBundle. R3: accept if table names come from configuration.
- Versions.awsSdk: build-engineer owns it now; dependency-updater owns later value changes.
- docs/agent-runs/**: you assemble reports verbatim; documentation-engineer does not write there.
- After the fixes: approved to run sbt fmt once (then confirm with git diff -w that only layout changed), then sbt Test/compile once, then have test-engineer re-enable the skipped tests, then run the single full sbt check through bash .claude/hooks/verify-tests-ran.sh run, then rerun code-reviewer and save its report verbatim. Do not commit. Stop and wait for me.

## Orchestrator application of these decisions

- R1 ACCEPTED: `step3-build-engineer.md` section 9 documents the reason (the extra jars end up in the services image, and SPI discovery could pick Apache5 if an adapter forgets to set the client).
- R2 ACCEPTED.
- R3 ACCEPTED: the five table names come from `storage.table.*` config keys (`step3b-domain-engineer-config.md`).
- Cheap minors routed: F7, F8, F9, F12 (visibility), F13, F14, F11 (part only: no retry of startLoad, and only I/O or timeout causes treated as retryable) to storage-engineer; F10 to domain-engineer.
- Deferred as known limitations: F6 (needs a new config key and a design for a length bound), F11 rest (re-read after an ambiguous conditional write), N1, N2 (maximum-backoff key), N3 (verify the limits when aws-docs connects), N4 (fingerprint check, tied to the Parquet gap), and the optional AUTHORED-trace check under F3.
