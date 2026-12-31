// SPDX-License-Identifier: GPL-3.0-or-later
package sh.liberdroid.app

import android.content.Context
import java.io.File
import java.io.FileOutputStream

/** Extracts the QEMU data directory (EDK2 firmware and VNC keymaps) from assets. */
object QemuAssets {
    private const val ASSET_ROOT = "qemu"

    fun ensureExtracted(context: Context): File {
        val dest = File(context.filesDir, "qemu")
        val stamp = File(dest, ".stamp")
        val manifest = readAssetText(context, "$ASSET_ROOT/manifest.json")
        if (stamp.isFile && stamp.readText() == manifest && File(dest, "edk2-aarch64-code.fd").isFile) {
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

    private fun copyAssetDir(context: Context, assetPath: String, dest: File) {
        val manager = context.assets
        val entries = manager.list(assetPath) ?: return
        dest.mkdirs()
        for (name in entries) {
            val childPath = "$assetPath/$name"
            val childDest = File(dest, name)
            val children = manager.list(childPath)
            if (children != null && children.isNotEmpty()) {
                copyAssetDir(context, childPath, childDest)
            } else if (children != null) {
                // An empty directory.
                childDest.mkdirs()
            } else {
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
            }
        }
    }
}
