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
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {

    private val REQUEST_CAPTURE = 100

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // 一打開就先問：錄音、通知
        val perms = mutableListOf(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= 33) perms.add(Manifest.permission.POST_NOTIFICATIONS)
        requestPermissions(perms.toTypedArray(), 1)

        val title = TextView(this)
        title.text = "我的字幕"
        title.textSize = 24f

        val permButton = Button(this)
        permButton.text = "① 允許顯示在其他 App 上層"
        permButton.setOnClickListener {
            val intent = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
            startActivity(intent)
        }

        val startButton = Button(this)
        startButton.text = "② 開始擷取影片聲音"
        startButton.setOnClickListener {
            if (!Settings.canDrawOverlays(this)) {
                toast("請先按 ① 開啟權限")
            } else if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                toast("需要「錄音」權限才能擷取影片聲音")
                requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 2)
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
        layout.addView(permButton)
        layout.addView(startButton)
        layout.addView(stopButton)
        setContentView(layout)
    }

    // 跳出系統的「要開始錄製或投放嗎？」
    private fun askCapture() {
        val mpm = getSystemService(MediaProjectionManager::class.java)
        val intent = if (Build.VERSION.SDK_INT >= 34) {
            mpm.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
        } else {
            mpm.createScreenCaptureIntent()
        }
        startActivityForResult(intent, REQUEST_CAPTURE)
    }

    // 使用者按完同意視窗後，會回到這裡
    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQUEST_CAPTURE) return
        if (resultCode == RESULT_OK && data != null) {
            // 把「授權」交給後台員工
            val intent = Intent(this, OverlayService::class.java)
            intent.putExtra("code", resultCode)
            intent.putExtra("data", data)
            startForegroundService(intent)
            toast("開始了！切到 YouTube 播放影片")
        } else {
            toast("已取消")
        }
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()
}
