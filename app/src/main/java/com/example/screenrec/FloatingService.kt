package com.example.screenrec

import android.app.*
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import kotlin.math.abs

/**
 * Idle button : recording na cholle red button (tap = start)
 * Panel       : recording PAUSE hole [Resume] [Stop] ashe (pause-er shomoy kichu record hoy na)
 * Recording cholar shomoy kichui dekhay na, tai video-te ashe na.
 */
class FloatingService : Service() {

    companion object {
        const val SHOW = "show"
        const val HIDE = "hide"
        const val CLOSE = "close"
        const val SHOW_PANEL = "show_panel"
        const val HIDE_PANEL = "hide_panel"
        const val SHOW_HOTSPOT = "show_hotspot"
        private const val CH = "float_channel"
        private const val NID = 2

        fun send(ctx: Context, action: String, force: Boolean = false, elapsedMs: Long = 0L) {
            val on = ctx.getSharedPreferences("rec", Context.MODE_PRIVATE).getBoolean("floating", false)
            if (!on && !force) return
            try {
                ctx.startService(Intent(ctx, FloatingService::class.java).setAction(action).putExtra("elapsed", elapsedMs))
            } catch (_: Exception) {}
        }
    }

    private lateinit var wm: WindowManager
    private var btn: View? = null
    private var panel: View? = null
    private var hotspot: View? = null
    private val prefs by lazy { getSharedPreferences("rec", Context.MODE_PRIVATE) }

    override fun onBind(i: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
    }

    override fun onStartCommand(i: Intent?, flags: Int, startId: Int): Int {
        when (i?.action) {
            SHOW -> { goForeground(); show() }
            HIDE -> hide()
            SHOW_PANEL -> { goForeground(); hide(); hideHotspot(); showPanel(i?.getLongExtra("elapsed", 0L) ?: 0L) }
            SHOW_HOTSPOT -> { goForeground(); showHotspot() }
            HIDE_PANEL -> {
                hidePanel()
                if (RecorderService.active) showHotspot() else hideHotspot()
                if (!prefs.getBoolean("floating", false) && !RecorderService.active) {
                    stopForeground(STOP_FOREGROUND_REMOVE); stopSelf()
                }
            }
            CLOSE -> closeFloating()
        }
        return START_NOT_STICKY
    }

    private fun closeFloating() {
        prefs.edit().putBoolean("floating", false).apply() // recording shesh holeo ar ferot ashbe na
        hide(); hidePanel(); hideHotspot()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    @Suppress("DEPRECATION")
    private fun goForeground() {
        try {
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel("float_channel2", "Floating button", NotificationManager.IMPORTANCE_LOW))
            val close = PendingIntent.getService(
                this, 10, Intent(this, FloatingService::class.java).setAction(CLOSE),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            val n = Notification.Builder(this, "float_channel2")
                .setSmallIcon(android.R.drawable.presence_video_online)
                .setContentTitle("Floating record button chalu ache")
                .setContentText("Bondho korte \"Close button\" chapo, ba button-e long-press koro")
                .setOngoing(true)
                .addAction(android.R.drawable.ic_delete, "Close button", close)
                .build()
            if (Build.VERSION.SDK_INT >= 34)
                startForeground(NID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            else startForeground(NID, n)
        } catch (_: Exception) {}
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun newParams(w: Int, h: Int) = WindowManager.LayoutParams(
        w, h,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
        PixelFormat.TRANSLUCENT
    ).apply {
        gravity = Gravity.TOP or Gravity.START
        x = prefs.getInt("fx", 0)
        y = prefs.getInt("fy", dp(200))
    }

    private fun circle(color: String) = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(Color.parseColor(color))
        setStroke(dp(2), Color.WHITE)
    }

    private fun iconView(layers: LayerDrawable, size: Int) = ImageView(this).apply {
        setImageDrawable(layers)
        scaleType = ImageView.ScaleType.FIT_XY
        layoutParams = LinearLayout.LayoutParams(size, size).apply { setMargins(dp(4), dp(4), dp(4), dp(4)) }
    }

    /** Drag = move, tap = onClick, long-press (0.7s) = onLong */
    private fun makeDraggable(
        target: View, root: View, lp: WindowManager.LayoutParams,
        onLong: (() -> Unit)? = null, onClick: (() -> Unit)?
    ) {
        val h = Handler(Looper.getMainLooper())
        var downX = 0f; var downY = 0f; var sx = 0; var sy = 0; var moved = false; var longFired = false
        val longRun = Runnable {
            if (!moved) {
                longFired = true
                target.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                onLong?.invoke()
            }
        }
        target.setOnTouchListener { _, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX; downY = e.rawY; sx = lp.x; sy = lp.y; moved = false; longFired = false
                    if (onLong != null) h.postDelayed(longRun, 700)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - downX; val dy = e.rawY - downY
                    if (abs(dx) > 12 || abs(dy) > 12) { moved = true; h.removeCallbacks(longRun) }
                    if (moved) {
                        lp.x = sx + dx.toInt(); lp.y = sy + dy.toInt()
                        try { wm.updateViewLayout(root, lp) } catch (_: Exception) {}
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    h.removeCallbacks(longRun)
                    if (moved) prefs.edit().putInt("fx", lp.x).putInt("fy", lp.y).apply()
                    else if (!longFired && e.action == MotionEvent.ACTION_UP) onClick?.invoke()
                    true
                }
                else -> false
            }
        }
    }

    // ---------------- Idle button ----------------
    private fun show() {
        if (btn != null || !Settings.canDrawOverlays(this)) return
        val bg = LayerDrawable(arrayOf(
            circle("#CCE53935"),
            GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.WHITE) }
        )).apply { val p = dp(17); setLayerInset(1, p, p, p, p) }

        val ball = ImageView(this).apply {
            setImageDrawable(bg)
            scaleType = ImageView.ScaleType.FIT_XY
            layoutParams = FrameLayout.LayoutParams(dp(52), dp(52), Gravity.BOTTOM or Gravity.START)
        }
        // chhoto cross (x) button: tap korle floating button bondho
        val cross = TextView(this).apply {
            text = "\u00D7"
            setTextColor(Color.WHITE)
            textSize = 15f
            gravity = Gravity.CENTER
            includeFontPadding = false
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#E6424242"))
                setStroke(dp(1), Color.WHITE)
            }
            layoutParams = FrameLayout.LayoutParams(dp(22), dp(22), Gravity.TOP or Gravity.END)
            setOnClickListener {
                Toast.makeText(this@FloatingService, "Floating button bondho. App theke abar on korte parbe.", Toast.LENGTH_LONG).show()
                closeFloating()
            }
        }
        val v = FrameLayout(this).apply { addView(ball); addView(cross) }
        val lp = newParams(dp(64), dp(64))
        makeDraggable(ball, v, lp, onLong = {
            Toast.makeText(this, "Floating button bondho. App theke abar on korte parbe.", Toast.LENGTH_LONG).show()
            closeFloating()
        }) {
            hide() // tap korar sathe sathe lukiye jay
            startActivity(Intent(this, CaptureActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION))
        }
        wm.addView(v, lp)
        btn = v
    }

    private fun hide() {
        btn?.let { try { wm.removeView(it) } catch (_: Exception) {} }
        btn = null
    }

    // ---------------- Pause panel: [Resume] [Stop] ----------------
    private fun fmt(ms: Long): String {
        val s = ms / 1000
        val hh = s / 3600; val mm = (s % 3600) / 60; val ss = s % 60
        return if (hh > 0) String.format("%d:%02d:%02d", hh, mm, ss) else String.format("%02d:%02d", mm, ss)
    }

    private fun showPanel(elapsedMs: Long) {
        if (panel != null || !Settings.canDrawOverlays(this)) return
        val size = dp(48)

        val resumeBg = LayerDrawable(arrayOf(
            circle("#E643A047"),
            resources.getDrawable(android.R.drawable.ic_media_play, theme).mutate().apply { setTint(Color.WHITE) }
        )).apply { val p = dp(11); setLayerInset(1, p, p, p, p) }

        val stopBg = LayerDrawable(arrayOf(
            circle("#E6E53935"),
            GradientDrawable().apply { shape = GradientDrawable.RECTANGLE; cornerRadius = dp(3).toFloat(); setColor(Color.WHITE) }
        )).apply { val p = dp(16); setLayerInset(1, p, p, p, p) }

        val resume = iconView(resumeBg, size)
        val stop = iconView(stopBg, size)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(6), dp(6), dp(6), dp(6))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(32).toFloat()
                setColor(Color.parseColor("#CC202124"))
            }
            gravity = Gravity.CENTER_VERTICAL
            // pause-er shomoy koto minute record holo (pause-e kichu record hoy na, tai video-te ashe na)
            addView(TextView(context).apply {
                text = fmt(elapsedMs)
                setTextColor(Color.WHITE)
                textSize = 16f
                setPadding(dp(10), 0, dp(8), 0)
            })
            addView(resume); addView(stop)
        }
        val lp = newParams(WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT)

        makeDraggable(resume, root, lp) {
            startService(Intent(this, RecorderService::class.java).setAction(RecorderService.ACTION_RESUME))
        }
        makeDraggable(stop, root, lp) {
            startService(Intent(this, RecorderService::class.java).setAction(RecorderService.ACTION_STOP))
        }
        makeDraggable(root, root, lp, onClick = null)
        wm.addView(root, lp)
        panel = root
    }

    private fun hidePanel() {
        panel?.let { try { wm.removeView(it) } catch (_: Exception) {} }
        panel = null
    }

    // ---------------- Invisible hotspot: recording cholar shomoy ---------------
    // Kichui ankai hoy na, tai video-te ashe na. Button-er jaygatei thake; duibar tap korle pause.
    private fun showHotspot() {
        if (hotspot != null || !Settings.canDrawOverlays(this) || !prefs.getBoolean("hs", true)) return
        val v = View(this)
        val lp = newParams(dp(52), dp(52)).apply { y += dp(12) } // ball-er thik jaygay
        var lastUp = 0L
        v.setOnTouchListener { _, e ->
            if (e.action == MotionEvent.ACTION_UP) {
                val now = SystemClock.uptimeMillis()
                if (now - lastUp < 450) {
                    lastUp = 0
                    startService(Intent(this, RecorderService::class.java).setAction(RecorderService.ACTION_TOGGLE))
                } else lastUp = now
            }
            true
        }
        wm.addView(v, lp)
        hotspot = v
    }

    private fun hideHotspot() {
        hotspot?.let { try { wm.removeView(it) } catch (_: Exception) {} }
        hotspot = null
    }

    override fun onDestroy() { hide(); hidePanel(); hideHotspot(); super.onDestroy() }
}
