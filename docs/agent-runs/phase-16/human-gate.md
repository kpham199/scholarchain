# Phase 16 gate (human)

Experiment approval for groups 1 and 2, written by the human on 2026-11-28.
Experiment: phase16-er-gold, local run, cost 0 USD, results are exploratory. The 127 unsure rows are excluded and the TEST half is small; both caveats are in the manifest.

APPROVED-EXPERIMENT experiments/phase16-er-gold/manifest.txt sha256=89153d3775991defaeb6589513554958377ef60312b0eead12a3de7135399764 env=local

Group 2: phase16-graph-fixture, local run, cost 0 USD, exploratory. The 82 expected values were derived by hand by the same project; the manifest says so.

APPROVED-EXPERIMENT experiments/phase16-graph-fixture/manifest.txt sha256=b69b55763bef155f35401f25a58630f0d8d587a6732200bb50fd794ec9118e12 env=local

Group 2 was re-approved on 2026-11-28 after a runner fix. The earlier approval hash is superseded; run 1 failed at the fixture-writer step and its record is filed in docs/agent-runs/phase-16/graph-fixture-runs.

## Signature
Name: Kalvin Pham
Date: 2026-11-28
Decision: ACCEPT