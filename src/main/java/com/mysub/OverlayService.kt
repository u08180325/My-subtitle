package com.mysub

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.util.Base64
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.sqrt

data class Result(val orig: String, val zh: String, val error: String? = null)

class OverlayService : Service() {

    private lateinit var windowManager: WindowManager
    private var subtitle: TextView? = null
    private var bubble: TextView? = null            // 懸浮的「字」按鈕
    private var projection: MediaProjection? = null
    private var recorder: AudioRecord? = null
    @Volatile private var capturing = false
    @Volatile private var paused = false            // 是否暫停中
    @Volatile private var lastZh = ""
    private val mainHandler = Handler(Looper.getMainLooper())
    private val jobs = LinkedBlockingQueue<ByteArray>()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startAsForeground()
        if (subtitle == null) {
            showSubtitle()
            addBubble()
        }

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
            .setContentText("字幕執行中（點懸浮「字」暫停，長按停止）")
            .build()
        startForeground(1, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
    }

    private fun startCapture(code: Int, data: Intent) {
        stopCapture()
        jobs.clear()
        lastZh = ""
        setPaused(false)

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
            val buffer = ShortArray(1600)
            val pcm = ByteArrayOutputStream()
            var totalMs = 0
            var silentMs = 0
            var voicedMs = 0
            try {
                while (capturing) {
                    val n = rec.read(buffer, 0, buffer.size)
                    if (n <= 0) continue

                    // 暫停中：聲音照常讀掉，但全部丟棄，什麼都不累積、不傳出去
                    if (paused) {
                        pcm.reset(); totalMs = 0; silentMs = 0; voicedMs = 0
                        continue
                    }

                    var sum = 0.0
                    for (i in 0 until n) {
                        val s = buffer[i].toInt()
                        sum += s.toDouble() * s
                        pcm.write(s and 0xff)
                        pcm.write((s shr 8) and 0xff)
                    }
                    val volume = sqrt(sum / n)
                    val ms = n * 1000 / 16000
                    totalMs += ms
                    if (volume > 350) { voicedMs += ms; silentMs = 0 } else silentMs += ms

                    val cut = (totalMs >= 2000 && silentMs >= 450) || totalMs >= 6000
                    if (cut) {
                        if (voicedMs >= 300) {
                            while (jobs.size >= 2) jobs.poll()
                            jobs.offer(pcm.toByteArray())
                        }
                        pcm.reset(); totalMs = 0; silentMs = 0; voicedMs = 0
                    }
                }
            } catch (e: Exception) {
            }
        }.start()

        // 幫手 2：寄給 Gemini，收到結果就顯示
        Thread {
            while (capturing) {
                val chunk = jobs.poll(500, TimeUnit.MILLISECONDS) ?: continue
                if (paused) continue                      // 暫停中就不寄
                val r = recognize(chunk)
                if (paused) continue                      // 等回信的時候被暫停了，結果也不顯示
                when {
                    r.error != null -> setText(r.error)
                    r.zh.isNotEmpty() || r.orig.isNotEmpty() -> {
                        if (r.zh.isNotEmpty()) lastZh = r.zh
                        showResult(r.orig, r.zh)
                    }
                }
            }
        }.start()
    }

    private fun recognize(pcm: ByteArray): Result {
        val prefs = getSharedPreferences("cfg", MODE_PRIVATE)
        val key = prefs.getString("key", "") ?: ""
        val model = (prefs.getString("model", "") ?: "").ifEmpty { "gemini-3.5-flash-lite" }

        val prompt = "這是一段影片的聲音。請聽出其中的對白，並翻譯成「台灣繁體中文」字幕。\n" +
                "規則：\n" +
                "1. 使用台灣慣用的詞彙，例如「影片」不是「视频」、「軟體」不是「软件」、「品質」不是「质量」。\n" +
                "2. 一律使用繁體字，不可以出現簡體字。\n" +
                "3. 口語自然、簡短，像電影字幕，不要逐字硬翻。\n" +
                "4. 如果對白本來就是中文，zh 直接用繁體中文寫出來，orig 填空字串。\n" +
                "5. 上一句字幕是「$lastZh」，只供你理解前後文，不要重複翻譯它。\n" +
                "6. 只回 JSON，格式：{\"orig\":\"原文\",\"zh\":\"繁體中文字幕\"}\n" +
                "7. 如果只有音樂、雜音或聽不清楚，回 {\"orig\":\"\",\"zh\":\"\"}"

        val body = JSONObject()
            .put("contents", JSONArray().put(JSONObject().put("parts", JSONArray()
                .put(JSONObject().put("text", prompt))
                .put(JSONObject().put("inline_data", JSONObject()
                    .put("mime_type", "audio/wav")
                    .put("data", Base64.encodeToString(toWav(pcm), Base64.NO_WRAP)))))))
            .put("generationConfig", JSONObject()
                .put("temperature", 0.2)
                .put("responseMimeType", "application/json"))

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
                val msg = when (code) {
                    429 -> "⚠️ 額度用完了（429），稍等一下再試"
                    400, 403 -> "⚠️ 金鑰可能不對（$code），請檢查"
                    404 -> "⚠️ 找不到模型「$model」，請檢查名稱"
                    else -> "⚠️ Gemini 錯誤 $code"
                }
                return Result("", "", msg)
            }
            val res = JSONObject(c.inputStream.bufferedReader().readText())
            val text = res.optJSONArray("candidates")?.optJSONObject(0)?.optJSONObject("content")
                ?.optJSONArray("parts")?.optJSONObject(0)?.optString("text").orEmpty()

            val start = text.indexOf('{')
            val end = text.lastIndexOf('}')
            if (start < 0 || end <= start) return Result("", "")
            val j = JSONObject(text.substring(start, end + 1))
            Result(j.optString("orig").trim(), j.optString("zh").trim())
        } catch (e: Exception) {
            if (capturing) Result("", "", "⚠️ 網路連線失敗") else Result("", "")
        }
    }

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

    // 顯示字幕（套用主畫面的外觀設定）
    private fun showResult(orig: String, zh: String) {
        val prefs = getSharedPreferences("cfg", MODE_PRIVATE)
        val size = prefs.getInt("size", 20)
        val bg = prefs.getInt("bg", 55)
        val bilingual = prefs.getBoolean("bilingual", true)

        val sb = SpannableStringBuilder()
        if (bilingual && orig.isNotEmpty()) {
            sb.append(orig)
            sb.setSpan(RelativeSizeSpan(0.75f), 0, orig.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            sb.setSpan(ForegroundColorSpan(Color.LTGRAY), 0, orig.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            if (zh.isNotEmpty()) sb.append("\n")
        }
        sb.append(zh)

        mainHandler.post {
            subtitle?.let {
                it.textSize = size.toFloat()
                it.setBackgroundColor(Color.argb(bg * 255 / 100, 0, 0, 0))
                it.text = sb
            }
        }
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

    // 暫停或繼續：字幕框跟著顯示／隱藏，按鈕換顏色
    private fun setPaused(p: Boolean) {
        paused = p
        mainHandler.post {
            subtitle?.visibility = if (p) View.GONE else View.VISIBLE
            if (!p) subtitle?.text = "🎧 字幕繼續…"
            updateBubble()
        }
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    // 懸浮的「字」按鈕：點一下暫停／繼續，長按停止，可拖曳
    private fun addBubble() {
        val size = dp(48)
        val v = TextView(this)
        v.text = "字"
        v.textSize = 19f
        v.gravity = Gravity.CENTER
        v.setTypeface(v.typeface, Typeface.BOLD)

        val p = WindowManager.LayoutParams(
            size, size,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        )
        p.gravity = Gravity.TOP or Gravity.START
        p.x = resources.displayMetrics.widthPixels - size           // 一開始貼在右邊
        p.y = (resources.displayMetrics.heightPixels * 0.35).toInt()

        val slop = ViewConfiguration.get(this).scaledTouchSlop      // 超過這個距離就算拖曳
        var downX = 0f
        var downY = 0f
        var startX = 0
        var startY = 0
        var moved = false
        var longDone = false
        val longPress = Runnable {                                  // 按住 0.7 秒 → 完全停止
            longDone = true
            stopSelf()
        }

        v.setOnTouchListener { _, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX; downY = e.rawY
                    startX = p.x; startY = p.y
                    moved = false; longDone = false
                    mainHandler.postDelayed(longPress, 700)
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - downX
                    val dy = e.rawY - downY
                    if (!moved && (abs(dx) > slop || abs(dy) > slop)) {
                        moved = true
                        mainHandler.removeCallbacks(longPress)      // 在拖曳，就不算長按
                    }
                    if (moved) {
                        p.x = (startX + dx).toInt()
                        p.y = (startY + dy).toInt()
                        windowManager.updateViewLayout(v, p)
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    mainHandler.removeCallbacks(longPress)
                    if (!moved && !longDone && e.action == MotionEvent.ACTION_UP) {
                        setPaused(!paused)                          // 單純點一下 → 切換暫停
                    }
                }
            }
            true
        }

        windowManager.addView(v, p)
        bubble = v
        updateBubble()
    }

    // 開著＝亮黃色，暫停＝灰色
    private fun updateBubble() {
        val v = bubble ?: return
        val bg = GradientDrawable()
        bg.shape = GradientDrawable.OVAL
        bg.setColor(if (paused) Color.parseColor("#CC2B2B2B") else Color.parseColor("#E0A800"))
        bg.setStroke(dp(2), Color.WHITE)
        v.background = bg
        v.setTextColor(if (paused) Color.WHITE else Color.BLACK)
    }

    private fun showSubtitle() {
        windowManager = getSystemService(WindowManager::class.java)

        val text = TextView(this)
        text.textSize = 20f
        text.setTextColor(Color.WHITE)
        text.setBackgroundColor(Color.argb(150, 0, 0, 0))
        text.setPadding(40, 20, 40, 20)
        text.gravity = Gravity.CENTER
        text.maxWidth = (resources.displayMetrics.widthPixels * 0.9).toInt()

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
        mainHandler.removeCallbacksAndMessages(null)
        subtitle?.let { windowManager.removeView(it) }
        bubble?.let { windowManager.removeView(it) }
        subtitle = null
        bubble = null
        super.onDestroy()
    }
}
