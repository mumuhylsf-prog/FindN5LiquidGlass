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
            text = "LiquidTab 优化补丁 v1.0.12"
            textSize = 22f
        }

        val desc = TextView(this).apply {
            text = "\n已包含以下优化（LSPosed 勾选对应应用及系统界面即可）：\n\n" +
                "1. 系统界面 (com.android.systemui)\n" +
                "   • 省电模式下强制保持 CrossWindowBlurEnabled=true，让星河岛开省电模式也能继续显示液态玻璃不发黑。\n\n" +
                "2. 小红书 (com.xingin.xhs)\n" +
                "   • 隐藏首页顶栏右上角残留原生搜索胶囊。\n\n" +
                "3. 哔哩哔哩主空间 (User 0) & 分身 (User 999)\n" +
                "   • 直接修复 GlassHostLayout.resolveSelectedFromViewState() 选中态追踪，彻底解决底栏滑块弹回「首页」的问题。\n" +
                "   • 主空间完整保留原生顶栏装扮；分身外屏保留 LiquidTab 顶栏、大屏切为 AGSL 单行玻璃边框零闪退。\n" +
                "   • 竖屏视频进入评论区自动隐藏底部残留「发弹幕」栏块。"
            textSize = 15f
            setLineSpacing(8f, 1.15f)
        }

        root.addView(title)
        root.addView(desc)
        setContentView(root)
    }
}
