# Committed samples

All files here except the ORCID file are REAL excerpts from the named sources, retrieved 2026-11-19. The ORCID file is SYNTHETIC. The authoritative record is `datasets/dataset-manifest.yaml`; each file also has a `.meta` sidecar written by the script that produced it. Checksums were computed with `sha256sum` on the files we hold.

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

Total: 1413119 bytes, under the 2000000 byte budget. Each file is under 500000 bytes.

Personal data: author names and optional ORCID iDs of real researchers appear in the DBLP, OpenAlex and Crossref samples (public bibliographic metadata under CC0 or Crossref's no-copyright statement), and the synthetic file repeats 25 iD and name pairs from DBLP. No emails, credentials or secrets.
