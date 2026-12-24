package com.findn5.liquidtabfix

import android.app.Activity
import android.content.res.Configuration
import android.os.Bundle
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
        private const val BILI_TOP_OVERLAY_CLASS =
            "io.github.offlineglass.hook.adapters.bilibili.BilibiliHomeLayoutHooks\$Overlay"
        private const val BILI_TOP_SESSION_CLASS =
            "io.github.offlineglass.hook.adapters.bilibili.BilibiliHomeLayoutHooks\$Session"

        private const val TAG_HIDDEN_BY_FIX = 0x5F17A801
    }

    private val attachedXhs = Collections.newSetFromMap(WeakHashMap<Activity, Boolean>())
    private val attachedBiliStory = Collections.newSetFromMap(WeakHashMap<Activity, Boolean>())
    private val attachedBiliPrimaryGuard = Collections.newSetFromMap(WeakHashMap<Activity, Boolean>())
    private val biliSessionHooked = AtomicBoolean(false)

    override fun onPackageReady(param: XposedModuleInterface.PackageReadyParam) {
        val pkg = param.packageName
        if (pkg != XHS_PKG && pkg != BILI_PKG) return
        if (!param.isFirstPackage) return

        val userId = Process.myUid() / 100000
        val isPrimaryUser = (userId == 0)
        val isDualUser = (userId == 999)

        try {
            // 1. Hook Activity.onCreate for early Bilibili setup (User 0 guard / User 999 phone top-bar mode)
            val onCreate = Activity::class.java.getDeclaredMethod("onCreate", Bundle::class.java)
            hook(onCreate)
                .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                .intercept { chain ->
                    val act = chain.thisObject as? Activity
                    if (act != null && pkg == BILI_PKG && act.javaClass.name == BILI_MAIN_ACTIVITY) {
                        if (isDualUser) {
                            clampConfigToPhoneWidth(act.resources?.configuration)
                        }
                    }
                    val res = chain.proceed()
                    if (act != null && pkg == BILI_PKG && act.javaClass.name == BILI_MAIN_ACTIVITY && isPrimaryUser) {
                        installPrimaryTopBarGuard(act)
                    }
                    res
                }

            // 2. Hook Activity.onConfigurationChanged for User 999 Bilibili (keep phone top-bar on unfold)
            if (pkg == BILI_PKG && isDualUser) {
                val onConfigChanged = Activity::class.java.getDeclaredMethod(
                    "onConfigurationChanged",
                    Configuration::class.java
                )
                hook(onConfigChanged)
                    .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept { chain ->
                        val act = chain.thisObject as? Activity
                        if (act != null && act.javaClass.name == BILI_MAIN_ACTIVITY) {
                            val newCfg = chain.getArg(0) as? Configuration
                            clampConfigToPhoneWidth(newCfg)
                            clampConfigToPhoneWidth(act.resources?.configuration)
                        }
                        chain.proceed()
                    }
            }

            // 3. Hook Activity.onResume for XHS search hide, Bili story comment fix, and User 0 fallback guard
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
                        } else if (pkg == BILI_PKG && clsName == BILI_MAIN_ACTIVITY && isPrimaryUser) {
                            installPrimaryTopBarGuard(act)
                        }
                    }
                    res
                }

            Log.i(TAG, "Hooked $pkg cleanly (userId=$userId)")
        } catch (t: Throwable) {
            Log.e(TAG, "Failed to hook $pkg: ${t.message}")
        }
    }

    // -------------------------------------------------------------------------
    // Fix 3B: Dual-App Bilibili (User 999) — keep phone screenWidthDp so Bilibili
    // inflates the 2-row top bar that LiquidTab binds its native top glass to,
    // even when cold-started on the unfolded large screen!
    // -------------------------------------------------------------------------
    private fun clampConfigToPhoneWidth(cfg: Configuration?) {
        if (cfg == null) return
        if (cfg.screenWidthDp >= 580) {
            cfg.screenWidthDp = 413
        }
        if (cfg.smallestScreenWidthDp >= 580) {
            cfg.smallestScreenWidthDp = 413
        }
    }

    // -------------------------------------------------------------------------
    // Fix 3A: Primary Bilibili (User 0) — intercept LiquidTab's BilibiliHomeLayoutHooks
    // at the source BEFORE Session.suppress() can hide/break the native top bar!
    // -------------------------------------------------------------------------
    private fun installPrimaryTopBarGuard(activity: Activity) {
        val decor = activity.window?.decorView as? ViewGroup ?: return
        if (!attachedBiliPrimaryGuard.add(activity)) {
            scanAndDisableBiliTopOverlay(decor)
            return
        }

        val listener = object : ViewGroup.OnHierarchyChangeListener {
            override fun onChildViewAdded(parent: View?, child: View?) {
                if (child == null) return
                if (child.javaClass.name == BILI_TOP_OVERLAY_CLASS) {
                    disableBiliTopOverlayAndSession(child)
                }
            }

            override fun onChildViewRemoved(parent: View?, child: View?) {}
        }

        decor.setOnHierarchyChangeListener(listener)
        val content = decor.findViewById<ViewGroup>(android.R.id.content)
        if (content != null && content !== decor) {
            content.setOnHierarchyChangeListener(listener)
        }

        scanAndDisableBiliTopOverlay(decor)
        decor.post { scanAndDisableBiliTopOverlay(decor) }
        decor.postDelayed({ scanAndDisableBiliTopOverlay(decor) }, 400L)
        Log.i(TAG, "Installed User 0 Bilibili native top-bar guard")
    }

    private fun scanAndDisableBiliTopOverlay(root: View) {
        if (root.javaClass.name == BILI_TOP_OVERLAY_CLASS) {
            disableBiliTopOverlayAndSession(root)
            return
        }
        if (root is ViewGroup) {
            for (i in 0 until root.childCount) {
                scanAndDisableBiliTopOverlay(root.getChildAt(i))
            }
        }
    }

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
                                // Short-circuit LiquidTab's Bilibili top-bar takeover on User 0
                                if (m.returnType == Boolean::class.javaPrimitiveType) false else null
                            }
                        hookedCount++
                    }
                }
                Log.i(TAG, "Short-circuited $hookedCount methods on BilibiliHomeLayoutHooks\$Session for User 0")
            } catch (t: Throwable) {
                biliSessionHooked.set(false)
                Log.w(TAG, "Failed to hook BilibiliHomeLayoutHooks\$Session: ${t.message}")
            }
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
