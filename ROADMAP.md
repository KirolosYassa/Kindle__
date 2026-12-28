# Medium2Kindle — Feature Roadmap & Backlog

All items target the `com.medium2kindle.app` Android codebase (no AI summarization, and each article or book is delivered as its own clean individual EPUB rather than bundled into a multi-chapter book).

## Completed Features
1. **Send History & 1-Tap Re-Send** — **Completed**
   * Persistent history log (`HistoryStore.kt`) rendered on the home screen (`MainActivity.kt`) with title, author, reading time/word count, timestamp, delivery status badge, and 1-tap **Re-send**, **Share**, and **Save** actions.
2. **Universal Web Article Support (Beyond Medium)** — **Completed**
   * Extended `MediumExtractor.kt` with a Readability-inspired reader-mode fallback (scoring `<article>`, `<main>`, `<p>` density, link density, JSON-LD, OpenGraph, and author metadata) so Substack, Dev.to, personal blogs, and long-form web articles convert cleanly into EPUBs.
3. **EPUB Typography & Image Toggle Settings** — **Completed**
   * Added `ReaderSettings.kt` and a **Reader Formatting** section in `AccountSettingsActivity.kt` to customize generated `style.css` (Serif vs Sans-Serif font, line height, margins, text alignment) plus an **Include Body Images** toggle while preserving cover generation.
4. **Reading Time & Word Count Metadata** — **Completed**
   * Computed `X min read • N words` (`ArticleTextUtils`) during extraction and rendered it on the EPUB title block (`OEBPS/article.xhtml`), `800×1200` composite cover (`OEBPS/cover.jpg`), and home screen history cards.
5. **Article Queue & Offline Retry Queue** — **Completed**
   * Added `ArticleQueueStore.kt`, `ArticleQueueWorker.kt`, `SyncScheduler.scheduleQueueProcessing`, and home-screen Queue UI to support manual queuing and automatic offline/SMTP retry processing individually via `WorkManager` (`NetworkType.CONNECTED`).
6. **Direct `.epub` Export to Downloads** — **Completed**
   * Added `EpubExporter.kt` to save any generated or historical `.epub` into `Downloads/Medium2Kindle/` via `MediaStore` (with Storage Access Framework fallback on Android 7–9).
7. **Arabic/RTL EPUB Support & Local Book/PDF Dual OCR** — **Completed**
   * Auto-detects Arabic/RTL content in `EpubBuilder.kt` (`xml:lang="ar"`, `dir="rtl"`, `page-progression-direction="rtl"`, RTL CSS & cover layout).
   * Added local file import/share (`PdfBookProcessor.kt`, `LocalDocumentParser.kt`, `BookConversionWorker.kt`) for `.pdf`, `.docx`, `.txt`, `.md`, `.html`, and `.epub`.
   * Supports embedded PDF text extraction (`pdfbox-android`), **100% offline Tesseract OCR (`ara+eng`)**, and **optional Gemini Vision OCR** (verbatim transcription via locked API key in `AccountSettingsActivity.kt`).
8. **Live Conversion Tracker & Download History** — **Completed**
   * Added `TaskTrackerStore.kt` (persistent `SharedPreferences` + live `StateFlow` with `WorkManager` reconciliation), `TaskCardRenderer.kt`, and `TasksActivity.kt` (`activity_tasks.xml`) accessible from the home toolbar, drawer, and home screen tracker card.
   * Tracks every **PDF**, **local book**, **web article**, **queued retry**, and **collection sync** with individual determinate `LinearProgressIndicator` bars, percentage/page counters (`ConversionProgress`), stage labels, and per-item **Cancel**, **Retry**, **Share**, **Save**, and **Remove** actions.
   * Coordinated multi-file PDF/book `WorkManager` runs via `BookConversionWorker.conversionMutex` so queued imports execute safely one-by-one while remaining individually cancellable and retryable.
9. **Watched Collection Discovery, Diagnostics & Article List UI** — **Completed**
   * Upgraded `MediumExtractor.kt` to extract Medium list stories from `window.__APOLLO_STATE__` plus DOM card/link scanning (`[data-href]`, `[role="link"]`, `h2 a`, `/p/<id>`) using a `1080×1920` offscreen `WebView` with resumed JS timers and progressive scroll/hydration polling, plus HTTP 404 / Private / sign-in diagnostics.
   * Extended `CollectionStore.kt` with backward-compatible per-collection `articles`, `lastCheckedMillis`, `lastStatus`, and canonical Medium post-ID deduplication (`canonicalStoryKey`, `isArticleSent`, `unmarkArticlesSent`).
   * Upgraded `CollectionSyncWorker.kt` to run as a foreground `dataSync` worker, always populate discovered articles (even when Auto-Email is off), send up to 15 unsent articles directly and overflow the rest to `ArticleQueueStore`, and keep warnings/errors visible in `TaskTrackerStore`.
   * Updated `WatchedCollectionsActivity.kt` to trigger sync immediately on add, live-observe sync progress, display every discovered article with **Sent / Queued / Failed / Pending** badges, and support per-article **Send / Re-send** plus **Re-sync All**; flushed `CookieManager` cookies after Medium login in `AccountSettingsActivity.kt`.
10. **Ready-EPUB Official Metadata & Full-Bleed Cover Polisher** — **Completed**
   * Added `BookMetadataFetcher.kt` (concurrent zero-key lookup across **Goodreads**, **Apple Books / iTunes** with Arabic regional search, **Open Library**, and **Google Books** fallback with Arabic/Latin script-aware scoring and high-res cover URL upgrades).
   * Added `EpubMetadataPatcher.kt` (lossless ZIP copy preserving chapters/CSS/fonts/TOC byte-for-byte while patching EPUB 2/3 OPF `<dc:title>`, `<dc:creator>`, `<dc:language>`, RTL spine direction, `<meta name="cover">`, single `cover-image` manifest entry, and NCX `<docTitle>`).
   * Added `EpubBuilder.renderFullBleedBookCover` (`800×1200` edge-to-edge Kindle Store cover with darkened-backdrop fit for unusual aspect ratios and Medium2Kindle card cover fallback when no cover exists).
   * Wired automatic 1-tap polishing into `BookConversionWorker.kt` for `.epub` imports and added `BookMetadataDialog.kt` (`Edit Cover` on the Home Screen and 2×2 **Send History** cards via `HistoryStore.updateEntryMetadataAndFile`).
