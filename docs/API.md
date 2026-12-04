# Omnikit API & Manifest Reference

## 1. Live Currency Rates (Frankfurter / ECB)
- **Endpoint**: `GET https://api.frankfurter.app/latest?from={BASE}`
- **Behavior**: Fetches official European Central Bank daily reference rates. Responses are serialized into DataStore so offline conversions remain available with a timestamped cache notice.

## 2. Pseudonymous Analytics Ingestion
- **Endpoint**: `POST /api/v1/analytics/events`
- **Body**:
```json
{
  "installId": "inst-550e8400-e29b-41d4-a716-446655440000",
  "eventType": "session_start",
  "appVersionCode": 1,
  "eventKey": "inst-..._session_start_2918472"
}
```
- **Allowed `eventType`**: `session_start`, `heartbeat`, `apk_download`, `tool_use`
- **Privacy**: No PII, no URLs, no filenames, no contacts, no MAC/IMEI.

## 3. Confidential Owner Analytics Endpoint
- **Endpoint**: `GET /api/v1/owner/analytics?days=30`
- **Headers**: `Authorization: Bearer <Firebase_ID_Token>`
- **Authorization**: Server verifies Firebase ID Token AND `email_verified === true && email === OWNER_EMAIL` (or `role === 'owner'`). Returns `401` or `403` for all other callers.

## 4. APK Update Manifest Schema
- **Endpoint**: `GET /api/v1/updates/manifest.json` (HTTPS required)
```json
{
  "versionCode": 2,
  "versionName": "1.1.0",
  "minimumSupportedVersion": 1,
  "packageId": "com.aistudio.omnikit.vqmzrt",
  "apkUrl": "https://releases.yourdomain.com/Omnikit-v1.1.0.apk",
  "sha256": "<64-char lowercase hex>",
  "signature": "<optional base64 RSA-SHA256 over versionCode|versionName|packageId|apkUrl|sha256>",
  "mandatory": false,
  "releaseNotes": [
    "Improved PDF compression ratios",
    "Updated Urdu localization strings"
  ]
}
```
