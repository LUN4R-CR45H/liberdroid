# The LiberNT image

LiberDroid does not contain, mirror or redistribute the LiberNT image.

## Where to get it

- In the app: **Download image from libernt.com** reads
  <https://libernt.com/download>, finds the current
  `LiberNT-img-clang-arm64-release-<commit>.zip` link and its published
  SHA-256, downloads (about 420 MB), verifies and unpacks it.
- Or download it yourself from <https://libernt.com/download> and choose the
  `.zip` or the unpacked `LiberNT.img` with **Choose image file…**.
- The link is a redirect to a GitHub Actions artifact blob
  (`https://libernt.com/download/go/LiberNT-img-clang-arm64-release-<commit>.zip`);
  it is not on the GitHub Releases page, so the URL changes with each build.
  The download page's checksum list is the source of truth; the app refuses a
  file whose SHA-256 does not match it.
- Building the image from source is possible too (see the LiberNT Quickstart:
  RosBE bootstrap, `./configure.sh -a arm64`, `ninja liberntimg`), giving the
  same kind of `LiberNT.img`.

At the time of writing (build `git` commit `840e8cd5638`, 2026-12-30):

- file: `LiberNT-img-clang-arm64-release-840e8cd5638.zip`, 418,932,552 bytes
- SHA-256: `712333e621f354e84625bb66c54b149753cb25f78ca1148066365b094db8467b`
- contents: `LiberNT.img`, 4,294,967,296 bytes

## What is inside `LiberNT.img`

- MBR raw disk (no GPT):
  - partition 1: type 0x0c FAT32, 131,072 sectors (64 MiB) at sector 2048.
    Label `LIBERNTBOOT`. Contains `EFI/BOOT/BOOTAA64.EFI`,
    `EFI/LiberNT/Boot/bootmgfw.efi`, `EFI/LiberNT/Boot/BCD`, Raspberry Pi 3/4/5
    firmware and DTBs. The BCD names `\Windows\ntoskrnl.exe` and sets
    `DEBUGPORT=SCREEN`.
  - partition 2: type 0x07 NTFS, 8,255,488 sectors (~3.93 GiB) at sector
    133120. Contains the installed system: `\Windows\system32` (ARM64 PE
    executables and DLLs), `\Windows\SysWOW64`, `\Windows\system32\drivers`,
    registry hives, `\arm64\` (setup resources).
- `ntdll.dll` ARM64 syscall stubs are 8 bytes: `svc #<imm16>; ret`, where the
  immediate is the syscall number (for example `NtClose` = `svc #0x1e`,
  `NtCreateFile` = `svc #0x2a`). That differs from Windows 11 ARM64, which
  uses `svc #0` with the number in `x8`.
- Kernel-mode components present in `drivers/`: `win32k.sys` is in
  `system32` (window manager/GDI), `dxgkrnl.sys` and `dxgmms2.sys` (WDDM),
  `qemuvga.sys` (QEMU standard VGA WDDM display), `uefifb.sys` (UEFI GOP
  framebuffer), `vioblk.sys`, `netkvm.sys`, `usbxhci.sys`, `stornvme.sys`,
  `ntfs.sys`, `SerPL011.sys`, Raspberry Pi drivers, and more.
- User mode: `smss.exe`, `csrss.exe`, `wininit.exe`, `services.exe`,
  `lsass.exe`, `winlogon.exe`, `dwm.exe`, `explorer.exe`, standard ReactOS-like
  programs (`cmd.exe`, `notepad.exe`, …) and the WDDM/D3D/Wine-derived
  graphics DLLs.

## Booting it under QEMU

The minimium that displayed the desktop in testing:

```
qemu-system-aarch64 \
  -M virt,gic-version=3 -cpu max -smp 2 -m 2048 \
  -bios edk2-aarch64-code.fd \
  -drive file=LiberNT.img,format=raw,if=none,id=hd0 \
  -device virtio-blk-pci,drive=hd0 \
  -device ramfb \
  -netdev user,id=n0 -device virtio-net-pci,netdev=n0 \
  -device qemu-xhci -device usb-kbd -device usb-tablet \
  -display none -vnc 127.0.0.1:33 \
  -monitor none -serial none \
  -L <dir with keymaps/, edk2-aarch64-code.fd>
```

Notes from bringing it up on QEMU 10.0.13 (x86_64 host, TCG):

- `ramfb` is what made the desktop visible to VNC; `-device virtio-gpu-pci`
  and `-device VGA` booted to the kernel but left the QEMU display
  uninitialized in our tests.
- UEFI: the generic ARM64 firmware (`AAVMF_CODE.no-secboot.fd` from the
  Debian package, or Termux's `edk2-aarch64-code.fd` from `qemu-common`) works
  with `-bios <file>`; no writable variable store is required.
- `gic-version=3`, 2 GiB RAM and 2 CPUs were used; the desktop appeared
  roughly 35–50 s after QEMU start on a 4-vCPU box. The first test without
  GICv3/ramfb never reached a display.
- Disks: LiberNT ships `vioblk.sys`, so `virtio-blk-pci` works. The disk is
  4 GiB; to install more programs, enlarge the raw image first (e.g.
  `qemu-img resize LiberNT.img 8G`) and let LiberNT's setup expand C:, as its
  Quickstart describes.
- This is a debug-oriented CI build, so expect kernel messages or pauses; the
  kernel's serial output is not wired to PL011 by default (`-serial` shows
  only UEFI Boot Manager lines).
