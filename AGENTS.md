# AGENTS.md — Medium2Kindle Engineering Guide

Model-agnostic repository guide for any AI coding agent or contributor working in `Medium2Kindle`.

## 1. Product Rules & Scope
- **Package / App ID:** `com.medium2kindle.app` (single-module Android app in `Medium2Kindle/app`).
- **No AI Summarization:** Never summarize, rewrite, or abridge articles or books. Gemini Vision OCR (`GeminiVisionOcr.kt`) must perform **verbatim transcription only**.
- **Individual EPUB Delivery:** Every article, imported document, or PDF is built and delivered as its own individual `.epub` file (never bundled into multi-article digests).
- **Zero Desktop Dependency:** All extraction, OCR, EPUB packaging, and SMTP/Kindle-app delivery happen 100% on-device.

## 2. Build, SDK & CI Environment
- **Toolchain:**
  - Android Gradle Plugin `8.5.2`, Kotlin `1.9.24` (`build.gradle.kts`)
  - `compileSdk = 34`, `minSdk = 24`, `targetSdk = 34`, JVM target `17` (`app/build.gradle.kts`)
  - `android.nonTransitiveRClass=true` (`gradle.properties`)
- **CI / Releases:** `.github/workflows/build-apk.yml` builds `gradle assembleDebug --no-daemon` on `ubuntu-latest` (JDK 17, Gradle 8.7), signed with `app/debug.keystore`, and publishes `v1.0.<GITHUB_RUN_NUMBER>` GitHub Releases (consumed by Obtainium).
- **Local Verification Note:** Check whether `gradle` and `ANDROID_HOME` / Android SDK are installed before attempting local builds. If absent, validate XML well-formedness across `app/src/main` and perform careful static verification of Kotlin symbols, imports, and resource IDs.
- **Dependencies:** Declared in `app/build.gradle.kts` (`core-ktx`, `appcompat`, `material:1.12.0`, `constraintlayout`, `drawerlayout`, `work-runtime-ktx`, `lifecycle-runtime-ktx`, `kotlinx-coroutines-android`, `android-mail`, `android-activation`, `tesseract4android-openmp`, `pdfbox-android`). Do **not** use undeclared transitive libraries (for example, `androidx.recyclerview.widget.RecyclerView` is not in `compileClasspath` unless explicitly added).

## 3. Architecture & File Map (`app/src/main/java/com/medium2kindle/app/`)

### Activities & UI
- `MainActivity.kt` (`res/layout/activity_main.xml`): Home screen, URL/share-intent receiver, PDF mode picker, direct article conversion, live `tasksCard` (active/pending/failed/recent tasks), `SEND HISTORY` list, and navigation drawer.
- `TasksActivity.kt` (`res/layout/activity_tasks.xml`): Dedicated browser-style **Tasks & Download History** view with `All / Active / Done / Failed` filters, `Run Queue`, and `Clear Finished`.
- `TaskCardRenderer.kt`: Shared view-holder renderer that creates and updates task cards in-place by `task.id` tag using Material `LinearProgressIndicator` (`R.id.tag_task_holder` in `res/values/ids.xml`).
- `AccountSettingsActivity.kt` (`res/layout/activity_account_settings.xml`): Kindle/Gmail SMTP credentials (locked/masked by default), in-app Medium `WebView` login, **Reader Formatting**, and **PDF & Book OCR** settings (locked/masked Gemini API key).
- `BookMetadataDialog.kt`: Material 3 search/override dialog for manually searching book catalogs, previewing covers, editing official title/author, and re-patching/re-sending an existing `.epub`.
- `WatchedCollectionsActivity.kt` (`res/layout/activity_watched_collections.xml`): Manage watched Medium `/list/` URLs, 4h/8h/12h sync schedule, live sync progress (`TaskTrackerStore.observeTasks`), discovered per-collection article list (`Sent / Queued / Failed / Pending`), per-article `Send / Re-send`, and `Re-sync All`.

### Extraction, OCR & EPUB Pipeline
- `MediumExtractor.kt`: `WebView`-based extractor (with persistent `CookieManager`, shared `USER_AGENT`, `1080×1920` offscreen `prepareOffscreenWebView` with resumed timers, `window.__APOLLO_STATE__` + `[data-href]`/`[role="link"]` progressive-poll list extraction, Private/404 diagnosis, Readability-inspired fallback for arbitrary web articles) + `ArticleTextUtils` (word count, reading time, Arabic/RTL detection).
- `PdfBookProcessor.kt`: PDF inspection (`hasUsableEmbeddedText`), cover rendering (`renderFirstPageCover`), embedded text extraction (`pdfbox-android`), offline Tesseract OCR, Gemini Vision OCR fallback, and `ConversionProgress` callback model.
- `TessDataManager.kt`: Downloads `ara.traineddata` / `eng.traineddata` (`tessdata_fast`) once into `filesDir/tesseract/tessdata/` with byte-level `ConversionProgress` updates.
- `GeminiVisionOcr.kt`: Batch (`3` pages) REST calls to `generativelanguage.googleapis.com` with exponential backoff and `VisionOcrException`.
- `LocalDocumentParser.kt`: Parses `.docx` (`word/document.xml` pull-parser), `.html`/`.htm`, `.txt`, and `.md` into clean XHTML.
- `BookMetadataFetcher.kt`: Concurrent zero-key book metadata & high-res cover lookup across Goodreads AutoComplete (Arabic + English), Apple Books / iTunes (`900x900bb.jpg`), Open Library, and Google Books fallback with script-aware scoring and `/nophoto/` filtering.
- `EpubMetadataPatcher.kt`: Lossless EPUB 2/3 metadata & cover patcher (`inspectEpub`, `patchEpub`, `patchOpfXml`) that streams all chapter XHTML/CSS/font/image entries byte-for-byte while updating OPF title/creator/cover/RTL attributes and NCX `docTitle`.
- `EpubBuilder.kt`: Packages EPUB 3 (`mimetype`, `container.xml`, `style.css`, `article.xhtml`, `nav.xhtml`, `toc.ncx`, `content.opf`, `cover.jpg`, `images/`), with full Arabic/RTL support, `ReaderSettings` styling, and `internal` cover helpers (`renderFullBleedBookCover`, `renderCompositeCover`, `downloadAsKindleJpeg`).
- `EpubExporter.kt`: Exports `.epub` to `Downloads/Medium2Kindle/` via `MediaStore` (API 29+) or Storage Access Framework fallback (API 24–28).
- `KindleSender.kt`: Sends files via Gmail SMTP (`sendViaSmtp`, `sendFileViaSmtp`) or Android share intents (`shareToKindleApp`, `shareEpubChooser`) using `FileProvider`.

### Background Workers & Persistent Stores
- `SyncScheduler.kt`: Schedules `CollectionSyncWorker` (periodic & immediate), `ArticleQueueWorker` (`NetworkType.CONNECTED`), and `BookConversionWorker`.
- `BookConversionWorker.kt`: Foreground `CoroutineWorker` (`FOREGROUND_SERVICE_DATA_SYNC`) polishing imported `.epub` books losslessly with official title/author/cover (`BookMetadataFetcher` + `EpubMetadataPatcher`) and converting local PDFs/books to EPUB; emits `TaskTrackerStore` and foreground notification progress.
- `ArticleQueueWorker.kt`: Processes `ArticleQueueStore` items sequentially (`WorkManager`), updating `TaskTrackerStore` and `HistoryStore`.
- `CollectionSyncWorker.kt`: Foreground `CoroutineWorker` (`FOREGROUND_SERVICE_DATA_SYNC`, notification channel `collection_sync_channel`) that discovers watched Medium list articles (even if Auto-Email is paused), stores them with Private/404 diagnostics, sends up to 15 unsent items directly and overflows remaining items to `ArticleQueueStore`, and keeps sync errors/warnings visible in `TaskTrackerStore`.
- `TaskTrackerStore.kt`: Unified persistent task/download store (`SharedPreferences` + `StateFlow`) tracking `PDF`, `BOOK`, `ARTICLE`, and `COLLECTION` tasks across `PENDING`, `RUNNING`, `COMPLETED`, `FAILED`, and `CANCELLED` states; handles `cancelTask`, `retryTask`, and `reconcileWithWorkManager`.
- `ArticleQueueStore.kt`: Persistent queue for background/offline retry articles (`MAX_AUTO_RETRIES = 3`).
- `HistoryStore.kt`: Persistent send history (max `50` entries) with orphan EPUB file cleanup under `filesDir/epubs/`.
- `CollectionStore.kt`, `ReaderSettings.kt`, `OcrSettings.kt`: Persistent settings and watched list stores (`CollectionStore` persists backward-compatible `articles`, `lastCheckedMillis`, and `lastStatus` per collection and deduplicates via canonical Medium post IDs).

## 4. Persistence Schema (`SharedPreferences` `"m2k_prefs"`)
Do **not** rename or break backward compatibility of existing keys without migration (Obtainium preserves app data across APK updates):
- Credentials & mode: `kindleEmail`, `senderEmail`, `appPassword`, `autoEmailEnabled`
- Reader formatting (`ReaderSettings`): `reader_font_family`, `reader_line_height`, `reader_margin_em`, `reader_text_align`, `reader_include_images`
- OCR (`OcrSettings`): `vision_ocr_enabled`, `gemini_api_key`, `gemini_ocr_model`, `tesseract_ocr_langs`
- Collections (`CollectionStore`): `watched_collections`, `sent_article_urls`, `sync_interval_hours`, `last_sync_status`
- Stores: `send_history` (`HistoryStore`), `article_queue` (`ArticleQueueStore`), `conversion_tasks` (`TaskTrackerStore`)
- App internal storage directories:
  - `filesDir/epubs/<8-char-id>/<title>.epub` — built EPUBs (managed/cleaned by `HistoryStore`)
  - `filesDir/imports/` — temporary imported files for `BookConversionWorker` (deleted on success/cancel, or kept on failure until retried/removed/cleared via `TaskTrackerStore`)
  - `filesDir/tesseract/tessdata/` — cached Tesseract `.traineddata` models
  - `cacheDir/pdf_covers/` — temporary rendered PDF page-1 cover JPEGs

## 5. Critical Engineering Invariants & Pitfalls
1. **EPUB `mimetype` Entry:** In both `EpubBuilder.kt` and `EpubMetadataPatcher.kt`, `"mimetype"` MUST be the first entry in `ZipOutputStream` and MUST use `ZipEntry.STORED` with explicit `size`, `compressedSize`, and `crc`.
8. **Lossless EPUB 2/3 Cover Patching:** In `EpubMetadataPatcher.kt`, never rewrite chapter XHTML/CSS/images. Strip any existing `cover-image` token from manifest items so EPUB 3 never gets duplicate `cover-image` properties, and only emit `properties="cover-image"` when `<package>` has `version="3.x"` (always emit `<meta name="cover" content="m2k-cover-image"/>` in `<metadata>`).
2. **Material `LinearProgressIndicator` Mode:** In `TaskCardRenderer.kt`, keep `isIndeterminate = false` (`max = 100`) and update with `setProgressCompat(value, true)`. Never toggle `isIndeterminate` on a visible `LinearProgressIndicator` (Material `BaseProgressIndicator` throws `IllegalStateException`).
3. **ScrollView + Dynamic Lists:** `activity_main.xml` and `activity_tasks.xml` use `ScrollView` + `LinearLayout` (with view reuse by `task.id` tag in `TaskCardRenderer.kt`). Do not nest `RecyclerView` inside `ScrollView` or import `androidx.recyclerview` without adding it to `app/build.gradle.kts`.
4. **Independent Book Work + Mutex:** `SyncScheduler.enqueueBookConversion` enqueues independent `OneTimeWorkRequest`s (NOT `ExistingWorkPolicy.APPEND_OR_REPLACE`) while `BookConversionWorker` serializes OCR execution using `conversionMutex`. This prevents cancelling one PDF from cascade-cancelling other queued PDFs in `WorkManager`.
5. **Single `hiddenWebView` Serialization:** `MainActivity` shares one offscreen `WebView`; guard `MediumExtractor.extract(webView, url)` with `webViewExtractMutex` so concurrent clicks do not corrupt page loads.
6. **Foreground Service & Notifications:** `BookConversionWorker` uses `ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC` (`AndroidManifest.xml` declares `SystemForegroundService` with `foregroundServiceType="dataSync"`). Wrap `setForeground` safely for Android 12+/14 background restrictions.
7. **Light & Dark Theme Parity:** Always support both `res/values/colors.xml` and `res/values-night/colors.xml` when adding UI colors.

## 6. Keeping Docs in Sync
Whenever you add or rename files, workers, settings keys, or user-facing features, update:
- `README.md` (features & project tree)
- `ROADMAP.md` (completed items)
- `AGENTS.md` (architecture map, persistence keys, and invariants)
