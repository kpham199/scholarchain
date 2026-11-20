# Phase 4: code review report

Provenance. code-reviewer is read-only; its report was delivered as a message and is reproduced below, in order, under one heading per review. The harness indents every line of a subagent report; that indentation was removed. No other wording was changed. The orchestrator's notes are in separate paragraphs marked "Note", outside the reports.

---

## Review 1 (before repair 02)

STATUS: COMPLETE (read-only review; nothing was run)
REQUEST: Phase 4 working tree vs HEAD cc0307d plus untracked files: modules/hadoop, modules/core additions, datasets/**, build.sbt, project/Dependencies.scala, tests/**, and the Phase 4 evidence docs.

VERDICT: REQUEST-CHANGES. I found no BLOCKING defect. The two disclosed pendingUntilFixed limits should not block approval, but they need an explicit human condition (see "Disclosed limits" below). My recommendation is to approve after the MAJOR items are fixed or consciously accepted by the human. I cannot confirm that `sbt check` passes, so this is not an APPROVE.

## FINDINGS (ranked)

### MAJOR

M1. Reducers buffer all values of a key, with no cap. Owner: hadoop-engineer.
- Ingest.scala:207 does `values.asScala.map(_.toString).toVector` for every key kind. The shared-record branch (Ingest.scala:222-229: venue, institution, topic, researcher and other kinds) holds every copy of a record. These are keyed only by entity (venue, ROR institution, topic). On the full corpora this is unbounded, and the job has no combiner.
- Teams.scala:205 buffers every mention of a work before `TeamBuilder.build` runs. `teamMaxSize` caps only the pair expansion. The authorPaper records, the mentionContext records and the `ids` vector are all built for an oversize team, so a 100k-author work is held in full.
- ExactIds.scala:123 buffers all keys of a group. A prolific ORCID, or `members` of one DOI group, is unbounded.
- Impact: the gate checklist asks that "reducers cap buffering at configured limits" and no collection is "fed by input". Only BlockReducer (BlockingJobs.scala:79-86) meets this. The sample runs are too small to show the problem.
- Fix: stream or cap the shared-record merge, and cap or guard mention buffering in the team reducer (count first, then drop). The alternative is to disclose these as scale limits in human-gate.md. They are not disclosed now.

M2. test-report.md:90 states that record provenance holds the absolute output root and that this is "disclosed in the gate". That is false: human-gate.md never says it. Owner: orchestrator (the evidence docs were written at the human's direction).
- The code confirms the behaviour. Pipeline.scala:71-74 builds `logicalRoot = s"$root/$slug"` from the `--output-root` argument. Prov.forRecord and Prov.derive (Common.scala:105-134) then write that into `outputLocation` of every record.
- Consequence: the "equivalent logical output" claim holds only for runs with an identical root string. Records are not relocatable or portable, and local paths end up in the data.
- This also likely explains the unexplained hash change in repair-01.md:26. The first run used a different root (local-run3 vs local-run4). The "-dirty" guess in that file does not fit, because the HEAD hash and the dirty flag were constant. I have not verified this.
- Fix: either put the logical root into the dataset or run configuration instead of the machine path, or add the disclosure to the gate.

M3. Open limit with silent fabrication risk: a split that starts inside CDATA or a comment of an uncompressed file can fabricate a record (AdversarialXmlSpec.scala:435-447, pendingUntilFixed). Owner: hadoop-engineer.
- InputFormats.scala:74-75 makes plain `.xml` files splittable, and DblpXmlInputFormat and OrcidXmlInputFormat inherit that.
- Unlike the CDATA-in-attribute case, this error is not loud: a record that does not exist is accepted.
- A one-line fix is available: set `isSplitable=false` for the DBLP and ORCID formats. The real dump is a single gzip stream, which is already non-splittable, so nothing is lost for it.
- Recommendation: do not block, but make the fix or the written human acceptance a condition.

### MINOR

m1. Teams.scala:154-155 counts a mapper-side schema failure as both `schema_failure` and `rejected`. Teams.scala:191, reached via the "!" branch at lines 207-222, bumps `rejected` again. So `rejected` is double-counted for each bad input line. No test covers it. Owner: hadoop-engineer. The gate checklist asks for real, correct counters.

m2. Rejects produced in later jobs hard-code `datasetId` "dblp" in provenance for any input: Teams.scala:213, BlockingJobs.scala:64 and 175, ExactIds.scala:152. This is wrong provenance for OpenAlex, Crossref and ORCID inputs. Owner: hadoop-engineer.

m3. The provisional researcher ID is not what human-gate.md:36 says. Owner: orchestrator for the doc, hadoop-engineer or domain-engineer for the design.
- The gate says "hash of source, key and name". In fact Teams.scala:41 passes `Names.normalize(rawName)` as the "key" to `ResearcherId.resolve` (core Ids.scala:211-223). The ID is therefore a pure per-source name hash, with no source key.
- Consequences: every OpenAlex or Crossref "Wei Wang" collapses into one provisional researcher. Two same-named coauthors on one paper become a skipped self pair. Team sizes and pair edges are distorted.
- OpenAlex author IDs, which are available, are not used.
- Only DBLP homonym suffixes survive, because core keeps them. The gate's wording hides this.

m4. Blocking keys use only surname|initial, surname|affiliation-token and surname|coauthor (Matching.scala:61-74). STEP 3 item 4 lists title, year, venue and source as blocking inputs. They are used only as features. This partial coverage is not disclosed. Owner: hadoop-engineer, then the human gate.

m5. Pipeline.run is local-filesystem-only: it uses `FileSystem.get(file:///)` and `new File(...).toURI` (Pipeline.scala:76, 102-103, 138-140). The jobs themselves take Hadoop Paths, so they are fine. The driver cannot take an hdfs:// or s3 path. This should be stated in the gate. I found no hard-coded s3://, AWS or EMR code in modules.

m6. InputFormats.scala:221-227 treats any unknown child element name (not in `NonRecordNames`, DblpParser.scala:96-128) as the start of a new record. A future DTD field would turn good records into rejects en masse, and the unknown element would itself be rejected as an unsupported record. This is loud, not silent, but it is fragile. A depth-based reader would be more robust.

m7. The dataset "version" fed into provenance is the free-text `snapshot:` prose of the manifest (dataset-manifest.yaml:31 and similar, parsed by regex at Pipeline.scala:183-195). Any rewording of the prose changes the slug and the output paths. Owner: dataset-engineer plus hadoop-engineer. Add a dedicated machine-readable version key.

m8. The `rawSha256` of a reject is inconsistent. For reader-level rejects it is the SHA of the raw record bytes. For normalizer-level rejects it is `Js.sha(raw)`, the SHA of the UTF-8 re-encoding of the decoded text (Ingest.scala:52, Common.scala:177). For ISO-8859-1 files this is not the hash of the file bytes, which is what the RejectRecord doc (PipelineRecords.scala:61) promises.

m9. The test-report.md:10-23 test counts are ambiguous. It says "succeeded 77 ... pending 2" and then "77 run, 75 passed". Under ScalaTest's summary, pending tests are counted separately, so 77 succeeded plus 2 pending is not "75 passed". Please check against the raw output.

m10. DBLP named-entity handling is not exercised on the committed sample. The sample has 15 numeric references and one `&name;` (a predefined entity). STEP 3 item 1 said "against the committed sample". The non-predefined DTD entities are fixture-tested only (UnitSpec 55-63, RepairSpec 3), and human-gate.md item 10 omits this from the list of fixture-only mappings.

m11. Logback is on the Runtime scope of the hadoop module (Dependencies.scala:56, build.sbt:44) and therefore in the assembly jar. On EMR it may clash with the cluster's SLF4J binding. Owner: build-engineer, for the later infra phase. hadoop-client-runtime and the other Hadoop jars are Test-scope and intransitive, which is correct (Dependencies.scala:50-54). I did not inspect the jar (see "Not verified").

### NIT
- Ingest.scala:155 has the literal `"u0001"` where `"\u0001"` was meant. It is only a sort-key separator, and the order stays deterministic, but the separator is wrong.
- Normalizers.scala has literal `1` schema versions in many places (lines 302, 316, 335, 360 and others) instead of the SchemaVersion constants. DblpNormalizer uses the constants.
- DblpParser.scala:130-136 and Normalizers.scala:648 build a new XMLInputFactory per record (performance only).
- DblpEntities.scala:30 (the `Cdata` regex in DblpParser.scala) can pair a CDATA opener inside a comment with a later real closer. The effect is a loud false reject, never corruption.
- InputFormats.scala:110 and :127: the byte scan assumes an ASCII-compatible encoding. A UTF-16 file would not work. This is not a DBLP concern.
- Fixtures4 provenance in core points at the now-deleted head sample (agent-report.md:600). It is only a frozen example.
- The datasets manifest still holds `planned_s3_prefixes` with `s3://${SCHOLARCHAIN_DATA_BUCKET}/...` (dataset-manifest.yaml:42-43, 90-91, 190-191, 274). These are placeholders marked "Planned only", with no real bucket. They are probably carried over from Phase 3, and no code uses them. The review checklist said "no s3:// paths", so I am noting it.
- The `docs/agent-runs/phase-05/prompt.md` untracked file (test-report.md:119) is not mentioned in human-gate.md. List it in the staging list.
- The dblp, openalex and crossref entries say `status: VERIFIED` although the md5, the snapshot cadence and the journals are UNKNOWN or unverified. The notes disclose this.

## Disclosed limits: should they block?
- The CDATA opener inside an attribute value (AdversarialXmlSpec.scala:403-416) is not well-formed XML and cannot occur in DBLP. The failure is loud, with one `malformed_input` reject for the rest of the file. It does not block.
- The split-start-inside-CDATA case is M3. It does not block, but I recommend closing it with `isSplitable=false`, or recording the human's acceptance.
- Both pending tests are honest. `pendingUntilFixed` fails the build if the behaviour is fixed, so the tests will flag a fix. Each asserts the exact expected outcome and a separate assertion of the current behaviour.

## VERIFIED (by reading code)

**Jobs and API**
- Five real Hadoop Job API jobs: `Job.getInstance` at Jobs.scala:33, `waitForCompletion(false)` at Pipeline.scala:106, with Mapper and Reducer subclasses in every job file. The pipeline runs them in order, and PipelineIntegrationSpec:14 asserts the five job names.

**Record boundaries and XML**
- The XmlRecordReader split ownership is correct. A record belongs to the split that holds its start tag, and the reader reads past the end of the split to finish the record.
- Comments, CDATA and PIs are opaque (skipMarkup, InputFormats.scala:275-302). Records over `maxRecordBytes`, unterminated records and bad bytes become sentinels, then versioned RejectRecords, and nothing is dropped silently. Memory is capped through `out.size() <= maxBytes`.
- Strict decoding with `CodingErrorAction.REPORT`, plus BOM stripping, is in place. DTD loading and external entities are disabled (DblpParser.scala:131-135, Normalizers.scala:648-654). Named entities are resolved from the resource table without any network access. The XXE and billion-laughs cases have loopback tripwire tests in AdversarialXmlSpec.

**Pairs and teams**
- Pair generation (Teams.scala:47-64) enumerates all i<j position pairs. Core `canonicalPair` orients them, and the positions follow the orientation. Self pairs are skipped and counted.
- Oversize teams (above `teamMaxSize`) still get team, authorPaper and mentionContext records but no pairs, and an `oversize_team` report with `pairsNotEmitted`.
- Hand-checkable tests exist for 1, 2, 3, 4 and 10 authors (UnitSpec.scala:313-341, expecting 0, 1, 3, 6, 45), plus an independent oracle in GiantTeamSpec for 1, 2, 3, 4, 6, 7 and 500 authors. The code matches the spec, including the "repeated author yields two pair candidates" design question, which is documented.

**Counters and rejects**
- All ten required counters exist as real Hadoop counters (Common.scala:20-29, `c.getCounter(...).increment`). Rejects are `RejectRecord` v1, validated before writing.

**Determinism**
- `Hashing.partition` is the partitioner (Common.scala:171-173); `hashCode` is not used. Reducers sort with `IdOrder`. A grep of modules/hadoop/src/main found no HashMap, HashSet, `hashCode`, random, clock or UUID use. The only `freshNonce` is at Pipeline.scala:75, in the driver, and goes only into `_RUN.json`.
- Every `toLowerCase`, `toUpperCase` and `String.format` in modules/hadoop/src/main and modules/core/src/main uses `Locale.ROOT`. Charsets are explicit.
- No static mutable state exists except the immutable lazy entity table. Mapper and reducer state is per task.
- CrossCuttingSpec asserts identical sorted output across reversed file order, 1 vs 4 partitions, tr-TR locale and different nonces. This is a strong test.
- No run ID appears in per-record provenance (asserted).

**Memory**
- BlockReducer is bounded: it buffers at most `limit` values and only counts the rest. Reader record bytes are bounded. JSON envelope files are bounded at 64 times the record limit.

**Fixes from repair 01**
- The code for fixes 1-8 exists as described. I checked the DOI normalization in core `normalizeDoi` (the `dx.doi.org` form). WorkGroups.resolve (Ingest.scala:145-171) is order independent: it groups by dataset, picks the smallest signature with a deterministic tie-break, and keeps all records of the winning copy.
- The regression tests target the specific failure modes. I did not run them to prove each would fail without its fix.

**Config values**
- The six numeric hadoop keys have no code defaults. Only `hadoop.policyVersion` is in scholarchain-defaults.json (shipped defaults, lines 4-7). `loadSettings` fails when a key is missing. The proposed values live only in `hadoop-local-values.PROVISIONAL.json` (test resources). The config loader enforces positivity and the excerpt ceiling.

**Core additions**
- PipelineRecords.scala is additive, with its own SchemaVersion constants. Enums appended 5 new enums and changed none of the existing ones. 30 frozen files are present (21 Phase 3 plus 9 new). The 9 new ones match the reject, exactidkey, exactidgroup, matchcandidate, authorpaper, pairrecord, workdetail, runreport and enrichmentlink names in the agent report.
- Records.scala was not modified in the working tree. The visible `git status` lists no modified file under modules/core/src/test/resources. test-report.md:29 records `git diff --name-only` as 0 changed out of 21 tracked.

**Build**
- build.sbt respects the CLAUDE.md dependency table: hadoop depends on core only; tests depends on core and hadoop only (the hadoop test->test link brings in the Test-scope Hadoop jars). No forbidden edge, and no new cycle.
- The Hadoop jars are Test or Provided scope (Dependencies.scala:44-54). `hadoopClientRuntime` is Test-scope and intransitive. The 3.4.2 vs 3.4.3 mismatch is disclosed.

**Datasets**
- Scripts are dry-run by default (common.sh:8-19, 27-35 and `exit 0` before the network). They need an explicit `--fetch`, are idempotent without `--force`, and have a byte cap on both curl and `head -c`. The DBLP script also checks the response size.
- The ORCID sample is clearly marked SYNTHETIC: a header comment, the file name, a manifest `UNVERIFIED` status, and a validator check.
- UNKNOWN is used for the unverified items (md5 against the full file, cadences, Crossref data file size, ORCID API terms). Crossref and OpenAlex requests carry no email or token (manifest `polite_use` notes, script comments).
- Sample sizes are inside their caps: the largest OpenAlex part is 257,281 of 300,000 bytes. The total of 1,413,119 bytes is under the 2,000,000 budget (the manifest sample sizes agree with the validator output in test-report.md).
- A grep for e-mail addresses in datasets/** and modules/** (excluding target) found none. A grep for key and credential patterns found only the validator's own patterns, the config-loader pattern and a test fake. The OpenAlex JSON matches only the API's `meta.notice` text `api_key=YOUR_KEY`.

**Tests**
- tests/** write only under `tests/target/adversarial/r<pid>` (AdvHarness.scala:42-56). CrossCuttingSpec verifies that the tracked trees are unchanged.
- Assertions are on exact outcomes (reject reason and detail strings, counts, pair sets) and not on "does not crash". The Thai-digit test uses `assume` and ran (canceled 0). The two pending tests are honest (see above).
- tests/** and the modules appear to write only to their own paths. The hadoop `TestEnv` wipe is confined to `modules/hadoop/target/it`.

**Ownership**
- The visible changes (git status snapshot, the gate and test-report claims) match the matrix: hadoop-engineer in modules/hadoop, domain-engineer in modules/core, dataset-engineer in datasets, build-engineer in build.sbt and project/Dependencies.scala (the build-engineer's `tests` project and the Windows `src/test-windows` source directory), test-engineer in tests. `.gitignore` shows no Phase 4 change by anything I could read. The agent reports are consistent with this. I found no `.claude/**` change. The evidence files under docs/agent-runs/phase-04 were written at the human's direction, as disclosed.

## Gate and report inaccuracies (collected)
1. test-report.md:90 claims a disclosure that the gate does not contain (M2).
2. human-gate.md:36 "hash of source, key and name" is misleading (m3).
3. repair-01.md:26 leaves the hash difference unexplained. The output-root path in provenance (M2) is the most likely cause, not "-dirty".
4. test-report.md:23 test counts (m9).
5. human-gate.md item 10 omits the non-predefined DTD entities (m10). Disclosure 9 does not list blocking by title, year, venue and source as an unmet part of STEP 3 item 4 (m4).
6. The disclosed cuts (five jobs, item 7 not a separate job, work_cites and WorkAbstract deferred, fixture-only topic, abstract, Crossref-ORCID, arXiv and Semantic Scholar mappings) are accurately described in human-gate.md items 9-11, apart from the omissions above.

## NOT VERIFIED (no way to run code or git)
- `sbt check` passes on the current tree. This is UNVERIFIED. Command: `sbt fmt` then `sbt check`, in Git Bash at the repo root. I rely on test-report.md for the 280, 53 and 77 test totals.
- That each regression test fails without its fix (repair 01). Check by reverting a fix and running `sbt hadoop/test` and `sbt tests/test`.
- That tracked frozen files are byte-identical to HEAD. Command: `git diff --name-only -- modules/core/src/test/resources/frozen` (expected: empty) and `git status -sb`.
- That the assembly jar excludes Hadoop jars. Command: `sbt hadoop/assembly` then `jar tf modules/hadoop/target/scala-3.3.9/scholarchain-hadoop-job.jar | grep -c "org/apache/hadoop"` (expected 0).
- That `git status` shows nothing outside the expected paths (the snapshot I had was truncated) and that `.gitignore` and `.claude/**` are unchanged. Command: `git status -sb` and `git diff --stat -- .gitignore .claude`.
- All external claims: licenses, URLs, rate limits, md5, figshare sizes, `dblp.dtd` header. I read only the repository's own records of them (the test-report spot-check table). The sample DOI overlap and counts were not recomputed.
- That `scholarchain-defaults.json`'s ContractVersion stays valid with Phase 3 config files. I read it but did not run ConfigContractSpec.
- The cause of the changed sorted-output hashes (see M2). It needs a run with an identical output root and compare.

OWNERSHIP AUDIT: no mismatch found in the changed paths I could see. The main-code ownership matches docs/agents.md:
- modules/hadoop/**: hadoop-engineer (matches).
- modules/core/**: domain-engineer (matches).
- datasets/**: dataset-engineer (matches).
- build.sbt and project/Dependencies.scala: build-engineer (matches).
- tests/**: test-engineer (matches).
- docs/agent-runs/phase-04/**: orchestrator, at the human's direction, as disclosed. By section 3 of docs/agents.md this belongs to documentation-engineer, so it is a disclosed exception.

ROUTED OUT / BLOCKED-ON: none. Suggested routing: M1, M3, m1, m2, m4-m6, m8 and the NITs to hadoop-engineer; m3 to the orchestrator for the gate text (design to domain-engineer or hadoop-engineer); m7 to dataset-engineer; m11 to build-engineer; M2, m9, m10 and the gate wording to the orchestrator.

(Note, outside the report: the orchestrator ran `git diff --name-only` on the frozen directory (0 changed of 21 tracked), the validator, the sampler dry-runs and the large-file check itself; see `test-report.md`. Repair 02 for hadoop-engineer was started on M1, M3, m1, m2, m8 and the nits; the document items were fixed by the orchestrator. A second, scoped review follows repair 02 and will be appended below.)

---

## Review 2 (scoped, after repair 01 and repair 02)

STATUS: COMPLETE (read-only; nothing was run)
REQUEST: Scoped second review of Phase 4 after repair 01 and repair 02: modules/hadoop/src/main (Ingest, Teams, ExactIds, InputFormats, Common, BlockingJobs), the new tests in modules/hadoop/src/test/scala/Repair2Spec.scala and tests/src/test/scala/BoundedReducersSpec.scala, the converted M3 tests, and docs/agent-runs/phase-04/{human-gate,test-report,repair-01,repair-02,review-report}.md.

VERDICT: REQUEST-CHANGES. No BLOCKING defect, and I found no code change that must be made before approval. The M1, M3, m1, m2, m6 and m8 repairs exist in the code and are tested. One MAJOR remains, in the human-gate text: it contradicts the code in one place and leaves out facts the human must see before signing. I cannot approve fully because I could not verify `sbt check` (see Not verified).

The open pending finding (a `<![CDATA[` inside an attribute value) should NOT block approval. See the section at the end.

## FINDINGS

### MAJOR

**G1. human-gate.md contradicts the code in one place and omits four material facts about the repairs.** Owner: orchestrator, for the gate text.
- human-gate.md:69 (disclosure 23) says "The reader treats any element name outside the DTD field list as a new record start". That is the old behaviour. Repair 02 m6 removed it. The DBLP reader is now depth-based and `DblpParser.NonRecordNames` is gone (grep finds it only in historical docs). In the code, inside a record only the known record names start a new record (InputFormats.scala:133). Unknown children are therefore fine. An unknown direct child of the root is read and rejected as `UnsupportedRecordType`. The tests confirm this (RepairReaderSpec, BoundedReducersSpec "unknown child element").
- The open CDATA-in-attribute finding is not in the gate at all. A grep of the gate for CDATA, pending and attribute finds nothing. repair-01.md:42 says the finding is "disclosed in `human-gate.md`". That is false. The human is asked to sign without being told about the one pending test.
- M3 is not mentioned. All XML formats are now non-splittable (InputFormats.scala:80). Disclosure 7 (line 51) speaks only of the gzip dump. A full uncompressed DBLP file or a large ORCID XML file now gets one mapper per file.
- The residual scale limits from M1 are not in the gate. They are:
  - The job-1 reducer for `g` keys holds every copy and every mention of one work (Ingest.scala:220). It sits in front of job 3's streaming logic, so a hostile 100k-author work is still held whole in job 1. `hadoop.team.maxSize` does not bound it.
  - An oversize team's ID set and team record are as large as the team (Teams.scala:171).
  - The caps of 16 variants, 64 reject locators and 16 `e` values are hard-coded constants, not config.
- The oversize-team behaviour change is not in the gate. Contexts of an oversize team now have empty `coauthorSurnames` (Teams.scala:175). That removes the "surname with a coauthor surname" block keys for those mentions. repair-02.md:44 lists it, but the config-table row for `team.maxSize` (gate line 80) says only "no pairs".
- The config-table row for `hadoop.input.maxRecordBytes` (gate line 81) does not say the value also sets the exact-id group member cap (`maxRecordBytes/128`, ExactIds.scala:85). Anyone approving 1048576 should know it gives 8192 members.
- Why it matters: the human signs this document. Checklist item "giant-team cases pass" is only partly supported at scale unless the job-1 limit is stated.

### MINOR

**D1. Dangling scaladoc reference and a false "documented in scaladoc" claim.** Owner: hadoop-engineer (code comments) and orchestrator (repair-02.md:39).
- Ingest.scala:208-209 says "see the class scaladoc for what happens beyond them". IngestReducer has no scaladoc. The only class doc above it (lines 13-26) belongs to IngestMapper and still describes the pre-repair reducer.
- Nothing in main source says that beyond 16 variants, or beyond the reject cap, a counter can vary with input order. The job-1 per-work limit appears only as an inline comment (Ingest.scala:218-219), not in scaladoc.
- The cap of 16 variants and the cap of 64 reject locators appear nowhere except a comment on `VariantCap`.
- repair-02.md:39-44 says the limits are "documented in scaladoc". That is partly untrue.

**C1. Venue, institution and topic variants are uncounted.** Ingest.scala:257-264. Owner: hadoop-engineer.
- For shared kinds, `Counters.Conflict` is not bumped. `duplicate = total - best.size - evicted` excludes both the kept non-winning variants and every evicted one.
- So differing venue copies (and everything cut beyond 16) appear in no counter, no reject and no report.
- For non-shared kinds the arithmetic is exact: total = duplicate + conflict + 1.
- The class doc says shared variants are "merged to the smallest instead of counted as conflicts". "Nothing silently dropped" is therefore not met for shared kinds, only "merged by design".
- The test (RepairBoundedSpec test 1) asserts only `conflict == 0`. It checks neither a count nor a flag for the 25 variants of which at least 9 are evicted.
- I could not tell whether this existed before repair 02, because I have no git. The sample counters are said to be unchanged.

**C2. Counter conventions differ between jobs.** Teams.scala:216-218 versus ExactIds.scala:219-227 and BlockingJobs.scala:61-75. Owner: hadoop-engineer.
- The job-3 mapper bumps `rejected` once per bad input line. The reducer writes one reject per distinct line and counts the other copies as `duplicate`. So N identical bad lines give rejected = N, duplicate = N-1 and one reject record.
- Jobs 2 and 4 bump `rejected` once per distinct line and `schema_failure` once per line.
- The m1 tests prove exact counts only for a single bad line (RepairRejectSpec m1 and BoundedReducersSpec "badLineRejects"). "Counted once" does not hold for repeated identical bad lines in job 3.
- Low impact, but the conventions should be uniform or documented.

**T1. Untested repaired paths, and one assertion that cannot tell its cause apart.** Owner: test-engineer.
- No test covers the reject locator cap of 64 (Ingest.scala:229-239).
- No test covers eviction of shared kinds' counters.
- No test covers the `e` reducer with more than 16 values (ExactIds.scala:187-195).
- GroupAcc "order independent" (Repair2Spec.scala:277-301) uses cap 100 and never evicts. Eviction order-independence is untested, though I reasoned it correct: the kept set is always the smallest N.
- In BoundedReducersSpec the group test asserts `doi.conflict` (line 166). Six different dblp works claim one DOI, so `conflict` is true even without eviction. That assertion cannot tell the two causes apart.
- The same test's `oversize_group` count, `membersDropped` and the member list do discriminate.
- Team streaming, the ORCID group test (a mention group never conflicts naturally), the 20-variant test and the m2 and m8 tests are meaningful. I read them and each would fail without its fix.

**R1. Stale or time-bound evidence wording.** Owner: orchestrator.
- repair-01.md:30, 45 and 49 still describe the splittable-XML limit as open, and say "2 pending". Repair 02 closed it. Add a note that repair-02.md supersedes these lines.
- test-report.md:42 and §4 have the same staleness. §4 and §5 hashes come from `local-run3`, which predates repairs 01 and 02. Evidence of repeat-run equivalence on the final code is the in-process test (PipelineIntegrationSpec:103-114, same root, which passed in the final check) and hadoop-engineer's `local-run7`, which I could not verify.
- "Counters on the samples are unchanged by repair 02" (repair-02.md:37) rests on hadoop-engineer's report only. test-report.md has no post-repair-02 counter output.

### NIT
- ExactIds.scala:204: the reject detail says "has N values" with N at most 16. It under-reports when a work has more than 16 values.
- GroupAcc (ExactIds.scala:42-47): a tuple evicted and then seen again is counted as evicted again, so `membersDropped` can overcount. It is flagged, not silent.
- The member bound of 128 bytes is an estimate. Nothing enforces that a group line stays under `maxRecordBytes`.
- InputFormats.scala:171-176: in depth mode, an unterminated or rootless file whose first element is an unknown name treats that element as the root. A quoted `<name` inside a DOCTYPE internal subset does the same. Both are loud (rejects) and neither can occur in DBLP, which uses an external DTD.
- human-gate.md:23 still says "(and repair-02.md if it exists)". It exists.
- The rule for JSON-envelope rejects (the hash covers the compact JSON text, not the file bytes) is only in the InputFormats scaladoc (lines 327-332). It is not in the core RejectRecord doc or the gate.

## VERIFIED (by reading code and tests)

**1. M1 reducer bounds**
- Ingest shared records (Ingest.scala:240-266):
  - The `TreeMap` is keyed by content and holds at most 16 variants. The kept set is always the 16 smallest, so the final records are deterministic and order independent. A member of the global 16 smallest can never be the largest in a set of 17.
  - Evicted researcher variants are written as `duplicate_conflict` rejects and counted `conflict`.
  - For non-shared kinds the counters are exact: total = duplicate + conflict + 1.
  - Only the variance noted in C1 and D1 remains: an evicted content that reappears is counted again.
- Reject cap (lines 228-239): a `TreeSet` keeps the 64 smallest. The rest are counted as `duplicate` as total minus kept, which is deterministic.
- Teams.scala:
  - Map keys are `workId \u0001 A sha` for the work and `workId \u0001 B pos10 sha` for a mention. `\u0001` sorts below every ID character, so one work's keys are contiguous, the work record sorts first, and mentions follow in position order.
  - WorkGroupingComparator groups by the work-ID prefix. A bad line's key `!sha` has no separator, so each distinct line is its own group.
  - `StableIdPartitioner` uses `PartitionKeys.of`, which takes the part before `\u0001` after any tab, then `Hashing.partition` from core (Common.scala:168-179). The partitioner is intact.
  - Had grouping not bound, the work would arrive without its mentions and the orphan tests would fail. They pass.
  - The mention buffer is at most `teamMaxSize` + 1. OversizeTeam flushes the buffered mentions and then streams. It writes authorPaper and context records as they arrive and writes no pairs. The team `researcherIds` are sorted with the core `Ordering`, so they are strictly ascending, and it reports `oversize_team`.
  - `pairsNotEmitted` is n(n-1)/2. Small teams still go through `TeamBuilder.build` with canonical a<b pairs and the positions follow the orientation. The test compares the oversize and in-memory ID sets.
  - Duplicate and conflict mention positions are counted, not silent. Orphans give one reject and one `orphan_mention`.
- ExactIds GroupAcc:
  - The member cap is `maxRecordBytes/128`, with a minimum of 2.
  - The kept set is the smallest N by tuple, the group is flagged `conflict`, and the `oversize_group` counter and a `reports` line are written. The `first` key for the scheme, value and provenance is the minimum, so it is deterministic.
  - The tests show 12 keys cut to 5 with `membersDropped` 7, and 6 cut to 4 with `membersDropped` 2.
- The scale limit "one work held whole in job 1" is stated accurately, but only in an inline comment. It is missing from the gate (G1).

**2. M3 non-splittable**
- `XmlRecordInputFormat.isSplitable = false` (InputFormats.scala:80).
- DblpXmlInputFormat and OrcidXmlInputFormat both extend it, and JsonRecordInputFormat is non-splittable too.
- The reader requires `getStart == 0`, so the split-start code is gone.
- UnitSpec:532-545 asserts exactly one split for sizes 1000, 777 and 13, for both formats, and equal output. This test would fail if the format were splittable.
- AdversarialXmlSpec:435-449 runs full jobs with split sizes 1, 50, 128 and 301 and asserts no `evil/split` record.
- The gzip path is unchanged. The codec is chosen by file name and the reader reads from byte 0.

**3. m1, m2, m6, m8**
- m1: exact counters for the single-line case (see C2 for repeated lines).
- m2: the only hard-coded `"dblp"` strings left in main are `DblpNormalizer.datasetId`, the `RunParams` dataset list, `Pipeline` and the Ingest input registration. `DatasetOf.of` is used at Teams.scala:296, ExactIds.scala:218 and BlockingJobs.scala:64 and 175. Other rejects use the bad record's own provenance. The m2 test would fail with a hard-coded dataset.
- m8: `Sentinel.rec` carries the SHA-256 of the original raw bytes. The ISO-8859-1 test compares against `rec.getBytes(ISO_8859_1)`, which fails if the hash were over decoded UTF-8. The NDJSON test includes the CR.
- m6, depth reader: it cannot fabricate records or swallow the file in the common cases.
  - Comments, CDATA and processing instructions are opaque, both before the root and between records.
  - A DOCTYPE without an internal subset is ignored.
  - The root sets `rootSeen`. Nested elements, including unknown ones, stay inside the record.
  - Unterminated and oversize records still produce sentinels. Unterminated gives `malformed_input` and oversize gives `record_too_large`, which become RejectRecords.
  - Memory per record is bounded by `maxBytes`.
- Nits: `"\u0001"` is fixed at Ingest.scala:144, 159 and 172, and the `SchemaVersion` constants are used in the files I read.

**5. Documents**
- human-gate.md:
  - It has no use of the word "orchestrator".
  - The checklist is unticked.
  - "Drafted with Claude Code; reviewed by me before signing." is on line 107, directly above "Signed:".
  - Disclosures 18-22 match the code (blocking keys, output root in provenance, local driver, free-text version, DTD entities).
  - The config table's env var names match core Config.scala:29-32.
  - The arithmetic is right: 19,900, 4,950, 124,750.
  - The sample maxima (20, 190, 30) match repair-02.
- repair-02.md and the test-report counts agree with each other: hadoop 65 = 53 + 12, tests 89 run with 1 pending, 8 suites. The 77/75 explanation matches the raw ScalaTest lines. M2 and m3-m5, m7, m9 and m10 are resolved in the text.

**7. Ownership, boundaries and secrets**
- build.sbt `dependsOn` edges match the CLAUDE.md table: hadoop depends on core only, and tests depends on core and hadoop.
- Dependencies.scala is consistent with its documented content.
- No `s3://`, `s3a://` or AWS references in modules/hadoop. The `planned_s3_prefixes` placeholders remain in the dataset manifest and are disclosed.
- The reported writers are consistent: hadoop-engineer in modules/hadoop, test-engineer in tests, and the orchestrator in docs/agent-runs/phase-04 at the human's direction (disclosure 13). Under docs/agents.md §3 that last path belongs to documentation-engineer, so it is a disclosed exception.
- I saw no secrets.

## Gate checklist: does the evidence support ticking?
1. At least two real MapReduce jobs. Yes. Five Job API jobs ran under LocalJobRunner, with `_SUCCESS` and `_RUN.json` checked.
2. Parser record boundaries. Yes, with the one open pending finding disclosed (see G1, which is missing from the gate today).
3. Pair generation for 1, 2, 3 and larger lists. Yes (GiantTeamSpec for 1, 2, 3, 4, 6, 7 and 500 authors, and UnitSpec).
4. Counters and reject outputs visible. Yes. Real Hadoop counters, `_RUN.json` and reject files exist. Note C2 on convention differences.
5. Repeated runs equivalent. Only qualified: same output root, one machine (disclosure 19). The in-process test and CrossCuttingSpec support it. The independent hash comparison predates repairs 01 and 02 (R1).
6. Sample results contain provenance. Yes. test-report §5 counts every kind, and PipelineIntegrationSpec asserts it for works and mentions.
7. Adversarial XML, Unicode, missing-field, duplicate-ID, common-name and giant-team cases pass. Yes by the final run (88 passed, 1 deliberately pending). The job-1 memory limit for a giant team is not tested at scale (G1).
8. Code review returned APPROVE. Not ticked. This report is REQUEST-CHANGES until G1 is fixed. The human decides.

## The open pending finding
It should not block approval.
- The input is not well-formed XML, since `<` is not allowed in an attribute value.
- The DBLP DTD cannot produce it.
- The failure is loud: one `malformed_input` reject with the detail "unterminated record at end of file", and the test asserts exactly that.
- The cost is that every valid record after the bad one is lost with it. That loss is one reject, not N counted rejects, but it is never silent.
- The M3 fabrication risk, the dangerous one, is closed.
- Condition: add the finding to human-gate.md disclosures (G1). Today it is absent, although repair-01.md says it is there.
- Suggested follow-up for hadoop-engineer: on the next unterminated end of file, resume at the first record start after the bad start tag.

## NOT VERIFIED
- That `sbt check` passes on the current tree, and that `.claude/.last-test-run` matches the current source. I rely on test-report.md. Commands: `sbt check`, then compare the hook marker.
- That the post-repair-02 sample counters and `local-run7` equivalence are as claimed. Command: run `Pipeline` twice with the same `--output-root`, then compare each kind with `LC_ALL=C sort | sha256sum`.
- That each new regression test fails without its fix. I argued this from the assertions, not by reverting.
- Memory behaviour of any reducer at scale. No test runs a giant corpus. Job-1 holding a whole work is by design.
- That build.sbt, project/Dependencies.scala and `.claude/**` are unchanged since review 1. I have no git. Commands: `git status -sb` and `git diff --stat -- build.sbt project .claude .gitignore`.
- That the `ExactIdGroup` JSON for 8192 members stays under `maxRecordBytes`. Nothing enforces it (NIT).
- Whether the shared-kind counters (C1) behaved differently before repair 02.

OWNERSHIP AUDIT:
| Path | Writer | Owner | Match |
|---|---|---|---|
| modules/hadoop/** | hadoop-engineer | hadoop-engineer | yes |
| tests/** | test-engineer | test-engineer | yes |
| modules/core/**, datasets/**, build.sbt, project/Dependencies.scala | unchanged since review 1 as far as I can read | domain-engineer, dataset-engineer, build-engineer | not re-diffed |
| docs/agent-runs/phase-04/** | orchestrator, at the human's direction | documentation-engineer (docs/agents.md §3) | disclosed exception (disclosure 13) |
| .claude/** | no edits seen | factory-engineer | no mismatch seen (not diff-verified) |

ROUTED OUT / BLOCKED-ON: None. Routing:
- G1 and R1, plus the gate wording of D1: orchestrator.
- D1 (code comments) and C1, C2 and the NITs: hadoop-engineer.
- T1: test-engineer.

(Note, outside the report: after review 2 the orchestrator fixed G1 and R1 in `human-gate.md`, `repair-01.md` and `test-report.md` (disclosures 23 and 25 to 30, config table rows, a supersede note in `repair-01.md`, final totals in `test-report.md`). D1, C1, C2, T1 and the nits were not routed to the owners: they are listed in `human-gate.md` disclosure 29 for the human to decide. No third review was run at the time of writing that note; review 3 follows below.)

---

## Review 3 (scoped, after the gate text was rewritten; condensed, not verbatim)

STATUS: COMPLETE (read-only; the reviewer ran nothing). VERDICT: APPROVE, with one wording fix to the gate recommended but not blocking. The approval is limited to the document-consistency items the reviewer could verify by reading.

Findings: BLOCKING none; MAJOR none (G1 from review 2 is closed). The reviewer read `human-gate.md` in full and checked it against the code: disclosures 23 and 25 to 30 and the config table match (`ExactIds.scala:85` member cap `max(2, maxRecordBytes/128)`; `InputFormats.scala:80` and `:335` `isSplitable=false`; the single pending test at `AdversarialXmlSpec.scala:412`; `Teams.scala` uses `Names.normalize(m.rawName)` as the key); the checklist is fully unticked; "Drafted with Claude Code; reviewed by me before signing." sits directly above "Signed:"; the word "orchestrator" does not appear; the text is first person; disclosure 30 stated review 2 accurately.
- MINOR M-A: the gate did not mention the manifest `human_approval` field. Its actual value is not PENDING: `datasets/dataset-manifest.yaml:10` says `human_approval: ACCEPTED-AT-PHASE-3-GATE` and its note says the DBLP venue and year choice is "for the human to confirm"; no "PENDING" string exists under `datasets/`. (Note: earlier statements by the assistant that the manifest "still says PENDING" were wrong; they came from the Phase 3 state.) Fixed afterwards: new disclosure 24 in `human-gate.md`.
- NIT: disclosure 1 cited `Teams.scala:41`, the call is at `Teams.scala:47` (fixed); the numbering jumped from 23 to 25 (disclosure 24 now exists); disclosure 22 (one predefined entity `&amp;`) was not rechecked by the reviewer.
- Frozen directory: 33 files = 21 Phase 3 + 9 Phase 4 (reject, exactidkey, exactidgroup, matchcandidate, authorpaper, pairrecord, workdetail, runreport, enrichmentlink) + 3 Phase 5 (resolutiondecision, resolutiondecisionllm, resolvedcluster); the Phase 5 additions are new files only; "unedited" is UNVERIFIED by the reviewer (no git or hashing).

Numbers: `test-report.md` shows core 280, hadoop 65 and `tests` 89 run with 1 pending, consistent (53 + 12 = 65; 88 passed); not verified without running `sbt check`. Core 280 is the Phase 4 figure; Phase 5 has since added core tests.

Linked-sample judgment (the human asked): adequate for a prototype if disclosed; too thin for an evaluation-grade gold set and no basis for a quality claim. It exercises three-source DOI-aligned records for 152 works, 701 DBLP author mentions, 133 ORCID iDs shared between DBLP and OpenAlex, DBLP homonym suffixes and cross-source work duplication through the DOI. It does not exercise: any year but 2020, any venue but two, any record type but inproceedings, cross-year authors, Crossref-to-anything person matching (no ORCIDs in Crossref), works without a DOI link or with mismatched DOIs (so work matching is nearly trivial and the near-duplicate stratum is 3 logical units), real ORCID data (the 25 stubs are synthetic). Most positives are ORCID-anchored, which a matcher using ORCID as a feature can game, so the gold set must hold those labels out. Recommendation: accept for the prototype and report Phase 5 as smoke-level and wiring results with confidence intervals; for an evaluation-grade gold set add a second sample (another year and venue pair, journal articles, works without DOI links) BEFORE labeling. Now disclosure 32 in `human-gate.md`.

Checklist: the evidence supports ticking items 1 to 7 (item 5, repeated runs, only for an identical output root, disclosure 19). Item 8, "code review returned APPROVE": the reviewer's verdict is APPROVE. Remaining blockers: none (the ownership exception, the pending test, the unfixed reviewer minors, the 3.4.2 versus 3.4.3 runtime mismatch and the CC0 names and ORCID iDs are all disclosed; no secrets seen).
