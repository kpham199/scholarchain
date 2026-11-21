#!/usr/bin/env bash
# Validates datasets/dataset-manifest.yaml using only bash, grep, awk, sha256sum, wc.
# Offline: never touches the network. Run from the repository root:
#   bash datasets/scripts/validate-manifest.sh
set -uo pipefail
M=datasets/dataset-manifest.yaml
ERR=0
fail() { echo "FAIL: $*"; ERR=$((ERR+1)); }
ok() { echo "ok:   $*"; }

[ -f "$M" ] || { echo "FAIL: $M missing (run from repo root)"; exit 1; }

# 1. top-level required keys
for k in schema_version manifest_date provenance_note human_approval byte_budget_per_sample byte_budget_total bucket_placeholder datasets; do
  grep -q "^$k:" "$M" || fail "top-level key missing: $k"
done
SCHEMA_VERSION="$(grep '^schema_version:' "$M" | awk '{print $2}')"
[ "$SCHEMA_VERSION" = "1" ] && ok "schema_version 1" || fail "schema_version is '$SCHEMA_VERSION', expected 1"
PER_MAX="$(grep '^byte_budget_per_sample:' "$M" | awk '{print $2}')"
TOT_MAX="$(grep '^byte_budget_total:' "$M" | awk '{print $2}')"

# 2. no empty values: "key:" with nothing after must be followed by a deeper-indented line
awk '
  function indent(s) { match(s, /^ */); return RLENGTH }
  { lines[NR] = $0 }
  END {
    for (i = 1; i <= NR; i++) {
      l = lines[i]
      if (l ~ /^ *#/ || l ~ /^ *$/) continue
      if (l ~ /^ *(- )?[A-Za-z0-9_]+: *(""|\x27\x27)? *$/) {
        base = indent(l)
        j = i + 1
        while (j <= NR && lines[j] ~ /^ *$/) j++
        if (j > NR || indent(lines[j]) <= base) {
          printf("FAIL: empty value at line %d: %s\n", i, l); bad++
        }
        if (l ~ /: *(""|\x27\x27) *$/) { printf("FAIL: empty string at line %d: %s\n", i, l); bad++ }
      }
    }
    exit (bad > 0)
  }' "$M" && ok "no empty values" || ERR=$((ERR+1))

# 3. split datasets into blocks
TMP="$(mktemp -d)"; trap 'rm -rf "$TMP"' EXIT
awk -v dir="$TMP" '/^  - id: /{n++; f=sprintf("%s/ds%02d.txt", dir, n)} n{print > f}' "$M"
NDS="$(ls "$TMP" | wc -l | tr -d ' ')"
[ "$NDS" -ge 4 ] && ok "$NDS datasets found" || fail "expected at least 4 datasets, found $NDS"

REQ="id status status_note role source_name source_url source_docs_url license_name license_url license_evidence_url license_retrieved license_attribution license_redistribution snapshot snapshot_evidence_url snapshot_retrieved format size_estimate planned_s3_prefixes samples subset_rule schema_ref linkage_keys update_method limitations privacy_notes validation_commands"
TOTAL=0
LISTED="$TMP/listed.txt"; : > "$LISTED"
for blk in "$TMP"/ds*.txt; do
  ID="$(grep -m1 '^  - id:' "$blk" | awk '{print $3}')"
  echo "-- dataset: $ID"
  for k in $REQ; do
    grep -q -E "^(  - |    )$k:" "$blk" || fail "$ID: required field missing: $k"
  done
  ST="$(grep -m1 -E '^    status:' "$blk" | awk '{print $2}')"
  case "$ST" in VERIFIED|UNVERIFIED) ;; *) fail "$ID: status must be VERIFIED or UNVERIFIED, got '$ST'";; esac
  # UNKNOWN values need a sibling _note
  grep -E '^    [A-Za-z0-9_]+: UNKNOWN *$' "$blk" | sed -E 's/^    ([A-Za-z0-9_]+):.*/\1/' | while read -r k; do
    grep -q -E "^    ${k}_note:" "$blk" || echo "FAIL: $ID: UNKNOWN without ${k}_note"
  done > "$TMP/unk.txt"
  if [ -s "$TMP/unk.txt" ]; then cat "$TMP/unk.txt"; ERR=$((ERR+$(wc -l < "$TMP/unk.txt"))); fi
  # schema reference exists
  SR="$(grep -m1 -E '^    schema_ref:' "$blk" | awk '{print $2}')"
  [ -f "$SR" ] && ok "$ID: schema_ref $SR exists" || fail "$ID: schema_ref file missing: $SR"
  # URLs are https
  grep -E '^    [a-z_]*url: ' "$blk" | awk '{print $2}' | grep -v '^https://' | while read -r u; do echo "FAIL: $ID: non-https url $u"; done > "$TMP/url.txt"
  if [ -s "$TMP/url.txt" ]; then cat "$TMP/url.txt"; ERR=$((ERR+$(wc -l < "$TMP/url.txt"))); fi
  # planned S3 prefixes must use the placeholder
  grep -E 's3://' "$blk" | grep -v -F '${SCHOLARCHAIN_DATA_BUCKET}' | grep -v 'bucket .openalex.' | grep -v 'BUCKET' > "$TMP/s3.txt" || true
  if [ -s "$TMP/s3.txt" ]; then fail "$ID: s3 reference without bucket placeholder: $(head -1 "$TMP/s3.txt")"; fi
  # samples
  NS="$(grep -c 'sample_path:' "$blk")"
  if [ "$NS" -gt 0 ]; then
    if grep -E '^    license_[a-z_]*:.*UNKNOWN' "$blk" >/dev/null; then fail "$ID: UNKNOWN in a license field while a sample is committed"; fi
    # a sample needs status VERIFIED; the only exception is a dataset whose every sample is labelled SYNTHETIC in its path
    NSYN="$(grep -E 'sample_path:' "$blk" | grep -c 'SYNTHETIC' || true)"
    if [ "$ST" != "VERIFIED" ]; then
      if [ "$NSYN" -eq "$NS" ]; then ok "$ID: status $ST with only SYNTHETIC samples"; else fail "$ID: sample committed but status is $ST"; fi
    fi
    grep -E 'sample_(path|sha256|bytes):' "$blk" | sed -E 's/^ *(- )?//' | awk -F': ' '{print $1" "$2}' > "$TMP/sv.txt"
    P=""; H=""; B=""
    while read -r key val; do
      case "$key" in
        sample_path) P="$val" ;;
        sample_sha256) H="$val" ;;
        sample_bytes) B="$val"
          if [ ! -f "$P" ]; then fail "$ID: sample file missing: $P"; continue; fi
          A="$(sha256sum "$P" | awk '{print $1}')"
          [ "$A" = "$H" ] && ok "$ID: sha256 matches $P" || fail "$ID: sha256 mismatch $P manifest=$H actual=$A"
          S="$(wc -c < "$P" | tr -d ' ')"
          [ "$S" = "$B" ] && ok "$ID: size matches ($S bytes)" || fail "$ID: size mismatch $P manifest=$B actual=$S"
          [ "$S" -lt "$PER_MAX" ] && ok "$ID: $S < per-sample budget $PER_MAX" || fail "$ID: $P is $S bytes, over per-sample budget $PER_MAX"
          TOTAL=$((TOTAL+S)); echo "$P" >> "$LISTED"
          if [ -f "$P.meta" ]; then
            MS="$(grep '^sha256:' "$P.meta" | awk '{print $2}')"
            [ "$MS" = "$A" ] && ok "$ID: sidecar .meta sha256 matches" || fail "$ID: sidecar .meta sha256 differs for $P"
          else fail "$ID: sidecar $P.meta missing"; fi
          ;;
      esac
    done < "$TMP/sv.txt"
    # added in Phase 5 (additive): the record count in the manifest equals the count in the sidecar, and no sidecar URL carries an e-mail address, mailto, key or token
    awk '/sample_path:/{p=$NF} /sample_records:/{print p, $NF}' "$blk" | while read -r p r; do
      if [ -f "$p.meta" ]; then
        mr="$(grep -m1 '^records:' "$p.meta" | awk '{print $2}')"
        [ "$mr" = "$r" ] || echo "FAIL: $ID: sample_records $r differs from sidecar records $mr for $p"
        if grep -m1 '^retrieved_url:' "$p.meta" | grep -q -i -E 'mailto=|api_key=|apikey=|token=|@'; then echo "FAIL: $ID: sidecar retrieved_url of $p carries mailto, key, token or an e-mail address"; fi
      fi
    done > "$TMP/rec.txt"
    if [ -s "$TMP/rec.txt" ]; then cat "$TMP/rec.txt"; ERR=$((ERR+$(wc -l < "$TMP/rec.txt"))); else ok "$ID: manifest record counts match sidecars; no mailto, key or e-mail address in sidecar URLs"; fi
    for k in sample_retrieved_utc sample_retrieved_url sample_byte_cap sample_records sample_query; do
      C="$(grep -c "$k:" "$blk")"; [ "$C" -ge "$NS" ] || fail "$ID: $k missing for some sample"
    done
  else
    ok "$ID: no committed sample (status $ST)"
    if [ "$ST" = "VERIFIED" ]; then fail "$ID: VERIFIED requires a sample or a documented reason"; fi
  fi
done

# 4. every file under samples/ is listed in the manifest (except README and .meta sidecars)
find datasets/samples -type f ! -name '*.meta' ! -name 'README.md' | sort > "$TMP/onDisk.txt"
sort "$LISTED" > "$TMP/listedSorted.txt"
if diff "$TMP/onDisk.txt" "$TMP/listedSorted.txt" >/dev/null; then ok "samples on disk match manifest list"; else fail "samples on disk differ from manifest:"; diff "$TMP/onDisk.txt" "$TMP/listedSorted.txt"; fi
# ORCID API output must never be committed. Under samples/ an ORCID-named file is allowed only if it is labelled SYNTHETIC in
# its name, its .meta says "synthetic: true", and its body says it is not ORCID data.
ORC_BAD=0
for f in $(find datasets/samples -type f -iname '*orcid*' ! -name '*.meta' 2>/dev/null); do
  case "$f" in *SYNTHETIC*) ;; *) fail "ORCID file under samples/ not labelled SYNTHETIC in its name: $f"; ORC_BAD=1; continue ;; esac
  grep -q '^synthetic: true' "$f.meta" 2>/dev/null || { fail "$f.meta lacks 'synthetic: true'"; ORC_BAD=1; }
  grep -q 'NOT ORCID DATA' "$f" || { fail "$f lacks the 'NOT ORCID DATA' label"; ORC_BAD=1; }
done
[ "$ORC_BAD" -eq 0 ] && ok "ORCID files under samples/ (if any) are labelled SYNTHETIC"
# DBLP samples must parse without the DTD: no DOCTYPE and no named entity other than the five XML predefined ones.
DTD_BAD=0
for f in $(find datasets/samples/dblp -type f -name '*.xml' 2>/dev/null); do
  if grep -q '<!DOCTYPE' "$f"; then fail "$f has a DOCTYPE (needs the DTD)"; DTD_BAD=1; fi
  if grep -o -E '&[A-Za-z][A-Za-z0-9]*;' "$f" | grep -v -E '^&(amp|lt|gt|quot|apos);$' | grep -q .; then fail "$f has a DTD-defined named entity (must be numeric references)"; DTD_BAD=1; fi
done
[ "$DTD_BAD" -eq 0 ] && ok "DBLP sample files need no DTD (no DOCTYPE, no DTD-defined named entities)"

# Added in Phase 5 (additive): no e-mail address in any committed sample file (OpenAlex raw affiliation strings can carry author addresses; the sampler redacts them)
MAIL_BAD=0
for f in $(find datasets/samples -type f ! -name README.md); do
  if grep -q -E '[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}' "$f"; then fail "e-mail address found in $f"; MAIL_BAD=1; fi
done
[ "$MAIL_BAD" -eq 0 ] && ok "no e-mail address in any committed sample or sidecar"

# 5. total size
[ "$TOTAL" -lt "$TOT_MAX" ] && ok "total committed sample bytes $TOTAL < $TOT_MAX" || fail "total sample bytes $TOTAL >= $TOT_MAX"

# 6. secrets and account ids in committed text (manifest, schemas, README, samples, scripts excluded: they hold the patterns)
SCAN="$(find datasets -type f ! -path 'datasets/scripts/*' ! -path 'datasets/local-untracked/*' | sort)"
HITS=0
for f in $SCAN; do
  if grep -E -n 'AKIA[0-9A-Z]{16}|ASIA[0-9A-Z]{16}|ghp_[A-Za-z0-9]{20,}|github_pat_[A-Za-z0-9_]{20,}|-----BEGIN [A-Z ]*PRIVATE KEY|sk-[A-Za-z0-9]{20,}|arn:aws[a-z-]*:[a-z0-9-]*:[a-z0-9-]*:[0-9]{12}|api_key=[A-Za-z0-9]{12,}|aws_secret' "$f" >/dev/null 2>&1; then fail "possible credential or account id in $f"; HITS=$((HITS+1)); fi
done
[ "$HITS" -eq 0 ] && ok "no credential or AWS ARN/account-id patterns in $(echo "$SCAN" | wc -l | tr -d ' ') committed files"
if grep -E '(^|[^0-9A-Za-z])[0-9]{12}([^0-9A-Za-z]|$)' "$M" | grep -v -E 'size|bytes|581917545024|1121912347' > "$TMP/acct.txt"; then fail "12-digit number in manifest outside size fields: $(head -1 "$TMP/acct.txt")"; else ok "no 12-digit account-id-like number in manifest"; fi

echo
if [ "$ERR" -eq 0 ]; then echo "RESULT: PASS (0 errors)"; exit 0; else echo "RESULT: FAIL ($ERR errors)"; exit 1; fi
