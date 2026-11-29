# Phase 15/16 definitions and offline feasibility (Phase 17 follow-up, task 3)

Filed by the orchestrator (Claude Code main session) on 2026-11-28. Source: the human's course specification, which is outside the repository. The human named `C:\Users\<user>\spec-phase15-17.pdf`; no such file exists. The same content is in `C:\Users\<user>\course-spec.md`, which is what was read: Phase 15 at lines 1920-1989, Phase 16 at 1991-2059, Phase 17 at 2061-2112, required deliverables at 2679-2704, rubric at 2945-2964. The feasibility column comes from a read-only repository survey (file:line evidence below). No sbt, AWS or model call was made.

## Definitions (verbatim from the spec, lines 1935-1958 and 2008-2047)

| Item | Definition |
|---|---|
| Exp A | Hadoop and Spark baseline. Run the bounded corpus at minimum EMR capacity. Record input records, output records, task counts, duration, shuffle, failures, and estimated cost. |
| Exp B | Hadoop and Spark burst. Run a larger manifest or higher partition count. Observe EMR managed scaling or the approved instance-fleet response. Record requested, provisioned, and released capacity over time. |
| Exp C | Embedding backlog. Enqueue a controlled number of text chunks. Observe SQS queue depth, embedding-worker task count, throughput, retry count, and drain time. |
| Exp D | Query load. At least four concurrency levels such as 1, 10, 50 and 100, adjusted for budget. p50/p95/p99 latency, throughput, error rate, ECS task count, CPU, memory, Neptune latency, DynamoDB throttles, vector-query latency, LLM latency. |
| Exp E | Retrieval modes. Compare graph-only, S3-Vectors-only and fused retrieval (OpenSearch as a fourth mode if implemented). |
| Exp F | Failure and recovery. Trigger one safe failure (worker termination, transient downstream failure, or poison message). Show retry, dead-letter, idempotency and recovery behaviour. |
| G1 | Entity resolution: precision, recall, F1, confusion matrix, coverage, unresolved rate, metrics by matching path. |
| G2 | Graph correctness: referential integrity, duplicate rate, orphan rate, coauthor-edge support rate, known small-graph degree, component, path, community, bridge and k-core tests, sampled provenance audit. |
| G3 | Retrieval: recall at K, precision at K when labels support it, MRR, nDCG when graded labels exist, for graph-only, vector-only and fused (optional OpenSearch). |
| G4 | Answer quality: claim support rate; coauthor-edge, graph-path and supporting-publication validity; identifier and numerical accuracy; contradiction rate; abstention quality; human rating rubric for usefulness and clarity. |
| G5 | Performance and elasticity: throughput, p50/p95/p99, errors, scaling delay, recovery time, estimated cost. |
| G6 | Agentic software factory: first-pass acceptance by agent, BLOCKED-ON count, ownership violations caught, reviewer findings by severity, repair iterations per phase, manual interventions, tests or hooks that prevented an unsafe action, artifacts needing substantial human rewrite. |
| G7 | Reproducibility: clean-checkout build, replay of the bounded pipeline, deployment from the approved plan, regeneration of reported tables and plots. |

Phase 15 rules (1960-1966): committed manifest per experiment; raw metrics immutable; derived tables reproducible from scripts; record commit, dataset snapshot, configuration, limits, start/end time, Region, run IDs; never discard failed runs. Phase 15 gate (1983-1989): at least one scale-out and one scale-in event, synchronized timestamps, raw data preserved, costs stated, failures reported. Phase 16 gate (2054-2059): independent evaluation data, versioned benchmark and labels, facts separated from interpretation, negative results kept.

## Required deliverables (spec 2679-2704)

D01 repository; D02 agentic constitution; D03 agent run evidence (prompt.md, agent-report.md, human-gate.md, commit.txt per phase); D04 deterministic build; D05 dataset package; D06 Hadoop; D07 entity resolution; D08 Spark; D09 storage; D10 runtime; D11 microservices; D12 Terraform (with security scan results); D13 reproducibility scripts; D14 deployment package (release manifest, image digests, smoke, rollback evidence); D15 experiment package (manifests, load generators, raw metrics, plots, elasticity evidence, failure run); D16 evaluation package (entity, graph, retrieval, answer, performance, factory, reproducibility); D17 documentation (README, architecture, data lineage, threat model, service limits, runbook, evaluation, API reference); D18 final report (`reports/final-report.md`); D19 demonstration video; D20 cleanup evidence. Phase 17 also names `docs/service-limits.md`, `docs/evaluation.md`, `docs/demo-script.md` and a release manifest (2079-2095); the repository's mapping is in `docs/deliverables.md`.

## Feasibility by Monday 12:00 (A, B, C, E, F, G3, G4)

| Item | Offline, local, 0 cost? | Sunday window on the deployed system? | Cheapest honest evidence |
|---|---|---|---|
| Exp A | **Partial.** A local-mode run of the unchanged Hadoop `LocalPipeline` and Spark `Main --local` gives record counts, rejects and wall time, but no task or shuffle counters (`modules/hadoop/.../Pipeline.scala:108-111` prints only project counters; `LocalCompat.scala:60` disables the Spark UI). Not EMR. | Yes, only through the human-approved bounded EMR run (2 h timeout, about 1.50 USD INFERRED, 3 USD worst case), which also gives the minimum-capacity baseline. | Build `experiments/phase15-a-local-baseline/` (draft manifest, labelled a local substitute) and run the bounded EMR job in parallel; report whichever has evidence. |
| Exp B | No. Needs EMR scaling. | Not as specified: the EMR proposal fixes max = core, so managed scaling cannot add nodes (`phase15-16-status.md`). | Report NOT RUN, with the reason. |
| Exp C | No. There is deliberately no SQS queue, worker or DLQ (`infra/terraform/main.tf:17-20`); embedding runs inside the loader (`Embedders.scala:523`). | No: the components do not exist. | Report NOT RUN as a design limitation. |
| Exp E | No. There is no graph-only / vector-only / fused mode switch, and no labelled ranking set. Building it is new module work in `modules/rag`. | No, for the same reason. | Report NOT RUN. |
| Exp F | **Partial (behaviour only).** Existing retry, circuit-breaker, idempotency-key and loader-rerun specs can be run and filed as pass/fail evidence. No DLQ, no recovery time. | A safe failure on the deployed service is not designed or approved. | Build `experiments/phase15-f-failure-behaviour/`; report recovery time and dead-letter behaviour as NOT RUN. |
| G3 | No. There is no recall@K, MRR or nDCG code, and the 18-question benchmark has no ranked relevance labels. | No. | Report NOT RUN. |
| G4 | **Partial (fake-backed).** `CollabBenchmarkSpec` runs the 18-question benchmark with `FakeLlm` and fake stores, and prints per-question verification counts. That measures verifier and abstention mechanics, not a model. No human ratings. | A live LLM would make a model-provider call, which is excluded in this window. | Build `experiments/phase16-g4-answer-benchmark/`; report model answer quality and human ratings as NOT RUN. |

Order of building (by rubric weight and feasibility): A (local substitute), G4, F. C, E and G3 are not built: they need new production code, not an experiment harness. B needs an EMR scaling change that was not approved.
