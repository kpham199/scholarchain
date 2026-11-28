#!/usr/bin/env bash
# experiments/phase16-graph-fixture/test-compare-graph.sh: offline self-test of compare-graph.sh.
# It runs no pipeline, no sbt, no network and no AWS. In a fresh mktemp directory (outside the
# repository, removed on exit) it builds a throwaway repository-shaped tree holding byte-identical
# COPIES of compare-graph.sh and expected.tsv, and throwaway run directories whose raw files are
# SYNTHETIC: they are generated from expected.tsv itself, so a "perfect" run matches by
# construction. They test the comparator's mechanics only; they are not pipeline output and not
# results. Checks:
#   1. a well-formed synthetic run gives exit 0, 82 MATCH and nothing else, and the caveat with
#      the counts read from expected.tsv (82 checks: 52 counter, 13 edge, 17 node);
#   2. a second comparison into the same directory is byte-identical; --out into a fresh
#      directory gives byte-identical tables;
#   3. a perturbed run (one counter changed, one counter and one edge removed, one extra edge)
#      gives exactly 79 MATCH, 1 MISMATCH, 2 MISSING, 1 UNEXPECTED;
#   4. a run without the table dump gives 52 MATCH and 30 NOT_COMPARED (never MATCH);
#   5. refusals (exit 1, no tables): raw file not matching SHA256SUMS; raw file not listed in
#      SHA256SUMS (an extra file, and _RUN.json itself); no _RUN.json; repeated counter name;
#      expected.tsv not matching its pin; dump without labels; labels without dump; malformed dump
#      line; empty window or ID field; duplicate edge (same window and pair, either order);
#      duplicate node; duplicate label ID; duplicate label; labels line with the wrong field count;
#   6. nothing was written under experiments/: the sha256 of every file under experiments/ and the
#      git status of experiments/ are the same before and after (the test stops if git or
#      sha256sum is missing or git status fails).
# Usage (from the repository root): bash experiments/phase16-graph-fixture/test-compare-graph.sh
set -euo pipefail
export LC_ALL=C

EXP=experiments/phase16-graph-fixture
CMP="$EXP/compare-graph.sh"
[ -f "$CMP" ] && [ -f "$EXP/expected.tsv" ] || {
  printf '==> FAIL run from the repository root (%s or %s/expected.tsv missing)\n' "$CMP" "$EXP" >&2
  exit 2
}
command -v git >/dev/null 2>&1 && command -v sha256sum >/dev/null 2>&1 || {
  printf '==> FAIL git and sha256sum are required for the nothing-written check\n' >&2
  exit 2
}
REPO="$(pwd -P)"
snapshot() { # sha256 of every file under experiments/, then git status; fails if either fails
  local h s
  h="$(find experiments -type f -print0 | sort -z | xargs -0 sha256sum --)" || return 1
  # scoped to experiments/: other owners may write elsewhere in the repository at the same time
  s="$(git status --porcelain --untracked-files=all -- experiments)" || return 1
  printf '%s\n--\n%s\n' "$h" "$s"
}
SNAP_BEFORE="$(snapshot)" || {
  printf '==> FAIL could not hash experiments/ or read git status\n' >&2
  exit 2
}
T="$(mktemp -d)"
trap 'rm -rf "$T"' EXIT
case "$(cd "$T" && pwd -P)/" in "$REPO"/*) printf '==> FAIL temp dir %s is inside the repository\n' "$T" >&2; exit 2 ;; esac
FAILS=0
NCHK=0
pass() { NCHK=$((NCHK + 1)); printf 'PASS %s\n' "$*"; }
fail() { NCHK=$((NCHK + 1)); FAILS=$((FAILS + 1)); printf 'FAIL %s\n' "$*"; }

W="$T/repo"
mkdir -p "$W/$EXP"
cp "$CMP" "$EXP/expected.tsv" "$W/$EXP/"
cmp -s "$CMP" "$W/$CMP" && cmp -s "$EXP/expected.tsv" "$W/$EXP/expected.tsv" || {
  printf '==> FAIL copies differ from the repository files\n' >&2
  exit 2
}
printf '==> comparator %s sha256 %s (tested as a byte-identical copy)\n' "$CMP" "$(sha256sum "$CMP" | cut -d' ' -f1)"
printf '==> expected %s/expected.tsv sha256 %s\n' "$EXP" "$(sha256sum "$EXP/expected.tsv" | cut -d' ' -f1)"

# synth <run dir> [awk filter on expected rows]: SYNTHETIC raw files built from expected.tsv.
synth() {
  local d="$1" drop="${2:-}"
  mkdir -p "$d/raw"
  awk -F'\t' -v drop="$drop" -v cnt="$d/cnt" -v dump="$d/raw/graph-dump.tsv" -v lab="$d/raw/labels.tsv" '
    /^#/ || $0 == "" || $1 == "check_id" { next }
    ("," drop ",") ~ ("," $1 ",") { next }
    $2 == "counter" {
      if ($3 == "-") n = $4
      else if ($4 ~ /^invariantFailure\./) { n = $4; sub(/^invariantFailure\./, "invariantFailure." $3 ".", n) }
      else n = "window." $3 "." $4
      printf("{\"group\":\"scholarchain.spark\",\"name\":\"%s\",\"value\":%s}\n", n, $5) > cnt
      next
    }
    $2 == "edge" {
      split($4, p, "|"); split($5, v, ";"); for (i in v) sub(/^[a-z]*=/, "", v[i])
      ids[p[1]] = 1; ids[p[2]] = 1
      printf("edge\t%s\tr:%s\tr:%s\t%s\t%s\t%s\n", $3, p[2], p[1], v[1], v[2], v[3]) > dump
      next
    }
    $2 == "node" {
      split($5, v, ";"); for (i in v) sub(/^[a-z]*=/, "", v[i]); ids[$4] = 1
      printf("node\t%s\tr:%s\t%s\t%s\t%s\n", $3, $4, v[1], v[2], v[3]) > dump
    }
    END { for (k in ids) printf("%s\tr:%s\n", k, k) > lab }
  ' "$W/$EXP/expected.tsv"
  { printf '{"schemaVersion":1,"synthetic":"test-compare-graph.sh","counters":['; paste -sd, "$d/cnt"; printf ']}\n'; } >"$d/raw/_RUN.json"
  rm -f "$d/cnt"
  printf '0\n' >"$d/raw/exit-status.txt"
}
sums() { (cd "$1/raw" && find . -maxdepth 1 -type f ! -name SHA256SUMS -printf '%f\n' | sort | xargs sha256sum -- | sed 's/ \*/  /' >SHA256SUMS); }
run_cmp() { (cd "$W" && bash experiments/phase16-graph-fixture/compare-graph.sh "$@"); }
counts() { tail -n +2 "$1/comparison.tsv" | cut -f7 | sort | uniq -c | awk '{ printf("%s=%s ", $2, $1) }'; }
refused() { # refused <label> <run dir> <stderr pattern>
  local rc=0
  run_cmp "$2" >"$2.out" 2>&1 || rc=$?
  if [ "$rc" -eq 1 ] && [ ! -e "$2/derived" ] && grep -q -- "$3" "$2.out"; then pass "5 $1 refused (exit 1, no tables)"; else fail "5 $1: exit $rc: $(cat "$2.out")"; fi
}

# 1. well-formed synthetic run
synth "$T/ok"; sums "$T/ok"
if run_cmp "$T/ok" >"$T/ok.out" 2>&1; then pass "1 comparator exit 0 on the synthetic run"; else fail "1 comparator failed: $(cat "$T/ok.out")"; fi
C="$(counts "$T/ok/derived" 2>/dev/null || true)"
[ "$C" = "MATCH=82 " ] && pass "1 result counts MATCH=82 only" || fail "1 result counts: '$C'"
S="$T/ok/derived/summary.md"
grep -q -F 'were derived by hand from the fixture definition (`derivation.md`) by the same project (experiment-engineer), not produced independently of it.' "$S" 2>/dev/null && pass "1 caveat: hand-derived by the same project" || fail "1 hand-derived caveat not found"
grep -q -F 'discloses that the hand-computed assertions in `PipelineSpec.scala` (spark-engineer) were read before the derivation' "$S" 2>/dev/null && pass "1 caveat: spec assertions read first" || fail "1 spec-read disclosure not found"
grep -q -F 'lists 82 checks: 52 counter, 13 edge and 17 node checks.' "$S" 2>/dev/null && pass "1 caveat: 82 = 52 counter + 13 edge + 17 node (read from expected.tsv)" || fail "1 check counts sentence not found"
grep -q -F 'What it does not show: correctness at scale, on real DBLP' "$S" 2>/dev/null && grep -q -F 'that the derivation itself is free of error' "$S" && pass "1 caveat: what it does not show" || fail "1 does-not-show sentence not found"
grep -q -F 'Treat these results as exploratory' "$S" 2>/dev/null && pass "1 results marked exploratory" || fail "1 exploratory marking not found"

# 2. determinism / no overwrite / fresh --out
if run_cmp "$T/ok" >"$T/ok2.out" 2>&1 && grep -q 'byte-identical' "$T/ok2.out"; then pass "2 second comparison byte-identical"; else fail "2 second comparison: $(cat "$T/ok2.out")"; fi
if run_cmp "$T/ok" --out "$T/ok-fresh" >"$T/ok3.out" 2>&1 && cmp -s "$T/ok/derived/comparison.tsv" "$T/ok-fresh/comparison.tsv" && cmp -s "$T/ok/derived/summary.md" "$T/ok-fresh/summary.md"; then pass "2 --out fresh directory byte-identical"; else fail "2 --out fresh: $(cat "$T/ok3.out")"; fi

# 3. perturbed run: C04 changed, W01 and E22 removed, one extra edge
synth "$T/pert" "W01,E22"
sed -i 's/"name":"canonical.authored.edges","value":15}/"name":"canonical.authored.edges","value":14}/' "$T/pert/raw/_RUN.json"
printf 'edge\t2021-2021\tr:Dee\tr:Fay\t1\t2021\t2021\n' >>"$T/pert/raw/graph-dump.tsv"
grep -q $'^Dee\t' "$T/pert/raw/labels.tsv" || printf 'Dee\tr:Dee\n' >>"$T/pert/raw/labels.tsv"
grep -q $'^Fay\t' "$T/pert/raw/labels.tsv" || printf 'Fay\tr:Fay\n' >>"$T/pert/raw/labels.tsv"
sums "$T/pert"
run_cmp "$T/pert" >"$T/pert.out" 2>&1 || true
C="$(counts "$T/pert/derived" 2>/dev/null || true)"
[ "$C" = "MATCH=79 MISMATCH=1 MISSING=2 UNEXPECTED=1 " ] && pass "3 perturbed run: MATCH=79 MISMATCH=1 MISSING=2 UNEXPECTED=1" || fail "3 perturbed counts: '$C' $(cat "$T/pert.out")"

# 4. no table dump
synth "$T/nodump"; rm -f "$T/nodump/raw/graph-dump.tsv" "$T/nodump/raw/labels.tsv"; sums "$T/nodump"
run_cmp "$T/nodump" >"$T/nodump.out" 2>&1 || true
C="$(counts "$T/nodump/derived" 2>/dev/null || true)"
[ "$C" = "MATCH=52 NOT_COMPARED=30 " ] && pass "4 no dump: MATCH=52 NOT_COMPARED=30" || fail "4 no-dump counts: '$C'"

# 5. refusals
synth "$T/mod"; sums "$T/mod"; printf 'tampered\n' >>"$T/mod/raw/_RUN.json"
refused "raw file not matching SHA256SUMS" "$T/mod" 'refusing to compare modified raw output'
synth "$T/norun"; rm -f "$T/norun/raw/_RUN.json"; sums "$T/norun"
refused "missing _RUN.json" "$T/norun" '_RUN.json is missing'
synth "$T/half"; rm -f "$T/half/raw/labels.tsv"; sums "$T/half"
refused "dump without labels" "$T/half" 'only one of graph-dump.tsv and labels.tsv'
synth "$T/lab-only"; rm -f "$T/lab-only/raw/graph-dump.tsv"; sums "$T/lab-only"
refused "labels without dump" "$T/lab-only" 'only one of graph-dump.tsv and labels.tsv'
synth "$T/extra"; sums "$T/extra"; printf 'unlisted\n' >"$T/extra/raw/extra.txt"
refused "raw file not listed in SHA256SUMS (extra file)" "$T/extra" 'does not list exactly the files'
synth "$T/unl"; sums "$T/unl"; grep -v '  _RUN.json$' "$T/unl/raw/SHA256SUMS" >"$T/unl.sums"; cp "$T/unl.sums" "$T/unl/raw/SHA256SUMS"
refused "_RUN.json not listed in SHA256SUMS" "$T/unl" 'does not list exactly the files'
synth "$T/dupc"; sed -i 's/]}$/,{"group":"other","name":"canonical.researcher.nodes","value":8}]}/' "$T/dupc/raw/_RUN.json"; sums "$T/dupc"
refused "repeated counter name (same value)" "$T/dupc" 'repeats counter name(s): canonical.researcher.nodes'
synth "$T/baddump"; printf 'edge\t2020-2021\tr:Ann\n' >>"$T/baddump/raw/graph-dump.tsv"; sums "$T/baddump"
refused "malformed dump line" "$T/baddump" 'graph-dump.tsv has malformed or duplicate lines'
synth "$T/emptyw"; printf 'node\t\tr:Ann\t1\t1\t1\n' >>"$T/emptyw/raw/graph-dump.tsv"; sums "$T/emptyw"
refused "empty window field" "$T/emptyw" 'graph-dump.tsv has malformed or duplicate lines'
synth "$T/emptyid"; printf 'edge\t2020-2021\t\tr:Bob\t1\t2020\t2020\n' >>"$T/emptyid/raw/graph-dump.tsv"; sums "$T/emptyid"
refused "empty ID field" "$T/emptyid" 'graph-dump.tsv has malformed or duplicate lines'
synth "$T/dupe"; awk -F'\t' -v OFS='\t' '$1 == "edge" { t = $3; $3 = $4; $4 = t; print; exit }' "$T/dupe/raw/graph-dump.tsv" >>"$T/dupe/raw/graph-dump.tsv"; sums "$T/dupe"
refused "duplicate edge (same window and pair, reversed order)" "$T/dupe" 'graph-dump.tsv has malformed or duplicate lines'
synth "$T/dupn"; grep -m 1 '^node' "$T/dupn/raw/graph-dump.tsv" | sed 's/\t[0-9]*$/\t99/' >>"$T/dupn/raw/graph-dump.tsv"; sums "$T/dupn"
refused "duplicate node (same window and ID)" "$T/dupn" 'graph-dump.tsv has malformed or duplicate lines'
synth "$T/badlab"; printf 'Ann2\tr:Ann\n' >>"$T/badlab/raw/labels.tsv"; sums "$T/badlab"
refused "duplicate label ID" "$T/badlab" 'labels.tsv has malformed or duplicate lines'
synth "$T/duplab"; printf 'Ann\tr:Ann2\n' >>"$T/duplab/raw/labels.tsv"; sums "$T/duplab"
refused "duplicate label" "$T/duplab" 'labels.tsv has malformed or duplicate lines'
synth "$T/nflab"; printf 'Zed\tr:Zed\textra\n' >>"$T/nflab/raw/labels.tsv"; sums "$T/nflab"
refused "labels line with the wrong field count" "$T/nflab" 'labels.tsv has malformed or duplicate lines'
synth "$T/badexp"; sums "$T/badexp"
sed -i 's/^C04\tcounter\t-\tcanonical.authored.edges\t15/C04\tcounter\t-\tcanonical.authored.edges\t14/' "$W/$EXP/expected.tsv"
refused "expected.tsv not matching its pin" "$T/badexp" 'refusing to compare against an unreviewed expected file'
cp "$EXP/expected.tsv" "$W/$EXP/expected.tsv"

# 6. nothing written under experiments/ (file hashes and git status)
if SNAP_AFTER="$(snapshot)"; then
  [ "$SNAP_BEFORE" = "$SNAP_AFTER" ] && pass "6 experiments/ file hashes and git status unchanged" || fail "6 experiments/ file hashes or git status changed"
else
  fail "6 could not hash experiments/ or read git status after the run"
fi

if [ "$FAILS" -eq 0 ]; then
  printf '==> RESULT comparator self-test PASS (%s checks)\n' "$NCHK"
else
  printf '==> RESULT comparator self-test FAIL (%s of %s check(s) failing)\n' "$FAILS" "$NCHK"
  exit 1
fi
