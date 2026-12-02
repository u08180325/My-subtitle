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
import android.util.Base64
import android.view.Gravity
import android.view.MotionEvent
import android.view.WindowManager
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.math.sqrt

class OverlayService : Service() {

    private lateinit var windowManager: WindowManager
    private var subtitle: TextView? = null
    private var projection: MediaProjection? = null
    private var recorder: AudioRecord? = null
    @Volatile private var capturing = false
    private val mainHandler = Handler(Looper.getMainLooper())

    // 待辨識的聲音小段排隊區：抓聲音的幫手放進去，寄信的幫手拿出來
    private val jobs = LinkedBlockingQueue<ByteArray>()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startAsForeground()
        if (subtitle == null) showSubtitle()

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
            .setContentText("字幕執行中")
            .build()
        startForeground(1, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
    }

    private fun startCapture(code: Int, data: Intent) {
        stopCapture()
        jobs.clear()

        val mpm = getSystemService(MediaProjectionManager::class.java)
        val mp = mpm.getMediaProjection(code, data)
        mp.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                if (projection === mp) stopSelf()
            }
        }, mainHandler)
        projection = mp

        val config = AudioPlaybackCaptureConfiguration.Builder(mp)
            .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
            .addMatchingUsage(AudioAttributes.USAGE_GAME)
            .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
            .build()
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

        // 幫手 1：一直抓聲音，在停頓處切段
        Thread {
            val buffer = ShortArray(1600)               // 每次抓 0.1 秒
            val pcm = ByteArrayOutputStream()           // 目前累積的聲音
            var totalMs = 0                             // 累積了多久
            var silentMs = 0                            // 最近連續安靜了多久
            var voicedMs = 0                            // 累積的段落裡，有聲音的總時間
            try {
                while (capturing) {
                    val n = rec.read(buffer, 0, buffer.size)
                    if (n <= 0) continue

                    var sum = 0.0
                    for (i in 0 until n) {
                        val s = buffer[i].toInt()
                        sum += s.toDouble() * s
                        pcm.write(s and 0xff)           // 每個數字拆成 2 個位元組存起來
                        pcm.write((s shr 8) and 0xff)
                    }
                    val volume = sqrt(sum / n)
                    val ms = n * 1000 / 16000
                    totalMs += ms
                    if (volume > 350) { voicedMs += ms; silentMs = 0 } else silentMs += ms

                    // 切段時機：滿 2 秒且停頓 0.45 秒，或是已經累積 6 秒
                    val cut = (totalMs >= 2000 && silentMs >= 450) || totalMs >= 6000
                    if (cut) {
                        if (voicedMs >= 300) {          // 整段都沒聲音就不寄，省額度
                            while (jobs.size >= 2) jobs.poll()   // 來不及處理就丟掉最舊的，保持即時
                            jobs.offer(pcm.toByteArray())
                        }
                        pcm.reset(); totalMs = 0; silentMs = 0; voicedMs = 0
                    }
                }
            } catch (e: Exception) {
            }
        }.start()

        // 幫手 2：把排隊的聲音寄給 Gemini，收到文字就顯示
        Thread {
            while (capturing) {
                val chunk = jobs.poll(500, TimeUnit.MILLISECONDS) ?: continue
                val result = recognize(chunk)
                if (result.isNotEmpty()) setText(result)
            }
        }.start()
    }

    // 寄給 Gemini，回傳辨識出來的文字（出錯時回傳 ⚠️ 開頭的訊息）
    private fun recognize(pcm: ByteArray): String {
        val prefs = getSharedPreferences("cfg", MODE_PRIVATE)
        val key = prefs.getString("key", "") ?: ""
        val model = (prefs.getString("model", "") ?: "").ifEmpty { "gemini-3.5-flash-lite" }

        val prompt = "這是一段影片的聲音。請聽出其中的對白，並翻譯成「台灣繁體中文」字幕。\n" +
                "規則：\n" +
                "1. 使用台灣慣用的詞彙，例如「影片」不是「视频」、「軟體」不是「软件」、「品質」不是「质量」。\n" +
                "2. 一律使用繁體字，不可以出現簡體字。\n" +
                "3. 口語自然、簡短，像電影字幕，不要逐字硬翻。\n" +
                "4. 如果對白本來就是中文，直接用繁體中文寫出來。\n" +
                "5. 只輸出字幕本身，不要加說明、不要加引號。\n" +
                "6. 如果只有音樂、雜音或聽不清楚，什麼都不要輸出。"

        val body = JSONObject().put("contents", JSONArray().put(JSONObject().put("parts", JSONArray()
            .put(JSONObject().put("text", prompt))
            .put(JSONObject().put("inline_data", JSONObject()
                .put("mime_type", "audio/wav")
                .put("data", Base64.encodeToString(toWav(pcm), Base64.NO_WRAP)))))))

        return try {
            val url = URL("https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent")
            val c = url.openConnection() as HttpURLConnection
            c.requestMethod = "POST"
            c.doOutput = true
            c.connectTimeout = 15000
            c.readTimeout = 45000
            c.setRequestProperty("Content-Type", "application/json")
            c.setRequestProperty("x-goog-api-key", key)
            c.outputStream.use { it.write(body.toString().toByteArray()) }

            val code = c.responseCode
            if (code != 200) {
                return when (code) {
                    429 -> "⚠️ 額度用完了（429），稍等一下再試"
                    400, 403 -> "⚠️ 金鑰可能不對（$code），請檢查"
                    404 -> "⚠️ 找不到模型「$model」，請檢查名稱"
                    else -> "⚠️ Gemini 錯誤 $code"
                }
            }
            val res = JSONObject(c.inputStream.bufferedReader().readText())
            res.optJSONArray("candidates")?.optJSONObject(0)?.optJSONObject("content")
                ?.optJSONArray("parts")?.optJSONObject(0)?.optString("text").orEmpty().trim()
        } catch (e: Exception) {
            if (capturing) "⚠️ 網路連線失敗" else ""
        }
    }

    // 把純聲音數字，包上 44 個位元組的「檔頭」，變成 Gemini 看得懂的 WAV 檔
    private fun toWav(pcm: ByteArray): ByteArray {
        val o = ByteArrayOutputStream(pcm.size + 44)
        fun int32(v: Int) { o.write(v and 0xff); o.write(v shr 8 and 0xff); o.write(v shr 16 and 0xff); o.write(v shr 24 and 0xff) }
        fun int16(v: Int) { o.write(v and 0xff); o.write(v shr 8 and 0xff) }
        o.write("RIFF".toByteArray()); int32(36 + pcm.size); o.write("WAVE".toByteArray())
        o.write("fmt ".toByteArray()); int32(16); int16(1); int16(1)
        int32(16000); int32(16000 * 2); int16(2); int16(16)
        o.write("data".toByteArray()); int32(pcm.size); o.write(pcm)
        return o.toByteArray()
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
        text.maxWidth = (resources.displayMetrics.widthPixels * 0.9).toInt()  // 字太長就換行，不超出螢幕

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
