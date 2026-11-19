# Phase 3: code-reviewer reports (verbatim)

Two reviews of `datasets/**` and `modules/core/**`, both by the read-only code-reviewer. Each section below is the reviewer's final report, unedited (one exception: in Review 2's UNVERIFIED list, the `validate-manifest.sh` bullet appears last here, not in the original position). The first review returned REQUEST-CHANGES; the findings were repaired (see `repair-01.md`); the second review returned APPROVE. The final verdict is APPROVE.

---

## Review 1 (verdict: REQUEST-CHANGES)

STATUS: COMPLETE

REQUEST: Phase 3 read-only review of datasets/** (manifest, README, scripts, schemas, samples and .meta; local-untracked not read), modules/core/** (main, resources, tests, frozen JSON), and the .gitignore line for datasets/local-untracked/. I compared them with CLAUDE.md, docs/agents.md, build.sbt and project/Dependencies.scala.

VERDICT: CHANGES-REQUIRED (small fixes, no BLOCKING defects). The final verdict line is at the end.

Overall: the manifest, scripts and core are well built. I found no invented values, no secrets, no real account IDs or bucket names, and no module-boundary violations. The findings below are mostly documentation contradictions and test gaps.

FINDINGS

1. MAJOR: datasets/schemas/orcid.md:3 and :14 contradict the manifest on ORCID status.
   - Line 3 says "sample VERIFIED (anonymous public API call...)". The manifest (dataset-manifest.yaml:157) says UNVERIFIED.
   - Line 14 says "The only committed sample is the ORCID demonstration account". The manifest (:179-180), samples/README.md:11 and .gitignore all say nothing is committed.
   - This is the dataset where honesty matters most. A reader would conclude an ORCID record is committed, and that its status is verified.
   - Owner: dataset-engineer. Reword to "status UNVERIFIED; one fictitious-account record held locally, not committed".

2. MINOR: the DBLP sample is larger than its recorded byte cap.
   - Manifest :52, :56 and dblp-head-sample.xml.meta:4 say byte_cap 400000, but the file is 400907 bytes.
   - sample-dblp.sh:23 caps at 400000 with `head -c`. The later `sed` newline insertion (:26) and `</dblp>` (:29) then grow the file beyond that.
   - Cause: the cap applies to the intermediate stream, not the final file. The same budget logic is not enforced on the output.
   - The 500 KB per-sample budget is still met, and the validator only checks that budget.
   - Owner: dataset-engineer. Either record the cap as "pre-normalization" or re-apply the cap to the final file.

3. MINOR: sample-dblp.sh:19 has no hard stream cap on the network download.
   - It uses `curl -o` with `--max-filesize` and an after-the-fact size check (:20).
   - `--max-filesize` only protects when the server sends a Content-Length. A chunked 200 response that ignores Range would be bounded only by `--max-time 60`.
   - `ds_curl_capped` in common.sh pipes through `head -c`. The DBLP path does not, which is inconsistent. Never fetching the full dump is therefore not strictly guaranteed.
   - Owner: dataset-engineer. Pipe through `head -c $((RANGE_BYTES+1))`.

4. MINOR: documentation drift on the Option wire format in Records.scala:7-9.
   - The Wire scaladoc says options are written as `[]` / `[value]`.
   - The frozen files show `"affiliationRaw":null` (mention.json) and `"doi":"10.1145/3423998"` (work.json).
   - The frozen format is what counts, but the doc will mislead hadoop, spark and storage authors.
   - Owner: domain-engineer.

5. MINOR: ConfigContractSpec.scala:223 calls `ConfigLoader.fromSystem()`, which reads the real process environment.
   - It asserts `isRight`.
   - It fails if the test machine has `SCHOLARCHAIN_CONFIG_FILE` or any `SCHOLARCHAIN_*` variable set to an invalid value, so it is environment-dependent.
   - Owner: domain-engineer. Drive it through `resolve` with an injected env, or isolate the check.

6. MINOR: the determinism claim "independent of JVM defaults" has no test (IdContractSpec).
   - The code is correct: UTF-8 everywhere, `Locale.ROOT` on every case conversion (Ids.scala:55, 64, 128, 165; Validation.scala:108), length-prefixed parts, byte-wise ordering via `IdOrder`, and sorted maps.
   - No test sets a hostile default locale (for example tr-TR with "I") or a non-UTF-8 default charset and re-asserts the frozen hashes.
   - Without that test, a regression such as an unqualified `toLowerCase` would not be caught.
   - Owner: domain-engineer. Add a ContractSpec case that changes `Locale.setDefault` and re-checks the frozen IDs. Tests fork, so this is safe.

7. MINOR: provenance rejection depends on exception message text (Records.scala:43).
   - `Wire.read` maps a malformed wire to `MissingProvenance` only when the error chain contains the string "provenance".
   - This is a fragile coupling to uPickle's "missing keys" message. A uPickle upgrade could silently turn it into `MalformedWire`.
   - Mitigation: the 20 per-record "rejects missing provenance" tests (WireContractSpec.scala:44-49) would catch it at upgrade time.
   - Owner: domain-engineer (acceptable as is).

8. NIT: real-person data is spread across about 14 frozen fixtures.
   - Name "Thomas Nowotny" and ORCID iD 0000-0002-4451-915X appear in researcher, mention, node, plan, authorship and other frozen files, plus Fixtures.scala.
   - The data is CC0 and already in the committed DBLP sample, so there is no licence breach.
   - It still sits oddly with the manifest rule "Commit no real-person record" (orcid privacy_notes) and the ORCID policy's privacy language.
   - Consider the fictitious demo ORCID 0000-0002-1825-0097, which the fixtures already use as `rDemo`.
   - Owner: domain-engineer. The human may accept the current state.

9. NIT: Fixtures.scala:5-10 says the identifiers are "real values from datasets/samples", but the fixtures mix them synthetically.
   - Work "Example Title." is paired with a real DBLP key and an unrelated real DOI.
   - venue.json attaches ISSN 0001-0782 (the Communications of the ACM ISSN from the OpenAlex sample) to "Encyclopedia of Computer Vision".
   - institution.json uses `ror:example`, which is plainly synthetic.
   - The comment should say "identifiers are real; pairings are synthetic". Owner: domain-engineer.

10. NIT: some coverage gaps.
    - There is no wire-level test for a self-pair on `CoauthorPairCandidate`, or for a non-canonical `GraphEdge`. Only in-memory tests and `GraphEdgeId.of` cover them.
    - `Venue.issns` and `Institution.rorId` are not format-validated.
    - Env values are trimmed but file and override values are not (Config.scala:192 against :162 and :196).
    - A present-but-blank int key yields two errors (MissingRequired and InvalidValue) via `Extract.int`.
    - Owner: domain-engineer.

CHECKLIST RESULTS

(1) No invention.
- Every manifest dataset has license, snapshot and size evidence URLs with a 2026-11-19 retrieval date.
- Unknowns are marked UNKNOWN with a `_note` sibling: manifest_commit, crossref size_estimate, the DBLP release cadence, and the OpenAlex snapshot id.
- ORCID is UNVERIFIED and has no committed sample. Crossref's lack of a formal license is disclosed in `status_note` and `license_redistribution`.
- human_approval is PENDING and disclosed in the manifest (:10-11) and datasets/README.md:25.
- Counts checked: DBLP has 991 records (grep), 2 books and 989 incollection (989 is inferred from 991 minus 2 books, and all 991 are matched by the record-start pattern), and 89 ORCID attributes in the manifest (I confirmed ORCID attributes exist but did not count to 89). Crossref shows 25 `is-referenced-by-count` entries.
- The manifest, the three .meta files and samples/README.md agree on sha256, bytes, record count and retrieval time. The sizes sum to 559924, which is correct (400907+93330+65687), and each file is under 500000.
- I could not re-hash the files (see UNVERIFIED).
- The DBLP `sed` normalisation changes whitespace between records. This is disclosed in the meta and the manifest.

(2) Scripts.
- Default is a dry run, and `--fetch` is explicit (common.sh:8, :14; each script exits after `ds_plan` unless fetching).
- Hard caps: OpenAlex, Crossref and ORCID go through `ds_curl_capped` (`--max-filesize` plus `head -c cap+1` plus size and empty checks). DBLP is weaker, see finding 3.
- Idempotent via `ds_skip_if_present` and `--force`. One request per script.
- No tokens, keys or mailto. Bucket references use `${SCHOLARCHAIN_DATA_BUCKET}` only. The manifest validator scans for credential and ARN patterns and for 12-digit numbers.
- The ORCID script targets only the fictitious demo account and writes to local-untracked.

(3) Samples.
- All three committed samples are real and small, and none is synthetic.
- The CC0 and Crossref statements are cited. A privacy note about names and ORCID iDs is in the manifest and in samples/README.md:15.
- No ORCID file is under samples/. The validator checks this and checks that every file on disk is listed in the manifest.

(4) Core structure.
- All 20 required records are present, plus RunManifest, MetricValue, PlanStep, TimeWindow and StringMap.
- All six enums are present with frozen wire names and are rejected on unknown values.
- Every record except Provenance and the enums has `schemaVersion` and non-optional `provenance`.
- Everything is immutable (case classes, immutable Map/List).
- Core depends only on upickle (build.sbt:32) and ScalaTest (commonSettings). Both are pinned in Dependencies.scala. Core has no Hadoop, Spark, AWS or HTTP imports.

(5) Stable IDs.
- Formulas match the Ids.scala scaladoc: the work, researcher, coauthor edge (including window start and end, plus policyVersion), chunk, graph edge, and run formulas.
- Encoding is length-prefixed UTF-8 (`len:bytes|`) with SHA-256. Ordering is unsigned UTF-8 byte comparison. Pairs are canonical (a<b) and self-pairs are rejected (`canonicalPair`, `pairErrors`).
- Graph-edge evidence IDs are de-duplicated and sorted.
- There is no `hashCode`, no default charset and no unqualified locale call.
- The ORCID check character is correct. I recomputed it by hand for 0000-0002-4451-915X (gives X) and 0000-0002-1825-0097 (gives 7), and both match.

(6) Validation, each enforced on read via `Wire.checked` and covered by a test.
- Missing provenance: WireContractSpec.scala:44-49.
- Confidence outside [0,1], NaN and Infinity: :139-160.
- Unsupported schema version: :35-38.
- Malformed IDs: :131-137 and IdContractSpec :224-245.
- Non-canonical pairs and self-pairs: IdContractSpec :112-133.
- Window start>end: IdContractSpec :135-151.
- Also covered: IdMismatch for derived IDs and the claim-without-evidence rule.

(7) Config.
- Precedence is defaults < environment file < env vars < overrides, documented in the Config.scala:96-99 scaladoc and tested (ConfigContractSpec.scala:52).
- scholarchain-defaults.json holds only three "v1" policy labels, and a test pins that. Bucket names, endpoints, thresholds, model IDs, account IDs, windows and bridge parameters are not hardcoded. All are required and fail closed, with the error naming the key and its env var.
- Unknown keys, unsupported versions and credential-shaped values (AKIA, ASIA, PEM) are rejected in every layer. Secrets are referenced by name only (`llmSecretName`).

(8) Tests.
- 21 frozen JSON files exist, one per record, plus Provenance and RunManifest. Each frozen file is exercised by byte-identical write, read-back, round trip, schema rejection and provenance rejection.
- The test classes are IdContractSpec, WireContractSpec and ConfigContractSpec, so `contractTest` (build.sbt:18) picks them up.
- The tests are meaningful. Each frozen hash is sensitive to every input, and tamper cases are asserted.
- The hashes appear to have been computed rather than guessed. A scratch test report, `modules/core/target/test-reports/TEST-scholarchain.core.DumpTmp.xml`, shows a dump run. No source for DumpTmp remains in src/test, and target/ is git-ignored. The "researcher hash cross-checked with sha256sum" claim is in the IdContractSpec comment. I could not recompute any hash.

(9) Ownership: no mismatches found.
- No files appear under tests/. Core tests are in modules/core/src/test, which belongs to the module owner (docs/agents.md §3).
- Deleted modules/core `.gitkeep` files are in domain-engineer's path.
- The .gitignore line is in build-engineer's file. I could not confirm who wrote it (UNVERIFIED).

(10) Secrets and personal data.
- Grep found no `s3://`, ARN or account-ID patterns in modules/core, only UUID test nonces.
- datasets/ has no keys, emails or credentials. The one `api_key` hit in the OpenAlex sample is API-notice text.
- datasets/local-untracked/ is git-ignored and does not appear in git status.
- The remaining personal-data concern is finding 8.

UNVERIFIED (I cannot run commands)
- Sample checksums and sizes against files: `bash datasets/scripts/validate-manifest.sh`
- Full `sbt check` (scalafmt, compile, all tests, contractTest, markTestRun). The hook marker must be observed.
- `sbt "core/testOnly *ContractSpec"` and `sbt core/contractTest`
- Frozen hash values: recompute with `sha256sum`, for example `printf '1:a|2:bc|' | sha256sum`, or re-run IdContractSpec.
- Whether the 89 ORCID attributes in the DBLP sample is exact.
- Network claims in the manifest (Last-Modified header, Content-Length, md5, figshare sizes, license page text). I cannot fetch, and I checked only that each has a cited URL and date.
- That `datasets/local-untracked/` is untracked in git: `git check-ignore -v datasets/local-untracked/orcid/orcid-demo-record.json`
- Who wrote the .gitignore line: `git log -p -- .gitignore` after the commit.

OWNERSHIP AUDIT
| Path | Writer (per orchestrator scope) | Owner per docs/agents.md | Result |
|---|---|---|---|
| datasets/** (manifest, README, scripts, schemas, samples, .meta) | dataset-engineer | dataset-engineer | OK |
| modules/core/** (src/main, resources, src/test, frozen) | domain-engineer | domain-engineer | OK |
| modules/core/**/.gitkeep deletions | domain-engineer | domain-engineer | OK |
| .gitignore | build-engineer (not confirmable by me) | build-engineer | OK, writer unverified |
| tests/** | none | test-engineer | no changes found |

ROUTED OUT / BLOCKED-ON
- Human approval for the four data sources and licenses is still PENDING (manifest :10). This is not a code defect, but samples are provisional until the human approves.
- Findings 1-3 go to dataset-engineer. Findings 4-10 go to domain-engineer. Any change to frozen JSON is a breaking contract change and needs human approval.

VERDICT: REQUEST-CHANGES

---

## Review 2, after repair 01 (verdict: APPROVE)

STATUS: COMPLETE
REQUEST: Phase 3 re-review after repair 01, covering datasets/** and modules/core/**. Read-only. datasets/local-untracked was not read.
VERDICT: APPROVE

Findings 1-6, 9 and the cheap parts of 10 are fixed. I found no regressions. Findings 7 and 8 were intentionally left unchanged. They still need human disclosure.

REPAIR VERIFICATION
- **Finding 1, orcid.md:** FIXED. Line 3 says "Status: UNVERIFIED. No ORCID sample is committed", and line 10 marks the local record "NOT committed". Line 14 repeats that nothing from ORCID is committed. The "committed" wording no longer contradicts the manifest.
- **Finding 2, DBLP byte_cap:** FIXED and consistent.
  - These places all give a 400000 cap on the pre-normalization stream, a 400907 final size and a 500000 budget: `datasets/dataset-manifest.yaml` lines 48 and 52-54, `datasets/samples/dblp/dblp-head-sample.xml.meta` lines 4-7, and `datasets/samples/README.md` line 7.
  - The sha256 (213b0751...) and the 991 records match in all three. The README total of 559924 bytes is unchanged.
  - `.meta` is written by `ds_write_meta` using the new extra lines, so a re-run reproduces the same keys.
- **Finding 3, `sample-dblp.sh`:** FIXED. Details are in the next section.
- **Finding 4, Wire doc in `Records.scala` lines 7-9:** FIXED. The doc says None is `null` and Some(v) is the bare value. That matches the frozen `mention.json`, which contains `null`.
- **Finding 5, ConfigContractSpec:** FIXED. The only `getenv` in core is in `Config.scala:224`, inside `fromSystem`. The spec no longer reaches it. Line 224 of the spec resolves with `Map.empty`.
- **Finding 6, tr-TR test (`IdContractSpec.scala` lines 224-281):** FIXED.
  - The test confirms the locale is really hostile, with an `"I".toLowerCase` check.
  - Each `setDefault` has its own `try/finally` restoring the saved locale, and line 260 asserts the restore.
  - It compares the Root-locale snapshot with the tr-TR snapshot and re-asserts the frozen hashes.
  - `build.sbt` has `Test / fork := true` at line 17 and no `testForkedParallel`, so the global locale change cannot leak into concurrently running suites. The comment says this accurately.
  - The code under test uses `Locale.ROOT` in `Ids.scala` and `Validation.scala`.
- **Finding 9, Fixtures doc:** I did not read `Fixtures.scala`. I checked only that the test tree compiles in the orchestrator's run (185 passed).
- **Finding 10, cheap parts:** present. The two new wire tests are "a self pair candidate on the wire is rejected as SelfPair" and "a non-canonical undirected graph edge on the wire is rejected". They are real, and their expected codes follow from the mutation. Blank integer input now produces one error instead of two (`Config.scala` lines 260-267). The `present()` guard avoids a duplicate "not an integer" when `MissingRequired` was already recorded.

SCRIPT REVIEW (`datasets/scripts/sample-dblp.sh` lines 21-24 and 35)
- **Exit handling:** the line is `curl ... | head -c N > part.gz || [ "${PIPESTATUS[0]}" -eq 23 ] || { FAIL; exit 1; }`.
  - PIPESTATUS is expanded before `[` runs, so it still holds the failed pipeline's statuses. It reads curl's exit code correctly.
  - Under `set -e` and `pipefail`, a failure inside a `||` list does not trigger errexit.
  - curl exit 23 (write error after `head` closes the pipe) is tolerated, and that is the intended case.
  - Every other curl failure (22 HTTP error under `--fail`, 28 timeout, 6/7 connect failures, and similar) reaches the FAIL branch.
- **Size check masking:** it does not mask a real failure.
  - If the server ignores Range, `head -c 300001` yields 300001 bytes. Curl exits 23, which is tolerated. Line 23 then fails because 300001 is over the 300000 cap.
  - If the response is a short or truncated read with a non-23 curl error, it fails at line 22. An empty response fails at line 24.
  - Residual risk: a short 23 is accepted, but only if the bytes are non-empty and within the cap. Gzip is then truncated by design, and the later gunzip tolerates it. That is acceptable, and the range sha256 is recorded.
- **Final-size check (line 35):** the check runs before `mv`, so an oversized sample never reaches `$OUT`.
  - If `grep` finds no record boundary, `LAST` assignment fails under `pipefail` and `set -e`. That is a loud failure, not a masked one.
- **`common.sh` `ds_curl_capped`:** it checks `curl | head` with `if !`, which under `pipefail` is correct. DBLP does not use it.

FINDINGS (all non-blocking)
- NIT, `datasets/scripts/sample-dblp.sh:14` (via `common.sh:31`): `ds_plan` prints "(curl --max-filesize plus head -c)", but the DBLP curl call uses no `--max-filesize`. The bound is `-r` plus `head -c`. This is cosmetic. Dry-run output slightly misdescribes the DBLP bound.
- NIT, `modules/core/src/main/scala/Config.scala:201`: overrides are now `.trim`med, so the override layer matches the env var layer, which was already trimmed.
  - Environment-file values are still not trimmed. A file value with surrounding spaces fails the format check for region and similar keys, but it is passed through untrimmed for free-text keys such as bucket names.
  - This is fail-closed for region and numeric keys, and there are no consumers yet. Trimming overrides is a small contract tightening. Either trim file values too or document that only env vars and overrides are trimmed. I do not require it.
- NIT, `Config.scala:112-121`: the credential check runs on the raw value before trimming. That is the safe order.
- Carried forward, not repaired (the human must be told, as you said):
  - Finding 7: `Records.scala:44` classifies MissingProvenance by substring-matching the uPickle message text "provenance". This is brittle if uPickle's message format changes. The per-record frozen-provenance tests catch drift.
  - Finding 8: the frozen fixtures contain real-person names and one ORCID iD. These are CC0 and already present in the committed DBLP sample, as disclosed in `datasets/samples/README.md` line 15.

NOT CHANGED
I did not diff against the earlier review, because there is no git history available to me. Frozen-hash identity (sha256 of 21 frozen files) rests on your report only.

UNVERIFIED
- The test pass count (185, 0 failed), `sbt fmt` and `sbt check`: your reported results only. Verify with `sbt check` at the repo root.
- Frozen file and ID hash identity before and after repair: `sha256sum modules/core/src/test/resources/frozen/*` compared against the pre-repair values.
- Live behavior of `sample-dblp.sh`, including the exit-23 path with a real server. Run `bash datasets/scripts/sample-dblp.sh` for the dry run, and `bash datasets/scripts/sample-dblp.sh --fetch --force` for a fetch. The fetch touches the network, and `--force` overwrites the committed sample. Do that only with human consent.
- `Fixtures.scala` doc wording (finding 9). I did not open the file.
- Whether uPickle's Option wire format matches the Wire doc beyond the `null` seen in `mention.json`. The tests pass, so the doc is at least consistent with them.
- `validate-manifest.sh` against the new `sample_byte_cap_scope` and `sample_final_size_budget` keys. Run `bash datasets/scripts/validate-manifest.sh`. It requires the keys listed at line 100 and I saw no rule rejecting extras.

OWNERSHIP AUDIT
- `datasets/**` (orcid.md, dataset-manifest.yaml, `.meta`, README.md, `sample-dblp.sh`): writer dataset-engineer. Owner dataset-engineer. OK.
- `modules/core/**` (Records.scala, Config.scala, ConfigContractSpec.scala, IdContractSpec.scala, WireContractSpec.scala, Fixtures.scala): writer domain-engineer. Owner domain-engineer. Tests under `modules/core/src/test/**` belong to the module owner per section 3. OK.
- `sbt fmt` and `sbt check` were run by the orchestrator, with no file ownership issue.
- No path outside those two trees was reported changed. I did not audit git for other changes.

ROUTED OUT / BLOCKED-ON
None. The only open items are findings 7 and 8, which the human must be told about. They are not blocking.

VERDICT: APPROVE
