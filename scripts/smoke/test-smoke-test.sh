#!/usr/bin/env bash
# scripts/smoke/test-smoke-test.sh: offline self-test of scripts/smoke/smoke-test.sh, focused on
# its HTTP checks and the --cacert / --connect-to curl options (Phase 17 A9: self-signed dev
# certificate pinned by the client).
#
# WHO RUNS IT: infra-engineer, code-reviewer evidence, anyone. It makes no network or AWS call:
#   every case runs smoke-test.sh with a PATH that holds stub curl, aws and terraform commands
#   (written by setup), a wrapper for the real git and jq, and /usr/bin:/bin. The stub terraform
#   does nothing on init, so the repository's .terraform directory is not touched. Nothing is
#   written inside this repository.
#
# Three steps, because the PreToolUse guard refuses script chains deeper than three levels
# (this script -> smoke-test.sh -> common.sh), so this script never runs smoke-test.sh itself:
#   1. bash scripts/smoke/test-smoke-test.sh setup <dir>
#        <dir>: absolute, OUTSIDE the repository, not existing yet (its parent must exist).
#        Writes one directory per case, <dir>/cases.tsv and <dir>/commands.txt.
#   2. From the repository root, run the lines of <dir>/commands.txt as written.
#   3. bash scripts/smoke/test-smoke-test.sh verify <dir>
#        Checks each case's exit status and output, and the argv of every stub curl call: with
#        --cacert / --connect-to each call carries the option; without them no call does
#        (default behaviour unchanged). Exit 0 all passed; 1 a case failed; 3 cases skipped
#        because jq is not on PATH (INCOMPLETE).
#
# Requires: bash >= 4, git; jq (smoke-test.sh needs it).
set -euo pipefail

REPO_ROOT="$(git rev-parse --show-toplevel)"
REPO_ROOT="$(cd "$REPO_ROOT" && pwd -P)"
CONNECT="smoke.example.test:443:alb-123.us-east-2.elb.example.test:443"

die() {
  printf '==> FAIL %s\n' "$*" >&2
  exit 2
}

# id  expected-rc  flags(none|cacert|connect|both)  extra  patterns (";;"-separated fixed strings)
# extra: -  relcacert  nocacert  nopem  connectmismatch  connectbad  nobaseurl
#        crlf        the jq wrapper appends "\r" to every output line of a list filter (one that
#                    contains "[]"), as jq on Windows does; those lines are read by while-read
#                    and mapfile, where no shell drops the CR. Scalar reads go through $(...),
#                    which Git Bash strips, so the wrapper leaves them alone (on Linux a CR there
#                    would also break common.sh, which this test does not cover).
#        mutantcrlf  as crlf, but runs <dir>/mutant/smoke-test.sh: a copy of smoke-test.sh with
#                    its six `| tr -d '\r'` removed. It must FAIL (stub aws refuses a CR in an
#                    argument), which shows that case 10 passes because of those six strips.
# The stub aws and curl refuse any argument holding a CR, in every case.
CASES=$(
  cat <<'EOF'
01	0	none	-	==> CHECK http-query-api-liveness PASS https://smoke.example.test/healthz -> 200;;==> CHECK http-query-api-readiness PASS https://smoke.example.test/readyz -> 200;;==> RESULT smoke test passed
02	0	cacert	-	==> CHECK http-query-api-liveness PASS;;==> CHECK http-query-api-readiness PASS;;==> RESULT smoke test passed
03	0	connect	-	==> CHECK http-query-api-liveness PASS;;==> CHECK http-query-api-readiness PASS;;==> RESULT smoke test passed
04	0	both	-	==> CHECK http-query-api-liveness PASS;;==> CHECK http-query-api-readiness PASS;;==> RESULT smoke test passed
05	1	none	relcacert	--cacert needs an absolute path
06	1	none	nocacert	is not a readable file
07	1	none	connectmismatch	--connect-to must start with the --base-url host and port (smoke.example.test:443)
08	1	none	connectbad	--connect-to must be <host>:<port>:<target host>:<port>
09	1	none	nobaseurl	--cacert and --connect-to need --base-url
10	0	both	crlf	==> CHECK s3-b1 PASS;;==> CHECK dynamodb-t1 PASS ACTIVE;;==> CHECK vector-index-i1 PASS;;==> CHECK ecs-svc-count PASS;;==> CHECK target-health-query-api PASS;;==> CHECK http-query-api-readiness PASS https://smoke.example.test/readyz -> 200;;==> RESULT smoke test passed
11	1	none	mutantcrlf	stub aws: CR in argument;;==> FAIL smoke test:
12	1	none	nopem	--cacert file is not a PEM certificate bundle (no BEGIN CERTIFICATE line)
EOF
)

write_stubs() { # write_stubs <bin dir> <real git> <real jq or empty> <crlf: 0|1>
  local bin="$1" git_real="$2" jq_real="$3" crlf="$4"
  mkdir -p "$bin"
  printf '#!/usr/bin/env bash\nexec "%s" "$@"\n' "$git_real" >"$bin/git"
  if [ -n "$jq_real" ] && [ "$crlf" = 1 ]; then
    # CRLF jq: list filters (an argument containing "[]") get a CR before every newline.
    printf '#!/usr/bin/env bash\ncase " $* " in\n  *"[]"*) "%s" "$@" | awk '"'"'{ printf "%%s\\r\\n", $0 }'"'"'; exit "${PIPESTATUS[0]}" ;;\nesac\nexec "%s" "$@"\n' \
      "$jq_real" "$jq_real" >"$bin/jq"
  elif [ -n "$jq_real" ]; then
    printf '#!/usr/bin/env bash\nexec "%s" "$@"\n' "$jq_real" >"$bin/jq"
  fi

  cat >"$bin/curl" <<'STUB'
#!/usr/bin/env bash
# Stub curl for test-smoke-test.sh: logs its argv and answers 200 for /healthz and /readyz.
# An argument holding a CR is refused (exit 3, code 000), as a real URL with a CR would fail.
here="$(cd "$(dirname "$0")/.." && pwd)"
{ printf 'curl'; for a in "$@"; do printf ' [%s]' "$a"; done; printf '\n'; } >>"$here/calls.log"
for a in "$@"; do case "$a" in *$'\r'*) printf 'curl: (3) stub: CR in argument\n' >&2; printf '000'; exit 3 ;; esac; done
url=""
for a in "$@"; do case "$a" in https://*) url="$a" ;; esac; done
case "${url#https://smoke.example.test}" in
  /healthz | /readyz) printf '200' ;;
  *) printf '404' ;;
esac
STUB

  cat >"$bin/aws" <<'STUB'
#!/usr/bin/env bash
# Stub aws for test-smoke-test.sh: the read-only calls of smoke-test.sh, all healthy.
# An argument holding a CR (a bucket, table, index, service or target group name read from a
# CRLF jq line) is refused, as the real aws would not find that resource.
here="$(cd "$(dirname "$0")/.." && pwd)"
{ printf 'aws'; for a in "$@"; do printf ' [%s]' "$a"; done; printf '\n'; } >>"$here/calls.log"
for a in "$@"; do case "$a" in *$'\r'*) printf 'stub aws: CR in argument\n' >&2; exit 254 ;; esac; done
case "$1 $2" in
  "sts get-caller-identity") printf '123456789012\n' ;;
  "s3api head-bucket") ;;
  "dynamodb describe-table") printf 'ACTIVE\n' ;;
  "s3vectors get-index")
    while [ $# -gt 0 ]; do [ "$1" = --index-name ] && { printf '%s\n' "$2"; exit 0; }; shift; done ;;
  "neptune describe-db-clusters") printf 'available\n' ;;
  "ecs describe-services") printf '1\t1\tarn:aws:ecs:us-east-2:123456789012:task-definition/qa:1\n' ;;
  "elbv2 describe-target-health") printf 'healthy\tNone\n' ;;
  *) printf 'stub aws: unexpected command\n' >&2; exit 252 ;;
esac
STUB

  cat >"$bin/terraform" <<'STUB'
#!/usr/bin/env bash
# Stub terraform for test-smoke-test.sh: init (no-op), workspace show, output -json only.
here="$(cd "$(dirname "$0")/.." && pwd)"
{ printf 'terraform'; for a in "$@"; do printf ' [%s]' "$a"; done; printf '\n'; } >>"$here/calls.log"
case "$2 ${3:-}" in
  "init "*) exit 0 ;;
  "workspace show") printf 'default\n' ;;
  "output -json")
    printf '%s\n' '{"environment":{"value":"dev"},"project":{"value":"scholarchain"},"name_prefix":{"value":"scholarchain-dev"},"aws_region":{"value":"us-east-2"},"account_id":{"value":"123456789012"},"bucket_names":{"value":["b1"]},"dynamodb_table_names":{"value":{"audit":"t1"}},"vector_bucket_name":{"value":"vb"},"vector_index_names":{"value":["i1"]},"neptune":{"value":{"cluster_identifier":"nc"}},"ecs_cluster_name":{"value":"c"},"ecs_service_names":{"value":{"query-api":"svc"}},"ingress_target_group_arns":{"value":{"query-api":"arn:aws:elasticloadbalancing:us-east-2:123456789012:targetgroup/qa/1"}},"ingress_probe_paths":{"value":{"query-api":{"liveness":"/healthz","readiness":"/readyz"}}}}' ;;
  *) printf 'stub terraform: unexpected command\n' >&2; exit 1 ;;
esac
STUB
  chmod +x "$bin"/*
}

setup() {
  local dir="${1:-}" git_real jq_real id rc flags extra pats c parent args
  [ -n "$dir" ] || die "usage: test-smoke-test.sh setup <absolute dir outside the repository>"
  [[ "$dir" == /* ]] || die "<dir> must be absolute"
  [ ! -e "$dir" ] || die "$dir already exists"
  [ -d "$(dirname "$dir")" ] || die "the parent of $dir does not exist"
  parent="$(cd "$(dirname "$dir")" && pwd -P)"
  case "${parent,,}/" in "${REPO_ROOT,,}"/*) die "$dir is inside the repository" ;; esac
  dir="$parent/$(basename "$dir")"
  git_real="$(command -v git)"
  jq_real="$(command -v jq || true)"
  mkdir -p "$dir/out"
  printf 'bucket = "stub"\n' >"$dir/dev.backend.hcl"
  # A dummy pin file: smoke-test.sh checks it is readable and holds a BEGIN CERTIFICATE line,
  # and hands its path to curl. not-pem.crt is readable but has no such line (case 12).
  printf -- '-----BEGIN CERTIFICATE-----\nU2VsZlRlc3REdW1teUNlcnRpZmljYXRl\n-----END CERTIFICATE-----\n' >"$dir/pin-cacert.crt"
  printf 'dummy file without a certificate block\n' >"$dir/not-pem.crt"
  # The mutant for case 11: smoke-test.sh without its six CR strips (it still sources
  # scripts/deploy/lib/common.sh relative to the repository root, where commands.txt runs).
  mkdir -p "$dir/mutant"
  local n_fix n_left
  n_fix="$(grep -c "| tr -d '\\\\r'" "$REPO_ROOT/scripts/smoke/smoke-test.sh" || true)"
  sed "s/ | tr -d '\\\\r'//" "$REPO_ROOT/scripts/smoke/smoke-test.sh" >"$dir/mutant/smoke-test.sh"
  n_left="$(grep -c "| tr -d '\\\\r'" "$dir/mutant/smoke-test.sh" || true)"
  [ "$n_fix" = 6 ] && [ "$n_left" = 0 ] ||
    die "mutant: expected 6 CR strips in smoke-test.sh and 0 in the mutant, found $n_fix and $n_left"
  printf '%s\n' "$CASES" >"$dir/cases.tsv"
  printf '%s\n' "${jq_real:-NONE}" >"$dir/jq.txt"
  : >"$dir/commands.txt"
  local sut crlf
  while IFS=$'\t' read -r id rc flags extra pats; do
    c="$dir/c$id"
    mkdir -p "$c"
    : >"$c/calls.log"
    crlf=0
    sut="scripts/smoke/smoke-test.sh"
    case "$extra" in
      crlf) crlf=1 ;;
      mutantcrlf) crlf=1 sut="$dir/mutant/smoke-test.sh" ;;
    esac
    write_stubs "$c/bin" "$git_real" "$jq_real" "$crlf"
    args="--base-url https://smoke.example.test"
    case "$flags" in
      cacert) args="$args --cacert $dir/pin-cacert.crt" ;;
      connect) args="$args --connect-to $CONNECT" ;;
      both) args="$args --cacert $dir/pin-cacert.crt --connect-to $CONNECT" ;;
    esac
    case "$extra" in
      relcacert) args="$args --cacert pin-cacert.crt" ;;
      nocacert) args="$args --cacert $dir/missing.crt" ;;
      nopem) args="$args --cacert $dir/not-pem.crt" ;;
      connectmismatch) args="$args --connect-to other.example.test:443:alb-123.us-east-2.elb.example.test:443" ;;
      connectbad) args="$args --connect-to smoke.example.test:443" ;;
      nobaseurl) args="--cacert $dir/pin-cacert.crt" ;;
    esac
    printf 'env -u CLAUDECODE PATH=%s/bin:/usr/bin:/bin SCHOLARCHAIN_BACKEND_CONFIG=%s/dev.backend.hcl bash %s dev %s >%s/out/%s.txt 2>&1; echo $? >%s/out/%s.rc\n' \
      "$c" "$dir" "$sut" "$args" "$dir" "$id" "$dir" "$id" >>"$dir/commands.txt"
  done <<<"$CASES"
  printf '==> setup done: %s cases in %s (jq: %s)\n' "$(wc -l <"$dir/cases.tsv" | tr -d ' ')" "$dir" "${jq_real:-NOT ON PATH, cases will be SKIPPED}"
  printf '    next: from %s run the lines of %s/commands.txt, then: bash scripts/smoke/test-smoke-test.sh verify %s\n' "$REPO_ROOT" "$dir" "$dir"
}

verify() {
  local dir="${1:-}" id rc flags extra pats out got why p rest log ncurl nca nct fails=0 skips=0 passes=0
  [ -n "$dir" ] && [ -f "$dir/cases.tsv" ] || die "usage: test-smoke-test.sh verify <dir from setup>"
  while IFS=$'\t' read -r id rc flags extra pats; do
    out="$dir/out/$id.txt"
    log="$dir/c$id/calls.log"
    if [ "$(cat "$dir/jq.txt")" = NONE ]; then
      printf '==> CASE %s SKIP jq not on PATH (expected exit %s)\n' "$id" "$rc"
      skips=$((skips + 1))
      continue
    fi
    why=""
    if [ ! -f "$dir/out/$id.rc" ]; then
      why="not run (no $dir/out/$id.rc)"
    else
      got="$(tr -d '\r\n ' <"$dir/out/$id.rc")"
      [ "$got" = "$rc" ] || why="exit $got, expected $rc"
      rest="$pats"
      while [ -n "$rest" ]; do
        p="${rest%%;;*}"
        [ "$rest" = "${rest#*;;}" ] && rest="" || rest="${rest#*;;}"
        grep -qF -- "$p" "$out" || why="$why; missing output: $p"
      done
      ncurl="$(grep -c '^curl ' "$log" || true)"
      nca="$(grep '^curl ' "$log" | grep -c ' \[--cacert\] \[[^]]*pin-cacert\.crt\]' || true)"
      nct="$(grep '^curl ' "$log" | grep -cF " [--connect-to] [$CONNECT]" || true)"
      if [ "$rc" = 0 ]; then
        [ "$ncurl" = 2 ] || why="$why; $ncurl curl calls, expected 2 (liveness, readiness)"
        ! grep -q $'\r' "$log" || why="$why; a CR reached an aws or curl argument"
      elif [ "$extra" = mutantcrlf ]; then
        # The mutant must fail BECAUSE a CR reached a stub argument (not for another reason).
        grep -q $'\r' "$log" || why="$why; the mutant failed, but no CR reached a stub argument"
      else
        [ "$ncurl" = 0 ] || why="$why; a refused run called curl $ncurl time(s)"
      fi
      case "$flags" in
        cacert | both) [ "$nca" = "$ncurl" ] || why="$why; --cacert on $nca of $ncurl curl calls" ;;
        *) [ "$nca" = 0 ] && ! grep -q '^curl .*\[--cacert\]' "$log" || why="$why; --cacert sent without the flag" ;;
      esac
      case "$flags" in
        connect | both) [ "$nct" = "$ncurl" ] || why="$why; --connect-to on $nct of $ncurl curl calls" ;;
        *) ! grep -q '^curl .*\[--connect-to\]' "$log" || why="$why; --connect-to sent without the flag" ;;
      esac
    fi
    why="${why#; }"
    if [ -z "$why" ]; then
      printf '==> CASE %s PASS exit %s\n' "$id" "$rc"
      passes=$((passes + 1))
    else
      printf '==> CASE %s FAIL %s\n' "$id" "$why"
      sed 's/^/      | /' "$out" 2>/dev/null | head -20 || true
      fails=$((fails + 1))
    fi
  done <"$dir/cases.tsv"
  printf '==> RESULT %s passed, %s failed, %s skipped\n' "$passes" "$fails" "$skips"
  [ "$fails" -eq 0 ] || exit 1
  [ "$skips" -eq 0 ] || {
    printf '==> INCOMPLETE %s case(s) skipped: install jq and rerun setup and the commands\n' "$skips"
    exit 3
  }
}

case "${1:-}" in
  setup) setup "${2:-}" ;;
  verify) verify "${2:-}" ;;
  *) die "usage: test-smoke-test.sh setup <dir> | verify <dir>" ;;
esac
