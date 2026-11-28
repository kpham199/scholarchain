#!/usr/bin/env bash
# experiments/phase16-er-gold/collect-er-eval.sh: derive the summary tables of one Phase 16 group 1
# run from its raw evaluator output. Reads only <run dir>/raw/; never changes it.
#
# Usage: bash experiments/phase16-er-gold/collect-er-eval.sh <run dir> [--out <dir>]
#   <run dir>   a run directory written by run-er-eval.sh (it must hold raw/SHA256SUMS)
#   --out <dir> where to write the tables (default <run dir>/derived). If the directory already
#               holds tables, the new ones must be byte-identical or the script fails (exit 1);
#               existing tables are never overwritten.
#
# Output:
#   summary.csv  one row per reported metric: part (dev|test), kind, unit basis, view, counts,
#                precision/recall/F1 with the evaluator's intervals, coverage, and the raw file and
#                line number the values were read from. Values are copied as printed, never
#                recomputed or rounded again.
#   summary.md   the same rows as a Markdown table, plus the run facts (rows, labels, split,
#                chosen thresholds) with their raw line numbers, and a base-size caveat (unsure rows
#                excluded, usable pairs, TEST size and its `different` count, all read from the raw
#                lines it cites; results exploratory). summary.csv carries no notes.
# Determinism: LC_ALL=C, no timestamps, no absolute paths in the output, fixed row order. Running
# it twice on the same raw files gives byte-identical tables.
#
# What it reads (EvalRunner text format, Runners.scala): the summary lines (rows/labeled, split,
# chosen thresholds), the HEADLINE section (held-out TEST part; blocks "<kind> / all paths (rows)"
# and "(one row per logical unit)"; the "path llm_adjudicated: NOT EVALUATED" lines), and the
# "researcher, DEV" and "researcher, TEST" threshold-sensitivity grids at the chosen thresholds.
# DEV numbers exist only for the researcher kind and only in the strict view, because that is all
# the evaluator prints for DEV; the tables say so instead of filling gaps.
set -euo pipefail
export LC_ALL=C

die() {
  printf '==> FAIL %s\n' "$*" >&2
  exit 1
}

[ $# -ge 1 ] || die "usage: collect-er-eval.sh <run dir> [--out <dir>]"
RUN_DIR="${1%/}"
shift
OUT="$RUN_DIR/derived"
while [ $# -gt 0 ]; do
  case "$1" in
    --out)
      [ $# -ge 2 ] || die "--out needs a value"
      OUT="${2%/}"
      shift 2
      ;;
    *) die "unknown argument: $1" ;;
  esac
done
RAW="$RUN_DIR/raw"
SRC=evaluation-raw.txt
[ -f "$RAW/SHA256SUMS" ] || die "$RAW/SHA256SUMS is missing (not a run directory of run-er-eval.sh)"
(cd "$RAW" && sha256sum -c --strict --quiet SHA256SUMS) || die "raw files differ from $RAW/SHA256SUMS; refusing to derive tables from modified raw output"
[ "$(tr -d '\r\n' <"$RAW/exit-status.txt")" = "0" ] || die "the evaluator run failed (exit-status.txt is not 0); no tables are derived"

TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT

awk -v src="raw/$SRC" -v csv="$TMP/summary.csv" -v facts="$TMP/facts.tsv" -v cav="$TMP/caveat.txt" '
  function trim(s) { gsub(/^[[:space:]]+|[[:space:]]+$/, "", s); return s }
  # "precision 1.000 [0.921, 1.000], recall 0.978 [0.887, 0.996], F1 0.989" or with n/a
  function metrics(s,   a, n) {
    P = PL = PH = R = RL = RH = F = ""
    if (match(s, /precision [^ ,]+ (\[[^]]*\]|n\/a)/)) {
      n = split(substr(s, RSTART, RLENGTH), a, /[ \[\],]+/); P = a[2]; PL = (n >= 4 ? a[3] : "n/a"); PH = (n >= 4 ? a[4] : "n/a")
    }
    if (match(s, /recall [^ ,]+ (\[[^]]*\]|n\/a)/)) {
      n = split(substr(s, RSTART, RLENGTH), a, /[ \[\],]+/); R = a[2]; RL = (n >= 4 ? a[3] : "n/a"); RH = (n >= 4 ? a[4] : "n/a")
    }
    if (match(s, /F1 [^ ,]+/)) { F = substr(s, RSTART + 3, RLENGTH - 3) }
  }
  function row(part, kind, basis, view, nrows, nunits, p, pl, ph, r, rl, rh, f, cov, line) {
    printf("%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%d\n", part, kind, basis, view, nrows, nunits, p, pl, ph, r, rl, rh, f, cov, src, line) > csv
  }
  function fact(k, v, line) { printf("%s\t%s\t%d\n", k, v, line) > facts }
  function two(x) { return sprintf("%.2f", x + 0) }
  BEGIN {
    printf("part,kind,unit_basis,view,n_rows,n_units,precision,precision_ci_low,precision_ci_high,recall,recall_ci_low,recall_ci_high,f1,coverage,raw_file,raw_line\n") > csv
    section = ""; block = ""
  }
  { sub(/\r$/, "") }
  /^rows [0-9]+, labeled [0-9]+ \(same [0-9]+, different [0-9]+, unsure [0-9]+\)$/ {
    fact("gold rows / labeled / same / different / unsure", $0, NR)
    split($0, q, /[^0-9]+/)
    # q: "" rows labeled same different unsure (leading empty field before the first number)
    printf("goldRows=%s\nsame=%s\ndifferent=%s\nunsure=%s\nrowsLine=%d\n", q[2], q[4], q[5], q[6], NR) > cav
    next
  }
  /^split seed [0-9]+ / {
    fact("split", $0, NR)
    if (match($0, /test [0-9]+ rows$/)) {
      split(substr($0, RSTART, RLENGTH), q, / /); printf("testRows=%s\nsplitLine=%d\n", q[2], NR) > cav
    }
    next
  }
  /^researcher thresholds chosen on DEV only: / {
    fact("thresholds", $0, NR)
    if (match($0, /accept [0-9.]+, review [0-9.]+/)) {
      split(substr($0, RSTART, RLENGTH), t, /[ ,]+/); chosenA = two(t[2]); chosenR = two(t[4])
    }
    next
  }
  /^WARNING: / { fact("warning", $0, NR); next }
  /^HEADLINE \(held-out TEST part only\)$/ { section = "test"; block = ""; next }
  /^ANALYSIS \(threshold sensitivity, not headline numbers\): researcher, DEV$/ { section = "devgrid"; block = ""; next }
  /^ANALYSIS \(threshold sensitivity, not headline numbers\): researcher, TEST$/ { section = "testgrid"; block = ""; next }
  /^(ERROR ANALYSIS|BY STRATUM|strata regenerated|CAVEAT)/ { if ($0 !~ /^CAVEAT/) section = ""; block = ""; next }
  section == "test" && /^(researcher identity|work resolution) \/ / {
    block = ""
    kind = ($0 ~ /^researcher/ ? "researcher" : "work")
    if ($0 ~ / \/ path llm_adjudicated: NOT EVALUATED/) {
      row("test", kind, "rows", "llm_adjudicated", "", "", "NOT EVALUATED", "", "", "NOT EVALUATED", "", "", "NOT EVALUATED", "", NR); next
    }
    if (match($0, / \/ all paths \((rows|one row per logical unit)\): [0-9]+ rows, [0-9]+ logical units$/)) {
      basis = ($0 ~ /\(rows\)/ ? "rows" : "units")
      split(substr($0, index($0, "): ") + 3), c, /[ ,]+/); nrows = c[1]; nunits = c[3]
      block = kind "|" basis; cov = ""
    }
    next
  }
  section == "test" && block != "" && basis == "rows" && /^  confusion \(label x outcome\): .*; different -> accepted [0-9]+, rejected [0-9]+, unresolved [0-9]+, conflict [0-9]+$/ {
    s = $0; sub(/^.*; different -> /, "", s); split(s, q, /[^0-9]+/)
    printf("testDifferent_%s=%d\ntestDifferentLine_%s=%d\n", kind, q[2] + q[3] + q[4] + q[5], kind, NR) > cav
    next
  }
  section == "test" && block != "" && /^  coverage \(decided \/ labeled\): / {
    s = $0; sub(/^  coverage \(decided \/ labeled\): /, "", s); sub(/;.*/, "", s); cov = s; next
  }
  section == "test" && block != "" && /^  (decided view|analysis, strict view|analysis, lenient view) / {
    view = ($0 ~ /decided view/ ? "decided" : ($0 ~ /strict view/ ? "strict" : "lenient"))
    metrics($0)
    row("test", kind, basis, view, nrows, nunits, P, PL, PH, R, RL, RH, F, (view == "decided" ? cov : ""), NR); next
  }
  section == "test" && /^[^ ]/ { block = ""; next }
  (section == "devgrid" || section == "testgrid") && /^  accept [0-9.]+ review [0-9.]+: strict P / {
    split(trim($0), g, /[ :]+/)
    # g: accept A review R strict P p R r F1 f coverage c unresolved u
    if (two(g[2]) == chosenA && two(g[4]) == chosenR) {
      part = (section == "devgrid" ? "dev" : "test-grid")
      row(part, "researcher", "rows", "strict-at-chosen-thresholds", "", "", g[7], "", "", g[9], "", "", g[11], g[13], NR)
      fact(part " grid cell at chosen thresholds", trim($0), NR)
    }
    next
  }
' "$RAW/$SRC"

grep -q '^dev,' "$TMP/summary.csv" || die "no DEV grid line at the chosen thresholds was found in raw/$SRC (format changed?)"
grep -q '^test,researcher,rows,decided,' "$TMP/summary.csv" || die "no TEST researcher decided-view line was found in raw/$SRC (format changed?)"
grep -q '^test,work,rows,decided,' "$TMP/summary.csv" || die "no TEST work decided-view line was found in raw/$SRC (format changed?)"

# Base-size caveat: every number in it is read from this run's raw lines (never hard-coded).
cv() {
  local v
  v="$(awk -F= -v k="$1" '$1 == k { v = $2 } END { print v }' "$TMP/caveat.txt" 2>/dev/null)"
  [[ "$v" =~ ^[0-9]+$ ]] || die "caveat value $1 was not found in raw/$SRC (format changed?)"
  printf '%s' "$v"
}
C_ROWS="$(cv goldRows)"
C_SAME="$(cv same)"
C_DIFF="$(cv different)"
C_UNSURE="$(cv unsure)"
C_ROWSLINE="$(cv rowsLine)"
C_TEST="$(cv testRows)"
C_SPLITLINE="$(cv splitLine)"
C_TDR="$(cv testDifferent_researcher)"
C_TDW="$(cv testDifferent_work)"
C_TDRL="$(cv testDifferentLine_researcher)"
C_TDWL="$(cv testDifferentLine_work)"
C_USABLE=$((C_SAME + C_DIFF))
C_TD=$((C_TDR + C_TDW))

{
  printf '# Phase 16 group 1: entity-resolution metrics on the gold set (derived table)\n\n'
  printf 'Generated by `experiments/phase16-er-gold/collect-er-eval.sh` from `raw/%s` of this run directory; every value is copied from the raw line cited. Raw file hashes: `raw/SHA256SUMS`. Provenance: `raw/provenance.json`.\n\n' "$SRC"
  printf '## Run facts\n\n| fact | raw text | raw line |\n|---|---|---|\n'
  awk -F'\t' '{ printf("| %s | `%s` | %s |\n", $1, $2, $3) }' "$TMP/facts.tsv"
  printf '\n## Metrics\n\n'
  printf 'Part `test` is the held-out TEST part (headline). Part `dev` is the DEV part at the thresholds chosen on DEV (researcher, strict view only: the evaluator prints no other DEV view). Part `test-grid` is the TEST sensitivity grid cell at the same thresholds, a consistency check against the `test` strict row, not a second headline. Intervals are as printed by the evaluator. Rows with `NOT EVALUATED` were not measured.\n\n'
  printf '| part | kind | unit basis | view | rows | units | precision | precision interval | recall | recall interval | F1 | coverage | raw line |\n'
  printf '|---|---|---|---|---|---|---|---|---|---|---|---|---|\n'
  tail -n +2 "$TMP/summary.csv" | awk -F',' '{
    pi = ($8 == "" ? "" : "[" $8 ", " $9 "]"); ri = ($11 == "" ? "" : "[" $11 ", " $12 "]")
    printf("| %s | %s | %s | %s | %s | %s | %s | %s | %s | %s | %s | %s | %s |\n", $1, $2, $3, $4, $5, $6, $7, pi, $10, ri, $13, $14, $16)
  }'
  printf '\nCaveats carried from the evaluator output and the Phase 5 gate: the queue is stratified (not a population sample); %s `different` rows in total (raw line %s); weights and thresholds are PROVISIONAL; the LLM adjudication path is NOT EVALUATED.\n' "$C_DIFF" "$C_ROWSLINE"
  printf '\n## Caveat: small, filtered base (results are exploratory)\n\n'
  printf '%s of the %s gold rows are labeled `unsure` and are excluded, so these metrics describe only the %s usable pairs (%s same, %s different) (raw line %s). The unsure rows are probably the harder cases. That is a hypothesis, not something this run measured; if it holds, the metrics overstate performance. The held-out TEST part has %s pairs (raw line %s), and only %s of them are labeled `different` (%s researcher, raw line %s; %s work, raw line %s), so the confidence intervals are wide. Treat these results as exploratory.\n' \
    "$C_UNSURE" "$C_ROWS" "$C_USABLE" "$C_SAME" "$C_DIFF" "$C_ROWSLINE" "$C_TEST" "$C_SPLITLINE" "$C_TD" "$C_TDR" "$C_TDRL" "$C_TDW" "$C_TDWL"
} >"$TMP/summary.md"

if [ -e "$OUT" ]; then
  for f in summary.csv summary.md; do
    [ -f "$OUT/$f" ] || die "$OUT exists but has no $f; refusing to write into it"
    cmp -s "$TMP/$f" "$OUT/$f" || die "$OUT/$f differs from a fresh derivation (tables are never overwritten)"
  done
  printf '==> RESULT tables in %s are byte-identical to a fresh derivation\n' "$OUT"
else
  mkdir -p "$OUT"
  cp "$TMP/summary.csv" "$TMP/summary.md" "$OUT/"
  printf '==> RESULT tables written to %s\n' "$OUT"
fi
