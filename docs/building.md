# Building Libredroid

## Prerequisites

- Linux or macOS host, Python 3.8+, `patchelf` (`apt-get install patchelf`),
  Java 17+, Android SDK with platform 34 and build-tools 34.0.0.
- About 1 GB of disk for the build (the LiberNT image is not required to
  build; it is only needed to run an image and for the integration test).

## 1. Bundle QEMU and firmware

The APK needs an ARM64 `qemu-system-aarch64` and its libraries, and the EDK2
ARM64 firmware plus VNC keymaps. None of them are committed; download them
from Termux's package repository into the build tree:

```bash
python3 scripts/bundle-qemu.py --abi aarch64
```

This writes:

- `app/src/main/jniLibs/arm64-v8a/` — `libqemu-system-aarch64.so` and its
  dependency libraries (patched names, `$ORIGIN` rpath), about 84 MB.
- `app/src/main/assets/qemu/` — `edk2-aarch64-code.fd`, `keymaps/`,
  `manifest.json` (~65 MB).

Both directories are in `.gitignore`. `--abi x86_64` produces an x86_64 set
for an x86_64 Android emulator (not the default APK).

## 2. Build the APK

With `ANDROID_HOME` (or `local.properties` `sdk.dir`) pointing at the SDK:

```bash
./gradlew assembleDebug
# app/build/outputs/apk/debug/app-debug.apk
```

On a cloud box (the project was built on an Instabox sandbox):

```bash
export ANDROID_HOME=$HOME/android-sdk
./gradlew --no-daemon assembleDebug
```

The debug APK is about 32 MB because the native libraries are deflated in
the APK and extracted at install time (`useLegacyPackaging = true`,
`extractNativeLibs="true"`); the installed footprint is ~150 MB before the
4 GB image.

## 3. Get a LiberNT image for testing

Either use the app's own Download button, or on a computer:

```bash
python3 scripts/fetch-image.py --out LiberNT.img
# or with a zip already downloaded:
python3 scripts/fetch-image.py --zip /path/to/LiberNT-img-clang-arm64-release-840e8cd5638.zip --out LiberNT.img
# only check the published link and the zip hash:
python3 scripts/fetch-image.py --zip /path/to/zip --verify-only
```

## 4. Host QEMU boot test (no Android device needed)

With `qemu-system-aarch64` installed on Linux (Debian/Ubuntu
`qemu-system-arm`; any 10.x/11.x):

```bash
scripts/qemu-boot-test.sh /path/to/LiberNT.img
```

It starts QEMU with the app's exact arguments and runs `VncIntegrationTest`:
the test connects with the app's `VncClient`, waits for the desktop, double
clicks "This PC" (File Explorer must appear) and types `abc` into Explorer's
search box (pixels in the search box must change). The test is skipped when
`VNC_PORT` is not set, so a plain `./gradlew test` still passes without QEMU.

What was measured during development: the desktop appears about 35–50 s after
QEMU starts on a 4-vCPU x86_64 host with TCG, with 2 GiB of guest RAM.

## 5. Running on a device

```bash
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

Open LiberDroid, download or pick a `LiberNT.img`, and tap **Start LiberNT**.
If QEMU fails, the Menu → View QEMU log shows its stdout/stderr
(`filesDir/qemu.log`).

## CI

`.github/workflows/build.yml` runs the same steps on `ubuntu-latest`
(installs `patchelf`, runs `bundle-qemu.py`, builds the debug APK with
Gradle 8.7 and uploads it as an artifact).
