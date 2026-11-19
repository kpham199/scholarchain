# Committed samples

All files here are REAL excerpts from the named sources, retrieved 2026-11-19. None is synthetic. The authoritative record is `datasets/dataset-manifest.yaml`; each file also has a `.meta` sidecar written by the sampling script. Checksums below were computed with `sha256sum` on the files we hold.

| file | origin and query | retrieved (UTC) | records | bytes | sha256 |
|---|---|---|---|---|---|
| `dblp/dblp-head-sample.xml` | https://dblp.org/xml/dblp.xml.gz, HTTP Range bytes 0-299999, gunzipped, first 400000 bytes (cap on the pre-normalization stream; final file 400907 bytes, per-sample budget 500000), cut at last complete record, `</dblp>` appended, newline inserted between glued records. Not random: 989 incollection plus 2 book records. License CC0 1.0 (https://dblp.org/xml/README.txt). | 2026-11-19T19:21:13Z | 991 | 400907 | `213b07513de376162a566b767abd551a507f605b082c1ce63e3f3f57da3ebdd0` |
| `openalex/openalex-works-sample.json` | OpenAlex `/works`, filter ISSN 0001-0782 and publication_year 2020, sorted by publication_date asc, 25 per page, selected fields. Exact URL in the manifest. CC0 per https://docs.openalex.org/how-to-use-the-api/api-overview. | 2026-11-19T19:20:43Z | 25 | 93330 | `8335499316c6fb929725af585f1c4ee55094763f88b486b1800312861ead812f` |
| `crossref/crossref-works-sample.json` | Crossref `/works`, filter ISSN 0001-0782 and published 2020-01 to 2020-03, sorted by issued asc, 25 rows, selected fields without abstract. Exact URL in the manifest. Terms: https://www.crossref.org/documentation/retrieve-metadata/rest-api/ | 2026-11-19T19:20:44Z | 25 | 65687 | `aec70a4e061b1de09cfb5b8684cb402dca475ecc090365972bac399fac038778` |

No ORCID sample is committed: the redistribution terms of ORCID Public API output are UNKNOWN (see manifest, dataset `orcid`).

Total: 559924 bytes, under the 2 MB budget. Each file is under 500000 bytes.

The DBLP sample's own personal data: author names and 89 optional ORCID iD attributes of real researchers, published by dblp under CC0. The OpenAlex and Crossref samples contain author names and some ORCID iDs and affiliations in the same way.
