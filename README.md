# Running Services View and Closer

An Android utility for inspecting running apps and services and managing app activity through Shizuku.

## Install and use

Download the signed APK from [Releases](https://github.com/w-rakeeb/running-services/releases). Start [Shizuku](https://shizuku.rikka.app/guide/setup/) and grant Running Services access to use the live process list and privileged actions. The app requires Android 11 or newer.

- **Running**, **Installed**, **System**, and **Disabled** show app activity and state. Open an app to see its services and process IDs.
- **Select → Actions** applies supported controls to several apps. **Save as stop preset** keeps one editable group on the device for repeat force-stops.
- **More → Limit auto-start** force-stops an app once and restricts its background activity. Manual opening stays available. Android and other apps can still explicitly start it.
- **More → Restore previous settings** restores the background and enabled settings saved before this app changed them. Settings changed outside the app and changes made before tracking began have no saved baseline.
- **More → Notification access** opens Android Settings for apps with a notification listener. Android may restart a stopped app when a system integration needs it.

## Build on Windows

Install JDK 21, Android SDK Platform 36, and Android SDK Build Tools 36.0.0. Run the build from PowerShell with your local paths.

```powershell
.\Build.ps1 -Sdk 'C:\path\to\android-sdk' -Jdk 'C:\path\to\jdk-21'
```

The script downloads Shizuku API dependencies, runs the snapshot parser check, and writes the APK to the `release` directory. It stores its local signing key under `work`. Keep that key private. Updates to an existing installation require the same signing key.

The APK bundles [Shizuku API 13.1.5](https://github.com/RikkaApps/Shizuku-API). See the [Shizuku API license](third-party/Shizuku-API-LICENSE.txt).
