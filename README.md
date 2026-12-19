# Medium2Kindle

Android app (`com.medium2kindle.app`) that converts Medium articles and watched Medium Lists/Collections into Kindle-ready `.epub` books with embedded images, composite covers, and automatic Kindle delivery.

## Implemented Features (`v1.1.2+`)
* **Share-Sheet & Direct URL Conversion:** Share any Medium article from the Medium app or browser directly to **Medium2Kindle**, or paste a URL on the home screen.
* **Full-Article WebView Extraction (`MediumExtractor.kt`):** Uses an in-app `WebView` with persistent cookies and lazy-load scrolling to extract the full article body, real title, author name, and cover thumbnail—even for member-only stories once signed in.
* **Kindle-Ready EPUB Packaging (`EpubBuilder.kt`):**
  * Downloads article images (converting WebP/PNG/JPEG into Kindle-compatible JPEGs) and embeds them offline in `OEBPS/images/`.
  * Generates an `800×1200` composite cover (`OEBPS/cover.jpg`) combining the Medium thumbnail, article title, and author name so all three appear together in Kindle's Library Grid.
  * Sets EPUB `<guide>` (`type="text"`) and `landmarks` (`bodymatter`) pointing straight to `article.xhtml` so opening a book lands directly on page 1 of the article.
* **Two Delivery Modes (`KindleSender.kt`):**
  * **Auto-Email Mode:** Sends `.epub` files silently in the background via Gmail SMTP (`smtp.gmail.com:587`) to your `@kindle.com` address.
  * **Kindle App Mode:** Hands the `.epub` directly to the installed Kindle app via `FileProvider` when Auto-Email is paused or unconfigured.
* **Protected Account Settings (`AccountSettingsActivity.kt`):**
  * Dedicated **Account Settings** screen accessed from the sidebar (`☰`).
  * Saved Kindle/Gmail/App Password credentials stay **locked and masked** by default (requiring unlock to edit and a confirmation dialog before resetting), with an **Enable Auto-Email Delivery** switch.
  * In-app Medium login (`Sign in with Email` flow) stored in persistent `CookieManager`.
* **Watched Collections Background Sync (`WatchedCollectionsActivity.kt`, `CollectionSyncWorker.kt`, `SyncScheduler.kt`, `CollectionStore.kt`):**
  * Share any Medium `/list/` URL to **Medium2Kindle** (or paste it in **Watched Collections**) to monitor it automatically.
  * `WorkManager` syncs on a configurable **4h / 8h / 12h** schedule (default `4h`), auto-fetches the real Medium List title, supports editable/blank prefixes, skips previously sent URLs, and emails new articles automatically.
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
│       │   ├── KindleSender.kt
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
