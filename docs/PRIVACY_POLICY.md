# Omnikit Privacy Policy

1. **Local-First Processing**: Calculators, converters, PDF editing, image editing, video/audio processing, QR scanning/generation, and local history run entirely on your device. Files you select via Android's Storage Access Framework remain under your control.
2. **No Forced Accounts**: Omnikit works completely without an account. Optional Google Sign-In only synchronizes your starred tool bookmarks to your private Firebase user subtree (`/users/{uid}/bookmarks`).
3. **Optional Network Features**:
   - **Currency Converter**: Queries public ECB rates from `https://api.frankfurter.app`.
   - **AI Translation & Captions**: Sends user-submitted text explicitly when tapped to Firebase AI Logic (`gemini-3.8-flash`).
   - **Manual Updates**: Checks an HTTPS release manifest only when explicitly requested in Settings.
4. **Pseudonymous Telemetry**: Only coarse event counts (`session_start`, `tool_use`, `apk_download`) tied to a random local UUID (`installId`) are recorded. Omnikit never collects IMEI, MAC addresses, contacts, downloaded URLs, or file contents.
5. **Contact**: `ha1947778@gmail.com`
