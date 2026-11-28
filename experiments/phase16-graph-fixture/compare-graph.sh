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
#   row, then the caveat below). Exit 0 when the tables were written, whatever the results; the
#   results are the finding.
# Refusals (exit 1, no tables written): raw files not matching raw/SHA256SUMS; a raw/ entry not
#   listed in SHA256SUMS (or not a regular file), or a malformed/duplicate SHA256SUMS line; no
#   _RUN.json, no counters in it, or a counter name repeated; expected.tsv not matching its pinned
#   sha256 (EXPECTED_SHA_PINNED) or malformed; only one of graph-dump.tsv and labels.tsv present; a
#   malformed graph-dump.tsv line, a repeated (window, pair) edge or (window, ID) node; a malformed
#   labels.tsv line or a repeated label or ID.
# Caveat (restated in summary.md): expected.tsv was derived by hand from the fixture definition
#   (derivation.md) by the same project (experiment-engineer), not produced independently. Its 82
#   checks (52 counter, 13 edge, 17 node) can show only that the pipeline reproduces those
#   hand-derived values on one small synthetic fixture.
# Offline self-test: experiments/phase16-graph-fixture/test-compare-graph.sh.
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
# expected.tsv as reviewed (82 checks: 52 counter, 13 edge, 17 node). A changed file is a new
# revision with its own reason (derivation.md, independence statement), so this pin changes with it.
EXPECTED_SHA_PINNED=b889f951d8b84908e92bf48114cf0161ee5f8054eb985b7c531a8dbf39bce6ce
[ -f "$EXP/expected.tsv" ] || die "$EXP/expected.tsv is missing (run from the repository root)"
EXPECTED_SHA="$(sha256sum "$EXP/expected.tsv" | cut -d' ' -f1)"
[ "$EXPECTED_SHA" = "$EXPECTED_SHA_PINNED" ] || die "$EXP/expected.tsv has sha256 $EXPECTED_SHA, pinned $EXPECTED_SHA_PINNED; refusing to compare against an unreviewed expected file"
awk -F'\t' '
  { sub(/\r$/, "") }
  /^#/ || $0 == "" { next }
  $1 == "check_id" { hdr++; next }
  NF != 6 || $1 == "" || $5 == "" || ($2 != "counter" && $2 != "edge" && $2 != "node") || ($1 in seen) { bad++; next }
  { seen[$1] = 1 }
  END { exit (hdr == 1 && bad == 0 ? 0 : 1) }
' "$EXP/expected.tsv" || die "$EXP/expected.tsv is malformed (one header, 6 tab-separated fields, source counter|edge|node, unique check_id)"
RAW="$RUN_DIR/raw"
[ -f "$RAW/SHA256SUMS" ] || die "$RAW/SHA256SUMS is missing (not a run directory of run-graph-fixture.sh)"
(cd "$RAW" && sha256sum -c --strict --quiet SHA256SUMS) || die "raw files differ from $RAW/SHA256SUMS; refusing to compare modified raw output"
[ -f "$RAW/_RUN.json" ] || die "$RAW/_RUN.json is missing (the pipeline did not finish)"

TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT
# Coverage (code-reviewer F1): sha256sum -c checks only the files it lists. Every entry of raw/
# other than SHA256SUMS must be a regular file listed exactly once, and every listed name must be a
# plain file name; so _RUN.json, graph-dump.tsv and labels.tsv are covered whenever they are read.
awk '{ sub(/\r$/, "") } $0 == "" { next }
  !/^[0-9a-f]{64}  [A-Za-z0-9._-]+$/ { bad++; next }
  { n = substr($0, 67); if (n in seen || n == "SHA256SUMS") bad++; seen[n] = 1; print n }
  END { exit (bad ? 1 : 0) }' "$RAW/SHA256SUMS" >"$TMP/listed.txt" ||
  die "$RAW/SHA256SUMS has malformed, duplicate or path-like lines"
sort -o "$TMP/listed.txt" "$TMP/listed.txt"
(cd "$RAW" && find . -mindepth 1 -maxdepth 1 ! -name SHA256SUMS -printf '%f\n') | sort >"$TMP/present.txt"
(cd "$RAW" && find . -mindepth 1 -maxdepth 1 ! -name SHA256SUMS ! -type f -printf '%f\n') >"$TMP/nonfile.txt"
[ ! -s "$TMP/nonfile.txt" ] || die "$RAW holds entries that are not regular files: $(tr '\n' ' ' <"$TMP/nonfile.txt")"
cmp -s "$TMP/listed.txt" "$TMP/present.txt" ||
  die "$RAW/SHA256SUMS does not list exactly the files in $RAW (unlisted: $(comm -13 "$TMP/listed.txt" "$TMP/present.txt" | tr '\n' ' ')); refusing to compare unhashed raw output"
# counters: name<TAB>value, one per line. A repeated name is refused (F3): keeping either value
# would hide the other.
grep -o '"name":"[^"]*","value":-\{0,1\}[0-9][0-9]*' "$RAW/_RUN.json" |
  sed -e 's/^"name":"//' -e 's/","value":/\t/' >"$TMP/counters.tsv" || true
[ -s "$TMP/counters.tsv" ] || die "no counters found in $RAW/_RUN.json"
DUPC="$(cut -f1 "$TMP/counters.tsv" | sort | uniq -d | head -n 3 | tr '\n' ' ')"
[ -z "$DUPC" ] || die "$RAW/_RUN.json repeats counter name(s): $DUPC"
DUMP=/dev/null
LABELS=/dev/null
HAVE_DUMP=0
if [ -f "$RAW/graph-dump.tsv" ] && [ -f "$RAW/labels.tsv" ]; then
  DUMP="$RAW/graph-dump.tsv"
  LABELS="$RAW/labels.tsv"
  HAVE_DUMP=1
elif [ -e "$RAW/graph-dump.tsv" ] || [ -e "$RAW/labels.tsv" ]; then
  die "$RAW has only one of graph-dump.tsv and labels.tsv; refusing to compare a partial table dump"
fi
if [ "$HAVE_DUMP" = 1 ]; then
  # F2: a repeated key would silently overwrite an observation, so duplicates are refused.
  awk -F'\t' '{ sub(/\r$/, "") } $0 == "" { next }
    !(($1 == "edge" && NF == 7 && $2 != "" && $3 != "" && $4 != "" && $5 ~ /^[0-9]+$/ && $6 ~ /^[0-9]+$/ && $7 ~ /^[0-9]+$/) ||
      ($1 == "node" && NF == 6 && $2 != "" && $3 != "" && $4 ~ /^[0-9]+$/ && $5 ~ /^[0-9]+$/ && $6 ~ /^[0-9]+$/)) { bad++; next }
    $1 == "edge" { a = $3; b = $4; if (b < a) { t = a; a = b; b = t }; k = "e" SUBSEP $2 SUBSEP a SUBSEP b }
    $1 == "node" { k = "n" SUBSEP $2 SUBSEP $3 }
    { if (k in seen) bad++; seen[k] = 1 }
    END { exit (bad ? 1 : 0) }' "$DUMP" || die "$DUMP has malformed or duplicate lines (edge needs 7 fields, node 6, non-empty window and IDs, numeric values; one edge per window and pair, one node per window and ID)"
  awk -F'\t' '{ sub(/\r$/, "") } $0 == "" { next }
    NF != 2 || $1 == "" || $2 == "" || ($2 in seenId) || ($1 in seenLab) { bad++ } { seenId[$2] = 1; seenLab[$1] = 1 }
    END { exit (bad ? 1 : 0) }' "$LABELS" || die "$LABELS has malformed or duplicate lines (label<TAB>researcherId; each label and each ID once)"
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
  read -r N_ALL N_CNT N_EDGE N_NODE < <(awk -F'\t' '{ sub(/\r$/, "") } /^#/ || $0 == "" || $1 == "check_id" { next }
    { a++; if ($2 == "counter") c++; else if ($2 == "edge") e++; else n++ } END { print a + 0, c + 0, e + 0, n + 0 }' "$EXP/expected.tsv")
  printf '\n## Caveat: what these checks show (results are exploratory)\n\n'
  printf -- '- The expected values in `expected.tsv` were derived by hand from the fixture definition (`derivation.md`) by the same project (experiment-engineer), not produced independently of it. `derivation.md` discloses that the hand-computed assertions in `PipelineSpec.scala` (spark-engineer) were read before the derivation was written.\n'
  printf -- '- `expected.tsv` lists %s checks: %s counter, %s edge and %s node checks.\n' "$N_ALL" "$N_CNT" "$N_EDGE" "$N_NODE"
  printf -- '- What a full MATCH would show: the pipeline at this commit reproduces those hand-derived values on one small synthetic fixture (8 researchers, 8 canonical works, windows 2020-2021, 2020-2020 and 2021-2021).\n'
  printf -- '- What it does not show: correctness at scale, on real DBLP or other source data, or on any other fixture; anything about performance; or that the derivation itself is free of error. A shared misreading of a definition by the derivation and the pipeline would still MATCH.\n'
  printf -- '- Treat these results as exploratory (manifest `results_use: exploratory`).\n'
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
