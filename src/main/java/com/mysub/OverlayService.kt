package com.mysub

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.os.Build
import android.os.IBinder
import android.view.Gravity
import android.view.MotionEvent
import android.view.WindowManager
import android.widget.TextView

class OverlayService : Service() {

    private lateinit var windowManager: WindowManager
    private var subtitle: TextView? = null

    override fun onBind(intent: Intent?): IBinder? = null

    // 服務啟動時執行
    override fun onCreate() {
        super.onCreate()
        startAsForeground()
        showSubtitle()
    }

    // 前景服務：一定要掛一則通知
    private fun startAsForeground() {
        val channel = NotificationChannel("subtitle", "字幕執行中", NotificationManager.IMPORTANCE_LOW)
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)

        val notification = Notification.Builder(this, "subtitle")
            .setSmallIcon(android.R.drawable.ic_menu_edit)
            .setContentTitle("我的字幕")
            .setContentText("懸浮字幕顯示中")
            .build()

        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(1, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(1, notification)
        }
    }

    // 建立懸浮字幕
    private fun showSubtitle() {
        windowManager = getSystemService(WindowManager::class.java)

        val text = TextView(this)
        text.text = "這是我的懸浮字幕 👋"
        text.textSize = 20f
        text.setTextColor(Color.WHITE)
        text.setBackgroundColor(Color.argb(150, 0, 0, 0))  // 半透明黑底
        text.setPadding(40, 20, 40, 20)

        // 設定這個懸浮視窗的大小、種類、位置
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,  // 浮在其他 App 上面
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,        // 不搶走鍵盤
            PixelFormat.TRANSLUCENT
        )
        params.gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL  // 放在下方正中間
        params.y = 300                                                 // 距離底部多遠

        // 手指上下拖曳
        var startY = 0f
        var startParamY = 0
        text.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {        // 手指按下：記住起點
                    startY = event.rawY
                    startParamY = params.y
                }
                MotionEvent.ACTION_MOVE -> {        // 手指移動：跟著移動
                    params.y = startParamY - (event.rawY - startY).toInt()
                    windowManager.updateViewLayout(text, params)
                }
            }
            true
        }

        windowManager.addView(text, params)  // 貼到最上層
        subtitle = text
    }

    // 服務關閉時，把字幕拿掉
    override fun onDestroy() {
        subtitle?.let { windowManager.removeView(it) }
        subtitle = null
        super.onDestroy()
    }
}
