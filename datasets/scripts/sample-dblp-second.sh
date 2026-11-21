#!/usr/bin/env bash
# DBLP SECOND sample (Phase 5): rule-based subset of real inproceedings records from the SAME 40 MB compressed prefix of
# the published dump that Phase 4 read (HTTP Range bytes=0-39999999). One request, hard-capped by curl -r and head -c.
# Venues conf/aaai/ and conf/wcnc/, year 2021 (different from the first sample: SIGIR and MobiSys, 2020). The rule is in the
# companion filter file and in the manifest (subset_rule_second). Nothing but the filtered sample is written to disk.
# No transfer beyond the 40 MB prefix is made or approved. DBLP journal articles (journals/ keys) are NOT reachable in this prefix.
# dblp.org robots.txt asks for Crawl-delay 4; this is a single request. No bot challenge is bypassed. No search/record endpoints are used.
# To re-use a prefix file that is already on disk (same bytes as the Range response) set DBLP_PREFIX_GZ=<path>; then no network is used.
# Needs the first sample file (author list for the overlap criterion), so run the first sampler first.
# Run from the repository root: bash datasets/scripts/sample-dblp-second.sh [--fetch] [--force]
set -euo pipefail
source datasets/scripts/common.sh
ds_parse_args "$@"
URL="https://dblp.org/xml/dblp.xml.gz"
RANGE_BYTES=40000000
FINAL_BUDGET=500000
FIRST="$DS_ROOT/samples/dblp/dblp-inproceedings-sigir-mobisys-2020-sample.xml"
OUT="$DS_ROOT/samples/dblp/dblp-second-aaai-wcnc-2021-sample.xml"
ds_plan dblp-second "$URL (Range: bytes=0-$((RANGE_BYTES-1)))" "$RANGE_BYTES (compressed transfer) / $FINAL_BUDGET (final file)" "$OUT" \
  "rule: inproceedings, key conf/aaai/ or conf/wcnc/, year 2021; per venue first 10 with DOI and a first-sample author, first 4 with DOI and none, first 10 without DOI; the whole file is never fetched"
[ "$DS_FETCH" -eq 1 ] || exit 0
[ -s "$FIRST" ] || { echo "FAIL: first DBLP sample missing" >&2; exit 1; }
mkdir -p "$(dirname "$OUT")"
ds_skip_if_present "$OUT" && exit 0
W="$(mktemp -d)"; trap 'rm -rf "$W"' EXIT
if [ -n "${DBLP_PREFIX_GZ:-}" ]; then
  [ -f "$DBLP_PREFIX_GZ" ] || { echo "FAIL: DBLP_PREFIX_GZ file missing" >&2; exit 1; }
  N="$(ds_size "$DBLP_PREFIX_GZ")"
  [ "$N" -le "$RANGE_BYTES" ] || { echo "FAIL: prefix file over cap $RANGE_BYTES" >&2; exit 1; }
  PREFIX="$DBLP_PREFIX_GZ"
  echo "  prefix     : re-using local file ($N bytes), no network"
else
  set +e
  curl -sS --fail --max-time 300 -A "$DS_UA" -r "0-$((RANGE_BYTES-1))" "$URL" | head -c "$((RANGE_BYTES+1))" > "$W/part.gz"
  CURL_RC="${PIPESTATUS[0]}"
  set -e
  [ "$CURL_RC" -eq 0 ] || [ "$CURL_RC" -eq 23 ] || { echo "FAIL: curl exit $CURL_RC for $URL" >&2; exit 1; }
  N="$(ds_size "$W/part.gz")"
  [ "$N" -le "$RANGE_BYTES" ] || { echo "FAIL: range response over cap $RANGE_BYTES (server ignored Range?)" >&2; exit 1; }
  [ "$N" -gt 0 ] || { echo "FAIL: empty response" >&2; exit 1; }
  PREFIX="$W/part.gz"
  echo "  downloaded : $N compressed bytes (curl exit $CURL_RC)"
fi
RAWSHA="$(ds_sha256 "$PREFIX")"
set +e
bash datasets/scripts/dblp-filter-second.sh "$PREFIX" "$FIRST" > "$W/sample.xml" 2> "$W/filter.log"
FILTER_RC=$?
set -e
[ "$FILTER_RC" -eq 0 ] || { echo "FAIL: filter step exit $FILTER_RC" >&2; cat "$W/filter.log" >&2; exit 1; }
sed 's/^/  filter     : /' "$W/filter.log"
[ "$(ds_size "$W/sample.xml")" -le "$FINAL_BUDGET" ] || { echo "FAIL: final sample exceeds per-sample budget $FINAL_BUDGET" >&2; exit 1; }
if grep -q -P '[^\x00-\x7F]' "$W/sample.xml"; then echo "FAIL: non-ASCII byte in sample (entities must be numeric references)" >&2; exit 1; fi
RECS="$(grep -c '^<inproceedings ' "$W/sample.xml")"
[ "$RECS" -gt 0 ] || { echo "FAIL: no records matched the rule" >&2; exit 1; }
mv "$W/sample.xml" "$OUT"
ds_write_meta "$OUT" "$URL" "$RANGE_BYTES" "$RECS" "rule-based subset of dblp.xml.gz (second sample): inproceedings, key conf/aaai/ or conf/wcnc/, year 2021; per venue first 10 with DOI and a first-sample author, first 4 with DOI and none, first 10 without DOI; entities rewritten to numeric references, DOCTYPE dropped" \
  "byte_cap_scope: compressed bytes requested with HTTP Range; the decompressed stream is filtered in a pipe and not stored" \
  "final_size_budget: $FINAL_BUDGET" \
  "range_request: bytes=0-$((RANGE_BYTES-1))" "range_downloaded_bytes: $N" "range_sha256: $RAWSHA"
