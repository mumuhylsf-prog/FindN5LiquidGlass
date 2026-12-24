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
            text = "LiquidTab 优化补丁 v1.0.8"
            textSize = 22f
        }

        val desc = TextView(this).apply {
            text = "\n已包含以下优化（LSPosed 勾选对应应用及 999 分身即可）：\n\n" +
                "1. 小红书 (com.xingin.xhs)\n" +
                "   • 隐藏首页右上角残留原生搜索胶囊 + 折叠/展开底栏自适应。\n\n" +
                "2. 哔哩哔哩主空间 (User 0)\n" +
                "   • 完整保留原生顶栏与装扮，底栏折叠/展开自动缩放居中，竖屏进评论区自动隐藏发弹幕栏。\n\n" +
                "3. 哔哩哔哩分身 (User 999)\n" +
                "   • 外屏保留 LiquidTab 双行顶栏液态玻璃；展开大屏自动隐藏会闪退的旧顶栏层，并为大屏单行顶栏叠加清透 AGSL 液态玻璃高光边框（原生可点零闪退）。\n\n" +
                "4. 高德地图 (com.autonavi.minimap)\n" +
                "   • 锁定底栏参考宽度与 LiteTabBar 对齐，防止折叠/展开时底栏液态玻璃被瞬间拉长错位。"
            textSize = 15f
            setLineSpacing(8f, 1.15f)
        }

        root.addView(title)
        root.addView(desc)
        setContentView(root)
    }
}
