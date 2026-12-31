# Architecture and research notes

This document records how the three reference projects run another system on
Android, what the LiberNT ARM64 image actually contains, and why LiberDroid
0.1 uses QEMU plus what a native port would have to solve.

## 1. How the reference projects work

### PocketNT — Windows 11 ARM64 programs on Android, natively

PocketNT (`everettjf/PocketNT`, GPL-3.0) is not a virtual machine. It replaces
the Windows **kernel** with its own user-mode NT kernel (`kernel/`, about 67k
lines of C++), and runs Microsoft's user-mode DLLs and programs unchanged.

- One Windows process = one Linux process running a copy of `pocketnt`. A
  session zygote forks children so the Android app's child-process limit is
  respected; shared objects, registry changes and window state live in shared
  memory mapped at the same address in every process (`vm.hpp`, `boot.cpp`).
- The Windows loader inside Microsoft's `ntdll.dll` loads DLLs and runs
  initializers. PocketNT builds the PEB/TEB, KUSER_SHARED_DATA, process
  parameters, API-set schema and NLS tables, then lets `LdrInitializeThunk`
  take over.
- **System calls**: a seccomp filter lets `svc` from the kernel's own code
  through and turns every other `svc` into `SIGSYS`. The handler reads the
  service number from the `svc` stubs of `ntdll.dll`/`win32u.dll` at start
  (so it is independent of one Windows build) and dispatches to handlers
  registered by name (`NTSYS(NtOpenFile)` etc.). On ARM64 Windows 11 the stub
  is `svc #0` with the number in `x8`.
- Windows code runs directly on the phone's CPU. x64 programs run through
  Microsoft's Prism translator with ARM64EC DLL views; 32-bit x86 programs run
  through Microsoft's WoW64 + `xtajit.dll`. Direct3D 9/11 and OpenGL go through
  PocketNT's own display driver (`driver/umd`) to Vulkan; WARP is the
  fallback. Microsoft's `explorer` windows are used for folders; Start,
  taskbar and notifications are PocketNT's own shell.
- Linux/macOS betas use the same kernel; macOS wraps it in a small Linux VM.

### WinDroid — Windows 10 Mobile inside an Android app

WinDroid (`WindySha/WinDroid`, GPL-3.0) takes PocketNT's kernel as a base and
retargets it to **Windows 10 Mobile 10.0.15254 ARM64**, a single-session phone
OS, so no desktop window manager of Microsoft's Windows 11 is needed.

- `kernel/` is a derived C++ user-mode NT kernel (about 84k lines, including
  tests and drivers). Same core technique: each Windows process is a Linux
  process; `svc` traps via seccomp; syscall numbers are read from stubs.
- The shell in Windows 10 Mobile is inside `dwm.exe` (status bar, navigation
  bar, code that starts Start), so `dwm.exe`, `dwmcore.dll` and `MobileUI.dll`
  run unchanged. Window messages live in user-mode `MinUser.dll`; the kernel
  implements CoreMessaging/MIT/RIM and D3DKMT; Microsoft's `win32kbase.sys`
  is mapped into user mode and only its composition code is called (60 kernel
  functions needed, 37 written new).
- ARM32 code runs through `dynarmic`; 64-bit code runs natively.
- The image is assembled from 347 Microsoft `.cab` packages by Rust tools
  (`crates/w10m-image`, `crates/w10m-pack`); the app unpacks a `windows.w10p`
  pack into its storage. The APK contains none of Microsoft's files.

### ASoft (`asoft-ios-android`) — Apple systems on Android

- Version 0.2.0 has **no QEMU**. Apple's open-source **XNU** kernel, patched
  with OneiOS/UniXNU changes, runs as a program on Android's Linux kernel the
  way User-Mode Linux runs Linux. Each guest task is a process of the app that
  runs ARM64 code directly on the phone's CPU (~250 processes for iOS 27,
  ~500 for macOS).
- System files are downloaded from Apple's servers and the system is built on
  the phone by a small setup tool; graphics go through a Metal driver inside
  the guest running on Adreno via Turnip/Mesa/Vulkan.
- Version 0.1 used QEMU; 0.2 replaced it with the native XNU-on-Linux engine.
  The app code is MIT; the engine components have their own licences.

Summary of the two families of native approach:

| Approach | Example | What is replaced | What runs unchanged |
| --- | --- | --- | --- |
| User-mode kernel (new kernel in every app process) | PocketNT, WinDroid | NT kernel (syscalls, objects, memory, processes, drivers' user-facing parts) | Microsoft's user-mode DLLs, `dwm`, shell, apps |
| Guest kernel as a Linux user-mode program | ASoft / OneiOS | Linux processes for tasks; kernel's privileged operations redirect to the host | The guest kernel itself (`XNU`), drivers inside the guest, all user mode |

## 2. What LiberNT is and what is in its ARM64 image

LiberNT (`LiberNT/LiberNT`, GPL-3.0) is a free NT operating system, started
as a fork of ReactOS and now with its own boot loader (`bootmgfw.efi`), NT
kernel (`ntoskrnl.exe`), HAL, clean-room virtual memory subsystem (NVS) and
cache manager, a WDDM graphics stack (`dxgkrnl.sys`, `dxgmms2.sys`, DWM),
NTFS driver, StorPort/NVMe, USB xHCI, board support (Raspberry Pi, SpacemiT
K1) and ARM64/x86-64/i386/RISC-V/PowerPC ports. It targets Windows 11 24H2
compatibility; on ARM64, x86 applications go through WoW64 with FEX/ARM64EC.
The project publishes **installer ISOs** and CI **debug disk images**; the
download page's ARM64 ZIP link redirects to a GitHub Actions artifact blob
that expires, so the image is not stored in a GitHub Release.

Inspected image (`LiberNT-img-clang-arm64-release-840e8cd5638.zip`):

- ZIP: 418,932,552 bytes, SHA-256
  `712333e621f354e84625bb66c54b149753cb25f78ca1148066365b094db8467b`
  (matches `libernt.com/download`).
- Contains `LiberNT.img`, 4,294,967,296 bytes, MBR raw disk:
  - partition 1, FAT32, 64 MiB at sector 2048 — volume label `LIBERNTBOOT`:
    `EFI/BOOT/BOOTAA64.EFI`, `EFI/LiberNT/Boot/bootmgfw.efi` and `BCD`,
    Raspberry Pi 3/4/5 firmware and DTBs (`bootaa64.efi` is also used for
    generic UEFI ARM64 VMs like QEMU `virt`).
  - partition 2, NTFS, ~3.93 GiB at sector 133120: `\arm64\` (setup resource
    files), `\Windows\system32` (full ARM64 PE userland), `\Windows\SysWOW64`,
    `\Windows\system32\drivers`, registry hives, `explorer.exe`, etc.
- Key binaries are PE32+ ARM64: `ntoskrnl.exe`, `hal.dll`, `win32k.sys`
  (kernel-mode window manager/GDI), `win32u.dll` (user-mode window syscalls),
  `ntdll.dll`, `kernel32.dll`, `user32.dll`, `gdi32.dll`, `smss.exe`,
  `csrss.exe`, `wininit.exe`, `services.exe`, `lsass.exe`, `winlogon.exe`,
  `dwm.exe`, `explorer.exe`; drivers include `dxgkrnl.sys`, `dxgmms2.sys`,
  `uefifb.sys`, `qemuvga.sys`, `vioblk.sys`, `netkvm.sys`, `usbxhci.sys`,
  `stornvme.sys`, `ntfs.sys`, `SerPL011.sys`, Raspberry Pi display/network/
  audio drivers, `rndis`, game-controller drivers.
- **System call ABI on ARM64**: exported `Nt*`/`Zw*` stubs in `ntdll.dll` are
  `svc #<imm16>; ret`, e.g. `NtClose` = `svc #0x1e`, `NtCreateFile` =
  `svc #0x2a`, `NtReadFile` = `svc #0xc2`, `NtProtectVirtualMemory` =
  `svc #0x92`, `NtQuerySystemInformation` = `svc #0xb8`. There are 875
  `Nt*`/`Zw*` exports in `ntdll.dll` and 897 in `win32u.dll`. This differs
  from Windows 11 ARM64 (`svc #0`, number in `x8`), and it is convenient: a
  trap handler can read the immediate from the instruction at `PC`.

## 3. What LiberDroid 0.1 does

```
Android activity / service / VncView
   │ starts, feeds touch & keys, displays frames
   ▼
QEMU 11.1.4 aarch64 (Termux build, libqemu-system-aarch64.so in the APK)
   │ TCG emulation of ARM64
   ▼
EDK2 firmware (edk2-aarch64-code.fd) → LiberNT.img (user-supplied, 4 GiB)
```

- `scripts/bundle-qemu.py` downloads Termux's `qemu-system-aarch64-headless`
  and resolves its shared-library dependencies from the Termux package index.
  Every needed ELF is copied into `app/src/main/jniLibs/arm64-v8a/` with a
  `lib*.so` name, its `DT_NEEDED`/`SONAME` rewritten to match, and
  `RPATH=$ORIGIN` set. Android only executes files extracted from the app's
  native library directory, and the linker looks up `DT_NEEDED` by file name,
  hence the renaming. EDK2 firmware and VNC keymaps from `qemu-common` go to
  `app/src/main/assets/qemu/`.
- `LiberntService` runs QEMU as a child process of the app, with a foreground
  notification, and picks a free loopback port. The exact machine options
  were chosen experimentally on a Linux host (see [image.md](image.md)):
  `-M virt,gic-version=3 -cpu max -smp 2 -m 2048 -bios edk2-aarch64-code.fd
  -drive ... -device virtio-blk-pci -device ramfb -netdev user ... -device
  virtio-net-pci -device qemu-xhci -device usb-kbd -device usb-tablet
  -display none -vnc 127.0.0.1:<display> -monitor none -serial none
  -L <assets-qemu-dir>`.
- `VncClient` is a minimal RFB 3.8 client (security type None, 32 bpp true
  colour, Raw encoding). With a pixel format of `rshift=0, gshift=8,
  bshift=16` and little-endian, QEMU sends `R,G,B,0` bytes that convert
  directly to Android `ARGB_8888` ints. `VncView` maps touch to VNC pointer
  events (long press = right click, two-finger = wheel) and maps the soft
  keyboard/IME text to X11 keysyms, including Shift for shifted symbols.
- The image is never in the repo/APK:
  - `LiberntImage.download()` reads `https://libernt.com/download`, finds the
    current `LiberNT-img-clang-arm64-release-*.zip` link and the SHA-256
    printed for it, downloads, verifies, and unpacks `LiberNT.img`.
  - `LiberntImage.import()` accepts a user-picked `LiberNT.img` or `.zip`.
  - The launcher reads the image from `filesDir/libernt/LiberNT.img`.

Why QEMU first: it boots the unmodified LiberNT image today, requires no
LiberNT changes, keeps the guest inside the app sandbox (QEMU user-mode
networking, no root, no kernel modules), and lets the image download/import,
VNC, input and service-lifecycle plumbing be built and tested while the far
larger native port is designed. It is slower: TCG emulation on the CPU, no
hardware virtualization available to unprivileged Android apps.

## 4. Native roadmap (not implemented yet)

### Option A — LiberNT kernel as a Linux user-mode program (preferred long-term)

Closest to what ASoft/OneiOS does for XNU, and the only route that would keep
LiberNT's kernel-mode `win32k.sys` and WDDM `dxgkrnl.sys`/DWM running
unchanged.

- LiberNT is GPL-3.0 with full source and a CMake build (`ntos/`, `hal/`,
  `bootloader/`, `drivers/`, `subsystems/win/win32k`), so it can be forked.
- Add a host-head architecture: compile the kernel for an `ARCH=host64`
  target where privileged instructions (MSR/MRS, TLBI, WFI, barriers, page
  table maintenance) become calls into a Linux/Android shim, like UML's
  `arch/um`. Each guest process runs as a Linux process with the same guest
  virtual address space mapped in it; the kernel process switches/targets
  that mapping via `process_vm_*`/`ptrace`/`mmap` or a shared-memory layout.
  Guest user code runs at host EL0; its `svc #<imm16>` is caught with seccomp
  (as PocketNT does) and forwarded to the host-ported kernel.
- Emulate or host-back the platform: ARM generic timer (POSIX timers/signals),
  GIC (software interrupt controller), PL011/UART, virtio-blk (host file),
  virtio-net (host sockets), a simple WDDM KMD/framebuffer whose present goes
  to Android's Surface/GPU. LiberNT already has `uefifb.sys`/`qemuvga.sys`
  simple display paths to start from.
- Packages needed: the LiberNT ARM64 userland from the image (or built from
  source), the ported kernel, and an Android app very similar to PocketNT's
  `app/` (foreground service, zygote-like process spawner, shared session
  memory, surface + input).
- Risks: the kernel assumes it owns EL1 and stage-1 translation; win32k and
  dxgkrnl touch kernel memory/IRQL/spinlocks everywhere; SMP, DPCs and APCs
  need a host-scheduled model. This is a multi-month project (OneiOS/XNU is
  comparable), not something a single session can finish.

### Option B — PocketNT-style user-mode NT kernel for LiberNT

Run LiberNT's ARM64 userland in Android processes and answer its syscalls
(875 `Nt*` in ntdll + 897 `win32u` exports) with a user-mode kernel.

- The syscall trap is actually easy to adapt: seccomp turns guest `svc` into
  `SIGSYS`; read the `svc` immediate at the recorded PC to get the LiberNT
  service number (don't trust `x8`), and map it to a handler. Names and
  numbers can be read from `ntdll.dll` exports' stubs at start, exactly like
  PocketNT's `bind_syscalls`.
- The hard part is everything above: LiberNT's window manager and GDI are in
  kernel-mode `win32k.sys`, and composition is WDDM (`dxgkrnl`/`dxgmms2`, DWM
  using D3DKMT). PocketNT could implement a small window layer and map
  Microsoft's `win32kbase.sys` into user mode for DirectComposition; for
  LiberNT one would have to either (a) compile/shim LiberNT's GPL `win32k` and
  `dxgkrnl` sources to run in the user-mode kernel process, or (b) write a new
  user-mode window/compositor stack and re-implement the `win32u` calls.
  Both dwarf the NT syscall layer.
- Simpler sub-variants are possible (console-only programs first, a single
  session, own shell) but not "boots the LiberNT image" as asked.

### Option C — keep improving the emulator app

Independent of the native work: tune TCG (multi-threaded TCG, larger RAM),
add a graphics accelerator to the QEMU command line if LiberNT supports one,
store/manage multiple images, import/export files (e.g. a small FAT/9p share
if a driver exists in the image), snapshot save/restore of the image, and
detect the guest's framebuffer resolution changes over VNC.
