# ScholarChain results (Phase 17, DRAFT)

Status: DRAFT, revised by documentation-engineer on 2026-11-28 from files on disk only. Not reviewed. Every number cites the file and line it is copied from. Nothing here is estimated. No git command was run, so this file cannot tell whether a cited file is committed.

Status words (one per item, exactly):

- **DONE**: run, with filed raw output. The pointer names it.
- **BUILT NOT RUN**: a runner, manifest, collector and a saved passing collector self-test exist, but no run was made, so **no result exists**. A self-test runs on synthetic or copied input. It is test evidence, not a result, and none of its numbers is a result.
- **NOT RUN / NOT BUILT**: there is nothing to run. The reason is copied from `docs/agent-runs/phase-17/spec-feasibility.md`.

The definitions of A-F and G1-G7 are quoted verbatim from the course specification in `docs/agent-runs/phase-17/spec-feasibility.md:9-21`. Stale source: `docs/agent-runs/phase-17/phase15-16-status.md:11,16,20` still says A, F and G4 have no runner, manifest or collector. The three Phase 17 directories below were built after that file was written (`experiments/README.md:11-13`).

Abbreviations used for the two filed er-gold run directories:

- `RUN1` = `docs/agent-runs/phase-16/er-gold-runs/phase16-er-gold-20261128T145203Z-3403d111bdeb/`
- `RUN2` = `docs/agent-runs/phase-16/er-gold-runs/phase16-er-gold-20261128T145301Z-3403d111bdeb/`

## Status at a glance

| Item | Status | Pointer |
|---|---|---|
| Exp A: Hadoop and Spark baseline, local-mode substitute (NOT EMR) | **BUILT NOT RUN** | `experiments/phase15-a-local-baseline/` (`manifest.txt:69` `approval: draft`) |
| Exp A: EMR minimum-capacity baseline | **NOT RUN / NOT BUILT** | the EMR steps file is not runnable: blockers B1-B6 (`scripts/reproduce/steps/README.md:13-22`) |
| Exp B: burst and EMR scaling | **NOT RUN / NOT BUILT** | `spec-feasibility.md:34` |
| Exp C: embedding backlog | **NOT RUN / NOT BUILT** | `spec-feasibility.md:35` |
| Exp D: query load (dev, human-run) | **BUILT NOT RUN** | `load-tests/experiment-d/` (`manifest.txt:71` `approval: draft`) |
| Exp E: retrieval modes | **NOT RUN / NOT BUILT** | `spec-feasibility.md:36` |
| Exp F: failure behaviour on fakes (behaviour only) | **BUILT NOT RUN** | `experiments/phase15-f-failure-behaviour/` (`manifest.txt:46` `approval: draft`) |
| Exp F: dead-letter, recovery time, failure in the deployed system | **NOT RUN / NOT BUILT** | `spec-feasibility.md:37`; `phase15-f-failure-behaviour/manifest.txt:11-14` |
| G1: entity resolution (gold set, local) | **DONE** (exploratory) | `RUN1`, `RUN2`; approval `docs/agent-runs/phase-16/human-gate.md:6` |
| G2: graph correctness (fixture, local) | **DONE** (exploratory; one successful run, 82 of 82 MATCH; byte-identical second run still open) | `docs/agent-runs/phase-16/graph-fixture-runs/run2-SUCCEEDED-phase16-graph-fixture-20261129T035424Z-81f1d9efee76/` |
| G3: retrieval metrics | **NOT RUN / NOT BUILT** | `spec-feasibility.md:38` |
| G4: answer benchmark, fake-backed (FakeLlm, fake stores) | **BUILT NOT RUN** | `experiments/phase16-g4-answer-benchmark/` (`manifest.txt:49` `approval: draft`) |
| G4: model answer quality and human ratings | **NOT RUN / NOT BUILT** | excluded (`spec-feasibility.md:39`; `phase16-g4-answer-benchmark/manifest.txt:12-14`) |
| G5: performance and elasticity | **BUILT NOT RUN** (= Exp D); recovery time **NOT RUN / NOT BUILT** | `load-tests/experiment-d/`; recovery time needs the Exp F parts that do not exist |
| G6: agentic factory statistics | **DONE** (draft, partial coverage, unreviewed) | `docs/factory-statistics.md:3-4,17-18` |
| G7: clean-checkout build (Windows) | **DONE** | `docs/agent-runs/phase-17/fresh-clone-rehearsal.md`; `docs/agent-runs/phase-17/logs/fresh-clone-check.log` lines 6511-6513 |
| G7: pipeline replay, deployment from the plan, regeneration of tables and plots | **NOT RUN / NOT BUILT** | needs live AWS (`phase15-16-status.md:23`) |

## Phase 15 and Phase 16 gate requirements (not yet met)

Copied from `docs/agent-runs/phase-17/spec-feasibility.md:23`:

- **Phase 15 gate:** at least one scale-out event and one scale-in event, synchronized timestamps, raw data preserved, costs stated, failures reported. **No scale-out or scale-in event has been shown.** No live experiment has run, and no file on disk records an ECS, EMR or Auto Scaling event. The only planned source is the Experiment D scale phase together with `scripts/evidence/collect-scale-window.sh`.
- **Phase 16 gate:** independent evaluation data, versioned benchmark and labels, facts separated from interpretation, negative results kept. Independence caveats are carried per item below: G2 and G4 use project-written expected values and questions.

## G1: entity resolution on the gold set

**DONE (exploratory).** Raw output: `RUN1/raw/evaluation-raw.txt` and `RUN2/raw/evaluation-raw.txt`. Derived tables: `RUN1/derived/summary.csv` and `summary.md`. Not covered by this run: the LLM adjudication path (NOT EVALUATED, below).

### Provenance

| Fact | Value | Source |
|---|---|---|
| Experiment and manifest | `phase16-er-gold`, `experiments/phase16-er-gold/manifest.txt`, sha256 `89153d37...` | `RUN1/run-record.json:3,12-13` |
| Human approval | `APPROVED-EXPERIMENT ... sha256=89153d37... env=local`, Decision ACCEPT | `docs/agent-runs/phase-16/human-gate.md:6,11` |
| Commit run / approved commit | `3403d111bdeb` / `1299c02eb321` | `RUN1/run-record.json:5-6`; same in `RUN2/run-record.json:5-6` |
| Dataset | `modules/entity-resolution/gold/review-queue-v2.csv`, sha256 `dab52323...` | `RUN1/run-record.json:18-20` |
| Environment, cost | local, no network, no AWS, no model provider; `maxCostUsd 0` | `RUN1/run-record.json:9-10,21-26` |
| Results use | `exploratory` | `RUN1/run-record.json:27`; `RUN2/run-record.json:27` |
| Status | `SUCCEEDED`, exit 0 (both runs) | `RUN1/run-record.json:31-32`; `RUN2/run-record.json:31-32` |
| Run time, run 1 | 37 s (14:52:03Z to 14:52:40Z) | `RUN1/run-record.json:29-30` |
| Run time, run 2 | 29 s (14:53:01Z to 14:53:30Z) | `RUN2/run-record.json:29-30` |

### Base and split

| Fact | Value | Source |
|---|---|---|
| Gold rows | 306 labeled: 142 same, 37 different, 127 unsure | `RUN1/raw/evaluation-raw.txt:7` |
| Usable pairs | 179 (127 unsure excluded) | `RUN1/derived/summary.md:42` |
| Split | seed 20261121, 50/50 clustered: DEV 86, TEST 93 | `RUN1/raw/evaluation-raw.txt:8` |
| Thresholds | chosen on DEV only: accept 0.75, review 0.55 (configured 0.85, 0.55) | `RUN1/raw/evaluation-raw.txt:9` |
| `different` pairs in TEST | 18: 13 researcher, 5 work | `RUN1/raw/evaluation-raw.txt:12,58`; `RUN1/derived/summary.md:42` |

### TEST (held-out) headline (decision level)

**Label required by the Phase 11b gate:** these decision-level rows include direct policy calls for labeled pairs the pipeline never decided (work: 5 such pairs; researcher: 0; `RUN1/raw/evaluation-raw.txt:53,99`). The shipped clusters are described by the cluster-level section below (`docs/agent-runs/phase-11b/human-gate.md:182`).

Copied from `RUN1/derived/summary.csv` (line in the first column) and its raw line. Views: **decided** leaves unresolved and conflict out; **strict** counts them as different; **lenient** counts them as same (`RUN1/raw/evaluation-raw.txt:15-17`). Coverage is printed for the decided view only.

| csv line | kind | basis | view | rows | units | precision [interval] | recall [interval] | F1 | coverage | raw line |
|---|---|---|---|---|---|---|---|---|---|---|
| 2 | researcher | rows | decided | 67 | 64 | 1.000 [0.912, 1.000] | 0.976 [0.874, 0.996] | 0.988 | 0.806 | 15 |
| 3 | researcher | rows | strict | 67 | 64 | 1.000 [0.912, 1.000] | 0.741 [0.611, 0.839] | 0.851 | | 16 |
| 4 | researcher | rows | lenient | 67 | 64 | 1.000 [0.932, 1.000] | 0.981 [0.902, 0.997] | 0.991 | | 17 |
| 5 | researcher | units | decided | 64 | 64 | 1.000 [0.908, 1.000] | 0.974 [0.868, 0.995] | 0.987 | 0.813 | 22 |
| 6 | researcher | units | strict | 64 | 64 | 1.000 [0.908, 1.000] | 0.745 [0.611, 0.845] | 0.854 | | 23 |
| 7 | researcher | units | lenient | 64 | 64 | 1.000 [0.929, 1.000] | 0.980 [0.897, 0.997] | 0.990 | | 24 |
| 9 | work | rows | decided | 26 | 17 | 1.000 [0.646, 1.000] | 0.778 [0.453, 0.937] | 0.875 | 0.538 | 61 |
| 10 | work | rows | strict | 26 | 17 | 1.000 [0.646, 1.000] | 0.333 [0.172, 0.546] | 0.500 | | 62 |
| 11 | work | rows | lenient | 26 | 17 | 1.000 [0.832, 1.000] | 0.905 [0.711, 0.973] | 0.950 | | 63 |
| 12 | work | units | decided | 17 | 17 | 1.000 [0.646, 1.000] | 0.875 [0.529, 0.978] | 0.933 | 0.765 | 68 |
| 13 | work | units | strict | 17 | 17 | 1.000 [0.646, 1.000] | 0.583 [0.320, 0.807] | 0.737 | | 69 |
| 14 | work | units | lenient | 17 | 17 | 1.000 [0.741, 1.000] | 0.917 [0.646, 0.985] | 0.957 | | 70 |
| 8, 15 | researcher, work | rows | llm_adjudicated | | | NOT EVALUATED | NOT EVALUATED | NOT EVALUATED | | 46, 92 |

### Cluster level (what the pipeline outputs)

The Phase 11b gate requires the CLUSTER LEVEL section to describe the shipped clusters, and the decision-level headline to be labeled as including direct policy calls for pairs the pipeline never decided (`docs/agent-runs/phase-11b/human-gate.md:182`).

| kind | TP / FP / FN / TN | rows: P, R, F1 | units: P, R, F1 | labeled pairs with no pipeline decision | raw lines |
|---|---|---|---|---|---|
| researcher | 40 / 0 / 14 / 13 | 1.000 [0.912, 1.000], 0.741 [0.611, 0.839], 0.851 | 1.000 [0.908, 1.000], 0.745 [0.611, 0.845], 0.854 | 0 | `RUN1/raw/evaluation-raw.txt:49-54` |
| work | 7 / 0 / 14 / 5 | 1.000 [0.646, 1.000], 0.333 [0.172, 0.546], 0.500 | 1.000 [0.646, 1.000], 0.583 [0.320, 0.807], 0.737 | 5 (scored by a direct policy call in the decision-level rows above) | `RUN1/raw/evaluation-raw.txt:95-101` |

The clusters are the pipeline output at the configured thresholds; DEV re-thresholding does not apply to this section (`RUN1/raw/evaluation-raw.txt:56,102`).

### DEV and consistency check

| part | view | P | R | F1 | coverage | source |
|---|---|---|---|---|---|---|
| dev (researcher, rows) | strict at chosen thresholds | 0.917 | 0.917 | 0.917 | 0.950 | `RUN1/derived/summary.csv:16`; raw line 129 |
| test-grid (researcher, rows) | strict at chosen thresholds | 1.000 | 0.741 | 0.851 | 0.806 | `RUN1/derived/summary.csv:17`; raw line 191 |

The evaluator prints DEV only for researchers and only in the strict view (`experiments/README.md:76`). The test-grid row is a consistency check against `summary.csv:3`, not a second headline (`RUN1/derived/summary.md:17`).

### Reruns

- The derived tables are byte-identical: `diff -r` of `derived/` exits 0, and `cmp` of `summary.csv` and of `summary.md` each exit 0 (`docs/agent-runs/phase-16/er-gold-runs/run-comparison.txt:4-9`).
- Raw: `evaluation-stderr.txt`, `exit-status.txt` and `input-check.txt` are identical (`run-comparison.txt:17-22`). `evaluation-raw.txt` differs only at line 384, the sbt `Total time` line (8 s at 8:52:38 AM against 9 s at 8:53:27 AM) (`run-comparison.txt:11-16`). `provenance.json` differs only at lines 4, 7 and 39 (`runId`, `startedAtUtc`, `outputLocation`) (`run-comparison.txt:23-36`).

### Difference from Phase 5, and why

| Measure (TEST, researcher, rows) | Phase 5 | Phase 11b | Phase 16 |
|---|---|---|---|
| same -> accepted / conflict | 45 / 8 (`phase-05/evaluation-raw.txt:16`) | 40 / 13 (`phase-11b/evaluation-raw-11b.txt:18`) | 40 / 13 (`RUN1/raw/evaluation-raw.txt:12`) |
| decided P, R, F1 | 1.000, 0.978, 0.989 (`phase-05/evaluation-raw.txt:19`) | 1.000, 0.976, 0.988 (`evaluation-raw-11b.txt:21`) | 1.000, 0.976, 0.988 (raw :15) |
| strict R, F1 | 0.833, 0.909 (`phase-05/evaluation-raw.txt:20`) | 0.741, 0.851 (`evaluation-raw-11b.txt:22`) | 0.741, 0.851 (raw :16) |

(`phase-05/...` and `phase-11b/...` are under `docs/agent-runs/`.)

- Cause: commit `caca4c2` (Phase 11b repair ER-2). It is the only commit after the Phase 5 commit `0969b83` that touches ER main code. It demotes accepted drafts whose endpoints end in different clusters after a component split to `conflict` (`docs/agent-runs/phase-16/er-gold-diagnosis.md:13-14`).
- Phase 11b measured the same shift and the human accepted it (`docs/agent-runs/phase-11b/human-gate.md:70,167,178`). Phase 16 reproduces Phase 11b; it is not a new regression (`er-gold-diagnosis.md:9,15`).
- Inputs, split, thresholds and evaluator arguments were ruled out (`er-gold-diagnosis.md:18-19`).
- **Compare Phase 16 against the Phase 11b re-baseline, not against Phase 5.** Per the Phase 11b gate, any reported ER accuracy cites both `docs/agent-runs/phase-05/evaluation-raw.txt` and `docs/agent-runs/phase-11b/evaluation-raw-11b.txt` (`phase-11b/human-gate.md:182`).
- Open: the 5th demoted pair ID and the violation that split each component are not determined; that needs an approved diagnostic run. Recommended option: not needed for the course deliverable (`docs/agent-runs/phase-17/needs-human.md:7`).

### Caveats (carried as found)

- 127 of 306 rows are `unsure` and excluded, so the metrics describe only the 179 usable pairs. The unsure rows are probably the harder cases; that is a hypothesis, not measured (`RUN1/derived/summary.md:42`).
- TEST has 93 pairs, only 18 labeled `different`, so the intervals are wide (`RUN1/derived/summary.md:42`). Precision 1.000 rests on 13 researcher and 5 work `different` rows (`docs/agent-runs/phase-05/human-gate.md:181`).
- The queue is stratified, not a population sample; weights and thresholds are PROVISIONAL; the LLM adjudication path is NOT EVALUATED (`RUN1/derived/summary.md:38`; `RUN1/raw/evaluation-raw.txt:48`).
- **Exploratory, not reported.** Both manifests say `results_use: exploratory` (`RUN1/run-record.json:27`). Using these as reported results needs `results_use: reported` plus a human gate line `CONDITIONS-CLEARED <manifest> sha256=<hex>` recording the decision on the ER and graph build condition (`experiments/README.md:64-67`). That condition is now Phase 11b condition 2, which replaces Phase 11 condition 2: no live ER or graph build is used for reported results until N2 is fixed with a test and decision 3 is made (`docs/agent-runs/phase-11b/human-gate.md:181`). No such line exists: **PENDING** (owner: the human).
- Phase 11b condition 9 is open: decision 8 (what "217 labeled pairs" referred to) is to be answered before the next ER evaluation (`docs/agent-runs/phase-11b/human-gate.md:192`; the count discrepancy is at `:64`). This evaluation ran with it still open: **PENDING** (owner: the human).

## G2: graph correctness on the hand-checkable fixture

**DONE (exploratory): one successful run, 82 of 82 checks MATCH. The byte-identical second run is still open.**

- Directory: `experiments/phase16-graph-fixture/` (runner `run-graph-fixture.sh`, comparator `compare-graph.sh`, `expected.tsv`, `derivation.md`).
- Run record: `RUN_G2 = docs/agent-runs/phase-16/graph-fixture-runs/run2-SUCCEEDED-phase16-graph-fixture-20261129T035424Z-81f1d9efee76/` (attempt 2 of the approved run; env local; commit `81f1d9efee76`, approved commit `94cc5d77ee47`; status SUCCEEDED, exit 0; `resultsUse: exploratory`; `RUN_G2/run-record.json:5-6,27,31-32`). Raw output: `RUN_G2/raw/`.
- Result: MATCH 82, and no other row (`RUN_G2/derived/summary.md:7-15`). The checks are 52 counter, 13 edge and 17 node on one synthetic fixture (`RUN_G2/derived/summary.md:21`).
- Duration: `graph-fixture-runs/README.txt:8` states 456 s. `run-record.json:29-30` gives start 03:54:25Z and end 04:01:51Z, which subtract to 446 s. The two do not agree; the 10 s difference is unexplained (owner: experiment-engineer).
- Other attempts, filed and not discarded (`docs/agent-runs/phase-16/graph-fixture-runs/README.txt:6-10`): attempt 1 FAILED at the fixture writer, exit 1, because Git Bash path conversion mangled the sbt command; attempt 3 TIMED OUT at the 45-minute limit, exit 124, no derived tables; attempt 4 FAILED, exit 1, 212 s, JVM abort for insufficient memory (paging file too small, DOS error 1455), no derived tables. Directory names run1 to run4 are copy order, not the attempt counter (same file, line 6).
- Open: the byte-identical second run (as done for G1) has not been made. Nothing in this section is a repeated result.
- Self-test (test evidence, not a result): `experiments/phase16-graph-fixture/selftest/comparator-selftest-2026-11-28.txt`.
- Caveat: the expected values are hand-derived by the same project, and `derivation.md` discloses that the spark tests were read first. A full MATCH shows only that the pipeline reproduces them on one small synthetic fixture. It does not show correctness at scale, on real data, or that the derivation is free of error (`RUN_G2/derived/summary.md:20-24`). Results are exploratory, not reported.
- Not covered: the rest of the G2 definition (sampled provenance audit and graph-wide referential-integrity, duplicate and orphan rates on a real graph; `spec-feasibility.md:16`) has no experiment.
- To repeat it: a fresh `APPROVED-EXPERIMENT` hash if the manifest pin changed (`graph-fixture-runs/README.txt:4`), then the approval sequence (`experiments/README.md:54-62`).

## Experiment A: Hadoop and Spark baseline

**Local-mode substitute: BUILT NOT RUN. No result exists.**

- Directory: `experiments/phase15-a-local-baseline/` (runner `run-local-baseline.sh`, collector `collect-local-baseline.sh`, `inputs.sha256`). The manifest is `approval: draft`, `results_use: exploratory` (`manifest.txt:69,82`).
- What it would measure: per-stage status, exit status and wall time, Hadoop project counters, ER output line counts, Spark counters and table row counts, and every reject counter. It would run the unchanged `LocalPipeline`, `LocalEr` and Spark `Main --local` on the pinned 50-file corpus (`manifest.txt:14-16,49-53`).
- Collector self-test (test evidence on synthetic input, not a result): PASS, 25 checks (`experiments/phase15-a-local-baseline/selftest/collector-selftest-2026-11-28.txt:29`).
- Caveats copied from the manifest:
  - It is NOT EMR. It gives no evidence about cluster throughput, node counts, scaling or cost, and must not be reported as the EMR baseline (`manifest.txt:8-13`).
  - It records no MapReduce task, spill or shuffle counters, no Spark stage, task or shuffle metrics, and no per-job wall time (`manifest.txt:54-59`).
  - One machine and one repetition. The orcid file is synthetic and the thresholds are PROVISIONAL. Phase 11b condition 2 applies (`manifest.txt:60-62`).

**EMR minimum-capacity baseline: NOT RUN / NOT BUILT.**

- The bounded EMR steps file `scripts/reproduce/steps/bounded-emr-steps.json` still holds 14 `{{UNVERIFIED_...}}` placeholders, and `run-bounded-pipeline.sh` refuses it before any AWS call (`scripts/reproduce/steps/README.md:6-11`).
- Blockers B1-B6 (`steps/README.md:15-22`): B1 the Spark job jar has no `Main-Class` (build-engineer). B2 there is no cluster-mode Hadoop driver (hadoop-engineer). B3 there is no ER job jar or cluster driver (entity-resolution-engineer, build-engineer). B4 the Hadoop output paths are unknown before the run (hadoop-engineer). B5 the raw inputs in S3 are UNVERIFIED (dataset-engineer). B6 the EMR EC2 role has no `s3:DeleteObject` (infra-engineer, human).
- The Sunday runbook allows only step 0 (`aws emr describe-release-label`, run by the human). Steps 1 and later are BLOCKED: "The EMR run cannot happen on Sunday unless B1-B6 are closed" (`docs/runbook-sunday.md:36-44`).

## Experiment B: Hadoop and Spark burst

**NOT RUN / NOT BUILT.** Reason (`spec-feasibility.md:34`): it needs EMR scaling. The EMR proposal fixes max = core, so managed scaling cannot add nodes. The EMR baseline is also blocked (B1-B6 above).

## Experiment C: embedding backlog

**NOT RUN / NOT BUILT.** Reason (`spec-feasibility.md:35`): by design there is no SQS queue, embedding worker or DLQ (`infra/terraform/main.tf:17-20`). Embedding runs inside the loader (`Embedders.scala:523`). This is a design limitation: the components to observe do not exist.

## Experiment D and G5: query load and elasticity

**BUILT NOT RUN. No result exists.** Experiment D is run by the human against the dev ALB, never by an agent (`load-tests/experiment-d/manifest.txt:3-6`). The manifest is `approval: draft`, `environment: dev` (`manifest.txt:71-72`).

- Pieces: runner `load-tests/experiment-d/run-load-d.sh`, collector `collect-load-d.sh` (`manifest.txt:74-77`), AWS-side collector `scripts/evidence/collect-scale-window.sh` (human-run).
- What it would measure:
  - Query phase: p50/p95/p99 latency per level (ok and all responses), completed requests/s, error rate by class, UTC windows.
  - Scale phase: client-side sent/ok per UTC minute, and the phase windows that the `scripts/evidence` collectors use for ECS task counts and ALB `RequestCountPerTarget` (`manifest.txt:49-53`).
  - Output files when run: `<run dir>/derived/summary.tsv`, `errors.tsv`, `scale-summary.tsv` and `scale-per-minute.tsv` (`load-tests/README.md:85`).
- Self-tests (test evidence on stubs, not results):
  - The load-test self-test r2 has 162 passed, 0 failed (`load-tests/experiment-d/selftest/selftest-load-d-2026-11-28-r2.txt:187`). It ran against `run-load-d.sh` sha256 `91615b13…` (equal to the manifest `script_sha256`) and `manifest.txt` sha256 `a5129408…` (`selftest-load-d-2026-11-28-r2.txt:12`, `:14`; `manifest.txt:75`). It supersedes the earlier r2 output, which recorded 161 passed, and the first file, which recorded 142 passed (`selftest-load-d-2026-11-28-r2.txt:10-11`; `selftest-load-d-2026-11-28.txt:176`).
  - The scale-window collector self-test has 16 passed, 0 failed (`docs/agent-runs/phase-17/logs/scale-window-selftest/verify-transcript.txt:28`).
- Caveats and deviations known before any run:
  - Only concurrency levels 1 and 10 are planned, with 6 and 20 requests. The spec asks for at least four levels. The 25 and 50 levels were dropped under the human's cost decision, so no result at 25 or 50 will exist (`manifest.txt:22-28`; `load-tests/README.md:108`).
  - The cost cap of 7.81 USD is an INFERRED worst case from list prices recalled from memory (`manifest.txt:54-61`, `:86`). It is not a measured cost.
  - The served graph run ID is recorded but not verified against the service: UNVERIFIED (`manifest.txt:19-20`).
  - Neptune latency, DynamoDB throttles, vector-query latency, LLM latency, CPU and memory are in the spec's metric list (`spec-feasibility.md:12`), but this manifest's collector does not collect them (`manifest.txt:49-53`).
- Sunday preconditions: the A8(b) graph staging path (`scripts/reproduce/stage-local-graph-run.sh`, run by the human and offline itself; `stage-local-graph-run.sh:6-10`) and the A9 self-signed TLS path (`scripts/deploy/make-selfsigned-cert.sh`, human only; `make-selfsigned-cert.sh:6-19`). Neither script has been run against `dev` (`docs/runbook-sunday.md:5`).
- **Fallback (d), at Sunday 12:00 local time:** if the graph is not loaded and `/readyz` is not 200, the live window is skipped, and Experiment D and G5 are reported here as NOT RUN (`docs/runbook-sunday.md:34`).
- G5 recovery time: **NOT RUN / NOT BUILT**. No failure is injected into a running system, so no source exists (Exp F below).
- Phase 15 gate: **no scale-out or scale-in event has been shown** (see "Phase 15 and Phase 16 gate requirements" above).

## Experiment E: retrieval modes

**NOT RUN / NOT BUILT.** Reason (`spec-feasibility.md:36`): there is no graph-only / vector-only / fused mode switch, and no labelled ranking set. Building them is new module work in `modules/rag`, not an experiment harness (`spec-feasibility.md:41`).

## Experiment F: failure and recovery

**Behaviour evidence on fakes: BUILT NOT RUN. No result exists.**

- Directory: `experiments/phase15-f-failure-behaviour/` (runner `run-failure-behaviour.sh`, collector `collect-failure-behaviour.sh`, mapping `behaviours.tsv`). The manifest is `approval: draft`, `results_use: exploratory` (`manifest.txt:46,59`).
- What it would measure: pass/fail per test, and a verdict per behaviour, for 31 mapped tests in 10 behaviours: store retry, retrieval retry, backoff and deadline, circuit breaker, idempotency, timeout, downstream failure, load shedding, loader rerun and loader stage failure (`manifest.txt:15-23,33-36`).
- Collector self-test (test evidence on copied log blocks, not a result): PASS, 17 checks (`experiments/phase15-f-failure-behaviour/selftest/collector-selftest-2026-11-28.txt:22`).
- Caveats: passing tests show behaviour against fakes, not the deployed system under real AWS faults or load. The test-to-behaviour mapping was written by experiment-engineer. The sbt wall time it records is NOT a recovery time (`manifest.txt:33-39`).

**Dead-letter behaviour, recovery time, and a failure in the deployed system: NOT RUN / NOT BUILT.** Reason (`manifest.txt:11-14`; `spec-feasibility.md:37`): no SQS queue, worker or DLQ exists. Nothing is injected into a running system. A safe failure on the deployed service has not been designed or approved.

## G3: retrieval metrics

**NOT RUN / NOT BUILT.** Reason (`spec-feasibility.md:38`): there is no recall@K, MRR or nDCG code, and the 18-question benchmark has no ranked relevance labels. There is no mode switch either (see Exp E).

## G4: answer quality

**Fake-backed benchmark: BUILT NOT RUN. No result exists.**

- Directory: `experiments/phase16-g4-answer-benchmark/` (runner `run-answer-benchmark.sh`, collector `collect-answer-benchmark.sh`). The manifest is `approval: draft`, `results_use: exploratory` (`manifest.txt:49,62`).
- What it would measure: claim-support rate, contradiction count, expected-fact rate, abstention outcomes and per-question test results. It would run the unchanged `CollabBenchmarkSpec` on `collab-benchmark-v1.json` (18 questions: 13 answered, 5 abstained) (`manifest.txt:21-26,33-37`).
- Collector self-test (test evidence on a copied log block, not a result): PASS, 24 checks (`experiments/phase16-g4-answer-benchmark/selftest/collector-selftest-2026-11-28.txt:29`). The counts it prints (for example 161 claims) come from the copied input that the self-test checks against. They are not G4 results.
- Caveats copied from the manifest:
  - It uses FakeLlm and fake stores on synthetic fixture data. It measures the pipeline and the claim verifier, NOT the answer quality of any language model. A high claim-support rate is expected by construction (`manifest.txt:8-14`).
  - The questions and expected facts were written by this project against its own fixture: an independence threat (`manifest.txt:15-17`).
  - 18 questions, no intervals (`manifest.txt:41-42`).

**Model answer quality and human ratings: NOT RUN / NOT BUILT.** Reason (`spec-feasibility.md:39`; `manifest.txt:12-14`): a live-model run needs a model-provider call, which is excluded in this window, and no human rated any answer.

## G6: agentic factory statistics

**DONE (draft, partial coverage, unreviewed).** `docs/factory-statistics.md` was computed read-only at `c14a61f`. It covers Phases 0-13 and 11b only and has not been reviewed (`docs/factory-statistics.md:3-4,17-18`). Phases 13b, 16 and 17 are not counted. A reviewed recomputation that adds them does not exist.

## G7: reproducibility

- **Clean-checkout build (Windows): DONE.** A default Git for Windows clone (`core.autocrlf=true`) of `ba29d1f` passed every gate of `scripts/check.sh`, including `sbt check`: 2,183 tests succeeded, 0 failed, 2 canceled, 7 ignored, 4 pending; `==> RESULT PASS every gate passed`, rc=0 (`docs/agent-runs/phase-17/fresh-clone-rehearsal.md`, "Result" and line 21; `docs/agent-runs/phase-17/logs/fresh-clone-check.log` lines 6511-6513). Limits: the caches were warm, so the first-download path was not exercised. Linux, macOS and the CI runner are **UNVERIFIED** (same file, "Limits").
- Further build evidence: a full `sbt check` succeeded on 2026-11-27, `[success] Total time: 1215 s` (`docs/agent-runs/phase-16/logs/sbt-check-run01-bx4vppgc4.log:6415`).
- **Bounded pipeline replay: NOT RUN / NOT BUILT.** The EMR steps are blocked by B1-B6 (see Exp A).
- **Deployment from the approved plan: PARTLY RUN in the 2026-11-30 live window.** The human applied the plans and the services deployed; the Neptune load succeeded (loader exit 0, 12,153 rows, 0 rejected, ledger-verified, nine attempts). `/readyz`, a real query and smoke are NOT RUN (`docs/agent-runs/phase-17/live-evidence.md`). `reports/deployments/` still holds only `.gitkeep`. The stack was torn down after the recording.
- **Regeneration of reported tables and plots: NOT RUN.** The G1 derived tables were re-derived byte-identically across two runs (`docs/agent-runs/phase-16/er-gold-runs/run-comparison.txt:4-9`). No other reported table exists yet, and no plot exists.
