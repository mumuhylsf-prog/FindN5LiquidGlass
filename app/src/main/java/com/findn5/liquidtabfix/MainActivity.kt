package com.findn5.liquidtabfix

import android.app.Activity
import android.os.Bundle
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView

class MainActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(72, 120, 72, 72)
        }

        val title = TextView(this).apply {
            text = "LiquidTab 优化补丁 v1.0.1"
            textSize = 22f
        }

        val desc = TextView(this).apply {
            text = "\n已包含以下轻量修复（LSPosed 勾选对应应用并重启即可生效）：\n\n" +
                "1. 小红书 (com.xingin.xhs)\n" +
                "   • 自动隐藏首页顶栏右上角残留的原生搜索/热搜胶囊，避免与 LiquidTab 顶栏重叠。\n\n" +
                "2. 哔哩哔哩 (tv.danmaku.bili)\n" +
                "   • 竖屏视频模式打开评论/详情面板时，自动隐藏底部残留的「发弹幕」栏块；关闭评论后自动恢复。"
            textSize = 15f
            setLineSpacing(8f, 1.15f)
        }

        root.addView(title)
        root.addView(desc)
        setContentView(root)
    }
}
