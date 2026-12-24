package com.findn5.liquidtabfix

import android.app.Activity
import android.content.res.Configuration
import android.graphics.Canvas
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
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.XposedModuleInterface
import java.lang.ref.WeakReference
import java.util.Collections
import java.util.WeakHashMap
import java.util.concurrent.atomic.AtomicBoolean

class LiquidTabFixHook : XposedModule() {

    companion object {
        private const val TAG = "LiquidTabFix"
        private const val XHS_PKG = "com.xingin.xhs"
        private const val XHS_INDEX_ACTIVITY = "com.xingin.xhs.index.v2.IndexActivityV2"
        private const val XHS_HOME_TAB_CLASS = "com.xingin.xhs.homepage.tabbar.view.HomeTabLayout"

        private const val BILI_PKG = "tv.danmaku.bili"
        private const val BILI_MAIN_ACTIVITY = "tv.danmaku.bili.MainActivityV2"
        private const val BILI_STORY_ACTIVITY = "com.bilibili.video.story.StoryVideoActivity"

        private const val AMAP_PKG = "com.autonavi.minimap"
        private const val AMAP_TAB_BAR_CLASS = "com.autonavi.bundle.uitemplate.tab.LiteTabBar"

        private const val GLASS_HOST_CLASS = "io.github.offlineglass.hook.GlassHostLayout"
        private const val BILI_TOP_OVERLAY_CLASS =
            "io.github.offlineglass.hook.adapters.bilibili.BilibiliHomeLayoutHooks\$Overlay"
        private const val BILI_TOP_SESSION_CLASS =
            "io.github.offlineglass.hook.adapters.bilibili.BilibiliHomeLayoutHooks\$Session"

        private const val TAG_HIDDEN_BY_FIX = 0x5F17A801
        private const val TAG_SINGLE_ROW_GLASS = 0x5F17A803

        // High-contrast crystal-rim AGSL overlay for Bilibili User 999 unfolded single-row top bar
        // Clearly visible on both pure-white light mode and dark mode without blocking clicks or text
        private const val SINGLE_ROW_GLASS_AGSL = """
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
                float d = sdRoundedBox(p, halfSize - float2(4.0), r);

                // Soft outer drop shadow so the glass capsule visibly floats on pure white backgrounds
                if (d > 0.0) {
                    float shadow = exp(-d * 0.55) * mix(0.22, 0.40, uDark);
                    return half4(half3(0.08, 0.12, 0.20) * half(shadow), half(shadow));
                }

                float edge = -d;
                float2 n = normalize(p / max(halfSize, float2(1.0)) + float2(0.0001));
                float2 lightDir = normalize(float2(-0.55, -0.83));
                float spec1 = max(dot(n, lightDir), 0.0);
                float spec2 = max(dot(n, -lightDir), 0.0);

                // 1) Crisp dark-tinted glass edge definition (1.8px) for light-mode contrast
                float borderLine = smoothstep(2.6, 0.0, edge);
                // 2) Wide convex liquid-glass bevel band (22px inward)
                float bevelBand = smoothstep(24.0, 2.0, edge) * smoothstep(0.0, 3.5, edge);
                // 3) Top specular glass reflection band
                float vNorm = clamp(fragCoord.y / max(uSize.y, 1.0), 0.0, 1.0);
                float topGloss = smoothstep(0.42, 0.0, vNorm) * mix(0.16, 0.12, uDark);

                // Prismatic chromatic rim: vivid cool ice-blue (top-left) to soft rose-violet (bottom-right)
                half3 lightPrism = mix(half3(0.45, 0.78, 1.00), half3(0.95, 0.62, 0.90), half(spec2));
                half3 darkPrism  = mix(half3(0.68, 0.92, 1.00), half3(1.00, 0.78, 0.96), half(spec2));
                half3 prism = mix(lightPrism, darkPrism, half(uDark));

                // Subtle cool glass body veil (light enough to keep text crisp, strong enough to read as glass)
                half3 bodyTint = mix(half3(0.84, 0.91, 0.99), half3(0.22, 0.30, 0.42), half(uDark));
                float bodyAlpha = mix(0.14, 0.16, uDark) + topGloss;

                // Outer edge contrast stroke (subtle steel-blue in light mode, crisp bright white in dark mode)
                half3 strokeRgb = mix(half3(0.55, 0.66, 0.80), half3(0.92, 0.96, 1.00), half(uDark));
                float strokeAlpha = borderLine * mix(0.52, 0.65, uDark);

                float bevelAlpha = bevelBand * (0.28 + 0.45 * pow(spec1, 1.5) + 0.35 * pow(spec2, 1.8));
                float totalAlpha = clamp(bodyAlpha + bevelAlpha * 0.55 + strokeAlpha, 0.0, 0.78);

                half3 rgb = mix(bodyTint, prism, half(clamp(bevelAlpha * 1.1, 0.0, 1.0)));
                rgb = mix(rgb, strokeRgb, half(borderLine * 0.7));
                return half4(rgb * half(totalAlpha), half(totalAlpha));
            }
        """
    }

    private val attachedXhs = Collections.newSetFromMap(WeakHashMap<Activity, Boolean>())
    private val attachedBiliStory = Collections.newSetFromMap(WeakHashMap<Activity, Boolean>())
    private val attachedFoldResize = Collections.newSetFromMap(WeakHashMap<Activity, Boolean>())
    private val attachedDualTopAdapter = Collections.newSetFromMap(WeakHashMap<Activity, Boolean>())

    private val biliSessionHooked = AtomicBoolean(false)
    private val biliOverlayTouchShielded = AtomicBoolean(false)
    private val glassRefWidthHooked = AtomicBoolean(false)

    private fun logInfo(msg: String) {
        try {
            log(Log.INFO, TAG, msg)
        } catch (_: Throwable) {
            Log.i(TAG, msg)
        }
    }

    override fun onPackageReady(param: XposedModuleInterface.PackageReadyParam) {
        val pkg = param.packageName
        if (pkg != XHS_PKG && pkg != BILI_PKG && pkg != AMAP_PKG) return
        if (!param.isFirstPackage) return

        val userId = Process.myUid() / 100000
        val isPrimaryUser = (userId == 0)
        val isDualUser = (userId == 999)

        try {
            // 1. Synchronous catch on View.onAttachedToWindow
            val onAttached = View::class.java.getDeclaredMethod("onAttachedToWindow")
            hook(onAttached)
                .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                .intercept { chain ->
                    val v = chain.thisObject as? View
                    if (v != null) {
                        val cname = v.javaClass.name
                        if (pkg == BILI_PKG && cname == BILI_TOP_OVERLAY_CLASS) {
                            if (isPrimaryUser) {
                                disableBiliTopOverlayAndSession(v)
                            } else if (isDualUser) {
                                shieldDualOverlayTouch(v)
                            }
                        } else if (cname == GLASS_HOST_CLASS) {
                            hookGlassHostRefWidth(v, pkg)
                        }
                    }
                    chain.proceed()
                }

            // 2. Hook Activity.onResume
            val onResume = Activity::class.java.getDeclaredMethod("onResume")
            hook(onResume)
                .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                .intercept { chain ->
                    val res = chain.proceed()
                    val act = chain.thisObject as? Activity
                    if (act != null) {
                        val clsName = act.javaClass.name
                        if (pkg == AMAP_PKG || clsName == BILI_MAIN_ACTIVITY || clsName == XHS_INDEX_ACTIVITY) {
                            attachFoldResizeWatcher(act, pkg)
                        }
                        if (pkg == XHS_PKG && clsName == XHS_INDEX_ACTIVITY) {
                            attachXhsFix(act)
                        } else if (pkg == BILI_PKG && clsName == BILI_STORY_ACTIVITY) {
                            attachBiliStoryFix(act)
                        } else if (pkg == BILI_PKG && clsName == BILI_MAIN_ACTIVITY && isDualUser) {
                            attachBiliDualSingleRowTopGlass(act)
                        }
                    }
                    res
                }

            logInfo("Loaded v1.0.9 for $pkg (userId=$userId)")
        } catch (t: Throwable) {
            logInfo("Failed to hook $pkg: ${t.message}")
        }
    }

    // -------------------------------------------------------------------------
    // Fix A: Clamp GlassHostLayout reference width (fixes Bili fold resize & Amap stretch)
    // -------------------------------------------------------------------------
    private fun hookGlassHostRefWidth(host: View, pkg: String) {
        if (!glassRefWidthHooked.compareAndSet(false, true)) return
        try {
            val m = host.javaClass.getDeclaredMethod("getBottomBarReferenceWidth\$app")
            hook(m)
                .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                .intercept { chain ->
                    val orig = (chain.proceed() as? Int) ?: 0
                    val target = chain.thisObject as? View
                    val root = target?.rootView
                    val rootW = root?.width ?: 0
                    var limitW = rootW
                    if (pkg == AMAP_PKG && root != null) {
                        val tabW = findAmapNativeTabWidth(root)
                        if (tabW > 300) {
                            limitW = if (limitW > 0) minOf(limitW, tabW) else tabW
                        }
                    }
                    if (limitW > 0 && (orig <= 0 || orig > limitW)) {
                        limitW
                    } else {
                        orig
                    }
                }
            logInfo("Hooked GlassHostLayout.getBottomBarReferenceWidth\$app for $pkg")
        } catch (t: Throwable) {
            glassRefWidthHooked.set(false)
            logInfo("Failed to hook getBottomBarReferenceWidth\$app: ${t.message}")
        }
    }

    private data class AmapTabRect(val left: Int, val width: Int)

    private fun findAmapNativeTabRect(root: View): AmapTabRect? {
        val tabBar = findFirstByClassName(root, AMAP_TAB_BAR_CLASS) ?: return null
        if (tabBar.width <= 0) return null
        val rootLoc = IntArray(2)
        val childLoc = IntArray(2)
        root.getLocationInWindow(rootLoc)

        if (tabBar is ViewGroup && tabBar.childCount > 0) {
            var bestView: View? = null
            for (i in 0 until tabBar.childCount) {
                val c = tabBar.getChildAt(i)
                if (c != null && c.width in 400..1200 && (bestView == null || c.width > bestView.width)) {
                    bestView = c
                }
            }
            if (bestView != null) {
                bestView.getLocationInWindow(childLoc)
                return AmapTabRect((childLoc[0] - rootLoc[0]).coerceAtLeast(0), bestView.width)
            }
        }
        tabBar.getLocationInWindow(childLoc)
        return AmapTabRect((childLoc[0] - rootLoc[0]).coerceAtLeast(0), tabBar.width)
    }

    private fun findAmapNativeTabWidth(root: View): Int = findAmapNativeTabRect(root)?.width ?: 0

    private fun attachFoldResizeWatcher(activity: Activity, pkg: String) {
        val decor = activity.window?.decorView ?: return
        if (!attachedFoldResize.add(activity)) {
            decor.post { refreshBottomGlassWidth(decor, pkg) }
            return
        }

        var lastDecorW = decor.width
        decor.addOnLayoutChangeListener { v, left, _, right, _, _, _, _, _ ->
            val newW = right - left
            if (newW > 0 && newW != lastDecorW) {
                lastDecorW = newW
                v.post { refreshBottomGlassWidth(v, pkg) }
                v.postDelayed({ refreshBottomGlassWidth(v, pkg) }, 220L)
                v.postDelayed({ refreshBottomGlassWidth(v, pkg) }, 600L)
            }
        }

        // For Amap, also guard against the delayed post-install stretch (~350ms after launch)
        if (pkg == AMAP_PKG) {
            var lastAmapCheckMs = 0L
            decor.viewTreeObserver.addOnGlobalLayoutListener {
                val now = SystemClock.uptimeMillis()
                if (now - lastAmapCheckMs >= 160L) {
                    lastAmapCheckMs = now
                    try {
                        clampAmapGlassIfStretched(decor)
                    } catch (_: Throwable) {
                    }
                }
            }
            decor.postDelayed({ clampAmapGlassIfStretched(decor) }, 450L)
            decor.postDelayed({ clampAmapGlassIfStretched(decor) }, 1100L)
        } else {
            decor.post { refreshBottomGlassWidth(decor, pkg) }
        }
    }

    private fun clampAmapGlassIfStretched(decor: View) {
        val decorW = decor.width
        val decorH = decor.height
        if (decorW <= 0 || decorH <= 0) return

        val density = decor.resources.displayMetrics.density
        val sidePad = (14f * density).toInt()
        val nativeRect = findAmapNativeTabRect(decor)
        val isUnfolded = decorW >= 1600

        // Keep native LiteTabBar invisible (alpha=0) so its corners never clip/peek behind glass pill
        val tabBar = findFirstByClassName(decor, AMAP_TAB_BAR_CLASS)
        if (tabBar != null && tabBar.alpha > 0.01f) {
            tabBar.alpha = 0f
        }

        val targetW = if (nativeRect != null && nativeRect.width > 300) {
            minOf(nativeRect.width, (decorW - sidePad * 2).coerceAtLeast(240))
        } else {
            (decorW - sidePad * 2).coerceAtLeast(240)
        }

        visitAllByClassName(decor, GLASS_HOST_CLASS) { host ->
            if (host.top < decorH / 2 && host.bottom < decorH / 2) return@visitAllByClassName
            val lp = host.layoutParams ?: return@visitAllByClassName

            if (isUnfolded && nativeRect != null && nativeRect.width < decorW - 200) {
                // Unfolded Amap: align strictly with native left-side pill (do NOT center!)
                val desiredLeft = nativeRect.left.coerceIn(0, (decorW - targetW).coerceAtLeast(0))
                val needFix = (lp.width != targetW) ||
                    (lp is FrameLayout.LayoutParams && (lp.gravity != (Gravity.BOTTOM or Gravity.START) || lp.leftMargin != desiredLeft))
                if (needFix) {
                    lp.width = targetW
                    if (lp is FrameLayout.LayoutParams) {
                        lp.gravity = Gravity.BOTTOM or Gravity.START
                        lp.leftMargin = desiredLeft
                        lp.rightMargin = 0
                    } else if (lp is ViewGroup.MarginLayoutParams) {
                        lp.leftMargin = desiredLeft
                        lp.rightMargin = 0
                    }
                    host.layoutParams = lp
                    if (host.translationX != 0f) host.translationX = 0f
                    host.requestLayout()
                }
            } else {
                // Folded outer screen: fit cleanly inside outer screen width without clipping
                val needFix = (lp.width > targetW + 12) || (host.width > targetW + 12) || (host.left < 0) || (host.right > decorW)
                if (needFix) {
                    lp.width = targetW
                    if (lp is FrameLayout.LayoutParams) {
                        lp.gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                        lp.leftMargin = 0
                        lp.rightMargin = 0
                    }
                    host.layoutParams = lp
                    if (host.translationX != 0f) host.translationX = 0f
                    host.requestLayout()
                }
            }
        }
    }

    private fun refreshBottomGlassWidth(decor: View, pkg: String) {
        val decorW = decor.width
        val decorH = decor.height
        if (decorW <= 0 || decorH <= 0) return

        val density = decor.resources.displayMetrics.density
        val sidePad = (14f * density).toInt()
        val amapCap = if (pkg == AMAP_PKG) findAmapNativeTabWidth(decor) else 0
        val maxAllowedW = if (amapCap > 300) {
            minOf(amapCap, (decorW - sidePad * 2).coerceAtLeast(240))
        } else {
            (decorW - sidePad * 2).coerceAtLeast(240)
        }

        visitAllByClassName(decor, GLASS_HOST_CLASS) { host ->
            if (host.top < decorH / 2 && host.bottom < decorH / 2) return@visitAllByClassName

            val lp = host.layoutParams
            if (lp != null && (lp.width > maxAllowedW || host.width > maxAllowedW || host.left < 0 || host.right > decorW)) {
                lp.width = maxAllowedW
                if (lp is FrameLayout.LayoutParams) {
                    lp.gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                    lp.leftMargin = 0
                    lp.rightMargin = 0
                } else if (lp is ViewGroup.MarginLayoutParams) {
                    lp.leftMargin = sidePad
                    lp.rightMargin = sidePad
                }
                host.layoutParams = lp
                if (host.translationX != 0f) host.translationX = 0f
            }

            try {
                val m = host.javaClass.getDeclaredMethod("updateHostLayoutForConfig")
                m.isAccessible = true
                m.invoke(host)
            } catch (_: Throwable) {
            }

            val lpAfter = host.layoutParams
            if (lpAfter != null && lpAfter.width > maxAllowedW) {
                lpAfter.width = maxAllowedW
                host.layoutParams = lpAfter
            }
            host.requestLayout()
        }
    }

    // -------------------------------------------------------------------------
    // Fix B: Dual-App Bilibili (User 999) — Folded: native LiquidTab top glass;
    // Unfolded: hide stale crashing Overlay + apply crisp AGSL liquid-glass
    // foreground rim to the unfolded single-row top bar (`top_bar_fixed` / `app_bar`)
    // -------------------------------------------------------------------------
    private fun shieldDualOverlayTouch(overlay: View) {
        if (!biliOverlayTouchShielded.compareAndSet(false, true)) return
        try {
            val m = ViewGroup::class.java.getDeclaredMethod("dispatchTouchEvent", MotionEvent::class.java)
            hook(m)
                .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                .intercept { chain ->
                    val target = chain.thisObject
                    if (target != null && target.javaClass.name == BILI_TOP_OVERLAY_CLASS) {
                        try {
                            chain.proceed()
                        } catch (e: IllegalStateException) {
                            logInfo("Caught stale Compose tap crash on User 999 top overlay: ${e.message}")
                            false
                        }
                    } else {
                        chain.proceed()
                    }
                }
            logInfo("Installed User 999 top-overlay crash shield")
        } catch (t: Throwable) {
            biliOverlayTouchShielded.set(false)
            logInfo("Failed to install touch shield: ${t.message}")
        }
    }

    private fun attachBiliDualSingleRowTopGlass(activity: Activity) {
        val decor = activity.window?.decorView ?: return
        if (!attachedDualTopAdapter.add(activity)) {
            decor.post { syncDualBiliTopBarMode(activity, decor) }
            return
        }

        var lastCheckMs = 0L
        decor.viewTreeObserver.addOnGlobalLayoutListener {
            val now = SystemClock.uptimeMillis()
            if (now - lastCheckMs >= 140L) {
                lastCheckMs = now
                try {
                    syncDualBiliTopBarMode(activity, decor)
                } catch (_: Throwable) {
                }
            }
        }
        decor.addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
            v.post { syncDualBiliTopBarMode(activity, v) }
            v.postDelayed({ syncDualBiliTopBarMode(activity, v) }, 220L)
        }
        decor.post { syncDualBiliTopBarMode(activity, decor) }
        decor.postDelayed({ syncDualBiliTopBarMode(activity, decor) }, 450L)
    }

    private fun syncDualBiliTopBarMode(activity: Activity, decor: View) {
        val decorW = decor.width
        if (decorW <= 0) return

        val res = activity.resources
        val density = res.displayMetrics.density
        val isUnfoldedLarge = decorW >= 1600
        val isDark = (res.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES

        val topFixedId = res.getIdentifier("top_bar_fixed", "id", BILI_PKG)
        val appBarId = res.getIdentifier("app_bar", "id", BILI_PKG)
        val targetId = if (topFixedId != 0) topFixedId else appBarId

        if (isUnfoldedLarge) {
            // 1. Hide LiquidTab's stale phone-mode Overlay on unfolded screen (prevents Compose detach crash)
            visitAllByClassName(decor, BILI_TOP_OVERLAY_CLASS) { overlay ->
                if (overlay.visibility != View.GONE) {
                    overlay.setTag(TAG_HIDDEN_BY_FIX, true)
                    overlay.visibility = View.GONE
                    overlay.alpha = 0f
                }
            }
            // 2. Apply non-intercepting AGSL Liquid Glass foreground rim to the single-row top bar
            if (targetId != 0) {
                updateAllById(decor, targetId) { bar ->
                    if (!bar.isShown || bar.width <= 0 || bar.height <= 0) return@updateAllById
                    val existing = bar.foreground as? SingleRowGlassForegroundDrawable
                    if (existing != null) {
                        existing.updateTheme(isDark)
                    } else {
                        bar.foreground = SingleRowGlassForegroundDrawable(
                            cornerRadiusPx = 26f * density,
                            insetHPx = 12f * density,
                            insetVPx = 4f * density,
                            isDark = isDark
                        )
                        bar.setTag(TAG_SINGLE_ROW_GLASS, true)
                        logInfo("Applied unfolded single-row AGSL liquid glass to ${bar.javaClass.simpleName} (${bar.width}x${bar.height})")
                    }
                }
            }
        } else {
            // Folded outer screen: remove single-row foreground & restore LiquidTab's native phone top glass
            if (targetId != 0) {
                updateAllById(decor, targetId) { bar ->
                    if (bar.getTag(TAG_SINGLE_ROW_GLASS) == true) {
                        bar.setTag(TAG_SINGLE_ROW_GLASS, null)
                        bar.foreground = null
                    }
                }
            }
            visitAllByClassName(decor, BILI_TOP_OVERLAY_CLASS) { overlay ->
                if (overlay.getTag(TAG_HIDDEN_BY_FIX) == true) {
                    overlay.setTag(TAG_HIDDEN_BY_FIX, null)
                    overlay.visibility = View.VISIBLE
                    overlay.alpha = 1f
                }
            }
        }
    }

    private class SingleRowGlassForegroundDrawable(
        private val cornerRadiusPx: Float,
        private val insetHPx: Float,
        private val insetVPx: Float,
        private var isDark: Boolean
    ) : Drawable() {

        private val shaderPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 3.0f
        }
        private val rect = RectF()
        private var runtimeShader: RuntimeShader? = if (Build.VERSION.SDK_INT >= 33) {
            try {
                RuntimeShader(SINGLE_ROW_GLASS_AGSL)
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
            if (w <= 4f || h <= 4f) return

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
                rimPaint.shader = LinearGradient(
                    rect.left, rect.top, rect.right, rect.bottom,
                    intArrayOf(0xCCB8F0FF.toInt(), 0x44FFFFFF, 0xBBFFD6F2.toInt()),
                    floatArrayOf(0f, 0.5f, 1f),
                    Shader.TileMode.CLAMP
                )
                canvas.drawRoundRect(rect, cornerRadiusPx, cornerRadiusPx, rimPaint)
            }
        }

        override fun setAlpha(alpha: Int) {
            shaderPaint.alpha = alpha
            rimPaint.alpha = alpha
            invalidateSelf()
        }

        override fun setColorFilter(colorFilter: ColorFilter?) {
            shaderPaint.colorFilter = colorFilter
            rimPaint.colorFilter = colorFilter
            invalidateSelf()
        }

        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    }

    // -------------------------------------------------------------------------
    // Fix C: Primary Bilibili (User 0) — disable LiquidTab top-bar overlay & Session
    // -------------------------------------------------------------------------
    private fun disableBiliTopOverlayAndSession(overlay: View) {
        if (overlay.visibility != View.GONE) overlay.visibility = View.GONE
        if (overlay.alpha != 0f) overlay.alpha = 0f

        if (biliSessionHooked.compareAndSet(false, true)) {
            try {
                val cl = overlay.javaClass.classLoader ?: return
                val sessionCls = Class.forName(BILI_TOP_SESSION_CLASS, false, cl)
                var hookedCount = 0
                for (m in sessionCls.declaredMethods) {
                    if (m.name == "suppress" || m.name == "update" || m.name == "bind") {
                        hook(m)
                            .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                            .intercept {
                                if (m.returnType == Boolean::class.javaPrimitiveType) false else null
                            }
                        hookedCount++
                    }
                }
                logInfo("Short-circuited $hookedCount methods on BilibiliHomeLayoutHooks\$Session (User 0)")
            } catch (t: Throwable) {
                biliSessionHooked.set(false)
                logInfo("Failed to hook Session: ${t.message}")
            }
        }
    }

    // -------------------------------------------------------------------------
    // Fix D: Xiaohongshu top-right native search pill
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
    // Fix E: Bilibili portrait StoryVideoActivity danmaku bar during comments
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
