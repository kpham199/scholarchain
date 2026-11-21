# er-values.PROVISIONAL.json

`er-values.PROVISIONAL.json` holds the entity-resolution configuration values (thresholds, feature
weights, adjudication band, caps and labels, all `match.*` keys). They are FIRST-PRINCIPLES values,
chosen without any gold labels, and they are PROVISIONAL: they await the human's approval at the
Phase 5 gate. Each value and its reason is documented next to its key in
`modules/core/src/main/scala/Config.scala`.

- Only thresholds may be re-confirmed on the dev part of the gold set. Weights are never tuned on
  labels.
- `match.adjudication.enabled` is `false` and `match.adjudication.modelVersion` is
  `none, fake adjudicator only`: no live adjudicator exists.
- `er-values.PROVISIONAL.json` is UNCHANGED by the second-sample queue (v2): no threshold, weight or
  match key was added, removed or retuned.
- This file is not a classpath resource and is not a code default. It is read by `LocalEr`,
  `QueueRunner` and `EvalRunner` through `--values`.

## Review-queue sampling values (review-queue-v2), all PROVISIONAL

These are not match keys and not in `er-values.PROVISIONAL.json`. They are constants of the queue
generator (`modules/entity-resolution/src/main/scala/Queue.scala`) that decide WHICH pairs a human
is asked to label. They were chosen without any label, they never change a matching decision, and
they await the human's approval (the human may change any of them and have the queue regenerated;
regeneration is refused by `GoldGuard` once any human cell is filled).

| Value | Setting | Reason |
|---|---|---|
| Queue size bound | at least 200 rows (`MinRows`); target about 250 to 350 | the human asked for at least 200; small enough to label |
| Seeds | selection 20261120, dev/test split 20261121 (both unchanged) | determinism; the same seeds as the first queue |
| Split clustering | 50/50 by connected components of exact-identifier work groups (unchanged) | no work group on both sides; the meta file records the cluster count and the largest cluster share |
| ORCID-anchored positives | own stratum `orcid_anchored_positive` (target 30), and DOI-anchored work positives own stratum `work_exact_identifier_positive` (target 15) | evaluation reports them apart; the standard measure is the hard cases |
| ORCID equal but names or positions disagree | own stratum `orcid_equal_but_names_or_positions_disagree` (target 10) | not a clean positive, not a homonym |
| Homonym strata | different ORCIDs with compatible names (20); a DBLP homonym suffix on either side (25); equal full name with token overlap of the two affiliation strings below 0.2 (25) | the affiliation overlap 0.2 is a first-principles cut |
| No-DOI works | researcher pairs with a no-DOI work (30); work pairs with a no-DOI side and title Jaccard of at least 0.5 from the matcher candidates, plus 0.3 up to below 0.5 from a scan of all works (15) | the 0.3 to 0.5 band adds plausible non-duplicates for the no-DOI works |
| Near-duplicate works | different DOIs, title Jaccard at least 0.8 (15); 0.5 up to below 0.8 (10) | preprint versus published, and title variants |
| Cross-year authors | compatible names, no exact-ID anchor, publication years differ (40) | the second sample was drawn to span 2020 and 2021 |
| Other standard strata and controls | name variants 15, cross-paper compatible 20, same-paper hard negatives 15, deterministic 10, easy negatives 10 and 10 (work) | kept small; the matcher's near-threshold pairs are preferred inside every stratum (band of 0.10 around each threshold, unchanged) |
| Spread over people | the first pick per logical unit is taken round robin over person name keys | one name must not fill a whole stratum |

Never used as a label or a feature: the sample files that hold title-search or relation candidates
(OpenAlex parts 04 to 19, Crossref parts 05 to 14), and the author-overlap sampling category. The
generator reads neither the provenance of a record nor any category (test-enforced).

## Assistant suggestion rule change (M2, human decision, option a)

The advisory `assistant_suggestion` column (`Suggestion.scala`, evidence only, never a label, never
read by evaluation) used to answer "different" from two different ORCID iDs alone. That is circular
when both records sit on the SAME paper (same exact-identifier group) at the SAME author position:
the structural evidence says they are one author slot, the identifiers disagree, and the ORCIDs
cannot settle it. Now such a pair gets `unsure`, with a rationale that says the identifiers disagree
with the structural evidence and that the label must come from independent evidence. Different
ORCID iDs on different papers, or on the same paper at different positions, keep "different" (the
structure agrees with the identifiers there); same-ORCID rows are unchanged.

Effect on review-queue-v2 (same seeds, policy, inputs and code version flag; row selection does not
read the suggestion): 7 of 306 rows changed `assistant_suggestion` from "different" to "unsure" and
their `assistant_rationale`; no other column of the CSV changed; the md changed only on the
corresponding assistant lines; the meta changed only in `csvSha256` and `mdSha256`. New hashes
(SHA-256): csv `8ae582256fabb33f4dd5436a4715082e1bd514b979b2cdc4c2d91667038a15d2`, md
`4495b55baa850b2971228f403c4f21623abe8efc31e1bb505a52d59c5925e9d6`, meta
`69fe79df1d9ad14a502166501d10d049839c7af02180a2f179fbfe3825b837ce` (the meta file's own hash is not
recorded inside it). No threshold, weight or match key changed.
