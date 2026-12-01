package com.mysub

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.WindowManager
import android.widget.TextView
import kotlin.math.sqrt

class OverlayService : Service() {

    private lateinit var windowManager: WindowManager
    private var subtitle: TextView? = null
    private var projection: MediaProjection? = null
    private var recorder: AudioRecord? = null
    @Volatile private var capturing = false
    private val mainHandler = Handler(Looper.getMainLooper())  // 用來請主執行緒做事

    override fun onBind(intent: Intent?): IBinder? = null

    // 每次按「開啟」都會執行這裡
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startAsForeground()                    // 1. 先變成前景服務（規定要在拿聲音之前）
        if (subtitle == null) showSubtitle()   // 2. 顯示字幕框

        // 3. 拿出使用者同意的「擷取授權」
        val code = intent?.getIntExtra("code", 0) ?: 0
        val data = intent?.getParcelableExtra<Intent>("data")
        if (data == null) {
            stopSelf()
            return START_NOT_STICKY
        }
        try {
            startCapture(code, data)
        } catch (e: Exception) {
            setText("啟動失敗：${e.message}")
        }
        return START_NOT_STICKY
    }

    private fun startAsForeground() {
        val channel = NotificationChannel("subtitle", "字幕執行中", NotificationManager.IMPORTANCE_LOW)
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        val notification = Notification.Builder(this, "subtitle")
            .setSmallIcon(android.R.drawable.ic_menu_edit)
            .setContentTitle("我的字幕")
            .setContentText("正在擷取影片聲音")
            .build()
        startForeground(1, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
    }

    // 開始擷取別的 App 正在播放的聲音
    private fun startCapture(code: Int, data: Intent) {
        stopCapture()  // 如果之前有在抓，先停掉

        val mpm = getSystemService(MediaProjectionManager::class.java)
        val mp = mpm.getMediaProjection(code, data)
        // 使用者從通知欄按「停止分享」時，我們也跟著關掉
        mp.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                if (projection === mp) stopSelf()
            }
        }, mainHandler)
        projection = mp

        // 要抓哪些聲音：影片、遊戲、其他
        val config = AudioPlaybackCaptureConfiguration.Builder(mp)
            .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
            .addMatchingUsage(AudioAttributes.USAGE_GAME)
            .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
            .build()
        // 聲音格式：每秒 16000 個數字、單聲道
        val format = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(16000)
            .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
            .build()
        val rec = AudioRecord.Builder()
            .setAudioFormat(format)
            .setAudioPlaybackCaptureConfig(config)
            .build()

        rec.startRecording()
        recorder = rec
        capturing = true
        setText("🎧 等待影片聲音…")

        // 開一個幫手（執行緒），專門一直抓聲音
        Thread {
            val buffer = ShortArray(1600)  // 每次抓 0.1 秒（1600 個數字）
            var silentCount = 0
            try {
                while (capturing) {
                    val n = rec.read(buffer, 0, buffer.size)
                    if (n <= 0) continue

                    // 算出這 0.1 秒的平均音量
                    var sum = 0.0
                    for (i in 0 until n) {
                        val s = buffer[i].toDouble()
                        sum += s * s
                    }
                    val volume = sqrt(sum / n)

                    // 連續 5 秒完全沒聲音 → 提示
                    silentCount = if (volume < 1) silentCount + 1 else 0
                    val text = if (silentCount > 50) "🔇 沒收到聲音（影片暫停，或這個 App 禁止擷取）"
                               else "🔊 " + bar(volume)

                    mainHandler.post { subtitle?.text = text }  // 請主執行緒更新畫面
                }
            } catch (e: Exception) {
                // 停止時可能會出錯，忽略即可
            }
        }.start()
    }

    // 把音量變成長條，例如 ██████░░░░
    private fun bar(volume: Double): String {
        val level = (volume / 800).toInt().coerceIn(0, 10)
        return "█".repeat(level) + "░".repeat(10 - level) + "  ${volume.toInt()}"
    }

    private fun stopCapture() {
        capturing = false
        recorder?.let {
            try { it.stop() } catch (e: Exception) {}
            it.release()
        }
        recorder = null
        val old = projection
        projection = null
        old?.stop()
    }

    private fun setText(s: String) {
        mainHandler.post { subtitle?.text = s }
    }

    private fun showSubtitle() {
        windowManager = getSystemService(WindowManager::class.java)

        val text = TextView(this)
        text.textSize = 20f
        text.setTextColor(Color.WHITE)
        text.setBackgroundColor(Color.argb(150, 0, 0, 0))
        text.setPadding(40, 20, 40, 20)

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        )
        params.gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
        params.y = 300

        var startY = 0f
        var startParamY = 0
        text.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    startY = event.rawY
                    startParamY = params.y
                }
                MotionEvent.ACTION_MOVE -> {
                    params.y = startParamY - (event.rawY - startY).toInt()
                    windowManager.updateViewLayout(text, params)
                }
            }
            true
        }

        windowManager.addView(text, params)
        subtitle = text
    }

    override fun onDestroy() {
        stopCapture()
        subtitle?.let { windowManager.removeView(it) }
        subtitle = null
        super.onDestroy()
    }
}
