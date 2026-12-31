// SPDX-License-Identifier: GPL-3.0-or-later
package sh.liberdroid.app

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.google.android.material.R as MR
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.io.File
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Material You (Material 3, dynamic wallpaper colours on Android 12+) UI.
 * The app is AI-generated; the notice is shown prominently on the start card
 * and in the About dialog (Menu -> About & AI notice).
 */
class MainActivity : AppCompatActivity(), LiberntService.Listener {
    private val main = Handler(Looper.getMainLooper())

    private lateinit var root: FrameLayout
    private lateinit var vncView: VncView
    private lateinit var setupPanel: LinearLayout
    private lateinit var setupCard: MaterialCardView
    private lateinit var toolbar: View
    private lateinit var statusText: TextView
    private lateinit var startButton: MaterialButton
    private lateinit var downloadButton: MaterialButton
    private lateinit var importButton: MaterialButton
    private lateinit var logButton: MaterialButton

    private var busy = false
    private var keyboardShown = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestNotificationPermission()
        buildUi()
    }

    override fun onStart() {
        super.onStart()
        LiberntService.addListener(this)
        vncView.visibility = View.VISIBLE
    }

    override fun onStop() {
        super.onStop()
        LiberntService.removeListener(this)
        vncView.disconnect()
        hideKeyboard()
        keyboardShown = false
    }

    private fun requestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 2)
        }
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density + 0.5f).roundToInt()

    private fun attrColor(attr: Int, fallback: Int): Int {
        val tv = TypedValue()
        if (!theme.resolveAttribute(attr, tv, true)) return fallback
        return if (tv.resourceId != 0) resources.getColor(tv.resourceId, theme) else tv.data
    }

    private fun materialButton(text: String, outlined: Boolean): MaterialButton =
        MaterialButton(
            this,
            null,
            if (outlined) MR.attr.materialButtonOutlinedStyle else MR.attr.materialButtonStyle,
        ).apply {
            this.text = text
            isAllCaps = false
            textSize = 14f
            setOnClickListener { }
        }

    private fun buildUi() {
        root = FrameLayout(this)
        root.setBackgroundColor(attrColor(MR.attr.colorSurface, Color.BLACK))

        vncView = VncView(this)
        root.addView(
            vncView,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            ),
        )

        // Floating button pill shown while the session runs.
        val toolbarCard = MaterialCardView(this).apply {
            setCardBackgroundColor(attrColor(MR.attr.colorSurfaceContainerHigh, Color.DKGRAY))
            radius = dp(26).toFloat()
            cardElevation = dp(4).toFloat()
            strokeWidth = 0
            visibility = View.GONE
        }
        val toolbarRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(6), dp(2), dp(6), dp(2))
        }
        val kbButton = materialButton("Keyboard", outlined = false).apply {
            setOnClickListener { toggleKeyboard() }
        }
        val menuButton = materialButton("Menu", outlined = true).apply {
            setOnClickListener { showMenu() }
        }
        toolbarRow.addView(kbButton)
        toolbarRow.addView(menuButton)
        toolbarCard.addView(toolbarRow)
        toolbar = toolbarCard
        root.addView(
            toolbarCard,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.END,
            ).apply {
                setMargins(dp(10), dp(10), dp(10), dp(10))
            },
        )

        // Material 3 start card.
        val card = MaterialCardView(this).apply {
            setCardBackgroundColor(attrColor(MR.attr.colorSurfaceContainerHigh, Color.rgb(24, 32, 46)))
            radius = dp(28).toFloat()
            cardElevation = dp(3).toFloat()
            strokeWidth = 0
            setMinimumWidth(dp(360))
        }
        setupCard = card
        setupPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 0, 0, 0)
        }
        card.setContentPadding(dp(24), dp(22), dp(24), dp(20))
        val scroll = ScrollView(this).apply {
            isFillViewport = true
            addView(setupPanel)
        }
        card.addView(scroll, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT,
        ))

        val title = TextView(this).apply {
            text = "LiberDroid"
            textSize = 28f
            setTextColor(attrColor(MR.attr.colorOnSurface, Color.WHITE))
            setTypeface(typeface, android.graphics.Typeface.BOLD)
        }
        val subtitle = TextView(this).apply {
            text = "Run the LiberNT ARM64 image as an Android app"
            textSize = 15f
            setTextColor(attrColor(MR.attr.colorOnSurfaceVariant, Color.LTGRAY))
        }

        // Transparency notice: this project is AI-generated.
        val aiNotice = TextView(this).apply {
            text = "AI-generated · OMP · DeepSeek V4.1 Flash 1214\n" +
                "Experimental code, not reviewed by a human. Review it and keep backups."
            textSize = 12.5f
            setLineSpacing(0f, 1.12f)
            setTextColor(attrColor(MR.attr.colorOnTertiaryContainer, Color.WHITE))
            background = GradientDrawable().apply {
                setColor(attrColor(MR.attr.colorTertiaryContainer, Color.DKGRAY))
                cornerRadius = dp(14).toFloat()
            }
            setPadding(dp(12), dp(9), dp(12), dp(9))
        }

        statusText = TextView(this).apply {
            textSize = 14f
            setTextColor(attrColor(MR.attr.colorOnSurfaceVariant, Color.LTGRAY))
            setLineSpacing(0f, 1.15f)
            setPadding(0, dp(14), 0, dp(10))
        }
        startButton = materialButton("Start LiberNT", outlined = false).apply {
            setOnClickListener { startSession() }
        }
        downloadButton = materialButton("Download image from libernt.com", outlined = true).apply {
            setOnClickListener { confirmDownload() }
        }
        importButton = materialButton("Choose image file...", outlined = true).apply {
            setOnClickListener { pickImage() }
        }
        logButton = materialButton("View QEMU log", outlined = true).apply {
            setOnClickListener { showLog() }
        }
        val note = TextView(this).apply {
            text = "No LiberNT image is included in this app. Download the current ARM64 build from libernt.com, or choose a LiberNT.img (or the published .zip) you already have."
            textSize = 12f
            setTextColor(attrColor(MR.attr.colorOnSurfaceVariant, Color.GRAY))
            setPadding(0, dp(10), 0, 0)
        }

        setupPanel.addView(title)
        setupPanel.addView(subtitle)
        setupPanel.addView(aiNotice, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply { topMargin = dp(12) })
        setupPanel.addView(statusText)
        setupPanel.addView(startButton, buttonParams())
        setupPanel.addView(downloadButton, buttonParams())
        setupPanel.addView(importButton, buttonParams())
        setupPanel.addView(logButton, buttonParams())
        setupPanel.addView(note)
        val cardWidth = minOf(dp(640), resources.displayMetrics.widthPixels - dp(32))
        root.addView(
            card,
            FrameLayout.LayoutParams(
                cardWidth,
                FrameLayout.LayoutParams.MATCH_PARENT,
                Gravity.CENTER,
            ).apply {
                setMargins(dp(16), dp(10), dp(16), dp(10))
            },
        )

        setContentView(root)
        if (Build.VERSION.SDK_INT >= 28) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode = android.view.WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        refreshImageState()
    }

    /** Shows the setup card or the fullscreen VNC session (hidden system bars). */
    private fun showSetup(show: Boolean) {
        setupCard.visibility = if (show) View.VISIBLE else View.GONE
        toolbar.visibility = if (show) View.GONE else View.VISIBLE
        try {
            val controller = WindowCompat.getInsetsController(window, window.decorView)
            if (show) {
                controller.show(WindowInsetsCompat.Type.systemBars())
            } else {
                controller.systemBarsBehavior =
                    WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                controller.hide(WindowInsetsCompat.Type.systemBars())
            }
        } catch (t: Throwable) {
            try {
                File(filesDir, "qemu.log").appendText(
                    "\n--- showSetup($show) failed: $t\n" + t.stackTraceToString() + "\n"
                )
            } catch (_: Throwable) {
            }
        }
    }

    private fun buttonParams(): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply { topMargin = dp(8) }

    private fun refreshImageState() {
        val image = LiberntImage.imageFile(this)
        val ready = LiberntImage.isReady(this)
        startButton.isEnabled = ready && !busy
        downloadButton.isEnabled = !busy
        importButton.isEnabled = !busy
        if (ready) {
            val meta = readMetadata()
            val gb = String.format(Locale.US, "%.2f GB", image.length() / 1_000_000_000.0)
            statusText.text = "Image ready: $gb$meta\n${image.absolutePath}"
        } else if (image.exists() && !busy) {
            statusText.text = "The file at ${image.absolutePath} is not a valid image. Download or choose another one."
        } else if (!busy) {
            statusText.text = "No image yet. Download the current build or choose your own file."
        }
    }

    private fun readMetadata(): String {
        val f = File(File(filesDir, "libernt"), "image.json")
        if (!f.isFile) return ""
        return try {
            val text = f.readText()
            val name = Regex("\"name\"\\s*:\\s*\"([^\"]*)\"").find(text)?.groupValues?.get(1)
            val source = Regex("\"source\"\\s*:\\s*\"([^\"]*)\"").find(text)?.groupValues?.get(1)
            val parts = listOfNotNull(name, source?.let { "from $it" })
            if (parts.isEmpty()) "" else "\n" + parts.joinToString(" · ")
        } catch (_: Exception) {
            ""
        }
    }

    private fun setBusy(value: Boolean) {
        busy = value
        startButton.isEnabled = !value && LiberntImage.isReady(this)
        downloadButton.isEnabled = !value
        importButton.isEnabled = !value
    }

    private fun progressText(bytes: Long, total: Long): String {
        val mb = bytes / 1_000_000.0
        return if (total > 0) {
            val tmb = total / 1_000_000.0
            String.format(Locale.US, "%.1f / %.1f MB (%.0f%%)", mb, tmb, bytes * 100.0 / total)
        } else {
            String.format(Locale.US, "%.1f MB", mb)
        }
    }

    private fun startSession() {
        if (busy) return
        if (!LiberntImage.isReady(this)) {
            refreshImageState()
            return
        }
        hideKeyboard()
        statusText.text = "Starting QEMU...\nThe first desktop appears after 30-90 seconds."
        setBusy(true)
        showSetup(true)
        LiberntService.requestStart(this)
    }

    override fun onQemuReady(port: Int) {
        runOnUiThread {
            statusText.text = "Connecting to the VNC display..."
            connectVnc(port)
        }
    }

    override fun onQemuError(message: String) {
        runOnUiThread {
            vncView.disconnect()
            showSetup(true)
            setBusy(false)
            statusText.text = "QEMU failed: $message"
        }
    }

    override fun onQemuExited(code: Int) {
        runOnUiThread {
            vncView.disconnect()
            showSetup(true)
            setBusy(false)
            statusText.text = "LiberNT stopped (QEMU exit status $code)."
        }
    }

    private fun connectVnc(port: Int) {
        vncView.visibility = View.VISIBLE
        vncView.connect(port,
            onConnected = {
                showSetup(false)
                setBusy(false)
            },
            onDisconnected = { reason ->
                showSetup(true)
                if (LiberntService.instance == null) {
                    if (reason != null) {
                        statusText.text = "Display disconnected: $reason"
                    } else {
                        refreshImageState()
                    }
                }
            })
    }

    private fun stopSession() {
        vncView.disconnect()
        LiberntService.requestStop(this)
        showSetup(true)
        setBusy(false)
        statusText.text = "Stopping LiberNT..."
        main.postDelayed({
            if (LiberntService.instance == null) {
                setBusy(false)
                refreshImageState()
                statusText.text = "LiberNT stopped.\nImage is ready."
            }
        }, 1200)
    }

    private fun toggleKeyboard() {
        vncView.requestFocus()
        val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
        if (keyboardShown) {
            imm.hideSoftInputFromWindow(vncView.windowToken, 0)
        } else {
            imm.showSoftInput(vncView, InputMethodManager.SHOW_IMPLICIT)
        }
        keyboardShown = !keyboardShown
    }

    private fun hideKeyboard() {
        val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
        imm.hideSoftInputFromWindow(vncView.windowToken, 0)
    }

    private fun confirmDownload() {
        if (busy) return
        val message = if (LiberntImage.isReady(this)) {
            "Download the current LiberNT ARM64 build from libernt.com? It will replace the image on this device. The download is about 420 MB and the unpacked image is 4 GB."
        } else {
            "Download the current LiberNT ARM64 build from libernt.com? The download is about 420 MB and the unpacked image is 4 GB."
        }
        MaterialAlertDialogBuilder(this)
            .setTitle("Download LiberNT image")
            .setMessage(message)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Download") { _, _ -> startDownload() }
            .show()
    }

    private fun startDownload() {
        if (busy) return
        setBusy(true)
        statusText.text = "Preparing download..."
        Thread({
            try {
                LiberntImage.download(this,
                    progress = { b, t ->
                        main.post { if (busy) statusText.text = "Downloading...\n" + progressText(b, t) }
                    },
                    onStep = { step ->
                        main.post { if (busy) statusText.text = step }
                    })
                main.post {
                    setBusy(false)
                    refreshImageState()
                    statusText.append("\n\nDownload complete. Tap Start LiberNT.")
                }
            } catch (e: Exception) {
                main.post {
                    setBusy(false)
                    refreshImageState()
                    statusText.text = "Download failed: ${e.message ?: e.javaClass.simpleName}"
                }
            }
        }, "LiberntDownload").start()
    }

    private fun pickImage() {
        if (busy) return
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        try {
            startActivityForResult(intent, REQ_PICK)
        } catch (e: Exception) {
            Toast.makeText(this, "No file picker available", Toast.LENGTH_SHORT).show()
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_PICK && resultCode == RESULT_OK) {
            val uri = data?.data ?: return
            startImport(uri)
        }
    }

    private fun startImport(uri: Uri) {
        if (busy) return
        setBusy(true)
        statusText.text = "Importing image..."
        Thread({
            try {
                LiberntImage.import(this, uri,
                    progress = { b, t ->
                        main.post { if (busy) statusText.text = "Importing image...\n" + progressText(b, t) }
                    })
                main.post {
                    setBusy(false)
                    refreshImageState()
                    statusText.append("\n\nImport complete. Tap Start LiberNT.")
                }
            } catch (e: Exception) {
                main.post {
                    setBusy(false)
                    refreshImageState()
                    statusText.text = "Import failed: ${e.message ?: e.javaClass.simpleName}"
                }
            }
        }, "LiberntImport").start()
    }

    private fun showMenu() {
        val items = arrayOf("Stop LiberNT", "View QEMU log", "Image details", "About & AI notice")
        MaterialAlertDialogBuilder(this)
            .setTitle("LiberDroid")
            .setItems(items) { _, which ->
                when (which) {
                    0 -> stopSession()
                    1 -> showLog()
                    2 -> showImageDetails()
                    3 -> showAbout()
                }
            }
            .show()
    }

    private fun showAbout() {
        MaterialAlertDialogBuilder(this)
            .setTitle("About LiberDroid")
            .setMessage(
                "LiberDroid 0.1.7\n\n" +
                    "AI-generated: this project was generated by an AI agent running in OMP " +
                    "with the model DeepSeek V4.1 Flash 1214. It has not been reviewed by a human; " +
                    "treat it as experimental and keep backups of anything important.\n\n" +
                    "The LiberNT image is not included. It is downloaded from libernt.com or supplied by you. " +
                    "LiberDroid is not affiliated with or endorsed by the LiberNT project.",
            )
            .setPositiveButton("Close", null)
            .show()
    }

    private fun showLog() {
        val f = File(filesDir, "qemu.log")
        val full = if (f.isFile) f.readText() else ""
        val text = when {
            full.isEmpty() -> "No QEMU log yet."
            full.length > 12000 -> "..." + full.takeLast(12000)
            else -> full
        }
        MaterialAlertDialogBuilder(this)
            .setTitle("QEMU log")
            .setMessage(text)
            .setNeutralButton("Copy") { _, _ ->
                val clipboard = getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager
                clipboard.setPrimaryClip(android.content.ClipData.newPlainText("QEMU log", full))
                Toast.makeText(this, "QEMU log copied", Toast.LENGTH_SHORT).show()
            }
            .setPositiveButton("Close", null)
            .show()
    }

    private fun showImageDetails() {
        val image = LiberntImage.imageFile(this)
        val metaFile = File(File(filesDir, "libernt"), "image.json")
        val meta = if (metaFile.isFile) metaFile.readText() else "(no metadata)"
        val msg = if (image.isFile) {
            "${image.absolutePath}\n${image.length()} bytes\n\n$meta"
        } else {
            "No image stored yet.\n\n$meta"
        }
        MaterialAlertDialogBuilder(this)
            .setTitle("Image details")
            .setMessage(msg)
            .setPositiveButton("Close", null)
            .show()
    }

    @Deprecated("Deprecated in Java")
    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        if (toolbar.visibility == View.VISIBLE || LiberntService.instance != null) {
            moveTaskToBack(true)
        } else {
            super.onBackPressed()
        }
    }

    companion object {
        private const val REQ_PICK = 101
    }
}
