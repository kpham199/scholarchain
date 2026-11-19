#!/usr/bin/env bash
# ORCID sample: ONE public record of ORCID's fictitious demonstration account (0000-0002-1825-0097).
# Only this account is sampled: a real person's record is personal data and is never committed.
# Anonymous request to the public API host, no token, no client credentials.
# Run from the repository root: bash datasets/scripts/sample-orcid.sh [--fetch]
set -euo pipefail
source datasets/scripts/common.sh
ds_parse_args "$@"
URL='https://pub.orcid.org/v3.0/0000-0002-1825-0097/record'
CAP=100000
# NOT under samples/: redistribution terms of the API output are UNKNOWN, so this file must not be committed.
OUT="$DS_ROOT/local-untracked/orcid/orcid-demo-record.json"
ds_plan orcid "$URL" "$CAP" "$OUT" "single fictitious demo record, anonymous, Accept: application/json"
[ "$DS_FETCH" -eq 1 ] || exit 0
mkdir -p "$(dirname "$OUT")"
ds_skip_if_present "$OUT" && exit 0
ds_curl_capped "$URL" "$OUT" "$CAP" -H "Accept: application/json"
ds_write_meta "$OUT" "$URL" "$CAP" 1 "ORCID public API v3.0 /record for the ORCID demonstration account"
