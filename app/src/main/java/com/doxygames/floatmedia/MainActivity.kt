package com.doxygames.floatmedia

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import android.provider.Settings
import android.view.Gravity
import android.view.WindowInsets
import android.widget.*

class MainActivity : Activity() {
    private val ink = Color.rgb(11, 16, 25)
    private val panel = Color.rgb(24, 34, 48)
    private val mint = Color.rgb(106, 227, 181)
    private val white = Color.rgb(238, 242, 245)
    private val muted = Color.rgb(162, 180, 193)
    private val prefs by lazy { getSharedPreferences("floatmedia", MODE_PRIVATE) }
    private var selected: Uri? = null
    private var mediaType = ""
    private var opacity = 100
    private var loop = true
    private var sound = true
    private var pendingOverlayPermission = false
    private lateinit var fileLabel: TextView
    private lateinit var opacityLabel: TextView
    private lateinit var status: TextView
    private lateinit var soundSwitch: Switch
    private val pickCode = 100
    private val notificationCode = 101

    private fun dp(n: Int) = (n * resources.displayMetrics.density + 0.5f).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        selected = prefs.getString("uri", null)?.let(Uri::parse)
        mediaType = prefs.getString("mime", "") ?: ""
        opacity = prefs.getInt("opacity", 100).coerceIn(20, 100)
        loop = prefs.getBoolean("loop", true)
        sound = prefs.getBoolean("sound", true)
        pendingOverlayPermission = savedInstanceState?.getBoolean("pendingPermission") ?: false
        buildUI()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean("pendingPermission", pendingOverlayPermission)
        super.onSaveInstanceState(outState)
    }

    private fun makeBackground(color: Int, radius: Int = 18) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radius).toFloat()
    }

    private fun label(value: String, size: Float, color: Int = white, bold: Boolean = false) =
        TextView(this).apply {
            text = value
            textSize = size
            setTextColor(color)
            if (bold) setTypeface(typeface, Typeface.BOLD)
            includeFontPadding = false
        }

    private fun button(value: String, primary: Boolean = false, action: () -> Unit) =
        Button(this).apply {
            text = value
            isAllCaps = false
            textSize = 15f
            setTextColor(if (primary) ink else white)
            background = makeBackground(if (primary) mint else Color.rgb(37, 51, 66), 14)
            minHeight = dp(48)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            setOnClickListener { action() }
        }

    private fun LinearLayout.addBlock(view: android.view.View, margin: Int = 12) {
        addView(view, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(margin) })
    }

    private fun buildUI() {
        val scroll = ScrollView(this).apply {
            setBackgroundColor(ink)
            clipToPadding = false
            isFillViewport = true
        }
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(26), dp(22), dp(30))
        }
        scroll.addView(body)
        scroll.setOnApplyWindowInsetsListener { _, insets ->
            if (Build.VERSION.SDK_INT >= 30) {
                val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                scroll.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            }
            insets
        }
        setContentView(scroll)
        body.addBlock(label("FloatMedia", 34f, white, true), 0)
        body.addBlock(label("Фото и видео поверх других приложений", 15f, muted), 8)

        val mediaPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = makeBackground(panel, 22)
            setPadding(dp(16), dp(18), dp(16), dp(16))
        }
        body.addBlock(mediaPanel, 28)
        mediaPanel.addBlock(label("Медиафайл", 20f, white, true), 0)
        fileLabel = label("Файл не выбран", 14f, muted).apply {
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        mediaPanel.addBlock(fileLabel, 10)
        mediaPanel.addBlock(button("Выбрать фото / видео") { chooseMedia() }, 16)
        mediaPanel.addBlock(button("Показать поверх", true) { prepareToShow() }, 10)

        val options = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = makeBackground(panel, 22)
            setPadding(dp(16), dp(18), dp(16), dp(12))
        }
        body.addBlock(options, 16)
        options.addBlock(label("Настройки окна", 20f, white, true), 0)
        opacityLabel = label("Прозрачность: 100%", 15f)
        options.addBlock(opacityLabel, 18)
        val seek = SeekBar(this).apply {
            max = 80
            progress = opacity - 20
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar?, progress: Int, fromUser: Boolean) {
                    opacity = progress + 20
                    refreshOpacityLabel()
                    if (fromUser) saveOptions()
                }
                override fun onStartTrackingTouch(bar: SeekBar?) {}
                override fun onStopTrackingTouch(bar: SeekBar?) { applyOptions() }
            })
        }
        options.addBlock(seek, 6)
        options.addBlock(Switch(this).apply {
            text = "Повтор видео"
            textSize = 15f
            setTextColor(white)
            isChecked = loop
            setOnCheckedChangeListener { _, checked ->
                loop = checked
                applyOptions()
            }
        }, 8)
        soundSwitch = Switch(this).apply {
            text = "Звук видео"
            textSize = 15f
            setTextColor(white)
            isChecked = sound
            setOnCheckedChangeListener { _, checked ->
                sound = checked
                applyOptions()
            }
        }
        options.addBlock(soundSwitch, 12)

        body.addBlock(button("Вернуть управление окном") {
            if (OverlayService.isShowing) {
                startService(Intent(this, OverlayService::class.java).setAction(OverlayService.ACTION_UNLOCK))
            } else toast("Окно не открыто")
        }, 18)
        body.addBlock(button("Закрыть плавающее окно") {
            stopService(Intent(this, OverlayService::class.java))
            toast("Окно закрыто")
        }, 10)
        status = label("", 13f, muted)
        body.addBlock(status, 16)
        body.addBlock(label("Окно можно двигать одним пальцем и масштабировать двумя. Кнопки − и + тоже меняют размер. Режим «Сквозь» пропускает касания к приложению под окном.", 13f, muted), 14)

        refreshFileLabel()
        refreshOpacityLabel()
        refreshStatus()
    }

    private fun refreshOpacityLabel() {
        opacityLabel.text = "Непрозрачность: " + opacity + "%"
    }

    private fun refreshFileLabel() {
        val uri = selected
        fileLabel.text = if (uri == null) "Файл не выбран" else queryName(uri)
    }

    private fun queryName(uri: Uri): String {
        return try {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                if (it.moveToFirst()) it.getString(0) else null
            } ?: "Выбран медиафайл"
        } catch (_: Exception) { "Выбран медиафайл" }
    }

    private fun chooseMedia() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("image/*", "video/*"))
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        }
        try { startActivityForResult(intent, pickCode) }
        catch (_: Exception) { toast("Не удалось открыть выбор файла") }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != pickCode || resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        val mime = contentResolver.getType(uri) ?: run {
            val name = queryName(uri).lowercase()
            when {
                listOf(".mp4", ".webm", ".mkv", ".mov", ".3gp").any { name.endsWith(it) } -> "video/*"
                listOf(".png", ".jpg", ".jpeg", ".gif", ".webp", ".heic").any { name.endsWith(it) } -> "image/*"
                else -> ""
            }
        }
        if (!mime.startsWith("image/") && !mime.startsWith("video/")) {
            toast("Выбери изображение или видео")
            return
        }
        val old = selected
        try {
            contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            prefs.edit().putString("uri", uri.toString()).putString("mime", mime).apply()
            // Keep the previous grant while its overlay could still be playing.
            if (old != null && old != uri && !OverlayService.isShowing) {
                runCatching { contentResolver.releasePersistableUriPermission(old, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            }
        } catch (_: SecurityException) {
            prefs.edit().remove("uri").remove("mime").apply()
        }
        selected = uri
        mediaType = mime
        refreshFileLabel()
    }

    private fun saveOptions() {
        prefs.edit().putInt("opacity", opacity).putBoolean("loop", loop).putBoolean("sound", sound).apply()
    }

    private fun applyOptions() {
        saveOptions()
        if (OverlayService.isShowing) {
            startService(withOptions(Intent(this, OverlayService::class.java).setAction(OverlayService.ACTION_CONFIG)))
        }
    }

    private fun withOptions(intent: Intent): Intent = intent.apply {
        putExtra(OverlayService.EXTRA_OPACITY, opacity)
        putExtra(OverlayService.EXTRA_LOOP, loop)
        putExtra(OverlayService.EXTRA_SOUND, sound)
    }

    private fun prepareToShow() {
        if (selected == null) {
            toast("Сначала выбери фото или видео")
            return
        }
        if (!Settings.canDrawOverlays(this)) {
            pendingOverlayPermission = true
            try {
                startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + packageName)))
            } catch (_: Exception) {
                pendingOverlayPermission = false
                toast("Включи разрешение поверх других приложений в настройках")
            }
            return
        }
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), notificationCode)
            return
        }
        launchOverlay()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == notificationCode) launchOverlay()
    }

    private fun launchOverlay() {
        val uri = selected ?: return
        if (!Settings.canDrawOverlays(this)) {
            toast("Нет разрешения на плавающее окно")
            return
        }
        val intent = withOptions(Intent(this, OverlayService::class.java).apply {
            action = OverlayService.ACTION_SHOW
            putExtra(OverlayService.EXTRA_URI, uri.toString())
            putExtra(OverlayService.EXTRA_MIME, mediaType)
        })
        try {
            startForegroundService(intent)
            moveTaskToBack(true)
        } catch (_: Exception) {
            toast("Не удалось запустить окно")
        }
    }

    override fun onResume() {
        super.onResume()
        if (::status.isInitialized) refreshStatus()
        if (::soundSwitch.isInitialized) {
            val savedSound = prefs.getBoolean("sound", true)
            if (sound != savedSound) {
                sound = savedSound
                soundSwitch.isChecked = savedSound
            }
        }
        if (pendingOverlayPermission) {
            pendingOverlayPermission = false
            if (Settings.canDrawOverlays(this)) prepareToShow()
            else toast("Разрешение не выдано. Нажми «Показать поверх» ещё раз.")
        }
    }

    private fun refreshStatus() {
        status.text = if (Settings.canDrawOverlays(this)) "Разрешение на плавающее окно включено" else "Для работы нужно разрешение поверх других приложений"
    }

    private fun toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
}
