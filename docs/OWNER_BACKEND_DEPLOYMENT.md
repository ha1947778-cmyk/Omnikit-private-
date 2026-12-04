# Owner Analytics Backend Deployment Guide

## 1. Strict Owner Isolation Model
Ordinary Omnikit users never see any Owner Dashboard navigation entry, label, card, or analytics metric. Access is enforced at **three layers**:
1. **UI Layer**: `SettingsScreen` renders `owner_dashboard_entry` only when `currentUser != null && isOwnerAuthorized`.
2. **Firestore Security Rules (`firestore.rules`)**: `telemetry_events` (reads) and `owner_analytics_summary` require `isAdmin()` (`request.auth.token.email_verified == true && request.auth.token.email == 'ha1947778@gmail.com'`, or `admins/{uid}` document).
3. **HTTPS Analytics Server (`/backend/server.js`)**: Verifies `Authorization: Bearer <Firebase_ID_Token>` via `firebase-admin` and rejects non-owner callers with `403 Forbidden`.

## 2. Running the Analytics & Update Server
```bash
cd backend
npm install
cp .env.example .env
# Set OWNER_EMAIL and GOOGLE_APPLICATION_CREDENTIALS in .env
npm start
```
Place the server behind a TLS reverse proxy (Nginx, Caddy, or Cloud Run) so all traffic uses **HTTPS**.

## 3. Connecting Omnikit to Your Server (Owner Setup)
1. Sign in inside **Settings → Account & Cloud Sync** with `ha1947778@gmail.com`.
2. (Optional) Enter your HTTPS server origin in **HTTPS Telemetry Endpoint** (e.g., `https://api.yourdomain.com`).
3. Once verified by the server/Firestore rules, the **Owner Analytics Console** card appears exclusively in your signed-in Settings screen.
