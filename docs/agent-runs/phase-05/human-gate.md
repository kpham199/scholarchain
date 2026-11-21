# Phase 5 human gate: entity resolution (COMPLETE 2026-11-21: human labels applied, evaluation run, final review APPROVE; see "Final state" before the checklist)

Reviewer: Kalvin Pham
Date prepared: 2026-11-20
Status: SUPERSEDED BY "Final state (2026-11-21)" below. The text between here and that section is the history up to the 2026-11-20 hold; its statements that the gold set was unlabeled and that no evaluation had run were true then and are NOT true now.

## Decision requested

**UPDATE 2026-11-20 (second sample): the queue is now `modules/entity-resolution/gold/review-queue-v2.csv` (306 rows). The v1 files were deleted after GoldGuard proved no human cell was filled. Everything below that names `review-queue-v1` or "213 rows" describes the superseded v1 queue; the current facts are in the section "Queue v2 (current)" at the end of this file and in `second-sample.md`.**

I am asked to accept the Phase 5 deliverables so far, and to do the one thing only I can do: label `modules/entity-resolution/gold/review-queue-v2.csv` (v2 replaces v1).

- `modules/entity-resolution`: normalization, exact-identifier rules, features, a versioned scoring policy with separate accept, reject and unresolved thresholds, conflict detection, clusters, an LLM adjudication port with a fake test double, a local runner, a gold-set queue generator and evaluation code.
- `modules/core`: additive types (`ResolutionDecision`, `ResolvedCluster`, `AdjudicationTrace`, enums), `ResearcherId.fromCluster`, the entity-resolution configuration loader and its keys. The 30 earlier frozen files are unchanged.
- `docs/agent-runs/phase-05/decisions-while-away.md`: ten decisions taken for me while I was away.

Decision: ACCEPT WITH CONDITIONS

## What I have to do next

1. Open `modules/entity-resolution/gold/review-queue-v2.csv` in an editor (or read the generated `review-queue-v2.md`, then write in the CSV). It has 306 rows (242 researcher pairs, 64 work pairs, 239 logical units). (The v1 queue with 213 rows no longer exists.)
2. For every row I can judge, fill `human_label` with `same`, `different` or `unsure` (lower case), `human_reviewer` and `reviewed_on` (`YYYY-MM-DD`). Rows I leave blank are not used.
3. Tell Claude the labeling is done. It will run the verification (every labeled row has a reviewer and a date, and counts of labeled and unsure rows) and then STEP 4, the evaluation.
4. The `assistant_suggestion` and `assistant_rationale` columns are advice computed from the evidence alone. I may ignore them; they could anchor me.

## Evidence

- Prompt: `docs/agent-runs/phase-05/prompt.md`, saved before the run.
- Decisions taken for me: `docs/agent-runs/phase-05/decisions-while-away.md`.
- Agent reports: `docs/agent-runs/phase-05/agent-report.md`.
- Code review: `docs/agent-runs/phase-05/review-report.md` (pre-labeling review).
- Tests and checks: `docs/agent-runs/phase-05/test-report.md`.

## Review and what happened to it

The code reviewer ran a pre-labeling review and returned REQUEST-CHANGES, with no blocker to labeling. It confirmed that the queue is sound (213 rows, all human cells empty, no BOM, no matcher score, path, decision or stratum text), that clusters come from accepted edges only and conflicted components are never merged, that the LLM port abstains on any invalid output, and that no matcher source or class references gold or evaluation code. It also found real defects in the evaluation code and in decision visibility (M1 to M6 in `review-report.md`): the lenient-view recall is wrong and a test enforces the wrong value, sensitivity re-thresholding overwrites conflict rows, the dev/test split can put one DOI group on both sides, the queue generator's overwrite guard fails open when an editor saves the CSV with a BOM or a changed layout (a risk to my labels), plain probabilistic rejections inside an accepted component are reported as "conflicts", and decision provenance does not record the three Phase 4 run directories. I routed those to entity-resolution-engineer as repair 01 with a hard rule not to touch `gold/`. It fixed M1 to M6 and several minors (details and tests in `repair-01.md`) and added 16 tests (108 in the module). The three queue files are byte-identical before and after (I checked their sha256 myself), and a regeneration into a temporary directory gave a byte-identical CSV and Markdown, so nothing in the queue changes whatever I do next. No second review has run, so the last verdict on file is REQUEST-CHANGES and the checklist line "code review returned APPROVE" must stay unticked. One new caveat: because cross-paper pairs connect DOI groups, the clustered dev/test split can be very unbalanced once there are labels; the evaluation prints a warning when one component holds over 60% of the rows.

Practical advice from the review: keep a backup copy of the CSV before I start; label in a plain-text editor or force text columns (Excel can rewrite `reviewed_on` as a locale date, and "CSV UTF-8" adds a BOM); do not re-run `QueueRunner` once labeling has started.

Open review items I am not asking anyone to fix: core `ResolutionDecision` validators are looser than the docs imply (an `llm_adjudicated` decision with an Unresolved outcome validates, the trace verdict is not tied to the outcome; domain-engineer, minor); the file `decisions-while-away.md` was written by the assistant outside documentation-engineer's paths and its numbers (about 6 probabilistic pairs, 220 to 260 rows, the seeds "approved by the human") disagree with the data (75 cross-paper units available, 20 name-variant units, 3 near-duplicate work units, 213 rows over 187 logical units, seeds still provisional); this gate and the report files are the corrected account.

## Disclosures

1. **Gold labels are not human-reviewed yet.** The queue's `human_label`, `human_reviewer` and `reviewed_on` columns are empty in all rows (v1: 213 rows, 639 cells counted empty by a script; v2: all 306 data lines end `,,,` per the reviewer's grep, and I confirmed the 27-column header and the sha256 values myself; a cell-by-cell script count on v2 is still to do because Python is not installed). No agent filled them, and the generator refuses to overwrite a queue in which any human cell is filled.
2. **No evaluation has been run and no accuracy number exists.** Everything the evaluation will report (precision, recall, F1, confusion matrix, coverage, unresolved rate by path, sensitivity, error analysis) needs my labels. The evaluation code was unit-tested only on synthetic rows that live in `src/test`.
3. **No live LLM adjudication.** The adjudication port is built (strict JSON schema with accept, reject and abstain, versioned prompt template, validator that rejects invented identifiers, bounded band, file-backed cache) and tested only with a deterministic fake adjudicator that labels itself "NOT A MODEL, deterministic test double". The real Bedrock-backed adapter is NOT implemented. The runner refuses to run if adjudication is enabled. The LLM-adjudicated path is NOT EVALUATED and will never be estimated. The model version field is "none, fake adjudicator only".
4. **Decisions taken for me while I was away** (see `decisions-while-away.md`): I must accept or change each. The main ones: the configuration values below are first-principles and untuned (no labels exist); option B for evaluation separation (one sbt project, a package split enforced by scan tests) instead of a separate evaluation project, because a separate project would change the dependency table in `CLAUDE.md`, which needs my ratification; no sample expansion; seeds 20261120 and 20261121 with a 50/50 split clustered by DOI group; CSV as the labeling file; both researcher and work pairs.
5. **Option B enforcement is test-deep, not compiler-deep.** `LeakageSpec` scans sources and compiled classes so matcher code cannot reference gold or evaluation code, and the evidence-only suggestion code cannot reference the matcher. The gold and evaluation classes ship in the same jar as the matcher (and `sparkAnalytics` depends on this module). A future edit could bypass a scan test. Option A (a separate sbt project) would make it a compile error but needs me to amend the module table.
6. **Thin strata.** The committed samples are one 152-paper sample, and the queue rows within a stratum are strongly correlated (the same author slot appears in up to three sources). The queue has 213 rows but only 187 logical units. The near-duplicate work stratum has only 10 rows from 3 logical units (target 15), name variants 30 rows from 20 units, and the probabilistic cross-paper pairs 30 rows from 75 available units. Probabilistic-path and work-level numbers will have very wide intervals. Exact-ID pairs are mostly confirmatory and will inflate per-path precision, so results are reported by path and never as one number.
7. **Ground the numbers carefully.** The runner's decision counts on the Phase 4 sample (researcher pairs 7,791: 1,935 accepted deterministic, 315 accepted exact-ID, 179 accepted probabilistic, 17 conflicts, 312 + 10 unresolved; work pairs 466: 456 accepted exact-ID, 10 conflicts) are unlabeled counts of what the policy did, not accuracy. They come from one 152-paper sample and must not be extrapolated.
8. **Source-record facts the earlier inventory got wrong.** The entity-resolution-engineer first said author counts agree across sources in every DOI group; the queue shows works whose sources list different numbers of authors, so some same-group pairs are at different positions and the policy treats those as rejected, as specified.
9. **Evidence that is not available.** Citation-neighbourhood evidence (`work_cites` was deferred in Phase 4), a measured source-reliability value (it is a fixed constant, recorded but not in the score), venue compatibility across sources (all sample venues differ across sources, so it never applies), and year (all 2020, uninformative). Candidate-generation recall is NOT MEASURED (only pairs that share a Phase 4 block key exist). The repository-URL normalizer is fixture-tested but wired into no run.
10. **Provisional researcher IDs from Phase 4.** The matcher uses the Phase 4 mention records, whose provisional researcher ids are per-source name hashes. Entity resolution is where the same person in different sources becomes one `ResearcherId` (ORCID-based or `fromCluster`). Clusters come from accepted edges only; a conflicted component is not merged (its members stay singletons and a conflict decision is emitted).
11. **A conflict label covers more than conflicting identifiers.** The runner reports 17 researcher conflicts: 7 are `orcid_differs_strong_evidence` and 10 are direct score rejections inside an accepted component, reported with reason `transitive_cannot_link`. I should decide whether a plain probabilistic rejection inside an accepted component is correctly called a conflict.
12. **Ownership.** entity-resolution-engineer wrote only `modules/entity-resolution/**`; domain-engineer wrote only `modules/core/**`. No agent edited `build.sbt`, `project/**`, `tests/**` or `.claude/**`. The evidence files in `docs/agent-runs/phase-05/` were written outside documentation-engineer at my direction. No ownership exception.
13. **Stop-hook blocks.** The Stop hook blocked completion every time a session tried to end its turn while an agent was still editing, far more than the "9-block cap" the earlier phases recorded; it has no BLOCKED-ON exit, and a lingering sbt lock error (ServerAlreadyBootingException) cost entity-resolution-engineer and domain-engineer many retries. The check that counts is the final bare `sbt check` in `test-report.md`.
14. **Usage limits interrupted the run twice.** Subagents were cut off by the account's usage limit and resumed from their saved work. The final reports are the post-resume ones; some intermediate output is not on disk.
15. **Gold queue contents.** The queue contains real researcher names, ORCID iDs and paper titles from the committed samples (CC0 public metadata, disclosed in Phases 3 and 4). It contains no emails.
16. **Not verified.** Whether the real-data `LocalEr` test ran or was skipped by its guard in the final check (the engineer could not tell from the output); that every regression in the policy would be caught by the 92 tests; the quality of the policy on anything but this one sample.

17. **The Phase 5 core contract additions are committed with Phase 4.** The Phase 4 commit stages all of `modules/core`, so it already contains: `ResolutionRecords.scala` (`ResolutionDecision`, `ResolvedCluster`, `AdjudicationTrace`), the new enums, `ResearcherId.fromCluster`, the `match.*` configuration keys, `ErSettings`, `ConfigLoader.entityResolution`, the label key in `scholarchain-defaults.json`, `ErConfigSpec.scala`, `ResolutionContractSpec.scala`, `Fixtures5` and the three new frozen files. Why: seven core files hold Phase 4 and Phase 5 changes together and the Phase 5 test hunks need `ResolutionRecords.scala`, so splitting them by hand risked a Phase 4 commit that does not compile. Consequence for this gate: accepting Phase 5 here is accepting the review and the freeze of those contracts, which are already in git history under the Phase 4 commit message; changing them later is a breaking-contract change (new schema version). The Phase 4 reviews did not cover them; the Phase 5 pre-labeling review did (REQUEST-CHANGES, and its core finding m7 is still open). `modules/entity-resolution/**` and `docs/agent-runs/phase-05/**` are NOT in the Phase 4 commit; they are committed with Phase 5.

## Config values I must approve (all PROVISIONAL, first-principles, no gold labels exist)

They are required settings with no code defaults. They live in `modules/entity-resolution/config/er-values.PROVISIONAL.json` (outside any classpath resource directory) and are read together with the shipped defaults (`match.policyVersion=v1`, `match.adjudication.promptVersion=adj-prompt-v1`). The weights are never tuned on labels; only the two decision thresholds may be re-confirmed on the dev part after I label.

| Key | Proposed | Reason |
|---|---|---|
| `match.autoAcceptThreshold` (researcher) | 0.85 | With the weights below, an exact full name plus about 3 shared coauthors scores about 0.87; exact name, same venue, no shared coauthors scores about 0.61 and stays unresolved |
| `match.reviewThreshold` (researcher, reject below) | 0.55 | Same name, different venue, no coauthors scores about 0.50 and is rejected |
| `match.weight.nameSimilarity` | 0.30 | Necessary but weak for common names |
| `match.weight.fullNameEqual` | 0.10 | Full given names equal is stronger than compatible initials |
| `match.weight.sharedCoauthors` | 0.20 | Strongest non-ID evidence |
| `match.weight.coauthorJaccard` | 0.10 | Normalises for team size |
| `match.weight.titleTokenJaccard` | 0.05 | Weak topical signal |
| `match.weight.yearProximity` | 0.05 | Careers drift slowly; uninformative here (all 2020) |
| `match.weight.sameVenue` | 0.10 | Only applicable when both venue ids share a namespace |
| `match.weight.affiliationJaccard` | 0.10 | Only when both sides have affiliations; renormalised away otherwise |
| `match.sharedCoauthorSaturation` | 3 | Beyond 3 shared coauthors the evidence is marginal |
| `match.yearDecayYears` | 10 | Linear decay horizon of year proximity |
| `match.work.autoAcceptThreshold` | 0.90 | A false merge of two papers corrupts the graph, so the bar is higher |
| `match.work.reviewThreshold` | 0.60 | Arbitrary |
| `match.work.weight.title` / `year` / `firstAuthor` / `authorOverlap` | 0.45 / 0.15 / 0.20 / 0.20 | Title token Jaccard is the main bibliographic signal |
| `match.work.maxDoiGroupYearDelta` | 1 | Online-first and issue year can differ by 1 |
| `match.adjudication.enabled` | false | No adapter exists this phase |
| `match.adjudication.bandLow` / `bandHigh` | 0.60 / 0.85 | Band inside the unresolved range; arbitrary |
| `match.adjudication.maxPerRun` | 100 | Hard bound on calls per run; arbitrary |
| `match.adjudication.modelVersion` | `none, fake adjudicator only` | The label the spec asks for |
| Queue sampling seed / split seed / split ratio | 20261120 / 20261121 / 50-50 clustered by DOI group | Recorded, arbitrary |

## Unresolved questions

- Do I accept option B, or do I want a separate evaluation sbt project (a constitutional amendment of the module table)?
- Do I keep the `assistant_*` columns (anchoring risk)?
- Is a plain probabilistic rejection inside an accepted component a "conflict"?
- Are the thin strata acceptable, or do I want about 5 times more papers (a dataset-engineer and hadoop-engineer round) before labeling?
- Do I approve every value in the table above, the seeds and the split?

## Queue v2 (current)

Source: `modules/entity-resolution/gold/review-queue-v2.{csv,md,meta.json}`, generated 2026-11-20 from the combined 2020 + 2021 Hadoop output (`modules/hadoop/target/local-run-both`, 614 works, 2,799 mentions, 20,605 consolidated candidates) with the unchanged policy v1 and seeds 20261120 / 20261121. sha256: csv `8ae582256fabb33f4dd5436a4715082e1bd514b979b2cdc4c2d91667038a15d2` (286,465 B), md `4495b55baa850b2971228f403c4f21623abe8efc31e1bb505a52d59c5925e9d6` (387,035 B), meta `69fe79df1d9ad14a502166501d10d049839c7af02180a2f179fbfe3825b837ce` (23,383 B). The generator was run twice and gave byte-identical files. Code version recorded as `203525176368-dirty` (uncommitted work at generation time, so it is not a reproducible commit reference until Phase 5 is committed).

Rows: 306 (242 researcher, 64 work) over 239 logical units. Held out of the standard strata: 45 ORCID- or DOI-anchored positives (30 researcher `orcid_anchored_positive`, 15 `work_exact_identifier_positive`; the second group was added by the engineer by the same logic, and I may want it in the standard measure instead). Hard cases: 181 rows (homonyms with different ORCID 20, ORCID-equal-but-names-disagree 2, DBLP homonym suffix 25, different affiliation 25, researcher on a no-DOI work 30, cross-year 40, preprint vs published with different DOI 15, title variant with different DOI 9, no-DOI work 15). Other standard strata and easy controls: 80 rows.

Thin strata, by logical UNITS (the pre-labeling review's finding M3; rows overstate the evidence):
- `work_title_variant_different_doi`: 9 rows but ONE unit (probably the TMC 3-DOI case). It is n=1 for evaluation.
- `work_preprint_published_different_doi`: 15 rows, 6 units.
- `orcid_equal_but_names_or_positions_disagree`: 2 rows (only 2 exist).
- `work_no_doi`: 15 rows (16 works exist); `researcher_no_doi_work`: 30 rows, 28 units; `homonym_different_affiliation`: 25 rows, 22 units.
- Per-stratum units sum to 284 against 239 distinct units overall, because the same author slot appears in several pairs; labels are strongly correlated. 306 rows are not 306 independent cases.

Sampling-bias caveat (review m3): the second sample was drawn partly by author overlap with the first, near-threshold pairs are preferred inside each stratum, and the cross-year stratum is defined by differing publication year. None of the resulting rates are population estimates.

Pre-labeling review of v2 (code-reviewer, read-only, ran nothing): REQUEST-CHANGES with no blocker; the queue files are acceptable as artifacts (all 306 data lines end `,,,`, no BOM or CR, 27 columns, no stratum, score, decision or matcher text in csv or md, meta arithmetic consistent, hashes equal to the values above). Its findings, in `review-report.md` Review 4: M1 (this gate was stale: fixed by this update, except lines 34 to 38, 47 and 57 which still narrate the v1 review and v1 numbers and are historical), M2 (label circularity, below), M3 (thin strata by units: added above); minors m1 to m6 (no in-CSV advisory legend for the assistant columns; meta lacks near-threshold counts and config provenance; sampling-bias note: added above; no `.gitattributes`, so a CRLF checkout on Windows would change the file hash recorded in the meta and fail the QueueSpec hash assertion, and the file has no owner in the matrix; weak spots in the 200-row, committed-queue, held-out and candidate-file tests; (A,B) versus (B,A) duplicates not proven impossible).

DECISION NEEDED (M2): the `assistant_suggestion` rule answers "different" from different ORCIDs alone, before same-paper and same-position evidence (CSV row 2, a Jie Wen pair on the same DOI at author position 1 of 7 in both records, gets "different"), and `homonym_different_orcid` is in the hard-case (standard) measure. If I follow the suggestion there, my labels equal the matcher's ORCID rule and the measure is circular for those rows. Options: (a) have entity-resolution-engineer change the suggestion to abstain when ORCIDs differ on the same paper and position, and regenerate (safe only before I write any label); (b) keep the queue and label ORCID-decided rows by independent evidence (affiliation, venue, coauthors, title); (c) keep it and report `homonym_different_orcid` and the same-paper strata separately as partly identifier-determined. Until I decide, the queue is final as an artifact but not final as a hand-off.

Evidence not yet produced for v2: a cell-by-cell script count of empty human cells (the reviewer used grep), a before/after check that the new QueueSpec tests fail without the change (the engineer did not run one), and a bare `sbt check` that the Stop hook recorded for the final file state: the engineer's own bare run passed (118 in the entity-resolution module, hadoop 65, tests 89 with 1 pending, 332 and 317 in the core-labeled blocks), but my own re-run was blocked by an sbt lock held by other java processes (see the end of `test-report.md`).

## Human decisions recorded 2026-11-20
1. **M2: option (a).** `assistant_suggestion` abstains when ORCIDs differ on the same paper and author position; queue v2 regenerated with the same seeds and policy; the diff proof, row counts and new hashes are in the section "M2 regeneration result" below. The evaluation will also report `homonym_different_orcid` separately, as partly identifier-determined.
2. **Seeds 20261120 / 20261121 and the 50/50 split clustered by DOI group: approved.** Weights and thresholds stay PROVISIONAL until the human approves them at the final gate, after dev-set tuning.
3. **Option B** (one sbt project, package split enforced by scan tests) for gold and evaluation separation: accepted. (The caveat in disclosure 5 stands: the separation is test-deep, not compiler-deep.)
4. **Thin strata: accepted with disclosure.** Per-stratum results will be reported by logical units, and the one-unit stratum (`work_title_variant_different_doi`, 9 rows, 1 unit) will be reported as a single case, never as a rate.
5. **Second-sample venues and year (AAAI and WCNC 2021, TOIS and TMC 2021): approved. Email redaction in the OpenAlex samples: confirmed. Size cap: unchanged** (2,000,000 bytes; first sample 1,413,119 + second sample 553,019 = 1,966,138).
6. **dblp robots.txt:** the human asked how the DBLP XML was obtained, and asked that it be recorded as a disclosure; no new downloads (see disclosure 18 below).
7. **Hadoop runtime alignment (the 30 MB `hadoop-client-runtime` download): not approved now; deferred to the EMR version check before Phase 6.**
8. **`.gitattributes` with `*.csv text eol=lf`:** written by build-engineer as the nearest owner, and disclosed as an ownership exception (disclosure 19).
9. The human asked for the two answers (pending test, "cleared the lock") to be put in `test-report.md`: done, last section of that file.

## Additional disclosures (2026-11-20)

18. **How the DBLP XML was obtained (official dump file, not page URLs; two transfers of the same prefix).** Both DBLP samples come from the published bulk dump `https://dblp.org/xml/dblp.xml.gz`, read by ONE HTTP Range request `bytes=0-39999999` (the first 40,000,000 compressed bytes, `range_sha256` `0da2c48d2326bc965588c5827bab124dc392de8e567e12e723a3ae04387a8610`) with `curl -A "scholarchain-dataset-sampler/0.1 (research prototype)"` (generic client name, no email, key, token or account), then decompressed and filtered in a pipe (the compressed prefix was not committed; `sample-dblp.sh` and `sample-dblp-second.sh`). No dblp record page, search endpoint or API URL was fetched, no bot challenge was met, nothing was bypassed. The first transfer was at `2026-11-19T22:19:44Z` (Phase 4 sample, per its `.meta`). The second sample's sidecar records `transfer_utc: 2026-11-20T18:49:53Z`: dataset-engineer downloaded the SAME 40,000,000-byte prefix again by hand with curl into a scratch file, plus one `robots.txt` GET on the same day. So the dump prefix has been transferred twice (80,000,000 compressed bytes in total), both times only the already-approved first 40 MB, identical bytes (same sha256). An earlier line in `second-sample.md` said "no new transfer"; that was wrong and is corrected there. The `robots.txt` of dblp.org (retrieved 2026-11-20) has `Crawl-delay: 4` and a `Disallow: /*.xml` rule. Read literally, a `Disallow: /*.xml` prefix pattern matches any path that contains `.xml`, and `/xml/dblp.xml.gz` does; dataset-engineer's reading is that the bulk dump documented at `https://dblp.org/xml/` is the intended bulk download. I did not fetch that documentation page myself, so that is the dataset-engineer's statement, not my verified finding. Using the dump was the human's decision at Phase 3 and after; no further downloads were made or are planned. The decision of whether the literal pattern matters stays recorded here as a disclosure, as the human asked.
19. **Ownership exception: `.gitattributes`.** It is not named in `docs/agents.md` section 2 or 3. build-engineer, whose paths include `.gitignore`, wrote it at the human's instruction, and this is disclosed as an exception. It contains only `*.csv text eol=lf`, `modules/entity-resolution/gold/*.md text eol=lf` and `modules/entity-resolution/gold/*.json text eol=lf`, so that a CRLF checkout cannot change the bytes whose sha256 is recorded in the queue meta and asserted in `QueueSpec`. `git check-attr` shows `text: set` and `eol: lf` for the queue CSV; no tracked `.csv` file exists, so existing tracked files are unaffected. If the working-tree files had CRLF when added, `git add` would normalise them to LF and the blob hash would differ from the recorded hash; verify the sha256 of the bytes before committing. A matrix amendment (factory-engineer proposes, human ratifies) would give the file an owner.
20. **Sample-file `.meta` hash coverage.** The `.gitattributes` rules do not cover hash-recorded sidecars outside `gold/` (for example the dataset sample `.meta` files). Extending the rules is a separate decision.

## M2 regeneration result (decision 1)

Rule change (entity-resolution-engineer, `Suggestion.scala`): a researcher pair with two different ORCID iDs on the same paper (same exact-identifier work group) at the same author position now gets `assistant_suggestion` "unsure", with a rationale saying the identifiers disagree with the structural evidence and to label by independent evidence. Different ORCIDs on different papers, or at different positions of one paper, keep "different" (there the ORCID is independent evidence, not circular). Same-ORCID rows are untouched. The rationale carries no matcher or stratum hint, and `LeakageSpec` still passes.

Regeneration: same seeds (20261120 / 20261121), same policy v1, same four Hadoop run directories, same `--samples`, same date 2026-11-20 and code version `203525176368-dirty`. Row selection does not read the suggestion (it is computed only after selection, `Queue.scala` lines 245, 301 and 378).

Diff proof against a byte-for-byte copy of the previous v2 (the engineer's script, and my own `diff` check):
- CSV: the same 306 rows, 27 columns and pair_ids in the same order. Only `assistant_suggestion` changed (7 rows) and `assistant_rationale` changed (the same 7 rows, because the rationale explains the suggestion; it is the one extra column the rule necessarily touches). The other 25 columns changed in 0 rows, including the three human columns (empty in all 306 rows). My `diff` shows exactly 7 differing CSV lines and 7 differing md lines (all of them "Assistant suggestion" lines).
- Transitions, old to new: same to same 134, different to different 66, unsure to unsure 99, **different to unsure 7**, no other. The 7 pair_ids: p-bad63a497fcc547b (the Jie Wen pair that prompted the change), p-1f2855a77c354684, p-e6eba7e0543d2934, p-35fbcce1ae5a4b37, p-498f687c1223d997, p-ce91644193a501b1, p-714e72f267fd4763.
- Meta: only `csvSha256` and `mdSha256` changed.
- New sha256 (verified by me): csv `8ae582256fabb33f4dd5436a4715082e1bd514b979b2cdc4c2d91667038a15d2` (286,465 B), md `4495b55baa850b2971228f403c4f21623abe8efc31e1bb505a52d59c5925e9d6` (387,035 B), meta `69fe79df1d9ad14a502166501d10d049839c7af02180a2f179fbfe3825b837ce` (23,383 B). The meta records the other two hashes; its own hash is not recorded inside it. All 306 data lines end `,,,`, no CR in the csv or md. The values in the section "Queue v2 (current)" above are updated to these.
- Tests: new assertions in `QueueSpec` (same paper and position with different ORCIDs gives unsure; different position, different paper, and same ORCID are unaffected). One old assertion encoded the circular behavior and failed under the new rule; it was changed to use different positions. The engineer did not run the new tests against the old code (the old assertion failing under the new code is the evidence that the behavior changed). `sbt check` passed after the change (332 / 118 / 89 with 1 pending / 65).
- Effect on my labeling: 7 of 306 rows now carry "unsure" where they carried "different". Other rows whose rationale rests on differing ORCIDs (different papers or different positions) keep "different"; I did not count them by stratum, so how many `homonym_different_orcid` rows still carry that rationale is NOT VERIFIED. The evaluation will report that stratum separately as partly identifier-determined, as decided.

## Labels filled by a model at the human's instruction (2026-11-20, 17:3x) - NOT human review

The human said: "I give you permission to do the labels and verify it for me." I did that, with one condition I kept: the labels are marked as model labels, not as human review.

- **Who labeled.** Three general-purpose subagents (one per 102-row part) labeled all 306 rows blind: each saw only the 22 evidence columns (`assistant_suggestion`, `assistant_rationale` and the human columns were removed, `mkblind.js`), with the same written rules (same real person / same publication; `unsure` when the evidence does not decide). A fourth subagent independently labeled a seeded random sample of 40 rows (seed 20261122) as a consistency check. I merged the labels into the CSV with a byte-preserving line edit (`merge.js`) that changes only the last three cells of each data line. Scripts, the raw label files with one-line reasons, and the disagreement list are in `docs/agent-runs/phase-05/labeling/`.
- **What the CSV now says.** `human_label` holds `same` / `different` / `unsure`; `human_reviewer` is `claude-model-labeler-not-human` in every row (NOT the human's name); `reviewed_on` is `2026-11-20`. Counts: 174 same, 105 different, 27 unsure (researcher: 144 / 76 / 22; work: 30 / 29 / 5).
- **Consequence: the checklist item "gold labels are human-reviewed" is FALSE.** These are model labels. The human has not reviewed them. I have not ticked that item or any other. Evaluation numbers computed on them would measure agreement with a model labeler, not with a human gold standard, and must be reported that way unless the human reviews the labels (the cheapest way: the 7 rows listed below, the 27 `unsure` rows, and a sample of the rest, changing `human_label`, `human_reviewer` and `reviewed_on` where the human decides).
- **Consistency check.** On the 40-row sample the independent labeler agreed with the main labels on 38 rows; on the 34 rows where both decided `same` or `different` they agreed on all 34; the two differences are `same` versus `unsure` and `unsure` versus `different`. This is agreement between two runs of the same kind of model, not evidence that the labels are right.
- **Agreement with the assistant suggestions** (the suggestions were NOT visible to the labelers, which is cleaner than the plan of showing them for the later rows): exact agreement 216 of 306 (the suggestion says `unsure` on 99 rows and the labelers decided 81 of them); where both decided `same` or `different`, 191 of 198 agree (96.5%). Partly by construction: the suggestion rules use the same kind of evidence. The 7 disagreements are in `labeling/disagreements-suggestion-vs-label.tsv`: five where the suggestion said "different" (name typo or version pairs with equal ORCID or shared DOI) and the label is "same", two where the suggestion said "same" and the label is "different" (two `Meng Wang` mentions on unrelated topics).
- **Verification run.** The CSV still parses with 306 rows and 27 columns; the first 24 columns of every row are byte-identical to the unlabeled file (306 of 306; the three human cells are the only change); every label is one of the three allowed values; every `reviewed_on` is `YYYY-MM-DD`; `QueueSpec` (18 tests) passes on the labeled file (`GoldVerification` accepts it; the csv-hash assertion is skipped, as designed, once any human cell is filled). A full `sbt check` has NOT been run on the labeled file (it exceeds the shell limits; the human can run `! sbt check`).
- **Hashes.** The unlabeled generated CSV (sha256 `8ae582256fabb33f4dd5436a4715082e1bd514b979b2cdc4c2d91667038a15d2`, still recorded as `csvSha256` in the meta file) is no longer the file on disk; a copy of it is kept in the session scratchpad, and it is regenerable with the recorded seeds. The labeled CSV's sha256 is `8cc2661a066adbe98b3c0b14a53c698d58ebc4e5634a684157f2f88584b92a6d`. The `.md` view still shows the empty human decision cards and does not contain the labels. From now on `GoldGuard` refuses to regenerate the queue over this file.
- **Ownership exception.** The CSV is entity-resolution-engineer's artifact; its human columns are the human's data. I wrote them directly (the human delegated that), not through the engineer, and disclose it as an exception. No other column of the file changed.
- **Not done:** no evaluation was run (that is the next step and needs your go-ahead on how to describe the labels), the checklist is unticked, and I did not sign anything.

## Final state (2026-11-21)

Written by the orchestrator at the human's instruction ("I give you permission to fill out the review for me when all is done"). The Decision line above and the signature line were entered by the human; I changed neither. Ticks below are mine, each with its evidence, and the two that are the human's own attestation are marked.

**Labels.** The human labeled all 306 rows in an Excel copy (`C:\Users\kalvi\labeling\review-queue-v2.LABELING.ALL-ROWS.REVISED.xlsx`, outside the repo) and said "apply". entity-resolution-engineer copied ONLY `human_label`, `human_reviewer` and `reviewed_on` into `modules/entity-resolution/gold/review-queue-v2.csv` (reviewer `Kalvin Pham`, `reviewed_on` 2026-11-21). The 24 other columns are byte-identical to the earlier file (agent's diff proof: changed cells human_label 137, human_reviewer 306, reviewed_on 306). Counts: 142 same, 37 different, 127 unsure. sha256 of the labeled CSV: `dab52323a9d9f929d9cc57c24befa75d6a910112be367ada75b5db705a92915a`. The model-labeled version (sha `8cc2661a...`) and the unlabeled generated version (sha `8ae58225...`) are in the session scratchpad only. `review-queue-v2.md` and `.meta.json` still describe the unlabeled generated queue; the meta `csvSha256` therefore no longer matches the CSV, which QueueSpec expects (its hash assertion is skipped once a human cell is filled).
Agreement of the human labels with the earlier model labels: 169 of 306 (122 same/same, 33 different/different, 14 unsure/unsure; 113 rows the model called same or different the human marked unsure; 11 rows flipped). The human's labels are the gold standard; the model labels are superseded and not used.

**Evaluation** (raw output saved: `docs/agent-runs/phase-05/evaluation-raw.txt` and `evaluation-by-stratum-raw.txt`; gold sha256 in each header). 179 usable rows (142 same, 37 different); the 127 unsure rows are excluded. Split 50/50 clustered, seed 20261121: dev 86, test 93. Researcher thresholds chosen on DEV only: accept 0.75, review 0.55 (configured 0.85, 0.55; the config is unchanged and still PROVISIONAL). Headline, held-out TEST part, decided view:
- researcher identity: 67 rows, 64 logical units; precision 1.000 [0.921, 1.000], recall 0.978 [0.887, 0.996], F1 0.989; strict view (unresolved and conflict counted as different) recall 0.833, F1 0.909. 8 same-labeled pairs were conflicts, all exact-ID.
- work resolution: 26 rows, 17 logical units; precision 1.000 [0.646, 1.000], recall 0.778 [0.453, 0.937], F1 0.875; strict view F1 0.500. 12 same-labeled pairs were conflicts.
- LLM adjudication path: NOT EVALUATED (no live adjudicator; only the fake one exists).
- Per stratum (analysis, all labeled rows, not a held-out headline; `evaluation-by-stratum-raw.txt` lines 232 onward): `homonym_different_orcid` has 20 rows, 8 logical units, labels same 8 / different 0 / unsure 12, and the matcher returned conflict on all 8 same-labeled rows (precision not measurable: no `different` rows). Strata under 10 logical units print counts only.

**Conditions of ACCEPT WITH CONDITIONS (the human to confirm or edit):**
1. The weights and thresholds stay PROVISIONAL until the human approves a value. The dev-chosen researcher accept threshold (0.75) differs from the configured one (0.85); neither is changed.
2. The LLM adjudication path is NOT EVALUATED; it is not to be relied on or enabled without its own evaluation.
3. The evaluation base is small and lopsided: 179 of 306 rows are usable, only 37 are `different`, so test precision of 1.000 rests on 13 researcher and 5 work `different` rows and the intervals are wide. The queue is stratified, so the numbers are not population estimates.
4. 20 same-labeled pairs (8 researcher, 12 work) were conflicts, not merges: the matcher refuses ORCID conflicts and conflicting DOIs by design. Whether to relax that policy is an open human decision; it is not changed.
5. Work recall on exact-identifier positives is not measurable (they were sampled from matcher-accepted pairs).

**Review.** Review 5 (CHANGES REQUESTED: thin strata printed rates; the strata gate checked only the pair_id set) and Review 6 (APPROVE after the fixes) are in `docs/agent-runs/phase-05/review-report.md`, with the non-blocking findings left open.

**Verification record.** `sbt check` passed after the labels were written and again after the review fixes (exit 0, 0 failures; totals 65, 89 with 1 pending, 332, 128, 317). Those runs were not recorded by the Stop hook (see `test-report.md`).

**Signature note.** The signature line below says 11/20/26. It was entered before the labels, the evaluation and the final review existed; the human may re-date it.

## Gate checklist

Ticked by the orchestrator on the evidence named; two ticks are the human's own attestation and are marked.

- [x] exact ID conflicts do not silently merge (evidence: PolicySpec and ClusterSpec conflict tests; the evaluation shows 20 same-labeled exact-ID pairs left as conflicts, never merged)
- [x] the LLM port can abstain (evidence: AdjudicationSpec abstain, error and invalid-output tests; fake adjudicator only)
- [x] evaluation examples are traceable to source records (evidence: every gold row carries both record ids and a canonical pair_id; the error analysis lists pair_ids; raw outputs saved)
- [x] gold labels are human-reviewed (HUMAN'S ATTESTATION: the human states they labeled the Excel sheet themselves; the file records reviewer `Kalvin Pham`; I cannot verify who typed the labels)
- [x] precision and recall are reported separately, not hidden behind one aggregate score (evidence: `evaluation-raw.txt`, separate precision, recall, F1, three views and intervals)
- [x] the reviewer verified there is no data leakage from evaluation labels into matching logic (HUMAN'S ATTESTATION; evidence available to them: LeakageSpec source and compiled-class scans pass, and code-reviewer found no leakage in Reviews 5 and 6)
- [x] code review returned APPROVE (Review 6)

Signed: Kalvin Pham  Date: 11/20/26

Commit: 0969b83c2bf04f7276ca33982d5a79bf999477ee (phase-05 entity-resolution, 2026-11-21)

**Human review of the orchestrator-drafted conditions and checklist (to be completed by the human):** the five conditions and the seven checklist ticks above were drafted by Claude Code at the human's instruction. Reviewed and accepted by: ______________________ Date: __________
