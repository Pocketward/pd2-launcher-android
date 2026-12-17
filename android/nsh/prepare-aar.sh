#!/usr/bin/env bash
set -euo pipefail

output="${1:?output AAR path}"
cache="${2:?archive cache directory}"
local_archive="${3:-}"
android_jar="${4:?Android compile SDK jar}"
java_home="${5:?build JDK directory}"
local_text_source="${PD2_NSH_TEXT_LAYOUTS_SOURCE:-}"
local_ripple_source="${PD2_NSH_RIPPLE_SOURCE:-}"
offline="${PD2_NSH_OFFLINE:-false}"
here="$(cd -- "$(dirname -- "$0")" && pwd)"
version=0.9.0
archive_url="https://github.com/longbridge/nsh/releases/download/v$version/nsh-embed-android.zip"
archive_digest=aee36e3f63a01d04aee601e3437a744e6c2cc01aa27a85eaaf7c224f50f1e818
aar_digest=e8985f29e6ec21350ab67cded56f6841544fb2479001ef098de585331e7230f0
# The v0.9.0 source used by the official AAR, licensed under Apache-2.0.
source_commit=24aaed6cad66d4456cbaae5145694dd9c1aafae0
source_url="https://raw.githubusercontent.com/longbridge/nsh/$source_commit/crates/nsh-platform-android/java/com/longbridge/nsh"
text_source_digest=7159ec00e13323c0609c11e99ed37d8772a67ad6bb6bb153c46707b3ef98c741
ripple_source_digest=188d52f176cff3aed6b43d6aac6e7ec85ee0555458df91d3ebcf07c532bc2eb0

matches() {
    local digest="$1" path="$2"
    [[ -f "$path" && "$(sha256sum < "$path")" == "$digest  -" ]]
}

mkdir -p "$cache" "$(dirname "$output")"
pending_download=""
pending_aar="$(mktemp "$output.XXXXXX")"
work=""
trap 'rm -f -- "$pending_aar" ${pending_download:+"$pending_download"}; if [[ -n "$work" ]]; then rm -rf -- "$work"; fi' EXIT

ensure_input() {
    local path="$1" override="$2" digest="$3" url="$4" name="$5"
    if matches "$digest" "$path"; then
        return
    fi
    if [[ -n "$override" ]]; then
        echo "Native Shell $name checksum mismatch: $path" >&2
        exit 1
    fi
    if [[ "$offline" == true ]]; then
        echo "Native Shell $name missing or invalid in the offline cache: $path" >&2
        exit 1
    fi
    pending_download="$(mktemp "$path.XXXXXX")"
    curl --fail --location --silent --show-error --proto '=https' --tlsv1.2 --retry 3 --connect-timeout 30 --max-time 600 \
        --output "$pending_download" "$url"
    matches "$digest" "$pending_download" || { echo "Native Shell $name download checksum mismatch" >&2; exit 1; }
    mv -f -- "$pending_download" "$path"
    pending_download=""
}

archive="${local_archive:-$cache/nsh-embed-android-$version-$archive_digest.zip}"
ensure_input "$archive" "$local_archive" "$archive_digest" "$archive_url" 'Android archive'
unzip -p "$archive" nsh-embed-android/nsh.aar > "$pending_aar"
matches "$aar_digest" "$pending_aar" || { echo 'Native Shell release AAR checksum mismatch' >&2; exit 1; }

# Replace only the Java classes affected by the typography and focus fixes.
text_source="${local_text_source:-$cache/TextLayouts-$text_source_digest.java}"
ripple_source="${local_ripple_source:-$cache/Ripple-$ripple_source_digest.java}"
ensure_input "$text_source" "$local_text_source" "$text_source_digest" "$source_url/TextLayouts.java" 'TextLayouts.java'
ensure_input "$ripple_source" "$local_ripple_source" "$ripple_source_digest" "$source_url/Ripple.java" 'Ripple.java'
work="$(mktemp -d)"
cp -- "$text_source" "$work/TextLayouts.java"
cp -- "$ripple_source" "$work/Ripple.java"
patch --batch --forward --fuzz=0 "$work/TextLayouts.java" < "$here/TextLayouts.patch"
patch --batch --forward --fuzz=0 "$work/Ripple.java" < "$here/Ripple.patch"
unzip -p "$pending_aar" classes.jar > "$work/classes.jar"
"$java_home/bin/javac" --release 17 -encoding UTF-8 -g:none -cp "$android_jar:$work/classes.jar" \
    -d "$work/classes" "$work/TextLayouts.java" "$work/Ripple.java"

class_updates=()
for name in TextLayouts 'TextLayouts$Prepared' 'TextLayouts$FontSpan' 'TextLayouts$Strut' Ripple; do
    class_updates+=(-C "$work/classes" "com/longbridge/nsh/$name.class")
done
TZ=UTC "$java_home/bin/jar" --update --date=2000-01-01T00:00:00Z --file "$work/classes.jar" "${class_updates[@]}"
TZ=UTC "$java_home/bin/jar" --update --date=2000-01-01T00:00:00Z --file "$pending_aar" -C "$work" classes.jar
mv -f -- "$pending_aar" "$output"
