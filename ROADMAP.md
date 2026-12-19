# Medium2Kindle — Feature Roadmap & Backlog

All backlog items target the existing `com.medium2kindle.app` Android codebase (no AI summarization, and each article is delivered as its own clean EPUB rather than bundled into a multi-chapter book).

## Backlog Items
1. **Send History & 1-Tap Re-Send**
   * Persist a local history log (title, author, source URL, collection prefix, timestamp, delivery status, and cached `.epub` path) and display it on the home screen (or a History section) with 1-tap **Re-send** and **Open/Share EPUB** actions.
2. **Universal Web Article Support (Beyond Medium)**
   * Extend `MediumExtractor.kt` with a general reader-mode extraction fallback (inspired by Mozilla Readability: scoring `<article>`, `<main>`, `<p>` density, `og:title`, `og:image`, `meta[name="author"]`, JSON-LD) so **Substack, Dev.to, personal blogs, and long-form web articles** convert cleanly into EPUBs with covers and embedded images.
3. **EPUB Typography & Image Toggle Settings**
   * Add a **Reader Formatting** section in Settings to customize the generated `style.css` (Serif vs Sans-Serif font, line height, margins, text alignment) plus an **"Include Images"** toggle (skip downloading/embedding body images when fast text-only EPUBs are preferred, while keeping cover generation).
4. **Reading Time & Word Count Metadata**
   * Compute word count and estimated reading time (`X min read • N words`) during extraction and display it on the EPUB title block, cover subtitle, and history list.
5. **Article Queue & Offline Retry Queue**
   * Allow queuing articles (or automatically queuing shares made while offline / when SMTP fails due to temporary network loss) and processing them individually via `WorkManager` (`NetworkType.CONNECTED`) so each queued article converts and sends as its own EPUB.
6. **Direct `.epub` Export to Downloads**
   * Add an option/button to save any generated `.epub` directly into Android's `Downloads/Medium2Kindle/` folder (via `MediaStore` / Storage Access Framework) for archiving or manual USB transfer.
