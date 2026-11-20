# Phase 4: repair 02

The first code review (`review-report.md`, review 1) returned REQUEST-CHANGES with no blocking defect. Code items went to hadoop-engineer (this file); document items I fixed in `human-gate.md` and `test-report.md`. This file is a summary of hadoop-engineer's report, not a verbatim copy.

## Code findings and outcomes (hadoop-engineer, `modules/hadoop/**` only)

| # | Severity | Finding | Fix | Regression tests |
|---|---|---|---|---|
| M1 | MAJOR | Reducers buffered every value of a key with no cap (shared records, team reducer, exact-id groups) | Shared records stream through a bounded `TreeMap` (at most 16 variants; the 16 smallest are kept; evicted researcher variants are counted `conflict` and rejected; reject locators capped at 64). The team reducer is now a secondary-sort streaming reducer (`WorkGroupingComparator`), buffering at most `hadoop.team.maxSize` plus one mentions; an oversize team writes author-paper records and contexts as they arrive. Exact-id groups stream through `GroupAcc`; members are capped at `maxRecordBytes / 128` (8192 at the provisional value), the group is marked `conflict`, a new `oversize_group` counter and a `reports` line are written | `RepairBoundedSpec` (5 tests) |
| M3 | MAJOR | A split that starts inside CDATA or a comment of an uncompressed XML file could silently fabricate a record | All XML input formats are now non-splittable (`isSplitable=false`; the split-start code is removed) | "XML input is not splittable..." (split sizes 1000, 777, 13, both formats, 152 records read once); the old small-split test was removed because it tested the removed behaviour |
| m1 | MINOR | `rejected` was double-counted for a bad input line in job 3 | Counted once; identical copies of one bad line become `duplicate` | `RepairRejectSpec` (exact counters: input 3, schema_failure 1, rejected 1; orphan mention) |
| m2 | MINOR | Later-job rejects hard-coded `datasetId` "dblp" | New `DatasetOf.of(line)` reads the dataset from the line's provenance, else "unknown" | "m2: rejects of jobs 2, 3, 4 and 5 carry the dataset of the bad record" (openalex, crossref, no-provenance, orphan mention). No ORCID-origin bad-record test |
| m8 | MINOR | Inconsistent `rawSha256` across reject paths | New `Sentinel.rec(text, sha, size)` carries the SHA-256 of the original raw bytes; the ingest mapper uses it for normalizer-level rejects | "m8" tests for ISO-8859-1 and UTF-8 XML and for NDJSON lines (including a trailing CR) |
| m6 | MINOR | Any unknown child element started a new record | DBLP reader is depth-based: every direct child of the root is a record; inside a record only known record names start a new one. `DblpParser.NonRecordNames` removed. ORCID keeps name-based detection | `RepairReaderSpec` (2 tests) |
| nits | NIT | `"u0001"` literal (real bug, only a tie-break); literal schema versions; per-record XMLInputFactory | `"\u0001"`; `SchemaVersion` constants; one factory per thread | covered by existing tests; sample output unchanged |

## Document findings and outcomes (orchestrator)

| # | Finding | Outcome |
|---|---|---|
| M2 | test-report.md claimed the output-root provenance was "disclosed in the gate" but it was not | Disclosure 19 added to `human-gate.md`; the sentence in `test-report.md` now says so honestly. hadoop-engineer confirmed the cause (see below) |
| m3 | Gate wording on provisional researcher IDs was misleading ("hash of source, key and name") | Reworded in `human-gate.md` item 1: the ID is a per-source hash of the normalized name only; consequences stated |
| m4 | Blocking uses fewer inputs than the spec lists; not disclosed | Disclosure 18 |
| m5 | The local driver is local-filesystem only | Disclosure 20 |
| m7 | Dataset version in provenance is free text from the manifest | Disclosure 21 (a machine-readable key is a later task for dataset-engineer and hadoop-engineer) |
| m9 | Test counts in `test-report.md` were ambiguous | Explained with the raw lines (77 total, 77 succeeded, 2 pending: pending are counted inside "succeeded") |
| m10 | DTD named entities not exercised on the committed sample | Disclosure 22 |
| m11 and others | Logback Runtime scope; ASCII-compatible byte scan; manifest `VERIFIED` status with UNKNOWN details; `planned_s3_prefixes` placeholders | Disclosures 20 and 23; not changed |

## Output-root provenance finding (the cause of the changed hashes)

hadoop-engineer confirmed it by running the pipeline on the same inputs:
- Same root twice (`local-run7`): all 15 kinds equal after sort.
- A different root (`local-run6`): every kind differs.
- After removing `outputLocation` from the records, all 15 kinds are equal across roots, and equal to the previous final run `local-run4`. So the repairs changed no counts or content on the samples; the earlier hash change between `local-run3` and `local-run4` was the different root, not "-dirty" as `repair-01.md` guessed. That guess was wrong and has been corrected there.

Counters on the samples are unchanged by repair 02: duplicate 2028, conflict 0, rejected 0, emitted_pair 5355, emitted_candidate 22072, merged_candidate 14293, same_work_pair_skipped 482, no oversize counters. Maxima: team 20, pair expansion 190, block 30. `sbt hadoop/test`: 65 tests, 0 failed.

## Scale limits left and documented in scaladoc

- The ingest work-group reducer holds the records of one work across its source copies to choose the winning copy (bounded by one work, not by the corpus).
- An oversize team's record and ID set are as large as the team.
- Beyond 16 variants of one record or beyond the reject-locator cap, a counter can vary with input order.
- Deviations: oversize-team mention contexts now carry empty `coauthorSurnames`; job 3's map keys are composite secondary-sort keys (the partitioner still hashes the work ID).

## After repair 02: review 3

A third scoped read-only review (see `review-report.md`, Review 3) returned APPROVE with no blocking or major finding. It recommended one gate fix (state plainly what the manifest's `human_approval` field says; it is `ACCEPTED-AT-PHASE-3-GATE`, not `PENDING` as I had said), now disclosure 24 in `human-gate.md`, plus two nits (a stale line citation and a numbering gap), both fixed. It also judged the linked sample adequate for a prototype but too thin for an evaluation-grade gold set (now disclosure 32). It ran nothing, so test counts and frozen-file contents remain unverified by it.

## test-engineer part

test-engineer (tests/** only) converted the M3 pending test into the normal test "XML files are not split: tiny split sizes read the same records as no limit": with `mapreduce.input.fileinputformat.split.maxsize` 1, 50, 128 and 301 and with no limit, the works are exactly `x/split` and `x/split-after`, `evil/split` is never a work, counters are exact (input 2, accepted 2, rejected 0) and the sorted output per kind equals the no-limit baseline with `outputLocation` stripped. All earlier suites passed unchanged against the repaired code (rawSha256 expectations, job-3 counters, oversize-team cases).

New file `tests/src/test/scala/BoundedReducersSpec.scala` (11 tests, all pass):
- Oversize team (limit 3) with duplicate and conflicting positions plus orphan mentions: one author-paper per position, a team of 5 distinct ids, no pairs, report with `teamSize 5, limit 3, pairsNotEmitted 10`, counters oversize_team 1, duplicate 2, conflict 1, orphan_mention 2, rejected 2 (not double-counted). The small team still gives exactly one pair.
- Oversize-team mention contexts have empty `coauthorSurnames`; the small team's have one each.
- Exact-id group over the member cap (cap 4 at `maxRecordBytes` 512): six works with one DOI keep the first 4, `conflict=true`, `oversize_group=1`, reports line `keysSeen 6, membersKept 4, membersDropped 2, limit 4`.
- 20 variants of one ORCID researcher fed in descending order: the winner is `Name V00`, the other 19 are `duplicate_conflict` rejects of dataset orcid, `conflict=19`; nothing dropped silently.
- Unknown child elements inside a DBLP record no longer break it; a root-level unknown element is still exactly one `unsupported_record_type` reject.
- A bad OpenAlex line in jobs 2, 3, 4 and 5: one reject each, `datasetId` openalex, `rawSha256` equal to the SHA-256 of the line, `rejected` counted once.

Still open: the attribute-CDATA finding (`note="<![CDATA["`) is unchanged by the depth-based reader and stays the single deliberate pending test (loud: one `malformed_input` reject, and the rest of the file is lost; the input is not well-formed XML and cannot occur in DBLP).

Not exercised, per test-engineer: eviction ordering in the exact-id group beyond "first 4 kept", the 16-value cap on the `e` side, the 64-locator reject cap, compressed XML input, and memory boundedness itself (only observable consequences were tested).

Final bare `sbt check`: exit 0, core 280, hadoop 65, `tests` 89 run, 88 passed, 1 pending, 0 failed (details in `test-report.md`).
