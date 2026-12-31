// SPDX-License-Identifier: GPL-3.0-or-later
package sh.liberdroid.app

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException

/**
 * A small RFB (VNC) 3.8 client that only requests Raw framebuffer updates.
 * QEMU's -vnc server speaks this; keeping the client to one encoding makes
 * the protocol code small enough to audit and avoids zlib/tight decoders.
 */
class VncClient(
    private val host: String,
    private val port: Int,
    private val listener: Listener,
) : Thread("VncClient") {

    interface Listener {
        fun onConnected(width: Int, height: Int)
        fun onFrame(pixels: IntArray, width: Int, height: Int)
        fun onDisconnected(reason: String?)
    }

    @Volatile private var socket: Socket? = null
    @Volatile private var output: BufferedOutputStream? = null

    @Volatile var width: Int = 0
        private set
    @Volatile var height: Int = 0
        private set

    @Volatile private var closed = false

    // Socket writes go through this single thread: pointer/key events come
    // from the UI thread and Android forbids network I/O there
    // (NetworkOnMainThreadException). One writer also keeps protocol order.
    private val writer = Executors.newSingleThreadExecutor { r ->
        Thread(r, "VncWriter").apply { isDaemon = true }
    }

    private fun enqueue(block: () -> Unit) {
        if (closed) return
        try {
            writer.execute(block)
        } catch (_: RejectedExecutionException) {
        }
    }

    fun shutdown() {
        closed = true
        try {
            writer.shutdown()
        } catch (_: Throwable) {
        }
        try {
            socket?.close()
        } catch (_: IOException) {
        }
    }

    fun requestUpdate(full: Boolean = false) {
        enqueue {
            synchronized(this) {
                val out = output ?: return@synchronized
                if (closed || width == 0 || height == 0) return@synchronized
                try {
                    writeU8(out, 3) // FramebufferUpdateRequest
                    writeU8(out, if (full) 0 else 1)
                    writeU16(out, 0)
                    writeU16(out, 0)
                    writeU16(out, width)
                    writeU16(out, height)
                    out.flush()
                } catch (_: IOException) {
                }
            }
        }
    }

    /** buttonMask bits: 1 = left, 2 = middle, 4 = right, 8 = wheel up, 16 = wheel down. */
    fun pointer(buttonMask: Int, x: Int, y: Int) {
        enqueue {
            synchronized(this) {
                val out = output ?: return@synchronized
                if (closed || width == 0 || height == 0) return@synchronized
                try {
                    writeU8(out, 5) // PointerEvent
                    writeU8(out, buttonMask and 0xff)
                    writeU16(out, x.coerceIn(0, maxOf(0, width - 1)))
                    writeU16(out, y.coerceIn(0, maxOf(0, height - 1)))
                    out.flush()
                } catch (_: IOException) {
                }
            }
        }
    }

    fun key(keysym: Int, down: Boolean) {
        enqueue {
            synchronized(this) {
                val out = output ?: return@synchronized
                if (closed || width == 0 || height == 0) return@synchronized
                try {
                    writeU8(out, 4) // KeyEvent
                    writeU8(out, if (down) 1 else 0)
                    writeU8(out, 0)
                    writeU8(out, 0)
                    writeU32(out, keysym)
                    out.flush()
                } catch (_: IOException) {
                }
            }
        }
    }

    fun tapKey(keysym: Int) {
        key(keysym, true)
        key(keysym, false)
    }

    override fun run() {
        var reason: String? = null
        try {
            val s = Socket()
            s.tcpNoDelay = true
            s.connect(InetSocketAddress(host, port), 5000)
            socket = s
            val input = BufferedInputStream(s.getInputStream(), 1 shl 16)
            val out = BufferedOutputStream(s.getOutputStream(), 4096)
            output = out
            handshake(input, out)
            readLoop(input, out)
        } catch (e: Exception) {
            if (!closed) reason = e.message ?: e.javaClass.simpleName
        } finally {
            val wasClosed = closed
            closed = true
            try {
                socket?.close()
            } catch (_: IOException) {
            }
            output = null
            try {
                writer.shutdown()
            } catch (_: Throwable) {
            }
            listener.onDisconnected(if (wasClosed) null else reason)
        }
    }

    private fun handshake(input: InputStream, out: BufferedOutputStream) {
        val banner = ByteArray(12)
        readFully(input, banner, 0, 12)
        val text = String(banner, Charsets.US_ASCII)
        if (!text.startsWith("RFB ")) throw IOException("Not a VNC server: $text")
        out.write("RFB 003.008\n".toByteArray(Charsets.US_ASCII))
        out.flush()

        val nTypes = readU8(input)
        if (nTypes == 0) {
            val reason = readString(input)
            throw IOException("VNC server refused the connection: $reason")
        }
        val types = ByteArray(nTypes)
        readFully(input, types, 0, nTypes)
        if (types.none { it.toInt() == 1 }) {
            throw IOException("VNC server requires authentication (types: ${types.joinToString(",")})")
        }
        writeU8(out, 1) // security type None (RFB 3.8: one byte)
        out.flush()
        val result = readU32(input)
        if (result != 0L) {
            val reason = readString(input)
            throw IOException("VNC authentication failed: $reason")
        }

        writeU8(out, 1) // ClientInit: shared session
        out.flush()

        width = readU16(input)
        height = readU16(input)
        if (width <= 0 || height <= 0 || width > 8192 || height > 8192) {
            throw IOException("Unsupported VNC framebuffer ${width}x$height")
        }
        // Server's pixel format is replaced right below; skip it.
        val serverFormat = ByteArray(16)
        readFully(input, serverFormat, 0, 16)
        val nameLen = readU32(input)
        skipFully(input, nameLen.toLong())

        // Ask for 32bpp little-endian true colour with red in the low byte:
        // QEMU sends R,G,B,0 bytes, which turns straight into ARGB ints.
        writeU8(out, 0) // SetPixelFormat
        writeU8(out, 0)
        writeU8(out, 0)
        writeU8(out, 0)
        writeU8(out, 32) // bits per pixel
        writeU8(out, 24) // depth
        writeU8(out, 0)  // big endian
        writeU8(out, 1)  // true colour
        writeU16(out, 255) // red max
        writeU16(out, 255) // green max
        writeU16(out, 255) // blue max
        writeU8(out, 0)   // red shift
        writeU8(out, 8)   // green shift
        writeU8(out, 16)  // blue shift
        writeU8(out, 0)
        writeU8(out, 0)
        writeU8(out, 0)

        writeU8(out, 2) // SetEncodings: Raw only
        writeU8(out, 0)
        writeU16(out, 1)
        writeU32(out, 0)
        out.flush()

        pixels = IntArray(width * height)
        requestUpdate(full = true)
        listener.onConnected(width, height)
    }

    private var pixels = IntArray(0)
    private var rectBytes = ByteArray(0)

    private fun readLoop(input: InputStream, out: BufferedOutputStream) {
        while (!closed) {
            when (val type = input.read()) {
                -1 -> throw IOException("VNC server closed the connection")
                0 -> { // FramebufferUpdate
                    readU8(input) // padding
                    val rects = readU16(input)
                    var changed = false
                    repeat(rects) {
                        val x = readU16(input)
                        val y = readU16(input)
                        val w = readU16(input)
                        val h = readU16(input)
                        val encoding = readU32(input)
                        if (encoding != 0L) throw IOException("Unexpected VNC encoding $encoding")
                        if (w == 0 || h == 0) return@repeat
                        if (x + w > width || y + h > height) {
                            throw IOException("VNC rectangle $x,$y ${w}x$h outside ${width}x$height")
                        }
                        val bytes = w * h * 4
                        if (rectBytes.size < bytes) rectBytes = ByteArray(bytes)
                        readFully(input, rectBytes, 0, bytes)
                        var src = 0
                        for (row in 0 until h) {
                            var dst = (y + row) * width + x
                            for (col in 0 until w) {
                                val r = rectBytes[src].toInt() and 0xff
                                val g = rectBytes[src + 1].toInt() and 0xff
                                val b = rectBytes[src + 2].toInt() and 0xff
                                pixels[dst++] = (0xff shl 24) or (r shl 16) or (g shl 8) or b
                                src += 4
                            }
                        }
                        changed = true
                    }
                    if (changed) listener.onFrame(pixels, width, height)
                    requestUpdate(full = false)
                }
                1 -> { // SetColourMapEntries
                    readU8(input)
                    readU16(input)
                    val count = readU16(input)
                    skipFully(input, count * 6L)
                }
                2 -> { // Bell
                }
                3 -> { // ServerCutText
                    readU8(input)
                    readU8(input)
                    readU8(input)
                    val len = readU32(input)
                    skipFully(input, len.toLong())
                }
                else -> throw IOException("Unknown VNC server message $type")
            }
        }
    }

    companion object {
        private fun readU8(input: InputStream): Int {
            val b = input.read()
            if (b < 0) throw IOException("VNC connection closed")
            return b
        }

        private fun readU16(input: InputStream): Int =
            (readU8(input) shl 8) or readU8(input)

        private fun readU32(input: InputStream): Long =
            (readU16(input).toLong() shl 16) or readU16(input).toLong()

        private fun readString(input: InputStream): String {
            val len = readU32(input).toInt()
            if (len < 0 || len > 1 shl 20) throw IOException("Bad VNC string length $len")
            val buf = ByteArray(len)
            readFully(input, buf, 0, len)
            return String(buf, Charsets.UTF_8)
        }

        private fun readFully(input: InputStream, buf: ByteArray, off: Int, len: Int) {
            var got = 0
            while (got < len) {
                val n = input.read(buf, off + got, len - got)
                if (n < 0) throw IOException("VNC connection closed")
                got += n
            }
        }

        private fun skipFully(input: InputStream, len: Long) {
            var left = len
            val scratch = ByteArray(4096)
            while (left > 0) {
                val n = input.read(scratch, 0, minOf(left, scratch.size.toLong()).toInt())
                if (n < 0) throw IOException("VNC connection closed")
                left -= n
            }
        }

        private fun writeU8(out: BufferedOutputStream, v: Int) {
            out.write(v and 0xff)
        }

        private fun writeU16(out: BufferedOutputStream, v: Int) {
            out.write((v shr 8) and 0xff)
            out.write(v and 0xff)
        }

        private fun writeU32(out: BufferedOutputStream, v: Int) {
            out.write((v ushr 24) and 0xff)
            out.write((v ushr 16) and 0xff)
            out.write((v ushr 8) and 0xff)
            out.write(v and 0xff)
        }
    }
}
