# ScholarChain deliverable index (DRAFT skeleton)

Status: DRAFT, written by documentation-engineer in early Phase 17 from the repository state of 2026-11-27 (HEAD `c14a61f` plus an uncommitted Phase 13b working tree). No Phase 14, 15, 16 or 17 run directory exists under `docs/agent-runs/`.

Status values (exactly one per row):

- **done**: committed, with a signed phase gate.
- **draft**: written but not reviewed or gated.
- **waiting on 13b**: depends on the uncommitted Phase 13b work (production storage adapters, `LoaderMain`, the Voyage and Anthropic providers, secrets injection, the DynamoDB audit table).
- **waiting on live run**: needs an approved run in `dev` or a measured experiment that has not happened.

"done" means accepted at a gate. Most gates are ACCEPT WITH CONDITIONS, and their open conditions are listed in the gate files.

## 1. Code and data

| Deliverable | Path | Status | Evidence / note |
|---|---|---|---|
| Dataset manifest, samples, scripts, schemas | `datasets/**` | done | `docs/agent-runs/phase-03/human-gate.md`, `phase-04/human-gate.md`, `phase-05/human-gate.md` |
| Core contracts (records, IDs, serialization, load manifest) | `modules/core/**` | waiting on 13b | Accepted through Phases 3-7. `Config.scala`, `scholarchain-defaults.json` and `ConfigContractSpec.scala` have uncommitted 13b changes (git status) |
| Hadoop MapReduce pipeline | `modules/hadoop/**` | done | `phase-04/human-gate.md` (commit `0db1d787`) |
| Entity resolution and gold set | `modules/entity-resolution/**` | done | `phase-05/human-gate.md`; repairs in `phase-11b/human-gate.md` (PARTIAL, N2-N5 open) |
| Spark temporal coauthorship graph and analytics | `modules/spark/**` | done | `phase-06/human-gate.md`; SP-1 in `phase-11b/human-gate.md` |
| Store adapters and loaders | `modules/storage/**` | waiting on 13b | `phase-07/human-gate.md`, `phase-08/human-gate.md`; production adapters and `LoaderMain` uncommitted |
| Graph-RAG runtime | `modules/rag/**` | waiting on 13b | `phase-09/human-gate.md`; live model providers are 13b work; R-1, RR2-F1 and RR2-F2 open (`phase-11/human-gate.md` line 351) |
| REST microservices | `modules/services/**` | waiting on 13b | `phase-10/human-gate.md`; `/readyz` answers 503 until production adapters exist (`scripts/smoke/smoke-test.sh:26-29`); N1 MAJOR open (`phase-11b/human-gate.md` line 94) |
| Adversarial test suite | `tests/**` | done | `phase-11/human-gate.md`, `phase-11b/human-gate.md` (Spark from `tests/` BLOCKED, line 113) |

## 2. Infrastructure and automation

| Deliverable | Path | Status | Evidence / note |
|---|---|---|---|
| Terraform (validated, plan only) | `infra/terraform/**` | done | `phase-12/human-gate.md` (commit `d3c2df5f`) |
| Terraform plan and its archived checksum | `infra/terraform/plans/` (produced by `scripts/deploy/plan.sh`) | waiting on live run | `phase-13/human-gate.md` spec gate table: NOT MET, needs a live plan |
| `scripts/check.sh` | `scripts/check.sh` | done | `phase-13/human-gate.md`; default-Windows-clone re-run after `c14a61f`: not yet run |
| `scripts/package.sh` | `scripts/package.sh` | done | `phase-13/human-gate.md`; image build UNVERIFIED (no Docker); no loader image (line 134) |
| Plan, deploy, rollback | `scripts/deploy/{plan,deploy,rollback}.sh` | waiting on live run | `phase-12/human-gate.md`; live paths UNVERIFIED (`phase-13/human-gate.md` condition 3) |
| Smoke test | `scripts/smoke/smoke-test.sh` | waiting on 13b | PARTIAL: no query, evidence, idempotency or error-path steps (`phase-13/human-gate.md` condition 4) |
| Bounded pipeline | `scripts/reproduce/run-bounded-pipeline.sh` | waiting on live run | `phase-13/human-gate.md` condition 3 |
| Experiment runner | `scripts/experiment/run-experiment.sh` | waiting on live run | F4 tightening required before the first approved experiment (`phase-13/human-gate.md` condition 1) |
| Evidence archiver | `scripts/evidence/archive-evidence.sh` | done | `phase-13/human-gate.md` (local directory only; no S3 upload) |
| Cleanup (human only) | `scripts/cleanup/cleanup.sh` | waiting on live run | `phase-12/human-gate.md` |
| CI workflow (optional) | `.github/workflows/check.yml` | waiting on live run | Kept (`phase-13/human-gate.md` condition 6); a clean-runner result is not filed |
| Deployment execution reports | `reports/deployments/**` | waiting on live run | Phase 14 not started |
| Release records | `reports/releases/**` | waiting on live run | Phase 14/17 not started |

## 3. Experiments and evaluation

| Deliverable | Path | Status | Evidence / note |
|---|---|---|---|
| Data and elasticity experiments (manifests, raw outputs) | `experiments/**` | waiting on live run | Only `.gitkeep`; no manifest written; not yet run |
| Load tests | `load-tests/**` | waiting on live run | Only `.gitkeep`; not yet run |
| Entity-resolution evaluation (local, gold set) | `docs/agent-runs/phase-05/evaluation-raw.txt`, `phase-11b/evaluation-raw-11b.txt` | done | `phase-05/human-gate.md` lines 172-176; `phase-11b/human-gate.md` lines 60-86 |
| Graph-RAG evaluation (Phase 16) | not yet assigned a path | waiting on 13b | Needs live model providers; not yet run |

## 4. Documentation

| Deliverable | Path | Status | Evidence / note |
|---|---|---|---|
| README | `README.md` | waiting on 13b | Has uncommitted working-tree changes (git status); must cite the real script paths (`phase-13/human-gate.md` line 135) |
| Threat model | `docs/threat-model.md` | draft | This phase |
| Runbook | `docs/runbook.md` | draft | This phase |
| Data lineage | `docs/data-lineage.md` | draft | This phase |
| Deliverable index | `docs/deliverables.md` | draft | This file |
| Final report | `docs/final-report/**` | waiting on live run | Only `.gitkeep`; needs experiment and evaluation results |
| Architecture diagrams | `docs/diagrams/**` | waiting on 13b | Only `.gitkeep`; the storage, loader and runtime boundaries are changing in 13b |
| Demo script | `docs/demo/**` | waiting on live run | Only `.gitkeep`; must use the same scripts as the README (`phase-13/human-gate.md` spec gate table) |
| Factory statistics (Phase 16 group 6) | `docs/factory-statistics.md` | draft | Computed read-only by experiment-engineer at `c14a61f`; filed verbatim by documentation-engineer at the human's direction (2026-11-27). Not reviewed; severity tallies are hand counts |
| Phase run records and gates, 00-13 and 11b | `docs/agent-runs/**` | done | `human-gate.md` and `commit.txt` per phase. Phase 9 and 12 `human-gate.md` line 5 still says "AWAITING HUMAN SIGNATURE" although their Signature sections are signed |
| Evidence format | `docs/agent-runs/README.md` | done | Phase 1 |
| Authority matrix | `docs/agents.md` | done | Owned by factory-engineer; sections 3-10 still marked "pending ratification" in the file header |
| Incident records | `docs/incidents/**` | waiting on live run | Owned by incident-responder; none exist |
