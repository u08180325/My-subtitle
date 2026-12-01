package com.mysub

import android.Manifest
import android.app.Activity
import android.content.Intent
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
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Android 13 以上要先問「可以發通知嗎？」
        if (Build.VERSION.SDK_INT >= 33) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }

        val title = TextView(this)
        title.text = "我的字幕"
        title.textSize = 24f

        // 按鈕 ①：打開「顯示在其他 App 上層」的設定頁
        val permButton = Button(this)
        permButton.text = "① 允許顯示在其他 App 上層"
        permButton.setOnClickListener {
            val intent = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
            startActivity(intent)
        }

        // 按鈕 ②：啟動後台員工（懸浮字幕）
        val startButton = Button(this)
        startButton.text = "② 開啟懸浮字幕"
        startButton.setOnClickListener {
            if (Settings.canDrawOverlays(this)) {
                startForegroundService(Intent(this, OverlayService::class.java))
            } else {
                Toast.makeText(this, "請先按 ① 開啟權限", Toast.LENGTH_SHORT).show()
            }
        }

        // 按鈕 ③：讓後台員工下班
        val stopButton = Button(this)
        stopButton.text = "③ 關閉懸浮字幕"
        stopButton.setOnClickListener {
            stopService(Intent(this, OverlayService::class.java))
        }

        // 把上面的東西由上往下排好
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
}
