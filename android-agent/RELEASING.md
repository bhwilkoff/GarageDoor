# Releasing Garage Agent

Every release of Garage Agent is a signed APK on GitHub, built by
`.github/workflows/android-release.yml` when I push a version tag. It is
not on the Play Store, and that is on purpose. Play's accessibility
policy doesn't allow automation tools, and a rejection there would put my
whole developer account at risk, along with every other app in it
(Decision 007).

## The signing key

| What | Where |
|---|---|
| Keystore (PKCS12, alias `garage-agent`) | login Keychain, `garagedoor:ANDROID_KEYSTORE_P12_1..n` (base64 in parts); `release.sh` decodes it to a temp file for the build and removes it |
| Keystore password | login Keychain, `garagedoor:ANDROID_KEYSTORE_PASSWORD` |
| CI copies | GitHub secrets `ANDROID_KEYSTORE_BASE64`, `ANDROID_KEYSTORE_PASSWORD` (`tools/secrets.sh sync-ci`) |
| Moving an old setup in | `tools/secrets.sh keychain-import-android [--delete]`; done 2026-11-22 (the old `~/.config/humanshaped/garage-agent/release.p12` is gone); `release.sh` keeps that path only as a fallback and the service `humanshaped-garage-agent-signing` |
| Certificate SHA-256 | `e8ff0012f92ad5bb7b70ddfc4d28470ca284e4c00bfca8b0a199c94771386464` |

**The key is the one thing that can't be replaced.** If it is lost, no
one can install an update: everyone would have to uninstall, reinstall,
and add the door to Apple Home again.

**Backups**: the keystore is also an identity in the login Keychain
("Garage Agent") and a file in iCloud Drive under "Human Shaped/Garage
Agent signing key". The password is only in the login Keychain, which
does not sync; keep a copy of it in the Passwords app or a password
manager. The GitHub secrets can't be read back out, so they are not a
backup.

Names only: `tools/secrets.sh list`. Values are never printed.

## Cutting a release

1. Bump `MARKETING_VERSION` and `CURRENT_PROJECT_VERSION` in
   `AppVersion.xcconfig`. The build number is Android's `versionCode`, so
   it must go up every release, or Android refuses the update.
2. Write `release-notes/<version>.md`. The first line links to that
   version's `garage-agent.apk` and to the setup steps for someone new
   (copy the last one and change the version); then what changed, in
   plain words. The release page shows it, and the workflow stops if it
   is missing or the first line lacks the link.
3. Optional: `./release.sh` builds the same signed APK locally into
   `build/release/` to try on a phone first.
4. Commit, then tag and push:

   ```
   git tag v1.1 && git push origin main v1.1
   ```

   The tag must be `v` plus `MARKETING_VERSION`, or the workflow stops.
5. The workflow builds, refuses to publish anything not signed with the
   release key, and creates the release with one file, `garage-agent.apk`
   (what the download link and QR code point to), with its SHA-256 at the
   end of the notes.

Running the workflow by hand (Actions > Android release > Run workflow)
builds and checks the APK and attaches it to the run, without publishing.

## Android developer verification

From 2027 in most countries (September 30, 2026 in Brazil, Indonesia,
Singapore, and Thailand), certified Android phones install sideloaded
apps only from registered developers. The owner's identity is verified
through Play Console (Learning is Change, Inc.), and
`org.humanshaped.garageagent` was registered with the release key on
2026-11-20 (Play Console > Android developer verification; status "In
review" until Google confirms by email). To register another package:

1. Play Console > **Android developer verification** (or the Android
   Developer Console's **Packages** page): register the package name
   `org.humanshaped.garageagent` with the certificate SHA-256 above.
2. If asked to prove ownership, the console gives a small file to put in
   the APK's assets. Add it under `app/src/main/assets/`, run
   `./release.sh`, and upload `build/release/garage-agent-<version>.apk`.

Installs through adb (`setup.sh`) are not affected.
