#!/usr/bin/env bash
# experiments/phase16-graph-fixture/compare-graph.sh: compare one Phase 16 group 2 run against the
# hand-derived experiments/phase16-graph-fixture/expected.tsv. Reads only <run dir>/raw/ and the
# committed expected file; never changes either.
#
# Usage: bash experiments/phase16-graph-fixture/compare-graph.sh <run dir> [--out <dir>]
#   --out <dir>  default <run dir>/derived. Existing tables are never overwritten: if they exist,
#                a fresh comparison must be byte-identical or the script fails.
#
# Raw inputs (written by run-graph-fixture.sh, hashed in raw/SHA256SUMS):
#   raw/_RUN.json        the pipeline's run report, copied byte for byte (counters)
#   raw/graph-dump.tsv   OPTIONAL table dump from the fixture hook, lines of
#                          edge<TAB>window<TAB>researcherIdA<TAB>researcherIdB<TAB>weight<TAB>first<TAB>last
#                          node<TAB>window<TAB>researcherId<TAB>degree<TAB>coreness<TAB>componentSize
#   raw/labels.tsv       OPTIONAL label<TAB>researcherId map written by the fixture hook from the
#                        fixture INPUT definition (who -> canonical ID), never from pipeline output
# Without graph-dump.tsv and labels.tsv, edge and node checks are NOT_COMPARED (never MATCH).
#
# Output: comparison.tsv (check_id, source, window, key, expected, observed, result) with result
#   MATCH | MISMATCH | MISSING (no observed value) | UNEXPECTED (observed edge or node that
#   expected.tsv does not list) | NOT_COMPARED; summary.md (counts per result and every non-MATCH
#   row). Exit 0 when the tables were written, whatever the results; the results are the finding.
set -euo pipefail
export LC_ALL=C

die() {
  printf '==> FAIL %s\n' "$*" >&2
  exit 1
}

[ $# -ge 1 ] || die "usage: compare-graph.sh <run dir> [--out <dir>]"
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
EXP=experiments/phase16-graph-fixture
RAW="$RUN_DIR/raw"
[ -f "$RAW/SHA256SUMS" ] || die "$RAW/SHA256SUMS is missing (not a run directory of run-graph-fixture.sh)"
(cd "$RAW" && sha256sum -c --strict --quiet SHA256SUMS) || die "raw files differ from $RAW/SHA256SUMS; refusing to compare modified raw output"
[ -f "$RAW/_RUN.json" ] || die "$RAW/_RUN.json is missing (the pipeline did not finish)"

TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT
# counters: name<TAB>value, one per line
grep -o '"name":"[^"]*","value":-\{0,1\}[0-9][0-9]*' "$RAW/_RUN.json" |
  sed -e 's/^"name":"//' -e 's/","value":/\t/' >"$TMP/counters.tsv" || true
[ -s "$TMP/counters.tsv" ] || die "no counters found in $RAW/_RUN.json"
DUMP=/dev/null
LABELS=/dev/null
HAVE_DUMP=0
if [ -f "$RAW/graph-dump.tsv" ] && [ -f "$RAW/labels.tsv" ]; then
  DUMP="$RAW/graph-dump.tsv"
  LABELS="$RAW/labels.tsv"
  HAVE_DUMP=1
fi

awk -F'\t' -v have_dump="$HAVE_DUMP" -v out="$TMP/rows.tsv" '
  FILENAME == ARGV[1] { sub(/\r$/, ""); cnt[$1] = $2; next }
  FILENAME == ARGV[2] { sub(/\r$/, ""); if ($0 != "") lab[$2] = $1; next }
  FILENAME == ARGV[3] {
    sub(/\r$/, "")
    if ($0 == "") next
    if ($1 == "edge") {
      a = ($3 in lab ? lab[$3] : "UNLABELED:" $3); b = ($4 in lab ? lab[$4] : "UNLABELED:" $4)
      if (b < a) { t = a; a = b; b = t }
      obsE[$2 SUBSEP a "|" b] = "weight=" $5 ";first=" $6 ";last=" $7
    } else if ($1 == "node") {
      n = ($3 in lab ? lab[$3] : "UNLABELED:" $3)
      obsN[$2 SUBSEP n] = "degree=" $4 ";coreness=" $5 ";component=" $6
    }
    next
  }
  {
    sub(/\r$/, "")
    if ($0 ~ /^#/ || $1 == "check_id" || $0 == "") next
    id = $1; src = $2; w = $3; key = $4; want = $5
    if (src == "counter") {
      if (w == "-") name = key
      else if (key ~ /^invariantFailure\./) { name = key; sub(/^invariantFailure\./, "invariantFailure." w ".", name) }
      else name = "window." w "." key
      got = (name in cnt ? cnt[name] : "")
      res = (got == "" ? "MISSING" : (got == want ? "MATCH" : "MISMATCH"))
      printf("%s\t%s\t%s\t%s\t%s\t%s\t%s\n", id, src, w, name, want, got, res) > out
    } else if (src == "edge" || src == "node") {
      if (!have_dump) { printf("%s\t%s\t%s\t%s\t%s\t\tNOT_COMPARED\n", id, src, w, key, want) > out; next }
      k = w SUBSEP key
      if (src == "edge") { got = (k in obsE ? obsE[k] : ""); seenE[k] = 1 } else { got = (k in obsN ? obsN[k] : ""); seenN[k] = 1 }
      res = (got == "" ? "MISSING" : (got == want ? "MATCH" : "MISMATCH"))
      printf("%s\t%s\t%s\t%s\t%s\t%s\t%s\n", id, src, w, key, want, got, res) > out
      if (src == "edge") expW[w] = 1; else expWN[w] = 1
    }
  }
  END {
    if (!have_dump) exit
    for (k in obsE) if (!(k in seenE)) { split(k, p, SUBSEP); printf("X-edge\tedge\t%s\t%s\t\t%s\tUNEXPECTED\n", p[1], p[2], obsE[k]) > out }
    for (k in obsN) if (!(k in seenN)) { split(k, p, SUBSEP); printf("X-node\tnode\t%s\t%s\t\t%s\tUNEXPECTED\n", p[1], p[2], obsN[k]) > out }
  }
' "$TMP/counters.tsv" "$LABELS" "$DUMP" "$EXP/expected.tsv"

{
  printf 'check_id\tsource\twindow\tkey\texpected\tobserved\tresult\n'
  # listed checks keep expected.tsv order; UNEXPECTED rows follow, sorted
  grep -v '^X-' "$TMP/rows.tsv" || true
  grep '^X-' "$TMP/rows.tsv" | sort || true
} >"$TMP/comparison.tsv"

{
  printf '# Phase 16 group 2: graph correctness on the hand-checkable fixture (derived table)\n\n'
  printf 'Generated by `experiments/phase16-graph-fixture/compare-graph.sh` from `raw/_RUN.json`%s of this run directory, against `experiments/phase16-graph-fixture/expected.tsv` (sha256 `%s`, derivation in `derivation.md`). Raw file hashes: `raw/SHA256SUMS`. Provenance: `raw/provenance.json`.\n\n' \
    "$([ "$HAVE_DUMP" = 1 ] && printf ' and `raw/graph-dump.tsv`')" "$(sha256sum "$EXP/expected.tsv" | cut -d' ' -f1)"
  printf '## Result counts\n\n| result | checks |\n|---|---|\n'
  tail -n +2 "$TMP/comparison.tsv" | cut -f7 | sort | uniq -c | awk '{ printf("| %s | %s |\n", $2, $1) }'
  printf '\n## Every check that is not MATCH\n\n| check | source | window | key | expected | observed | result |\n|---|---|---|---|---|---|---|\n'
  tail -n +2 "$TMP/comparison.tsv" | awk -F'\t' '$7 != "MATCH" { printf("| %s | %s | %s | %s | %s | %s | %s |\n", $1, $2, $3, $4, $5, $6, $7) }'
  printf '\nNOT_COMPARED means the run has no table dump, so the value was not measured. It is not a pass.\n'
} >"$TMP/summary.md"

if [ -e "$OUT" ]; then
  for f in comparison.tsv summary.md; do
    [ -f "$OUT/$f" ] || die "$OUT exists but has no $f; refusing to write into it"
    cmp -s "$TMP/$f" "$OUT/$f" || die "$OUT/$f differs from a fresh comparison (tables are never overwritten)"
  done
  printf '==> RESULT tables in %s are byte-identical to a fresh comparison\n' "$OUT"
else
  mkdir -p "$OUT"
  cp "$TMP/comparison.tsv" "$TMP/summary.md" "$OUT/"
  printf '==> RESULT tables written to %s\n' "$OUT"
fi
