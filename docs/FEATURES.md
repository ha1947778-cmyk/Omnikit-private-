# Omnikit Feature Inventory

## Implemented & Verified Features

| Module | Capabilities | Technology |
|---|---|---|
| **Home & Navigation** | 5-tab navigation (`Home`, `Downloader`, `Tools`, `History`, `Settings`), Splash, search, favourites, recent tools/downloads, `"Made with ❤️"` footer | Jetpack Compose, Navigation Compose |
| **Downloader** | Direct HTTPS media download, URL validation & classification, OpenGraph/header preview, cancelable progress, SAF folder picker, Room history | OkHttp, Kotlin Coroutines, SAF |
| **PDF Toolkit** | Merge, split range, compress, images-to-PDF, PDF-to-images, rotate/reorder/extract/delete pages, page preview & count, rename, save, share | Android `PdfRenderer`, `PdfDocument`, `FileProvider` |
| **Image Studio** | Quality compression, resize, JPG/PNG/WebP conversion, crop, rotate, before/after comparison, passport photo sheet layout | `BitmapFactory` (EXIF + subsampling), Canvas |
| **Video & Audio Lab** | Video compression, video trimming, AAC `.m4a` audio extraction, file size/duration/resolution/codec metadata viewer | AndroidX Media3 Transformer, `MediaExtractor`, `MediaMuxer`, `MediaMetadataRetriever` |
| **QR Suite** | Text, URL, Wi-Fi, vCard Contact, Phone, Email QR generation + CameraX real-time QR scanning with torch control | ZXing Core `3.5.3`, CameraX |
| **Calculators & Converters** | Scientific parser, Age, Date Diff, %, Discount, GST, Loan/EMI, Fuel, Length/Weight/Temp/Time/Data converters, Live ECB Currency | Pure Kotlin Engine, Frankfurter API + Retrofit/Moshi |
| **Text & Urdu Lab** | Word/char/reading-time counter, line cleaner, case converters, Unicode stylish text, hashtags, Urdu ↔ English AI translation & captions | Pure Kotlin + Firebase AI Logic (`gemini-3.8-flash`) |
| **History & Settings** | Download/Usage/Files/Favourites tabs, retention pruning, cache clear, Light/Dark/System theme, Urdu RTL, Manual APK Updater, Legal dialogs | Room, DataStore, PackageManager |

## Platform Scope & Honest Limitations
- **Social Media Platforms (TikTok / Instagram / Facebook)**: Omnikit validates URLs and inspects publicly accessible metadata where permitted, and **does not** claim universal watermark removal or DRM circumvention.
- **Background Removal**: Excluded from release UI because no verified segmentation model is bundled; only real working tools are shipped.
- **Upcoming Modules**: Listed transparently under a dedicated *Upcoming Modules* section in Tools Hub (`CV/Resume Builder`, `OCR`, `Thumbnail Studio`, `Speed & IP Diagnostics`).
