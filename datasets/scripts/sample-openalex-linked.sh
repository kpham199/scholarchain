#!/usr/bin/env bash
# OpenAlex sample linked to the DBLP sample: works looked up BY DOI (the DOIs of the committed DBLP sample).
# Anonymous request: no API key, no account, no email. Do NOT create keys from this script.
# Polite use (https://docs.openalex.org/how-to-use-the-api/rate-limits-and-authentication, read 2026-11-19): without a key
# the limit is 10 requests per second per IP, at most 100 OR values per filter, per_page max 100, and a daily budget.
# We send 6 requests, spaced by 2 seconds, with up to 30 DOIs each (a first try with 76 and a second with 38 DOIs per request exceeded the byte cap and were refused by the cap; works carry about 6.5 KB each with referenced_works).
# Run from the repository root: bash datasets/scripts/sample-openalex-linked.sh [--fetch] [--force]
set -euo pipefail
source datasets/scripts/common.sh
ds_parse_args "$@"
DBLP="$DS_ROOT/samples/dblp/dblp-inproceedings-sigir-mobisys-2020-sample.xml"
BATCH=30
CAP=300000
SEL='id,doi,ids,title,publication_year,publication_date,type,authorships,primary_location,referenced_works,cited_by_count,language'
[ -s "$DBLP" ] || { echo "FAIL: DBLP sample missing, run the DBLP sampler with --fetch first" >&2; exit 1; }
W="$(mktemp -d)"; trap 'rm -rf "$W"' EXIT
ds_dblp_dois "$DBLP" > "$W/dois.txt"
split -l "$BATCH" -d "$W/dois.txt" "$W/batch."
NB="$(ls "$W"/batch.* | wc -l | tr -d ' ')"
ds_plan openalex-linked "https://api.openalex.org/works?filter=doi:<up to $BATCH dois joined by |>&per_page=100&select=$SEL" "$CAP per request ($NB requests)" "$DS_ROOT/samples/openalex/openalex-works-by-dblp-doi-part<N>.json" "lookup by DOI list from the DBLP sample, anonymous, spaced 2 s"
[ "$DS_FETCH" -eq 1 ] || exit 0
mkdir -p "$DS_ROOT/samples/openalex"
i=0
for b in "$W"/batch.*; do
  i=$((i+1))
  OUT="$DS_ROOT/samples/openalex/openalex-works-by-dblp-doi-part$i.json"
  ds_skip_if_present "$OUT" && continue
  [ "$i" -gt 1 ] && sleep 2
  FILTER="doi:$(paste -sd'|' "$b" | sed 's/|/%7C/g')"
  URL="https://api.openalex.org/works?filter=$FILTER&per_page=100&select=$SEL"
  ds_curl_capped "$URL" "$OUT" "$CAP"
  RECS="$(grep -o '"id": *"https://openalex.org/W[0-9]*"' "$OUT" | wc -l | tr -d ' ')"
  ds_write_meta "$OUT" "$URL" "$CAP" "$RECS" "OpenAlex /works by DOI filter, batch $i of $NB ($(wc -l < "$b" | tr -d ' ') DOIs requested), per_page 100" "requested_dois: $(wc -l < "$b" | tr -d ' ')"
done
