# Analytics Metric Definitions

To prevent confusion between installations, active devices, and accounts, Omnikit defines every owner metric strictly:

1. **Active Users (Last 24 Hours)**:
   Count of distinct pseudonymous `installId` values that emitted at least one `session_start`, `heartbeat`, or `tool_use` event in the trailing 24-hour window.
2. **Active Users (Last 30 Days)**:
   Count of distinct pseudonymous `installId` values active in the trailing 30-day window.
3. **Total Installations**:
   Total distinct `installId` values ever recorded. **Note**: Because Omnikit works without sign-in, an installation represents an app install instance—not a registered Google account—and uninstall/reinstall cycles generate a fresh UUID.
4. **Total APK Downloads**:
   Count of `apk_download` events emitted after the in-app manual updater completes SHA-256 and certificate verification, or served by your distribution endpoint.
5. **Total In-App Media Downloads**:
   Aggregate count of completed downloads tracked by the Media Downloader summary counter (`media_download_counters`), distinct from APK binary downloads.
