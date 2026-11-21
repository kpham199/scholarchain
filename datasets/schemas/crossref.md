# Crossref raw schema notes

Status: VERIFIED against the committed sample and Crossref docs (retrieved 2026-11-19).
Raw shape only. Mapping to `modules/core` records is a candidate for domain-engineer to confirm.

Sources
- REST API docs: https://www.crossref.org/documentation/retrieve-metadata/rest-api/ (retrieved 2026-11-19)
- Tips and bulk guidance: https://www.crossref.org/documentation/retrieve-metadata/rest-api/tips-for-using-the-crossref-rest-api/ (retrieved 2026-11-19)
- Sample: `datasets/samples/crossref/crossref-works-sample.json`

## Response shape (observed)
`{"status":"ok","message-type":"work-list","message-version":"1.0.0","message":{"facets":{},"total-results":N,"items":[...],"items-per-page":N,"query":{...}}}`.
In the sample query `total-results` was 75 and 25 items were returned (rows=25).

## Item fields in the sample (selected with `select=`)
| field | type | feeds (candidate) |
|---|---|---|
| `DOI` | string, bare DOI (no URL prefix) | work id (linkage key `doi`) |
| `title[]` | array of strings | work |
| `type` | e.g. `journal-article` | work |
| `author[]` | `given`, `family`, `sequence`, `affiliation[{name}]`, optional `ORCID` (absent from the committed sample: 0 occurrences) | author mention, affiliation |
| `container-title[]`, `ISSN[]`, `publisher` | arrays/strings | venue |
| `issued.date-parts` | `[[year, month, day]]`, may be shorter | work date |
| `reference[]` | objects with `key`, optional `DOI`, `unstructured`, `volume-title` ... | citations (edges only where `DOI` is present) |
| `references-count`, `is-referenced-by-count` | integers | metrics |
| `URL`, `subject[]` | strings | misc |

## Confirmed quirks
- DOIs keep the case the publisher deposited: the sample contains upper-case DOIs (for example `10.1109/TCC.2014.2350475` and `10.1109/COMPSAC.2018.00109`, inside `reference[]`). Compare DOIs case-insensitively (lower-case them for keys).
- In JSON, `/` is escaped as `\/`; a parser handles this, but naive `grep` on the file does not.
- Many `reference[]` entries have only `unstructured` text and no `DOI`: they cannot become citation edges without matching (entity-match policy belongs to entity-resolution-engineer).
- `abstract` is deliberately not selected by our sampler because the Crossref docs say some abstracts may be subject to copyright.
- `affiliation` is a list of `{name}` objects, often empty.

## Linkage keys
`doi`, `ORCID` (author-level, when deposited), `ISSN`, `prefix`/`member` (publisher).

## Full-corpus facts
The docs (retrieved 2026-11-19) say an annual public data file contains all the data and that Metadata Plus subscribers get monthly snapshots. The size and download location of the public data file are UNKNOWN (the page we tried, https://www.crossref.org/learn/public-data-file/, returned 404). Not used in Phase 3.

## Quirks seen in the second sample (Phase 5, 2026-11-20)
- `type` values: `proceedings-article`, `journal-article` and `posted-content` (TechRxiv preprints with their own DOIs, one with a `.v1` suffix and one without, for the same preprint).
- The published article names its preprints in `relation["has-preprint"]` (filter `relation.type:has-preprint`); the relation field is selected only in the relation probe file.
- Author `ORCID` is present for some journal authors (13 mentions, 10 distinct iDs in the second sample) as `http://orcid.org/...` URLs, unlike the first sample where it was absent.
- CEUR-WS and similar workshop papers without a DOI are not in Crossref; a `query.bibliographic` title query then returns an unrelated top hit (10 of 10 in the sample), so a top hit is never evidence of a match.
- `issued` can be year-only or year-month, so `sort=issued` order differs from OpenAlex `publication_date` order for the same journal and year.
- Two records had no `author` list at all.
