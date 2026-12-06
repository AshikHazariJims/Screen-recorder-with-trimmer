package com.example.screenrec

import android.content.ContentValues
import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import java.nio.ByteBuffer
import java.text.SimpleDateFormat
import java.util.*

/**
 * Lossless cut: video re-encode kore na, sudhu sample copy kore.
 * Quality ar bitrate ekdom same thake. Cut keyframe-e hoy, tai start ager keyframe theke shuru hoy.
 */
object Trimmer {

    /** segsMs: [startMs, endMs] list, sorted ar overlap chhara */
    fun trim(ctx: Context, src: Uri, segsMs: List<IntArray>, onProgress: (Int) -> Unit): String {
        val name = "TRIM_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date()) + ".mp4"
        val cv = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, name)
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/MyRecorder")
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }
        val outUri = ctx.contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, cv)
            ?: throw IllegalStateException("Output file banano jayni")
        val pfd = ctx.contentResolver.openFileDescriptor(outUri, "rw") // MediaMuxer-er jonno rw lage
            ?: throw IllegalStateException("Output file khola jayni")

        val ex = MediaExtractor()
        var muxer: MediaMuxer? = null
        var ok = false
        try {
            ex.setDataSource(ctx, src, null)
            muxer = MediaMuxer(pfd.fileDescriptor, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)

            // rotation
            var rot = 0
            try {
                val mmr = MediaMetadataRetriever()
                mmr.setDataSource(ctx, src)
                rot = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
                mmr.release()
            } catch (_: Exception) {}
            muxer.setOrientationHint(rot)

            val map = HashMap<Int, Int>() // extractor track -> muxer track
            var videoIdx = -1
            var frameDur = 33_333L
            for (i in 0 until ex.trackCount) {
                val f = ex.getTrackFormat(i)
                val mime = f.getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("video/") && videoIdx < 0) {
                    videoIdx = i
                    map[i] = muxer.addTrack(f)
                    try {
                        val fr = f.getInteger(MediaFormat.KEY_FRAME_RATE)
                        if (fr > 0) frameDur = 1_000_000L / fr
                    } catch (_: Exception) {}
                } else if (mime.startsWith("audio/")) {
                    try { map[i] = muxer.addTrack(f) } catch (_: Exception) {}
                }
            }
            if (videoIdx < 0) throw IllegalStateException("Video track pawa jayni")
            for (i in map.keys) ex.selectTrack(i)
            muxer.start()

            val buf = ByteBuffer.allocate(4 * 1024 * 1024)
            val info = MediaCodec.BufferInfo()
            val totalMs = segsMs.sumOf { (it[1] - it[0]).toLong() }.coerceAtLeast(1)
            var doneMs = 0L
            var offset = 0L
            var lastPct = -1

            for (seg in segsMs) {
                val startUs = seg[0] * 1000L
                val endUs = seg[1] * 1000L
                ex.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
                var base = -1L
                var maxT = 0L
                while (true) {
                    val t = ex.sampleTime
                    if (t < 0) break
                    val track = ex.sampleTrackIndex
                    val mt = map[track]
                    if (mt == null) { ex.advance(); continue }
                    if (base < 0) {
                        if (track != videoIdx) { ex.advance(); continue } // prothom keyframe-er age-r audio bad
                        base = t
                    }
                    if (t > endUs) break
                    if (t < base) { ex.advance(); continue }
                    buf.clear()
                    val size = ex.readSampleData(buf, 0)
                    if (size < 0) break
                    val flags = if (ex.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0)
                        MediaCodec.BUFFER_FLAG_SYNC_FRAME else 0
                    info.set(0, size, t - base + offset, flags)
                    muxer.writeSampleData(mt, buf, info)
                    if (t - base > maxT) maxT = t - base
                    ex.advance()

                    val inSeg = (t / 1000 - seg[0]).coerceIn(0, (seg[1] - seg[0]).toLong())
                    val pct = ((doneMs + inSeg) * 100 / totalMs).toInt()
                    if (pct != lastPct) { lastPct = pct; onProgress(pct) }
                }
                offset += maxT + frameDur
                doneMs += (seg[1] - seg[0]).toLong()
            }
            muxer.stop()
            ok = true
        } finally {
            try { muxer?.release() } catch (_: Exception) {}
            try { ex.release() } catch (_: Exception) {}
            try { pfd.close() } catch (_: Exception) {}
            if (ok) {
                ctx.contentResolver.update(outUri, ContentValues().apply {
                    put(MediaStore.Video.Media.IS_PENDING, 0)
                }, null, null)
            } else {
                try { ctx.contentResolver.delete(outUri, null, null) } catch (_: Exception) {}
            }
        }
        return name
    }
}
