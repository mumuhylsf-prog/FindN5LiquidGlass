package com.findn5.liquidtabfix

import android.app.Activity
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
        private const val BILI_STORY_ACTIVITY = "com.bilibili.video.story.StoryVideoActivity"

        // Unique tag key for tracking views we hid so we can cleanly restore them
        private const val TAG_HIDDEN_BY_FIX = 0x5F17A801
    }

    private val attachedActivities = Collections.newSetFromMap(WeakHashMap<Activity, Boolean>())

    override fun onPackageReady(param: XposedModuleInterface.PackageReadyParam) {
        val pkg = param.packageName
        if (pkg != XHS_PKG && pkg != BILI_PKG) return
        if (!param.isFirstPackage) return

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
                        }
                    }
                    res
                }
            Log.i(TAG, "Hooked Activity.onResume for $pkg")
        } catch (t: Throwable) {
            Log.e(TAG, "Failed to hook Activity.onResume for $pkg: ${t.message}")
        }
    }

    // -------------------------------------------------------------------------
    // Fix 1: Xiaohongshu top-right native search pill (sibling of HomeTabLayout)
    // -------------------------------------------------------------------------
    private fun attachXhsFix(activity: Activity) {
        val decor = activity.window?.decorView ?: return
        if (!attachedActivities.add(activity)) {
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
        Log.i(TAG, "Attached Xiaohongshu top-right search fix to IndexActivityV2")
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

            val isTargetType = (child is TextView || child is ImageView)
            if (!isTargetType) continue

            val h = child.height
            val w = child.width
            if (w <= 0 || h !in 20..220) continue
            if (child.top > 360) continue

            // Native search pill / icon sits to the right of HomeTabLayout in the top bar
            if (child.left >= rightThreshold) {
                if (child.visibility != View.GONE) {
                    child.visibility = View.GONE
                }
                if (child.alpha != 0f) {
                    child.alpha = 0f
                }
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
        if (!attachedActivities.add(activity)) return

        val res = activity.resources
        val commentContainerId = res.getIdentifier("story_comment_container", "id", BILI_PKG)
        val danmakuLayerId = res.getIdentifier("story_ctrl_layer_danmaku", "id", BILI_PKG)

        if (commentContainerId == 0 || danmakuLayerId == 0) {
            Log.w(TAG, "Bili IDs missing: comment=$commentContainerId danmaku=$danmakuLayerId")
            return
        }

        val screenHeight = res.displayMetrics.heightPixels
        val loc = IntArray(2)
        var lastCheckMs = 0L

        fun syncDanmakuVisibility() {
            val commentOpen = isAnyIdShownOnScreen(decor, commentContainerId, screenHeight, loc)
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
                if (now - lastCheckMs >= 50L) {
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

        Log.i(TAG, "Attached Bilibili StoryVideoActivity comment-danmaku fix (commentId=$commentContainerId, danmakuId=$danmakuLayerId)")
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

    private fun isAnyIdShownOnScreen(root: View, targetId: Int, screenHeight: Int, loc: IntArray): Boolean {
        if (root.id == targetId) {
            if (root.isShown && root.width > 0 && root.height > 200) {
                root.getLocationOnScreen(loc)
                if (loc[1] < screenHeight - 100 && loc[1] + root.height > 200) {
                    return true
                }
            }
        }
        if (root is ViewGroup) {
            for (i in 0 until root.childCount) {
                if (isAnyIdShownOnScreen(root.getChildAt(i), targetId, screenHeight, loc)) {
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
