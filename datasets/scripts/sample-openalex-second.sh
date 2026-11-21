#!/usr/bin/env bash
# OpenAlex SECOND sample (Phase 5). Anonymous requests: no API key, no account, no email. Do NOT create keys from this script.
# Polite use (https://docs.openalex.org/how-to-use-the-api/rate-limits-and-authentication, read 2026-11-20): without a key
# 10 requests per second per IP, a small shared daily budget for keyless use (the API notice in each response says USD 0.10 per IP
# per day without a key), 429 when exceeded. We send one request at a time, spaced by 2 seconds, about 25 requests in total, and stop at
# the first failure (a 429 or 403 is never retried or worked around).
# Steps (each output has a .meta sidecar with the exact URL):
#   1. works by DOI for the DOIs of the second DBLP sample (one request)
#   2. journal articles: ACM Transactions on Information Systems, ISSN 1046-8188, publication_year 2021, oldest first, 12 works
#   3. journal articles: IEEE Transactions on Mobile Computing, ISSN 1536-1233, publication_year 2021, oldest first, 4 works
#   4. one request per DBLP second-sample record WITHOUT a DOI: title.search filter, top hit only (a CANDIDATE counterpart, not a verified match)
#   5. one request per probe title taken from step 2 articles: preprint-typed works with the same title words, top 1 (candidate preprint/published pairs); empty answers are kept as evidence
# Run from the repository root: bash datasets/scripts/sample-openalex-second.sh [--fetch] [--force]
set -euo pipefail
source datasets/scripts/common.sh
ds_parse_args "$@"
DBLP="$DS_ROOT/samples/dblp/dblp-second-aaai-wcnc-2021-sample.xml"
OUTDIR="$DS_ROOT/samples/openalex"
SEL='id,doi,ids,title,publication_year,publication_date,type,authorships,primary_location,referenced_works,cited_by_count,language'
CAP_BIG=300000
CAP_SMALL=60000
N_TOIS=12
N_TMC=4
N_PREPRINT=6
EMAIL_RE='[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}'
[ -s "$DBLP" ] || { echo "FAIL: second DBLP sample missing, run sample-dblp-second.sh with --fetch first" >&2; exit 1; }
W="$(mktemp -d)"; trap 'rm -rf "$W"' EXIT
ds_dblp_dois "$DBLP" > "$W/dois.txt"
# titles of DBLP records without a DOI ee, one per line, in file order: letters and digits only, lower case, first 14 words
awk '/^<inproceedings /{inrec=1; t=""; d=0; next}
     inrec && /^<title>/{t=$0; gsub(/<[^>]*>/, "", t); gsub(/&#[0-9]+;|&amp;|&lt;|&gt;|&quot;|&apos;/, " ", t)}
     inrec && /^<ee[^>]*>https:\/\/doi\.org\/10\./{d=1}
     inrec && /^<\/inproceedings>/{inrec=0; if(!d) print t}' "$DBLP" \
  | tr 'A-Z' 'a-z' | sed -E 's/[^a-z0-9]+/ /g; s/^ +//; s/ +$//' | awk '{n=split($0,w," "); s=""; for(i=1;i<=n&&i<=14;i++) s=s (i>1?" ":"") w[i]; print s}' > "$W/nodoi-titles.txt"
NT="$(grep -c . "$W/nodoi-titles.txt" || true)"
ds_plan openalex-second "https://api.openalex.org/works?filter=...&select=$SEL" "$CAP_BIG (DOI and journal requests) / $CAP_SMALL (title requests); 3 + $NT + $N_PREPRINT requests" "$OUTDIR/openalex-works-second-part<NN>.json" "DOI lookup, two ISSN filters, title lookups for records without DOI, preprint probes; sequential, spaced 2 s"
[ "$DS_FETCH" -eq 1 ] || exit 0
mkdir -p "$OUTDIR"
PART=0
FIRSTREQ=1
# fetch_part <description> <url> <cap> [requested_dois]
fetch_part() {
  PART=$((PART+1))
  local out; out="$(printf '%s/openalex-works-second-part%02d.json' "$OUTDIR" "$PART")"
  ds_skip_if_present "$out" && return 0
  if [ "$FIRSTREQ" -eq 0 ]; then sleep 2; fi
  FIRSTREQ=0
  ds_curl_capped "$2" "$out" "$3"
  local recs; recs="$({ grep -o '"id": *"https://openalex.org/W[0-9]*"' "$out" || true; } | wc -l | tr -d ' ')"
  # data minimisation: OpenAlex raw affiliation strings can contain author e-mail addresses (personal data); they are replaced by a marker
  local rawsha nm; rawsha="$(ds_sha256 "$out")"
  nm="$({ grep -o -E "$EMAIL_RE" "$out" || true; } | wc -l | tr -d ' ')"
  if [ "$nm" -gt 0 ]; then
    sed -E "s/$EMAIL_RE/[email removed]/g" "$out" > "$out.tmp" && mv "$out.tmp" "$out"
    ds_write_meta "$out" "$2" "$3" "$recs" "$1" "second_sample_part: $PART" "email_redaction: $nm e-mail addresses in raw affiliation strings replaced by [email removed] (sed, applied after download)" "sha256_before_redaction: $rawsha"
  else
    ds_write_meta "$out" "$2" "$3" "$recs" "$1" "second_sample_part: $PART" "email_redaction: none needed (0 e-mail addresses found)"
  fi
}
# 1. DOI lookup
FILTER="doi:$(paste -sd'|' "$W/dois.txt" | sed 's/|/%7C/g')"
fetch_part "OpenAlex /works by DOI filter: the $(wc -l < "$W/dois.txt" | tr -d ' ') DOIs of the second DBLP sample (aaai and wcnc 2021), per_page 100" "https://api.openalex.org/works?filter=$FILTER&per_page=100&select=$SEL" "$CAP_BIG"
# 2. and 3. journals
fetch_part "OpenAlex /works by journal ISSN 1046-8188 (ACM Transactions on Information Systems), publication_year 2021, publication_date ascending, first $N_TOIS" "https://api.openalex.org/works?filter=primary_location.source.issn:1046-8188,publication_year:2021&sort=publication_date:asc&per_page=$N_TOIS&select=$SEL" "$CAP_BIG"
TOIS_PART="$PART"
fetch_part "OpenAlex /works by journal ISSN 1536-1233 (IEEE Transactions on Mobile Computing), publication_year 2021, publication_date ascending, first $N_TMC" "https://api.openalex.org/works?filter=primary_location.source.issn:1536-1233,publication_year:2021&sort=publication_date:asc&per_page=$N_TMC&select=$SEL" "$CAP_BIG"
# 4. title lookups for DBLP records without DOI
i=0
while IFS= read -r t; do
  [ -n "$t" ] || continue
  i=$((i+1))
  fetch_part "OpenAlex /works title.search for DBLP no-DOI record $i of $NT (top hit only, a CANDIDATE counterpart, not a verified match)" "https://api.openalex.org/works?filter=title.search:$(printf '%s' "$t" | sed 's/ /%20/g')&per_page=1&select=$SEL" "$CAP_SMALL"
done < "$W/nodoi-titles.txt"
# 5. preprint probes: titles of the step 2 articles that use only plain characters
TOISFILE="$(printf '%s/openalex-works-second-part%02d.json' "$OUTDIR" "$TOIS_PART")"
grep -o '"title": "[^"]*"' "$TOISFILE" | sed 's/^"title": "//; s/"$//' | grep -E '^[A-Za-z0-9 :,?-]+$' | awk -v n="$N_PREPRINT" 'NF>=5 && ++c<=n' \
  | tr 'A-Z' 'a-z' | sed -E 's/[^a-z0-9]+/ /g; s/^ +//; s/ +$//' | awk '{n=split($0,w," "); s=""; for(i=1;i<=n&&i<=14;i++) s=s (i>1?" ":"") w[i]; print s}' > "$W/probe-titles.txt"
j=0
while IFS= read -r t; do
  [ -n "$t" ] || continue
  j=$((j+1))
  fetch_part "OpenAlex /works preprint probe $j: type preprint with the title words of an ISSN 1046-8188 article from part $TOIS_PART (top hit only, a CANDIDATE preprint/published pair; empty results are kept as evidence)" "https://api.openalex.org/works?filter=title.search:$(printf '%s' "$t" | sed 's/ /%20/g'),type:preprint&per_page=1&select=$SEL" "$CAP_SMALL"
done < "$W/probe-titles.txt"
# 6. and 7. counterparts of the Crossref side (only when the Crossref second sample is present; run sample-crossref-second.sh first):
#    6. journal DOIs held by the Crossref ISSN answers (parts 2 and 3) but not by the OpenAlex journal answers (parts 2 and 3)
#    7. the published DOI and preprint DOIs of the Crossref has-preprint pair (the last Crossref part)
CR="$DS_ROOT/samples/crossref"
if [ -s "$CR/crossref-works-second-part02.json" ] && [ -s "$CR/crossref-works-second-part03.json" ]; then
  cat "$DS_ROOT/samples/openalex/openalex-works-second-part02.json" "$DS_ROOT/samples/openalex/openalex-works-second-part03.json" | { grep -o '"doi": *"https://doi.org/[^"]*"' || true; } | sed -E 's#.*https://doi.org/##; s#"$##' | tr 'A-Z' 'a-z' | sort -u > "$W/oa-journal-dois.txt"
  cat "$CR/crossref-works-second-part02.json" "$CR/crossref-works-second-part03.json" | { grep -o '"DOI": *"[^"]*"' || true; } | sed -E 's#"DOI": *"##; s#"$##; s#\\/#/#g' | tr 'A-Z' 'a-z' | sort -u > "$W/cr-journal-dois.txt"
  comm -13 "$W/oa-journal-dois.txt" "$W/cr-journal-dois.txt" | grep -E '^10\.[0-9]{4,9}/[A-Za-z0-9._()/;-]+$' > "$W/cr-only.txt" || true
  if [ -s "$W/cr-only.txt" ]; then
    FILTER="doi:$(paste -sd'|' "$W/cr-only.txt" | sed 's/|/%7C/g')"
    fetch_part "OpenAlex /works by DOI filter: $(wc -l < "$W/cr-only.txt" | tr -d ' ') journal DOIs held by the Crossref ISSN answers (crossref second sample parts 2 and 3) and not by the OpenAlex ISSN answers, per_page 100" "https://api.openalex.org/works?filter=$FILTER&per_page=100&select=$SEL" "$CAP_BIG"
  fi
  PAIRFILE="$(ls "$CR"/crossref-works-second-part*.json | tail -n 1)"
  grep -o '"DOI": *"[^"]*"' "$PAIRFILE" | sed -E 's#"DOI": *"##; s#"$##; s#\\/#/#g' | tr 'A-Z' 'a-z' | sort -u | grep -E '^10\.[0-9]{4,9}/[A-Za-z0-9._()/;-]+$' > "$W/pair-dois.txt" || true
  if [ -s "$W/pair-dois.txt" ]; then
    FILTER="doi:$(paste -sd'|' "$W/pair-dois.txt" | sed 's/|/%7C/g')"
    fetch_part "OpenAlex /works by DOI filter: the published article and the preprint DOIs of the Crossref has-preprint pair ($(wc -l < "$W/pair-dois.txt" | tr -d ' ') DOIs; the Crossref answer is $(basename "$PAIRFILE")), per_page 100" "https://api.openalex.org/works?filter=$FILTER&per_page=100&select=$SEL" "$CAP_BIG"
  fi
fi
echo "done: $PART parts"
