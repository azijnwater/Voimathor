# Releasing and updates

Voimathor is developed in a private repository. The public repository
[azijnwater/Voimathor](https://github.com/azijnwater/Voimathor) receives only what a script produces: a snapshot of
the public source per nightly, and a GitHub release with the APK built from that snapshot. Nobody commits to the
public repository by hand. The app's updater installs from its releases (About > Updates).

## Publishing a nightly

From a clean checkout of the private repository:

```sh
scripts/publish-public.sh            # or --notes "What changed"
scripts/publish-public.sh --dry-run  # everything local: no push, no release, no version bump here
```

The script:

1. Refuses when the tree has uncommitted changes or `scripts/check-public.sh` fails.
2. Takes the next patch version: `voimathor.version` 0.1.4 in `gradle.properties` publishes 0.1.5.
3. Exports the committed tree minus the private paths listed in `scripts/private-paths.sh` (the same list
   `check-public.sh` skips), with the new version, and refuses an export that contains a local or secret file
   (`local.properties`, keystores, `keystore.properties`, the key's passwords, APKs, build outputs).
4. Syncs the export into a local clone of the public repository (`~/voimathor-public`, or `VOIMATHOR_PUBLIC_DIR`;
   cloned when missing) and commits it there as one commit, "Voimathor X.Y.Z (nightly)".
5. Builds the signed release APK in that clone, so the APK is built from exactly the published source, and checks it
   with `apksigner` and `aapt2` (package, version, signature). Gradle runs with `--no-daemon` under the shared
   `/tmp/voimathor-gradle.lock`, one build at a time.
6. Pushes the snapshot, then creates the release `vX.Y.Z` titled "Nightly X.Y.Z" with `Voimathor-X.Y.Z.apk`
   attached. The notes are the private commit subjects since the previous nightly, minus any that fail the name
   check, unless `--notes` is given.
7. Commits the version bump in the private repository as "Nightly X.Y.Z". That commit marks where the next nightly's
   notes start. Push it with the rest of your work.

A run that fails after the push can be rerun: the version is not bumped until the release exists, and the snapshot
commit is reused when the public tree already matches.

## Version numbers

`voimathor.version` in `gradle.properties` of the private repository is the source of truth; the script raises the
patch part. To start a new minor or major series, set it by hand (e.g. 0.2.0 makes the next nightly 0.2.1). The
version code is derived from it (`major * 1000000 + minor * 1000 + patch`, so 0.2.1 is 2001), so a higher version
always has a higher code; Android refuses an update with a lower one. Each part stays below 1000. Tags are `v` plus
the version (`v0.2.1`); the updater ignores releases whose tag is not `vX.Y.Z`, drafts and pre-releases, so nightlies
are normal releases.

## The release key: keep it forever

Android installs an update only when it is signed with the same key as the installed app. Lose the key and no
update installs again: the app has to be uninstalled (its settings with it) and installed fresh.

| What | Where |
|---|---|
| Keystore | `~/.config/voimathor/release.jks` |
| Passwords and alias | `~/.config/voimathor/keystore.properties` next to it |

Back up both files together somewhere off the server (a password manager or an encrypted drive). Neither is in
either repository, and `.gitignore` blocks `*.jks` and `*.keystore`. Another location works with
`VOIMATHOR_KEYSTORE=/path/keystore.properties` (script) or `-Pvoimathor.keystore=...` (Gradle).

The key is the one the debug builds were signed with until 2026-12-11 (certificate SHA-256
`57c2b176d9a8aaa387f8dc484ef1cbdc55958537fb97549f23cb1cff72f4ffe6`, CN=Android Debug), moved into its own keystore with
a new password. Keeping it means the copy already on the Thor updates without a reinstall. Every build, debug and
release, is signed with it when it is present, so ADB installs and updater installs replace each other.

To move to a new key, rotate with `apksigner rotate` and sign with the lineage (APK Signature Scheme v3.1); installed
copies then accept the new key. The updater's signature check already accepts a rotated key.

## What the updater does

- Debug builds never check, download or install; About > Updates says so. A debug build installed over ADB for
  testing stays until you replace it.
- A release build asks GitHub for the public repository's latest release when the app starts, every 15 minutes after a
  failed check, and once a day. No token is needed.
- With "Install updates automatically" on, it downloads a newer release in the background and checks the APK: size and
  SHA-256 against GitHub's digest, package name, a higher version code, and the signing key of the installed app.
- It installs only when the screen is on, Voimathor's window is closed and nothing but the launcher is open on the top
  screen (read through root). Without root it never installs on its own; Install on the About page does.
- The install is a PackageInstaller session for the app itself. With root, Voimathor is first allowed to install apps,
  so no prompt appears; otherwise Android shows its installer prompt. The app restarts, and MY_PACKAGE_REPLACED
  starts its services again.
