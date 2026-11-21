# DBLP raw schema notes

Status: VERIFIED against the committed sample and the dblp README, DTD and CHANGES (retrieved 2026-11-19). Revised in Phase 4 step 1.
Raw shape only. Record and serialization contracts in `modules/core` belong to domain-engineer; the "feeds" column below is a candidate mapping for that owner to confirm, not a contract.

Sources
- Dump: https://dblp.org/xml/dblp.xml.gz (directory listing https://dblp.org/xml/ , retrieved 2026-11-19)
- DTD: https://dblp.org/xml/dblp.dtd (retrieved 2026-11-19, 13134 bytes, sha256 `2d864498f9eef9298662df11e3874171ff24cd4a21ab5974f1369c90acdb1ef6`). A copy is committed as `datasets/schemas/dblp.dtd`, unmodified. Terms: the DTD's own header comment states that dblp metadata including its XML export formats is released under CC0 1.0 (https://creativecommons.org/publicdomain/zero/1.0/legalcode) and that the data may be copied and redistributed without asking permission. The header does not say in so many words that the DTD file itself is CC0; we rely on that header and on the README, and the human may prefer to drop the copy.
- Format change log: https://dblp.org/xml/CHANGES.txt (retrieved 2026-11-19)
- License text: https://dblp.org/xml/README.txt (retrieved 2026-11-19)
- robots.txt: https://dblp.org/robots.txt (retrieved 2026-11-19): `Crawl-delay: 4`, `Allow: /db`, disallows some paths. We fetch only the dump file.
- Sample: `datasets/samples/dblp/dblp-inproceedings-sigir-mobisys-2020-sample.xml` (see `datasets/samples/README.md` and the manifest `subset_rule`)

## Reachability (what a bounded legal fetch can reach)
- `dblp.xml.gz` is one gzip stream. HTTP Range works (`accept-ranges: bytes`), but only a PREFIX can be decoded; gzip cannot be entered in the middle.
- Order of the dump (observed in the first 40 MB compressed, about 370000 records counted by key family): `reference/` (incollection, book), `ms/`, `data/`, `dblpnote/` (3 article records), `series/`, then `conf/` (285297 inproceedings). No `journals/` key appeared. Where `journals/` starts is UNKNOWN. Consequence: the committed sample has inproceedings only and no journal articles.
- Per-record (`/rec/...xml`), per-venue (`/db/...xml`) and search API endpoints on dblp.org, dblp.uni-trier.de and dblp.dagstuhl.de answered HTTP 202 with a bot-challenge page on 2026-11-19. They are not used and not bypassed.
- `https://sparql.dblp.org/` is reachable but returns RDF-shaped results, and its usage terms were not verified. Not used.
- The dump is rebuilt several times a day; its prefix bytes change between rebuilds, so the sample is identified by its sha256 and the Range request's `range_sha256` in the `.meta` sidecar.

## File shape
Dump (as published): declaration `<?xml version="1.0" encoding="ISO-8859-1"?>` and `<!DOCTYPE dblp SYSTEM "dblp.dtd">`, root `<dblp>`, non-ASCII characters written as named entities.
Committed sample (after `datasets/scripts/dblp-filter.sh`): declaration `<?xml version="1.0" encoding="UTF-8"?>`, no DOCTYPE, root `<dblp>`, 152 `<inproceedings>` records, ASCII only.
- The dump may place records back to back on one line (`</inproceedings><inproceedings ...`). The filter splits them onto separate lines first; this is whitespace between top-level elements.
- Top-level record elements in the committed sample: `inproceedings` (152). The dump as a whole has other types (article, proceedings, book, incollection, phdthesis, mastersthesis, www, data) that are NOT represented in the committed sample; read the DTD (`<!ELEMENT article ...>` etc.) when implementing parsers.

## Character entities and DTD handling
- The dump uses 65 DTD-defined named entities (for example `&eacute;`, `&uuml;`), each defined in dblp.dtd as a numeric reference such as `<!ENTITY eacute "&#233;">`. A parser that does not load the DTD fails on them.
- The committed sample contains NO DTD-defined named entity and no DOCTYPE. The filter rewrote them to numeric character references (`&#233;` x7, `&#252;` x4, `&#214;` x2, `&#244;`, `&#243;`, `&#237;`, `&#232;`, `&#231;`, `&#228;` x1 each). The five XML predefined entities (`&amp;` x1 here) are untouched. The validator fails if a DOCTYPE or a named entity other than those five appears in any committed DBLP sample.
- A consumer without network access therefore parses the committed sample with any standard XML parser and no DTD. This is the only rewrite applied to text content; it is lossless (same code points).
- A consumer of the REAL dump without network access needs the DTD: use the committed copy `datasets/schemas/dblp.dtd`, or rerun the same rewrite (entity name to numeric reference using that DTD, see `datasets/scripts/dblp-filter.sh`). Official URL of the DTD: https://dblp.org/xml/dblp.dtd.

## Record attributes
| attribute | meaning | note |
|---|---|---|
| `key` | dblp record key, e.g. `conf/sigir/LuoYWS20` | unique record id, path-like. Linkage key `dblp_key`. |
| `mdate` | last modification date `YYYY-MM-DD` | use for incremental updates |
| `publtype` | optional publication type flag | not present on any record of the committed sample |

## Child elements seen in the committed sample (counts in 152 inproceedings)
| element | count | type | feeds (candidate) |
|---|---|---|---|
| `author` | 701 | text, optional attribute `orcid` (164 carry it, 144 distinct iDs) | author mention |
| `title` | 152 | text, ends with a period | work |
| `year` | 152 | integer text (all 2020) | work |
| `booktitle` | 152 | text (`SIGIR`, `MobiSys`) | venue |
| `pages` | 152 | text, e.g. `1269-1278` | work |
| `ee` | 172 | URL; 152 records have a `https://doi.org/<DOI>` ee, 20 records have a second ee | work, DOI linkage key |
| `url` | 152 | relative dblp path | provenance |
| `crossref` | 152 | key of the containing proceedings, e.g. `conf/sigir/2020` | venue link |

Not seen in the committed sample (so not confirmed from data): `journal`, `volume`, `number` (article fields), `editor`, `school`, `cite`, `note`. Check the DTD.

## Confirmed quirks
- Homonym disambiguation: author strings can carry a 4-digit suffix, e.g. `Raffaele Perego 0001` (175 author elements in the sample have one). The suffix is part of the dblp person name, not of the real name. Normalization must strip it for display but keep it for identity.
- The `orcid` attribute on `<author>`/`<editor>` was added to the format (CHANGES.txt: "Added 'orcid' attribute (implied) to elements <author> and <editor>"). It is optional; 164 of 701 author elements in the sample carry it.
- ORCID check character may be `X` (e.g. `0000-0003-3183-334X`). Treat the ORCID as a 16-character string, never as a number.
- No stable author id appears on the author element other than the optional ORCID. The dblp person id (pid) is not present in these records.

## Linkage keys
`dblp_key` (record), DOI (derived from `ee` when it starts with `https://doi.org/`; compare lowercased), `orcid` attribute (author-level, optional), author name string with homonym suffix. In the committed samples all 152 DBLP DOIs resolve in OpenAlex and in Crossref (see `datasets/samples/README.md`).

## Second sample (Phase 5, 2026-11-20)
- 38 more `inproceedings` of 2021 (24 `conf/aaai/`, 14 `conf/wcnc/`) from the SAME 40000000-byte prefix. 10 AAAI records have no DOI in any `ee` (workshop papers whose `ee` is a CEUR-WS or PMLR link, type `oa`). `ee` elements can carry a `type="oa"` attribute.
- `booktitle` is not only `AAAI`: workshop records use values such as `SafeAI@AAAI`, `SDU@AAAI` and `AffCon@AAAI` under the same `conf/aaai/` key family and a different `crossref` key (for example `conf/aaai/2021safeai`).
- 57 author elements carry a homonym suffix; 18 carry an `orcid` attribute.
- Reachability is unchanged: no `journals/` record is in the prefix, so there is no DBLP journal article in either sample.
