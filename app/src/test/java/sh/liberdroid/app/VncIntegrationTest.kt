// SPDX-License-Identifier: GPL-3.0-or-later
package sh.liberdroid.app

import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Optional integration test against a real QEMU display running the LiberNT
 * ARM64 desktop (see scripts/qemu-boot-test.sh on a Linux host):
 *
 *   VNC_PORT=5933 ./gradlew testDebugUnitTest --tests sh.liberdroid.app.VncIntegrationTest
 *
 * It checks the RFB handshake and Raw framebuffer decode, then double-clicks
 * the "This PC" desktop icon and types into File Explorer's search box, so
 * both pointer and keyboard input are exercised. Skipped when VNC_PORT is unset.
 */
class VncIntegrationTest {
    private class State {
        val lock = Any()
        var frames = 0
        var pixels: IntArray? = null
        var width = 0
        var height = 0
        val first = CountDownLatch(1)
    }

    private fun savePpm(file: File, pixels: IntArray, w: Int, h: Int) {
        file.parentFile?.mkdirs()
        FileOutputStream(file).use { out ->
            out.write("P6\n$w $h\n255\n".toByteArray())
            val row = ByteArray(w * 3)
            for (y in 0 until h) {
                var o = 0
                for (x in 0 until w) {
                    val p = pixels[y * w + x]
                    row[o++] = ((p shr 16) and 0xff).toByte()
                    row[o++] = ((p shr 8) and 0xff).toByte()
                    row[o++] = (p and 0xff).toByte()
                }
                out.write(row)
            }
        }
    }

    private fun snapshot(st: State): IntArray = synchronized(st.lock) {
        st.pixels?.copyOf() ?: IntArray(0)
    }

    /** Asks for a full framebuffer update and returns the resulting screen. */
    private fun fullUpdate(client: VncClient, st: State): IntArray {
        val before = synchronized(st.lock) { st.frames }
        client.requestUpdate(full = true)
        val deadline = System.currentTimeMillis() + 15_000
        while (System.currentTimeMillis() < deadline) {
            val frames = synchronized(st.lock) { st.frames }
            if (frames > before) break
            Thread.sleep(50)
        }
        Thread.sleep(150)
        return snapshot(st)
    }

    @Test
    fun connectsAndSendsInput() {
        val port = System.getenv("VNC_PORT")?.toIntOrNull() ?: 0
        assumeTrue("Set VNC_PORT to a running QEMU VNC display (e.g. 5933)", port > 0)
        val st = State()
        val client = VncClient("127.0.0.1", port, object : VncClient.Listener {
            override fun onConnected(width: Int, height: Int) {
            }

            override fun onFrame(pixels: IntArray, width: Int, height: Int) {
                synchronized(st.lock) {
                    st.frames++
                    st.pixels = pixels.copyOf()
                    st.width = width
                    st.height = height
                }
                st.first.countDown()
            }

            override fun onDisconnected(reason: String?) {
            }
        })
        try {
            client.start()
            assertTrue("no framebuffer update within 150s", st.first.await(150, TimeUnit.SECONDS))
            // The VNC server accepts connections as soon as QEMU starts; give
            // LiberNT's desktop time to finish booting under TCG.
            Thread.sleep(70_000)
            val frame1 = fullUpdate(client, st)
            val w = synchronized(st.lock) { st.width }
            val h = synchronized(st.lock) { st.height }
            assertTrue("unexpected framebuffer ${w}x$h", w > 0 && h > 0)
            savePpm(File("build/vnc-test-1.ppm"), frame1, w, h)

            // Double-click "This PC" on the desktop (around 28,18 in 800x600).
            client.pointer(0, 28, 18)
            Thread.sleep(300)
            repeat(2) {
                client.pointer(1, 28, 18)
                Thread.sleep(90)
                client.pointer(0, 28, 18)
                Thread.sleep(160)
            }
            Thread.sleep(5000)
            val frame2 = fullUpdate(client, st)
            savePpm(File("build/vnc-test-2.ppm"), frame2, w, h)
            var explorerDiff = 0
            for (i in frame1.indices) if (frame1[i] != frame2[i]) explorerDiff++
            assertTrue("double-clicking This PC changed only $explorerDiff pixels", explorerDiff > 100_000)

            // Click File Explorer's search box and type "abc".
            client.pointer(1, 605, 64)
            Thread.sleep(80)
            client.pointer(0, 605, 64)
            Thread.sleep(600)
            for (ch in "abc") {
                Keysym.typeChar(client, ch)
                Thread.sleep(150)
            }
            Thread.sleep(3000)
            val frame3 = fullUpdate(client, st)
            savePpm(File("build/vnc-test-3.ppm"), frame3, w, h)
            var searchBoxDiff = 0
            for (y in 44 until minOf(96, h)) {
                for (x in 400 until minOf(780, w)) {
                    val i = y * w + x
                    if (frame2[i] != frame3[i]) searchBoxDiff++
                }
            }
            assertTrue("typing into the search box changed only $searchBoxDiff pixels", searchBoxDiff > 20)
        } finally {
            client.shutdown()
        }
    }
}
