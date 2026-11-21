# Phase 5: repair 01

The pre-labeling review (`review-report.md`) returned REQUEST-CHANGES with no blocker to labeling. The code findings went to entity-resolution-engineer, with a hard rule not to touch `modules/entity-resolution/gold/`. This file summarizes its report (not verbatim). Only `modules/entity-resolution/**` was edited. No second review has run.

## Frozen queue

sha256 before and after the repair, run by the agent and checked again by me afterwards with `sha256sum`: identical.
- `gold/review-queue-v1.csv` 22fd17ed232ae7bde5e681357008c27e11272c428b2baa1c22b4fe60aef33312
- `gold/review-queue-v1.md` 7f25537d498a47664a27fd247ad14e39896557b0b1f1f2a1c7eef924c791f0c4
- `gold/review-queue-v1.meta.json` c1b52acfc1b84a3a382f02653bca1f938e3bc9690560e1f0ec94067b84bdefc0

`QueueRunner` was never run against `gold/`. One regeneration, into a temporary directory with the same arguments, gave a byte-identical CSV and Markdown; only `meta.json` would differ, in the `inputRunDirs` lines (it would record `run-<hash>/<snapshot>/<kind>` instead of `local-run7/<kind>`). So none of the policy and cluster changes moves any pair, near-threshold flag, stratum or pair id.

## Findings and outcomes

| # | Finding | Fix | Tests |
|---|---|---|---|
| M1 | Lenient recall wrong (unresolved and conflict "same" rows not counted as true positives) and a test enforced the wrong 0.75 | `Metrics.lenient` counts same+unresolved and same+conflict as true positives; the test now expects precision 2/3 and recall 0.8 (hand derivation TP 4, FP 2, FN 1 in a comment) | `EvaluationSpec` |
| M2 | `Sensitivity.rethreshold` overwrote Conflict rows; TEST rows were re-thresholded even when thresholds were unchanged | Never rewrites a Conflict row; `EvalRunner.headlineRows` skips re-thresholding when the dev choice equals the configured thresholds | `RepairSpec` (2 tests) |
| M3 | Dev/test split not clustered by DOI group for cross-paper pairs | `GroupClusters.components` (union-find over work-group keys) in `Runners.scala`; `EvalRunner` uses it | `RepairSpec` (unit test and a raw-id test over three groups) |
| M4 | Overwrite guard failed open; BOM-prefixed header was unparseable | `GoldFile.parse` strips a UTF-8 BOM and accepts CRLF; `GoldFile.load` returns a clear `Left`; new `GoldGuard.check` allows only a missing, empty or provably unlabeled file; `QueueRunner.write` runs it first; `EvalRunner` prints a clear message and exits 2 on an unusable file | `RepairSpec` (BOM, CRLF, missing, wrong header, short rows, labeled, reviewer-only, garbage bytes, reordered header, a directory at the path; existing bytes untouched on refusal) |
| M5 | Cannot-link conflicts hid the original outcome | The original outcome is added as a reason code (`original_outcome_rejected`, `_conflict`, `_accepted`); outcomes and splitting unchanged; `ConflictKinds.authoritative`; local-run summary and `Metrics.conflictLine` report authoritative-ID conflicts and cannot-link-only conflicts separately, with a note that a wrongly relabeled "same" pair drops out of decided recall. Real run: authoritative researcher conflicts 7, work 10; cannot-link-only 10 | `ClusterSpec`, `EvaluationSpec` |
| M6 | Decision provenance did not record the Phase 4 inputs | `LocalEr` provenance now takes dataset id and version from the input records' own provenance (`crossref+dblp+openalex` and the combined version text; the synthetic ORCID dataset does not appear because no work or mention record carries it) and records `input.matchCandidate`, `input.work`, `input.mention`, `input.exactIdGroup` as relative `run-<hash>/<snapshot>/<kind>` names plus `sampleSha256`, `valuesFile`, `policyVersion`, `featureVersion`, `rulesVersion`. Dataset ids come from record provenance, not straight from the manifest (they agree with Phase 4, which derived them from the manifest) | `ClusterSpec` |
| m1 | Leakage scan was non-recursive and could be sidestepped by a second `package` line | Recursive scan; eval files are fixed by name (`Gold`, `Suggestion`, `Queue`, `Evaluation`, `Runners`); no matcher file may declare or mention the eval package; class-file scan kept | `LeakageSpec` |
| m3 | Position-alignment assumption unstated | Comment at the `same_group_different_position` rule in `Policy.scala` | (comment) |
| m4 | Adjudication timeout path untested and not cancelled; cache write failure aborted the run | Each call runs on its own daemon thread, timeout does `cancel(true)` and becomes abstain; a failed `cache.put` is a lost entry, not an abort | `AdjudicationSpec` (real timeout: 200 ms limit against a 5 s sleep, also asserts interruption; cache write failure) |
| m5 | Real-data `LocalEr` test could skip silently | Discovers directories (`SCHOLARCHAIN_ER_PHASE4_ROOT`, or the highest-numbered `../hadoop/target/local-run*`, and the smallest `run-*` per kind); prints a loud `*** SKIPPED` line when it skips. It did not skip in the final check | `ClusterSpec` |
| m8 | No caveat for the provisional values file | `config/README-PROVISIONAL.md` | (file) |
| m9/m10 | No sampling caveat in evaluation output; assistant/human agreement not reported | `Metrics.report` prints the stratification caveat and the assistant/human agreement rate (`Metrics.agreement`, new `EvalRow.assistant` field) | `EvaluationSpec` |
| nits | Unclosed `Files.list`/`Files.walk` streams | Closed in `Ndjson`, `LocalEr` and the tests | |

## Not fixed

- m7 (core `ResolutionDecision` validators looser than documented): domain-engineer, minor, left for the human.
- m9 for the frozen queue: the meta has no near-threshold counts, values-file name or run-hash segment. A generator change (counting `nearThreshold` pairs per stratum in `QueueGenerator.generate`) would add them but only by regenerating, which is forbidden after labeling starts.
- m11, m12 and the inaccurate numbers in `decisions-while-away.md`: corrected in `human-gate.md`; the decisions file itself was not edited.

## New caveat from the repair

`EvalRunner` now prints a WARNING when the largest connected component of DOI groups holds more than 60% of the rows. Because cross-paper pairs connect groups, the real clustered split can be very unbalanced (for example nearly all rows in one component, so one side almost empty); this is correct clustering but means the 50/50 target may not be reachable. It will show only once there are labels.

## Verification

`sbt fmt` and bare `sbt check` by the engineer: exit 0, "markTestRun: formatting, compilation and all tests passed". Totals reported by project: core 317, hadoop 65, entityResolution 108 (was 92), `tests` 89 run with 88 passed and 1 pending (the deliberate Phase 4 finding). I verified the three gold hashes and the file listing myself afterwards; I did not rerun `sbt check` after this repair.
