package com.findn5.liquidglass

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.os.Bundle
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.slider.Slider
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private lateinit var prefs: SharedPreferences

    private lateinit var sliderRefraction: Slider
    private lateinit var sliderBevel: Slider
    private lateinit var sliderDispersion: Slider
    private lateinit var sliderSpecular: Slider
    private lateinit var sliderTint: Slider
    private lateinit var sliderBlurScale: Slider

    private lateinit var tvRefraction: TextView
    private lateinit var tvBevel: TextView
    private lateinit var tvDispersion: TextView
    private lateinit var tvSpecular: TextView
    private lateinit var tvTint: TextView
    private lateinit var tvBlurScale: TextView
    private lateinit var tvPresetHint: TextView

    private var updatingUi = false

    // Hooked by LiquidGlassHook to return true when active in LSPosed
    fun isModuleActive(): Boolean = false

    private fun openPrefs(): SharedPreferences {
        return getSharedPreferences(GlassConfig.PREFS_NAME, Context.MODE_PRIVATE)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = openPrefs()

        val dp = resources.displayMetrics.density
        fun Int.dp(): Int = (this * dp).toInt()

        val root = ScrollView(this).apply {
            isFillViewport = true
        }
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(18.dp(), 48.dp(), 18.dp(), 32.dp())
        }
        root.addView(container)

        // Title & Status Card
        val statusCard = MaterialCardView(this).apply {
            radius = 18f * dp
            setContentPadding(16.dp(), 16.dp(), 16.dp(), 16.dp())
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = 14.dp() }
        }
        val statusBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        statusBox.addView(TextView(this).apply {
            text = "OPPO Find N5 液态玻璃 (AGSL)"
            textSize = 20f
            setTypeface(null, android.graphics.Typeface.BOLD)
        })
        statusBox.addView(TextView(this).apply {
            text = "● libxposed API 102（系统界面 / 系统桌面 / 负一屏 / 星河岛玻璃边缘）"
            textSize = 13f
            setPadding(0, 6.dp(), 0, 0)
        })
        statusCard.addView(statusBox)
        container.addView(statusCard)

        // Preset Switcher Card
        val presetCard = MaterialCardView(this).apply {
            radius = 18f * dp
            setContentPadding(16.dp(), 16.dp(), 16.dp(), 16.dp())
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = 14.dp() }
        }
        val presetBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        presetBox.addView(TextView(this).apply {
            text = "风格预设（一键切换）"
            textSize = 16f
            setTypeface(null, android.graphics.Typeface.BOLD)
        })
        tvPresetHint = TextView(this).apply {
            textSize = 12.5f
            setPadding(0, 4.dp(), 0, 10.dp())
        }
        presetBox.addView(tvPresetHint)

        for (preset in GlassConfig.ALL_PRESETS) {
            val btn = MaterialButton(this).apply {
                text = "${preset.name}\n${preset.desc}"
                textSize = 13f
                isAllCaps = false
                textAlignment = TextView.TEXT_ALIGNMENT_TEXT_START
                cornerRadius = 12.dp()
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = 8.dp() }
                setOnClickListener {
                    applyPreset(preset)
                    Toast.makeText(this@MainActivity, "已切换：${preset.name}", Toast.LENGTH_SHORT).show()
                }
            }
            presetBox.addView(btn)
        }
        presetCard.addView(presetBox)
        container.addView(presetCard)

        // Fine-tune Sliders Card
        val sliderCard = MaterialCardView(this).apply {
            radius = 18f * dp
            setContentPadding(16.dp(), 16.dp(), 16.dp(), 16.dp())
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = 14.dp() }
        }
        val sliderBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        sliderBox.addView(TextView(this).apply {
            text = "光学参数微调"
            textSize = 16f
            setTypeface(null, android.graphics.Typeface.BOLD)
            setPadding(0, 0, 0, 8.dp())
        })

        fun addSliderRow(
            title: String,
            min: Float,
            max: Float,
            step: Float,
            onChanged: (Float) -> Unit
        ): Pair<Slider, TextView> {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, 6.dp(), 0, 0)
            }
            val label = TextView(this).apply {
                text = title
                textSize = 13.5f
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            val valueTv = TextView(this).apply {
                textSize = 13f
            }
            row.addView(label)
            row.addView(valueTv)
            sliderBox.addView(row)

            val slider = Slider(this).apply {
                valueFrom = min
                valueTo = max
                stepSize = step
                isTickVisible = false
                addOnChangeListener { _, value, fromUser ->
                    if (fromUser && !updatingUi) {
                        onChanged(value)
                    }
                }
            }
            sliderBox.addView(slider)
            return slider to valueTv
        }

        addSliderRow("边缘折射弯曲强度 (Refraction)", 0f, 1.2f, 0.01f) { v ->
            saveCustom { putFloat(GlassConfig.KEY_REFRACTION, v) }
        }.also { sliderRefraction = it.first; tvRefraction = it.second }

        addSliderRow("玻璃曲面边缘厚度 (Bevel px)", 6f, 70f, 1f) { v ->
            saveCustom { putFloat(GlassConfig.KEY_BEVEL, v) }
        }.also { sliderBevel = it.first; tvBevel = it.second }

        addSliderRow("棱镜色散强度 (Dispersion)", 0f, 0.8f, 0.01f) { v ->
            saveCustom { putFloat(GlassConfig.KEY_DISPERSION, v) }
        }.also { sliderDispersion = it.first; tvDispersion = it.second }

        addSliderRow("动态镜面高光 (Specular)", 0f, 1.4f, 0.02f) { v ->
            saveCustom { putFloat(GlassConfig.KEY_SPECULAR, v) }
        }.also { sliderSpecular = it.first; tvSpecular = it.second }

        addSliderRow("玻璃底色雾度 (Tint)", 0f, 0.5f, 0.01f) { v ->
            saveCustom { putFloat(GlassConfig.KEY_TINT, v) }
        }.also { sliderTint = it.first; tvTint = it.second }

        addSliderRow("下拉背景模糊比例 (0% = 完全禁用)", 0.0f, 1.0f, 0.01f) { v ->
            saveCustom { putFloat(GlassConfig.KEY_BLUR_SCALE, v) }
        }.also { sliderBlurScale = it.first; tvBlurScale = it.second }

        sliderCard.addView(sliderBox)
        container.addView(sliderCard)

        // Restart SystemUI Button (Root)
        val btnRestart = MaterialButton(this).apply {
            text = "重启 SystemUI（软重启生效）"
            isAllCaps = false
            cornerRadius = 14.dp()
            setOnClickListener {
                try {
                    Runtime.getRuntime().exec(arrayOf("su", "-c", "pkill -f com.android.systemui"))
                } catch (e: Exception) {
                    Toast.makeText(
                        this@MainActivity,
                        "请授予 Root 权限或手动在 LSPosed 重启系统界面",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }
        container.addView(btnRestart)

        setContentView(root)
        refreshUiFromPrefs()
        broadcastCurrentConfig()
    }

    override fun onResume() {
        super.onResume()
        broadcastCurrentConfig()
    }

    private fun broadcastCurrentConfig() {
        val def = GlassConfig.PRESET_IOS26
        val targets = listOf(
            "com.android.systemui",
            "com.android.launcher",
            "com.coloros.assistantscreen"
        )
        for (pkg in targets) {
            val intent = Intent(GlassConfig.ACTION_UPDATE_CONFIG).apply {
                setPackage(pkg)
                addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES)
                putExtra(GlassConfig.KEY_ENABLED, prefs.getBoolean(GlassConfig.KEY_ENABLED, def.enabled))
                putExtra(GlassConfig.KEY_REFRACTION, prefs.getFloat(GlassConfig.KEY_REFRACTION, def.refraction))
                putExtra(GlassConfig.KEY_BEVEL, prefs.getFloat(GlassConfig.KEY_BEVEL, def.bevelPx))
                putExtra(GlassConfig.KEY_DISPERSION, prefs.getFloat(GlassConfig.KEY_DISPERSION, def.dispersion))
                putExtra(GlassConfig.KEY_SPECULAR, prefs.getFloat(GlassConfig.KEY_SPECULAR, def.specular))
                putExtra(GlassConfig.KEY_TINT, prefs.getFloat(GlassConfig.KEY_TINT, def.tint))
                putExtra(GlassConfig.KEY_BLUR_SCALE, prefs.getFloat(GlassConfig.KEY_BLUR_SCALE, def.blurScale))
            }
            sendBroadcast(intent)
        }
    }

    private fun applyPreset(preset: GlassPreset) {
        prefs.edit()
            .putString(GlassConfig.KEY_PRESET, preset.id)
            .putBoolean(GlassConfig.KEY_ENABLED, preset.enabled)
            .putFloat(GlassConfig.KEY_REFRACTION, preset.refraction)
            .putFloat(GlassConfig.KEY_BEVEL, preset.bevelPx)
            .putFloat(GlassConfig.KEY_DISPERSION, preset.dispersion)
            .putFloat(GlassConfig.KEY_SPECULAR, preset.specular)
            .putFloat(GlassConfig.KEY_TINT, preset.tint)
            .putFloat(GlassConfig.KEY_BLUR_SCALE, preset.blurScale)
            .commit()
        broadcastCurrentConfig()
        refreshUiFromPrefs()
    }

    private fun saveCustom(block: SharedPreferences.Editor.() -> Unit) {
        prefs.edit()
            .putString(GlassConfig.KEY_PRESET, "custom")
            .putBoolean(GlassConfig.KEY_ENABLED, true)
            .apply(block)
            .commit()
        broadcastCurrentConfig()
        refreshUiFromPrefs()
    }

    private fun refreshUiFromPrefs() {
        updatingUi = true
        val def = GlassConfig.PRESET_IOS26
        val presetId = prefs.getString(GlassConfig.KEY_PRESET, def.id) ?: def.id
        val enabled = prefs.getBoolean(GlassConfig.KEY_ENABLED, def.enabled)
        val refraction = prefs.getFloat(GlassConfig.KEY_REFRACTION, def.refraction)
        val bevel = prefs.getFloat(GlassConfig.KEY_BEVEL, def.bevelPx)
        val dispersion = prefs.getFloat(GlassConfig.KEY_DISPERSION, def.dispersion)
        val specular = prefs.getFloat(GlassConfig.KEY_SPECULAR, def.specular)
        val tint = prefs.getFloat(GlassConfig.KEY_TINT, def.tint)
        val blurScale = prefs.getFloat(GlassConfig.KEY_BLUR_SCALE, def.blurScale)

        val presetName = GlassConfig.ALL_PRESETS.find { it.id == presetId }?.name ?: "自定义微调"
        tvPresetHint.text = "当前生效：$presetName" + if (!enabled) "（已关闭）" else "（改完无需重启，切一下流体云/控制中心即刷新）"

        sliderRefraction.value = refraction.coerceIn(0f, 1.2f)
        sliderBevel.value = bevel.coerceIn(6f, 70f)
        sliderDispersion.value = dispersion.coerceIn(0f, 0.8f)
        sliderSpecular.value = specular.coerceIn(0f, 1.4f)
        sliderTint.value = tint.coerceIn(0f, 0.5f)
        sliderBlurScale.value = blurScale.coerceIn(0.0f, 1.0f)

        tvRefraction.text = String.format(Locale.US, "%.2f", refraction)
        tvBevel.text = String.format(Locale.US, "%.0f px", bevel)
        tvDispersion.text = String.format(Locale.US, "%.2f", dispersion)
        tvSpecular.text = String.format(Locale.US, "%.2f", specular)
        tvTint.text = String.format(Locale.US, "%.2f", tint)
        tvBlurScale.text = if (blurScale <= 0.01f) "0% (禁用)" else String.format(Locale.US, "%d%%", (blurScale * 100).toInt())
        updatingUi = false
    }
}
