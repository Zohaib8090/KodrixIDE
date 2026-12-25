# Making a release

Pushing a version tag starts `.github/workflows/release-apk.yml`. It runs the tests, builds one
APK per architecture and a universal one, signs and checks them, installs the new version over
1.1.2 on an emulator, and leaves a **draft** on the Releases page. Only you see a draft.

## Once: the signing keys

Android only updates an app when the new APK is signed by the same key, or by a key the old one
handed over to. 1.1.2 was signed with an "Android Debug" key whose SHA-256 starts with `4E:73:AD:8E`.

1. On the computer with your keys, look for it:

   ```sh
   tools/release/find-key.sh ~/Documents/keys ~/.android
   ```

2. Give GitHub the release key, and the old key too if step 1 found it. `gh` asks for the
   passwords, so they don't end up in your shell history:

   ```sh
   base64 -w0 path/to/release.jks | gh secret set KODRIX_KEYSTORE_BASE64 -R Zohaib8090/KodrixIDE
   gh secret set KODRIX_KEYSTORE_PASSWORD -R Zohaib8090/KodrixIDE

   base64 -w0 path/to/old.keystore | gh secret set KODRIX_OLD_KEYSTORE_BASE64 -R Zohaib8090/KodrixIDE
   gh secret set KODRIX_OLD_KEYSTORE_PASSWORD -R Zohaib8090/KodrixIDE
   ```

   Never use `kodrix.jks` as the release key: it was public in this repository's history.
   A keystore must hold one key, and the key must have the same password as the keystore.

3. Keep both keys and their passwords somewhere other than this computer too. Without them no
   installed copy can ever be updated.

Without the old key the release still builds, but people have to export their projects,
uninstall 1.1.2 and install 2.0. Say so at the top of the notes.

## Every release

1. Raise `versionCode` and `versionName` in `androidApp/build.gradle.kts`.
2. Add a section for the version to `CHANGELOG.md`. It becomes the text of the release.
3. Rehearse: push the commit to a branch named `test-release-<something>`. This does everything
   below with throwaway keys and makes no draft.
4. Merge to `main`, then tag it:

   ```sh
   git tag v2.0.0 && git push origin v2.0.0
   ```

5. Install the draft's APK on a phone, then press **Publish** on the Releases page. Installed
   copies offer the update the next time they start.

The names of the APKs matter: 1.1.2 downloads the first one on the page, so `arm64-v8a` has to
stay first in the alphabet.
