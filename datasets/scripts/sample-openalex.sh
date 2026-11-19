#!/usr/bin/env bash
# OpenAlex sample: 25 works of one journal (ISSN 0001-0782) in 2020, selected fields only.
# Anonymous request: no API key, no account. Do NOT create keys from this script.
# Run from the repository root: bash datasets/scripts/sample-openalex.sh [--fetch]
set -euo pipefail
source datasets/scripts/common.sh
ds_parse_args "$@"
URL='https://api.openalex.org/works?filter=primary_location.source.issn:0001-0782,publication_year:2020&sort=publication_date:asc&per-page=25&select=id,doi,ids,title,publication_year,publication_date,type,authorships,primary_location,referenced_works,cited_by_count,language'
CAP=200000
OUT="$DS_ROOT/samples/openalex/openalex-works-sample.json"
ds_plan openalex "$URL" "$CAP" "$OUT" "25 works, anonymous call, shares a free daily budget; one request only"
[ "$DS_FETCH" -eq 1 ] || exit 0
mkdir -p "$(dirname "$OUT")"
ds_skip_if_present "$OUT" && exit 0
ds_curl_capped "$URL" "$OUT" "$CAP"
RECS="$(grep -o '"id": *"https://openalex.org/W[0-9]*"' "$OUT" | wc -l | tr -d ' ')"
ds_write_meta "$OUT" "$URL" "$CAP" "$RECS" "OpenAlex /works filter ISSN 0001-0782, publication_year 2020, sorted by publication_date asc, per-page 25"
