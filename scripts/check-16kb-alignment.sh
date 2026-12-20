#!/usr/bin/env bash
#
# check-16kb-alignment.sh — Verify 16 KB ELF LOAD alignment for native
# libraries packaged in Android App Bundles, APKs and AARs.
#
# Usage:
#   scripts/check-16kb-alignment.sh <archive> [<archive> ...]
#
# Each archive is scanned for lib/<abi>/*.so (AAB/APK) and jni/<abi>/*.so
# (AAR). Every LOAD segment in each arm64-v8a and x86_64 library must have
# Align >= 0x4000, as required for 16 KB-page devices; 32-bit ABIs are
# skipped. Prints a table and exits non-zero if any library fails or an
# archive has no 64-bit shared libraries.

set -euo pipefail

die() { printf 'ERROR: %s\n' "$*" >&2; exit 1; }

if [[ $# -lt 1 ]]; then
    die "usage: $0 <aab|apk|aar> [<archive> ...]"
fi

find_readelf() {
    local candidate
    if [[ -n "${ANDROID_NDK_HOME:-}" ]]; then
        for candidate in "${ANDROID_NDK_HOME}"/toolchains/llvm/prebuilt/*/bin/llvm-readelf; do
            if [[ -x "$candidate" ]]; then
                printf '%s\n' "$candidate"
                return 0
            fi
        done
    fi
    if command -v llvm-readelf >/dev/null 2>&1; then
        command -v llvm-readelf
        return 0
    fi
    if command -v readelf >/dev/null 2>&1; then
        command -v readelf
        return 0
    fi
    return 1
}

READELF="$(find_readelf)" || die "neither llvm-readelf nor readelf found; set ANDROID_NDK_HOME or add one to PATH"
command -v unzip >/dev/null 2>&1 || die "unzip not found"
command -v python3 >/dev/null 2>&1 || die "python3 not found"

tmp_dir="$(mktemp -d)"
trap 'rm -rf "$tmp_dir"' EXIT

# Prints the smallest LOAD alignment in `readelf -lW` output as hex, or
# "none" when the file has no LOAD segment.
min_load_align() {
    python3 - "$1" <<'PY'
import sys

alignments = []
with open(sys.argv[1], encoding="utf-8", errors="replace") as handle:
    for line in handle:
        fields = line.split()
        if fields and fields[0] == "LOAD" and len(fields) >= 2:
            try:
                alignments.append(int(fields[-1], 16))
            except ValueError:
                pass
print(f"0x{min(alignments):x}" if alignments else "none")
PY
}

failed=0
checked=0

printf '%-44s %-14s %-32s %-10s %s\n' "ARCHIVE" "ABI" "LIBRARY" "MIN ALIGN" "RESULT"
printf '%-44s %-14s %-32s %-10s %s\n' "-------" "---" "-------" "---------" "------"

for archive in "$@"; do
    [[ -f "$archive" ]] || die "archive not found: $archive"
    archive_name="$(basename "$archive")"

    entries="$(unzip -Z1 "$archive")" || die "cannot list archive: $archive"
    # AAB/APK: [base/]lib/<abi>/<name>.so. AAR: jni/<abi>/<name>.so.
    libs="$(printf '%s\n' "$entries" | grep -E '(^|/)(lib|jni)/[^/]+/[^/]+\.so$' || true)"
    if [[ -z "$libs" ]]; then
        printf '%-44s %-14s %-32s %-10s %s\n' "$archive_name" "-" "-" "-" "FAIL (no shared libraries found)"
        failed=1
        continue
    fi

    archive_has_64bit=0
    while IFS= read -r entry; do
        [[ -n "$entry" ]] || continue
        abi="$(basename "$(dirname "$entry")")"
        library="$(basename "$entry")"
        case "$abi" in
            arm64-v8a|x86_64) archive_has_64bit=1 ;;
            *)
                printf '%-44s %-14s %-32s %-10s %s\n' "$archive_name" "$abi" "$library" "-" "SKIP (32-bit)"
                continue
                ;;
        esac
        so_path="${tmp_dir}/library.so"

        unzip -p "$archive" "$entry" > "$so_path" || die "cannot extract $entry from $archive"

        result="PASS"
        if ! "$READELF" -lW "$so_path" > "${tmp_dir}/program-headers.txt" 2>&1; then
            min_align="-"
            result="FAIL (readelf error)"
        else
            min_align="$(min_load_align "${tmp_dir}/program-headers.txt")"
            if [[ "$min_align" == "none" ]]; then
                result="FAIL (no LOAD segments)"
            elif (( min_align < 0x4000 )); then
                result="FAIL (below 0x4000)"
            fi
        fi
        [[ "$result" == "PASS" ]] || failed=1
        checked=$((checked + 1))
        printf '%-44s %-14s %-32s %-10s %s\n' "$archive_name" "$abi" "$library" "$min_align" "$result"
    done <<< "$libs"
    if (( archive_has_64bit == 0 )); then
        printf '%-44s %-14s %-32s %-10s %s\n' "$archive_name" "-" "-" "-" "FAIL (no 64-bit shared libraries found)"
        failed=1
    fi
done

if (( failed != 0 )); then
    printf '\nFAIL: 16 KB ELF alignment check failed.\n' >&2
    exit 1
fi
printf '\nPASS: %d shared libraries are 16 KB aligned.\n' "$checked"
