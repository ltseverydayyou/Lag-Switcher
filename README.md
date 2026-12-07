Build VyperiaLagSwitch.exe
==========================

Open the project folder in Visual Studio, then open:

View > Terminal

Make sure the terminal is in the project root, the same folder as:

VyperiaLagSwitch.py
VyperiaLagSwitch.spec

Install PyInstaller if needed:

RUN THIS:

```
python -m pip install pyinstaller
python -m pip install customtkinter keyboard psutil pillow
```

Build the exe from the saved spec file:

RUN THIS:

```
python -m PyInstaller --clean --noconfirm VyperiaLagSwitch.spec
```

The finished exe will be created here:

```
dist\VyperiaLagSwitch.exe
```

Notes
-----

The spec file includes:

uac_admin=True

That makes the exe request administrator privileges when it starts.

The build folder is temporary and can be deleted after building.

## Android

The repository now also includes **Vyperia Lag Switch for Android** under `android/`.

It uses Android's local `VpnService` as a packet blackhole rather than disabling Wi-Fi or mobile data. You can target the whole device or one installed app, use the same anti-timeout active/pause cycle as the desktop version, and enable a draggable floating button over games/apps.

### Android features

- Whole-system or per-app lag switching
- Draggable floating overlay button
- Anti-timeout cycle
- Reactivate-after-pause cycle
- Configurable active and pause times
- Compact overlay mode
- Overlay size, initial position, and ON/OFF colors
- Foreground notification with a quick toggle
- No root required
- Diagnostics with saved crash causes, VPN startup failures, device checks and recent events
- Copyable reports, text export and ZIP export with available Android crash/ANR traces

Android only allows one ordinary `VpnService` at a time, so the non-root build cannot run alongside another VPN app.

### Build

```bash
cd android
gradle :app:assembleRelease :app:lintRelease :app:testDebugUnitTest
```

Use JDK 17 and Gradle 8.9 with Android SDK 35. The release APK is written to `android/app/build/outputs/apk/release/app-release.apk`.

### Reporting a crash or VPN problem

Open **Diagnostics** after restarting the app, then use **Export diagnostic ZIP** and attach that file to the bug report. It includes the deepest exception, stack trace, last operation, app/device versions, VPN and overlay permission checks, recent service events, and Android process exit information when supported. Java crashes are recorded before Android handles the crash. Android 11+ exit records can also identify native crashes, ANRs, memory kills and other system stops; available native/ANR traces are included in the ZIP.

The app keeps the five most recent Java crash reports, five handled error reports, three system traces and a bounded event log. Successful retries preserve saved reports. Reports stay in the app's local, non-backed-up storage and are only shared when the user copies or exports them. Diagnostics does not collect packet contents or account credentials.

Android v1.1.1 also handles rejected VPN creation, lost VPN permission, removed target apps, floating-window display failures, and rapid tunnel replacement. Appearance changes no longer restart the VPN, and the target-app list loads in the background with a bounded cache of small icons.

Release builds currently use the configured local debug keystore. Keep that keystore stable and backed up to allow APK upgrades; a different signing key cannot update an existing installation.
