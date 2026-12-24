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
            text = "LiquidTab 优化补丁 v1.0.3"
            textSize = 22f
        }

        val desc = TextView(this).apply {
            text = "\n已包含以下轻量优化（LSPosed 可自由勾选主空间及 999 分身）：\n\n" +
                "1. 小红书 (com.xingin.xhs)\n" +
                "   • 自动隐藏首页顶栏右上角残留的原生搜索/热搜胶囊。\n\n" +
                "2. 哔哩哔哩 (tv.danmaku.bili)\n" +
                "   • 竖屏视频进入评论区时自动隐藏底部残留「发弹幕」栏块，退出评论自动恢复。\n\n" +
                "3. 仅 B 站分身 (User 999 专属，不动主空间)\n" +
                "   • 为 B 站分身首页顶部栏与搜索胶囊补充 AGSL 液态玻璃质感（清透玻璃底 + 棱镜色散边缘高光，自动适配深浅色模式）。"
            textSize = 15f
            setLineSpacing(8f, 1.15f)
        }

        root.addView(title)
        root.addView(desc)
        setContentView(root)
    }
}
