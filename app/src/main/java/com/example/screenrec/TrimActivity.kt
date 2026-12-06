package com.example.screenrec

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.widget.*

/** Video chalate chalate Start/End mark kore multi-point lossless cut */
class TrimActivity : Activity() {

    private lateinit var vv: VideoView
    private lateinit var seek: SeekBar
    private lateinit var timeTv: TextView
    private lateinit var playBtn: Button
    private lateinit var startInfo: TextView
    private lateinit var segBox: LinearLayout
    private lateinit var totalTv: TextView
    private lateinit var saveBtn: Button
    private lateinit var status: TextView

    private var uri: Uri? = null
    private var durMs = 0
    private var pendingStart = -1
    private var dragging = false
    private val segs = mutableListOf<IntArray>() // [startMs, endMs]
    private val h = Handler(Looper.getMainLooper())

    private val ticker = object : Runnable {
        override fun run() {
            if (uri != null) {
                if (!dragging) seek.progress = vv.currentPosition
                timeTv.text = fmt(vv.currentPosition) + " / " + fmt(durMs)
            }
            h.postDelayed(this, 250)
        }
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun fmt(ms: Int): String {
        val s = ms / 1000
        val hh = s / 3600; val mm = (s % 3600) / 60; val ss = s % 60
        return if (hh > 0) String.format("%d:%02d:%02d", hh, mm, ss) else String.format("%02d:%02d", mm, ss)
    }

    private fun btn(t: String, onClick: () -> Unit) = Button(this).apply {
        text = t
        isAllCaps = false
        setOnClickListener { onClick() }
    }

    private fun row(vararg v: View) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        v.forEach { addView(it, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)) }
    }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(32), dp(16), dp(16))
        }

        root.addView(btn("Video select koro") { pick() })

        vv = VideoView(this)
        root.addView(vv, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(240)).apply {
            topMargin = dp(8)
        })

        seek = SeekBar(this)
        seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) {
                if (fromUser && uri != null) vv.seekTo(p)
            }
            override fun onStartTrackingTouch(s: SeekBar?) { dragging = true }
            override fun onStopTrackingTouch(s: SeekBar?) { dragging = false }
        })
        root.addView(seek)

        timeTv = TextView(this).apply { text = "00:00 / 00:00"; gravity = Gravity.CENTER }
        root.addView(timeTv)

        playBtn = btn("Play") { togglePlay() }
        root.addView(row(
            btn("-5s") { skip(-5000) }, btn("-1s") { skip(-1000) },
            playBtn,
            btn("+1s") { skip(1000) }, btn("+5s") { skip(5000) }
        ))

        startInfo = TextView(this).apply { text = "Start mark kora hoyni"; setPadding(0, dp(12), 0, dp(4)) }
        root.addView(startInfo)
        root.addView(row(btn("[ Start eikhane") { markStart() }, btn("End eikhane ]") { markEnd() }))

        root.addView(TextView(this).apply { text = "Rakha hobe ei ongsho-gulo:"; setPadding(0, dp(16), 0, dp(4)) })
        segBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(segBox)
        totalTv = TextView(this).apply { text = "Total: 00:00" }
        root.addView(totalTv)

        saveBtn = btn("Save (quality ekdom same)") { save() }
        root.addView(saveBtn)
        status = TextView(this).apply { setPadding(0, dp(8), 0, 0) }
        root.addView(status)

        root.addView(TextView(this).apply {
            text = "Note: video abar encode hoy na, tai quality ar bitrate same thake. " +
                "Cut keyframe-e hoy, tai Start 1-2 second age theke shuru hote pare."
            setPadding(0, dp(16), 0, 0)
        })

        setContentView(ScrollView(this).apply { addView(root) })
    }

    @Suppress("DEPRECATION")
    private fun pick() {
        startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "video/*"
        }, 1)
    }

    @Suppress("DEPRECATION")
    override fun onActivityResult(req: Int, res: Int, data: Intent?) {
        super.onActivityResult(req, res, data)
        val u = data?.data
        if (req != 1 || res != RESULT_OK || u == null) return
        uri = u
        segs.clear(); pendingStart = -1
        startInfo.text = "Start mark kora hoyni"
        refreshSegs()
        playBtn.text = "Play"
        vv.setOnPreparedListener { mp ->
            durMs = mp.duration
            seek.max = durMs
            vv.seekTo(1)
        }
        vv.setOnCompletionListener { playBtn.text = "Play" }
        vv.setOnErrorListener { _, _, _ ->
            Toast.makeText(this, "Video chalano jachchhe na", Toast.LENGTH_LONG).show(); true
        }
        vv.setVideoURI(u)
    }

    private fun togglePlay() {
        if (uri == null) return
        if (vv.isPlaying) { vv.pause(); playBtn.text = "Play" } else { vv.start(); playBtn.text = "Pause" }
    }

    private fun skip(delta: Int) {
        if (uri == null) return
        val p = (vv.currentPosition + delta).coerceIn(0, durMs)
        vv.seekTo(p)
        seek.progress = p
    }

    private fun markStart() {
        if (uri == null) return
        pendingStart = vv.currentPosition
        startInfo.text = "Start: " + fmt(pendingStart) + "  (ebar End chapo)"
    }

    private fun markEnd() {
        if (uri == null) return
        val e = vv.currentPosition
        when {
            pendingStart < 0 -> Toast.makeText(this, "Age Start chapo", Toast.LENGTH_SHORT).show()
            e <= pendingStart + 500 -> Toast.makeText(this, "End, Start-er pore hote hobe", Toast.LENGTH_SHORT).show()
            else -> {
                segs.add(intArrayOf(pendingStart, e))
                pendingStart = -1
                startInfo.text = "Start mark kora hoyni"
                refreshSegs()
            }
        }
    }

    private fun refreshSegs() {
        segs.sortBy { it[0] }
        segBox.removeAllViews()
        var total = 0
        segs.forEachIndexed { idx, s ->
            total += s[1] - s[0]
            val r = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            r.addView(TextView(this).apply {
                text = "" + (idx + 1) + ")  " + fmt(s[0]) + "  to  " + fmt(s[1]) + "   (" + fmt(s[1] - s[0]) + ")"
            }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            r.addView(Button(this).apply {
                text = "x"
                setOnClickListener { segs.removeAt(idx); refreshSegs() }
            })
            segBox.addView(r)
        }
        totalTv.text = "Total: " + fmt(total)
    }

    private fun mergedSegs(): List<IntArray> {
        val sorted = segs.sortedBy { it[0] }
        val out = mutableListOf<IntArray>()
        for (s in sorted) {
            val last = out.lastOrNull()
            if (last != null && s[0] <= last[1]) last[1] = maxOf(last[1], s[1])
            else out.add(intArrayOf(s[0], s[1]))
        }
        return out
    }

    private fun save() {
        val src = uri
        if (src == null) { Toast.makeText(this, "Age video select koro", Toast.LENGTH_SHORT).show(); return }
        if (segs.isEmpty()) { Toast.makeText(this, "Kom-pokkhe ekta ongsho mark koro", Toast.LENGTH_SHORT).show(); return }
        vv.pause(); playBtn.text = "Play"
        saveBtn.isEnabled = false
        status.text = "Saving... 0%"
        val list = mergedSegs()
        Thread {
            try {
                val name = Trimmer.trim(this, src, list) { p -> runOnUiThread { status.text = "Saving... " + p + "%" } }
                runOnUiThread {
                    status.text = "Saved: Movies/MyRecorder/" + name
                    saveBtn.isEnabled = true
                }
            } catch (e: Exception) {
                runOnUiThread {
                    status.text = "Fail: " + e.message
                    saveBtn.isEnabled = true
                }
            }
        }.start()
    }

    override fun onResume() { super.onResume(); h.post(ticker) }
    override fun onPause() {
        super.onPause()
        h.removeCallbacks(ticker)
        if (uri != null && vv.isPlaying) { vv.pause(); playBtn.text = "Play" }
    }
}
