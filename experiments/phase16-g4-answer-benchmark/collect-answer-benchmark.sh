#!/usr/bin/env bash
# experiments/phase16-g4-answer-benchmark/collect-answer-benchmark.sh: derive the G4 tables of one
# fake-backed benchmark run from its raw files. Reads only <run dir>/raw/; never changes it.
#
# Usage: bash experiments/phase16-g4-answer-benchmark/collect-answer-benchmark.sh <run dir> [--out <dir>]
#   <run dir>   a run directory written by run-answer-benchmark.sh (it must hold raw/SHA256SUMS)
#   --out <dir> where to write the tables (default <run dir>/derived). Existing tables are never
#               overwritten: new ones must be byte-identical or the script fails (exit 1).
#
# Reads:
#   raw/collab-benchmark-v1.json  expected status and expected abstention code per question
#                                 (pinned: its sha256 must be BENCH_SHA below)
#   raw/sbt-stdout.txt            the lines CollabBenchmarkSpec prints (CollabBenchmarkSpec.scala
#                                 lines 53-58):
#     BENCHMARK collab-benchmark-v1 [FAKE model, FAKE stores, FIXTURE data] <id> <category>:
#       status=<s> expectedFactsVerified=<n>/<m> claims{(VERIFIED,a) (PARTIALLY_SUPPORTED,b)
#       (UNSUPPORTED,c) (CONFLICTING,d)} abstain=<codes> graphReads=<g> evidence=<e>
#     (one line), and ScalaTest's result line "[info] - benchmark <id> <category> [...]", with
#     " *** FAILED ***" appended when the test failed.
# Output:
#   questions.csv  one row per benchmark question (benchmark order): expected and observed status,
#                  expected and observed abstention codes, abstention outcome, expected facts
#                  verified n/m, claim counts per verdict, graph reads, evidence, test result, raw
#                  line. A question with no BENCHMARK line is MISSING (never dropped).
#   summary.csv    metric,value,definition rows: claim-support rate, CONFLICTING (contradiction)
#                  count, expected-fact rate, abstention outcomes and accuracy, test counts.
#   summary.md     both tables plus the run state and the fake-backed caveats.
# Determinism: LC_ALL=C, no clock reads, no absolute paths, fixed order: byte-identical reruns.
set -euo pipefail
export LC_ALL=C

BENCH_SHA=55a58654d24ac09b285cf6234c31bdc04fe60eb11929c6259ea19cc79ef939b2

die() {
  printf '==> FAIL %s\n' "$*" >&2
  exit 1
}

[ $# -ge 1 ] || die "usage: collect-answer-benchmark.sh <run dir> [--out <dir>]"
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
[ -f "$RAW/SHA256SUMS" ] || die "$RAW/SHA256SUMS is missing (not a run directory of run-answer-benchmark.sh)"
(cd "$RAW" && sha256sum -c --strict --quiet SHA256SUMS) || die "raw files differ from $RAW/SHA256SUMS; refusing to derive tables from modified raw output"
# Coverage (code-reviewer MAJOR, as in experiments/phase16-graph-fixture/compare-graph.sh lines
# 80-92): sha256sum -c checks only the files it lists. Every entry of raw/ other than SHA256SUMS
# must be a regular file listed exactly once, and every listed name must be a plain file name.
COV="$(mktemp -d)"
awk '{ sub(/\r$/, "") } $0 == "" { next }
  !/^[0-9a-f]{64}  [A-Za-z0-9._-]+$/ { bad++; next }
  { n = substr($0, 67); if (n in seen || n == "SHA256SUMS") bad++; seen[n] = 1; print n }
  END { exit (bad ? 1 : 0) }' "$RAW/SHA256SUMS" >"$COV/listed.txt" ||
  { rm -rf "$COV"; die "$RAW/SHA256SUMS has malformed, duplicate or path-like lines"; }
sort -o "$COV/listed.txt" "$COV/listed.txt"
(cd "$RAW" && find . -mindepth 1 -maxdepth 1 ! -name SHA256SUMS -printf '%f\n') | sort >"$COV/present.txt"
(cd "$RAW" && find . -mindepth 1 -maxdepth 1 ! -name SHA256SUMS ! -type f -printf '%f\n') >"$COV/nonfile.txt"
[ ! -s "$COV/nonfile.txt" ] || { rm -rf "$COV"; die "$RAW holds entries that are not regular files"; }
if ! cmp -s "$COV/listed.txt" "$COV/present.txt"; then
  UNL="$(comm -13 "$COV/listed.txt" "$COV/present.txt" | tr '\n' ' ')"
  rm -rf "$COV"
  die "$RAW/SHA256SUMS does not list exactly the files in $RAW (unlisted: $UNL); refusing to derive tables from unhashed raw output"
fi
rm -rf "$COV"
for f in exit-status.txt collab-benchmark-v1.json sbt-stdout.txt; do
  [ -f "$RAW/$f" ] || die "raw/$f is missing"
  awk -v f="$f" '{ sub(/\r$/, "") } substr($0, 67) == f { n++ } END { exit (n == 1 ? 0 : 1) }' "$RAW/SHA256SUMS" ||
    die "raw/$f is not listed exactly once, by its exact name, in SHA256SUMS"
done
[ "$(sha256sum "$RAW/collab-benchmark-v1.json" | cut -d' ' -f1)" = "$BENCH_SHA" ] ||
  die "raw/collab-benchmark-v1.json is not the pinned benchmark version (sha256 $BENCH_SHA)"
RUN_RC="$(tr -d '\r\n' <"$RAW/exit-status.txt")"
[[ "$RUN_RC" =~ ^[0-9]+$ ]] || die "exit-status.txt does not hold a number"

TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT

# Expected values: id, category, expectStatus, expectAbstain (or empty), in benchmark order.
tr -d '\r' <"$RAW/collab-benchmark-v1.json" |
  grep -o '"\(id\|category\|expectStatus\|expectAbstain\)": *\("[^"]*"\|null\)' |
  sed -E 's/^"([a-zA-Z]+)": *"?([^"]*)"?$/\1\t\2/' |
  awk -F'\t' '
    function flush() { if (id != "") print id "\t" cat "\t" st "\t" ab }
    $1 == "id" { flush(); id = $2; cat = st = ab = ""; next }
    $1 == "category" { cat = $2; next }
    $1 == "expectStatus" { st = $2; next }
    $1 == "expectAbstain" { ab = ($2 == "null" ? "" : $2); next }
    END { flush() }' >"$TMP/expected.tsv"
NQ="$(wc -l <"$TMP/expected.tsv" | tr -d ' ')"
[ "$NQ" -ge 1 ] || die "no questions found in raw/collab-benchmark-v1.json"
awk -F'\t' '$3 == "" { exit 1 }' "$TMP/expected.tsv" || die "a benchmark question has no expectStatus"

# Observed: BENCHMARK lines (with their raw line numbers) and test result lines.
sed 's/\r$//' "$RAW/sbt-stdout.txt" | sed 's/^\[info\] //' | awk '
  /^BENCHMARK collab-benchmark-v1 \[FAKE model, FAKE stores, FIXTURE data\] Q[0-9]+ [a-z_]+: status=[a-z]+ expectedFactsVerified=[0-9]+\/[0-9]+ claims\{\(VERIFIED,[0-9]+\) \(PARTIALLY_SUPPORTED,[0-9]+\) \(UNSUPPORTED,[0-9]+\) \(CONFLICTING,[0-9]+\)\} abstain=[a-z_,]* graphReads=[0-9]+ evidence=[0-9]+$/ {
    s = $0; sub(/^BENCHMARK collab-benchmark-v1 \[FAKE model, FAKE stores, FIXTURE data\] /, "", s)
    id = s; sub(/ .*/, "", id)
    cat = s; sub(/^[^ ]+ /, "", cat); sub(/:.*/, "", cat)
    st = s; sub(/^.*status=/, "", st); sub(/ .*/, "", st)
    fv = s; sub(/^.*expectedFactsVerified=/, "", fv); sub(/ .*/, "", fv); split(fv, f, "/")
    v = s; sub(/^.*\(VERIFIED,/, "", v); sub(/\).*/, "", v)
    p = s; sub(/^.*\(PARTIALLY_SUPPORTED,/, "", p); sub(/\).*/, "", p)
    u = s; sub(/^.*\(UNSUPPORTED,/, "", u); sub(/\).*/, "", u)
    c = s; sub(/^.*\(CONFLICTING,/, "", c); sub(/\).*/, "", c)
    ab = s; sub(/^.*abstain=/, "", ab); sub(/ .*/, "", ab)
    g = s; sub(/^.*graphReads=/, "", g); sub(/ .*/, "", g)
    e = s; sub(/^.*evidence=/, "", e)
    print id "\t" cat "\t" st "\t" f[1] "\t" f[2] "\t" v "\t" p "\t" u "\t" c "\t" ab "\t" g "\t" e "\t" NR
    next
  }
  /^BENCHMARK / { print "MALFORMED\t" NR > "/dev/stderr" }
' >"$TMP/observed.tsv" 2>"$TMP/malformed.txt"
[ ! -s "$TMP/malformed.txt" ] || die "BENCHMARK line(s) in an unknown format at raw/sbt-stdout.txt line(s) $(cut -f2 "$TMP/malformed.txt" | paste -sd, -) (format changed?)"
DUP="$(cut -f1 "$TMP/observed.tsv" | sort | uniq -d | head -1)"
[ -z "$DUP" ] || die "question $DUP has more than one BENCHMARK line"
sed 's/\r$//' "$RAW/sbt-stdout.txt" | awk '
  /^\[info\] - benchmark Q[0-9]+ [a-z_]+ \[FAKE model, FAKE stores, FIXTURE data\]( \*\*\* FAILED \*\*\*)?$/ {
    id = $4; r = ($0 ~ /\*\*\* FAILED \*\*\*$/ ? "FAILED" : "PASSED"); print id "\t" r "\t" NR; next
  }
  /^\[info\] - benchmark file is versioned and labelled as fixture data with fake dependencies( \*\*\* FAILED \*\*\*)?$/ {
    print "META\t" ($0 ~ /FAILED/ ? "FAILED" : "PASSED") "\t" NR
  }' >"$TMP/tests.tsv"

NOBS="$(wc -l <"$TMP/observed.tsv" | tr -d ' ')"
NFAILT="$(awk -F'\t' '$2 == "FAILED"' "$TMP/tests.tsv" | wc -l | tr -d ' ')"
if [ "$RUN_RC" = "0" ]; then
  [ "$NOBS" = "$NQ" ] || die "exit status 0 but $NOBS BENCHMARK lines for $NQ questions (format changed?)"
  [ "$NFAILT" = "0" ] || die "exit status 0 but $NFAILT test(s) marked FAILED (inconsistent raw output)"
  # Exactly one ScalaTest result line per benchmark question, and the metadata test line.
  awk -F'\t' '$1 == "META" { m++ } END { exit (m == 1 ? 0 : 1) }' "$TMP/tests.tsv" ||
    die "exit status 0 but the metadata test result line is missing or repeated"
  MISSR="$(awk -F'\t' 'NR == FNR { if ($1 != "META") t[$1]++; next } !($1 in t) { print $1 }' "$TMP/tests.tsv" "$TMP/expected.tsv" | paste -sd, -)"
  [ -z "$MISSR" ] || die "exit status 0 but no ScalaTest result line for question(s) $MISSR"
fi
DUPR="$(cut -f1 "$TMP/tests.tsv" | sort | uniq -d | paste -sd, -)"
[ -z "$DUPR" ] || die "ScalaTest result line(s) repeated for $DUPR (inconsistent raw output)"
# Every observed id must be a benchmark question with the same category.
awk -F'\t' 'NR == FNR { cat[$1] = $2; next } !($1 in cat) || cat[$1] != $2 { print $1; bad = 1 } END { exit bad }' "$TMP/expected.tsv" "$TMP/observed.tsv" >"$TMP/bad.txt" ||
  die "BENCHMARK line(s) for unknown question or category: $(paste -sd, - <"$TMP/bad.txt")"

# ---- questions.csv -----------------------------------------------------------------------------
awk -F'\t' -v OFS=',' '
  FILENAME == ARGV[1] { obs[$1] = $0; next }
  FILENAME == ARGV[2] { tr[$1] = $2; next }
  BEGIN { print "id,category,expected_status,observed_status,status_match,expected_abstain,observed_abstain,abstention_outcome,facts_verified,facts_expected,verified,partially_supported,unsupported,conflicting,graph_reads,evidence,test_result,raw_line" }
  {
    id = $1; cat = $2; es = $3; ea = $4
    t = (id in tr ? tr[id] : "NO_RESULT_LINE")
    if (!(id in obs)) { print id, cat, es, "MISSING", "", ea, "", "MISSING", "", "", "", "", "", "", "", "", t, ""; next }
    split(obs[id], o, "\t")
    os = o[3]; oa = o[10]; codes = "," oa ","
    if (es == "abstained" && os == "abstained") out = (ea == "" || index(codes, "," ea ",") ? "CORRECT_ABSTAIN" : "WRONG_CODE")
    else if (es == "abstained") out = "MISSED_ABSTAIN"
    else if (os == "abstained") out = "FALSE_ABSTAIN"
    else if (es == os) out = "CORRECT_ANSWER"
    else out = "OTHER"
    gsub(/,/, ";", oa)
    print id, cat, es, os, (es == os ? "yes" : "no"), ea, oa, out, o[4], o[5], o[6], o[7], o[8], o[9], o[11], o[12], t, o[13]
  }' "$TMP/observed.tsv" "$TMP/tests.tsv" "$TMP/expected.tsv" >"$TMP/questions.csv"

# ---- summary.csv -------------------------------------------------------------------------------
META="$(awk -F'\t' '$1 == "META" { print $2 }' "$TMP/tests.tsv")"
awk -F',' -v nq="$NQ" -v rc="$RUN_RC" -v meta="${META:-NO_RESULT_LINE}" '
  function rate(a, b) { return (b > 0 ? sprintf("%.3f", a / b) : "n/a") }
  NR == 1 { next }
  {
    if ($4 != "MISSING") { n++; V += $11; P += $12; U += $13; C += $14; FV += $9; FE += $10 }
    o[$8]++
    if ($3 == "abstained") ea++; else eans++
    t[$17]++
  }
  END {
    tot = V + P + U + C
    print "metric,value,definition"
    print "sbt_exit_status," rc ",raw/exit-status.txt"
    print "questions_in_benchmark," nq ",questions in raw/collab-benchmark-v1.json"
    print "questions_with_result_line," n + 0 ",questions with a BENCHMARK line in raw/sbt-stdout.txt"
    print "tests_passed," t["PASSED"] + 0 ",benchmark question tests ScalaTest reported without *** FAILED ***"
    print "tests_failed," t["FAILED"] + 0 ",benchmark question tests reported *** FAILED ***"
    print "tests_without_result_line," t["NO_RESULT_LINE"] + 0 ",questions with no ScalaTest result line"
    print "metadata_test," meta ",the benchmark-file versioning test"
    print "claims_total," tot ",sum over questions of all claim verdicts"
    print "claims_verified," V ",VERIFIED"
    print "claims_partially_supported," P ",PARTIALLY_SUPPORTED"
    print "claims_unsupported," U ",UNSUPPORTED"
    print "claims_conflicting," C ",CONFLICTING"
    print "claim_support_rate," rate(V, tot) ",VERIFIED / all claims (strict)"
    print "claim_support_rate_incl_partial," rate(V + P, tot) ",(VERIFIED + PARTIALLY_SUPPORTED) / all claims"
    print "contradiction_count," C ",claims with verdict CONFLICTING"
    print "expected_facts_verified," FV ",sum of n in expectedFactsVerified=n/m"
    print "expected_facts_total," FE ",sum of m in expectedFactsVerified=n/m"
    print "expected_fact_rate," rate(FV, FE) ",expected_facts_verified / expected_facts_total"
    print "abstention_expected," ea + 0 ",questions whose expectStatus is abstained"
    print "answer_expected," eans + 0 ",questions whose expectStatus is not abstained"
    print "correct_abstain," o["CORRECT_ABSTAIN"] + 0 ",expected and observed abstained with the expected code"
    print "wrong_abstain_code," o["WRONG_CODE"] + 0 ",abstained but without the expected code"
    print "missed_abstain," o["MISSED_ABSTAIN"] + 0 ",expected abstained but not abstained"
    print "false_abstain," o["FALSE_ABSTAIN"] + 0 ",expected an answer but abstained"
    print "correct_answer_status," o["CORRECT_ANSWER"] + 0 ",expected and observed the same non-abstained status"
    print "other_status," o["OTHER"] + 0 ",any other status combination"
    print "missing," o["MISSING"] + 0 ",questions with no BENCHMARK line"
    print "abstention_correctness," rate(o["CORRECT_ABSTAIN"] + o["CORRECT_ANSWER"], nq) ",(correct_abstain + correct_answer_status) / questions_in_benchmark"
  }' "$TMP/questions.csv" >"$TMP/summary.csv"

# ---- summary.md --------------------------------------------------------------------------------
{
  printf '# Phase 16 G4: answer benchmark collab-benchmark-v1, FAKE-BACKED (derived tables)\n\n'
  printf 'Generated by `experiments/phase16-g4-answer-benchmark/collect-answer-benchmark.sh` from `raw/sbt-stdout.txt` and `raw/collab-benchmark-v1.json` (sha256 `%s`) of this run directory. Raw file hashes: `raw/SHA256SUMS`. Provenance: `raw/provenance.json`. Counts are copied from the BENCHMARK lines cited by `raw_line`; rates are computed from them as defined in `summary.csv`.\n\n' "$BENCH_SHA"
  printf '**FAKE MODEL, FAKE STORES, FIXTURE DATA.** The model is `FakeLlm` (a rule-based planner and an evidence-copying synthesizer) and every store is a fake (`CollabFixture`: 11 synthetic researchers, 10 synthetic works). These numbers measure the runtime pipeline and the claim verifier on hand-checkable data. They say NOTHING about the answer quality of a real model, and nothing about real stores. **UNVERIFIED against the real services** (Phase 11 condition 6): no deployed query API, real model or real store took part.\n\n'
  if [ "$RUN_RC" = "0" ]; then
    printf 'Run state: COMPLETE (sbt exit status 0; %s of %s questions have a result line).\n\n' "$NOBS" "$NQ"
  elif [ "$NOBS" = "0" ]; then
    printf 'Run state: **FAILED, NO RESULT** (sbt exit status %s; no BENCHMARK line was printed, for example a build error). See `raw/sbt-stdout.txt` and `raw/sbt-stderr.txt`.\n\n' "$RUN_RC"
  else
    printf 'Run state: **FAILED** (sbt exit status %s; %s of %s questions have a result line; %s test(s) marked FAILED). Failed and missing questions are kept in the tables below.\n\n' "$RUN_RC" "$NOBS" "$NQ" "$NFAILT"
  fi
  printf '## Metrics\n\n| metric | value | definition |\n|---|---|---|\n'
  tail -n +2 "$TMP/summary.csv" | awk -F',' '{ printf("| %s | %s | %s |\n", $1, $2, $3) }'
  printf '\n## Per question\n\n| id | category | expected | observed | expected abstain | observed abstain | outcome | facts n/m | V | P | U | C | test | raw line |\n|---|---|---|---|---|---|---|---|---|---|---|---|---|---|\n'
  tail -n +2 "$TMP/questions.csv" | awk -F',' '{ printf("| %s | %s | %s | %s | %s | %s | %s | %s/%s | %s | %s | %s | %s | %s | %s |\n", $1, $2, $3, $4, $6, $7, $8, $9, $10, $11, $12, $13, $14, $17, $18) }'
  printf '\n## Caveats (results are exploratory)\n\n'
  printf -- '- Fake-backed: `FakeLlm` copies evidence into claims by rule, so a high claim-support rate is expected by construction and shows that the verifier accepts evidence-backed claims and the pipeline carries evidence through. It is not a measure of a language model.\n'
  printf -- '- No human ratings: no person rated correctness, completeness or usefulness of any answer. Human-rated answer quality is NOT RUN.\n'
  printf -- '- Independence threat: the questions, expected facts, expected statuses and abstention codes were written by this project (rag-engineer) against its own fixture, with knowledge of the runtime. They are not an external benchmark.\n'
  printf -- '- Small and synthetic: %s questions on one fixture graph; no confidence intervals are given.\n' "$NQ"
  printf -- '- A live-model run would need a model-provider call, which was excluded; it is NOT RUN.\n'
} >"$TMP/summary.md"

if [ -e "$OUT" ]; then
  for f in questions.csv summary.csv summary.md; do
    [ -f "$OUT/$f" ] || die "$OUT exists but has no $f; refusing to write into it"
    cmp -s "$TMP/$f" "$OUT/$f" || die "$OUT/$f differs from a fresh derivation (tables are never overwritten)"
  done
  printf '==> RESULT tables in %s are byte-identical to a fresh derivation\n' "$OUT"
else
  mkdir -p "$OUT"
  cp "$TMP/questions.csv" "$TMP/summary.csv" "$TMP/summary.md" "$OUT/"
  printf '==> RESULT tables written to %s\n' "$OUT"
fi
