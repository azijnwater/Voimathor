# Sourced by check-public.sh and publish-public.sh: the one list of what stays in the private development repository.

# Directories that are never exported to the public repository.
PRIVATE_PATHS=(upstream third_party/bifrost docs/rewrite .audit)

# Names a public file, commit message or release note must not contain: the apps Voimathor took inspiration from,
# private sources, and the private directories above.
PRIVATE_NAMES='bdsa|better.?dual|stormpanda|pulse|sleep.?manager|keiretro|baggio|megingiard|bifrost|genesisofthewind|upstream/|docs/rewrite|\.audit/'

is_private_path() {
  local p
  for p in "${PRIVATE_PATHS[@]}"; do [[ "$1" == "$p"/* ]] && return 0; done
  return 1
}
