#!/usr/bin/env bash
# scripts/deploy/make-selfsigned-cert.sh: generate a self-signed TLS certificate for the dev
# load balancer, OUTSIDE the repository, and print the commands that bring it into ACM and into
# the human-local tfvars. It makes NO AWS call and runs no Terraform.
#
# RECORDED EXCEPTION (Phase 17, A9, decided by the human): the ACM certificate and the DNS name
# of the dev ALB stay outside Terraform. When no domain exists, the human generates a
# self-signed certificate with this script, brings it into ACM with the printed
# `aws acm import-certificate` command, and clients pin it:
#   curl --cacert <cert file> --connect-to <name>:443:<alb dns name>:443 https://<name>/healthz
# The certificate ARN reaches Terraform only through the human-local tfvars
# (ingress_certificate_arn); the certificate resource itself is not Terraform-managed.
#
# WHO RUNS IT: the HUMAN ONLY, in their own terminal. It refuses unless
#   SELFSIGNED_CERT_HUMAN_RUN=1 is set, and it refuses inside a Claude Code session
#   (CLAUDECODE=1). The CLAUDECODE refusal is a speed bump, not a control: anyone can unset the
#   variable. The controls are this header, the out-of-repository key location and the human's
#   own credentials for the ACM step. scripts/deploy/test-make-selfsigned-cert.sh runs it
#   offline with a throw-away directory and a stub aws.
# SECURITY CHANGE: bringing the certificate into ACM and turning ingress on (ingress_enabled,
#   ingress_allowed_cidr) are security / network-exposure changes; each needs human approval.
#
# Usage:
#   SELFSIGNED_CERT_HUMAN_RUN=1 scripts/deploy/make-selfsigned-cert.sh <env> --out-dir <dir> \
#     [--name <dns name>] [--days <1..825>]
#
#   <env>       an approved environment (SC_APPROVED_ENVS in scripts/deploy/lib/common.sh: dev).
#               The Region of the printed ACM command is aws_region of
#               infra/terraform/environments/<env>.tfvars (the ALB's Region).
#   --out-dir   a directory OUTSIDE every git work tree (this repository included). Created
#               with mode 700 if missing; its parent must exist.
#   --name      the DNS name clients use (CN and the only subjectAltName DNS entry).
#               Default: scholarchain-<env>.internal (.internal is reserved for private use).
#   --days      validity, default 365.
#
# Files written (never overwritten):
#   <out-dir>/<name>.key.pem   RSA 2048 private key, unencrypted PEM (ACM requires that),
#                              mode 600. Never printed, never copied into the repository.
#   <out-dir>/<name>.crt.pem   the certificate (public). This is the file clients pin.
# If both files already exist, nothing is regenerated: the script checks that they belong
# together and carry the name, and prints the same instructions again (idempotent). If only
# one exists, it refuses.
#
# Printed: the paths, the certificate's SHA-256 fingerprint, subject, SAN and expiry, the ACM
# command, the tfvars line, and the pinned curl and smoke-test lines. Never the key.
#
# Rotation: rerun with a new --out-dir, then re-run the printed ACM command with
# --certificate-arn <current arn> added, which replaces the certificate under the same ARN (no
# tfvars or Terraform change).
#
# Exit status: 0 done; 1 failure (openssl error, inconsistent existing files); 2 usage;
#   3 refused (human-run flag, CLAUDECODE, out-dir inside a git work tree); 4 missing command.
#
# Requires: bash >= 4, git, openssl (1.1.1 or later).
set -euo pipefail
umask 077

E_FAIL=1 E_USAGE=2 E_REFUSED=3 E_TOOL=4

refuse() {
  printf '==> FAIL refused: %s\n' "$*" >&2
  exit "$E_REFUSED"
}
fail() {
  printf '==> FAIL %s\n' "$*" >&2
  exit "$E_FAIL"
}
usage() {
  printf '==> FAIL %s\n' "$*" >&2
  printf '    usage: SELFSIGNED_CERT_HUMAN_RUN=1 scripts/deploy/make-selfsigned-cert.sh <env> --out-dir <dir outside the repository> [--name <dns name>] [--days <1..825>]\n' >&2
  exit "$E_USAGE"
}

# Refusals first, before anything is read or run.
if [ "${SELFSIGNED_CERT_HUMAN_RUN:-}" != "1" ]; then
  refuse "make-selfsigned-cert.sh is human-run only; set SELFSIGNED_CERT_HUMAN_RUN=1 in your own terminal"
fi
if [ "${CLAUDECODE:-}" = "1" ]; then
  refuse "make-selfsigned-cert.sh is human-run only and refuses to run inside a Claude Code session (CLAUDECODE=1)"
fi

for c in git openssl; do
  if ! command -v "$c" >/dev/null 2>&1; then
    printf '==> FAIL required command not found on PATH: %s\n' "$c" >&2
    exit "$E_TOOL"
  fi
done

HERE="$(cd "$(dirname -- "${BASH_SOURCE[0]}")" && pwd -P)"
REPO_ROOT="$(git -C "$HERE" rev-parse --show-toplevel)" || fail "cannot find the repository of this script"
REPO_ROOT="$(cd "$REPO_ROOT" && pwd -P)"

# The approved environments are read (not sourced) from common.sh, so there is one list.
APPROVED="$(sed -n 's/^SC_APPROVED_ENVS="\([^"]*\)"$/\1/p' "$REPO_ROOT/scripts/deploy/lib/common.sh" | head -n 1)"
[ -n "$APPROVED" ] || fail "cannot read SC_APPROVED_ENVS from scripts/deploy/lib/common.sh"

ENVIRONMENT="${1:-}"
[ -n "$ENVIRONMENT" ] || usage "the environment argument is required (approved: $APPROVED)"
case " $APPROVED " in
  *" $ENVIRONMENT "*) ;;
  *) usage "environment '$ENVIRONMENT' is not approved (approved: $APPROVED)" ;;
esac
shift

OUT_DIR=""
NAME="scholarchain-$ENVIRONMENT.internal"
DAYS=365
while [ $# -gt 0 ]; do
  case "$1" in
    --out-dir | --name | --days)
      { [ $# -ge 2 ] && [ -n "$2" ] && [[ "$2" != --* ]]; } || usage "$1 needs a value"
      case "$1" in
        --out-dir) OUT_DIR="$2" ;;
        --name) NAME="$2" ;;
        --days) DAYS="$2" ;;
      esac
      shift 2
      ;;
    *) usage "unknown argument: $1" ;;
  esac
done
[ -n "$OUT_DIR" ] || usage "--out-dir is required (a directory outside the repository)"
case "$OUT_DIR" in *$'\t'* | *$'\n'*) usage "--out-dir must not contain a tab or a newline" ;; esac
NAME_RE='^([a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?\.)+[a-z][a-z0-9-]{0,61}[a-z0-9]$'
{ [[ "$NAME" =~ $NAME_RE ]] && [ "${#NAME}" -le 253 ]; } ||
  usage "--name must be a lower-case DNS name with at least two labels (got '$NAME')"
{ [[ "$DAYS" =~ ^[1-9][0-9]{0,2}$ ]] && [ "$DAYS" -le 825 ]; } || usage "--days must be an integer 1..825 (got '$DAYS')"

TFVARS="$REPO_ROOT/infra/terraform/environments/$ENVIRONMENT.tfvars"
REGION="$(sed -n 's/^[[:space:]]*aws_region[[:space:]]*=[[:space:]]*"\([a-z0-9-]*\)".*$/\1/p' "$TFVARS" 2>/dev/null | head -n 1)"
[ -n "$REGION" ] || fail "cannot read aws_region from infra/terraform/environments/$ENVIRONMENT.tfvars"

# Resolve --out-dir (it may not exist yet) and refuse any location inside a git work tree.
if [ -e "$OUT_DIR" ]; then
  [ -d "$OUT_DIR" ] || usage "--out-dir $OUT_DIR exists and is not a directory"
  OUT_ABS="$(cd "$OUT_DIR" && pwd -P)" || usage "--out-dir: cannot resolve $OUT_DIR"
  PROBE="$OUT_ABS"
else
  parent="$(dirname -- "$OUT_DIR")"
  [ -d "$parent" ] || usage "the parent of --out-dir ($parent) does not exist"
  PROBE="$(cd "$parent" && pwd -P)" || usage "--out-dir: cannot resolve $parent"
  OUT_ABS="$PROBE/$(basename -- "$OUT_DIR")"
fi
lc_out="${OUT_ABS,,}/"
lc_root="${REPO_ROOT,,}/"
case "$lc_out" in
  "$lc_root"*) refuse "--out-dir $OUT_ABS is inside this repository ($REPO_ROOT); the key must never enter the repository" ;;
esac
if inner="$(git -C "$PROBE" rev-parse --show-toplevel 2>/dev/null)" && [ -n "$inner" ]; then
  refuse "--out-dir $OUT_ABS is inside the git work tree $inner; choose a directory outside every repository"
fi

KEY="$OUT_ABS/$NAME.key.pem"
CRT="$OUT_ABS/$NAME.crt.pem"
np() { if command -v cygpath >/dev/null 2>&1; then cygpath -m "$1"; else printf '%s' "$1"; fi; }

WORK="$(mktemp -d)"
cleanup() { rm -rf -- "$WORK"; }
trap cleanup EXIT

if [ -e "$KEY" ] && [ -e "$CRT" ]; then
  printf '==> STEP existing key and certificate found in %s; not regenerated\n' "$OUT_ABS"
  # Compare public-key digests only; nothing derived from the private key but its public half
  # is computed, and nothing of either file but public data is printed.
  kp="$(openssl pkey -in "$(np "$KEY")" -pubout 2>"$WORK/err" | openssl sha256 2>>"$WORK/err")" ||
    fail "cannot read the existing key file (openssl: $(head -c 300 "$WORK/err"))"
  cpub="$(openssl x509 -in "$(np "$CRT")" -noout -pubkey 2>"$WORK/err" | openssl sha256 2>>"$WORK/err")" ||
    fail "cannot read the existing certificate (openssl: $(head -c 300 "$WORK/err"))"
  [ "${kp##* }" = "${cpub##* }" ] || fail "the existing key and certificate in $OUT_ABS do not belong together; use a new --out-dir"
elif [ -e "$KEY" ] || [ -e "$CRT" ]; then
  fail "only one of $NAME.key.pem and $NAME.crt.pem exists in $OUT_ABS; refusing to overwrite or guess (use a new --out-dir)"
else
  printf '==> STEP generating a self-signed certificate for %s (RSA 2048, %s days) in %s\n' "$NAME" "$DAYS" "$OUT_ABS"
  if [ ! -d "$OUT_ABS" ]; then
    mkdir -m 700 -- "$OUT_ABS" || fail "cannot create $OUT_ABS"
  fi
  cat >"$WORK/req.cnf" <<EOF
[req]
distinguished_name = dn
prompt = no
x509_extensions = v3_sc
[dn]
CN = $NAME
[v3_sc]
basicConstraints = critical,CA:FALSE
subjectAltName = DNS:$NAME
extendedKeyUsage = serverAuth
subjectKeyIdentifier = hash
EOF
  # The key goes only to its file (-keyout). openssl's progress output goes to a log in the
  # temporary directory and is shown only on failure; it never contains key material.
  if ! openssl req -x509 -newkey rsa:2048 -nodes -sha256 -days "$DAYS" \
    -config "$(np "$WORK/req.cnf")" -keyout "$(np "$KEY")" -out "$(np "$CRT")" >"$WORK/openssl.log" 2>&1; then
    printf '%s\n' "$(grep -v '^[.+*-]*$' "$WORK/openssl.log" | head -n 5)" >&2
    rm -f -- "$KEY" "$CRT"
    fail "openssl could not create the certificate (output above)"
  fi
  chmod 600 -- "$KEY"
  chmod 644 -- "$CRT"
fi

# The certificate must carry the name (an existing pair made for another name is refused).
openssl x509 -in "$(np "$CRT")" -noout -ext subjectAltName >"$WORK/san" 2>/dev/null || fail "cannot read the subjectAltName of $CRT"
tr -d ' \r' <"$WORK/san" | tr ',' '\n' | grep -qxF "DNS:$NAME" ||
  fail "$CRT has no subjectAltName DNS:$NAME; use a new --out-dir for another name"

mode="$(stat -c '%a' -- "$KEY" 2>/dev/null || echo unknown)"
# Does this file system keep POSIX modes? Git Bash on NTFS (noacl) only emulates them: chmod is
# not enforced and stat reports a mode derived from the process umask. Probe with a mode the
# umask would not give (644); if it does not read back, the mode of the key is not trusted.
probe="$OUT_ABS/.mode-probe.$$"
: >"$probe" && chmod 644 -- "$probe" 2>/dev/null
[ "$(stat -c '%a' -- "$probe" 2>/dev/null)" = "644" ] || mode="not enforced (reported ${mode})"
rm -f -- "$probe"
FPR="$(openssl x509 -in "$(np "$CRT")" -noout -fingerprint -sha256 | sed 's/^[^=]*=//')"
END="$(openssl x509 -in "$(np "$CRT")" -noout -enddate | sed 's/^notAfter=//')"
SUBJ="$(openssl x509 -in "$(np "$CRT")" -noout -subject | sed 's/^subject=[[:space:]]*//')"

printf '==> CHECK certificate PASS subject=%s san=DNS:%s notAfter=%s\n' "$SUBJ" "$NAME" "$END"
printf '    certificate (public; clients pin this file): %s\n' "$(np "$CRT")"
printf '    sha256 fingerprint: %s\n' "$FPR"
printf '    private key file (never commit, share or paste it): %s\n' "$(np "$KEY")"
if [ "$mode" = "600" ]; then
  printf '==> CHECK key-file-mode PASS 600\n'
else
  printf '==> WARN key-file-mode %s, not 600: this file system may not keep POSIX modes (Windows NTFS under Git Bash). Restrict the file to your own user with the OS (for example: icacls "<key file>" /inheritance:r /grant:r "%%USERNAME%%:R")\n' "$mode"
fi

cat <<EOF

==> NEXT 1 (human, own terminal, own AWS credentials; SECURITY CHANGE, needs human approval).
    Bring the certificate into ACM in the ALB's Region ($REGION, aws_region of environments/$ENVIRONMENT.tfvars).
    The command prints the certificate ARN. To rotate later, add --certificate-arn <current arn>.

  aws acm import-certificate --region $REGION --certificate fileb://$(np "$CRT") --private-key fileb://$(np "$KEY") --tags Key=Project,Value=scholarchain Key=Environment,Value=$ENVIRONMENT Key=ManagedBy,Value=human-exception-a9 --query CertificateArn --output text

==> NEXT 2 keep the ARN printed by NEXT 1 aside (it is not a secret). Do NOT add it to
    SCHOLARCHAIN_LOCAL_TFVARS now: the Experiment D overlay
    (infra/terraform/environments/dev.experiment-d.tfvars.example) adds ingress_certificate_arn
    itself, and a second copy of the key would be rejected and break the overlay's revert check.
    When you merge that overlay for the window, put the ARN into its placeholder:

  ingress_certificate_arn = "<the ARN printed by NEXT 1>"

==> NEXT 3 after the human-reviewed plan is applied, clients pin the certificate and reach the ALB by its
    DNS name (terraform output, or the console's DNS name of the load balancer):

  probe: curl --cacert $(np "$CRT") --connect-to $NAME:443:<alb dns name>:443 https://$NAME/healthz
  smoke: scripts/smoke/smoke-test.sh $ENVIRONMENT --base-url https://$NAME --cacert $(np "$CRT") --connect-to $NAME:443:<alb dns name>:443
EOF
printf '==> RESULT self-signed certificate ready for %s (nothing was sent to AWS)\n' "$NAME"
