package com.findn5.liquidtabfix

import android.app.Activity
import android.os.Process
import android.os.SystemClock
import android.util.Log
import android.view.Gravity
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

        private const val GLASS_HOST_CLASS = "io.github.offlineglass.hook.GlassHostLayout"
        private const val BILI_TOP_OVERLAY_CLASS =
            "io.github.offlineglass.hook.adapters.bilibili.BilibiliHomeLayoutHooks\$Overlay"
        private const val BILI_TOP_SESSION_CLASS =
            "io.github.offlineglass.hook.adapters.bilibili.BilibiliHomeLayoutHooks\$Session"

        private const val TAG_HIDDEN_BY_FIX = 0x5F17A801
    }

    private val attachedXhs = Collections.newSetFromMap(WeakHashMap<Activity, Boolean>())
    private val attachedBiliStory = Collections.newSetFromMap(WeakHashMap<Activity, Boolean>())
    private val attachedFoldResize = Collections.newSetFromMap(WeakHashMap<Activity, Boolean>())

    private val biliSessionHooked = AtomicBoolean(false)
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
        if (pkg != XHS_PKG && pkg != BILI_PKG) return
        if (!param.isFirstPackage) return

        val userId = Process.myUid() / 100000
        val isPrimaryUser = (userId == 0)

        try {
            // 1. Synchronous catch on View.onAttachedToWindow:
            //    - Catches BilibiliHomeLayoutHooks$Overlay at any depth for User 0 BEFORE Session.suppress() runs
            //    - Catches GlassHostLayout to hook getBottomBarReferenceWidth$app() so fold/unfold width is exact
            val onAttached = View::class.java.getDeclaredMethod("onAttachedToWindow")
            hook(onAttached)
                .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                .intercept { chain ->
                    val v = chain.thisObject as? View
                    if (v != null) {
                        val cname = v.javaClass.name
                        if (pkg == BILI_PKG && isPrimaryUser && cname == BILI_TOP_OVERLAY_CLASS) {
                            disableBiliTopOverlayAndSession(v)
                        } else if (cname == GLASS_HOST_CLASS) {
                            hookGlassHostRefWidth(v)
                        }
                    }
                    chain.proceed()
                }

            // 2. Hook Activity.onResume for XHS search hide, Bili story comment fix, and fold/unfold resize watcher
            val onResume = Activity::class.java.getDeclaredMethod("onResume")
            hook(onResume)
                .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                .intercept { chain ->
                    val res = chain.proceed()
                    val act = chain.thisObject as? Activity
                    if (act != null) {
                        val clsName = act.javaClass.name
                        if (clsName == BILI_MAIN_ACTIVITY || clsName == XHS_INDEX_ACTIVITY) {
                            attachFoldResizeWatcher(act)
                        }
                        if (pkg == XHS_PKG && clsName == XHS_INDEX_ACTIVITY) {
                            attachXhsFix(act)
                        } else if (pkg == BILI_PKG && clsName == BILI_STORY_ACTIVITY) {
                            attachBiliStoryFix(act)
                        }
                    }
                    res
                }

            logInfo("Loaded v1.0.7 for $pkg (userId=$userId)")
        } catch (t: Throwable) {
            logInfo("Failed to hook $pkg: ${t.message}")
        }
    }

    // -------------------------------------------------------------------------
    // Fix A: Clamp GlassHostLayout reference width to actual DecorView width on fold/unfold
    // -------------------------------------------------------------------------
    private fun hookGlassHostRefWidth(host: View) {
        if (!glassRefWidthHooked.compareAndSet(false, true)) return
        try {
            val m = host.javaClass.getDeclaredMethod("getBottomBarReferenceWidth\$app")
            hook(m)
                .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                .intercept { chain ->
                    val orig = (chain.proceed() as? Int) ?: 0
                    val target = chain.thisObject as? View
                    val rootW = target?.rootView?.width ?: 0
                    if (rootW > 0 && (orig <= 0 || orig > rootW)) {
                        rootW
                    } else {
                        orig
                    }
                }
            logInfo("Hooked GlassHostLayout.getBottomBarReferenceWidth\$app")
        } catch (t: Throwable) {
            glassRefWidthHooked.set(false)
            logInfo("Failed to hook getBottomBarReferenceWidth\$app: ${t.message}")
        }
    }

    private fun attachFoldResizeWatcher(activity: Activity) {
        val decor = activity.window?.decorView ?: return
        if (!attachedFoldResize.add(activity)) {
            decor.post { refreshBottomGlassWidth(decor) }
            return
        }

        var lastDecorW = decor.width
        decor.addOnLayoutChangeListener { v, left, _, right, _, _, _, _, _ ->
            val newW = right - left
            if (newW > 0 && newW != lastDecorW) {
                lastDecorW = newW
                logInfo("Decor width changed -> $newW, refreshing bottom GlassHostLayout")
                v.post { refreshBottomGlassWidth(v) }
                v.postDelayed({ refreshBottomGlassWidth(v) }, 220L)
                v.postDelayed({ refreshBottomGlassWidth(v) }, 600L)
            }
        }
        decor.post { refreshBottomGlassWidth(decor) }
    }

    private fun refreshBottomGlassWidth(decor: View) {
        val decorW = decor.width
        val decorH = decor.height
        if (decorW <= 0 || decorH <= 0) return

        val density = decor.resources.displayMetrics.density
        val sidePad = (14f * density).toInt()
        val maxAllowedW = (decorW - sidePad * 2).coerceAtLeast(240)

        visitAllByClassName(decor, GLASS_HOST_CLASS) { host ->
            if (host.top < decorH / 2 && host.bottom < decorH / 2) return@visitAllByClassName

            // First reset overflowing LayoutParams BEFORE asking LiquidTab to recalculate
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

            // Now let LiquidTab recompute its internal tab spacing & backdrop for the new width
            try {
                val m = host.javaClass.getDeclaredMethod("updateHostLayoutForConfig")
                m.isAccessible = true
                m.invoke(host)
            } catch (_: Throwable) {
            }

            // Post-check clamp in case updateHostLayoutForConfig still exceeded decorW
            val lpAfter = host.layoutParams
            if (lpAfter != null && lpAfter.width > maxAllowedW) {
                lpAfter.width = maxAllowedW
                host.layoutParams = lpAfter
            }
            host.requestLayout()
        }
    }

    // -------------------------------------------------------------------------
    // Fix B: Primary Bilibili (User 0) — disable LiquidTab top-bar overlay & Session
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
    // Fix C: Xiaohongshu top-right native search pill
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
    // Fix D: Bilibili portrait StoryVideoActivity danmaku bar during comments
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
