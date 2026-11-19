# datasets/

Owner: dataset-engineer. Input data contracts for ScholarChain: what data, where from, which version, which license, in what raw shape.

| path | content |
|---|---|
| `dataset-manifest.yaml` | one entry per dataset: source, license, snapshot, size, planned S3 prefixes, samples with sha256, subset rule, linkage keys, privacy notes |
| `schemas/` | raw schema notes per dataset (field meanings, candidate core mapping, confirmed quirks) |
| `samples/` | small real excerpts that are committed (see `samples/README.md`) |
| `local-untracked/` | local-only files that must NOT be committed (ORCID API record) |
| `scripts/` | bash scripts; run from the repository root |

## Scripts (all default to a dry run)

```
bash datasets/scripts/validate-manifest.sh            # offline manifest and sample checks
bash datasets/scripts/sample-dblp.sh                  # prints the plan, no network
bash datasets/scripts/sample-dblp.sh --fetch          # touches the network, bounded by byte caps
bash datasets/scripts/sample-dblp.sh --fetch --force  # refetch although the sample exists
```

Same for `sample-openalex.sh`, `sample-crossref.sh`, `sample-orcid.sh`. Each fetch is one request, capped with `curl --max-filesize` plus `head -c`, and writes a `.meta` sidecar (URL, UTC time, cap, bytes, records, sha256). After a refetch, copy the new values into the manifest and rerun the validator. Scripts never create accounts or keys, never read credentials, and never write to cloud storage.

## Rules
- A dataset without a recorded license is not used. Adding a source or license needs human approval (manifest field `human_approval`, currently PENDING).
- Full corpora are not fetched in this stage (DBLP about 1.1 GB, OpenAlex about 745 GB, ORCID about 582 GB).
- Record and serialization contracts live in `modules/core` (domain-engineer). The schema notes here only suggest a mapping.
