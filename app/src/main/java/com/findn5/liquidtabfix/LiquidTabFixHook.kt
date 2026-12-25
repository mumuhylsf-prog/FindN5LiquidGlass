package com.findn5.liquidtabfix

import android.app.Activity
import android.content.res.Configuration
import android.graphics.BlendMode
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.Process
import android.os.SystemClock
import android.util.Log
import android.view.Gravity
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.ViewTreeObserver
import android.view.WindowInsets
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
        private const val BILI_STORY_TRANSPARENT_ACTIVITY =
            "com.bilibili.video.story.StoryTransparentActivity"

        private const val AMAP_PKG = "com.autonavi.minimap"
        private const val AMAP_LITE_TAB_BAR_CLASS = "com.autonavi.bundle.uitemplate.tab.LiteTabBar"
        private const val BOTTOM_EDGE_BLUR_CLASS = "io.github.offlineglass.hook.glasmio.BottomEdgeBlur"

        private const val GLASS_HOST_CLASS = "io.github.offlineglass.hook.GlassHostLayout"
        private const val BILI_NAV_STATE_CLASS =
            "io.github.offlineglass.hook.adapters.bilibili.BilibiliNavigationState"
        private const val BILI_TOP_OVERLAY_CLASS =
            "io.github.offlineglass.hook.adapters.bilibili.BilibiliHomeLayoutHooks\$Overlay"
        private const val BILI_TOP_SESSION_CLASS =
            "io.github.offlineglass.hook.adapters.bilibili.BilibiliHomeLayoutHooks\$Session"

        private const val TAG_HIDDEN_BY_FIX = 0x5F17A801
        private const val TAG_SINGLE_ROW_GLASS = 0x5F17A803
        private const val TAG_BACKDROP_VIEW = 0x5F17A804
        private const val TAG_ORIG_TOP_MARGIN = 0x5F17A805
        private const val TAG_ORIG_TOP_PAD = 0x5F17A806

        private const val UNFOLDED_REFRACT_AGSL = """
            uniform shader content;
            uniform float2 uSize;
            uniform float uRadius;
            uniform float uDark;

            float sdRoundedBox(float2 p, float2 b, float r) {
                float2 q = abs(p) - b + float2(r);
                return min(max(q.x, q.y), 0.0) + length(max(q, 0.0)) - r;
            }

            half4 main(float2 fragCoord) {
                float2 halfSize = uSize * 0.5;
                float2 p = fragCoord - halfSize;
                float r = min(uRadius, min(halfSize.x, halfSize.y) - 1.0);
                float d = sdRoundedBox(p, halfSize, r);
                if (d > 0.5) return half4(0.0);

                // Edge refraction + subtle chromatic dispersion near the bevel
                float bevelW = min(26.0, halfSize.y * 0.65);
                float edgeT = clamp(1.0 - (-d) / max(bevelW, 1.0), 0.0, 1.0);
                float rimCurve = edgeT * edgeT * (3.0 - 2.0 * edgeT);
                float2 dir = normalize(p / max(halfSize, float2(1.0)) + float2(1e-4));
                float refractPx = rimCurve * 14.0;
                float dispPx = rimCurve * 3.2;

                half4 cR = content.eval(clamp(fragCoord - dir * (refractPx + dispPx), float2(1.0), uSize - float2(1.0)));
                half4 cG = content.eval(clamp(fragCoord - dir * refractPx,            float2(1.0), uSize - float2(1.0)));
                half4 cB = content.eval(clamp(fragCoord - dir * (refractPx - dispPx), float2(1.0), uSize - float2(1.0)));
                half3 refracted = half3(cR.r, cG.g, cB.b);

                // Frosted liquid glass body tint
                half3 tint = mix(half3(0.96, 0.97, 0.99), half3(0.11, 0.13, 0.17), half(uDark));
                half tintAmt = mix(half(0.42), half(0.48), half(uDark));
                half3 col = mix(refracted, tint, tintAmt);

                // Top-left & bottom-right liquid specular highlight along the curved rim
                float2 n = normalize(p + float2(1e-4));
                float topLight = clamp(-n.y * 0.75 - n.x * 0.35 + 0.45, 0.0, 1.0);
                float botLight = clamp( n.y * 0.65 + n.x * 0.25 + 0.20, 0.0, 1.0);
                float spec = rimCurve * (topLight * 0.55 + botLight * 0.25);
                half3 specCol = mix(half3(1.0, 1.0, 1.0), half3(0.84, 0.92, 1.0), half(uDark));
                col = mix(col, specCol, half(clamp(spec, 0.0, 0.68)));

                // Crisp 1.5px glass rim hairline
                float hairline = smoothstep(-2.4, -0.4, d) * (1.0 - smoothstep(-0.4, 0.6, d));
                col = mix(col, specCol, half(hairline * mix(0.80, 0.55, uDark)));

                float aa = 1.0 - smoothstep(-0.6, 0.6, d);
                return half4(col * half(aa), half(aa));
            }
        """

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

                if (d > 0.0) {
                    float shadow = exp(-d * 0.55) * mix(0.22, 0.40, uDark);
                    return half4(half3(0.08, 0.12, 0.20) * half(shadow), half(shadow));
                }

                float edge = -d;
                float2 n = normalize(p / max(halfSize, float2(1.0)) + float2(0.0001));
                float2 lightDir = normalize(float2(-0.55, -0.83));
                float spec1 = max(dot(n, lightDir), 0.0);
                float spec2 = max(dot(n, -lightDir), 0.0);

                float borderLine = smoothstep(2.6, 0.0, edge);
                float bevelBand = smoothstep(24.0, 2.0, edge) * smoothstep(0.0, 3.5, edge);
                float vNorm = clamp(fragCoord.y / max(uSize.y, 1.0), 0.0, 1.0);
                float topGloss = smoothstep(0.42, 0.0, vNorm) * mix(0.16, 0.12, uDark);

                half3 lightPrism = mix(half3(0.45, 0.78, 1.00), half3(0.95, 0.62, 0.90), half(spec2));
                half3 darkPrism  = mix(half3(0.68, 0.92, 1.00), half3(1.00, 0.78, 0.96), half(spec2));
                half3 prism = mix(lightPrism, darkPrism, half(uDark));

                half3 bodyTint = mix(half3(0.84, 0.91, 0.99), half3(0.22, 0.30, 0.42), half(uDark));
                float bodyAlpha = mix(0.14, 0.16, uDark) + topGloss;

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
    private val attachedDualTopAdapter = Collections.newSetFromMap(WeakHashMap<Activity, Boolean>())

    private val biliSessionHooked = AtomicBoolean(false)
    private val biliDualBridgeHooked = AtomicBoolean(false)
    private val biliOverlayTouchShielded = AtomicBoolean(false)
    private val biliNavStateHooked = AtomicBoolean(false)
    private val biliNativeTabHooked = AtomicBoolean(false)
    @Volatile
    private var latestBiliTabClickLambda: WeakReference<Any>? = null
    @Volatile
    private var lastBiliTabIndex: Int = 0

    private fun logInfo(msg: String) {
        try {
            log(Log.INFO, TAG, msg)
        } catch (_: Throwable) {
            Log.i(TAG, msg)
        }
    }

    override fun onPackageReady(param: XposedModuleInterface.PackageReadyParam) {
        val pkg = param.packageName
        if (!param.isFirstPackage) return
        if (pkg != XHS_PKG && pkg != BILI_PKG && pkg != AMAP_PKG) return

        val userId = Process.myUid() / 100000
        val isPrimaryUser = (userId == 0)
        val isDualUser = (userId == 999)

        try {
            // 0. Hook Bilibili 9.24.0 native Compose bottom-tab click lambda (w8l)
            if (pkg == BILI_PKG) {
                hookBiliNativeTabLambda(param.classLoader)
            }

            // 1. Synchronous catch on View.onAttachedToWindow for Bilibili Overlay & GlassHostLayout, and Amap GlassHostLayout
            if (pkg == BILI_PKG || pkg == AMAP_PKG) {
                val onAttached = View::class.java.getDeclaredMethod("onAttachedToWindow")
                hook(onAttached)
                    .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept { chain ->
                        val v = chain.thisObject as? View
                        if (v != null) {
                            val cname = v.javaClass.name
                            if (pkg == BILI_PKG) {
                                if (cname == BILI_TOP_OVERLAY_CLASS) {
                                    if (isPrimaryUser) {
                                        disableBiliTopOverlayAndSession(v)
                                    } else if (isDualUser) {
                                        shieldDualOverlayTouch(v)
                                        hookDualBiliSessionSingleRowBridge(v)
                                    }
                                } else if (cname == GLASS_HOST_CLASS) {
                                    hookBiliNavStateSelection(v)
                                }
                            } else if (pkg == AMAP_PKG && cname == GLASS_HOST_CLASS) {
                                attachAmapGlassClipFix(v)
                            }
                        }
                        chain.proceed()
                    }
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
                        if (pkg == XHS_PKG && clsName == XHS_INDEX_ACTIVITY) {
                            attachXhsFix(act)
                        } else if (pkg == BILI_PKG &&
                            (clsName == BILI_STORY_ACTIVITY ||
                                clsName == BILI_STORY_TRANSPARENT_ACTIVITY ||
                                clsName.startsWith("com.bilibili.video.story."))
                        ) {
                            attachBiliStoryFix(act)
                        } else if (pkg == BILI_PKG && clsName == BILI_MAIN_ACTIVITY) {
                            ensureBiliGlassHooks(act, isPrimaryUser, isDualUser)
                        } else if (pkg == AMAP_PKG) {
                            ensureAmapGlassClipFix(act)
                        }
                    }
                    res
                }

            logInfo("Loaded v1.0.25 for $pkg (userId=$userId)")
        } catch (t: Throwable) {
            logInfo("Failed to hook $pkg: ${t.message}")
        }
    }

    // Hook Bilibili 9.24.0's BottomTabComponent onTabClick lambda (w8l):
    //   w8l.<init>(tabs: List, garbUi: a9l, selectedIndex: Int, component: BottomTabComponent)
    // Capturing this gives us BOTH:
    //   1) Bilibili's TRUE live selectedIndex (even after system Back)
    //   2) Direct native tab switch via w8l.invoke(Integer.valueOf(index)) -> HomeFrameViewModel.F1(t8l(index))
    private fun hookBiliNativeTabLambda(appClassLoader: ClassLoader) {
        if (!biliNativeTabHooked.compareAndSet(false, true)) return
        try {
            val lambdaCls = Class.forName("w8l", false, appClassLoader)
            val ctor = lambdaCls.declaredConstructors.firstOrNull { c ->
                c.parameterTypes.size == 4 &&
                    c.parameterTypes[2] == Int::class.javaPrimitiveType &&
                    c.parameterTypes[3].name == "tv.danmaku.bili.home.components.bottomtab.BottomTabComponent"
            }
            if (ctor == null) {
                logInfo("Bili native tab lambda w8l ctor signature mismatch")
                return
            }
            hook(ctor)
                .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                .intercept { chain ->
                    val res = chain.proceed()
                    val inst = chain.thisObject
                    if (inst != null) {
                        latestBiliTabClickLambda = WeakReference(inst)
                        val sel = (chain.getArg(2) as? Int) ?: -1
                        if (sel in 0..4) {
                            lastBiliTabIndex = sel
                        }
                    }
                    res
                }
            logInfo("Hooked Bilibili native tab lambda w8l.<init> (v1.0.17)")
        } catch (t: Throwable) {
            logInfo("Failed to hook Bilibili w8l: ${t.javaClass.simpleName}: ${t.message}")
        }
    }

    private fun invokeBiliNativeTabClick(index: Int): Boolean {
        val lambda = latestBiliTabClickLambda?.get() ?: return false
        return try {
            val invokeMethod = lambda.javaClass.getMethod("invoke", Any::class.java)
            invokeMethod.invoke(lambda, Integer.valueOf(index))
            logInfo("Bili native w8l.invoke($index) OK")
            true
        } catch (t: Throwable) {
            logInfo("Bili native w8l.invoke($index) failed: ${t.javaClass.simpleName}: ${t.message}")
            false
        }
    }

    // -------------------------------------------------------------------------
    // Amap (com.autonavi.minimap): Clip GlassHostLayout to its own rounded pill
    // outline (without altering layoutParams.width) to eliminate right-edge
    // overflow/refraction ghosting on foldable outer & inner screens, and ensure
    // hidden native LiteTabBar stays at alpha=0f.
    // -------------------------------------------------------------------------
    private val clippedAmapHosts = Collections.newSetFromMap(WeakHashMap<View, Boolean>())

    private fun ensureAmapGlassClipFix(activity: Activity) {
        val decor = activity.window?.decorView ?: return
        val scan = Runnable {
            try {
                visitAllByClassName(decor, GLASS_HOST_CLASS) { host ->
                    attachAmapGlassClipFix(host)
                }
            } catch (_: Throwable) {
            }
        }
        decor.post(scan)
        decor.postDelayed(scan, 600L)
        decor.postDelayed(scan, 1800L)
    }

    private fun attachAmapGlassClipFix(host: View) {
        if (!clippedAmapHosts.add(host)) return
        val applyClip = Runnable {
            try {
                val root = host.rootView ?: return@Runnable
                val rootW = root.width
                if (rootW <= 0) return@Runnable

                // Find native LiteTabBar & ensure its alpha stays 0 when GlassHostLayout is visible
                var liteBar: View? = null
                visitAllByClassName(root, AMAP_LITE_TAB_BAR_CLASS) { lite ->
                    liteBar = lite
                    if (host.isShown && host.alpha > 0.5f && lite.alpha > 0f) {
                        lite.alpha = 0f
                    }
                }

                // Sync GlassHostLayout width & horizontal alignment with LiteTabBar across fold/unfold
                val lite = liteBar
                val lp = host.layoutParams
                if (lite != null && lite.width > 300 && lp is android.widget.FrameLayout.LayoutParams) {
                    val isUnfolded = rootW >= 1600
                    val targetW: Int
                    val targetLeftMargin: Int
                    val targetGravity: Int
                    if (isUnfolded && lite.width < rootW - 300) {
                        // Unfolded split card: left-align GlassHostLayout inside LiteTabBar's card bounds
                        val inset = 22
                        targetW = (lite.width - inset * 2).coerceAtLeast(400)
                        targetLeftMargin = (lite.left + inset).coerceAtLeast(0)
                        targetGravity = Gravity.BOTTOM or Gravity.START
                    } else {
                        // Folded outer screen: restore symmetric centered pill
                        val outerInset = ((rootW - 1010) / 2).coerceIn(48, 80)
                        targetW = (rootW - outerInset * 2).coerceAtLeast(400)
                        targetLeftMargin = 0
                        targetGravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                    }
                    if (lp.width != targetW || lp.leftMargin != targetLeftMargin || lp.gravity != targetGravity) {
                        lp.width = targetW
                        lp.leftMargin = targetLeftMargin
                        lp.rightMargin = 0
                        lp.gravity = targetGravity
                        host.layoutParams = lp
                        host.requestLayout()
                    }

                    // Also clamp BottomEdgeBlur to the left card width when unfolded so it never blurs right-side map buttons!
                    visitAllByClassName(root, BOTTOM_EDGE_BLUR_CLASS) { edgeBlur ->
                        val blp = edgeBlur.layoutParams
                        if (blp is android.widget.FrameLayout.LayoutParams) {
                            val wantBlurW = if (isUnfolded && lite.width < rootW - 300) {
                                (lite.right + 16).coerceAtLeast(targetW + targetLeftMargin)
                            } else {
                                ViewGroup.LayoutParams.MATCH_PARENT
                            }
                            val wantBlurGravity = Gravity.BOTTOM or Gravity.START
                            if (blp.width != wantBlurW || blp.gravity != wantBlurGravity || blp.leftMargin != 0) {
                                blp.width = wantBlurW
                                blp.leftMargin = 0
                                blp.rightMargin = 0
                                blp.gravity = wantBlurGravity
                                edgeBlur.layoutParams = blp
                                edgeBlur.requestLayout()
                            }
                        }
                    }
                }

                if (host.width <= 0 || host.height <= 0) return@Runnable
                host.outlineProvider = object : ViewOutlineProvider() {
                    override fun getOutline(view: View, outline: Outline) {
                        val w = view.width
                        val h = view.height
                        if (w > 0 && h > 0) {
                            outline.setRoundRect(0, 0, w, h, h * 0.5f)
                        }
                    }
                }
                host.clipToOutline = true
                if (host is ViewGroup) {
                    host.clipChildren = true
                    host.clipToPadding = false
                }
                val liteInfo = lite?.let {
                    "${it.left},${it.top}-${it.right},${it.bottom} a=${it.alpha}"
                } ?: "none"
                logInfo(
                    "Amap GlassHostLayout synced [${host.left},${host.top}-${host.right},${host.bottom}] " +
                        "w=${host.width} h=${host.height} rootW=$rootW lite=[$liteInfo]"
                )
            } catch (t: Throwable) {
                logInfo("Amap clip/width fix error: ${t.message}")
            }
        }
        host.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            host.post(applyClip)
        }
        host.post(applyClip)
        host.postDelayed(applyClip, 500L)
    }

    // Fallback scanner on MainActivityV2.onResume so we never miss GlassHostLayout / Overlay
    // even if View.onAttachedToWindow was skipped or occurred before hook registration.
    private fun ensureBiliGlassHooks(activity: Activity, isPrimaryUser: Boolean, isDualUser: Boolean) {
        val decor = activity.window?.decorView ?: return
        val scan = Runnable {
            try {
                scanBiliViews(decor, isPrimaryUser, isDualUser)
            } catch (_: Throwable) {
            }
        }
        decor.post(scan)
        decor.postDelayed(scan, 500L)
        decor.postDelayed(scan, 1500L)
    }

    private fun scanBiliViews(v: View, isPrimaryUser: Boolean, isDualUser: Boolean) {
        val cname = v.javaClass.name
        if (cname == GLASS_HOST_CLASS) {
            hookBiliNavStateSelection(v)
        } else if (cname == BILI_TOP_OVERLAY_CLASS) {
            if (isPrimaryUser) {
                disableBiliTopOverlayAndSession(v)
            } else if (isDualUser) {
                shieldDualOverlayTouch(v)
                hookDualBiliSessionSingleRowBridge(v)
            }
        }
        if (v is ViewGroup) {
            for (i in 0 until v.childCount) {
                scanBiliViews(v.getChildAt(i), isPrimaryUser, isDualUser)
            }
        }
    }

    // -------------------------------------------------------------------------
    // Fix Bilibili 9.24.0 bottom tab switching & indicator snap-back:
    // 1. Bilibili 9.24.0's tab_host is WindowAwareComposeView (edge-to-edge height=174px,
    //    bottom ~107px is system navigation bar inset, actual Compose tabs are in top ~67px).
    //    LiquidTab's dispatchNativeTouch() clicks at y = height/2 (87px), which lands in the
    //    empty navigation bar inset below the Compose buttons!
    //    Hook dispatchNativeTouch() to subtract bottom WindowInsets and click dead-center of
    //    the real Compose tab row (with multi-Y fallback if ACTION_DOWN is not consumed).
    // 2. Override resolveSelectedFromViewState() to return the tracked tab index so Bilibili's
    //    inner Home ViewPager (0) doesn't snap the indicator back to tab 0.
    // -------------------------------------------------------------------------
    private fun hookBiliNavStateSelection(glassHost: View) {
        if (!biliNavStateHooked.compareAndSet(false, true)) return
        try {
            val hostCls = glassHost.javaClass
            val cl = hostCls.classLoader ?: return
            val navCls = Class.forName(BILI_NAV_STATE_CLASS, false, cl)

            // 1. Fix BilibiliNavigationState.dispatchNativeTouch(ViewGroup, int, int) for Compose tab_host!
            for (m in navCls.declaredMethods) {
                if (m.name == "dispatchNativeTouch" && m.parameterTypes.size == 3) {
                    hook(m)
                        .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                        .intercept { chain ->
                            val source = chain.getArg(0) as? ViewGroup
                            val index = (chain.getArg(1) as? Int) ?: -1
                            val count = (chain.getArg(2) as? Int) ?: 0
                            if (source != null && count > 0 && index in 0 until count) {
                                val ok = dispatchComposeTabClick(source, index, count)
                                if (ok && index != 2) {
                                    lastBiliTabIndex = index
                                }
                                ok
                            } else {
                                chain.proceed()
                            }
                        }
                } else if (m.name == "onNavigationSelectionRequested" || m.name == "onNavigationTabSwitched") {
                    hook(m)
                        .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                        .intercept { chain ->
                            val idx = (chain.getArg(0) as? Int) ?: -1
                            if (idx in 0..4 && idx != 2) {
                                lastBiliTabIndex = idx
                            }
                            chain.proceed()
                        }
                } else if (m.name == "handleSystemBack") {
                    hook(m)
                        .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                        .intercept { chain ->
                            val handled = chain.proceed()
                            if (lastBiliTabIndex != 0) {
                                lastBiliTabIndex = 0
                                logInfo("Bili tab reset to 0 on handleSystemBack")
                            }
                            handled
                        }
                }
            }

            // 2. Track GlassHostLayout.performNavigationSelectionNow(int) - ONLY for bottom bar GlassHostLayout!
            for (m in hostCls.declaredMethods) {
                if (m.name == "performNavigationSelectionNow" &&
                    m.parameterTypes.size == 1 &&
                    m.parameterTypes[0] == Int::class.javaPrimitiveType
                ) {
                    hook(m)
                        .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                        .intercept { chain ->
                            val host = chain.thisObject as? View
                            if (host != null && isBottomGlassHost(host)) {
                                val idx = (chain.getArg(0) as? Int) ?: -1
                                if (idx in 0..4 && idx != 2) {
                                    lastBiliTabIndex = idx
                                }
                            }
                            chain.proceed()
                        }
                }
            }

            // 3. Override GlassHostLayout.resolveSelectedFromViewState() ONLY for the bottom nav bar
            //    (leave top-bar channel GlassHostLayout untouched so its channel slider follows natively!)
            val resolveFromView = hostCls.getDeclaredMethod("resolveSelectedFromViewState")
            hook(resolveFromView)
                .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                .intercept { chain ->
                    val orig = chain.proceed()
                    val host = chain.thisObject as? View
                    if (host != null && isBottomGlassHost(host)) {
                        lastBiliTabIndex
                    } else {
                        orig
                    }
                }

            logInfo("Hooked Bilibili dispatchNativeTouch (native w8l.invoke) + bottom-only resolveSelectedFromViewState (v1.0.20)")
        } catch (t: Throwable) {
            biliNavStateHooked.set(false)
            logInfo("Failed to hook GlassHostLayout selection: ${t.message}")
        }
    }

    private fun isBottomGlassHost(host: View): Boolean {
        val rootH = host.rootView?.height ?: 0
        if (rootH <= 0) return false
        val loc = IntArray(2)
        host.getLocationInWindow(loc)
        return loc[1] > rootH / 2
    }

    private data class ComposeClickTarget(
        val centerX: Float,
        val left: Float,
        val right: Float,
        val actionFn: Any,
        val label: String
    )

    private fun tryInvokeComposeSemanticsClick(source: ViewGroup, index: Int, count: Int): Boolean {
        val composeView = findAndroidComposeView(source) ?: return false
        try {
            // 1. Find SemanticsOwner via method or field on AndroidComposeView
            var semanticsOwner: Any? = null
            for (m in composeView.javaClass.methods) {
                if (m.parameterTypes.isEmpty() && m.returnType.name.contains("SemanticsOwner")) {
                    semanticsOwner = m.invoke(composeView)
                    break
                }
            }
            if (semanticsOwner == null) {
                var c: Class<*>? = composeView.javaClass
                while (c != null && semanticsOwner == null) {
                    for (f in c.declaredFields) {
                        if (f.type.name.contains("SemanticsOwner")) {
                            f.isAccessible = true
                            semanticsOwner = f.get(composeView)
                            break
                        }
                    }
                    c = c.superclass
                }
            }
            if (semanticsOwner == null) {
                logInfo("Compose SemanticsOwner not found on ${composeView.javaClass.name}")
                return false
            }

            // 2. Get root SemanticsNode (prefer unmergedRootSemanticsNode, fallback to any SemanticsNode getter)
            var rootNode: Any? = null
            for (m in semanticsOwner.javaClass.methods) {
                if (m.parameterTypes.isEmpty() && m.name.contains("UnmergedRoot")) {
                    rootNode = m.invoke(semanticsOwner)
                    break
                }
            }
            if (rootNode == null) {
                for (m in semanticsOwner.javaClass.methods) {
                    if (m.parameterTypes.isEmpty() && m.returnType.name.contains("SemanticsNode")) {
                        rootNode = m.invoke(semanticsOwner)
                        break
                    }
                }
            }
            if (rootNode == null) {
                logInfo("Compose root SemanticsNode not found on ${semanticsOwner.javaClass.name}")
                return false
            }

            // 3. Walk tree and collect all clickable SemanticsNodes with OnClick action
            val targets = ArrayList<ComposeClickTarget>()
            collectComposeClickTargets(rootNode, targets, 0)
            if (targets.isEmpty()) {
                logInfo("Compose Semantics tree had 0 clickable targets")
                return false
            }

            targets.sortBy { it.centerX }
            val w = source.width.toFloat().coerceAtLeast(1f)
            val wantX = w * (index + 0.5f) / count.toFloat()

            val chosen = if (targets.size == count) {
                targets[index]
            } else {
                targets.minByOrNull { kotlin.math.abs(it.centerX - wantX) } ?: return false
            }

            // Invoke Kotlin Function0.invoke()
            val invokeMethod = chosen.actionFn.javaClass.methods.firstOrNull {
                it.name == "invoke" && it.parameterTypes.isEmpty()
            }
            if (invokeMethod == null) {
                logInfo("Compose OnClick actionFn has no 0-arg invoke(): ${chosen.actionFn.javaClass.name}")
                return false
            }
            invokeMethod.isAccessible = true
            val res = invokeMethod.invoke(chosen.actionFn)
            logInfo(
                "Bili Compose Semantics CLICKED idx=$index/$count targets=${targets.size} " +
                    "chosen=[${chosen.label} cx=${chosen.centerX.toInt()}] res=$res"
            )
            return true
        } catch (t: Throwable) {
            logInfo("Compose Semantics click error: ${t.javaClass.simpleName}: ${t.message}")
            return false
        }
    }

    private fun collectComposeClickTargets(node: Any, out: MutableList<ComposeClickTarget>, depth: Int) {
        if (depth > 16) return
        try {
            // Get SemanticsConfiguration
            var config: Any? = null
            for (m in node.javaClass.methods) {
                if (m.parameterTypes.isEmpty() &&
                    (m.name == "getConfig" || m.returnType.name.contains("SemanticsConfiguration"))
                ) {
                    config = m.invoke(node)
                    break
                }
            }
            if (config is Iterable<*>) {
                var onClickFn: Any? = null
                val labelSb = StringBuilder()
                for (entryObj in config) {
                    val entry = entryObj as? Map.Entry<*, *> ?: continue
                    val key = entry.key ?: continue
                    val value = entry.value ?: continue
                    val keyName = try {
                        val nm = key.javaClass.methods.firstOrNull { it.name == "getName" && it.parameterTypes.isEmpty() }
                        (nm?.invoke(key) as? String) ?: key.toString()
                    } catch (_: Throwable) {
                        key.toString()
                    }
                    if (keyName.contains("OnClick", ignoreCase = true)) {
                        // AccessibilityAction(label, action)
                        for (m in value.javaClass.methods) {
                            if (m.parameterTypes.isEmpty() && (m.name == "getAction" || m.returnType.name.contains("Function"))) {
                                val fn = m.invoke(value)
                                if (fn != null) {
                                    onClickFn = fn
                                    break
                                }
                            }
                        }
                    } else if (keyName.contains("ContentDescription", ignoreCase = true) ||
                        keyName.contains("Text", ignoreCase = true)
                    ) {
                        if (labelSb.isNotEmpty()) labelSb.append("|")
                        labelSb.append(value.toString().take(24))
                    }
                }
                if (onClickFn != null) {
                    // Get boundsInRoot() -> androidx.compose.ui.geometry.Rect
                    var left = 0f
                    var right = 0f
                    for (m in node.javaClass.methods) {
                        if (m.parameterTypes.isEmpty() && m.name.contains("BoundsInRoot")) {
                            val rect = m.invoke(node)
                            if (rect != null) {
                                left = (rect.javaClass.methods.firstOrNull { it.name == "getLeft" }?.invoke(rect) as? Float) ?: 0f
                                right = (rect.javaClass.methods.firstOrNull { it.name == "getRight" }?.invoke(rect) as? Float) ?: 0f
                            }
                            break
                        }
                    }
                    if (right > left) {
                        out.add(ComposeClickTarget((left + right) * 0.5f, left, right, onClickFn, labelSb.toString()))
                    }
                }
            }

            // Recurse into children
            for (m in node.javaClass.methods) {
                if (m.parameterTypes.isEmpty() && (m.name == "getChildren" || m.name == "getReplacedChildren\$ui_release")) {
                    val children = m.invoke(node) as? List<*>
                    if (children != null) {
                        for (child in children) {
                            if (child != null) collectComposeClickTargets(child, out, depth + 1)
                        }
                        break
                    }
                }
            }
        } catch (_: Throwable) {
        }
    }

    private fun findAndroidComposeView(v: View): View? {
        if (v.javaClass.name == "androidx.compose.ui.platform.AndroidComposeView") return v
        if (v is ViewGroup) {
            for (i in 0 until v.childCount) {
                val found = findAndroidComposeView(v.getChildAt(i))
                if (found != null) return found
            }
        }
        return null
    }

    private fun dispatchComposeTabClick(source: ViewGroup, index: Int, count: Int): Boolean {
        // 1. Primary: directly invoke Bilibili 9.24.0's native Compose onTabClick lambda (w8l)
        if (invokeBiliNativeTabClick(index)) {
            return true
        }

        // 2. Secondary: try Compose Semantics OnClick directly
        if (tryInvokeComposeSemanticsClick(source, index, count)) {
            return true
        }

        // 2. Fallback: dispatch async DOWN -> 35ms -> UP directly to AndroidComposeView with temp alpha
        val target = findAndroidComposeView(source) ?: source
        val w = target.width
        val h = target.height
        if (w <= 0 || h <= 0) return false

        val tapX = w.toFloat() * (index + 0.5f) / count.toFloat()
        val tapY = h * 0.5f

        val prop = MotionEvent.PointerProperties().apply {
            id = 0
            toolType = MotionEvent.TOOL_TYPE_FINGER
        }
        val props = arrayOf(prop)
        val coords = arrayOf(
            MotionEvent.PointerCoords().apply {
                x = tapX
                y = tapY
                pressure = 1.0f
                size = 1.0f
            }
        )

        val origAlpha = source.alpha
        if (origAlpha == 0f) source.alpha = 0.01f
        val downTime = SystemClock.uptimeMillis()
        val down = MotionEvent.obtain(
            downTime, downTime, MotionEvent.ACTION_DOWN,
            1, props, coords, 0, 0, 1.0f, 1.0f, 0, 0,
            InputDevice.SOURCE_TOUCHSCREEN, 0
        )
        val downHandled = try {
            target.dispatchTouchEvent(down)
        } finally {
            down.recycle()
        }

        target.postDelayed({
            val up = MotionEvent.obtain(
                downTime, SystemClock.uptimeMillis(), MotionEvent.ACTION_UP,
                1, props, coords, 0, 0, 1.0f, 1.0f, 0, 0,
                InputDevice.SOURCE_TOUCHSCREEN, 0
            )
            try {
                val upHandled = target.dispatchTouchEvent(up)
                logInfo("Bili Compose async fallback idx=$index/$count w=$w h=$h x=${tapX.toInt()} y=${tapY.toInt()} down=$downHandled up=$upHandled")
            } finally {
                up.recycle()
                if (origAlpha == 0f) source.alpha = 0f
            }
        }, 35L)

        return downHandled
    }

    // -------------------------------------------------------------------------
    // Dual-App Bilibili (User 999): Bridge unfolded single-row top_bar_fixed
    // into LiquidTab's BilibiliHomeLayoutHooks$Session (header, strip) so
    // LiquidTab's OWN native Overlay & ComposeHomeBinding take over the
    // unfolded top bar cleanly with zero stale-node crashes!
    // -------------------------------------------------------------------------
    private fun hookDualBiliSessionSingleRowBridge(overlay: View) {
        if (!biliDualBridgeHooked.compareAndSet(false, true)) return
        try {
            val cl = overlay.javaClass.classLoader ?: return
            val sessionCls = Class.forName(BILI_TOP_SESSION_CLASS, false, cl)

            // 1. Hook Session.find(String name, View root):
            //    When unfolded, top_bar_collapsible has height == 0 while all controls
            //    live inside top_bar_fixed; redirect "top_bar_collapsible" -> top_bar_fixed.
            val findMethod = sessionCls.declaredMethods.firstOrNull {
                it.name == "find" &&
                    it.parameterTypes.size == 2 &&
                    it.parameterTypes[0] == String::class.java
            }
            if (findMethod != null) {
                findMethod.isAccessible = true
                hook(findMethod)
                    .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept { chain ->
                        val name = chain.getArg(0) as? String
                        val res = chain.proceed() as? View
                        if (name == "top_bar_collapsible" && (res == null || !res.isShown || res.height <= 0)) {
                            val root = chain.getArg(1) as? View
                            val fixedId = root?.resources?.getIdentifier("top_bar_fixed", "id", BILI_PKG) ?: 0
                            val fixed = if (fixedId != 0) root?.findViewById<View>(fixedId) else null
                            if (fixed != null && fixed.isShown && fixed.height > 0) {
                                return@intercept fixed
                            }
                        }
                        res
                    }
            }

            // 2. Hook Session.bindCompose(ViewGroup header, ViewGroup strip):
            //    Ensure unfolded single-row passes (strip, strip) so ComposeHomeBinding
            //    rebinds cleanly to the live unfolded Compose tree and drops stale folded nodes.
            val bindCompose = sessionCls.declaredMethods.firstOrNull {
                it.name == "bindCompose" && it.parameterTypes.size == 2
            }
            if (bindCompose != null) {
                bindCompose.isAccessible = true
                hook(bindCompose)
                    .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept { chain ->
                        val header = chain.getArg(0) as? ViewGroup
                        val strip = chain.getArg(1) as? ViewGroup
                        if (strip != null && strip.isShown && strip.height > 0 &&
                            (header == null || !header.isShown || header.height <= 0)
                        ) {
                            val ok = chain.proceed(arrayOf(strip, strip))
                            logInfo("Bridged unfolded top_bar_fixed (${strip.width}x${strip.height}) -> Session.bindCompose: $ok")
                            ok
                        } else {
                            chain.proceed()
                        }
                    }
            }

            logInfo("Installed User 999 unfolded single-row -> LiquidTab Session.bindCompose bridge (v1.0.19)")
        } catch (t: Throwable) {
            biliDualBridgeHooked.set(false)
            logInfo("Failed to install User 999 Session bridge: ${t.javaClass.simpleName}: ${t.message}")
        }
    }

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
        val appBar = if (appBarId != 0) decor.findViewById<ViewGroup>(appBarId) else null
        val topFixed = if (topFixedId != 0) decor.findViewById<View>(topFixedId) else null
        val targetBar = topFixed ?: appBar

        if (isUnfoldedLarge) {
            visitAllByClassName(decor, BILI_TOP_OVERLAY_CLASS) { overlay ->
                if (overlay.visibility != View.GONE) {
                    overlay.setTag(TAG_HIDDEN_BY_FIX, true)
                    overlay.visibility = View.GONE
                    overlay.alpha = 0f
                }
            }
            if (appBar != null && targetBar != null && targetBar.isShown && targetBar.width > 0 && targetBar.height > 0) {
                applyUnfoldedLiveBackdropGlass(appBar, targetBar, density, isDark)
            }
        } else {
            if (appBar != null && targetBar != null) {
                restoreFoldedTopBar(appBar, targetBar)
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

    private fun applyUnfoldedLiveBackdropGlass(
        appBar: ViewGroup,
        targetBar: View,
        density: Float,
        isDark: Boolean
    ) {
        val parent = appBar.parent as? ViewGroup ?: return
        val barH = appBar.height.takeIf { it > 0 } ?: targetBar.height
        if (barH <= 0) return

        // 1. Find the scrolling feed sibling right below app_bar in CoordinatorLayout
        val feedView = findFeedSibling(parent, appBar)
        if (feedView != null) {
            val lp = feedView.layoutParams as? ViewGroup.MarginLayoutParams
            if (lp != null && feedView.getTag(TAG_ORIG_TOP_MARGIN) == null) {
                feedView.setTag(TAG_ORIG_TOP_MARGIN, lp.topMargin)
                lp.topMargin = lp.topMargin - barH
                feedView.layoutParams = lp
            }
            if (feedView.getTag(TAG_ORIG_TOP_PAD) == null) {
                feedView.setTag(TAG_ORIG_TOP_PAD, feedView.paddingTop)
                feedView.setPadding(feedView.paddingLeft, feedView.paddingTop + barH, feedView.paddingRight, feedView.paddingBottom)
                if (feedView is ViewGroup) {
                    feedView.clipToPadding = false
                }
            }
        }

        // 2. Make app_bar & targetBar transparent + knock out opaque Compose background with hardware BlendMode
        appBar.background = null
        targetBar.background = null
        appBar.elevation = 0f
        appBar.translationZ = 14f * density

        val blendPaint = Paint().apply {
            if (Build.VERSION.SDK_INT >= 29) {
                blendMode = if (isDark) BlendMode.LIGHTEN else BlendMode.MULTIPLY
            }
        }
        targetBar.setLayerType(View.LAYER_TYPE_HARDWARE, blendPaint)
        targetBar.foreground = null
        targetBar.setTag(TAG_SINGLE_ROW_GLASS, true)

        // 3. Attach or update our live RenderNode + RenderEffect liquid glass backdrop right behind app_bar
        var backdrop = parent.getTag(TAG_BACKDROP_VIEW) as? UnfoldedTopGlassBackdropView
        if (backdrop == null || backdrop.parent !== parent) {
            (backdrop?.parent as? ViewGroup)?.removeView(backdrop)
            backdrop = UnfoldedTopGlassBackdropView(
                context = appBar.context,
                appBarRef = WeakReference(appBar),
                feedRef = WeakReference(feedView),
                cornerRadiusPx = 28f * density,
                insetHPx = 14f * density,
                insetVPx = 4f * density,
                isDark = isDark
            )
            val appBarIdx = parent.indexOfChild(appBar).coerceAtLeast(0)
            val lp = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            parent.addView(backdrop, appBarIdx, lp)
            backdrop.translationZ = 12f * density
            parent.setTag(TAG_BACKDROP_VIEW, backdrop)
            logInfo("Installed unfolded live-backdrop liquid glass (${targetBar.width}x${targetBar.height})")
        } else {
            backdrop.visibility = View.VISIBLE
            backdrop.updateRefs(appBar, feedView, isDark)
            backdrop.invalidate()
        }
    }

    private fun restoreFoldedTopBar(appBar: ViewGroup, targetBar: View) {
        val parent = appBar.parent as? ViewGroup
        if (targetBar.getTag(TAG_SINGLE_ROW_GLASS) == true) {
            targetBar.setTag(TAG_SINGLE_ROW_GLASS, null)
            targetBar.setLayerType(View.LAYER_TYPE_NONE, null)
            targetBar.foreground = null
            appBar.translationZ = 0f
        }
        if (parent != null) {
            (parent.getTag(TAG_BACKDROP_VIEW) as? View)?.let { bg ->
                bg.visibility = View.GONE
            }
            val feedView = findFeedSibling(parent, appBar)
            if (feedView != null) {
                (feedView.getTag(TAG_ORIG_TOP_MARGIN) as? Int)?.let { origM ->
                    val lp = feedView.layoutParams as? ViewGroup.MarginLayoutParams
                    if (lp != null) {
                        lp.topMargin = origM
                        feedView.layoutParams = lp
                    }
                    feedView.setTag(TAG_ORIG_TOP_MARGIN, null)
                }
                (feedView.getTag(TAG_ORIG_TOP_PAD) as? Int)?.let { origP ->
                    feedView.setPadding(feedView.paddingLeft, origP, feedView.paddingRight, feedView.paddingBottom)
                    feedView.setTag(TAG_ORIG_TOP_PAD, null)
                }
            }
        }
    }

    private fun findFeedSibling(parent: ViewGroup, appBar: View): View? {
        var best: View? = null
        var bestH = 0
        for (i in 0 until parent.childCount) {
            val child = parent.getChildAt(i)
            if (child === appBar || child is UnfoldedTopGlassBackdropView) continue
            if (child.visibility == View.VISIBLE && child.height > bestH && child.height > 400) {
                bestH = child.height
                best = child
            }
        }
        return best
    }

    private class UnfoldedTopGlassBackdropView(
        context: android.content.Context,
        private var appBarRef: WeakReference<View>,
        private var feedRef: WeakReference<View?>,
        private val cornerRadiusPx: Float,
        private val insetHPx: Float,
        private val insetVPx: Float,
        private var isDark: Boolean
    ) : View(context) {

        private val blurNode = RenderNode("UnfoldedTopGlassBackdrop")
        private val clipPath = Path()
        private val rect = RectF()
        private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.TRANSPARENT
        }
        private val fallbackPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val refractShader: RuntimeShader? = if (Build.VERSION.SDK_INT >= 33) {
            try {
                RuntimeShader(UNFOLDED_REFRACT_AGSL)
            } catch (_: Throwable) {
                null
            }
        } else {
            null
        }
        private var isRecording = false

        private val preDrawListener = ViewTreeObserver.OnPreDrawListener {
            if (visibility == VISIBLE && !isRecording) {
                invalidate()
            }
            true
        }

        init {
            isClickable = false
            isFocusable = false
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }

        fun updateRefs(appBar: View, feed: View?, dark: Boolean) {
            appBarRef = WeakReference(appBar)
            feedRef = WeakReference(feed)
            isDark = dark
        }

        override fun onAttachedToWindow() {
            super.onAttachedToWindow()
            viewTreeObserver.addOnPreDrawListener(preDrawListener)
        }

        override fun onDetachedFromWindow() {
            viewTreeObserver.removeOnPreDrawListener(preDrawListener)
            super.onDetachedFromWindow()
        }

        override fun onDraw(canvas: Canvas) {
            val appBar = appBarRef.get() ?: return
            if (!appBar.isShown || appBar.width <= 0 || appBar.height <= 0) return

            val barLeft = appBar.left + insetHPx
            val barTop = appBar.top + insetVPx
            val barRight = appBar.right - insetHPx
            val barBottom = appBar.bottom - insetVPx
            val pillW = (barRight - barLeft).toInt()
            val pillH = (barBottom - barTop).toInt()
            if (pillW <= 16 || pillH <= 16) return

            rect.set(barLeft, barTop, barRight, barBottom)
            val r = minOf(cornerRadiusPx, pillH * 0.5f)

            // Soft floating drop shadow beneath the liquid glass capsule
            shadowPaint.setShadowLayer(
                22f, 0f, 8f,
                if (isDark) Color.argb(115, 0, 0, 0) else Color.argb(46, 15, 23, 42)
            )
            canvas.drawRoundRect(rect, r, r, shadowPaint)

            val feed = feedRef.get()
            if (Build.VERSION.SDK_INT >= 33 && canvas.isHardwareAccelerated && feed != null && feed.isShown && !isRecording) {
                isRecording = true
                try {
                    blurNode.setPosition(0, 0, pillW, pillH)
                    val rec = blurNode.beginRecording(pillW, pillH)
                    try {
                        rec.drawColor(if (isDark) Color.rgb(20, 22, 26) else Color.rgb(245, 247, 250))
                        // Translate feed into the pill's local coordinate space
                        val dx = feed.left + feed.translationX - barLeft
                        val dy = feed.top + feed.translationY - barTop
                        rec.translate(dx, dy)
                        feed.draw(rec)
                    } finally {
                        blurNode.endRecording()
                    }

                    val blurEffect = RenderEffect.createBlurEffect(28f, 28f, Shader.TileMode.CLAMP)
                    val shader = refractShader
                    if (shader != null) {
                        shader.setFloatUniform("uSize", pillW.toFloat(), pillH.toFloat())
                        shader.setFloatUniform("uRadius", r)
                        shader.setFloatUniform("uDark", if (isDark) 1f else 0f)
                        val refractEffect = RenderEffect.createRuntimeShaderEffect(shader, "content")
                        blurNode.setRenderEffect(RenderEffect.createChainEffect(refractEffect, blurEffect))
                    } else {
                        blurNode.setRenderEffect(blurEffect)
                    }

                    canvas.save()
                    clipPath.reset()
                    clipPath.addRoundRect(rect, r, r, Path.Direction.CW)
                    canvas.clipPath(clipPath)
                    canvas.translate(barLeft, barTop)
                    canvas.drawRenderNode(blurNode)
                    canvas.restore()
                    return
                } catch (_: Throwable) {
                    // Fall through to clean translucent pill
                } finally {
                    isRecording = false
                }
            }

            // Fallback frosted pill if hardware acceleration unavailable
            fallbackPaint.color = if (isDark) Color.argb(190, 28, 32, 40) else Color.argb(215, 248, 250, 253)
            canvas.drawRoundRect(rect, r, r, fallbackPaint)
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
    // Primary Bilibili (User 0): short-circuit LiquidTab top-bar takeover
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
    // Xiaohongshu top-right native search pill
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
    // Bilibili portrait StoryVideoActivity danmaku bar during comments / sheets
    // -------------------------------------------------------------------------
    private fun attachBiliStoryFix(activity: Activity) {
        val decor = activity.window?.decorView ?: return
        if (!attachedBiliStory.add(activity)) return

        val res = activity.resources
        val danmakuLayerId = res.getIdentifier("story_ctrl_layer_danmaku", "id", BILI_PKG)
        if (danmakuLayerId == 0) return

        val containerSheetIds = intArrayOf(
            res.getIdentifier("sheet", "id", BILI_PKG),
            res.getIdentifier("story_comment_container", "id", BILI_PKG),
            res.getIdentifier("story_secondary_comment_container", "id", BILI_PKG),
            res.getIdentifier("story_dialog_component_container", "id", BILI_PKG),
            res.getIdentifier("story_bottom_right_sheet_component_layout", "id", BILI_PKG),
            res.getIdentifier("story_web_container_root_layout", "id", BILI_PKG),
            res.getIdentifier("story_v3_web_container_root_layout", "id", BILI_PKG),
            res.getIdentifier("fl_right_side_container", "id", BILI_PKG)
        ).filter { it != 0 }.toIntArray()

        val directSheetIds = intArrayOf(
            res.getIdentifier("story_dialog_related_video", "id", BILI_PKG),
            res.getIdentifier("story_dialog_space", "id", BILI_PKG),
            res.getIdentifier("story_dialog_season", "id", BILI_PKG),
            res.getIdentifier("story_dialog_staff", "id", BILI_PKG),
            res.getIdentifier("story_dialog_up_guardian", "id", BILI_PKG),
            res.getIdentifier("story_tab_dialog_layout", "id", BILI_PKG),
            res.getIdentifier("story_tab_drag_area", "id", BILI_PKG),
            res.getIdentifier("story_bottom_tab_layout", "id", BILI_PKG),
            res.getIdentifier("story_bottom_expand", "id", BILI_PKG),
            res.getIdentifier("story_space_head", "id", BILI_PKG),
            res.getIdentifier("story_bottom_pager", "id", BILI_PKG)
        ).filter { it != 0 }.toIntArray()

        logInfo("Attached BiliStoryFix to ${activity.javaClass.name}")

        val loc = IntArray(2)
        var lastSheetOpen = false

        fun syncDanmakuVisibility() {
            val decorW = decor.width.takeIf { it > 0 } ?: res.displayMetrics.widthPixels
            val decorH = decor.height.takeIf { it > 0 } ?: res.displayMetrics.heightPixels
            var sheetOpen = isAnyStorySheetOpen(
                decor, containerSheetIds, directSheetIds, decorW, decorH, loc
            )
            if (!sheetOpen) {
                sheetOpen = isAnyDanmakuOccludedByLaterSibling(
                    decor, danmakuLayerId, decorW, decorH, loc
                )
            }
            var changed = false
            updateAllById(decor, danmakuLayerId) { v ->
                if (sheetOpen) {
                    if (v.visibility == View.VISIBLE || v.alpha > 0f) {
                        v.setTag(TAG_HIDDEN_BY_FIX, true)
                        v.visibility = View.INVISIBLE
                        v.alpha = 0f
                        changed = true
                    }
                } else {
                    if (v.getTag(TAG_HIDDEN_BY_FIX) == true) {
                        v.setTag(TAG_HIDDEN_BY_FIX, null)
                        v.visibility = View.VISIBLE
                        v.alpha = 1f
                        changed = true
                    }
                }
            }
            if (sheetOpen != lastSheetOpen || changed) {
                lastSheetOpen = sheetOpen
                decor.invalidate()
            }
        }

        decor.viewTreeObserver.addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                try {
                    syncDanmakuVisibility()
                } catch (_: Throwable) {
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

    private fun isAnyStorySheetOpen(
        root: View,
        containerIds: IntArray,
        directIds: IntArray,
        decorW: Int,
        decorH: Int,
        loc: IntArray
    ): Boolean {
        if (!root.isShown || root.alpha <= 0.05f) return false
        val id = root.id
        if (id != View.NO_ID) {
            for (cid in containerIds) {
                if (id == cid && root is ViewGroup && root.width > 0 && root.height > 150 && root.childCount > 0) {
                    var hasVisibleChild = false
                    for (i in 0 until root.childCount) {
                        val c = root.getChildAt(i)
                        if (c != null && c.isShown && c.height > 100 && c.alpha > 0.05f) {
                            hasVisibleChild = true
                            break
                        }
                    }
                    if (hasVisibleChild) {
                        root.getLocationOnScreen(loc)
                        if (loc[1] < decorH - 40 && loc[1] + root.height > 40 &&
                            loc[0] < decorW - 40 && loc[0] + root.width > 40
                        ) {
                            return true
                        }
                    }
                }
            }
            for (did in directIds) {
                if (id == did && root.width > 0 && root.height > 0) {
                    root.getLocationOnScreen(loc)
                    if (loc[1] < decorH - 20 && loc[1] + root.height > 20 &&
                        loc[0] < decorW - 20 && loc[0] + root.width > 20
                    ) {
                        return true
                    }
                }
            }
        }
        val cls = root.javaClass.name
        if ((cls == "com.bilibili.video.story.view.StoryTabDragArea" ||
                cls == "com.bilibili.video.story.view.StoryTabDialogConstraintLayout" ||
                cls == "com.bilibili.video.story.view.StoryDialogExpandButton") &&
            root.width > 0 && root.height > 0
        ) {
            root.getLocationOnScreen(loc)
            if (loc[1] < decorH - 20 && loc[1] + root.height > 20 &&
                loc[0] < decorW - 20 && loc[0] + root.width > 20
            ) {
                return true
            }
        }
        if (root is ViewGroup) {
            for (i in 0 until root.childCount) {
                if (isAnyStorySheetOpen(root.getChildAt(i), containerIds, directIds, decorW, decorH, loc)) {
                    return true
                }
            }
        }
        return false
    }

    private fun isAnyDanmakuOccludedByLaterSibling(
        root: View,
        danmakuLayerId: Int,
        decorW: Int,
        decorH: Int,
        loc: IntArray
    ): Boolean {
        if (root.id == danmakuLayerId && root.width > 0 && root.height > 0 && areAncestorsVisible(root)) {
            root.getLocationOnScreen(loc)
            val dL = loc[0]
            val dT = loc[1]
            val dR = dL + root.width
            val dB = dT + root.height
            if (dT < decorH && dB > 0 && dL < decorW && dR > 0) {
                var cur: View = root
                var p = cur.parent
                while (p is ViewGroup) {
                    val idx = p.indexOfChild(cur)
                    if (idx >= 0) {
                        for (i in (idx + 1) until p.childCount) {
                            val sib = p.getChildAt(i)
                            if (sib != null && sib.isShown && sib.alpha > 0.05f &&
                                sib.width > decorW / 3 && sib.height > decorH / 4
                            ) {
                                if (hasCoveringContentOverlap(sib, dL, dT, dR, dB, loc, 0)) {
                                    return true
                                }
                            }
                        }
                    }
                    cur = p
                    p = cur.parent
                }
            }
        }
        if (root is ViewGroup) {
            for (i in 0 until root.childCount) {
                if (isAnyDanmakuOccludedByLaterSibling(root.getChildAt(i), danmakuLayerId, decorW, decorH, loc)) {
                    return true
                }
            }
        }
        return false
    }

    private fun areAncestorsVisible(v: View): Boolean {
        var p = v.parent
        while (p is View) {
            if (p.visibility != View.VISIBLE || p.alpha <= 0.05f) return false
            p = p.parent
        }
        return true
    }

    private fun hasCoveringContentOverlap(
        v: View,
        dL: Int,
        dT: Int,
        dR: Int,
        dB: Int,
        loc: IntArray,
        depth: Int
    ): Boolean {
        if (!v.isShown || v.alpha <= 0.05f || v.width <= 0 || v.height <= 0) return false
        v.getLocationOnScreen(loc)
        val l = loc[0]
        val t = loc[1]
        val r = l + v.width
        val b = t + v.height
        if (r <= dL + 10 || l >= dR - 10 || b <= dT + 10 || t >= dB - 10) return false
        if (v.height > 120) {
            val bg = v.background
            if (bg != null && bg.alpha > 15) return true
            val cls = v.javaClass.name
            if (cls.contains("RecyclerView") || cls.contains("ViewPager") ||
                cls.contains("WebView") || cls.contains("ComposeView")
            ) {
                return true
            }
        }
        if (v is ViewGroup && depth < 12) {
            for (i in 0 until v.childCount) {
                if (hasCoveringContentOverlap(v.getChildAt(i), dL, dT, dR, dB, loc, depth + 1)) {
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
