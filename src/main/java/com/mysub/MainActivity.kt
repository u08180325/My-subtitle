package com.mysub

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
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
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {

    private val REQUEST_CAPTURE = 100

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val perms = mutableListOf(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= 33) perms.add(Manifest.permission.POST_NOTIFICATIONS)
        requestPermissions(perms.toTypedArray(), 1)

        // 私人小筆記本：存金鑰和模型名稱
        val prefs = getSharedPreferences("cfg", MODE_PRIVATE)

        val title = TextView(this)
        title.text = "我的字幕"
        title.textSize = 24f

        // 金鑰輸入框（輸入的字會被遮住）
        val keyBox = EditText(this)
        keyBox.hint = "貼上 Gemini API 金鑰"
        keyBox.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        keyBox.setText(prefs.getString("key", ""))
        keyBox.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable?) {
                prefs.edit().putString("key", s.toString().trim()).apply()  // 每次打字就自動存
            }
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        })

        // 模型名稱輸入框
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

        val layout = LinearLayout(this)
        layout.orientation = LinearLayout.VERTICAL
        layout.gravity = Gravity.CENTER
        layout.setPadding(60, 60, 60, 60)
        layout.addView(title)
        layout.addView(keyBox)
        layout.addView(modelBox)
        layout.addView(permButton)
        layout.addView(startButton)
        layout.addView(stopButton)
        setContentView(layout)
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
