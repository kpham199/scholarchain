# Review of the model labels in review-queue-v2.csv (orchestrator, 2026-11-20)

Requested by the human: "I'll review it myself but I want you to review it as well." This is a second read by the same assistant that organised the labeling, so it is NOT independent of the labelers' kind of judgment. It used only the evidence columns in the queue (no network, no outside lookups), and it changed no label.

## What was reviewed (64 of 306 rows)

- All 34 high-risk rows: the 27 labeled `unsure` and the 7 rows where the assistant suggestion and the label disagree (both decided).
- 30 further rows chosen with a seed (20261123): 12 work rows with no shared identifier (of 42 such rows) and 18 researcher rows.
- Not reviewed: the other 242 rows. A clean result on a sample does not certify them.

## Result in one line

56 of the 64 reviewed labels stand. I would change 8 rows (7 plus one weaker case), all `unsure`, to `same`; that is a judgment call the human should make, not a correction of an obvious error. Of the 30 random rows I would change none.

## Labels I agree with (examples, with the reason)

- `same`: `p-040573dcecee74e9` (David S. Rosenberg / "Rosenberg, David": same paper, same position 2 of 4, identical coauthor list; the suggestion "different" was wrong), `p-3d4a99ceaa44764f` and `p-1d855ad739ced80c` (Gnawali / Gnawail, equal ORCID, typo), the preprint-versus-published TMC pairs (`p-b22294fc08deaa0c`, `p-10f1b61cc31709ab`, `p-482604c290aa1f54`), the arXiv-versus-AAAI pair `p-9a639d5b17cb99d0`, the DOI-less AAAI works whose title, authors and year match, and the Chinese IR and UQ author pairs with shared coauthors.
- `different`: both `Meng Wang` pairs (`p-df46f0916cba8508`, `p-7117063842b41ad6`, video retrieval versus wireless anti-jamming; the suggestion "same" was wrong), the Terabits-per-second pairs (two distinct WCNC papers with near-identical title prefixes), `Dingcheng Li` versus `Xu Li` on one paper, `Ze Wang` versus `Zhenduo Wang`, `Jun Wang` (communications versus video recommendation), `Yang Sun`, `Anh Nguyen` versus `A. Tuan Nguyen`.
- `unsure` that I would leave: the three `Nazli Goharian` pairs (probably the same Georgetown researcher, but nothing in the data decides it: no shared coauthor, ID or ORCID), the `Zi Huang`, `Rui Yan`, `Weinan Zhang`, `Hui Xiong`, `Dongkuan Xu`, `Sriparna Saha`, `Zaiqiao Meng` and `Xinyu Lei` cross-paper pairs, `Taeho Kim` (two different ORCIDs on different papers in one lab: a real identifier conflict) and the MPBond work pairs (identical titles, separate DBLP entries and DOIs; whether paper and companion item count as one work is a definition question).

## Where I disagree with the labelers (the one real finding)

Seven researcher rows have the SAME paper (same DOI), the SAME author position and an identical author list on both sides, but DIFFERENT ORCID iDs. The labelers marked them `unsure` because their instructions said conflicting ORCIDs should usually give `unsure`. On the evidence in the rows I would label them `same`: the two records describe the same authorship slot on the same paper, so they are the same person, and one source has attached a wrong ORCID (a data error, not two people). The rows are:

`p-bad63a497fcc547b` (Jie Wen), `p-1f2855a77c354684` (Yiting Wu), `p-e6eba7e0543d2934` (Mohamed Ibrahim), `p-35fbcce1ae5a4b37` (Yuxin Liu), `p-498f687c1223d997` (Fanglin Chen), `p-ce91644193a501b1` (Xiuqiang He), `p-714e72f267fd4763` (Fan Zhang).

A weaker eighth case: `p-1443ea951893b9ed` (Heng Zhang, two Vulcan papers from the same Purdue lab, same position 2, three shared coauthors, different ORCIDs) is probably also the same person; I put it at lower confidence because the papers are different.

Why this matters: the matcher refuses to merge exactly these rows (an ORCID conflict is kept as a conflict, never merged silently). If the human labels them `same`, the evaluation will count that safe behavior as a recall miss on these rows. That is a real finding about the policy, not a labeling accident, and these are the rows the human's M2 decision was about. They belong in the separately reported `homonym_different_orcid` group, not in the headline number.

I did NOT change them: the human is reviewing, and it is their call.

## Limits of this review

- Same-model judgment, not independent human judgment. A subagent consistency check on 40 rows agreed on 38 and on all 34 where both decided, which shows repeatability, not correctness.
- The evidence columns are truncated in my view (coauthor lists and affiliations were cut at about 110 characters in the printout), so a few judgments could change with the full row.
- 242 rows were not read by me.
- No external knowledge was verified (for example I believe "Anthony G. Rowe" and "Anthony Rowe" are the same CMU researcher and that `Maarten de Rijke` is a single person, but those are from the data plus general knowledge, not a lookup).
