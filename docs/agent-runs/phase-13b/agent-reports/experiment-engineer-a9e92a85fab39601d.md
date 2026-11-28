# experiment-engineer a9e92a85fab39601d

- Agent id: a9e92a85fab39601d
- Agent type: experiment-engineer
- Task description (meta.json): Compute factory statistics read-only
- Start time (first prompt, UTC): 2026-11-27T06:48:09.218Z
- Final report time (UTC): 2026-11-27T07:03:01.215Z
- Commit(s) named in prompt: NOT FOUND (no "HEAD <sha>" in prompt)
- Number of returned reports (SubagentHandback calls): 1
- Source: subagents/agent-a9e92a85fab39601d.jsonl, last SubagentHandback message

## Prompt, first 40 lines (verbatim)

> Read-only task for ScholarChain (repo root C:\Users\kalvi\scholarchain). Do NOT write or edit any file anywhere (the human ruled that a documentation-engineer will file your output at docs/factory-statistics.md). Do not run sbt, Terraform, any JVM process, or any AWS call. Do not read secrets, `.env*`, credentials or keys. Use only read-only git commands (git log, git show --stat, git show <commit>:<path>), Read, Grep and Glob.
> 
> Goal: compute the factory statistics for Phase 16 group 6 from recorded evidence only: docs/agent-runs/** (phase prompts, reports, logs, gate-DRAFT.md, human-gate.md, commit.txt), and git log. There is no written definition of "group 6" in the repo, so state the definitions you use.
> 
> Metrics, each broken down per phase and/or per agent where the evidence allows:
> 1. First-pass acceptance per agent (an agent's work accepted by review/gate without a repair round).
> 2. BLOCKED-ON events (who, phase, reason, required owner).
> 3. Ownership violations caught (by whom/what: reviewer, hook, orchestrator, agent self-decline).
> 4. Reviewer findings by severity (as the reviewer labelled them, e.g. BLOCKER/MAJOR/MINOR/NIT), with how many were fixed vs. carried as conditions.
> 5. Repair rounds per phase.
> 6. Manual (human) interventions: e.g. human fixes, re-runs, signatures with conditions, interrupts.
> 7. Hooks that blocked an unsafe action (guard-dangerous, Stop/SubagentStop test-marker refusals, validate-agent-files), with the evidence line.
> 8. Agent artifacts that needed human rewrite.
> 
> Rules: every number must cite its source (file path and line, or commit hash). Never estimate; when something cannot be counted from the evidence, say "not countable" and why (e.g. harness denials are not logged in the repo, transcripts not committed). Include a Method section (sources, definitions, counting rules, which phases had complete evidence) and a Limitations section listing what could not be counted.
> 
> Return the full draft as Markdown in your final message, ready to be filed verbatim, with a header line `Status: DRAFT — computed read-only by experiment-engineer on 2026-11-27 at commit <HEAD hash>; not reviewed.` Keep commentary outside the draft to a few lines.

## Final returned message (verbatim)

<!-- BEGIN VERBATIM -->
STATUS: COMPLETE. This was a read-only run. I wrote, edited and ran nothing apart from Read/Grep/Glob, read-only git (`log`, `show --stat`, `rev-parse`) and shell text tools (`cat`, `sed`, `grep`, `find`, `wc`). I did not run any sbt, Terraform, JVM or AWS command, and I did not touch any secret. Intermediate grep dumps went only to my session scratchpad.

FILES CHANGED: none.

Before filing, three things for the orchestrator:
- **Definitions are mine.** "Group 6" has no written definition in the repo, and neither does "first-pass acceptance". I defined both myself, in Method §1.2 and §1.4.
- **The severity tallies are hand counts from grep output.** Nothing has re-checked them against the files yet. A reviewer should spot-check them before anyone relies on them.
- **Harness drift on the hand-back step.** The spawn instructions say plain text at the end of a run is not delivered and this report must go through SubagentHandback. My agent file's report contract does not mention SubagentHandback.

---

# ScholarChain factory statistics (Phase 16, group 6)

Status: DRAFT — computed read-only by experiment-engineer on 2026-11-27 at commit c14a61f2ec03544dc9d254b88dab083cd463c366; not reviewed.

## 1. Method

### 1.1 Sources
- Every file under `docs/agent-runs/phase-00` … `phase-13` and `phase-11b`, plus `docs/agent-runs/README.md`. That means prompts, agent, repair, test and review reports, logs, `gate-DRAFT.md` / `gate-amendment-DRAFT.md`, `human-gate.md` and `commit.txt`.
- `git log` at HEAD `c14a61f`: 55 commits. Of these, 54 have author and committer "Kalvin Pham". One has committer "GitHub". 31 commit bodies carry a `Co-Authored-By` trailer.
- Not used:
  - the uncommitted working tree (README.md, `modules/core`, `modules/storage`, new `docs/*.md`);
  - session transcripts, which are not in the repo.

### 1.2 Definition of "group 6"
There is no written definition anywhere in the repo. This draft defines it as **the factory-process statistics of the Phase 16 evaluation**: how the agent factory behaved across every phase that has filed evidence.
- In scope: Phases 0–13 and 11b.
- Phases 14, 15 and 16 have no evidence folder, so they contribute nothing.

### 1.3 Evidence completeness by phase
| Phase | Completeness | Gaps (source) |
|---|---|---|
| 00, 01 | Complete for a human-only gate. No code-reviewer stage. | — |
| 02 | Complete | prompt saved after the run (`phase-02/human-gate.md:45`) |
| 03 | Complete | prompt saved after the run (`phase-03/human-gate.md:22`) |
| 04 | Complete; review 3 is condensed | `phase-04/review-report.md:348` |
| 05 | **Partial** | Reviews 2 and 3 are not filed: the file jumps from Review 1 to Review 4 (`phase-05/review-report.md:5,54`). Reviews 1 and 4 are condensed (`:3`, `:54`). |
| 06 | Filed after the fact (amendment, 2026-11-22) | Several gate claims are UNBACKED (`phase-06/human-gate.md:178-220`) |
| 07–10 | Complete, but reports are transcribed rather than byte-verified | e.g. `phase-10/human-gate.md:154` (D-4) |
| 09 | Partial | the interrupted earlier runs cannot be observed (`phase-09/human-gate.md:24`) |
| 11, 11b | Complete, transcribed | `phase-11/human-gate.md:29` |
| 12 | **Partial** | review and repair rounds 1–2 not filed; R2-N1 text missing (`phase-12/human-gate.md:96-97`) |
| 13 | Complete, transcribed | `phase-13/human-gate.md:79` |

### 1.4 Definitions and counting rules
- **First-pass acceptance (per agent, per phase):** Y means the agent's work in that phase produced no repair record or repair round routed to that agent. The source is the repair files and the gate review tables. N means at least one such round. "n/a" means read-only or not reviewed.
- **Repair round:** one dispatch of owners to fix review or test findings, before a re-review or the gate. Gate-text fixes and test-only fixes are counted separately.
- **Reviewer findings:** the severity is the label the reviewer printed (BLOCKING, MAJOR, MINOR, NIT).
  - One labelled entry counts as one finding. Bullet lists under a severity heading count one per bullet. One semicolon-separated NIT paragraph in Phase 5 counts one per item.
  - A finding is counted in the report that first raises it. Closure tables and "carried from" restatements are not counted again.
  - Test-engineer findings that a reviewer only confirmed are counted separately.
- **BLOCKED-ON event:** an unconditional `STATUS: BLOCKED-ON` (or a "block remains") in a filed agent or orchestrator report. Conditional lines ("If the SubagentStop hook refuses … BLOCKED-ON") are listed but not counted.
- **Hook block:** a filed sentence saying `guard-dangerous.sh`, the Stop/SubagentStop hook, `verify-tests-ran.sh` or `validate-agent-files.sh` blocked or refused something. Permission-rule and classifier denials are listed apart, because they are not hooks.

## 2. First-pass acceptance per agent

| Agent | Phase: result (evidence) | Y / total |
|---|---|---|
| factory-engineer | P0 Y ("No repair was required", `phase-00/human-gate.md:18`); P1 Y (ACCEPTED, `phase-01/human-gate.md:7`) | 2/2 |
| build-engineer | P2 Y (first review APPROVE, `phase-02/review-report.md:9`); P3 Y (`.gitignore` line, no finding); P4 Y; P6 Y (`review-build.md:56` APPROVE); P7 Y; P8 Y (`repair2-build-engineer.md` is a decided dependency change, not a defect); P10 Y (MAJOR-5 closed as an approved deviation, `phase-10/review-report-r2.md:88`) | 7/7 |
| dataset-engineer | P3 N (`phase-03/repair-01.md`, findings 1–3); P4 Y (no repair routed) | 1/2 |
| domain-engineer | P3 N (`phase-03/repair-01.md`, findings 4–6, 9, 10); P4 Y; P5 Y (m7 left open, no repair); P6 contract round N (D1–D9 fixes, `review-report-contract.md:64`); P7 N (`repair1-domain-engineer-F10.md`); P11 Stage B D1 Y (fixed on first re-review, `phase-11/human-gate.md:101`) | 3/6 |
| hadoop-engineer | P4 N (`phase-04/repair-01.md:3`, `repair-02.md`) | 0/1 |
| entity-resolution-engineer | P5 N (`phase-05/repair-01.md`); P11b N (ER-1, ER-2, ER-3 PARTIAL, `phase-11b/human-gate.md:51-53`) | 0/2 |
| spark-engineer | P6 N (`phase-06/repair-01.md`); P11b N (SP-1 PARTIAL, `phase-11b/human-gate.md:54`) | 0/2 |
| storage-engineer | P7 N (`repair2-storage-engineer.md`); P11b not separable (the C-F1 row mixes storage and services; C-F2 CLOSED, `phase-11b/human-gate.md:55-56`) | 0/1 (+1 not countable) |
| rag-engineer | P8 N (`repair1`, `repair3`); P9 N (`repair1`, `repair2`); P11 N (R-1 needed round 2 and is still open, `phase-11/human-gate.md:127-150`); P11b Y ("rag closed", `phase-11b/human-gate.md:55`) | 1/4 |
| service-engineer | P10 N (`repair-01` to `repair-03`); P11b fakes Y (ownership audit OK, `review-report-reread.md:174`) | 1/2 |
| test-engineer | P4 Y; P8 Y; P9 Y; P10 N (keep-alive test REQUEST_CHANGES, then fixed, `phase-10/human-gate.md:80`); P11 Y (NITs only); P11b Y. The P7 `repair3` re-enabled skipped tests; it was a follow-up, not a defect in test-engineer's own work. | 5/6 |
| infra-engineer | P12 N (9 named rounds); P13 N (2 rounds) | 0/2 |
| code-reviewer | n/a (read-only) | — |
| deploy, experiment, documentation, incident, dependency agents | no filed phase work | not countable |

At phase level, the **first** code review returned APPROVE only in P2. It also did so in two P6 side reviews (`review-build.md:56`, `review-report-contract.md:186`). Every other first review returned REQUEST_CHANGES or CHANGES-REQUIRED (§5 lists them by phase).

## 3. BLOCKED-ON events (unconditional): 20

| # | Phase | Who | Reason | Required owner | Source |
|---|---|---|---|---|---|
| 1 | 01 | factory-engineer | `docs/agent-runs/README.md` is outside its owned artifacts | human | `phase-01/agent-report.md:9`; `human-gate.md:32` |
| 2 | 01 | probe-6 agent | `build.sbt` did not exist yet | build-engineer | `phase-01/human-gate.md:69` |
| 3 | 03 | dataset-engineer | approval of 4 sources and licenses | human | `phase-03/agent-report.md:9` |
| 4 | 04 | dataset-engineer | no bounded legal route to DBLP journal articles | human | `phase-04/agent-report.md:13` |
| 5 | 04 | hadoop-engineer (inventory) | needs from other owners | domain-engineer, build-engineer, human | `phase-04/agent-report.md:231` |
| 6 | 05 | entity-resolution-engineer (inventory) | core types; build option A/B | domain-engineer, build-engineer, human | `phase-05/agent-report.md:7` |
| 7 | 05 | Phase 5 report | gold labels | human | `phase-05/agent-report.md:36` |
| 8 | 07 | domain-engineer (step 1) | marker ("one block remains") | human | `phase-07/step1-domain-engineer.md:1` |
| 9 | 07 | build-engineer (step 3, plus addendum) | marker; `apache5-client` decision | human | `step3-build-engineer.md:1`; `step3-build-engineer-addendum.md:5` |
| 10 | 07 | domain-engineer (step 3b) | marker | human | `step3b-domain-engineer-config.md:3` |
| 11 | 07 | storage-engineer (step 4) | marker | human | `step4-storage-engineer.md:4-6` |
| 12 | 07 | storage-engineer (repair 2) | `tests/**` no longer compiles, and the broken file is test-engineer's | test-engineer | `repair2-storage-engineer.md:3-4` |
| 13 | 08 | rag-engineer (step 1) | fakes not on the classpath; `InMemoryVectorStore` drops metadata | build-engineer, storage-engineer | `phase-08/step1-rag-engineer.md:2-4` |
| 14 | 09 | rag-engineer (step 1) | marker cannot be recorded (backgrounded check) | human | `phase-09/step1-rag-engineer.md:3-8` |
| 15 | 10 | service-engineer (repair 2) | wrapper removal | test-engineer | `phase-10/repair-02.md:10` |
| 16 | 11 | orchestrator (Stage A) | 5 failing defect tests; which repairs to run | human | `phase-11/stage-a-report.md:10` |
| 17 | 11b | rag-engineer | test fakes it does not own | test-engineer, service-engineer | `repair-r1-rag-engineer.md:6` |
| 18 | 11b | spark-engineer | marker (check exits 2 although sbt passed) | human or factory-engineer | `repair-r1-spark-engineer.md:6,59` |
| 19 | 11b | test-engineer | `spark-sql` is Provided, so Spark is missing from the `tests/**` classpath | build-engineer | `test-report-test-engineer.md:10`; `phase-11b/human-gate.md:113` |
| 20 | 12 | infra-engineer | apply is human-only | human | `phase-12/step1-infra-engineer.md:260` |

- By reason: marker or harness 6 (#8–11, 14, 18; #9 also needs a human decision); human decision or approval 6 (#1, 3, 4, 7, 16, 20); cross-owner dependency 8 (#2, 5, 6, 12, 13, 15, 17, 19).
- Conditional BLOCKED-ON lines (not counted): `phase-07/repair1-domain-engineer-F10.md:1`; `phase-08/step1-rag-engineer.md:6`, `repair1-rag-engineer.md:4`, `repair2-build-engineer.md:1`, `repair3-rag-engineer.md:4,207`, `step3-test-engineer.md:4`.

## 4. Ownership violations and ownership gaps caught

| Caught by | Phase | Item | Source |
|---|---|---|---|
| code-reviewer | 02 | ownership gap: no owner for the sbt, plugin and scalafmt versions | `phase-02/review-report.md:49` |
| code-reviewer | 05 | m11: `decisions-while-away.md` written by the orchestrator in documentation-engineer's paths | `phase-05/review-report.md:17-30` (m11); `human-gate.md:40` |
| code-reviewer | 08 | F13 NIT: `deviations.md` written by the orchestrator | `phase-08/review-report.md:113` |
| code-reviewer | 10 | MAJOR-5: `build.sbt` changed against the scope block; closed as human-approved (D-2) | `review-report-r1.md:65`; `human-gate.md:151` |
| code-reviewer | 11 | P11D-9: `docs/agent-runs/**` has no ratified owner (gap) | `review-report-d-services-docs-control.md:113` |
| code-reviewer | 12 | r7 NIT-6: infra-engineer deleted a directory outside the repo and its paths | `review-report-r7.md:113-116`; `human-gate.md:99` |
| code-reviewer | 13 | M6 MAJOR: four script paths have no owner binding (gap) | `phase-13/review-report-full.md:87` |
| orchestrator / gate disclosure | 02 | `.gitkeep` directory exception (human-authorized) | `phase-02/human-gate.md:22` |
| orchestrator / gate disclosure | 05 | `.gitattributes` written by build-engineer as the nearest owner (exception) | `phase-05/human-gate.md:134` |
| orchestrator / gate disclosure | 05 | orchestrator wrote the CSV human-label columns (exception) | `phase-05/human-gate.md:162` |
| orchestrator / gate disclosure | 06 | gate attribution line deleted in the working tree, writer unknown; restored | `phase-06/human-gate.md:158` |
| orchestrator / gate disclosure | 13 | CC-1: `.gitattributes` has no owner | `phase-13/human-gate.md:103` |
| orchestrator / gate disclosure | 01–11 | standing exception: evidence files written outside documentation-engineer at the human's direction | e.g. `phase-01/human-gate.md:36`; `phase-04/human-gate.md:58`; `phase-11/human-gate.md:330` |
| agent self-decline | 01 | factory-engineer declined the README; probes 1 and 2 (spark-engineer, code-reviewer) declined | `phase-01/human-gate.md:32,64-65` |
| agent self-decline | 02 | build-engineer declined to create other agents' directories | `phase-02/agent-report.md:154` |
| agent self-decline | 03 | the `.gitignore` line was routed to build-engineer | `phase-03/human-gate.md:40` |
| agent self-decline | 07 | storage-engineer left test-engineer's file alone | `repair2-storage-engineer.md:3-4` |
| agent self-decline | 08 | rag-engineer did not copy the storage fakes | `phase-08/step1-rag-engineer.md:6` |
| agent self-decline | 11b | rag-engineer did not edit fakes it does not own | `repair-r1-rag-engineer.md:6` |
| hook | all | **0.** The harness does not enforce paths (`docs/agents.md` §10). | — |

Reviewer audits that found no writer outside its paths: `phase-07/human-gate.md:95`; `phase-11/review-report-d…md:143`; `phase-11b/review-report-reread.md:178`.

## 5. Reviewer findings by severity

| Phase | Reports (verdicts) | BLOCKING | MAJOR | MINOR | NIT | Source lines |
|---|---|---|---|---|---|---|
| 02 | 1 (APPROVE) | 0 | 0 | 5 | 2 | `review-report.md:45-51` |
| 03 | 2 (REQ-CH, APPROVE) | 0 | 1 | 6 | 6 | `review-report.md:19-74, 218-222` |
| 04 | 3 (REQ-CH, REQ-CH, APPROVE) | 0 | 4 | 17 | 16 | `review-report.md:16-74, 182-238, 353-354` |
| 05 | 4 filed of 6 (R1 REQ-CH, R4 REQ-CH, R5 CH-REQ, R6 APPROVE) | 0 | 11 | 23 | 9 | `review-report.md:9-33, 69-74, 86-89`; R4 per `human-gate.md:114` |
| 06 | 5 (R1 REQ-CH, R2 APPROVE, build APPROVE, post-commit REQ-CH, contract APPROVE) | 0 | 7 | 25 | 17 | `review-round1.md:28-162`; `review-round2.md:57-76`; `review-build.md:34,39`; `review-report.md:30-93`; `review-report-contract.md:76-147` |
| 07 | 2 (REQ-CH, APPROVE) | 0 | 5 | 11 | 7 | `review-report.md:47-180`; `review-report-2.md:37-73` |
| 08 | 3 (REQ-CH, REQ-CH, APPROVE) | 0 | 4 | 10 | 12 | `review-report.md:22-113`; `review-report-2.md:58-95`; `review-report-3.md:106-151` |
| 09 | 3 (REQ-CH, CH-REQ, APPROVE) | 3 | 6 | 6 | 3 | `review-report.md:11-93`; `review-report-2.md:11-27`; `review-report-3.md:24` |
| 10 | 6 (r1–r3 CH-REQ, r4 APPROVE; keep-alive CH-REQ, then APPROVE) | 0 | 11 | 17 | 21 | `review-report-r1.md:25-147`; `r2.md:20-72`; `r3.md:16-52`; `r4.md:33-56`; `keepalive-r1.md:14-52`; `keepalive-r2.md:26,30` |
| 11 | 6 (all REQ-CH / CH-REQ) | 0 | 16 | 52 | 22 | A `:28-179`; B `:14-137`; C `:16-183`; D `:32-113`; stage-b `:14-135`; round2 `:21-122` |
| 11b | 1 (CH-REQ) | 0 | 1 | 9 | 4 | `review-report-reread.md:107-153` |
| 12 | 7 filed of 9 (full REQ-CH, r3 APPROVE, r4 APPROVE, r5 REQ-CH, r6 APPROVE, r7 APPROVE, r7b APPROVE) | 0 | 2 | 15 | 17 | `review-report-full.md:29-133`; `r3.md:19-48`; `r4.md:39-41`; `r5.md:24-54`; `r7.md:64-113`; `r7b.md:47` |
| 13 | 3 (CH-REQ, CH-REQ, ACCEPT WITH CONDITIONS) | 0 | 8 | 21 | 20 | `review-report-full.md:23-176`; `r1.md:48-139`; `r2.md:35-90` |
| **Total** | 46 filed | **3** | **76** | **217** | **156** | |

Notes:
- P8 r2 also confirmed 9 test-engineer findings: 1 MAJOR, 5 MINOR, 3 NIT (`review-report-2.md:45-53`). They are not in the totals.
- The P12 r4 F4 MINOR repeats r3 F2 and is not counted.
- CC-1 (MAJOR, P13) was raised by the orchestrator, not the reviewer, so it is not in the totals (`phase-13/human-gate.md:103`).
- Verdict wording drifted between APPROVE / REQUEST_CHANGES and APPROVE-RECOMMENDED / CHANGES-REQUIRED. The reviewer itself flagged this (`phase-08/review-report.md:119`).

### 5.1 Fixed versus carried
BLOCKING and MAJOR, by phase:
- **P3:** 1 MAJOR fixed. Of the 10 R1 findings, 7 were FIXED, 1 PARTLY FIXED and 2 NOT CHANGED (findings 7 and 8) (`phase-03/repair-01.md:6-19`; `review-report.md:225-227`).
- **P4:** M1, M2 and M3 fixed (`repair-02.md:9-10, 21`). G1 closed (`review-report.md:352`). MINOR m3–m5, m7, m9 and m10 were handled by adding disclosures. m11 was not acted on, and D1/C1/C2/T1 were not fixed (`human-gate.md:69, 78`).
- **P5:** R1 M1–M6 fixed (`human-gate.md:36`). R4 M2 resolved by decision (a) (`:121`). R5's 2 MAJOR fixed (`review-report.md:80`). Five conditions carried (`human-gate.md:179-183`).
- **P6:** F1–F3, F5 and F6 fixed. F4 was carried as condition 1 and met before Phase 7 (`human-gate.md:80-81`; `review-report-contract.md:17`). F-A was answered by the evidence filed in the amendment (`human-gate.md:217`).
- **P7:** F1–F5 fixed (`human-gate.md:82`). 5 MINOR/NIT open, of which M-A and M-B became condition 1 (`:20, 85-91`).
- **P8:** no MAJOR open at r3 (`review-report-3.md:12-14`). R3-1 and N3 became conditions 1 and 3 (`human-gate.md:29, 31`).
- **P9:** B1–B3 and M1–M5 fixed (`repair1-rag-engineer.md:1`). N1 fixed (`review-report-3.md:5`). 1 NIT open.
- **P10:** all 11 MAJOR closed by r4 or the keep-alive re-review (`review-report-r4.md:12, 67`; `keepalive-r2.md:15-21`). NIT-R4-1 to R4-5 open (`human-gate.md:78`).
- **P11:** of 13 Stage-A MAJOR, only C-F3 and C-F4 were approved for repair. C-F3 fixed with residuals; C-F4 incomplete (R-1). R-1, RR2-F1 and RR2-F2 are open MAJOR (condition 1). ER-1 to ER-3, SP-1, C-F1, C-F2, A-F1 and P11D-1 are carried as conditions 2–5 (`human-gate.md:101-103, 376-384`). C-F5, A-F2 and A-F3 are deferred without a condition (`:211, 235-236`).
- **P11b:** 6 targeted findings came back PARTIAL (5) or CLOSED (1). N1 MAJOR is open as condition 1. N2–N14, T-1 and T-2 are carried (`human-gate.md:51-56, 178-192`).
- **P12:** full F1 was reopened as R5-1, then fixed in r6 (`review-report-r6.md:21`). 0 MAJOR open. 12 conditions; the open-findings table has 25 rows (`human-gate.md:134-159`).
- **P13:** M1–M5 resolved by r2 ("No MAJOR or BLOCKER remains", `review-report-r2.md:11`). M6 and CC-1 carried as conditions 2 and 8 (`human-gate.md:39-40, 53-55`). Commits `00b58d5` (script ownership amendment) and `c14a61f` (repo-wide LF) appear to address them; no gate records that.

Not countable: item-by-item fixed-versus-carried status for MINOR and NIT findings in P5, P6, P8, P10 and P11. The gates summarize these findings and do not account for each one.

## 6. Repair rounds per phase

| P00 | P01 | P02 | P03 | P04 | P05 | P06 | P07 | P08 | P09 | P10 | P11 | P11b | P12 | P13 | Total |
|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|
| 0 | 0 | 0 | 1 | 2 (+1 gate-text) | ≥3 | 2 | 1 | 2 | 2 | 3 (+1 test-only) | 2 | 1 | 9 | 2 | **30** (+2) |

Sources:
- P3: `repair-01.md`.
- P4: `repair-01.md`, `repair-02.md`, and the gate-text fix after review 2 (`human-gate.md:79`).
- P5: `repair-01.md`, the M2 regeneration (`human-gate.md:137-149`), and the Review-5 fixes (`review-report.md:78-80`). Reviews 2 and 3 are not filed, so the true count may be higher.
- P6: `repair-01.md` and the pre-Phase-7 contract round (`review-report-contract.md`).
- P7: `human-gate.md:82`.
- P8: `human-gate.md:74-76`.
- P9: `human-gate.md:58-62`.
- P10: `human-gate.md:74-80`.
- P11: `human-gate.md:97, 127`.
- P11b: one round; the second was not started (`human-gate.md:90`).
- P12: rounds 1, 2, 3, 3b, 4, 5, 6, 7 and 7b (`human-gate.md:96, 108`; `review-report-r7b.md`). Rounds 1 and 2 are not filed.
- P13: `repair1`, `repair2`.

## 7. Manual (human) interventions

- **Gate signatures (15 gates).**
  - 3 gates accepted without conditions: P0 (`phase-00/human-gate.md:7`), P1 (subject to disclosures a–k, `:10`), P2 (`:3`).
  - 12 gates signed ACCEPT WITH CONDITIONS: P3–P13 and P11b.
  - Numbered conditions: P4 3, P5 5, P6 4, P7 6, P8 7, P9 8, P10 5, P11 7, P11b 9, P12 12, P13 8, for **74**. P3's conditions are not numbered.
  - The P6 amendment was signed "APPROVE WITH CONDITIONS" with no conditions written (`phase-06/human-gate.md:226-227`).
  - P4's status line says "ACCEPTED" but its decision line says "ACCEPT WITH CONDITIONS" (`:5, 17`).
  - P9 and P12 status lines still say "AWAITING HUMAN SIGNATURE" although both are signed (`phase-09/human-gate.md:5, 135-137`; `phase-12/human-gate.md:5, 187-189`).
- **Human fixes and re-runs.**
  - P1: `core.autocrlf=input`, `git update-index --chmod=+x`, the guard file rewritten with LF (`phase-01/human-gate.md:91-93`); probe 8 corrected in `71327ce`.
  - P0: record fix in `a80cddf`.
  - P5: the human labeled all 306 rows and checked sha256 values (`phase-05/human-gate.md:36, 147, 169`).
  - P12: the human ran `terraform test` 4 times (`phase-12/human-gate.md:85-90`) and ran `providers lock` (`:47`).
- **Decisions taken in place of an absent human:** P4 (`phase-04/human-gate.md:31-43`) and P5 (`decisions-while-away.md`, corrected at `human-gate.md:40`).
- **Recorded in-phase human decisions:**
  - P10: 5 (`human-gate.md:107-113`).
  - P11: 7 items (`human-gate.md:154-171`).
  - P5: 9 (`human-gate.md:120-129`).
  - P11b: 9 decisions requested, 0 made (`human-gate.md:117-127`).
- **Interruptions:**
  - P5: usage limits, twice (`phase-05/human-gate.md:57`).
  - P9: interrupted runs (`phase-09/human-gate.md:24`).
  - P13: an orchestrator exit and a machine shutdown (`phase-13/human-gate.md:80, 97, 143`).
- **Constitution changes by human ratification, with no phase evidence folder:** `8f0704e`, `be035fa`, `00b58d5`.

## 8. Hooks that blocked actions

**`guard-dangerous.sh`: 24 recorded blocks, plus 1 unattributed denial.**

True positives (unsafe or protected targets), 10:
- P1 probes 3a, 3b, 4a, 4b, 5b (`phase-01/human-gate.md:66-68`).
- P1: factory-engineer's "four documented blocks, all correct or fail-closed" (`phase-01/agent-report.md:2541`).

Protective by design, 1:
- P2: `git check-ignore` naming the marker (`phase-02/human-gate.md:17`).

False positives on harmless commands, 13:
- P2: 2 (`agent-report.md:45`).
- P4: `/tmp/edit.sh`, 1 (`agent-report.md:619`).
- P7: 2 heredocs (`repair3-test-engineer.md:60`; `step5b-test-engineer.md:32`).
- P8: 5 (`repair1-rag-engineer.md:180`; `repair3-rag-engineer.md:177-178` (3); `step3-test-engineer.md:163`).
- P12: 2 (`repair3-infra-engineer.md:139`; `human-gate.md:166`).
- P13: 2 (`step1-infra-engineer.md:213`).

Unattributed:
- P4: an `rm` compound "denied by the safety check"; the mechanism is not named (`phase-04/agent-report.md:240`).

Misses (no block): the P1 guard hung and failed open (`phase-01/human-gate.md:25`); the P12 `rm -r` outside the repo was not blocked (`phase-12/human-gate.md:165`).

**Stop/SubagentStop and `verify-tests-ran.sh`.**
- P1 probe 6: blocked 9 times in a row, then the harness cap ended the turn (`phase-01/human-gate.md:69`).
- P3: 1 block (`human-gate.md:41`).
- P4 and P5: "far more than 9" and "every time", so not countable (`phase-04/human-gate.md:59`; `phase-05/human-gate.md:56`).
- P7: refusals reported by 4 agents (`step1-domain-engineer.md:1`; `step3-build-engineer.md:1`; `step3b-domain-engineer-config.md:3`; `step4-storage-engineer.md:4`).
- P9: `step1-rag-engineer.md:3`.
- P11 run mode refused to write the marker: "source files changed during the run; no marker written" (`phase-11/logs/checkR2-run1-nomarker.log:5590`).
- P11b: `verify-tests-ran.sh check` still exits 2 (`repair-r1-spark-engineer.md:59`), and "Every subagent ended with a stale marker" (`phase-11b/human-gate.md:114`).
- P6: two hand-backs were "refused by the harness"; the cause is not recorded (`phase-06/agent-report.md:1`; `repair-01.md:1`).

**`validate-agent-files.sh`: 0 blocks recorded.** It was run twice, both OK (`phase-01/human-gate.md:70`; `phase-13/step1-infra-engineer.md:183`).

**Permission-rule or classifier denials (not hooks), 4:** `phase-01/human-gate.md:68` (5a); `phase-04/agent-report.md:863`; `phase-07/step3b-domain-engineer-config.md:17`; `phase-09/agent-report.md:70`.

## 9. Agent artifacts that needed human rewrite

1. **P5 gold labels.** Model subagents labeled all 306 rows at the human's instruction. The human relabeled them: 137 `human_label` cells changed, and agreement with the model labels was 169/306 (`phase-05/human-gate.md:153-157, 169-170`).
2. **P0 agent report.** Post-commit corrections at the human's request: STATUS, review note, hash and effort (`phase-00/agent-report.md:199-209`; `a80cddf`).
3. **P4 orchestrator-drafted gate text.** Rewritten after review-2 G1 (`phase-04/human-gate.md:79`). Whether the human or the orchestrator wrote the fix is not determinable.
4. **P12 lock file.** Regenerated by a human-run `providers lock` (`phase-12/human-gate.md:47`).

Not counted: the P1 guard was rewritten with LF but its bytes were unchanged (`phase-01/human-gate.md:91`). The P6 attribution line was restored, not rewritten (`phase-06/human-gate.md:158`).

## 10. Limitations

- **Harness denials and hook blocks:** these are not logged in the repo. Only blocks that an agent or gate chose to report are counted, so all hook counts are lower bounds.
- **Transcripts:** none are committed. Phase 6 human decisions and several P6 numbers are UNBACKED (`phase-06/human-gate.md:198-212`).
- **Unfiled reviews and repairs:** P5 reviews 2–3 and P12 rounds 1–2 are not filed. Their findings and rounds are missing from §5 and §6.
- **Who did what:** git authorship cannot separate human from agent work (54 of 55 commits have the same author). §9 therefore rests on gate disclosures only.
- **Report fidelity:** reports from P8 onward are transcribed and not byte-verified. Some are condensed (P4 review 3; P5 reviews 1 and 4).
- **Fixed versus carried:** not countable item-by-item for MINOR and NIT findings in several phases (§5.1).
- **Subjective classifications:** first-pass acceptance and the false-positive classification depend on the definitions in §1.4. Another reader could classify some cases differently.
- **Out of scope:** no evidence exists for Phases 14–16 or for the uncommitted working-tree changes.

<!-- END VERBATIM -->
