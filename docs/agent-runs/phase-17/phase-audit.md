# Phase gate audit: phases 01 to 13b and 16 (phase 00 in one row)

Written by documentation-engineer on 2026-11-28 under the human's Phase 17 read-only audit order, from the files in the working tree only. No git command was run, so a hash appears only where a file records it, and the audit cannot tell whether a file is committed. Nothing was run and no gate file was edited.

Status words for conditions:

- **CLOSED**: a later file shows the work done or the decision made. The citation gives the commit hash where a file records one.
- **OPEN**: no closure evidence was found. The owner comes from `docs/agents.md` section 2. "(standing)" marks a restriction or accepted limitation that stays in force until a live run or a human decision, rather than a defect waiting for a fix.
- **AMENDED**: a later signed gate replaced or changed the condition.
- **PARTIAL**: part of the condition is closed and part is open.
- **UNVERIFIED**: there is some evidence, but nothing in the files confirms closure.

Verdict rule: **OPEN** means an owner still has a fix or a deliverable to produce. **DONE WITH DOCUMENTED LIMITATIONS** means only standing restrictions, accepted limitations, or human pre-live actions remain.

## Summary

Counts are C / O / A / P / U (closed, open, amended, partial, unverified). "AWAITING" gives the hits for the literal text `AWAITING HUMAN SIGNATURE` in that phase directory.

| Phase | Status line (quoted) | Decision (quoted) | C/O/A/P/U | AWAITING hits | Verdict |
|---|---|---|---|---|---|
| 00 (outside requested scope) | `Status: ACCEPTED (ratified by Kalvin Pham)` (`phase-00/human-gate.md:45`) | `**ACCEPTED.**` (:7) | no conditions | 0 | DONE |
| 01 | none; decision line instead | `**Decision:** ACCEPTED` (:7) | no conditions (3 carried disclosures open) | 0 | DONE WITH DOCUMENTED LIMITATIONS |
| 02 | `Status: SIGNED by Kalvin Pham, 11/19/26. Phase 2 commit: f8ea690…` (:3) | no `Decision:` line; signed (:56) | no conditions (follow-ups only) | 0 | DONE WITH DOCUMENTED LIMITATIONS |
| 03 | `Status: ACCEPTED WITH CONDITIONS (signed 2026-11-19). …` (:5) | `Decision: ACCEPT WITH CONDITIONS (…)` (:15) | 5/1/1/0/0 | 0 | OPEN (Q5) |
| 04 | `Status: ACCEPTED, signed 2026-11-20. …` (:5) | `Decision: ACCEPT WITH CONDITIONS. …` (:17) | 2/1/0/0/0 | 0 | DONE WITH DOCUMENTED LIMITATIONS |
| 05 | `Status: SUPERSEDED BY "Final state (2026-11-21)" below. …` (:5) | `Decision: ACCEPT WITH CONDITIONS` (:17) | 0/5/0/0/0 (all standing or a human decision) | 0 | DONE WITH DOCUMENTED LIMITATIONS |
| 06 | `Status: SIGNED 2026-11-21: ACCEPT WITH CONDITIONS. …` (:5) | `Decision: ACCEPT WITH CONDITIONS` (:15, :149); amendment `Decision: APPROVE WITH CONDITIONS` (:226) | 1/2/0/0/1 | 0 | DONE WITH DOCUMENTED LIMITATIONS |
| 07 | `Status: ACCEPT WITH CONDITIONS` (:5) | `Decision: ACCEPT WITH CONDITIONS` (:18, :178) | 1/3/0/1/1 | 0 | OPEN |
| 08 | `Status: ACCEPT WITH CONDITIONS` (:5) | `Decision: ACCEPT WITH CONDITIONS` (:26, :147) | 1/6/0/0/0 | 0 | OPEN |
| 09 | `Status: AWAITING HUMAN SIGNATURE` (:5), stale | `Decision: ACCEPT WITH CONDITIONS` (:137) | 2/3/1/1/1 | 1 (own status line) | OPEN |
| 10 | `Status: ACCEPT WITH CONDITIONS` (:5) | `Decision: ACCEPT WITH CONDITIONS` (:181) | 0/5/0/0/0 | 0 | OPEN |
| 11 | `Status: ACCEPT WITH CONDITIONS. The spec gate is NOT MET; …` (:5) | `Decision: ACCEPT WITH CONDITIONS` (:376) | 1/3/2/0/1 | 1 (quoted) | OPEN |
| 11b | `Status: **ACCEPT WITH CONDITIONS** The spec gate is NOT MET (N1 MAJOR open; …)` (:5) | `Decision: ACCEPT WITH CONDITIONS` (:178) | 2/6/0/0/1 | 0 | OPEN |
| 12 | `Status: AWAITING HUMAN SIGNATURE` (:5), stale | `Decision: ACCEPT WITH CONDITIONS` (:189) | 2/8/0/1/1 | 1 (own status line) | OPEN |
| 13 | `Status: ACCEPT WITH CONDITIONS` (:5) | `Decision: ACCEPT WITH CONDITIONS` (:168) | 4/4/0/0/0 | 7 lines in 4 files (quoted or test fixture) | OPEN |
| 13b | none; first heading `# Phase 13b gate` (:1) | `Decision: ACCEPT WITH CONDITIONS` (:129) | 6/1/0/0/0 | 3 (quoted) | DONE WITH DOCUMENTED LIMITATIONS |
| 16 | none; header `Experiment approval for group 1 only, …` (:3) | `Decision: ACCEPT` (:11) | no conditions | 2 files (test fixture) | DONE WITH DOCUMENTED LIMITATIONS |

### Per-phase artifacts (the course spec requires prompt.md, agent-report.md, human-gate.md, commit.txt)

| Phase | prompt.md | agent-report.md | human-gate.md | commit.txt (content) |
|---|---|---|---|---|
| 00 | yes | yes | yes | yes, `f96718e…` |
| 01 | yes | yes | yes | yes, `9e8ce27…` |
| 02 | yes (saved late, `phase-02/human-gate.md:45`) | yes | yes | yes, `f8ea690…` |
| 03 | yes (saved after the run, :22) | yes | yes | yes, `7475698…` |
| 04 | yes | yes | yes | yes, `0db1d78…` |
| 05 | yes | yes | yes | yes, `0969b83…` |
| 06 | yes (filed 2026-11-22, :170) | yes | yes | yes, several hashes (`bc08968`, `9879a20`, `70a2612`, `be035fa`, `877b6d8`) |
| 07 | yes | no (step and repair reports instead) | yes | yes, `3b32c8e…` |
| 08 | yes | no (step and repair reports) | yes | yes, `ea4fa33…` |
| 09 | yes, plus `prompt-as-run.md` | yes | yes | yes, `f4716b4…` |
| 10 | yes | yes | yes | yes, `f64fe79…` |
| 11 | yes | no (`stage-a-report.md`) | yes | yes, `0f135b5…` |
| 11b | yes | no (repair reports) | yes | yes, `caca4c2…` |
| 12 | **no** | no (`step1-infra-engineer.md`) | yes | yes, `d3c2df5…` |
| 13 | yes | no (`step1-infra-engineer.md`) | yes | yes, `fa51cfa…` |
| 13b | **no** | no (`agent-reports/`, `final-orchestrator-report.md`) | yes | yes, `9a9dfdb…` |
| 16 | **no** | **no** | yes | **no** |

## AWAITING HUMAN SIGNATURE: every hit

| File:line | Kind |
|---|---|
| `phase-09/human-gate.md:5` | The file's own status line. It is stale: the Signature section is signed (:136-138). |
| `phase-12/human-gate.md:5` | The file's own status line. It is stale: the Signature section is signed (:188-190). |
| `phase-11/review-report-d-services-docs-control.md:80` | Quoted. The reviewer reports the stale Phase 9 line. |
| `phase-13/review-report-r1.md:67`, `:73` | Quoted, in review findings. |
| `phase-13/review-report-r2.md:20`, `:55` | Quoted. Line 55 notes that the stale Phase 12 line makes the approval check refuse a signed gate. |
| `phase-13/repair2-infra-engineer.md:23`, `:29`, `:85` | Quoted, in the description of the approval check. |
| `phase-13/logs/r2-experiment-tests.log:42-43` | Test fixture (`phase-u/human-gate.md`, refusal case). |
| `phase-13b/agent-reports/Explore-a2ae30aa8d5229d58.md:127` | Quoted (gap table). |
| `phase-13b/agent-reports/documentation-engineer-aa295963d36309b03.md:77` | Quoted. |
| `phase-13b/agent-reports/experiment-engineer-a9e92a85fab39601d.md:235` | Quoted. |
| `phase-16/logs/selftest-head/cases.log` (for example :9; FAIL cases :464, :496) and `phase-16/logs/selftest-new/cases.log` (for example :9; FAIL cases :596, :629) | Test fixture output (`docs/agent-runs/p1/human-gate.md`). |

---

## Phase 00 (outside requested scope)

- Status: `phase-00/human-gate.md:45`. Decision: `**ACCEPTED.**` (:7).
- No conditions. Risks a-c (:34-38) were handled by Phase 1:
  - (a) `docs/agents.md` was created;
  - (c) the `chmod` allowance was used (`phase-01/human-gate.md:27`);
  - (b) the seed wording was deferred (`phase-01/human-gate.md:54`).
- Verdict: DONE.

## Phase 01

- Status: no status line. Decision: `**Decision:** ACCEPTED` (`phase-01/human-gate.md:7`), "subject to disclosures (a)-(k)" (:10). Signed :98.
- There are no formal conditions. Carried items:
  - Disclosure (i): the two AWS MCP servers are unpinned (`@latest`) (:44). OPEN, factory-engineer. No later pinning evidence found.
  - Disclosure (j): probe 8 (MCP servers) was not verified (:46, :71). UNVERIFIED. No later re-run of probe 8 was found in the audited gates.
  - The change to the seed wording is deferred (:54). OPEN, factory-engineer. No closure found.
  - Unowned paths (:56): partly covered by later bindings in `docs/agents.md` section 3 (`.gitattributes`, `.dockerignore`, `.github/workflows/**`).
- Verdict: DONE WITH DOCUMENTED LIMITATIONS.

## Phase 02

- Status: `Status: SIGNED by Kalvin Pham, 11/19/26. Phase 2 commit: f8ea69029bbf66d209abc1c82c028d76a02a7bc7.` (`phase-02/human-gate.md:3`). There is no `Decision:` line; it is signed at :56.
- There are no formal conditions. Follow-ups (:41-45):
  - Align the Spark and Hadoop versions with EMR. OPEN, dependency-updater. Patch skew is still UNVERIFIED (`phase-13b/human-gate.md:95`).
  - `MergeStrategy.first` can hide duplicate classes. OPEN, build-engineer.
  - Reviewer minors 9a-9d. 9a is partly addressed: the duplicate test run was removed from `check` (`phase-06/human-gate.md:111`). 9c (digest pin) is still open as 13b review-3 F4 (`phase-13b/human-gate.md:72`).
  - Owner for the sbt, plugin and scalafmt versions. OPEN, factory-engineer: the `docs/agents.md` section 3 dependency-updater reading covers only `project/Dependencies.scala`.
- Verdict: DONE WITH DOCUMENTED LIMITATIONS.

## Phase 03

Status: `phase-03/human-gate.md:5`. Decision: `Decision: ACCEPT WITH CONDITIONS (conditions: the Carry into Phase 4 items, and the unresolved dataset questions, are settled before the phases that need them)` (:15).

| # | Condition (source line) | Status and evidence |
|---|---|---|
| 1 | Step 0: DBLP subset, DOI-linked samples, first real fetch (:57) | CLOSED: `phase-04/human-gate.md:11` and :45 (the fetch succeeded); commit `0db1d78` (`phase-04/commit.txt:1`) |
| 2 | ORCID switched to the Public Data File (:58) | CLOSED: `phase-04/human-gate.md:46`. The committed ORCID sample is SYNTHETIC, a disclosed limitation |
| 3 | Policy values (graph window, thresholds, bridge) proposed and approved before Phases 5 and 6 (:59, :53) | AMENDED: set as PROVISIONAL in `phase-05/human-gate.md:63-89`, :122 and `phase-06/human-gate.md:58-69`. Both gates keep them PROVISIONAL (`phase-05/human-gate.md:179`, `phase-06/human-gate.md:21`) |
| Q2 | Approve the four sources and the license positions (:49) | CLOSED: acceptance of this gate counts as approval (:27); `datasets/dataset-manifest.yaml:10-11` |
| Q3 | Should ORCID API output ever be committed? (:50) | CLOSED: the manifest uses the Public Data File, not the API (`phase-04/human-gate.md:46`) |
| Q4 | Unify work IDs across sources (:51) | CLOSED: moved into entity resolution (`phase-05/human-gate.md:13`; work-resolution results :174) |
| Q5 | Should Provenance support multiple input datasets? (:52) | OPEN, domain-engineer. No decision found. Related: the 13b gate accepted the `dataset_id` gap (`phase-13b/human-gate.md:13`) |

Verdict: OPEN (Q5).

## Phase 04

Status: `Status: ACCEPTED, signed 2026-11-20. …` (`phase-04/human-gate.md:5`). Decision: `Decision: ACCEPT WITH CONDITIONS. …` (:17). The status says ACCEPTED, but the decision is ACCEPT WITH CONDITIONS.

| # | Condition | Status and evidence |
|---|---|---|
| 1 | A second scoped real sample before the Phase 5 gold set is labeled | CLOSED: `phase-05/human-gate.md:9` and :125 (AAAI and WCNC 2021, TOIS and TMC 2021 approved); `phase-05/second-sample.md`; commit `0969b83` (`phase-05/commit.txt:1`) |
| 2 | The Hadoop config values stay PROVISIONAL and are re-approved before any run beyond the local samples | OPEN (standing), hadoop-engineer and the human. No run beyond local exists (`phase-17/phase15-16-status.md:11`) |
| 3 | dataset-engineer updates the manifest `human_approval` with 2026-11-20 | CLOSED: `datasets/dataset-manifest.yaml:10` (`ACCEPTED-AT-PHASE-4-GATE`) and :11 ("(b) Phase 4 gate acceptance dated 2026-11-20"). No commit hash is recorded |

Verdict: DONE WITH DOCUMENTED LIMITATIONS.

## Phase 05

Status: `phase-05/human-gate.md:5`. Decision: `Decision: ACCEPT WITH CONDITIONS` (:17). Conditions are at :178-183. The signature is at :203.

| # | Condition | Status and evidence |
|---|---|---|
| 1 | Weights and thresholds stay PROVISIONAL until the human approves a value | OPEN (standing), entity-resolution-engineer and the human. The Phase 16 run still reads `er-values.PROVISIONAL.json` (`phase-16/er-gold-runs/phase16-er-gold-20261128T145203Z-3403d111bdeb/run.log:1`) |
| 2 | The LLM adjudication path is NOT EVALUATED and is not to be enabled | OPEN (standing), entity-resolution-engineer. Phase 11 deferred ER-7 (adjudication prompt injection) (`phase-11/human-gate.md:193`) |
| 3 | The evaluation base is small and lopsided | OPEN (standing, documented). The caveats are carried into the Phase 16 approval (`phase-16/human-gate.md:4`) |
| 4 | Relax the conflict policy? (open human decision) | OPEN, human. No decision found |
| 5 | Work recall on exact-ID positives is not measurable | OPEN (standing, documented) |

There is a small inconsistency in the file: :189 says the signature line reads 11/20/26, but :203 reads 11/21/26.

Verdict: DONE WITH DOCUMENTED LIMITATIONS.

## Phase 06

Status: `phase-06/human-gate.md:5`. Decision: `Decision: ACCEPT WITH CONDITIONS` (:15, :149).

| # | Condition | Status and evidence |
|---|---|---|
| 1 | storage-engineer's four load-manifest conditions (F4) are met before Phase 7 | UNVERIFIED. The contract review returned APPROVE (`phase-06/review-report-contract.md`); commit `877b6d8` (`phase-06/commit.txt:11`). The Phase 7 gate records it as "not re-checked condition by condition … UNVERIFIED" (`phase-07/human-gate.md:55`) and accepts the UNVERIFIED items (:167) |
| 2 | spark-engineer fixes N1 to N5 with the F4 adaptation | CLOSED: `phase-06/review-report-contract.md:57-60`; `phase-07/human-gate.md:56`; commit `877b6d8` (`phase-06/commit.txt:11`) |
| 3 | The EMR run stays deferred until size, cost, an AWS account and a script exist | OPEN (standing), human and infra-engineer. No EMR run (`phase-17/phase15-16-status.md:11`; `phase-17/needs-human.md:34-44`) |
| 4 | All parameter values stay PROVISIONAL | OPEN (standing) |

Amendment of 2026-11-22 (:154-229):

- It is signed `Decision: APPROVE WITH CONDITIONS`, and "Conditions: none are written in the signed draft" (:226-227).
- Claims 2, 5, 7 and 12 stay UNBACKED (:183-202, :219). Claims 8 and 11 stay UNVERIFIED (:205-218).

Draft `phase-06/gate-amendment-DRAFT.md`:

- It is the orchestrator's claim-by-claim evidence list. Its header says "DRAFT, not signed, not applied" (:1), yet its closing block carries the human's name, date and `Decision: APPROVE WITH CONDITIONS` (:131-133).
- It is superseded by the "Amendment 2026-11-22" section of `human-gate.md` (:154-229), which copies that signature (:222-229).
- Its C5 statement "There is no `docs/agent-runs/phase-06/prompt.md`" (:62) is now out of date: `prompt.md` exists (`human-gate.md:170`).

Verdict: DONE WITH DOCUMENTED LIMITATIONS. Condition 1 stays UNVERIFIED and was accepted as such.

## Phase 07

Status: `phase-07/human-gate.md:5`. Decision: `Decision: ACCEPT WITH CONDITIONS` (:18, :178). Accepted commit `3b32c8e…` (:28; `commit.txt:1`).

| # | Condition | Status and evidence |
|---|---|---|
| 1 | storage-engineer fixes M-A and M-B before any live load | OPEN, storage-engineer. No fix record found in any later gate or report |
| 2 | No live AWS load until Terraform is applied, the IAM read-only policy approved, real `storage.*` values set, limits checked against AWS docs, and the F-B rerun done | PARTIAL. The F-B clean rerun is filed (`phase-07/f-b-rerun/README.md:1-21`), commit `3a68f72` ("phase-07: file the F-B clean rerun record", `phase-08/human-gate.md:12`). The rest stays OPEN (human, infra-engineer, storage-engineer): no apply and no plan (`phase-17/needs-human.md:34-44`) |
| 3 | Pre-phase F2 (scheme-less paths) is fixed before EMR | UNVERIFIED. "UNVERIFIED whether fixed" (`phase-13b/agent-reports/Explore-a2ae30aa8d5229d58.md:94`; owner named there: storage-engineer) |
| 4 | The deferred limitations stay recorded | OPEN (standing) |
| 5 | `prompt.md` is filed | CLOSED: `phase-07/prompt.md` exists. No commit hash is recorded |
| 6 | factory-engineer amends `docs/agents.md` section 3 for the `docs/agent-runs/**` and `Versions.awsSdk` rulings | PARTIAL. `docs/agent-runs/**` is now bound in section 3 (`docs/agents.md:52`), ratified 2026-11-27 (`phase-13b/human-gate.md:4`; constitution commit `00b58d5`, :114). The binding gives `docs/agent-runs/**` to documentation-engineer, not to the orchestrator as the Phase 7 decision said (`phase-07/human-gate.md:76`). `Versions.awsSdk`: OPEN, factory-engineer. `docs/agents.md` has no `awsSdk` text |

Draft `phase-07/gate-DRAFT.md`:

- It is the orchestrator's pre-signature draft. It says "This is not the gate" (:3).
- It is superseded by the signed `human-gate.md`, which names it as its source (:48).

Verdict: OPEN (M-A and M-B; F2 UNVERIFIED; the `Versions.awsSdk` binding).

## Phase 08

Status: `phase-08/human-gate.md:5`. Decision: `Decision: ACCEPT WITH CONDITIONS` (:26, :147). Accepted commit `ea4fa33…` (:37).

| # | Condition | Status and evidence |
|---|---|---|
| 1 | Seal `PlannedVector` and `DocRecord` (R3-1) and re-enable `AdversarialRagDocSealSpec.scala:214` before any live `rag:v1:` write | OPEN, rag-engineer and test-engineer. Still deferred as C-F18 (seal) in `phase-11/human-gate.md:230` |
| 2 | No live S3 Vectors, Neptune or Bedrock call until the manual actions and the Phase 7 conditions are done | OPEN (standing) |
| 3 | N3 (rag code version) is resolved before a live load that records rag provenance | OPEN, build-engineer and domain-engineer (:100). No closure found |
| 4 | No semantic-quality claim until a real-embedding smoke test is filed | OPEN. No such test is filed (`phase-13b/agent-reports/Explore-a2ae30aa8d5229d58.md:108`) |
| 5 | A-1 and A-2 hold; revocation and crossref stay fail-closed | OPEN (standing) |
| 6 | The deferred limitations stay recorded | OPEN (standing) |
| 7 | `deviations.md` D-4 lists `step1-rag-engineer.md` and `review-report.md` as transcribed | CLOSED: `phase-08/deviations.md:78-79` and :84-88. No commit hash is recorded |

Verdict: OPEN (R3-1 seal; N3; real-embedding smoke test).

## Phase 09

Status: `Status: AWAITING HUMAN SIGNATURE` (`phase-09/human-gate.md:5`). This is stale: the gate is signed with `Decision: ACCEPT WITH CONDITIONS` and "Conditions: as listed under Recommended decision" (:136-138). The conditions are at :106-118.

| # | Condition | Status and evidence |
|---|---|---|
| 1 | No live runtime use until the adapter-owner decision is ratified and a real-model smoke test is filed | PARTIAL. The ratification is done: `docs/agents.md:66` (section 3.1, "ratified by the human on 2026-11-27"), confirmed by `phase-13b/human-gate.md:4`. The smoke test is OPEN, service-engineer and rag-engineer: "the real-model smoke test it requires is still missing" (`phase-13b/agent-reports/factory-engineer-a1d52a49a2e09f7bf.md:165`). Bedrock adapter owner: still unassigned (same file :165) |
| 2 | storage-engineer delivers the `ResearcherDirectory` and `AuditSink` adapters, and infra-engineer the audit-store Terraform, before real questions | UNVERIFIED. 13b scope lists the rag bridges and Terraform updates (`phase-13b/human-gate.md:20`); audit TTL and PITR are accepted (:8; `README.md:410` cites `infra/terraform/locals.tf:38-47`). Live behaviour is unproven (`phase-13b/open-items.md:54`, R1). The audit-before-bundle residual F2 is accepted only for dev (`phase-13b/human-gate.md:7`) |
| 3 | Phase 10 keeps the runtime behaviour (abstentions, no claims on refusals, latency -1, verified text only) | CLOSED: `phase-10/human-gate.md:43-52`; commit `f64fe79` (`phase-10/commit.txt:1`) |
| 4 | CONFLICTING stays mapped to "unsupported"; global rankings and topic filters keep abstaining | OPEN (standing), domain-engineer and storage-engineer |
| 5 | The benchmark grows from 18 to 30 questions before Phase 16 results | AMENDED: `phase-13b/human-gate.md:11` (it stays at 18 and this is documented, `README.md:397`) |
| 6 | storage-engineer verifies the Neptune response format against a live endpoint before deployment | OPEN, storage-engineer (`README.md:396`) |
| 7 | The scalafmt CLI goes on PATH, or factory-engineer repairs the format hook, before Phase 10 | OPEN, factory-engineer and the human. Unmet at Phase 10 (`phase-10/human-gate.md:142`). 13b agents still report "the scalafmt CLI is not on PATH" (for example `phase-13b/agent-reports/build-engineer-ace5ece788fcd0294.md:44`) |
| 8 | `prompt-as-run.md` is the authoritative Phase 9 prompt | CLOSED: accepted at signature; the file exists |

Verdict: OPEN (real-model smoke test; condition 7; Neptune format).

## Phase 10

Status: `phase-10/human-gate.md:5`. Decision: `Decision: ACCEPT WITH CONDITIONS` (:181), "conditions 1 to 5 as listed under Recommended decision" (:182; list at :159-163).

| # | Condition | Status and evidence |
|---|---|---|
| 1 | No live deployment serves real answers until production adapters exist and `/readyz` returns 200 | OPEN. 13b added the production wiring (`phase-13b/human-gate.md:20`), but no live `/readyz` 200 is filed. Blocker A8 is open (`phase-17/needs-human.md:34-44`) |
| 2 | Exactly one `query-api` replica until durable stores exist | OPEN (standing). Restated as Phase 12 condition 9 (`phase-12/human-gate.md:57-62`). Durable stores are not implemented (`README.md:395`) |
| 3 | A buffering ALB with connection limits | OPEN, infra-engineer: "The ALB has no connection-limit setting" (`phase-12/human-gate.md:159`) |
| 4 | The jdk.httpserver UNVERIFIED items are checked at the first image build | OPEN, build-engineer: still UNVERIFIED (`phase-13b/human-gate.md:97`; `README.md:401`) |
| 5 | domain-engineer resolves the Config gap before deployment | OPEN, domain-engineer. The `services.*` core keys are still a follow-up (`phase-13b/human-gate.md:77`); A-F3 is deferred (`phase-11/human-gate.md:236`) |

Verdict: OPEN (conditions 3, 4, 5; condition 1 needs a live run).

## Phase 11

Status: `phase-11/human-gate.md:5`. Decision: `Decision: ACCEPT WITH CONDITIONS` (:376). Conditions are at :377-384.

| # | Condition | Status and evidence |
|---|---|---|
| 1 | Semantic claims are not shown live until R-1, RR2-F1 and RR2-F2 are fixed and re-reviewed | OPEN, rag-engineer. 11b left them out of scope and untouched (`phase-11b/human-gate.md:12`; `phase-11b/repair-r1-rag-engineer.md:99`). Still cited as a gate in the Phase 16 run record (`phase-16/er-gold-runs/phase16-er-gold-20261128T145203Z-3403d111bdeb/run-record.json:36`) |
| 2 | No live ER or graph build for reported results until ER-1 to ER-3 and SP-1 are repaired | AMENDED: replaced by Phase 11b condition 2 (`phase-11b/human-gate.md:181`) |
| 3 | C-F1 and C-F2 are fixed before a second graph run is loaded into the same Neptune cluster | AMENDED: replaced by Phase 11b condition 4 (`phase-11b/human-gate.md:183-187`) |
| 4 | A-F1 provenance is fixed before any result cites ORCID data | OPEN, hadoop-engineer and dataset-engineer. Out of scope in 11b (:12). No fix found |
| 5 | The Phase 10 and Phase 11 logs are force-added at commit (P11D-1) | UNVERIFIED. The logs exist on disk, but tracking cannot be checked without git |
| 6 | Residual risks L-1 to L-6 are carried; results stay fake-backed | OPEN (standing). Listed in `README.md:400` |
| 7 | DV-8 is accepted | CLOSED: `phase-11/human-gate.md:338` |

Verdict: OPEN (R-1, RR2-F1 and RR2-F2 MAJOR; A-F1).

## Phase 11b

Status: `phase-11b/human-gate.md:5`. Decision: `Decision: ACCEPT WITH CONDITIONS` (:178). Conditions are at :179-192.

| # | Condition | Status and evidence |
|---|---|---|
| 1 | N1: `/v1/graph/**` not exposed live until `GraphService` applies the run-stamp checks, has a feature test, and is re-reviewed | CLOSED for the code: "N1 in services: foreign rows are refused and not expanded …" (`phase-13b/reviews/review-4-a4b2ebf95696cb18d.md:89`), in the 13b work commits accepted at `phase-13b/human-gate.md:4`. The graph routes also default to OFF (`phase-13b/decisions-13b.md:84`, decision 76). Residual review-4 F5 (no per-property run stamp) is carried (`phase-13b/human-gate.md:70`) |
| 2 | No live ER or graph build for reported results until N2 is fixed with a test and decision 3 (N6) is made | OPEN, entity-resolution-engineer, spark-engineer and the human. No fix or decision found |
| 3 | ER reporting cites both evaluation files and uses CLUSTER LEVEL; decision 2 (N4) is pending | OPEN (standing). Decision 2 was not found as made |
| 4 | Before a second graph load: reload under stamps; N8 and N9 fixed or accepted | OPEN, storage-engineer and the human (`README.md:399`) |
| 5 | Spark coverage: decision 5 (spark-sql on the tests classpath) before live graph metrics | OPEN, build-engineer and the human (`README.md:398`) |
| 6 | The harness marker problem is routed to factory-engineer for ratification | CLOSED: constitution commit `00b58d5` ("constitution: script ownership, gate-file writers, test-run marker", `phase-13b/human-gate.md:114`), ratified at :4 |
| 7 | The Phase 11b logs are force-added at commit | UNVERIFIED (no git) |
| 8 | Phase 11 conditions 1, 4, 5, 6 and 7 stay in force | OPEN (standing). See Phase 11 |
| 9 | N2 to N14, T-1 and T-2 carried; decision 8 ("217 labeled pairs") answered before the next ER evaluation | OPEN. No answer to decision 8 appears in `phase-16/` or `phase-17/`, although the Phase 16 ER evaluation ran (`phase-17/phase15-16-status.md:17`) |

Verdict: OPEN (N2 and the N6 decision; N8 and N9; the spark-sql decision; N2-N14, T-1, T-2; decision 8).

## Phase 12

Status: `Status: AWAITING HUMAN SIGNATURE` (`phase-12/human-gate.md:5`). This is stale: the gate is signed with `Decision: ACCEPT WITH CONDITIONS`, "Conditions: as listed under Recommended decision" (:188-190; list at :44-65). Accepted commit `d3c2df5…` (:185).

| # | Condition | Status and evidence |
|---|---|---|
| 1 | Tests pass on the final files | CLOSED: MET, 33 passed, 0 failed, 0 skipped (:45-46; `human-test-run-r7.log`, run 2) |
| 2 | No plan or apply before the pre-plan list in `repair3-infra-engineer.md` | OPEN (standing), human and infra-engineer. No plan is filed |
| 3 | The lock file covers every platform (F8) | CLOSED: MET (:51; `human-test-run-r6.log`) |
| 4 | The human reads the real plan's policy contents before any apply | OPEN, human |
| 5 | The human approves `plan_principal_arns` | OPEN, human |
| 6 | A 25 USD alert-only budget and same-day teardown | OPEN (standing, accepted) |
| 7 | Teardown keeps almost no backups | OPEN (standing, accepted) |
| 8 | The LLM secret uses `aws/secretsmanager`, given as a full ARN | UNVERIFIED. 13b changed the secrets design to three secrets (`README.md:408`) and carries the review-3 F11 ARN regex item (`phase-13b/human-gate.md:72`) |
| 9 | Single replica only | OPEN (standing, accepted) |
| 10 | Readiness stays red until the adapters and the API token exist | OPEN, infra-engineer and the human. No filed evidence that the token is wired |
| 11 | build-engineer confirms `/bin/bash` and `/dev/tcp` in the image and reconciles `deploy.sh build-push` | PARTIAL. `.dockerignore` (F10) exists and is bound (`docs/agents.md:52`; built under Phase 12 F10). The image checks are OPEN, build-engineer: "the first real `docker build`" is UNVERIFIED (`phase-13b/human-gate.md:97`; `README.md:401`). No build-push reconciliation evidence was found |
| 12 | The open findings stay recorded | OPEN (standing) |

Verdict: OPEN (condition 11 image checks; condition 10; condition 8 UNVERIFIED; human plan steps 2, 4, 5).

## Phase 13

Status: `phase-13/human-gate.md:5`. Decision: `Decision: ACCEPT WITH CONDITIONS` (:168), "(1-8)" (:169).

| # | Condition | Status and evidence |
|---|---|---|
| 1 | Experiment approval format, tightened (F4: `Decision: ACCEPT`, a `Name:` line, the Signature section only) before the first approved experiment | CLOSED. Self-test output shows the Signature-section, `Name:` and exact `Decision: ACCEPT` checks (`phase-16/logs/selftest-new/cases.log:8-11`) and refuses `ACCEPT WITH CONDITIONS` (:167). The first approval uses the format (`phase-16/human-gate.md:6-11`). 13b still listed F4 as open when it was drafted (`phase-13b/human-gate.md:122`). The fixing commit is not named; the 13b gate accepts a "Phase 16 script commit f06d131" (:4) |
| 2 | M6 matrix amendment for the four script paths | CLOSED: `00b58d5` (`phase-13b/human-gate.md:12`, :114) |
| 3 | Live paths stay UNVERIFIED until Phases 14 and 15 | OPEN (standing). No live run (`phase-17/phase15-16-status.md`) |
| 4 | The smoke test gains the query, evidence, idempotency and error-path steps once the service can serve | OPEN, infra-engineer. No closure found |
| 5 | Accepted limitations (`target/` outputs, F6 binary screens, git authorship) | OPEN (standing, accepted) |
| 6 | Keep `.github/workflows/check.yml` | CLOSED: the file exists. The Linux runner is still UNVERIFIED (`phase-17/fresh-clone-rehearsal.md:26`) |
| 7 | Open findings accepted or routed | OPEN (standing) |
| 8 | CC-1: `.gitattributes` owner and LF rule; a default Windows clone passes | CLOSED: `c14a61f` (`phase-13b/human-gate.md:12`). Windows proof: a default clone at `ba29d1f` passed `scripts/check.sh`, rc=0 (`phase-17/fresh-clone-rehearsal.md:7-9`). The README text still needs the fixes listed in `fresh-clone-rehearsal.md:30-34` |

The checklist line "Clean-clone run … passes on a default checkout" (:151) is still unticked in the gate file, although condition 8 is now closed by later evidence.

Verdict: OPEN (condition 4).

## Phase 13b

There is no status line; the first heading is `# Phase 13b gate` (`phase-13b/human-gate.md:1`). Decision: `Decision: ACCEPT WITH CONDITIONS` (:129). The Signature section has no `Conditions:` line; conditions 1-7 are ticked at :7-13.

| # | Condition | Status and evidence |
|---|---|---|
| 1 | Carried items documented in README limitations; F2 accepted for dev only | CLOSED: `README.md:407` (F2) and the "Accepted at the Phase 13b gate" section (:403-411). The underlying items stay open with their owners (`phase-13b/open-items.md` section A). No commit hash is recorded, and the git snapshot at session start showed `README.md` modified |
| 2 | Shared execution role, HTTPS egress and the 30-day TTL accepted for dev and documented | CLOSED: `README.md:408-410` |
| 3 | Before the live run: `describe-release-label`, `stepfunctions test-state`, the first docker build, and the Voyage host check; results filed | OPEN, human. No results are filed. `phase-17/needs-human.md:46` warns that `test-state` is not read-only |
| 4 | The PipelineSpec hang accepted and documented | CLOSED: `README.md:411` |
| 5 | The benchmark stays at 18 and this is documented | CLOSED: `README.md:397` |
| 6 | M6 closed by `00b58d5`; CC-1 closed by `c14a61f`; fresh-clone proof | CLOSED: `phase-17/fresh-clone-rehearsal.md:7-9` (PASS at `ba29d1f`, `logs/fresh-clone-check.log` lines 6511-6513) |
| 7 | Gold hash `dab52323…` confirmed; Group 1 manifest reviewed before approval; `dataset_id` gap accepted | CLOSED: the Group 1 manifest was approved by `phase-16/human-gate.md:6` (`approved_commit 1299c02`, `phase-17/phase15-16-status.md:17`). The `dataset_id` gap stays accepted |

Other notes:

- The drafted body below the signed head is now partly stale. It says the constitution edit is "not committed" (:22), while the head cites constitution commits `00b58d5` and `c14a61f` (:4). It calls the clean-clone proof UNVERIFIED (:115), which the rehearsal has since closed.
- The 13b head ratifies the two collector rows (:4). Orchestrator correction: in the uncommitted working tree, factory-engineer has removed their PROPOSED markers and cites this gate line (`docs/agents.md` section 7). `docs/agents.md:166` is the new PROPOSED AMENDMENT paragraph for the two release-manifest rows (:161-162), which awaits the human. Once that change is committed, this drift is closed.
- `phase-17/needs-human.md:52` (item 7) says `phase-13b/commit.txt` is missing. The file exists and holds `9a9dfdb51cf4286d97dfb9ad276572dc872f1faf`, so that item is out of date.

Verdict: DONE WITH DOCUMENTED LIMITATIONS (condition 3 is a pending human pre-live action).

## Phase 16

- There is no status line; the header reads "Experiment approval for group 1 only, written by the human on 2026-11-28." (`phase-16/human-gate.md:3`). Decision: `Decision: ACCEPT` (:11). Approval line: `APPROVED-EXPERIMENT experiments/phase16-er-gold/manifest.txt sha256=89153d37… env=local` (:6).
- No conditions. Caveats are recorded (:4): exploratory results, 127 unsure rows excluded, a small TEST half.
- Follow-on:
  - Two runs are filed (`phase-16/er-gold-runs/`), and their derived tables are byte-identical (`phase-17/phase15-16-status.md:17`).
  - The researcher difference from Phase 5 is diagnosed as the Phase 11b ER-2 shift, which the human already accepted (`phase-17/progress.md:7-8`).
  - The 5th demoted pair is not yet named (`phase-17/progress.md:9`; `phase-17/needs-human.md:11`).
- Missing artifacts: `prompt.md`, `agent-report.md` and `commit.txt`. `phase-17/needs-human.md:29` recommends filing the Phase 16 prompt.
- Verdict: DONE WITH DOCUMENTED LIMITATIONS.

## Orchestrator git check (added after the audit, 2026-11-28)

documentation-engineer has no git, so the orchestrator checked every recorded hash with `git cat-file -e <hash>^{commit}` at HEAD `98aa697`. Each hash in `docs/agent-runs/phase-{00..13,11b,13b}/commit.txt` names a commit that exists, including the five hashes listed in `phase-06/commit.txt` (`70a2612`, `877b6d8`, `9879a20`, `bc08968`, `be035fa`). `phase-13b/commit.txt` (`9a9dfdb…`) was committed in `98aa697`. Phase 16 has no `commit.txt`. This check does not verify the force-added logs (Phase 11 condition 5, Phase 11b condition 7).
