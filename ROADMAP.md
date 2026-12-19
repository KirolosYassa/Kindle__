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
