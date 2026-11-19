# Phase 3 human gate: dataset manifest, data contracts and core configuration

Reviewer: Kalvin Pham
Date prepared: 2026-11-19
Status: ACCEPTED WITH CONDITIONS (signed 2026-11-19). Phase 3 commit: 74756980fdb05cc7152e33d5d5f84f485c5ffe7c.

## Decision requested

Accept the Phase 3 deliverables so Phase 4 (Hadoop MapReduce pipeline) can start:

- `datasets/`: manifest, bounded sampling scripts, manifest validator, three real samples (DBLP, OpenAlex, Crossref), schema notes for four sources.
- `modules/core`: immutable domain records, enums, stable ID functions, validation, uPickle serialization, a layered configuration loader, and frozen wire-format contract tests (185 tests).
- One `.gitignore` line for `datasets/local-untracked/` (build-engineer).

Decision: ACCEPT WITH CONDITIONS (conditions: the Carry into Phase 4 items, and the unresolved dataset questions, are settled before the phases that need them)

## Evidence

- Agent reports: `docs/agent-runs/phase-03/agent-report.md` (dataset-engineer: BLOCKED-ON human for source approval, work done; domain-engineer: COMPLETE).
- Repair record: `docs/agent-runs/phase-03/repair-01.md`.
- Code review: `docs/agent-runs/phase-03/review-report.md`. Review 1 returned REQUEST-CHANGES (one MAJOR, rest MINOR/NIT). After repair, Review 2 returned APPROVE.
- Prompt: `docs/agent-runs/phase-03/prompt.md`. It was saved after the run, not before it, and holds the exact Phase 3 message extracted from the session transcript.
- Tests and checks: `docs/agent-runs/phase-03/test-report.md`. `sbt fmt` then `sbt check` passed with 185 tests, 0 failed; manifest validation PASS (0 errors); spot-check of license, snapshot and URL claims against official sources found no mismatch.

## Disclosures

1. **Data source approval is still PENDING.** The manifest records `human_approval: PENDING`. The Phase 3 request named DBLP, OpenAlex, Crossref and ORCID as the default set, but adding a data source and its license is an escalation and no explicit approval is recorded. The committed samples are provisional until you approve. Accepting this gate would count as that approval.
2. **ORCID is UNVERIFIED.** The ORCID Public Data File is CC0 (checked against the ORCID policy page and figshare), but the terms for Public API output are UNKNOWN: the public client terms grant a limited non-commercial license and do not name CC0. No ORCID sample is committed. One record of ORCID's fictitious demonstration account is held locally under `datasets/local-untracked/`, which is git-ignored (`.gitignore:27`). It must never be committed.
3. **Crossref has no formal license.** Its REST API page says almost none of the metadata is subject to copyright and may be used for any purpose, and that some abstracts may be copyrighted. The sampler excludes abstracts. The size of the Crossref public data file is UNKNOWN (the page returned 404).
4. **Scripts are dry-run by default and were fetched only once.** Each `sample-*.sh` prints a plan unless `--fetch` is passed, and enforces byte caps. Real bounded fetches were run once each before review. After the repair, the DBLP download path (`curl | head -c`, tolerance of curl exit 23, final-size check) was only syntax-checked and dry-run, not exercised by a real fetch. Scripts must be run from the repository root because the guard hook rejects variable-path `source`.
5. **The DBLP sample is not representative.** It is a non-random prefix of the dump: 989 `incollection` records (encyclopedia chapters) plus 2 books, no articles or inproceedings, and no DOI overlap with the OpenAlex or Crossref samples. Fixtures for coauthorship or cross-source linking need a larger or targeted DBLP subset, which you would have to choose. The head of the dump can also change when dblp rebuilds it, so the sample is reproducible only through its recorded sha256.
6. **The DBLP byte cap is a pre-normalization cap.** The recorded 400000 applies to the stream before newline and closing-tag insertion; the committed file is 400907 bytes, within the 500000 per-sample budget. This was documented rather than the sample regenerated (review finding 2).
7. **Real-person data in samples and fixtures.** The DBLP sample contains 89 ORCID iD attributes and author names for real researchers; the OpenAlex sample also contains ORCID iDs. The frozen test fixtures reuse one real name and one real ORCID iD across about 14 files. All are CC0 metadata already in the committed DBLP sample, but this sits uneasily with the ORCID policy's privacy language (review finding 8, left unchanged). Changing frozen fixtures is a breaking-contract change. Your call whether to accept it.
8. **Review finding 7 left unchanged.** `MissingProvenance` is detected by matching the word "provenance" in uPickle's error message. A uPickle upgrade could change that message. The 20 per-record "rejects missing provenance" tests would catch it.
9. **Other review items left open.** Config file-layer values are not trimmed while env and override values are (override trimming was added in the repair, a small behaviour change); `Venue.issns` and `Institution.rorId` are not format-validated; the DBLP dry-run text mentions `--max-filesize`, which that script no longer uses.
10. **Policy numbers are not chosen.** Graph window, match thresholds and bridge parameters (maxHops, minScore) are required configuration with no default. No numbers were invented. You, or a later phase, must supply them in an environment file or environment variables.
11. **Run ID is deterministic over a stored random nonce.** `RunManifest.runNonce` is a random UUID v4; the run ID is a hash of the manifest content including it. Two runs with identical inputs get different IDs. Say so if you expected a purely input-derived ID.
12. **Cross-source linkage is unresolved.** A paper in both DBLP and OpenAlex gets two different work IDs (one per authoritative source). Linking them is an entity-resolution matter. DBLP has no stable person ID in the sample, so non-ORCID researchers get `rid:sc:` hash IDs from source key and name. Provenance carries a single dataset ID and version; jobs that combine several datasets would need a contract change. Only 89 of 1010 DBLP author elements carry an ORCID.
13. **No library was added for HOCON or YAML.** The configuration loader reads versioned JSON files with environment variables on top, using the already pinned uPickle. Precedence, lowest to highest: classpath defaults < environment file (`SCHOLARCHAIN_CONFIG_FILE`) < `SCHOLARCHAIN_*` environment variables < explicit overrides.
14. **Ownership.** Each agent wrote only its own paths: dataset-engineer in `datasets/**`, domain-engineer in `modules/core/**`, build-engineer in `.gitignore` for one line (the added lines are a comment and `datasets/local-untracked/`, so the local ORCID demo record can never be staged; checked with `git diff .gitignore`). dataset-engineer and the reviewer could not edit `.gitignore`, so that one line was routed to build-engineer. The evidence files in `docs/agent-runs/phase-03/` were written outside documentation-engineer at the human's direction. The two `.gitkeep` files in `modules/core` were deleted by domain-engineer because real files now sit there. No exception to the one-owner rule beyond the evidence files.
15. **Stop-hook 9-block cap.** The Stop hook can block completion only a limited number of times (9, per the Phase 1 record) and has no BLOCKED-ON exit. During this phase the hook blocked once after a run piped through `tail` was not recognised as the bare `sbt check`; a bare run then recorded the marker.
16. **Stale-environment items.** Docker, uv and the AWS CLI are still not installed. Nothing in this phase needed them. The format-scala hook prints "scalafmt CLI not on PATH" after each edit; `sbt fmt` does the formatting.
17. **Local-only locale test.** The new tr-TR locale test is safe only because test suites run sequentially in the forked JVM. If forked parallelism is enabled later, it needs a lock (build-engineer to be told).
18. **Not verified.** Full-corpus sizes (DBLP about 1.1 GB, OpenAlex about 745 GB, ORCID about 582 GB) were read from official pages, not downloaded, and none should be fetched without an approved size and cost estimate. The published DBLP md5 was not verified locally. The OpenAlex snapshot release identifier and cadence, the DBLP release cadence, the subset rule for full runs and the manifest's own commit hash are UNKNOWN in the manifest, each with a note.

## Unresolved dataset questions

- Which DBLP subset (articles and inproceedings, coauthorship-rich) should serve as test and development data?
- Do you approve the four sources and the Crossref and ORCID license positions above?
- Should ORCID API output ever be committed, or only the Public Data File used?
- Should work IDs be unified across DBLP, OpenAlex and Crossref, and where (entity resolution)?
- Should Provenance support multiple input datasets?
- What are the graph window, thresholds and bridge parameters?

## Carry into Phase 4

- Step 0 should be a dataset-engineer task: pick a DBLP subset (articles and inproceedings, by venue and year), fetch the matching OpenAlex and Crossref records so the samples link by DOI, and make the first real fetch through the repaired DBLP download path.
- ORCID: the Public Data File is CC0 (spot-checked against the ORCID policy page and figshare, see `test-report.md`). Only API output terms are UNKNOWN. A later task can switch the ORCID entry to the Public Data File with a bounded sample, if feasible.
- Policy values (graph window, match thresholds, bridge parameters) need proposed values with reasons and your approval before Phases 5 and 6.

## Gate checklist

- [x] every record has provenance
- [x] wire-format contract tests pass
- [x] dataset manifest validation passes
- [x] sample scripts do not silently fetch large files
- [x] pair-ordering and time-window tests pass
- [x] no dataset license, identifier or source is invented

Signed: Kalvin Pham  Date: 2026-11-19
