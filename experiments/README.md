# ScholarChain experiments (Phase 16, groups that need no live service)

Owner: experiment-engineer (`docs/agents.md` section 2). Everything here runs locally, with no AWS,
no network, and no embedding or LLM provider. Every run goes through
`scripts/experiment/run-experiment.sh` (`docs/agents.md` section 7).

| Group | Directory | State |
|---|---|---|
| 1. Entity-resolution metrics from the gold set | `phase16-er-gold/` | scripts ready; dataset named as repo-file (gold CSV, sha256 `dab52323...`); manifest DRAFT, awaiting human approval; not run (skipped under human order 3: no human APPROVED-EXPERIMENT line) |
| 2. Graph correctness on the hand-checkable fixture | `phase16-graph-fixture/` | hook provided by spark-engineer (reviewed APPROVE WITH CONDITIONS); P2-1 path fix in the script; dataset named as repo-file (`PipelineFixture.scala`); manifest DRAFT, awaiting commit and human approval; not run |
| Phase 15 Exp A, LOCAL-MODE SUBSTITUTE (not EMR) | `phase15-a-local-baseline/` | scripts ready (Phase 17); unchanged Hadoop `LocalPipeline`, `LocalEr`, Spark `Main --local` on the pinned 50-file corpus; no task/shuffle counters (gap stated); corpus in `corpus.list`, all 105 `datasets/samples` files pinned (LocalEr hashes the directory); collector self-test 25/25 PASS; code-reviewer CHANGES-REQUIRED addressed, re-review pending; manifest DRAFT, awaiting commit, review and human approval; not run |
| Phase 16 G4 answer benchmark, FAKE-BACKED | `phase16-g4-answer-benchmark/` | scripts ready (Phase 17); unchanged `CollabBenchmarkSpec` on `collab-benchmark-v1.json` (FakeLlm, fake stores; not a model evaluation; no human ratings; project-written questions); collector self-test 24/24 PASS; re-review pending; manifest DRAFT, awaiting commit, review and human approval; not run |
| Phase 15 Exp F, behaviour evidence only | `phase15-f-failure-behaviour/` | scripts ready (Phase 17); unchanged retry, breaker, idempotency, timeout and loader-rerun specs, 31 mapped tests in 10 behaviours; no DLQ exists, no recovery time, nothing injected into a deployed system; collector self-test 17/17 PASS; re-review pending; manifest DRAFT, awaiting commit, review and human approval; not run |

## Files

`phase16-er-gold/`
- `manifest.txt`: runner manifest (DRAFT; dataset `dataset_type: repo-file` on `modules/entity-resolution/gold/review-queue-v2.csv`, pinned by sha256). Its comments record the hypothesis, dataset, parameters, repetitions, metrics and cost.
- `inputs.sha256`: pinned SHA-256 of the gold CSV, the queue meta and md, the ER config, and the Hadoop part files the evaluator reads.
- `run-er-eval.sh`: the experiment. It checks the pins, writes `raw/provenance.json`, runs the existing evaluator `scholarchain.er.eval.EvalRunner` with the Phase 5 arguments, and hashes and freezes `raw/`.
- `collect-er-eval.sh`: the derived tables (`derived/summary.csv`, `derived/summary.md`), built from `raw/evaluation-raw.txt` only.
- `test-collect-er-eval.sh`: offline self-test of `collect-er-eval.sh` on a temporary copy of the committed Phase 5 evaluator output; runs no evaluator, sbt, network or AWS.
- `selftest/`: saved, unmodified output of the collector self-test and of a `run-experiment.sh --dry-run` validation (2026-11-28); test evidence, not results.

`phase16-graph-fixture/`
- `manifest.txt`: runner manifest (DRAFT). Names `scholarchain.spark.FixtureWriter` and `scholarchain.spark.TableDumper`; dataset `dataset_type: repo-file` on `modules/spark/src/test/scala/PipelineFixture.scala` (the fixture definition), pinned by sha256.
- `expected.tsv`: hand-derived expected values (counters, edges, nodes per window).
- `derivation.md`: the step-by-step derivation of every value in `expected.tsv`, and the independence statement.
- `run-graph-fixture.sh`: the experiment. The owner's hook writes the fixture, the unchanged `scholarchain.spark.Main` runs on it, and the table dump follows. Every path handed to sbt is absolute and converted with `cygpath -m` when available (code-reviewer finding P2-1: the runner passes `{{RUN_DIR}}` as an MSYS `/c/...` path, MSYS does not convert it inside an sbt argument, and the Windows JVM would resolve it to `C:\c\...`, outside the run directory). A converted path containing whitespace is refused.
- `compare-graph.sh`: the derived tables (`derived/comparison.tsv`, `derived/summary.md`), built from `raw/` and `expected.tsv`. It pins the sha256 of `expected.tsv` (82 checks: 52 counter, 13 edge, 17 node) and restates the caveat in `summary.md`: the expected values are hand-derived by this project, so a full MATCH shows only that the pipeline reproduces them on one small synthetic fixture.
- `test-compare-graph.sh`: offline self-test of `compare-graph.sh` on synthetic raw files generated from `expected.tsv` in a temporary directory outside the repository; runs no pipeline, sbt, network or AWS.
- `selftest/`: saved, unmodified output of the comparator self-test and of a `run-experiment.sh --dry-run` validation (2026-11-28); test evidence, not results.

`phase15-a-local-baseline/`, `phase16-g4-answer-benchmark/`, `phase15-f-failure-behaviour/` (Phase 17, same layout as `phase16-er-gold/`)
- `manifest.txt`: runner manifest (DRAFT, `results_use: exploratory`), with the hypothesis, dataset, parameters, environment, repetitions, metrics, cost and caveats in its comments.
- `inputs.sha256`: pinned inputs; the experiment script refuses to run unless they match. For A and F this file is also the repo-file dataset; for G4 the dataset is the benchmark JSON. A also has `corpus.list` (the 50 Hadoop input files) and refuses a `datasets/samples` holding any unpinned file.
- `run-*.sh`: the experiment, started only by `scripts/experiment/run-experiment.sh`; writes `raw/` once, hashes and freezes it, then calls the collector. Failed and partial runs keep their raw output and are still collected.
- `collect-*.sh`: the derived tables, refusing raw files that no longer match `raw/SHA256SUMS`. A: `stages.csv`, `counters.csv`, `summary.md`. G4: `questions.csv`, `summary.csv`, `summary.md`. F: `tests.csv`, `behaviours.csv`, `summary.md` (F also reads `behaviours.tsv`, the fixed test-to-behaviour mapping).
- `test-collect-*.sh`: offline collector self-test (no sbt, network or AWS). A uses synthetic raw files in the captured shapes; G4 and F use copies of blocks of the committed log `docs/agent-runs/phase-17/logs/fresh-clone-check.log` (pinned by sha256) plus synthetic edits.
- `selftest/`: saved, unmodified output of the collector self-test and of a `run-experiment.sh --dry-run` validation (2026-11-28); test evidence, not results.

## Run directory layout (all groups)

The runner creates `<record dir>/<experiment_id>/<experiment_id>-<UTC stamp>-<commit12>/` and refuses an
existing directory. Inside it:
- `manifest.txt`, `run.log` and `run-record.json` are written by the runner (commit, tree state, manifest hash, times, exit status).
- `raw/` is written once by the experiment script, listed with hashes in `raw/SHA256SUMS`, and made read-only. A failed run keeps its raw logs and exits nonzero. Nothing is dropped or retried.
- `derived/` is written by the collector. The collector refuses raw files that no longer match `SHA256SUMS`. Rerunning it is a reproducibility check: it either confirms the tables are byte-identical or fails. It never overwrites. To check reproducibility into a fresh place, use `--out <new dir>` and `cmp`.

The default record directory `target/experiment-runs` is emptied by `sbt clean`. After a run, archive it
with `scripts/evidence/archive-evidence.sh`, or copy the run directory unchanged to
`experiments/<group>/runs/<run id>/` and commit it. Results are quoted only from a filed run directory.

## Approval sequence (per group)

1. Commit the group's files. The orchestrator commits on request.
2. Change `approval: draft` to `approval: human-approved`, and add `approved_commit: <the commit of step 1>`. Commit the manifest. (The group 2 class names are already set.) The runner requires every other committed path to be identical between `approved_commit` and HEAD, a clean tree, and, for a repo-file dataset, a committed and unmodified dataset file.
3. The human writes this line into a signed `docs/agent-runs/<phase>/human-gate.md` (exactly one `## Signature` section with a `Name:` line, exactly `Decision: ACCEPT`, and no `AWAITING HUMAN SIGNATURE` in it), then commits it:
   `APPROVED-EXPERIMENT experiments/<group>/manifest.txt sha256=<sha256 of the committed manifest> env=local`
4. experiment-engineer runs, from the repository root with a clean tree:
   `bash scripts/experiment/run-experiment.sh local experiments/<group>/manifest.txt --approved-sha256 <sha256> --approval-ref docs/agent-runs/<phase>/human-gate.md`
5. To re-derive tables later: `bash experiments/<group>/<collector> <run dir>`, with the collector `collect-er-eval.sh` (phase16-er-gold), `compare-graph.sh` (phase16-graph-fixture), `collect-local-baseline.sh` (phase15-a-local-baseline), `collect-answer-benchmark.sh` (phase16-g4-answer-benchmark) or `collect-failure-behaviour.sh` (phase15-f-failure-behaviour).

All five manifests say `results_use: exploratory`. Using the numbers as reported Phase 15 or 16 results needs
`results_use: reported` plus `conditions_ref`. That is a human gate line
`CONDITIONS-CLEARED <manifest> sha256=<hex>` recording the decision on Phase 11b condition 2, which replaced Phase 11 condition 2 (`docs/agent-runs/phase-11b/human-gate.md` line 181: N2 fixed with a test, and decision 3 made). The human
decides this.

## Independence rule: how each group meets it

### Group 1 (entity resolution)
- Gold labels: the human labeled all 306 rows on 2026-11-21 (`docs/agent-runs/phase-05/human-gate.md`, "Final state"). The model labels were superseded and are not used. The labelers did not see matcher scores, decisions or strata (Phase 5 leakage checks, `LeakageSpec`). The gold file is pinned by hash (`dab52323...`) and is read, never written.
- Usable base: 179 rows (142 same, 37 different). The 127 `unsure` rows are excluded by the evaluator (`GoldVerification.usable`). The run prints the counts, and `derived/summary.md` cites the raw line.
- Split and thresholds: the evaluator splits 50/50, clustered by work group, with the fixed seed 20261121 (dev 86 and test 93 in Phase 5). It chooses the researcher accept/review thresholds on the DEV part only (`Sensitivity.chooseOnDev(devR, ...)`). The TEST headline is computed once, at those thresholds. This experiment passes no threshold, seed, weight or split argument, and it changes nothing in `modules/**` or the config.
- DEV and TEST are reported as separate rows (`part` column). The TEST sensitivity grid is printed by the evaluator as analysis only. It is shown as `test-grid`, a consistency check, and it is never used to choose anything.
- Limits, carried as found: the evaluator prints DEV results only for researchers and only in the strict view. Work resolution has no tuned thresholds and no DEV view. The queue is stratified and was partly sampled using matcher state (Phase 5 gate, sampling-bias caveat), so the rates are not population estimates.

### Group 2 (graph)
- The fixture is a hand-written synthetic input defined in `PipelineFixture.scala` (shared by `PipelineSpec` and `FixtureWriter`). It was not drawn from or tuned on any pipeline output.
- `expected.tsv` is derived by hand from the fixture definition and the meaning of each measure (`derivation.md`). It is not read from any pipeline run. The derivation discloses that the spec's own hand-computed assertions were read first, and it lists where they overlap (they agree).
- There is no split and no parameter choice. The pipeline runs with the committed provisional configuration, pinned by hash.
- A disagreement is reported as MISMATCH. The expected file is never edited to make a run pass.

## Hook (group 2, owner spark-engineer): PROVIDED

Provided as `scholarchain.spark.FixtureWriter` and `scholarchain.spark.TableDumper` (Test scope, in
`modules/spark/src/test/scala/`, fixture in `PipelineFixture.scala`), reviewed by code-reviewer
(APPROVE WITH CONDITIONS). The original request, kept for the record: the fixture existed only as
code inside `PipelineSpec` (private `writeFixture`), so no input files existed for
`scholarchain.spark.Main`. Group 2 needed, in `modules/spark` (Test scope is enough):
1. A fixture writer main: `<class> --out <dir>`. It writes the default fixture (`FixtureOpts()`) as `<dir>/teams/{authorPaper,pair}`, `<dir>/ingest/{work,mention,venue,institution,link}` and `<dir>/er/{researcherCluster,workCluster,researcherDecision}` (the layout `Main` reads). It also writes `<dir>/labels.tsv` (`label<TAB>researcherId`, one line per person Ann, Bob, Cy, Dee, Eve, Fay, Gus1, Gus2, from the fixture's `canonical(who)`). Ideally `PipelineSpec` uses the same code, so there is one fixture.
2. Optional, for the edge and node checks: a table dumper main, `<class> --run <pipeline run dir> --out <file>`. It writes the lines `edge<TAB>window<TAB>a<TAB>b<TAB>jointPublicationCount<TAB>firstCollaborationYear<TAB>lastCollaborationYear` (from `edges_coauthored`) and `node<TAB>window<TAB>researcherId<TAB>c_r<TAB>coreness<TAB>componentSize` (from `researcher_metrics`). Without it, the 30 edge and node checks (13 edges, 17 nodes) are reported NOT_COMPARED.
