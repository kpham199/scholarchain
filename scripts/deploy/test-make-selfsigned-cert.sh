#!/usr/bin/env bash
# scripts/deploy/test-make-selfsigned-cert.sh: offline self-test of
# scripts/deploy/make-selfsigned-cert.sh.
#
# WHO RUNS IT: infra-engineer, code-reviewer evidence, the human. It makes no network or AWS
#   call: every run puts a stub aws first on PATH that only logs (and the test checks it was
#   never called). It uses the real openssl when one is on PATH; without openssl, the cases that
#   need it are reported as SKIP (the run is then INCOMPLETE, exit 3). Every key it makes is a
#   throw-away key in a temporary directory outside this repository, removed on exit, and is
#   never printed. Nothing is written inside this repository.
#
# Usage: bash scripts/deploy/test-make-selfsigned-cert.sh
# Exit status: 0 every check passed; 1 a check failed; 3 no failure but some cases skipped.
set -uo pipefail
export LC_ALL=C

HERE="$(cd "$(dirname -- "${BASH_SOURCE[0]}")" && pwd -P)"
SCRIPT="$HERE/make-selfsigned-cert.sh"
[ -f "$SCRIPT" ] || { echo "missing $SCRIPT" >&2; exit 1; }
SELF_ROOT="$(cd "$HERE/../.." && pwd -P)"
BASH_REAL="$(command -v bash)"
GIT_REAL="$(command -v git)"
OPENSSL_REAL="$(command -v openssl || true)"

T="$(mktemp -d "${TMPDIR:-/tmp}/test-make-selfsigned-cert.XXXXXX")" || { echo "mktemp failed" >&2; exit 1; }
T="$(cd "$T" && pwd -P)"
case "${T,,}/" in "${SELF_ROOT,,}"/*) echo "temp dir $T is inside the repository; aborting" >&2; exit 1 ;; esac
if git -C "$T" rev-parse --show-toplevel >/dev/null 2>&1; then
  echo "temp dir $T is inside a git work tree; set TMPDIR to a directory outside every repository" >&2
  exit 1
fi
cleanup() {
  case "$T" in
    */test-make-selfsigned-cert.*) rm -rf -- "$T" ;;
  esac
}
trap cleanup EXIT

PASS=0
FAILN=0
SKIPN=0
ok() { PASS=$((PASS + 1)); printf 'PASS %s\n' "$1"; }
ko() { FAILN=$((FAILN + 1)); printf 'FAIL %s\n' "$1"; }
skip() { SKIPN=$((SKIPN + 1)); printf 'SKIP %s\n' "$1"; }
check() { if eval "$2"; then ok "$1"; else ko "$1"; fi; }

SELF_STATUS_BEFORE="$(git -C "$SELF_ROOT" status --porcelain=v1 --untracked-files=all --ignored 2>/dev/null | sort)"

# Stub aws: logs its argv and fails. The script under test must never call it.
STUB="$T/stub-bin"
mkdir -p "$STUB"
cat >"$STUB/aws" <<EOF
#!/usr/bin/env bash
printf 'aws %s\n' "\$*" >>"$T/aws-calls.log"
exit 99
EOF
chmod +x "$STUB/aws"
: >"$T/aws-calls.log"

# run <out prefix> <args...>: the script as the human would run it (flag set, CLAUDECODE unset),
# stub aws first on PATH. Writes <prefix>.out, <prefix>.err and sets RC.
run() {
  local p="$1"
  shift
  env -u CLAUDECODE SELFSIGNED_CERT_HUMAN_RUN=1 PATH="$STUB:$PATH" "$BASH_REAL" "$SCRIPT" "$@" >"$p.out" 2>"$p.err"
  RC=$?
}
REGION="$(sed -n 's/^[[:space:]]*aws_region[[:space:]]*=[[:space:]]*"\([a-z0-9-]*\)".*$/\1/p' "$SELF_ROOT/infra/terraform/environments/dev.tfvars" | head -n 1)"

# --- refusals (no openssl needed) ------------------------------------------------------------
env -u CLAUDECODE -u SELFSIGNED_CERT_HUMAN_RUN PATH="$STUB:$PATH" "$BASH_REAL" "$SCRIPT" dev --out-dir "$T/r1" >"$T/r1.out" 2>"$T/r1.err"
RC=$?
check "refuses without SELFSIGNED_CERT_HUMAN_RUN=1 (exit 3, nothing created)" '[ "$RC" -eq 3 ] && [ ! -e "$T/r1" ] && grep -q "human-run only" "$T/r1.err"'
env CLAUDECODE=1 SELFSIGNED_CERT_HUMAN_RUN=1 PATH="$STUB:$PATH" "$BASH_REAL" "$SCRIPT" dev --out-dir "$T/r2" >"$T/r2.out" 2>"$T/r2.err"
RC=$?
check "refuses CLAUDECODE=1 (exit 3, nothing created)" '[ "$RC" -eq 3 ] && [ ! -e "$T/r2" ] && grep -q "inside a Claude Code session" "$T/r2.err"'
IN_REPO="$SELF_ROOT/target/selftest-cert-$$"
run "$T/r3" dev --out-dir "$IN_REPO"
check "refuses an --out-dir inside this repository (exit 3, nothing created)" '[ "$RC" -eq 3 ] && [ ! -e "$IN_REPO" ] && grep -q "inside this repository" "$T/r3.err"'
run "$T/r3b" dev --out-dir "$SELF_ROOT"
check "refuses the repository root itself as --out-dir (exit 3)" '[ "$RC" -eq 3 ] && grep -q "inside this repository" "$T/r3b.err"'
mkdir -p "$T/otherrepo"
"$GIT_REAL" -C "$T/otherrepo" init -q
run "$T/r4" dev --out-dir "$T/otherrepo/certs"
check "refuses an --out-dir inside another git work tree (exit 3, nothing created)" '[ "$RC" -eq 3 ] && [ ! -e "$T/otherrepo/certs" ] && grep -q "inside the git work tree" "$T/r4.err"'
run "$T/r5" prod --out-dir "$T/r5d"
check "refuses an unapproved environment (exit 2)" '[ "$RC" -eq 2 ] && [ ! -e "$T/r5d" ] && grep -q "not approved" "$T/r5.err"'
run "$T/r6" dev --out-dir "$T/r6d" --name "Bad_Name"
check "refuses a malformed --name (exit 2)" '[ "$RC" -eq 2 ] && [ ! -e "$T/r6d" ]'
run "$T/r7" dev --out-dir "$T/r7d" --days 9999
check "refuses --days out of range (exit 2)" '[ "$RC" -eq 2 ] && [ ! -e "$T/r7d" ]'
run "$T/r8" dev --out-dir "$T/nope/deeper"
check "refuses a missing parent of --out-dir (exit 2)" '[ "$RC" -eq 2 ] && [ ! -e "$T/nope" ]'
run "$T/r9" dev
check "refuses a missing --out-dir (exit 2)" '[ "$RC" -eq 2 ] && grep -q "out-dir is required" "$T/r9.err"'
mkdir -p "$T/nossl-bin"
printf '#!%s\nexec "%s" "$@"\n' "$BASH_REAL" "$GIT_REAL" >"$T/nossl-bin/git"
chmod +x "$T/nossl-bin/git"
env -u CLAUDECODE SELFSIGNED_CERT_HUMAN_RUN=1 PATH="$T/nossl-bin" "$BASH_REAL" "$SCRIPT" dev --out-dir "$T/r10" >"$T/r10.out" 2>"$T/r10.err"
RC=$?
check "refuses when openssl is not on PATH (exit 4)" '[ "$RC" -eq 4 ] && [ ! -e "$T/r10" ] && grep -q "not found on PATH: openssl" "$T/r10.err"'

# --- generation (real openssl) ---------------------------------------------------------------
if [ -z "$OPENSSL_REAL" ]; then
  for c in "generates key and certificate" "SAN present" "key file mode" "no key bytes printed" \
    "certificate verifies as its own pin" "rerun is idempotent" "half pair refused"; do
    skip "$c (openssl not on PATH)"
  done
else
  NAME="smoke-pin.scholarchain-dev.internal"
  D="$T/certs"
  KEY="$D/$NAME.key.pem"
  CRT="$D/$NAME.crt.pem"
  run "$T/g1" dev --out-dir "$D" --name "$NAME" --days 30
  check "generates key and certificate outside the repository (exit 0)" '[ "$RC" -eq 0 ] && [ -s "$KEY" ] && [ -s "$CRT" ] && grep -q "==> RESULT self-signed certificate ready" "$T/g1.out"'
  check "SAN present: subjectAltName is exactly DNS:$NAME" '[ "$(openssl x509 -in "$CRT" -noout -ext subjectAltName 2>/dev/null | tail -n +2 | tr -d " \r")" = "DNS:$NAME" ]'
  check "certificate is not a CA and is for server auth" 'openssl x509 -in "$CRT" -noout -text 2>/dev/null | grep -q "CA:FALSE" && openssl x509 -in "$CRT" -noout -text 2>/dev/null | grep -q "TLS Web Server Authentication"'
  : >"$T/probe"
  m1="$(chmod 600 "$T/probe" 2>/dev/null; stat -c %a "$T/probe" 2>/dev/null)"
  m2="$(chmod 644 "$T/probe" 2>/dev/null; stat -c %a "$T/probe" 2>/dev/null)"
  if [ "$m1" = "600" ] && [ "$m2" = "644" ]; then
    check "key file mode is 600" '[ "$(stat -c %a "$KEY")" = "600" ] && grep -q "==> CHECK key-file-mode PASS 600" "$T/g1.out"'
  else
    # Without POSIX modes (Git Bash on NTFS, noacl) chmod is not enforced and stat only
    # emulates a mode, so the strict check is skipped; the script must then WARN, never claim
    # PASS 600.
    skip "key file mode 600 (this file system does not keep POSIX modes; chmod 600 not enforced)"
    check "without POSIX modes the script WARNs and does not claim PASS 600" 'grep -q "==> WARN key-file-mode not enforced" "$T/g1.out" && ! grep -q "key-file-mode PASS" "$T/g1.out"'
  fi
  # No key bytes anywhere in what the script printed: neither the PEM armour nor any body line.
  cat "$T/g1.out" "$T/g1.err" >"$T/g1.all"
  leaked=0
  grep -qF "PRIVATE KEY" "$T/g1.all" && leaked=1
  while IFS= read -r line; do
    line="${line%$'\r'}"
    case "$line" in -----*) continue ;; esac
    [ "${#line}" -ge 16 ] || continue
    if grep -qF -- "$line" "$T/g1.all"; then leaked=1; break; fi
  done <"$KEY"
  check "no key bytes on stdout or stderr" '[ "$leaked" -eq 0 ]'
  check "certificate verifies as its own pin for $NAME (what curl --cacert relies on)" 'openssl verify -CAfile "$CRT" -verify_hostname "$NAME" "$CRT" >/dev/null 2>&1'
  check "key and certificate belong together" '[ "$(openssl pkey -in "$KEY" -pubout 2>/dev/null | openssl sha256)" = "$(openssl x509 -in "$CRT" -noout -pubkey 2>/dev/null | openssl sha256)" ]'
  check "prints the ACM command for the tfvars Region ($REGION) with both fileb:// paths" 'grep -q "^  aws acm import-certificate --region $REGION --certificate fileb://.*crt.pem --private-key fileb://.*key.pem " "$T/g1.out"'
  check "prints the ingress_certificate_arn tfvars line" 'grep -qF "  ingress_certificate_arn = \"<the ARN printed by NEXT 1>\"" "$T/g1.out"'
  check "NEXT 2 sends the ARN to the Experiment D overlay, not into the local tfvars now" 'grep -qF "Do NOT add it to" "$T/g1.out" && grep -qF "dev.experiment-d.tfvars.example" "$T/g1.out" && ! grep -q "^==> NEXT 2 put this line into" "$T/g1.out"'
  check "prints the pinned curl line with --cacert and --connect-to" 'grep -q "curl --cacert .*crt.pem --connect-to $NAME:443:<alb dns name>:443 https://$NAME/healthz" "$T/g1.out"'
  KEY_SUM="$(sha256sum "$KEY" | cut -d" " -f1)"
  run "$T/g2" dev --out-dir "$D" --name "$NAME"
  check "rerun is idempotent: exit 0, not regenerated, key unchanged" '[ "$RC" -eq 0 ] && grep -q "not regenerated" "$T/g2.out" && [ "$(sha256sum "$KEY" | cut -d" " -f1)" = "$KEY_SUM" ]'
  run "$T/g3" dev --out-dir "$D" --name "other.scholarchain-dev.internal"
  check "a new --name in the same directory makes a separate pair" '[ "$RC" -eq 0 ] && [ -s "$D/other.scholarchain-dev.internal.crt.pem" ] && [ "$(sha256sum "$KEY" | cut -d" " -f1)" = "$KEY_SUM" ]'
  mkdir -p "$T/half"
  cp "$CRT" "$T/half/$NAME.crt.pem"
  run "$T/g4" dev --out-dir "$T/half" --name "$NAME"
  check "half a pair is refused (exit 1) and nothing is written" '[ "$RC" -eq 1 ] && [ ! -e "$T/half/$NAME.key.pem" ] && grep -q "only one of" "$T/g4.err"'
  run "$T/g5" dev --out-dir "$T/defname"
  check "default --name is scholarchain-dev.internal" '[ "$RC" -eq 0 ] && [ -s "$T/defname/scholarchain-dev.internal.crt.pem" ]'
fi

check "the stub aws was never called" '[ ! -s "$T/aws-calls.log" ]'

SELF_STATUS_AFTER="$(git -C "$SELF_ROOT" status --porcelain=v1 --untracked-files=all --ignored 2>/dev/null | sort)"
NEW_ENTRIES="$(diff <(printf '%s\n' "$SELF_STATUS_BEFORE") <(printf '%s\n' "$SELF_STATUS_AFTER") | grep '^[<>]' || true)"
check "nothing this test creates appears in this repository" '! printf "%s\n" "$NEW_ENTRIES" | grep -qF -e "selftest-cert-" -e ".key.pem" -e ".crt.pem" -e "test-make-selfsigned-cert."'
if [ -n "$NEW_ENTRIES" ]; then
  echo "INFO: status of this repository changed during the test (concurrent activity, not created by this test):"
  printf '%s\n' "$NEW_ENTRIES" | head -n 20
fi

printf 'RESULT: %d passed, %d failed, %d skipped\n' "$PASS" "$FAILN" "$SKIPN"
[ "$FAILN" -eq 0 ] || exit 1
[ "$SKIPN" -eq 0 ] || exit 3
