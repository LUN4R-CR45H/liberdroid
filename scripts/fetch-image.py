#!/usr/bin/env python3
# Copyright (C) 2026 LiberDroid contributors
# SPDX-License-Identifier: GPL-3.0-or-later
"""Fetch the current LiberNT ARM64 disk image on a computer.

Reads https://libernt.com/download, finds the ARM64 ZIP link and the SHA-256
published next to it, downloads it, verifies the hash, and unpacks LiberNT.img.
Used for host-side QEMU testing; the Android app has the same logic in
LiberntImage.kt. The image is never stored in this repository.
"""
from __future__ import annotations

import argparse
import hashlib
import os
import re
import sys
import urllib.request
import zipfile

PAGE = "https://libernt.com/download"
LINK_RE = re.compile(r'href="(/download/go/(LiberNT-img-clang-arm64-release-[0-9a-f]+\.zip))"')
USER_AGENT = "LiberDroid-fetch-image"


def log(msg: str) -> None:
    print(msg, file=sys.stderr, flush=True)


def find_release() -> tuple[str, str, str]:
    log(f"Reading {PAGE}")
    req = urllib.request.Request(PAGE, headers={"User-Agent": USER_AGENT})
    with urllib.request.urlopen(req, timeout=30) as r:
        html = r.read().decode("utf-8", "replace")
    m = LINK_RE.search(html)
    if not m:
        raise SystemExit("No ARM64 image link found on the download page")
    path, name = m.group(1), m.group(2)
    sm = re.search(r"([0-9a-f]{64})\s+" + re.escape(name), html)
    if not sm:
        raise SystemExit(f"No published SHA-256 found for {name}")
    return name, "https://libernt.com" + path, sm.group(1)


def sha256_file(path: str) -> str:
    h = hashlib.sha256()
    with open(path, "rb") as f:
        while True:
            b = f.read(1 << 20)
            if not b:
                break
            h.update(b)
    return h.hexdigest()


def download(url: str, dest: str) -> None:
    req = urllib.request.Request(url, headers={"User-Agent": USER_AGENT})
    with urllib.request.urlopen(req, timeout=60) as r:
        total = int(r.headers.get("Content-Length") or 0)
        done = 0
        last = 0
        with open(dest + ".part", "wb") as f:
            while True:
                chunk = r.read(1 << 20)
                if not chunk:
                    break
                f.write(chunk)
                done += len(chunk)
                if done - last >= 8 << 20 or done == total:
                    last = done
                    log(f"  {done / 1e6:.1f}/{total / 1e6:.1f} MB" if total else f"  {done / 1e6:.1f} MB")
    os.replace(dest + ".part", dest)


def unpack_image(zip_path: str, out_path: str) -> None:
    tmp = out_path + ".tmp"
    with zipfile.ZipFile(zip_path) as z:
        names = [n for n in z.namelist() if n.lower().endswith(".img")]
        if not names:
            raise SystemExit("The zip contains no .img disk image")
        info = z.getinfo(names[0])
        log(f"Unpacking {names[0]} ({info.file_size / 1e9:.2f} GB)")
        with z.open(info) as src, open(tmp, "wb") as dst:
            while True:
                b = src.read(1 << 20)
                if not b:
                    break
                dst.write(b)
    with open(tmp, "rb") as f:
        head = f.read(512)
    if len(head) < 512 or head[510:512] != b"\x55\xaa" or not any(
        head[446 + i * 16 + 4] in (0x07, 0x0B, 0x0C) for i in range(4)
    ):
        os.unlink(tmp)
        raise SystemExit("Unpacked file is not an MBR disk with an NTFS partition")
    os.replace(tmp, out_path)


def main() -> int:
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument("--out", default="LiberNT.img", help="output image path (default: ./LiberNT.img)")
    ap.add_argument("--zip", help="use an already downloaded zip instead of downloading again")
    ap.add_argument("--verify-only", action="store_true", help="only look up the release and check the zip hash")
    args = ap.parse_args()

    name, url, sha = find_release()
    log(f"Current ARM64 build: {name}")
    log(f"Published SHA-256:   {sha}")

    zip_path = args.zip or (args.out + ".zip")
    if args.zip:
        actual = sha256_file(args.zip)
        if actual != sha:
            raise SystemExit(f"SHA-256 mismatch: published {sha}, file {actual}")
        log("Zip SHA-256 matches the published checksum")
    elif not (os.path.exists(zip_path) and sha256_file(zip_path) == sha):
        log(f"Downloading {url}")
        download(url, zip_path)
        actual = sha256_file(zip_path)
        if actual != sha:
            raise SystemExit(f"SHA-256 mismatch: published {sha}, downloaded {actual}")
        log("Download verified")

    if not args.verify_only:
        unpack_image(zip_path, args.out)
        log(f"Wrote {args.out}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
