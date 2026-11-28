#!/usr/bin/env bash
# scripts/experiment/test-run-experiment.sh: offline self-test of run-experiment.sh approval and
# dataset checks (Phase 13 finding F4 and the repo-file dataset type).
#
# WHO RUNS IT: infra-engineer, code-reviewer evidence, anyone, in environment local only.
# It makes no network or AWS call, runs no sbt, and never writes inside this repository.
#
# The self-test runs in three steps, because the PreToolUse guard refuses script chains deeper
# than three levels (this script -> run-experiment.sh -> common.sh / run-bounded-pipeline.sh),
# so this script never executes the runner itself:
#   1. bash scripts/experiment/test-run-experiment.sh setup <dir> [runner]
#        <dir> must be an absolute path OUTSIDE the repository that does not exist yet. Builds
#        one throwaway git repository per case under <dir> (with a copy of
#        scripts/deploy/lib/common.sh, a one-id datasets/dataset-manifest.yaml, an experiment
#        script, a gold CSV under modules/, a manifest and a gate file), writes <dir>/cases.tsv
#        and <dir>/commands.txt. [runner] is the run-experiment.sh to test (default: the one next
#        to this script); pass a saved older copy to see which cases that version fails.
#   2. From <dir>, run the lines of <dir>/commands.txt as written (each is
#        cd rNN && bash <runner> local experiments/t/manifest.txt --approved-sha256 <hex>
#          --approval-ref docs/agent-runs/p1/human-gate.md --dry-run
#          >../out/NN.txt 2>&1; echo $? >../out/NN.rc; cd ..
#      ), for example by pasting them into one shell command after "cd <dir> &&". A dry run
#      writes nothing (the default record directory target/ is git-ignored in each case repo).
#   3. bash scripts/experiment/test-run-experiment.sh verify <dir>
#        Compares each case's exit status and "==> CHECK <name> FAIL" lines with the expectation.
#        Exit 0 if every case passed, 1 otherwise. <dir> is left for inspection; remove it
#        yourself (it is outside the repository and holds no data of value).
# Requires: bash >= 4.4, git >= 2.28, sha256sum, awk; the runner's own requirements for step 2.
set -euo pipefail

SELF_DIR="$(cd "$(dirname "$0")" && pwd -P)"
SRC_ROOT="$(cd "$SELF_DIR/../.." && pwd -P)"
COMMON="$SRC_ROOT/scripts/deploy/lib/common.sh"

die() {
  echo "test-run-experiment: $*" >&2
  exit 2
}

MODE="${1:-}"
DIR="${2:-}"
[ -n "$MODE" ] && [ -n "$DIR" ] || die "usage: test-run-experiment.sh setup <dir> [runner] | verify <dir>"
case "$DIR" in /*) ;; *) die "<dir> must be an absolute path" ;; esac
case "$DIR" in *[!A-Za-z0-9._/-]*) die "<dir> may contain only [A-Za-z0-9._/-]" ;; esac

# Fixed identity and dates: the same runner gives the same commits and hashes on every setup.
export GIT_AUTHOR_DATE="2026-11-27T00:00:00Z" GIT_COMMITTER_DATE="2026-11-27T00:00:00Z"
g() { git -c user.name=selftest -c user.email=selftest@example.invalid -c core.autocrlf=false -c init.defaultBranch=main "$@"; }

# make_repo <dir>: base commit with common lib, dataset manifest, experiment script and a gold
# file. Prints the base commit SHA.
make_repo() {
  local d="$1"
  mkdir -p "$d/scripts/deploy/lib" "$d/datasets" "$d/experiments/t" \
    "$d/modules/entity-resolution/gold" "$d/docs/agent-runs/p1"
  cp "$COMMON" "$d/scripts/deploy/lib/common.sh"
  printf 'target/\n' >"$d/.gitignore" # the runner's default record directory must be ignored
  # Same line-end rule as this repository, so a CRLF gate file hashes to its LF blob whatever
  # the user's core.autocrlf is.
  printf '* text=auto eol=lf\n' >"$d/.gitattributes"
  printf 'datasets:\n  - id: dblp\n' >"$d/datasets/dataset-manifest.yaml"
  printf '#!/usr/bin/env bash\necho hello\n' >"$d/experiments/t/run.sh"
  printf 'a,b\n1,2\n' >"$d/modules/entity-resolution/gold/gold.csv"
  (
    cd "$d"
    g init -q .
    g add -A
    g commit -q -m base
    g rev-parse HEAD
  )
}

# write_case <dir> <base sha> <signature section text> <extra manifest lines> <header text>
# Writes the manifest and the gate file, commits them, prints the manifest SHA-256.
write_case() {
  local d="$1" base="$2" sigtext="$3" extra="$4" header="$5" msha
  {
    printf 'manifest_version: 1\nexperiment_id: selftest-exp\ntitle: self test\nowner: experiment-engineer\n'
    printf 'approval: human-approved\napproved_commit: %s\nenvironment: local\nrunner: local-script\n' "$base"
    printf 'script: experiments/t/run.sh\nscript_sha256: %s\n' "$(sha256sum "$d/experiments/t/run.sh" | cut -d' ' -f1)"
    printf 'dataset_version: v1\nmax_runtime_minutes: 5\nmax_cost_usd: 0\nresource_limits: local\n'
    printf 'results_use: exploratory\nmetrics_location: {{RUN_DIR}}/metrics\n'
    printf '%s' "$extra"
  } >"$d/experiments/t/manifest.txt"
  msha="$(sha256sum "$d/experiments/t/manifest.txt" | cut -d' ' -f1)"
  {
    printf '# Phase X human gate\n\n%s\n\n## Recommended decision\n\nACCEPT.\n\n' "$header"
    printf 'APPROVED-EXPERIMENT experiments/t/manifest.txt sha256=%s env=local\n\n' "$msha"
    printf '%s\n' "$sigtext"
  } >"$d/docs/agent-runs/p1/human-gate.md"
  (
    cd "$d"
    g add -A
    g commit -q -m case
  )
  printf '%s' "$msha"
}

# Mutations (<dir> <pre|post>): applied before the case commit or after it.
mut_untracked() { # a dataset file that exists but is not tracked (and is git-excluded)
  [ "$2" = pre ] || return 0
  printf 'x\n' >"$1/experiments/t/data.csv"
  printf 'experiments/t/data.csv\n' >"$1/.git/info/exclude"
}
mut_modified() { # the dataset file is modified in the working tree after the commit
  [ "$2" = post ] || return 0
  printf 'a,b\n9,9\n' >"$1/modules/entity-resolution/gold/gold.csv"
}

N=0
# case_ <name> <pass|refuse:<check>> <signature text> <extra manifest lines> [header] [mutation]
case_() {
  local name="$1" want="$2" sig="$3" extra="$4" header="${5:-Status: AWAITING HUMAN SIGNATURE}" mut="${6:-}"
  local id d base msha
  printf -v id '%02d' "$N"
  N=$((N + 1))
  d="$DIR/r$id"
  base="$(make_repo "$d")"
  if [ -n "$mut" ]; then "$mut" "$d" pre; fi
  msha="$(write_case "$d" "$base" "$sig" "$extra" "$header")"
  if [ -n "$mut" ]; then "$mut" "$d" post; fi
  printf '%s\t%s\t%s\n' "$id" "$want" "$name" >>"$DIR/cases.tsv"
  printf 'cd r%s && bash %s local experiments/t/manifest.txt --approved-sha256 %s --approval-ref docs/agent-runs/p1/human-gate.md --dry-run >../out/%s.txt 2>&1; echo $? >../out/%s.rc; cd ..\n' \
    "$id" "$RUNNER" "$msha" "$id" "$id" >>"$DIR/commands.txt"
}

setup() {
  RUNNER="${1:-$SELF_DIR/run-experiment.sh}"
  [ -f "$RUNNER" ] || die "runner not found: $RUNNER"
  RUNNER="$(cd "$(dirname "$RUNNER")" && pwd -P)/$(basename "$RUNNER")"
  case "$RUNNER" in *[!A-Za-z0-9._/-]*) die "runner path may contain only [A-Za-z0-9._/-]" ;; esac
  [ ! -e "$DIR" ] || die "$DIR already exists; choose a new directory"
  mkdir -p "$DIR/out"
  DIR="$(cd "$DIR" && pwd -P)"
  case "$DIR/" in "$SRC_ROOT"/*) die "$DIR is inside the repository" ;; esac

  local SIG_OK GOLD_SHA REPO_FILE ZERO
  SIG_OK=$'## Signature\nName: Test Signer, Date: 11/27/26\nDecision: ACCEPT'
  GOLD_SHA="$(printf 'a,b\n1,2\n' | sha256sum | cut -d' ' -f1)"
  ZERO="$(printf '%064d' 0)"
  REPO_FILE=$'dataset_type: repo-file\ndataset_id: modules/entity-resolution/gold/gold.csv\n'
  local MID=$'dataset_id: dblp\n'

  # --- Task A (F4): decision value, Name: line, Signature section ---
  case_ "Decision: ACCEPT passes" pass "$SIG_OK" "$MID"
  case_ "Decision: ACCEPT with trailing blanks and CRLF passes" pass $'## Signature\r\nName: T\r\nDecision: ACCEPT  \r' "$MID"
  case_ "Decision: ACCEPT WITH CONDITIONS refused" refuse:approval-record-decision $'## Signature\nName: T\nDecision: ACCEPT WITH CONDITIONS' "$MID"
  case_ "Decision: ACCEPTED refused" refuse:approval-record-decision $'## Signature\nName: T\nDecision: ACCEPTED' "$MID"
  case_ "Decision: REJECT refused" refuse:approval-record-decision $'## Signature\nName: T\nDecision: REJECT' "$MID"
  case_ "Decision: APPROVE refused" refuse:approval-record-decision $'## Signature\nName: T\nDecision: APPROVE' "$MID"
  case_ "a second decision line (REJECT) refused" refuse:approval-record-decision $'## Signature\nName: T\nDecision: ACCEPT\n**Decision:** REJECT' "$MID"
  case_ "Decision: ACCEPT only outside the Signature section refused" refuse:approval-record-decision $'## Signature\nName: T\n\n## Notes\nDecision: ACCEPT' "$MID"
  case_ "missing Name: line refused" refuse:approval-record-name $'## Signature\nDecision: ACCEPT' "$MID"
  case_ "missing Signature section refused" refuse:approval-record-signature-section $'## Sign-off\nName: T\nDecision: ACCEPT' "$MID"
  case_ "two Signature sections refused" refuse:approval-record-signature-section $'## Signature\nName: T\nDecision: ACCEPT\n\n## Signature\nName: T\nDecision: REJECT' "$MID"
  case_ "AWAITING in the header only passes" pass "$SIG_OK" "$MID" "Status: AWAITING HUMAN SIGNATURE"
  case_ "AWAITING in the Signature section refused" refuse:approval-record-signed $'## Signature\nStatus: AWAITING HUMAN SIGNATURE\nName: T\nDecision: ACCEPT' "$MID" "Status: drafted"
  case_ "AWAITING under a ### sub-heading of Signature refused" refuse:approval-record-signed $'## Signature\nName: T\nDecision: ACCEPT\n### Note\nAWAITING HUMAN SIGNATURE' "$MID" "Status: drafted"

  # --- Task B: dataset types ---
  case_ "manifest type (implicit) with a manifest id passes" pass "$SIG_OK" "$MID"
  case_ "manifest type (explicit) with a manifest id passes" pass "$SIG_OK" $'dataset_type: manifest\ndataset_id: dblp\n'
  case_ "manifest type with an unknown id refused" refuse:field-dataset_id "$SIG_OK" $'dataset_id: nosuch\n'
  case_ "manifest type with dataset_sha256 refused" refuse:field-dataset_sha256 "$SIG_OK" "${MID}dataset_sha256: $GOLD_SHA"$'\n'
  case_ "unknown dataset_type refused" refuse:field-dataset_type "$SIG_OK" $'dataset_type: s3\ndataset_id: dblp\n'
  case_ "repo-file with the right hash passes" pass "$SIG_OK" "${REPO_FILE}dataset_sha256: $GOLD_SHA"$'\n'
  case_ "repo-file with a wrong hash refused" refuse:field-dataset_sha256 "$SIG_OK" "${REPO_FILE}dataset_sha256: $ZERO"$'\n'
  case_ "repo-file without dataset_sha256 refused" refuse:field-dataset_sha256 "$SIG_OK" "$REPO_FILE"
  case_ "repo-file untracked refused" refuse:field-dataset_id "$SIG_OK" $'dataset_type: repo-file\ndataset_id: experiments/t/data.csv\n'"dataset_sha256: $(printf 'x\n' | sha256sum | cut -d' ' -f1)"$'\n' "" mut_untracked
  case_ "repo-file modified in the working tree refused" refuse:field-dataset_id "$SIG_OK" "${REPO_FILE}dataset_sha256: $GOLD_SHA"$'\n' "" mut_modified
  case_ "repo-file with .. refused" refuse:field-dataset_id "$SIG_OK" $'dataset_type: repo-file\ndataset_id: modules/../modules/entity-resolution/gold/gold.csv\n'"dataset_sha256: $GOLD_SHA"$'\n'
  case_ "repo-file absolute path refused" refuse:field-dataset_id "$SIG_OK" $'dataset_type: repo-file\ndataset_id: /modules/entity-resolution/gold/gold.csv\n'"dataset_sha256: $GOLD_SHA"$'\n'
  case_ "repo-file outside modules/ and experiments/ refused" refuse:field-dataset_id "$SIG_OK" $'dataset_type: repo-file\ndataset_id: datasets/dataset-manifest.yaml\n'"dataset_sha256: $GOLD_SHA"$'\n'

  printf 'setup: %s cases in %s\nrun the lines of %s/commands.txt, then: bash scripts/experiment/test-run-experiment.sh verify %s\n' \
    "$N" "$DIR" "$DIR" "$DIR"
}

verify() {
  [ -f "$DIR/cases.tsv" ] || die "$DIR/cases.tsv not found; run setup first"
  local id want name out rc good pass=0 fail=0 total=0
  while IFS=$'\t' read -r id want name; do
    total=$((total + 1))
    good=false
    out="$DIR/out/$id.txt"
    rc="$(tr -d '\r\n' <"$DIR/out/$id.rc" 2>/dev/null || echo missing)"
    if [ -f "$out" ]; then
      case "$want" in
        pass) [ "$rc" = 0 ] && grep -q '^==> RESULT DRY-RUN' "$out" && good=true ;;
        refuse:*) [ "$rc" = 3 ] && grep -q "^==> CHECK ${want#refuse:} FAIL" "$out" && good=true ;;
      esac
    fi
    if $good; then
      pass=$((pass + 1))
      printf 'ok   %s %s\n' "$id" "$name"
    else
      fail=$((fail + 1))
      printf 'FAIL %s %s (wanted %s, exit %s)\n' "$id" "$name" "$want" "$rc"
      [ ! -f "$out" ] || grep -E '^==> (CHECK [^ ]+ FAIL|FAIL)' "$out" | sed 's/^/       /' || true
    fi
  done <"$DIR/cases.tsv"
  printf '\n%s passed, %s failed, %s cases\n' "$pass" "$fail" "$total"
  [ "$fail" -eq 0 ] && [ "$total" -gt 0 ]
}

case "$MODE" in
  setup) setup "${3:-}" ;;
  verify) verify ;;
  *) die "unknown mode '$MODE' (setup | verify)" ;;
esac
