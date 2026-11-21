# Phase 5: decisions taken while the human was away

The human asked for as much of Phase 5 as possible to be done without them. The gold-set labeling (STEP 3) needs the human and was not attempted. Every decision below was taken on the human's behalf after the entity-resolution-engineer's inventory (STEP 1) and is PROVISIONAL until the human accepts or changes it in the Phase 5 gate. Nothing here is committed.

| # | Question from the inventory | Decision taken | Why |
|---|---|---|---|
| 1 | Config values (the table in the inventory: weights, thresholds, band, saturation, decay, work thresholds, adjudication band and caps) | Use the proposed values as provisional, recorded with their reasons next to each key in core | No gold labels exist, so no value can be data-driven; the proposals are first-principles and the weights are never tuned on labels. Only thresholds may be re-confirmed on the dev split later |
| 2 | Option A (separate sbt project `entityResolutionEval`) or option B (one project, package split, scan tests) | Option B | Option A adds a node to the module table in `CLAUDE.md` ("entity-resolution may depend on core only"), and changing that table is a constitutional change that needs the human's ratification. Option B is weaker: the separation is test-enforced only and gold/eval classes ship in the same jar |
| 3 | Expand the samples about 5 times to get 200 or more independent logical pairs | No | Costs another dataset-engineer and hadoop-engineer round and more network use. The thin strata (about 12 name-variant logical pairs, about 6 probabilistic cross-paper pairs, 9 conflicts, 11 work pairs) are reported honestly |
| 4 | Rows or independent pairs in the queue | About 220 to 260 rows from the strata table; rows and logical units reported separately | The spec asks for at least 200 pairs and says to report the real count if the samples cannot support it |
| 5 | `match.policyVersion` rename | Keep `v1` | Renaming changes an existing default |
| 6 | MatchFeatures v2 on the wire | No v2; the ER module computes its own internal feature set from core `AuthorMention` and `WorkRecord` and uses the Phase 4 `MatchCandidate` rows only as the candidate pair list | `Schema.Supported` is one global set; a per-type version mechanism would change existing behaviour |
| 7 | Gold file format | CSV (`review-queue-v1.csv`) is canonical and the only file the human edits; a generated Markdown view shows the pairs as cards; the two `assistant_*` columns are included (computed from evidence only, no matcher import, enforced by a scan test) | The spec allows those columns; the anchoring risk is the human's call and they can ignore them |
| 8 | Seeds and split | Queue sampling seed 20261120, split seed 20261121, 50/50 dev/test split clustered by DOI group | Recorded, arbitrary, and approved by the human at the gate |
| 9 | Gold labels for researcher and work pairs | Both | The spec asks for both in evaluation |
| 10 | Repository-URL scheme in `IdScheme` | Not added to core; the ER module implements and tests repository-URL normalization locally | No sample carries a repository URL, and adding a core enum case would change an exhaustive match for no data |

## What was not decided and is waiting for the human

- The gold labels themselves (`human_label`, `human_reviewer`, `reviewed_on`), and so every evaluation number.
- Approval of every config value above, and of the seeds and split.
- Whether option A (separate evaluation project) should replace option B, which needs a constitutional amendment.
