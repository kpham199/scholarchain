#!/usr/bin/env bash
# Offline self-test of the ECR scan gate in scripts/deploy/deploy.sh. No AWS, docker or network.
# Usage: bash scripts/deploy/test-deploy-scan-gate.sh   (exit 0 all pass, 1 failure)
set -uo pipefail
HERE="$(cd "$(dirname -- "${BASH_SOURCE[0]}")" && pwd -P)"
SRC="$HERE/deploy.sh"
fail=0
ok() { echo "PASS $1"; }
bad() { echo "FAIL $1"; fail=1; }

# Load only the scan_count_norm function (deploy.sh is a CLI and cannot be sourced).
fn="$(sed -n '/^scan_count_norm() {/,/^}/p' "$SRC")"
if [ -z "$fn" ]; then bad "scan_count_norm_present"; else eval "$fn"; fi

gate() { # prints PASS/FAIL for a raw CLI text value, as the script's gate does
  local crit; crit="$(scan_count_norm "$1")"
  [ "$crit" -eq 0 ] 2>/dev/null && echo PASS || echo FAIL
}
# {HIGH:40,MEDIUM:61,LOW:6}: no CRITICAL key -> CLI text output "None" (or CRLF variant)
[ "$(gate "None")" = PASS ] && ok "no_critical_key_passes" || bad "no_critical_key_passes"
[ "$(gate $'None\r')" = PASS ] && ok "no_critical_key_crlf_passes" || bad "no_critical_key_crlf_passes"
[ "$(gate "")" = PASS ] && ok "empty_passes" || bad "empty_passes"
[ "$(gate "0")" = PASS ] && ok "critical_zero_passes" || bad "critical_zero_passes"
[ "$(gate "1")" = FAIL ] && ok "critical_one_fails" || bad "critical_one_fails"
[ "$(gate $'1\r')" = FAIL ] && ok "critical_one_crlf_fails" || bad "critical_one_crlf_fails"
# The query must default an absent key to 0.
grep -q 'findingSeverityCounts.CRITICAL || `0`' "$SRC" && ok "query_defaults_zero" || bad "query_defaults_zero"
exit $fail
