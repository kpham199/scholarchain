# OpenAlex raw schema notes

Status: VERIFIED against the committed sample and OpenAlex docs (retrieved 2026-11-19).
Raw shape only. Mapping to `modules/core` records is a candidate for domain-engineer to confirm.

Sources
- API overview: https://docs.openalex.org/how-to-use-the-api/api-overview (retrieved 2026-11-19; states "all data is CC0")
- Snapshot description: https://docs.openalex.org/download-all-data/openalex-snapshot (retrieved 2026-11-19)
- Sample: `datasets/samples/openalex/openalex-works-sample.json`

## Response shape (observed)
`{"meta": {...}, "results": [ <work>, ... ]}`. `meta.notice` states that anonymous requests share a free daily budget per IP. Our sampler sends one anonymous request and never creates API keys.

## Work fields in the sample (selected with `select=`)
| field | type | feeds (candidate) |
|---|---|---|
| `id` | URL string `https://openalex.org/W<digits>` | work id (linkage key `openalex_id`) |
| `doi` | URL string `https://doi.org/<doi>` (a URL, not a bare DOI) | DOI linkage key |
| `ids` | object: `openalex`, `doi`, `mag` observed | cross-ids |
| `title`, `publication_year`, `publication_date`, `type`, `language` | scalars | work |
| `authorships[]` | array: `author_position`, `author{id, display_name, orcid, observed_orcids}`, `institutions[]`, `countries`, `is_corresponding`, `raw_author_name`, `raw_affiliation_strings`, `raw_orcid`, `affiliations[]` | author mention, affiliation |
| `authorships[].institutions[]` | `id` (`https://openalex.org/I...`), `display_name`, `ror`, `country_code`, `type`, `lineage` | affiliation (ROR is a linkage key) |
| `primary_location` | object (source/venue info) | venue |
| `referenced_works[]` | array of work id URLs | citations (edges) |
| `cited_by_count` | integer | metric only (do not store as edge truth) |

## Confirmed quirks
- `doi` and `orcid` are full URLs (`https://doi.org/...`, `https://orcid.org/...`); strip the prefix to compare with DBLP or Crossref values.
- `author.id` can be `null` while `display_name` is set (seen in the sample: an author with `"id": null`). An author mention may therefore lack an OpenAlex author id.
- `author.orcid` can be `null`; `observed_orcids` is an array.
- `ids.mag` appears for works in the sample (Microsoft Academic Graph id); do not rely on it for new works. UNKNOWN: its presence across the full snapshot.

## Linkage keys
`openalex_id` (work W..., author A..., institution I...), DOI, ORCID, ROR.

## Full-corpus facts (cited, not downloaded)
The snapshot page (retrieved 2026-11-19) states about 745 GB compressed JSON Lines (works alone about 615 GB) and about 626 million records per format as of the September 2026 release. The snapshot lives in the public S3 bucket `openalex` under `data/`. We do not download it in Phase 3.

## Quirks seen in the second sample (Phase 5, 2026-11-20)
- `type` takes the values `article`, `conference-paper` and `preprint` in the second sample. A preprint-typed record can be the arXiv or repository copy of a conference paper whose DBLP record has no DOI (the DOI is then an arXiv DOI such as `10.48550/arxiv.2012.14136`, or a repository DOI): the same title can therefore appear with a different DOI or with none.
- Workshop papers without any DOI (CEUR-WS) exist as OpenAlex works with `doi: null` and type `conference-paper`.
- OpenAlex merges preprint and published versions into one work, so a separate preprint record was not found for any of six probed journal titles.
- `authorships[].raw_affiliation_strings` and `affiliations[].raw_affiliation_string` can contain author e-mail addresses (72 in two second-sample files). The committed samples have them replaced by `[email removed]`; see the `.meta` sidecar.
- `authorships[].author.orcid` is present for most authors of the journal articles (204 of 236 mentions in the non-candidate second-sample files).
- Records are 6 to 13 KB each with `referenced_works`.
