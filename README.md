# Deskflow Wi-Fi for Android

This fork of [ITESaurabh’s Deskflow Droid v1.0.0](https://github.com/ITESaurabh/deskflow-droid/tree/v1.0.0)
lets you use your desktop mouse and keyboard on your phone over Wi-Fi while mobile data stays on.
Modified by satosamo on 2026-12-17.

On Android 17, the app requests local network access when you connect. Each connection attempt
resolves the server address and opens the socket on Wi-Fi, even when Android prefers cellular
data. The client waits for Wi-Fi if it disconnects. It selects a non-VPN network, so use it
only on a trusted LAN where direct connections are allowed.

The Wi-Fi app installs alongside Deskflow Droid under `com.itesaurabh.deskflowclient.wifi`.
It has its own settings and certificate. Disconnect the other client first if both use the same
screen name.

<div align="center">

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/logo-dark.svg">
  <img src="docs/logo-light.svg" alt="Deskflow Droid" width="420">
</picture>

**An unofficial third-party client. Not affiliated with, endorsed by, or supported by the Deskflow
project or Symless.**

</div>

## Requirements

- Android 11 (API 30) or newer
- A [Deskflow](https://github.com/deskflow/deskflow) server on the same LAN as the phone
- The client speaks the Synergy 1.6 protocol. Barrier and Synergy 1.8 servers may also work.

## Setup

1. Add a screen named `Deskflow-Android` to the desktop server layout. Place it next to your desktop screen.
2. Connect the phone to Wi-Fi. Enable **Deskflow Wi-Fi input** in Android's Accessibility settings.
   This lets the client replay taps and typing from your desktop.
3. Open **Deskflow Wi-Fi** and enter the desktop's LAN address. The default port is `24800`.
   If you chose a different screen name, enter it exactly as it appears on the server.
4. Leave TLS enabled on both devices. Tap **Connect** and allow **Nearby devices** when prompted.
5. Verify the fingerprints as described below. Once connected, move the pointer across the
   edge where you placed the phone.

### TLS

Compare the server's SHA-256 fingerprint on the phone with the one displayed by Deskflow
on the desktop before accepting. If the desktop asks you to trust the phone, use the
fingerprint button in the app's title bar to check the phone's certificate.
The client retries during pairing and remembers the approved server fingerprint.
**Forget this server** clears the saved fingerprint.

TLS off in the app means TLS off on the server. There is no negotiation.

## What Works

Move, tap, drag, flick, wheel scroll. Typing in text fields, plus backspace, delete, arrows, Home,
End, Enter. Select all, copy, cut, paste. Escape and right-click go Back, Alt+Tab opens Recents.

On Android 13 and newer the accessibility service uses the active editor's input connection.
Click in the text field first. You can keep your usual phone keyboard. The app inserts text
at the caret and sends editing commands to the editor, including Shift+arrows and Ctrl+Z/Y.
Support for individual commands depends on the app. Older Android versions and fields without
an input connection use editable accessibility nodes.

## What Doesn't

Games and custom views without a text editor or an editable accessibility node cannot receive
typing this way. System-wide hardware key injection and arbitrary shortcuts are unsupported.
Copy, cut and paste use the phone's clipboard. Desktop clipboard sync, drag-and-drop between
devices and file transfer are unsupported.

## Build

With JDK 21 and Android SDK Platform 37 installed, run the tests and build a debug APK
from the repository root. On Windows, use `.\gradlew.bat` in place of `sh gradlew`.

```sh
sh gradlew :app:testDebugUnitTest :app:assembleDebug
```

The APK is written to `app/build/outputs/apk/debug/app-debug.apk`.
To update an existing Wi-Fi installation, sign with the same key used for that installation.

## License

Copyright (C) 2026 ITESaurabh

`SPDX-License-Identifier: GPL-2.0-only WITH LicenseRef-OpenSSL-Exception`

Deskflow's `LICENSE` is plain GPL-2.0, but its source files add the OpenSSL linking exception on
top. This client is a fresh Kotlin implementation, not a port, but the message codes, packet
layouts, and KeyID mapping come from Deskflow's sources, so it carries upstream's terms unchanged:
GPL-2.0 **only**, no "or later", exception passed through rather than dropped.

Nothing here links OpenSSL (TLS is Android's JSSE), so the exception is inert. It stays for
whoever forks this into something that does. Texts:
[`LICENSE`](LICENSE), [`LICENSES/LicenseRef-OpenSSL-Exception.txt`](LICENSES/LicenseRef-OpenSSL-Exception.txt).

Upstream also licenses its docs MIT, its artwork GPL-2.0-only, and its bundled KDE Breeze icons
LGPL-2.1-only. None of those files are copied here.

"Deskflow" is the name of the upstream project, used here only to say what this client talks to.
The name and any associated marks belong to their owners, not to this repository.
