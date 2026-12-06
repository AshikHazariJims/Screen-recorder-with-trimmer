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
import android.os.ParcelFileDescriptor
import android.os.VibrationEffect
import android.os.Vibrator
import android.provider.MediaStore
import android.widget.Toast
import java.io.File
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
    private var saving = false   // audio mix hocche
    private val handler = Handler(Looper.getMainLooper())
    private var beginRunnable: Runnable? = null

    private var projection: MediaProjection? = null
    private var recorder: MediaRecorder? = null
    private var display: VirtualDisplay? = null
    private var pfd: ParcelFileDescriptor? = null
    private var uri: Uri? = null
    private var segStart = 0L
    private var accumulated = 0L

    // ---- internal audio pipeline ----
    private var audio: AudioCapture? = null
    private var videoFile: File? = null
    private var audioFile: File? = null
    private var audioOffsetUs = 0L

    // ---- vibrate alert ----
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
            if (now - lastShake < 250) return
            if (now - lastShake > 1000) shakeCount = 0
            lastShake = now
            shakeCount++
            if (shakeCount >= 2) {
                shakeCount = 0
                handler.post { if (state == 1) pause() else if (state == 2) resume() }
            }
        }
        override fun onAccuracyChanged(s: Sensor?, a: Int) {}
    }

    override fun onBind(i: Intent?): IBinder? = null

    override fun onStartCommand(i: Intent?, flags: Int, startId: Int): Int {
        when (i?.action) {
            ACTION_START -> if (state == 0 && !starting && !saving) start(i) else Unit
            ACTION_PAUSE -> pause()
            ACTION_RESUME -> resume()
            ACTION_STOP -> stop()
            ACTION_TOGGLE -> if (state == 1) pause() else if (state == 2) resume()
        }
        return START_NOT_STICKY
    }

    private fun elapsed() = accumulated + if (state == 1) System.currentTimeMillis() - segStart else 0L

    private fun start(i: Intent) {
        val hasPerm = checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        // 0 Mute, 1 Mic, 2 Internal, 3 Internal+Mic
        val audioMode = if (hasPerm) i.getIntExtra("aud", 0).coerceIn(0, 3) else 0
        val delay = i.getIntExtra("delay", 0)

        createChannel()
        val n = if (delay > 0) buildCountdownNotif(delay) else buildNotif(true)
        if (Build.VERSION.SDK_INT >= 29) {
            var t = ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            if (audioMode != 0) t = t or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            startForeground(NID, n, t)
        } else startForeground(NID, n)

        if (delay > 0) {
            starting = true
            beginRunnable = Runnable { starting = false; begin(i, audioMode) }
            handler.postDelayed(beginRunnable!!, delay * 1000L)
        } else begin(i, audioMode)
    }

    private fun begin(i: Intent, audioMode: Int) {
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

            val ts = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            var usePipeline = false
            var recorderMic = audioMode == 1

            // Internal audio (ba internal + mic): alada pipeline
            if (audioMode >= 2) {
                val vf = File(cacheDir, "v_$ts.mp4")
                val af = File(cacheDir, "a_$ts.m4a")
                val cand = AudioCapture(projection!!, true, audioMode == 3, af)
                try {
                    cand.prepare()
                    audio = cand; videoFile = vf; audioFile = af
                    usePipeline = true
                } catch (e: Exception) {
                    cand.release()
                    Toast.makeText(this, "Internal audio shuru hoyni (" + e.message + ")", Toast.LENGTH_LONG).show()
                    recorderMic = audioMode == 3 // mic thakle shudhu mic-e fallback
                }
            }

            @Suppress("DEPRECATION")
            val r = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(this) else MediaRecorder()
            if (recorderMic) r.setAudioSource(MediaRecorder.AudioSource.MIC)
            r.setVideoSource(MediaRecorder.VideoSource.SURFACE)
            r.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            r.setVideoEncoder(MediaRecorder.VideoEncoder.H264)
            if (recorderMic) {
                r.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                r.setAudioEncodingBitRate(128_000)
                r.setAudioSamplingRate(44_100)
            }
            r.setVideoSize(w, h)
            r.setVideoFrameRate(fps)
            r.setVideoEncodingBitRate(br)

            if (usePipeline) {
                r.setOutputFile(videoFile!!.absolutePath) // video alada, pore audio-r sathe jora hobe
            } else {
                val name = "REC_$ts.mp4"
                val cv = ContentValues().apply {
                    put(MediaStore.Video.Media.DISPLAY_NAME, name)
                    put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                    put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/MyRecorder")
                    put(MediaStore.Video.Media.IS_PENDING, 1)
                }
                uri = contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, cv)!!
                pfd = contentResolver.openFileDescriptor(uri!!, "w")
                r.setOutputFile(pfd!!.fileDescriptor)
            }
            r.prepare()
            recorder = r

            display = projection!!.createVirtualDisplay(
                "rec", w, h, dpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                r.surface, null, null
            )
            r.start()
            val videoStartNs = System.nanoTime()
            if (usePipeline) {
                audio!!.start()
                audioOffsetUs = (audio!!.startNs - videoStartNs) / 1000
            }

            state = 1
            active = true
            segStart = System.currentTimeMillis()
            accumulated = 0
            notify(buildNotif(true))

            FloatingService.send(this, FloatingService.SHOW_HOTSPOT, force = true)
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
            audio?.paused = true
            accumulated += System.currentTimeMillis() - segStart
            state = 2
            notify(buildNotif(false))
            FloatingService.send(this, FloatingService.SHOW_PANEL, force = true, elapsedMs = accumulated)
        } catch (_: Exception) {}
    }

    private fun resume() {
        if (state != 2 || resuming) return
        resuming = true
        FloatingService.send(this, FloatingService.HIDE_PANEL, force = true)
        handler.postDelayed({
            resuming = false
            if (state != 2) return@postDelayed
            try {
                recorder?.resume()
                audio?.paused = false
                segStart = System.currentTimeMillis()
                state = 1
                notify(buildNotif(true))
            } catch (_: Exception) {}
        }, 350)
    }

    private fun stop() {
        if (starting) {
            beginRunnable?.let { handler.removeCallbacks(it) }
            starting = false
            cleanup(deleteFile = true)
            return
        }
        if (state == 0) return
        var ok = true
        try { recorder?.stop() } catch (_: RuntimeException) { ok = false }

        val ac = audio
        if (ac != null) {
            // internal audio pipeline: video + audio jora lagbe
            audio = null
            try { ac.stop() } catch (_: Exception) {}
            val vf = videoFile; val af = audioFile; val off = audioOffsetUs
            videoFile = null; audioFile = null
            releaseCapture()
            if (!ok || vf == null) {
                vf?.delete(); af?.delete()
                Toast.makeText(this, "Recording khub chhoto, save hoyni", Toast.LENGTH_SHORT).show()
                finishService()
                return
            }
            saving = true
            notify(buildSavingNotif())
            Thread {
                var msg = "Saved: Movies/MyRecorder"
                try {
                    Merger.merge(this, vf, af, off)
                } catch (e: Exception) {
                    msg = "Audio jora lagani jayni, shudhu video save holo"
                    try { Merger.merge(this, vf, null, 0) } catch (e2: Exception) { msg = "Save hoyni: " + e2.message }
                }
                vf.delete(); af?.delete()
                handler.post {
                    saving = false
                    Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
                    finishService()
                }
            }.start()
            return
        }

        cleanup(deleteFile = !ok)
        if (ok) Toast.makeText(this, "Saved: Movies/MyRecorder", Toast.LENGTH_SHORT).show()
    }

    /** Capture-er shob kichu chhere dey (service bondho kore na) */
    private fun releaseCapture() {
        state = 0
        active = false
        handler.removeCallbacks(buzzTick)
        try { sm?.unregisterListener(shakeListener) } catch (_: Exception) {}
        sm = null
        try { display?.release() } catch (_: Exception) {}
        try { recorder?.release() } catch (_: Exception) {}
        try { projection?.stop() } catch (_: Exception) {}
        try { pfd?.close() } catch (_: Exception) {}
        display = null; recorder = null; projection = null; pfd = null
    }

    private fun finishService() {
        stopForeground(STOP_FOREGROUND_REMOVE)
        FloatingService.send(this, FloatingService.HIDE_PANEL, force = true)
        FloatingService.send(this, FloatingService.SHOW) // floating button ferot
        stopSelf()
    }

    private fun cleanup(deleteFile: Boolean) {
        audio?.let { try { it.stop() } catch (_: Exception) {} }
        audio = null
        releaseCapture()
        uri?.let {
            if (deleteFile) contentResolver.delete(it, null, null)
            else contentResolver.update(it, ContentValues().apply {
                put(MediaStore.Video.Media.IS_PENDING, 0)
            }, null, null)
        }
        uri = null
        videoFile?.delete(); audioFile?.delete()
        videoFile = null; audioFile = null
        finishService()
    }

    // ---------- Notification ----------
    private fun createChannel() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CH, "Recording", NotificationManager.IMPORTANCE_LOW))
    }

    private fun action(a: String, req: Int): PendingIntent = PendingIntent.getService(
        this, req, Intent(this, RecorderService::class.java).setAction(a),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    private fun buildSavingNotif(): Notification =
        Notification.Builder(this, CH)
            .setSmallIcon(android.R.drawable.presence_video_online)
            .setOngoing(true)
            .setContentTitle("Video save hocche...")
            .setContentText("Audio jora lagano hocche, ektu opekkha koro")
            .build()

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
