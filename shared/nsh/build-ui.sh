#!/usr/bin/env bash
set -euo pipefail

if [[ ${1:-} == --source ]]; then
  source_directory=${2:-}
  if [[ $source_directory != /* || ! -f $source_directory/nsh.json ]]; then
    echo "Specify an absolute Native Shell source directory containing nsh.json." >&2
    exit 2
  fi
  shift 2
else
  source_directory=$(cd "$(dirname "${BASH_SOURCE[0]}")/../launcher-ui" && pwd)
fi

if [[ $# -ne 1 || ( $1 != /* && $1 != --test ) ]]; then
  echo "usage: $0 [--source <absolute-source-directory>] (<absolute-output-directory> | --test)" >&2
  exit 2
fi

nsh_version=0.9.0
case $(uname -s):$(uname -m) in
  Linux:x86_64)
    archive_name=nsh-linux-x86_64.tar.gz
    archive_sha256=d6fd87bed647299bafbe81da9b1f5d65a035e4c8af420a237c285cbd632cd200
    ;;
  Linux:aarch64)
    archive_name=nsh-linux-arm64.tar.gz
    archive_sha256=5b9b3d87e7d710413bea63b3a50f16906da379d2f5180a9031a9e422ae5445a0
    ;;
  *)
    echo "The launcher UI compiler runs on x86-64 or ARM64 Linux." >&2
    exit 1
    ;;
esac

work=$(mktemp -d)
trap 'rm -rf -- "$work"' EXIT

verify_archive() {
  local checksum
  checksum=$(sha256sum < "$1") || return
  [[ ${checksum%% *} == "$archive_sha256" ]]
}

extract_cli() {
  tar -xzf "$1" -C "$work" nsh/bin/nsh nsh/LICENSE-APACHE
}

if [[ -n ${PD2_NSH_CLI_ARCHIVE:-} ]]; then
  archive=$PD2_NSH_CLI_ARCHIVE
  if ! verify_archive "$archive"; then
    echo "Invalid Native Shell CLI archive: $archive" >&2
    exit 1
  fi
  extract_cli "$archive"
else
  cache=${PD2_NSH_CLI_CACHE:-${XDG_CACHE_HOME:-${HOME:?HOME is required}/.cache}/pd2launcher/nsh-cli}
  archive="$cache/$nsh_version/$archive_name"
  mkdir -p -- "$(dirname "$archive")"
  (
    flock 9
    if [[ ! -f $archive ]] || ! verify_archive "$archive"; then
      curl --fail --silent --show-error --location --proto '=https' --tlsv1.2 \
        --retry 3 --connect-timeout 15 --max-time 300 --output "$work/$archive_name" \
        "https://github.com/longbridge/nsh/releases/download/v$nsh_version/$archive_name"
      if ! verify_archive "$work/$archive_name"; then
        echo "Native Shell CLI download failed its SHA-256 check." >&2
        exit 1
      fi
      mv -- "$work/$archive_name" "$archive"
    fi
    extract_cli "$archive"
  ) 9>"$archive.lock"
fi

cli="$work/nsh/bin/nsh"
if ! "$cli" --version >/dev/null; then
  echo "Could not start the Native Shell CLI. Use Linux with glibc 2.39 or later to rebuild the UI." >&2
  exit 1
fi

cd "$source_directory"
if [[ $1 == --test ]]; then
  "$cli" test --release
else
  "$cli" build --release --out "$1" .
  install -m 0644 "$work/nsh/LICENSE-APACHE" "$1/LICENSE-APACHE"
fi
