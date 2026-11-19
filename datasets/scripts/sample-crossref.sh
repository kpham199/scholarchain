#!/usr/bin/env bash
# Crossref sample: 25 works of one journal (ISSN 0001-0782), published 2020-01..2020-03.
# The abstract field is not selected (Crossref notes some abstracts may be copyrighted).
# Anonymous "public pool" request, no mailto, no token.
# Run from the repository root: bash datasets/scripts/sample-crossref.sh [--fetch]
set -euo pipefail
source datasets/scripts/common.sh
ds_parse_args "$@"
URL='https://api.crossref.org/works?filter=issn:0001-0782,from-pub-date:2020-01,until-pub-date:2020-03&sort=issued&order=asc&rows=25&select=DOI,title,type,author,container-title,ISSN,issued,publisher,reference,references-count,is-referenced-by-count,URL,subject'
CAP=200000
OUT="$DS_ROOT/samples/crossref/crossref-works-sample.json"
ds_plan crossref "$URL" "$CAP" "$OUT" "25 works, anonymous public pool, one request only"
[ "$DS_FETCH" -eq 1 ] || exit 0
mkdir -p "$(dirname "$OUT")"
ds_skip_if_present "$OUT" && exit 0
ds_curl_capped "$URL" "$OUT" "$CAP"
RECS="$(grep -o '"is-referenced-by-count":' "$OUT" | wc -l | tr -d ' ')"
ds_write_meta "$OUT" "$URL" "$CAP" "$RECS" "Crossref /works filter issn 0001-0782, published 2020-01 to 2020-03, sorted by issued asc, rows 25"
