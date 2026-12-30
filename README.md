<p align="center">
  <img src="screenshots/logo.svg" width="96" alt="Diascope Android logo">
</p>

<h1 align="center">Diascope Android</h1>

A calm, fast viewer for the photos and videos on your phone and on your computer. It is the Android app of [Diascope](https://github.com/novakr12/diascope).

<p align="center">
  <img src="screenshots/photos.png" width="300" alt="Diascope on a phone, showing photos by day">
</p>

## Features

- All photos and videos by day, newest first, with a handle at the edge that jumps through years
- Phone and Computer side by side: switch at the top
- Search by file name, show only photos or videos, filter by private on-device **Favorites**, or pick one album or folder
- Built-in **Scan QR code** button to connect to your computer directly from the app
- Swipe, pinch or double-tap to zoom, swipe down to close. Large photos stay sharp when you zoom in
- Videos play in the app, also from the computer
- Share a photo or open it in another app
- Light or dark, like your phone
- No account, no ads, no tracking

## Connect to the computer

1. Open Diascope on the computer and press **Share**.
2. Scan the code with the camera of your phone. A page opens in the browser.
3. Press **Open in the Diascope app** there. Diascope asks before it connects.

Or copy the link on the computer, press **Computer** in the app and paste it. The address alone is enough only for a Diascope server without a key (`diascope --serve`), for example `192.168.1.20` or `photo-pc`. Without a port the app uses 8420.

The link stays valid until you turn sharing off. After that, scan the code again.

The phone and the computer must be in the same network, or both in your Tailscale network. The app connects only to addresses in your own network. The connection is encrypted, and the app accepts only the computer whose code you scanned. In a network you do not trust, copy the link instead of scanning the code. The connection to a server without a key is not encrypted. The app never changes or deletes anything on the computer.

If the computer is off, you still see the last list.

## Permissions

- **Photos and videos**: to show the ones on this phone. You can allow all of them, only some, or none. The computer side works without it.
- **Camera** (optional): only used when you tap **Scan QR code** to connect to your computer.
- **Network**: to show the photos on your computer. Photos from the phone are never sent anywhere, except when you share one.

Needs Android 8 or newer.

## Build

```bash
make check          # unit tests + lintDebug
make android-test   # Espresso instrumented tests on a connected device
./gradlew assembleDebug
```

Debug APK: `app/build/outputs/apk/debug/app-debug.apk`

To keep pictures of the tested screens, set `DIASCOPE_SHOTS` to a folder before you run the tests.

To test the app together with the real desktop program, name its binary:

```bash
DIASCOPE_BIN=../diascope/target/debug/diascope ./gradlew testDebugUnitTest --tests '*InteropTest*'
```

## Signing

Release builds in GitHub Actions require four repository secrets:

- `DIASCOPE_KEYSTORE_BASE64`: base64-encoded release keystore (`base64 -w0 release.keystore`)
- `DIASCOPE_KEYSTORE_PASSWORD`: keystore password
- `DIASCOPE_KEY_ALIAS`: key alias inside the keystore
- `DIASCOPE_KEY_PASSWORD`: key password

Generate a keystore locally with:

```bash
keytool -genkeypair -v -keystore release.keystore -alias diascope -keyalg RSA -keysize 2048 -validity 10000
```

## License

AGPL-3.0-or-later
