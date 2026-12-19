# Medium2Kindle

Android app (`com.medium2kindle.app`) that converts Medium articles, watched Medium Lists/Collections, and general web articles into Kindle-ready `.epub` books with embedded images, composite covers, customizable typography, offline queuing, send history, and automatic Kindle delivery.

## Implemented Features
* **Share-Sheet & Direct URL Conversion:** Share any article or Medium List from your browser or Medium app directly to **Medium2Kindle**, or paste a URL on the home screen.
* **Universal Web & Medium Extraction (`MediumExtractor.kt`):**
  * Uses an in-app `WebView` with persistent cookies and lazy-load scrolling to extract full articles—including member-only Medium stories once signed in.
  * Includes a Readability-inspired reader-mode fallback (scoring semantic `<article>` / `<main>` / `<p>` density, JSON-LD, OpenGraph, and author metadata) so **Substack, Dev.to, personal blogs, and long-form web articles** convert cleanly into EPUBs.
  * Computes word count and estimated reading time (`X min read • N words`) via `ArticleTextUtils`.
* **Kindle-Ready EPUB Packaging (`EpubBuilder.kt`):**
  * Downloads article images (converting WebP/PNG/JPEG into Kindle-compatible JPEGs) and embeds them offline in `OEBPS/images/`.
  * Generates an `800×1200` composite cover (`OEBPS/cover.jpg`) combining the thumbnail, title, author, and reading time/word count subtitle for Kindle's Library Grid.
  * Displays title, author, reading time/word count, and source URL in the EPUB header block, and sets `<guide>` (`type="text"`) and `landmarks` (`bodymatter`) pointing straight to `article.xhtml`.
* **EPUB Typography & Image Toggle (`ReaderSettings.kt`, `AccountSettingsActivity.kt`):**
  * Dedicated **Reader Formatting** section to customize generated `style.css` (Serif vs Sans-Serif font, line height, page margins, and left/justified alignment).
  * **Include Body Images** toggle to skip downloading/embedding inline body images for faster text-only EPUBs while still generating covers.
* **Two Delivery Modes (`KindleSender.kt`):**
  * **Auto-Email Mode:** Sends `.epub` files silently in the background via Gmail SMTP (`smtp.gmail.com:587`) to your `@kindle.com` address.
  * **Kindle App Mode:** Hands the `.epub` directly to the installed Kindle app via `FileProvider` when Auto-Email is paused or unconfigured.
* **Send History & 1-Tap Re-Send (`HistoryStore.kt`):**
  * Persists recent converted articles (title, author, reading time & word count, timestamp, delivery status, and cached `.epub`) directly on the home screen with 1-tap **Re-send**, **Share**, and **Save** actions.
* **Article Queue & Offline Retry Queue (`ArticleQueueStore.kt`, `ArticleQueueWorker.kt`, `SyncScheduler.kt`):**
  * Queue articles manually from the home screen or automatically capture offline / failed network deliveries.
  * `WorkManager` (`NetworkType.CONNECTED`) processes each queued article individually in the background into its own standalone EPUB once connectivity is available.
* **Direct `.epub` Export to Downloads (`EpubExporter.kt`):**
  * Export any generated or historical `.epub` into `Downloads/Medium2Kindle/` via `MediaStore` (with Storage Access Framework fallback on Android 7–9).
* **Protected Account Settings (`AccountSettingsActivity.kt`):**
  * Saved Kindle/Gmail/App Password credentials stay **locked and masked** by default (requiring unlock to edit and a confirmation dialog before resetting), with an **Enable Auto-Email Delivery** switch and in-app Medium login stored in persistent `CookieManager`.
* **Watched Collections Background Sync (`WatchedCollectionsActivity.kt`, `CollectionSyncWorker.kt`, `SyncScheduler.kt`, `CollectionStore.kt`):**
  * Share any Medium `/list/` URL to **Medium2Kindle** (or paste it in **Watched Collections**) to monitor it automatically on a configurable **4h / 8h / 12h** schedule.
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
