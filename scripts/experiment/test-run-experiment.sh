#!/usr/bin/env bash
# scripts/experiment/test-run-experiment.sh: offline self-test of run-experiment.sh approval and
# dataset checks (Phase 13 finding F4, the repo-file dataset type, the Phase 16 Conditions rule)
# and of the run record it renders.
#
# WHO RUNS IT: infra-engineer, code-reviewer evidence, anyone, in environment local only.
# It makes no network or AWS call, runs no sbt, and never writes inside this repository. Every
# case runs the runner with environment local and --dry-run only (docs/agents.md section 7).
#
# The self-test runs in three steps, because the PreToolUse guard refuses script chains deeper
# than three levels (this script -> run-experiment.sh -> common.sh / run-bounded-pipeline.sh),
# so this script never executes the runner itself:
#   1. bash scripts/experiment/test-run-experiment.sh setup <dir> [runner]
#        <dir> must be an absolute path OUTSIDE the repository that does not exist yet (its
#        parent must exist). Builds one throwaway git repository per case under <dir> (with a
#        copy of scripts/deploy/lib/common.sh, a one-id datasets/dataset-manifest.yaml, an
#        experiment script, a gold CSV under modules/, a manifest and a gate file), writes
#        <dir>/cases.tsv and <dir>/commands.txt. [runner] is the run-experiment.sh to test
#        (default: the one next to this script); pass a saved older copy to see which cases that
#        version fails. Any failure while building a case repository ends setup (exit 2).
#   2. From <dir>, run the lines of <dir>/commands.txt as written (each is
#        cd rNN && bash <runner> local experiments/t/manifest.txt --approved-sha256 <hex>
#          --approval-ref docs/agent-runs/p1/human-gate.md --dry-run
#          >../out/NN.txt 2>&1; echo $? >../out/NN.rc; cd ..
#      ), for example by pasting them into one shell command after "cd <dir> &&". A dry run
#      writes no file; it prints the would-be run record between "==> DRY-RUN RECORD BEGIN" and
#      "==> DRY-RUN RECORD END", so the record lands only in <dir>/out/NN.txt.
#   3. bash scripts/experiment/test-run-experiment.sh verify <dir>
#        Compares each case's exit status and "==> CHECK <name> FAIL" lines with the expectation.
#        For every pass case it also checks the printed run record: it is valid JSON (node
#        JSON.parse if node is on PATH, otherwise a structural check; the method is printed),
#        datasetType is "repo-file" with datasetSha256 equal to the dataset hash, or "manifest"
#        with no datasetSha256, status is DRY-RUN, and no run-record.json file was written.
#        Exit 0 if every case passed, 1 otherwise. <dir> is left for inspection; remove it
#        yourself (it is outside the repository and holds no data of value).
# Requires: bash >= 4.4, git >= 2.28, sha256sum, awk; node (optional, for the JSON parse); the
#   runner's own requirements for step 2.
set -euo pipefail
shopt -s inherit_errexit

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

# canon <path>: lower-cased cygpath -m form (C:/...) where cygpath exists, as resolve_out_dir in
# run-experiment.sh compares paths; MSYS keeps the case the caller typed.
canon() {
  local p="$1"
  if command -v cygpath >/dev/null 2>&1; then p="$(cygpath -m "$p")"; fi
  printf '%s' "${p,,}"
}

# Fixed identity and dates: the same runner gives the same commits and hashes on every setup.
export GIT_AUTHOR_DATE="2026-11-27T00:00:00Z" GIT_COMMITTER_DATE="2026-11-27T00:00:00Z"
g() { git -c user.name=selftest -c user.email=selftest@example.invalid -c core.autocrlf=false -c init.defaultBranch=main "$@"; }

# make_repo <dir>: base commit with common lib, dataset manifest, experiment script and a gold
# file. Prints the base commit SHA. Runs in a command substitution; inherit_errexit plus the
# caller's checks make any failure fatal.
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
#   <manifest environment>
# Writes the manifest and the gate file, commits them, prints the manifest SHA-256.
write_case() {
  local d="$1" base="$2" sigtext="$3" extra="$4" header="$5" menv="$6" msha
  {
    printf 'manifest_version: 1\nexperiment_id: selftest-exp\ntitle: self test\nowner: experiment-engineer\n'
    printf 'approval: human-approved\napproved_commit: %s\nenvironment: %s\nrunner: local-script\n' "$base" "$menv"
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
mut_symlink() { # a tracked symlink (mode 120000) whose working-tree form is a plain file
  [ "$2" = pre ] || return 0
  local blob
  (
    cd "$1"
    # core.symlinks=false (the Git for Windows default): the link is checked out as a small
    # plain file holding the target, and git add keeps the recorded 120000 mode.
    g config core.symlinks false
    printf 'gold.csv' >modules/entity-resolution/gold/link.csv
    blob="$(g hash-object -w modules/entity-resolution/gold/link.csv)"
    g update-index --add --cacheinfo "120000,$blob,modules/entity-resolution/gold/link.csv"
  )
}

N=0
# case_ <name> <pass|refuse:<check>> <signature text> <extra manifest lines> [header] [mutation]
#   [manifest environment]
# For a pass case, the record expectation is derived from the extra manifest lines:
# repo:<dataset_sha256> for dataset_type repo-file, else manifest.
case_() {
  local name="$1" want="$2" sig="$3" extra="$4" header="${5:-Status: AWAITING HUMAN SIGNATURE}" mut="${6:-}" menv="${7:-local}"
  local id d base msha rec="-"
  printf -v id '%02d' "$N"
  N=$((N + 1))
  d="$DIR/r$id"
  base="$(make_repo "$d")" || die "case $id: building the case repository failed"
  [[ "$base" =~ ^[0-9a-f]{40}$ ]] || die "case $id: base commit is not a SHA: '$base'"
  if [ -n "$mut" ]; then "$mut" "$d" pre || die "case $id: mutation $mut pre failed"; fi
  msha="$(write_case "$d" "$base" "$sig" "$extra" "$header" "$menv")" || die "case $id: writing the case failed"
  [[ "$msha" =~ ^[0-9a-f]{64}$ ]] || die "case $id: manifest hash is not a SHA-256: '$msha'"
  if [ -n "$mut" ]; then "$mut" "$d" post || die "case $id: mutation $mut post failed"; fi
  if [ "$want" = pass ]; then
    if [[ "$extra" == *"dataset_type: repo-file"* ]]; then
      rec="repo:$(sed -n 's/^dataset_sha256: //p' <<<"$extra")"
    else
      rec=manifest
    fi
  fi
  printf '%s\t%s\t%s\t%s\n' "$id" "$want" "$rec" "$name" >>"$DIR/cases.tsv"
  printf 'cd r%s && bash %s local experiments/t/manifest.txt --approved-sha256 %s --approval-ref docs/agent-runs/p1/human-gate.md --dry-run >../out/%s.txt 2>&1; echo $? >../out/%s.rc; cd ..\n' \
    "$id" "$RUNNER" "$msha" "$id" "$id" >>"$DIR/commands.txt"
}

setup() {
  RUNNER="${1:-$SELF_DIR/run-experiment.sh}"
  [ -f "$RUNNER" ] || die "runner not found: $RUNNER"
  RUNNER="$(cd "$(dirname "$RUNNER")" && pwd -P)/$(basename "$RUNNER")"
  case "$RUNNER" in *[!A-Za-z0-9._/-]*) die "runner path may contain only [A-Za-z0-9._/-]" ;; esac
  [ ! -e "$DIR" ] || die "$DIR already exists; choose a new directory"
  # Resolve and check BEFORE creating anything: compare lower-cased cygpath -m forms.
  local parent
  parent="$(dirname "$DIR")"
  [ -d "$parent" ] || die "the parent of $DIR does not exist"
  DIR="$(cd "$parent" && pwd -P)/$(basename "$DIR")"
  case "$(canon "$DIR")/" in "$(canon "$SRC_ROOT")"/*) die "$DIR is inside the repository" ;; esac
  mkdir -p "$DIR/out"

  local SIG_OK GOLD_SHA REPO_FILE ZERO LINK_SHA
  SIG_OK=$'## Signature\nName: Test Signer, Date: 11/27/26\nDecision: ACCEPT'
  GOLD_SHA="$(printf 'a,b\n1,2\n' | sha256sum | cut -d' ' -f1)"
  LINK_SHA="$(printf 'gold.csv' | sha256sum | cut -d' ' -f1)"
  ZERO="$(printf '%064d' 0)"
  REPO_FILE=$'dataset_type: repo-file\ndataset_id: modules/entity-resolution/gold/gold.csv\n'
  local MID=$'dataset_id: dblp\n'
  local RF=$'dataset_type: repo-file\ndataset_id: '

  # --- Task A (F4): decision value, Name: line, Signature section ---
  case_ "Decision: ACCEPT passes" pass "$SIG_OK" "$MID"
  case_ "Decision: ACCEPT with trailing blanks and CRLF passes" pass $'## Signature\r\nName: T\r\nDecision: ACCEPT  \r' "$MID"
  case_ "Decision: ACCEPT WITH CONDITIONS refused" refuse:approval-record-decision $'## Signature\nName: T\nDecision: ACCEPT WITH CONDITIONS' "$MID"
  case_ "Decision: ACCEPTED refused" refuse:approval-record-decision $'## Signature\nName: T\nDecision: ACCEPTED' "$MID"
  case_ "Decision: REJECT refused" refuse:approval-record-decision $'## Signature\nName: T\nDecision: REJECT' "$MID"
  case_ "Decision: APPROVE refused" refuse:approval-record-decision $'## Signature\nName: T\nDecision: APPROVE' "$MID"
  case_ "lowercase decision: accept refused" refuse:approval-record-decision $'## Signature\nName: T\ndecision: accept' "$MID"
  case_ "a second decision line (REJECT) refused" refuse:approval-record-decision $'## Signature\nName: T\nDecision: ACCEPT\n**Decision:** REJECT' "$MID"
  case_ "Decision: ACCEPT only outside the Signature section refused" refuse:approval-record-decision $'## Signature\nName: T\n\n## Notes\nDecision: ACCEPT' "$MID"
  case_ "missing Name: line refused" refuse:approval-record-name $'## Signature\nDecision: ACCEPT' "$MID"
  case_ "Name: line only outside the Signature section refused" refuse:approval-record-name $'## Signature\nDecision: ACCEPT' "$MID" $'Status: drafted\nName: T'
  case_ "missing Signature section refused" refuse:approval-record-signature-section $'## Sign-off\nName: T\nDecision: ACCEPT' "$MID"
  case_ "two Signature sections refused" refuse:approval-record-signature-section $'## Signature\nName: T\nDecision: ACCEPT\n\n## Signature\nName: T\nDecision: REJECT' "$MID"
  case_ "AWAITING in the header only passes" pass "$SIG_OK" "$MID" "Status: AWAITING HUMAN SIGNATURE"
  case_ "AWAITING in the Signature section refused" refuse:approval-record-signed $'## Signature\nStatus: AWAITING HUMAN SIGNATURE\nName: T\nDecision: ACCEPT' "$MID" "Status: drafted"
  case_ "AWAITING under a ### sub-heading of Signature refused" refuse:approval-record-signed $'## Signature\nName: T\nDecision: ACCEPT\n### Note\nAWAITING HUMAN SIGNATURE' "$MID" "Status: drafted"

  # --- Human decision (Phase 16 review P1-5): no Conditions line under Decision: ACCEPT ---
  case_ "Decision: ACCEPT plus Conditions: line refused" refuse:approval-record-conditions $'## Signature\nName: T\nDecision: ACCEPT\nConditions: 1, 2 and 3 stay open' "$MID"
  case_ "Decision: ACCEPT plus **Conditions:** (bold) refused" refuse:approval-record-conditions $'## Signature\nName: T\nDecision: ACCEPT\n**Conditions:** see below' "$MID"
  case_ "Decision: ACCEPT plus '- conditions' (list, lowercase) refused" refuse:approval-record-conditions $'## Signature\nName: T\nDecision: ACCEPT\n- conditions: none' "$MID"
  case_ "Conditions line under a ### sub-heading of Signature refused" refuse:approval-record-conditions $'## Signature\nName: T\nDecision: ACCEPT\n### Detail\nCONDITIONS: R-1 open' "$MID"
  case_ "plain Decision: ACCEPT control passes" pass $'## Signature\nName: T\nDecision: ACCEPT' "$MID"
  case_ "Conditions text only outside the Signature section passes" pass "$SIG_OK" "$MID" $'Status: drafted\nConditions: listed in the review, not part of the decision'

  # --- Task B: dataset types ---
  case_ "manifest type (implicit) with a manifest id passes" pass "$SIG_OK" "$MID"
  case_ "manifest type (explicit) with a manifest id passes" pass "$SIG_OK" $'dataset_type: manifest\ndataset_id: dblp\n'
  case_ "manifest type with an unknown id refused" refuse:field-dataset_id "$SIG_OK" $'dataset_id: nosuch\n'
  case_ "manifest type with dataset_sha256 refused" refuse:field-dataset_sha256 "$SIG_OK" "${MID}dataset_sha256: $GOLD_SHA"$'\n'
  case_ "unknown dataset_type refused" refuse:field-dataset_type "$SIG_OK" $'dataset_type: s3\ndataset_id: dblp\n'
  case_ "repo-file with the right hash passes" pass "$SIG_OK" "${REPO_FILE}dataset_sha256: $GOLD_SHA"$'\n'
  case_ "repo-file with a wrong hash refused" refuse:field-dataset_sha256 "$SIG_OK" "${REPO_FILE}dataset_sha256: $ZERO"$'\n'
  case_ "repo-file without dataset_sha256 refused" refuse:field-dataset_sha256 "$SIG_OK" "$REPO_FILE"
  case_ "repo-file untracked refused" refuse:field-dataset_id "$SIG_OK" "${RF}experiments/t/data.csv"$'\n'"dataset_sha256: $(printf 'x\n' | sha256sum | cut -d' ' -f1)"$'\n' "" mut_untracked
  case_ "repo-file modified in the working tree refused" refuse:field-dataset_id "$SIG_OK" "${REPO_FILE}dataset_sha256: $GOLD_SHA"$'\n' "" mut_modified
  case_ "repo-file tracked symlink (mode 120000) refused" refuse:field-dataset_id "$SIG_OK" "${RF}modules/entity-resolution/gold/link.csv"$'\n'"dataset_sha256: $LINK_SHA"$'\n' "" mut_symlink
  case_ "repo-file with .. refused" refuse:field-dataset_id "$SIG_OK" "${RF}modules/../modules/entity-resolution/gold/gold.csv"$'\n'"dataset_sha256: $GOLD_SHA"$'\n'
  case_ "repo-file with // refused" refuse:field-dataset_id "$SIG_OK" "${RF}modules//entity-resolution/gold/gold.csv"$'\n'"dataset_sha256: $GOLD_SHA"$'\n'
  case_ "repo-file with a leading ./ refused" refuse:field-dataset_id "$SIG_OK" "${RF}./modules/entity-resolution/gold/gold.csv"$'\n'"dataset_sha256: $GOLD_SHA"$'\n'
  case_ "repo-file nonexistent file refused" refuse:field-dataset_id "$SIG_OK" "${RF}modules/entity-resolution/gold/nosuch.csv"$'\n'"dataset_sha256: $GOLD_SHA"$'\n'
  case_ "repo-file absolute path refused" refuse:field-dataset_id "$SIG_OK" "${RF}/modules/entity-resolution/gold/gold.csv"$'\n'"dataset_sha256: $GOLD_SHA"$'\n'
  case_ "repo-file outside modules/ and experiments/ refused" refuse:field-dataset_id "$SIG_OK" "${RF}datasets/dataset-manifest.yaml"$'\n'"dataset_sha256: $GOLD_SHA"$'\n'
  # Environment dev: section 7 lets infra-engineer run the runner with local --dry-run only, so
  # this case keeps <env> local and sets the manifest's environment field to dev; the runner
  # refuses repo-file unless both are local. The <env> dev path itself is not exercised here.
  case_ "repo-file with manifest environment dev refused" refuse:field-dataset_type "$SIG_OK" "${REPO_FILE}dataset_sha256: $GOLD_SHA"$'\n' "" "" dev

  printf 'setup: %s cases in %s\nrun the lines of %s/commands.txt, then: bash scripts/experiment/test-run-experiment.sh verify %s\n' \
    "$N" "$DIR" "$DIR" "$DIR"
}

# check_record <case dir> <out file> <expectation manifest|repo:<sha>> <record file>: prints one
# reason per failed check; returns 1 if any failed.
check_record() {
  local cdir="$1" out="$2" rec="$3" rf="$4" bad=0 wtype wsha="" method nodepath
  awk '{ sub(/\r$/, "") } /^==> DRY-RUN RECORD END$/ { f = 0 } f { print } /^==> DRY-RUN RECORD BEGIN$/ { f = 1 }' "$out" >"$rf"
  if [ ! -s "$rf" ]; then
    echo "no DRY-RUN RECORD block in the output"
    return 1
  fi
  case "$rec" in
    manifest) wtype=manifest ;;
    repo:*)
      wtype=repo-file
      wsha="${rec#repo:}"
      ;;
    *)
      echo "unknown record expectation '$rec'"
      return 1
      ;;
  esac
  # Text checks (always): exact field lines as rendered.
  grep -q -x -F "  \"datasetType\": \"$wtype\"," "$rf" || {
    echo "record has no line \"datasetType\": \"$wtype\""
    bad=1
  }
  if [ -n "$wsha" ]; then
    grep -q -x -F "  \"datasetSha256\": \"$wsha\"," "$rf" || {
      echo "record has no line \"datasetSha256\": \"$wsha\""
      bad=1
    }
  elif grep -q -F '"datasetSha256"' "$rf"; then
    echo "record has datasetSha256 for a manifest dataset"
    bad=1
  fi
  # JSON validity.
  if command -v node >/dev/null 2>&1; then
    method=node
    nodepath="$rf"
    if command -v cygpath >/dev/null 2>&1; then nodepath="$(cygpath -w "$rf")"; fi
    # shellcheck disable=SC2016
    if ! node -e '
      const fs = require("fs");
      const [file, wtype, wsha] = process.argv.slice(1);
      let r;
      try { r = JSON.parse(fs.readFileSync(file, "utf8")); } catch (e) { console.log("invalid JSON: " + e.message); process.exit(1); }
      const errs = [];
      if (r.datasetType !== wtype) errs.push("JSON datasetType is " + JSON.stringify(r.datasetType));
      if (wsha === "-") { if ("datasetSha256" in r) errs.push("JSON has datasetSha256 for a manifest dataset"); }
      else if (r.datasetSha256 !== wsha) errs.push("JSON datasetSha256 is " + JSON.stringify(r.datasetSha256));
      if (r.status !== "DRY-RUN" || r.exitStatus !== null) errs.push("JSON status/exitStatus is " + r.status + "/" + r.exitStatus);
      if (r.recordType !== "scholarchain-experiment-run") errs.push("JSON recordType is " + r.recordType);
      errs.forEach(e => console.log(e));
      process.exit(errs.length ? 1 : 0);
    ' "$nodepath" "$wtype" "${wsha:--}"; then
      bad=1
    fi
  else
    # Structural fallback: one top-level object; braces and brackets balance; no trailing comma
    # before a closing brace or bracket; every member line is "key": value.
    method=structural
    if ! awk '
      NR == 1 && $0 != "{" { print "first line is not {"; bad = 1 }
      { last = $0; t = $0; gsub(/"([^"\\]|\\.)*"/, "\"\"", t)
        o += gsub(/[{[]/, "&", t); c += gsub(/[]}]/, "&", t)
        if (prev ~ /,[[:space:]]*$/ && $0 ~ /^[[:space:]]*[]}]/) { print "trailing comma before line " NR; bad = 1 }
        prev = $0 }
      END { if (last != "}") { print "last line is not }"; bad = 1 }
            if (o != c) { print "unbalanced braces or brackets"; bad = 1 }
            exit bad }' "$rf"; then
      bad=1
    fi
  fi
  echo "json-check: $method"
  # A dry run writes no file.
  if [ -n "$(find "$cdir" -name run-record.json -not -path '*/.git/*' 2>/dev/null)" ]; then
    echo "a run-record.json file was written by a dry run"
    bad=1
  fi
  [ "$bad" -eq 0 ]
}

verify() {
  [ -f "$DIR/cases.tsv" ] || die "$DIR/cases.tsv not found; run setup first"
  local id want rec name out rc good why pass=0 fail=0 total=0 nrec=0
  while IFS=$'\t' read -r id want rec name; do
    total=$((total + 1))
    good=false
    why=""
    out="$DIR/out/$id.txt"
    rc="$(tr -d '\r\n' <"$DIR/out/$id.rc" 2>/dev/null || echo missing)"
    if [ -f "$out" ]; then
      case "$want" in
        pass)
          if [ "$rc" = 0 ] && grep -q '^==> RESULT DRY-RUN' "$out"; then
            nrec=$((nrec + 1))
            if why="$(check_record "$DIR/r$id" "$out" "$rec" "$DIR/out/$id.record.json")"; then good=true; fi
          fi
          ;;
        refuse:*) [ "$rc" = 3 ] && grep -q "^==> CHECK ${want#refuse:} FAIL" "$out" && good=true ;;
      esac
    fi
    if $good; then
      pass=$((pass + 1))
      if [ "$want" = pass ]; then
        printf 'ok   %s %s [record %s; %s]\n' "$id" "$name" "$rec" "$(grep '^json-check: ' <<<"$why" | head -n 1)"
      else
        printf 'ok   %s %s\n' "$id" "$name"
      fi
    else
      fail=$((fail + 1))
      printf 'FAIL %s %s (wanted %s, exit %s)\n' "$id" "$name" "$want" "$rc"
      [ -z "$why" ] || sed 's/^/       record: /' <<<"$why"
      [ ! -f "$out" ] || grep -E '^==> (CHECK [^ ]+ FAIL|FAIL)' "$out" | sed 's/^/       /' || true
    fi
  done <"$DIR/cases.tsv"
  printf '\n%s passed, %s failed, %s cases (%s pass cases reached the record check)\n' "$pass" "$fail" "$total" "$nrec"
  [ "$fail" -eq 0 ] && [ "$total" -gt 0 ]
}

case "$MODE" in
  setup) setup "${3:-}" ;;
  verify) verify ;;
  *) die "unknown mode '$MODE' (setup | verify)" ;;
esac
