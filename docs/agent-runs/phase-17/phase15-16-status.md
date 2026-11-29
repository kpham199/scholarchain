# Phase 15 experiments A-F and Phase 16 evaluation groups 1-7: status (Phase 17 task 3)

Filed by the orchestrator (Claude Code main session) on 2026-11-28, from a read-only survey of the repository at HEAD `ba29d1f` plus the uncommitted Phase 17 work, and from the self-test runs listed below.

Definitions: no file in the repository lists experiments A-F or groups 1-7. The only full definitions are in the human's course specification, which is outside the repository (`C:\Users\<user>\course-spec.md`: Phase 15 lines 1935-1958, Phase 16 lines 2008-2047). Inside the repository, only groups 1 and 2 (`experiments/README.md:7-10`), Experiment D (`load-tests/README.md:9-11`, `load-tests/experiment-d/manifest.txt`) and group 6 (`docs/factory-statistics.md:15-17`, which defines it itself) are written down.

**Update (orchestrator, 2026-11-28 evening):** the rows for Exp A, Exp F and G4 below are superseded. Each now has a local, offline, draft build (runner, `approval: draft` manifest, collector, saved collector self-test), and none has been run:
- `experiments/phase15-a-local-baseline/`: a local-mode substitute, not EMR.
- `experiments/phase15-f-failure-behaviour/`: behaviour tests only; no DLQ, no recovery time.
- `experiments/phase16-g4-answer-benchmark/`: FakeLlm, so it tests mechanics only and gives no model quality.

The Experiment D self-test now has 161 or more cases (`-r2`). Current statuses and feasibility are in `docs/results.md` and `spec-feasibility.md`.

Status words: **built** (runner, manifest and collector exist); **offline-tested** (a saved, passing self-test exists); **needs live AWS**; **needs human approval**; **done** (run, with evidence); **not built**.

| Item | Definition | Runner | Manifest | Collector | Offline self-test (saved output) | Status |
|---|---|---|---|---|---|---|
| Exp A: Hadoop and Spark baseline | course-spec 1935-1937 | `scripts/reproduce/run-bounded-pipeline.sh` (a pipeline runner, not an experiment runner) | none (only the inactive `infra/terraform/environments/emr-proposal.tfvars.example`) | none | none | Not built as an experiment. Needs live AWS (EMR) and a human cost approval |
| Exp B: Hadoop and Spark burst | course-spec 1939-1942 | none | none | none | none | Not built. The EMR proposal sets max = core, so managed scaling cannot add nodes. Needs live AWS |
| Exp C: embedding backlog | course-spec 1944-1946 | none | none | none | none | Not built. Needs live AWS |
| Exp D: query load and elasticity | course-spec 1948-1950; `load-tests/experiment-d/manifest.txt` | `load-tests/experiment-d/run-load-d.sh` | `load-tests/experiment-d/manifest.txt` (`approval: draft`) | `load-tests/experiment-d/collect-load-d.sh`; `scripts/evidence/collect-scale-window.sh` (human-run) | `load-tests/experiment-d/selftest/selftest-load-d.sh`; `scripts/evidence/test-collect-scale-window.sh` (outputs: see "Experiment D self-tests" below) | Built. Needs human approval and the live Sunday window (the human applies `dev.experiment-d.tfvars.example`). Deviation: 2 concurrency levels (1 and 10) against the spec's 4 or more |
| Exp E: retrieval modes | course-spec 1952-1954 | none | none | none | none | Not built. Needs live AWS (Neptune, S3 Vectors) |
| Exp F: failure and recovery | course-spec 1956-1958 | none | none | none | none | Not built. Needs live AWS |
| G1: entity resolution | course-spec 2008-2009; `experiments/README.md:9` | `experiments/phase16-er-gold/run-er-eval.sh` | `experiments/phase16-er-gold/manifest.txt` (human-approved, `approved_commit 1299c02`) | `experiments/phase16-er-gold/collect-er-eval.sh` | `experiments/phase16-er-gold/test-collect-er-eval.sh` (`selftest/collector-selftest-2026-11-28.txt`: PASS, 9 checks) | **Done** (local, exploratory): `docs/agent-runs/phase-16/er-gold-runs/` (2 runs, byte-identical derived tables); diagnosis `docs/agent-runs/phase-16/er-gold-diagnosis.md` |
| G2: graph correctness | course-spec 2011-2012; `experiments/README.md:10` | `experiments/phase16-graph-fixture/run-graph-fixture.sh` | `experiments/phase16-graph-fixture/manifest.txt` (`approval: draft`) | `experiments/phase16-graph-fixture/compare-graph.sh` | `experiments/phase16-graph-fixture/test-compare-graph.sh` (`selftest/comparator-selftest-2026-11-28.txt`) | Built, offline-tested (review fixes in Phase 17 task 2). Local only, no AWS. Needs commit and human approval. Not run |
| G3: retrieval metrics | course-spec 2014-2020 | none | none | none | none (only the 18-question fake-model benchmark in `modules/rag/src/test/resources/benchmark/`) | Not built. Needs live AWS (same stores as Exp E) |
| G4: answer quality | course-spec 2022-2028 | none | none | none | none (only `CollabBenchmarkSpec` on a fake LLM) | Not built. Needs a live LLM and AWS, plus human ratings |
| G5: performance and elasticity | course-spec 2030-2031 | = Exp D | = Exp D | = Exp D | = Exp D | Same as Exp D. Recovery time has no source because Exp F is not built |
| G6: agentic factory | course-spec 2033-2041 | read-only computation | n/a | n/a | n/a | Draft `docs/factory-statistics.md` covers Phases 0-13 and 11b only, and is unreviewed |
| G7: reproducibility | course-spec 2043-2047 | `scripts/check.sh`, `scripts/reproduce/run-bounded-pipeline.sh`, `scripts/deploy/plan.sh`, `scripts/deploy/deploy.sh` | none | none | none | Partial: `sbt check` passed on 2026-11-27 (`docs/agent-runs/phase-16/logs/sbt-check-run01-bx4vppgc4.log`). Clean-clone proof pending (Phase 17 task 7; 13b gate condition 6). Pipeline replay and deploy need live AWS |

Shared runner: `scripts/experiment/run-experiment.sh` with `scripts/experiment/test-run-experiment.sh` (saved output `docs/agent-runs/phase-16/logs/selftest-new/verify.log`: 40/40 passed).

## Sunday live window

Only Experiment D (with G5) has an approved overlay and a built runner. All other live items (A, B, C, E, F, G3, G4) have no runner, manifest, collector or self-test. Building them is new feature work for experiment-engineer and infra-engineer (EMR, SQS, DLQ, retrieval and judge collectors), not a missing offline piece. No such work was started, and nothing live was enabled. See `needs-human.md`.

## Experiment D self-tests (offline, stubs only; test evidence, not results)

- Load runner and collector: `bash load-tests/experiment-d/selftest/selftest-load-d.sh` gives 127 passed, 0 failed, exit 0 (`load-tests/experiment-d/selftest/selftest-load-d-2026-11-28.txt`). The collector now validates every input before it creates the output directory (sha256 `7e41c490…`, equal to the manifest's `collector_sha256`; manifest sha256 `bdf391ad…`, `approval: draft`).
- Shared-runner dry-run: refused by design (`load-tests/experiment-d/selftest/run-experiment-dry-run-2026-11-28.txt`). Under D5, Experiment D is run by the human outside `run-experiment.sh` (`runner: human-alb`). That file names the hashes from before the collector fix.
- Scale-window evidence collector: `scripts/evidence/test-collect-scale-window.sh` setup / commands / verify gives 16 passed, 0 failed (`docs/agent-runs/phase-17/logs/scale-window-selftest/verify-transcript.txt`, at the committed collector `f10cff3a…`). infra-engineer is now adding alarm history, `--run-end` and an archive-handoff test. Their results will be filed here.
