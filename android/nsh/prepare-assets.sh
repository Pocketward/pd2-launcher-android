#!/usr/bin/env bash
set -euo pipefail

here="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
output="${1:?generated assets directory}"

mkdir -p "$output"
staging="$(mktemp -d "$output.XXXXXX")"
trap 'rm -rf -- "$staging"' EXIT

bash "$here/../../shared/nsh/build-ui.sh" "$staging/bundle"
bundle="$staging/bundle"
for asset in bundle.nshc app.json; do
    [[ -s "$bundle/$asset" ]] || { echo "Native Shell compiler did not produce $asset" >&2; exit 1; }
done
if [[ ! -f "$bundle/capabilities.json" ]]; then
    printf '{}\n' > "$bundle/capabilities.json"
fi
rm -f -- "$bundle/bundle.js" "$bundle/bundle.js.map"
rm -rf -- "$output/nsh"
mv -- "$bundle" "$output/nsh"
