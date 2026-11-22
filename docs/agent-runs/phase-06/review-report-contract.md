# Review of the pre-Phase-7 contract changes (code-reviewer, independent, read-only)

Author: code-reviewer (returned message). Filed verbatim by the orchestrator on 2026-11-22 under the human-owned docs/agent-runs/** rule; extracted mechanically from the subagent transcript (agent-aae244bef13109ee5.jsonl). Nothing below the rule was edited.

---

1. **STATUS:** COMPLETE

2. **REQUEST:** Read-only adversarial review of the uncommitted pre-Phase-7 changes on main (HEAD 70a2612): the core load-manifest and graph-ID contract (domain-engineer), Spark emitting through it (spark-engineer), and the adversarial tests (test-engineer).

3. **VERDICT:** APPROVE-RECOMMENDED. The human decides. There are no critical or major findings. The minor findings below can be fixed as follow-ups before or early in Phase 7. Severity mapping: critical = BLOCKING, major = MAJOR.

I had no shell, and the GitHub MCP failed to connect (bad Authorization header), so I could not read the HEAD versions. I reviewed the current files on their merits and compared them against the committed design described in review-report.md.

## Requirement coverage

**Storage conditions 1-4: met.**
- **C1 (core contract).** `LoadManifest`/`LoadTable` in `modules/core/src/main/scala/LoadManifest.scala` cover everything storage asked for:
  - `manifestFormat` and `formatVersion`
  - `outputRoot` as a URI (s3, s3a or file)
  - relative table paths
  - typed `columns` (`ColumnSpec` name/type/nullable, with a closed `ColumnType` set that includes arrays)
  - `cardinality` global or perWindow, plus `windowColumn`
  - a named fingerprint algorithm with a canonical decimal value
  - a required `provenance` block and `runRecordPath` (`_RUN.json`)
  - key roles for Neptune, DynamoDB and S3 Vectors
  - an idempotency rule (`isIdempotentSkip`) and the "upsert, never delete" rule
  - `derivedEdgeId` for edges without an ID
- **C2 (ID kinds).** `modules/core/src/main/scala/GraphIds.scala` adds Component `cc:`, Community `com:`, Path `pth:` and Summary `sum:` IDs, the closed `EvidenceKind` set with pairwise-distinct prefixes, and one `EvidenceId.parse`. Evidence IDs are prefixed strings, and the choice is documented.
- **C3 (Spark emits through the codec).** `Export.scala:328-353` builds every manifest with `LoadManifest.create` and fails the run on any validation error.
  - Paths are table names relative to `outputRoot`, which is the run-directory URI from `rootUri`.
  - Column types come from the Spark schema (`columnSpecs`), and a type outside the closed set fails.
  - The 10 window-keyed tables are perWindow (`PerWindowTables`). Neptune metrics, communities and components are `vertex_properties` + perWindow, not in-place Researcher properties.
  - Every manifest has `provenance` and `runRecordPath = "_RUN.json"`.
- **C4 (documentation).** Canonical a<b order and per-window key uniqueness are documented in the core docs (`LoadManifest.scala:206-209`, `GraphIds.scala:93-97`), in `Export.scala:208-211` and in `KeyNote`, which is written into the manifests.

**Spark emits through the contract.**
- **schemaVersion:** every table gets a non-null int column `schemaVersion` (`Export.scala:95-100`), and it is checked on read-back.
- **Null checks:** key, partition and stamp columns are declared non-null and checked on the written data, and array columns are checked for null elements (`Export.scala:118-142`).
- **Fingerprint:** the row hash is taken over the manifest `columns` order (`Export.scala:125`). The sum is exact `decimal(20,0)` reduced to the low 64 bits (`Export.scala:61-65`). Tests check both the formula and the wrap (`PipelineSpec.scala:1032-1058`), and the order test would fail if the read-back order were used, because `window` moves to the end on read-back.
- **IDs equal the core functions:**
  - Component and community IDs are the core prefix + min member, using the Spark binary string min, which is the same as `IdOrder`.
  - `pathId` re-implements `digestParts` in Spark (`GraphAlgos.scala:360-367`, using `octet_length` and UTF-8 `sha2`).
  - Summary IDs follow the `sum:<kind>:<window>:<entity>` format.
  - `PipelineSpec.scala:977-1010` compares them with `ComponentId.of`, `CommunityId.of`, `PathId.of` and `SummaryId.of`, and `:1012-1030` parses every evidence ID with core.

**Ordered fixes.** All are present and tested.

| Fix | Code | Test |
|---|---|---|
| F-C | `require` for `mentionUnmapped`, `canonicalWorkMissing`, `edgeIdFailed` and `edgeEndpointNotInWindowNodes` (`CoauthorGraph.scala:93-121, 172-184`) | `PipelineSpec.scala:803-814` |
| F-D | stats, modularity and bridge tests use a hand-built partition | `GraphAlgosSpec.scala:162-222` |
| F-E | `communitiesConverged`/`communityRounds` on summaries (`Pipeline.scala:274-292`); S3 Vectors metadata and notes | `PipelineSpec.scala:691-736` |
| F-F / N2 | the P = 0 sentence is conditional on convergence (`Pipeline.scala:716-720`) | `PipelineSpec.scala:665, 722-725`, `GraphAlgosSpec.scala:210-222` |
| F-H | the comment now says "at most six rows" (`Pipeline.scala:256`) | none needed (comment only) |
| F-I | config path and SHA-256 recorded (`Main.scala:58-64`) | `PipelineSpec.scala:872-883` |
| N1 | `found_truncated` wording (`Summaries.scala:294-298`) | `GraphAlgosSpec.scala:379-398` |
| N3 | exact composite-version parse; teams-job provenance checked and recorded | `PipelineSpec.scala:765-801` |
| N4 | regression test labelled | `GraphAlgosSpec.scala:147-160` |
| N5 | revisit assertion | `GraphAlgosSpec.scala:357-367` |

I traced N5 by hand. The old code would reach X again at hop 2 and report A-B-X-T (3 hops), so the new assertion would fail on it.

**Domain-engineer fixes D1-D6, D8 and D9:** present, and their previously ignored tests are now enabled. They are in `LoadManifestContractSpec.scala:555-680`, `AdversarialLoadManifestSpec.scala:284-329, 418-426, 598-646`, `GraphIdContractSpec.scala:198-` and `AdversarialGraphIdSpec.scala:158-167`. D7 stays ignored and is documented as a known limitation (`LoadManifest.scala:66-67`).

**Wire formats:** `strictStringRW` (`Ids.scala:124-129`) keeps the old `bimap` writer, so only reading changes: JSON null is now rejected. `Option[ID]` still reads null as None. The frozen-fixture suites passed according to the orchestrator's evidence. The new export columns and the renamed manifest format (`scholarchain-load-manifest`, replacing `scholarchain-spark-load-v1`) are intended changes.

**Module boundaries:** OK. The new core files import only uPickle, `java.net.URI` and core. Spark imports only `scholarchain.core`, and no build file changed.

**Driver collects:** none added in main code. The new code only adds the scalar `.head()` aggregate in `Export.finish`. Every new `collect()` is in tests.

**match.* keys:** spark-engineer was right not to remove them. `ConfigLoader.policy` (`Config.scala:475-486`) requires `match.autoAcceptThreshold` and `match.reviewThreshold`, and `scholarchain-defaults.json` does not supply them, so removing them breaks `Main.loadPolicy` and the provisional-config test. `match.policyVersion` alone could have been removed, because the defaults supply `v1`, but that adds little. The human's instruction (decision set 2, item 4) is still unfulfilled and needs to be recorded as a deviation (see F6).

## 4. FINDINGS

**F1 (minor): JSON null for a primitive manifest field probably decodes as 0 or false instead of being rejected**
- **Where:** `LoadManifest.scala:109` (`ColumnSpec.nullable: Boolean`), `:169`/`:174` (`schemaVersion: Int`, `rows: Long`), `:217` (`formatVersion`). The null-safety claim is at `LoadManifestChecks.scala:8-11`.
- **Evidence:** I expect uPickle's simple readers to return `null` for JSON null, which unboxes to `0`/`false` in a primitive field. D3/D4/D9 fixed this for lists, enums and IDs, but no rule or test covers primitives. `AdversarialLoadManifestSpec.scala:528-573` tests missing fields, not null ones. This is UNVERIFIED (see below).
- **Failure scenario:**
  - `"rows": null` reads as 0 and passes validation, and `isIdempotentSkip` then compares 0 rows.
  - `"nullable": null` reads as false, so a nullable column passes as a valid key column and a loader would use it as a key.
  - `schemaVersion`/`formatVersion` null become 0 and are rejected, so they are safe by accident.
- **Fix:** strict readers for these fields (for example a `mapNulls` reader that throws) or a raw-JSON pre-check, plus tests that set each primitive to `ujson.Null`.
- **Owner:** domain-engineer (code and unit test); test-engineer (adversarial test).

**F2 (minor): `rootUri` can name a different file system from the one Spark wrote to, and a bad output root is found only after the whole run**
- **Where:** `Export.scala:273-275`; `Pipeline.scala:554, 629`.
- **Evidence:**
  - A location without a scheme always becomes `file:`. On a cluster whose default file system is HDFS, `--out /user/x` is written to `hdfs:///user/x/...`, but the manifest says `file:/user/x/...`. Core validation accepts that, so the error is silent.
  - An `hdfs://` root is rejected by core (`OutputSchemes`), but only at `LoadManifests.build`, after every table has been computed and written. That leaves a run directory without `_RUN.json`.
  - `rootUri` has no test. The Pipeline tests always pass a `file:` URI, so the Windows-path branch that `Main --out` normally takes is unexercised.
- **Failure scenario:** a Phase 7 loader is pointed at the wrong file system for a cluster run. Or an EMR run burns its whole compute budget and then fails.
- **Fix:**
  - Qualify the root with the Hadoop `FileSystem` (`fs.makeQualified(new Path(outRoot))`).
  - Run the core `outputRoot` check on it before `Inputs.load`, and fail fast.
  - Add tests for a Windows drive path and for a scheme-less path.
- **Owner:** spark-engineer.

**F3 (minor): `outputRoot` accepts a `.` segment, while table paths reject it**
- **Where:** `LoadManifestChecks.scala:70-73`.
- **Evidence:** `..` and empty segments are rejected, but `s3://b/./run` passes. `resolve` then gives `s3://b/./run/t`. That is a literal S3 key containing `./`, whereas Hadoop's `Path` normalizes the `.` away, so a loader and a Spark writer could address different keys. This is the same class of problem as D8.
- **Fix:** reject `.` segments too, and add the case to `AdversarialLoadManifestSpec` (outputRoot list).
- **Owner:** domain-engineer, with the test by test-engineer.

**F4 (minor): the documented key uniqueness is not checked on the data**
- **Where:** `Export.scala:118-142` checks nulls only; the contract is at `LoadManifest.scala:207-209`.
- **Evidence:** nothing verifies that `(key[, window])` is unique per table. That covers summaryId, edgeId, (researcherId, window), (communityId, window) and (pathId, window). By my reading of the joins (distinct pairs, grouped authorship), the current code produces unique keys, but a future join regression would go unnoticed.
- **Failure scenario:** DynamoDB and Neptune upserts silently collapse duplicate rows, and the fingerprint and `rows` still describe the uncollapsed table.
- **Fix:** in `finish`, compare `count` with `countDistinct` over the key columns of each manifest role, and fail on a mismatch. Add a test.
- **Owner:** spark-engineer.

**F5 (minor): known contract gaps from test-engineer are still open (ignored tests); the human did not order them, so they are not part of this verdict**
- **Where:** `AdversarialLoadManifestSpec.scala:275` (user-info or a host in `outputRoot`), `:333` (table paths may be equal or nested, or alias `_RUN.json`), `:376` (column names that differ only in case), `:590` (duplicate JSON keys); `AdversarialGraphIdSpec.scala:147` (invisible Unicode in token-checked evidence IDs).
- **Failure scenario:**
  - Credentials in a root, for example `s3://user:pw@bucket`, are accepted and written into the manifest.
  - A crafted manifest can make a loader read another table's files.
  - Spark resolves column names case-insensitively by default, so case twins are ambiguous.
- **Fix:** the human should decide whether these are Phase 7 entry items. My recommendation is to fix at least path aliasing and user-info before loaders consume external manifests.
- **Owner:** domain-engineer; decision by the human.

**F6 (minor, process): the human's order to remove the match.* keys is unfulfilled and depends on a core change**
- **Where:** `modules/spark/config/spark-values.PROVISIONAL.json:10-12`; `Config.scala:475-486`.
- **Evidence:** see "match.* keys" above. Not removing them is correct, but the deviation must be recorded and routed.
- **Fix:**
  - domain-engineer adds a graph/bridge-only policy reader, like the match-only reader at `Config.scala:578`, or stops `PolicySettings` from requiring match thresholds.
  - spark-engineer then switches `Main.loadPolicy` to it and removes the keys.
  - Until then, the orchestrator records the deviation for the human.
- **Owner:** domain-engineer, then spark-engineer; the orchestrator records it.

**F7 (nit): an S3 Vectors `textColumn` may be nullable**
- **Where:** `LoadManifestChecks.scala:209`.
- **Evidence:** only the type is checked. Spark declares `text` non-null, but the contract does not require it, so a loader must handle null text to embed.
- **Owner:** domain-engineer.

**F8 (nit): an `EvidenceRef` with a kind that does not match its ID can be built, and it changes on round-trip**
- **Where:** `GraphIds.scala:74-78`.
- **Evidence:** the public case-class constructor accepts any `(kind, id)`. Only `id` is written, so reading back silently re-derives a different kind.
- **Fix:** make the constructor private, or validate on construction.
- **Owner:** domain-engineer.

**F9 (nit): the config file is read twice**
- **Where:** `Main.scala:63, 71`.
- **Evidence:** the recorded SHA-256 and the parsed values come from two separate reads. If the file changes between them (time of check vs time of use), the recorded hash does not describe the values used.
- **Fix:** read the bytes once and pass them to both.
- **Owner:** spark-engineer.

**F10 (nit, gate wording): two gate claims no longer match the code**
- **Where:** `human-gate.md:13, 137` and `:76`.
- **Evidence:**
  - "Phase 3 core contracts are unchanged" is no longer true for the working tree, because typed-ID readers now reject JSON null. The change is additive and intended.
  - The F-E gate wording should now say that the convergence flags are columns of summaries and are S3 Vectors metadata.
- **Owner:** the orchestrator or the human (docs/agent-runs is human-owned under decision 1).

## 5. UNVERIFIED

- **`sbt check` on the final content:** the orchestrator reports a hook-recorded pass (totals 369/384/128/65/130/57, 0 failed, 6 ignored, 1 pending). I cannot run it. Verify with `bash .claude/hooks/verify-tests-ran.sh check` at the repo root.
- **F1 (primitive nulls):** I expect this from uPickle's behaviour; I have not observed it. Add this to `AdversarialLoadManifestSpec`: `obj("tables")(0)("rows") = ujson.Null; assert(readBack(obj).isLeft)`, and the same for `columns(1)("nullable")`. Then run `sbt "tests/testOnly *AdversarialLoadManifestSpec"`. Use the actual sbt project ID of `tests/`.
- **"Tests fail without the change":** confirmed by reasoning only (N5 by hand trace, fingerprint column order, F-C fixtures). To verify, revert each fix on a scratch branch and run `sbt "sparkAnalytics/testOnly scholarchain.spark.PipelineSpec scholarchain.spark.GraphAlgosSpec"`.
- **The diff against HEAD and the claim that the only wire change is null rejection:** I could not read HEAD. Verify with `git diff 70a2612 -- modules/core/src/main/scala/Ids.scala modules/spark` and `git diff --stat 70a2612`.
- **Writer identity of each changed path:** check with `git status --porcelain` and the orchestrator's session record.
- **S3 Vectors metadata size limits** for `evidenceIds` arrays, and Neptune list-property support: Phase 7, aws-docs. The aws-docs MCP failed to connect this session.
- **Six ignored and one pending test:** I identified them as the five contract-silent items plus D7, and the pre-existing `AdversarialXmlSpec` `pendingUntilFixed`. Confirm with `sbt check` output, grep "ignored|pending".

## 6. OWNERSHIP AUDIT

| Path | Writer (per orchestrator; UNVERIFIED) | Owner (docs/agents.md §2) | Match |
|---|---|---|---|
| `modules/core/src/main/scala/{GraphIds,LoadManifest,LoadManifestChecks,Ids}.scala` | domain-engineer | domain-engineer | yes |
| `modules/core/src/test/scala/{GraphIdContractSpec,LoadManifestContractSpec}.scala` | domain-engineer | domain-engineer (module unit tests) | yes |
| `modules/spark/src/main/scala/{CoauthorGraph,Export,GraphAlgos,Inputs,Main,Pipeline,Summaries}.scala` | spark-engineer | spark-engineer | yes |
| `modules/spark/src/test/scala/{GraphAlgosSpec,PipelineSpec}.scala` | spark-engineer | spark-engineer | yes |
| `tests/src/test/scala/{AdversarialLoadManifestSpec,AdversarialGraphIdSpec}.scala` | test-engineer | test-engineer | yes |
| `docs/agent-runs/phase-06/*` (untracked) | orchestrator (verbatim filing) | human-owned under decision set 1, item 1 (§3 not ratified) | per human decision; not reviewed as code |

- **sbt fmt:** the `sbt fmt` run (layout only, 4 files) touched files owned by several agents. The human pre-approved it, and it is to be recorded per decision set 2, item 1. It is not an ownership violation.
- **Drift:** §3 of `docs/agents.md` (documentation-engineer owns docs/agent-runs/**) disagrees with the human's decision. This is already logged as an open constitutional item for factory-engineer.

## 7. ROUTED OUT / BLOCKED-ON

- **domain-engineer:** F1, F3, F7, F8, the core half of F6, and the F5 items if the human orders them.
- **spark-engineer:** F2, F4, F9, and the key removal in F6 after the core change.
- **test-engineer:** adversarial tests for F1 and F3.
- **Orchestrator or human:** F10 gate wording, the F6 deviation record, and the decision on F5.
- **BLOCKED-ON:** none.

VERDICT: APPROVE
