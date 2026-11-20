#!/usr/bin/env bash
# DBLP subset filter. Reads a (possibly truncated) decompressed dblp.xml stream on stdin and writes a small,
# self-contained XML document on stdout. Pure text processing, deterministic, offline, no network.
#
# SAMPLE RULE (recorded in datasets/dataset-manifest.yaml, dataset dblp, field subset_rule):
#   keep a top-level <inproceedings> record, in dump order, if ALL hold:
#     1. its key starts with "conf/<venue>/" for a venue in VENUES (default: sigir mobisys)
#     2. its <year> equals YEAR (default 2020)
#     3. it has an <ee> element holding a DOI URL (https://doi.org/10....)
#   and keep at most PER_VENUE_MAX (default 80) records per venue (the first ones in dump order).
#   Only COMPLETE records are kept, so a truncated last record is dropped.
#
# Entities: dblp.xml uses DTD-defined named entities (&uuml; ...). They are rewritten to numeric character
# references using the entity table in the committed copy of dblp.dtd, and the DOCTYPE line is dropped, so the
# output parses with any XML parser WITHOUT the DTD. The five XML predefined entities are left untouched.
# Usage: one argument, the gzip file (may be truncated); the XML goes to stdout. Called by the DBLP sampler script.
set -euo pipefail
DTD="datasets/schemas/dblp.dtd"
VENUES="${DBLP_VENUES:-sigir mobisys}"
YEAR="${DBLP_YEAR:-2020}"
PER_VENUE_MAX="${DBLP_PER_VENUE_MAX:-80}"
[ -f "$DTD" ] || { echo "FAIL: $DTD missing (run from the repository root)" >&2; exit 1; }
W="$(mktemp -d)"; trap 'rm -rf "$W"' EXIT
# entity table: <!ENTITY name "&#NNN;"> -> sed rule
sed -nE 's/^[[:space:]]*<!ENTITY ([A-Za-z0-9]+)[[:space:]]+"&#([0-9]+);".*/s|\&\1;|\\\&#\2;|g/p' "$DTD" > "$W/entities.sed"
[ "$(wc -l < "$W/entities.sed")" -ge 60 ] || { echo "FAIL: entity table has fewer than 60 rules" >&2; exit 1; }
# a closing tag directly followed by the next opening tag is split onto two lines (whitespace-only change between top-level elements)
GZ="${1:?usage: one argument, a dblp prefix gzip file}"; [ -f "$GZ" ] || { echo "FAIL: $GZ missing" >&2; exit 1; }
{ gzip -dc "$GZ" 2>/dev/null || true; } \
| sed -E 's#</(article|inproceedings|proceedings|book|incollection|phdthesis|mastersthesis|www|data)><#</\1>\n<#g' \
| awk -v venues="$VENUES" -v year="$YEAR" -v max="$PER_VENUE_MAX" '
  BEGIN { n = split(venues, v, " "); for (i = 1; i <= n; i++) want[v[i]] = 1 }
  /^<inproceedings / {
    inrec = 1; buf = $0 "\n"; ok = 0; doi = 0; y = ""; venue = ""
    if (match($0, /key="conf\/[A-Za-z0-9_-]+\//)) venue = substr($0, RSTART + 10, RLENGTH - 11)
    next
  }
  inrec {
    buf = buf $0 "\n"
    if ($0 ~ /^<year>[0-9]+<\/year>/) { y = $0; gsub(/<\/?year>/, "", y) }
    if ($0 ~ /^<ee[^>]*>https:\/\/doi\.org\/10\./) doi = 1
    if ($0 ~ /^<\/inproceedings>/) {
      inrec = 0
      if ((venue in want) && y == year && doi && cnt[venue] < max) { printf "%s", buf; cnt[venue]++ }
    }
  }
  END { for (k in cnt) print "venue " k " kept " cnt[k] > "/dev/stderr" }
' > "$W/records.xml"
{
  echo '<?xml version="1.0" encoding="UTF-8"?>'
  echo '<dblp>'
  sed -f "$W/entities.sed" "$W/records.xml"
  echo '</dblp>'
}
