# Phase 7 prompt (verbatim)

The human's Phase 7 prompt, as pasted by the human into the orchestrator session on 2026-11-22 to be filed here (gate condition 5). Filed by the orchestrator on 2026-11-22. Nothing below the rule was edited.

---

This is Phase 7: the ScholarChain storage layer, including the pre-Phase-7 fixes. Route everything through the owning agent, one subagent at a time, each in a fresh context. Subagents do not call each other. Do not commit, push, merge, or switch branches. You (the orchestrator) save agent final reports verbatim under docs/agent-runs/phase-07/ using cmp to verify each copy; documentation-engineer must not write under docs/agent-runs/**. Report only commands you actually ran and observed. Never run two sbt processes at once, and never call any live AWS service in this session.

Inputs (locate in the repository; report exact paths and versions; do not guess):
- Phase 3 contracts and the Phase 6 load-manifest contract and graph ID functions in modules/core (LoadManifest, GraphIds).
- Phase 6 Spark export tables and manifests (manifestFormat scholarchain-spark-load-v1 or its current successor).
- docs/agent-runs/phase-06/human-gate.md including the 2026-11-22 amendment, and the review-report-contract.md follow-ups F1 to F5.

Step 1: domain-engineer (modules/core only)
- Confirm F1 with a failing test first: a JSON null in a number or boolean field (rows, nullable) must be rejected, not read as 0 or false. Then fix it.
- Fix F3: outputRoot must reject a "." segment.
- Fix the F5 items below, each with tests: credentials or a host inside outputRoot; table paths that overlap or alias _RUN.json.
- Do NOT fix these; record them as known limitations in your report: column names differing only in case, duplicate JSON keys, invisible Unicode in IDs, D7.
- Do not change the wire format of existing contracts.

Step 2: storage-engineer, read-only design note first (no code)
- Produce a short dependency-requirements note: which libraries or SDK modules you need for S3, DynamoDB, Neptune openCypher access, and S3 Vectors, with justification and the narrowest scope (Compile, Provided, Test). Do not edit anything.

Step 3: build-engineer
- Pin the approved dependencies in the single version ledger only, with a rationale for each version, Scala 3 compatibility noted, and no floating versions. If a Scala 3 compatibility concern exists, report it rather than guessing.

Step 4: storage-engineer (modules/storage/** and its own tests only)
Implement ports, adapters, loaders, and contract tests:
1. Ordinary S3: raw, curated, graph, semantic-context, reports, logs prefixes; versioned keys and run manifests; content hashes and source references.
2. Neptune: bulk-loader manifests for Researcher, Work, Venue, Institution, Topic and selected context nodes; relationships AUTHORED, COAUTHORED_WITH, PUBLISHED_IN, AFFILIATED_WITH, HAS_TOPIC, RESOLVES_TO, DERIVED_FROM, SUPPORTED_BY as the implemented graph model requires; coauthor-edge properties jointPublicationCount, firstCollaborationYear, lastCollaborationYear, the selected time window, and an evidence pointer; idempotent IDs that use the Phase 6 GraphIds functions; parameterized openCypher only; read-only runtime access path.
3. DynamoDB: RunLedger, EntityLinkCache, QuerySession, EvidenceBundle, ArtifactRegistry (ResearcherMetricCache only if justified); explicit partition and sort keys; conditional writes for idempotency; TTL only for disposable data.
4. S3 Vectors: vector-bucket and index abstractions; five indexes researcher-profile-v1, collaboration-community-v1, paper-abstract-v1, collaboration-path-v1, topic-institution-summary-v1; stable vector keys; compact filterable metadata; long text only in ordinary S3 with references in metadata; batch writes, bounded retries, rejected-vector records.
5. Optional OpenSearch: do not implement.
Load precondition: every loader must refuse a run whose recorded code version is dirty (built from uncommitted code), except in explicit local-fake test mode.
Load checks: the loaders must reject manifests or tables that fail the core load-manifest validation; Neptune node and edge IDs must equal the Spark output IDs; every COAUTHORED_WITH edge must trace to supporting work evidence.
Required tests: serialization, idempotent reload, missing and malformed metadata, duplicate vector keys, Neptune endpoint and evidence validation, DynamoDB conditional-write behavior, long text not in vector metadata, dirty-run refusal, local fakes throughout. Any bounded AWS integration test goes behind an explicit profile and must NOT be run here.
Configuration comes from the Phase 3 loader; no hardcoded buckets, endpoints, account IDs, thresholds, or model IDs. Edit nothing outside modules/storage/**; if you need a change elsewhere, report BLOCKED-ON with the owner and evidence.
Report service limits only from current documentation you actually retrieved; mark anything else UNVERIFIED.

Step 5: verification
- Confirm no sbt or java process is running. Run sbt Test/compile once. Route any compile error to its owner, one owner at a time.
- Use test-engineer to add adversarial tests (no production edits), then run sbt check exactly once through bash .claude/hooks/verify-tests-ran.sh run.
- Use code-reviewer (read-only) on the full Phase 7 diff. Ask it to check specifically that Neptune graph IDs match Spark output IDs, that COAUTHORED_WITH edges trace to evidence, and that the dirty-run refusal is enforced. Save the report verbatim as review-report.md.
- If the verdict is REQUEST_CHANGES with a critical or major finding, stop and list findings by owner.

Record, do not implement: F2 (output paths without a scheme become file: even on HDFS) must be fixed before any EMR run; the F-B clean rerun is required before any real load; the match.* config keys remain as a known limitation.

Final report: for each step, the status, files by owner, commands run with real results, schemas, keys, vector metadata fields, batch sizes, retry policy, idempotency strategy, service limits (marked verified or UNVERIFIED), and MANUAL ACTION REQUIRED listing everything that needs live AWS and was not run. Stop and wait for me. Do not commit.
