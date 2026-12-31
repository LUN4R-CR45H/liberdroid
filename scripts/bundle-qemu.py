#!/usr/bin/env python3
# Copyright (C) 2026 LiberDroid contributors
# SPDX-License-Identifier: GPL-3.0-or-later
"""Fetch Termux's qemu-system-aarch64 and the shared libraries it needs, and
lay them out as Android JNI libraries for the LiberDroid app.

The app executes its own copy of QEMU from the APK's native library directory.
Android only extracts files named lib*.so there, and the dynamic linker loads
every DT_NEEDED by file name, so every library is patched to carry a .so suffix
and all DT_NEEDED / SONAME strings are rewritten to match.

Nothing is downloaded into the repository: run this before building the APK.
Requires: Python 3.8+ and patchelf (e.g. `sudo apt-get install patchelf`).
"""
from __future__ import annotations

import argparse
import io
import json
import os
import posixpath
import shutil
import struct
import subprocess
import sys
import tarfile
import urllib.request

REPO = "https://packages.termux.dev/apt/termux-main"
ABIS = {"aarch64": "arm64-v8a", "x86_64": "x86_64"}
# Libraries Android provides itself and that Termux binaries link against.
SYSTEM_LIBS = {
    "libc.so", "libm.so", "libdl.so", "liblog.so", "libandroid.so",
    "libnativewindow.so", "libandroid_support.so", "libc++_shared.so",
}
# Make sure libc++_shared is treated as ours if a package supplies it.
SYSTEM_LIBS.discard("libc++_shared.so")


def log(msg: str) -> None:
    print(msg, file=sys.stderr, flush=True)


def fetch(url: str, dest: str | None = None, cache: str | None = None) -> bytes:
    """Download url, using a cache directory keyed by file name when given."""
    if cache:
        os.makedirs(cache, exist_ok=True)
        path = os.path.join(cache, os.path.basename(url.split("?")[0]))
        if os.path.exists(path) and os.path.getsize(path) > 0:
            if dest is None:
                return open(path, "rb").read()
            shutil.copyfile(path, dest)
            return b""
    log(f"  GET {url}")
    with urllib.request.urlopen(url, timeout=120) as r:
        data = r.read()
    if cache:
        tmp = path + ".part"
        with open(tmp, "wb") as f:
            f.write(data)
        os.replace(tmp, path)
    if dest:
        with open(dest, "wb") as f:
            f.write(data)
        return b""
    return data


def parse_packages(text: str) -> dict[str, dict[str, str]]:
    packages: dict[str, dict[str, str]] = {}
    cur: dict[str, str] = {}
    for line in text.splitlines():
        if not line.strip():
            if cur:
                packages[cur["Package"]] = cur
                cur = {}
            continue
        if ": " in line and not line[0].isspace():
            k, v = line.split(": ", 1)
            cur[k] = v
    if cur:
        packages[cur["Package"]] = cur
    return packages


def resolve_depends(index: dict[str, dict[str, str]], root: str) -> list[str]:
    seen: set[str] = set()
    stack = [root]
    while stack:
        name = stack.pop()
        if name in seen or name not in index:
            continue
        seen.add(name)
        for part in index[name].get("Depends", "").split(","):
            part = part.strip()
            if not part:
                continue
            for alt in part.split("|"):
                alt = alt.strip()
                pkg = alt.split(" ")[0].split("(")[0].split(":")[0]
                if pkg in index:
                    stack.append(pkg)
                    break
    return sorted(seen)


def deb_ar_members(data: bytes) -> dict[str, bytes]:
    """Return the members of a Debian .deb (an ar archive)."""
    if not data.startswith(b"!<arch>\n"):
        raise ValueError("not an ar archive")
    out: dict[str, bytes] = {}
    pos = 8
    while pos + 60 <= len(data):
        hdr = data[pos:pos + 60]
        name = hdr[0:16].decode("ascii", "replace").strip().rstrip("/")
        size = int(hdr[48:58].decode("ascii").strip() or "0")
        body = data[pos + 60:pos + 60 + size]
        out[name] = body
        pos += 60 + size + (size & 1)
    return out


def read_deb(data: bytes) -> dict[str, tuple[str, bytes | str]]:
    """Extract a .deb into {path: (kind, data)} where kind is 'file' or 'link'."""
    members = deb_ar_members(data)
    data_member = next((v for k, v in members.items() if k.startswith("data.tar")), None)
    if data_member is None:
        raise ValueError("deb has no data.tar member")
    files: dict[str, tuple[str, bytes | str]] = {}
    with tarfile.open(fileobj=io.BytesIO(data_member), mode="r:*") as tar:
        for m in tar.getmembers():
            path = m.name.lstrip("./")
            if m.isfile():
                files[path] = ("file", tar.extractfile(m).read())
            elif m.issym():
                files[path] = ("link", m.linkname)
            elif m.islnk():
                files[path] = ("hardlink", m.linkname.lstrip("./"))
    return files


# --- Minimal ELF64 little-endian dynamic-section reader -------------------
def elf_info(data: bytes) -> dict:
    if data[:4] != b"\x7fELF" or data[4] != 2 or data[5] != 1:
        raise ValueError("not an ELF64 little-endian file")
    e_shoff, = struct.unpack_from("<Q", data, 0x28)
    e_shentsize, e_shnum, e_shstrndx = struct.unpack_from("<HHH", data, 0x3A)
    sections = []
    for i in range(e_shnum):
        off = e_shoff + i * e_shentsize
        sh_name, sh_type, sh_flags, sh_addr, sh_offset, sh_size, sh_link = struct.unpack_from(
            "<IIQQQQI", data, off)
        sections.append((sh_type, sh_offset, sh_size, sh_link))
    needed: list[str] = []
    soname = None
    for sh_type, sh_offset, sh_size, sh_link in sections:
        if sh_type != 6:  # SHT_DYNAMIC
            continue
        strtab = sections[sh_link]
        str_data = data[strtab[1]:strtab[1] + strtab[2]]
        for off in range(sh_offset, sh_offset + sh_size, 16):
            d_tag, d_val = struct.unpack_from("<qQ", data, off)
            if d_tag == 0:
                break
            if d_tag in (1, 14):  # DT_NEEDED, DT_SONAME
                end = str_data.find(b"\0", d_val)
                s = str_data[d_val:end].decode("ascii", "replace")
                if d_tag == 1:
                    needed.append(s)
                else:
                    soname = s
    # PT_INTERP
    e_phoff, = struct.unpack_from("<Q", data, 0x20)
    e_phentsize, e_phnum = struct.unpack_from("<HH", data, 0x36)
    interp = None
    for i in range(e_phnum):
        off = e_phoff + i * e_phentsize
        p_type, p_flags, p_offset, p_vaddr, p_paddr, p_filesz = struct.unpack_from("<IIQQQQ", data, off)
        if p_type == 3:  # PT_INTERP
            raw = data[p_offset:p_offset + p_filesz].split(b"\0", 1)[0]
            interp = raw.decode("ascii", "replace")
    return {"needed": needed, "soname": soname, "interp": interp}


def run_patchelf(*args: str) -> None:
    subprocess.run(["patchelf", *args], check=True)


def main() -> int:
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument("--abi", default="aarch64", choices=sorted(ABIS))
    ap.add_argument("--package", default="qemu-system-aarch64-headless")
    ap.add_argument("--jni-dir", default="app/src/main/jniLibs")
    ap.add_argument("--assets-dir", default="app/src/main/assets")
    ap.add_argument("--cache", default=".cache/termux")
    ap.add_argument("--keep", action="store_true", help="keep the downloaded packages")
    args = ap.parse_args()

    if not shutil.which("patchelf"):
        log("error: patchelf is not installed (apt-get install patchelf)")
        return 1

    termux_arch = args.abi
    abi = ABIS[termux_arch]
    index_url = f"{REPO}/dists/stable/main/binary-{termux_arch}/Packages"
    log(f"Reading package index {index_url}")
    index = parse_packages(fetch(index_url).decode("utf-8", "replace"))
    if args.package not in index:
        log(f"error: {args.package} not in the Termux index for {termux_arch}")
        return 1

    names = resolve_depends(index, args.package)
    log(f"Resolved {len(names)} packages")

    # Extract every relevant package, keeping only ELF shared objects and the
    # QEMU executable; also collect the QEMU data directory from qemu-common.
    files: dict[str, tuple[str, bytes | str]] = {}
    qemu_pkg = index[args.package]["Filename"]
    qemu_bin_path = None
    for name in names:
        url = f"{REPO}/{index[name]['Filename']}"
        log(f"  {name} ({int(index[name].get('Size', 0)) // 1024} KiB)")
        deb = fetch(url, cache=args.cache if args.keep else os.path.join(args.cache, "index"))
        members = read_deb(deb)
        for path, (kind, payload) in members.items():
            if path.startswith("data/data/com.termux/files/usr/lib/") and ".so" in posixpath.basename(path):
                files[path] = (kind, payload)
            elif path.startswith("data/data/com.termux/files/usr/share/qemu/") and name == "qemu-common":
                files[path] = (kind, payload)
        if index[name]["Filename"] == qemu_pkg:
            for path, (kind, payload) in members.items():
                if path.endswith("/bin/qemu-system-aarch64") and kind == "file":
                    qemu_bin_path = path
                    files[path] = (kind, payload)

    if qemu_bin_path is None:
        log("error: qemu-system-aarch64 binary not found in its package")
        return 1

    # Resolve symlinked libraries to their real contents.
    lib_root = "data/data/com.termux/files/usr/lib/"
    resolved: dict[str, bytes] = {}
    for path, (kind, payload) in files.items():
        if not path.startswith(lib_root) or not isinstance(payload, (bytes, str)):
            continue
        if kind == "link":
            target = posixpath.normpath(posixpath.join(posixpath.dirname(path), payload))
            if target in files and files[target][0] == "file":
                resolved[posixpath.basename(path)] = files[target][1]
            continue
        if kind in ("file", "hardlink"):
            resolved[posixpath.basename(path)] = payload

    # Walk DT_NEEDED to find the real closure from the QEMU executable.
    qemu_bytes = files[qemu_bin_path][1]
    assert isinstance(qemu_bytes, bytes)
    closure: set[str] = set()
    frontier = [("qemu-system-aarch64", qemu_bytes)]
    missing: set[str] = set()
    needed_by: dict[str, list[str]] = {}
    while frontier:
        label, data = frontier.pop()
        info = elf_info(data)
        for need in info["needed"]:
            needed_by.setdefault(need, []).append(label)
            if need in closure or need in missing:
                continue
            if need in resolved:
                closure.add(need)
                frontier.append((need, resolved[need]))
            elif need in SYSTEM_LIBS:
                continue
            else:
                missing.add(need)
    if missing:
        log("error: unresolved DT_NEEDED: " + ", ".join(sorted(missing)))
        return 1
    log(f"{len(closure)} shared libraries needed by QEMU")

    # New file names: every file ends in .so; SONAMEs and DT_NEEDED are rewritten.
    def new_name(old: str) -> str:
        return old + ".so"

    out_dir = os.path.join(args.jni_dir, abi)
    if os.path.isdir(out_dir):
        shutil.rmtree(out_dir)
    os.makedirs(out_dir, exist_ok=True)
    out_exe = os.path.join(out_dir, "libqemu-system-aarch64.so")
    total = 0

    def patch(src_name: str, data: bytes, dst_name: str, needed: list[str]) -> None:
        nonlocal total
        dst = os.path.join(out_dir, dst_name)
        with open(dst, "wb") as f:
            f.write(data)
        os.chmod(dst, 0o755)
        for need in needed:
            if need in closure:
                run_patchelf("--replace-needed", need, new_name(need), dst)
        # Replace SONAME with the new name so dependants and debuggers agree.
        if src_name in closure:
            run_patchelf("--set-soname", dst_name, dst)
        run_patchelf("--set-rpath", "$ORIGIN", dst)
        total += os.path.getsize(dst)

    qinfo = elf_info(qemu_bytes)
    if qinfo["interp"] != "/system/bin/linker64":
        log(f"warning: QEMU interpreter is {qinfo['interp']!r}, expected /system/bin/linker64")
    patch("qemu-system-aarch64", qemu_bytes, "libqemu-system-aarch64.so", qinfo["needed"])

    for lib in sorted(closure):
        data = resolved[lib]
        info = elf_info(data)
        patch(lib, data, new_name(lib), info["needed"])

    # Verify every dependency of the executable and of every library is
    # present in the output (or a system library).
    present = set(os.listdir(out_dir))
    for fname in sorted(present):
        data = open(os.path.join(out_dir, fname), "rb").read()
        for need in elf_info(data)["needed"]:
            if need not in present and need not in SYSTEM_LIBS:
                log(f"error: {fname} still needs {need}, which is not in {out_dir}")
                return 1

    # Data files QEMU needs at run time (firmware + VNC keymaps).
    assets_qemu = os.path.join(args.assets_dir, "qemu")
    if os.path.isdir(assets_qemu):
        shutil.rmtree(assets_qemu)
    os.makedirs(os.path.join(assets_qemu, "keymaps"), exist_ok=True)
    qemu_share = "data/data/com.termux/files/usr/share/qemu/"
    for path, (kind, payload) in files.items():
        if not path.startswith(qemu_share) or not isinstance(payload, bytes):
            continue
        rel = path[len(qemu_share):]
        if rel == "edk2-aarch64-code.fd":
            with open(os.path.join(assets_qemu, "edk2-aarch64-code.fd"), "wb") as f:
                f.write(payload)
        elif "/" not in rel and rel.endswith(".rom"):
            # Option ROMs (efi-virtio.rom, pxe-*.rom, ...): QEMU looks them up
            # in the -L directory when it realizes PCI devices such as
            # virtio-net-pci.
            with open(os.path.join(assets_qemu, rel), "wb") as f:
                f.write(payload)
        elif rel.startswith("keymaps/") and "/" not in rel[len("keymaps/"):]:
            with open(os.path.join(assets_qemu, "keymaps", posixpath.basename(rel)), "wb") as f:
                f.write(payload)

    meta = {
        "dataVersion": 2,
        "abi": abi,
        "termux_arch": termux_arch,
        "package": args.package,
        "version": index[args.package]["Version"],
        "libraries": len(present),
        "bytes": total,
    }
    with open(os.path.join(assets_qemu, "manifest.json"), "w") as f:
        json.dump(meta, f, indent=2)
    log(f"Wrote {out_dir}: {len(present)} libraries, {total / 1e6:.1f} MB uncompressed")
    log(f"Wrote {assets_qemu} (firmware + option ROMs + keymaps)")
    if not args.keep:
        shutil.rmtree(os.path.join(args.cache, "index"), ignore_errors=True)
    return 0


if __name__ == "__main__":
    sys.exit(main())
