# DBLP raw schema notes

Status: VERIFIED against the committed sample and the dblp README/CHANGES (retrieved 2026-11-19).
Raw shape only. Record and serialization contracts in `modules/core` belong to domain-engineer; the "feeds" column below is a candidate mapping for that owner to confirm, not a contract.

Sources
- Dump: https://dblp.org/xml/dblp.xml.gz (directory listing https://dblp.org/xml/ , retrieved 2026-11-19)
- DTD: https://dblp.org/xml/dblp.dtd (listed in the directory; not committed, not fetched by our scripts)
- Format change log: https://dblp.org/xml/CHANGES.txt (retrieved 2026-11-19)
- License text: https://dblp.org/xml/README.txt (retrieved 2026-11-19)
- Sample: `datasets/samples/dblp/dblp-head-sample.xml` (see `datasets/samples/README.md`)

## File shape (observed in sample)
- Declaration `<?xml version="1.0" encoding="ISO-8859-1"?>` and `<!DOCTYPE dblp SYSTEM "dblp.dtd">`; root `<dblp>`.
- Non-ASCII characters appear as named entities (`&aacute;`, `&auml;`, `&eacute;` ...) that are defined in `dblp.dtd`. A parser must load the DTD (or map the entities) or it fails on them. The sample does not ship the DTD.
- The dump may place records back to back on one line (`</incollection><incollection ...`). Our sample script inserts a newline between top-level records; this is the only transformation.
- Top-level record elements seen in the sample: `incollection` (989), `book` (2). The dump as a whole has other types (the sampler's cut pattern lists article, inproceedings, proceedings, book, incollection, phdthesis, mastersthesis, www, data) that are NOT represented in the committed sample. UNKNOWN: field details of those types beyond what the DTD states; read the DTD when implementing parsers.

## Record attributes
| attribute | meaning | note |
|---|---|---|
| `key` | dblp record key, e.g. `reference/vision/Elder14` | unique record id, path-like. Linkage key `dblp_key`. |
| `mdate` | last modification date `YYYY-MM-DD` | use for incremental updates |
| `publtype` | optional publication type flag | sample: `encyclopedia` only |

## Child elements seen in sample (counts in 991 records)
| element | count | type | feeds (candidate) |
|---|---|---|---|
| `author` | 1010 | text, optional attribute `orcid` | author mention |
| `editor` | 3 | text, optional `orcid` | author mention (role editor) |
| `title` | 991 | text, ends with a period | work |
| `year` | 991 | integer text | work |
| `booktitle` | 990 | text | venue |
| `pages` | 534 | text, e.g. `159` or `815-819` | work |
| `ee` | 1002 | URL, often `https://doi.org/<DOI>` | work, DOI linkage key |
| `url` | 991 | relative dblp path | provenance |
| `crossref` | 455 | key of the containing proceedings/book | venue link |
| `publisher`, `isbn` | 2, 3 | text | venue (book) |

Not seen in the committed sample (so not confirmed from data): `journal`, `volume`, `number`, `school`, `cite`. Do not assume they behave as in older dump versions; check the DTD.

## Confirmed quirks
- Homonym disambiguation: author strings carry a 4-digit suffix, e.g. `Manish Singh 0001`, `Gaurav Srivastava 0004` (seen in sample). The suffix is part of the dblp person name, not of the real name. Normalization must strip it for display but keep it for identity.
- The `orcid` attribute on `<author>`/`<editor>` was added to the format (CHANGES.txt: "Added 'orcid' attribute (implied) to elements <author> and <editor>"). It is optional; 89 of the 1010 author elements in the sample carry it (the sample contains both digit-only and trailing `X` ORCIDs, e.g. `0000-0002-4451-915X`).
- ORCID check character may be `X` (ISO 7064 mod 11-2 style; sample shows `...915X` and `...350X`). Treat the ORCID as a 16-character string, never as a number.
- No stable author id appears on the author element in the sample other than the optional ORCID. The dblp person id (pid) is not present in these records. UNKNOWN whether the full dump carries `<www>` person records with the same keys; the sample has none.

## Linkage keys
`dblp_key` (record), DOI (derived from `ee` when it starts with `https://doi.org/`), `orcid` attribute (author-level, optional), author name string with homonym suffix.
