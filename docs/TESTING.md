# Omnikit Testing Guide

## 1. JVM Unit & Robolectric Tests
Run all unit and Robolectric Compose/Room/Updater tests locally without an emulator:
```bash
gradle :app:testDebugUnitTest
```
Covered test suites in `app/src/test/java/com/example/`:
- `ExampleUnitTest.kt`:
  - `CalculatorEngine` arithmetic, parentheses, trig (`sin`, `cos`, `tan`), factorial (`5!`), square root, division-by-zero & blank input errors
  - `FinancialAndDateCalculators` age, future date rejection, date difference + business days, discount, inclusive/exclusive GST, loan EMI, fuel cost
  - `UnitConverterEngine` length, temperature, binary/SI data conversions
  - `MediaDownloaderEngine` URL validation, scheme rejection, TikTok/IG/Facebook classification
  - `TextToolsEngine` text statistics, whitespace/line deduplication, `camelCase`/`snake_case`
- `ExampleRobolectricTest.kt` (`@Config(sdk = [36])`):
  - Brand resource verification (`Omnikit`, `Everything. One App.`, `Made with ❤️`)
  - `SecurityUtils.sha256Hex` + RSA-SHA256 signature verification
  - `ManifestValidator` anti-downgrade, packageId verification, HTTPS enforcement, RSA signature check
  - In-memory `OmnikitDatabase` Room CRUD (downloads, favourites, usage, recent files)
  - Jetpack Compose UI assertions (`HomeScreen` branding & `"Made with ❤️"`, `SettingsScreen` verifying ordinary users never see `owner_dashboard_entry`)

## 2. Firestore Security Rules Tests
With the Firestore emulator running on `127.0.0.1:8085`:
```bash
FIRESTORE_EMULATOR_HOST="127.0.0.1:8085" node --test firestore.test.js
```
Verifies user bookmark isolation, ordinary user rejection on `owner_analytics_summary`, and verified owner read/write access.
