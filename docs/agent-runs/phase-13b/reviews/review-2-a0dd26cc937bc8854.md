# Review 2: code-reviewer a0dd26cc937bc8854

- Agent id: a0dd26cc937bc8854
- Agent type: code-reviewer
- Task description (meta.json): Review rag storage bridges
- Start time (first prompt, UTC): 2026-11-27T09:46:12.854Z
- Final report time (UTC): 2026-11-27T10:06:16.663Z
- Commit(s) named in prompt: HEAD 3ca528f
- Round reviewed (as stated in prompt): Batch 2 - modules/rag StorageBridges (uncommitted, HEAD 3ca528f). The final message is the re-review sent as a follow-up at 10:04:58Z (see Earlier rounds for the first review)
- Number of returned reports (SubagentHandback calls): 2
- Source: subagents/agent-a0dd26cc937bc8854.jsonl, last SubagentHandback message

## Prompt, first 40 lines (verbatim)

> Review ScholarChain uncommitted changes in modules/rag (repo root C:\Users\kalvi\scholarchain, HEAD 3ca528f): new `modules/rag/src/main/scala/StorageBridges.scala`, new `modules/rag/src/test/scala/StorageBridgesSpec.scala`, comment changes in `modules/rag/src/main/scala/RuntimePorts.scala`. A full `sbt check` passed on exactly this content (2,120 tests, 0 failed). Out of scope: CLAUDE.md / docs/agents.md (constitutional drafts pending human ratification), infra/**, scripts/**, docs/**.
> 
> Intent: production bridges from rag ports to storage — `DynamoAuditSink(store: DynamoAuditStore) extends AuditSink` (audit ID "rag:"+requestId; payload = record.json; pre-checks requestId/answerSha256/status consistency; store semantics: conditional put, identical re-persist OK, conflicting payload → ConditionFailed Left, other failures Left; runtime then refuses with audit_failed) with `fromSettings`/`fromConfig` via `ConfigLoader.auditTable`; and `GraphResearcherDirectory(reader, runId, rowLimit) extends ResearcherDirectory` via `ResearcherNames.lookup` (fixed template, name as parameter; sourceIds empty, resolutionConfidence None, pair counts 0 because the name index lacks them; fails on stale/invalid rows, possible truncation, bad input, store failure). Module rule: rag may depend on core and storage, never HTTP transport.
> 
> Review for: correctness; fail-open paths (an answer delivered without a durable audit entry; a partial/truncated researcher list treated as complete; an audit overwrite); provenance/evidence rules; boundary violations; tests that would pass without the change; and assess the design consequence the author flagged — with sourceIds/confidence/pair counts empty, the resolver's two Ambiguous rules (conflicting ER pairs, confidence below minimum) can never fire. Say whether that makes a single-match resolution unsafe (fail-open) and what severity it deserves. Severity labels BLOCKING / MAJOR / MINOR / NIT, file:line evidence, final verdict. Be concise.

## Final returned message (verbatim)

<!-- BEGIN VERBATIM -->
1. **STATUS:** COMPLETE

2. **REQUEST:** Re-review of fixes for F1–F6 in the uncommitted working tree on HEAD 3ca528f. rag-engineer changed StorageBridges, RuntimePorts, Resolver, Evidence and Runtime, plus the specs. storage-engineer changed GraphRead.scala and ResearcherNameSpec.scala.

3. **VERDICT:** APPROVE-RECOMMENDED, on condition that the full `sbt check` now running passes on this exact content. All six findings are closed and I found no regression that fails open. The residuals below are MINOR or NIT, but R1 decides whether the resolver works at all in production. The human decides.

4. **FINDINGS**

**Closure of F1–F6**

| ID | Status | Evidence |
|---|---|---|
| F1 | CLOSED | See details below. |
| F2 | CLOSED | The constructor is private (`StorageBridges.scala:128`). The only factory builds the reader and the row limit from the same `NeptuneSettings` (`:171-181`). |
| F3 | CLOSED | `GraphRead.scala:262-274` applies the row limit to raw rows and counts non-object rows. `:322` adds them to `invalid`. So `seen` in `StorageBridges.scala:139` now equals the raw row count. Test: `ResearcherNameSpec.scala:137-145`. |
| F4 | CLOSED | Tests at `StorageBridgesSpec.scala:286, 299, 308, 324, 341`. Each would fail against the pre-fix code: the old `0L` defaults resolve instead of returning Ambiguous, and the old text says "0" instead of "not recorded". |
| F5 | CLOSED | Scaladoc updated at `StorageBridges.scala:107-114` and `Resolver.scala:53-60`. |
| F6 | CLOSED | `StorageBridges.scala:51-66` serialises once, checks the re-parsed text, and stores that same text. |

**F1 details**
- Pair counts are `Option[Long]` end to end: `RuntimePorts.scala:73-75`, `Resolver.scala:16-17`, `Evidence.scala:118`.
- The bridge returns `None` for the counts (`StorageBridges.scala:156-165`).
- The resolver takes the counts from the confirmed vertex (`Resolver.scala:114-126, 157-158`). A malformed vertex value makes the count `None`. It never becomes 0.
- An unknown conflict count makes the result Ambiguous (`Resolver.scala:244`, `forall(_ > 0)`).
- An unknown unresolved count adds an `identity_uncertain` gap (`Runtime.scala:443-448`).
- All rendering uses `fold("not recorded")`: `Runtime.scala:439, 803, 814-815`, and JSON null at `Resolver.scala:27-28`.
- I grepped `modules/rag` for `getOrElse(0`, `fold(0` and `.get` on the counts. Nothing treats an unknown count as 0.

**Regression checks**
- **ORCID path:** `resolveOrcid` passes `None` (`Resolver.scala:172-181`), then `context` reads the counts from the vertex. An unknown unresolved count adds the gap. That behaviour is correct. The conflict rule is not applied here; see R3.
- **Row-limit change:** the limit is now applied before non-object rows are filtered out, not after. A caller can only receive the same or fewer object rows. Neptune already returns at most `$limit` rows, so the real effect is close to nil. This is not a regression.
- **Malformed counts:** a malformed unresolved count becomes `None`, which adds the gap and still answers. A malformed conflict count becomes `None`, which returns Ambiguous. Both fail closed.

**Residuals**

**R1. MINOR (UNVERIFIED). Production availability depends on vertex properties that nothing here proves exist.** Owner: storage-engineer, with dataset/spark to confirm the load manifest.
- Every single-name match now returns Ambiguous unless the Researcher vertex actually carries `conflictPairCount`.
- The planner loads every table column as a typed vertex property (`Neptune.scala:152-158, 222-236`, with `Long` from `:52`). Spark computes the counts (`Canonical.scala:291-293`).
- I could not confirm that the load manifest for `nodes_researcher` declares these columns. If it does not, the system fails closed, but the resolver can never confirm anyone by name alone.

**R2. MINOR. A stale count from an earlier run could be read as current.** Owner: storage-engineer (vertex files), then rag-engineer (the read).
- Pair counts are trusted under the vertex-level `loadRunId` only. Unlike metrics (C-F2), they carry no per-property stamp. The vertex files write per-property stamps only for `normalizedName` (`Neptune.scala:223-235`).
- A later load whose export drops or empties a count column leaves the old Neptune value in place while the vertex `loadRunId` advances. A stale lower count (for example 0) would then be read as current, which fails open.
- Today Spark coalesces the counts to 0 (`Canonical.scala:292-293`), so this is latent.
- The test fixture gives the counts per-property stamps (`CollabFixture.scala:237-240`) that production files do not have, so the fixture cannot show this gap.
- Fix: stamp the pair-count properties per run, or have the planner refuse a Researcher table without these columns.

**R3. MINOR. An ORCID in the question skips the conflict rule.** Design decision for the human; owner rag-engineer.
- `name_and_orcid_in_question` (`Resolver.scala:230`) and `orcid_in_question` (`:182`) resolve even when the vertex records a known `conflictPairCount > 0`.
- This was true before the fixes too, and an ORCID is arguably authoritative. But entity resolution can still have merged non-ORCID mentions into an ORCID cluster.
- Decide whether a known conflict count should at least add a gap on these paths.

**R4. MINOR. The low-confidence rule cannot fire in production.** Owner: rag-engineer (documentation); data owner entity-resolution-engineer.
- Nothing produces a `resolutionConfidence` column: no Spark export and no name-template column. So `confidenceTooLow` (`Resolver.scala:108-109, 252`) can never fire in production.
- Unknown confidence is shown honestly as "not recorded", but it is not treated as the worst case, unlike the conflict count.
- That is acceptable only if the human accepts it, because treating unknown confidence as Ambiguous would make every name ambiguous. Record it as a known limitation in the phase gate.

**R5. NIT. The default `readCounted` counts nothing.** Owner: storage-engineer.
- `GraphReader.readCounted` reports `nonObject = 0` by default (`GraphRead.scala:220-224`). Any `GraphReader` other than `ReadOnlyGraphReader` would silently drop non-object rows.
- It cannot be reached through the directory now that F2 is fixed.
- Fix: make the method abstract, or document that only `ReadOnlyGraphReader` is supported.

5. **UNVERIFIED**
- I did not see the `sbt check` result for this content. To verify: `bash .claude/hooks/verify-tests-ran.sh run` from the repo root, then check the marker. I also did not read the diffs of `CollabRepairSpec` and `CollabRuntimeSpec` line by line to rule out weakened assertions. To check: `git diff -- modules/rag/src/test/scala/CollabRepairSpec.scala modules/rag/src/test/scala/CollabRuntimeSpec.scala`.
- For R1, whether the `nodes_researcher` load manifest declares `unresolvedPairCount` and `conflictPairCount` with type Long. To check: Grep `datasets/**` and the spark export manifest for those column names. A live check on dev, `MATCH (r:Researcher) RETURN keys(r) LIMIT 1`, needs human approval.

6. **OWNERSHIP AUDIT** (the writers named are as you stated them; I could not verify them with my tools)

| Paths | Writer | Owner | Result |
|---|---|---|---|
| `modules/rag/src/main/scala/{StorageBridges,RuntimePorts,Resolver,Evidence,Runtime}.scala` | rag-engineer | rag-engineer | OK |
| `modules/rag/src/test/scala/{StorageBridgesSpec,CollabFixture,CollabRepairSpec,CollabRuntimeSpec}.scala` | rag-engineer | rag-engineer (module test tree, section 3) | OK |
| `modules/storage/src/main/scala/GraphRead.scala`, `modules/storage/src/test/scala/ResearcherNameSpec.scala` | storage-engineer | storage-engineer | OK |

No mismatches.

7. **ROUTED OUT / BLOCKED-ON**
- R1, R2 and R5 go to storage-engineer.
- The R1 manifest check goes to dataset-engineer or spark-engineer.
- R3 and R4 are human decisions; rag-engineer documents the outcome.
- Nothing is blocked.
<!-- END VERBATIM -->

## Earlier rounds in the same agent (verbatim, chronological)

### Returned report, 2026-11-27T09:47:45.021Z (verbatim)

<!-- BEGIN VERBATIM -->
1. **STATUS:** COMPLETE

2. **REQUEST:** Uncommitted modules/rag changes at HEAD 3ca528f: new `modules/rag/src/main/scala/StorageBridges.scala`, new `modules/rag/src/test/scala/StorageBridgesSpec.scala`, and comment edits in `modules/rag/src/main/scala/RuntimePorts.scala`.

3. **VERDICT:** CHANGES-REQUIRED. This is a recommendation only; the human decides.

The audit sink holds up. I found no fail-open path in it. The directory's stale, invalid and truncation handling also fails closed. The one real problem is F1: the identity-safety rules can never fire, and the answer states a pair count that nobody measured.

4. **FINDINGS**

**F1. MAJOR. The production directory turns off all three entity-resolution safety signals and states a made-up "0".** Owner: rag-engineer.
- **Where:** `StorageBridges.scala:133-142` hard-codes `Nil, None, 0L, 0L`.
- **What it disables:**
  - `Resolver.scala:213-224`: the two Ambiguous rules (conflicting pairs, confidence below minimum).
  - `Runtime.scala:443-449`: the `identity_uncertain` gap, which keys on `unresolvedPairCount > 0`. The author's note left this one out, so three checks are dead, not two.
- **Is a single match unsafe?** Partly. The resolver still confirms each candidate against the graph vertex's own name (`Resolver.scala:82-85, 177`), so it can't pick a vertex that lacks the asked name. But an identity that entity resolution flagged as conflicting or unresolved now resolves silently as `unique_name_match`, with no caveat. Those flags mean ER may have merged two people. That is fail-open against the resolver's documented contract (`Resolver.scala:53-54`).
- **Provenance problem:** `Runtime.scala:439` writes "unresolved mention pairs 0" into the identity fact. That is a value never measured, presented as a measurement, which the provenance rule in CLAUDE.md forbids. So the bridge comment "nothing is invented" (`StorageBridges.scala:93-95`) is wrong for the two counts. Confidence is honest: `None` renders as "not recorded".
- **Severity:** MAJOR, not BLOCKING, because there is no live deployment and the name-on-vertex check still holds. It should gate live use of the graph-backed resolver.
- **Fix is feasible:** the data exists. The Spark `nodes_researcher` export computes `unresolvedPairCount` and `conflictPairCount` per researcher (`modules/spark/src/main/scala/Canonical.scala:291-293`). The resolver already reads the whole vertex (`ResearcherById` returns `r`).
- **Recommended fix:**
  - Take the counts from the vertex props (`NodeView`) in `Resolver.context`.
  - Where they are missing, treat them as unknown, not 0. Either make the counts `Option[Long]`, or turn "unknown" into an Ambiguous result or an `identity_uncertain` gap.
  - Render "not recorded" instead of 0.
  - Add a feature test: a single match whose vertex has `conflictPairCount > 0` must come back Ambiguous through `GraphResearcherDirectory`.
  - Whether the Neptune loader actually carries those columns onto the vertex is unverified (see the UNVERIFIED list below).

**F2. MINOR. The truncation guard trusts a row limit the caller passes in.** Owner: rag-engineer.
- **Where:** `StorageBridges.scala:105, 123`.
- **Problem:** the public constructor `GraphResearcherDirectory(reader, runId, rowLimit)` takes `rowLimit` separately from the reader's real limit. If a caller passes a value above the reader's actual `resultRowLimit`, the `seen >= rowLimit` check is skipped, and a list cut short by the reader comes back as if it were complete.
- **Fix:** make the primary constructor private and keep only the `NeptuneSettings` factory, or have it read the limit from the reader.

**F3. MINOR. Non-object rows are dropped without being counted.** Owner: storage-engineer.
- **Where:** `modules/storage/src/main/scala/GraphRead.scala:250`.
- **Problem:** the reader keeps only `ujson.Obj` rows and silently drops anything else. Those rows count as neither stale nor invalid. So `seen` in `StorageBridges.scala:116` can undercount, and a partial list could slip past both the "any refused row" guard and the truncation guard.
- **Fix:** count non-object rows as invalid.

**F4. MINOR. Missing feature tests.** Owner: rag-engineer.
- No test shows that `rowLimit < limit` with `seen < rowLimit` (the list is not truncated) returns the list.
- No test pins the F1 behaviour (see the F1 fix).
- The existing tests do fail without the change: they need the new classes to compile, and their assertions are specific.

**F5. NIT. Documentation drift.** Owner: rag-engineer.
- **Where:** `RuntimePorts.scala:58-62`.
- **Problem:** this comment says a `DirectoryEntry` carries the source IDs, the confidence and the pair counts. The production adapter now supplies none of them. Fix the comment or the data (F1).

**F6. NIT. The body is checked and then serialised again.** Owner: rag-engineer.
- **Where:** `StorageBridges.scala:33-34`.
- **Problem:** `consistent()` checks the mutable `record.body`, then `record.json` serialises it again. A concurrent change to the body between the two calls would bypass the check.
- **Fix:** serialise once, then check the parsed copy or the same object.

**Checked, no finding:**
- **Audit overwrite:** every put is conditional `NotExists`. A conflicting write returns `ConditionFailed` and the first entry is kept. An identical write returns `SkippedIdentical`.
- **Unaudited release:** every `Left` or exception refuses the answer (`Runtime.scala:893-906`). The spec tests a conflict and a store outage end to end.
- **Retry:** a lost response followed by a retried put is read back and reported as identical. A runtime retry with the same request ID but a different body fails closed.
- **Stale or invalid name rows:** they fail the lookup closed (`StorageBridges.scala:117-122`). Note the availability cost: a leftover stale `normalizedName` stamp blocks every lookup of that name until the graph is reloaded.
- **Module boundaries:** imports are `scholarchain.core` and `scholarchain.storage` only, plus ujson. There is no HTTP and no services import.
- **Query injection:** the closed template takes the name as a parameter.
- **Secrets:** no secrets anywhere. Fixtures use the placeholder table name `example-audit`.

5. **UNVERIFIED**
- I took the reported `sbt check` pass (2,120 tests, 0 failed) on trust. To verify: `bash .claude/hooks/verify-tests-ran.sh run` from the repo root.
- Whether the Neptune bulk-load files carry `unresolvedPairCount` and `conflictPairCount` as Researcher vertex properties, which the F1 fix depends on. To verify: Grep `modules/storage/src/main/scala/Neptune.scala` and the Phase 6 `nodes_researcher` load schema for those columns. A live check would be a read-only openCypher `MATCH (r:Researcher) RETURN keys(r) LIMIT 1` on dev, which needs human approval.
- That `build.sbt` gives rag no new dependency. To verify: `sbt "show rag/libraryDependencies" "show rag/internalDependencyClasspath"`.
- Who actually wrote these files. To verify: `git log`/`git blame` after commit, or the orchestrator's dispatch record.

6. **OWNERSHIP AUDIT**

All three changed paths are owned by rag-engineer under `modules/rag/**`. No mismatch, assuming rag-engineer wrote them, which I could not confirm.

| Path | Owner |
|---|---|
| `modules/rag/src/main/scala/StorageBridges.scala` (new) | rag-engineer |
| `modules/rag/src/test/scala/StorageBridgesSpec.scala` (new) | rag-engineer (in-module test, per section 3) |
| `modules/rag/src/main/scala/RuntimePorts.scala` (modified) | rag-engineer |

7. **ROUTED OUT / BLOCKED-ON**
- F3 goes to storage-engineer (`modules/storage/**`).
- If the F1 fix is done by widening the name template instead of reading the vertex, that also goes to storage-engineer.
- Out of scope as instructed and not reviewed: CLAUDE.md, docs/agents.md, infra/**, scripts/**, docs/**.
- Nothing is blocked.
- Tool note: the GitHub MCP server failed to connect (authorization header error), so I reviewed from local files only.
<!-- END VERBATIM -->

### Follow-up message to agent, 2026-11-27T10:04:58.784Z (verbatim)

<!-- BEGIN VERBATIM -->
The coordinator sent a message while you were working:
Re-review of your findings F1-F6 on the rag storage bridges. Fixes are in the working tree (uncommitted, read-only review; a full sbt check is running now on this exact content):
- rag (rag-engineer): StorageBridges.scala, RuntimePorts.scala, Resolver.scala, Evidence.scala, Runtime.scala; tests StorageBridgesSpec.scala, CollabFixture.scala, CollabRepairSpec.scala, CollabRuntimeSpec.scala. Claimed: pair counts Option[Long] end to end; resolver reads counts from the confirmed vertex (larger of directory/vertex wins; malformed -> unknown); unknown conflict count -> Ambiguous; unknown unresolved count -> identity_uncertain gap; "not recorded" rendering; ORCID path passes None; private primary constructor with single NeptuneSettings factory (F2); F4 tests at StorageBridgesSpec :286/:299/:308/:324/:341; F5 scaladoc; F6 serialise once.
- storage (storage-engineer, F3): GraphRead.scala GraphRows + readCounted (row limit now applies to raw rows), ResearcherNames.lookup counts non-object rows as invalid; ResearcherNameSpec new test.
Verify each finding is closed, look for regressions the fixes introduced (especially: any path where an unknown count is still rendered or treated as 0; ORCID path behaviour; the row-limit semantic change), and note residuals (no resolutionConfidence column; latent per-property run stamp gap on Researcher vertex files, Neptune.scala ~223-238). Same severity labels, file:line evidence, verdict.

Address this before completing your current task.
<!-- END VERBATIM -->

