#!/usr/bin/env bash
# load-tests/experiment-d/collect-load-d.sh: derived tables of ONE Experiment D run, computed only
# from that run's raw files. Owner: experiment-engineer.
#
# Usage: collect-load-d.sh <run dir> [--out <new dir>]
#   <run dir>  a run directory written by run-load-d.sh (holds raw/ and raw/SHA256SUMS)
#   --out      write the tables to <new dir> instead of <run dir>/derived (for a reproducibility
#              check: collect into a fresh directory and compare with cmp)
#
# Refuses (exit 3) when: raw/SHA256SUMS is missing, any listed raw file does not match it, a raw
# requests file exists that SHA256SUMS does not list, or the output directory already exists.
# Never overwrites anything. Requires: bash, awk, sort, sha256sum.
#
# Inputs (raw, written once by run-load-d.sh; '#' lines are column headers):
#   raw/levels.tsv          level planned duration_s start_utc end_utc start_ms end_ms status
#   raw/requests-c<C>-w<W>.tsv
#                           level worker seq question_idx request_id start_utc end_utc start_ms
#                           end_ms curl_exit http_code time_total_s error_code
#
# Definitions (stated once, used everywhere):
#   sent            raw request lines of the level (every request the runner started)
#   ok              curl_exit 0 and http_code 200
#   timeout         curl_exit 28 (the client --max-time expired; no HTTP status counted)
#   curl_exit_N     any other nonzero curl exit (connection refused, TLS, DNS, ...)
#   http_NNN        curl_exit 0 and http_code not 200 (for example http_503, http_504)
#   error_rate      (sent - ok) / sent
#   wall_s          (end_ms - start_ms) / 1000 of the level, from raw/levels.tsv
#   completed_per_s ok / wall_s          responses_per_s  (curl_exit 0) / wall_s
#   latency         time_total_s * 1000 as reported by curl (ms)
#   percentile      nearest rank: the ceil(p/100 * n)-th smallest value (n >= 1); no interpolation
#   p*_ok_ms        over ok requests only; p*_all_ms over every request with curl_exit 0
#   "-"             no value (no qualifying request); reported as NO RESULT in summary.md
set -euo pipefail
export LC_ALL=C

die() { echo "collect-load-d: $*" >&2; exit 3; }

[[ $# -ge 1 ]] || die "usage: collect-load-d.sh <run dir> [--out <new dir>]"
RUN_DIR="$1"; shift
OUT=""
while [[ $# -gt 0 ]]; do
  case "$1" in
    --out) [[ $# -ge 2 ]] || die "--out needs a directory"; OUT="$2"; shift 2 ;;
    *) die "unknown argument: $1" ;;
  esac
done
RAW="$RUN_DIR/raw"
[[ -d "$RAW" ]] || die "no raw directory: $RAW"
[[ -f "$RAW/SHA256SUMS" ]] || die "raw/SHA256SUMS missing: refusing unverified raw files"
[[ -f "$RAW/levels.tsv" ]] || die "raw/levels.tsv missing"
[[ -n "$OUT" ]] || OUT="$RUN_DIR/derived"
[[ ! -e "$OUT" ]] || die "output exists, refusing to overwrite: $OUT"

# 1. Raw integrity: every listed file matches, and every raw data file is listed.
(cd "$RAW" && sha256sum -c --quiet --strict SHA256SUMS) >/dev/null 2>&1 \
  || die "raw files do not match raw/SHA256SUMS"
shopt -s nullglob
for f in "$RAW"/levels.tsv "$RAW"/requests-*.tsv "$RAW"/preflight.tsv; do
  [[ -f "$f" ]] || continue
  b="${f##*/}"
  awk -v b="$b" '{ n = $2; sub(/^\*/, "", n); if (n == b) found = 1 } END { exit !found }' \
    "$RAW/SHA256SUMS" || die "raw file not listed in SHA256SUMS: $b"
done
REQ_FILES=("$RAW"/requests-*.tsv)

mkdir "$OUT"
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT

# All request lines, comments dropped.
if [[ ${#REQ_FILES[@]} -gt 0 ]]; then
  awk -F'\t' '!/^#/ && NF > 0' "${REQ_FILES[@]}" > "$TMP/all.tsv"
else
  : > "$TMP/all.tsv"
fi
awk -F'\t' 'NF >= 13 || /^#/ || NF == 0 { next } { bad = 1 } END { exit bad }' "$TMP/all.tsv" \
  || die "a raw request line has fewer than 13 fields"

# Nearest-rank percentile of a numerically sorted one-column file.
pct() { # <sorted file> <p>
  awk -v p="$2" '{ v[NR] = $1 } END {
    if (NR == 0) { print "-"; exit }
    r = p / 100 * NR; k = int(r); if (k < r) k++; if (k < 1) k = 1
    printf "%.1f\n", v[k] }' "$1"
}

SUMMARY="$OUT/summary.tsv"
ERRORS="$OUT/errors.tsv"
printf 'level\tplanned\tsent\tok\terrors\terror_rate\ttimeouts\twall_s\tcompleted_per_s\tresponses_per_s\tp50_ok_ms\tp95_ok_ms\tp99_ok_ms\tp50_all_ms\tp95_all_ms\tp99_all_ms\tstart_utc\tend_utc\tlevel_status\n' > "$SUMMARY"
printf 'level\tclass\tcount\tshare_of_sent\n' > "$ERRORS"

awk -F'\t' '!/^#/ && NF > 0' "$RAW/levels.tsv" > "$TMP/levels.tsv"
while IFS=$'\t' read -r level planned _dur start_utc end_utc start_ms end_ms status; do
  awk -F'\t' -v L="$level" '$1 == L' "$TMP/all.tsv" > "$TMP/lv.tsv"
  awk -F'\t' '$10 == 0 && $11 == 200 { printf "%.3f\n", $12 * 1000 }' "$TMP/lv.tsv" | sort -n > "$TMP/ok.txt"
  awk -F'\t' '$10 == 0 { printf "%.3f\n", $12 * 1000 }' "$TMP/lv.tsv" | sort -n > "$TMP/resp.txt"
  read -r sent ok timeouts resp < <(awk -F'\t' '
    { s++; if ($10 == 0) r++; if ($10 == 0 && $11 == 200) o++; if ($10 == 28) t++ }
    END { printf "%d %d %d %d\n", s, o, t, r }' "$TMP/lv.tsv")
  read -r errors erate wall cps rps < <(awk -v s="$sent" -v o="$ok" -v r="$resp" \
    -v a="$start_ms" -v b="$end_ms" 'BEGIN {
      e = s - o; er = (s > 0) ? sprintf("%.4f", e / s) : "-"
      w = (b - a) / 1000
      if (w > 0) { c = sprintf("%.3f", o / w); q = sprintf("%.3f", r / w) } else { c = "-"; q = "-" }
      printf "%d %s %.3f %s %s\n", e, er, w, c, q }')
  printf '%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\n' \
    "$level" "$planned" "$sent" "$ok" "$errors" "$erate" "$timeouts" "$wall" "$cps" "$rps" \
    "$(pct "$TMP/ok.txt" 50)" "$(pct "$TMP/ok.txt" 95)" "$(pct "$TMP/ok.txt" 99)" \
    "$(pct "$TMP/resp.txt" 50)" "$(pct "$TMP/resp.txt" 95)" "$(pct "$TMP/resp.txt" 99)" \
    "$start_utc" "$end_utc" "$status" >> "$SUMMARY"
  # Error breakdown: one row per class, sorted by class name.
  awk -F'\t' -v L="$level" -v s="$sent" '
    { c = ""
      if ($10 == 28) c = "timeout"
      else if ($10 != 0) c = "curl_exit_" $10
      else if ($11 != 200) c = "http_" $11
      if (c != "") n[c]++ }
    END { for (k in n) printf "%s\t%s\t%d\t%.4f\n", L, k, n[k], n[k] / s }' "$TMP/lv.tsv" \
    | sort -t$'\t' -k2,2 >> "$ERRORS"
done < "$TMP/levels.tsv"

# Requests whose level has no row in levels.tsv are reported, never dropped.
orphans="$(awk -F'\t' 'NR == FNR { L[$1] = 1; next } !($1 in L) { n++ } END { print n + 0 }' \
  "$TMP/levels.tsv" "$TMP/all.tsv")"

{
  echo "# Experiment D summary (derived)"
  echo
  echo "Computed by load-tests/experiment-d/collect-load-d.sh from raw/levels.tsv and raw/requests-*.tsv only;"
  echo "raw files verified against raw/SHA256SUMS. Definitions are in the collector header."
  echo "Raw request lines without a level row: $orphans"
  echo
  echo "| level | planned | sent | ok | error rate | timeouts | wall s | completed/s | p50 ok ms | p95 ok ms | p99 ok ms | start UTC | end UTC | status |"
  echo "|---|---|---|---|---|---|---|---|---|---|---|---|---|---|"
  awk -F'\t' 'NR > 1 {
    for (i = 11; i <= 13; i++) if ($i == "-") $i = "NO RESULT"
    printf "| %s | %s | %s | %s | %s | %s | %s | %s | %s | %s | %s | %s | %s | %s |\n",
      $1, $2, $3, $4, $6, $7, $8, $9, $11, $12, $13, $17, $18, $19 }' "$SUMMARY"
  echo
  echo "Errors by class (http_NNN = HTTP status; timeout = client --max-time; curl_exit_N = transport):"
  echo
  echo "| level | class | count | share of sent |"
  echo "|---|---|---|---|"
  awk -F'\t' 'NR > 1 { printf "| %s | %s | %s | %s |\n", $1, $2, $3, $4 }' "$ERRORS"
} > "$OUT/summary.md"

chmod a-w "$OUT"/* 2>/dev/null || true
echo "collect-load-d: wrote $OUT/summary.tsv, $OUT/errors.tsv, $OUT/summary.md"
