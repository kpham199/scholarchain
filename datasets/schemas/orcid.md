# ORCID raw schema notes

Status: UNVERIFIED. No ORCID sample is committed. One record of ORCID's fictitious demonstration account (anonymous public API call, retrieved 2026-11-19) is held locally under `datasets/local-untracked` and is NOT committed. Public Data File content NOT sampled.
Raw shape only. Mapping to `modules/core` records is a candidate for domain-engineer to confirm.

Sources
- Public Data File page: https://info.orcid.org/documentation/integration-guide/working-with-bulk-data/ (retrieved 2026-11-19)
- Use policy: https://info.orcid.org/public-data-file-use-policy/ (retrieved 2026-11-19)
- 2026 file listing (figshare API): https://api.figshare.com/v2/articles/34697766 (retrieved 2026-11-19)
- Local-only record (NOT committed, redistribution terms of API output UNKNOWN): `datasets/local-untracked/orcid/orcid-demo-record.json`
- Public APIs Terms of Service (includes the Anonymous API): https://info.orcid.org/public-client-terms-of-service/ (retrieved 2026-11-19). It grants a limited royalty-free license for non-commercial use of the Public APIs and states rate limits; it does not state CC0 for API output.

## Privacy
ORCID records are personal data. Nothing from ORCID is committed. The one locally held, uncommitted record is the ORCID demonstration account `0000-0002-1825-0097`, whose own record describes it as a fictitious person used for demonstrations ("Josiah Carberry"). Never commit records of real people. The use policy says to respect privacy and publicity rights, and not to use email addresses from the file for unsolicited bulk mail. The ScholarChain graph should store only the ORCID iD and public affiliation/work identifiers it needs, never emails.

## Record shape (observed, v3.0 `/record`)
Top level keys include `orcid-identifier{uri,path,host}`, `preferences`, `history`, `person`, `activities-summary`, with sections for `works`, `employments`, `educations`, `fundings`, `peer-reviews`, `keywords`, `external-identifiers`, etc.

| field | feeds (candidate) |
|---|---|
| `orcid-identifier.path` (the 16-character iD) | author identity, linkage key `orcid` |
| `person.name.given-names / family-name` | author name |
| `activities-summary.works.group[].work-summary[]` (`title`, `external-ids.external-id[]` with `external-id-type` such as `doi`, `external-id-value`, `publication-date`, `journal-title`) | work links to DOI |
| `activities-summary.employments`, `educations` (`organization`, `disambiguated-organization` with `disambiguation-source`) | affiliation |

Timestamps (`created-date`, `last-modified-date`) are epoch milliseconds in `value`.

## Confirmed quirks
- ORCID iD format: four groups of four characters, `0000-0002-1825-0097`; the last character is a check character that may be `X` (seen in DBLP sample: `0000-0002-4451-915X`). Store as text.
- Data visibility: only public items appear in the public API and the Public Data File.

## Linkage keys
`orcid` (iD), DOI inside `external-id` entries, disambiguated organization ids (source named in `disambiguation-source`; values such as ROR are not confirmed by the sample, check before use).

## Public Data File (not downloaded)
The 2026 file (https://orcid.figshare.com/articles/dataset/ORCID_Public_Data_File_2026/34697766, figshare record, published 2026-10-22T08:03:59Z, DOI 10.23640/07243.34697766.v1, license CC0) lists 13 files totalling 581,917,545,024 bytes (sum of the `size` fields from the figshare API response). Per-file md5 values are published there by figshare. This is far outside the C: disk budget, so Phase 3 does not fetch it.
