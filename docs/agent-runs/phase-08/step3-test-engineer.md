## Phase 8 step 3 (test-engineer): ragadv suites adapted to the rag repair-3 fix batch

### 1. STATUS
COMPLETE for tests/**. `sbt check` was not run, as you instructed. If the SubagentStop marker is stale, this is BLOCKED-ON the orchestrator for the single `sbt check`.

### 2. REQUEST
Fix the 12 N1 compile errors in tests/** using only the public path. Re-enable the 11 fixed FINDING tests. Add the N1 and N4 cases. Keep F9 ignored. Make no production edits and no commit.

### 3. Compile fixes, per file (what each forged case became)

**RagAdv.scala:195 and :209 (`profileDoc`, `workDoc`)**
- Both now build only through `Templates.researcherProfile` or `Templates.workSummary` under an explicit `InputRun`, then `EmbeddableDoc.of(rendered, manifest)`.
- New helpers:
  - `profileRendered`, `profileMetrics`, `coauthorEdge`, `edgeIdOf` and `profileFrame`;
  - `workRendered`;
  - `publicPlan`, which runs render, gate and plan;
  - `tplNames` and `tplParams`.
- Evidence is now driven through the rows:
  - `cited` works go into `m_work_ids` with `m_r` set, so the text lists them.
  - `uncited` works go into the coauthor edge's `workIds`, so they are evidence but not in the text.
  - Every profile also carries and cites its frame: the researcher, the peer and the edge ID.
- The work summary's text sources are now the run's sources (N2).
- The free `text =` parameter is gone. No public replacement exists, and that is the N1 property.

**AdversarialRagEvidenceCapSpec**
All callers moved to the row-driven helpers. Assertions were adapted to include the 3-ID frame.
- **10k test:** asserts that the cited IDs (frame plus 3 tail works) come first, then the rest in IdOrder. The record holds 10003 IDs.
- **Duplicates:** repeated within a row and across rows. Expected count is 5000 + 3.
- **Max / 1 / out-of-range caps:** unchanged in substance.
- **Fewer IDs than the cap:** the frame plus w2.
- **Separator test:**
  - Each odd ID is the venue of its own work summary, the only untyped evidence slot a template takes.
  - `topic:t#doc-record`, `inst:a/b/../c` and `topic:rag:v1:...` became `venue:t#doc-record`, `venue:a/b/../c` and `venue:rag:v1:researcher:sum:x`. These are the same characters; no template takes topic or inst IDs.
  - Plan, record, metadata, retrieval and context JSON round-trips are all kept.
- **Bad-ID test:** now asserts the whole public path refuses them (`publicPlan`):
  - bad venue IDs in a work summary;
  - bad work IDs in a profile, both cited and uncited.
- **Max-length IDs:** 300 `work:dblp:` IDs of 512 chars. The default cap fits; Max gives "metadata too large".
- **Selection set-function:** shuffled and duplicated rows give identical metadata.
- **Retrieval over-Max and foreign:** unchanged.

**AdversarialRagKeySpec:262-267 (`d.copy(subjectKey = ...)` ×6)**
- Each of the six became `assertDoesNotCompile` with the same argument.
- Added a positive check that the subject key follows the rows (researcher r1, window 2018-2019).
- Added that 8 malformed metrics rows (window with spaces, empty or `2020_2021`; researcherId that is a summary ID, a community ID, has a trailing space, or is empty) are refused on the public path.

**AdversarialRagPermissionSpec:250, :252 (`doc.copy(permission = dblpOnly)`, `doc.copy(textSources = Nil)`)**
- Both became `assertDoesNotCompile`.
- Added a positive check: the gate's own basis covers all 4 run sources, and the plan provenance records `permission.sources`.

**AdversarialRagPermissionSpec:288, :304-305 (`RenderedDoc(...)`, `rendered.copy(...)`)**
- Now `workRendered(run = inputRun.copy(sourceIds = List("dblp","orcid")))`, with textSources dblp and orcid. noOrcid is Left; the committed manifest is Right.
- "unlisted": a run reading `dblp,unlisted` renders, and the gate refuses it.
- "empty": a run with no sources cannot render, so the template refuses it.
- Added `assertDoesNotCompile` for `rendered.copy(textSources = ...)`.

**AdversarialRagContextSpec:166 (`d.copy(fields = ...)`)**
- Became `assertDoesNotCompile` for `d.copy(fields = Nil)` and for the mark-all-derived copy.
- Added: `GraphFact.fromDoc(d)` attributes are exactly the template's non-derived fields.

**Cases dropped:**
- EvidenceCap `profileDoc(evidence = Nil)` planned and refused. Every template output carries its subject ID as evidence, so an empty evidence list is not constructible outside rag. The planner check stays covered in rag (VectorDocsSpec).
- No other assertion was removed.

### 4. Re-enabled tests (`test(` line, new name, result)
| file:line | Name | Result |
|---|---|---|
| AdversarialRagChunkingSpec.scala:151 | "fixed (TE-9): unspecified, safe outcome asserted: text of only no-break spaces or zero-width/format characters is refused as blank" | PASS |
| AdversarialRagChunkingSpec.scala:274 | "fixed (TE-1): a Chunk cannot be fabricated outside rag through a Mirror (type-check)" (added `Mirror.Of[Chunk]` and `Chunk.fromProduct` negatives) | PASS |
| AdversarialRagContextSpec.scala:260 | "fixed (TE-8): unspecified, safe outcome asserted: a fact with an empty or malformed window label is refused, so order stays total" | PASS |
| AdversarialRagKeySpec.scala:217 | "fixed (TE-2): an abstract-chunk key that is not the ChunkId of its work, text and provenance is rejected (F7 for chunks)" | PASS |
| AdversarialRagPermissionSpec.scala:141 | "fixed (TE-3): unspecified, safe outcome asserted: a field that keeps the quote but adds a revocation is not Permitted" | PASS |
| AdversarialRagPermissionSpec.scala:318 | "fixed (TE-1): a PermissionBasis cannot be fabricated outside rag through a Mirror (type-check)" | PASS |
| AdversarialRagRetrievalSpec.scala:125 | "fixed (TE-6): unspecified, safe outcome asserted: metadata outside the 10-key rag schema is rejected and recorded" | PASS |
| AdversarialRagRetrievalSpec.scala:207 | "fixed (TE-7): unspecified, safe outcome asserted: a record with duplicate evidence IDs (inflated evidenceTotal) is rejected" | PASS |
| AdversarialRagRetrievalSpec.scala:288 | "fixed (TE-4): unspecified, safe outcome asserted: a duplicate hit (same key twice) yields one description and a recorded rejection" | PASS |
| AdversarialRagRetrievalSpec.scala:328 | "fixed (TE-5): unspecified, safe outcome asserted: a hit with a NaN, infinite or negative distance is rejected and recorded" | PASS |
| AdversarialRagRetrievalSpec.scala:339 | "fixed (TE-5): a context built from accepted hits keeps distance a finite number or null (NaN is rendered as the string \"NaN\")" | PASS |

The FINDING comments above these tests now read "Was FINDING TE-n (step 2) ... Fixed in repair 3".

**Adapted pre-existing test (behaviour change by design, not a FINDING):**
- `AdversarialRagRetrievalSpec.scala:249`, "a store that ignores the filter cannot widen the result ...", failed in run 2. Observed: `List() did not equal List("rag:v1:researcher:sum:researcher:2020-2021:rid:sc:552a8e38...")` at line 266. Expected (step-2 assertion): the honest r2 hit is returned.
- **Cause:** the forged other-embedding-model hit shares base's key. Under rag's documented TE-4 policy (`Retrieval.dedupe`, Retrieval.scala:213-231: "if the copies disagree, all of them are rejected"), both copies are rejected.
- **Fix:** the test was split.
  1. The off-filter hits (window, entity, kind) leave exactly base, with 3 recorded rejections and rank 1. This is the original assertion.
  2. The other-model hit alone is rejected and recorded.
  3. The other-model hit mixed with the honest one: nothing from other@v9 surfaces, both copies are recorded, and there are no descriptions. This is the new documented outcome.

### 5. Still-ignored tests
- `AdversarialRagChunkingSpec.scala:245`, "FINDING rag-engineer: chunk IDs are unique across policies that share a version name but differ in parameters (F9, deferred)". Deferred by human decision.
- `AdversarialRagDocSealSpec.scala:214`, "FINDING rag-engineer: a planned vector cannot be re-texted outside rag (PlannedVector copy or apply, type-check)". New FINDING, see section 8.

### 6. New N1 and N4 cases
**New suite `AdversarialRagDocSealSpec.scala`:**
- `typeCheckErrors` checks that each snippet is refused for the access reason (the message contains "cannot be accessed", "No given instance" or "is not a member"), not because of a typo or wrong arity.
- **Positive control:** both types are final, and `EmbeddableDoc.of(rendered, manifest)` and the `workRendered` pipeline compile.
- **EmbeddableDoc:**
  - `copy(text)` and `copy(textSources, permission)`;
  - `new` with 11 well-typed args, and apply-style construction;
  - `Mirror.ProductOf` and `Mirror.Of`;
  - companion `fromProduct`;
  - `doc.gateDigest` and `EmbeddableDoc.digest`;
  - an anonymous subclass.
  - All are refused.
- **RenderedDoc:**
  - `copy(text)` and `copy(textSources)`;
  - `new` and apply-style construction with 12 args;
  - `Mirror.ProductOf` and `Mirror.Of`;
  - companion `fromProduct`.
  - All are refused.
- **"N1: a legitimately built work summary is planned with exactly its rendered text; no public means re-texts it":**
  - the planned text and `textSha256` equal the rendered text byte for byte, and so does the record's `textSha256`;
  - the public path is deterministic (equal document and equal PlannedVector);
  - `copy(text)` does not compile on either type;
  - the only other public producer, `EmbeddableDoc.of(Chunk)` over the same text, gives an abstract-chunk document under its own key, and the planner refuses it ("does not cover abstract");
  - no real source is Permitted for Abstract.

**N4 (`classOf[...]` outside string literals in every type-check suite):**
- ChunkingSpec: `Chunk`, plus `Modifier.isFinal`.
- PermissionSpec: `PermissionBasis`, `GrantRule`, `DenyRule` and `LicenseClause` (`isFinal`), plus `EmbeddableDoc` and `RenderedDoc`.
- ContextSpec: `RenderedDoc` (`isFinal`).
- KeySpec: `EmbeddableDoc` (`isFinal`).
- DocSealSpec: `EmbeddableDoc`, `RenderedDoc` and `PlannedVector`.

### 7. Results
- **Command:** `sbt -batch -no-colors "tests/Test/scalafmt" "tests/Test/scalafmtCheck" "tests/testOnly scholarchain.adversarial.ragadv.*"`
- **Exit code:** 0
- **Summary:** Suites 7, succeeded 84, failed 0, ignored 2. scalafmt reformatted 1 source, then scalafmtCheck passed.
- **Log:** `C:\Users\kalvi\AppData\Local\Temp\claude\34076d5e59219357\148064fc-3f11-4488-844d-028e8c55d5b2\scratchpad\t3-final.log`

### 8. New FINDING (evidence and owner)
**FINDING rag-engineer (new): the planner's output, PlannedVector, is not sealed.**
- **Where:** `modules/rag/src/main/scala/VectorDocs.scala:430` (`final case class PlannedVector`) and `:360` (`final case class DocRecord`, with public `DocRecord.render`).
- **Evidence:** run 2 (`scratchpad\t3-run2.log`), test `AdversarialRagDocSealSpec.scala:220`. Observed: "Expected a compiler error, but got none for code: p.copy(text = abstractText, textSha256 = Hashing.sha256Hex(abstractText))". Expected: it does not compile outside rag.
- **Scenario:** code outside rag takes a legitimately planned work summary and re-texts it, for example with an abstract. It recomputes `textSha256` and the record with public `Hashing` and `DocRecord.render`. The result keeps the original `permission.*` provenance strings.
- **Severity:** depends on the storage write path for PlannedVector, which storage-engineer has not written yet. If that path accepts any PlannedVector, the N1 gate is bypassed one step later. My `forge` helper already shows that retrieval accepts any self-consistent store state, by design.
- **Owners:**
  - rag-engineer: seal PlannedVector, or document a trusted-caller assumption.
  - storage-engineer: the write path must accept only planner output.
  - human: the threat model.
- **Status:** the test is kept ignored with the "FINDING rag-engineer:" prefix.

### 9. Files changed
All inside `C:\Users\kalvi\scholarchain\tests\src\test\scala\ragadv\`, which is untracked. Pre-edit copies are in the scratchpad folder `t3-orig\`.
- **Modified:**
  - `RagAdv.scala`
  - `AdversarialRagEvidenceCapSpec.scala` (rewritten)
  - `AdversarialRagKeySpec.scala`
  - `AdversarialRagPermissionSpec.scala`
  - `AdversarialRagContextSpec.scala`
  - `AdversarialRagChunkingSpec.scala`
  - `AdversarialRagRetrievalSpec.scala`
- **Created:** `AdversarialRagDocSealSpec.scala`
- **Not touched:** no production, build, dataset or docs file.

### 10. Commands run (exit status)
- `cat r3-tests-compile.log | grep "[error]" | head; ls ragadv/`: 0
- `wc -l *.scala; git status --short tests; tasklist | grep -i -E "java|sbt"`: 1 (grep found no process)
- `mkdir -p scratchpad/t3-orig && cp ragadv/*.scala scratchpad/t3-orig/ && ls`: 0
- `grep` outlines of rag `Chunking.scala`, core `GraphIds.scala` (EvidenceId), `Ids.scala` (WorkId) and `Validation.scala` (token): 0
- `python3 --version` (not installed): command 0
- A heredoc to write a scratch snippet was BLOCKED by `guard-dangerous.sh` (a false positive "secret read"). Nothing ran; I used Edit instead.
- `grep` core TimeWindow, canonicalPair and CoauthorEdgeId, and rag GraphFact: 0
- `grep` review-report-2.md N1/N4 and decisions-2026-11-22.md fix batch: 0
- `sed` (temporarily enable the new FINDING test) `; tasklist | grep`: 1 (no process)
- `sbt -batch -no-colors "tests/Test/scalafmt" "tests/Test/scalafmtCheck" "tests/testOnly scholarchain.adversarial.ragadv.*"` (run 1): 1. Compile error: `RagAdv.scala:260` `ResearcherId = null` (opaque type). I fixed it with `Option`.
- `grep -n peer RagAdv.scala`: 0
- `sed` (Option peer) `&& sbt ...` (run 2, same command): 1. 83 passed, 2 failed (the filter test, and the new FINDING as intended), 1 ignored. I did not re-run tasklist before run 2; run 1's sbt had exited.
- `grep -A8 "FAILED"` on t3-run2.log, `grep dedupe` on Retrieval.scala, `grep` line lookup: 0
- `sed` (re-ignore the FINDING; comment tense) `&& tasklist | grep` (no output) `; sbt ...` (final, same command): **0**, 84 passed, 0 failed, 2 ignored. Output is in `t3-final.log`.
- `grep` of the test names, `classOf`, `git status --short`: 0

### 11. Provenance
- **Fixtures:** RagAdv, with dummy config, `.invalid` hosts, account 123456789012, and the FAKE ConstEmbedder `FAKE-const-v1`.
- **Manifest:** the committed `datasets/dataset-manifest.yaml`, read only.
- **Seeds:** 64L (selection) and 20261122L / 1122L (unchanged).
- **No calls:** no AWS, no Bedrock, no network.

### 12. Routed out and risks
- **rag-engineer, storage-engineer, human:** the PlannedVector finding in section 8.
- **Risk, TE-4 fail-closed suppression:** a store-side forger that can return a conflicting copy of a key causes rag to reject the honest document as well. This is an availability effect, not an integrity effect; it is documented behaviour and S3 Vectors keys are unique per index. The human or rag-engineer should confirm it is acceptable.
- **Risk, trusted rows:** Templates copy row strings such as a work title verbatim. A caller that supplies non-Spark rows (for example a title holding abstract text) gets that text embedded under a bibliographic basis. This parallels A-1. It is not tested as a defect because there is no stated contract; the human or rag-engineer decides whether to record it as an assumption.
- **Coverage moved to rag:** EvidenceCap's raw-evidence planner checks (empty evidence, bad IDs at the planner) are no longer reachable from tests/**. They stay covered in rag's VectorDocsSpec and GateTypesSpec.
