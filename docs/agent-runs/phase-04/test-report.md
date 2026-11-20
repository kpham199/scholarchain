# Phase 4: test report

All commands were run in Git Bash from the repository root on 2026-11-19. Java 17.0.21.1, sbt 1.13.1 (pinned in `project/build.properties`). Nothing was installed and no binary was downloaded.

## 1. `sbt fmt` then `sbt check`

The final bare `sbt check` was run by the orchestrator from the repository root after test-engineer finished (the Stop hook records only a bare `sbt check`). Exit 0. Tail of the output:

This is the result after repair 01 (the numbers after repair 02 follow below):

```
[info] Tests: succeeded 77, failed 0, canceled 0, ignored 0, pending 2
[info] All tests passed.
[info] Total number of tests run: 280
[info] Suites: completed 4, aborted 0
[info] Tests: succeeded 280, failed 0, canceled 0, ignored 0, pending 0
[info] Total number of tests run: 53
[info] Suites: completed 12, aborted 0
[info] Tests: succeeded 53, failed 0, canceled 0, ignored 0, pending 0
[info] markTestRun: formatting, compilation and all tests passed.
[success] Total time: 181 s (0:03:01.0), completed Nov 19, 2026, 11:34:09 PM
```

After repair 02 (hadoop-engineer's bounded reducers and non-splittable XML, test-engineer's conversion and `BoundedReducersSpec`), the bare `sbt check` run by test-engineer (exit 0, `markTestRun: formatting, compilation and all tests passed`, total 267 s) and my own repeat of the same command at 12:45 AM on Nov 20 (output piped through `tail` for the display, so it does not count for the Stop hook; exit 0, same totals) gave:

```
[info] Tests: succeeded 280, failed 0, canceled 0, ignored 0, pending 0      (core)
[info] Total number of tests run: 65
[info] Suites: completed 15, aborted 0
[info] Tests: succeeded 65, failed 0, canceled 0, ignored 0, pending 0       (hadoop)
[info] Total number of tests run: 89
[info] Suites: completed 8, aborted 0
[info] Tests: succeeded 89, failed 0, canceled 0, ignored 0, pending 1       (tests)
[info] markTestRun: formatting, compilation and all tests passed.
[success] Total time: 254 s (0:04:14.0), completed Nov 20, 2026, 12:45:23 AM
```

Totals by project now: core 280, hadoop 65 (53 plus 12 from repair 02), `tests` 89 run, 88 passed, 1 pending (the only deliberate finding left: a `<![CDATA[` inside an XML attribute value makes the reader reject the rest of the file; loud, not DBLP-relevant). The 2-pending description lower in this section refers to the state after repair 01.

- Order inside `check`: scalafmtCheckAll, scalafmtSbtCheck, Test/compile, test, contractTest, markTestRun. The output shows the three projects once under `test` and core again under `contractTest` (280).
- Totals by project: core 280 passed, hadoop 53 passed (39 before repair 01 plus 14 regression tests), `tests` 77 run, 75 passed as normal tests, 2 pending, 0 failed. (Reading the raw ScalaTest lines: `Total number of tests run: 77` and `Tests: succeeded 77, failed 0, ... pending 2` use the same 77, so ScalaTest counts the 2 pending tests inside "succeeded"; the 75 is 77 minus the 2 pending. The reviewer asked about this.) `sbt fmt` was run by the agents before their checks and the scalafmt checks passed.
- The 2 pending tests in `tests/` are deliberate `pendingUntilFixed` findings kept out of `check`, not passing tests: (1) a `<![CDATA[` inside an XML attribute value makes the reader swallow the rest of the file (the loss is loud: one `malformed_input` reject), and (2) the documented split limit, where a split that starts inside a CDATA section can fabricate a record (whole-file reads are exact). Both are in `tests/src/test/scala/AdversarialXmlSpec.scala`, both are low severity for DBLP data (which has no CDATA) and both are open.
- Earlier in the phase, `sbt check` was also run with the output redirected to a file several times while test-engineer was still editing `tests/`, to see progress; those runs failed on formatting, an unconverted pending test and a mangled character literal in a test file, were not recorded by the hook, and are not evidence. The one that counts is above.
- Baseline before the new tests: core 280 passed (143 before domain-engineer's additions), hadoop 39 passed when hadoop-engineer first reported.
- Test-engineer reports that a lock from a previous sbt run can linger for a few minutes and make a following `sbt fmt` or `sbt check` fail with "ServerAlreadyBootingException ... error 5". I did not hit it on the final run.
- The suites in `tests/` run concurrently with the hadoop module's own tests under sbt, so wall time is about 3 minutes (the `tests` project alone takes under 30 s).
- No file under `modules/core/src/test/resources/frozen` that is tracked by git differs from HEAD (checked with `git diff --name-only`: 0 files; 21 tracked). The 9 new frozen files are untracked additions.

## 2. Manifest validation

`bash datasets/scripts/validate-manifest.sh` was run by dataset-engineer at the end of Step 1 (exit 0). Key lines, copied from its report:

```
ok:   4 datasets found
ok:   dblp: sha256 matches ... size matches (86443 bytes) ... sidecar .meta sha256 matches
ok:   openalex / crossref: every part matches sha256, size and sidecar (all under the per-sample budget 500000)
ok:   orcid: status UNVERIFIED with only SYNTHETIC samples
ok:   samples on disk match manifest list
ok:   ORCID files under samples/ (if any) are labelled SYNTHETIC
ok:   DBLP sample files need no DTD (no DOCTYPE, no DTD-defined named entities)
ok:   total committed sample bytes 1413119 < 2000000
ok:   no credential or AWS ARN/account-id patterns in 37 committed files
ok:   no 12-digit account-id-like number in manifest
RESULT: PASS (0 errors)
```

I re-ran `bash datasets/scripts/validate-manifest.sh` myself at the end of the phase: exit 0, `RESULT: PASS (0 errors)`. Last lines:

```
ok:   orcid: status UNVERIFIED with only SYNTHETIC samples
ok:   samples on disk match manifest list
ok:   ORCID files under samples/ (if any) are labelled SYNTHETIC
ok:   DBLP sample files need no DTD (no DOCTYPE, no DTD-defined named entities)
ok:   total committed sample bytes 1413119 < 2000000
ok:   no credential or AWS ARN/account-id patterns in 37 committed files
ok:   no 12-digit account-id-like number in manifest
RESULT: PASS (0 errors)
```

The validator is a text-pattern check, not a YAML parser. It was not changed after dataset-engineer's run.

## 3. Sample scripts

The DBLP fetch path (`curl | head -c`, tolerance of curl exit 23, final-size check, filter) had one real run in this phase: `bash datasets/scripts/sample-dblp.sh --fetch`, exit 0, 30.6 s, 40,000,000 compressed bytes requested, 152 records kept (80 SIGIR, 72 MobiSys). This is dataset-engineer's report; I did not repeat the fetch. The OpenAlex and Crossref linked samplers each ran once (6 and 4 requests, spaced 2 s apart, no key, no email).

## 4. Repeat-run check (independent comparison, read-only)

hadoop-engineer ran the local five-job pipeline twice on the committed samples with the same output root; its report claims all 15 data kinds are equivalent. I recomputed this myself from the files under `modules/hadoop/target/local-run3` (git-ignored; the ten run directories come from the two runs, five jobs each). For each record kind I decompressed every part file, sorted the lines with `LC_ALL=C sort`, and hashed them with `sha256sum`. Each kind lives in exactly two run directories (one per run), and the two hashes were identical for every kind:

| kind | lines | sorted sha256 (first 16) in both runs |
|---|---|---|
| work | 456 | 4537e4a8206b30b1 |
| workDetail | 456 | b9511f69e0accc9d |
| mention | 2103 | 398e2f3702549070 |
| researcher | 25 | bd870fd1aa56f6d4 |
| venue | 11 | 3f87e010476a253b |
| institution | 193 | e9a6ab3031e2adaa |
| link | 728 | dd42752af39a5af0 |
| exactIdKey | 2680 | 9d60cff8a140f953 |
| exactIdGroup | 2119 | ed7ae3128c4d46d3 |
| team | 456 | 04abab38592ef018 |
| authorPaper | 2103 | b6bb0950bc6628d7 |
| pair | 5355 | f489cc3618261fbf |
| mentionContext (internal) | 2103 | bddbbbf03bd125f4 |
| candidate | 22072 | af0c44bde6decb94 |
| matchCandidate | 7779 | 43e119ceb85e7ce4 |

The run directory names differ between runs (fresh nonces), so the comparison is on the logical record content, not on paths. What this does not show: that runs on a different machine or output root give the same records, because record provenance holds the absolute output root given to the driver as `--output-root` (confirmed by the reviewer in `Pipeline.scala` and `Common.scala`; it was not in the gate when I first wrote this sentence, and is disclosed there now, disclosure 19). The same check also runs in-process as the test `repeat run gives equivalent sorted logical output`.

## 5. Provenance on sample output

I counted, in the first run directory of each kind, how many lines contain a `provenance` object. Every line of every kind has one:

work 456/456, mention 2103/2103, researcher 25/25, team 456/456, pair 5355/5355, authorPaper 2103/2103, exactIdKey 2680/2680, exactIdGroup 2119/2119, workDetail 456/456, venue 11/11, institution 193/193, link 728/728, matchCandidate 7779/7779, candidate 22072/22072, mentionContext 2103/2103.

The first work record and the first pair record show `datasetId`, `datasetVersion` (the manifest's version string), `codeVersion` (`cc0307d672a1-dirty`), `parameters` (including `inputFile`, `job`, `recordType`, and `idScope=provisional-source-identity` on the pair) and `outputLocation`. The code version ends in `-dirty` because the working tree was uncommitted when the pipeline ran.

## 6. Spot-check of new license, URL and usage-rule claims (read-only, 2026-11-19)

Small `curl` fetches of the cited official pages. No mismatches in the claims; one URL has moved.

| Dataset | Claim in manifest | Official source checked | Result |
|---|---|---|---|
| DBLP | published md5 3aa5d12ca2c25d93172b75d0385ce890 | https://dblp.org/xml/dblp.xml.gz.md5 | matches |
| DBLP | Content-Length 1122310554; Last-Modified Thu, 19 Nov 2026 22:14:08 GMT | HTTP HEAD on https://dblp.org/xml/dblp.xml.gz | matches |
| DBLP | `dblp.dtd` header says metadata and exports are CC0 1.0 | https://dblp.org/xml/dblp.dtd (first 1500 bytes: "released under the CC0 1.0 Public Domain Dedication license") | matches (the header covers the data and its exports; it does not say the DTD file itself is CC0, as dataset-engineer disclosed) |
| DBLP | Crawl-delay 4 | https://dblp.org/robots.txt | matches |
| ORCID | Public Data File under CC0 1.0 | https://info.orcid.org/public-data-file-use-policy/ (text contains "CC0 1.0" and "CC0 waiver, the Public Data File is ...") | matches |
| ORCID | figshare record licence CC0; total size 290958772512 bytes | https://api.figshare.com/v2/articles/34697766 (licence name "CC0", URL creativecommons.org/publicdomain/zero/1.0/) | licence matches; I did not recompute the size sum from the response |
| OpenAlex | no key: 10 requests per second per IP; at most 100 OR values per filter; per_page max 100 | https://docs.openalex.org/how-to-use-the-api/rate-limits-and-authentication (now redirects to the newer docs site) | matches the current page (table "No API key: 10", "OR values per filter 100", "per_page maximum 100"). The cited URL now returns a 301 to the new site, so the manifest URL should be updated at some point. The current page also describes a daily budget for keyless use. |
| Crossref | public pool 5 requests per second, 1 concurrent; polite pool 10 per second, 3 concurrent; page last updated 2025-10-16 | https://www.crossref.org/documentation/retrieve-metadata/rest-api/access-and-authentication/ | matches (table "Public 5 1, Polite 10 3") |

Not spot-checked: the DBLP sample's per-record DOIs, the OpenAlex and Crossref result counts, the figshare per-file sizes, the ORCID record XSD layout, and sparql.dblp.org terms (not used). The DBLP dump md5 was not verified against the full file, because the full file is not downloaded. The published md5 above is the md5 of the current dump, not of the committed sample.

## 7. Repository checks

- `git status -sb --ignored` at the end of the phase: tracked changes and untracked files are only the expected ones (`build.sbt`, `project/Dependencies.scala`, `datasets/**`, `modules/core/**`, `modules/hadoop/**`, `tests/**`, `docs/agent-runs/phase-04/**`, `docs/agent-runs/phase-05/prompt.md`). Ignored: `.claude/.last-test-run`, `.claude/settings.local.json`, `datasets/local-untracked/`, every `modules/*/target/`, `tests/target`, `project/target`, `project/project/`, `target/`.
- No tracked or untracked file over 500000 bytes outside `target/` directories (checked with `find ... -size +500k`).
- No email addresses, access-key patterns, passwords or private-key headers in the new `datasets/`, `modules/hadoop` and `tests/` text files (grep), and the validator found none in 37 committed dataset files.
- Local pipeline output lives only under `modules/hadoop/target` (git-ignored, about 25 MB) and `tests/target`. Free space on C: was 26 GB (98% used).
- The two deleted Phase 3 DBLP head-sample files (`datasets/samples/dblp/dblp-head-sample.xml` and `.meta`) show as deletions; they stay in git at commit 7475698.
- `.claude/.last-test-run` was written only by the Stop hook's `record` step after a bare `sbt check`; no agent wrote it.
