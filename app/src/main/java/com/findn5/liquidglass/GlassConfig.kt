package com.findn5.liquidglass

data class GlassPreset(
    val id: String,
    val name: String,
    val desc: String,
    val enabled: Boolean,
    val refraction: Float,
    val bevelPx: Float,
    val dispersion: Float,
    val specular: Float,
    val tint: Float
)

object GlassConfig {
    const val PREFS_NAME = "liquid_glass_prefs"
    const val ACTION_UPDATE_CONFIG = "com.findn5.liquidglass.ACTION_UPDATE_CONFIG"

    const val KEY_PRESET = "preset"
    const val KEY_ENABLED = "enabled"
    const val KEY_REFRACTION = "refraction"
    const val KEY_BEVEL = "bevel_px"
    const val KEY_DISPERSION = "dispersion"
    const val KEY_SPECULAR = "specular"
    const val KEY_TINT = "tint"

    val PRESET_IOS26 = GlassPreset(
        id = "ios26",
        name = "iOS 26 液态玻璃（默认）",
        desc = "通透饱满，边缘透镜折射与动态高光平衡",
        enabled = true,
        refraction = 0.48f,
        bevelPx = 28f,
        dispersion = 0.22f,
        specular = 0.78f,
        tint = 0.12f
    )

    val PRESET_DAILY = GlassPreset(
        id = "daily",
        name = "Find N5 日用均衡",
        desc = "折射更收敛、读字更清晰，适合长期常驻",
        enabled = true,
        refraction = 0.34f,
        bevelPx = 22f,
        dispersion = 0.14f,
        specular = 0.62f,
        tint = 0.15f
    )

    val PRESET_STRONG = GlassPreset(
        id = "strong",
        name = "强光学折射（水滴感）",
        desc = "边缘弯曲与棱镜色散拉满，极客视觉冲击",
        enabled = true,
        refraction = 0.85f,
        bevelPx = 42f,
        dispersion = 0.42f,
        specular = 0.98f,
        tint = 0.06f
    )

    val PRESET_OFF = GlassPreset(
        id = "off",
        name = "关闭（恢复 ColorOS 原生）",
        desc = "不注入光学折射，保持系统原厂效果",
        enabled = false,
        refraction = 0.0f,
        bevelPx = 20f,
        dispersion = 0.0f,
        specular = 0.0f,
        tint = 0.0f
    )

    val ALL_PRESETS = listOf(PRESET_IOS26, PRESET_DAILY, PRESET_STRONG, PRESET_OFF)
}
