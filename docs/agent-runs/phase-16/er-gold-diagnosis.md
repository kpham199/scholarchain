# Phase 16 er-gold: why researcher TEST differs from Phase 5

Filed by the orchestrator (Claude Code main session) on 2026-11-28. This is entity-resolution-engineer's read-only diagnosis report (Phase 17 task 1), filed verbatim below. The agent edited nothing, ran no sbt and made no network call. The orchestrator re-checked these citations: `docs/agent-runs/phase-11b/human-gate.md:70`, `docs/agent-runs/phase-11b/evaluation-raw-11b.txt:18`, `git log 0969b83..HEAD -- modules/entity-resolution/src/main` (only `caca4c2`), and `modules/entity-resolution/src/main/scala/Resolve.scala:52`.

Runs diagnosed: `docs/agent-runs/phase-16/er-gold-runs/phase16-er-gold-20261128T145203Z-3403d111bdeb/` and `...145301Z...` (HEAD `3403d11`, approved_commit `1299c02`). Observation: TEST researcher, same-labeled pairs: accepted 45 -> 40 and conflict 8 -> 13, against Phase 5.

## Summary

The shift is not a new regression. It is the Phase 11b ER-2 repair (`caca4c2`), which the Phase 11b gate measured (45 / 8 -> 40 / 13) and the human accepted. Phase 16 reproduces Phase 11b. Phase 16 results should be compared with the Phase 11b re-baseline, not with Phase 5.

## Report (verbatim)

1. Cause: the code change in commit caca4c2 (phase-11b ER repair ER-2). It is the only commit after the Phase 5 commit 0969b83 that touches ER main code. The others since then (877b6d8, 3b32c8e, 0f135b5, 3ca528f) change only core ID/config/load-manifest files. There are no ER changes after caca4c2, and `git diff 0969b83 HEAD -- modules/entity-resolution/config` is empty, so the thresholds did not change.
2. Rule: at 0969b83, Resolve.scala:69,103 turned any conflicted component into singletons, but the accepted drafts inside it stayed `accepted`. caca4c2 added a tiered split (`SplitTiers`, Resolve.scala:46-52; `resolve`, :87-104) and demotion (Resolve.scala:136-137). Every accepted draft whose endpoints end up in different clusters now becomes a `conflict` with reasons `accepted_not_merged_component_split,original_outcome_accepted` (constant at :52). `ConflictKinds` treats these as non-authoritative, so they count as "cannot-link only (probabilistic)" (Evaluation.scala:142-153). In effect, the 5 pairs were decision-level accepts that Phase 5 already did not merge in its output; Phase 11b now reports them as conflicts.
3. Already measured: Phase 11b recorded exactly this shift (`docs/agent-runs/phase-11b/evaluation-raw-11b.txt:18`, "accepted 40 ... conflict 13"; `human-gate.md:70`, "45 / 8 | 40 / 13"). The human accepted it there (`human-gate.md:167`). Phase 16 reproduces Phase 11b; it is not a new regression.
4. Pairs (Phase 16 raw `evaluation-raw.txt:235,240,242,244`): p-13ec8a2d9e20ab7c, p-5b3cf51fdf2e191d, p-81c9a89d0c8f5971 (probabilistic) and p-43a10ab5b830bf7d (deterministic_bibliographic). All four carry `accepted_not_merged_component_split`. The 5th is not shown because the missed list is cut at "10 of 25" and also mixes dev and test rows. So I cannot confirm the 5th ID, or that these 4 are all TEST rows.
5. Not determinable read-only: which violation split each component. The raw output prints the demoted pair, not the violating pair. Candidates are `transitive_cannot_link` (:92) or `transitive_orcid_conflict` (:176). On the local sample, Phase 11b recorded `transitive_name_incompatible` at 0 -> 0 (`human-gate.md:86`), which makes the new pairwise name rule an unlikely trigger. Finding the trigger needs a run that dumps the drafts for these components.
6. Inputs ruled out: Phase 16 used the same three Hadoop run IDs (7686a7ed... matchCandidate, 38a63da6... work/mention, 6bf13505... exactIdGroup) as the Phase 5 raw header. The gold sha256 is dab52323... in both, and input-check.txt reports "all pinned inputs match". The split is unchanged: seed 20261121, dev 86 / test 93, DEV-chosen thresholds 0.75 / 0.55.
7. Arguments ruled out: `--strata-meta` and `--samples` are read only after the headline and error analysis are printed (Runners.scala:366 onward, BY STRATUM section). Neither feeds `Resolver.run` or `evalRows`. Nothing in the command supplies a separate cannot-link source.
8. New sections: the CLUSTER LEVEL block and the "labeled pairs with no pipeline decision" line were also added in caca4c2 (`ClusterLevel`, Evaluation.scala:194-219; `headline`, Runners.scala:289-294). Phase 5's by-stratum output was a separate file, `evaluation-by-stratum-raw.txt`.
9. Consistency: cluster-level FN 14 = 1 rejected + 13 conflicts, and "decision and cluster disagree: 0", which is what the demotion is designed to produce.
10. ROUTED OUT: none. RISKS: Phase 16 results and docs should cite the Phase 11b re-baseline (40 / 13, decided F1 0.988), not Phase 5. Naming the 5th pair and the triggering violation needs an approved diagnostic run.

## Open

- The 5th pair ID and the violation that split each component are not determined. Both need a diagnostic run that dumps the drafts. See `docs/agent-runs/phase-17/needs-human.md`.
