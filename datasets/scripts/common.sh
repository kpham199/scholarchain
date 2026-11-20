#!/usr/bin/env bash
# Shared helpers for ScholarChain dataset sampling scripts.
# Sourced, not executed. Default behavior of every sampler is a DRY RUN.
# The network is touched only when --fetch is passed explicitly.

DS_UA="scholarchain-dataset-sampler/0.1 (research prototype)"
DS_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
DS_FETCH=0
DS_FORCE=0

ds_parse_args() {
  for a in "$@"; do
    case "$a" in
      --fetch) DS_FETCH=1 ;;
      --force) DS_FORCE=1 ;;
      --dry-run) DS_FETCH=0 ;;
      -h|--help) echo "usage: $0 [--dry-run (default)] [--fetch] [--force]"; exit 0 ;;
      *) echo "unknown argument: $a" >&2; exit 2 ;;
    esac
  done
}

ds_now() { date -u +%Y-%m-%dT%H:%M:%SZ; }
ds_sha256() { sha256sum "$1" | awk '{print $1}'; }
ds_size() { wc -c < "$1" | tr -d ' '; }

# ds_plan <id> <url> <cap_bytes> <out_file> <note>
ds_plan() {
  echo "PLAN dataset=$1"
  echo "  url        : $2"
  echo "  byte cap   : $3 (hard cap: head -c on the stream; curl --max-filesize where the script uses it)"
  echo "  output     : $4"
  echo "  note       : $5"
  if [ "$DS_FETCH" -eq 1 ]; then echo "  mode       : FETCH"; else echo "  mode       : DRY RUN (no network). Pass --fetch to execute."; fi
}

# ds_skip_if_present <out_file> ; returns 0 if fetch should be skipped
ds_skip_if_present() {
  if [ -s "$1" ] && [ "$DS_FORCE" -ne 1 ]; then
    echo "  skip       : $1 already exists (idempotent). Use --force to refetch."
    return 0
  fi
  return 1
}

# ds_curl_capped <url> <out_file> <cap_bytes> [extra curl args...]
# Hard cap: curl --max-filesize, then head -c cap+1 and fail if over.
ds_curl_capped() {
  local url="$1" out="$2" cap="$3"; shift 3
  local tmp; tmp="$(mktemp)"
  if ! curl -sS -L --fail --max-time 60 --max-filesize "$cap" -A "$DS_UA" "$@" "$url" | head -c "$((cap + 1))" > "$tmp"; then
    echo "FAIL: curl error for $url" >&2; rm -f "$tmp"; return 1
  fi
  local n; n="$(ds_size "$tmp")"
  if [ "$n" -gt "$cap" ]; then echo "FAIL: response exceeds cap $cap" >&2; rm -f "$tmp"; return 1; fi
  if [ "$n" -eq 0 ]; then echo "FAIL: empty response" >&2; rm -f "$tmp"; return 1; fi
  mv "$tmp" "$out"
}

# ds_write_meta <sample_file> <url> <cap> <records> <description> [extra "key: value" lines]
ds_write_meta() {
  local f="$1" url="$2" cap="$3" recs="$4" desc="$5"; shift 5
  {
    echo "sample: datasets/${f#"$DS_ROOT"/}"
    echo "retrieved_url: $url"
    echo "retrieved_utc: $(ds_now)"
    echo "byte_cap: $cap"
    echo "bytes: $(ds_size "$f")"
    echo "records: $recs"
    echo "sha256: $(ds_sha256 "$f")"
    echo "description: $desc"
    for l in "$@"; do echo "$l"; done
  } > "$f.meta"
  echo "  wrote      : $f"
  sed 's/^/  meta       : /' "$f.meta"
}

# ds_dblp_dois <dblp_sample_xml> : unique, lowercased, URL-safe DOIs from <ee>https://doi.org/...</ee>, sorted.
# DOIs with characters outside [A-Za-z0-9._()/;-] are skipped (never put into a request URL); the count goes to stderr.
ds_dblp_dois() {
  local all ok
  all="$(grep -o -E '<ee[^>]*>https://doi\.org/10\.[^<]+</ee>' "$1" | sed -E 's#<ee[^>]*>https://doi\.org/##; s#</ee>##' | tr 'A-Z' 'a-z' | sort -u)"
  ok="$(printf '%s\n' "$all" | grep -E '^10\.[0-9]{4,9}/[A-Za-z0-9._()/;-]+$' || true)"
  echo "  dois       : $(printf '%s\n' "$all" | grep -c .) unique, $(printf '%s\n' "$ok" | grep -c .) URL-safe" >&2
  printf '%s\n' "$ok"
}
