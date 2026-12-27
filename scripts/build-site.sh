#!/usr/bin/env bash
# Assembles the GitHub Pages site in every language: site/ and the release details, into one folder ready to upload as it is.
#
#   scripts/build-site.sh [out-dir]    (default ~/.cache/voimathor/site)
set -euo pipefail
root=$(cd "$(dirname "$0")/.." && pwd)
out=${1:-${XDG_CACHE_HOME:-$HOME/.cache}/voimathor/site}

# Only ever clear a folder this script made, or an empty one.
if [[ -e "$out" ]]; then
  if [[ -f "$out/.voimathor-site" ]] || [[ -d "$out" && -z "$(ls -A "$out")" ]]; then
    rm -rf "$out"
  else
    echo "build-site: $out exists and wasn't made by this script; pick another folder" >&2
    exit 1
  fi
fi

mkdir -p "$out"
touch "$out/.voimathor-site"
cp -R "$root/site/." "$out/"
python3 "$root/scripts/site-releases.py" "$out" ${SITE_RELEASES:+"$SITE_RELEASES"}
touch "$out/.nojekyll"
echo "build-site: $out"
