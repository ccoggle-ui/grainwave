#!/usr/bin/env bash
# SPDX-License-Identifier: AGPL-3.0-or-later
set -euo pipefail

# raw-tune.sh: Measure raw Dispatcharr first-byte TTFB on the Dispatcharr host for one channel.
# Usage: raw-tune.sh <channel-number>
# Reads http://127.0.0.1:9191/output/m3u (override via RAW_TUNE_M3U_URL),
# matches tvg-chno="<channel>", curls bytes 0-1 with --max-time 10, and prints
# curl's time_starttransfer (seconds). Never prints unmasked stream URLs.

if [[ $# -lt 1 || -z "${1:-}" ]]; then
    echo "Usage: $0 <channel-number>" >&2
    exit 2
fi

CHANNEL="$1"
M3U_URL="${RAW_TUNE_M3U_URL:-http://127.0.0.1:9191/output/m3u}"

sanitize_url() {
    printf '%s' "$1" | sed -E \
        -e 's#(://[^/:@]+:)[^/@]+@#\1***@#g' \
        -e 's#([?&](username|user|password|pass|token|auth|api_key|apikey|key|sig)=)[^&[:space:]]*#\1***#Ig'
}

M3U_TMP="$(mktemp /tmp/wlive-raw-m3u.XXXXXX)"
cleanup() {
    rm -f "$M3U_TMP"
}
trap cleanup EXIT

if ! curl -fsS --max-time 15 "$M3U_URL" -o "$M3U_TMP"; then
    echo "Failed to fetch M3U from $(sanitize_url "$M3U_URL")" >&2
    exit 1
fi

STREAM_URL="$(awk -v ch="$CHANNEL" '
    BEGIN { found = 0 }
    /^#EXTINF/ {
        if ($0 ~ ("tvg-chno=\"" ch "\"")) {
            found = 1
        } else {
            found = 0
        }
        next
    }
    found == 1 {
        gsub(/\r$/, "", $0)
        if ($0 !~ /^#/ && length($0) > 0) {
            print $0
            exit 0
        }
    }
' "$M3U_TMP")"

if [[ -z "$STREAM_URL" ]]; then
    echo "Channel tvg-chno=\"$CHANNEL\" not found in M3U" >&2
    exit 2
fi

MAX_TIME="${RAW_TUNE_MAX_TIME:-10}"

# -r 0-1 asks for the first two bytes so curl closes right after first bytes.
# If the proxy ignores Range and keeps streaming, curl hits --max-time (exit 28)
# after still recording time_starttransfer, so inspect output + exit code carefully.
CURL_OUT=""
CURL_RC=0
CURL_OUT="$(curl -s -o /dev/null --max-time "$MAX_TIME" -r 0-1 -w '%{http_code} %{time_starttransfer}' "$STREAM_URL")" || CURL_RC=$?

HTTP_CODE="${CURL_OUT%% *}"
TTFB="${CURL_OUT##* }"

if [[ "$CURL_RC" -ne 0 && "$CURL_RC" -ne 28 ]]; then
    echo "curl failed (rc=$CURL_RC http=$HTTP_CODE) for channel $CHANNEL ($(sanitize_url "$STREAM_URL"))" >&2
    exit "$CURL_RC"
fi

if [[ -z "$HTTP_CODE" || "$HTTP_CODE" == "000" || "$HTTP_CODE" -ge 400 ]]; then
    echo "HTTP failure (http=$HTTP_CODE rc=$CURL_RC) for channel $CHANNEL ($(sanitize_url "$STREAM_URL"))" >&2
    exit 1
fi

if [[ -z "$TTFB" || "$TTFB" == "0.000000" ]]; then
    echo "Invalid time_starttransfer='$TTFB' (http=$HTTP_CODE rc=$CURL_RC) for channel $CHANNEL" >&2
    exit 1
fi

printf '%s\n' "$TTFB"
