# datasets/

Owner: dataset-engineer. Input data contracts for ScholarChain: what data, where from, which version, which license, in what raw shape.

| path | content |
|---|---|
| `dataset-manifest.yaml` | one entry per dataset: source, license, snapshot, size, planned S3 prefixes, samples with sha256, subset rule, linkage keys, privacy notes |
| `schemas/` | raw schema notes per dataset (field meanings, candidate core mapping, confirmed quirks) and `dblp.dtd` (unmodified copy of the official DTD) |
| `samples/` | small excerpts that are committed (see `samples/README.md`); the ORCID file is SYNTHETIC |
| `local-untracked/` | local-only files that must NOT be committed (ORCID API record) |
| `scripts/` | bash scripts; run from the repository root |

## Scripts (all default to a dry run)

```
bash datasets/scripts/validate-manifest.sh                  # offline manifest and sample checks
bash datasets/scripts/sample-dblp.sh                        # prints the plan, no network
bash datasets/scripts/sample-dblp.sh --fetch                # ONE Range request (40 MB compressed, streamed, not stored), filtered by rule
bash datasets/scripts/sample-openalex-linked.sh --fetch     # looks up the DBLP sample's DOIs in OpenAlex, 6 requests, run after the DBLP step
bash datasets/scripts/sample-crossref-linked.sh --fetch     # same for Crossref, 4 requests
bash datasets/scripts/build-orcid-synthetic.sh --build      # offline: SYNTHETIC ORCID-shaped stubs from the DBLP sample
```

Second sample (Phase 5: AAAI and WCNC 2021, journal articles of ACM TOIS and IEEE TMC 2021, works without DOI links, a preprint/published pair). Run in this order, each is a dry run without `--fetch`:

```
bash datasets/scripts/sample-dblp-second.sh --fetch         # ONE Range request (the same 40 MB prefix); DBLP_PREFIX_GZ=<file> re-uses a prefix file already on disk, no network
bash datasets/scripts/sample-openalex-second.sh --fetch     # 19 requests, 2 s apart, anonymous; e-mail addresses in raw affiliation strings are redacted
bash datasets/scripts/sample-crossref-second.sh --fetch     # 16 requests, 2 s apart, public pool, no mailto
bash datasets/scripts/sample-openalex-second.sh --fetch     # again: 2 more requests (counterparts of the Crossref side)
```

`dblp-filter-second.sh` is the offline filter used by the second DBLP sampler. The first-sample scripts are unchanged.

Add `--force` to refetch although the output exists. `sample-openalex.sh` and `sample-crossref.sh` (Phase 3, CACM 2020) and `sample-orcid.sh` (local-only demo record, API output not for commit) are kept. `dblp-filter.sh` is the offline filter used by the DBLP sampler.

Every fetch is hard-capped (`head -c` on the stream, `curl --max-filesize` where used) and writes a `.meta` sidecar (URL, UTC time, cap, bytes, records, sha256). After a refetch, copy the new values into the manifest and rerun the validator. Scripts never create accounts or keys, never read credentials, send no email address (generic client name only), and never write to cloud storage. Polite-use rules for each source are cited in the manifest (`polite_use`).

## Rules
- A dataset without a recorded license is not used. Adding a source or license needs human approval (manifest field `human_approval`; the four sources were accepted at the Phase 3 gate, see `docs/agent-runs/phase-03/human-gate.md`).
- Full corpora are not fetched in this stage (DBLP about 1.1 GB, OpenAlex about 745 GB, ORCID Public Data File about 291 GB).
- Record and serialization contracts live in `modules/core` (domain-engineer). The schema notes here only suggest a mapping.
