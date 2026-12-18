# Medium2Kindle

Android app that receives shared Medium article links, extracts the full article content, real title, and real author using an in-app WebView, packages a clean `.epub`, and sends it to your Kindle.

## Build the APK Remotely (Free on GitHub Actions)
1. Create a new repository on GitHub (public or private).
2. Push the `Medium2Kindle` folder contents to the `main` branch.
3. Open the **Actions** tab in your GitHub repository, click the latest **Build Android APK** run, and download the **`Medium2Kindle-debug`** artifact (`.apk`).
4. Install the `.apk` on your Android phone.

## Using the App
1. Open **Medium2Kindle** once and tap **Sign in to Medium** if you read member-only articles.
2. *(Optional)* Enter your `@kindle.com` email, approved Gmail sender address, and a Gmail App Password to email `.epub` files automatically in the background. If left blank, the app hands the `.epub` directly to your installed Kindle app.
3. In the **Medium** app, tap **Share -> Medium2Kindle**.
