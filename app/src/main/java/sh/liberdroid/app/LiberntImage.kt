// SPDX-License-Identifier: GPL-3.0-or-later
package sh.liberdroid.app

import android.content.Context
import android.net.Uri
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.Locale
import java.util.zip.ZipInputStream

/**
 * The LiberNT image is never part of the APK or the repository. The user
 * either lets the app download the current ARM64 build from libernt.com or
 * picks an image (or zip) they already have.
 */
object LiberntImage {
    const val PAGE_URL = "https://libernt.com/download"
    private const val MIN_DISK_BYTES = 512L * 1024 * 1024

    data class Release(val name: String, val url: String, val sha256: String)

    fun imageFile(context: Context): File = File(File(context.filesDir, "libernt"), "LiberNT.img")

    fun isReady(context: Context): Boolean = imageFile(context).let {
        it.isFile && it.length() >= MIN_DISK_BYTES && validateDisk(it)
    }

    /** An MBR disk with an NTFS (0x07) or FAT (0x0b/0x0c) partition. */
    fun validateDisk(file: File): Boolean {
        if (!file.isFile || file.length() < MIN_DISK_BYTES) return false
        val head = ByteArray(512)
        FileInputStream(file).use { input ->
            var got = 0
            while (got < head.size) {
                val n = input.read(head, got, head.size - got)
                if (n < 0) return false
                got += n
            }
        }
        if (head[510] != 0x55.toByte() || head[511] != 0xAA.toByte()) return false
        for (i in 0 until 4) {
            val type = head[446 + i * 16 + 4].toInt() and 0xFF
            if (type == 0x07 || type == 0x0B || type == 0x0C) return true
        }
        return false
    }

    /** Looks up the current ARM64 zip and its published SHA-256 on libernt.com. */
    fun findRelease(): Release {
        val html = URL(PAGE_URL).openConnection().let { it as HttpURLConnection }.run {
            connectTimeout = 20_000
            readTimeout = 30_000
            setRequestProperty("User-Agent", "LiberDroid")
            try {
                val code = responseCode
                if (code != 200) throw IOException("libernt.com answered HTTP $code")
                inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            } finally {
                disconnect()
            }
        }
        val link = Regex("href=\"(/download/go/LiberNT-img-clang-arm64-release-[0-9a-f]+\\.zip)\"")
            .find(html)?.groupValues?.get(1)
            ?: throw IOException("No ARM64 image link found on $PAGE_URL")
        val name = link.substringAfterLast('/')
        val sha = Regex("([0-9a-f]{64})\\s+" + Regex.escape(name))
            .find(html)?.groupValues?.get(1)
            ?: throw IOException("No published SHA-256 found for $name")
        return Release(name, "https://libernt.com$link", sha)
    }

    /** Downloads, verifies and unpacks the current ARM64 image. Blocking. */
    fun download(
        context: Context,
        progress: (bytes: Long, total: Long) -> Unit,
        onStep: (String) -> Unit,
    ): File {
        onStep("Finding the current LiberNT ARM64 build...")
        val release = findRelease()
        val dir = File(context.filesDir, "libernt").apply { mkdirs() }
        val zip = File(context.cacheDir, "libernt-download.zip")
        onStep("Downloading ${release.name}...")
        downloadTo(release.url, zip, progress)
        onStep("Verifying SHA-256...")
        val actual = sha256(zip)
        if (!actual.equals(release.sha256, ignoreCase = true)) {
            zip.delete()
            throw IOException("SHA-256 mismatch: published ${release.sha256}, downloaded $actual")
        }
        onStep("Unpacking the disk image...")
        val target = imageFile(context)
        val tmp = File(dir, "LiberNT.img.tmp")
        extractImage(zip, tmp, progress)
        zip.delete()
        finish(tmp, target)
        saveMetadata(dir, release.name, release.sha256, "libernt.com")
        return target
    }

    /** Imports a user-supplied image or zip from a content URI. Blocking. */
    fun import(context: Context, uri: Uri, progress: (bytes: Long, total: Long) -> Unit): File {
        val resolver = context.contentResolver
        val dir = File(context.filesDir, "libernt").apply { mkdirs() }
        val tmp = File(dir, "LiberNT.img.tmp")
        val total = contentSize(context, uri)
        resolver.openInputStream(uri)?.use { raw ->
            BufferedInputStream(raw, 1 shl 20).use { input ->
                input.mark(8)
                val magic = ByteArray(4)
                var got = 0
                while (got < 4) {
                    val n = input.read(magic, got, 4 - got)
                    if (n < 0) break
                    got += n
                }
                input.reset()
                val isZip = got == 4 && magic[0] == 'P'.code.toByte() &&
                    magic[1] == 'K'.code.toByte() && magic[2] == 3.toByte() && magic[3] == 4.toByte()
                if (isZip) {
                    // Wrap the already-open stream in a zip reader.
                    extractFromZip(input, tmp, progress) { rawTotal ->
                        if (total > 0) total else rawTotal
                    }
                } else {
                    copyStream(input, tmp, progress) { total }
                }
            }
        } ?: throw IOException("Cannot open the selected file")
        finish(tmp, imageFile(context))
        saveMetadata(dir, uri.lastPathSegment ?: "local file", "", "local")
        return imageFile(context)
    }

    private fun finish(tmp: File, target: File) {
        if (!validateDisk(tmp)) {
            tmp.delete()
            throw IOException("Not a LiberNT disk image (expected an MBR disk with an NTFS partition)")
        }
        if (target.exists() && !target.delete()) throw IOException("Cannot replace ${target.name}")
        if (!tmp.renameTo(target)) throw IOException("Cannot move the image into place")
    }

    private fun saveMetadata(dir: File, name: String, sha256: String, source: String) {
        val json = "{\"name\":${jsonString(name)},\"sha256\":${jsonString(sha256)},\"source\":${jsonString(source)}}"
        File(dir, "image.json").writeText(json)
    }

    private fun jsonString(s: String): String =
        "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\""

    private fun downloadTo(url: String, dest: File, progress: (Long, Long) -> Unit) {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            instanceFollowRedirects = true
            connectTimeout = 20_000
            readTimeout = 60_000
            setRequestProperty("User-Agent", "LiberDroid")
            setRequestProperty("Accept", "*/*")
        }
        try {
            val code = conn.responseCode
            if (code != 200) throw IOException("Download failed: HTTP $code")
            val total = conn.contentLengthLong
            FileOutputStream(dest).use { out ->
                conn.inputStream.use { input ->
                    copyStream(input, out, progress) { total }
                }
            }
        } finally {
            conn.disconnect()
        }
    }

    private fun extractImage(zip: File, tmp: File, progress: (Long, Long) -> Unit) {
        FileInputStream(zip).use { fis ->
            BufferedInputStream(fis, 1 shl 20).use { bis ->
                extractFromZip(bis, tmp, progress) { -1L }
            }
        }
    }

    private fun extractFromZip(
        input: InputStream,
        tmp: File,
        progress: (Long, Long) -> Unit,
        totalOf: (Long) -> Long,
    ) {
        ZipInputStream(BufferedInputStream(input, 1 shl 20)).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                if (!entry.isDirectory && entry.name.lowercase(Locale.ROOT).endsWith(".img")) {
                    FileOutputStream(tmp).use { out ->
                        copyStream(zip, out, progress) { totalOf(entry.size) }
                    }
                    return
                }
            }
        }
        throw IOException("The zip contains no .img disk image")
    }

    private fun copyStream(
        input: InputStream,
        dest: File,
        progress: (Long, Long) -> Unit,
        totalOf: () -> Long,
    ) {
        FileOutputStream(dest).use { out -> copyStream(input, out, progress, totalOf) }
    }

    private fun copyStream(
        input: InputStream,
        out: java.io.OutputStream,
        progress: (Long, Long) -> Unit,
        totalOf: () -> Long,
    ) {
        val buf = ByteArray(1 shl 20)
        var copied = 0L
        var total = totalOf()
        var lastReport = 0L
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            out.write(buf, 0, n)
            copied += n
            if (total <= 0) total = totalOf()
            if (copied - lastReport >= 4L * 1024 * 1024 || copied == total) {
                lastReport = copied
                progress(copied, total)
            }
        }
        out.flush()
        progress(copied, total)
    }

    private fun contentSize(context: Context, uri: Uri): Long {
        return try {
            context.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else -1L
            } ?: -1L
        } catch (_: Exception) {
            -1L
        }
    }

    private fun sha256(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { input ->
            val buf = ByteArray(1 shl 20)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }
}
