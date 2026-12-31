// SPDX-License-Identifier: GPL-3.0-or-later
package sh.liberdroid.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.os.Build
import android.os.IBinder
import java.io.File
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

/** Owns the QEMU process so LiberNT keeps running while the app is in the background. */
class LiberntService : Service() {

    interface Listener {
        fun onQemuReady(port: Int)
        fun onQemuError(message: String)
        fun onQemuExited(code: Int)
    }

    companion object {
        const val ACTION_STOP = "sh.liberdroid.app.action.STOP"
        private const val CHANNEL_ID = "libernt"
        private const val NOTIF_ID = 42

        private val listeners = CopyOnWriteArrayList<Listener>()

        @Volatile
        var instance: LiberntService? = null
            private set

        fun addListener(listener: Listener) {
            listeners.addIfAbsent(listener)
            val port = instance?.vncPort ?: -1
            if (port > 0) listener.onQemuReady(port)
        }

        fun removeListener(listener: Listener) {
            listeners.remove(listener)
        }

        fun requestStart(context: Context) {
            val intent = Intent(context, LiberntService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun requestStop(context: Context) {
            context.startService(Intent(context, LiberntService::class.java).setAction(ACTION_STOP))
        }
    }

    @Volatile
    var vncPort: Int = -1
        private set

    @Volatile
    private var stopping = false
    private var process: Process? = null
    private var worker: Thread? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        instance = this
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopping = true
            killQemu()
            stopSelf()
            return START_NOT_STICKY
        }
        startForeground(NOTIF_ID, buildNotification("Starting LiberNT..."))
        if (worker == null) {
            stopping = false
            val thread = Thread({ runQemu() }, "LiberntQemu")
            worker = thread
            thread.start()
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        stopping = true
        killQemu()
        instance = null
        super.onDestroy()
    }

    private fun runQemu() {
        try {
            val image = LiberntImage.imageFile(this)
            if (!LiberntImage.isReady(this)) {
                fail("The LiberNT image is missing or invalid")
                return
            }
            val dataDir = QemuAssets.ensureExtracted(this)
            val nativeDir = File(applicationInfo.nativeLibraryDir)
            val exe = File(nativeDir, "libqemu-system-aarch64.so")
            if (!exe.isFile) {
                fail("QEMU is not packaged in this APK")
                return
            }
            val display = findFreeDisplay()
            if (display < 0) {
                fail("No free VNC display port on 127.0.0.1")
                return
            }
            val port = 5900 + display
            val cmd = listOf(
                exe.absolutePath,
                "-M", "virt,gic-version=3",
                "-cpu", "max",
                "-smp", "2",
                "-m", "2048",
                "-bios", File(dataDir, "edk2-aarch64-code.fd").absolutePath,
                "-drive", "file=${image.absolutePath},format=raw,if=none,id=hd0",
                "-device", "virtio-blk-pci,drive=hd0",
                "-device", "ramfb",
                "-netdev", "user,id=n0",
                "-device", "virtio-net-pci,netdev=n0",
                "-device", "qemu-xhci",
                "-device", "usb-kbd",
                "-device", "usb-tablet",
                "-display", "none",
                "-vnc", "127.0.0.1:$display",
                "-monitor", "none",
                "-serial", "none",
                "-L", dataDir.absolutePath,
            )
            val log = File(filesDir, "qemu.log")
            val pb = ProcessBuilder(cmd)
            pb.directory(filesDir)
            pb.redirectErrorStream(true)
            pb.redirectOutput(ProcessBuilder.Redirect.appendTo(log))
            val env = pb.environment()
            env["LD_LIBRARY_PATH"] = nativeDir.absolutePath
            env["HOME"] = filesDir.absolutePath
            env["TMPDIR"] = cacheDir.absolutePath

            appendLog("--- launching QEMU: " + cmd.joinToString(" ") + "\n")
            val p = pb.start()
            process = p

            var ready = false
            val deadline = System.currentTimeMillis() + 90_000
            while (System.currentTimeMillis() < deadline && !stopping) {
                if (!p.isAlive) break
                if (portOpen(port)) {
                    ready = true
                    break
                }
                try {
                    Thread.sleep(250)
                } catch (_: InterruptedException) {
                    break
                }
            }
            if (!ready) {
                val alive = p.isAlive
                if (alive) p.destroy()
                val exited = p.waitFor(5, TimeUnit.SECONDS)
                val code = if (exited) p.exitValue().toString() else "still running, killed"
                appendLog("--- QEMU did not open its VNC port (exit=$code)\n")
                fail("QEMU did not start (exit=$code). Open View QEMU log for details.")
                return
            }
            vncPort = port
            updateNotification("LiberNT is running")
            for (l in listeners) l.onQemuReady(port)

            val code = p.waitFor()
            process = null
            vncPort = -1
            if (!stopping) {
                for (l in listeners) l.onQemuExited(code)
            }
            stopSelf()
        } catch (e: Exception) {
            appendLog("--- launcher exception: ${e}\n${e.stackTraceToString()}\n")
            if (!stopping) fail(e.message ?: e.javaClass.simpleName)
        } finally {
            worker = null
        }
    }

    private fun appendLog(text: String) {
        try {
            File(filesDir, "qemu.log").appendText(text)
        } catch (_: Exception) {
        }
    }

    private fun fail(message: String) {
        vncPort = -1
        updateNotification("LiberNT stopped")
        for (l in listeners) l.onQemuError(message)
        stopSelf()
    }

    private fun killQemu() {
        vncPort = -1
        val p = process
        process = null
        if (p != null) {
            p.destroy()
            try {
                if (!p.waitFor(2, TimeUnit.SECONDS)) p.destroyForcibly()
            } catch (_: Exception) {
                p.destroyForcibly()
            }
        }
        worker?.interrupt()
    }

    private fun portOpen(port: Int): Boolean = try {
        Socket().use { it.connect(InetSocketAddress("127.0.0.1", port), 250) }
        true
    } catch (_: Exception) {
        false
    }

    private fun findFreeDisplay(): Int {
        val candidates = (20..99).shuffled()
        for (d in candidates) {
            try {
                ServerSocket().use {
                    it.bind(InetSocketAddress("127.0.0.1", 5900 + d))
                }
                return d
            } catch (_: Exception) {
            }
        }
        return -1
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = getSystemService(NotificationManager::class.java)
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.channel_name),
                NotificationManager.IMPORTANCE_LOW,
            )
            channel.description = getString(R.string.channel_description)
            manager.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(text: String): Notification {
        val open = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val stop = PendingIntent.getService(
            this, 1,
            Intent(this, LiberntService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val builder = Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_manage)
            .setContentTitle("LiberDroid")
            .setContentText(text)
            .setOngoing(true)
            .setContentIntent(open)
            .addAction(
                Notification.Action.Builder(
                    Icon.createWithResource(this, android.R.drawable.ic_menu_close_clear_cancel),
                    "Stop",
                    stop,
                ).build(),
            )
        return builder.build()
    }

    private fun updateNotification(text: String) {
        val manager = getSystemService(NotificationManager::class.java)
        manager.notify(NOTIF_ID, buildNotification(text))
    }
}
