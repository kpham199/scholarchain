#!/usr/bin/env bash
# Builds a clearly labelled SYNTHETIC ORCID-shaped sample. OFFLINE: reads only the committed DBLP sample, no network.
# Input : ORCID iDs and author names already present in the DBLP sample (dblp.org, CC0 1.0).
# Output: minimal record stubs shaped like ORCID record XML (namespaces and element names checked against the public
#         ORCID record-3.0 / personal-details-3.0 / common-3.0 XSDs, read 2026-11-19). NOT ORCID data: no ORCID source file,
#         API call or archive member was read. Only iD and name; no email, no activities, no biography, no affiliation.
# Whether the Public Data File summary files use exactly this root and layout was NOT inspected (UNVERIFIED).
# Default is a dry run. Run from the repository root: bash datasets/scripts/build-orcid-synthetic.sh [--build] [--force]
set -euo pipefail
source datasets/scripts/common.sh
DS_BUILD=0
for a in "$@"; do case "$a" in --build) DS_BUILD=1 ;; --force) DS_FORCE=1 ;; --dry-run) DS_BUILD=0 ;; *) echo "usage: $0 [--build] [--force]" >&2; exit 2 ;; esac; done
DBLP="$DS_ROOT/samples/dblp/dblp-inproceedings-sigir-mobisys-2020-sample.xml"
OUT="$DS_ROOT/samples/orcid/orcid-SYNTHETIC-from-dblp-sample.xml"
N=25
echo "PLAN dataset=orcid (SYNTHETIC, offline)"
echo "  input      : $DBLP"
echo "  output     : $OUT"
echo "  rule       : the first $N distinct (ORCID iD, name) pairs by ascending iD; name = DBLP author text without the homonym suffix; family name = last word"
if [ "$DS_BUILD" -ne 1 ]; then echo "  mode       : DRY RUN. Pass --build to write."; exit 0; fi
[ -s "$DBLP" ] || { echo "FAIL: DBLP sample missing" >&2; exit 1; }
mkdir -p "$(dirname "$OUT")"
ds_skip_if_present "$OUT" && exit 0
W="$(mktemp -d)"; trap 'rm -rf "$W"' EXIT
grep -o -E '<(author|editor) orcid="[0-9]{4}-[0-9]{4}-[0-9]{4}-[0-9]{3}[0-9X]">[^<]+</(author|editor)>' "$DBLP" \
  | sed -E 's#<(author|editor) orcid="([0-9X-]+)">([^<]+)</(author|editor)>#\2\t\3#' \
  | sed -E 's# [0-9]{4}$##' | sort -u -t "$(printf '\t')" -k1,1 > "$W/all.tsv"
head -n "$N" "$W/all.tsv" > "$W/pairs.tsv"
[ "$(wc -l < "$W/pairs.tsv")" -eq "$N" ] || { echo "FAIL: fewer than $N ORCID pairs in the DBLP sample" >&2; exit 1; }
{
  echo '<?xml version="1.0" encoding="UTF-8"?>'
  echo '<!-- SYNTHETIC SAMPLE. NOT ORCID DATA. Built offline from ORCID iDs and author names that appear in the dblp.org sample (CC0 1.0).'
  echo '     Record shape follows the public ORCID record-3.0 XSD; only iD and name are present. The wrapper element is ours and is not part of any ORCID file.'
  echo '     Do not treat as an ORCID record. Source: datasets/samples/dblp/dblp-inproceedings-sigir-mobisys-2020-sample.xml -->'
  echo '<synthetic-orcid-records>'
  while IFS="$(printf '\t')" read -r id name; do
    fam="${name##* }"; giv="${name% *}"; [ "$giv" = "$name" ] && giv=""
    echo '<record:record xmlns:record="http://www.orcid.org/ns/record" xmlns:common="http://www.orcid.org/ns/common" xmlns:person="http://www.orcid.org/ns/person" xmlns:personal-details="http://www.orcid.org/ns/personal-details">'
    echo "  <common:orcid-identifier><common:uri>https://orcid.org/$id</common:uri><common:path>$id</common:path><common:host>orcid.org</common:host></common:orcid-identifier>"
    if [ -n "$giv" ]; then
      echo "  <person:person><person:name><personal-details:given-names>$giv</personal-details:given-names><personal-details:family-name>$fam</personal-details:family-name></person:name></person:person>"
    else
      echo "  <person:person><person:name><personal-details:family-name>$fam</personal-details:family-name></person:name></person:person>"
    fi
    echo '</record:record>'
  done < "$W/pairs.tsv"
  echo '</synthetic-orcid-records>'
} > "$W/out.xml"
mv "$W/out.xml" "$OUT"
ds_write_meta "$OUT" "none (offline; built from datasets/samples/dblp/dblp-inproceedings-sigir-mobisys-2020-sample.xml)" "0" "$N" "SYNTHETIC ORCID-shaped stubs (iD and name only) from ORCID iDs and names in the DBLP sample. Not ORCID data." \
  "synthetic: true" "dblp_sample_sha256: $(ds_sha256 "$DBLP")"
