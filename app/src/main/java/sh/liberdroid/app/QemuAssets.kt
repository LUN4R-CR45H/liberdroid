// SPDX-License-Identifier: GPL-3.0-or-later
package sh.liberdroid.app

import android.content.Context
import java.io.File
import java.io.FileNotFoundException
import java.io.FileOutputStream

/** Extracts the QEMU data directory (EDK2 firmware and VNC keymaps) from assets. */
object QemuAssets {
    private const val ASSET_ROOT = "qemu"

    fun ensureExtracted(context: Context): File {
        val dest = File(context.filesDir, "qemu")
        val stamp = File(dest, ".stamp")
        val manifest = readAssetText(context, "$ASSET_ROOT/manifest.json")
        if (stamp.isFile && stamp.readText() == manifest &&
            File(dest, "edk2-aarch64-code.fd").isFile &&
            File(dest, "efi-virtio.rom").isFile
        ) {
            return dest
        }
        if (dest.exists()) dest.deleteRecursively()
        dest.mkdirs()
        copyAssetDir(context, ASSET_ROOT, dest)
        stamp.writeText(manifest)
        return dest
    }

    private fun readAssetText(context: Context, path: String): String =
        context.assets.open(path).bufferedReader(Charsets.UTF_8).use { it.readText() }

    /**
     * Copies an asset directory recursively. Whether an entry is a file is
     * decided by trying to open it as a stream: AssetManager.list() cannot be
     * used for that, because newer Android releases return an empty array
     * (instead of null) for a file asset, which would turn firmware files into
     * empty directories.
     */
    private fun copyAssetDir(context: Context, assetPath: String, dest: File) {
        val manager = context.assets
        val entries = manager.list(assetPath) ?: return
        dest.mkdirs()
        for (name in entries) {
            val childPath = "$assetPath/$name"
            val childDest = File(dest, name)
            try {
                manager.open(childPath).use { input ->
                    FileOutputStream(childDest).use { out ->
                        val buf = ByteArray(1 shl 20)
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                        }
                    }
                }
            } catch (e: FileNotFoundException) {
                // A directory asset cannot be opened as a file.
                copyAssetDir(context, childPath, childDest)
            }
        }
    }
}
