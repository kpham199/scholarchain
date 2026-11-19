# Phase 3: agent reports (verbatim)

Two sections follow, one per agent, in the order they ran. Each is the subagent's final report, unedited except for one wording change: in section 1, risk 9, the phrase "until the orchestrator commits" was changed to "until it is committed". A third, short build-engineer change (one `.gitignore` line) is summarised at the end. Provenance: both main reports were returned to the session as hand-back messages on 2026-11-19. The harness flagged none of them for instruction-shaped text.

---

## Section 1: dataset-engineer

1. STATUS: BLOCKED-ON (owner: human) for approval of the four data sources and their licenses. All the work is done and `validate-manifest.sh` passes. The manifest records `human_approval: PENDING`, so treat the committed samples as provisional until the human approves. The full `sbt check` was NOT run, because I changed no sbt-covered file.

2. REQUEST: Phase 3 step 1. Build `datasets/` (manifest, bounded sampling scripts, validator, real samples, schema notes) for DBLP, OpenAlex, Crossref and ORCID.

3. FILES CHANGED (all created, all under C:\Users\kalvi\scholarchain\datasets\):
- dataset-manifest.yaml
- README.md
- scripts/common.sh, sample-dblp.sh, sample-openalex.sh, sample-crossref.sh, sample-orcid.sh, validate-manifest.sh
- schemas/dblp.md, openalex.md, crossref.md, orcid.md
- samples/README.md
- samples/dblp/dblp-head-sample.xml and .meta
- samples/openalex/openalex-works-sample.json and .meta
- samples/crossref/crossref-works-sample.json and .meta
- local-untracked/orcid/orcid-demo-record.json and .meta. This is an untracked local file that must NOT be committed.
- Nothing was committed or pushed. Nothing outside `datasets/` was touched. I did not read `.claude/.last-test-run`.
- Scratch files went to the session scratchpad only. I briefly made and deleted `C:\Users\kalvi\manifest.bak.tmp` for the negative test.

4. COMMANDS RUN (all run from the repo root, exit codes as observed):
- Tool check: `command -v` for bash, curl, sha256sum, gzip, head, awk, sed, grep, date, wc, tr. All present. jq is MISSING. The `python`/`python3` entries are Windows Store stubs that do nothing, so I used no Python.
- `curl` GETs of the official pages and headers, all with `--max-filesize` or tiny pages:
  - dblp: /xml/, /xml/README.txt, /xml/CHANGES.txt, /xml/dblp.xml.gz.md5, a HEAD request on dblp.xml.gz
  - OpenAlex: docs overview and snapshot pages
  - Crossref: REST docs and tips pages
  - ORCID: bulk-data page, use-policy page, public-client terms, `pub.orcid.org` person and record calls
  - figshare API: article 34697766
- Four dry runs, exit 0 each: `bash datasets/scripts/sample-dblp.sh` (then `sample-openalex.sh`, `sample-crossref.sh`, `sample-orcid.sh`). Each printed its plan, URL, byte cap, output path and `DRY RUN (no network)`.
- Real fetches, exit 0 each: `bash datasets/scripts/sample-<id>.sh --fetch`. I then re-ran `sample-dblp.sh --fetch --force` (exit 0) after fixing a bug where records were glued together and the cut broke the XML. I re-ran `sample-orcid.sh --fetch --force` (exit 0) to refresh the local meta after moving the file.
  - dblp: byte cap 400000 xml / 300000 compressed. Output 400907 bytes, 991 records, sha256 213b07513de376162a566b767abd551a507f605b082c1ce63e3f3f57da3ebdd0. The range part's sha256 is 1f9e1ace5a00234bb2ea5637639ab158f7c8ab080da6a577b4a58669413a9bd6.
  - openalex: cap 200000. Output 93330 bytes, 25 records, sha256 8335499316c6fb929725af585f1c4ee55094763f88b486b1800312861ead812f.
  - crossref: cap 200000. Output 65687 bytes, 25 records, sha256 aec70a4e061b1de09cfb5b8684cb402dca475ecc090365972bac399fac038778.
  - orcid (local only): cap 100000. Output 22690 bytes, sha256 f91a19062484c7a63d703beb7229e1b16a12db7f70fe330b188e2c692f452135.
- `bash datasets/scripts/validate-manifest.sh`: the first run exited 1 on a false positive (the md5 hex string looked like a 12-digit number). I fixed the check, and the final run exited 0 with `RESULT: PASS (0 errors)`.
- Negative test on a temporary manifest edit: exited 1 and reported `FAIL: empty value` (4 lines) and `FAIL: openalex: sha256 mismatch`, with `RESULT: FAIL (2 errors)`. I restored the manifest, and the next run passed.
- `git status --short` showed only untracked `datasets/` paths.

5. TESTS: `sbt check` NOT RUN. Everything I changed is under `datasets/`, which `sbt check` does not cover. The repo's Stop hook may still ask for it. The validator is the check for this change: `bash datasets/scripts/validate-manifest.sh` gave PASS, 0 errors. Passing checks:
- schema_version is 1.
- No empty values.
- All required fields are present on 4 datasets.
- Every `UNKNOWN` has a sibling `_note`.
- Sample sha256 and size match the manifest, and the `.meta` sidecars match.
- Each sample is under 500000 bytes. The total of 559924 bytes is under 2 MB.
- Samples on disk equal the manifest list.
- No ORCID file under `samples/`.
- No credential or AWS ARN or account-id patterns in 14 committed files.
- Every `s3://` reference uses `${SCHOLARCHAIN_DATA_BUCKET}`.
- Every schema_ref file exists.

6. PROVENANCE (all retrieved 2026-11-19):

| id | status | license (evidence URL) | snapshot / version (evidence URL) | sample |
|---|---|---|---|---|
| dblp | VERIFIED | CC0 1.0, with ODC-BY 1.0 as a secondary license. Attribution is not required (a link is welcome). Redistribution is allowed. https://dblp.org/xml/README.txt | `dblp.xml.gz` Last-Modified Thu 19 Nov 2026 01:09:49 GMT; Content-Length 1121912347 bytes; published md5 23ed324283722270b75f628e28b3199f. https://dblp.org/xml/dblp.xml.gz, https://dblp.org/xml/, https://dblp.org/xml/dblp.xml.gz.md5. The md5 was NOT verified locally, because the full file was not downloaded. | 991 records, 400907 bytes |
| openalex | VERIFIED | CC0, from the docs statement "all data is CC0". https://docs.openalex.org/how-to-use-the-api/api-overview | Live API. The snapshot page cites about 745 GB compressed and about 626M records as of the September 2026 release. https://docs.openalex.org/download-all-data/openalex-snapshot | 25 works, 93330 bytes |
| crossref | VERIFIED, with a caveat | No formal license named. The page says "almost none of the metadata is subject to copyright, and you may use it for any purpose. Some abstracts ... may be subject to copyright", so the sampler excludes abstracts. https://www.crossref.org/documentation/retrieve-metadata/rest-api/ | Live API. The sample filter returned 75 results. | 25 works, 65687 bytes |
| orcid | UNVERIFIED | The Public Data File is CC0. Attribution is requested, and the policy asks users to respect privacy and publicity rights. https://info.orcid.org/public-data-file-use-policy/ and the figshare license field. The terms for Public API output are UNKNOWN: https://info.orcid.org/public-client-terms-of-service/ grants a limited non-commercial license and does not name CC0. | The 2026 Public Data File: figshare DOI 10.23640/07243.34697766.v1, published 2026-10-22T08:03:59Z, 13 files, 581917545024 bytes. https://api.figshare.com/v2/articles/34697766 | None committed. The local-only file is the record of ORCID's fictitious demo account 0000-0002-1825-0097. |

7. ROUTED OUT:
- The `modules/core` record and serialization contracts (work, author mention, venue, affiliation, citation) go to domain-engineer. The schema notes only give candidate mappings.
- Entity-match policy for DOI case, DBLP homonym suffixes like "Manish Singh 0001", and Crossref references that have no DOI goes to entity-resolution-engineer.
- A `.gitignore` entry for `datasets/local-untracked/` goes to build-engineer. I cannot edit `.gitignore`, so until it is added, the ORCID local file will show as untracked and could be committed by accident.

8. BLOCKED-ON (owner: human):
- Approval of the four data sources and licenses. Open points:
  - Crossref has a statement but no formal license text.
  - ORCID API output has unknown redistribution terms, so I did NOT commit an ORCID sample. ORCID's status is UNVERIFIED for that reason.
  - The ORCID Public Data File itself is CC0.

9. RISKS AND FOLLOW-UPS:
- **dblp.org bot challenge:** the dblp.org web pages and the search API returned an Anubis bot-challenge page (HTTP 202). I did not bypass it. This is why the DBLP license was read from `/xml/README.txt` rather than the FAQ or copyright page, and why no search-API sample exists.
- **DBLP sample is not representative:** it is a non-random prefix of the dump, 989 `incollection` records (encyclopedia chapters) plus 2 books. It has no article or inproceedings records, and no DOI overlap with the OpenAlex or Crossref samples. If entity-resolution or spark need coauthorship or cross-source linking fixtures, the human has to choose a bigger or targeted DBLP subset.
- **DBLP prefix may drift:** the head of the dump may change when dblp rebuilds it, so the sample is reproducible only through its recorded sha256.
- **OpenAlex and Crossref samples:** both were fetched anonymously from live APIs, so they cannot be reproduced exactly. OpenAlex anonymous access shares a free daily budget per IP. I created no API key, as instructed.
- **Full-corpus sizes:** DBLP is about 1.1 GB, OpenAlex about 745 GB, and ORCID about 582 GB. None was fetched, and none should be without an approved size and cost estimate. The Crossref public data file size is UNKNOWN: the page I tried returned 404.
- **Other UNKNOWN values** (each with a note in the manifest):
  - the git commit of the manifest, until it is committed;
  - the OpenAlex snapshot release id and cadence;
  - the dblp release cadence;
  - the subset rule for full runs;
  - the contents of the ORCID archives (not inspected);
  - dblp record types other than `incollection` and `book` (cited from the DTD only; the DTD is not committed).
- **Guard hook:** `.claude/hooks/guard-dangerous.sh` fails closed when a script sources a file through a variable path (`$HERE/common.sh`) or when a command mentions scripts by a non-root-relative path. My scripts therefore use `source datasets/scripts/common.sh` and must be run from the repo root. This is documented in `datasets/README.md`. Tell factory-engineer if the guard's script-path resolution should change.
- **Personal data:** the DBLP sample has 89 ORCID iD attributes for real researchers. The OpenAlex sample has some ORCID iDs. All are public CC0 metadata, and the sample README says so.
- **Manifest validator:** it is a text-pattern check, not a YAML parser. Keep each value on one line.

---

## Section 2: domain-engineer

1. STATUS: COMPLETE (`sbt check` exit 0, 182 tests passed, 0 failed)

2. REQUEST: Phase 3 step 2. Create the `modules/core` domain model: records, enums, stable IDs, validation, uPickle serialization, a layered config loader, and frozen-contract tests.

3. FILES CHANGED (all inside modules/core/**)
- Created in src/main/scala:
  - `Validation.scala` (ValidationCode, ValidationError, ContractViolation, Validator, Schema, helpers)
  - `Ids.scala` (Hashing, Names, Orcid, IdOrder, typed IDs)
  - `Enums.scala` (the 6 enums)
  - `Records.scala` (Wire, StringMap, TimeWindow, Provenance and all records, RunManifest)
  - `Config.scala` (ConfigKeys, ConfigLoader, Settings)
- Created `src/main/resources/scholarchain-defaults.json`.
- Created in src/test/scala:
  - `Fixtures.scala`
  - `WireContractSpec.scala`
  - `IdContractSpec.scala`
  - `ConfigContractSpec.scala`
- Created 21 frozen JSON files in `src/test/resources/frozen/` (work, mention, researcher, authorship, team, pair, edge, metrics, venue, institution, topic, decision, node, gedge, evidence, bundle, plan, claim, answer, manifest, prov).
- Deleted `modules/core/src/main/scala/.gitkeep` and `modules/core/src/test/scala/.gitkeep`, because real files now sit in both directories.
- A temporary `DumpTmp.scala` was used to compute the frozen values and then deleted.
- Nothing outside modules/core was touched. The build was not changed. Nothing was committed.

4. COMMANDS RUN (exit status)
- `sbt -batch core/compile`: first run exit non-zero (6 compile errors, fixed); second run exit 0.
- `sbt -batch "core/testOnly *DumpTmp"`: first run failed to compile; second run exit 0. Used to compute and print the frozen values.
- `printf ... | sha256sum` (two calls, exit 0): independent cross-check of the hashes.
- `sbt -batch fmt`: exit 0.
- `sbt check` (first run): exit 1, 21 test failures, all from my own test bugs (a wrong NFD test string, and the missing-provenance message detection).
- `sbt -batch "core/testOnly *WireContractSpec"`: exit 0 after the fix.
- `sbt fmt`: exit 0.
- `sbt check` (final, exact command): exit 0. Output tail:
  - `Total number of tests run: 182`
  - `Suites: completed 3, aborted 0`
  - `Tests: succeeded 182, failed 0, canceled 0, ignored 0, pending 0`
  - `All tests passed.`
  - `markTestRun: formatting, compilation and all tests passed.`
  - `[success]`
- The PostToolUse format hook reported "scalafmt CLI not on PATH" after each edit. The files were formatted by `sbt fmt` instead, and `scalafmtCheckAll` passed inside `sbt check`.

5. TESTS: `sbt check` PASS. 182 tests ran in 3 suites (`WireContractSpec`, `IdContractSpec`, `ConfigContractSpec`) under `test` and again under `contractTest`. The `*ContractSpec` names already match the `contractTest` filter, so no build change is needed.

6. PROVENANCE
- Inputs: CLAUDE.md, build.sbt, project/Dependencies.scala (Scala 3.3.9, uPickle 4.4.3, ScalaTest 3.2.20), datasets/schemas/{dblp,orcid}.md, datasets/dataset-manifest.yaml, datasets/samples/README.md.
- Real sample values used as test input:
  - DBLP key `reference/vision/Elder14` (line 2754 of dblp-head-sample.xml)
  - ORCID `0000-0002-4451-915X` (DBLP sample, trailing X; passes the checksum)
  - DOI `10.1145/3423998` and OpenAlex `W3099376057` (openalex sample)
  - ORCID demo account `0000-0002-1825-0097` (orcid.md)
- Code version in the test provenance: `c96609e`, the HEAD commit shown in git status.
- Frozen hashes came from running the code, not from guessing. `SHA-256("abc")` matches the public vector. `digestParts(["a","bc"])` and the `rid:sc:` hash for `rLocal` were each recomputed with `sha256sum` on the documented byte layout and matched.

Dependencies: only uPickle (Compile) and ScalaTest (Test), both already pinned. Nothing added to core.

**ID formulas**

H(parts) is the lower-case hex SHA-256 of the bytes built from each part as `<UTF-8 byte length in decimal>:<UTF-8 bytes>|`. Length-prefixing makes the encoding unambiguous. No default charset, locale or `hashCode` is used. Hex is formatted by hand.

| ID | Formula |
|---|---|
| WorkId | `work:dblp:<key>`, `work:doi:<lower-case doi, URL and doi: prefix stripped>` or `work:openalex:W<digits>`. Fallback when no source ID exists: `work:sc:` + H("scholarchain-work-v1", norm(title), year, norm(firstAuthorKey)). |
| ResearcherId | `rid:orcid:<ORCID>` when the ISO 7064 mod 11-2 checksum is valid (URL form accepted, X upper-cased). Otherwise `rid:sc:` + H("scholarchain-researcher-v1", source wire name, sourceKey, norm(name)). |
| CoauthorEdgeId | `cae:` + H("scholarchain-coauthor-edge-v1", a, b, startYear, endYear, policyVersion), with a < b. |
| ChunkId | `chk:` + H("scholarchain-chunk-v1", entityId, sourceVersion, docType, ordinal or "", sha256Hex(text)). |
| GraphEdgeId | `gre:` + H("scholarchain-graph-edge-v1", edgeType, "d" or "u", from, to, policyVersion, evidenceCount, sorted distinct evidenceIds...). Undirected edges need from < to; self edges are rejected. |
| RunId | `run:` + H("scholarchain-run-v1", runNonce, jobName, codeVersion, datasetId, datasetVersion, outputLocation, parameters sorted by key as k,v...). |

`norm` is NFKC, trim, `toLowerCase(Locale.ROOT)`, whitespace runs collapsed to one space. dblp homonym suffixes such as `0001` are kept, because they are part of identity.

**Run ID uniqueness without timestamps**
- `RunManifest.runNonce` is a random UUID v4 minted once (`RunManifest.freshNonce()`) and stored in the immutable manifest.
- The runId is a deterministic hash of the manifest content including the nonce. Two runs with identical inputs and parameters therefore get different IDs.
- The ID is recomputed on every read, so a tampered manifest is rejected (IdMismatch).
- I chose this over a bare random UUID so that every ID is a deterministic function of stored content.

**Frozen examples**
- Work IDs: `work:dblp:reference/vision/Elder14`, `work:doi:10.1145/3423998`, `work:openalex:W3099376057`.
- `rid:sc:4c0424b4c56518361dc4baffdfd54c99a07dd3983a8333462f8ba77dbffa360d` (Manish Singh 0001 from the Elder14 key).
- `cae:7ae3b52015ccf09472d35ab6d8119cf2f2a06fa0d5506f6c38eb9b7a853b4b3c`
- `gre:20dbf01fe410e93d0b8be4c85648287618c1e2a89bf2c3a73aafeac4838f4101`
- `chk:47572ef8b6cee9fc316847fa42e03385ff4ced958cb9a4812cd7fd102a52bf40`
- `run:484b7ef3c95110d423a1f63ed9eeb66b9d76a3caded7cae6d7cf215d3def4229`

**Pair canonicalization**
- Order is lexicographic over the unsigned UTF-8 bytes of the full ID string (`IdOrder`).
- Undirected pairs are stored with a < b. A self-pair gives `SelfPair`. A reversed pair gives `NonCanonicalPair`.
- It is enforced in CoauthorPairCandidate, CoauthorEdge, CoauthorEdgeId.of, PublicationTeam (strictly ascending), undirected GraphEdge/GraphEdgeId, and on read.
- `Ids.canonicalPair` sorts the pair for you.

**Schema versions**
- Provenance and every record carry an explicit `schemaVersion` field, currently 1. The 20 required non-enum records plus `RunManifest` all have it, as does `Provenance`.
- `Schema.Supported = {1}`. Any other version, or a missing field, is rejected on read.
- Value objects that are not records (TimeWindow, StringMap, MetricValue, PlanStep) carry no version or provenance of their own. They are versioned through their parent record.

**Serialization**
- Every record has a uPickle ReadWriter wrapped by `Wire.checked`, so reads always validate. Every enum has a ReadWriter with a frozen wire name.
- The enum wire names are:
  - SourceType: dblp, openalex, crossref, orcid
  - MatchOutcome: match, non_match, review
  - EvidenceType: graph_node, graph_edge, document, chunk
  - CollaborationMetric: degree, weighted_degree, betweenness, bridge_score
  - QueryOperation: lookup_researcher, find_coauthors, find_bridges, rank_collaborators, explain_path, retrieve_documents
  - VerificationStatus: supported, partially_supported, unsupported
- Output is deterministic: field order follows the declaration, map keys are sorted, and no whitespace is added.
- Options are written as null (this is what the `affiliationRaw: null` in the sample below shows; the custom option codec I considered was not needed).
- `Wire.read[A]` returns `Either[List[ValidationError], A]`.

**Sample records** (full frozen JSON for all 21 is in `modules/core/src/test/resources/frozen/`)
- Provenance:
  ```
  {"schemaVersion":1,"datasetId":"dblp","datasetVersion":"dblp.xml.gz Last-Modified 2026-11-19","codeVersion":"c96609e","parameters":{"recordType":"incollection","sampleByteCap":"400000"},"outputLocation":"datasets/samples/dblp/dblp-head-sample.xml"}
  ```
- AuthorMention:
  ```
  {"schemaVersion":1,"workId":"work:dblp:reference/vision/Elder14","position":0,"source":"dblp","rawName":"Thomas Nowotny","sourceOrcid":"0000-0002-4451-915X","affiliationRaw":null,"provenance":{...}}
  ```
- CoauthorEdge:
  ```
  {"schemaVersion":1,"edgeId":"cae:7ae3b520...","a":"rid:orcid:0000-0002-4451-915X","b":"rid:sc:4c0424b4...","window":{"startYear":2015,"endYear":2020},"policyVersion":"v1","weight":1,"workIds":["work:dblp:reference/vision/Elder14"],"provenance":{...}}
  ```
- AnswerClaim:
  ```
  {"schemaVersion":1,"claimId":"claim-1","text":"They coauthored in 2014.","evidenceIds":["ev-1"],"status":"supported","confidence":0.9,"provenance":{...}}
  ```
- RunManifest:
  ```
  {"schemaVersion":1,"runId":"run:484b7ef3...","runNonce":"123e4567-e89b-42d3-a456-426614174000","jobName":"coauthor-graph-build","provenance":{...}}
  ```
- The other 16 records, and the full untruncated JSON for the five above, are the 21 files in `modules/core/src/test/resources/frozen/` named in section 3.

**Validation**
- All of these return typed errors (`ValidationCode`):
  - missing or blank provenance, or a codeVersion that is not a git commit (7-40 hex, optional `-dirty`)
  - confidence or score outside [0,1], NaN or infinite
  - unsupported or missing schemaVersion
  - malformed stable ID
  - non-canonical pair or self-pair
  - time window with start year > end year, or years outside 1000-9999
  - an edge ID that does not match its inputs
  - a researcher with an ORCID whose ID is not the ORCID-based ID
  - a claim that is not `unsupported` but has no evidence IDs
  - duplicate evidence or claim IDs

**Config loader: design decision**
- I did not add a library. The loader is pure Scala over versioned JSON files read with ujson (part of uPickle). The format is `{"configVersion":1,"values":{key: string|number|bool}}`.
- Reason: no HOCON or YAML library is pinned, and a JSON layered key-value model needs no ledger change.
- Precedence, lowest to highest:
  1. Defaults: classpath resource `scholarchain-defaults.json`. It holds only the three policy version labels "v1" and no deployment values.
  2. Environment-specific file: path from `SCHOLARCHAIN_CONFIG_FILE`.
  3. Environment variables: `SCHOLARCHAIN_*`, with blank treated as unset.
  4. Explicit overrides: a map keyed by config key name.
- Behaviour:
  - Unknown keys fail the load. There is a closed key table, documented in the scaladoc of `ConfigKeys`.
  - Values shaped like an AWS access key ID or a PEM private key are rejected in every layer.
  - A missing required value fails the load and names the key and its env var. There are no code defaults for bucket names, endpoints, model IDs, thresholds, windows or bridge parameters.
  - `ConfigLoader.policy` and `.deployment` can be loaded separately, so Hadoop and Spark jobs need only the policy section.
  - Secrets are referenced by name only (`secrets.llmSecretName`).

7. ROUTED OUT: nothing.

8. BLOCKED-ON: nothing. No build or ledger changes were needed.

9. RISKS AND FOLLOW-UPS
- **Human decisions needed on policy numbers.** Defaults for the graph window, match thresholds and bridge maxHops/minScore are required settings with no default. I did not invent numbers. The human needs to choose them, or supply them in the environment file.
- **Run ID exception to note.** The run ID is deterministic over a stored random nonce (see section 6). Anyone expecting a purely input-derived ID should say so.
- **Cross-source work linkage is unresolved.** A paper present in both DBLP and OpenAlex gets different WorkIds, one per authoritative source. Linking them is an entity-resolution matter, not a core ID matter. Say if you want a canonical-work ID scheme added.
- **Unresolved dataset questions:**
  - DBLP has no stable person ID in the sample (no pid, no `<www>` records). Non-ORCID researchers get `rid:sc:` hashes from the source key and name. That is stable only per source key and name.
  - Only 89 of 1010 DBLP author elements carry an ORCID.
  - Crossref has no ORCID in the sample, and Crossref author ORCID fields were not mapped.
  - OpenAlex author IDs (`A...`) and institution IDs (`I...`) have no dedicated ID type. They are carried as opaque tokens in `sourceRecordId`, `nodeId` and `institutionId`.
  - ROR is kept as an opaque token; the schema docs say it is not confirmed by the sample.
  - Provenance holds a single `datasetId`/`datasetVersion`. Jobs that combine several datasets need either one provenance per input or a contract change.
  - The manifest's `manifest_commit` is currently UNKNOWN. Provenance rejects `UNKNOWN` as codeVersion, so jobs must be run from a committed tree. `-dirty` is allowed.
- **Frozen contract.** All frozen JSON files and ID hex values are breaking-contract baselines. Changing them requires BLOCKED-ON the human, as per the role invariants.
- **Unicode versions.** NFKC normalization depends on the JDK's Unicode version. A very different JDK could normalize rare characters differently. The tests ran on Java 17.0.21.
- **Hook noise.** The format-scala hook reports "scalafmt CLI not on PATH" on every edit. `sbt fmt` handles formatting, so this is harmless but noisy. build-engineer owns the hook's environment if it is to be fixed.

---

## Section 3: build-engineer (one-line change)

STATUS: COMPLETE. Edited only `.gitignore`: added the comment `# Local-only files such as an ORCID API record that must never be committed` and the rule `datasets/local-untracked/`. `git check-ignore -v datasets/local-untracked/orcid/orcid-demo-record.json` reported `.gitignore:27:datasets/local-untracked/` (exit 0). `git status --short datasets` no longer lists `local-untracked/`. No `sbt check` needed (ignore-file change). This section is a summary of that agent's report, not verbatim.
