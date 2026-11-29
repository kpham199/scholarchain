<!-- Path note: this file is at reports/final-report.md because the human's order (unattended chain, task 3) and the course spec (course-spec.md:2085) name that path. docs/agents.md section 3 binds the final report to docs/final-report/** and binds nothing at reports/final-report.md, so the matrix binding differs from this path. See docs/agent-runs/phase-17/needs-human.md item 13 and docs/deliverables.md section 4. docs/agents.md and the gate files were not edited. -->

# ScholarChain final report

**Status: DRAFT, written from evidence on 2026-11-29, not reviewed.** Written by documentation-engineer at the human's order. No command was run while writing it (no shell tool). Every number below cites the file it comes from. This is the state as of the time of writing (2026-11-29, before the final check); the cited files were checked in the working tree. Two cited logs are git-ignored and are marked where used. Anything not in a file is marked `UNVERIFIED` or `TODO (human, live AWS)`. A result that was not run is never described as passed.

Paths are relative to the repository root. `phase-NN` means `docs/agent-runs/phase-NN`.

## Contents

1. Problem and motivation
2. Architecture
3. Implementation summary (D04-D13)
4. Agentic workflow
5. Provider decision
6. Deployment plan evidence
7. Experiments actually run
8. Experiments not run
9. Costs
10. Failures and negative results
11. Lessons
12. Limitations
13. Live AWS results (TODO sections)
14. Claim to source table

---

## 1. Problem and motivation

ScholarChain is a Scala 3 project. Hadoop MapReduce and Apache Spark build a scholarly knowledge graph; the graph is stored on AWS (S3, Neptune, DynamoDB, S3 Vectors); and a Graph-RAG runtime answers collaboration questions and cites the evidence behind every claim (`README.md:3`; `CLAUDE.md`, "Provenance").

The motivation, as the project states it, is provenance and ownership discipline under agentic development:

- Every data transformation records the input dataset ID and version, the code commit, the parameters and the output location (`CLAUDE.md`, "Provenance").
- A runtime claim without evidence is reported as unsupported, never presented as fact (`CLAUDE.md`, "Provenance"; `README.md:28`).
- The software was built by 18 Claude Code subagents under a written authority matrix (`README.md:66`; `docs/agents.md`). A second goal of the project is therefore to show whether that control plane worked (section 4).

What the system does, by stage (`README.md:22-29`): ingest and normalize bibliographic records (Hadoop), resolve entities (entity-resolution module, evaluated against a labelled gold set), build a temporal coauthorship graph and analytics (Spark), store (S3, Neptune, DynamoDB, S3 Vectors), answer (`rag`: query plans, graph and vector fusion, evidence bundles, claim verification), and serve (`services`: the only HTTP layer, routes listed at `README.md:29`).

**Honest scope.** Nothing has been deployed. `terraform apply` has not been run, and no live service, pipeline run or cloud experiment exists (`README.md:5`). Every test result on file comes from fakes, fixtures and local runs (`README.md:5`). The sections below say exactly what exists and what does not.

## 2. Architecture

The diagrams are in `docs/architecture.md` and are not copied here: module dependencies (section 1 of that file), build-time data flow (section 2) and runtime request flow (section 3). That file is itself DRAFT and says every cloud path is not yet run (`docs/architecture.md:3`). `docs/diagrams/` holds only `.gitkeep` (`docs/deliverables.md:55`).

### Module boundary rules

The sbt build has seven modules plus `tests`. An arrow means "may depend on"; any edge not listed is forbidden (`CLAUDE.md`, "Module dependency boundaries"; `README.md:35-44`).

| Module | May depend on |
|---|---|
| core | nothing internal (records, stable IDs, serialization and config contracts) |
| hadoop | core |
| entity-resolution | core |
| spark | core, entity-resolution |
| storage | core |
| rag | core, storage |
| services | core, rag, storage |
| tests | any module |

Rules that shape the design (`CLAUDE.md`; `docs/architecture.md:26-31`):

- `core` never depends on Hadoop, Spark, AWS SDKs or HTTP libraries.
- `hadoop` and `spark` never depend on `storage`, `rag` or `services`. Their outputs reach the stores only as files that follow `core` contracts, loaded by `storage` loaders.
- `storage` may make outbound HTTP only to the configured embedding-provider host, through the JDK HTTP client, with spend caps and key redaction. The code allowlists `api.voyageai.com` (`modules/core/src/main/scala/Config.scala:651-652`).
- Generation calls are made only in `services` (`AnthropicLlm`; the host is allowlisted to `api.anthropic.com`, `Config.scala:654-656`).
- `services` is the only inbound HTTP layer. `rag` has no HTTP transport. Nothing depends on `services`.

### Build time

Datasets with pinned SHA-256 samples go through Hadoop (five MapReduce jobs), entity resolution, and Spark (canonical tables, temporal coauthorship graph, analytics). The outputs are core-contract files (Parquet tables, `_RUN.json`, load manifests). A loader ECS task (`storage` `LoaderMain`) stages them into Neptune and S3 Vectors. The cloud path is Step Functions plus a transient EMR cluster (`docs/architecture.md:33-81`). The DynamoDB manifest stage is refused by the loader (`docs/architecture.md:49,77`).

**EMR cannot be created in this account.** An organization service control policy explicitly denies `elasticmapreduce:DescribeReleaseLabel` (`phase-17/logs/emr-describe-release-label.txt:6`). The transient-EMR design in Terraform is therefore not usable here (section 8).

### Runtime

A client calls the optional HTTPS load balancer, then `query-api` (ECS) in `services`. `QueryService` drives `CollaborationRuntime` in `rag`, which reads the graph (Neptune read-only reader with closed query templates), retrieves vectors (S3 Vectors, query embedded through Voyage), builds an evidence bundle, calls `AnthropicLlm` through the rag LLM port, verifies claims, and writes an audit entry to DynamoDB (`docs/architecture.md:83-120`). The ingress is off in `dev` by default (`docs/architecture.md:88`).

### Infrastructure

Terraform modules: `data_lake`, `dynamodb`, `foundation`, `identity`, `neptune`, `network`, `observability`, `pipeline`, `runtime`, `vectors` (`README.md:54`). Only the human applies (`CLAUDE.md`, "Cloud infrastructure"). The first plan is in section 6.

## 3. Implementation summary (D04-D13)

Status words come from `docs/deliverables.md:19-30`. "EXISTS" means the artifact is on disk; it does not mean it ran on AWS.

| D | Package | Where | State | Limits on file |
|---|---|---|---|---|
| D04 | Deterministic build | `build.sbt`, `project/`, `scripts/check.sh` | EXISTS. A default Windows clone of `ba29d1f` passed every gate of `scripts/check.sh` (`phase-17/fresh-clone-rehearsal.md:7`) | Linux, macOS and CI runner UNVERIFIED (`fresh-clone-rehearsal.md:26`) |
| D05 | Dataset package | `datasets/dataset-manifest.yaml`, `datasets/**` | EXISTS (Phase 3-5 gates) | The orcid sample is SYNTHETIC (`docs/deliverables.md:23`) |
| D06 | Hadoop | `modules/hadoop/` | EXISTS; five MapReduce jobs (`docs/architecture.md:41`) | Local mode only: no cluster-mode driver (B2, `scripts/reproduce/steps/README.md:18`, cited at `docs/deliverables.md:24`) |
| D07 | Entity resolution | `modules/entity-resolution/` | EXISTS; gold-set evaluation in section 7 | Phase 11b conditions 2 and 9 open (`docs/deliverables.md:25`) |
| D08 | Spark | `modules/spark/` | EXISTS; hand-checkable fixture run in section 7 | The job jar has no `Main-Class` (B1, `docs/deliverables.md:26`) |
| D09 | Storage | `modules/storage/` | EXISTS (Phase 7, 8, 13b gates) | Phase 7 M-A and M-B open (`docs/deliverables.md:27`); never run against live Neptune or S3 Vectors (`README.md:414`) |
| D10 | Runtime (Graph-RAG) | `modules/rag/` | EXISTS (Phase 9 gate) | Phase 11 condition 1 open: R-1, RR2-F1, RR2-F2 (`README.md:398-400`) |
| D11 | Microservices | `modules/services/` | EXISTS (Phase 10 and 13b gates); routes at `README.md:29` | N1 open: `GraphService` returns stale data (`README.md:401`). In-memory job and idempotency stores (`README.md:410`) |
| D12 | Terraform | `infra/terraform/**` | PARTIAL: plan-only, never applied | Security-scan results MISSING: scanners not available (`phase-12/human-gate.md:118`, cited at `docs/deliverables.md:30`) |
| D13 | Reproducibility scripts | `scripts/reproduce/**` | PARTIAL | `bounded-emr-steps.json` holds 14 `{{UNVERIFIED_...}}` placeholders and is blocked by B1-B6 (`docs/results.md:171-172`) |

Test evidence: the Windows fresh-clone `sbt check` shows 10 `Tests:` lines totalling 2,183 succeeded, 0 failed, 2 canceled, 7 ignored, 4 pending (`phase-17/fresh-clone-rehearsal.md:21`). The 2 canceled tests were not investigated (`fresh-clone-rehearsal.md:28`). The later `sbt clean check` at the final stage also passed: rc 0, 23 min 13 s, 2,183 tests succeeded, 0 failed, 2 canceled, 7 ignored, 4 pending (`phase-17/final-check.md` section 2, lines 26-27). An earlier full `sbt check` on 2026-11-27 ended `[success] Total time: 1215 s` (`docs/results.md:245`).

Docker: at HEAD `b1f1055` the first local `docker build` of both images (`query-api`, `loader`) passed, and `docker image inspect` matched the image contract on entrypoint, user `1001:0`, port 8080 for `query-api` only, no default arguments and a revision label equal to HEAD. Nothing was pushed (`phase-17/overnight-report.md:5`; logs `phase-17/logs/task2-*.txt`). The first `query-api` build wrote only to the build cache and loaded no image; the identical command run again loaded it. The cause is not diagnosed (`needs-human.md:102`).

## 4. Agentic workflow

### Constitution and owners

- `CLAUDE.md` (module boundaries, definition of done, provenance, secrets, cloud rules) and `docs/agents.md` (authority matrix) are the constitution. Only factory-engineer edits them, and every edit needs human ratification and a session restart (`docs/agents.md`, sections 1 and 6).
- 18 subagents, one writing owner per artifact class (`README.md:66`; `docs/agents.md` section 2). Control rules: no subagent calls another, all routing passes through the orchestrator (the main session acting for the human); reviewers have no write tools; no agent applies Terraform; no agent approves its own work (`docs/agents.md` section 1).
- The definition of done is `sbt check`. The Stop hook refuses completion unless a successful check is recorded against the exact current source content (`CLAUDE.md`; `docs/agents.md` section 10).
- Enforcement limits the constitution itself states: the harness does not enforce which paths an agent may write; the dangerous-command guard is "a safety net, not a sandbox"; hook timeouts fail open (`docs/agents.md` section 10; `docs/threat-model.md:9-18`).
- Lifecycle: stages 0-17 plus D and I, one owning agent per stage (`docs/agents.md` section 5).

### Gates

Each phase ends with a human-signed `human-gate.md`; a new session starts from that gate plus the phase prompt (`CLAUDE.md`, "Working efficiently"; `README.md:172-177`). Phase folders on file: 0-13, 11b, 13b and 16 (a Phase 16 approval of the local `phase16-er-gold` experiment only); stages 14 and 15 have no folder (`README.md:142-164`). In Phases 9 to 13 the orchestrator drafted `human-gate.md` and the human signed it, and each file discloses that (`README.md:168`).

### Statistics, with the draft status stated

`docs/factory-statistics.md` is **DRAFT, not reviewed**, computed read-only at commit `c14a61f`. It covers **Phases 0-13 and 11b only**. Phases 13b, 16 and 17 are not counted, and no reviewed recomputation exists (`docs/factory-statistics.md:3,42`; `docs/results.md:240`). Severity tallies are hand counts that no reviewer spot-checked (`factory-statistics.md:4`). Numbers below are copied from it; nothing is recomputed.

| Measure | Value | Source |
|---|---|---|
| Commits at `c14a61f` | 55 (54 authored and committed by the same person; 31 bodies with a `Co-Authored-By` trailer) | `factory-statistics.md:10` |
| Reviewer reports filed | 46 | `factory-statistics.md:140` |
| Reviewer findings | BLOCKING 3, MAJOR 76, MINOR 217, NIT 159 | `factory-statistics.md:140` |
| Repair rounds (Phases 0-13 and 11b) | 30, plus 2 gate-text or test-only | `factory-statistics.md:169` |
| Unconditional BLOCKED-ON events | 20: marker or harness 6, human decision 6, cross-owner dependency 8 | `factory-statistics.md:68,93` |
| Gates signed | 15: 3 without conditions, 12 ACCEPT WITH CONDITIONS | `factory-statistics.md:187-189` |
| Numbered gate conditions | 74 (Phase 3 conditions are not numbered) | `factory-statistics.md:190` |
| `guard-dangerous.sh` recorded blocks | 24 (10 true positives, 1 protective by design, 13 false positives), plus 1 unattributed denial | `factory-statistics.md:213-233` |
| Path-ownership enforcement by hooks | 0 (the harness does not enforce paths) | `factory-statistics.md:119` |
| Human relabeling of agent-made gold labels | 137 of 306 `human_label` cells changed; agreement 169/306 | `factory-statistics.md:252` |

### Repair loops

The recurring pattern: implement, code-review, REQUEST_CHANGES, owner repairs, re-review, human gate. At phase level the first code review returned APPROVE only in Phase 2 (and in two Phase 6 side reviews); every other first review requested changes (`factory-statistics.md:66`). Repair rounds per phase ranged from 0 (Phases 0-2) to 9 (Phase 12) (`factory-statistics.md:167-169`). First-pass acceptance per agent is in `factory-statistics.md:49-64` (for example build-engineer 7 of 7; hadoop-engineer 0 of 1; infra-engineer 0 of 2; subjective by the file's own definition, `factory-statistics.md:267`).

### Ownership catches

The statistics file records ownership gaps and violations caught by code-reviewer (for example Phase 2: no owner for sbt and plugin versions; Phase 11: `docs/agent-runs/**` had no ratified owner; Phase 13 M6: four script paths had no owner binding), by orchestrator disclosure (for example the `.gitattributes` exception in Phases 5 and 13), and by agent self-decline (for example the Phase 7 storage-engineer leaving a test-engineer file alone) (`factory-statistics.md:98-119`). Two new gaps came up in Phase 17: `scripts/prep/` has no owner binding, so `run-prep.ps1` lives under `scripts/deploy/` (`needs-human.md:100`), and this report's own path (comment at the top of this file).

### What the workflow did not catch, and what stayed open

- The gate audit has verdicts OPEN for phases 03, 07, 08, 09, 10, 11, 11b, 12 and 13 (`README.md:164`, quoting `phase-17/phase-audit.md`).
- Four MAJOR findings are open and gate live use: R-1, RR2-F1, RR2-F2 (claim verification) and N1 (stale graph API) (`README.md:396-401`).
- Phase 16 has no `prompt.md`, `agent-report.md` or `commit.txt`, and Phase 17 has no gate (`README.md:164`; `docs/deliverables.md:21,67`).

## 5. Provider decision

| Role | Provider and model | Status |
|---|---|---|
| Embeddings | Voyage, `voyage-4-lite`, 1024 dimensions | Model name and dimension **UNVERIFIED** |
| Generation | Anthropic, `claude-haiku-5-5` | Model name **UNVERIFIED** |
| Bedrock | not used; no adapter exists | see below |

The provider split (Voyage for embeddings in `storage`, an Anthropic Haiku-class model for generation in `services`) is ratified in `docs/agents.md` section 3.1 and in the outbound-HTTP clause of `CLAUDE.md`. Bedrock may be selected in config but fails closed until a Bedrock adapter is ratified (`docs/agents.md` section 3.1).

**Embedding model.** `voyage-4-lite` and 1024 appear only in code comments and tests, not in the defaults file: `modules/core/src/main/scala/Config.scala:622-623` ("1024 for voyage-4-lite is UNVERIFIED"), `modules/storage/src/main/scala/Embedders.scala:64` (same statement), and the Voyage dashboard as reported by the human. `scholarchain-defaults.json` holds no embedding model, dimensions or generation model (`phase-17/run-prep-commands.md:11`). The host is hard-allowlisted to `api.voyageai.com` (`Config.scala:652`). The runtime embedder rejects a vector whose length differs from the configured dimension (`phase-17/run-prep-commands.md:16`, citing `Embedders.scala:78`).

**Generation model.** `claude-haiku-5-5` is the human's choice. It passes the script's shape regex and the only code rule, `AnthropicLlm.isHaikuClass` (the ID contains `haiku`, `modules/services/src/main/scala/AnthropicLlm.scala:165-166,370-372`). There is no model-name allowlist; core rejects only credential-shaped strings. Whether Anthropic serves this ID is UNVERIFIED because no file lists valid Anthropic IDs (`phase-17/run-prep-commands.md:13`). Its price is in no file (section 9).

**The values were not probed.** In the one real prep run, step 2 (Voyage probe) was SKIP, so the dimension 1024 was not checked against the model (`phase-17/logs/prep-run-summary.txt:6`; `README.md:282`). `README.md:462` says the values passed were `voyage-4-lite`, 1024 and `claude-haiku-5-5`, citing a git-ignored log (`prep-run-20261129T112713Z.log` lines 27-28) that is not in the repository.

**Why not Bedrock.** The project owner reports that AWS denied the Bedrock quota requests. This is not backed by an AWS document in the repository; the only record is the owner's statement in `README.md:456-460`, which is marked UNVERIFIED there.

| Item | ID | Source |
|---|---|---|
| Support case, denied | 179541737000206 | `README.md:458` (owner's report; UNVERIFIED) |
| Support case, denied | 179541745600534 | `README.md:458` (same) |
| Support case, denied | 179541816900270 | `README.md:458` (same) |
| Support case, closed as a duplicate | 179541852200064 | `README.md:459` (same) |
| New account-level ticket | `<TO BE FILLED BY THE HUMAN>` | not in any file |

The order spoke of four denials. `README.md:458-459` lists three denials and one case closed as a duplicate. `<TO BE FILLED BY THE HUMAN>`: confirm which wording is right, and whether the four IDs above are the ones you mean. No ID was invented; these four are copied from `README.md`.

## 6. Deployment plan evidence

The first Terraform plan for `dev` was made by the human through `scripts/deploy/run-prep.ps1` (human-run; it refuses under `CLAUDECODE=1`, `phase-17/run-prep-commands.md:20`). **No apply was run** (`README.md:5,243`).

From `phase-17/logs/plan-checksum.txt:1` (committed):

| Field | Value |
|---|---|
| plan file | `infra/terraform/plans/dev-eaba60fe4dab-20261129T112830Z.tfplan` |
| plan sha256 | `a6c0bec40e6da2204c5677542bc0eea32325fc0f1737e9428b408615553fd946` |
| head | `eaba60fe4dab026f7fbb3143b4379e07bed11ee6` |
| date_utc | 2026-11-29T11:29:01Z |
| plan_summary | `add=130 change=0 delete=0 replace=0` |
| destructive_lines | 0 |
| safety_reducing_lines | 0 |
| security_change_lines | 40 |
| written_by | `scripts/deploy/run-prep.ps1` (human-run) |

The same run's step results (`phase-17/logs/prep-run-summary.txt:5-11`): step 1 preflight PASS, step 2 Voyage probe SKIP, step 3 state bucket SKIP, step 4 tfvars PASS, step 5 secrets PASS, step 6 `plan.sh dev` PASS, step 7a EMR describe-release-label FAIL-EVIDENCE (the denial). Whether step 5 created secrets or reused existing ones is not stated (`README.md:282`).

**Reported by the human from the plan output, not in a committed file:** the plan creates 1 NAT gateway and 1 Neptune cluster with 1 instance. The plan transcript (`phase-17/logs/plan-first-dev.log`) is a git-ignored local log. The only committed statement of what the script expects is a prediction, not a result: "expected: 1 NAT gateway, 1 Neptune cluster and instance, no load balancer, no ECS service, no EMR" (`phase-17/run-prep-commands.md:66`).

Caveats:

- The plan was not reviewed at a gate, and the Phase 12 condition 2 "before a plan" list is not recorded as done (`README.md:5,243`).
- 40 security-change lines are not itemized in any committed file I read. The plan's security-change detail is in the git-ignored transcript (UNVERIFIED).
- No security-scanner result exists for the Terraform (`docs/deliverables.md:30`).
- The plan declares the Step Functions pipeline with transient EMR (`docs/architecture.md:40`), but EMR cannot be created in this account (section 8).

## 7. Experiments actually run

All three items below are local. None used AWS, a model provider or the network. Results from the first two are **exploratory** (`results_use: exploratory`), because Phase 11b condition 2 forbids reporting live ER or graph builds as results until N2 is fixed and N6 decided (`docs/results.md:143`; `phase-11b/human-gate.md:181`, cited there). No `CONDITIONS-CLEARED` gate line exists (`docs/results.md:143`).

### Group 1: entity resolution on the gold set (G1)

Raw output: `phase-16/er-gold-runs/phase16-er-gold-20261128T145203Z-3403d111bdeb/raw/evaluation-raw.txt` (run 1) and `...T145301Z-3403d111bdeb/raw/evaluation-raw.txt` (run 2). Derived: `.../derived/summary.csv` and `summary.md`. Interpretation: `docs/results.md:47-144`.

Provenance (`docs/results.md:53-63`): manifest `experiments/phase16-er-gold/manifest.txt` sha256 `89153d37...`; approval `phase-16/human-gate.md:6`; code commit `3403d111bdeb`, approved commit `1299c02eb321`; gold file `modules/entity-resolution/gold/review-queue-v2.csv` sha256 `dab52323...`; both runs `SUCCEEDED`, exit 0, 37 s and 29 s; local, no network, `maxCostUsd 0`.

Base: 306 labeled rows (142 same, 37 different, 127 unsure); 179 usable pairs; clustered 50/50 split with seed 20261121 gives DEV 86 and TEST 93 pairs; thresholds chosen on DEV only: accept 0.75, review 0.55 (`docs/results.md:69-73`).

TEST, researcher, rows, decision level (`docs/results.md:83-85`; `summary.csv` lines 2-4):

| View | Precision | Recall | F1 | Coverage |
|---|---|---|---|---|
| decided | 1.000 [0.912, 1.000] | 0.976 [0.874, 0.996] | 0.988 | 0.806 |
| strict | 1.000 [0.912, 1.000] | 0.741 [0.611, 0.839] | 0.851 | |
| lenient | 1.000 [0.932, 1.000] | 0.981 [0.902, 0.997] | 0.991 | |

TEST, work, rows, decided: precision 1.000 [0.646, 1.000], recall 0.778 [0.453, 0.937], F1 0.875, coverage 0.538; strict recall 0.333 (`docs/results.md:89-90`). These decision-level rows include direct policy calls for 5 labeled work pairs the pipeline never decided, a label the Phase 11b gate requires (`docs/results.md:77`).

Cluster level, which is what the pipeline outputs (`docs/results.md:101-104`): researcher TP/FP/FN/TN 40/0/14/13, work 7/0/14/5.

LLM adjudication: NOT EVALUATED (`docs/results.md:95`).

**Reruns.** The derived tables of the two runs are byte-identical (`diff -r` of `derived/` exits 0; `phase-16/er-gold-runs/run-comparison.txt:4-9`). Raw output differs only in the sbt total-time line and in run ID, start time and output location in `provenance.json` (`docs/results.md:120`).

**Phase 5 versus Phase 11b, and why (caveat-laden).** TEST researcher same-labeled pairs moved from accepted 45, conflict 8 (Phase 5) to accepted 40, conflict 13 (Phase 11b and Phase 16); strict recall moved from 0.833 to 0.741 (`docs/results.md:124-128`). Cause: commit `caca4c2` (Phase 11b repair ER-2), the only commit after the Phase 5 commit `0969b83` that touches ER main code. It demotes accepted drafts whose endpoints end in different clusters after a component split to `conflict` (`phase-16/er-gold-diagnosis.md:13-14`). Phase 11b measured the same shift and the human accepted it (`phase-11b/human-gate.md:70,167`, cited at `er-gold-diagnosis.md:15`). **Compare Phase 16 against the Phase 11b re-baseline, not Phase 5.** Any reported ER accuracy must cite both `phase-05/evaluation-raw.txt` and `phase-11b/evaluation-raw-11b.txt` (`docs/results.md:135`).

Caveats carried (`docs/results.md:138-144`):

- 127 of 306 rows are `unsure` and excluded; they are probably harder cases (a hypothesis, not measured).
- TEST has only 18 `different` pairs (13 researcher, 5 work), so intervals are wide; precision 1.000 rests on those.
- The queue is stratified, not a population sample; weights and thresholds are PROVISIONAL.
- Phase 11b condition 9 (what "217 labeled pairs" referred to) was open when this ran.
- Open: the 5th demoted pair and the violation that split each component are not determined; that needs an approved diagnostic run, and the orchestrator's recommendation is not to do it (`needs-human.md:11`).

### Group 2: graph correctness on a hand-checkable fixture (G2)

Four attempts, filed under `phase-16/graph-fixture-runs/` (mapping in its `README.txt:6-10`). Only attempt 2 completed.

| Attempt | Directory | Result | Source |
|---|---|---|---|
| 1 | `run1-FAILED-*` | FAILED at the fixture writer, exit 1, about 86 s: sbt received backslashes and answered `Not a valid command: sparkAnalytics` (Git Bash path conversion) | `README.txt:1-2,7` |
| 2 | `run2-SUCCEEDED-phase16-graph-fixture-20261129T035424Z-81f1d9efee76` | **SUCCEEDED**, 456 s per the run notes (446 s per `run-record.json` timestamps; 10 s difference unexplained), **82 of 82 checks MATCH** | `README.txt:8`; `needs-human.md:95`; `run2-SUCCEEDED-*/derived/summary.md:9` |
| 3 | `run3-TIMED_OUT-*` | TIMED_OUT at the 45-minute limit, exit 124, no derived tables; the cause is not diagnosed | `README.txt:9`; `needs-human.md:97` |
| 4 | `run4-FAILED-*` | FAILED, exit 1, 212 s: the pipeline JVM aborted with "The paging file is too small for this operation to complete (DOS error 1455)"; not diagnosed | `README.txt:10`; `needs-human.md:98` |

What the 82 checks are: 52 counter, 13 edge and 17 node checks against `experiments/phase16-graph-fixture/expected.tsv` (sha256 `b889f951...`), on one synthetic fixture of 8 researchers and 8 canonical works over windows 2020-2021, 2020-2020 and 2021-2021 (`run2-SUCCEEDED-*/derived/summary.md:3,21-22`).

Caveats, from the same file (`summary.md:20-24`): the expected values were derived by hand by the same project (experiment-engineer), who had read spark-engineer's hand-computed `PipelineSpec` assertions before deriving them; a shared misreading of a definition would still MATCH. The result shows nothing about scale, real data, other fixtures or performance. Results are exploratory.

**The byte-identical second run is still open.** Attempt 2 is the only completed run, so no byte-identical comparison exists (`needs-human.md:98`). Attempt 5 was refused by the runner's approval-drift check and did not run (`needs-human.md:99`).

Run time: the run notes give 456 s; `run-record.json` gives 03:54:25Z to 04:01:51Z, which is 446 s. The 10 s difference is unexplained (as `docs/results.md` records).

### G7: clean checkout build (Windows only)

A default Git for Windows clone (`core.autocrlf=true`) of pushed `origin/main` at `ba29d1f52d32e53ae020b5607d70c657b7d4d936` passed every gate of `scripts/check.sh`, including one `sbt check`: constitution (18 agent files), json (100 files), hooks-syntax (4), shell-syntax (38 scripts), dataset-schema (0 errors), terraform fmt, init and validate, and sbt. `==> RESULT PASS every gate passed`, rc=0 (`phase-17/fresh-clone-rehearsal.md:7,18`; `phase-17/logs/fresh-clone-check.log` lines 6511-6513, sha256 `44a29e01...`). sbt time 989 s; 2,183 tests succeeded, 0 failed (`fresh-clone-rehearsal.md:18,21`).

Limits (`fresh-clone-rehearsal.md:25-28`): caches were warm, so the first-download path was not exercised; Linux, macOS and the CI runner are UNVERIFIED; the Stop-hook marker was not recorded for the clone; the 2 canceled tests were not investigated. The spec's `sbt clean check` from a clean checkout (`course-spec.md:2103`) is not exactly what was run: the rehearsal ran `scripts/check.sh` in a fresh clone, not `sbt clean check`.

## 8. Experiments not run

Statuses follow `docs/results.md:5-9`: "BUILT NOT RUN" means a runner, manifest and collector self-test exist but **no result exists**. Self-test numbers are test evidence on synthetic input, not results.

| Item | Status | Reason and source |
|---|---|---|
| Exp A on EMR | **NOT RUN** | The organization SCP denies `elasticmapreduce:DescribeReleaseLabel` (`phase-17/logs/emr-describe-release-label.txt:6`; `needs-human.md:103`). Also blockers B1-B6 (`scripts/reproduce/steps/README.md:13-22`) |
| Exp A, local-mode substitute | **BUILT NOT RUN** | `experiments/phase15-a-local-baseline/`, `approval: draft`. Not EMR, so it would give no evidence about cluster throughput, scaling or cost (`docs/results.md:159-167`). Collector self-test 25 checks pass, test evidence only (`results.md:163`) |
| Exp B (burst, EMR scaling) | **NOT RUN, NOT BUILT** | needs EMR scaling; the EMR proposal fixes max = core; the EMR baseline is blocked (`docs/results.md:175-177`). The SCP denial independently prevents it |
| Exp C (embedding backlog) | **NOT RUN, NOT BUILT** | by design there is no SQS queue, embedding worker or DLQ, so the components to observe do not exist (`docs/results.md:179-181`) |
| Exp D (query load) and G5 | **BUILT NOT RUN** | needs the live Sunday window and a loaded graph (section 13). Draft manifest `load-tests/experiment-d/manifest.txt:71`. Self-tests: 162 passed, 0 failed for the load script and 16 passed, 0 failed for the scale-window collector (`docs/results.md:193-194`); test evidence only |
| Exp E (retrieval modes) | **NOT RUN, NOT BUILT** | no graph-only or vector-only mode switch and no labelled ranking set (`docs/results.md:205-207`) |
| Exp F (failure behaviour on fakes) | **BUILT NOT RUN** | `experiments/phase15-f-failure-behaviour/`, `approval: draft`; 31 mapped tests in 10 behaviours; it would show behaviour against fakes, not the deployed system. Collector self-test 17 checks, test evidence only (`docs/results.md:209-218`) |
| Exp F, deployed failure, dead letter, recovery time | **NOT RUN, NOT BUILT** | no queue, worker or DLQ; nothing is injected into a running system (`docs/results.md:218`) |
| G3 (retrieval metrics) | **NOT RUN, NOT BUILT** | no recall@K, MRR or nDCG code; the 18-question benchmark has no ranked relevance labels (`docs/results.md:220-222`) |
| G4 (answer benchmark, fake-backed) | **BUILT NOT RUN** | `experiments/phase16-g4-answer-benchmark/`, `approval: draft`; FakeLlm and fake stores, so it measures the pipeline and verifier, not any model's answer quality (`docs/results.md:224-236`). Collector self-test 24 checks, test evidence only |
| G4, live-model quality and human ratings | **NOT RUN, NOT BUILT** | excluded; no human rated any answer (`docs/results.md:236`) |
| G2 byte-identical rerun | **NOT RUN** | open; see section 7 |
| G7 pipeline replay, deployment from the plan, regeneration of tables and plots | **NOT RUN** | the EMR steps are blocked; no plan has been applied; no plot exists (`docs/results.md:246-248`) |

**Phase 15 gate not met.** The gate asks for at least one scale-out and one scale-in event with synchronized timestamps. No scale-out or scale-in event has been shown, and no file records an ECS, EMR or Auto Scaling event (`docs/results.md:44,203`). The Phase 16 gate asks for independent evaluation data; G2 and G4 use project-written expected values and questions (`docs/results.md:45`).

The definitions of Experiments A-F and G1-G7 are in the course spec; the repository copy is `phase-17/spec-feasibility.md:9-21` (not re-read for this report).

## 9. Costs

| Item | Figure | Status and source |
|---|---|---|
| Course cap | 25 USD cumulative, across AWS and external APIs | Human decision, 2026-11-28 (`load-tests/README.md:105`). Terraform `budget_limit_usd = 25`, "the human-confirmed cap"; an AWS budget only alerts and does not stop spending (`README.md:446`) |
| Dev baseline | about 155-170 USD per month | **INFERRED** list prices, in `infra/terraform/environments/dev.tfvars` (`README.md:447`). The same file says to tear the stack down the same day |
| Running `query-api` task | about 18 USD per month | **INFERRED** (`README.md:448`, Phase 12 gate condition 9) |
| Experiment D worst case | **7.81 USD** (`max_cost_usd`; worst-case arithmetic 7.8087) | **INFERRED** from list prices recalled from memory (`load-tests/experiment-d/manifest.txt:54-61,86`) |
| Experiment D first attempts only | 1.0071 USD | INFERRED (`manifest.txt:57`; `load-tests/README.md:137`) |
| Three Secrets Manager secrets | about 0.40 USD per secret per month | INFERRED (`needs-human.md:100`) |
| Bounded EMR run (approved as a parallel, non-critical path) | about 1.50 USD estimate, 3 USD worst case | the human's figures; no file derives them (`docs/runbook-sunday.md:35`). Cannot happen: EMR is denied (section 8) |
| **Actual spend** | **not recorded** | See below |

**Experiment D worst-case arithmetic** (`phase-17/run-prep-commands.md:152-163`; `load-tests/README.md:123-139`). Assumed prices: Haiku-class 1.00 USD per million input tokens and 5.00 per million output tokens; Voyage lite 0.02 (all INFERRED, `load-tests/README.md:115`). Generation input 26 x 9 x 17,700 x 1.00 / 1e6 = 4.1418 USD. Generation output 26 x 2 x 9 x 1,500 x 5.00 / 1e6 = 3.5100 USD. Fixed part (embedding, Fargate, ALB, scale phase) 0.1569 USD. Total 7.8087 USD. Margin to 7.81 USD is **0.0013 USD**. The bound holds only at or below 1.00 USD input and 5.00 USD output per million tokens (`run-prep-commands.md:159-163`). Cost excluded from the figure: NAT data processing, S3 Vectors queries, DynamoDB writes, Neptune, CloudWatch, data transfer (`load-tests/README.md:115`). The standing ALB and first task cost money whether or not the test runs (`load-tests/README.md:139`).

**The real price of `claude-haiku-5-5` is in no file: UNVERIFIED.** If it exceeds the assumed prices, 7.81 USD is no longer an upper bound, and the runner will not warn because it uses hard-coded constants (`run-prep-commands.md:165`). Against the 8 USD per-run decision the margin is 2.5 percent (`run-prep-commands.md:164`). `TODO (human)`: check the price on the Anthropic price page before running.

**What has actually been spent: no committed file records any spend.** The prep run made one AWS mutation class (state bucket and secrets, only when missing) and may have made one Voyage call; the step results show the state bucket and probe steps SKIP and the secrets step PASS (`prep-run-summary.txt`). No resource has been applied (`README.md:450`). `TODO (human, live AWS)`: read the actual AWS cost from the billing console and external provider usage from the Voyage and Anthropic dashboards, and record it in a file under `reports/` (see section 13, item 5).

## 10. Failures and negative results

1. **Graph-fixture attempt 1 failed** on a Windows path conversion that mangled the sbt command (`graph-fixture-runs/README.txt:2,7`). Fixed in `run-graph-fixture.sh`; the fix changed the manifest's `script_sha256`, so the earlier approval no longer matched and a fresh one was needed (`README.txt:4`; `needs-human.md:93`).
2. **Attempt 3 timed out** at 45 minutes with empty `pipeline-stdout.txt`; the cause is not diagnosed. At that time C: had fallen to 2.9 GB free from 11 GB (`needs-human.md:95,97`).
3. **Attempt 4 failed** with a JVM commit-limit abort. The orchestrator's observation, not a diagnosis: eight Roblox Studio processes were the largest consumers, so closing them was recommended (`needs-human.md:99`).
4. **Attempt 5 refused** by the runner because 36 evidence files committed after the approved commit counted as drift. This is the approval rule working as designed (`needs-human.md:99`).
5. **EMR denied by an organization SCP.** `aws emr describe-release-label --release-label emr-spark-8.1.0 --region us-east-2` exited 254 with `AccessDeniedException` and "an explicit deny in a service control policy" (`phase-17/logs/emr-describe-release-label.txt:2,6`; redacted by the orchestrator, `:5`). Consequence: no EMR cluster can be created from this account, so the Hadoop and Spark evidence is local mode only (`needs-human.md:103`). Whether other services the design uses are also denied is UNVERIFIED (`README.md:60`).
6. **ER researcher shift from Phase 11b.** Phase 16 reproduces a drop in strict recall from 0.833 (Phase 5) to 0.741 (Phase 11b and 16) caused by repair ER-2. It is not a new regression, but it is a measured cost of a repair, accepted by the human at Phase 11b (`phase-16/er-gold-diagnosis.md:9,15`; `docs/results.md:124-135`). Work-pair strict recall is low (0.333, rows), a negative result kept in the table (`docs/results.md:90`).
7. **Stale approval-drift refusals.** The experiment runner requires every path to be identical between the manifest's `approved_commit` and HEAD, except the manifest and the gate file. Every committed evidence file invalidates the approval (`needs-human.md:99`). The overnight task 3 was refused for this reason and for an uncommitted edit of `progress.md` (`phase-17/overnight-report.md:7`). The process is safe, and it costs a re-approval cycle per evidence commit.
8. **The Voyage probe and state-bucket steps were skipped** in the one real prep run, so the embedding dimension was never checked against the model (`prep-run-summary.txt:6-7`).
9. **Intermittent hang.** A Spark `PipelineSpec` hang on Windows (check run 10, more than 10 minutes at 0 CPU) was stopped; the single rerun passed. Accepted as an intermittent environment hang by the human, not investigated (`README.md:431`).
10. **A timing-sensitive test** (`Repair2Spec`, R2-1) failed once in a full run of 2,011 tests (2,010 passed); the log is not in the repository, so this is UNVERIFIED from repository files (`README.md:437-438`).
11. **An unexplained `sbt check` duration.** One filed full check took 13,728 s against 831 s for the fastest, recorded as an unexplained anomaly in the Phase 11b gate (`README.md:193`).
12. **Quota and billing path.** Bedrock quota requests were denied (the owner's report, UNVERIFIED, section 5), which is why the project uses two external providers instead of Bedrock.

## 11. Lessons

Each lesson is the author's reading of the evidence cited, not a measurement.

1. **Ownership catches happen at review, not at the harness.** The statistics file records 0 hook-enforced path violations because the harness does not enforce paths, and all recorded catches came from the code reviewer, the orchestrator's disclosures, or agent self-declines (`factory-statistics.md:98-119`).
2. **First review almost never approves.** Only Phase 2 got APPROVE on first review (`factory-statistics.md:66`). Plan the review and repair loop as the main cost of each phase, not an exception.
3. **Fakes hide the integration risk.** Every test result on file is fake-backed (`README.md:392`). The first live contact with Neptune, S3 Vectors, Voyage and Anthropic has not happened, and several wire formats are UNVERIFIED.
4. **An organization policy can end a design.** The EMR denial removed Experiments A (EMR) and B, and the bounded pipeline replay, in one call. A cheap probe of every service the design depends on (the human's step 7a, `emr` check) should come before the design is committed. That check was optional in the prep script (`phase-17/run-prep-commands.md:67`).
5. **Approval and evidence are in tension.** Committing evidence invalidates the approval that produced it (item 7 of section 10). A rerun needs: commit all, set `approved_commit`, record the approval, commit only those two files, run (`needs-human.md:99`).
6. **Cost bounds need real prices.** The Experiment D cap was sized to the cent with 0.0013 USD of margin on prices recalled from memory (`manifest.txt:57`). A bound built on unverified inputs should say so in the first line; this report does.
7. **Machine resources are an experimental variable.** Two of four graph-fixture attempts failed on memory or disk pressure on the host, not on logic (`needs-human.md:97-99`).
8. **Statistics must be computed on the final state.** `docs/factory-statistics.md` stops at `c14a61f` and excludes Phases 13b, 16 and 17 (`factory-statistics.md:3`), so the most active recent phases are missing from the factory numbers.
9. **Gates drift.** Two gate status lines still say `AWAITING HUMAN SIGNATURE` after signing (`needs-human.md:75`; `factory-statistics.md:193`), and `docs/agents.md` still marks two ratified rows as PROPOSED (`needs-human.md:30`).

## 12. Limitations

The README limitations section is `README.md:390-438` and is not copied. Highlights, each with its source:

- **Live AWS is UNVERIFIED end to end.** Deployment, smoke test, bounded pipeline, cloud experiments, image push and CloudWatch exports (`README.md:392`).
- **Four MAJOR findings are open** and gate live use: R-1, RR2-F1, RR2-F2 (semantic claims not shown to users until fixed) and N1 (`/v1/graph/**` not exposed until fixed) (`README.md:396-401`).
- **One replica by default, state splits above one.** Idempotency keys, jobs and query records are in memory per replica, the target group has no stickiness, and LLM and embedding spend caps count per process (`README.md:409-412`). The shared store is not implemented (`README.md:413`).
- **No live model or store is called from the runtime** until a real-model smoke test is filed; the Neptune response format has never been checked against a live endpoint (`README.md:414`).
- **Small benchmark.** 18 questions (13 answered, 5 abstained), fake model, fixture data (`README.md:415`; `docs/results.md:229`).
- **Claim verification fails closed**, so most real description text will produce no verified semantic quote (accepted residual risks L-1 to L-6, `README.md:418`).
- **Evaluation independence.** G1 uses a stratified, provisional-threshold gold set where 127 of 306 rows are `unsure`; G2 and G4 use project-written expectations (`docs/results.md:140-142,153,233`).
- **Dev TLS certificate and graph staging are recorded exceptions** relayed by the orchestrator; no gate records them yet (`README.md:419-420`).
- **Accepted at Phase 13b for dev:** audit entry written before the bundle (F2), shared ECS execution role (F8), open HTTPS egress (F9), audit retention TTL (F6) (`README.md:427-430`).
- **Threat model** covers prompt injection, data poisoning, credential exposure (with a self-signed dev certificate exception), over-permission, denial of service, destructive commands and provenance tampering. It is DRAFT, unreviewed, and no control has been exercised against a live provider or AWS (`docs/threat-model.md:3`; headings at lines 20-93). The harness enforcement limits apply to every control (`docs/threat-model.md:9-18`).
- **Terraform security scanners were not available**, so D12 has no scan results (`docs/deliverables.md:30`).
- **Provenance of agent work.** Git authorship cannot separate human from agent work (54 of 55 commits share an author); transcripts are not committed; reports from Phase 8 on are transcribed and not byte-verified (`factory-statistics.md:261-268`).
- **Missing deliverables:** D12 scan results, D14 image digests, smoke and rollback evidence, D15 plots, elasticity evidence and a failure run, D17 `docs/service-limits.md` and `docs/evaluation.md`, D19 video, D20 cleanup evidence, the Phase 17 gate, and `docs/diagrams/` content (`docs/deliverables.md:71`).

## 13. Live AWS results (TODO sections)

Every section below is empty because the run did not happen. Nothing here may be filled by an agent from memory. Each states the committed file that will hold the raw result and who runs it. The Sunday sequence is `docs/runbook-sunday.md`. Fallback (d): if the graph is not loaded and `/readyz` is not 200 by Sunday 12:00 local time, the live window is skipped and Experiment D and G5 are reported NOT RUN (`docs/runbook-sunday.md:34`).

### 13.1 TODO (human, live AWS, Sunday): deployment and smoke results

- What: `terraform apply` of the reviewed plan, image build and push, `deploy.sh verify`, `smoke-test.sh dev`.
- Who: the human applies. deploy-engineer runs `deploy.sh` and `smoke-test.sh` only after a recorded approval naming `dev`, the commit and the plan (`docs/agents.md` section 6; `docs/runbook-sunday.md:7-10`).
- Where the raw result will be: `reports/deployments/` and `reports/releases/` (deploy-engineer; both hold only `.gitkeep` now, `docs/deliverables.md:32`), archived with `scripts/evidence/archive-evidence.sh` (`README.md:364-373`).
- Today: NOT RUN. No image digest, smoke or rollback evidence exists.
- Note: the first deploy has no earlier image, so `rollback.sh` has nothing to roll back to; the rollback is the overlay revert plus teardown, which only the human can run (`needs-human.md:47`).

### 13.2 TODO (human, live AWS, Sunday): graph load and `/readyz`

- What: stage the G2 fixture (preferred) or the local `real-run-fb` run with `scripts/reproduce/stage-local-graph-run.sh`, upload, run the loader task, and confirm `/readyz` returns 200 (`docs/runbook-sunday.md:46-60`).
- Who: the human. The staging script is offline; every AWS command it prints is human-run.
- Where: `<staging-dir>/STAGING-RECORD.txt` (outside the repository), the loader's CloudWatch summary lines, and the smoke log archived as in 13.1. No committed destination file is fixed for the load result (UNVERIFIED).
- Caveats to carry: the graph is a load substrate only, never a result about graph contents; `real-run-fb`'s Hadoop inputs are `-dirty` (`needs-human.md:80`); no gate yet records the ruling for Phase 11b condition 2 (`needs-human.md:78`).

### 13.3 TODO (human, live AWS, Sunday): Experiment D results and scale-out and scale-in events

- What: `run-load-d.sh --phases query,scale` (26 queries at concurrency 1 and 10; 900 s of 120 requests per minute `/healthz`; 1800 s idle) plus the scale-window collector (`load-tests/experiment-d/manifest.txt:22-34`; `docs/results.md:183-203`).
- Who: the human only, from their own terminal, under decision D5 (`manifest.txt:3-6`). `collect-scale-window.sh` is also human-only (`docs/agents.md` section 7). Approval is procedural: record it in the phase gate first (`needs-human.md:27,56`).
- Where: `<run dir>/derived/summary.tsv`, `errors.tsv`, `scale-summary.tsv`, `scale-per-minute.tsv` (`docs/results.md:191`), plus the collector's ECS and ALB output. No archive flag is confirmed for a `run-load-d.sh` run directory, so a manual copy under `docs/agent-runs/phase-15/` is the documented fallback (`needs-human.md:48`; destination UNVERIFIED).
- Expected design limits to report as found: no result at concurrency 25 or 50; cost 7.81 USD worst case INFERRED; the served graph run ID is recorded, not verified (`manifest.txt:19-20,22-28`).
- Gate to meet: at least one scale-out and one scale-in event with synchronized timestamps. Not met today.

### 13.4 TODO (human, live AWS, Sunday): query examples with evidence IDs

- What: one real sync query through `scripts/smoke/query-smoke.sh`, with the cited graph node or edge IDs, document or chunk IDs, and retrieval step for each claim (`CLAUDE.md`, "Provenance"; `README.md:317`).
- Who: the human only (`SMOKE_HUMAN_RUN=1`; refuses inside Claude Code, `README.md:317`).
- Where: no committed destination is defined for this output (UNVERIFIED). Proposed, not bound: `reports/deployments/`.
- Caveats: semantic claims are fail-closed until R-1, RR2-F1 and RR2-F2 are fixed. `/v1/graph/**` is refused in dev with ingress on (`README.md:420`). No query example exists in any committed file, and no real-model answer has ever been produced.

### 13.5 TODO (human, live AWS, Sunday): actual costs

- What: AWS cost for the window from the billing console, Voyage and Anthropic usage from their dashboards, and the actual `claude-haiku-5-5` price compared with the assumed 1.00 and 5.00 USD per million tokens.
- Who: the human.
- Where: no committed destination is defined (UNVERIFIED). Proposed: a record under `reports/deployments/` by deploy-engineer from the human's figures.
- Compare against: the 25 USD course cap and the 7.81 USD INFERRED worst case (section 9).

### 13.6 TODO (human, live AWS, Sunday): cleanup evidence (D20)

- What: `scripts/cleanup/cleanup.sh dev`, then the human-applied destroy plan if the human chooses it. The script takes no Neptune snapshot, and the versioned buckets are force-emptied (`README.md:375-386`).
- Who: the human only (`cleanup.sh` refuses under `CLAUDECODE=1`; destroy is human-only).
- Where: no committed destination is defined (UNVERIFIED). D20 is PARTIAL: the script exists, no run evidence (`docs/deliverables.md:38`).

### 13.7 TODO (human): demonstration video (D19)

- What: the final demonstration video.
- Who: the human (`needs-human.md:91`).
- Where: the script is `docs/demo/demo-video-script.md` (DRAFT; Sunday shots PENDING, `docs/deliverables.md:37`). The video file's location is not defined.

### 13.8 Also still to do, not live AWS

- The Phase 17 `human-gate.md`: only the human writes it (`docs/deliverables.md:67`).
- Re-approval of the G2 manifest, then the second G2 run for the byte-identical check (`needs-human.md:93,99`).
- Ratification of the PROPOSED rows in `docs/agents.md` section 7, a row for the new prep script, and a ruling on this report's path (`needs-human.md:59,77,92`).
- A reviewed recomputation of the factory statistics covering Phases 13b, 16 and 17.
- `docs/service-limits.md` and `docs/evaluation.md` (`docs/deliverables.md:49-50`).
- Verification of the three model values against Voyage and Anthropic documentation (section 5), and the Bedrock case IDs (section 5).

## 14. Claim to source table

The ten numbers a reader is most likely to rely on.

| # | Claim | Source file |
|---|---|---|
| 1 | First plan: `add=130 change=0 delete=0 replace=0`, destructive 0, safety-reducing 0, security-change 40 | `docs/agent-runs/phase-17/logs/plan-checksum.txt:1` |
| 2 | Plan sha256 `a6c0bec4...d946` at HEAD `eaba60fe4dab` | `docs/agent-runs/phase-17/logs/plan-checksum.txt:1` |
| 3 | Graph fixture attempt 2: 82 of 82 checks MATCH, 456 s per run notes (446 s per `run-record.json`; unexplained) | `docs/agent-runs/phase-16/graph-fixture-runs/run2-SUCCEEDED-phase16-graph-fixture-20261129T035424Z-81f1d9efee76/derived/summary.md:9`; `.../README.txt:8` |
| 4 | Windows clean build: 2,183 tests succeeded, 0 failed, `RESULT PASS`, rc 0 | `docs/agent-runs/phase-17/fresh-clone-rehearsal.md:7,21`; `.../logs/fresh-clone-check.log:6511-6513` |
| 5 | G1 ER TEST researcher decided: P 1.000, R 0.976, F1 0.988; strict R 0.741 (Phase 11b re-baseline; Phase 5 strict R was 0.833) | `docs/results.md:83-84,124-128`; `phase-16/er-gold-runs/phase16-er-gold-20261128T145203Z-3403d111bdeb/derived/summary.csv:2-3` |
| 6 | G1 gold set: 306 rows, 142 same, 37 different, 127 unsure; split DEV 86, TEST 93 | `docs/results.md:69-71` (from `.../raw/evaluation-raw.txt:7-8`) |
| 7 | Experiment D worst-case cost 7.81 USD (INFERRED), margin 0.0013 USD | `load-tests/experiment-d/manifest.txt:56-58,86`; `docs/agent-runs/phase-17/run-prep-commands.md:159` |
| 8 | EMR `DescribeReleaseLabel` explicitly denied by an organization SCP, exit 254 | `docs/agent-runs/phase-17/logs/emr-describe-release-label.txt:2,6` |
| 9 | Factory (Phases 0-13, 11b; DRAFT): 46 reviewer reports; findings 3 BLOCKING, 76 MAJOR, 217 MINOR, 159 NIT; 20 BLOCKED-ON events; 74 numbered gate conditions | `docs/factory-statistics.md:140,68,190` |
| 10 | Course cap 25 USD; Terraform `budget_limit_usd = 25` | `load-tests/README.md:105`; `README.md:446` |
