#!/usr/bin/env bash
# Fails when a file that goes public names an app Voimathor took inspiration from or a private source.
# Prints file:line for each match. Run from anywhere inside the repository.
set -euo pipefail
cd "$(git rev-parse --show-toplevel)"
source scripts/private-paths.sh

PATTERN=$PRIVATE_NAMES

# The only code allowed to name the other apps (their package IDs, for conflict detection), and the scripts that
# define the check.
SKIP='^(app/src/main/java/fi/voima/thor/core/Conflicts\.kt|scripts/check-public\.sh|scripts/private-paths\.sh)$'

# Exact lines allowed to match: the inspiration credits.
ALLOWED=(
  'README.md:- [Better Dual Screen Assistant](https://github.com/stormpanda/better-dual-screen-assistant): the bottom-screen panel'
  'README.md:- [PULSE](https://github.com/keiretrogaming/pulse): power, fan and per-game control'
  'README.md:- [SleepManager](https://github.com/Baggio94/SleepManager): what happens while the screen is off'
  'NOTICE.md:Better Dual Screen Assistant, PULSE and SleepManager inspired Voimathor. It contains none of their code.'
)

allowed() {
  local entry
  for entry in "${ALLOWED[@]}"; do [[ "$1" == "$entry" ]] && return 0; done
  return 1
}

failed=0
while IFS= read -r -d '' file; do
  is_private_path "$file" || [[ "$file" =~ $SKIP ]] && continue
  [[ -f "$file" ]] || continue
  if grep -qiE "$PATTERN" <<<"$file"; then
    echo "$file: file name"
    failed=1
  fi
  grep -Iq . "$file" || continue # binary or empty
  while IFS= read -r hit; do
    allowed "$file:${hit#*:}" && continue
    echo "$file:$hit"
    failed=1
  done < <(grep -niE "$PATTERN" "$file" || true)
done < <(git ls-files -z --cached --others --exclude-standard)

if (( failed )); then
  echo "check-public: FAILED" >&2
  exit 1
fi
echo "check-public: OK"
