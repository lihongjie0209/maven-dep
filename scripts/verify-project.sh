#!/usr/bin/env bash
set -euo pipefail
cli=$1
project=$2
out=$3
shift 3
"$cli" export "$project" -o "$out" "$@" > "$out.online"
(
  cd "$out/repository"
  sha256sum --quiet -c ../SHA256SUMS
  if [[ -f ../offline.sha256 ]]; then sha256sum --quiet -c ../offline.sha256; fi
)
"$cli" list "$project" --offline --local-repo "$out/repository" "$@" > "$out.offline"
diff -u "$out.online" "$out.offline"
wc -l "$out.online"
