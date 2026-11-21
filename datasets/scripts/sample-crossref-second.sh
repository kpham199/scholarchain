#!/usr/bin/env bash
# Crossref SECOND sample (Phase 5). Anonymous public pool: no mailto, no token, no email. The abstract field and the reference list
# are not selected (abstracts may be copyrighted; references are about 5 KB per work).
# Public pool limits (read 2026-11-20 at https://www.crossref.org/documentation/retrieve-metadata/rest-api/access-and-authentication/,
# page last updated 2025-10-16): 5 requests per second and 1 concurrent request for the public pool; 429 when exceeded, 403 for blocked
# users. We send sequential requests spaced by 2 seconds (about 0.5 per second) and stop at the first failure (never retried or worked around).
# Steps (each output has a .meta sidecar with the exact URL):
#   1. works by DOI for the DOIs of the second DBLP sample
#   2. journal articles: ISSN 1046-8188 (ACM Transactions on Information Systems), 2021, ordered by issued date ascending, 12 works
#   3. journal articles: ISSN 1536-1233 (IEEE Transactions on Mobile Computing), 2021, issued date ascending, 4 works
#   4. works by DOI for the journal DOIs that OpenAlex returned (second sample parts 2 and 3) and steps 2 and 3 did not (if any)
#   5. one request per DBLP second-sample record WITHOUT a DOI: query.bibliographic with the title words, top hit only (a CANDIDATE, not a verified match)
#   6. preprint/published pair: journal articles of ISSN 1536-1233 in 2021 that Crossref records with relation has-preprint (one request),
#      then a DOI lookup of the published DOI and the preprint DOIs named in that answer (one request)
# Run from the repository root: bash datasets/scripts/sample-crossref-second.sh [--fetch] [--force]
set -euo pipefail
source datasets/scripts/common.sh
ds_parse_args "$@"
DBLP="$DS_ROOT/samples/dblp/dblp-second-aaai-wcnc-2021-sample.xml"
OA1="$DS_ROOT/samples/openalex/openalex-works-second-part02.json"
OA2="$DS_ROOT/samples/openalex/openalex-works-second-part03.json"
OUTDIR="$DS_ROOT/samples/crossref"
SEL='DOI,title,type,author,container-title,ISSN,issued,publisher,references-count,is-referenced-by-count,URL,subject'
CAP_BIG=200000
CAP_SMALL=60000
N_TOIS=12
N_TMC=4
RANGE='from-pub-date:2021-01-01,until-pub-date:2021-12-31'
[ -s "$DBLP" ] || { echo "FAIL: second DBLP sample missing, run sample-dblp-second.sh with --fetch first" >&2; exit 1; }
[ -s "$OA1" ] && [ -s "$OA2" ] || { echo "FAIL: OpenAlex second sample parts 2 and 3 missing, run sample-openalex-second.sh with --fetch first" >&2; exit 1; }
W="$(mktemp -d)"; trap 'rm -rf "$W"' EXIT
ds_dblp_dois "$DBLP" > "$W/dois.txt"
awk '/^<inproceedings /{inrec=1; t=""; d=0; next}
     inrec && /^<title>/{t=$0; gsub(/<[^>]*>/, "", t); gsub(/&#[0-9]+;|&amp;|&lt;|&gt;|&quot;|&apos;/, " ", t)}
     inrec && /^<ee[^>]*>https:\/\/doi\.org\/10\./{d=1}
     inrec && /^<\/inproceedings>/{inrec=0; if(!d) print t}' "$DBLP" \
  | tr 'A-Z' 'a-z' | sed -E 's/[^a-z0-9]+/ /g; s/^ +//; s/ +$//' | awk '{n=split($0,w," "); s=""; for(i=1;i<=n&&i<=14;i++) s=s (i>1?" ":"") w[i]; print s}' > "$W/nodoi-titles.txt"
NT="$(grep -c . "$W/nodoi-titles.txt" || true)"
ds_plan crossref-second "https://api.crossref.org/works?...&select=$SEL" "$CAP_BIG (DOI and journal requests) / $CAP_SMALL (title and relation requests); about 4 + $NT + 2 requests" "$OUTDIR/crossref-works-second-part<NN>.json" "DOI lookup, two ISSN filters, DOI lookup of OpenAlex journal DOIs, title lookups for records without DOI, preprint relation; sequential, spaced 2 s"
[ "$DS_FETCH" -eq 1 ] || exit 0
mkdir -p "$OUTDIR"
PART=0
FIRSTREQ=1
# fetch_part <description> <url> <cap>
fetch_part() {
  PART=$((PART+1))
  local out; out="$(printf '%s/crossref-works-second-part%02d.json' "$OUTDIR" "$PART")"
  CURRENT="$out"
  ds_skip_if_present "$out" && return 0
  if [ "$FIRSTREQ" -eq 0 ]; then sleep 2; fi
  FIRSTREQ=0
  ds_curl_capped "$2" "$out" "$3"
  local recs; recs="$({ grep -o '"is-referenced-by-count":' "$out" || true; } | wc -l | tr -d ' ')"
  ds_write_meta "$out" "$2" "$3" "$recs" "$1" "second_sample_part: $PART"
}
# 1. DOI lookup
FILTER="$(sed 's/^/doi:/' "$W/dois.txt" | paste -sd',')"
fetch_part "Crossref /works by DOI filter: the $(wc -l < "$W/dois.txt" | tr -d ' ') DOIs of the second DBLP sample (aaai and wcnc 2021), rows 100, no abstract" "https://api.crossref.org/works?filter=$FILTER&rows=100&select=$SEL" "$CAP_BIG"
# 2. and 3. journals by ISSN and date
fetch_part "Crossref /works by journal ISSN 1046-8188 (ACM Transactions on Information Systems), $RANGE, sort issued ascending, first $N_TOIS, no abstract" "https://api.crossref.org/works?filter=issn:1046-8188,$RANGE&sort=issued&order=asc&rows=$N_TOIS&select=$SEL" "$CAP_BIG"
J1="$CURRENT"
fetch_part "Crossref /works by journal ISSN 1536-1233 (IEEE Transactions on Mobile Computing), $RANGE, sort issued ascending, first $N_TMC, no abstract" "https://api.crossref.org/works?filter=issn:1536-1233,$RANGE&sort=issued&order=asc&rows=$N_TMC&select=$SEL" "$CAP_BIG"
J2="$CURRENT"
# 4. DOIs that OpenAlex returned for the journals and the two ISSN answers above do not hold
cat "$OA1" "$OA2" | grep -o '"doi": *"https://doi.org/[^"]*"' | sed -E 's#.*https://doi.org/##; s#"$##' | tr 'A-Z' 'a-z' | sort -u > "$W/oa-journal-dois.txt"
cat "$J1" "$J2" | grep -o '"DOI": *"[^"]*"' | sed -E 's#"DOI": *"##; s#"$##; s#\\/#/#g' | tr 'A-Z' 'a-z' | sort -u > "$W/cr-journal-dois.txt"
comm -23 "$W/oa-journal-dois.txt" "$W/cr-journal-dois.txt" | grep -E '^10\.[0-9]{4,9}/[A-Za-z0-9._()/;-]+$' > "$W/missing.txt" || true
if [ -s "$W/missing.txt" ]; then
  FILTER="$(sed 's/^/doi:/' "$W/missing.txt" | paste -sd',')"
  fetch_part "Crossref /works by DOI filter: $(wc -l < "$W/missing.txt" | tr -d ' ') journal DOIs returned by OpenAlex (second sample parts 2 and 3) that the ISSN answers do not hold, rows 100, no abstract" "https://api.crossref.org/works?filter=$FILTER&rows=100&select=$SEL" "$CAP_BIG"
fi
# 5. title lookups for DBLP records without DOI
i=0
while IFS= read -r t; do
  [ -n "$t" ] || continue
  i=$((i+1))
  fetch_part "Crossref /works query.bibliographic for DBLP no-DOI record $i of $NT (top hit only, a CANDIDATE counterpart, not a verified match), no abstract" "https://api.crossref.org/works?query.bibliographic=$(printf '%s' "$t" | sed 's/ /+/g')&rows=1&select=$SEL" "$CAP_SMALL"
done < "$W/nodoi-titles.txt"
# 6. preprint relation
fetch_part "Crossref /works by journal ISSN 1536-1233, $RANGE, relation.type has-preprint (the published side of a preprint/published pair), no abstract, relation field selected" "https://api.crossref.org/works?filter=issn:1536-1233,$RANGE,relation.type:has-preprint&rows=5&select=$SEL,relation" "$CAP_SMALL"
REL="$CURRENT"
{ grep -o '"DOI": *"[^"]*"' "$REL" | sed -E 's#"DOI": *"##; s#"$##; s#\\/#/#g'
  grep -o '"id-type": *"doi", *"id": *"[^"]*"' "$REL" | sed -E 's#.*"id": *"##; s#"$##; s#\\/#/#g'; } | tr 'A-Z' 'a-z' | sort -u | grep -E '^10\.[0-9]{4,9}/[A-Za-z0-9._()/;-]+$' > "$W/pair-dois.txt" || true
if [ -s "$W/pair-dois.txt" ]; then
  FILTER="$(sed 's/^/doi:/' "$W/pair-dois.txt" | paste -sd',')"
  fetch_part "Crossref /works by DOI filter: the published article and the preprint DOIs named in its has-preprint relation ($(wc -l < "$W/pair-dois.txt" | tr -d ' ') DOIs), no abstract" "https://api.crossref.org/works?filter=$FILTER&rows=100&select=$SEL" "$CAP_BIG"
fi
echo "done: $PART parts"
