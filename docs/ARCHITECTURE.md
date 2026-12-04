# Omnikit Architecture

## Architectural Pattern
Omnikit uses **MVVM + Repository + Modular Feature Engines** inside a clean single-module Android architecture:

- **Application & Dependency Container (`OmnikitApplication`, `di/OmnikitContainer.kt`)**:
  Provides lazy, lifecycle-safe singletons for Room (`OmnikitDatabase`), DataStore (`UserPreferencesRepository`), Retrofit/OkHttp (`NetworkClients`), Firebase (`FirebaseFirestore` bound to `R.string.firestore_database_id`, `FirebaseAuth`), `AnalyticsTracker`, `OwnerRepository`, and `ApkUpdateManager`.
- **UI Layer (`features/*`, `ui/*`, `navigation/OmnikitNavigation.kt`)**:
  Built 100% in Jetpack Compose + Material 3 with responsive `BoxWithConstraints` (`NavigationBar` on compact phones, `NavigationRail` on >=600dp tablets/foldables) and full English LTR + Urdu RTL (`LocalLayoutDirection` + `values-ur/strings.xml`).
- **Persistence Layer**:
  - **Room (`core/database/`)**: Stores downloads, tool usage logs, pinned favourites, recent processed files, and search history across app updates.
  - **DataStore (`core/preferences/`)**: Stores theme mode, language, SAF tree URI, retention period, cached ECB rates, pseudonymous `installId`, and optional manifest/backend URLs.
  - **Cloud Sync (Optional)**: Google Sign-In via Jetpack `CredentialManager` (`GetSignInWithGoogleOption`) syncs user bookmarks to `/users/{userId}/bookmarks/{bookmarkId}` under zero-trust Firestore Security Rules.
- **Security & Privacy Boundaries**:
  - Firebase App Check (`configureAppCheck` in `MainActivity.onCreate` before `setContent`) protects Firebase backend endpoints.
  - Owner Analytics Console UI & routes are rendered and mounted **only** when `currentUser != null && isOwnerAuthorized` (server-verified by Firestore `isAdmin()` rules / backend ID-token verification).
  - Manual APK updates validate HTTPS, package ID, version anti-downgrade, SHA-256 digest, signing certificate digest match, and optional RSA-SHA256 manifest signature before invoking `Intent.ACTION_VIEW` with `FileProvider`.
