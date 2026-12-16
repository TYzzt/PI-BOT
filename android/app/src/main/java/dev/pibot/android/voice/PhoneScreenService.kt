package dev.pibot.android.voice

import android.app.*
import android.content.*
import android.content.pm.ServiceInfo
import android.graphics.*
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.*
import android.provider.Settings
import android.util.Base64
import android.view.WindowManager
import androidx.core.content.ContextCompat
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import java.io.ByteArrayOutputStream
import java.util.UUID
import kotlin.math.roundToInt

/** All projection, socket ownership and UI transitions run on the main looper. Only JPEG encoding leaves it. */
class PhoneScreenService : Service() {
    private val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val share = UUID.randomUUID().toString()
    private var projection: MediaProjection? = null
    private var display: VirtualDisplay? = null
    private var reader: ImageReader? = null
    private var latest: Image? = null
    private var overlay: ScreenOverlay? = null
    private var mode = ""
    private var follow = false
    private var ended = false
    private var visible = true
    private var width = 0
    private var height = 0
    private var pending: String? = null
    private var sentAt = 0L
    private var baseline: IntArray? = null
    private var nextChange = 0L
    private var window: PhoneActionService.Window? = null
    private var proposal: PhoneActionService.Proposal? = null
    private var markedUntil = 0L
    private var waitingResult = false
    private val off = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) = end("锁屏已停止共享")
    }
    private val callback = object : MediaProjection.Callback() {
        override fun onStop() = end()
        override fun onCapturedContentVisibilityChanged(isVisible: Boolean) {
            visible = isVisible
            if (!visible) invalidateFrame()
        }
        override fun onCapturedContentResize(w: Int, h: Int) {
            if (ended || w <= 0 || h <= 0 || (width == w && height == h)) return
            runCatching { resize(w, h) }.onFailure { end("画面尺寸变化，请重新共享") }
        }
    }

    override fun onBind(intent: Intent?) = null

    @Suppress("DEPRECATION")
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == STOP) {
            end()
            return START_NOT_STICKY
        }
        if (ended || projection != null) return START_NOT_STICKY
        val consent = intent?.getParcelableExtra<Intent>("consent")
        mode = intent?.getStringExtra("mode").orEmpty()
        follow = mode == "guide" && intent?.getBooleanExtra("follow", false) == true
        if (consent == null || mode !in listOf("observe", "guide", "assist") ||
            !ScreenLink.bind(this, intent.getStringExtra("call").orEmpty(), mode)) {
            stopSelf()
            return START_NOT_STICKY
        }
        runCatching {
            val channel = "phone-screen"
            getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(channel, "手机看屏", NotificationManager.IMPORTANCE_LOW))
            val stop = PendingIntent.getService(this, 44, Intent(this, javaClass).setAction(STOP), PendingIntent.FLAG_IMMUTABLE)
            val note = Notification.Builder(this, channel).setSmallIcon(applicationInfo.icon)
                .setContentTitle(if (follow) "Pi Bot 正在跟随屏幕变化" else "Pi Bot 正在共享屏幕")
                .setContentText("点此停止共享，保留语音通话").setContentIntent(stop).setOngoing(true)
                .addAction(Notification.Action.Builder(null, "停止共享", stop).build()).build()
            if (Build.VERSION.SDK_INT >= 29) startForeground(44, note, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
            else startForeground(44, note)
            ContextCompat.registerReceiver(this, off, IntentFilter(Intent.ACTION_SCREEN_OFF), ContextCompat.RECEIVER_NOT_EXPORTED)
            if (mode != "observe") overlay = ScreenOverlay(this, { end() }, ::decide)
            val mp = checkNotNull(getSystemService(MediaProjectionManager::class.java).getMediaProjection(Activity.RESULT_OK, consent))
            projection = mp
            mp.registerCallback(callback, main)
            val size = deviceSize()
            resize(size.x, size.y)
            check(send("start") { put("mode", mode); put("follow", follow) })
            main.post(tick)
        }.onFailure { end("无法启动共享，请检查录屏和悬浮窗权限") }
        return START_NOT_STICKY
    }

    @Suppress("DEPRECATION")
    private fun deviceSize(): Point {
        val wm = getSystemService(WindowManager::class.java)
        if (Build.VERSION.SDK_INT >= 30) return wm.maximumWindowMetrics.bounds.let { Point(it.width(), it.height()) }
        return Point().also { wm.defaultDisplay.getRealSize(it) }
    }

    override fun onConfigurationChanged(config: android.content.res.Configuration) {
        super.onConfigurationChanged(config)
        if (projection != null && !ended) {
            invalidateFrame()
            if (Build.VERSION.SDK_INT < 34) runCatching { deviceSize().let { resize(it.x, it.y) } }.onFailure { end() }
        }
    }

    private fun resize(w: Int, h: Int) {
        invalidateFrame()
        width = w
        height = h
        val scale = minOf(1f, 1280f / maxOf(w, h))
        val cw = (w * scale).roundToInt().coerceAtLeast(1)
        val ch = (h * scale).roundToInt().coerceAtLeast(1)
        val density = resources.displayMetrics.densityDpi
        val previous = reader
        val input = ImageReader.newInstance(cw, ch, PixelFormat.RGBA_8888, 3)
        reader = input
        previous?.close()
        input.setOnImageAvailableListener({ source ->
            if (!ended && source === reader) {
                val next = runCatching { source.acquireLatestImage() }.getOrNull()
                if (next != null) {
                    latest?.close()
                    latest = next
                }
            }
        }, main)
        val existing = display
        if (existing == null) {
            display = checkNotNull(projection?.createVirtualDisplay("PiBot", cw, ch, density,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, input.surface, null, main))
        } else {
            existing.resize(cw, ch, density)
            existing.surface = input.surface
        }
    }

    private fun usable() = !ended && visible && getSystemService(PowerManager::class.java).isInteractive &&
        !getSystemService(KeyguardManager::class.java).isKeyguardLocked

    private fun send(type: String, id: String? = null, extra: JsonObjectBuilder.() -> Unit = {}) =
        ScreenLink.send(this, buildJsonObject {
            put("type", "screen.$type")
            put("share", share)
            if (id != null) put("id", id)
            extra()
        })

    internal fun receive(event: JsonObject) {
        if (ended || event.text("share") != share) return
        val id = event.text("id") ?: return
        when (event.text("type")) {
            "screen.capture" -> {
                if (pending != null || !usable()) {
                    if (!usable()) report("共享的应用不可见，请切回该应用")
                    send("unavailable", id)
                    return
                }
                pending = id
                overlay?.reset()
                markedUntil = 0L
                main.postDelayed({ if (pending == id) capture(id) }, 130)
                main.postDelayed({ if (pending == id) ack("stale") }, 20500)
            }
            "screen.cancel" -> if (pending == id) {
                clearPending()
                report(event.text("error") ?: "本次看屏已取消")
            }
            "screen.result" -> if (pending == id && waitingResult) {
                waitingResult = false
                runCatching { result(event) }.onFailure { ack("stale") }
            }
        }
    }

    private fun report(message: String) {
        ScreenLink.state.value = ScreenLink.state.value.copy(message = message.take(100))
        if (pending == null) overlay?.hint(message.take(36))
    }

    private fun capture(id: String, retries: Int = 6) {
        val image = latest
        if (usable() && image == null && retries > 0) {
            main.postDelayed({ if (pending == id) capture(id, retries - 1) }, 120)
            return
        }
        if (!usable() || image == null) { ack("stale"); report("没有可见画面，请切回共享的应用"); return }
        window = PhoneActionService.window()
        sentAt = SystemClock.elapsedRealtime()
        nextChange = sentAt + 6500
        baseline = signature(image)
        if (baseline!!.all { it < 6 }) { ack("stale"); report("画面全黑，应用可能禁止录屏"); return }
        val bitmap = runCatching {
            val plane = image.planes[0]
            val padded = Bitmap.createBitmap(plane.rowStride / plane.pixelStride, image.height, Bitmap.Config.ARGB_8888)
            padded.copyPixelsFromBuffer(plane.buffer.duplicate().apply { rewind() })
            Bitmap.createBitmap(padded, 0, 0, image.width, image.height).also { if (it !== padded) padded.recycle() }
        }.getOrNull() ?: run { ack("stale"); return }
        scope.launch {
            val jpeg = try {
                withContext(Dispatchers.Default) {
                    val out = ByteArrayOutputStream()
                    check(bitmap.compress(Bitmap.CompressFormat.JPEG, 76, out))
                    if (out.size() > 520000) {
                        out.reset()
                        check(bitmap.compress(Bitmap.CompressFormat.JPEG, 50, out))
                    }
                    if (out.size() <= 520000) Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP) else null
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            } finally { bitmap.recycle() }
            if (pending != id || ended) return@launch
            if (jpeg == null || !usable() || (mode != "observe" && !fresh()) || !send("frame", id) { put("jpeg", jpeg) }) {
                ack("stale")
                report("未发送截图，请保持画面稳定后再问")
            } else {
                waitingResult = true
                report("已发送截图，正在分析")
            }
        }
    }

    private fun signature(image: Image): IntArray {
        val plane = image.planes[0]
        val buffer = plane.buffer
        return IntArray(40 * 64) { i ->
            val offset = ((i / 40) * image.height / 64) * plane.rowStride + ((i % 40) * image.width / 40) * plane.pixelStride
            ((buffer.get(offset).toInt() and 255) + 2 * (buffer.get(offset + 1).toInt() and 255) +
                (buffer.get(offset + 2).toInt() and 255)) / 4
        }
    }

    private fun fresh(): Boolean {
        val before = baseline ?: return false
        val image = latest ?: return false
        return usable() && ScreenPolicy.fresh(before, signature(image), SystemClock.elapsedRealtime() - sentAt)
    }

    private fun result(event: JsonObject) {
        // A read-only answer describes the requested snapshot. A video or animated
        // call UI may have changed since then. Never reuse its coordinates.
        if (mode == "observe" && usable() && event.text("action") == "observe") {
            ack("read")
            report("刚才的截图 · " + event.text("answer").orEmpty())
            return
        }
        if (!fresh()) { ack("stale"); report("画面已变化，未标注或操作"); return }
        val obj = event["target"] as? JsonObject
        val target = obj?.let {
            ScreenTarget(it.text("x")?.toFloatOrNull() ?: Float.NaN, it.text("y")?.toFloatOrNull() ?: Float.NaN, it.text("label").orEmpty())
        }?.takeIf { it.valid() }
        val action = event.text("action") ?: "observe"
        val size = deviceSize()
        val hud = overlay
        ScreenLink.state.value = ScreenLink.state.value.copy(message = null)
        if (target == null && hud != null && event.text("follow") == "true") {
            hud.hint(event.text("answer").orEmpty().take(40))
            markedUntil = SystemClock.elapsedRealtime() + 4500
            ack("read", keepMark = true)
            return
        }
        if (target == null || hud == null || size.x != width || size.y != height) {
            ack(if (action == "observe") "read" else "declined")
            return
        }
        val x = (target.x * (width - 1)).roundToInt()
        val y = (target.y * (height - 1)).roundToInt()
        if (action != "observe" && mode == "assist" && window != null) {
            proposal = PhoneActionService.propose(window!!, action, target, x, y)
        }
        val label = when (proposal?.action) {
            "tap" -> "点击「${target.label}」？"
            "scroll_up" -> "向上翻页？"
            "scroll_down" -> "向下翻页？"
            else -> target.label
        }
        hud.show(x, y, label, proposal != null)
        markedUntil = SystemClock.elapsedRealtime() + if (proposal == null) 4500 else 9500
        if (proposal == null) ack(if (action == "observe") "marked" else "declined", keepMark = true)
    }

    private fun decide(allow: Boolean) {
        val p = proposal ?: return
        proposal = null
        val status = when {
            !allow -> "declined"
            !fresh() || SystemClock.elapsedRealtime() > markedUntil -> "stale"
            runCatching { PhoneActionService.confirm(p) }.getOrDefault(false) -> "performed"
            else -> "declined"
        }
        ack(status)
    }

    internal fun cancelAction() {
        if (mode == "assist") end("协助操作已停止")
    }

    private fun ack(status: String, keepMark: Boolean = false) {
        val id = pending ?: return
        send(if (status == "stale") "unavailable" else "ack", id) { put("status", status) }
        clearPending(keepMark)
    }

    private fun clearPending(keepMark: Boolean = false) {
        pending = null
        waitingResult = false
        proposal = null
        window = null
        if (!keepMark) {
            markedUntil = 0
            overlay?.reset()
        }
    }

    private fun invalidateFrame() {
        if (pending != null) ack("stale")
        clearPending()
        latest?.close()
        latest = null
        baseline = null
    }

    private val tick = object : Runnable {
        override fun run() {
            if (ended) return
            if (getSystemService(KeyguardManager::class.java).isKeyguardLocked ||
                !getSystemService(PowerManager::class.java).isInteractive ||
                (overlay != null && !Settings.canDrawOverlays(this@PhoneScreenService))) { end(); return }
            val now = SystemClock.elapsedRealtime()
            if (markedUntil > 0 && (now >= markedUntil || !fresh())) {
                if (proposal != null) ack("stale") else clearPending()
            }
            if (follow && pending == null && baseline != null && latest != null && visible && now >= nextChange &&
                !ScreenPolicy.fresh(baseline!!, signature(latest!!), 0)) {
                nextChange = now + 6500
                send("changed")
            }
            main.postDelayed(this, 400)
        }
    }

    internal fun end(message: String? = null) {
        if (ended) return
        ended = true
        send("stop")
        ScreenLink.release(this, message)
        scope.cancel()
        main.removeCallbacksAndMessages(null)
        runCatching { unregisterReceiver(off) }
        overlay?.close()
        overlay = null
        latest?.close()
        display?.release()
        reader?.close()
        projection?.unregisterCallback(callback)
        projection?.stop()
        projection = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() { end(); super.onDestroy() }

    companion object { private const val STOP = "dev.pibot.android.STOP_SCREEN" }
}

private fun JsonObject.text(key: String) = (get(key) as? JsonPrimitive)?.contentOrNull
