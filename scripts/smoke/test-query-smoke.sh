#!/usr/bin/env bash
# scripts/smoke/test-query-smoke.sh: offline self-test of scripts/smoke/query-smoke.sh.
#
# WHO RUNS IT: infra-engineer, code-reviewer evidence, anyone. It makes no network or AWS call:
#   every case runs query-smoke.sh with a PATH that holds only stub curl, aws and terraform
#   commands (written by setup), a wrapper for the real git and jq, and /usr/bin:/bin. The stub
#   terraform does nothing on init, so the repository's .terraform directory is not touched.
#   Nothing is written inside this repository.
#   Missing-tool cases (05-08) run with PATH = <dir>/cNN/bin ONLY (plus a wrapper for the real
#   bash, which env needs to start the script), so a real curl, jq, aws or terraform in /usr/bin
#   or /bin (usual on Linux) cannot satisfy the tool check. query-smoke.sh runs nothing but
#   `command -v` before that check, so no other coreutils are needed in those cases.
#
# The self-test runs in three steps, because the PreToolUse guard refuses script chains deeper
# than three levels (this script -> query-smoke.sh -> common.sh), so this script never runs
# query-smoke.sh itself:
#   1. bash scripts/smoke/test-query-smoke.sh setup <dir>
#        <dir> must be an absolute path OUTSIDE the repository that does not exist yet (its
#        parent must exist). Writes one directory per case (stub commands and a fake.env that
#        selects the stub behavior), <dir>/cases.tsv and <dir>/commands.txt.
#   2. From the repository root, run the lines of <dir>/commands.txt as written. Each is
#        env [-u CLAUDECODE] PATH=<dir>/cNN/bin[:/usr/bin:/bin] ... bash scripts/smoke/query-smoke.sh
#          dev ... ><dir>/out/NN.txt 2>&1; echo $? ><dir>/out/NN.rc
#      Every case runs with environment variables naming a DUMMY token only.
#   3. bash scripts/smoke/test-query-smoke.sh verify <dir>
#        Checks each case's exit status, its "==> CHECK" lines, the number of POST /v1/query
#        requests the stub curl saw (never more than one), whether the auth header reached curl
#        on stdin, and that the dummy token appears in no output and in no stub command line.
#        Exit 0 if every case passed; 1 if any failed; 3 if every case that ran passed but some
#        were SKIPPED because jq is not on PATH (the self-test is then INCOMPLETE).
#
# Requires: bash >= 4, git; jq for every case past the tool check (query-smoke.sh needs it).
set -euo pipefail

TOKEN="dummy-SMOKETESTTOKEN-0123456789abcdef"
QID="q-0123456789abcdef0123456789abcdef"
CONNECT="smoke.example.test:443:alb-123.us-east-2.elb.example.test:443"
REPO_ROOT="$(git rev-parse --show-toplevel)"
REPO_ROOT="$(cd "$REPO_ROOT" && pwd -P)"

die() {
  printf '==> FAIL %s\n' "$*" >&2
  exit 2
}

# id  expected-rc  posts  auth(match|none)  needs-jq  missing-tool  fake settings  extra  patterns
# extra: one of  -  noflag  flag0  claudecode  notoken  shorttoken  spacetoken  wrongtoken
#        apikey  badenv  httpurl  noquestion
#        cacert  connectto  pinboth  relcacert  nocacert  nopem  connectmismatch  connectbad
#        (cacert / connectto / pinboth: every stub curl call must carry the option; in every
#        other case no call may carry --cacert or --connect-to, so the default is unchanged)
# patterns: ";;"-separated fixed strings that must appear in the output
CASES=$(
  cat <<'EOF'
01	0	1	match	1	-	-	-	==> CHECK healthz PASS;;==> CHECK readyz PASS;;==> CHECK query PASS;;==> CHECK citations PASS;;==> CHECK audit PASS auditId=rag:q-0123456789abcdef0123456789abcdef;;==> RESULT query smoke passed
02	3	0	none	0	-	-	noflag	refused: query-smoke.sh is human-run only
03	3	0	none	0	-	-	flag0	refused: query-smoke.sh is human-run only
04	3	0	none	0	-	-	claudecode	inside a Claude Code session
05	4	0	none	0	curl	-	-	required command not found on PATH: curl
06	4	0	none	0	jq	-	-	required command not found on PATH: jq
07	4	0	none	1	aws	-	-	required command not found on PATH: aws
08	4	0	none	1	terraform	-	-	required command not found on PATH: terraform
09	5	0	none	1	-	-	notoken	SMOKE_API_TOKEN is not set
10	5	0	none	1	-	-	shorttoken	SMOKE_API_TOKEN is not a valid token
11	5	0	none	1	-	-	spacetoken	SMOKE_API_TOKEN is not a valid token
12	2	0	none	1	-	-	badenv	environment 'prod' is not approved
13	2	0	none	1	-	-	httpurl	--base-url must be https://
14	2	0	none	1	-	-	noquestion	--question is required
15	1	0	none	1	-	FAKE_TF=fail	-	terraform output -json failed
16	10	0	none	1	-	FAKE_HEALTHZ=down	-	==> CHECK healthz FAIL GET /healthz -> 000
17	10	0	none	1	-	FAKE_HEALTHZ=500	-	==> CHECK healthz FAIL GET /healthz -> 500
18	11	0	none	1	-	FAKE_READYZ=503	-	==> CHECK healthz PASS;;==> CHECK readyz FAIL GET /readyz -> 503 checks=[auth=ok,queryEngine=failing,graphStore=ok]
19	11	0	none	1	-	FAKE_READYZ=200failing	-	==> CHECK readyz FAIL GET /readyz -> 200 but not ready
20	12	1	mismatch	1	-	-	wrongtoken	==> CHECK query FAIL POST /v1/query -> 401 error=unauthorized
21	12	1	match	1	-	FAKE_QUERY=500	-	==> CHECK query FAIL POST /v1/query -> 500 error=internal_error
22	12	1	match	1	-	FAKE_QUERY=wrongrid	-	is not the X-Request-Id sent
23	13	1	match	1	-	FAKE_QUERY=abstained	-	==> CHECK query PASS;;==> CHECK citations FAIL status is 'abstained', not answered
24	13	1	match	1	-	FAKE_QUERY=noevidence	-	==> CHECK citations FAIL the answer does not carry valid evidence citations (evidence=0
25	13	1	match	1	-	FAKE_QUERY=badcite	-	==> CHECK citations FAIL the answer does not carry valid evidence citations (evidence=2
26	14	1	match	1	-	FAKE_QUERY=badref	-	==> CHECK citations PASS;;==> CHECK audit FAIL provenance audit.ref
27	14	1	match	1	-	FAKE_AUDIT=missing	-	==> CHECK audit FAIL no audit entry auditId=rag:q-0123456789abcdef0123456789abcdef
28	14	1	match	1	-	FAKE_AUDIT=mismatch	-	==> CHECK audit FAIL audit entry auditId=rag:q-0123456789abcdef0123456789abcdef does not match
29	14	1	match	1	-	FAKE_AUDIT=error	-	==> CHECK audit FAIL dynamodb get-item on scholarchain-dev-Audit key auditId=rag:q-0123456789abcdef0123456789abcdef failed: An error occurred (AccessDeniedException)
30	0	1	match	1	-	-	apikey	==> CHECK citations PASS;;==> CHECK audit PASS;;==> RESULT query smoke passed
31	0	1	match	1	-	-	cacert	==> CHECK healthz PASS;;==> CHECK query PASS;;==> RESULT query smoke passed
32	0	1	match	1	-	-	connectto	==> CHECK healthz PASS;;==> CHECK query PASS;;==> RESULT query smoke passed
33	0	1	match	1	-	-	pinboth	==> CHECK readyz PASS;;==> CHECK audit PASS;;==> RESULT query smoke passed
34	2	0	none	1	-	-	relcacert	--cacert needs an absolute path
35	2	0	none	1	-	-	nocacert	is not a readable file
36	2	0	none	1	-	-	connectmismatch	--connect-to must start with the --base-url host and port (smoke.example.test:443)
37	2	0	none	1	-	-	connectbad	--connect-to must be <host>:<port>:<target host>:<port>
38	2	0	none	1	-	-	nopem	--cacert file is not a PEM certificate bundle (no BEGIN CERTIFICATE line)
EOF
)

write_stubs() { # write_stubs <bin dir> <real git> <real jq or empty> <missing tool> <real bash>
  local bin="$1" git_real="$2" jq_real="$3" missing="$4" bash_real="$5"
  mkdir -p "$bin"
  if [ "$missing" != "-" ]; then
    # PATH is this directory only: env must find bash here, and the other wrappers' shebang
    # (#!/usr/bin/env bash) resolves to this one, whose own shebang is absolute (no loop).
    printf '#!%s\nexec "%s" "$@"\n' "$bash_real" "$bash_real" >"$bin/bash"
  fi
  printf '#!/usr/bin/env bash\nexec "%s" "$@"\n' "$git_real" >"$bin/git"
  if [ -n "$jq_real" ] && [ "$missing" != "jq" ]; then
    printf '#!/usr/bin/env bash\nexec "%s" "$@"\n' "$jq_real" >"$bin/jq"
  fi

  if [ "$missing" != "curl" ]; then
    cat >"$bin/curl" <<'STUB'
#!/usr/bin/env bash
# Stub curl for test-query-smoke.sh. Logs its argv (to prove no token is on it) and answers
# from fake.env. Never prints the auth header.
here="$(cd "$(dirname "$0")/.." && pwd)"
source "$here/fake.env"
log="$here/calls.log"
{ printf 'curl'; for a in "$@"; do printf ' [%s]' "$a"; done; printf '\n'; } >>"$log"
out="" url="" method=GET cfg=0 rid="" data=""
while [ $# -gt 0 ]; do
  case "$1" in
    -o) out="$2"; shift 2 ;;
    -w) shift 2 ;;
    -X) method="$2"; shift 2 ;;
    -H) case "$2" in "X-Request-Id: "*) rid="${2#X-Request-Id: }" ;; esac; shift 2 ;;
    --config) [ "$2" = "-" ] && cfg=1; shift 2 ;;
    --data-binary) data="${2#@}"; shift 2 ;;
    --proto | --max-time) shift 2 ;;
    https://*) url="$1"; shift ;;
    *) shift ;;
  esac
done
auth=none
if [ "$cfg" = 1 ]; then
  line="$(cat)"
  if [ "$line" = "header = \"$FAKE_EXPECT_HEADER\"" ]; then auth=match; else auth=mismatch; fi
  printf 'auth=%s\n' "$auth" >>"$log"
fi
path="${url#https://smoke.example.test}"
code=200 body=""
case "$path" in
  /healthz)
    case "${FAKE_HEALTHZ:-200}" in
      down) printf 'curl: (7) Failed to connect to smoke.example.test port 443\n' >&2; printf '000'; exit 7 ;;
      200) body='{"status":"ok"}' ;;
      *) code="$FAKE_HEALTHZ"; body='{"error":{"code":"internal_error"}}' ;;
    esac ;;
  /readyz)
    case "${FAKE_READYZ:-200}" in
      200) body='{"status":"ready","checks":{"auth":"ok","queryEngine":"ok","graphStore":"ok"}}' ;;
      503) code=503; body='{"status":"not_ready","checks":{"auth":"ok","queryEngine":"failing","graphStore":"ok"}}' ;;
      200failing) body='{"status":"ready","checks":{"auth":"ok","queryEngine":"failing","graphStore":"ok"}}' ;;
    esac ;;
  /v1/query)
    printf 'post\n' >>"$log"
    [ "$method" = POST ] || { printf 'not a POST\n' >>"$log"; }
    grep -q '"mode": *"sync"' "$data" || printf 'body-not-sync\n' >>"$log"
    q="$FAKE_QID"
    mode="${FAKE_QUERY:-ok}"
    if [ "$auth" != match ]; then mode=unauthorized; fi
    ev="[{\"evidenceId\":\"$q.G1\",\"kind\":\"graph_fact\",\"link\":\"/v1/evidence/$q.G1\"},{\"evidenceId\":\"$q.S1\",\"kind\":\"semantic_context\",\"link\":\"/v1/evidence/$q.S1\"}]"
    cl="[{\"claimId\":\"claim-1\",\"type\":\"coauthorship\",\"verdict\":\"VERIFIED\",\"text\":\"t\",\"evidenceIds\":[\"$q.G1\"]}]"
    st=answered ref="audit:$q" rr="$rid"
    case "$mode" in
      ok) ;;
      unauthorized) code=401 ;;
      500) code=500 ;;
      wrongrid) rr="someone-else" ;;
      abstained) st=abstained; ev='[]'; cl='[]' ;;
      noevidence) ev='[]'; cl='[]' ;;
      badcite) cl="[{\"claimId\":\"claim-1\",\"evidenceIds\":[\"$q.G9\"]}]" ;;
      badref) ref="audit:q-ffffffffffffffffffffffffffffffff" ;;
    esac
    n=1; [ "$cl" = '[]' ] && n=0
    case "$code" in
      200) body="{\"queryId\":\"$q\",\"requestId\":\"$rr\",\"status\":\"$st\",\"answer\":{\"text\":\"t\",\"claims\":$cl,\"presentedClaims\":$n,\"unverifiedClaimsWithheld\":0,\"notices\":[]},\"abstentions\":[],\"evidence\":$ev,\"gaps\":[],\"provenance\":{\"audit.ref\":\"$ref\"},\"latencyMs\":5,\"clockFailed\":false,\"links\":{\"explain\":\"/v1/explain/$q\"}}" ;;
      401) body='{"error":{"code":"unauthorized","message":"authentication required","requestId":"x","traceId":"y"}}' ;;
      *) body='{"error":{"code":"internal_error","message":"internal error","requestId":"x","traceId":"y"}}' ;;
    esac ;;
  *) code=404; body='{"error":{"code":"not_found"}}' ;;
esac
[ -n "$out" ] && printf '%s' "$body" >"$out"
printf '%s' "$code"
STUB
  fi

  if [ "$missing" != "aws" ]; then
    cat >"$bin/aws" <<'STUB'
#!/usr/bin/env bash
# Stub aws for test-query-smoke.sh: sts get-caller-identity and dynamodb get-item only.
here="$(cd "$(dirname "$0")/.." && pwd)"
source "$here/fake.env"
log="$here/calls.log"
{ printf 'aws'; for a in "$@"; do printf ' [%s]' "$a"; done; printf '\n'; } >>"$log"
case "$1 $2" in
  "sts get-caller-identity") printf '123456789012\n' ;;
  "dynamodb get-item")
    shift 2
    table="" key="" consistent=0
    while [ $# -gt 0 ]; do
      case "$1" in
        --table-name) table="$2"; shift 2 ;;
        --key) key="$(cat "${2#file://}")"; shift 2 ;;
        --consistent-read) consistent=1; shift ;;
        *) shift ;;
      esac
    done
    printf 'getitem table=%s consistent=%s\n' "$table" "$consistent" >>"$log"
    k="$(printf '%s' "$key" | grep -o 'rag:q-[0-9a-f]*' || true)"
    case "${FAKE_AUDIT:-ok}" in
      error) printf 'An error occurred (AccessDeniedException) when calling the GetItem operation: not authorized\n' >&2; exit 254 ;;
      missing) printf '{}\n' ;;
      ok) printf '{"Item":{"auditId":{"S":"%s"},"payload":{"S":"{\\"requestId\\":\\"%s\\",\\"status\\":\\"answered\\",\\"evidenceIds\\":[\\"G1\\"]}"},"payloadSha256":{"S":"%s"}}}\n' "$k" "${k#rag:}" "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" ;;
      mismatch) printf '{"Item":{"auditId":{"S":"%s"},"payload":{"S":"{\\"requestId\\":\\"q-other\\",\\"status\\":\\"answered\\",\\"evidenceIds\\":[\\"G1\\"]}"},"payloadSha256":{"S":"%s"}}}\n' "$k" "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" ;;
    esac ;;
  *) printf 'stub aws: unexpected command\n' >&2; exit 252 ;;
esac
STUB
  fi

  if [ "$missing" != "terraform" ]; then
    cat >"$bin/terraform" <<'STUB'
#!/usr/bin/env bash
# Stub terraform for test-query-smoke.sh: init (no-op), workspace show, output -json only.
here="$(cd "$(dirname "$0")/.." && pwd)"
source "$here/fake.env"
{ printf 'terraform'; for a in "$@"; do printf ' [%s]' "$a"; done; printf '\n'; } >>"$here/calls.log"
case "$2 ${3:-}" in
  "init "*) exit 0 ;;
  "workspace show") printf 'default\n' ;;
  "output -json")
    if [ "${FAKE_TF:-}" = fail ]; then printf 'Error: stub backend access denied\n' >&2; exit 1; fi
    printf '{"environment":{"value":"dev"},"project":{"value":"scholarchain"},"name_prefix":{"value":"scholarchain-dev"},"aws_region":{"value":"us-east-1"},"account_id":{"value":"123456789012"},"dynamodb_table_names":{"value":{"audit":"scholarchain-dev-Audit"}}}\n' ;;
  *) printf 'stub terraform: unexpected command\n' >&2; exit 1 ;;
esac
STUB
  fi
  chmod +x "$bin"/*
}

setup() {
  local dir="${1:-}" git_real jq_real bash_real path id rc posts auth needs missing fake extra pats c
  [ -n "$dir" ] || die "usage: test-query-smoke.sh setup <absolute dir outside the repository>"
  [[ "$dir" == /* ]] || die "<dir> must be absolute"
  [ ! -e "$dir" ] || die "$dir already exists"
  [ -d "$(dirname "$dir")" ] || die "the parent of $dir does not exist"
  local parent
  parent="$(cd "$(dirname "$dir")" && pwd -P)"
  case "$parent/" in "$REPO_ROOT"/*) die "$dir is inside the repository" ;; esac
  dir="$parent/$(basename "$dir")"
  git_real="$(command -v git)"
  jq_real="$(command -v jq || true)"
  bash_real="$(command -v bash)"
  mkdir -p "$dir/out"
  printf 'bucket = "stub"\n' >"$dir/dev.backend.hcl"
  # A dummy pin file: query-smoke.sh checks it is readable and holds a BEGIN CERTIFICATE line,
  # and hands its path to curl. not-pem.crt is readable but has no such line (case 38).
  printf -- '-----BEGIN CERTIFICATE-----\nU2VsZlRlc3REdW1teUNlcnRpZmljYXRl\n-----END CERTIFICATE-----\n' >"$dir/pin-cacert.crt"
  printf 'dummy file without a certificate block\n' >"$dir/not-pem.crt"
  printf '%s\n' "$CASES" >"$dir/cases.tsv"
  printf '%s\n' "${jq_real:-NONE}" >"$dir/jq.txt"
  : >"$dir/commands.txt"
  while IFS=$'\t' read -r id rc posts auth needs missing fake extra pats; do
    c="$dir/c$id"
    mkdir -p "$c"
    : >"$c/calls.log"
    write_stubs "$c/bin" "$git_real" "$jq_real" "$missing" "$bash_real"
    {
      printf 'FAKE_QID=%s\n' "$QID"
      case "$extra" in
        apikey) printf "FAKE_EXPECT_HEADER='X-Api-Key: %s'\n" "$TOKEN" ;;
        *) printf "FAKE_EXPECT_HEADER='Authorization: Bearer %s'\n" "$TOKEN" ;;
      esac
      [ "$fake" = "-" ] || printf '%s\n' "$fake"
    } >"$c/fake.env"
    local pre="env -u CLAUDECODE" flag="SMOKE_HUMAN_RUN=1" tok="SMOKE_API_TOKEN=$TOKEN"
    path="$c/bin:/usr/bin:/bin"
    [ "$missing" = "-" ] || path="$c/bin"
    local envarg="dev" url="https://smoke.example.test" q="--question 'Who coauthored with Ada Lovelace?'" more=""
    case "$extra" in
      noflag) flag="" ;;
      flag0) flag="SMOKE_HUMAN_RUN=0" ;;
      claudecode) pre="env CLAUDECODE=1" ;;
      notoken) tok="" ;;
      shorttoken) tok="SMOKE_API_TOKEN=dummy-SMOKETEST" ;;
      spacetoken) tok="SMOKE_API_TOKEN='dummy-SMOKETESTTOKEN with-space'" ;;
      wrongtoken) tok="SMOKE_API_TOKEN=dummy-SMOKETESTTOKEN-wrong-wrong-wrong" ;;
      apikey) more="--auth-scheme api-key" ;;
      badenv) envarg="prod" ;;
      httpurl) url="http://smoke.example.test" ;;
      noquestion) q="" ;;
      cacert) more="--cacert $dir/pin-cacert.crt" ;;
      connectto) more="--connect-to $CONNECT" ;;
      pinboth) more="--cacert $dir/pin-cacert.crt --connect-to $CONNECT" ;;
      relcacert) more="--cacert pin-cacert.crt" ;;
      nocacert) more="--cacert $dir/missing.crt" ;;
      nopem) more="--cacert $dir/not-pem.crt" ;;
      connectmismatch) more="--connect-to other.example.test:443:alb-123.us-east-2.elb.example.test:443" ;;
      connectbad) more="--connect-to smoke.example.test:443" ;;
    esac
    printf '%s PATH=%s SCHOLARCHAIN_BACKEND_CONFIG=%s/dev.backend.hcl %s %s bash scripts/smoke/query-smoke.sh %s --base-url %s %s %s >%s/out/%s.txt 2>&1; echo $? >%s/out/%s.rc\n' \
      "$pre" "$path" "$dir" "$flag" "$tok" "$envarg" "$url" "$q" "$more" "$dir" "$id" "$dir" "$id" >>"$dir/commands.txt"
  done <<<"$CASES"
  printf '==> setup done: %s cases in %s (jq: %s)\n' "$(wc -l <"$dir/cases.tsv" | tr -d ' ')" "$dir" "${jq_real:-NOT ON PATH, jq cases will be SKIPPED}"
  printf '    next: from %s run the lines of %s/commands.txt, then: bash scripts/smoke/test-query-smoke.sh verify %s\n' "$REPO_ROOT" "$dir" "$dir"
}

verify() {
  local dir="${1:-}" id rc posts auth needs missing fake extra pats out got n fails=0 skips=0 passes=0 why p have_jq=1
  [ -n "$dir" ] && [ -f "$dir/cases.tsv" ] || die "usage: test-query-smoke.sh verify <dir from setup>"
  [ "$(cat "$dir/jq.txt")" != NONE ] || have_jq=0
  while IFS=$'\t' read -r id rc posts auth needs missing fake extra pats; do
    out="$dir/out/$id.txt"
    if [ "$needs" = 1 ] && [ "$have_jq" = 0 ]; then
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
      local rest="$pats"
      while [ -n "$rest" ]; do
        p="${rest%%;;*}"
        [ "$rest" = "${rest#*;;}" ] && rest="" || rest="${rest#*;;}"
        grep -qF -- "$p" "$out" || why="$why; missing output: $p"
      done
      n="$(grep -c '^post$' "$dir/c$id/calls.log" || true)"
      [ "$n" = "$posts" ] || why="$why; POST /v1/query count $n, expected $posts"
      if [ "$auth" = none ]; then
        ! grep -q '^auth=' "$dir/c$id/calls.log" || why="$why; auth header sent, expected none"
      else
        grep -qx "auth=$auth" "$dir/c$id/calls.log" || why="$why; auth header not '$auth'"
      fi
      if grep -q 'body-not-sync\|not a POST' "$dir/c$id/calls.log"; then why="$why; query request malformed"; fi
      # Secret non-echo: no form of the dummy token in the output or on any stub command line.
      if grep -q 'SMOKETESTTOKEN\|dummy-SMOKETEST' "$out"; then why="$why; TOKEN ECHOED in output"; fi
      if grep -q 'SMOKETESTTOKEN\|dummy-SMOKETEST' "$dir/c$id/calls.log"; then why="$why; TOKEN on a command line"; fi
      if [ "$rc" = 0 ]; then
        grep -q '^getitem table=scholarchain-dev-Audit consistent=1$' "$dir/c$id/calls.log" || why="$why; no consistent GetItem on the audit table"
      fi
      if [ "$rc" = 3 ] && [ -s "$dir/c$id/calls.log" ]; then why="$why; a refused run called a command"; fi
      # --cacert / --connect-to: on every curl call when given, on none otherwise.
      ncurl="$(grep -c '^curl ' "$dir/c$id/calls.log" || true)"
      nca="$(grep '^curl ' "$dir/c$id/calls.log" | grep -c ' \[--cacert\] \[[^]]*pin-cacert\.crt\]' || true)"
      nct="$(grep '^curl ' "$dir/c$id/calls.log" | grep -cF " [--connect-to] [$CONNECT]" || true)"
      case "$extra" in
        cacert | pinboth)
          { [ "$ncurl" = 3 ] && [ "$nca" = 3 ]; } || why="$why; --cacert on $nca of $ncurl curl calls (expected 3 of 3)" ;;
        *) ! grep -q '^curl .*\[--cacert\]' "$dir/c$id/calls.log" || why="$why; --cacert sent without the flag" ;;
      esac
      case "$extra" in
        connectto | pinboth)
          { [ "$ncurl" = 3 ] && [ "$nct" = 3 ]; } || why="$why; --connect-to on $nct of $ncurl curl calls (expected 3 of 3)" ;;
        *) ! grep -q '^curl .*\[--connect-to\]' "$dir/c$id/calls.log" || why="$why; --connect-to sent without the flag" ;;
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
  *) die "usage: test-query-smoke.sh setup <dir> | verify <dir>" ;;
esac
