# Phase 11 Stage A orchestrator report

orchestrator (Claude Code main session), delivered 2026-11-24T11:19:46.127Z (UTC). Transcribed: extracted mechanically from the orchestrator's assistant message in the Phase 11 session transcript, and reproduced exactly between the rules below. The orchestrator wrote no file at the time. SHA-256 of the body (UTF-8, between the rules, excluding the newline after each rule): `0f6f7200110058fcf60d92ff467d00df2e6da6d1d6dd215c71bd0cba65dcc203`.

---
The full check has finished. It failed only on the 5 new defect tests. Here is the Stage A report. I have stopped before any repair.

# Phase 11 Stage A: adversarial tests and full repository review

**STATUS:** BLOCKED-ON the human. `sbt check` fails on 5 new tests that expose production defects. As instructed, they were left failing, so the Stop hook will keep refusing completion until you decide which repairs to run.

**Baseline:** HEAD `110031d` plus the staged Phase 10 changes (index tree `b7f088c4`). The Phase 12 Terraform is out of scope: `infra/` on main has only `.gitkeep`.

**Constraints honoured:** no AWS command, Terraform, or model call. No production code was changed. Nothing was committed, nothing under `.claude/` or `docs/agent-runs/` was touched, and only one sbt ran at a time.

## Tests

- **Files added:** 5 new files under `tests/src/test/scala/p11adv/`, 38 tests in total. All are untracked; no existing test was changed.
- **Full `sbt check`:** exit 1 after 1853 s. Log: `C:\Users\kalvi\AppData\Local\Temp\claude\34076d5e59219357\b1190b5a-062f-4d0f-be9a-dcc548b44dea\scratchpad\p11-checkA.log`, SHA-256 `ff87fbd6…a99e44`. Formatting and compilation passed.
  - Module totals: 374, 64, 400, 65, 73, 57, 128, rag 179 and services 111, all with 0 failed.
  - `tests` module: 461 passed, **5 failed**, 7 ignored, 2 pending. That is the Phase 10 count of 428 plus the 38 new tests.

The 5 failures are each a production defect:

| # | Owner | Failing test | Defect |
|---|---|---|---|
| D1 | domain-engineer | ConfigSpec "blank optional secret NAME…" | `secrets.llmSecretName: ""` is accepted as `Some("")`, so the bad value is caught only at runtime |
| D2 | rag-engineer | FaultSpec "one transient S3 Vectors throttle is retried" | `SemanticRetriever` never retries `vectors.query`: a single 429 drops all semantic context (calls = 1) |
| D3 | rag-engineer | FaultSpec "one transient query-embedding throttle…" | `embedder.embed` (and the S3 get) is not retried either |
| D4 | hadoop-engineer | XmlDoiSpec "'/>' inside a quoted attribute…" | `InputFormats.scala:229-234`: in `<article key="x/a" note="a/>b">`, record x/a is lost and becomes 3 bogus rejects |
| D5 | domain-engineer | XmlDoiSpec "percent-encoded doi.org URL joins…" | `Ids.scala:148-152`: `10.1002/x%3c1%3e` does not equal `10.1002/x<1>` |

D2 and D3 are fake-backed and UNVERIFIED against the real service, and so are all 10 FaultSpec tests and all 7 RuntimeSpec tests.

## Coverage by requirement

| Category | Status |
|---|---|
| 1 XML | Added 6 direct-parser XXE and entity-expansion tests, which pass. The existing ones would have passed with the protection removed. One new test fails (D4). |
| 2 Unicode and confusables | Added Latin, Cyrillic and Greek ID separation and full-width folding. Residual: no confusable-skeleton matching. |
| 3 DOI | Added the percent-encoding test (D5 fails). |
| 4 Reordered author lists | Added in-run reordering. Cross-source reordering is blocked (see below). |
| 5, 13, 14, 16, 19 | Existing coverage judged adequate; nothing added. |
| 6, 8, 9 (ER and Spark known-graph, over-merge, unresolved endpoints) | **BLOCKED-ON build-engineer.** `tests.dependsOn` lacks `entityResolution` and `sparkAnalytics`. Module-level Spark tests exist in GraphAlgosSpec. Reviewer items ER-1 and SP-1 have no test yet. |
| 7 Empty graphs | Added for the runtime. Spark is unreachable from `tests/`. |
| 10 Missing metadata | Added missing metrics. Missing institution is not covered. |
| 11 Stale model version | Added a fully consistent stale vector, which is rejected. |
| 12 Injection | Added title injection. No full-text chunk path exists, and abstracts are refused by the permission gate. |
| 15 and 17 (Neptune timeout, S3 Vectors throttle) | Added, fake-backed. D2 and D3 fail. |
| 18 Replay | Added a runtime replay test, which is deterministic. |
| 20 Redaction | Added: store-error detail never reaches the HTTP bodies. |
| 21 Config omissions | Added 11 tests (D1 fails). The `rag.*` and `services.*` keys still don't exist in core. |

## Review

Four read-only code-reviewers each covered one area. **All four returned REQUEST_CHANGES.** I re-read the quoted lines for 6 of the findings myself, and they match the files (the P11D-1 log check, C-F4, C-F3, C-F1, ER-1 and A-F1). There is no CRITICAL finding.

### MAJOR findings, by owner

- **entity-resolution-engineer**
  - **ER-1:** transitive over-merge. In `Resolve.scala:56-73`, "J. Smith" chains "John Smith" and "Jane Smith" into one cluster when no John–Jane pair was ever a candidate, which is common once Hadoop skips an oversize block.
  - **ER-2:** when a component is split, the "accepted" decisions stay and ORCID IDs are lost.
  - **ER-3:** evaluation scores pair decisions, not the output clusters, so the reported precision and recall cannot see ER-1 or ER-2.
- **spark-engineer**
  - **SP-1:** an unresolved slot such as Müller/Mueller inflates teamSize, c_r and edges, and no counter flags it (`Canonical.scala:312-320`, `CoauthorGraph.scala:149`).
- **storage-engineer and rag-engineer**
  - **C-F1:** stale coauthor edges from earlier graph runs are accepted as VERIFIED evidence. Only researcher vertices are checked against `loadRunId`, and the loader never deletes.
  - **C-F2:** per-window metrics from an earlier run survive on a vertex the current run re-stamped.
- **rag-engineer**
  - **C-F3:** raw stored titles and names are printed under "Verified findings". A title containing a newline can forge a verified line (`Verification.scala:309`).
  - **C-F4:** semantic verification accepts any substring of 8 or more characters, so "has never coauthored with X" verifies the claim "coauthored with X" (`Verification.scala:177`).
- **storage-engineer**
  - **C-F5:** after a failed batch, the vector put falls back to retrying every vector one at a time. Under throttling that can reach about 2,500 calls.
- **hadoop-engineer and dataset-engineer**
  - **A-F1:** provenance labels the synthetic ORCID sample with the version of the real ORCID Public Data File, gives both crossref and openalex samples the same version, and records no input sha256.
- **domain-engineer**
  - **A-F2:** core describes DynamoDB table names in two ways that contradict each other, and the prefix is reachable only through `deployment()`, which nothing in production calls.
  - **A-F3:** the Config gap is confirmed and wider than recorded:
    - `deployment()` and `RuntimeModels.fromDeployment` have no production caller.
    - `storage.vectorIndex` is required, but nothing reads it.
    - services bypasses the core config.
- **orchestrator and the human**
  - **P11D-1 (confirmed):** `.gitignore` excludes the Phase 10 gate's raw logs (`check3.log`, `check4.log`, `keepalive-20.log`) and none of them is staged. Committing now would leave the gate's evidence out. The fix is `git add -f docs/agent-runs/phase-10/logs/*.log`.

### MINOR and NIT findings, by owner

- **storage-engineer:** retry with no backoff cap or deadline; an ambiguous write reported as a conflict; an unrecorded Neptune load ID; load error counts ignored; no model version on summary vectors; replay order unprotected; reruns re-embed everything.
- **rag-engineer:**
  - uncited conflicting facts are ignored, and the display name can come from outside the graph;
  - semantic hits are not tied to the request's run, and the dedup code contradicts its doc;
  - the institution token filter is too loose, and `-dirty` code versions are accepted.
- **entity-resolution-engineer:** records and pairs dropped without counters; groups of more than 200 handled inconsistently; candidate generation that is O(n²·m²); adjudication prompt injection, which needs your approval before any live adjudicator; a fixed output location; ClusterSpec's real-data test skipped silently.
- **spark-engineer:** summaries overstate distinct coauthors; raw names in summary text; silent null filtering; checkpoint and k-core cost; an NPE on an empty window; absolute paths in provenance.
- **hadoop-engineer:**
  - integer overflow at `maxRecordBytes ≥ 32M`;
  - no pinned StAX implementation;
  - reject output that depends on value order, and an unbounded work-group buffer;
  - an `outputLocation` that never exists, and `-dirty` misses untracked files;
  - smaller items: a `person` record comment, and the `featureVersion` label.
- **domain-engineer:** unknown `SCHOLARCHAIN_*` environment variables are ignored; the dblp venue-ID formula is not one-to-one; small config parsing inconsistencies.
- **service-engineer:**
  - P11D-2: unusual Transfer-Encoding values are not refused, a smuggling risk that needs a valid token;
  - P11D-5: the in-memory stores are bounded by count, not bytes;
  - P11D-6: cursor offset overflow;
  - P11D-8: the TTL can expire an in-progress idempotency key.
- **build-engineer:** `.gitignore` re-includes `.env.example` and has no `*.tfvars`/`*.pem`/`*.key` patterns; the contract suites may run twice; stale `build.sbt` comments; an unused dependency.
- **dataset-engineer:** the sampler's "never stored" comment is wrong.
- **factory-engineer and the human:**
  - P11D-3: `git checkout *` is allowed without a prompt in `settings.local.json` and nothing guards it, so it can wipe staged Phase 10 work;
  - P11D-9: `docs/agent-runs/**` has no ratified owner (sections 3 to 10 of docs/agents.md are unratified).
- **Gate documents:** Phase 10 says reads "retry 3 times" (really 3 calls, so 2 retries); `check4.log` has no `exit=` line; the Phase 9 status line still reads "AWAITING".

### Not reviewed, or only skimmed

Every reviewer listed its gaps. The main ones:

- **Not read:** most module `src/test` bodies (rag tests entirely, most ER, Spark and services specs); storage `Rows.scala` and `LoaderProvenance.scala`; rag `Render.scala` and `Chunking.scala`; ER `Suggestion.scala`; parts of the hadoop normalizers; core `GraphIds.scala`, `Records.scala` 160-570 and `ResolutionRecords.scala`; most dataset scripts; the benchmark JSON; the hook scripts other than parts of `guard-dangerous.sh`; `.mcp.json`.
- **Only skimmed:** the baseline tests in `tests/` (CrossCutting, Fixtures and most svcadv and ragadv specs).
- **Not reviewed at all:** the new p11adv tests have not had a reviewer pass for weak tests.

**Coverage is not complete.**

## Recommended repair order (you decide)

1. **P11D-1:** stage the Phase 10 logs. It is one command, needs no sbt run, and without it the evidence is lost for good.
2. **rag-engineer:** C-F3, C-F4, D2 and D3. One module, one full check, and it fixes grounding and output-integrity holes.
3. **C-F1 and C-F2, stale graph data.** storage-engineer first, then rag-engineer.
4. **ER-1, ER-2 and ER-3** (entity-resolution-engineer), plus a build-engineer change adding `entityResolution` and `sparkAnalytics` to `tests.dependsOn`, which needs your approval as in Phase 10, so the over-merge tests can be written.
5. **domain-engineer:** A-F2, A-F3, D1 and D5 in one pass. D5 changes a frozen ID formula, so it needs versioning.
6. **hadoop-engineer and dataset-engineer:** A-F1 and D4.

Decisions only you can make:
- staging the logs;
- the `tests.dependsOn` change;
- the `settings.local.json` git-checkout allow;
- whether the MINORs and NITs are repaired now or recorded as residuals.

The full reviewer and test-engineer reports are in the session transcript and have not been filed. I can transcribe them into `docs/agent-runs/phase-11/` when you say so.
---
