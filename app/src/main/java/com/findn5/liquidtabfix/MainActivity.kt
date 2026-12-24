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
            text = "LiquidTab 优化补丁 v1.0.6"
            textSize = 22f
        }

        val desc = TextView(this).apply {
            text = "\n已按主空间 / 999 分身分流精准优化：\n\n" +
                "1. 小红书 (com.xingin.xhs)\n" +
                "   • 自动隐藏首页顶栏右上角残留的原生搜索/热搜胶囊。\n\n" +
                "2. 哔哩哔哩主空间 (User 0)\n" +
                "   • 从源头拦截 LiquidTab 的 BilibiliHomeLayoutHooks 顶栏替换，无论折叠或展开都 100% 保留 B 站原生顶栏与顶部装扮（底栏仍保留液态玻璃）。\n" +
                "   • 竖屏视频进入评论区时自动隐藏底部残留「发弹幕」栏块。\n\n" +
                "3. 哔哩哔哩分身 (User 999)\n" +
                "   • 大屏冷启动/展开时保持手机双行顶栏模式，让 LiquidTab 原生顶端液态玻璃在折叠与展开状态下都能直接生效。\n" +
                "   • 竖屏视频进入评论区时自动隐藏底部残留「发弹幕」栏块。"
            textSize = 15f
            setLineSpacing(8f, 1.15f)
        }

        root.addView(title)
        root.addView(desc)
        setContentView(root)
    }
}
