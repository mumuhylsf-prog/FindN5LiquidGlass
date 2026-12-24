package com.findn5.liquidtabfix

import android.app.Activity
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.Process
import android.os.SystemClock
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.ImageView
import android.widget.TextView
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.XposedModuleInterface
import java.lang.ref.WeakReference
import java.util.Collections
import java.util.WeakHashMap

class LiquidTabFixHook : XposedModule() {

    companion object {
        private const val TAG = "LiquidTabFix"
        private const val XHS_PKG = "com.xingin.xhs"
        private const val XHS_INDEX_ACTIVITY = "com.xingin.xhs.index.v2.IndexActivityV2"
        private const val XHS_HOME_TAB_CLASS = "com.xingin.xhs.homepage.tabbar.view.HomeTabLayout"

        private const val BILI_PKG = "tv.danmaku.bili"
        private const val BILI_MAIN_ACTIVITY = "tv.danmaku.bili.MainActivityV2"
        private const val BILI_STORY_ACTIVITY = "com.bilibili.video.story.StoryVideoActivity"
        private const val BILI_TOP_OVERLAY_CLASS =
            "io.github.offlineglass.hook.adapters.bilibili.BilibiliHomeLayoutHooks\$Overlay"

        private const val TAG_HIDDEN_BY_FIX = 0x5F17A801
        private const val TAG_FALLBACK_BG = 0x5F17A802

        private const val LIQUID_GLASS_TOP_AGSL = """
            uniform float2 uSize;
            uniform float uRadius;
            uniform float uDark;

            float sdRoundedBox(float2 p, float2 b, float r) {
                float2 q = abs(p) - b + float2(r);
                return min(max(q.x, q.y), 0.0) + length(max(q, 0.0)) - r;
            }

            half4 main(float2 fragCoord) {
                float2 halfSize = max(uSize * 0.5, float2(1.0));
                float r = min(uRadius, min(halfSize.x, halfSize.y));
                float2 p = fragCoord - halfSize;
                float d = sdRoundedBox(p, halfSize - float2(1.0), r);
                if (d > 1.0) return half4(0.0);

                float edge = max(-d, 0.0);
                float aa = smoothstep(1.0, -0.5, d);

                float2 n = normalize(p / max(halfSize, float2(1.0)) + float2(0.0001));
                float2 lightDir = normalize(float2(-0.55, -0.83));
                float spec1 = max(dot(n, lightDir), 0.0);
                float spec2 = max(dot(n, -lightDir), 0.0);

                float outerRim = smoothstep(3.2, 0.0, edge);
                float innerBevel = smoothstep(20.0, 2.0, edge) * smoothstep(0.0, 3.5, edge);

                half3 lightBase = half3(0.96, 0.97, 1.00);
                half3 darkBase  = half3(0.11, 0.13, 0.17);
                half3 baseRgb = mix(lightBase, darkBase, half(uDark));
                float baseAlpha = mix(0.58, 0.66, uDark);

                float vGrad = clamp(1.0 - fragCoord.y / max(uSize.y, 1.0), 0.0, 1.0);
                float topSheen = pow(vGrad, 2.2) * mix(0.22, 0.12, uDark);

                half3 prism = mix(half3(0.78, 0.95, 1.00), half3(1.00, 0.86, 0.96), half(spec2));
                float rimIntensity = outerRim * (0.36 + 0.64 * pow(spec1, 1.8) + 0.34 * pow(spec2, 2.2));
                float bevelGlow = innerBevel * mix(0.14, 0.10, uDark);

                half3 rgb = baseRgb + half3(topSheen) + prism * half(rimIntensity * mix(0.52, 0.42, uDark) + bevelGlow);
                rgb = clamp(rgb, half3(0.0), half3(1.0));
                float alpha = clamp((baseAlpha + rimIntensity * 0.32 + bevelGlow * 0.22) * aa, 0.0, 0.94);
                return half4(rgb * half(alpha), half(alpha));
            }
        """
    }

    private val attachedXhs = Collections.newSetFromMap(WeakHashMap<Activity, Boolean>())
    private val attachedBiliStory = Collections.newSetFromMap(WeakHashMap<Activity, Boolean>())
    private val attachedBiliMain = Collections.newSetFromMap(WeakHashMap<Activity, Boolean>())

    override fun onPackageReady(param: XposedModuleInterface.PackageReadyParam) {
        val pkg = param.packageName
        if (pkg != XHS_PKG && pkg != BILI_PKG) return
        if (!param.isFirstPackage) return

        val userId = Process.myUid() / 100000
        val isPrimaryUser = (userId == 0)
        val isDualUser = (userId == 999)

        try {
            val onResume = Activity::class.java.getDeclaredMethod("onResume")
            hook(onResume)
                .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                .intercept { chain ->
                    val res = chain.proceed()
                    val act = chain.thisObject as? Activity
                    if (act != null) {
                        val clsName = act.javaClass.name
                        if (pkg == XHS_PKG && clsName == XHS_INDEX_ACTIVITY) {
                            attachXhsFix(act)
                        } else if (pkg == BILI_PKG && clsName == BILI_STORY_ACTIVITY) {
                            attachBiliStoryFix(act)
                        } else if (pkg == BILI_PKG && clsName == BILI_MAIN_ACTIVITY) {
                            if (isPrimaryUser) {
                                attachBiliPrimaryDisableTopGlass(act)
                            } else if (isDualUser) {
                                attachBiliDualKeepTopGlass(act)
                            }
                        }
                    }
                    res
                }
            Log.i(TAG, "Hooked Activity.onResume for $pkg (userId=$userId)")
        } catch (t: Throwable) {
            Log.e(TAG, "Failed to hook Activity.onResume for $pkg: ${t.message}")
        }
    }

    // -------------------------------------------------------------------------
    // Fix 1: Xiaohongshu top-right native search pill (sibling of HomeTabLayout)
    // -------------------------------------------------------------------------
    private fun attachXhsFix(activity: Activity) {
        val decor = activity.window?.decorView ?: return
        if (!attachedXhs.add(activity)) {
            decor.post { hideXhsTopRightSearch(decor, WeakReference(null)) }
            return
        }

        var cachedHomeTabRef = WeakReference<View>(null)
        var lastCheckMs = 0L

        val runner = Runnable {
            try {
                cachedHomeTabRef = hideXhsTopRightSearch(decor, cachedHomeTabRef)
            } catch (_: Throwable) {
            }
        }

        decor.viewTreeObserver.addOnGlobalLayoutListener {
            val now = SystemClock.uptimeMillis()
            if (now - lastCheckMs >= 120L) {
                lastCheckMs = now
                runner.run()
            }
        }

        decor.post(runner)
        decor.postDelayed(runner, 400L)
        Log.i(TAG, "Attached Xiaohongshu top-right search fix")
    }

    private fun hideXhsTopRightSearch(decor: View, cachedRef: WeakReference<View>): WeakReference<View> {
        var homeTab = cachedRef.get()
        if (homeTab == null || !homeTab.isAttachedToWindow) {
            homeTab = findFirstByClassName(decor, XHS_HOME_TAB_CLASS)
        }
        if (homeTab == null) return cachedRef

        val parent = homeTab.parent as? ViewGroup ?: return WeakReference(homeTab)
        val parentWidth = parent.width
        val tabRight = homeTab.right
        if (parentWidth <= 0) return WeakReference(homeTab)

        val rightThreshold = if (tabRight > 0) (tabRight - 24) else (parentWidth * 0.70f).toInt()

        for (i in 0 until parent.childCount) {
            val child = parent.getChildAt(i) ?: continue
            if (child === homeTab) continue
            val cname = child.javaClass.name
            if (cname.contains("Guideline") || cname.contains("Space") || cname.contains("Stub")) continue
            if (child !is TextView && child !is ImageView) continue

            val h = child.height
            val w = child.width
            if (w <= 0 || h !in 20..220) continue
            if (child.top > 360) continue

            if (child.left >= rightThreshold) {
                if (child.visibility != View.GONE) child.visibility = View.GONE
                if (child.alpha != 0f) child.alpha = 0f
                if (child.isClickable) child.isClickable = false
                if (child.isFocusable) child.isFocusable = false
            }
        }
        return WeakReference(homeTab)
    }

    // -------------------------------------------------------------------------
    // Fix 2: Bilibili portrait StoryVideoActivity danmaku bar during comments
    // -------------------------------------------------------------------------
    private fun attachBiliStoryFix(activity: Activity) {
        val decor = activity.window?.decorView ?: return
        if (!attachedBiliStory.add(activity)) return

        val res = activity.resources
        val commentContainerId = res.getIdentifier("story_comment_container", "id", BILI_PKG)
        val danmakuLayerId = res.getIdentifier("story_ctrl_layer_danmaku", "id", BILI_PKG)
        if (commentContainerId == 0 || danmakuLayerId == 0) return

        val loc = IntArray(2)
        var lastCheckMs = 0L

        fun syncDanmakuVisibility() {
            val decorH = decor.height.takeIf { it > 0 } ?: res.displayMetrics.heightPixels
            val commentOpen = isCommentSheetActuallyOpen(decor, commentContainerId, decorH, loc)
            updateAllById(decor, danmakuLayerId) { v ->
                if (commentOpen) {
                    if (v.visibility == View.VISIBLE || v.alpha > 0f) {
                        v.setTag(TAG_HIDDEN_BY_FIX, true)
                        v.visibility = View.INVISIBLE
                        v.alpha = 0f
                    }
                } else {
                    if (v.getTag(TAG_HIDDEN_BY_FIX) == true) {
                        v.setTag(TAG_HIDDEN_BY_FIX, null)
                        v.visibility = View.VISIBLE
                        v.alpha = 1f
                    }
                }
            }
        }

        decor.viewTreeObserver.addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                val now = SystemClock.uptimeMillis()
                if (now - lastCheckMs >= 60L) {
                    lastCheckMs = now
                    try {
                        syncDanmakuVisibility()
                    } catch (_: Throwable) {
                    }
                }
                return true
            }
        })

        decor.viewTreeObserver.addOnGlobalLayoutListener {
            try {
                syncDanmakuVisibility()
            } catch (_: Throwable) {
            }
        }
    }

    // -------------------------------------------------------------------------
    // Fix 3A: Primary Bilibili (User 0) — NEVER show LiquidTab top glass
    // (folded OR unfolded), always preserve native top bar & theme decoration
    // -------------------------------------------------------------------------
    private fun attachBiliPrimaryDisableTopGlass(activity: Activity) {
        val decor = activity.window?.decorView ?: return
        if (!attachedBiliMain.add(activity)) return

        val res = activity.resources
        val topIds = listOf(
            "app_bar", "main_top_layout", "nav_top_bar",
            "top_bar_fixed", "top_bar_collapsible", "tabs_layout",
            "tabs", "avatar_layout", "expand_search", "message"
        ).map { res.getIdentifier(it, "id", BILI_PKG) }.filter { it != 0 }.toIntArray()

        var lastCheckMs = 0L

        fun disableTopGlass() {
            // Hide LiquidTab's top-bar overlay regardless of fold/unfold state
            visitAllByClassName(decor, BILI_TOP_OVERLAY_CLASS) { overlay ->
                if (overlay.visibility != View.GONE) overlay.visibility = View.GONE
                if (overlay.alpha != 0f) overlay.alpha = 0f
            }
            // Restore native Bilibili top bar & theme decoration
            for (id in topIds) {
                updateAllById(decor, id) { v ->
                    if (v.visibility == View.INVISIBLE) v.visibility = View.VISIBLE
                    if (v.visibility == View.VISIBLE) {
                        if (v.alpha < 0.99f) v.alpha = 1f
                        if (v.translationY < -8f) v.translationY = 0f
                    }
                }
            }
        }

        decor.viewTreeObserver.addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                val now = SystemClock.uptimeMillis()
                if (now - lastCheckMs >= 80L) {
                    lastCheckMs = now
                    try {
                        disableTopGlass()
                    } catch (_: Throwable) {
                    }
                }
                return true
            }
        })

        decor.viewTreeObserver.addOnGlobalLayoutListener {
            try {
                disableTopGlass()
            } catch (_: Throwable) {
            }
        }

        decor.post { disableTopGlass() }
        decor.postDelayed({ disableTopGlass() }, 350L)
        Log.i(TAG, "Attached User 0 Bilibili top-glass suppression (native top decor preserved)")
    }

    // -------------------------------------------------------------------------
    // Fix 3B: Dual-App Bilibili (User 999) — ALWAYS have top liquid glass
    // Uses LiquidTab's native BilibiliHomeLayoutHooks$Overlay whenever bound;
    // falls back to lightweight AGSL glass header on unfolded cold-start
    // -------------------------------------------------------------------------
    private fun attachBiliDualKeepTopGlass(activity: Activity) {
        val decor = activity.window?.decorView ?: return
        if (!attachedBiliMain.add(activity)) return

        val res = activity.resources
        val density = res.displayMetrics.density
        val headerCandidateIds = listOf(
            "app_bar", "main_top_layout", "nav_top_bar", "top_bar_fixed", "tabs_layout"
        ).map { res.getIdentifier(it, "id", BILI_PKG) }.filter { it != 0 }.toIntArray()

        var lastCheckMs = 0L

        fun ensureDualTopGlass() {
            var nativeOverlayActive = false
            visitAllByClassName(decor, BILI_TOP_OVERLAY_CLASS) { overlay ->
                if (overlay.visibility == View.VISIBLE && overlay.alpha > 0.05f && overlay.height > 0) {
                    nativeOverlayActive = true
                }
            }

            val isDark = (res.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES

            if (nativeOverlayActive) {
                // LiquidTab's native top liquid glass is active — remove any fallback drawable cleanly
                for (id in headerCandidateIds) {
                    updateAllById(decor, id) { v ->
                        if (v.getTag(TAG_FALLBACK_BG) == true) {
                            v.setTag(TAG_FALLBACK_BG, null)
                            v.background = null
                        }
                    }
                }
                return
            }

            // Unfolded cold-start fallback: apply subtle AGSL liquid glass to the visible top bar
            var styled = false
            for (id in headerCandidateIds) {
                if (styled) break
                updateAllById(decor, id) { v ->
                    if (styled) return@updateAllById
                    if (!v.isShown || v.width <= 0 || v.height <= 0 || v.height > (200f * density).toInt()) return@updateAllById
                    val existing = v.background as? LiquidGlassBarDrawable
                    if (existing != null) {
                        existing.updateTheme(isDark)
                    } else {
                        v.background = LiquidGlassBarDrawable(
                            cornerRadiusPx = 22f * density,
                            insetHPx = 8f * density,
                            insetVPx = 2f * density,
                            isDark = isDark
                        )
                        v.setTag(TAG_FALLBACK_BG, true)
                    }
                    styled = true
                }
            }
        }

        decor.viewTreeObserver.addOnGlobalLayoutListener {
            val now = SystemClock.uptimeMillis()
            if (now - lastCheckMs >= 150L) {
                lastCheckMs = now
                try {
                    ensureDualTopGlass()
                } catch (_: Throwable) {
                }
            }
        }

        decor.post { ensureDualTopGlass() }
        decor.postDelayed({ ensureDualTopGlass() }, 450L)
        Log.i(TAG, "Attached User 999 Bilibili top liquid glass keeper")
    }

    private class LiquidGlassBarDrawable(
        private val cornerRadiusPx: Float,
        private val insetHPx: Float,
        private val insetVPx: Float,
        private var isDark: Boolean
    ) : Drawable() {

        private val shaderPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val fallbackPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2.4f
        }
        private val rect = RectF()
        private var runtimeShader: RuntimeShader? = if (Build.VERSION.SDK_INT >= 33) {
            try {
                RuntimeShader(LIQUID_GLASS_TOP_AGSL)
            } catch (_: Throwable) {
                null
            }
        } else {
            null
        }

        fun updateTheme(dark: Boolean) {
            if (isDark != dark) {
                isDark = dark
                invalidateSelf()
            }
        }

        override fun draw(canvas: Canvas) {
            val b = bounds
            if (b.width() <= 0 || b.height() <= 0) return

            rect.set(
                b.left + insetHPx,
                b.top + insetVPx,
                b.right - insetHPx,
                b.bottom - insetVPx
            )
            val w = rect.width()
            val h = rect.height()
            if (w <= 2f || h <= 2f) return

            val sh = runtimeShader
            if (sh != null && Build.VERSION.SDK_INT >= 33) {
                sh.setFloatUniform("uSize", w, h)
                sh.setFloatUniform("uRadius", cornerRadiusPx)
                sh.setFloatUniform("uDark", if (isDark) 1f else 0f)
                shaderPaint.shader = sh
                canvas.save()
                canvas.translate(rect.left, rect.top)
                canvas.drawRect(0f, 0f, w, h, shaderPaint)
                canvas.restore()
            } else {
                fallbackPaint.color = if (isDark) 0xA81D212B.toInt() else 0xA8F6F8FF.toInt()
                canvas.drawRoundRect(rect, cornerRadiusPx, cornerRadiusPx, fallbackPaint)
                rimPaint.shader = LinearGradient(
                    rect.left, rect.top, rect.right, rect.bottom,
                    if (isDark) intArrayOf(0x99C4F0FF.toInt(), 0x33FFFFFF, 0x77FFD8F4.toInt())
                    else intArrayOf(0xE6FFFFFF.toInt(), 0x55B8ECFF, 0xCCFFE4F7.toInt()),
                    floatArrayOf(0f, 0.5f, 1f),
                    Shader.TileMode.CLAMP
                )
                canvas.drawRoundRect(rect, cornerRadiusPx, cornerRadiusPx, rimPaint)
            }
        }

        override fun setAlpha(alpha: Int) {
            shaderPaint.alpha = alpha
            fallbackPaint.alpha = alpha
            invalidateSelf()
        }

        override fun setColorFilter(colorFilter: ColorFilter?) {
            shaderPaint.colorFilter = colorFilter
            fallbackPaint.colorFilter = colorFilter
            invalidateSelf()
        }

        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    }

    private fun findFirstByClassName(root: View, className: String): View? {
        if (root.javaClass.name == className) return root
        if (root is ViewGroup) {
            for (i in 0 until root.childCount) {
                val found = findFirstByClassName(root.getChildAt(i), className)
                if (found != null) return found
            }
        }
        return null
    }

    private fun visitAllByClassName(root: View, className: String, action: (View) -> Unit) {
        if (root.javaClass.name == className) {
            action(root)
        }
        if (root is ViewGroup) {
            for (i in 0 until root.childCount) {
                visitAllByClassName(root.getChildAt(i), className, action)
            }
        }
    }

    private fun isCommentSheetActuallyOpen(root: View, targetId: Int, decorH: Int, loc: IntArray): Boolean {
        if (root.id == targetId && root is ViewGroup) {
            if (root.isShown && root.width > 0 && root.height > 200 && root.childCount > 0) {
                var hasVisibleChild = false
                for (i in 0 until root.childCount) {
                    val c = root.getChildAt(i)
                    if (c != null && c.isShown && c.height > 150 && c.alpha > 0.05f) {
                        hasVisibleChild = true
                        break
                    }
                }
                if (hasVisibleChild) {
                    root.getLocationOnScreen(loc)
                    if (loc[1] < decorH - 120 && loc[1] + root.height > 200) {
                        return true
                    }
                }
            }
        }
        if (root is ViewGroup) {
            for (i in 0 until root.childCount) {
                if (isCommentSheetActuallyOpen(root.getChildAt(i), targetId, decorH, loc)) {
                    return true
                }
            }
        }
        return false
    }

    private fun updateAllById(root: View, targetId: Int, action: (View) -> Unit) {
        if (root.id == targetId) {
            action(root)
        }
        if (root is ViewGroup) {
            for (i in 0 until root.childCount) {
                updateAllById(root.getChildAt(i), targetId, action)
            }
        }
    }
}
