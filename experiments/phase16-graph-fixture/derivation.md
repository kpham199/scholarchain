# Derivation of `expected.tsv` (Phase 16 group 2, graph correctness on the small fixture)

Written by hand by experiment-engineer on 2026-11-27. Every number below comes from the fixture's
input definition (D1) and the written meaning of each measure. None comes from pipeline output.
A reviewer can check every step with pencil and paper.

Disclosure: before deriving, I read the fixture test `modules/spark/src/test/scala/PipelineSpec.scala`,
which also contains hand-computed assertions by spark-engineer for some of these quantities. I did
not copy them. The values below are derived from D1. Section D9 lists where the two sets overlap;
they agree on every overlapping value. Agreeing with another hand derivation is not evidence from
the system under test.

## D1. Fixture (inputs only), transcribed from `PipelineSpec.writeFixture` with default `FixtureOpts()`

Source lines: `PipelineSpec.scala` lines 27-86 (works, mentions, years) and 125-374 (records written).

Revision note (2026-11-28, experiment-engineer): since commit f06d131 the fixture definition is no
longer in `PipelineSpec.writeFixture`. It lives in `modules/spark/src/test/scala/PipelineFixture.scala`
(shared by `PipelineSpec` and `FixtureWriter`; the manifest pins its sha256 as `dataset_sha256`).
The line references above are kept as history: they point to `PipelineSpec.scala` as it was when
this derivation was written (2026-11-27). This note changes no derived value, and `expected.tsv`
is unchanged.

Window policy: 2020-2021, from `modules/spark/config/spark-values.PROVISIONAL.json`. The pipeline
also builds one slice per year: 2020-2020 and 2021-2021.

Works (year; mentions as position:person):

| work | year | authors (person per slot) | note |
|---|---|---|---|
| w1 (dblp) | 2020 | 0 Ann, 1 Bob, 2 Cy | |
| w1x (crossref) | 2020 | 0 Ann, 1 Bob | same work cluster as w1 |
| w2 | 2021 | 0 Ann, 1 Bob | |
| w3 | 2020 | 0 Cy, 1 Dee | |
| w4 | 2019 | 0 Ann, 1 Eve | outside every window |
| w5 | 2020 | 0 Fay | single author |
| w6 | 2021 | 0 Dee, 1 Dee ("D. Dee") | both mentions are in Dee's cluster |
| w7 | 2020 | 0 Ann, 1 Gus1 | |
| w8 | 2021 | 0 Bob, 1 Gus2 | Gus1 and Gus2: decision Conflict, separate clusters |
| ghost | 2020 | one author-paper record (researcher "Ghost") | no work record, no mention |

Entity-resolution inputs: one researcher cluster per person (Ann, Bob, Cy, Dee, Eve, Fay, Gus1,
Gus2), each holding all that person's mentions. One work cluster {w1, w1x}. Open decisions:
(w7#1, w8#1) Conflict; (w3#1, w6#0) Unresolved.

Coauthor pair records (Hadoop teams job): w1 (0,1), (0,2), (1,2); w1x (0,1); w2 (0,1); w3 (0,1);
w4 (0,1); w6 (0,1); w7 (0,1); w8 (0,1). That is 10 records.

## D2. Canonical nodes and decisions

- Researchers: one node per researcher cluster, giving Ann, Bob, Cy, Dee, Eve, Fay, Gus1 and Gus2 = **8**. Ghost has no
  mention and no cluster, so it is not a node. Gus1 and Gus2 stay two nodes because their pair is a
  Conflict, not a merge.
- Works: w1 and w1x merge into one canonical work (call it W1). With w2..w8 that is **8**. Ghost
  has no work record, so it is not a node.
- Open decisions: Conflict **1**, Unresolved **1**. Conflict pairs inside one cluster: **0** (Gus1
  and Gus2 are in different clusters).

## D3. Authorship edges (researcher, canonical work), all years

Distinct (person, canonical work) pairs from the author-paper records:
W1: Ann (w1#0, w1x#0), Bob (w1#1, w1x#1), Cy, giving 3 edges. w2: Ann, Bob = 2. w3: Cy, Dee = 2.
w4: Ann, Eve = 2. w5: Fay = 1. w6: Dee (both slots) = 1. w7: Ann, Gus1 = 2. w8: Bob, Gus2 = 2.
ghost: Ghost = 1.
Before validation: 3+2+2+2+1+1+2+2+1 = **16**. The ghost edge has neither a work node nor a
researcher node: workNodeMissing **1**, researcherNodeMissing **1**, rejected **1**, valid **15**.
Edges merged from more than one mention: Ann on W1, Bob on W1, Dee on w6 = **3**.

## D4. Coauthor pairs after resolution, all years

The w6 pair (Dee, Dee) becomes a self pair after resolution and is dropped: **1**. The w1x pair (Ann, Bob)
lands on canonical W1, the same as the w1 pair (Ann, Bob), so it is one duplicate merged: **1**.

## D5. Per window: works, authorship edges, researcher nodes

A work is in a window if its canonical year is inside it. A researcher node is a researcher with at
least one authorship edge on a work in the window.

| window | works in window | authorship edges | researcher nodes |
|---|---|---|---|
| 2020-2021 | W1, w2, w3, w5, w6, w7, w8 = **7** | 3+2+2+1+1+2+2 = **13** | Ann Bob Cy Dee Fay Gus1 Gus2 = **7** (Eve wrote only w4, 2019) |
| 2020-2020 | W1, w3, w5, w7 = **4** | 3+2+1+2 = **8** | Ann Bob Cy Dee Fay Gus1 = **6** |
| 2021-2021 | w2, w6, w8 = **3** | 2+1+2 = **5** | Ann Bob Dee Gus2 = **4** |

## D6. Coauthor edges per window (undirected, one edge per researcher pair)

The weight is the number of distinct canonical works the pair shares in the window. First and last are the
earliest and latest of those works' years.

- 2020-2021: Ann-Bob {W1 2020, w2 2021}, weight 2, 2020-2021. Ann-Cy {W1}, weight 1, 2020. Bob-Cy {W1}, 1, 2020.
  Cy-Dee {w3}, 1, 2020. Ann-Gus1 {w7}, 1, 2020. Bob-Gus2 {w8}, 1, 2021. That is **6** edges. The w4 pair
  Ann-Eve is outside the window. The w6 self pair is gone. W1 counts once for Ann-Bob, not twice.
- 2020-2020: Ann-Bob, Ann-Cy, Bob-Cy (W1), Cy-Dee (w3), Ann-Gus1 (w7), each weight 1, 2020. That is **5**.
- 2021-2021: Ann-Bob (w2), Bob-Gus2 (w8), each weight 1, 2021. That is **2**.

## D7. Degree, connected components, coreness per window

Degree is the number of distinct coauthors in the window. Coreness is the largest k such that the
node is in the k-core.

- 2020-2021. Degrees: Ann 3 (Bob, Cy, Gus1), Bob 3 (Ann, Cy, Gus2), Cy 3 (Ann, Bob, Dee), Dee 1,
  Gus1 1, Gus2 1, Fay 0. The sum is 12 = 2 x 6 edges. Components: {Ann, Bob, Cy, Dee, Gus1, Gus2} (6),
  connected through Ann and Bob, and {Fay} (1). That gives **2** components, largest **6**, and **1** singleton.
  Coreness: removing the degree-1 nodes Dee, Gus1 and Gus2 leaves the triangle Ann-Bob-Cy, each of degree 2. So
  Ann, Bob and Cy have coreness 2, Dee, Gus1 and Gus2 have 1, and Fay has 0. The maximum is **2**.
- 2020-2020. Degrees: Ann 3 (Bob, Cy, Gus1), Bob 2 (Ann, Cy), Cy 3 (Ann, Bob, Dee), Dee 1, Gus1 1,
  Fay 0. The sum is 10 = 2 x 5. Components: {Ann, Bob, Cy, Dee, Gus1} (5) and {Fay}. That gives **2**, largest **5**, and
  **1** singleton. Coreness: the triangle Ann-Bob-Cy has coreness 2, Dee and Gus1 have 1, and Fay has 0. The maximum is **2**.
- 2021-2021. Degrees: Ann 1, Bob 2, Gus2 1, Dee 0. The sum is 4 = 2 x 2. Components: {Ann, Bob, Gus2} (3) and
  {Dee} (Dee's only 2021 work, w6, has no pair left after D4). That gives **2**, largest **3**, and **1** singleton.
  Coreness: the path Ann-Bob-Gus2 has no 2-core, so all three have 1 and Dee has 0. The maximum is **1**.

## D8. Invariants

On a correct graph every invariant-failure counter is **0**. The degree sums equal twice the edge counts (D7).
No coreness is above its degree. Each edge weight equals its work count (D6). No edge year falls outside its window.
Edges are stored in canonical order.

## D9. Overlap with the assertions in `PipelineSpec` (cross-check only)

The values in PipelineSpec that the same quantities cover are: canonical researcher nodes 8, work nodes 8, authored edges 16/15/1/3, workNodeMissing 1,
researcherNodeMissing 1, open conflict 1 and unresolved 1, window edges 6/5/2, researcher nodes 7/6/4,
the Ann-Bob full-window weight 2 with years 2020-2021, the 2020 components (2, largest 5, 1 singleton),
the 2020 coreness and degree for Ann, Bob, Cy, Dee, Gus1 and Fay, and the full-window largest component fraction 6/7.
All of them agree with D2-D7. The rest of `expected.tsv` (the 2021 and full-window component counters, maxCoreness, works,
authorshipEdges, pair counters, all edges, and all 2021 and full-window nodes) has no counterpart in that test.

## Independence statement

- The fixture is a hand-written synthetic input. It was not drawn from, tuned on or selected by any
  pipeline output.
- These expected values were derived from D1 and the definitions above. They were not read from,
  fitted to or corrected against any pipeline run. If a run disagrees, the disagreement is reported
  as a MISMATCH. Neither this file nor `expected.tsv` is edited to make a run pass. A real error
  in this derivation is fixed only as a new revision with its own reason, before the next approved run.
- The fixture has no train/test split and no parameters are chosen on it. The pipeline runs with
  the committed provisional configuration, unchanged.
