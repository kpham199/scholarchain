# ORCID raw schema notes

Status: UNVERIFIED. Revised in Phase 4 step 1. The ORCID source is the PUBLIC DATA FILE (CC0 1.0). The Public API is NOT used and its output terms stay UNKNOWN. No real Public Data File content has been read. The one committed sample is SYNTHETIC (built from DBLP data, not ORCID data).
Raw shape only. Mapping to `modules/core` records is a candidate for domain-engineer to confirm.

Sources (all retrieved 2026-11-19)
- Use policy: https://info.orcid.org/public-data-file-use-policy/ (page modified 2024-11-14 per its page metadata)
- Working with the Public Data File: https://info.orcid.org/documentation/integration-guide/working-with-bulk-data/
- 2026 file listing (figshare API): https://api.figshare.com/v2/articles/34697766 ; record page https://orcid.figshare.com/articles/dataset/ORCID_Public_Data_File_2026/34697766
- Record XSDs (shape of the synthetic stubs): https://github.com/ORCID/orcid-model (`src/main/resources/record_3.0/record-3.0.xsd`, `person-3.0.xsd`, `personal-details-3.0.xsd`, `common_3.0/common-3.0.xsd`), MIT-style license in their headers. Read only; not committed.
- Public APIs Terms of Service: https://info.orcid.org/public-client-terms-of-service/ . It grants a limited license for non-commercial use of the Public APIs and does not state CC0 for API output. The API is not used.
- Local-only record (NOT committed, API output terms UNKNOWN): `datasets/local-untracked/orcid/orcid-demo-record.json`, ORCID's fictitious demonstration account.

## License and community norms (policy page, section "License and Use Guidelines")
- "The Public Data File is available under a Creative Commons CC0 1.0 Universal public domain dedication." ORCID "does not impose any conditions on access to and use of the Public Data File".
- ORCID can only waive rights it owns: the waiver does not apply to resources linked from an ORCID record (for example journal articles), and the underlying data elements remain subject to the rights of the individuals featured, including privacy and publicity.
- The CC0 waiver does not apply to the ORCID name, the ORCID service mark and ORCID logos (see ORCID Brand Guidelines).
- Community norms requested: (1) Spread the Word: attribute ORCID as the source of the Public Data File and link back to the policy page where technologically feasible; (2) Be Fair and Lawful: do not modify data so as to make it false, incomplete, defamatory or misleading; (3) Respect Others: respect privacy and publicity rights, in particular no email for junk mail, chain mail, spam or unsolicited bulk mail, and give people a chance to opt out if emailing for commercial or other purposes; (4) Keep us posted (optional feedback). No warranty, no liability.
- How this repository follows them: attribution is recorded in the manifest and `datasets/samples/README.md`; the synthetic sample is labelled SYNTHETIC in its file name, its XML comment, its `.meta` sidecar and the manifest, so it cannot be mistaken for ORCID data; no email is stored; the graph keeps only the iD and needed public identifiers.

## Privacy
ORCID records are personal data. No real-person ORCID record is committed. The synthetic sample carries 25 iD and name pairs that dblp.org already publishes under CC0 and nothing else (no email, biography, affiliation or works). The locally held, uncommitted API record is ORCID's demonstration account `0000-0002-1825-0097` ("Josiah Carberry", fictitious); keep it out of git (`.gitignore`).

## Public Data File (not downloaded)
The 2026 file (figshare record published 2026-10-22T08:03:59Z, DOI 10.23640/07243.34697766.v1, license field CC0) lists 12 files totalling 290,958,772,512 bytes (about 291 GB): `ORCID_2026_10_summaries.tar.gz` (57,290,954,546 bytes) and `ORCID_2026_10_activities_{0..9,X}.tar.gz` (11 files, 20 to 23 GB each). Per-file md5 values are published in the figshare API response. A Phase 3 note gave 581,917,545,024 bytes in 13 files; that double counted an article-level size field and is corrected here.
Layout per the bulk-data page: from 2018 on, the summaries tar has a root folder `ORCID_YYYY_MM_summaries/`, subfolders named by the last three characters of the iD, and one XML file per record, for example `ORCID_2020_10_summaries/001/0000-0000-0000-0001-summary.xml`. The activities archives hold, per record, the full activities in XML split by activity section; each of the 11 archives holds the records whose iD check character is 0-9 or X. Element-level contents of the 2026 files were NOT inspected.

## Why no real bounded sample
No official small sample file is listed in the figshare record (all 12 files are multi-GB). A tar.gz can only be read as a prefix; a prefix of the summaries archive would be arbitrary real people's full records, which must not be committed, and reading it means transferring tens of MB or more from a host we did not verify for range support. Decision: SYNTHETIC sample only; revisit with an approved mechanism (for example an approved filter job on a downloaded or cloud-hosted copy) when real linkage is needed.

## Synthetic sample
`datasets/samples/orcid/orcid-SYNTHETIC-from-dblp-sample.xml` (built offline by `datasets/scripts/build-orcid-synthetic.sh --build`). 25 `record:record` stubs inside our own wrapper `<synthetic-orcid-records>` (not an ORCID element). Namespaces and element names (`record:record`, `common:orcid-identifier` with `common:uri`, `common:path`, `common:host`, `person:person/person:name/personal-details:given-names|family-name`) follow the public ORCID record-3.0 XSDs. UNVERIFIED: whether the 2026 summary files use exactly this root and layout, and the ordering and attributes inside them. Name splitting is naive (family name = last word) and is a property of the synthetic builder, not of ORCID data.

## Record shape (observed locally in the API JSON, v3.0 `/record`; the Public Data File is XML)
Top level keys include `orcid-identifier{uri,path,host}`, `preferences`, `history`, `person`, `activities-summary`, with sections for `works`, `employments`, `educations`, `fundings`, `peer-reviews`, `keywords`, `external-identifiers`, etc.

| field | feeds (candidate) |
|---|---|
| `orcid-identifier.path` (the 16-character iD) | author identity, linkage key `orcid` |
| `person.name.given-names / family-name` | author name |
| `activities-summary.works.group[].work-summary[]` (`title`, `external-ids.external-id[]` with `external-id-type` such as `doi`, `external-id-value`, `publication-date`, `journal-title`) | work links to DOI |
| `activities-summary.employments`, `educations` (`organization`, `disambiguated-organization` with `disambiguation-source`) | affiliation |

Timestamps (`created-date`, `last-modified-date`) are epoch milliseconds in `value` in the JSON.

## Confirmed quirks
- ORCID iD format: four groups of four characters, `0000-0002-1825-0097`; the last character is a check character that may be `X` (seen in the DBLP sample: `0000-0003-3183-334X`). Store as text.
- Data visibility: only public items appear in the Public Data File.

## Linkage keys
`orcid` (iD), DOI inside `external-id` entries, disambiguated organization ids (source named in `disambiguation-source`; values such as ROR are not confirmed by a sample, check before use).
