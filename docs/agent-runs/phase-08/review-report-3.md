## 1. Summary

**STATUS:** COMPLETE.

**REQUEST:** Final read-only review of the Phase 8 working tree after the fix batch (HEAD 3a68f72, uncommitted). Scope: `modules/rag/src/{main,test}/scala/*.scala`, the `build.sbt` `tests.dependsOn(..., rag)` line, and `tests/src/test/scala/ragadv/*.scala`. I read them against `review-report-2.md`, `decisions-2026-11-22.md` (fix batch, A-1), `repair3-rag-engineer.md`, `step3-test-engineer.md`, `deviations.md`, the `logs/rag-r3-mut-*.log` files, `logs/test-t3-run2.log`, `logs/check-3.log` and `datasets/dataset-manifest.yaml`.

**VERDICT:** APPROVE (my agent file calls this APPROVE-RECOMMENDED). It is a recommendation only; the human decides.

**Why approve:**
- Every item from review-report-2 that was routed to rag-engineer is fixed. N3 is deferred, and the reason holds.
- Each fix has a test, and a filed single-fix mutant log shows that test failing. Unlike last round, every log now includes the mutant's diff against the fixed tree and ends with `== RESTORED`.
- The two MAJOR items are closed. TE-1: no Mirror exists for any gate type. N1: `RenderedDoc` and `EmbeddableDoc` have no public `new`, `apply`, `copy` or Mirror, and a gate digest refuses re-texting even inside rag.
- `check-3.log` shows exit 0 (`:1692`): rag 78 passed (`:1682`), tests 275 passed, 7 ignored, 1 pending (`:1687`).
- I found no CRITICAL or MAJOR finding. The test-engineer PlannedVector finding is confirmed, at MINOR (reasons in section 3).

**Remaining items (none blocks approval):**
- Three MINOR findings, which need a human decision or a documented assumption.
- Four NITs.

**Reporting drift (same as last round):** my agent file prescribes BLOCKING/MAJOR/MINOR/NIT severities and APPROVE-RECOMMENDED/CHANGES-REQUIRED verdicts. This brief asks for CRITICAL/MAJOR/MINOR/NIT and APPROVE/REQUEST_CHANGES. I used the brief's vocabulary.

## 2. Fix verification

All paths are under `modules/rag/src/`. Mutant logs are under `docs/agent-runs/phase-08/logs/`.

| ID | Status | Fix (file:line) | Test that fails without it (mutant log line) |
|---|---|---|---|
| TE-1 | FIXED | `main/scala/Permission.scala:53-138`: `LicenseClause`, `GrantRule`, `DenyRule` and `PermissionBasis` are plain `final class`es with `private[rag]` constructors. `main/scala/Chunking.scala:80-93`: `Chunk` is a `final class` with a `private` constructor. | `test/scala/GateTypesSpec.scala:41-50`, `test/scala/OutsideRagSpec.scala:48-67`. `rag-r3-mut-TE1a.log:96-97,102-103` (`PermissionBasis` back to a case class); `rag-r3-mut-TE1b.log:90-91,96-97` (`Chunk`). |
| N1 | FIXED | `main/scala/Render.scala:94-155`: `RenderedDoc` is a `private[rag]` plain class with a `private[rag] copy`. `main/scala/VectorDocs.scala:204-306`: same for `EmbeddableDoc`, plus `gateDigest`. The planner check is at `VectorDocs.scala:458-460`. | `OutsideRagSpec.scala:69-102`, `GateTypesSpec.scala:62-78`. `rag-r3-mut-N1seal.log:97-98`; `rag-r3-mut-N1digest.log:88-89`. Under that mutant the swapped text planned as `Right(PlannedVector(...))`. |
| TE-2 | FIXED | Shared `RagKeys.chunkKeyErrors` at `VectorDocs.scala:131-149`, used by the planner (`:464-466`) and by `Retrieval.scala:180-186`. | `test/scala/RetrievalSpec.scala:280-311`. It covers relabelled, rewritten-provenance, bogus-key and other-text cases. `rag-r3-mut-TE2.log:59-60`. |
| TE-3 | FIXED as decided (limits in section 3) | `Permission.scala:197-239` (versioned phrase list, fold, `revocationsIn`) and `:350-364` (grant becomes Unknown). Deny is checked first and is never weakened (`:344-348`). | `test/scala/PermissionSpec.scala:132-193`. Positive control on the real manifest: `:113-130`. `rag-r3-mut-TE3.log:83-84` (diff `:4-7`: only the guard is disabled). |
| TE-4 | FIXED (see NIT R3-4) | `Retrieval.scala:213-231`, called at `:276` before acceptance and numbering. | `test/scala/RetrievalSmokeSpec.scala:252`. `rag-r3-mut-TE4.log:48-49`. |
| TE-5 | FIXED | `Retrieval.scala:107-110`; `SemanticContext.scala:115-117` (`toJson` writes null) and `:204-206` (`build` refuses). | `RetrievalSpec.scala:313-320`, `test/scala/SemanticContextSpec.scala:147`. `rag-r3-mut-TE5.log:49,67,87,108`. The mutant reverts all three checks together; the diff at `:3-16` shows only those lines. I accept that as one fix. |
| TE-6 | FIXED | `Retrieval.scala:104-106` | `RetrievalSpec.scala:322-331`. `rag-r3-mut-TE6.log:61-62`. |
| TE-7 | FIXED | `Retrieval.scala:172-175` | `RetrievalSpec.scala:333-342`. `rag-r3-mut-TE7.log:62,83`. |
| TE-8 | FIXED | `SemanticContext.scala:171-174,199,203` | `SemanticContextSpec.scala:133`. `rag-r3-mut-TE8.log:39-40`. |
| TE-9 | FIXED | `Chunking.scala:188-194`, used at `Chunking.scala:127` and `VectorDocs.scala:478`. Normalization is unchanged. | `test/scala/ChunkingSpec.scala:173`. `rag-r3-mut-TE9.log:32,38`. |
| N2 | FIXED | `Render.scala:684-687,766`: the work summary's `textSources` are now `input.sourceIds`. | `test/scala/VectorDocsSpec.scala:258`, `test/scala/RenderSpec.scala:72-73`. `rag-r3-mut-N2.log:65-66,106-107`. |
| N4 | FIXED (no behaviour change, so no mutant) | `classOf[...]` outside string literals: `OutsideRagSpec.scala:18-29`, `GateTypesSpec.scala:20-24`, and every ragadv type-check suite (`AdversarialRagDocSealSpec.scala:22`, `AdversarialRagPermissionSpec.scala:223-224,257,311`). | n/a. Every mutant ran `rag/clean` first. |
| N3 | DEFERRED; the reason is valid | rag has no source for its own git commit. That needs a build-info value (build-engineer) or a core config key (domain-engineer). Routed. | n/a |

**Not routed to rag-engineer:** N5 (stale `build.sbt:107-110` comment, build-engineer) is still present, as expected. N6 is addressed by the `deviations.md` status update (`:55-61`).

## 3. Gate and sealing assessment

**Mirror paths are closed for every gate type.** `PermissionBasis`, `Chunk`, `LicenseClause`, `GrantRule`, `DenyRule`, `RenderedDoc` and `EmbeddableDoc` are all non-case `final` classes, so the compiler synthesizes no `Mirror.ProductOf` or `fromProduct`.
- Outside rag, `new`, apply, `copy`, Mirror, companion `fromProduct`, `gateDigest`, `digest` and anonymous subclasses are all refused.
- `AdversarialRagDocSealSpec.scala:47-158` checks the compiler message (access, no given instance, not a member), so a snippet cannot pass because of a typo.
- No file outside `modules/rag` declares `package scholarchain.rag`, so `private[rag]` cannot be reached from another module today (I checked with Grep).

**Paths that remain public:**

1. **`PlannedVector` and `DocRecord` (test-engineer finding): CONFIRMED, severity MINOR (R3-1).**
   - Where: `VectorDocs.scala:430-440` and `:360` are public case classes. `test-t3-run2.log:106-107` shows that `p.copy(text = abstractText, textSha256 = ...)` compiles outside rag.
   - Why MINOR and not MAJOR:
     - (a) No write path consumes `PlannedVector` yet.
     - (b) storage's `VectorStore.putVectors` (`modules/storage/src/main/scala/Vectors.scala:53-58`) is a public port that takes arbitrary `VectorRecord`s. Any caller that can forge a `PlannedVector` can already write any vector directly. Sealing `PlannedVector` alone would not create a guarantee at the store boundary.
     - (c) The forged vector would still pass retrieval's consistency checks (by design), but its permission provenance strings would be false.
   - The real control is a design decision. The write path takes only planner output, and only that path writes the `rag:v1:` namespace (a trusted-writer assumption).
   - Sealing `PlannedVector` is still cheap and consistent with N1, and I recommend it.

2. **Trusted input rows (R3-2, MINOR).** Callers declare these, and no sealing can fix it:
   - the `Templates` inputs (`WorkNode.title`, `VenueNode.name`, `ResearcherNode.displayName` and the other rows, `Render.scala:199-296`);
   - `InputRun.sourceIds` (`Render.scala:53`), which now drives permission for every template;
   - `SourceText.sourceId` and `textType` (`Chunking.scala:10-18`).

   For example, abstract text placed in a `title` is rendered and permitted under a bibliographic basis. This is the same trust class as A-1. Test-engineer raised it under Risks in `step3-test-engineer.md` §12.

3. **`SourceText` plus public `TextPermission.Permitted`.** A legitimately obtained bibliographic basis can chunk any text declared as bibliographic (`AdversarialRagDocSealSpec.scala:177-189` shows this). The planner refuses the result because it requires an Abstract basis for an abstract chunk (`VectorDocs.scala:219-220,453-457`). No real source yields an Abstract basis (`AdversarialRagDocSealSpec.scala:197-204`). No new finding; this belongs under R3-2 and A-1.

**TE-3 against the human's rule.**
- **Implements the rule:** a grant clause does not count when its field contains a listed revocation or prohibition phrase, and the result is fail closed (Unknown).
- **Today's decisions are unchanged:**
  - The fields quoted today are dblp `license_url`/`license_redistribution` (manifest:26,30), openalex `license_name`/`license_redistribution` (:86,91), crossref `license_redistribution` (:380) and orcid `license_name`/`license_redistribution` (:601,606). I checked them by hand: none contains a listed phrase. "without asking permission" is not "without permission"; "does not impose/cover", "do not modify", "was not read" and "do not select" are not listed.
  - The positive control test is `PermissionSpec.scala:113-130`.
- **No terms invented:** the list can only remove grants, and the deny path is untouched.
- **Limitations** (only the first two are recorded by rag-engineer):
  - (a) Wording outside the list is missed: "can not", "isn't permitted", "not to be reused", or a licence change with no negation ("now CC BY-NC").
  - (b) Homoglyphs are missed.
  - (c) NOT recorded: Cf characters (U+200B, U+00AD) inside a phrase are missed, because `folded` (`Permission.scala:234-235`) collapses only `\s` and `\p{Z}`.
  - (d) A revocation in a license field that no rule quotes leaves the grant intact. A test pins this as Permitted (`PermissionSpec.scala:177-183`). See R3-3.

  Under A-1 the manifest is committed, reviewed text, so (a) to (c) matter only against accidental wording, not an adversary.

## 4. Test adaptation audit (test-engineer, `tests/**`)

**No unjustified weakening found.**
- **Compile fixes:** every forged construction became `assertDoesNotCompile`, or a construction through the public path (`Templates` with `EmbeddableDoc.of`).
  - The planner re-checks that are no longer reachable from `tests/**` stay covered in rag: `VectorDocsSpec.scala:237` (empty evidence) and `GateTypesSpec.scala:62-78`.
- **The one dropped case (EvidenceCap, empty evidence) is justified:** it cannot be constructed through the public path, and `VectorDocsSpec.scala:237` covers it.
- **Changed expectation:** `AdversarialRagRetrievalSpec.scala:249-283` (the filter-widening test).
  - Step 2 asserted that the honest hit survives next to a conflicting other-model copy of the same key. It now asserts that nothing surfaces and that both copies are recorded.
  - That follows rag's documented TE-4 policy (`Retrieval.scala:213-217`) and is fail closed. The original no-widening assertion is kept at `:260-270`.
  - It is an availability regression; see NIT R3-4.
- **Separator test:** the `topic:`/`inst:` IDs became `venue:` IDs with the same special characters. That is justified: no template accepts topic or inst IDs.
- **Re-enabled tests exercise the fixes:**
  - All 11 run against the fixed code and pass (`check-3.log`).
  - TE-2, TE-3, TE-4, TE-6, TE-7 and TE-9 assert concrete refusals. TE-1 uses type-check negatives, with `basis()` as a positive control.
  - TE-8 and TE-9 assert explicit refusals (per the brief; I did not reread their bodies).
  - Two now pass partly vacuously; see NIT R3-7.
- **Still ignored, correctly:** F9 (deferred) and the new PlannedVector finding (`AdversarialRagDocSealSpec.scala:214`).
- **New suite:** `AdversarialRagDocSealSpec` is well built. It checks the compiler message, has positive controls, and shows byte-identical planned text (`:160-205`).

## 5. New FINDINGS

**R3-1. MINOR: `PlannedVector` and `DocRecord` are unsealed.**
- **Where:** `modules/rag/src/main/scala/VectorDocs.scala:430-440` and `:360`.
- **Evidence:** `test-t3-run2.log:106-107`. A copy that re-texts the vector compiles outside rag.
- **Failure scenario:** a future write path that accepts any `PlannedVector` embeds an abstract under a work summary's key, carrying the original `permission.*` provenance. Severity reasoning is in section 3.
- **Fix:**
  - rag-engineer: make both `final class`es with `private[rag]` constructors, with no public `copy` or Mirror. Then re-enable `AdversarialRagDocSealSpec.scala:214`.
  - storage-engineer: the future write path takes only `PlannedVector`.
  - Human: record a trusted-writer assumption, either as A-2 or as part of R3-2. Only the planner-to-storage write path writes `rag:v1:` keys, and `putVectors` is not called directly for them.
- **Owners:** rag-engineer (sealing), storage-engineer (write path), human (threat model).

**R3-2. MINOR: the input rows and the input run are trusted, but no assumption records it.**
- **Where:** `Render.scala:53` (`InputRun.sourceIds`), `:199-296` (row case classes); `Chunking.scala:10-18` (`SourceText`).
- **Evidence:** templates copy row strings verbatim, for example the title at `Render.scala:725`. Permission is decided over the caller-declared `input.sourceIds` (`:766`).
- **Failure scenario:** a caller that does not use Spark rows puts abstract text in `WorkNode.title`, or under-declares `sourceIds`. The text is embedded under a bibliographic basis. The N1 sealing cannot prevent this.
- **Fix:**
  - Human: record an assumption parallel to A-1. Rows and `InputRun` come only from Spark export files that carry their provenance, loaded through storage loaders.
  - rag-engineer: state it in the `Templates` and `SourceText` doc comments.
  - Optional: bound the length of a title or name.
- **Owners:** human, then rag-engineer.

**R3-3. MINOR: revocation detection is scoped to the quoted field only, and the permissive outside-field behaviour is pinned by a test.**
- **Where:** `Permission.scala:350-354`; `PermissionSpec.scala:177-183` asserts Permitted for "Reuse is NOT permitted." placed in `license_attribution`.
- **Evidence:** this literally follows "its field". However, an explicit revocation in another `license_*` field of the same source leaves the grant in place. For example, crossref's `license_name` (manifest:375) restates the grant but is not quoted.
- **Failure scenario:** the dataset owner records a withdrawal in `license_name` or `license_attribution`, and bibliographic text is still embedded.
- **Fix:**
  - Human: confirm the scope. If it is widened to all `TextPolicy.LicenseFields` of the source, then by my manual check no unquoted field of today's manifest contains a listed phrase (UNVERIFIED by test).
  - rag-engineer: also strip Cf characters in `folded`, and record limitation (c) from section 3.
- **Owners:** human (scope), then rag-engineer.

**R3-4. NIT: dedupe runs before acceptance, so a copy that fails acceptance anyway suppresses the honest hit.**
- **Where:** `Retrieval.scala:218-231,276`; pinned by `AdversarialRagRetrievalSpec.scala:274-282`.
- **Failure scenario:** a misbehaving store returns an other-model copy of a valid key, and the valid document disappears. This affects availability only; S3 Vectors keys are unique per index.
- **Fix (optional):** accept first, then dedupe the accepted descriptions by key before numbering. TE-4 is still satisfied. Alternatively, record this as accepted behaviour.
- **Owner:** rag-engineer, or the human to accept.

**R3-5. NIT: any negative distance is rejected, including a float-rounding −1e-9.**
- **Where:** `Retrieval.scala:108`; pinned at `RetrievalSpec.scala:314`.
- **Failure scenario:** if the store ever returns a tiny negative cosine distance, a valid hit is rejected. Availability only. Whether S3 Vectors can do this is UNVERIFIED.
- **Fix:** record it as a limitation, or allow a small epsilon once the AWS behaviour is known.
- **Owner:** rag-engineer.

**R3-6. NIT: stale "policy v1" text.**
- **Where:** `Permission.scala:323` ("Decides with policy v1."); the test name at `PermissionSpec.scala:26`.
- **Owner:** rag-engineer.

**R3-7. NIT: two adversarial assertions now pass vacuously.**
- **Where:** `AdversarialRagRetrievalSpec.scala:112-121` iterates over a result that TE-6 now makes `Left`. The NaN case at `:342` is filtered out by `accept` before `build`.
- **Fix:** assert the rejection explicitly, and feed a NaN description to `SemanticContext.build` directly.
- **Owner:** test-engineer.

## 6. UNVERIFIED

**State of the tree:**
- **HEAD and scope:** `git rev-parse HEAD`, `git status --porcelain`, `git diff --stat HEAD`. Expected: only `build.sbt` modified, plus untracked files under `modules/rag/**`, `tests/src/test/scala/ragadv/**` and `docs/agent-runs/phase-08/**`.
- **That `check-3.log` ran on exactly the current content:** compare the Stop-hook marker with the current source hash, or rerun `sbt check` at the repository root.

**Behaviour claims:**
- **The R3-3 widening changes no current decision:** temporarily scan all `LicenseFields` in `decideWith`, then run `sbt -batch "rag/testOnly scholarchain.rag.PermissionSpec"`.
- **Cf evasion of the phrase list:** a test that appends `" with​drawn"` to dblp `license_redistribution` and expects Unknown; today it would be Permitted. Run with `sbt -batch "rag/testOnly scholarchain.rag.PermissionSpec"`.
- **Whether S3 Vectors returns negative or NaN distances, and the `$and`/`$eq`/`$in` filter syntax:** unchecked against AWS documentation. The aws-docs MCP and the github MCP both failed to connect in this session.

**Provenance of the evidence:**
- **The mutant scripts** are scratchpad-only. Their diffs are now embedded in each log, so what each mutant changed can be reviewed.
- **Byte verification of the reports:** `repair3-rag-engineer.md` is stated to be byte-verified, but `step3-test-engineer.md` is not stated either way, and `deviations.md` D-4 does not yet cover either. Verify with `cmp` against the scratchpad sources, if they exist.

## 7. Ownership audit

| Path | Writer (as reported) | Owner per docs/agents.md | Match |
|---|---|---|---|
| `modules/rag/src/main/scala/*.scala` (6) | rag-engineer | rag-engineer (§2) | yes |
| `modules/rag/src/test/scala/*.scala` (12, including the new `GateTypesSpec`) | rag-engineer | rag-engineer (§3: module tests belong to the module owner) | yes |
| `build.sbt:117` (`rag` in `tests.dependsOn`) | build-engineer (previous round) | build-engineer (§2) | yes |
| `tests/src/test/scala/ragadv/*.scala` (8, including the new `AdversarialRagDocSealSpec`) | test-engineer | test-engineer (§2, §3) | yes |
| `datasets/dataset-manifest.yaml` | read only | dataset-engineer | n/a |
| `docs/agent-runs/phase-08/**` | orchestrator | ambiguous; F13 deferred | not re-raised |

**Module boundaries:**
- `rag` depends on `core` and `storage` only (`build.sbt:88-89`). Its imports are `scholarchain.core.*`, `scholarchain.storage.*`, `java.*` and `ujson`.
- It has no HTTP, AWS SDK or Bedrock import (I checked with Grep).
- `tests` may depend on anything, and nothing depends on `tests`, so there is no cycle.

**Secrets and live AWS:** no secrets; fixtures use `.invalid` hosts and the documentation account 123456789012. No test makes a live AWS call.

## 8. Routed out / BLOCKED-ON

- **rag-engineer:** R3-1 (sealing), R3-5 (limitation), R3-6. Then R3-2 (doc comment) and R3-3 (fold Cf; widen the scope if the human chooses) after the human decides. R3-4 is optional.
- **test-engineer:** R3-7. Re-enable `AdversarialRagDocSealSpec.scala:214` once R3-1 is fixed.
- **storage-engineer:** the `PlannedVector`-only write path (R3-1). Carried over: the production write path, and recording N3.
- **build-engineer:** N5 (stale comment); a build-info value for rag's commit (N3).
- **domain-engineer:** manifest license fields through the config loader (A-1); optionally a core config key for rag's code version (N3).
- **infra-engineer (carried over):** `docRecord` non-filterable on all five indexes.
- **Human:**
  - the trusted-writer and trusted-rows assumptions (R3-1, R3-2);
  - the revocation scope (R3-3);
  - whether the R3-4 availability behaviour is acceptable;
  - the crossref "almost none" reading (carried over).
- **Orchestrator:** record the byte-verification status of `repair3` and `step3` in `deviations.md` D-4.
- **BLOCKED-ON:** none.

VERDICT: APPROVE
