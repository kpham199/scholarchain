# Phase 3: test report

All commands were run in Git Bash from the repository root on 2026-11-19. Java 17.0.21.1, sbt 1.13.1 (pinned in `project/build.properties`). Nothing was installed.

## 1. `sbt fmt` then `sbt check`

Run after the repair (see `repair-01.md`) with the exact commands `sbt fmt` and `sbt check` (the Stop hook records only the bare `sbt check`; an earlier run piped through `tail` was not recorded and was repeated bare).

Final `sbt check` output tail:

```
[info] - a self pair candidate on the wire is rejected as SelfPair
[info] - a non-canonical undirected graph edge on the wire is rejected
[info] - duplicate evidence IDs in a bundle are rejected
[info] Run completed in 2 seconds, 383 milliseconds.
[info] Total number of tests run: 185
[info] Suites: completed 3, aborted 0
[info] Tests: succeeded 185, failed 0, canceled 0, ignored 0, pending 0
[info] All tests passed.
[info] markTestRun: formatting, compilation and all tests passed.
[success] Total time: 3 s, completed Nov 19, 2026, 1:54:42 PM
```

- Order inside `check`: scalafmtCheckAll, scalafmtSbtCheck, Test/compile, test, contractTest, markTestRun.
- Suites: `ConfigContractSpec`, `IdContractSpec`, `WireContractSpec` (all in `modules/core`, named `*ContractSpec`, so `contractTest` selects them; no build change was needed). They run under `test` and again under `contractTest`.
- Before the repair the same command passed with 182 tests; the repair added 3 (locale test, two wire tests).
- Frozen contract: sha256 of the 21 files in `modules/core/src/test/resources/frozen/` was identical before and after the repair (reported by domain-engineer; not independently recomputed in this session).
- The Stop hook recorded `.claude/.last-test-run` (git status shows it ignored). The marker was not written or edited by any agent.
- No tests exist outside `modules/core` yet (`tests/` untouched).

## 2. Manifest validation

`bash datasets/scripts/validate-manifest.sh`, exit 0. Final lines:

```
ok:   openalex: sha256 matches datasets/samples/openalex/openalex-works-sample.json
ok:   openalex: size matches (93330 bytes)
ok:   crossref: sha256 matches datasets/samples/crossref/crossref-works-sample.json
ok:   crossref: size matches (65687 bytes)
ok:   orcid: no committed sample (status UNVERIFIED)
ok:   samples on disk match manifest list
ok:   no ORCID file under samples/
ok:   total committed sample bytes 559924 < 2000000
ok:   no credential or AWS ARN/account-id patterns in 14 committed files
ok:   no 12-digit account-id-like number in manifest
RESULT: PASS (0 errors)
```

The validator is a text-pattern check, not a YAML parser. It was run again after the repair with the same PASS result (dataset-engineer and this session).

## 3. Sample scripts

`bash datasets/scripts/sample-{dblp,openalex,crossref,orcid}.sh` in default (dry-run) mode: all four exit 0 and print `DRY RUN (no network). Pass --fetch to execute.` with byte caps and output paths (dblp 400000 xml / 300000 compressed; openalex 200000; crossref 200000; orcid 100000).

Real bounded fetches (`--fetch`) were run once each by dataset-engineer before review; the committed sample sizes are 400907, 93330 and 65687 bytes (total 559924). The repaired DBLP download path (`curl | head -c`, tolerance of curl exit 23, final-size check) was only syntax-checked and dry-run; it has NOT been exercised by a real fetch after the repair.

## 4. Spot-check of dataset claims against official sources (read-only, 2026-11-19)

Small `curl` fetches of the cited official pages. No mismatches.

| Dataset | Claim in manifest | Official source checked | Result |
|---|---|---|---|
| DBLP | CC0 1.0 primary, ODC-BY 1.0 secondary | https://dblp.org/xml/README.txt (lines 16, 25-29) | matches |
| DBLP | `dblp.xml.gz` Last-Modified Thu, 19 Nov 2026 01:09:49 GMT; Content-Length 1121912347 | HTTP HEAD on https://dblp.org/xml/dblp.xml.gz | matches |
| DBLP | published md5 23ed324283722270b75f628e28b3199f | https://dblp.org/xml/dblp.xml.gz.md5 | matches |
| OpenAlex | "all data is CC0" | https://docs.openalex.org/how-to-use-the-api/api-overview | matches |
| OpenAlex | about 745 GB (works about 615 GB), about 626M records, September 2026 | https://docs.openalex.org/download-all-data/openalex-snapshot | matches |
| Crossref | "almost none of the metadata is subject to copyright, and you may use it for any purpose"; some abstracts may be copyrighted | https://www.crossref.org/documentation/retrieve-metadata/rest-api/ | matches |
| ORCID | Public Data File under CC0 1.0; attribution requested | https://info.orcid.org/public-data-file-use-policy/ | matches |
| ORCID | DOI 10.23640/07243.34697766.v1, published 2026-10-22T08:03:59Z, license CC0 | https://api.figshare.com/v2/articles/34697766 | matches |

Not spot-checked: the ORCID file size (581917545024 bytes) and the Crossref API result counts (75 for the sample filter). The md5 of the full DBLP dump was not verified locally because the full file is not downloaded.

## 5. Repository checks

- `git status -sb --ignored` after the run: only expected paths. Untracked: `datasets/` (README, manifest, samples, schemas, scripts), `modules/core` sources/resources/tests, `docs/agent-runs/phase-03/`. Modified: `.gitignore`. Deleted: the two `modules/core` `.gitkeep` files. Ignored: `.claude/.last-test-run`, `.claude/settings.local.json`, `datasets/local-untracked/`, `project/project/`, `target/`.
- No tracked or untracked file over 500000 bytes (checked with `ls -l`). `du -sk datasets` reported 666 KB including the ignored local ORCID file.
- No secrets or `.env*` files; the manifest validator found no credential, ARN or account-id patterns in 14 committed dataset files.
- `datasets/local-untracked/` (one fictitious-account ORCID record) is ignored by `.gitignore:27`; it must never be committed.
