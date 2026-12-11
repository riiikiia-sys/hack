# injector 3SBY (Android 12 / API 31+)

## 1. Place Both Target Asset Files Manually
Because both files use the same filename (`assetindexer.he7vwt9iHoUNN1uqRVcYi1A0dWw~3D`), place each one inside its dedicated subfolder:

- **تفعيل (Activate):**
  `app/src/main/assets/activate/assetindexer.he7vwt9iHoUNN1uqRVcYi1A0dWw~3D`
- **إلغاء التفعيل (Deactivate):**
  `app/src/main/assets/deactivate/assetindexer.he7vwt9iHoUNN1uqRVcYi1A0dWw~3D`

Both buttons inject into:
`/storage/emulated/0/Android/data/com.dts.freefireth/files/contentcache/Compulsory/android/gameassetbundles/avatar/assetindexer.he7vwt9iHoUNN1uqRVcYi1A0dWw~3D`
(deleting any existing file with the same name before writing the new one).

## 2. Build the Ready APK

### Option A: Android Studio (Local)
1. Open this folder in **Android Studio**.
2. Wait for Gradle Sync to finish.
3. Click **Build -> Build Bundle(s) / APK(s) -> Build APK(s)**.
4. The compiled APK will be generated at:
   `app/build/outputs/apk/debug/app-debug.apk`

### Option B: GitHub Actions (Cloud APK Build — No Android Studio Needed)
1. Upload this folder to a GitHub repository (including both files inside `app/src/main/assets/activate/` and `app/src/main/assets/deactivate/`).
2. Open the **Actions** tab -> **Build Android APK** -> **Run workflow**.
3. Download **AssetOverlayInjector-debug-apk** from the workflow artifacts.
