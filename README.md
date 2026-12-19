# Medium2Kindle

Android app (`com.medium2kindle.app`) that converts Medium articles, watched Medium Lists, general web articles, and local books/PDFs (with Arabic & English OCR and RTL EPUB support) into Kindle-ready `.epub` books.

## Implemented Features
* **Share-Sheet & Direct URL Conversion:** Share any article or Medium List from your browser or Medium app directly to **Medium2Kindle**, or paste a URL on the home screen.
* **Universal Web & Medium Extraction (`MediumExtractor.kt`):**
  * Uses an in-app `WebView` with persistent cookies and lazy-load scrolling to extract full articles—including member-only Medium stories once signed in.
  * Includes a Readability-inspired reader-mode fallback (scoring `<article>`, `<main>`, `<p>` density, JSON-LD, OpenGraph, and author metadata) so **Substack, Dev.to, personal blogs, and long-form web articles** convert cleanly into EPUBs.
  * Computes word count and estimated reading time (`X min read • N words`) via `ArticleTextUtils` and detects Arabic/RTL content.
* **Local Book & PDF Importer with Dual Arabic/English OCR (`PdfBookProcessor.kt`, `LocalDocumentParser.kt`, `BookConversionWorker.kt`):**
  * Import or share `.pdf`, `.docx`, `.txt`, `.md`, `.html`, or `.epub` files directly on your phone (no desktop required).
  * **Smart PDF Pipeline:** Extracts embedded text directly when available (`pdfbox-android`), renders page 1 into the Kindle cover thumbnail, and runs OCR automatically on scanned PDFs in a foreground `WorkManager` job with live progress notifications:
    * **Option 1 — 100% Offline On-Device OCR (`TessDataManager.kt`):** Uses `Tesseract4Android` (`ara+eng`, `ara`, or `eng`) downloading compact `tessdata_fast` models once to app storage.
    * **Option 2 — Optional Gemini Vision OCR (`GeminiVisionOcr.kt`, `OcrSettings.kt`):** Uses a user-provided Gemini API key (stored locked/masked in Settings; \$0 Free Tier at `aistudio.google.com`) for verbatim multi-page transcription with automatic fallback to offline Tesseract.
  * **Raw PDF Option:** Email any `.pdf` straight to your `@kindle.com` address in 1 tap.
* **Arabic & RTL EPUB Packaging (`EpubBuilder.kt`):**
  * Auto-detects Arabic/RTL content and sets `xml:lang="ar"`, `dir="rtl"`, right-aligned CSS, and `<spine page-progression-direction="rtl">` so Kindle flips pages right-to-left.
  * Downloads article images (converting WebP/PNG/JPEG into Kindle-compatible JPEGs) and embeds them offline in `OEBPS/images/`.
  * Generates an `800×1200` composite cover (`OEBPS/cover.jpg`) combining the thumbnail/PDF page 1, title, author, and reading stats, and sets `<guide>` / `landmarks` to open straight to page 1.
* **EPUB Typography & Image Toggle (`ReaderSettings.kt`, `AccountSettingsActivity.kt`):**
  * Dedicated **Reader Formatting** section to customize generated `style.css` (Serif vs Sans-Serif font, line height, margins, text alignment) plus an **Include Body Images** toggle while keeping cover generation.
* **Two Delivery Modes (`KindleSender.kt`):**
  * **Auto-Email Mode:** Sends `.epub` (or `.pdf`) files silently in the background via Gmail SMTP (`smtp.gmail.com:587`) to your `@kindle.com` address.
  * **Kindle App Mode:** Hands `.epub` files directly to the installed Kindle app via `FileProvider` when Auto-Email is paused or unconfigured.
* **Send History & 1-Tap Re-Send (`HistoryStore.kt`):**
  * Persists recent converted articles and books on the home screen with title, author, reading time/word count, timestamp, delivery status badge, and 1-tap **Re-send**, **Share**, and **Save** actions.
* **Article Queue & Offline Retry Queue (`ArticleQueueStore.kt`, `ArticleQueueWorker.kt`, `SyncScheduler.kt`):**
  * Queue articles manually or auto-capture offline/failed deliveries and process each one individually via `WorkManager` (`NetworkType.CONNECTED`).
* **Direct `.epub` Export to Downloads (`EpubExporter.kt`):**
  * Save any generated or historical `.epub` into `Downloads/Medium2Kindle/` via `MediaStore` (with Storage Access Framework fallback on Android 7–9).
* **Protected Account & OCR Settings (`AccountSettingsActivity.kt`):**
  * Saved Kindle/Gmail credentials and Gemini Vision API key stay **locked and masked** by default (requiring unlock to edit and confirmation before resetting), alongside in-app Medium login (`CookieManager`).
* **Watched Collections Background Sync (`WatchedCollectionsActivity.kt`, `CollectionSyncWorker.kt`, `CollectionStore.kt`):**
  * Monitor Medium `/list/` URLs on a **4h / 8h / 12h** schedule.
* **Material 3 Light & Dark UI:** Dedicated Light (`values/colors.xml`) and Dark (`values-night/colors.xml`) high-contrast palettes.
* **Automated Cloud Builds & Updates:** GitHub Actions (`.github/workflows/build-apk.yml`) signs every build with `app/debug.keystore` and publishes versioned APKs to GitHub Releases for 1-tap updates via **Obtainium**.

## Project Structure
```text
Medium2Kindle/
├── .github/workflows/build-apk.yml
├── app/
│   ├── build.gradle.kts
│   ├── debug.keystore
│   └── src/main/
│       ├── AndroidManifest.xml
│       ├── java/com/medium2kindle/app/
│       │   ├── MainActivity.kt
│       │   ├── AccountSettingsActivity.kt
│       │   ├── WatchedCollectionsActivity.kt
│       │   ├── MediumExtractor.kt
│       │   ├── EpubBuilder.kt
│       │   ├── EpubExporter.kt
│       │   ├── KindleSender.kt
│       │   ├── ReaderSettings.kt
│       │   ├── OcrSettings.kt
│       │   ├── TessDataManager.kt
│       │   ├── GeminiVisionOcr.kt
│       │   ├── PdfBookProcessor.kt
│       │   ├── LocalDocumentParser.kt
│       │   ├── BookConversionWorker.kt
│       │   ├── HistoryStore.kt
│       │   ├── ArticleQueueStore.kt
│       │   ├── ArticleQueueWorker.kt
│       │   ├── CollectionStore.kt
│       │   ├── CollectionSyncWorker.kt
│       │   └── SyncScheduler.kt
│       └── res/
│           ├── drawable/
│           ├── layout/
│           ├── mipmap-anydpi/ & mipmap-anydpi-v26/
│           ├── values/ & values-night/
│           └── xml/
├── README.md
└── ROADMAP.md
```

## Build & Update Workflow
1. Push changes to `main` on `https://github.com/KirolosYassa/Kindle__.git`.
2. GitHub Actions compiles `app-debug.apk` signed with `app/debug.keystore` and publishes a new GitHub Release (`v1.0.<run_number>`).
3. **Obtainium** (`https://github.com/KirolosYassa/Kindle__`) detects the new release and updates the app in place while preserving saved settings and login cookies.
