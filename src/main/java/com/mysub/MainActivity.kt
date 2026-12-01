package com.mysub

import android.app.Activity
import android.os.Bundle
import android.view.Gravity
import android.widget.TextView

class MainActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val text = TextView(this)          // 建立一個文字元件
        text.text = "S23+ 即時字幕，開發中！"  // 要顯示的字
        text.textSize = 24f                // 字的大小
        text.gravity = Gravity.CENTER      // 置中

        text.setTextColor(android.graphics.Color.YELLOW)
        setContentView(text)               // 把它放到畫面上
    }
}
