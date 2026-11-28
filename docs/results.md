# ScholarChain results (Phase 17, DRAFT)

Status: DRAFT, written by documentation-engineer on 2026-11-28 from filed evidence only. Not reviewed. Every number cites the file and line it is copied from. Nothing here is estimated. Items with no evidence yet are marked **PENDING** (what fills them, and from where) or **Not run**.

Abbreviations used for the two filed er-gold run directories:

- `RUN1` = `docs/agent-runs/phase-16/er-gold-runs/phase16-er-gold-20261128T145203Z-3403d111bdeb/`
- `RUN2` = `docs/agent-runs/phase-16/er-gold-runs/phase16-er-gold-20261128T145301Z-3403d111bdeb/`

## Status at a glance

| Item | Status | Source |
|---|---|---|
| G1 entity resolution (gold set, local) | **done, exploratory** | `RUN1`, `RUN2`; `docs/agent-runs/phase-16/human-gate.md:6` |
| G2 graph correctness (fixture, local) | **PENDING** | `experiments/phase16-graph-fixture/manifest.txt:50` (`approval: draft`) |
| Exp D / G5 query load and elasticity (dev) | **PENDING** (Sunday window) | `load-tests/experiment-d/manifest.txt:66` (`approval: draft`) |
| G6 agentic factory statistics | **PENDING** (draft exists, unreviewed) | `docs/factory-statistics.md:3` |
| G7 reproducibility (fresh clone) | **PENDING** (Monday) | `docs/agent-runs/phase-13b/human-gate.md:12` |
| Exp A, B, C, E, F; G3, G4 | **Not run** (not built) | `docs/agent-runs/phase-17/phase15-16-status.md:11-20` |

## G1: entity resolution on the gold set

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

The evaluator prints DEV only for researchers and only in the strict view (`experiments/README.md:65`). The test-grid row is a consistency check against `summary.csv:3`, not a second headline (`RUN1/derived/summary.md:17`).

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
- **Exploratory, not reported.** Both manifests say `results_use: exploratory` (`RUN1/run-record.json:27`). Using these as reported results needs `results_use: reported` plus a human gate line `CONDITIONS-CLEARED <manifest> sha256=<hex>` recording the decision on the ER and graph build condition (`experiments/README.md:53-56`). That condition is now Phase 11b condition 2, which replaces Phase 11 condition 2: no live ER or graph build is used for reported results until N2 is fixed with a test and decision 3 is made (`docs/agent-runs/phase-11b/human-gate.md:181`). No such line exists: **PENDING** (owner: the human).
- Phase 11b condition 9 is open: decision 8 (what "217 labeled pairs" referred to) is to be answered before the next ER evaluation (`docs/agent-runs/phase-11b/human-gate.md:192`; the count discrepancy is at `:64`). This evaluation ran with it still open: **PENDING** (owner: the human).

## G2: graph correctness on the hand-checkable fixture

**PENDING.** Built and offline-tested, not run (`docs/agent-runs/phase-17/phase15-16-status.md:18`). Fills from: the run directory of `scripts/experiment/run-experiment.sh local experiments/phase16-graph-fixture/manifest.txt ...`, file `derived/summary.md` (MATCH / MISMATCH / MISSING / UNEXPECTED / NOT_COMPARED over 82 checks; `experiments/phase16-graph-fixture/manifest.txt:28-32,37`). Needs: commit of the Phase 17 task 2 files, then the approval sequence (`experiments/README.md:43-51`; `needs-human.md:24`). Caveat to carry: the expected values are hand-derived by the same project (`manifest.txt:33-44`).

## Experiment D and G5: query load and elasticity

**PENDING** (Sunday window; see `docs/runbook-sunday.md`). Fills from:

- query phase (only if the Sunday A8 branch keeps it; see `docs/runbook-sunday.md` A8): `load-tests/experiment-d/runs/<run id>/derived/summary.tsv` and `errors.tsv` (p50/p95/p99 per level, error rate by class; `load-tests/README.md:84`). The human runs the collector with its default output, `<run dir>/derived` (`load-tests/experiment-d/collect-load-d.sh:5-7`);
- scale phase, client side: `<run dir>/derived/scale-summary.tsv`, `scale-per-minute.tsv` (`load-tests/README.md:84`);
- scale phase, AWS side: the `collect-scale-window.sh` output directory (`raw/autoscaling-scaling-activities.json`, `raw/cloudwatch-metric-data.json`, `raw/cloudwatch-alarm-history.json`; `scripts/evidence/collect-scale-window.sh`, header section "AWS calls").

Known deviations before the run: only concurrency levels 1 and 10, with 6 and 20 requests; there will be no result at 25 or 50 (`load-tests/README.md:107`; `phase15-16-status.md:14`). Offline self-tests (test evidence, not results): the load-test self-test, 127 passed (`load-tests/experiment-d/selftest/selftest-load-d-2026-11-28.txt:27`); the scale-window collector self-test, 16 passed, 0 failed (`docs/agent-runs/phase-17/logs/scale-window-selftest/verify-transcript.txt:28`). Recovery time (G5) has no source, because Exp F is not built (`phase15-16-status.md:21`).

## G6: agentic factory statistics

**PENDING.** A draft exists, `docs/factory-statistics.md`: computed read-only at `c14a61f`, covers Phases 0-13 and 11b only, not reviewed (`docs/factory-statistics.md:3-4,17-18`). Fills from: a reviewed recomputation that adds Phases 13b, 16 and 17.

## G7: reproducibility

- Partial evidence: a full `sbt check` succeeded on 2026-11-27, `[success] Total time: 1215 s` (`docs/agent-runs/phase-16/logs/sbt-check-run01-bx4vppgc4.log:6415`).
- **PENDING:** the fresh-clone build, which is the clean-clone proof for CC-1 ("the fresh-clone build on Monday", `docs/agent-runs/phase-13b/human-gate.md:12`; `phase15-16-status.md:23`). Fills from: the Phase 17 fresh-clone rehearsal record (path not yet bound).
- Pipeline replay and deployment need live AWS: **PENDING** / Not run (`phase15-16-status.md:23`).

## Not run (limitations)

Per the recommended option in `docs/agent-runs/phase-17/needs-human.md:22`: these have no runner, manifest, collector or self-test, and are reported as not run.

| Item | Why | Source |
|---|---|---|
| Exp A: Hadoop and Spark baseline | not built as an experiment; needs EMR and a human cost approval | `phase15-16-status.md:11` |
| Exp B: Hadoop and Spark burst | not built; the EMR proposal sets max = core, so managed scaling cannot add nodes | `phase15-16-status.md:12` |
| Exp C: embedding backlog | not built; needs live AWS | `phase15-16-status.md:13` |
| Exp E: retrieval modes | not built; needs Neptune and S3 Vectors | `phase15-16-status.md:15` |
| Exp F: failure and recovery | not built; needs live AWS | `phase15-16-status.md:16` |
| G3: retrieval metrics | not built; only an 18-question fake-model benchmark exists | `phase15-16-status.md:19` |
| G4: answer quality | not built; needs a live LLM, AWS and human ratings | `phase15-16-status.md:20` |

The definitions of Exp A-F and G1-G7 are in the human's course specification, outside the repository (`phase15-16-status.md:5`).
