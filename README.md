# Vault

Android app that keeps private files out of the gallery and file manager. Files are encrypted inside the app and videos and photos play inside it without an unlocked copy being written to storage.

- Unlock with a pattern of its own, your fingerprint or the master password if you forget the pattern.
- Add files with Add or by sharing them to Vault from any app. Vault can then remove the originals.
- Videos, audio and photos open inside Vault. Swipe left or right for the next file. Other files open in another app after a warning, since Vault can't black out another app's screen.
- Share sends a copy to another app while the file stays in Vault. It's on the viewer's top bar and when you hold a file.
- Restore to its folder moves a file out of Vault and back where it came from, with its original date. When Android doesn't let apps write to that folder, it goes to a Restored folder in Pictures, Movies, Music or Download.
- Hold a file to open it in another app, rename it, save a copy out or delete it.
- Locks the moment you minimize it, switch apps or turn the screen off and pauses any video. Its preview in the recent apps list and its screenshots come out black.
- Checks this repo's releases for updates.

## Building

The release key is kept on Gid's laptop in `Coding Projects\Vault\signing` and is never committed.

    VAULT_KEYSTORE=.../vault-release.jks VAULT_KS_PASS=... ./build-release.sh "What changed"

Then commit `release/` and push. The workflow publishes it as a GitHub release and the app offers it as an update.
