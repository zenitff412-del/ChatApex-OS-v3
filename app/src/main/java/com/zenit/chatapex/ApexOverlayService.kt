package com.zenit.chatapex

import android.animation.ObjectAnimator
import android.animation.PropertyValuesHolder
import android.animation.ValueAnimator
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

class ApexOverlayService : Service() {

    companion object {
        const val ACTION_SHOW = "com.zenit.chatapex.OVERLAY_SHOW"
        const val ACTION_HIDE = "com.zenit.chatapex.OVERLAY_HIDE"
        const val ACTION_UPDATE_TEXT = "com.zenit.chatapex.OVERLAY_UPDATE_TEXT"
        const val EXTRA_STATUS = "overlay_status"
        const val EXTRA_TRANSCRIPT = "overlay_transcript"

        @Volatile
        var isShowing: Boolean = false
    }

    private var windowManager: WindowManager? = null
    private var overlayView: View? = null
    private var statusView: TextView? = null
    private var transcriptView: TextView? = null
    private var pulseAnim: ObjectAnimator? = null
    private val handler = Handler(Looper.getMainLooper())

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_HIDE -> {
                hideOverlay()
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_UPDATE_TEXT -> {
                val st = intent.getStringExtra(EXTRA_STATUS)
                val tr = intent.getStringExtra(EXTRA_TRANSCRIPT)
                handler.post {
                    if (!st.isNullOrBlank()) statusView?.text = st
                    if (!tr.isNullOrBlank()) transcriptView?.text = tr
                }
                return START_NOT_STICKY
            }
            else -> {
                val st = intent?.getStringExtra(EXTRA_STATUS) ?: "ChatApex OS Active"
                val tr = intent?.getStringExtra(EXTRA_TRANSCRIPT) ?: "Hey Apex detected — Listening..."
                showOverlay(st, tr)
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        hideOverlay()
        super.onDestroy()
    }

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), resources.displayMetrics).toInt()

    private fun showOverlay(statusText: String, transcriptText: String) {
        if (!Settings.canDrawOverlays(this)) {
            stopSelf()
            return
        }

        if (overlayView != null) {
            statusView?.text = statusText
            transcriptView?.text = transcriptText
            return
        }

        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager

        // Root Royal Obsidian + Gold/Crimson Floating Sheet (Gemini-style bottom overlay)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(16))
            background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(Color.parseColor("#F40E1014"), Color.parseColor("#F4171A21"))
            ).apply {
                cornerRadius = dp(24).toFloat()
                setStroke(dp(2), Color.parseColor("#3C4048"))
            }
            elevation = dp(16).toFloat()
        }

        // Top Row: Circular Logo + Status + Close Button
        val topRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val logoView = ImageView(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(50), dp(50)).apply {
                marginEnd = dp(12)
            }
            scaleType = ImageView.ScaleType.CENTER_CROP
            try {
                assets.open("apex_logo_circle.png").use { stream ->
                    val bmp: Bitmap? = BitmapFactory.decodeStream(stream)
                    if (bmp != null) setImageBitmap(bmp)
                }
            } catch (_: Exception) {
                setImageResource(R.mipmap.ic_launcher_round)
            }
        }

        // Subtle royal pulse animation on the circular logo
        pulseAnim = ObjectAnimator.ofPropertyValuesHolder(
            logoView,
            PropertyValuesHolder.ofFloat("scaleX", 1.0f, 1.09f),
            PropertyValuesHolder.ofFloat("scaleY", 1.0f, 1.09f)
        ).apply {
            duration = 850L
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.REVERSE
            start()
        }

        val textCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }

        statusView = TextView(this).apply {
            text = statusText
            setTextColor(Color.parseColor("#F1F3F4"))
            textSize = 14f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
        }

        transcriptView = TextView(this).apply {
            text = transcriptText
            setTextColor(Color.parseColor("#F6F3EC"))
            textSize = 12.5f
            maxLines = 2
        }

        textCol.addView(statusView)
        textCol.addView(transcriptView)

        val closeBtn = TextView(this).apply {
            text = "✕"
            setTextColor(Color.parseColor("#E8EAED"))
            textSize = 16f
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(dp(34), dp(34))
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#22FFFFFF"))
                setStroke(dp(1), Color.parseColor("#3C4048"))
            }
            setOnClickListener {
                hideOverlay()
                stopSelf()
            }
        }

        topRow.addView(logoView)
        topRow.addView(textCol)
        topRow.addView(closeBtn)
        root.addView(topRow)

        // Action Row: Voice Live | Share Screen | Open Full App
        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(12)
            }
        }

        fun makeActionChip(label: String, bgHex: String, strokeHex: String, onClick: () -> Unit): TextView {
            return TextView(this).apply {
                text = label
                setTextColor(Color.parseColor("#F6F3EC"))
                textSize = 12f
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                gravity = Gravity.CENTER
                setPadding(dp(10), dp(8), dp(10), dp(8))
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = dp(6)
                }
                background = GradientDrawable().apply {
                    cornerRadius = dp(14).toFloat()
                    setColor(Color.parseColor(bgHex))
                    setStroke(dp(1), Color.parseColor(strokeHex))
                }
                setOnClickListener { onClick() }
            }
        }

        btnRow.addView(makeActionChip("🎙 Ask Apex", "#26FFFFFF", "#3C4048") {
            launchMainAction(MainActivity.ACTION_OPEN_VOICE_LIVE)
        })
        btnRow.addView(makeActionChip("📱 Screen Share", "#22FFFFFF", "#5F6368") {
            launchMainAction(MainActivity.ACTION_OPEN_SCREEN_SHARE)
        })
        btnRow.addView(makeActionChip("↗ Open OS", "#22FFFFFF", "#3C4048") {
            launchMainAction(MainActivity.ACTION_OPEN_CHAT)
        })
        root.addView(btnRow)

        val overlayType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            y = dp(24)
        }

        try {
            windowManager?.addView(root, params)
            overlayView = root
            isShowing = true
        } catch (_: Exception) {
            isShowing = false
        }
    }

    private fun launchMainAction(actionName: String) {
        hideOverlay()
        val intent = Intent(this, MainActivity::class.java).apply {
            action = actionName
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        startActivity(intent)
        stopSelf()
    }

    private fun hideOverlay() {
        pulseAnim?.cancel()
        pulseAnim = null
        overlayView?.let { v ->
            try {
                windowManager?.removeView(v)
            } catch (_: Exception) {
            }
        }
        overlayView = null
        isShowing = false
    }
}
