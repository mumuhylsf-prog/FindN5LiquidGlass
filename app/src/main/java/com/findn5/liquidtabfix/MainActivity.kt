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
            text = "LiquidTab 优化补丁 v1.0.4"
            textSize = 22f
        }

        val desc = TextView(this).apply {
            text = "\n已按主空间 / 999 分身分流优化（LSPosed 勾选主空间与 999 分身即可）：\n\n" +
                "1. 小红书 (com.xingin.xhs)\n" +
                "   • 自动隐藏首页顶栏右上角残留的原生搜索/热搜胶囊。\n\n" +
                "2. 哔哩哔哩主空间 (User 0)\n" +
                "   • 无论折叠或展开，隐藏 LiquidTab 顶端液态玻璃层并恢复 B 站原生顶栏与顶部装扮（底栏保留液态玻璃）。\n" +
                "   • 竖屏视频进入评论区时自动隐藏底部残留「发弹幕」栏块。\n\n" +
                "3. 哔哩哔哩分身 (User 999)\n" +
                "   • 无论折叠或展开，保留 LiquidTab 原生顶端液态玻璃；展开冷启动未触发时自动补充清透顶栏玻璃底，折叠/展开后无缝衔接 LiquidTab 顶栏。\n" +
                "   • 竖屏视频进入评论区时自动隐藏底部残留「发弹幕」栏块。"
            textSize = 15f
            setLineSpacing(8f, 1.15f)
        }

        root.addView(title)
        root.addView(desc)
        setContentView(root)
    }
}
