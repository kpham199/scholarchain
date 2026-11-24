# Phase 11 human gate: adversarial testing and full repository review

Reviewer: Kalvin Pham
Date prepared: 2026-11-24 (updated after Stage B round 2, and again to record the decisions on R-3, R-7, R-14, RR2-F1 to F6 and DV-8)
Status: ACCEPT WITH CONDITIONS. The spec gate is NOT MET; the acceptance is a recorded deviation with the conditions below. Paths are relative to `docs/agent-runs/phase-11/` unless they start with `modules/`, `tests/`, `.claude/` or `docs/`. A claim with no filed evidence is marked UNBACKED.

## Scope

- **Phase:** 11, adversarial testing and full repository review. The stage belongs to test-engineer. code-reviewer reviewed. Under the Stage B approval, domain-engineer and rag-engineer repaired.
- **Baseline reviewed in Stage A:** HEAD `110031d` plus the staged, uncommitted Phase 10 changes (index tree `b7f088c4286311c32ef24f42b352928d94906c71`). At the start of the phase the working tree matched the index, and nothing was untracked.
- **Out of scope:**
  - The Phase 12 Terraform and scripts. They are on branch `phase-12-infra`; on main, `infra/` holds only `.gitkeep`.
  - Bounded AWS integration tests, because there is no approved profile.
  - Every live service. No aws, terraform or model command was run.
- **Files changed in this phase** (all uncommitted):
  - **domain-engineer:** `modules/core/src/main/scala/Config.scala` (D1) and `modules/core/src/test/scala/ConfigContractSpec.scala` (1 test).
  - **rag-engineer:**
    - main: `modules/rag/src/main/scala/` `AnswerText.scala` (new), `Agents.scala`, `Retrieval.scala`, `Runtime.scala`, `RuntimePorts.scala`, `RuntimeSettings.scala`, `Verification.scala`
    - test: `modules/rag/src/test/scala/` `AnswerTextSpec.scala`, `Phase11OutputIntegritySpec.scala`, `RetrievalRetrySpec.scala` (all new)
  - **test-engineer:** `tests/src/test/scala/p11adv/` (5 new files: Config, Fault, Runtime, XmlDoi and Reorder specs) and `tests/src/test/scala/ragadv/AdversarialCollabVerificationSpec.scala` (fixture values only, in 2 tests).
  - **orchestrator, filing:** this folder.

## Provenance: fakes only

Every result in this phase comes from fakes, fixtures and synthetic inputs written by the tests: LocalJobRunner on inline XML, scripted fake LLMs, fixture Neptune behind the real `ReadOnlyGraphReader`, and in-memory stores. Each Neptune timeout, S3 Vectors or embedding throttle, and DynamoDB conflict was injected at the ports and is labelled **fake-backed, UNVERIFIED against the real service**. Nothing ran against AWS or a real model.

## Evidence

All reports were extracted mechanically from the session transcripts and are reproduced exactly between rules. Each file records the SHA-256 of its body. None is byte-verified against an agent-written original, because no agent wrote a file.

| File | What |
|---|---|
| `stage-a-report.md` | Orchestrator's Stage A report |
| `test-report-stage-a.md` | test-engineer, Stage A: inventory, coverage matrix, defects D1 to D5 |
| `review-report-a-core-hadoop-build.md` | code-reviewer part A, REQUEST_CHANGES |
| `review-report-b-er-spark.md` | code-reviewer part B, REQUEST_CHANGES |
| `review-report-c-storage-rag.md` | code-reviewer part C, REQUEST_CHANGES |
| `review-report-d-services-docs-control.md` | code-reviewer part D, REQUEST_CHANGES |
| `repair-d1-domain-engineer.md` | domain-engineer, Stage B (D1) |
| `repair-rag-engineer.md` | rag-engineer, Stage B (C-F3, C-F4, D2, D3) |
| `test-report-stage-b.md` | test-engineer, Stage B |
| `review-report-stage-b.md` | code-reviewer, Stage B re-review, **REQUEST_CHANGES** |
| `test-report-round2.md` | test-engineer, Stage B round 2: R-1 bypass tests, 9 of 10 shown failing before the fix |
| `repair-round2-rag-engineer.md` | rag-engineer, Stage B round 2 (R-1 fail-closed rule) |
| `review-report-round2.md` | code-reviewer, Stage B round 2 re-review, **REQUEST_CHANGES** |

Raw logs are in `logs/`, as byte-identical copies of the scratchpad files:

| Log | SHA-256 | Content |
|---|---|---|
| `logs/checkA.log` | `ff87fbd6c194f8767dedf01d80f58cf8f3dc84ebf09b35ca38bf5e811ba99e44` | Stage A full `sbt check`, **exit 1**, 1853 s |
| `logs/p11adv-run4.log` | `5e94ba4bbdf0b9ad91dcbd8b7e52c475e70c11ffa0f5913ca1a872a1f6b62aa4` | Stage A targeted p11adv run |
| `logs/stageb-targeted.log` | `d315d64dc36099a532dca57ee328cb313b7f30c4321b7a3f1b91487852852814` | Stage B targeted p11adv, ragadv and svcadv run |
| `logs/checkB.log` | `1a8f2451fff5336fdae6a49d7b800afb2ea60c80856f149a39243cd5455292b9` | Stage B full `sbt check`, **exit 0**, 1984 s |
| `logs/stageb-tracked.diff` | `ac04f2e5457dca771cf0a94745798ae3ac22c3d6ea303b1a62c5776be5bfbd15` | Stage B diff of the tracked files that the re-review read |
| `logs/r2-bypass-before.log` | `d3750f69684e575dc92ebcb4d76cb8bec9b5f453479334d8a29a07cbc9088c17` | Round 2: the new bypass spec against the round-1 code (`Tests: succeeded 1, failed 9`) |
| `logs/checkR2-run1-nomarker.log` | `4aadf4941e973cbd95d97533f3d2da067c96010c5df797f0c5e726c97860d1c4` | Round 2, first `bash .claude/hooks/verify-tests-ran.sh run`: all tests passed, but the hook reported "source files changed during the run; no marker written" (exit 1) |
| `logs/checkR2.log` | `43cd8cd8cf24e5de039eec166907aae64826b031b27994eb9e6433705ddbb9d4` | Round 2, second `bash .claude/hooks/verify-tests-ran.sh run`: **exit 0**, 873 s, **marker recorded** |

**Note:** `.gitignore:4` (`*.log`) ignores every `.log` file in `logs/`. They must be force-added (`git add -f`) at commit time, as for the Phase 10 logs (P11D-1).

## Tests

- **Stage A full check** (`logs/checkA.log`): exit 1. Formatting and compilation passed.
  - Module totals: 374, 64, 400, 65, 73, 57, 128, rag 179 and services 111, all with 0 failed.
  - `tests` module: 461 passed, **5 failed** (D1 to D5), 7 ignored, 2 pending.
- **Stage B targeted run** (test-engineer, `logs/stageb-targeted.log`): p11adv, ragadv and svcadv gave 275 passed, 0 failed, 2 ignored, 3 pending.
- **Stage B full check** (`logs/checkB.log`): **PASSED**, exit 0, `Total time: 1984 s (0:33:04.0), completed Nov 24, 2026, 7:54:13 AM`, with `markTestRun: formatting, compilation and all tests passed.`
  - Module totals, all with 0 failed: 64, 375, 401, 65, 73, 57, 128, rag 202 and services 111.
  - `tests` module: **466 passed, 0 failed, 7 ignored, 4 pending.**
  - The 4 pending tests:
    - A-F9 (D4, known defect, hadoop-engineer)
    - A-F8 (D5, known defect, domain-engineer)
    - SVC-P10-D2 (accepted residual)
    - one pending test from an earlier phase
- **Stage B round-1 hook marker: not recorded.** The orchestrator ran that check in the background with its output redirected to a file, so the PostToolUse hook never observed it. Content check: no `.scala` file under `modules/` or `tests/` changed after 07:18, and the check started after that. The diff of the tracked files hashes the same before and after.
- **Round 2 final check** (`logs/checkR2.log`), run through the sanctioned command `bash .claude/hooks/verify-tests-ran.sh run`:
  - **PASSED**, exit 0, `Total time: 873 s (0:14:33.0), completed Nov 24, 2026, 9:14:02 AM`, followed by `verify-tests-ran: recorded a successful 'sbt check' run in .claude/.last-test-run`.
  - Module totals, all with 0 failed: 375, 64, 65, 73, 401, 128, rag 217, services 111 and 57.
  - `tests` module: **476 passed, 0 failed, 7 ignored, 4 pending** (the same 4 pending tests as above).
  - Afterwards `.claude/hooks/verify-tests-ran.sh check` returned 0.
- **The first round-2 run recorded no marker** (`logs/checkR2-run1-nomarker.log`). Every test passed, but the script reported that source files changed during the run.
  - The cause is UNDETERMINED. No fingerprinted file had a modification time after the run started, and no stray non-Scala file was present afterwards.
  - During that run the orchestrator wrote report files under `docs/agent-runs/phase-11/`, which the fingerprint pattern does not cover.
  - The second run was made with nothing else running. The changed-file list was the same before and after it.

### Coverage by requirement

The full matrix is in `test-report-stage-a.md`; the Stage B strengthening is in `test-report-stage-b.md`.

| Category | Status |
|---|---|
| 1, 2, 3, 4, 7, 10, 11, 12, 15, 17, 18, 20, 21 | Gaps filled in p11adv |
| 5, 13, 14, 16, 19 | Existing coverage judged adequate |
| **6, 8 and 9** (unresolved or conflicting coauthor endpoints, Spark known-graph cases, common-name resolution in ER) | **Not covered from `tests/`.** BLOCKED-ON build-engineer: `tests.dependsOn` lacks `entityResolution` and `sparkAnalytics`. Module-level Spark tests exist (GraphAlgosSpec). Reviewer cases ER-1 and SP-1 have no test anywhere. |

## Stage B: what was approved and what happened

| Item | Owner | Result |
|---|---|---|
| D1 | domain-engineer | Fixed. A blank `secrets.llmSecretName` (file or override) counts as unset. New test in ConfigContractSpec; fail-before shown |
| C-F3 | rag-engineer | Fixed, with residuals R-4, R-5 and R-6. Stored text renders as `(stored text) "..."`, and every composed line passes a line guard |
| C-F4 | rag-engineer | **Fix incomplete: R-1 MAJOR.** The whole-sentence rule is in place, but sentence splitting can still be bypassed (ellipsis, "U.S.") |
| D2 and D3 | rag-engineer | Fixed. Bounded, jittered retries of Retryable failures only, tested with fake clocks. Residuals R-7, R-8 and R-9 |
| D4 and D5 → known-defect form | test-engineer | Done with `pendingUntilFixed`, renamed A-F9 and A-F8, assertions unchanged (re-review confirmed) |
| p11adv weak-test review | test-engineer | Done. 12 tests strengthened, 2 added. Re-review: R-10 and R-11 NITs |
| 2 ragadv fixture edits (C-F4 consequence) | test-engineer | Done, fixture values only. Re-review confirmed every assertion unchanged |

**Stage B re-review: REQUEST_CHANGES** (`review-report-stage-b.md`).

| ID | Severity | Owner | Finding |
|---|---|---|---|
| R-1 | MAJOR | rag-engineer | C-F4 bypass. "Dr. Lee has never... coauthored with the Acme lab." still VERIFIES the value "coauthored with the Acme lab", because an ellipsis always ends a sentence (`Verification.scala:164`, `:180-181`). An unlisted dotted token such as "U.S." does the same. The orchestrator confirmed the code path by reading; it was not run |
| R-2 | MINOR | rag-engineer | Snippet and chunk edges are treated as sentence edges |
| R-3 | MINOR | human | A negation in a following sentence is out of reach of the whole-sentence rule. Accept as residual, or ask for a context rule |
| R-4 | MINOR | rag-engineer | Stored values in CONFLICTING reasons and gap details are not passed through `AnswerText.value`, so a bare `[G1]` can appear inside one line |
| R-5 | MINOR | rag-engineer | Look-alike quotes and brackets and format characters are not escaped |
| R-6 | MINOR | rag-engineer | Derived temporal attributes and ID-list values are mislabelled "(stored text)" |
| R-7 | MINOR | human, then storage-engineer and rag-engineer | Retries cover everything storage classes as Retryable: 5xx, 409 and I/O errors, not only throttling and timeouts |
| R-8 | MINOR | rag-engineer | The deadline bounds sleeps only, not the start of each attempt |
| R-9 | MINOR | rag-engineer | The runtime deadline wiring is untested |
| R-10, R-11 | NIT | test-engineer | An oracle that uses `AnswerText.stored`; the phantom check is unreachable inside the pending wrapper |
| R-12 | NIT | domain-engineer | An NBSP-only secret name is accepted |
| R-13 | NIT | rag-engineer | The 300-character quote cut |
| R-14 | NIT | human | Confirm the test-engineer scope (2 new FaultSpec tests, renames) |

## Stage B round 2 (R-1 only)

Approved round 2 for R-1 only, with this rule: verification fails closed when the matched stored field contains an ellipsis, an abbreviation that could end a sentence, or a negation cue.

| Step | Result |
|---|---|
| test-engineer: bypass tests | `tests/src/test/scala/p11adv/AdversarialP11SentenceBypassSpec.scala`, 10 tests: ellipsis, U.S., Dr., e.g., i.e., decimal, quote, line break, R-3 next sentence, clean control. Against the round-1 code: `Tests: succeeded 1, failed 9` (`logs/r2-bypass-before.log`) |
| rag-engineer: fix | `Verification.scala` only. Fails closed on any cue in a matched cited description (ellipsis, dotted or listed abbreviation, single initial, dot before a lowercase word, a 32-word negation list, `n't`). Line breaks no longer split sentences. New `SemanticCueSpec` and `SemanticCueUnitSpec`; fail-before `Tests: succeeded 1, failed 9` (in the agent report, not filed as a log). States that R-3 is covered within one stored field |
| Changed existing assertion | rag-engineer's own round-1 test in `Phase11OutputIntegritySpec`, "the whole cited sentence still verifies…", now asserts UNSUPPORTED and fail-closed for "Dr. Lee has never coauthored with the Acme lab." The round-2 reviewer judged this "legitimate, not a weakening". See DV-8 |
| Final check | `logs/checkR2.log`, hook-recorded, exit 0 (see Tests) |
| Re-review | **REQUEST_CHANGES** (`review-report-round2.md`). As the human instructed, there is no third round |

**R-1 stays an OPEN MAJOR** (owner rag-engineer). The round-2 re-review found:

| ID | Severity | Owner | Finding |
|---|---|---|---|
| RR2-F1 | MAJOR, open (human decision: open with R-1; no round 3) | rag-engineer | The cue check reads the bundle snippet, which is cut at `maxSnippetChars = 600`, not the whole stored field (`Verification.scala:364`, `Evidence.scala:378-386`). A description over 600 chars with "That report was retracted." after char 600 still VERIFIES the first sentence. The orchestrator confirmed the code lines by reading; not run |
| RR2-F2 | MAJOR, open (human decision: open with R-1; no round 3) | rag-engineer | Inflections of listed cues are missed ("denying", "disputes", "rejects", "refuting", "retracting", "withdrawing"). So is `n't` written with other apostrophes (U+00B4, U+02BC, U+FF07, U+2018, a backtick, or none): the list is exact-word, and `NtContraction` accepts only `'` and `’` (`Verification.scala:246-282`). The orchestrator confirmed "denied" is listed and "denying" is not; not run |
| RR2-F3 | MINOR | accepted by the human as residual risk (L-3) | Unlisted negators and qualifiers: hardly, allegedly, unlikely, debunked, misattributed, erratum, corrigendum, former, ex- |
| RR2-F4 | MINOR | accepted by the human as residual risk (L-4) | "Lee coauthored with the Acme lab?" VERIFIES and is quoted without the "?" (from round 1) |
| RR2-F5 | MINOR | accepted by the human as residual risk (L-5) | Unmatched cited descriptions are not checked. The quote is attributed to the first cited ID, which may be the negating one (a provenance issue; it predates round 2) |
| RR2-F6 | MINOR | accepted by the human as residual risk (L-6) | Unicode obfuscation (zero-width, combining, Cyrillic, fullwidth), ellipsis look-alikes, unlisted abbreviations ("Intl.") |
| RR2-F7, F8 | NIT | rag-engineer | One unit assertion and one no-quote check that cannot fail |
| RR2-F9 | NIT | rag-engineer | An orphaned scaladoc and a duplicate "dept" |

**Trade-off of the fail-closed rule (recorded at the human's instruction):** because verification now fails closed, most real profile and community descriptions will produce no verified semantic quote. Any matched description containing an initial ("J. Smith"), "et al.", "no longer", "not only", "false discovery rate", "Acme Co." or a similar cue refuses every semantic quote from it. Graph facts are unaffected.

## Human decisions (supplied by the human after round 2)

Recorded by the orchestrator exactly as the human gave them. These are decisions on individual findings, not a gate decision; the gate is still unsigned.

- **R-3** (a negation in a different sentence): **accepted as a residual risk.** The fail-closed cue rule covers it only partly (within one matched field, test i). Recorded in Limitations (L-1).
- **R-7** (retries cover 5xx, 409 and network errors as well as throttling and timeouts): **accepted.** These are read-path retries (vector query, query embedding). Recorded as a deviation from the original wording (DV-10).
- **R-14** (two extra FaultSpec tests; D4 and D5 renamed): **accepted.** ID mapping:

  | Old ID (Stage A) | New ID | Owner | Test |
  |---|---|---|---|
  | D4 | A-F9 | hadoop-engineer | `AdversarialP11XmlDoiSpec`: "A-F9 (hadoop-engineer, known defect): a '/>' inside a quoted attribute does not end the record early…", `pendingUntilFixed` |
  | D5 | A-F8 | domain-engineer (deferred) | `AdversarialP11XmlDoiSpec`: "A-F8 (domain-engineer, deferred known defect): DOI: a percent-encoded doi.org URL joins with the plain DOI it encodes", `pendingUntilFixed` |

  The two extra tests in `AdversarialP11FaultSpec` (per `test-report-stage-b.md`): "fatal failure never retried" and "retry deadline".
- **RR2-F1 and RR2-F2:** **open MAJOR, together with R-1. No round 3.**
- **RR2-F3, RR2-F4, RR2-F5 and RR2-F6** (other negating words, a question read as a statement, other cited descriptions not checked, Unicode tricks): **accepted as residual risks,** listed in Limitations (L-3 to L-6).
- **DV-8** (changed assertion in the round-1 test): **left for the human** to decide after reading the diff. See the decision line under DV-8.

## Limitations (accepted residual risks)

- **L-1 (R-3):** a negation or retraction in a different sentence of the stored text is caught only when it is in the same matched field and inside the checked text. It is missed after the 600-character snippet cut (RR2-F1, open) and in other cited descriptions (L-5).
- **L-2 (trade-off):** because verification fails closed, most real profile and community descriptions will produce no verified semantic quote. Graph facts are unaffected.
- **L-3 (RR2-F3):** unlisted negators and qualifiers (hardly, allegedly, unlikely, debunked, misattributed, erratum, corrigendum, former, ex-) are not cues.
- **L-4 (RR2-F4):** a question in stored text ("Lee coauthored with the Acme lab?") can be read as a statement and verified.
- **L-5 (RR2-F5):** cited descriptions that did not match the claim are not checked for cues, and the quote is attributed to the first cited ID.
- **L-6 (RR2-F6):** Unicode tricks (zero-width, combining, Cyrillic or fullwidth characters, ellipsis look-alikes) and unlisted abbreviations ("Intl.") can evade the cue check.
- All results remain fake-backed, UNVERIFIED against the real services.

## Deferred findings (not approved for Stage B; open)

Source report codes: A = `review-report-a-core-hadoop-build.md`, B = `review-report-b-er-spark.md`, C = `review-report-c-storage-rag.md`, D = `review-report-d-services-docs-control.md`, T = `test-report-stage-a.md`. Severity is the reviewer's.

### entity-resolution-engineer
- ER-1 MAJOR: transitive over-merge across a chain of accepted pairs (`Resolve.scala:56-73`) (B)
- ER-2 MAJOR: when a component is split, the "accepted" decisions are kept and ORCID identity is lost (B)
- ER-3 MAJOR: evaluation measures pair decisions, not the output clusters (B)
- ER-4 MINOR: records and pairs dropped without counters (B)
- ER-5 MINOR: groups of more than 200 handled inconsistently (B)
- ER-6 MINOR: cost of candidate generation in large groups (B)
- ER-7 MINOR: adjudication prompt injection; needs human escalation before any live adjudicator (B)
- ER-8 NIT: fixed output location in provenance (B)
- T-1 MINOR: ClusterSpec real-data test skipped silently; drafts-only invariant (B)
- T-2 MINOR (ER part): no test for an initials-bridge chain (B)

### spark-engineer
- SP-1 MAJOR: unresolved cross-source slot inflates teamSize, C_r and edges (B)
- SP-2 MINOR: summaries overstate distinct coauthors (B)
- SP-3 MINOR: raw names in summary text (B; consumer side to rag-engineer)
- SP-4 MINOR: silent null filtering contrary to the doc (B)
- SP-5 MINOR: checkpoint and k-core cost (B)
- SP-7 NIT: NPE on an empty window in Describe (B)
- SP-8 NIT: absolute paths in provenance (B)
- T-2 MINOR (Spark part): no empty-window or edgeless-graph tests (B)

### storage-engineer
- C-F1 MAJOR (storage part): templates return no edge or endpoint loadRunId; no delete path (C)
- C-F2 MAJOR (storage part): per-window metrics from an earlier run survive re-stamping (C)
- C-F5 MAJOR: vector put fallback multiplies calls (C)
- C-F6 MINOR: retry has no backoff cap or deadline (C; config bounds to domain-engineer)
- C-F7 MINOR: ambiguous write reported as a conflict (C)
- C-F8 MINOR: Neptune load ID not recorded (C)
- C-F9 MINOR: bulk-load error counts ignored (C)
- C-F12 MINOR: no model version on summary vectors (C)
- C-F13 MINOR: replay order unprotected in EntityLinkCache (C)
- C-F16 MINOR: reruns never converge with deterministic rejections (C)
- C-F18 MINOR (write path): no production `rag:v1:` write path (C)
- C-F20 MINOR (module fakes) (C)

### rag-engineer (not approved)
- C-F1 MAJOR (rag part): stale coauthor edges and works accepted (C)
- C-F2 MAJOR (rag part): per-window stamp not checked (C)
- C-F10 MINOR: uncited conflicting facts ignored (C)
- C-F11 MINOR: display_name taken from the directory (C)
- C-F14 MINOR: semantic hits not tied to the run (C)
- C-F15 MINOR: dedup code contradicts its doc (C)
- C-F17 MINOR: institution token filter too loose (C)
- C-F18 MINOR (seal): public `PlannedVector`/`DocRecord` (C)
- C-F19 NIT: dirty code version accepted (C)
- SP-3 consumer side (B)

### domain-engineer
- A-F2 MAJOR: DynamoDB table naming contradiction (A)
- A-F3 MAJOR: Config gap (dead `deployment()`, unread `storage.vectorIndex`, missing `services.*` keys) (A)
- D5 / A-F8 MINOR: DOI not percent-decoded (`Ids.scala:148-152`); frozen formula, needs versioning (A, T)
- A-F4 (config upper bound part), A-F7, A-F18, A-F20 (A)
- C-F5 and C-F6 config upper bounds (C)

### hadoop-engineer
- A-F1 MAJOR (hadoop part): per-input sha256 and sample identity in provenance (A)
- D4 / A-F9 MINOR: `/>` inside an attribute ends a record early (`InputFormats.scala:229-234`) (A, T)
- A-F4 MINOR: integer overflow in `JsonRecordReader` (A)
- A-F6 MINOR: StAX implementation not pinned (A)
- A-F10 MINOR: reject output depends on value order (A)
- A-F11 MINOR: unbounded work-group buffer; stale OpenAlex copy can win (A)
- A-F12 MINOR: `outputLocation` names a path that never exists (A)
- A-F13 MINOR: `-dirty` misses untracked files (A)
- A-F15 NIT, A-F19 NIT (A)

### dataset-engineer
- A-F1 MAJOR (dataset part): per-sample and synthetic version IDs (A)
- A-F16 NIT: sampler comment (A)

### build-engineer
- A-F14 MINOR: `.gitignore` re-includes `.env.example`; no `*.tfvars`/`*.pem`/`*.key` patterns (A)
- A-F17 NIT: contract suites may run twice (A)
- P11D-7 NIT: stale comment in `build.sbt` (D)
- SP-6 NIT: unused dependency (B)
- `tests.dependsOn` lacks entityResolution and sparkAnalytics, which blocks the cross-module ER and Spark adversarial tests (T)

### service-engineer
- P11D-2 MINOR: unusual Transfer-Encoding values not refused (D)
- P11D-5 MINOR: in-memory stores bounded by count, not bytes (D)
- P11D-6 NIT: cursor offset overflow (D)
- P11D-8 NIT: TTL can expire an in-progress idempotency key (D)

### orchestrator, documentation-engineer and the human
- P11D-1 MAJOR: the Phase 10 gate logs are git-ignored and not staged (D)
- P11D-4 MINOR: gate claims not fully backed (D)

### factory-engineer and the human
- P11D-3 MINOR: `git checkout *` allowed without a prompt and not guarded (D)
- P11D-9 MINOR: `docs/agent-runs/**` has no ratified owner (D)

### test-engineer
- C-F20 (tests/** part): the AdvNeptune fake has no edge or run identity (C)
- A-F5: covered in Stage A by the direct-parser XXE tests (T); listed for completeness

## Not reviewed, or only skimmed, in Stage A

Taken from each reviewer's own statement. **The full review was not complete.**

- **Part A (core, hadoop, datasets, build):**
  - core: not read: GraphIds, ResolutionRecords and Enums; Records.scala lines 160-570; core tests other than parts of ConfigContractSpec; the frozen JSON files. Only skimmed: LoadManifestChecks.
  - hadoop: Normalizers.scala lines 274-660 (OpenAlex and Crossref) were seen only through grep. Not read: PipelineIntegrationSpec, IngestIntegrationSpec, IngestHarness, most of UnitSpec, RepairSpec, Repair2Spec, DiskChecker.java.
  - tests/: AdversarialUnicode, MissingFields and DuplicateId specs, Fixtures, AdvHarness, CommonNameBlock, GiantTeam and CrossCutting were not read.
  - datasets: not read: README, `schemas/*.md`, the dblp-filter scripts, the openalex, crossref and orcid samplers, build-orcid-synthetic.sh, and manifest lines 415-593. Samples were only grepped.
- **Part B (entity-resolution, spark):**
  - Not read: Suggestion.scala; Adjudication.scala lines 1-179 and the prompt resource.
  - Partly read: Gold.scala and Queue.scala. Skimmed: Describe.scala.
  - ER test bodies other than ClusterSpec were not read; only the names of the Spark test bodies were seen. CrossCuttingSpec and Fixtures were seen by test name only.
- **Part C (storage, rag):**
  - Not read: storage Rows.scala and LoaderProvenance.scala; rag Render.scala and Chunking.scala; the benchmark JSON. None of the rag src/test files were read.
  - Of the storage tests, only Fakes.scala and part of NeptuneLoadContractSpec were read.
  - Most of the tests/ storage and ragadv suites were not read.
- **Part D (services, docs, control plane):**
  - Not read in full: QueryApi, EvidenceExplain, GraphApi, OpsAndUnit and Repair1-3 specs, ServiceFakes, and most svcadv suites.
  - Hook scripts other than parts of `guard-dangerous.sh`, `.mcp.json`, and the bodies of the agent files were not read.
  - `docs/agent-runs/**` was not read beyond the Phase 9 and 10 gates and spot-checks.
  - README.md is a single line, so the documentation-claims review was effectively limited to the gate files.
- **Stage B re-review:** not read: storage Retry.scala in full, the services module, RagFixtures, CollabFixture, CollabAdv, RagAdv, FakeLlm, and most of Render.scala and Chunking.scala.

## Spec gate versus this phase (deviation from the spec gate)

| Spec gate condition | Status |
|---|---|
| No critical or major verified finding remains | **NOT MET.** R-1 (MAJOR) remains open after round 2, with round-2 MAJORs RR2-F1 and RR2-F2. Every MAJOR Stage A finding outside the approved set is deferred: ER-1, ER-2, ER-3, SP-1, C-F1, C-F2, C-F5, A-F1, A-F2, A-F3 and P11D-1 |
| Every production behavior has a relevant test | **NOT MET.** No cross-module ER or Spark adversarial tests (categories 6, 8 and 9 blocked); ER-1 and SP-1 untested |
| All tests pass under their declared profiles | Met for the local profile (`logs/checkR2.log`, exit 0, hook-recorded), with 2 known defects pending (A-F9, A-F8). The AWS profile was not run: no approved profile |
| No reviewer wrote production code | Met. code-reviewer has no write tools, and each report states it wrote nothing |
| Repair records identify owners and rerun evidence | Met for D1, C-F3, C-F4, D2 and D3 (`repair-*.md`, `test-report-stage-b.md`, `logs/checkB.log`) |
| Repair loop repeats until APPROVE or human escalation | Stopped after Stage B round 2 at REQUEST_CHANGES, as the human instructed ("If it returns REQUEST_CHANGES again, STOP"). This is a human escalation |

## Deviations

- **DV-1:** the spec gate is not met (see above).
- **DV-2: order.**
  - In Stage A the four reviewers ran at the same time as test-engineer, not after it. They reviewed the start-of-phase baseline and were told to ignore `p11adv/`, which was still being written.
  - In Stage B the re-review started while the full check was running, not after it. No source changed during the check (`logs/stageb-tracked.diff` hashes the same before and after), so both saw the same content.
- **DV-3: reviewer items relayed.** During Stage A the orchestrator relayed 5 reviewer items to test-engineer (XXE, DOI percent-encoding, `/>` in an attribute, the ER chain, Müller/Mueller). Items 1-3 were added as tests; items 4-5 are blocked.
- **DV-4: test-engineer scope in Stage B.**
  - The 2 ragadv fixture edits were not on the human's list. They were routed as a direct consequence of the approved C-F4 fix, under the rule "fixture values only, no assertion weakened".
  - test-engineer also added 2 FaultSpec tests and renamed D4 and D5 (R-14). The human accepted this (see Human decisions, with the ID mapping).
- **DV-5: hook marker.** The Stage B round-1 check was not recorded, and the first round-2 run wrote no marker. The second round-2 run did record it (see Tests).
- **DV-6: filing.**
  - The orchestrator wrote this folder at the human's instruction. `docs/agent-runs/**` has no ratified owner (P11D-9).
  - The reports are transcribed, not byte-verified.
  - The `.log` files are git-ignored (see Evidence).
- **DV-7: ragadv fixture changes.** In Stage B round 1, `tests/src/test/scala/ragadv/AdversarialCollabVerificationSpec.scala` was changed in 2 tests.
  - The change was not on the human's approved list. The orchestrator routed it to test-engineer as a consequence of the approved C-F4 fix.
  - Only fixture values changed, to whole sentences. The Stage B re-review confirmed every assertion is the same expression, none conditional and none removed.
  - test-engineer noted that two loop assertions in the second test can pass on empty lists. They were left unchanged because only fixture changes were allowed.
- **DV-8: an existing assertion changed in round 2.** rag-engineer changed its own round-1 test in `Phase11OutputIntegritySpec` from "whole negated sentence VERIFIES" to "refused, fail closed".
  - The human's round-2 rule requires this result. The round-2 reviewer judged it "legitimate, not a weakening".
  - The human said no existing assertion may be weakened. The human will decide this after reading the diff. `modules/rag/src/test/scala/Phase11OutputIntegritySpec.scala` is untracked, so no committed version exists to diff against; the round-2 change is described in `repair-round2-rag-engineer.md` and `review-report-round2.md`.
  - **DV-8 decision:** ACCEPTED by the human (orchestrator recommendation adopted after the human stated they had read it). It is not a weakening. The old assertion expected the negated sentence "Dr. Lee has never coauthored with the Acme lab." to be VERIFIED and quoted, which is exactly what the human's R-1 rule forbids. The new test (`Phase11OutputIntegritySpec.scala:142-160`) is stricter: three claims must be UNSUPPORTED, two must carry a "fail closed" reason, and neither quote may appear in the answer. The old positive behaviour (a clean whole sentence verifies and is quoted) is still covered by the clean control in `AdversarialP11SentenceBypassSpec`. Minor gap, not blocking: the "tail" claim's reason is not checked for "fail closed".
- **DV-9: re-review ordering.**
  - In Stage B round 1, the orchestrator started the code-reviewer re-review while the full check was still running. The human's order was check first, then review.
  - No source changed during the check (same diff hash before and after), so both saw the same content. The check passed, but the reviewer could not cite its result.
  - In round 2 the re-review started only after the hook-recorded check had finished, as instructed.
- **DV-10: retry scope wider than the original wording (R-7).** The Stage B approval said retries apply only to transient throttling or timeouts. The implementation retries everything storage classes as Retryable, which also includes 5xx, 409 and network (I/O) errors. The human accepted this because these are read-path retries only (vector query and query embedding). Validation errors are still never retried.


## Options for the decision (drafted by the orchestrator; the human decides)

The human's decision is recorded in the Signature section (ACCEPT WITH CONDITIONS). The orchestrator's original suggestion, kept for the record: do not accept Phase 11 as meeting the spec gate. R-1 is recorded as an open MAJOR (with RR2-F1 and RR2-F2), and it blocks any live use of semantic (description) verification.

Possible conditions for an ACCEPT WITH CONDITIONS:
1. Semantic (description) claims are not shown to users in any live deployment until R-1, RR2-F1 and RR2-F2 are fixed and re-reviewed.
2. No live ER or graph build is used for reported results until ER-1, ER-2, ER-3 and SP-1 are repaired and covered by tests (this needs the `tests.dependsOn` decision).
3. Stale-data findings C-F1 and C-F2 are fixed before a second graph run is loaded into the same Neptune cluster.
4. A-F1 provenance is fixed before any result cites ORCID data.
5. The Phase 10 and Phase 11 logs are force-added at commit (P11D-1).
6. The residual risks in Limitations (L-1 to L-6) are carried into any live-use decision.

## Gate checklist

Ticked by the orchestrator at the human's request on 2026-11-24. A box is ticked only where filed evidence, or a decision the human gave in the session, supports it, and each tick names its basis. The last five boxes were ticked after the human stated they had read everything.

- [x] Stage A reports, findings and coverage matrix reviewed. Basis: the human stated in the session on 2026-11-24 "I read all of them" and asked for the remaining items to be filled
- [x] The final full `sbt check` passed and was hook-recorded (`logs/checkR2.log`). Basis: exit 0 in the log, and the Stop-hook `check` mode returned 0 on 2026-11-24 after the gate edits
- [x] The round-2 re-review verdict (REQUEST_CHANGES; R-1 open MAJOR, with RR2-F1 and RR2-F2) and its handling decided. Basis: the human's decision "open MAJOR, together with R-1. No round 3."
- [x] The decisions recorded under Human decisions, and the Limitations, confirmed. Basis: supplied by the human in the session
- [x] DV-8 decided after reading the diff: accepted. Basis: the human stated in the session on 2026-11-24 "I read all of them" and asked for the remaining items to be filled
- [x] The deferred findings above accepted as open, with owners. Basis: the human stated in the session on 2026-11-24 "I read all of them" and asked for the remaining items to be filled
- [x] The not-reviewed areas accepted, or scheduled for review. Basis: the human stated in the session on 2026-11-24 "I read all of them" and asked for the remaining items to be filled
- [x] Deviations DV-1 to DV-10 accepted. Basis: the human stated in the session on 2026-11-24 "I read all of them" and asked for the remaining items to be filled
- [x] Results accepted as fake-backed only. Basis: the human's ACCEPT WITH CONDITIONS, condition 6

## Signature

Name: Kalvin Pham
Date: 11/24/26
Decision: ACCEPT WITH CONDITIONS
Conditions:
1. Semantic (description) claims are not shown to users in any live deployment until R-1, RR2-F1 and RR2-F2 are fixed and re-reviewed (owner: rag-engineer).
2. No live ER or graph build is used for reported results until ER-1, ER-2, ER-3 and SP-1 are repaired and covered by tests. This needs the `tests.dependsOn` decision (owners: entity-resolution-engineer, spark-engineer, build-engineer).
3. C-F1 and C-F2 (stale data) are fixed before a second graph run is loaded into the same Neptune cluster (owners: storage-engineer and rag-engineer, one part each).
4. A-F1 provenance is fixed before any result cites ORCID data (owners: hadoop-engineer and dataset-engineer, one part each).
5. The Phase 10 and Phase 11 logs are force-added at commit (`git add -f`, P11D-1).
6. The residual risks L-1 to L-6 are carried into any live-use decision, and all Phase 11 results stay labelled fake-backed, UNVERIFIED against the real services.
7. DV-8 is accepted (see the DV-8 decision line).
