package com.doxygames.floatmedia

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.Animatable
import android.graphics.drawable.GradientDrawable
import android.hardware.display.DisplayManager
import android.hardware.input.InputManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.view.*
import android.widget.*
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import java.util.concurrent.Executors
import kotlin.math.min
import kotlin.math.roundToInt

@androidx.annotation.OptIn(markerClass = [UnstableApi::class])
class OverlayService : Service() {

    companion object {
        const val ACTION_SHOW = "com.doxygames.floatmedia.SHOW"
        const val ACTION_CONFIG = "com.doxygames.floatmedia.CONFIG"
        const val ACTION_UNLOCK = "com.doxygames.floatmedia.UNLOCK"
        const val ACTION_STOP = "com.doxygames.floatmedia.STOP"
        const val EXTRA_URI = "uri"
        const val EXTRA_MIME = "mime"
        const val EXTRA_OPACITY = "opacity"
        const val EXTRA_LOOP = "loop"
        const val EXTRA_SOUND = "sound"
        private const val CHANNEL = "floatmedia_overlay"
        private const val NOTIFICATION_ID = 73

        @Volatile var isShowing = false
            private set
    }

    private val overlayContext: Context by lazy {
        if (Build.VERSION.SDK_INT >= 30) {
            val display = getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)
            if (display != null) createDisplayContext(display).createWindowContext(
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, null
            ) else this
        } else this
    }
    private val wm by lazy { overlayContext.getSystemService(WINDOW_SERVICE) as WindowManager }
    private val notifications by lazy { getSystemService(NotificationManager::class.java) }
    private val mainHandler = Handler(Looper.getMainLooper())
    private val decoder = Executors.newSingleThreadExecutor()
    private var generation = 0
    private var root: LinearLayout? = null
    private var params: WindowManager.LayoutParams? = null
    private var body: FrameLayout? = null
    private var texture: TextureView? = null
    private var image: ImageView? = null
    private var player: ExoPlayer? = null
    private var soundButton: TextView? = null
    private var videoAspect = 0f
    private var opacity = 100
    private var repeatVideo = true
    private var sound = true
    private var locked = false
    private var foreground = false
    private val chrome = Color.rgb(24, 34, 48)
    private val mint = Color.rgb(106, 227, 181)

    private fun dp(n: Int) = (n * overlayContext.resources.displayMetrics.density + 0.5f).toInt()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        notifications.createNotificationChannel(NotificationChannel(
            CHANNEL, "Плавающее окно", NotificationManager.IMPORTANCE_LOW
        ).apply { description = "Управление открытым медиаокном FloatMedia" })
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent == null) {
            stopSelf()
            return START_NOT_STICKY
        }
        when (intent.action) {
            ACTION_SHOW -> {
                try {
                    ensureForeground()
                    if (!Settings.canDrawOverlays(this)) {
                        fail("Разреши показ поверх других приложений")
                        return START_NOT_STICKY
                    }
                    val value = intent.getStringExtra(EXTRA_URI)
                    val mime = intent.getStringExtra(EXTRA_MIME).orEmpty()
                    if (value == null || (!mime.startsWith("image/") && !mime.startsWith("video/"))) {
                        fail("Медиафайл не выбран")
                        return START_NOT_STICKY
                    }
                    readOptions(intent)
                    showMedia(Uri.parse(value), mime)
                } catch (_: Exception) { fail("Не удалось открыть плавающее окно") }
            }
            ACTION_CONFIG -> {
                if (root == null) stopSelf()
                else {
                    readOptions(intent)
                    applyOptions()
                }
            }
            ACTION_UNLOCK -> {
                if (root == null) stopSelf() else setLocked(false)
            }
            ACTION_STOP -> stopSelf()
            else -> stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun readOptions(intent: Intent) {
        opacity = intent.getIntExtra(EXTRA_OPACITY, opacity).coerceIn(20, 100)
        repeatVideo = intent.getBooleanExtra(EXTRA_LOOP, repeatVideo)
        sound = intent.getBooleanExtra(EXTRA_SOUND, sound)
    }

    private fun makeNotification(): Notification {
        val launch = PendingIntent.getActivity(
            this, 1, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        fun serviceAction(action: String, request: Int): PendingIntent = PendingIntent.getService(
            this, request, Intent(this, OverlayService::class.java).setAction(action),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("FloatMedia")
            .setContentText(if (locked) "Сквозные касания включены" else "Плавающее окно открыто")
            .setContentIntent(launch)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .addAction(Notification.Action.Builder(null, "Управление", serviceAction(ACTION_UNLOCK, 2)).build())
            .addAction(Notification.Action.Builder(null, "Закрыть", serviceAction(ACTION_STOP, 3)).build())
            .build()
    }

    private fun ensureForeground() {
        if (foreground) return
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIFICATION_ID, makeNotification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIFICATION_ID, makeNotification())
        }
        foreground = true
    }

    private fun refreshNotification() {
        if (Build.VERSION.SDK_INT < 33 || checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) {
            notifications.notify(NOTIFICATION_ID, makeNotification())
        }
    }

    private fun screenSize(): Pair<Int, Int> {
        if (Build.VERSION.SDK_INT >= 30) {
            val metrics = wm.currentWindowMetrics
            val insets = metrics.windowInsets.getInsetsIgnoringVisibility(
                WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()
            )
            return Pair(
                (metrics.bounds.width() - insets.left - insets.right).coerceAtLeast(dp(100)),
                (metrics.bounds.height() - insets.top - insets.bottom).coerceAtLeast(dp(100))
            )
        }
        val metrics = overlayContext.resources.displayMetrics
        return Pair(metrics.widthPixels, metrics.heightPixels)
    }

    private fun boundedSize(width: Int): Pair<Int, Int> {
        val (screenW, screenH) = screenSize()
        val fixedHeight = dp(84)
        // The media area stays in a 4:3 frame; video and images fit without cropping.
        val maxWidth = min(screenW, ((screenH - fixedHeight).coerceAtLeast(1) / 0.75f).toInt())
            .coerceAtLeast(1)
        val w = width.coerceIn(min(dp(176), maxWidth), maxWidth)
        val h = (w * 0.75f).roundToInt() + fixedHeight
        return Pair(w, min(h, screenH))
    }

    private fun makeControls(text: String, description: String, onClick: () -> Unit) =
        TextView(overlayContext).apply {
            this.text = text
            contentDescription = description
            textSize = 14f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            setTypeface(typeface, Typeface.BOLD)
            isClickable = true
            isFocusable = true
            setOnClickListener { onClick() }
        }

    private fun horizontalBar() = LinearLayout(overlayContext).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setBackgroundColor(chrome)
    }

    private fun showMedia(uri: Uri, mime: String) {
        clearOverlay()
        generation++
        locked = false

        val container = LinearLayout(overlayContext).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(Color.BLACK)
                setStroke(dp(1), Color.rgb(55, 72, 89))
                cornerRadius = dp(12).toFloat()
            }
            clipToOutline = true
        }

        val top = horizontalBar()
        val grip = TextView(overlayContext).apply {
            text = "  ⋮⋮  FloatMedia"
            textSize = 13f
            setTextColor(mint)
            gravity = Gravity.CENTER_VERTICAL
            contentDescription = "Перетащить окно"
            setTypeface(typeface, Typeface.BOLD)
            setOnTouchListener(dragAndScale())
        }
        top.addView(grip, LinearLayout.LayoutParams(0, -1, 1f))
        top.addView(makeControls("×", "Закрыть окно") { stopSelf() },
            LinearLayout.LayoutParams(dp(42), -1))
        container.addView(top, LinearLayout.LayoutParams(-1, dp(42)))

        val mediaFrame = FrameLayout(overlayContext).apply {
            setBackgroundColor(Color.BLACK)
            setOnTouchListener(dragAndScale())
        }
        container.addView(mediaFrame, LinearLayout.LayoutParams(-1, 0, 1f))

        val bottom = horizontalBar()
        fun addControl(view: TextView, weight: Float = 1f) {
            bottom.addView(view, LinearLayout.LayoutParams(0, -1, weight))
        }
        addControl(makeControls("−", "Уменьшить") { resize(0.85f) })
        addControl(makeControls("+", "Увеличить") { resize(1.18f) })
        if (mime.startsWith("video/")) {
            soundButton = makeControls(if (sound) "Звук" else "Без зв.", "Переключить звук") {
                sound = !sound
                player?.volume = if (sound) 1f else 0f
                soundButton?.text = if (sound) "Звук" else "Без зв."
                getSharedPreferences("floatmedia", MODE_PRIVATE).edit().putBoolean("sound", sound).apply()
            }
            addControl(soundButton!!, 1.35f)
        }
        addControl(makeControls("Сквозь", "Пропуск касаний") { setLocked(true) }, 1.55f)
        container.addView(bottom, LinearLayout.LayoutParams(-1, dp(42)))

        val (w, h) = boundedSize(dp(272))
        val layout = WindowManager.LayoutParams(
            w, h,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.LEFT
            x = dp(12)
            y = dp(72)
            alpha = opacity / 100f
        }
        root = container
        params = layout
        body = mediaFrame
        clampPosition(layout)
        wm.addView(container, layout)
        isShowing = true
        if (mime.startsWith("video/")) showVideo(uri, mediaFrame)
        else showImage(uri, mediaFrame)
        refreshNotification()
    }

    private fun showImage(uri: Uri, frame: FrameLayout) {
        val preview = ImageView(overlayContext).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            contentDescription = "Изображение"
        }
        image = preview
        frame.addView(preview, FrameLayout.LayoutParams(-1, -1))
        val token = generation
        decoder.execute {
            try {
                val source = ImageDecoder.createSource(contentResolver, uri)
                val drawable = ImageDecoder.decodeDrawable(source) { decoder, info, _ ->
                    val size = info.size
                    val maxSide = maxOf(size.width, size.height)
                    if (maxSide > 2048) {
                        val scale = 2048f / maxSide
                        decoder.setTargetSize(
                            (size.width * scale).roundToInt().coerceAtLeast(1),
                            (size.height * scale).roundToInt().coerceAtLeast(1)
                        )
                    }
                }
                mainHandler.post {
                    if (generation == token && image === preview) {
                        preview.setImageDrawable(drawable)
                        (drawable as? Animatable)?.start()
                    }
                }
            } catch (_: Exception) {
                mainHandler.post { if (generation == token) fail("Не удалось прочитать изображение") }
            }
        }
    }

    private fun showVideo(uri: Uri, frame: FrameLayout) {
        val surface = TextureView(overlayContext).apply { contentDescription = "Видео" }
        texture = surface
        frame.addView(surface, FrameLayout.LayoutParams(-1, -1, Gravity.CENTER))
        frame.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> fitVideo() }
        val activePlayer = ExoPlayer.Builder(this).build()
        player = activePlayer
        activePlayer.setVideoTextureView(surface)
        activePlayer.repeatMode = if (repeatVideo) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
        activePlayer.volume = if (sound) 1f else 0f
        activePlayer.addListener(object : Player.Listener {
            override fun onVideoSizeChanged(videoSize: VideoSize) {
                if (player !== activePlayer) return
                if (videoSize.width > 0 && videoSize.height > 0) {
                    videoAspect = videoSize.width * videoSize.pixelWidthHeightRatio / videoSize.height
                    fitVideo()
                }
            }
            override fun onPlayerError(error: PlaybackException) {
                if (player === activePlayer) fail("Видео не поддерживается или недоступно")
            }
        })
        activePlayer.setMediaItem(MediaItem.fromUri(uri))
        activePlayer.prepare()
        activePlayer.playWhenReady = true
    }

    private fun fitVideo() {
        val frame = body ?: return
        val surface = texture ?: return
        if (videoAspect <= 0f || frame.width < 1 || frame.height < 1) return
        val w = min(frame.width, (frame.height * videoAspect).roundToInt()).coerceAtLeast(1)
        val h = min(frame.height, (w / videoAspect).roundToInt()).coerceAtLeast(1)
        val old = surface.layoutParams
        if (old.width != w || old.height != h) {
            surface.layoutParams = FrameLayout.LayoutParams(w, h, Gravity.CENTER)
        }
    }

    private fun dragAndScale(): View.OnTouchListener {
        var lastRawX = 0f
        var lastRawY = 0f
        var resizing = false
        val detector = ScaleGestureDetector(overlayContext, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(detector: ScaleGestureDetector): Boolean {
                resizing = true
                resize(detector.scaleFactor.coerceIn(0.75f, 1.35f))
                return true
            }
        }).apply { isQuickScaleEnabled = false }

        return View.OnTouchListener { _, event ->
            detector.onTouchEvent(event)
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    lastRawX = event.rawX
                    lastRawY = event.rawY
                    resizing = false
                }
                MotionEvent.ACTION_POINTER_DOWN -> resizing = true
                MotionEvent.ACTION_MOVE -> {
                    if (!resizing && event.pointerCount == 1 && !detector.isInProgress) {
                        params?.let {
                            it.x += (event.rawX - lastRawX).roundToInt()
                            it.y += (event.rawY - lastRawY).roundToInt()
                            clampPosition(it)
                            updateWindow()
                        }
                    }
                    lastRawX = event.rawX
                    lastRawY = event.rawY
                }
                MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_UP -> resizing = false
            }
            true
        }
    }

    private fun resize(factor: Float) {
        val p = params ?: return
        val (w, h) = boundedSize((p.width * factor).roundToInt())
        p.width = w
        p.height = h
        clampPosition(p)
        updateWindow()
    }

    private fun clampPosition(p: WindowManager.LayoutParams) {
        val (screenW, screenH) = screenSize()
        p.x = p.x.coerceIn(0, (screenW - p.width).coerceAtLeast(0))
        p.y = p.y.coerceIn(0, (screenH - p.height).coerceAtLeast(0))
    }

    private fun updateWindow() {
        val view = root ?: return
        val p = params ?: return
        try { wm.updateViewLayout(view, p) }
        catch (_: Exception) { fail("Плавающее окно недоступно") }
    }

    private fun applyOptions() {
        player?.apply {
            volume = if (sound) 1f else 0f
            repeatMode = if (repeatVideo) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
        }
        soundButton?.text = if (sound) "Звук" else "Без зв."
        params?.let { it.alpha = allowedAlpha() }
        updateWindow()
    }

    private fun allowedAlpha(): Float {
        val requested = opacity / 100f
        if (!locked || Build.VERSION.SDK_INT < 31) return requested
        val input = getSystemService(InputManager::class.java)
        val maximum = input.maximumObscuringOpacityForTouch
        return min(requested, maximum.coerceIn(0f, 1f))
    }

    private fun setLocked(value: Boolean) {
        val p = params ?: return
        locked = value
        p.flags = if (value) p.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
            else p.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
        p.alpha = allowedAlpha()
        updateWindow()
        refreshNotification()
        if (value) Toast.makeText(this, "Вернуть управление можно из уведомления или FloatMedia", Toast.LENGTH_LONG).show()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        params?.let {
            val (w, h) = boundedSize(it.width)
            it.width = w
            it.height = h
            clampPosition(it)
            updateWindow()
        }
    }

    private fun clearOverlay() {
        generation++
        isShowing = false
        (image?.drawable as? Animatable)?.stop()
        image = null
        player?.release()
        player = null
        texture = null
        soundButton = null
        videoAspect = 0f
        root?.let { runCatching { wm.removeViewImmediate(it) } }
        root = null
        body = null
        params = null
    }

    private fun fail(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
        stopSelf()
    }

    override fun onDestroy() {
        clearOverlay()
        decoder.shutdownNow()
        mainHandler.removeCallbacksAndMessages(null)
        if (foreground) stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }
}
