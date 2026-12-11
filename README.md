# CubeCam Android

A native Android port of `cube_cam.py` built with Kotlin, Jetpack Compose, and CameraX.

## How to Get the Installable `.apk` File

### Method A: One-Click Cloud Build via GitHub (No Android Studio Needed)
1. Create a free repository on GitHub and upload all files inside this folder.
2. Open the **Actions** tab in your GitHub repository and run **Build CubeCam APK**.
3. Once finished (takes ~2 minutes), download the **`CubeCam-debug-apk`** zip from the Artifacts section, extract `app-debug.apk`, and send it directly to your Android phone via WhatsApp, Telegram, Drive, or USB.

### Method B: Build Locally with Android Studio
1. Open this `CubeCamAndroid` folder in **Android Studio** (Ladybug or newer).
2. Let Gradle sync finish automatically.
3. In the top menu, click **Build > Build Bundle(s) / APK(s) > Build APK(s)**.
4. Click **locate** in the bottom-right notification to grab `app-debug.apk` and send it to your phone.
