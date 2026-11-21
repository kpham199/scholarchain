# Committed samples

All files here except the ORCID file are REAL excerpts from the named sources, retrieved 2026-11-19 (first sample) or 2026-11-20 (second sample). The ORCID file is SYNTHETIC. The authoritative record is `datasets/dataset-manifest.yaml`; each file also has a `.meta` sidecar written by the script that produced it. Checksums were computed with `sha256sum` on the files we hold.

## Linked set (Phase 4): DBLP subset plus the same works in OpenAlex and Crossref

Rule (full text in the manifest, dataset `dblp`, `subset_rule`): DBLP `inproceedings` records with key `conf/sigir/` or `conf/mobisys/`, year 2020, having a DOI `ee`, the first 80 per venue in dump order, from the first 40000000 compressed bytes of dblp.xml.gz. OpenAlex and Crossref were then queried by the DOIs of that DBLP sample. No journal articles: not reachable by a bounded method (see `datasets/schemas/dblp.md`, "Reachability").

| file | origin | retrieved (UTC) | records | bytes | sha256 |
|---|---|---|---|---|---|
| `dblp/dblp-inproceedings-sigir-mobisys-2020-sample.xml` | dblp.xml.gz, Range bytes 0-39999999, filtered by rule, entities to numeric references, no DOCTYPE. CC0 1.0 (https://dblp.org/xml/README.txt) | 2026-11-19T22:19:44Z | 152 | 86443 | `fba86f7202b4d62ee5edf908a7d72a970e1316986822009e326fdd0b65a79536` |
| `openalex/openalex-works-by-dblp-doi-part1.json` | OpenAlex `/works` by DOI list, batch 1 of 6. CC0 per https://docs.openalex.org/how-to-use-the-api/api-overview | 2026-11-19T22:21:42Z | 30 | 257281 | `668d0c5dcdd6cdb8f27c22bfd43933b03d0e694f1a6aa75b46b73f664c9d1543` |
| `openalex/openalex-works-by-dblp-doi-part2.json` | batch 2 of 6 | 2026-11-19T22:21:45Z | 30 | 159793 | `7f70986cf95281be414c7a70481c9772956955d1d2154490d1ec20c4849c6a03` |
| `openalex/openalex-works-by-dblp-doi-part3.json` | batch 3 of 6 | 2026-11-19T22:21:48Z | 30 | 167528 | `b89850d46707554b82185e6e91c720bd23412c30ec7bb0d92e9b12571ff41495` |
| `openalex/openalex-works-by-dblp-doi-part4.json` | batch 4 of 6 | 2026-11-19T22:21:51Z | 30 | 193027 | `b748d5d288b1e9aad3712554766adc504ba1d0c5482c1b70c59de5a530bd624d` |
| `openalex/openalex-works-by-dblp-doi-part5.json` | batch 5 of 6 | 2026-11-19T22:21:54Z | 30 | 178985 | `7cb28bb4e2f457092853864459b22b4420b9d92f92a713b15f2a217e85c2921e` |
| `openalex/openalex-works-by-dblp-doi-part6.json` | batch 6 of 6 | 2026-11-19T22:21:57Z | 2 | 5833 | `73ad183e311ec0dbf4051876b969ba5604c02ef3736563a2783955495a450401` |
| `crossref/crossref-works-by-dblp-doi-part1.json` | Crossref `/works` by DOI list, batch 1 of 4, no abstract, no reference list. Terms: https://www.crossref.org/documentation/retrieve-metadata/rest-api/ | 2026-11-19T22:22:02Z | 38 | 54075 | `ab39c46bad8d02773e75e7ab3b353280bb4603bf7808a7e5ac1138129ef6e01d` |
| `crossref/crossref-works-by-dblp-doi-part2.json` | batch 2 of 4 | 2026-11-19T22:22:05Z | 38 | 38869 | `ec873906989480843faac09b35f76d8ad60c4ce0e7fa40c30d727cc1f7be7b54` |
| `crossref/crossref-works-by-dblp-doi-part3.json` | batch 3 of 4 | 2026-11-19T22:22:08Z | 38 | 49957 | `93872b613645a47f4300e32b909088f0cb16312aa75e3b21f2d517e95f1f1bda` |
| `crossref/crossref-works-by-dblp-doi-part4.json` | batch 4 of 4 | 2026-11-19T22:22:13Z | 38 | 46047 | `7bc06682b46bd1ba0c66705ed971b0ee23527a4936ab343c2d68a1acfe5680e5` |

Overlap (computed from the files, DOIs lowercased; commands in the Phase 4 report): 152 DOIs in the DBLP sample, 152 in the OpenAlex parts, 152 in the Crossref parts; DBLP and OpenAlex 152 (100%), DBLP and Crossref 152 (100%), OpenAlex and Crossref 152 (100%), all three 152 (100%). The 100% is by construction (OpenAlex and Crossref were queried by the DBLP DOIs) and shows that every DOI resolved in both.

## Second sample (Phase 5): different year and venues, journal articles, works without DOI links, mismatched DOIs

Why: the first sample is thin for an evaluation-grade gold set (one year, two venues, inproceedings only, every DOI present in all three sources). The second sample is retrieved 2026-11-20 with `sample-dblp-second.sh`, `sample-openalex-second.sh`, `sample-crossref-second.sh` (run in that order, then the OpenAlex script again) and the filter `dblp-filter-second.sh`. It shares no DOI with the first sample.

Rule (full text in the manifest, dataset `dblp`, `subset_rule_second`, and the OpenAlex and Crossref `subset_rule`):
- DBLP: `inproceedings` with key `conf/aaai/` or `conf/wcnc/`, year 2021, from the SAME first 40000000 compressed bytes of dblp.xml.gz as the first sample (identical `range_sha256`), per venue: the first 10 with a DOI and an author name also in the first sample, the first 4 with a DOI and none (controls), the first 10 without a DOI (AAAI workshop papers, CEUR-WS or PMLR links). No journal articles: `journals/` records are not in the prefix and no larger transfer is approved.
- Journal articles come from OpenAlex and Crossref only (no DBLP counterpart; this is itself a hard case): ISSN 1046-8188 (ACM Transactions on Information Systems) and ISSN 1536-1233 (IEEE Transactions on Mobile Computing), year 2021, oldest first. The two sources return partly different works, so each side was completed by DOI.
- Works without DOI links: for each of the 10 DBLP records without a DOI, one OpenAlex `title.search` and one Crossref `query.bibliographic` request, top hit only. These hits are CANDIDATES. OpenAlex returned a record with the same normalized title in 10 of 10 cases (6 with no DOI, 4 typed `preprint` with an arXiv or ETH DOI); Crossref returned an unrelated work in 10 of 10 cases.
- Preprint and published pairs: Crossref holds the TMC article 10.1109/tmc.2020.2990419 and its two TechRxiv preprint DOIs as three separate records (relation `has-preprint`); OpenAlex holds only the published work. Six OpenAlex preprint probes for TOIS titles returned 0 records (OpenAlex merges versions).
- Privacy: author e-mail addresses in OpenAlex raw affiliation strings (72 in parts 3 and 20) were replaced by `[email removed]`; the `.meta` sidecars record `sha256_before_redaction`.

| file | origin | retrieved (UTC) | records | bytes | sha256 |
|---|---|---|---|---|---|
| `dblp/dblp-second-aaai-wcnc-2021-sample.xml` | dblp.xml.gz, Range bytes 0-39999999 (same prefix as the first sample), AAAI and WCNC 2021 by the second rule, entities to numeric references | 2026-11-20T18:49:53Z | 38 | 20478 | `bef89d8d5f8357e4cc6b705bede6faa279322e94a1d9b752ec5aaad63d0a957c` |
| `openalex/openalex-works-second-part01.json` | OpenAlex `/works`, by DOI, the 28 DOIs of the second DBLP sample | 2026-11-20T19:09:51Z | 28 | 206754 | `82a6ce7493cfe550dca8b91c953160a8024418b05d16417be1291aad04290401` |
| `openalex/openalex-works-second-part02.json` | OpenAlex `/works`, ISSN 1046-8188 (ACM TOIS), 2021, 12 works | 2026-11-20T19:06:02Z | 12 | 87768 | `756b71ec4e320d132da38893f7e86920a9e7f6bb02212e88cded2d3460047932` |
| `openalex/openalex-works-second-part03.json` | OpenAlex `/works`, ISSN 1536-1233 (IEEE TMC), 2021, 4 works (e-mails redacted) | 2026-11-20T19:13:49Z | 4 | 32296 | `571eb82a9001252f79e6f884f1a3ba7ebc107cb6cd1da779d005407bf82e8a31` |
| `openalex/openalex-works-second-part04.json` | OpenAlex `/works`, title.search candidate for DBLP no-DOI record 1 | 2026-11-20T19:01:06Z | 1 | 4965 | `319139d55aa5c1065cb2d002f2924e23b1cdc64260772652d095a284f1aac6cc` |
| `openalex/openalex-works-second-part05.json` | OpenAlex `/works`, title.search candidate for DBLP no-DOI record 2 | 2026-11-20T19:01:09Z | 1 | 3251 | `6c3924abaafe8154fb796cf1f6bb1f822f7893612bfe3e49dbfc2e672c931e49` |
| `openalex/openalex-works-second-part06.json` | OpenAlex `/works`, title.search candidate for DBLP no-DOI record 3 | 2026-11-20T19:01:12Z | 1 | 5212 | `938a9380d923b6ef5e27b0bd75c6e543fdac239d6a578548113f9f0cbbb24df4` |
| `openalex/openalex-works-second-part07.json` | OpenAlex `/works`, title.search candidate for DBLP no-DOI record 4 | 2026-11-20T19:01:15Z | 1 | 6007 | `6aa77d1daf427f7e1ecce2b7c502c9416b251343e142edd79fa93778d446ec91` |
| `openalex/openalex-works-second-part08.json` | OpenAlex `/works`, title.search candidate for DBLP no-DOI record 5 | 2026-11-20T19:01:18Z | 1 | 7968 | `e87b9849ced95ae3f4cc89f399adc473c934a2a5eacb45067ac2106ab978ed6f` |
| `openalex/openalex-works-second-part09.json` | OpenAlex `/works`, title.search candidate for DBLP no-DOI record 6 | 2026-11-20T19:01:20Z | 1 | 4131 | `0c102caec39f763bef9b635bbe15722600d2a75a9c96a32d0c73b007209048ab` |
| `openalex/openalex-works-second-part10.json` | OpenAlex `/works`, title.search candidate for DBLP no-DOI record 7 | 2026-11-20T19:01:23Z | 1 | 5834 | `4bde79386fb01e2eb16b85e6dcee8c2e7fb3786057e1f0ab8095486350933ecb` |
| `openalex/openalex-works-second-part11.json` | OpenAlex `/works`, title.search candidate for DBLP no-DOI record 8 | 2026-11-20T19:01:26Z | 1 | 3261 | `7184bbe70a7434b13c7eef0cffb7abc741edf0198c5c7e64d7788e32484d6c1b` |
| `openalex/openalex-works-second-part12.json` | OpenAlex `/works`, title.search candidate for DBLP no-DOI record 9 | 2026-11-20T19:01:29Z | 1 | 5819 | `b4e21e80b6fc81616058c3458a8ca7d9cd84648b8a2fe5e04041bbd17789949f` |
| `openalex/openalex-works-second-part13.json` | OpenAlex `/works`, title.search candidate for DBLP no-DOI record 10 | 2026-11-20T19:01:32Z | 1 | 8748 | `44d026429a7f7ddaa16dd511941438aee598369885869641d923bc9e5cfcacc2` |
| `openalex/openalex-works-second-part14.json` | OpenAlex `/works`, preprint probe 1 (0 records) | 2026-11-20T19:02:24Z | 0 | 1366 | `3ac2c94998c103c8b0bb4e48869752668f63d32b11da1137769fe161882287ce` |
| `openalex/openalex-works-second-part15.json` | OpenAlex `/works`, preprint probe 2 (0 records) | 2026-11-20T19:02:27Z | 0 | 1394 | `705835f0ac2ad98c9dbc799a2668407b906627132764456c4abfd570b23a5355` |
| `openalex/openalex-works-second-part16.json` | OpenAlex `/works`, preprint probe 3 (0 records) | 2026-11-20T19:02:30Z | 0 | 1362 | `4aa76182559b1d3c5b19cd49bd943f502421d98b4dba93d3e53a46ba00d1ae4a` |
| `openalex/openalex-works-second-part17.json` | OpenAlex `/works`, preprint probe 4 (0 records) | 2026-11-20T19:02:32Z | 0 | 1266 | `941166b0ba9cc908cfd5067c583b41959384afc843a977bdb0494bd55fe0544e` |
| `openalex/openalex-works-second-part18.json` | OpenAlex `/works`, preprint probe 5 (0 records) | 2026-11-20T19:02:35Z | 0 | 1390 | `26f0a26d84575a387dee1fa3afd28e893bfc08e7bbcd47b1339a1e199674b943` |
| `openalex/openalex-works-second-part19.json` | OpenAlex `/works`, preprint probe 6 (0 records) | 2026-11-20T19:02:38Z | 0 | 1202 | `3151204b52b31ea034534824dbef2764c817239451372c1ea45213d930e2140a` |
| `openalex/openalex-works-second-part20.json` | OpenAlex `/works`, by DOI, 5 journal DOIs Crossref held and OpenAlex ISSN answers did not (e-mails redacted) | 2026-11-20T19:13:55Z | 5 | 64181 | `fd273607743376bec6ed898732a1ea8963a28f2f1883f685394cab5e068e303b` |
| `openalex/openalex-works-second-part21.json` | OpenAlex `/works`, by DOI, TMC article and its 2 TechRxiv preprint DOIs | 2026-11-20T19:05:17Z | 1 | 7322 | `d7fc5c271bfba871783867cd8f04f2a47eb8b2034319b69fd07b1498c84498c2` |
| `crossref/crossref-works-second-part01.json` | Crossref `/works`, by DOI, the 28 DOIs of the second DBLP sample | 2026-11-20T19:09:56Z | 28 | 31457 | `d7dd4a002271451aee4c9543dd29ed670df01884dd431099311dd46f1014160f` |
| `crossref/crossref-works-second-part02.json` | Crossref `/works`, ISSN 1046-8188 (ACM TOIS), 2021, 12 works | 2026-11-20T19:06:16Z | 12 | 14630 | `9cede953834397e25445ae42fadbf1e633b0a5b6f90ad5cb33de09a9e0ae8c47` |
| `crossref/crossref-works-second-part03.json` | Crossref `/works`, ISSN 1536-1233 (IEEE TMC), 2021, 4 works | 2026-11-20T19:06:18Z | 4 | 4836 | `367a18bb3db6fa76ed6deedd7d141c26b888560aa69323e7e5228881d11d674e` |
| `crossref/crossref-works-second-part04.json` | Crossref `/works`, by DOI, 5 journal DOIs OpenAlex held and Crossref ISSN answers did not | 2026-11-20T19:06:22Z | 5 | 6629 | `cbf5f307b0a8e7c46c340d42162b671d31fdd8b18b531eaac26de173b66bc127` |
| `crossref/crossref-works-second-part05.json` | Crossref `/works`, query.bibliographic candidate for DBLP no-DOI record 1 | 2026-11-20T19:03:52Z | 1 | 1054 | `08fbde7af848742ed6070b4dc444438a1558f88c0243cc31a1de7481675a47c0` |
| `crossref/crossref-works-second-part06.json` | Crossref `/works`, query.bibliographic candidate for DBLP no-DOI record 2 | 2026-11-20T19:03:55Z | 1 | 507 | `aa1c1c54108369983272b35f1a6541cdc8eab50c13290e1493376d6607a82652` |
| `crossref/crossref-works-second-part07.json` | Crossref `/works`, query.bibliographic candidate for DBLP no-DOI record 3 | 2026-11-20T19:03:58Z | 1 | 1441 | `eb4191324ab70baabb8d324378fc9cfac2bafb76cdb6ac5b3bdbe4923af3bd2a` |
| `crossref/crossref-works-second-part08.json` | Crossref `/works`, query.bibliographic candidate for DBLP no-DOI record 4 | 2026-11-20T19:04:01Z | 1 | 992 | `540a01c58a6a26ad93aaa4c03fc5fdb622bb90878b142a14554753da4894aa4d` |
| `crossref/crossref-works-second-part09.json` | Crossref `/works`, query.bibliographic candidate for DBLP no-DOI record 5 | 2026-11-20T19:04:04Z | 1 | 493 | `e33ba711545d6ca17ccc7fc6efb73165105029e709dbecfede2f42d38e931aa4` |
| `crossref/crossref-works-second-part10.json` | Crossref `/works`, query.bibliographic candidate for DBLP no-DOI record 6 | 2026-11-20T19:04:07Z | 1 | 734 | `38e527c33abfab05bb7864681015db455a1b9e886af409943fc81572188c1b72` |
| `crossref/crossref-works-second-part11.json` | Crossref `/works`, query.bibliographic candidate for DBLP no-DOI record 7 | 2026-11-20T19:04:10Z | 1 | 904 | `d4e7baaa4ae16824c4ce475de9bc2659737a8ac22f5f575063eb831f08645cd0` |
| `crossref/crossref-works-second-part12.json` | Crossref `/works`, query.bibliographic candidate for DBLP no-DOI record 8 | 2026-11-20T19:04:13Z | 1 | 785 | `dc6b2c005d0630c3c79639abdaf059a7de3efdafb81df66f07b886b818b911bd` |
| `crossref/crossref-works-second-part13.json` | Crossref `/works`, query.bibliographic candidate for DBLP no-DOI record 9 | 2026-11-20T19:04:16Z | 1 | 641 | `820139a5fa2215705e39dfca684ccf2c64d1df78b3f0b5cbe842272dc4a92a7f` |
| `crossref/crossref-works-second-part14.json` | Crossref `/works`, query.bibliographic candidate for DBLP no-DOI record 10 | 2026-11-20T19:04:19Z | 1 | 2006 | `cc85aef91c273ef23599952987432a7f60bfb9cef7c14995f03b761bfef8b6d2` |
| `crossref/crossref-works-second-part15.json` | Crossref `/works`, relation probe, has-preprint, ISSN 1536-1233, 2021 | 2026-11-20T19:04:22Z | 1 | 1510 | `f23337f7dfa0a1c1065e62d0909b05148841eb06ae919023926251a80ad2ffef` |
| `crossref/crossref-works-second-part16.json` | Crossref `/works`, by DOI, TMC article and its 2 TechRxiv preprint DOIs | 2026-11-20T19:04:25Z | 3 | 2425 | `b68621a6def888caf098b6689fd94a50e181c8d136076f480b9c555c33e03621` |

Statistics (computed from the files with a scratch script, see the Phase 5 run record): DBLP 38 records, OpenAlex 60, Crossref 63 (including candidate and probe answers). 60 logical works: 38 conference papers (28 with a DOI in all three sources, 10 without a DOI in DBLP, of which 6 have no DOI anywhere and 4 have a preprint DOI in OpenAlex only) and 22 journal articles (OpenAlex and Crossref, no DBLP). Two further records (the TechRxiv preprints) exist in Crossref only. Author ORCID coverage: DBLP 18 of 168 mentions, OpenAlex 204 of 236 (non-candidate files), Crossref 13 of 266. Cross-year authors (first and second sample): 21 shared ORCID iDs and 35 shared normalized names over all sources; five names carry two different ORCID iDs inside the second sample (homonym cases). DOI overlap with the first sample: 0.

## Kept from Phase 3 (journal-article-shaped, NOT linked to the DBLP sample, 0 shared DOIs)

| file | origin and query | retrieved (UTC) | records | bytes | sha256 |
|---|---|---|---|---|---|
| `openalex/openalex-works-sample.json` | OpenAlex `/works`, filter ISSN 0001-0782 and publication_year 2020, sorted by publication_date asc, 25 per page, selected fields. Exact URL in the manifest. | 2026-11-19T19:20:43Z | 25 | 93330 | `8335499316c6fb929725af585f1c4ee55094763f88b486b1800312861ead812f` |
| `crossref/crossref-works-sample.json` | Crossref `/works`, filter ISSN 0001-0782 and published 2020-01 to 2020-03, sorted by issued asc, 25 rows, selected fields without abstract (with reference list). Exact URL in the manifest. | 2026-11-19T19:20:44Z | 25 | 65687 | `aec70a4e061b1de09cfb5b8684cb402dca475ecc090365972bac399fac038778` |

These Communications of the ACM works are the only journal-article-shaped records in the set, because the DBLP sample has none.

## SYNTHETIC (not ORCID data)

| file | origin | built (UTC) | records | bytes | sha256 |
|---|---|---|---|---|---|
| `orcid/orcid-SYNTHETIC-from-dblp-sample.xml` | Built offline by `datasets/scripts/build-orcid-synthetic.sh --build` from ORCID iDs and names that appear in the DBLP sample (CC0). ORCID record-3.0 element names, iD and name only. NOT ORCID DATA. | 2026-11-19T22:24:03Z | 25 | 16264 | `e0f43796bd991a9d085a84757e8e17981d1dd8b32d860207228de6cbd0de88af` |

The real ORCID source is the Public Data File (CC0 1.0, https://info.orcid.org/public-data-file-use-policy/ , read 2026-11-19). ORCID asks users to attribute ORCID as the source of the Public Data File, link back to that page, not modify data so as to make it misleading, and respect the privacy and publicity rights of the people in it. No real ORCID record is committed. ORCID Public API output is not used.

Total: 1966138 bytes (first sample, Phase 3 files and ORCID stubs 1413119 plus second sample 553019), under the 2000000 byte budget with 33862 bytes of headroom. Each file is under 500000 bytes. The validator limit was NOT changed.

Personal data: author names and optional ORCID iDs of real researchers appear in the DBLP, OpenAlex and Crossref samples (public bibliographic metadata under CC0 or Crossref's no-copyright statement), and the synthetic file repeats 25 iD and name pairs from DBLP. The second sample carries ORCID iDs also in Crossref records. No emails (author e-mail addresses in OpenAlex raw affiliation strings are redacted by the sampler and the validator fails on any e-mail address in a sample), credentials or secrets.
