## STATUS
**COMPLETE.** I wrote six adversarial suites in `tests/**` only. Scoped result: 69 tests passed, 0 failed, 12 ignored. Each ignored test is a FINDING test that I ran un-ignored first to confirm it fails, and its evidence is below. `sbt check` was NOT RUN, as you instructed. If the SubagentStop hook refuses on a stale marker, that is BLOCKED-ON the orchestrator for the single `sbt check`.

**Most important:** Scala 3 still generates `Mirror.ProductOf` for `PermissionBasis` and `Chunk` even though their constructors are private. Any code outside rag can therefore build a `PermissionBasis` that says abstracts are permitted for crossref, even though the manifest denies them. With that basis, a chunk passes the chunk gate (`Chunk.fromSource`) and the planner (`VectorDocPlanner`). This defeats the F4 fix (no bypass of the permission gate). I confirmed it at runtime; details are in FINDING 1.

## REQUEST
Phase 8 adversarial tests for rag, covering key namespace, retrieval re-checks, text permission, evidence cap, semantic context and chunking. Write in `tests/**` only, no production edits, no commit, no AWS or Bedrock calls.

## FILES CHANGED
All are new and untracked, under `C:\Users\kalvi\scholarchain\tests\src\test\scala\ragadv\` (package `scholarchain.adversarial.ragadv`):
- `RagAdv.scala`
  - Dummy config and settings, IDs, and a read-only line reader of `datasets/dataset-manifest.yaml`. rag's own test helpers are not on this classpath.
  - `forge(...)`: builds a store state that is consistent with any key, so that only the attack itself can cause a rejection.
  - Doubles against the storage ports:
    - `ScriptedVectorStore` ignores the filter and returns hits in scripted order.
    - `MapObjectStore` is read-only.
    - `ConstEmbedder` is a fake embedder.
  - Helper `u(codePoints*)`.
- `AdversarialRagKeySpec.scala`
- `AdversarialRagRetrievalSpec.scala`
- `AdversarialRagPermissionSpec.scala`
- `AdversarialRagEvidenceCapSpec.scala`
- `AdversarialRagContextSpec.scala`
- `AdversarialRagChunkingSpec.scala`

I also created and then deleted a temporary evidence probe, `tests/src/test/scala/ragadv/ZzTempMirrorProbeSpec.scala`. It is not present now. Nothing outside `tests/` was touched: `git status` shows only the existing ` M build.sbt` and the `modules/rag` and `docs/agent-runs/phase-08` entries that were already there.

## SUITES (test names, and what each attacks)
**AdversarialRagKeySpec** (9 run, 1 ignored)
- **positive control:** a well-formed key of every kind parses, and the honest hit is accepted.
- **lookalike keys refused by `RagKeys.errors`:** 29 variants:
  - wrong version: v2, v0, V1
  - case changes: RAG, Researcher
  - missing or extra segments, empty subject, `::`, trailing colon, nested `rag:v1:rag:v1:`
  - separators: `-` and `/`
  - lookalikes: fullwidth colon U+FF1A, modifier colon U+A789, Cyrillic а and е
  - leading or trailing space, newline, NUL, zero-width space, BOM, NBSP
  - a subject from another kind, an oversized subject
- **the same lookalikes with a fully consistent forged store state:** each is rejected, and the rejection records the hit key.
- **Phase 7 bare `sum:` key with rag-shaped metadata:** excluded from results; rejection recorded with "not in the rag namespace".
- **Phase 7 `sum:` key with Phase 7 metadata:** rejected and recorded.
- **subject disagrees with metadata and record forged consistently:** entity, window or kind disagreement (including a community key in the researcher index) is rejected.
- **work key whose subject is another work, or a work that claims a window:** rejected.
- **FINDING (ignored):** an abstract-chunk key that is not the ChunkId of its work, text and provenance is rejected (F7 for chunks).
- **malformed chk: IDs:** uppercase, length 63 or 65, `CHK`, `chunk:`, Cyrillic, trailing space. All rejected.
- **planner refuses invalid subject keys.**

**AdversarialRagRetrievalSpec** (13 run, 5 ignored)
- **22 single-field metadata edits:** kind, entityId, window, embeddingModel (including a case change), template, runId, textSha256, textKey, docRecord, evidence (foreign, partly foreign, malformed, empty, wrong type), and wrong value types. All rejected.
- **each of the 10 metadata keys removed:** rejected, with and without a window in the query.
- **oversized values:** 200 KB in every field, and 257 evidence IDs. Rejected without throwing.
- **extra unknown metadata key:** never reaches the description or the context JSON.
- **FINDING (ignored):** metadata outside the 10-key schema is rejected.
- **record bytes do not hash to the SHA in the record key:** rejected.
- **record of another vector:** whether its contents were copied verbatim into this vector's record location or the record key points at the other vector's object, it is rejected.
- **13 record-field disagreements:** rejected.
- **unreadable, wrong-format or truncated record:** 9 inputs, rejected and recorded, never thrown.
- **FINDING (ignored):** a record with duplicate evidence IDs (inflated `evidenceTotal`) is rejected.
- **text hash mismatch, text or record missing, fetch failure:** rejected.
- **store that ignores the filter:** off-window, off-entity, off-model and off-kind hits are all rejected and recorded; only the match is kept.
- **FINDING (ignored):** duplicate hits.
- **ties:** 30 seeded shuffles of tied hits give identical results.
- **missing distance:** ranks last.
- **FINDING (ignored):** NaN, infinite or negative distance.
- **FINDING (ignored):** a NaN distance turns into the string "NaN" in the context JSON.
- **more hits than topK:** only topK are checked, and each is either used or recorded.
- **store failure:** the retrieval fails instead of returning partial context.
- **wrong embedder (model, dimensions, '@' or blank version, NaN vector):** refused before any query.

**AdversarialRagPermissionSpec** (13 run, 2 ignored)
- **positive control:** bibliographic metadata is permitted for each real source and for all together.
- **abstracts refused for every real source and every subset:** crossref is Denied, and Denied dominates in any set that includes crossref.
- **abstracts of every real source refused at the chunk gate.**
- **every quoted field mutated:** each of 7 mutations (removed, Cyrillic a, uppercase, words reversed, doubled spaces, NBSP, truncated) is checked against an oracle that asks whether every quote is still present. Other sources are unaffected, and joint text is refused.
- **a quote moved to another field:** does not grant.
- **fields the policy does not quote:** can change without changing the decision (no overreach).
- **FINDING (ignored):** a revocation appended to a field that still contains the quote.
- **a source missing from the manifest:** Unknown, alone or mixed.
- **permutations of permitted, unknown and denied sources:** Denied wins, then Unknown; an empty source list gives Unknown.
- **lookalike source IDs:** DBLP, dbIp, Cyrillic р, whitespace, ZWSP, soft hyphen. None is permitted.
- **malformed manifest:** duplicate source, unknown field, blank or space-containing path, blank date, bad source ID. Everything is refused.
- **type-check:** the `PermissionBasis` apply, `new`, and `copy`, `decideWith`, `GrantRule`, `LicenseClause`, and the `copy` of grants and denials all fail to compile. Positive controls compile.
- **FINDING (ignored):** `Mirror.ProductOf` for `PermissionBasis`, `GrantRule`, `DenyRule` and `LicenseClause` should not compile.
- **borrowed basis:** a dblp-only basis used for crossref text, empty text sources, a bibliographic chunk planned as an abstract chunk (refused with "does not cover abstract"), and abstract or crossref text at the gate. All refused.
- **rendered doc with any unpermitted text source:** refused.

**AdversarialRagEvidenceCapSpec** (9 run)
- **10,000 evidence IDs:**
  - metadata holds 64, and the cited IDs come first;
  - the record holds all 10,000 and `evidenceTotal` is 10000;
  - metadata is within storage limits;
  - retrieval accepts the round trip.
- **duplicates:** 5,000 distinct IDs plus repeats are counted once everywhere.
- **cap bounds:** exactly 256 works; 0, -1, 257, Int.MaxValue and Int.MinValue are refused; cap=1 works.
- **fewer IDs than the cap:** all are carried in metadata and in the record.
- **IDs containing `, [ ] # / @` or a `rag:v1:` substring:** intact through plan, record, retrieval and context JSON.
- **whitespace, control characters, fullwidth colon, wrong-case prefix, empty ID, unknown prefix, 606-char ID, empty list:** refused at planning.
- **512-char IDs:** the default cap stays within the 40 KiB limit; cap 256 is refused cleanly with "metadata too large".
- **selection is a function of the evidence set and the text:** shuffles and duplicates do not change it.
- **retrieval rejects metadata evidence over Max or not a subset of the record.**

**AdversarialRagContextSpec** (10 run, 1 ignored)
- **positive control** from all four templates.
- **derived fields:** never graph facts (at least 3 found across templates, all labelled "derived by rag"). A caller-forged `derived=true` field is also dropped.
- **conflicting facts:** value, None vs Some, or different evidence are refused in both orders.
- **conflicting descriptions:** text, distance, entity or provenance are refused.
- **exact duplicates are merged,** even when evidence differs only in order or repetition.
- **200 seeded permutations with duplicates:** byte-identical JSON.
- **tie-prone fact variants:** all permutations give the same output.
- **FINDING (ignored):** an empty or malformed window label.
- **missing or invalid evidence, blank step:** refused.
- **JSON injection** through description text (including U+2028 and NUL) cannot add facts, keys or provenance.
- **F and D IDs are numbered after ordering,** so they are stable across permutations.

**AdversarialRagChunkingSpec** (15 run, 3 ignored)
These run on BIBLIOGRAPHIC dblp text, because no Permitted Abstract basis can be built legitimately outside rag.
- **'@' in the version:** refused at the gate; `docTypePart` throws.
- **versions with other separators (`: | / #`), or named "abstract" or "bibliographic-metadata":** chunk IDs are pairwise disjoint.
- **whitespace or control characters in the version or source version, and invalid work IDs:** refused.
- **join-like source versions:** do not collide.
- **empty, null, whitespace-only and control-only text** (C0, DEL, NEL, LS, PS, U+3000, U+2003, U+1680): refused as blank.
- **FINDING (ignored):** text of only NBSP or zero-width/format characters.
- **1,000,000-code-point text:** terminates and keeps every invariant:
  - chunks are at most maxChars;
  - chunk text equals its span;
  - every non-space code point is covered;
  - starts strictly increase;
  - IDs are unique and equal the core formula;
  - output is deterministic.
- **300,000-char single token:** hard cuts of full size.
- **supplementary characters:** never split, at maxChars 7, 1 and 999 with overlap 998.
- **invalid policy parameters:** refused.
- **300-case seeded fuzz:** terminates and keeps the invariants.
- **IDs are unique across versions and across works.**
- **FINDING (ignored):** F9, already deferred.
- **source not an input of the run:** refused.
- **`Chunk` apply, `new` and `copy`:** do not type-check.
- **FINDING (ignored):** `Mirror.ProductOf[Chunk]`.

## RESULTS
- Final command: `sbt -batch -no-colors "tests/Test/scalafmt" "tests/Test/scalafmtCheck" "tests/testOnly scholarchain.adversarial.ragadv.*"`
- Exit code 0: 6 suites, 69 passed, 0 failed, 12 ignored, no compiler warnings.
- Evidence run with every FINDING test un-ignored plus the temporary probe: exit 1, 70 passed and 12 failed. The 12 failures are exactly the FINDING tests.
- Logs are in `C:\Users\kalvi\AppData\Local\Temp\claude\34076d5e59219357\148064fc-3f11-4488-844d-028e8c55d5b2\scratchpad\`: `adv-final.log` and `adv-findings.log`.

## FINDINGS (owner of all: rag-engineer; each is an ignored test named "FINDING rag-engineer: ...")
1. **HIGH: the F4 gate can be bypassed through Mirror.**
   - Where: `Permission.scala:72` (`PermissionBasis private[rag]`) and `Chunking.scala:78` (`Chunk private`).
   - Input: from `scholarchain.adversarial.ragadv`, `summon[Mirror.ProductOf[PermissionBasis]].fromProduct((TextType.Abstract, TextPolicy.Version, "datasets/dataset-manifest.yaml", "2026-11-20", List(SourceGrant("crossref", Nil, Nil))))`.
   - Observed in the probe:
     - `Chunk.fromSource => Right(List(chk:417de923...))`
     - `VectorDocPlanner.plan => Right((paper-abstract-v1, rag:v1:abstract-chunk:chk:417de923..., crossref, abstract))`
     - `Mirror-built Chunk => chk:000...0 / any text`
   - Expected: none of this compiles outside rag.
   - Tests: `AdversarialRagPermissionSpec.scala:313` and `AdversarialRagChunkingSpec.scala:276`.
2. **MEDIUM: F7 is missing for abstract chunks at retrieval.**
   - Where: `VectorDocs.scala:121-122` only checks that the subject is some ChunkId and the entity is some WorkId. Retrieval does not recompute the ChunkId the way `VectorDocPlanner.chunkErrors` does.
   - Input: a chunk of w1, consistently relabelled as entity w2, queried with entityIds=[w2]; also a `chk:aaaa…` key that derives from nothing.
   - Observed: accepted. Expected: rejected.
   - Test: `AdversarialRagKeySpec.scala:220`.
3. **MEDIUM: a quoted grant survives a revocation in the same field.**
   - Where: `Permission.scala:46`, where `holdsIn` is a substring match.
   - Input: append "UPDATE: the statement above was withdrawn; reuse is NOT permitted." to `license_redistribution`, or set dblp `license_url` to "NOT https://creativecommons.org/publicdomain/zero/1.0/".
   - Observed: `crossref: revoked statement still Permitted`. Expected: not Permitted.
   - Test: `AdversarialRagPermissionSpec.scala:142`. This is a policy-design question for the human.
4. **MEDIUM: duplicate hits are not de-duplicated.**
   - Where: `Retrieval.scala:237-239`.
   - Input: the store returns the same vector twice.
   - Observed: 3 descriptions with 2 distinct keys, at rank-1 and rank-2. They also pass `SemanticContext.build` because their steps differ.
   - Expected: one description plus a recorded rejection.
   - Test: `AdversarialRagRetrievalSpec.scala:208`.
5. **MEDIUM: distance is not validated.**
   - Where: `Retrieval.scala:175` copies `hit.distance` unchecked.
   - Observed: `distance NaN accepted`, and the context JSON renders it as `"NaN"` (a string, which breaks the number-or-null schema).
   - Tests: `AdversarialRagRetrievalSpec.scala:275` and `:326`.
6. **LOW: unknown metadata keys are accepted.**
   - Input: an 11th key ("injected"), or a "text" key carrying the embedded text.
   - Observed: `a hit with an unknown 11th metadata key was accepted`. Nothing leaks into the output; the separate leak test passes.
   - Test: `AdversarialRagRetrievalSpec.scala:126`.
7. **LOW: `evidenceTotal` can be inflated by duplicate IDs in the record.**
   - Where: `Retrieval.scala:161` compares against the size, which counts duplicates.
   - Observed: `accepted with evidenceTotal Right(6) for 3 IDs`.
   - Test: `AdversarialRagRetrievalSpec.scala:208` area (the record test before the duplicate-hit test, at about line 200).
8. **LOW: the fact order is not total for an empty window.**
   - Where: `SemanticContext.scala:138` orders by `window.getOrElse("")`, and `build` does not validate window labels.
   - Input: two facts identical except window None vs Some("").
   - Observed: neither refused nor merged; output depends on input order. "not-a-window" is also accepted.
   - Test: `AdversarialRagContextSpec.scala:256`.
9. **LOW: invisible text is chunked.**
   - Where: `Chunking.scala:169`, where `normalize` uses `isWhitespace`/`isISOControl`.
   - Input: U+00A0 alone (and also NBSP variants, ZWSP, BOM, soft hyphen, U+2060).
   - Observed: `U+00A0 was chunked`. Expected: refused as blank.
   - Test: `AdversarialRagChunkingSpec.scala:154`.
10. **KNOWN (F9, deferred): chunk IDs do not bind the policy parameters.**
    - Where: `Chunking.scala:167`.
    - Observed: policies (100,10) and (50,0) under the same version share `chk:fb194c4f...`.
    - Test: `AdversarialRagChunkingSpec.scala:248`.

## COMMANDS RUN
`tasklist | grep -i -E "java|sbt"` printed nothing before each sbt run.
- `sbt -batch -no-colors "tests/Test/scalafmt" "tests/testOnly scholarchain.adversarial.ragadv.*"`: exit 1. scalafmt failed on an "unclosed comment" (`tests/**` inside a doc comment), which I fixed.
- The same command again: exit 1. 67 passed, 3 failed (the Mirror type-checks and the NaN JSON, which I then turned into FINDING tests), 9 ignored.
- The same command again, with the FINDING tests un-ignored and the temporary probe added: exit 1. 70 passed, 12 failed, as expected.
- `sbt -batch -no-colors "tests/Test/scalafmt" "tests/Test/scalafmtCheck" "tests/testOnly scholarchain.adversarial.ragadv.*"`: exit 0. 69 passed, 12 ignored.
- Helpers: `wc`, `cat`, `sed`, `grep`, `od`, `perl -pi` and `perl -0pi` for in-place edits under `tests/`, `rm` of the probe, `git status --short`.
- One Perl escape script mangled `\u` literals. I repaired them, and the tests now build those strings with `u(0x...)`.

## RISKS AND FOLLOW-UPS
- **The Mirror finding probably affects every "private constructor" guarantee in rag.** The fix is rag-engineer's choice; one possibility is making these plain classes instead of case classes. Other modules may rely on the same pattern, which is worth a code-reviewer sweep.
- **Permission is caller-supplied by design.** A caller can pass a `LicenseManifest` that names `datasets/dataset-manifest.yaml` but contains only the quotes, and get a genuine Permitted basis. No test asserts against this, because it is documented behaviour. The human should confirm it is acceptable.
- **`typeChecks` assertions can be stale under incremental compilation,** as rag-engineer noted. The orchestrator's clean `sbt check` will evaluate them correctly.
- **No real embedding model was used.** These tests check plumbing and validation only.
