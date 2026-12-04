# Release APK Signing & In-App Update System

## 1. Persistent Release Signing Key (`my-upload-key.jks`)
1. Keep `applicationId = "com.aistudio.omnikit.vqmzrt"` fixed across all future releases so Android preserves local Room databases and DataStore preferences during upgrades.
2. Always sign every release APK and AAB with the exact same upload keystore (`my-upload-key.jks`, alias `upload`) via environment variables (never commit keystores or passwords to Git):
   ```bash
   export KEYSTORE_PATH=/path/to/my-upload-key.jks
   export STORE_PASSWORD=...
   export KEY_PASSWORD=...
   gradle :app:assembleRelease :app:bundleRelease
   ```
3. Release artifacts are generated in standard Gradle output folders:
   - Signed APK: `app/build/outputs/apk/release/app-release.apk` (publishable as `Omnikit-v<versionName>.apk`)
   - Signed App Bundle: `app/build/outputs/bundle/release/app-release.aab`

## 2. Publishing an In-App Update (Zero External Links for Users)
1. Upload the newly signed `Omnikit-v<versionName>.apk` (signed with the **exact same** `my-upload-key.jks`) to any HTTPS host.
2. Compute its SHA-256 checksum:
   ```bash
   sha256sum app/build/outputs/apk/release/app-release.apk
   ```
3. Sign in to Omnikit with the verified owner account (`ha1947778@gmail.com`), open **Account -> Owner Console**, and fill in **Publish In-App Update** (`versionCode`, `versionName`, HTTPS `apkUrl`, 64-char `sha256`, and release notes).
4. Tapping **Publish Update to Users** writes `/app_releases/latest` in Firestore.

## 3. Automatic User Notification & In-App Install Flow
1. Signed-in users automatically receive an Android notification (`Omnikit vX.Y.Z Update Ready`) and an in-app update banner on Home without copying or opening any external link.
2. Users can also tap **Settings -> Check for Updates** at any time.
3. Tapping **Update Now** inside Omnikit enforces:
   - Strict `https://` download inside Omnikit
   - Exact `packageId` match (`com.aistudio.omnikit.vqmzrt`)
   - Anti-downgrade (`remoteVersionCode > installedVersionCode`)
   - Exact SHA-256 verification and Android `PackageInfo` signing-certificate match against the installed release key
   - Direct in-app system installer launch via `FileProvider` (with graceful `ACTION_MANAGE_UNKNOWN_APP_SOURCES` permission prompt on Android 8.0+ if not yet granted).
