#!/usr/bin/env bash
# Crossref sample linked to the DBLP sample: works looked up BY DOI (the DOIs of the committed DBLP sample).
# The abstract field is not selected (Crossref notes some abstracts may be copyrighted). The reference list is not selected either (about 5 KB per work; only references-count is kept) to stay inside the sample byte budget.
# Anonymous "public pool": no mailto, no token, no email. Public pool limits (read 2026-11-19 at
# https://www.crossref.org/documentation/retrieve-metadata/rest-api/access-and-authentication/): 5 requests per second, 1 concurrent.
# Crossref recommends the polite pool (mailto); we do not put a personal email into requests, so we stay in the public pool
# and send 4 sequential requests spaced by 2 seconds (38 DOIs each). Crossref notes that blocked users get HTTP 403.
# Run from the repository root: bash datasets/scripts/sample-crossref-linked.sh [--fetch] [--force]
set -euo pipefail
source datasets/scripts/common.sh
ds_parse_args "$@"
DBLP="$DS_ROOT/samples/dblp/dblp-inproceedings-sigir-mobisys-2020-sample.xml"
BATCH=38
CAP=200000
SEL='DOI,title,type,author,container-title,ISSN,issued,publisher,references-count,is-referenced-by-count,URL,subject'
[ -s "$DBLP" ] || { echo "FAIL: DBLP sample missing, run the DBLP sampler with --fetch first" >&2; exit 1; }
W="$(mktemp -d)"; trap 'rm -rf "$W"' EXIT
ds_dblp_dois "$DBLP" > "$W/dois.txt"
split -l "$BATCH" -d "$W/dois.txt" "$W/batch."
NB="$(ls "$W"/batch.* | wc -l | tr -d ' ')"
ds_plan crossref-linked "https://api.crossref.org/works?filter=doi:<doi>,doi:<doi>...(up to $BATCH)&rows=100&select=$SEL" "$CAP per request ($NB requests)" "$DS_ROOT/samples/crossref/crossref-works-by-dblp-doi-part<N>.json" "lookup by DOI list from the DBLP sample, anonymous public pool, spaced 2 s"
[ "$DS_FETCH" -eq 1 ] || exit 0
mkdir -p "$DS_ROOT/samples/crossref"
i=0
for b in "$W"/batch.*; do
  i=$((i+1))
  OUT="$DS_ROOT/samples/crossref/crossref-works-by-dblp-doi-part$i.json"
  ds_skip_if_present "$OUT" && continue
  [ "$i" -gt 1 ] && sleep 2
  FILTER="$(sed 's/^/doi:/' "$b" | paste -sd',')"
  URL="https://api.crossref.org/works?filter=$FILTER&rows=100&select=$SEL"
  ds_curl_capped "$URL" "$OUT" "$CAP"
  RECS="$(grep -o '"is-referenced-by-count":' "$OUT" | wc -l | tr -d ' ')"
  ds_write_meta "$OUT" "$URL" "$CAP" "$RECS" "Crossref /works by DOI filter, batch $i of $NB ($(wc -l < "$b" | tr -d ' ') DOIs requested), rows 100, no abstract" "requested_dois: $(wc -l < "$b" | tr -d ' ')"
done
