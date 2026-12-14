# Vault

Android app that keeps private files out of the gallery and file manager. Files are encrypted inside the app and open in your usual players without an unlocked copy being written to storage.

- Unlock with a pattern of its own, your fingerprint or the master password if you forget the pattern.
- Add files with Add or by sharing them to Vault from any app. Vault can then remove the originals.
- Tap a file to open it in the default app. Hold a file to open it with another app, rename it, save a copy out or delete it.
- Locks the moment you minimize it, switch apps or turn the screen off, and hides its screen. Screenshots of it come out blank.
- Checks this repo's releases for updates.

## Building

The release key is kept on Gid's laptop in `Coding Projects\Vault\signing` and is never committed.

    VAULT_KEYSTORE=.../vault-release.jks VAULT_KS_PASS=... ./build-release.sh "What changed"

Then commit `release/` and push. The workflow publishes it as a GitHub release and the app offers it as an update.
