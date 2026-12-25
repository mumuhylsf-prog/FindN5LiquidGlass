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
            text = "LiquidTab 优化补丁 v1.0.25"
            textSize = 22f
        }

        val desc = TextView(this).apply {
            text = "\n专注第三方 App 的 LiquidTab 体验优化（与系统液态玻璃模块完全独立）：\n\n" +
                "1. 小红书 (com.xingin.xhs)\n" +
                "   • 隐藏首页顶栏右上角残留原生搜索胶囊。\n\n" +
                "2. 哔哩哔哩主空间 (User 0) & 分身 (User 999)\n" +
                "   • 修复 GlassHostLayout 选中态追踪，解决底栏滑块弹回「首页」。\n" +
                "   • 主空间保留原生顶栏装扮；分身外屏/大屏均由 LiquidTab 接管顶栏。\n" +
                "   • 竖屏模式拉起评论、详情相关视频、右划作者投稿等浮层时，即时隐藏底部残留「发弹幕」液态玻璃。\n\n" +
                "3. 高德地图 (com.autonavi.minimap)\n" +
                "   • 裁剪底栏液态玻璃防右侧穿模，大屏与左侧卡片宽度及模糊区域对齐。"
            textSize = 15f
            setLineSpacing(8f, 1.15f)
        }

        root.addView(title)
        root.addView(desc)
        setContentView(root)
    }
}
