## 1. Summary

**STATUS:** COMPLETE.

**REQUEST:** I re-reviewed the Phase 8 repair round. Scope: `modules/rag/src/{main,test}/scala/*.scala`, the `build.sbt` change (`rag` added to `tests.dependsOn`), and `tests/src/test/scala/ragadv/*.scala`. I read them against `review-report.md`, `decisions-2026-11-22.md`, `repair1-rag-engineer.md`, `repair2-build-engineer.md`, `step2-test-engineer.md`, `deviations.md`, `logs/check-2.log`, `logs/rag-r2-mut*.log`, `logs/test-adv-findings.log` and `datasets/dataset-manifest.yaml`.

**VERDICT:** CHANGES-REQUIRED (it maps to REQUEST_CHANGES on the last line; my agent file uses the CHANGES-REQUIRED form, the same reporting drift as last round). This is a recommendation only; you decide.

**Fixes that hold up:**
- F1, F2, F3, F5 and F8 are fixed. Each has a test, and a filed mutant log shows that test failing when the fix is reverted.
- F6 and F7 are fixed for the cases I raised, but each leaves a gap (TE-8, TE-2).

**Fix that does not hold:**
- F4 (no bypass of the permission gate) is **not effective**. Test-engineer's FINDING 1 (Mirror bypass) is confirmed.
- I also found a second bypass that needs no compiler trick. `RenderedDoc` and `EmbeddableDoc` are public case classes, so any caller can attach arbitrary text, an abstract for example, to a permitted bibliographic basis (N1).

**What else is clean:**
- Module boundaries: rag imports only `scholarchain.core.*`, `scholarchain.storage.*`, `java.*` and `ujson`. No HTTP library, no AWS SDK, no Bedrock.
- Secrets: none. The fixtures use dummy values, and the account ID `123456789012` is AWS's documentation placeholder.
- Live AWS: no test makes a live AWS call.
- The `build.sbt` change is correct and minimal.
- All 10 of test-engineer's findings are confirmed (severities in section 3).

## 2. Fix verification

The mutant logs are filed and byte-verified under `docs/agent-runs/phase-08/logs/`. The mutant scripts themselves are scratchpad-only (see UNVERIFIED).

| ID | Status | Fix (file:line) | Test that fails without it |
|---|---|---|---|
| F1 | FIXED | `VectorDocs.scala:132-141` (`EvidenceCap`), `:385-386`, `:395-419` (full record in S3, `docRecord` metadata key) | `VectorDocsSpec.scala:140-180` (1,500 edges); fails under mutB (`rag-r2-mutB.log:88`) |
| F2 (your decision: own key namespace) | FIXED | `VectorDocs.scala:69-88` (`rag:v1:` prefix); `Retrieval.scala:99` refuses keys outside it | `VectorDocsSpec.scala:89`, `RetrievalSpec.scala:114`, `RetrievalSmokeSpec.scala:135`; 6 fail under mutA (`rag-r2-mutA.log:31,64,96`) |
| F3 | FIXED, with one gap (N3) | `Render.scala:53-66,104-108` (`InputRun`, provenance); `VectorDocs.scala:387-410` (plan and record provenance); `Retrieval.scala:166-184` (runId, template, provenance, evidenceRef) | `RenderSpec.scala:45`, `VectorDocsSpec.scala:182`, `RetrievalSpec.scala:88`; fail under mutC (`rag-r2-mutC.log:64,104`) |
| F4 | NOT EFFECTIVE | `Chunking.scala:78` (`Chunk private`), `Permission.scala:72` (`PermissionBasis private[rag]`), planner re-check `VectorDocs.scala:327-356` | `ChunkingSpec.scala:62`, `OutsideRagSpec.scala:10`; fail under mutD. These tests check `apply`, `new` and `copy` only. Mirror construction still compiles (TE-1), and `EmbeddableDoc`/`RenderedDoc` are unguarded (N1). |
| F5 | FIXED | `Render.scala:437-443` (relabelled, `derived = true`); `SemanticContext.scala:23-35` (`fromDoc` drops derived fields); window pre-filter comment at `Render.scala:334-338` | `SemanticContextSpec.scala:65-81`; fails under mutB (`:36`) |
| F6 | FIXED for the cases raised; residual gap TE-8 | `SemanticContext.scala:135-195` (sorted evidence, merges, conflict refusal, full tie-breaks) | `SemanticContextSpec.scala:91-123`; fails under mutB (`:39`) |
| F7 | FIXED for researcher, community, path and work; NOT for abstract chunks (TE-2) | `VectorDocs.scala:98-123` (`RagKeys.errors`), used at `Retrieval.scala:117-119` | `RetrievalSpec.scala:120`, `RetrievalSmokeSpec.scala:164`; fail under mutC (`:46,70`) |
| F8 | FIXED | `Chunking.scala:31-33`, `:162-167` | `ChunkingSpec.scala:115-127`; fails under mutB (`:16`) |

**Caveat on the method.** The repair report says each mutant reverts one fix. mutB, however, reverted several fixes at once: permission, the F1 cap, F5, F6 and F8. Each test still depends on a reverted fix, but mutB does not isolate which fix each test depends on.

## 3. Test-engineer findings

| # | Verdict | Severity | Evidence and notes |
|---|---|---|---|
| 1. Mirror bypass of private constructors | CONFIRMED | MAJOR for `PermissionBasis` and `Chunk`. NIT for `GrantRule`, `DenyRule` and `LicenseClause`: their only consumer, `decideWith`, is `private[rag]`, so forged rules are unusable outside rag. | `Permission.scala:45,52,60,72` and `Chunking.scala:78` are case classes. Scala 3 (3.3.x here, `test-adv-findings.log:9`) makes a case class's companion its `Mirror.Product`, and the synthesized `fromProduct` runs inside the companion, where the private constructor is accessible. Runtime proof: `test-adv-findings.log:21-24` shows a Mirror-built crossref Abstract basis passing `Chunk.fromSource` and `VectorDocPlanner.plan`; `:51-52` and `:110-111` show it compiles. **Fix:** make `PermissionBasis` and `Chunk` plain `final class`es (no case) with private constructors and hand-written accessors, `equals`, `hashCode` and `toString`. No Mirror is synthesized for a non-case class. Re-enable `AdversarialRagPermissionSpec.scala:312` and `AdversarialRagChunkingSpec.scala:275`, and add `!typeChecks("summon[scala.deriving.Mirror.ProductOf[PermissionBasis]]")` to `OutsideRagSpec`. |
| 2. F7 missing for abstract chunks | CONFIRMED | MINOR (same as the original F7) | For `AbstractChunk`, `VectorDocs.scala:121-123` only checks that the subject parses as a ChunkId and the entity as a WorkId. `Retrieval.accept` never recomputes the ChunkId, although the record's `chunk.*` provenance and the loaded text make it possible. **Fix:** move the body of `VectorDocPlanner.chunkErrors` (`:342-356`) into a shared function. Call it in `accept` with `rec.provenance`, the loaded text and the metadata `entityId`. |
| 3. Grant survives a revocation in the same field | CONFIRMED | MINOR; you decided to fail closed | `Permission.scala:46` matches by substring. **Caution for the fix:** the committed fields already contain negations: orcid "does not impose", "does not cover" and "do not modify" (manifest:606); openalex "was not read" (:91); crossref "Our samplers do not select abstracts." (:380). A negation-keyword rule would revoke today's grants, or would amount to inventing terms. A safer fix that invents nothing: pin each quoted field's **full value** (exact string or its SHA-256) in the policy. Any edit, including an appended revocation, then becomes Unknown. `PermissionSpec.scala:39` must stay green as the positive control. |
| 4. Duplicate hits not de-duplicated | CONFIRMED | MINOR | `Retrieval.scala:234-243` numbers hits after acceptance, so a duplicate gets a different step and avoids the `(step, key)` conflict check at `SemanticContext.scala:179`. |
| 5. Distance not validated; NaN written as "NaN" | CONFIRMED | MINOR | `Retrieval.scala:175` copies the distance unchecked. `SemanticContext.scala:115` uses `ujson.Num(NaN)`, which is written as the string `"NaN"` (`test-adv-findings.log:75`) and breaks the number-or-null schema. Also, `Some(NaN) != Some(NaN)` under Scala `==`, so `.distinct` cannot merge such descriptions. |
| 6. Unknown metadata keys accepted | CONFIRMED | NIT | `accept` never checks the metadata key set against `RagVectorMetadata.AllKeys`. Nothing leaks into the output. |
| 7. `evidenceTotal` inflated by duplicate IDs | CONFIRMED | NIT | `Retrieval.scala:161` compares against a size that counts duplicates. Compare with `.distinct.size`. |
| 8. Fact order not total for an empty window | CONFIRMED | MINOR | `SemanticContext.scala:138` sorts on `getOrElse("")`, but `:172` groups on the `Option`. So `None` and `Some("")` are both kept, and the stable sort leaves them in input order. `build` also never validates window labels ("not-a-window" is accepted). **Fix:** run `WindowLabel.parse` on every fact and description window in `build`. |
| 9. NBSP or zero-width-only text is chunked | CONFIRMED | NIT | `Chunking.scala:169-172` uses `isWhitespace` and `isISOControl`, which exclude U+00A0, U+2007, U+202F and the Cf (format) characters. It still needs a permitted basis. Related to deferred F11 but not the same item. |
| 10. F9: chunk ID not bound to policy parameters | CONFIRMED | Deferred; not re-raised | `test-adv-findings.log:106`. |

## 4. New FINDINGS

**N1. MAJOR: the text-permission gate can be bypassed through the public `RenderedDoc` and `EmbeddableDoc` constructors and `copy`.**
- **Where:** `VectorDocs.scala:171-182` (`EmbeddableDoc` is a public case class), `:192-210` (`of` decides only over the declared `textSources`), `:327-339` (the planner checks that the basis covers the declared sources, never the text). Also `Render.scala:89-102` (`RenderedDoc` is a public case class).
- **Evidence:** for non-chunk kinds the planner never ties `text` to the template that produced it. Both of these pass every check in `plan` and land in `paper-abstract-v1` as `rag:v1:work:<wid>`, with a bibliographic-metadata basis for dblp:
  - `EmbeddableDoc.of(workDoc, manifest).map(_.copy(text = abstractText))`
  - a hand-built `RenderedDoc(DocKind.WorkSummary, …, text = abstractText, …, textSources = List("dblp"))` passed to `EmbeddableDoc.of`
- **Failure scenario:** a future caller (services, or a loader) embeds crossref abstracts, which the manifest denies (manifest:380), with no Mirror and no reflection. Your rule "embed only where the manifest's license fields record that reuse is permitted" then holds only by caller convention. F4 closed this for `Chunk` but not for the other document path.
- **Fix:**
  - Give `RenderedDoc` and `EmbeddableDoc` private constructors as non-case classes (no Mirror, no public `copy`). Then only `Templates.*`, `EmbeddableDoc.of(RenderedDoc, …)` and `EmbeddableDoc.of(Chunk)` can create them.
  - Add `OutsideRagSpec` negatives for `apply`, `new`, `copy` and `Mirror` on both types.
  - Add a tests/** adversarial case: a copied text must not plan.
  - If you instead accept a trusted-caller model (as A-1 does for the manifest), record it as an assumption. N1 and TE-1 would then drop to MINOR.
- **Owner:** rag-engineer. You decide the threat model.

**N2. MINOR: work-summary permission ignores where author and venue names come from.**
- **Where:** `Render.scala:653-661` (author names from `names`), `:675-677` (venue names from `venues`), `:708` (`textSources = w.sources`).
- **Evidence:** the text embeds names from `nodes_researcher` and `nodes_venue`, but permission is decided only over the work's own `sources`. Profiles conservatively use `input.sourceIds` (`:456`, `:542`, `:622`).
- **Failure scenario:** a source whose grant becomes Unknown (for example, the orcid quote is edited) still has its names embedded in every work summary drawn from other sources. Today there is no effect, because all four sources are permitted.
- **Fix:** use `input.sourceIds` as the work summary's `textSources`, or take the sources of the name and venue rows. Add a test where a names-only source is Unknown and the work summary is refused.
- **Owner:** rag-engineer.

**N3. MINOR: rag's own code version is not recorded.**
- **Where:** `VectorDocs.scala:387-394` and the `DocRecord` (`:395-410`).
- **Evidence:** provenance carries `input.codeVersion` (the Spark producer's commit), template and policy versions, `plan.runId` and the embedding version. It does not carry the git commit of the rag code that rendered, selected evidence and planned.
- **Why it matters:** CLAUDE.md requires every transformation to record its code version. The cap-selection rule and the templates are rag transformations.
- **Fix:** have `plan` take the planning run's `Provenance` (or a `codeVersion`), write `plan.codeVersion` into the record, and add a test.
- **Owner:** rag-engineer. storage-engineer records the run once a write path exists.

**N4. NIT: the type-check gate tests may not re-run under incremental compilation.**
- **Where:** `OutsideRagSpec.scala:10-25` and the ragadv type-check tests.
- **Evidence:** the guarded names appear only inside string literals, so zinc may not recompile the spec when `Chunk` or `PermissionBasis` changes. rag-engineer saw this happen under mutC. An incremental `sbt check` could then pass with the gate reopened.
- **Fix:** reference each guarded type outside a string as well (for example `classOf[Chunk]`), so the spec depends on it.
- **Owner:** rag-engineer for `modules/rag/**`, test-engineer for `tests/**`.

**N5. NIT: a stale comment in `build.sbt`.**
- **Where:** `build.sbt:107-110` still says "Core, hadoop and storage for now; add more with `.dependsOn(..., rag)`". build-engineer flagged this itself and left it alone as instructed.
- **Owner:** build-engineer.

**N6. NIT: D-2 and D-3 in `deviations.md` are stale.**
- **Where:** `deviations.md:23-40` still describe D-2 and D-3 as not done or BLOCKED-ON. It does not record that you resolved them (`decisions-2026-11-22.md:6,19-21`) or that `RetrievalSmokeSpec` and the ragadv suites now exist.
- **Owner:** the orchestrator (current practice; the ownership question itself is deferred F13, not re-raised).

**The `build.sbt` change (check 4): correct and minimal.**
- `build.sbt:113-118` adds compile-scope `rag` to `tests` only.
- CLAUDE.md allows `tests` to depend on any module, and nothing depends on `tests`, so there is no cycle.
- `rag`'s and `storage`'s own `dependsOn` are unchanged, which matches your follow-up decision.
- `scalafmtSbtCheck` passed (`check-2.log:11`), and the full check exited 0 (`check-2.log:1665-1670`).

**Deferred items (check 5): recorded.**
- F9 to F12, one writer per index, and F13 are in `decisions-2026-11-22.md:13-17` and in `repair1-rag-engineer.md` §7.
- A-1 is at `decisions-2026-11-22.md:38-40`.

**Text-permission policy against your rule:**
- Every quote in `Permission.scala:133-201` appears verbatim in the manifest. I checked manifest lines 26, 30, 86, 91, 375, 380, 601 and 606.
- Abstracts are Denied (crossref) or Unknown (the others), and `paper-abstract-v1` is labelled LIMITED.
- No license terms are invented.
- One reading for you to confirm, already flagged by rag-engineer: crossref "almost none … any purpose" is treated as permitting bibliographic metadata.
- Retrieval quality was not measured: both test suites use fake embedders.

## 5. UNVERIFIED

- **HEAD.** The session's git snapshot shows `3a68f72` ("file the F-B clean rerun record") above `a7fd0da`. Verify with `git rev-parse HEAD` and `git log --oneline -3`.
- **That Phase 8 touched nothing outside its scope.** Verify with `git status --porcelain` and `git diff --stat HEAD`. Expected: only `build.sbt` modified, plus untracked files under `modules/rag/**`, `tests/src/test/scala/ragadv/**` and `docs/agent-runs/phase-08/**`.
- **N1 is not executed.** I traced it in the code. To prove it, test-engineer can add a tests/** case that `copy`s the text of an `EmbeddableDoc.of(...)` result and asserts that `VectorDocPlanner.plan` returns Left. Run `sbt -batch "tests/testOnly scholarchain.adversarial.ragadv.*"`; it is expected to fail today.
- **A direct `PermissionBasis.fromProduct(...)` call (without `summon`).** Expected to compile outside rag; checked by the same Mirror fix test.
- **The N4 incremental-compile staleness.** Compare `sbt -batch "rag/test"` after making the `Chunk` constructor public, with and without a preceding `rag/clean`.
- **The mutant scripts** (`mutA.pl` to `mutC.pl`) are scratchpad-only, so what each mutant changed cannot be reviewed. Only their logs are filed.
- **The transcribed reports** (`repair1`, `repair2`, `step2`) are not byte-verified (D-4).
- **The S3 Vectors limits** (10 keys, 40 KiB, 2 KiB filterable) **and the `$and`/`$eq`/`$in` filter syntax** are still unchecked against AWS documentation. The aws-docs MCP failed to connect in this session (CONNECTION_CLOSED), and the github MCP returned 400.
- **That `docRecord` is non-filterable on the indexes.** This is routed to infra-engineer and still open.

## 6. Ownership audit

| Path | Writer (as reported) | Owner per docs/agents.md | Match |
|---|---|---|---|
| `modules/rag/src/main/scala/*.scala` (6) | rag-engineer | rag-engineer (§2) | yes |
| `modules/rag/src/test/scala/*.scala` (11) | rag-engineer | rag-engineer (§3: module tests belong to the module owner) | yes |
| `build.sbt` (the `rag` line) | build-engineer | build-engineer (§2) | yes |
| `tests/src/test/scala/ragadv/*.scala` (7) | test-engineer | test-engineer (§2, §3) | yes |
| `datasets/dataset-manifest.yaml` | read only, not modified | dataset-engineer | n/a |
| `docs/agent-runs/phase-08/*` | orchestrator | ambiguous; F13 deferred | deferred, not re-raised |

No storage, core or Phase 7 file appears in the reported changes (confirm with the `git status` command in section 5).

## 7. Routed out / BLOCKED-ON

**rag-engineer:**
- TE-1 (Mirror)
- N1
- TE-2 (F7 for chunks)
- TE-4 (duplicate hits)
- TE-5 (distance)
- TE-3 (revocation, per your decision; see the caution in section 3)
- N2, N3, N4
- TE-6, TE-7, TE-8 and TE-9 if rag-engineer calls them trivial; otherwise record them as limitations
- then re-enable the matching ignored tests

**test-engineer:**
- the N1 adversarial test
- the N4 fix in `tests/**`

**build-engineer:** N5 (comment only).

**Human:**
- the threat model for N1 and TE-1 (gate types sealed, or trusted callers recorded as an assumption)
- the TE-3 fix approach (full-field pinning recommended)
- confirm the crossref "almost none" reading

**infra-engineer:** mark `docRecord` non-filterable on all five indexes (carried over).

**storage-engineer:** the production write path for `PlannedVector`, recording the N3 code version (carried over).

**domain-engineer:** deliver the manifest license fields through the config loader, so that A-1 is enforced rather than assumed.

**BLOCKED-ON:** none.

VERDICT: REQUEST_CHANGES
