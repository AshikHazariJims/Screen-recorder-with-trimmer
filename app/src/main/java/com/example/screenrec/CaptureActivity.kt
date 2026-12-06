package com.example.screenrec

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper

class CaptureActivity : Activity() {

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        FloatingService.send(this, FloatingService.HIDE) // button recording-e jeno na ashe
        val wantMic = getSharedPreferences("rec", Context.MODE_PRIVATE).getInt("aud", 0) == 1
        if (wantMic && checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 2)
        else askProjection()
    }

    override fun onRequestPermissionsResult(rc: Int, p: Array<out String>, r: IntArray) {
        super.onRequestPermissionsResult(rc, p, r)
        askProjection()
    }

    @Suppress("DEPRECATION")
    private fun askProjection() {
        val mpm = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        startActivityForResult(mpm.createScreenCaptureIntent(), 1)
    }

    @Suppress("DEPRECATION")
    override fun onActivityResult(req: Int, res: Int, data: Intent?) {
        super.onActivityResult(req, res, data)
        if (res != RESULT_OK || data == null) {
            FloatingService.send(this, FloatingService.SHOW) // cancel korle button ferot ashbe
            finish()
            return
        }
        // app theke start dile kom-pokkhe 3 sec, jate ekhane jete paro
        val i = Cfg.recordIntent(this, res, data, if (intent.getBooleanExtra("from_app", false)) 3 else 0)
        // permission dialog mile jawar jonno ektu opekkha
        Handler(Looper.getMainLooper()).postDelayed({
            startForegroundService(i)
            finish()
        }, 700)
    }
}
