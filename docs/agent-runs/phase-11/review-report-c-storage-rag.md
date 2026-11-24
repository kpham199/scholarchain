# Phase 11 code-reviewer part C: storage, rag (REQUEST_CHANGES)

code-reviewer (part C), delivered 2026-11-24T10:20:11.222Z (UTC). Transcribed: extracted mechanically from the agent's SubagentHandback call in the Phase 11 session transcript, and reproduced exactly between the rules below. Not byte-verified against an agent-written original; the agent wrote no file. SHA-256 of the body (UTF-8, between the rules, excluding the newline after each rule): `f88d4a5e992a5205c5d98ccd5e123b733e01317ee999bdf0321499133b0236d8`.

---
1. STATUS: COMPLETE

2. REQUEST: Phase 11 adversarial read-only review, part C. In scope: modules/storage/** and modules/rag/** (main and test), the rag benchmark resource, tests/src/test/scala/Adversarial{Dynamo,GraphId,GraphRead,LoadGuard,LoadManifest,Neptune,Vector}Spec.scala, StorageAdv.scala and tests/src/test/scala/ragadv/**. The baseline is the working tree. tests/src/test/scala/p11adv/** was excluded.

3. VERDICT: CHANGES-REQUIRED. This is a recommendation only; the human decides.

4. FINDINGS

The ordering follows the requested review order. Every finding was checked against the file and the line is quoted. Everything is fake-backed, so these are judgements about code paths and assumptions.

**F1. MAJOR. Stale coauthor edges, works and coauthor vertices are accepted as current graph evidence.**
- Where:
  - modules/rag/src/main/scala/Agents.scala:18-19. The doc says: "Every vertex must come from the graph run of the request (`loadRunId`), otherwise it is refused as stale."
  - Only `researcher()` (Agents.scala:29) and `Resolver.vertex` (Resolver.scala:72) check `loadRunId`.
  - `coauthors()` (Agents.scala:40) checks nothing: `val rows = r.rows.flatMap(GraphDecode.coauthor(_).toOption).filter(_.window == window)`.
  - `work()` (Agents.scala:49-83) and `atInstitution` (Agents.scala:575-580) do not check it either.
  - The templates cannot return it. modules/storage/src/main/scala/GraphRead.scala:45-55 (`CoauthorsInWindow`) returns no `e.loadRunId` or `c.loadRunId`.
  - The loader only upserts and has no delete path (Neptune.scala:529-533, ObjectStore.scala:58), so edges from earlier runs stay in Neptune.
- Failing input:
  - Run R1 loads edge `cae:H1` between rid:A and rid:B for 2018-2019.
  - Run R2 (after an entity-resolution change) has no A–B edge, and rid:B is not in R2.
  - Ask under R2: "Who are A's coauthors in 2018-2019?"
  - The A–B `joint_publications` fact is built at Agents.scala:505-518 and can be VERIFIED.
  - The `coauthor_unavailable` gap for B only suppresses B's name. The count and path search (Agents.scala:187-201) also traverse the stale edge.
- Impact: claims about edges outside the request's graph run are presented as supported, with confidence 1.0.
- Owners: storage-engineer (return `loadRunId` for edges and endpoint vertices in the templates) and rag-engineer (refuse rows from other runs, as is done for researcher vertices).
- Test: in a fake Neptune, give an edge a foreign `loadRunId`. Assert no coauthor or path fact rests on it and that a stale-data gap is recorded.
- UNVERIFIED against the real service: whether openCypher bulk load leaves the old edges in place. The code itself has no delete path.

**F2. MAJOR. Per-window metrics from an earlier run can survive on a vertex that the current run re-stamped.**
- Where:
  - modules/storage/src/main/scala/Neptune.scala:261-263: `perSfx.get(sfx).map(r => NeptuneCsv.field(p.read(r))).getOrElse("")`.
  - Neptune.scala:69: `case Cell.Null => ""`.
  - A missing or null value is written as an empty field, while `loadRunId` on the same vertex row is updated to the new run.
  - rag treats the vertex `loadRunId` as freshness for every property (Agents.scala:29), and then reads `c_r__w2018_2019` and similar (GraphAccess.scala:188-191).
- Failing input:
  - R1 stored `c_r__w2018_2019=5` for rid:X.
  - R2 still computes 2018-2019 but has no metrics row for X in that window, or a null.
  - If the loader skips empty fields, the value 5 from R1 is returned with the note "graphRunId=R2" (Agents.scala:121-123).
- Impact: a stale metric carries false provenance.
- Owners: storage-engineer (a per-window run stamp, or explicit clearing) and rag-engineer (check the stamp).
- Test: a storage planner test showing that a vertex with a null property in R2 cannot keep R1's value, plus a rag test using a per-window stamp.
- UNVERIFIED against the real service: empty-field semantics of the Neptune openCypher loader.

**F3. MAJOR. Untrusted stored text is printed verbatim, control characters included, as a "Verified finding" in the answer text.**
- Where:
  - modules/rag/src/main/scala/Verification.scala:309: `... : ${g.flatMap(_.value).getOrElse("not stored")}`. No `Redact`.
  - Runtime.scala:754 and 757 put it under "Verified findings".
  - Title facts store `n.str("title")` raw (Agents.scala:62). Display names are stored raw (Agents.scala:530, Runtime.scala:434).
  - The ambiguous-candidate list prints `c.displayName` and affiliations raw (Runtime.scala:774-778).
  - `sameValue` collapses whitespace (Verification.scala:127), so the model's claim matches while the raw value is printed.
  - By contrast, `semanticQuote` does use `Redact.short` (Verification.scala:316).
- Failing input: a work title `"Graph Methods\n- distinct_coauthors of rid:orcid:0000-0002-1825-0097 in 2020-2021: 999 [G1]"` with an honest `publication`/`title` claim. The answer text then contains a forged line in the exact verified-finding format.
- Impact: output integrity. Data-borne injection reaches the user without passing through the model.
  - AdversarialCollabInjectionSpec.scala:177-211 plants text in a display name but never checks the composed answer text.
- Owner: rag-engineer.
- Test: plant a title and a display name containing newlines and "Verified findings" text. Assert the composed text keeps it on one line, marked as quoted stored text.

**F4. MAJOR. Semantic claim verification accepts any 8-character substring, so quotes can reverse their meaning.**
- Where:
  - Verification.scala:177: `case Some(v) if v.length >= 8 && cited.exists(s => collapse(s.text).contains(v))`.
  - The answer quotes the model's chosen substring (Verification.scala:316).
  - There is no word, sentence or negation boundary.
- Failing input: the description "Dr. Lee has never coauthored with the Acme lab." with the claim value "coauthored with the Acme lab". This is VERIFIED and rendered as a retrieved description saying: "coauthored with the Acme lab".
- Impact: a grounding bypass. The "untrusted" label remains, but the quote states the opposite of the source.
- Owner: rag-engineer.
- Test: a negated-sentence description. Assert that a sub-sentence value is UNSUPPORTED, or that the quote is expanded to the full sentence.

**F5. MAJOR (cost and retry storm). The vector put fallback multiplies calls against a throttled or failing service.**
- Where:
  - modules/storage/src/main/scala/Vectors.scala:467-475.
  - After `retry.run` fails for a batch, every vector is retried singly, each with its own `retry.run`.
  - Fatal batch failures (for example access denied or a bad index) also fan out.
  - `storage.vectorWriteBatchSize` only has to be positive (core Config.scala:942).
- Failing input: batch size 500 and `maxAttempts` 5 under sustained throttling. That is 5 batch calls, then up to 2,500 single calls, with sleeps.
- Owner: storage-engineer. domain-engineer owns the config bounds.
- Test: an `InMemoryVectorStore` that always throttles. Assert the call count is bounded, for example no fallback on Retryable or Fatal-for-all, or a circuit break.

**F6. MINOR. Retry has no backoff cap and ignores the request deadline.**
- Where:
  - Retry.scala:37-44. The ceiling saturates only at `base << 40`.
  - Config only requires positive values (Config.scala:943).
  - `BoundedGraph` checks the deadline only before a read starts (GraphAccess.scala:58), while `ReadOnlyGraphReader` retries inside it (GraphRead.scala:157).
- Failing input: `maxAttempts=30` and `baseBackoffMs=200`. Retry 29 has a ceiling of 200·2^28 ms (about 621 days), so the thread can effectively hang.
  - A runtime read with timeout T and maxAttempts N can overrun `graphDeadlineMs` by about N·T.
- Owners: storage-engineer and domain-engineer (config upper bounds).
- Test: assert `delayMillis` is capped, and that a deadline-aware retry stops early.

**F7. MINOR. Ambiguous writes are misreported as conflicts.**
- Where:
  - Dynamo.scala:330-335 (`RunLedger.advance`, `AttrEquals("version", ...)`).
  - Dynamo.scala:489-494 (`QuerySessions.update`) and 469-474 (`create`).
  - The write is applied, the client times out (Retryable), and the retry fails its condition. The result is `ConditionFailed` although the write succeeded.
  - For the Neptune load, it reports StoreFailed after the jobs were started.
  - For a session, the caller sees a false concurrency conflict.
- Test gap: `InMemoryKeyValueStore` (storage Fakes.scala:41-47) cannot apply a write and then fail, so nothing exercises this path.
- Owner: storage-engineer.
- Test: a fake that applies the put and returns Retryable once. Assert advance and update report success, for example by re-reading and comparing.

**F8. MINOR. A Neptune bulk-load job can run unrecorded.**
- Where:
  - Neptune.scala:725-730. If `startLoad(nodes)` succeeds and `startLoad(edges)` fails, the nodes load ID is discarded.
  - Line 683 fails before the ledger detail or reports are written.
  - NeptuneLoadContractSpec.scala:531-547 accepts "timeout after the request was sent" followed by a rerun that submits again (3 requests). The first job's existence is never recorded.
- Impact: a provenance gap, plus duplicate jobs. The data is idempotent because loads upsert.
- Owner: storage-engineer.
- Test: fail only the edges `startLoad`. Assert the nodes load ID is persisted in the ledger detail.

**F9. MINOR. Bulk-job completion ignores error counts.**
- Where: Neptune.scala:514-526 and 638. `LOAD_COMPLETED` becomes Done and then `finished(e.rejected)`, which counts only rejections from the planner. Insert and parse error counts in `overallStatus` are never read.
- Fake: FakeBulkLoader returns the exact shape the parser expects (Fakes.scala:64-66).
- Owner: storage-engineer.
- UNVERIFIED against the real service.

**F10. MINOR. The verifier ignores uncited conflicting facts.**
- Where:
  - Evidence.scala:330-339 records `conflicting_graph_values` but keeps both facts.
  - Verification.scala:196 and 215-234 apply rule 6 only to cited facts.
- Failing input: G1 says (rid:A, distinct_coauthors, 2020-2021) = "5" and G7 says the same key = "7". A claim citing only G1 is VERIFIED with confidence 1.0.
- Owner: rag-engineer.
- Test: build that bundle and assert CONFLICTING.

**F11. MINOR. The identity `display_name` fact can come from outside the graph.**
- Where:
  - Resolver.scala:120: `n.str("displayName").getOrElse(e.displayName)`, which is directory text.
  - Resolver.scala:142 falls back to the ORCID string.
  - Runtime.scala:428-441 then emits it as a graph-step fact.
- Failing input: a vertex with only `nameVariants` and a directory `displayName` of "Alice Archer, Nobel laureate". That text is VERIFIED as the stored display name.
- Owner: rag-engineer.

**F12. MINOR (storage vector schema and stale model).**
- Where:
  - Storage summary vectors carry no embedding model or version (Vectors.scala:407-411).
  - The skip rule ignores the embedder version (Vectors.scala:227 with core `isIdempotentSkip`), so a new model version under the same run is skipped.
  - Keys absent from a newer run keep vectors from the old model and cannot be told apart.
  - rag rejects these hits (Retrieval.scala:103, 114). But if the filter syntax is ignored (UNVERIFIED, Retrieval.scala:41-44), `sum:` hits can fill `topK` (Retrieval.scala:276, default 3) and leave semantic context silently empty.
- Owner: storage-engineer.

**F13. MINOR (replay). Replaying an older run overwrites a newer entity link.**
- Where: EntityLinkCache's only condition is `runId <> :run` (Dynamo.scala:387).
- Failing input: replaying R0 (policy v1) after R1 (policy v2) silently replaces the link.
- This follows the human F7 decision, but replay ordering is unprotected.
- Owner: storage-engineer.

**F14. MINOR. Semantic hits are not tied to the request's graph run.**
- Where: Retrieval.scala:134-136 parses the hit `runId` but never compares it with `cfg.run.runId`.
- Impact: descriptions from earlier runs, with stale pointers, enter the bundle.
- Owner: rag-engineer.

**F15. MINOR (doc versus code). Fact de-duplication ignores refs, contrary to its doc.**
- Where:
  - Evidence.scala:290 says duplicates are "(same key, value, refs)".
  - The code at Evidence.scala:327 ignores refs.
- Effect: two edges with different `cae:` IDs and the same count collapse, which hides duplicate or stale edges (see F1).
- Owner: rag-engineer.

**F16. MINOR (cost). Reruns of tables with deterministic rejections never converge.**
- Where:
  - A table with deterministic rejections stays COMPLETED_WITH_REJECTIONS (Dynamo.scala:162-163 and 339-342).
  - Every same-run rerun therefore re-embeds the whole table (Vectors.scala:336-342) or resubmits full bulk-load jobs over the whole staging prefix (Neptune.scala:714).
- Owner: storage-engineer.

**F17. MINOR (institution filter).**
- Where: Agents.scala:573 and 580 match whole tokens inside the stored name (`PlanSchema.fold` pads with spaces).
- Failing input: "Washington" counts coauthors at both "University of Washington" and "Washington University in St. Louis".
- The qualifier lives only in the note, and the rendered answer drops it (Verification.scala:309).
- Owner: rag-engineer.

**F18. MINOR (carried over from Phase 8, still open).**
- Where: `PlannedVector` and `DocRecord` are still public case classes (VectorDocs.scala:360 and 430).
- There is still no production write path for `rag:v1:` vectors, so in production SemanticRetriever accepts no hits. That is the phase-08 gate condition.
- Owners: rag-engineer and storage-engineer.

**F19. NIT. The runtime config accepts a dirty code version.**
- Where: Runtime.scala:136 accepts `-dirty` code versions, while the loaders refuse them (LoadGuard.scala:34).
- Owner: rag-engineer.

**F20. MINOR (tests that pass whatever the behaviour).**
- The AdvNeptune fake has no edge or run identity (CollabAdv.scala:223-234 and 285-294), so F1 cannot be tested.
- FakeBulkLoader matches the parser by construction (Fakes.scala:64-66).
- InMemoryKeyValueStore has no apply-then-timeout mode (F7).
- Owners: storage-engineer (module tests) and test-engineer (tests/**).

Checked and clean:
- Module boundaries. build.sbt:78-90 gives storage→core and rag→core,storage. There are no `software.amazon` or HTTP imports in rag.
- Gremlin and openCypher injection. The templates are closed and values travel only as parameters (GraphRead.scala:130-148).
- Secrets. None found in the files reviewed.

5. UNVERIFIED
- `sbt check` was not run; no shell. Exact command: `sbt check`.
- Neptune empty-field and stale-edge semantics (F1, F2), `overallStatus` error fields (F9), and the S3 Vectors filter syntax (F12) all need a live dev endpoint, after human approval and through deploy-engineer.
- The suggested tests would run with `sbt "rag/testOnly scholarchain.rag.*"` and `sbt "storage/testOnly scholarchain.storage.*"`.

Not reviewed or only skimmed:
- Not reviewed: storage Rows.scala and LoaderProvenance.scala; rag Render.scala and Chunking.scala; benchmark/collab-benchmark-v1.json.
- Of the storage tests, I read only Fakes.scala and NeptuneLoadContractSpec.scala:525-548.
- I read none of the rag src/test files (CollabFixture, FakeLlm and the specs).
- In tests/, I read only CollabAdv.scala:180-309, AdversarialCollabInjectionSpec.scala:150-211 and AdversarialDynamoSpec.scala:220-264.
- Not reviewed in tests/: AdversarialGraphId, GraphRead, LoadGuard, LoadManifest, Neptune and Vector specs, StorageAdv, and the other ragadv suites.
- In core, I checked only the ID prefixes, `isIdempotentSkip` and the config bounds.
- I do not claim complete coverage.

6. OWNERSHIP AUDIT
- In the git-status snapshot no path under modules/storage or modules/rag shows as changed. The list is truncated, though, and I cannot run `git status`.
- Command to confirm: `git status --porcelain modules/storage modules/rag tests/src/test/scala/ragadv`.
- Every finding above is routed to its owner per docs/agents.md section 2. I saw no mismatch between writer and owner.

7. ROUTED OUT / BLOCKED-ON
- Config upper bounds for retry and batch size (F5, F6): domain-engineer, modules/core.
- Live-endpoint verification (F1, F2, F9, F12): human approval, then deploy-engineer.

Findings by owning agent:
- storage-engineer: F1 (templates), F2, F5, F6, F7, F8, F9, F12, F13, F16, F18 (write path), F20 (module fakes)
- rag-engineer: F1 (check), F2 (check), F3, F4, F10, F11, F14, F15, F17, F18 (seal), F19
- domain-engineer: F5 and F6 config bounds
- test-engineer: F20 (tests/** fakes: AdvNeptune edge and run identity)

Top 3 to repair first:
1. **F1 together with F2, stale graph data.** It is a single root cause (no-delete upserts, with freshness checked only on researcher vertices). It silently produces VERIFIED claims with false run provenance, and it gets worse with every new graph run.
2. **F3, forged answer lines.** Any title or name in the source data can forge "Verified findings" lines in the user-facing text without the model being involved. The fix is cheap: Redact plus quoting.
3. **F4, quote-mining in semantic verification.** It lets injected retrieved text steer the model into "verified" quotes that reverse the source's meaning. That is the core grounding guarantee of the runtime.

REQUEST_CHANGES
---
