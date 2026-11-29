#!/usr/bin/env bash
# load-tests/experiment-d/collect-load-d.sh: derived tables of ONE Experiment D run, computed only
# from that run's raw files. Owner: experiment-engineer.
#
# Usage: collect-load-d.sh <run dir> [--out <new dir>]
#   <run dir>  a run directory written by run-load-d.sh (holds raw/ and raw/SHA256SUMS)
#   --out      write the tables to <new dir> instead of <run dir>/derived (for a reproducibility
#              check: collect into a fresh directory and compare with cmp)
#
# Refuses (exit 3) when: raw/SHA256SUMS or raw/levels.tsv is missing, any listed raw file does
# not match it, a raw data file exists that SHA256SUMS does not list, a raw request line has fewer
# than 13 fields or a raw scale line fewer than 10, a raw/levels.tsv or raw/phases.tsv row is
# short or malformed, the output directory already exists, or its parent does not exist (or it
# cannot be created). Every check runs before the output directory is created, so a refusal
# creates no output directory.
# Blank rows: a blank row in raw/levels.tsv or raw/phases.tsv is refused (exit 3, "short or
#   malformed"). A blank row in a request or scale file is NOT refused: it is skipped and counts
#   as no request (a whitespace-only row has 1 field and is refused as short).
# CRLF: there is no explicit CR handling. A file converted to CRLF after hashing fails
#   raw/SHA256SUMS, and a CRLF raw/SHA256SUMS is refused, both exit 3. A CRLF file whose hash
#   matches is passed to awk as is: with the Git Bash gawk 5.4 (which drops the CR on input,
#   observed 2026-11-28) levels, phases, request and scale files were all accepted and the derived
#   tables were byte-identical to the LF ones. With an awk that keeps the CR (INFERRED, not
#   tested), the CR stays in the last field: levels.tsv and phases.tsv rows then fail the status
#   pattern and are refused; request rows (last field error_code, unused in the tables) and scale
#   rows (last field time_total_s, read numerically) are accepted.
# Never overwrites anything. Requires: bash, awk, sort, sha256sum.
#
# Inputs (raw, written once by run-load-d.sh; '#' lines are column headers):
#   raw/levels.tsv          level planned duration_s start_utc end_utc start_ms end_ms status
#   raw/requests-c<C>-w<W>.tsv
#                           level worker seq question_idx request_id start_utc end_utc start_ms
#                           end_ms curl_exit http_code time_total_s error_code
#   raw/phases.tsv          phase planned start_utc end_utc start_ms end_ms status (optional)
#   raw/scale-w<W>.tsv      worker seq due_ms start_utc end_utc start_ms end_ms curl_exit
#                           http_code time_total_s (scale burst, GET /healthz; optional)
#   raw/scale-idle-w0.tsv   same columns: the idle-period /healthz trickle (optional)
# Scale tables: scale-summary.tsv and scale-per-minute.tsv have one row set per phase (burst,
#   idle), never mixed.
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
#   percentile      nearest rank: the ceil(p * n / 100)-th smallest value (n >= 1); no interpolation
#   p*_ok_ms        over ok requests only; p*_all_ms over every request with curl_exit 0
#   pct_note        nearest rank makes p95 the maximum when n_ok < 20, and p99 the maximum when
#                   n_ok < 100; the note says so ("-" when n_ok >= 100 or n_ok = 0)
#   "-"             no value (no qualifying request); reported as NO RESULT in summary.md
#   scale minute    the UTC minute (yyyy-mm-ddThh:mm) of a /healthz request's start time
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
[[ -d "$(dirname -- "$OUT")" ]] || die "output parent directory does not exist: $(dirname -- "$OUT")"

# 1. Raw integrity: every listed file matches, and every raw data file is listed.
(cd "$RAW" && sha256sum -c --quiet --strict SHA256SUMS) >/dev/null 2>&1 \
  || die "raw files do not match raw/SHA256SUMS"
shopt -s nullglob
for f in "$RAW"/levels.tsv "$RAW"/requests-*.tsv "$RAW"/preflight.tsv "$RAW"/phases.tsv "$RAW"/scale-*.tsv; do
  [[ -f "$f" ]] || continue
  b="${f##*/}"
  awk -v b="$b" '{ n = $2; sub(/^\*/, "", n); if (n == b) found = 1 } END { exit !found }' \
    "$RAW/SHA256SUMS" || die "raw file not listed in SHA256SUMS: $b"
done
REQ_FILES=("$RAW"/requests-*.tsv)
SCALE_FILES=("$RAW"/scale-*.tsv)

TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT

# 2. Field validation, all before the output directory is created, so a refusal leaves no
# derived/ directory behind.
# All request lines, comments dropped.
if [[ ${#REQ_FILES[@]} -gt 0 ]]; then
  awk -F'\t' '!/^#/ && NF > 0' "${REQ_FILES[@]}" > "$TMP/all.tsv"
else
  : > "$TMP/all.tsv"
fi
awk -F'\t' 'NF >= 13 || /^#/ || NF == 0 { next } { bad = 1 } END { exit bad }' "$TMP/all.tsv" \
  || die "a raw request line has fewer than 13 fields"
# Scale lines (burst raw/scale-w<W>.tsv and idle trickle raw/scale-idle-w<W>.tsv).
V_FILES=("$RAW"/scale-w*.tsv "$RAW"/scale-idle-w*.tsv)
if [[ ${#V_FILES[@]} -gt 0 ]]; then
  awk -F'\t' '/^#/ || NF == 0 || NF >= 10 { next } { bad = 1 } END { exit bad }' "${V_FILES[@]}" \
    || die "a raw scale line has fewer than 10 fields"
fi
# Level and phase rows, in the exact layout run-load-d.sh writes: levels.tsv 8 fields (level >= 1,
# planned >= 0, duration_s '-' or >= 0, start and end UTC, start and end epoch ms, status);
# phases.tsv 7 fields (phase name, planned >= 0, start and end UTC, start and end epoch ms, status).
# Every malformed row is refused; none is skipped.
row_check() { # <file> <expected fields> <kind>
  awk -F'\t' -v nf="$2" -v kind="$3" '
    function int_ok(x) { return x ~ /^[0-9]+$/ }
    function utc_ok(x) { return x ~ /^[0-9][0-9][0-9][0-9]-[0-9][0-9]-[0-9][0-9]T[0-9][0-9]:[0-9][0-9]:[0-9][0-9](\.[0-9]+)?Z$/ }
    /^#/ { next }
    { ok = (NF == nf)
      if (ok && kind == "level") ok = ($1 ~ /^[1-9][0-9]*$/) && int_ok($2) && ($3 == "-" || int_ok($3)) \
        && utc_ok($4) && utc_ok($5) && int_ok($6) && int_ok($7) && ($8 ~ /^[a-z][a-z-]*$/)
      if (ok && kind == "phase") ok = ($1 ~ /^[a-z][a-z-]*$/) && int_ok($2) && utc_ok($3) && utc_ok($4) \
        && int_ok($5) && int_ok($6) && ($7 ~ /^[a-z][a-z-]*$/)
      if (!ok) { printf "line %d\n", FNR; bad = 1; exit } }
    END { exit bad }' "$1"
}
bad_at="$(row_check "$RAW/levels.tsv" 8 level)" || die "raw/levels.tsv row is short or malformed ($bad_at)"
if [[ -f "$RAW/phases.tsv" ]]; then
  bad_at="$(row_check "$RAW/phases.tsv" 7 phase)" || die "raw/phases.tsv row is short or malformed ($bad_at)"
fi

mkdir -- "$OUT" 2>/dev/null || die "cannot create output directory: $OUT"

# Nearest-rank percentile of a numerically sorted one-column file: rank ceil(p * n / 100).
pct() { # <sorted file> <p>
  awk -v p="$2" '{ v[NR] = $1 } END {
    if (NR == 0) { print "-"; exit }
    r = p * NR / 100; k = int(r); if (k < r) k++; if (k < 1) k = 1
    printf "%.1f\n", v[k] }' "$1"
}
pct_note() { # <n>
  if (( $1 == 0 || $1 >= 100 )); then echo "-"
  elif (( $1 < 20 )); then echo "p95=max,p99=max (n_ok=$1<20)"
  else echo "p99=max (n_ok=$1<100)"; fi
}

SUMMARY="$OUT/summary.tsv"
ERRORS="$OUT/errors.tsv"
printf 'level\tplanned\tsent\tok\terrors\terror_rate\ttimeouts\twall_s\tcompleted_per_s\tresponses_per_s\tp50_ok_ms\tp95_ok_ms\tp99_ok_ms\tp50_all_ms\tp95_all_ms\tp99_all_ms\tstart_utc\tend_utc\tlevel_status\tpct_note\n' > "$SUMMARY"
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
  printf '%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\n' \
    "$level" "$planned" "$sent" "$ok" "$errors" "$erate" "$timeouts" "$wall" "$cps" "$rps" \
    "$(pct "$TMP/ok.txt" 50)" "$(pct "$TMP/ok.txt" 95)" "$(pct "$TMP/ok.txt" 99)" \
    "$(pct "$TMP/resp.txt" 50)" "$(pct "$TMP/resp.txt" 95)" "$(pct "$TMP/resp.txt" 99)" \
    "$start_utc" "$end_utc" "$status" "$(pct_note "$ok")" >> "$SUMMARY"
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

# Scale phase (GET /healthz): totals and per-UTC-minute client counts.
HAVE_SCALE=0
if [[ ${#SCALE_FILES[@]} -gt 0 ]]; then
  HAVE_SCALE=1
  printf 'phase\tminute_utc\tsent\tok\thttp_other\ttimeouts\tcurl_errors\n' > "$OUT/scale-per-minute.tsv"
  printf 'phase\tsent\tok\thttp_other\ttimeouts\tcurl_errors\twall_s\tachieved_per_min\tp50_ms\tp95_ms\tp99_ms\n' > "$OUT/scale-summary.tsv"
  for sp in burst idle; do # burst = raw/scale-w<W>.tsv, idle trickle = raw/scale-idle-w<W>.tsv
    if [[ "$sp" == burst ]]; then SP_FILES=("$RAW"/scale-w*.tsv); else SP_FILES=("$RAW"/scale-idle-w*.tsv); fi
    [[ ${#SP_FILES[@]} -gt 0 ]] || continue
    awk -F'\t' '!/^#/ && NF > 0' "${SP_FILES[@]}" > "$TMP/scale.tsv"
    awk -F'\t' -v P="$sp" '{ m = substr($4, 1, 16); s[m]++
        if ($8 == 0 && $9 == 200) o[m]++; else if ($8 == 0) h[m]++; else if ($8 == 28) t[m]++; else c[m]++ }
      END { for (m in s) printf "%s\t%s\t%d\t%d\t%d\t%d\t%d\n", P, m, s[m], o[m], h[m], t[m], c[m] }' "$TMP/scale.tsv" \
      | sort >> "$OUT/scale-per-minute.tsv"
    awk -F'\t' '$8 == 0 { printf "%.3f\n", $10 * 1000 }' "$TMP/scale.tsv" | sort -n > "$TMP/sresp.txt"
    read -r ssent sok sother stout scerr sfirst slast < <(awk -F'\t' '
      { n++; if ($8 == 0 && $9 == 200) o++; else if ($8 == 0) h++; else if ($8 == 28) t++; else c++
        if (f == "" || $6 < f) f = $6; if ($7 > l) l = $7 }
      END { printf "%d %d %d %d %d %s %s\n", n, o, h, t, c, (f == "" ? 0 : f), (l == "" ? 0 : l) }' "$TMP/scale.tsv")
    read -r swall srate < <(awk -v n="$ssent" -v a="$sfirst" -v b="$slast" 'BEGIN {
      w = (b - a) / 1000; printf "%.3f %s\n", w, (w > 0 ? sprintf("%.1f", n / w * 60) : "-") }')
    printf '%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\n' "$sp" \
      "$ssent" "$sok" "$sother" "$stout" "$scerr" "$swall" "$srate" \
      "$(pct "$TMP/sresp.txt" 50)" "$(pct "$TMP/sresp.txt" 95)" "$(pct "$TMP/sresp.txt" 99)" >> "$OUT/scale-summary.tsv"
  done
fi

{
  echo "# Experiment D summary (derived)"
  echo
  echo "Computed by load-tests/experiment-d/collect-load-d.sh from raw/ only; raw files verified against"
  echo "raw/SHA256SUMS. Definitions are in the collector header."
  echo
  echo "- Latency numbers come only from the query phase: the real query path (POST /v1/query, sync),"
  echo "  at low volume."
  echo "- Scale evidence comes only from the scale phase: GET /healthz, a liveness endpoint with no auth,"
  echo "  no LLM and no embedding. The task counts and ALB RequestCountPerTarget are not in this file;"
  echo "  they come from the scripts/evidence collectors for the phase windows below."
  echo "- With more than one replica, job, explain and evidence follow-ups and idempotency replays may"
  echo "  reach a different replica (in-memory state per replica, no ALB stickiness); the query phase"
  echo "  uses none of them. Spend caps count per process."
  echo "- Each query level is one burst of its planned requests that then drains; it is not a sustained"
  echo "  rate. With the default plan (level 1 x 6 requests, level 10 x 20), n is at most 6 and 20, so"
  echo "  p95 and p99 are the maximum or near it. A percentile marked (=max) is the largest value of"
  echo "  fewer than 20 (p95) or 100 (p99) ok requests."
  echo
  echo "Raw request lines without a level row: $orphans"
  if [[ -f "$RAW/phases.tsv" ]]; then
    echo
    echo "## Phases (UTC windows for the evidence collectors)"
    echo
    echo "| phase | planned | start UTC | end UTC | status |"
    echo "|---|---|---|---|---|"
    awk -F'\t' '!/^#/ && NF >= 7 { printf "| %s | %s | %s | %s | %s |\n", $1, $2, $3, $4, $7 }' "$RAW/phases.tsv"
  fi
  echo
  echo "## Query phase"
  echo
  echo "| level | planned | sent | ok | error rate | timeouts | wall s | completed/s | p50 ok ms | p95 ok ms | p99 ok ms | start UTC | end UTC | status |"
  echo "|---|---|---|---|---|---|---|---|---|---|---|---|---|---|"
  awk -F'\t' 'NR > 1 {
    for (i = 11; i <= 13; i++) if ($i == "-") $i = "NO RESULT"
    if ($4 > 0 && $4 < 20 && $12 != "NO RESULT") $12 = $12 " (=max, n=" $4 ")"
    if ($4 > 0 && $4 < 100 && $13 != "NO RESULT") $13 = $13 " (=max, n=" $4 ")"
    printf "| %s | %s | %s | %s | %s | %s | %s | %s | %s | %s | %s | %s | %s | %s |\n",
      $1, $2, $3, $4, $6, $7, $8, $9, $11, $12, $13, $17, $18, $19 }' "$SUMMARY"
  echo
  echo "Errors by class (http_NNN = HTTP status; timeout = client --max-time; curl_exit_N = transport):"
  echo
  echo "| level | class | count | share of sent |"
  echo "|---|---|---|---|"
  awk -F'\t' 'NR > 1 { printf "| %s | %s | %s | %s |\n", $1, $2, $3, $4 }' "$ERRORS"
  if (( HAVE_SCALE )); then
    echo
    echo "## Scale phase (GET /healthz; client-side counts only)"
    echo
    echo "burst = the paced burst (raw/scale-w<W>.tsv); idle = the idle-period trickle (raw/scale-idle-w0.tsv)."
    echo
    echo "| phase | sent | ok | other HTTP | timeouts | curl errors | wall s | achieved per min | p50 ms | p95 ms | p99 ms |"
    echo "|---|---|---|---|---|---|---|---|---|---|---|"
    awk -F'\t' 'NR > 1 { for (i = 9; i <= 11; i++) if ($i == "-") $i = "NO RESULT"
      printf "| %s | %s | %s | %s | %s | %s | %s | %s | %s | %s | %s |\n", $1, $2, $3, $4, $5, $6, $7, $8, $9, $10, $11 }' "$OUT/scale-summary.tsv"
    echo
    echo "Requests sent per UTC minute (client side; ALB RequestCountPerTarget = ALB count / healthy targets):"
    echo
    echo "| phase | minute UTC | sent | ok | other HTTP | timeouts | curl errors |"
    echo "|---|---|---|---|---|---|---|"
    awk -F'\t' 'NR > 1 { printf "| %s | %s | %s | %s | %s | %s | %s |\n", $1, $2, $3, $4, $5, $6, $7 }' "$OUT/scale-per-minute.tsv"
  fi
} > "$OUT/summary.md"

chmod a-w "$OUT"/* 2>/dev/null || true
echo "collect-load-d: wrote $(cd "$OUT" && ls | tr '\n' ' ')in $OUT"
