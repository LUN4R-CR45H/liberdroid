// SPDX-License-Identifier: GPL-3.0-or-later
package sh.liberdroid.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import kotlin.math.hypot

/**
 * Shows the QEMU framebuffer and turns touches into RFB pointer events:
 * one finger is a mouse, a long press is a right click, two fingers scroll,
 * and the soft keyboard sends keystrokes to Windows.
 */
class VncView(context: Context) : View(context) {
    private var client: VncClient? = null
    private var onConnectedCallback: (() -> Unit)? = null
    private var onDisconnectedCallback: ((String?) -> Unit)? = null

    private val lock = Object()
    private var pendingPixels = IntArray(0)
    private var pendingWidth = 0
    private var pendingHeight = 0
    private var dirty = false
    private var bitmap: Bitmap? = null
    private var frameWidth = 0
    private var frameHeight = 0

    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private var scale = 1f
    private var offX = 0f
    private var offY = 0f

    private val handler = Handler(Looper.getMainLooper())
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop

    private var leftDown = false
    private var rightSent = false
    private var scrolling = false
    private var moved = false
    private var downX = 0f
    private var downY = 0f
    private var lastGx = 0
    private var lastGy = 0
    private var lastScrollY = 0f
    private var scrollAccum = 0f

    private val longPress = Runnable {
        val c = client ?: return@Runnable
        if (leftDown && !moved && !scrolling) {
            c.pointer(0, lastGx, lastGy)
            leftDown = false
            c.pointer(4, lastGx, lastGy)
            c.pointer(0, lastGx, lastGy)
            rightSent = true
        }
    }

    init {
        isFocusable = true
        isFocusableInTouchMode = true
    }

    private var generation = 0

    fun connect(port: Int, onConnected: () -> Unit, onDisconnected: (String?) -> Unit) {
        disconnect()
        val myGeneration = generation
        onConnectedCallback = onConnected
        onDisconnectedCallback = onDisconnected
        synchronized(lock) {
            pendingPixels = IntArray(0)
            pendingWidth = 0
            pendingHeight = 0
            dirty = false
            bitmap = null
            frameWidth = 0
            frameHeight = 0
        }
        val c = VncClient("127.0.0.1", port, object : VncClient.Listener {
            override fun onConnected(width: Int, height: Int) {
                post { if (myGeneration == generation) onConnectedCallback?.invoke() }
            }

            override fun onFrame(pixels: IntArray, width: Int, height: Int) {
                synchronized(lock) {
                    if (pendingPixels.size != pixels.size || pendingWidth != width) {
                        pendingPixels = pixels.copyOf()
                        pendingWidth = width
                        pendingHeight = height
                    } else {
                        System.arraycopy(pixels, 0, pendingPixels, 0, pixels.size)
                    }
                    dirty = true
                }
                postInvalidateOnAnimation()
            }

            override fun onDisconnected(reason: String?) {
                post { if (myGeneration == generation) onDisconnectedCallback?.invoke(reason) }
            }
        })
        client = c
        c.start()
    }

    fun disconnect() {
        generation++
        handler.removeCallbacks(longPress)
        client?.shutdown()
        client = null
        leftDown = false
        scrolling = false
        rightSent = false
    }

    fun sendKey(keyCode: Int, event: KeyEvent) {
        val c = client ?: return
        val keysym = Keysym.fromKeyEvent(event) ?: return
        if (event.action == KeyEvent.ACTION_DOWN) c.key(keysym, true)
        else if (event.action == KeyEvent.ACTION_UP) c.key(keysym, false)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val c = client
        if (c != null) {
            val keysym = Keysym.fromKeyEvent(event)
            if (keysym != null) {
                when (event.action) {
                    KeyEvent.ACTION_DOWN -> {
                        c.key(keysym, true)
                        return true
                    }
                    KeyEvent.ACTION_UP -> {
                        c.key(keysym, false)
                        return true
                    }
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection {
        outAttrs.inputType = InputType.TYPE_CLASS_TEXT or
            InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or
            InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
        outAttrs.imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_FULLSCREEN
        return object : BaseInputConnection(this, false) {
            override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean {
                val c = client ?: return false
                text?.forEach { ch -> Keysym.typeChar(c, ch) }
                return true
            }

            override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean {
                val c = client ?: return false
                repeat(beforeLength.coerceIn(0, 64)) { c.tapKey(Keysym.BACKSPACE) }
                repeat(afterLength.coerceIn(0, 64)) { c.tapKey(Keysym.DELETE) }
                return true
            }

            override fun sendKeyEvent(event: KeyEvent): Boolean {
                if (event.action == KeyEvent.ACTION_DOWN) {
                    val c = client ?: return false
                    val keysym = Keysym.fromKeyEvent(event)
                    if (keysym != null) c.tapKey(keysym)
                }
                return true
            }
        }
    }

    private fun computeMapping() {
        val bmp = bitmap ?: return
        val vw = width.toFloat()
        val vh = height.toFloat()
        if (vw <= 0f || vh <= 0f) return
        val s = minOf(vw / bmp.width, vh / bmp.height)
        scale = s
        offX = (vw - bmp.width * s) / 2f
        offY = (vh - bmp.height * s) / 2f
    }

    private fun mapPoint(x: Float, y: Float): Pair<Int, Int> {
        if (frameWidth == 0 || frameHeight == 0) return 0 to 0
        if (bitmap != null) computeMapping()
        val gx = ((x - offX) / scale).toInt().coerceIn(0, frameWidth - 1)
        val gy = ((y - offY) / scale).toInt().coerceIn(0, frameHeight - 1)
        return gx to gy
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        var bmp: Bitmap? = null
        synchronized(lock) {
            if (dirty && pendingWidth > 0 && pendingHeight > 0) {
                if (bitmap == null || bitmap!!.width != pendingWidth || bitmap!!.height != pendingHeight) {
                    bitmap = Bitmap.createBitmap(pendingWidth, pendingHeight, Bitmap.Config.ARGB_8888)
                    frameWidth = pendingWidth
                    frameHeight = pendingHeight
                }
                bitmap!!.setPixels(pendingPixels, 0, pendingWidth, 0, 0, pendingWidth, pendingHeight)
                dirty = false
            }
            bmp = bitmap
        }
        canvas.drawColor(Color.BLACK)
        val b = bmp ?: return
        computeMapping()
        canvas.drawBitmap(
            b,
            null,
            RectF(offX, offY, offX + b.width * scale, offY + b.height * scale),
            paint,
        )
    }

    private fun averageY(event: MotionEvent): Float {
        var sum = 0f
        for (i in 0 until event.pointerCount) sum += event.getY(i)
        return sum / event.pointerCount
    }

    private fun wheel(buttonMask: Int) {
        val c = client ?: return
        c.pointer(buttonMask, lastGx, lastGy)
        c.pointer(0, lastGx, lastGy)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val c = client ?: return false
        if (frameWidth == 0 || frameHeight == 0) return true
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                requestFocus()
                downX = event.x
                downY = event.y
                moved = false
                rightSent = false
                scrolling = false
                scrollAccum = 0f
                val (gx, gy) = mapPoint(event.x, event.y)
                lastGx = gx
                lastGy = gy
                leftDown = true
                c.pointer(1, gx, gy)
                handler.removeCallbacks(longPress)
                handler.postDelayed(longPress, ViewConfiguration.getLongPressTimeout().toLong())
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                handler.removeCallbacks(longPress)
                if (leftDown) {
                    c.pointer(0, lastGx, lastGy)
                    leftDown = false
                }
                scrolling = true
                lastScrollY = averageY(event)
                scrollAccum = 0f
            }
            MotionEvent.ACTION_MOVE -> {
                if (scrolling || event.pointerCount > 1) {
                    if (!scrolling) {
                        scrolling = true
                        if (leftDown) {
                            c.pointer(0, lastGx, lastGy)
                            leftDown = false
                        }
                        lastScrollY = averageY(event)
                        scrollAccum = 0f
                    }
                    val y = averageY(event)
                    scrollAccum += y - lastScrollY
                    lastScrollY = y
                    while (scrollAccum > 18f) {
                        wheel(16)
                        scrollAccum -= 18f
                    }
                    while (scrollAccum < -18f) {
                        wheel(8)
                        scrollAccum += 18f
                    }
                    return true
                }
                if (!moved && hypot(event.x - downX, event.y - downY) > touchSlop) {
                    moved = true
                    handler.removeCallbacks(longPress)
                }
                if (!moved || rightSent) return true
                val (gx, gy) = mapPoint(event.x, event.y)
                lastGx = gx
                lastGy = gy
                c.pointer(1, gx, gy)
            }
            MotionEvent.ACTION_UP -> {
                handler.removeCallbacks(longPress)
                if (scrolling) {
                    scrolling = false
                    return true
                }
                if (!rightSent && leftDown) c.pointer(0, lastGx, lastGy)
                leftDown = false
                rightSent = false
            }
            MotionEvent.ACTION_CANCEL -> {
                handler.removeCallbacks(longPress)
                if (leftDown) c.pointer(0, lastGx, lastGy)
                leftDown = false
                scrolling = false
                rightSent = false
            }
        }
        return true
    }
}
