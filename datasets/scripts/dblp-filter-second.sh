#!/usr/bin/env bash
# DBLP subset filter for the SECOND sample (Phase 5). Reads a (possibly truncated) dblp.xml.gz prefix file and
# writes a small, self-contained XML document on stdout. Pure text processing, deterministic, offline, no network.
# The Phase 4 filter is a separate file and is unchanged; it still produces the first sample.
#
# SAMPLE RULE (recorded in datasets/dataset-manifest.yaml, dataset dblp, field subset_rule_second):
#   consider top-level <inproceedings> records in dump order whose key starts with "conf/<venue>/" for a venue in
#   VENUES (default: aaai wcnc) and whose <year> equals YEAR (default 2021). Then keep a record when:
#     A. it has an <ee> DOI URL (https://doi.org/10....) AND at least one of its authors (name with the homonym
#        suffix removed, compared as an exact string after entity decoding) also appears in the FIRST sample
#        (second argument): the first OVERLAP_MAX (default 10) per venue.   [cross-year author candidates]
#     B. it has a DOI ee and NO author in the first sample: the first CONTROL_MAX (default 4) per venue. [controls]
#     C. it has NO DOI ee at all: the first NODOI_MAX (default 10) per venue.   [works without a DOI link]
#   Only COMPLETE records are kept, so a truncated last record is dropped.
# The author-overlap test is a SAMPLING criterion only (exact string equality, no normalisation, no scoring). It is not
# an entity-match policy and creates no match label.
# Entities are rewritten to numeric character references with the table in datasets/schemas/dblp.dtd, DOCTYPE dropped.
# Usage: bash datasets/scripts/dblp-filter-second.sh <dblp prefix gz> <first sample xml>; XML to stdout.
set -euo pipefail
DTD="datasets/schemas/dblp.dtd"
VENUES="${DBLP2_VENUES:-aaai wcnc}"
YEAR="${DBLP2_YEAR:-2021}"
OVERLAP_MAX="${DBLP2_OVERLAP_MAX:-10}"
CONTROL_MAX="${DBLP2_CONTROL_MAX:-4}"
NODOI_MAX="${DBLP2_NODOI_MAX:-10}"
[ -f "$DTD" ] || { echo "FAIL: $DTD missing (run from the repository root)" >&2; exit 1; }
GZ="${1:?usage: two arguments, a dblp prefix gzip file and the first sample xml}"; [ -f "$GZ" ] || { echo "FAIL: $GZ missing" >&2; exit 1; }
FIRST="${2:?usage: two arguments, a dblp prefix gzip file and the first sample xml}"; [ -f "$FIRST" ] || { echo "FAIL: $FIRST missing" >&2; exit 1; }
W="$(mktemp -d)"; trap 'rm -rf "$W"' EXIT
sed -nE 's/^[[:space:]]*<!ENTITY ([A-Za-z0-9]+)[[:space:]]+"&#([0-9]+);".*/s|\&\1;|\\\&#\2;|g/p' "$DTD" > "$W/entities.sed"
[ "$(wc -l < "$W/entities.sed")" -ge 60 ] || { echo "FAIL: entity table has fewer than 60 rules" >&2; exit 1; }
# the same rules restricted to <author lines, used only for the overlap test (record text is converted at the end)
sed -E 's#^s\|#/^<author/ s|#' "$W/entities.sed" > "$W/entities-author.sed"
# author names of the first sample: tags removed, homonym suffix (" 0001") removed, sorted unique
grep -o -E '<author[^>]*>[^<]*</author>' "$FIRST" | sed -E 's/<[^>]*>//g; s/ [0-9]{4}$//' | sort -u > "$W/first_authors.txt"
[ -s "$W/first_authors.txt" ] || { echo "FAIL: no authors found in $FIRST" >&2; exit 1; }
echo "first-sample authors: $(wc -l < "$W/first_authors.txt")" >&2
# a closing tag directly followed by the next opening tag is split onto two lines (whitespace-only change between top-level elements)
{ gzip -dc "$GZ" 2>/dev/null || true; } \
| sed -E 's#</(article|inproceedings|proceedings|book|incollection|phdthesis|mastersthesis|www|data)><#</\1>\n<#g' \
| sed -E -f "$W/entities-author.sed" \
| awk -v venues="$VENUES" -v year="$YEAR" -v omax="$OVERLAP_MAX" -v cmax="$CONTROL_MAX" -v nmax="$NODOI_MAX" -v fa="$W/first_authors.txt" '
  BEGIN { n = split(venues, v, " "); for (i = 1; i <= n; i++) want[v[i]] = 1
          while ((getline l < fa) > 0) first[l] = 1 }
  /^<inproceedings / {
    inrec = 1; buf = $0 "\n"; doi = 0; y = ""; ov = 0; venue = ""
    if (match($0, /key="conf\/[A-Za-z0-9_-]+\//)) venue = substr($0, RSTART + 10, RLENGTH - 11)
    next
  }
  inrec {
    buf = buf $0 "\n"
    if ($0 ~ /^<year>[0-9]+<\/year>/) { y = $0; gsub(/<\/?year>/, "", y) }
    if ($0 ~ /^<ee[^>]*>https:\/\/doi\.org\/10\./) doi = 1
    if ($0 ~ /^<author/) { a = $0; gsub(/<[^>]*>/, "", a); sub(/ [0-9][0-9][0-9][0-9]$/, "", a); if (a in first) ov = 1 }
    if ($0 ~ /^<\/inproceedings>/) {
      inrec = 0
      if ((venue in want) && y == year) {
        if (doi && ov) { if (A[venue] < omax) { printf "%s", buf; A[venue]++ } }
        else if (doi)  { if (B[venue] < cmax) { printf "%s", buf; B[venue]++ } }
        else           { if (C[venue] < nmax) { printf "%s", buf; C[venue]++ } }
      }
    }
  }
  END { for (k in A) print "venue " k " overlap-with-doi kept " A[k] > "/dev/stderr"
        for (k in B) print "venue " k " control-with-doi kept " B[k] > "/dev/stderr"
        for (k in C) print "venue " k " no-doi kept " C[k] > "/dev/stderr" }
' > "$W/records.xml"
{
  echo '<?xml version="1.0" encoding="UTF-8"?>'
  echo '<dblp>'
  sed -f "$W/entities.sed" "$W/records.xml"
  echo '</dblp>'
}
