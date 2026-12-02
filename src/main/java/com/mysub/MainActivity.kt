package com.mysub

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.graphics.Color
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {

    private val REQUEST_CAPTURE = 100

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val perms = mutableListOf(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= 33) perms.add(Manifest.permission.POST_NOTIFICATIONS)
        requestPermissions(perms.toTypedArray(), 1)

        val prefs = getSharedPreferences("cfg", MODE_PRIVATE)

        val title = TextView(this)
        title.text = "我的字幕"
        title.textSize = 24f

        // ---------- 金鑰與模型 ----------
        val keyBox = EditText(this)
        keyBox.hint = "貼上 Gemini API 金鑰"
        keyBox.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        keyBox.setText(prefs.getString("key", ""))
        keyBox.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable?) {
                prefs.edit().putString("key", s.toString().trim()).apply()
            }
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        })

        val modelBox = EditText(this)
        modelBox.hint = "模型名稱"
        modelBox.setText(prefs.getString("model", "gemini-3.5-flash-lite"))
        modelBox.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable?) {
                prefs.edit().putString("model", s.toString().trim()).apply()
            }
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        })

        // ---------- 字幕外觀：預覽 ----------
        val preview = TextView(this)
        preview.text = "This is a preview\n這是字幕預覽"
        preview.setTextColor(Color.WHITE)
        preview.gravity = Gravity.CENTER
        preview.setPadding(40, 20, 40, 20)

        val previewBox = LinearLayout(this)          // 灰色底板，讓半透明黑底看得出來
        previewBox.setBackgroundColor(Color.GRAY)
        previewBox.gravity = Gravity.CENTER
        previewBox.setPadding(20, 40, 20, 40)
        previewBox.addView(preview)

        // 依照目前設定，更新預覽的字級和底色
        val updatePreview = {
            preview.textSize = prefs.getInt("size", 20).toFloat()
            preview.setBackgroundColor(Color.argb(prefs.getInt("bg", 55) * 255 / 100, 0, 0, 0))
        }
        updatePreview()

        // ---------- 按鈕 ----------
        val permButton = Button(this)
        permButton.text = "① 允許顯示在其他 App 上層"
        permButton.setOnClickListener {
            val intent = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
            startActivity(intent)
        }

        val startButton = Button(this)
        startButton.text = "② 開始上字幕"
        startButton.setOnClickListener {
            if (!Settings.canDrawOverlays(this)) {
                toast("請先按 ① 開啟權限")
            } else if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                toast("需要「錄音」權限才能擷取影片聲音")
                requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 2)
            } else if (prefs.getString("key", "").isNullOrEmpty()) {
                toast("請先貼上 Gemini API 金鑰")
            } else {
                askCapture()
            }
        }

        val stopButton = Button(this)
        stopButton.text = "③ 停止"
        stopButton.setOnClickListener {
            stopService(Intent(this, OverlayService::class.java))
        }

        // ---------- 排版 ----------
        val layout = LinearLayout(this)
        layout.orientation = LinearLayout.VERTICAL
        layout.setPadding(60, 60, 60, 60)
        layout.addView(title)
        layout.addView(keyBox)
        layout.addView(modelBox)
        layout.addView(permButton)
        layout.addView(startButton)
        layout.addView(stopButton)

        val styleTitle = TextView(this)
        styleTitle.text = "\n字幕外觀"
        styleTitle.textSize = 18f
        layout.addView(styleTitle)
        layout.addView(previewBox)

        addSlider(layout, prefs, "字級", "size", 20, 14, 34, "sp", updatePreview)
        addSlider(layout, prefs, "底色深淺", "bg", 55, 0, 90, "%", updatePreview)

        val bilingual = Switch(this)
        bilingual.text = "雙語字幕（原文在上、中文在下）"
        bilingual.isChecked = prefs.getBoolean("bilingual", true)
        bilingual.setOnCheckedChangeListener { _, checked ->
            prefs.edit().putBoolean("bilingual", checked).apply()
        }
        layout.addView(bilingual)
        // ---------- 速度與準確度 ----------
        val speedTitle = TextView(this)
        speedTitle.text = "\n速度與準確度"
        speedTitle.textSize = 18f
        layout.addView(speedTitle)

        val speedGroup = RadioGroup(this)
        val labels = listOf(
            "快（約 1～3 秒，較耗額度，偶爾斷句不準）",
            "平衡（預設）",
            "準（較慢，句子較完整）"
        )
        labels.forEachIndexed { i, label ->
            val rb = RadioButton(this)
            rb.text = label
            rb.id = 1000 + i                      // 給每個選項一個編號
            speedGroup.addView(rb)
        }
        speedGroup.check(1000 + prefs.getInt("speed", 1))
        speedGroup.setOnCheckedChangeListener { _, id ->
            prefs.edit().putInt("speed", id - 1000).apply()
        }
        layout.addView(speedGroup)

        val debugSwitch = Switch(this)
        debugSwitch.text = "顯示延遲（字幕後面加上花了幾毫秒）"
        debugSwitch.isChecked = prefs.getBoolean("debug", false)
        debugSwitch.setOnCheckedChangeListener { _, checked ->
            prefs.edit().putBoolean("debug", checked).apply()
        }
        layout.addView(debugSwitch)
        val scroll = ScrollView(this)       // 讓畫面可以上下滑動
        scroll.addView(layout)
        setContentView(scroll)
    }

    // 做一條滑桿：左邊是標題和目前數值，拖動時自動存進小筆記本
    private fun addSlider(
        parent: LinearLayout, prefs: SharedPreferences, label: String, key: String,
        def: Int, min: Int, max: Int, unit: String, onChange: () -> Unit
    ) {
        val tv = TextView(this)
        tv.text = "$label：${prefs.getInt(key, def)}$unit"

        val bar = SeekBar(this)
        bar.max = max - min                              // 滑桿本身從 0 開始，所以要減掉最小值
        bar.progress = prefs.getInt(key, def) - min
        bar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar?, progress: Int, fromUser: Boolean) {
                val value = progress + min
                prefs.edit().putInt(key, value).apply()
                tv.text = "$label：$value$unit"
                onChange()
            }
            override fun onStartTrackingTouch(s: SeekBar?) {}
            override fun onStopTrackingTouch(s: SeekBar?) {}
        })
        parent.addView(tv)
        parent.addView(bar)
    }

    private fun askCapture() {
        val mpm = getSystemService(MediaProjectionManager::class.java)
        val intent = if (Build.VERSION.SDK_INT >= 34) {
            mpm.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
        } else {
            mpm.createScreenCaptureIntent()
        }
        startActivityForResult(intent, REQUEST_CAPTURE)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQUEST_CAPTURE) return
        if (resultCode == RESULT_OK && data != null) {
            val intent = Intent(this, OverlayService::class.java)
            intent.putExtra("code", resultCode)
            intent.putExtra("data", data)
            startForegroundService(intent)
            toast("開始了！切到影片 App 播放")
        } else {
            toast("已取消")
        }
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()
}
