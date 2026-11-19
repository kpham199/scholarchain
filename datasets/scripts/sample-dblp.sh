#!/usr/bin/env bash
# DBLP sample: first N compressed bytes of the published dump (HTTP Range), decompressed,
# cut at the last complete top-level record, closed with </dblp>.
# Why not the dblp search API: it sits behind a bot-challenge page (observed 2026-11-19); we do not bypass it.
set -euo pipefail
# Run from the repository root: bash datasets/scripts/sample-dblp.sh [--fetch]
source datasets/scripts/common.sh
ds_parse_args "$@"
URL="https://dblp.org/xml/dblp.xml.gz"
RANGE_BYTES=300000          # compressed bytes requested
XML_CAP=400000              # max uncompressed bytes kept BEFORE normalization (newlines, </dblp> are added after)
FINAL_BUDGET=500000         # per-sample budget on the final file
OUT="$DS_ROOT/samples/dblp/dblp-head-sample.xml"
ds_plan dblp "$URL (Range: bytes=0-$((RANGE_BYTES-1)))" "$XML_CAP (xml) / $RANGE_BYTES (compressed)" "$OUT" \
  "prefix of the dump, NOT a random sample; the whole file (about 1.1 GB) is never fetched"
[ "$DS_FETCH" -eq 1 ] || exit 0
mkdir -p "$(dirname "$OUT")"
ds_skip_if_present "$OUT" && exit 0
W="$(mktemp -d)"; trap 'rm -rf "$W"' EXIT
# hard bound: head -c stops reading at RANGE_BYTES+1 even if the server ignores Range or streams chunked
curl -sS --fail --max-time 60 -A "$DS_UA" -r "0-$((RANGE_BYTES-1))" "$URL" | head -c "$((RANGE_BYTES+1))" > "$W/part.gz" \
  || [ "${PIPESTATUS[0]}" -eq 23 ] || { echo "FAIL: curl error for $URL" >&2; exit 1; }
[ "$(ds_size "$W/part.gz")" -le "$RANGE_BYTES" ] || { echo "FAIL: range response over cap $RANGE_BYTES" >&2; exit 1; }
[ "$(ds_size "$W/part.gz")" -gt 0 ] || { echo "FAIL: empty response" >&2; exit 1; }
RAWSHA="$(ds_sha256 "$W/part.gz")"
# a truncated gzip stream is expected: gzip reports an error at the cut, so its status is ignored
gzip -dc "$W/part.gz" 2>/dev/null | head -c "$XML_CAP" > "$W/full.xml" || true
# the dump may glue records ("</incollection><incollection ..."); insert a newline between records
# (whitespace-only change between top-level elements) so the cut is record-exact
sed -E 's#</(article|inproceedings|proceedings|book|incollection|phdthesis|mastersthesis|www|data)><#</\1>\n<#g' "$W/full.xml" > "$W/norm.xml"
mv "$W/norm.xml" "$W/full.xml"
LAST="$(grep -n -E '^</(article|inproceedings|proceedings|book|incollection|phdthesis|mastersthesis|www|data)>' "$W/full.xml" | tail -1 | cut -d: -f1)"
{ head -n "$LAST" "$W/full.xml"; echo "</dblp>"; } > "$W/cut.xml"
# XML_CAP bounds the pre-normalization stream only; the final file must fit the per-sample budget
[ "$(ds_size "$W/cut.xml")" -le "$FINAL_BUDGET" ] || { echo "FAIL: final sample $(ds_size "$W/cut.xml") bytes exceeds per-sample budget $FINAL_BUDGET" >&2; exit 1; }
mv "$W/cut.xml" "$OUT"
RECS="$(grep -c -E '^<(article|inproceedings|proceedings|book|incollection|phdthesis|mastersthesis|www|data) ' "$OUT")"
ds_write_meta "$OUT" "$URL" "$XML_CAP" "$RECS" "first ${RANGE_BYTES} compressed bytes of dblp.xml.gz, decompressed, cut at last complete record, newline inserted between glued records" \
  "byte_cap_scope: pre-normalization decompressed stream only; newline insertions and closing </dblp> grow the final file (see bytes) up to the final_size_budget" \
  "final_size_budget: $FINAL_BUDGET" \
  "range_request: bytes=0-$((RANGE_BYTES-1))" "range_sha256: $RAWSHA"
