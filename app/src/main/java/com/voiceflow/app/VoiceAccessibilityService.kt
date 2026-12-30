package com.voiceflow.app

import android.Manifest
import android.accessibilityservice.AccessibilityService
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.media.MediaRecorder
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import android.widget.ProgressBar
import android.widget.Toast
import java.io.File
import java.util.concurrent.Executors
import kotlin.math.abs

class VoiceAccessibilityService : AccessibilityService() {

    companion object {
        private const val CHANNEL_ID = "voiceflow_mic_channel"
        private const val NOTIF_ID = 4041

        @Volatile
        var instance: VoiceAccessibilityService? = null
            private set

        fun refreshBubbleVisibility() {
            instance?.applyBubbleVisibility()
        }
    }

    private enum class State { IDLE, RECORDING, PROCESSING }

    private var state = State.IDLE
    private lateinit var windowManager: WindowManager
    private var bubbleContainer: FrameLayout? = null
    private var bubbleBg: GradientDrawable? = null
    private var micIconView: MicIconView? = null
    private var spinner: ProgressBar? = null
    private var pulseAnim: ObjectAnimator? = null
    private var layoutParams: WindowManager.LayoutParams? = null

    private var mediaRecorder: MediaRecorder? = null
    private var audioFile: File? = null
    private var lastEditableNode: AccessibilityNodeInfo? = null

    private val mainHandler = Handler(Looper.getMainLooper())
    private val executor = Executors.newSingleThreadExecutor()

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        createNotificationChannel()
        setupFloatingBubble()
        applyBubbleVisibility()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val src = event?.source ?: return
        if (src.isEditable) {
            lastEditableNode = src
        }
    }

    override fun onInterrupt() {
        stopRecordingCleanup()
    }

    override fun onDestroy() {
        super.onDestroy()
        instance = null
        stopRecordingCleanup()
        bubbleContainer?.let {
            try {
                windowManager.removeView(it)
            } catch (_: Exception) {
            }
        }
        executor.shutdownNow()
    }

    private fun createNotificationChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            "VoiceFlow Microphone",
            NotificationManager.IMPORTANCE_LOW
        )
        val nm = getSystemService(NotificationManager::class.java)
        nm?.createNotificationChannel(channel)
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun setupFloatingBubble() {
        val sizePx = dp(56)

        val bg = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.parseColor("#6C5CE7"))
            setStroke(dp(2), Color.parseColor("#33FFFFFF"))
        }
        bubbleBg = bg

        val icon = MicIconView(this).apply {
            layoutParams = FrameLayout.LayoutParams(dp(28), dp(28), Gravity.CENTER)
        }
        micIconView = icon

        val progress = ProgressBar(this).apply {
            isIndeterminate = true
            visibility = View.GONE
            layoutParams = FrameLayout.LayoutParams(dp(28), dp(28), Gravity.CENTER)
        }
        spinner = progress

        val container = FrameLayout(this).apply {
            background = bg
            elevation = dp(8).toFloat()
            addView(icon)
            addView(progress)
        }

        val params = WindowManager.LayoutParams(
            sizePx,
            sizePx,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = resources.displayMetrics.widthPixels - sizePx - dp(16)
            y = (resources.displayMetrics.heightPixels * 0.55f).toInt()
        }

        var startX = 0
        var startY = 0
        var touchX = 0f
        var touchY = 0f
        var moved = false
        val dragThreshold = dp(8)

        container.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    startX = params.x
                    startY = params.y
                    touchX = event.rawX
                    touchY = event.rawY
                    moved = false
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - touchX).toInt()
                    val dy = (event.rawY - touchY).toInt()
                    if (abs(dx) > dragThreshold || abs(dy) > dragThreshold) {
                        moved = true
                    }
                    if (moved) {
                        params.x = startX + dx
                        params.y = startY + dy
                        try {
                            windowManager.updateViewLayout(container, params)
                        } catch (_: Exception) {
                        }
                    }
                    true
                }

                MotionEvent.ACTION_UP -> {
                    if (!moved) {
                        onBubbleTapped()
                    }
                    true
                }

                else -> false
            }
        }

        bubbleContainer = container
        layoutParams = params

        try {
            windowManager.addView(container, params)
        } catch (e: Exception) {
            toast("Overlay failed: ${e.message}")
        }
    }

    fun applyBubbleVisibility() {
        val visible = getSharedPreferences(GeminiClient.PREFS_NAME, MODE_PRIVATE)
            .getBoolean(GeminiClient.KEY_BUBBLE_VISIBLE, true)
        mainHandler.post {
            bubbleContainer?.visibility = if (visible) View.VISIBLE else View.GONE
        }
    }

    private fun onBubbleTapped() {
        when (state) {
            State.IDLE -> startRecording()
            State.RECORDING -> stopAndTranscribe()
            State.PROCESSING -> toast("Cleaning up transcript...")
        }
    }

    private fun startRecording() {
        val prefs = getSharedPreferences(GeminiClient.PREFS_NAME, MODE_PRIVATE)
        val apiKey = prefs.getString(GeminiClient.KEY_API, "").orEmpty().trim()
        if (apiKey.isEmpty()) {
            toast("Open VoiceFlow and save your Gemini API key first.")
            return
        }

        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            toast("Grant Microphone permission inside the VoiceFlow app first.")
            return
        }

        startMicForeground()

        try {
            val outFile = File(cacheDir, "voiceflow_capture.m4a")
            if (outFile.exists()) outFile.delete()
            audioFile = outFile

            val recorder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                MediaRecorder(this)
            } else {
                @Suppress("DEPRECATION")
                MediaRecorder()
            }

            recorder.apply {
                setAudioSource(MediaRecorder.AudioSource.MIC)
                setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                setAudioSamplingRate(16000)
                setAudioEncodingBitRate(32000)
                setOutputFile(outFile.absolutePath)
                prepare()
                start()
            }

            mediaRecorder = recorder
            setUiState(State.RECORDING)
        } catch (e: Exception) {
            stopRecordingCleanup()
            toast("Mic error: ${e.message}")
        }
    }

    private fun stopAndTranscribe() {
        try {
            mediaRecorder?.stop()
        } catch (_: Exception) {
        }
        try {
            mediaRecorder?.release()
        } catch (_: Exception) {
        }
        mediaRecorder = null
        stopMicForeground()

        val captured = audioFile
        if (captured == null || !captured.exists() || captured.length() < 100) {
            setUiState(State.IDLE)
            toast("Recording too short.")
            return
        }

        setUiState(State.PROCESSING)

        val prefs = getSharedPreferences(GeminiClient.PREFS_NAME, MODE_PRIVATE)
        val apiKey = prefs.getString(GeminiClient.KEY_API, "").orEmpty()
        val model = prefs.getString(GeminiClient.KEY_MODEL, GeminiClient.DEFAULT_MODEL)
            ?: GeminiClient.DEFAULT_MODEL
        val prompt = prefs.getString(GeminiClient.KEY_PROMPT, GeminiClient.DEFAULT_PROMPT)
            ?: GeminiClient.DEFAULT_PROMPT

        executor.execute {
            val result = GeminiClient.transcribeAndClean(apiKey, model, prompt, captured)
            captured.delete()

            mainHandler.post {
                setUiState(State.IDLE)
                result.onSuccess { cleaned ->
                    if (cleaned.isBlank()) {
                        toast("No speech detected.")
                    } else {
                        insertTextIntoActiveField(cleaned)
                    }
                }.onFailure { err ->
                    toast(err.message ?: "Transcription failed.")
                }
            }
        }
    }

    private fun insertTextIntoActiveField(text: String) {
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("VoiceFlow", text))

        val target = findEditableTarget()
        if (target == null) {
            toast("Copied to clipboard (tap a text box next time).")
            return
        }

        val pasted = target.performAction(AccessibilityNodeInfo.ACTION_PASTE)
        if (pasted) return

        // Fallback if the target app ignores ACTION_PASTE
        val existing = target.text?.toString().orEmpty()
        val combined = if (existing.isEmpty()) text else "$existing $text"
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, combined)
        }
        val setOk = target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        if (!setOk) {
            toast("Copied to clipboard — tap Paste.")
        }
    }

    private fun findEditableTarget(): AccessibilityNodeInfo? {
        val focused = rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        if (focused != null && focused.isEditable) {
            return focused
        }
        val fallback = lastEditableNode
        if (fallback != null && fallback.refresh() && fallback.isEditable) {
            return fallback
        }
        return null
    }

    private fun setUiState(newState: State) {
        state = newState
        pulseAnim?.cancel()
        bubbleContainer?.alpha = 1f

        when (newState) {
            State.IDLE -> {
                bubbleBg?.setColor(Color.parseColor("#6C5CE7"))
                micIconView?.isRecording = false
                micIconView?.visibility = View.VISIBLE
                spinner?.visibility = View.GONE
            }

            State.RECORDING -> {
                bubbleBg?.setColor(Color.parseColor("#EF4444"))
                micIconView?.isRecording = true
                micIconView?.visibility = View.VISIBLE
                spinner?.visibility = View.GONE
                bubbleContainer?.let { view ->
                    pulseAnim = ObjectAnimator.ofFloat(view, "alpha", 1f, 0.6f).apply {
                        duration = 600
                        repeatCount = ValueAnimator.INFINITE
                        repeatMode = ValueAnimator.REVERSE
                        start()
                    }
                }
            }

            State.PROCESSING -> {
                bubbleBg?.setColor(Color.parseColor("#8B5CF6"))
                micIconView?.visibility = View.GONE
                spinner?.visibility = View.VISIBLE
            }
        }
    }

    private fun startMicForeground() {
        try {
            val notif = Notification.Builder(this, CHANNEL_ID)
                .setContentTitle("VoiceFlow")
                .setContentText("Listening...")
                .setSmallIcon(android.R.drawable.ic_btn_speak_now)
                .setOngoing(true)
                .build()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
            } else {
                startForeground(NOTIF_ID, notif)
            }
        } catch (_: Exception) {
        }
    }

    private fun stopMicForeground() {
        try {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } catch (_: Exception) {
        }
    }

    private fun stopRecordingCleanup() {
        try {
            mediaRecorder?.stop()
        } catch (_: Exception) {
        }
        try {
            mediaRecorder?.release()
        } catch (_: Exception) {
        }
        mediaRecorder = null
        stopMicForeground()
        mainHandler.post { setUiState(State.IDLE) }
    }

    private fun toast(msg: String) {
        mainHandler.post {
            Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
        }
    }

    private class MicIconView(context: Context) : View(context) {
        var isRecording: Boolean = false
            set(value) {
                field = value
                invalidate()
            }

        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.FILL
        }

        private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            val h = height.toFloat()

            if (isRecording) {
                val pad = w * 0.24f
                val radius = w * 0.14f
                canvas.drawRoundRect(pad, pad, w - pad, h - pad, radius, radius, fillPaint)
            } else {
                val cx = w / 2f
                val capW = w * 0.28f
                val capTop = h * 0.12f
                val capBottom = h * 0.58f
                val capRect = RectF(cx - capW / 2f, capTop, cx + capW / 2f, capBottom)
                canvas.drawRoundRect(capRect, capW / 2f, capW / 2f, fillPaint)

                strokePaint.strokeWidth = w * 0.09f
                val arcR = w * 0.26f
                val arcTop = h * 0.34f
                val arcBottom = h * 0.72f
                canvas.drawArc(
                    RectF(cx - arcR, arcTop, cx + arcR, arcBottom),
                    0f,
                    180f,
                    false,
                    strokePaint
                )
                canvas.drawLine(cx, arcBottom, cx, h * 0.88f, strokePaint)
                canvas.drawLine(cx - w * 0.16f, h * 0.88f, cx + w * 0.16f, h * 0.88f, strokePaint)
            }
        }
    }
}
