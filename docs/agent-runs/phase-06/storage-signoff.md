# storage-engineer read-only review of load-manifest format scholarchain-spark-load-v1

Author: storage-engineer (returned message). Filed verbatim by the orchestrator on 2026-11-22 under the human-owned docs/agent-runs/** rule; extracted mechanically from the subagent transcript (abfa76f05eaddd956/01-handback.md), message timestamp 2026-11-22T02:37:35Z UTC. Nothing below the rule was edited.

---

1. **STATUS:** COMPLETE. This was a read-only review. I wrote no files and ran no sbt.

2. **REQUEST:** Review whether the Phase 6 load-manifest format `scholarchain-spark-load-v1` can be consumed by the Phase 7 storage loaders (Neptune, DynamoDB, S3 Vectors).

3. **FILES CHANGED:** none.

4. **COMMANDS RUN:** none. I used only the Read, Grep and Glob tools.

5. **TESTS:** NOT RUN. The review was read-only and the orchestrator said not to run sbt.

6. **PROVENANCE:** I read:
- `C:\Users\kalvi\scholarchain\modules\spark\src\main\scala\Export.scala`, the whole file.
- `dynamodb.json`, `s3vectors.json` and `_RUN.json` under `C:\Users\kalvi\scholarchain\modules\spark\target\real-run-1\run-16e6c75705b64ad7e605fc1e00b2b8ff2d4dde83a351598c5640d49fdc049802\`. I did not open `neptune.json` or `s3.json`; for those I relied on `Export.scala`, which builds them.
- Grep results for how IDs are built in `GraphAlgos.scala`, `Summaries.scala`, `CoauthorGraph.scala` and `Pipeline.scala`.

I used no AWS docs: the aws-docs MCP server failed to connect, so nothing below depends on AWS documentation.

## Answers

**Q1. Can the loaders consume it as is?** Mostly. The table-to-target mapping and the key columns are usable. The gaps:

- **Paths.** `path` and `outputRoot` are local absolute paths (`C:/...`). On a cluster I need an S3 URI. Better: give a path relative to `outputRoot`, and have the loader resolve `outputRoot` from a URI it is given or from config.
- **Column types are not stated.** Only column names are listed, and several columns are arrays: `m_work_ids`, `neighbourCommunities`, `nameVariants`, `nodes`, `edgeIds`, `evidenceIds`. I need each type (Spark/Parquet type and nullability) to map onto DynamoDB attributes and Neptune properties. Neptune edge and vertex properties do not take lists the way DynamoDB does, so the loader has to know which columns are arrays.
- **Number encoding.** `rows` and `fingerprint` come out as JSON strings (`"rows": "1995"`). That is acceptable if it is declared: a decimal string for 64-bit values.
- **Per-window vertex properties in Neptune.** `researcher_metrics`, `communities` and `components` are keyed by researcherId + window and point at the `Researcher` label. That is ambiguous: a single vertex property would be overwritten window by window. The manifest should state the intended shape, for example a separate `ResearcherWindow` vertex keyed `(researcherId, window)` with an edge to `Researcher`, or window-qualified property names. Choosing the Neptune mapping is my job in storage, but the manifest must not tell me "properties on Researcher" if that would lose data. Proposal: spark-engineer marks these entries `cardinality: perWindow`, and I pick the representation.
- **Key uniqueness.** These are as I read them from the code; the contract should state them.
  - `communityId` is `"com:" + smallest member id`. It is unique only within a window, so DynamoDB needs pk=communityId with sk=window, which the manifest already has.
  - `pathId` is the sha256 of the node sequence. The same path can appear in several windows, so pk=pathId with sk=window is also correct.
  - `componentId` is `"cc:" + min id`, also unique only within a window.
  - `summaryId` already includes the window. Good.
  - `edgeId` comes from `CoauthorEdgeId.of(a, b, window, policyVersion)`, so it is unique per window. Good.
- **Edges without IDs.** `edges_authored`, `edges_published_in` and `edges_affiliated` have no `idColumn`. For idempotent Neptune loads I will derive a deterministic ID from (label, from, to). Either core defines that ID format, or the manifest states that storage derives it.
- **Evidence IDs.** `evidenceIds` is a flat array of mixed-kind strings: researcher, edge, work, component and community IDs. RAG citation needs each ID's kind. That works only if every kind has a parseable prefix defined in core (`cc:` and `com:` are not core ID types today). Either core defines these prefixes, or the column changes to an array of `{kind, id}`.
- **Idempotency.** `runId` plus a `fingerprint` per table is enough for "skip if already loaded with the same fingerprint". The contract must also say:
  - the fingerprint is an equality check only, valid for the same Spark/Parquet versions;
  - a new runId with the same keys means upsert, never delete. Removing items from an earlier run is an escalation to the human.
- **Provenance.** The per-target manifests carry no datasetId/datasetVersion, codeVersion or parameters, and `_RUN.json` is referenced only from `s3.json`. Each manifest should include a provenance block or an explicit pointer to `_RUN.json`. Note that this run's `codeVersion` ends in `-dirty`. I intend the loaders to refuse dirty runs for `dev` loads; the human should confirm.
- **Undirected edges.** `directed: false` on COAUTHORED_WITH works because rows are already in canonical a<b order (checked by the invariant counter `edgeNotCanonicalOrder`). The contract should state that order. Neptune stores one directed edge, and queries traverse both directions.
- **DynamoDB table names.** The note "prefix + tableSuffix" is fine. The prefix will come from the core storage config.

**Q2. Promote to a core contract?** Yes, before Phase 7. Storage may depend only on core, so I cannot import `scholarchain.spark.LoadManifests`, and a format checked only by convention will drift. Minimal fields:
- `manifestFormat` and `formatVersion`
- `target`
- `runId`
- `outputRoot`, as a URI
- `provenance`: datasetId, datasetVersion, codeVersion, parameters (or a reference to `_RUN.json`)
- per table:
  - `table`
  - `path`, relative to `outputRoot`
  - `format`
  - `partitionColumns`
  - `rows`
  - `fingerprint`, with the algorithm named
  - `columns` as `[{name, type, nullable}]`
  - key roles: `idColumn`/`fromColumn`/`toColumn` for Neptune, `partitionKey`/`sortKey` for DynamoDB, `keyColumn`/`textColumn`/`metadataColumns` for S3 Vectors
  - `windowColumn`
  - `cardinality` (`global` or `perWindow`)
- ID-kind prefixes for every value that can appear in evidence.

The `spark.*` parameter keys (rounds, path caps, top-K) are not my concern. I have no objection to them living in core.

**Q3. Verdict: SIGN-OFF WITH CONDITIONS.** The conditions must be met before Phase 7 starts; they do not block the Phase 6 gate.
1. domain-engineer: add a core load-manifest contract (codec and validation) with the minimal fields above, including typed columns and the provenance block.
2. domain-engineer: define core ID kinds and prefixes for component, community, path and summary IDs, and the evidence-ID representation (prefixed strings or `{kind, id}`).
3. spark-engineer: emit manifests through that core codec. That means paths relative to a URI `outputRoot`, column types, `cardinality: perWindow` on window-keyed tables (instead of implying in-place Researcher properties), and provenance or a pointer to `_RUN.json` in every target manifest.
4. spark-engineer: document the canonical a<b edge order and the per-window key uniqueness (communityId, componentId, pathId) in the contract docs or comments.

7. **ROUTED OUT:** The core contract and ID kinds go to domain-engineer. Changes to how manifests are emitted go to spark-engineer. I make no edits in either module.

8. **BLOCKED-ON:** none.

9. **RISKS AND FOLLOW-UPS:**
- The human must decide whether loads from `-dirty` code versions are refused in `dev`.
- I will choose the Neptune representation for per-window metrics in Phase 7. It affects rag-engineer's graph queries, so the orchestrator should loop rag-engineer in when that choice is made.
- The Murmur3-sum fingerprint is weak against collisions, so idempotency also relies on runId and row count.
- The aws-docs MCP server failed to connect this session, so no Neptune or S3 Vectors limits were checked. Examples are the S3 Vectors metadata size limits, which matter for `evidenceIds` arrays, and Neptune list-property support. Both need checking in Phase 7.
