package com.example.screenrec

import android.app.*
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.MediaRecorder
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.widget.Toast
import java.text.SimpleDateFormat
import java.util.*
import kotlin.math.sqrt

class RecorderService : Service() {

    companion object {
        const val ACTION_START = "start"
        const val ACTION_PAUSE = "pause"
        const val ACTION_RESUME = "resume"
        const val ACTION_STOP = "stop"
        const val ACTION_TOGGLE = "toggle"
        @Volatile var active = false // recording session chalu ache kina
        private const val CH = "rec_channel"
        private const val NID = 1
    }

    private var state = 0 // 0 idle, 1 recording, 2 paused
    private var starting = false // countdown cholche
    private var resuming = false
    private val handler = Handler(Looper.getMainLooper())
    private var beginRunnable: Runnable? = null

    private var projection: MediaProjection? = null
    private var recorder: MediaRecorder? = null
    private var display: VirtualDisplay? = null
    private var pfd: ParcelFileDescriptor? = null
    private var uri: Uri? = null
    private var segStart = 0L
    private var accumulated = 0L

    // ---- vibrate alert: screen-e kichu na dekhiye shomoy jana ----
    private var vibEveryMin = 0
    private var lastBuzzMin = 0
    private val buzzTick = object : Runnable {
        override fun run() {
            if (state == 1 && vibEveryMin > 0) {
                val min = (elapsed() / 60000).toInt()
                if (min > lastBuzzMin) {
                    lastBuzzMin = min
                    if (min % vibEveryMin == 0) buzz()
                }
            }
            if (active) handler.postDelayed(this, 1000)
        }
    }

    @Suppress("DEPRECATION")
    private fun buzz() {
        try {
            val v = getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
            v.vibrate(VibrationEffect.createOneShot(250, VibrationEffect.DEFAULT_AMPLITUDE))
        } catch (_: Exception) {}
    }

    // ---- shake detector ----
    private var sm: SensorManager? = null
    private var shakeCount = 0
    private var lastShake = 0L
    private val shakeListener = object : SensorEventListener {
        override fun onSensorChanged(e: SensorEvent) {
            val g = sqrt(e.values[0] * e.values[0] + e.values[1] * e.values[1] + e.values[2] * e.values[2]) /
                SensorManager.GRAVITY_EARTH
            if (g < 2.7f) return
            val now = System.currentTimeMillis()
            if (now - lastShake < 250) return          // ekta shake-ke ekbar gona
            if (now - lastShake > 1000) shakeCount = 0
            lastShake = now
            shakeCount++
            if (shakeCount >= 2) {                      // 2 baar shake
                shakeCount = 0
                handler.post { if (state == 1) pause() else if (state == 2) resume() }
            }
        }
        override fun onAccuracyChanged(s: Sensor?, a: Int) {}
    }

    override fun onBind(i: Intent?): IBinder? = null

    override fun onStartCommand(i: Intent?, flags: Int, startId: Int): Int {
        when (i?.action) {
            ACTION_START -> if (state == 0 && !starting) start(i) else Unit
            ACTION_PAUSE -> pause()
            ACTION_RESUME -> resume()
            ACTION_STOP -> stop()
            ACTION_TOGGLE -> if (state == 1) pause() else if (state == 2) resume()
        }
        return START_NOT_STICKY
    }

    private fun elapsed() = accumulated + if (state == 1) System.currentTimeMillis() - segStart else 0L

    private fun start(i: Intent) {
        val mic = i.getBooleanExtra("mic", false) &&
            checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        val delay = i.getIntExtra("delay", 0)

        createChannel()
        val n = if (delay > 0) buildCountdownNotif(delay) else buildNotif(true)
        if (Build.VERSION.SDK_INT >= 29) {
            var t = ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            if (mic) t = t or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            startForeground(NID, n, t)
        } else startForeground(NID, n)

        if (delay > 0) {
            // countdown: ei shomoy tumi jekhane record korbe shekhane jete paro
            starting = true
            beginRunnable = Runnable { starting = false; begin(i, mic) }
            handler.postDelayed(beginRunnable!!, delay * 1000L)
        } else begin(i, mic)
    }

    private fun begin(i: Intent, mic: Boolean) {
        try {
            val w = i.getIntExtra("w", 1280); val h = i.getIntExtra("h", 720)
            val dpi = i.getIntExtra("dpi", 400)
            val fps = i.getIntExtra("fps", 30)
            val br = i.getIntExtra("bitrate", 6_000_000)

            val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            val data = if (Build.VERSION.SDK_INT >= 33)
                i.getParcelableExtra("data", Intent::class.java) else @Suppress("DEPRECATION") i.getParcelableExtra<Intent>("data")
            projection = mpm.getMediaProjection(i.getIntExtra("code", 0), data!!)
            projection!!.registerCallback(object : MediaProjection.Callback() {
                override fun onStop() { stop() }
            }, null)

            val name = "REC_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date()) + ".mp4"
            val cv = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, name)
                put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/MyRecorder")
                put(MediaStore.Video.Media.IS_PENDING, 1)
            }
            uri = contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, cv)!!
            pfd = contentResolver.openFileDescriptor(uri!!, "w")

            @Suppress("DEPRECATION")
            val r = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(this) else MediaRecorder()
            if (mic) r.setAudioSource(MediaRecorder.AudioSource.MIC)
            r.setVideoSource(MediaRecorder.VideoSource.SURFACE)
            r.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            r.setVideoEncoder(MediaRecorder.VideoEncoder.H264)
            if (mic) {
                r.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                r.setAudioEncodingBitRate(128_000)
                r.setAudioSamplingRate(44_100)
            }
            r.setVideoSize(w, h)
            r.setVideoFrameRate(fps)
            r.setVideoEncodingBitRate(br)
            r.setOutputFile(pfd!!.fileDescriptor)
            r.prepare()
            recorder = r

            display = projection!!.createVirtualDisplay(
                "rec", w, h, dpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                r.surface, null, null
            )
            r.start()
            state = 1
            active = true
            segStart = System.currentTimeMillis()
            accumulated = 0
            notify(buildNotif(true))

            FloatingService.send(this, FloatingService.SHOW_HOTSPOT, force = true) // invisible pause spot
            val prefs = getSharedPreferences("rec", Context.MODE_PRIVATE)
            vibEveryMin = Cfg.vibOpts[prefs.getInt("vib", 0).coerceIn(0, Cfg.vibOpts.size - 1)]
            lastBuzzMin = 0
            handler.removeCallbacks(buzzTick)
            handler.postDelayed(buzzTick, 1000)
            if (prefs.getBoolean("sk", false)) {
                sm = getSystemService(Context.SENSOR_SERVICE) as SensorManager
                sm?.registerListener(shakeListener, sm?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER),
                    SensorManager.SENSOR_DELAY_GAME)
            }
        } catch (e: Exception) {
            Toast.makeText(this, "Start hoyni: ${e.message}", Toast.LENGTH_LONG).show()
            cleanup(deleteFile = true)
        }
    }

    private fun pause() {
        if (state != 1) return
        try {
            recorder?.pause()
            accumulated += System.currentTimeMillis() - segStart
            state = 2
            notify(buildNotif(false))
            FloatingService.send(this, FloatingService.SHOW_PANEL, force = true, elapsedMs = accumulated) // [time][Resume][Stop]
        } catch (_: Exception) {}
    }

    private fun resume() {
        if (state != 2 || resuming) return
        resuming = true
        FloatingService.send(this, FloatingService.HIDE_PANEL, force = true)
        // panel lukanor por ektu opekkha, tarpor recording chalu (panel jeno video-te na ashe)
        handler.postDelayed({
            resuming = false
            if (state != 2) return@postDelayed
            try {
                recorder?.resume()
                segStart = System.currentTimeMillis()
                state = 1
                notify(buildNotif(true))
            } catch (_: Exception) {}
        }, 350)
    }

    private fun stop() {
        if (starting) { // countdown-er shomoy cancel
            beginRunnable?.let { handler.removeCallbacks(it) }
            starting = false
            cleanup(deleteFile = true)
            return
        }
        if (state == 0) return
        var ok = true
        try { recorder?.stop() } catch (_: RuntimeException) { ok = false } // khub chhoto recording
        cleanup(deleteFile = !ok)
        if (ok) Toast.makeText(this, "Saved: Movies/MyRecorder", Toast.LENGTH_SHORT).show()
    }

    private fun cleanup(deleteFile: Boolean) {
        state = 0
        active = false
        handler.removeCallbacks(buzzTick)
        try { sm?.unregisterListener(shakeListener) } catch (_: Exception) {}
        sm = null
        try { display?.release() } catch (_: Exception) {}
        try { recorder?.release() } catch (_: Exception) {}
        try { projection?.stop() } catch (_: Exception) {}
        try { pfd?.close() } catch (_: Exception) {}
        uri?.let {
            if (deleteFile) contentResolver.delete(it, null, null)
            else contentResolver.update(it, ContentValues().apply {
                put(MediaStore.Video.Media.IS_PENDING, 0)
            }, null, null)
        }
        display = null; recorder = null; projection = null; pfd = null; uri = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        FloatingService.send(this, FloatingService.HIDE_PANEL, force = true)
        FloatingService.send(this, FloatingService.SHOW) // floating button ferot
        stopSelf()
    }

    // ---------- Notification (timer ekhanei, video-te na) ----------
    private fun createChannel() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CH, "Recording", NotificationManager.IMPORTANCE_LOW))
    }

    private fun action(a: String, req: Int): PendingIntent = PendingIntent.getService(
        this, req, Intent(this, RecorderService::class.java).setAction(a),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    @Suppress("DEPRECATION")
    private fun buildCountdownNotif(sec: Int): Notification =
        Notification.Builder(this, CH)
            .setSmallIcon(android.R.drawable.presence_video_online)
            .setOngoing(true)
            .setContentTitle("Recording shuru hobe...")
            .setUsesChronometer(true)
            .setChronometerCountDown(true)
            .setWhen(System.currentTimeMillis() + sec * 1000L)
            .addAction(android.R.drawable.ic_delete, "Cancel", action(ACTION_STOP, 3))
            .build()

    @Suppress("DEPRECATION")
    private fun buildNotif(recording: Boolean): Notification {
        val b = Notification.Builder(this, CH)
            .setSmallIcon(android.R.drawable.presence_video_online)
            .setOngoing(true)
        if (recording) {
            b.setContentTitle("Recording...")
                .setUsesChronometer(true)
                .setWhen(System.currentTimeMillis() - elapsed())
                .addAction(android.R.drawable.ic_media_pause, "Pause", action(ACTION_PAUSE, 1))
        } else {
            b.setContentTitle("Paused")
                .setContentText("Resume korle recording chalu hobe")
                .setUsesChronometer(false)
                .addAction(android.R.drawable.ic_media_play, "Resume", action(ACTION_RESUME, 2))
        }
        b.addAction(android.R.drawable.ic_delete, "Stop", action(ACTION_STOP, 3))
        return b.build()
    }

    private fun notify(n: Notification) =
        getSystemService(NotificationManager::class.java).notify(NID, n)
}
