package com.example.screenrec

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.media.MediaCodecList
import android.util.DisplayMetrics
import kotlin.math.max
import kotlin.math.min

object Cfg {
    val resLabels = listOf("1080p", "720p", "480p")
    val longSide = listOf(1920, 1280, 800)
    val fpsOpts = listOf(24, 30, 60)
    val audioLabels = listOf("Mute", "Microphone", "Internal audio", "Internal + Microphone")
    val delayLabels = listOf("No delay", "3 sec", "5 sec", "10 sec")
    val delayOpts = listOf(0, 3, 5, 10)
    val vibLabels = listOf("Off", "Every 1 min", "Every 5 min", "Every 10 min", "Every 15 min")
    val vibOpts = listOf(0, 1, 5, 10, 15)
    private val allBitrates = listOf(1, 4, 6, 8, 16, 24, 32, 60)

    private fun encoderMaxMbps(): Int = try {
        val info = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
            .first { it.isEncoder && "video/avc" in it.supportedTypes }
        info.getCapabilitiesForType("video/avc").videoCapabilities.bitrateRange.upper / 1_000_000
    } catch (e: Exception) { 16 }

    fun bitrates(): List<Int> {
        val max = encoderMaxMbps()
        return allBitrates.filter { it <= max }.ifEmpty { listOf(4) }
    }

    /** Saved settings theke RecorderService-er intent banay */
    @Suppress("DEPRECATION")
    fun recordIntent(a: Activity, code: Int, data: Intent, minDelay: Int = 0): Intent {
        val p = a.getSharedPreferences("rec", Context.MODE_PRIVATE)
        val dm = DisplayMetrics()
        a.windowManager.defaultDisplay.getRealMetrics(dm)
        val land = dm.widthPixels > dm.heightPixels
        val rl = max(dm.widthPixels, dm.heightPixels)
        val rs = min(dm.widthPixels, dm.heightPixels)
        val long = longSide[p.getInt("res", 0).coerceIn(0, 2)]
        val short = (long.toLong() * rs / rl).toInt() / 16 * 16
        val bits = bitrates()
        return Intent(a, RecorderService::class.java).apply {
            action = RecorderService.ACTION_START
            putExtra("code", code)
            putExtra("data", data)
            putExtra("w", if (land) long else short)
            putExtra("h", if (land) short else long)
            putExtra("dpi", dm.densityDpi)
            putExtra("fps", fpsOpts[p.getInt("fps", 1).coerceIn(0, 2)])
            putExtra("bitrate", bits[p.getInt("bit", 2).coerceIn(0, bits.size - 1)] * 1_000_000)
            putExtra("aud", p.getInt("aud", 0).coerceIn(0, 3))
            putExtra("delay", max(delayOpts[p.getInt("dly", 0).coerceIn(0, 3)], minDelay))
        }
    }
}
