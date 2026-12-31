# Third-party components

LiberDroid's own code is GPL-3.0-or-later (`LICENSE`). The APK built by
`scripts/bundle-qemu.py` also contains components from other projects. They
are downloaded at build time and are not stored in this repository. Keep
their licences with any APK you distribute.

## QEMU

- Component: `qemu-system-aarch64` (headless) and its QEMU data files from the
  Termux package `qemu-system-aarch64-headless` / `qemu-common`, version
  `1:11.1.4` at the time of writing.
- Licence: GPL-2.0 (QEMU). Source: <https://www.qemu.org/> and Termux's QEMU
  build recipes (<https://github.com/termux/termux-packages/tree/master/packages/qemu>).
- Distributed in the APK as `libqemu-system-aarch64.so` after the build
  renames its shared libraries and patches ELF metadata only. The complete
  corresponding source is QEMU 11.1.4 plus Termux's package patches; the
  GPL-2.0 text is at <https://www.gnu.org/licenses/old-licenses/gpl-2.0.html>.

## EDK2 (ARM64 UEFI firmware)

- Component: `edk2-aarch64-code.fd` from Termux's `qemu-common` package (built
  from EDK2, upstream <https://github.com/tianocore/edk2>).
- Licence: BSD-2-Clause-Patent (EDK2). See `edk2-licenses.txt` in the Termux
  `qemu-common` package.

## Termux shared libraries bundled with QEMU

The bundler picks exactly the shared objects the QEMU executable links against
from Termux's `main` repository (69 files for aarch64 in the current build),
including glib, pixman, libslirp, libspice-server, libusb, libusbredir,
gnutls, libcurl, zlib, liblzma, libzstd, libnettle, libgmp, libpng,
libjpeg-turbo, libpulse/alsa/jack, gstreamer plugins, libc++ and others.
Each keeps its upstream licence; Termux's package metadata
(<https://packages.termux.dev/apt/termux-main/>) records the licence and
source for every package. Most are LGPL-2.1+, MIT/BSD, or GPL-2.0+.

## AndroidX / Material Components

- `androidx.appcompat:appcompat:1.7.0`, `com.google.android.material:material:1.12.0`
  and their transitive dependencies, used for Material You UI theming.
- Licence: Apache-2.0 (<https://www.apache.org/licenses/LICENSE-2.0>).

## Android Gradle Plugin, Kotlin, Gradle

Build-time only (Apache-2.0 / EPL-1.0 for Gradle).

## LiberNT image

Not contained in this repository or in APK builds from this repository. The
app downloads it from <https://libernt.com/download> at the user's request or
imports a file the user provides. LiberNT is GPL-3.0-or-later
(<https://github.com/LiberNT/LiberNT>). LiberDroid is an independent project,
not affiliated with or endorsed by LiberNT.
