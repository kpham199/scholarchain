#!/usr/bin/env bash
# DBLP sample: a rule-based subset of real inproceedings records from the published dump.
# Method: HTTP Range request for the first RANGE_BYTES of dblp.xml.gz (dump prefix; gzip cannot be entered mid-stream),
# streamed through gzip and the filter script next to this one, which keeps records by an explicit rule (see that file
# and the manifest). Nothing but the filtered sample is written to disk. One request, hard-capped by curl -r and head -c.
# Why not the dblp search/per-record/per-venue endpoints: they sit behind a bot-challenge page (observed 2026-11-19); we do not bypass it.
# Why only inproceedings: in the dump prefix reachable by a bounded Range request, conf/ inproceedings appear but journal
# articles (journals/ keys) do not (see datasets/schemas/dblp.md, "Reachability").
# Run from the repository root: bash datasets/scripts/sample-dblp.sh [--fetch] [--force]
set -euo pipefail
source datasets/scripts/common.sh
ds_parse_args "$@"
URL="https://dblp.org/xml/dblp.xml.gz"
RANGE_BYTES=40000000        # compressed bytes requested (transfer only, streamed, never stored)
FINAL_BUDGET=500000         # per-sample budget on the final file
OUT="$DS_ROOT/samples/dblp/dblp-inproceedings-sigir-mobisys-2020-sample.xml"
ds_plan dblp "$URL (Range: bytes=0-$((RANGE_BYTES-1)))" "$RANGE_BYTES (compressed transfer) / $FINAL_BUDGET (final file)" "$OUT" \
  "rule: inproceedings, key conf/sigir/ or conf/mobisys/, year 2020, DOI ee, first 80 per venue in dump order; the whole file (about 1.1 GB) is never fetched"
[ "$DS_FETCH" -eq 1 ] || exit 0
mkdir -p "$(dirname "$OUT")"
ds_skip_if_present "$OUT" && exit 0
W="$(mktemp -d)"; trap 'rm -rf "$W"' EXIT
# hard bound: head -c stops reading at RANGE_BYTES+1 even if the server ignores Range or streams chunked.
# curl may exit 23 (write error) when head closes the pipe; that is tolerated, the size check below is the real bound.
set +e
curl -sS --fail --max-time 300 -A "$DS_UA" -r "0-$((RANGE_BYTES-1))" "$URL" | head -c "$((RANGE_BYTES+1))" > "$W/part.gz"
CURL_RC="${PIPESTATUS[0]}"
set -e
[ "$CURL_RC" -eq 0 ] || [ "$CURL_RC" -eq 23 ] || { echo "FAIL: curl exit $CURL_RC for $URL" >&2; exit 1; }
N="$(ds_size "$W/part.gz")"
[ "$N" -le "$RANGE_BYTES" ] || { echo "FAIL: range response over cap $RANGE_BYTES (server ignored Range?)" >&2; exit 1; }
[ "$N" -gt 0 ] || { echo "FAIL: empty response" >&2; exit 1; }
echo "  downloaded : $N compressed bytes (curl exit $CURL_RC)"
RAWSHA="$(ds_sha256 "$W/part.gz")"
# the filter decompresses the file itself; a truncated gzip stream is expected and its error status is ignored there
set +e
bash datasets/scripts/dblp-filter.sh "$W/part.gz" > "$W/sample.xml" 2> "$W/filter.log"
FILTER_RC=$?
set -e
[ "$FILTER_RC" -eq 0 ] || { echo "FAIL: filter step exit $FILTER_RC" >&2; cat "$W/filter.log" >&2; exit 1; }
sed 's/^/  filter     : /' "$W/filter.log"
[ "$(ds_size "$W/sample.xml")" -le "$FINAL_BUDGET" ] || { echo "FAIL: final sample $(ds_size "$W/sample.xml") bytes exceeds per-sample budget $FINAL_BUDGET" >&2; exit 1; }
if grep -q -P '[^\x00-\x7F]' "$W/sample.xml"; then echo "FAIL: non-ASCII byte in sample (entities must be numeric references)" >&2; exit 1; fi
RECS="$(grep -c '^<inproceedings ' "$W/sample.xml")"
[ "$RECS" -gt 0 ] || { echo "FAIL: no records matched the rule" >&2; exit 1; }
mv "$W/sample.xml" "$OUT"
ds_write_meta "$OUT" "$URL" "$RANGE_BYTES" "$RECS" "rule-based subset of dblp.xml.gz: inproceedings, key conf/sigir/ or conf/mobisys/, year 2020, DOI ee, first 80 per venue in dump order, entities rewritten to numeric references, DOCTYPE dropped" \
  "byte_cap_scope: compressed bytes requested with HTTP Range; the decompressed stream is filtered in a pipe and not stored" \
  "final_size_budget: $FINAL_BUDGET" \
  "range_request: bytes=0-$((RANGE_BYTES-1))" "range_downloaded_bytes: $N" "range_sha256: $RAWSHA"
