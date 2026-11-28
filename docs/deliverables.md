# ScholarChain deliverable checklist (Phase 17, DRAFT)

Status: DRAFT, revised by documentation-engineer on 2026-11-28 (replaces the early Phase 17 skeleton written at `c14a61f`). Not reviewed. The course requirements themselves are defined in the human's course specification, outside the repository (`docs/agent-runs/phase-17/phase15-16-status.md:5`). Where a requirement's wording is not in the repository, the row says "definition outside repo: course spec" instead of guessing it.

Status values: **done** (committed, with a signed phase gate; most gates are ACCEPT WITH CONDITIONS, and their conditions are in the gate file) · **draft** (written, not reviewed or gated) · **PENDING** (not yet produced; the note says what fills it) · **not run** (not built; reported as a limitation).

## 1. Code and data

| Requirement | Path | Status | Evidence / note |
|---|---|---|---|
| Dataset manifest, samples, schemas, licenses | `datasets/**` | done | `docs/agent-runs/phase-03/human-gate.md`, `phase-04/`, `phase-05/` |
| Core contracts | `modules/core/**` | done | Phases 3-7 gates; 13b changes accepted in `docs/agent-runs/phase-13b/human-gate.md:4,129` |
| Hadoop MapReduce pipeline | `modules/hadoop/**` | done | `docs/agent-runs/phase-04/human-gate.md` |
| Entity resolution and gold set | `modules/entity-resolution/**` | done | `phase-05/human-gate.md`; ER-2 repair in `phase-11b/human-gate.md:60-86`; N2-N14 open (`:192`) |
| Spark temporal graph and analytics | `modules/spark/**` | done | `phase-06/human-gate.md`; SP-1 in `phase-11b/human-gate.md` |
| Store adapters, loaders, embeddings | `modules/storage/**` | done | `phase-07/`, `phase-08/`, `phase-13b/human-gate.md` |
| Graph-RAG runtime | `modules/rag/**` | done | `phase-09/human-gate.md`; Phase 11 condition 1 (R-1, RR2-F1, RR2-F2) gates live semantic claims (reminder in `docs/agent-runs/phase-16/er-gold-runs/phase16-er-gold-20261128T145203Z-3403d111bdeb/run-record.json:36`) |
| REST microservices | `modules/services/**` | done | `phase-10/`, `phase-13b/`; N1 MAJOR gates live `/v1/graph/**` (`phase-11b/human-gate.md:180`) |
| Adversarial tests | `tests/**` | done | `phase-11/`, `phase-11b/human-gate.md`; Spark categories open (`:188`) |

## 2. Infrastructure and automation

| Requirement | Path | Status | Evidence / note |
|---|---|---|---|
| Terraform (plan only) | `infra/terraform/**` | done | `phase-12/human-gate.md`; never applied |
| Experiment D overlay | `infra/terraform/environments/dev.experiment-d.tfvars.example` | done (template) | used only in the Sunday window (`docs/runbook-sunday.md`) |
| Check, package | `scripts/check.sh`, `scripts/package.sh` | done | `phase-13/human-gate.md`; first real `docker build` UNVERIFIED (`phase-13b/human-gate.md:9`) |
| Plan, deploy, rollback, smoke, query smoke | `scripts/deploy/*.sh`, `scripts/smoke/*.sh` | done (scripts), live PENDING | never run against `dev` (`docs/runbook.md` sections 3-4) |
| Bounded pipeline | `scripts/reproduce/run-bounded-pipeline.sh` | done (script), live PENDING | needs EMR enabled and a cost approval (`run-bounded-pipeline.sh:8-15`) |
| Experiment runner | `scripts/experiment/run-experiment.sh` | done | self-test 40 passed, 0 failed (`docs/agent-runs/phase-16/logs/selftest-new/verify.log:42`) |
| Evidence archive, scale-window collector | `scripts/evidence/archive-evidence.sh`, `collect-scale-window.sh` | done (scripts) | collector rows ratified at 13b (`phase-13b/human-gate.md:4`); `docs/agents.md:159-160` still says PROPOSED (drift, `needs-human.md:26`) |
| Release manifest generator | `scripts/evidence/release-manifest.sh` | draft, unreviewed | infra-engineer; prints a DRAFT manifest from committed blobs, no network or AWS (`release-manifest.sh:2-11`) |
| Cleanup (human only) | `scripts/cleanup/cleanup.sh` | done (script), live PENDING | `docs/runbook.md` section 9 |
| Deployment reports, release records | `reports/deployments/**`, `reports/releases/**` | **PENDING** | only `.gitkeep`; written by deploy-engineer after the Sunday deploy |

## 3. Experiments and evaluation (definitions outside repo: course spec)

| Requirement | Path | Status | Evidence / note |
|---|---|---|---|
| Exp A: Hadoop and Spark baseline | none | not run | `phase15-16-status.md:11` |
| Exp B: Hadoop and Spark burst | none | not run | `phase15-16-status.md:12` |
| Exp C: embedding backlog | none | not run | `phase15-16-status.md:13` |
| Exp D: query load and elasticity | `load-tests/experiment-d/**` | **PENDING** | built; manifest `approval: draft` (`manifest.txt:66`); Sunday window |
| Exp E: retrieval modes | none | not run | `phase15-16-status.md:15` |
| Exp F: failure and recovery | none | not run | `phase15-16-status.md:16` |
| G1: entity resolution | `docs/agent-runs/phase-16/er-gold-runs/` | done (exploratory) | 2 runs; `docs/results.md` G1; not "reported" until a `CONDITIONS-CLEARED` line (`experiments/README.md:53-56`) |
| G2: graph correctness | `experiments/phase16-graph-fixture/**` | **PENDING** | built, offline-tested, not run; needs commit and approval (`needs-human.md:24`) |
| G3: retrieval metrics | none | not run | `phase15-16-status.md:19` |
| G4: answer quality | none | not run | `phase15-16-status.md:20` |
| G5: performance and elasticity | = Exp D | **PENDING** | recovery time has no source (Exp F not built) |
| G6: agentic factory | `docs/factory-statistics.md` | draft | Phases 0-13 and 11b only, unreviewed (`factory-statistics.md:3`) |
| G7: reproducibility | `docs/agent-runs/phase-16/logs/sbt-check-run01-bx4vppgc4.log` | partial; fresh clone **PENDING** | `sbt check` success at log line 6415; fresh-clone build Monday (`phase-13b/human-gate.md:12`) |

## 4. Documentation and Phase 17 documents

| Document | Path | Status | Note |
|---|---|---|---|
| README | `README.md` | draft | limitations section 5 (`README.md:358`); not reviewed at a gate |
| Architecture, API routes, threat model, data lineage | `docs/architecture.md`, `docs/api-routes.md`, `docs/threat-model.md`, `docs/data-lineage.md` | draft | each header says DRAFT |
| Runbook | `docs/runbook.md` | draft | live steps not yet run |
| Results | `docs/results.md` | draft | G1 filled; others PENDING / not run |
| Deliverable checklist | `docs/deliverables.md` | draft | this file |
| Release manifest | `docs/agent-runs/phase-17/release-manifest-DRAFT.txt` | draft, unreviewed | generated by `scripts/evidence/release-manifest.sh` at commit `ba29d1f`, 141 files (`release-manifest-DRAFT.txt:2-3,8`); not a release record |
| Demo video script | `docs/demo/demo-video-script.md` | draft | Sunday shots PENDING |
| Sunday deploy and teardown checklist | `docs/runbook-sunday.md` | draft | not run |
| Pre-flight checklist | `docs/preflight-checklist.md` | draft | not run |
| Secret and privacy scan | `docs/agent-runs/phase-17/secret-scan.md` | done (report); 2 scans **PENDING** | the human runs the two blocked scans (`needs-human.md:15-18`) |
| Fresh-clone rehearsal | path not yet bound | **PENDING** | Monday; Phase 17 task 7 |
| Progress log | `docs/agent-runs/phase-17/progress.md` | draft | tasks 1, 2 and 5 logged (`progress.md:5,12,18`) |
| Needs-human list | `docs/agent-runs/phase-17/needs-human.md` | draft | open decisions |
| Final report | `docs/final-report/**` | **PENDING** | only `.gitkeep`; needs Sunday and Monday results |
| Architecture diagrams | `docs/diagrams/**` | **PENDING** | only `.gitkeep` |
| Phase run records and gates | `docs/agent-runs/**` | done to Phase 16; Phase 17 gate **PENDING** | `human-gate.md` per phase |
| Phase 15/16 definitions in repo | `docs/agent-runs/phase-15/prompt.md`, `phase-16/prompt.md` | **PENDING** | recommended in `needs-human.md:25` (the human pastes the course-spec lines) |
