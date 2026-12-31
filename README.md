# LiberDroid

> **AI-generated project — transparency notice.** This repository was generated
> by an AI agent running in **OMP** with the model **DeepSeek V4.1 Flash 1214**.
> It has not been reviewed by a human. Treat it as experimental: review the
> code, keep backups, and test on a device you can afford to reset. The app
> shows the same notice on its start screen and under **Menu → About & AI
> notice**.

Run the [LiberNT](https://libernt.com) ARM64 image as an Android app, without
bundling the image in the APK or in this repository.

LiberDroid is an experimental Android app. The user supplies the LiberNT
`LiberNT.img` (choose a local file or download the current ARM64 build from
libernt.com inside the app), and the app starts it on the phone, shows the
desktop with touch, an on-screen keyboard and a mouse pointer, and keeps the
session running in the background. No root, no PC.

## Status (v0.1.0)

This first version runs the LiberNT disk image with QEMU (TCG) inside the app,
the same way ASoft's 0.1 did for iOS, and displays it through a small built-in
VNC client. The longer-term native goal — running LiberNT user-mode code
directly on the phone's CPU like PocketNT and WinDroid do for Windows — is
described in [docs/architecture.md](docs/architecture.md); it is not
implemented yet.

Verified on the development sandbox:

- The current LiberNT ARM64 image (`LiberNT-img-clang-arm64-release-840e8cd5638.zip`,
  SHA-256 `712333e621f354e84625bb66c54b149753cb25f78ca1148066365b094db8467b`)
  booted to the LiberNT desktop with the exact QEMU arguments, firmware,
  devices and keymaps the app uses (host QEMU 10.0.13 on x86_64, 2 GiB guest,
  about 35–50 s under TCG).
- The app's RFB/VNC client completes the handshake, decodes Raw framebuffer
  updates and converts pixels correctly (800×600 desktop reproduced as PPM).
- Pointer input works (double-clicking “This PC” opens File Explorer) and
  keyboard input reaches Windows (typing in Explorer's search box changes the
  framebuffer). Both are covered by `VncIntegrationTest`.
- `scripts/bundle-qemu.py` builds the APK native-library set: QEMU
  11.1.4 (`qemu-system-aarch64-headless` from Termux) plus its 69 shared
  dependencies, patched so Android's linker can load them from the APK's
  native library directory; EDK2 firmware and VNC keymaps are put in assets.
- The debug APK compiles (**about 32 MB** — the image is not inside; it unpacks
  to about 150 MB of native code and firmware on the device).

Not verified here: running the APK on a real ARM64 Android device or emulator.
The development sandbox is x86_64, and its Android template (not used for
this build) only runs x86_64 code. The arm64 native libraries are the Termux
aarch64 packages; the VNC/QEMU arguments and firmware are the same ones that
were tested on the host.

## Using the app

1. Build or download `app-debug.apk` (see [docs/building.md](docs/building.md)).
2. Start **LiberDroid**. There is no image in the APK:
   - **Download image from libernt.com** reads the download page, fetches the
     current `LiberNT-img-clang-arm64-release-*.zip`, checks its published
     SHA-256, unpacks `LiberNT.img` (4 GB) into the app's private storage.
   - **Choose image file…** imports a `LiberNT.img` or the original `.zip`
     with Android's file picker.
3. Tap **Start LiberNT**. The first desktop appears after roughly half a
   minute to two minutes depending on the phone's CPU (TCG emulation).

Input:

- One finger: move the Windows pointer; tap: left click; drag: drag.
- Long press: right click.
- Two fingers moving vertically: mouse wheel.
- **Keyboard** button: the Android keyboard sends characters and special keys
  (Enter, Backspace, arrows, Delete, Esc, Tab, F-keys).
- **Menu** button: stop the session, read the QEMU log, or see image details.
- Back moves the app to the background; the foreground service keeps LiberNT
  running and the notification has a Stop action.

Requirements: ARM64 phone/tablet (`arm64-v8a`), Android 8.0 (API 26) or later,
about 4.5 GB free storage for the unpacked image (plus the zip while
downloading), and enough RAM for a 2 GB guest (8 GB phones are comfortable).
The guest uses QEMU user-mode networking; the app needs the INTERNET
permission for the download only.

## What is in the repository

| Path | Contents |
| --- | --- |
| `app/` | Android app: Kotlin UI, image import/download, QEMU launcher service, RFB/VNC client and input view |
| `scripts/bundle-qemu.py` | Downloads Termux's QEMU aarch64 packages, resolves and patches native libraries, extracts firmware/keymaps into `app/src/main/assets/qemu` |
| `scripts/fetch-image.py` | Fetches and verifies the LiberNT ARM64 image on a computer (for testing) |
| `scripts/qemu-boot-test.sh` | Boots an image with host QEMU using the app's exact arguments and runs the VNC integration test |
| `docs/architecture.md` | How PocketNT, WinDroid and ASoft work, what LiberNT is, why this design, and the native roadmap |
| `docs/image.md` | The LiberNT image: download location, checksum, layout, and why it is not in the repo |
| `docs/building.md` | How to build the APK and run the tests |
| `THIRD_PARTY.md` | QEMU, EDK2 and Termux component licences |

Nothing under `app/src/main/jniLibs/` or `app/src/main/assets/qemu/` is
committed; `scripts/bundle-qemu.py` creates both before a build.

## Licence

GPL-3.0-or-later for the app code (see `LICENSE`). QEMU and the bundled
Termux libraries keep their own licences; see [THIRD_PARTY.md](THIRD_PARTY.md).
LiberNT is GPL-3.0-or-later and is downloaded separately by the user.
LiberDroid is not affiliated with or endorsed by the LiberNT project.
