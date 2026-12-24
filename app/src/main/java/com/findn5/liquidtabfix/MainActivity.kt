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
            text = "LiquidTab 优化补丁 v1.0.10"
            textSize = 22f
        }

        val desc = TextView(this).apply {
            text = "\n已移除会干扰底栏切换的实验性宽度强制干预，保留全部稳定优化：\n\n" +
                "1. 小红书 (com.xingin.xhs)\n" +
                "   • 自动隐藏首页顶栏右上角残留的原生搜索/热搜胶囊。\n\n" +
                "2. 哔哩哔哩主空间 (User 0)\n" +
                "   • 从源头屏蔽 LiquidTab 顶栏接管，完整保留 B 站原生顶栏与顶部装扮。\n" +
                "   • 竖屏视频进入评论区时自动隐藏底部残留「发弹幕」栏块。\n\n" +
                "3. 哔哩哔哩分身 (User 999)\n" +
                "   • 外屏保留 LiquidTab 双行顶栏液态玻璃；展开大屏自动隐藏会闪退的旧顶栏层，并为单行顶栏叠加清透 AGSL 液态玻璃边框（不拦截点击、零闪退）。\n" +
                "   • 竖屏视频进入评论区时自动隐藏底部残留「发弹幕」栏块。"
            textSize = 15f
            setLineSpacing(8f, 1.15f)
        }

        root.addView(title)
        root.addView(desc)
        setContentView(root)
    }
}
