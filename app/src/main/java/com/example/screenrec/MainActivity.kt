package com.example.screenrec

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.View
import android.widget.*

class MainActivity : Activity() {

    private val prefs by lazy { getSharedPreferences("rec", Context.MODE_PRIVATE) }
    private lateinit var sw: Switch
    private lateinit var swListener: CompoundButton.OnCheckedChangeListener

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 3)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 96, 48, 48)
        }
        spinner(root, "Resolution", Cfg.resLabels, "res", 0)
        spinner(root, "Video quality (bitrate)", Cfg.bitrates().map { "${it}Mbps" }, "bit", 2)
        spinner(root, "Frame rate", Cfg.fpsOpts.map { "${it}fps" }, "fps", 1)
        spinner(root, "Sound source", Cfg.audioLabels, "aud", 0)
        spinner(root, "Start delay (countdown)", Cfg.delayLabels, "dly", 0)
        spinner(root, "Vibrate alert (recording cholar shomoy)", Cfg.vibLabels, "vib", 0)

        // ---- floating button ----
        sw = Switch(this).apply {
            text = "Floating record button"
            setPadding(0, 48, 0, 16)
            isChecked = prefs.getBoolean("floating", false) && Settings.canDrawOverlays(this@MainActivity)
        }
        swListener = CompoundButton.OnCheckedChangeListener { v, on ->
            if (on) {
                if (!Settings.canDrawOverlays(this)) {
                    v.isChecked = false
                    Toast.makeText(this, "\"Display over other apps\" on koro, tarpor abar chalu koro", Toast.LENGTH_LONG).show()
                    startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
                    return@OnCheckedChangeListener
                }
                prefs.edit().putBoolean("floating", true).apply()
                startForegroundService(Intent(this, FloatingService::class.java).setAction(FloatingService.SHOW))
            } else {
                prefs.edit().putBoolean("floating", false).apply()
                startService(Intent(this, FloatingService::class.java).setAction(FloatingService.CLOSE))
            }
        }
        sw.setOnCheckedChangeListener(swListener)
        root.addView(sw)
        root.addView(note("Button bondho korte: switch off, ba notification-e Close button, ba button-e long-press. Recording-e lukiye jay. Jekhane rakhbe, recording-er shomoy sheikhane ekta " +
            "invisible spot thake (video-te ashe na)."))

        root.addView(Button(this).apply {
            text = "Quick Settings-e tile add koro"
            setOnClickListener {
                if (Build.VERSION.SDK_INT >= 33) {
                    try {
                        val sbm = this@MainActivity.getSystemService(android.app.StatusBarManager::class.java)
                        sbm.requestAddTileService(
                            android.content.ComponentName(this@MainActivity, FloatingTileService::class.java),
                            "Floating Rec",
                            android.graphics.drawable.Icon.createWithResource(this@MainActivity, R.drawable.ic_tile),
                            this@MainActivity.mainExecutor
                        ) { }
                    } catch (e: Exception) {
                        Toast.makeText(this@MainActivity, "Control center-er edit (pencil) theke \"Floating Rec\" tile add koro", Toast.LENGTH_LONG).show()
                    }
                } else {
                    Toast.makeText(this@MainActivity, "Control center-er edit (pencil) theke \"Floating Rec\" tile add koro", Toast.LENGTH_LONG).show()
                }
            }
        })

        // ---- pause triggers ----
        root.addView(TextView(this).apply { text = "Pause korar upay"; textSize = 16f; setPadding(0, 40, 0, 0) })
        check(root, "Invisible spot-e 2 baar tap (button jekhane chhilo)", "hs", true)
        check(root, "Phone 2 baar shake", "sk", false)
        check(root, "Volume Down 2 baar (Accessibility lage)", "vk", false)
        root.addView(Button(this).apply {
            text = "Accessibility settings kholo"
            setOnClickListener { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
        })
        root.addView(note("Pause hole [Resume][Stop] panel ashe. Volume use korle \"Recorder volume shortcut\" " +
            "Accessibility-te on koro; tokhon recording-er shomoy volume key onno kaje lagbe na."))

        root.addView(note("Internal audio: Android 10+. Kono kono app (jemon Netflix, call) nijei audio capture block kore, " +
            "tokhon oi app-er awaaj record hobe na. Internal + Mic dile speaker-er awaaj mic-eo dhora porte pare, tai headphone bhalo."))
        root.addView(note("Koto minute holo dekhte: pause koro (invisible spot-e 2 baar tap). Pause-er shomoy " +
            "panel-e shomoy dekhabe, ar pause-er shomoy kichu record hoy na. Ba Vibrate alert on koro."))
        root.addView(Button(this).apply {
            text = "Video trim (lossless cut)"
            setOnClickListener { startActivity(Intent(this@MainActivity, TrimActivity::class.java)) }
        })
        root.addView(Button(this).apply {
            text = "Start recording"
            setOnClickListener {
                startActivity(Intent(this@MainActivity, CaptureActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
                    .putExtra("from_app", true))
                Handler(Looper.getMainLooper()).postDelayed({ moveTaskToBack(true) }, 400)
            }
        })
        setContentView(ScrollView(this).apply { addView(root) })
    }

    // notification/long-press theke close hole switch-o off dekhabe
    override fun onResume() {
        super.onResume()
        if (!::sw.isInitialized) return
        sw.setOnCheckedChangeListener(null)
        sw.isChecked = prefs.getBoolean("floating", false) && Settings.canDrawOverlays(this)
        sw.setOnCheckedChangeListener(swListener)
    }

    private fun note(t: String) = TextView(this).apply { text = t; setPadding(0, 8, 0, 24) }

    private fun check(parent: LinearLayout, label: String, key: String, def: Boolean) {
        parent.addView(CheckBox(this).apply {
            text = label
            isChecked = prefs.getBoolean(key, def)
            setOnCheckedChangeListener { _, on -> prefs.edit().putBoolean(key, on).apply() }
        })
    }

    private fun spinner(parent: LinearLayout, label: String, items: List<String>, key: String, def: Int) {
        parent.addView(TextView(this).apply { text = label; textSize = 16f; setPadding(0, 32, 0, 0) })
        val s = Spinner(this)
        s.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, items)
        s.setSelection(prefs.getInt(key, def).coerceIn(0, items.size - 1))
        s.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                prefs.edit().putInt(key, pos).apply()
            }
            override fun onNothingSelected(p: AdapterView<*>?) {}
        }
        parent.addView(s)
    }
}
