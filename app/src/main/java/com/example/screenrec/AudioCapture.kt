package com.example.screenrec

import android.annotation.SuppressLint
import android.content.ContentValues
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.media.MediaRecorder
import android.media.projection.MediaProjection
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.text.SimpleDateFormat
import java.util.*

/**
 * Internal (system) audio, ba internal + mic mix kore AAC file banay.
 * Internal audio: AudioPlaybackCapture (Android 10+). Processor-er upor nirbhor kore na.
 */
class AudioCapture(
    private val projection: MediaProjection,
    private val useInternal: Boolean,
    private val useMic: Boolean,
    private val outFile: File
) {
    @Volatile var paused = false
    @Volatile private var running = false
    var startNs = 0L
        private set

    private var intRec: AudioRecord? = null
    private var micRec: AudioRecord? = null
    private var thread: Thread? = null
    private val rate = 44100
    private val frames = 1024

    @SuppressLint("MissingPermission")
    fun prepare() {
        if (useInternal) {
            if (Build.VERSION.SDK_INT < 29) throw IllegalStateException("Internal audio-r jonno Android 10+ lage")
            val cfg = AudioPlaybackCaptureConfiguration.Builder(projection)
                .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                .addMatchingUsage(AudioAttributes.USAGE_GAME)
                .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                .build()
            val f = AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(rate)
                .setChannelMask(AudioFormat.CHANNEL_IN_STEREO)
                .build()
            val min = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_STEREO, AudioFormat.ENCODING_PCM_16BIT)
            intRec = AudioRecord.Builder()
                .setAudioFormat(f)
                .setBufferSizeInBytes(maxOf(min * 4, frames * 4 * 8))
                .setAudioPlaybackCaptureConfig(cfg)
                .build()
            if (intRec?.state != AudioRecord.STATE_INITIALIZED) throw IllegalStateException("Internal audio initialize hoyni")
        }
        if (useMic) {
            val min = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            micRec = AudioRecord(
                MediaRecorder.AudioSource.MIC, rate, AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT, maxOf(min * 4, frames * 2 * 8)
            )
            if (micRec?.state != AudioRecord.STATE_INITIALIZED) throw IllegalStateException("Mic initialize hoyni")
        }
    }

    fun start() {
        intRec?.startRecording()
        micRec?.startRecording()
        startNs = System.nanoTime()
        running = true
        thread = Thread { try { loop() } catch (_: Exception) {} }.also { it.start() }
    }

    fun stop() {
        running = false
        try { thread?.join(4000) } catch (_: Exception) {}
        thread = null
        release()
    }

    fun release() {
        try { intRec?.stop() } catch (_: Exception) {}
        try { intRec?.release() } catch (_: Exception) {}
        try { micRec?.stop() } catch (_: Exception) {}
        try { micRec?.release() } catch (_: Exception) {}
        intRec = null; micRec = null
    }

    private fun clamp(v: Int): Short = (if (v > 32767) 32767 else if (v < -32768) -32768 else v).toShort()

    private fun loop() {
        val enc = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
        val fmt = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, rate, 2).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, 128_000)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, frames * 4 * 4)
        }
        enc.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        enc.start()
        val mux = MediaMuxer(outFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        var track = -1
        var started = false
        val info = MediaCodec.BufferInfo()

        val internal = ShortArray(frames * 2)
        val mic = ShortArray(frames)
        val mixed = ShortArray(frames * 2)
        val pcm = ByteBuffer.allocate(frames * 4).order(ByteOrder.LITTLE_ENDIAN)
        var totalFrames = 0L

        fun drain(timeoutUs: Long): Boolean {
            while (true) {
                val oi = enc.dequeueOutputBuffer(info, timeoutUs)
                if (oi == MediaCodec.INFO_TRY_AGAIN_LATER) return false
                if (oi == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    track = mux.addTrack(enc.outputFormat)
                    mux.start()
                    started = true
                    continue
                }
                if (oi < 0) continue
                val ob = enc.getOutputBuffer(oi)
                if (ob != null && info.size > 0 && started &&
                    (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
                    ob.position(info.offset)
                    ob.limit(info.offset + info.size)
                    mux.writeSampleData(track, ob, info)
                }
                enc.releaseOutputBuffer(oi, false)
                if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) return true
            }
        }

        try {
            while (running) {
                if (useMic) {
                    // mic primary clock (shobshomoy data dey)
                    val n = micRec!!.read(mic, 0, frames, AudioRecord.READ_BLOCKING)
                    if (n < 0) break
                    if (n < frames) Arrays.fill(mic, maxOf(n, 0), frames, 0.toShort())
                    if (useInternal) {
                        val m = intRec!!.read(internal, 0, frames * 2, AudioRecord.READ_NON_BLOCKING)
                        val got = if (m < 0) 0 else m
                        if (got < frames * 2) Arrays.fill(internal, got, frames * 2, 0.toShort())
                    }
                } else {
                    val n = intRec!!.read(internal, 0, frames * 2, AudioRecord.READ_BLOCKING)
                    if (n < 0) break
                    if (n < frames * 2) Arrays.fill(internal, maxOf(n, 0), frames * 2, 0.toShort())
                }
                if (paused) continue // pause-er shomoy porle-o felte hobe, encode noy

                for (i in 0 until frames) {
                    val m = if (useMic) mic[i].toInt() else 0
                    val l = if (useInternal) internal[2 * i].toInt() else 0
                    val r = if (useInternal) internal[2 * i + 1].toInt() else 0
                    mixed[2 * i] = clamp(l + m)
                    mixed[2 * i + 1] = clamp(r + m)
                }
                pcm.clear()
                pcm.asShortBuffer().put(mixed)
                val arr = pcm.array()
                val bytes = frames * 4
                var off = 0
                while (off < bytes && running) {
                    val idx = enc.dequeueInputBuffer(10_000)
                    if (idx >= 0) {
                        val ib = enc.getInputBuffer(idx)!!
                        ib.clear()
                        val n = minOf(ib.remaining(), bytes - off)
                        ib.put(arr, off, n)
                        enc.queueInputBuffer(idx, 0, n, totalFrames * 1_000_000L / rate, 0)
                        totalFrames += n / 4
                        off += n
                    }
                    drain(0)
                }
            }
            // EOS
            var idx: Int
            var tries = 0
            do { idx = enc.dequeueInputBuffer(10_000); tries++ } while (idx < 0 && tries < 50)
            if (idx >= 0) {
                enc.queueInputBuffer(idx, 0, 0, totalFrames * 1_000_000L / rate, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
            }
            var eos = false
            var t = 0
            while (!eos && t < 100) { eos = drain(20_000); t++ }
        } finally {
            try { enc.stop() } catch (_: Exception) {}
            try { enc.release() } catch (_: Exception) {}
            try { if (started) mux.stop() } catch (_: Exception) {}
            try { mux.release() } catch (_: Exception) {}
        }
    }
}

/** Video file + audio file -> ekta mp4 (re-encode chhara, quality same) */
object Merger {

    fun merge(ctx: Context, video: File, audio: File?, audioOffsetUs: Long): String {
        val name = "REC_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date()) + ".mp4"
        val cv = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, name)
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/MyRecorder")
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }
        val outUri = ctx.contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, cv)
            ?: throw IllegalStateException("Output file banano jayni")
        val pfd = ctx.contentResolver.openFileDescriptor(outUri, "rw")
            ?: throw IllegalStateException("Output file khola jayni")

        val exV = MediaExtractor()
        var exA: MediaExtractor? = null
        var muxer: MediaMuxer? = null
        var ok = false
        try {
            exV.setDataSource(video.absolutePath)
            var vIdx = -1
            for (i in 0 until exV.trackCount) {
                val mime = exV.getTrackFormat(i).getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("video/")) { vIdx = i; break }
            }
            if (vIdx < 0) throw IllegalStateException("Video track pawa jayni")
            muxer = MediaMuxer(pfd.fileDescriptor, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            val vTrack = muxer.addTrack(exV.getTrackFormat(vIdx))
            exV.selectTrack(vIdx)

            var aTrack = -1
            if (audio != null && audio.exists() && audio.length() > 0) {
                val e = MediaExtractor()
                e.setDataSource(audio.absolutePath)
                for (i in 0 until e.trackCount) {
                    val mime = e.getTrackFormat(i).getString(MediaFormat.KEY_MIME) ?: continue
                    if (mime.startsWith("audio/")) {
                        aTrack = muxer.addTrack(e.getTrackFormat(i))
                        e.selectTrack(i)
                        break
                    }
                }
                if (aTrack >= 0) exA = e else e.release()
            }
            muxer.start()

            val buf = ByteBuffer.allocate(4 * 1024 * 1024)
            val info = MediaCodec.BufferInfo()
            var vDone = false
            var aDone = exA == null
            while (!vDone || !aDone) {
                var vt = Long.MAX_VALUE
                var at = Long.MAX_VALUE
                if (!vDone) {
                    val t = exV.sampleTime
                    if (t < 0) vDone = true else vt = t
                }
                if (!aDone) {
                    val t = exA!!.sampleTime
                    if (t < 0) aDone = true else at = t + audioOffsetUs
                }
                if (vDone && aDone) break

                if (vt <= at) {
                    buf.clear()
                    val size = exV.readSampleData(buf, 0)
                    if (size < 0) { vDone = true; continue }
                    val flags = if ((exV.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC) != 0)
                        MediaCodec.BUFFER_FLAG_SYNC_FRAME else 0
                    info.set(0, size, vt, flags)
                    muxer.writeSampleData(vTrack, buf, info)
                    exV.advance()
                } else {
                    val ea = exA!!
                    if (at < 0) { ea.advance(); continue } // audio shuru-te age-r ongsho bad
                    buf.clear()
                    val size = ea.readSampleData(buf, 0)
                    if (size < 0) { aDone = true; continue }
                    info.set(0, size, at, MediaCodec.BUFFER_FLAG_SYNC_FRAME)
                    muxer.writeSampleData(aTrack, buf, info)
                    ea.advance()
                }
            }
            muxer.stop()
            ok = true
        } finally {
            try { muxer?.release() } catch (_: Exception) {}
            try { exV.release() } catch (_: Exception) {}
            try { exA?.release() } catch (_: Exception) {}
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
