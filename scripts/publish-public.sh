#!/usr/bin/env bash
# Publishes a nightly: exports this repository's public files into the public repository as one snapshot commit,
# builds the signed APK from that snapshot, and releases it there for the app's updater. See docs/RELEASING.md.
#
#   scripts/publish-public.sh [--dry-run] [--notes "text"]
#
#   --dry-run   export, check, build, verify and commit in the local public clone; push nothing, release nothing,
#               and leave this repository's version alone
#   --notes     release notes (default: the commit subjects since the previous nightly)
#
#   VOIMATHOR_PUBLIC_DIR  the local clone of the public repository (default ~/voimathor-public, cloned when missing)
#   VOIMATHOR_KEYSTORE    the release key's properties (default ~/.config/voimathor/keystore.properties)
set -euo pipefail
cd "$(dirname "$0")/.."
source scripts/private-paths.sh

PUBLIC_REPO=azijnwater/Voimathor
PUBLIC_DIR=${VOIMATHOR_PUBLIC_DIR:-$HOME/voimathor-public}
KEYPROPS=${VOIMATHOR_KEYSTORE:-$HOME/.config/voimathor/keystore.properties}
export JAVA_HOME=${JAVA_HOME:-$HOME/tools/jdk/jdk-21.0.13.1+2}
export ANDROID_HOME=${ANDROID_HOME:-$HOME/tools/android-sdk}
BUILD_TOOLS=$(ls -d "$ANDROID_HOME"/build-tools/* 2>/dev/null | sort -V | tail -1)
LOCK=/tmp/voimathor-gradle.lock

DRY=0 NOTES=""
while [ $# -gt 0 ]; do
  case "$1" in
    --dry-run) DRY=1 ;;
    --notes) NOTES="$2"; shift ;;
    *) echo "unknown option: $1" >&2; exit 2 ;;
  esac
  shift
done

die() { echo "publish: $*" >&2; exit 1; }
say() { echo "publish: $*"; }
pub() { git -C "$PUBLIC_DIR" "$@"; }
set_version() { sed -i "s/^voimathor\.version=.*/voimathor.version=$2/" "$1"; grep -qx "voimathor.version=$2" "$1"; }

# The private repository: committed, and clean of names that must not go public.
[ -z "$(git status --porcelain)" ] || die "uncommitted changes; commit them first"
scripts/check-public.sh >/dev/null || { scripts/check-public.sh >&2 || true; die "scripts/check-public.sh failed"; }
[ -f "$KEYPROPS" ] || die "no release key at $KEYPROPS (docs/RELEASING.md)"
[ -x "$BUILD_TOOLS/apksigner" ] || die "apksigner not found under $ANDROID_HOME/build-tools"

# Each nightly is the next patch version.
CURRENT=$(sed -n 's/^voimathor\.version=//p' gradle.properties)
[[ $CURRENT =~ ^([0-9]{1,3})\.([0-9]{1,3})\.([0-9]{1,3})$ ]] || die "voimathor.version '$CURRENT' is not X.Y.Z"
PATCH=$((BASH_REMATCH[3] + 1))
((PATCH < 1000)) || die "the patch version would reach 1000; raise the minor version in gradle.properties"
VERSION="${BASH_REMATCH[1]}.${BASH_REMATCH[2]}.$PATCH"
TAG=v$VERSION

if ((!DRY)); then
  gh auth status >/dev/null 2>&1 || die "gh is not logged in: run 'gh auth login'"
  [ "$(gh repo view "$PUBLIC_REPO" --json visibility -q .visibility)" = PUBLIC ] || die "$PUBLIC_REPO is not a public repository"
  ! gh release view "$TAG" -R "$PUBLIC_REPO" >/dev/null 2>&1 || die "$TAG already exists on $PUBLIC_REPO"
  LATEST=$(gh release view -R "$PUBLIC_REPO" --json tagName -q .tagName 2>/dev/null | sed 's/^v//' || true)
  if [ -n "$LATEST" ] && [ "$(printf '%s\n%s\n' "$LATEST" "$VERSION" | sort -V | tail -1)" != "$VERSION" ]; then
    die "$VERSION is not above the latest release $LATEST; raise voimathor.version"
  fi
fi

# Notes: this repository's commit subjects since the previous nightly, without any that name a private source.
if [ -z "$NOTES" ]; then
  PREVIOUS=$(git log -1 --format=%H --grep='^Nightly [0-9]')
  if [ -n "$PREVIOUS" ]; then
    NOTES=$(git log --no-merges --format='- %s' "$PREVIOUS..HEAD" | grep -viE "$PRIVATE_NAMES" || true)
  fi
  [ -n "$NOTES" ] || NOTES="Voimathor $VERSION"
fi
! grep -qiE "$PRIVATE_NAMES" <<<"$NOTES" || die "the notes name a private source"

# The public clone, reset to what is published (dropping a dry run's commit).
[ -d "$PUBLIC_DIR/.git" ] || git clone -q "https://github.com/$PUBLIC_REPO.git" "$PUBLIC_DIR"
if pub remote get-url origin >/dev/null 2>&1; then
  pub fetch -q origin
  if pub rev-parse -q --verify origin/main >/dev/null; then pub checkout -q -f -B main origin/main; fi
fi
pub rev-parse -q --verify HEAD >/dev/null || pub symbolic-ref HEAD refs/heads/main

# Export: the committed tree minus the private paths, at the new version.
STAGE=$(mktemp -d)
trap 'rm -rf "$STAGE"' EXIT
EXCLUDES=()
for p in "${PRIVATE_PATHS[@]}"; do EXCLUDES+=(":(exclude)$p"); done
git archive --format=tar HEAD -- . "${EXCLUDES[@]}" | tar -x -C "$STAGE"
set_version "$STAGE/gradle.properties" "$VERSION" || die "could not set the version in the export"

# Nothing private, secret or built may be in the export.
for p in "${PRIVATE_PATHS[@]}"; do [ ! -e "$STAGE/$p" ] || die "the export contains $p"; done
LOCAL=$(cd "$STAGE" && find . \( -name local.properties -o -name keystore.properties -o -name '*.jks' \
  -o -name '*.keystore' -o -name '*.p12' -o -name '*.apk' -o -name '*.aab' -o -name '.env' \
  -o -type d \( -name build -o -name .gradle -o -name .cxx -o -name .kotlin -o -name .idea \) \) -print)
[ -z "$LOCAL" ] || die "the export contains local or built files: $LOCAL"
while IFS='=' read -r key value; do
  case "$key" in storePassword | keyPassword)
    [ -z "$value" ] || ! grep -rqF -- "$value" "$STAGE" || die "the export contains the release key's $key" ;;
  esac
done <"$KEYPROPS"

# Snapshot commit in the clone. Build outputs there are ignored and kept, so builds stay incremental.
rsync -a --delete --exclude=/.git --exclude=build/ --exclude=.gradle/ --exclude=.cxx/ --exclude=.kotlin/ "$STAGE/" "$PUBLIC_DIR/"
(cd "$PUBLIC_DIR" && scripts/check-public.sh >/dev/null) || die "check-public fails in the export"
pub add -A
if pub diff --cached --quiet; then
  say "the public tree already matches $VERSION"
else
  # The clone has no identity of its own; commit as this repository's author.
  pub -c user.name="$(git config user.name)" -c user.email="$(git config user.email)" commit -q -m "Voimathor $VERSION (nightly)"
fi
SNAPSHOT=$(pub rev-parse HEAD)

# The signed APK, built from the snapshot.
(cd "$PUBLIC_DIR" && flock "$LOCK" ./gradlew --no-daemon -q :app:assembleRelease -Pvoimathor.keystore="$KEYPROPS")
[ -z "$(pub status --porcelain)" ] || die "the build changed files in the public tree"
APK=$PUBLIC_DIR/app/build/outputs/apk/release/app-release.apk
[ -f "$APK" ] || die "no signed APK at $APK"
"$BUILD_TOOLS/apksigner" verify "$APK" 2>/dev/null || die "$APK does not verify"
BADGING=$("$BUILD_TOOLS/aapt2" dump badging "$APK" | sed -n '1p')
grep -q "name='fi.voima.thor'.*versionName='$VERSION'" <<<"$BADGING" || die "the APK is not fi.voima.thor $VERSION: $BADGING"
CERT=$("$BUILD_TOOLS/apksigner" verify --print-certs "$APK" 2>/dev/null | sed -n 's/^Signer #1 certificate SHA-256 digest: //p')
OUT=$PUBLIC_DIR/build/Voimathor-$VERSION.apk
mkdir -p "$(dirname "$OUT")"
cp "$APK" "$OUT"
say "built $OUT ($(wc -c <"$OUT") bytes, certificate $CERT) from snapshot $SNAPSHOT"

if ((DRY)); then
  say "dry run: would push $SNAPSHOT to $PUBLIC_REPO main, release $TAG \"Nightly $VERSION\" with these notes,"
  say "and commit \"Nightly $VERSION\" here:"
  echo "$NOTES"
  exit 0
fi

pub push -q origin HEAD:main
gh release create "$TAG" "$OUT" -R "$PUBLIC_REPO" --target "$SNAPSHOT" --title "Nightly $VERSION" --notes "$NOTES"
set_version gradle.properties "$VERSION"
git commit -q -m "Nightly $VERSION" -- gradle.properties
say "released $TAG; committed \"Nightly $VERSION\" here (push it with the rest of your work)"
