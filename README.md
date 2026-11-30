# Running Services

See which Android apps and services are running, stop apps individually or in groups, and manage background activity with Shizuku.

**[Download the APK](https://github.com/w-rakeeb/running-services/releases/latest/download/Running.Services.View.and.Closer.apk)** · [All releases](https://github.com/w-rakeeb/running-services/releases) · [Report an issue](https://github.com/w-rakeeb/running-services/issues/new)

![Running Services on Android showing the live app list, app controls, and a multi-app selection](docs/screenshots/showcase.png)

Full-resolution screenshots with sample apps — [Live activity](docs/screenshots/live-activity.png) · [App controls](docs/screenshots/app-controls.png) · [Bulk selection](docs/screenshots/bulk-selection.png)

## Install and set up

1. On Android 11 or newer, download and install the signed APK. If Android asks, allow your browser or file manager to install the APK.
2. Install and start [Shizuku](https://shizuku.rikka.app/guide/setup/). On supported devices, Shizuku can start through wireless debugging without root or a computer.
3. Open Running Services, tap **Connect**, and approve the Shizuku request. If Shizuku goes offline after a reboot, start it again and reopen Running Services.

## What you can do

- **Inspect activity.** Browse running, installed, system, and disabled apps. Open a row for service names and process IDs.
- **Stop apps in bulk.** Use **Select → Actions** to control multiple apps, or save an editable **Stop preset** to reuse a selection.
- **Manage background activity.** **Limit auto-start** force-stops an app once and restricts its background activity while keeping manual launch available. Android and other apps can still explicitly start it.
- **Disable or restore.** Disabled apps appear in their own tab. **Restore previous settings** returns the background and enabled settings that Running Services recorded before changing them.
- **Open Android controls.** Use app info, battery usage, or Notification access where supported. Uninstalling opens Android’s confirmation dialog.

Privileged actions require Shizuku and can vary by device. Tested on the OnePlus 8 Pro and OnePlus 15. Android may restart a stopped app when a widget, notification listener, or document provider needs it.

## Build on Windows

Install JDK 21, Android SDK Platform 36, and Android SDK Build Tools 36.0.0. Run the build from PowerShell with your local paths.

```powershell
.\Build.ps1 -Sdk 'C:\path\to\android-sdk' -Jdk 'C:\path\to\jdk-21'
```

The script downloads the Shizuku API dependencies, runs the snapshot parser check, and writes the APK to `release`. Updates to an installed copy require the same signing key. The script keeps its local key in `work`.

The APK bundles [Shizuku API 13.1.5](https://github.com/RikkaApps/Shizuku-API). See the [Shizuku API license](third-party/Shizuku-API-LICENSE.txt).
