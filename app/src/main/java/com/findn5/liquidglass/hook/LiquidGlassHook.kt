package com.findn5.liquidglass.hook

import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.RuntimeShader
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.findn5.liquidglass.GlassConfig
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.XposedModuleInterface
import java.lang.reflect.Method
import java.util.Collections
import java.util.WeakHashMap
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

class LiquidGlassHook : XposedModule() {

    companion object {
        private const val TAG = "FindN5LiquidGlass"
        private const val MODULE_PKG = "com.findn5.liquidglass"
        private val TARGET_PKGS = setOf(
            "com.android.systemui",
            "com.android.launcher",
            "com.coloros.assistantscreen"
        )

        // Exact anchor strings verified from OPPO Find N5 SystemUI.apk & Launcher.apk
        private const val MAIN_SIGNATURE = "half4 main(float2 position) {"
        private const val RETURN_ANCHOR = "return outputCol"

        // Star-Island (AstraFlow) glass rim enhancement injected safely right before return
        private const val ISLAND_RET_92 = "return surface * (1.0 - coverage) + half4(coverage);"
        private const val ISLAND_RET_92_NATIVE = "return mix(surface, color, uEffectAlpha) * coverage;"
        private const val ISLAND_RET_93 = "return half4(color.rgb * uSurfaceColor.a, uSurfaceColor.a);"

        private const val ISLAND_HEADER = """
uniform float4 u_lgParams;
uniform float4 u_lgParams2;
"""

        private const val ISLAND_GLASS_RIM_PATCH = """
        // [FindN5LiquidGlass] 3D Crystal Liquid Glass for AstraFlow (collapsed pill + expanded card)
        float lgEdge = max(-d, 0.0);
        float lgMinHalf = min(rectData.halfSize.x, rectData.halfSize.y);
        float lgIsPill = 1.0 - smoothstep(72.0, 132.0, rectData.halfSize.y);
        float lgBevel = max(min(u_lgParams.y * mix(1.0, 1.15, lgIsPill), lgMinHalf * mix(0.45, 0.72, lgIsPill)), 6.0);
        float lgT = clamp(lgEdge / lgBevel, 0.0, 1.0);
        float lgInvT = 1.0 - lgT;

        float2 lgDir = rectData.pos / max(rectData.halfSize, float2(1.0));
        float lgLen = length(lgDir);
        float2 lgN = lgLen > 0.001 ? (lgDir / lgLen) : float2(0.0, -1.0);
        float2 lgL = normalize(float2(0.58, 0.81));
        float lgNdl1 = max(dot(lgN, -lgL), 0.0);
        float lgNdl2 = max(dot(lgN,  lgL), 0.0);

        float lgOuterRim = smoothstep(mix(2.8, 3.6, lgIsPill), 0.0, lgEdge);
        float lgSharpRim = smoothstep(mix(1.3, 1.6, lgIsPill), 0.0, lgEdge);
        float lgInnerBand = smoothstep(lgBevel * 0.62, lgBevel * 0.16, lgEdge) * smoothstep(0.6, lgBevel * 0.16, lgEdge);
        float lgFresnel = pow(lgInvT, mix(3.0, 2.2, lgIsPill)) * mix(0.24, 0.42, lgIsPill);

        // Subtle curved top-edge glass sheen on collapsed pill
        float lgTopSheen = lgIsPill * smoothstep(0.15, 0.95, lgDir.y) * pow(lgInvT, 1.5) * 0.28;

        float lgSpec = (pow(lgNdl1, 2.0) * lgOuterRim * mix(0.85, 1.05, lgIsPill)
                      + pow(lgNdl1, 5.0) * lgSharpRim * mix(0.75, 0.95, lgIsPill)
                      + pow(lgNdl2, 2.5) * lgOuterRim * mix(0.48, 0.66, lgIsPill)
                      + pow(lgNdl2, 4.8) * lgSharpRim * mix(0.38, 0.52, lgIsPill)
                      + lgFresnel * (0.42 + 0.58 * lgNdl1)
                      + lgTopSheen) * max(uEffectAlpha, lgIsPill * 0.85) * u_lgParams.w * u_lgParams2.y;

        // Prismatic chromatic dispersion along curved glass rim (Dispersion slider u_lgParams.z)
        float lgDispAmt = clamp(u_lgParams.z * mix(1.4, 1.75, lgIsPill), 0.0, 1.0);
        half3 lgPrism = mix(
            half3(1.0),
            clamp(half3(0.78, 0.95, 1.0) * half(lgNdl1) + half3(1.0, 0.82, 0.96) * half(lgNdl2) + half3(0.95) * half(1.0 - max(lgNdl1, lgNdl2)), half3(0.75), half3(1.12)),
            half(lgDispAmt)
        );

        half4 lgBaseOut = __ORIG_RET_EXPR__;
        // Collapsed pill uses clearer crystal body so cross-window blur shines through vividly
        half lgMinBody = mix(half(0.55), half(0.34), half(lgIsPill));
        half lgBodyScale = mix(lgMinBody, half(1.0), clamp(half(u_lgParams2.x * 2.2), half(0.0), half(1.0)));
        half lgEdgeAlpha = clamp(half(lgOuterRim * 0.85 + lgFresnel * 0.45), half(0.0), half(1.0));
        half lgAlpha = clamp(lgBaseOut.a * mix(lgBodyScale, half(1.0), lgEdgeAlpha) + half(lgSpec * 0.68), half(0.0), half(1.0));
        half3 lgRgb = lgBaseOut.rgb * (half(1.0) - half(lgInnerBand * mix(0.18, 0.26, lgIsPill) * u_lgParams2.y));
        lgRgb = clamp(lgRgb + lgPrism * half(lgSpec * 0.88), half3(0.0), half3(1.0));
        return half4(lgRgb, lgAlpha);
"""

        private const val AGSL_HEADER_AND_HELPERS = """
uniform float4 u_lgParams;
uniform float4 u_lgParams2;

float lgSdRoundBox(float2 p, float2 b, float r) {
    float2 q = abs(p) - b + float2(r);
    return min(max(q.x, q.y), 0.0) + length(max(q, float2(0.0))) - r;
}

float2 lgCalcNormal(float2 p, float2 b, float r) {
    float2 e = float2(1.0, 0.0);
    float dx = lgSdRoundBox(p + e.xy, b, r) - lgSdRoundBox(p - e.xy, b, r);
    float dy = lgSdRoundBox(p + e.yx, b, r) - lgSdRoundBox(p - e.yx, b, r);
    float2 g = float2(dx, dy);
    float len = length(g);
    return len > 0.0001 ? (g / len) : float2(0.0, -1.0);
}
"""

        private const val AGSL_REFRACT_BODY = """
    if (u_lgParams2.y > 0.5 && u_lgParams.x > 0.001 && min(rectData.halfSize.x, rectData.halfSize.y) < 750.0) {
        float lgR = min(rectData.coner, min(rectData.halfSize.x, rectData.halfSize.y));
        float lgD = __LG_SDF_EXPR__;
        if (lgD <= 0.5) {
            float lgEdge = max(-lgD, 0.0);
            float lgBevel = max(min(u_lgParams.y, min(rectData.halfSize.x, rectData.halfSize.y)), 1.0);
            float lgT = clamp(lgEdge / lgBevel, 0.0, 1.0);
            float lgInvT = 1.0 - lgT;
            float lgSlope = pow(lgInvT, 1.65) * 2.4;
            float2 lgN = lgCalcNormal(rectData.pos, rectData.halfSize, min(lgR * 0.65, min(rectData.halfSize.x, rectData.halfSize.y)));

            float lgShiftMag = lgBevel * u_lgParams.x * 2.55;
            float2 lgShiftCoords = -lgN * lgSlope * lgShiftMag;
            float2 lgCenterNorm = rectData.pos / max(rectData.halfSize, float2(1.0));
            lgShiftCoords += -lgCenterNorm * lgInvT * 8.0 * u_lgParams.x;

            float2 lgShiftPos = float2(lgShiftCoords.x, -lgShiftCoords.y);
            float lgDisp = u_lgParams.z * 1.25;

            float2 lgPosR = position + lgShiftPos * (1.0 + lgDisp);
            float2 lgPosG = position + lgShiftPos;
            float2 lgPosB = position + lgShiftPos * (1.0 - lgDisp);

            float2 lgMapR = (uMatrix * float3((lgPosR - matrixTrans) / matrixScale / matrixScale, 0.0)).xy;
            float2 lgMapG = (uMatrix * float3((lgPosG - matrixTrans) / matrixScale / matrixScale, 0.0)).xy;
            float2 lgMapB = (uMatrix * float3((lgPosB - matrixTrans) / matrixScale / matrixScale, 0.0)).xy;

            half3 lgRef = half3(
                uniBDFBitmap.eval(lgMapR).r,
                uniBDFBitmap.eval(lgMapG).g,
                uniBDFBitmap.eval(lgMapB).b
            );

            // Vivid chromatic saturation along the curved glass rim (prism color bending!)
            half lgBgLuma = dot(lgRef, half3(0.2126, 0.7152, 0.0722));
            half lgSat = mix(half(1.12), half(1.48), half(lgInvT));
            lgRef = mix(half3(lgBgLuma), lgRef, lgSat);

            // Keep glass genuinely crystal-transparent; preserve:
            // 1) vivid colored active tiles (e.g. blue/green/orange toggles)
            // 2) vertical volume/brightness sliders so the progress bar is ALWAYS clearly visible!
            half3 lgOrig = outputCol.rgb;
            half lgOrigChroma = max(lgOrig.r, max(lgOrig.g, lgOrig.b)) - min(lgOrig.r, min(lgOrig.g, lgOrig.b));
            half lgColorKeep = smoothstep(half(0.14), half(0.42), lgOrigChroma) * half(0.45);
            bool lgIsVerticalSlider = rectData.halfSize.y > rectData.halfSize.x * 1.45;
            half lgKeep = lgIsVerticalSlider ? max(lgColorKeep, half(0.82)) : lgColorKeep;
            lgRef = mix(lgRef, lgOrig, lgKeep);

            // Subtle 3D glass thickness dark refraction groove just inside the outer bright rim
            float lgGroove = smoothstep(lgBevel * 0.48, lgBevel * 0.14, lgEdge) * smoothstep(0.5, lgBevel * 0.14, lgEdge);
            lgRef *= (half(1.0) - half(lgGroove * 0.14 * min(u_lgParams.x + 0.25, 1.2)));

            // Controlled glass tint (never blows out to solid white)
            half lgFinalLuma = dot(lgRef, half3(0.2126, 0.7152, 0.0722));
            half lgOverBright = smoothstep(half(0.60), half(0.92), lgFinalLuma);
            lgRef *= mix(half(1.0), half(0.86), lgOverBright);
            half lgDarkFactor = clamp(half(1.0) - smoothstep(half(0.30), half(0.65), lgFinalLuma), half(0.0), half(1.0));
            lgRef = mix(lgRef, half3(0.90, 0.95, 1.0), half(u_lgParams2.x) * lgDarkFactor * half(0.28));

            // Crisp double-sided glass rim specular + prismatic edge tint
            float lgRim = smoothstep(3.0, 0.0, lgEdge);
            float lgFine = smoothstep(1.4, 0.0, lgEdge);
            float2 lgL = normalize(float2(0.65, 0.76));
            float lgNdl1 = max(dot(lgN, -lgL), 0.0);
            float lgNdl2 = max(dot(lgN,  lgL), 0.0);

            float lgSpecRaw = (pow(lgNdl1, 2.4) * lgRim * 0.72 + pow(lgNdl1, 6.5) * lgFine * 0.62
                             + pow(lgNdl2, 2.8) * lgRim * 0.34 + pow(lgNdl2, 5.5) * lgFine * 0.26)
                             * u_lgParams.w;

            half lgSpecAmt = half(lgSpecRaw) * mix(half(0.95), half(0.28), lgOverBright);
            half3 lgSpecCol = half3(1.0) + half3(0.14, 0.03, -0.14) * half(u_lgParams.z * (lgNdl1 - lgNdl2));
            half3 lgOut = lgRef + (half3(1.0) - lgRef) * lgSpecCol * clamp(lgSpecAmt, half(0.0), half(0.80));
            outputCol = half4(clamp(lgOut, half3(0.0), half3(1.0)), outputCol.a);
        }
    }
"""
    }

    private val validatedShaderCache = ConcurrentHashMap<Int, Boolean>()

    // Live in-memory config updated instantly via broadcast
    @Volatile private var curEnabled: Boolean = GlassConfig.PRESET_IOS26.enabled
    @Volatile private var curRefraction: Float = GlassConfig.PRESET_IOS26.refraction
    @Volatile private var curBevel: Float = GlassConfig.PRESET_IOS26.bevelPx
    @Volatile private var curDispersion: Float = GlassConfig.PRESET_IOS26.dispersion
    @Volatile private var curSpecular: Float = GlassConfig.PRESET_IOS26.specular
    @Volatile private var curTint: Float = GlassConfig.PRESET_IOS26.tint
    @Volatile private var curBlurScale: Float = GlassConfig.PRESET_IOS26.blurScale

    private val configVersion = AtomicLong(1L)
    private val receiverRegistered = AtomicBoolean(false)
    private val shaderVersions = Collections.synchronizedMap(WeakHashMap<RuntimeShader, Long>())

    private fun loadClassOrNull(cl: ClassLoader, name: String): Class<*>? {
        return try {
            cl.loadClass(name)
        } catch (_: Throwable) {
            null
        }
    }

    private fun safeHook(method: Method, block: (XposedInterface.Chain) -> Any?) {
        try {
            hook(method)
                .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                .intercept { chain -> block(chain) }
        } catch (t: Throwable) {
            Log.w(TAG, "Hook failed on ${method.declaringClass.simpleName}.${method.name}: ${t.message}")
        }
    }

    override fun onPackageReady(param: XposedModuleInterface.PackageReadyParam) {
        val pkg = param.packageName
        val cl = param.classLoader

        if (pkg == MODULE_PKG) {
            val mainAct = loadClassOrNull(cl, "com.findn5.liquidglass.MainActivity") ?: return
            try {
                val m = mainAct.getDeclaredMethod("isModuleActive")
                safeHook(m) { true }
            } catch (_: Throwable) {
            }
            return
        }

        if (pkg !in TARGET_PKGS) return

        Log.i(TAG, "Loading FindN5LiquidGlass (API 102) in $pkg")
        hookLiveConfigReceiver()
        hookSafeBlurRadius(cl)
        hookShaderBuilder(cl)
        hookDrawableShaderUniforms(cl)
        if (pkg == "com.android.systemui") {
            hookAstraFlowIslandRim()
            hookKeepBlurInPowerSave()
            hookHideFullscreenThreeDots(cl)
            hookSystemUiMaterialIcons()
        } else if (pkg == "com.android.launcher") {
            hookLauncherTaskbarGlass(cl)
        }
    }

    private fun hookLauncherTaskbarGlass(classLoader: ClassLoader) {
        // 1. Scale Taskbar BlurProperties blurRadius with curBlurScale
        loadClassOrNull(
            classLoader,
            "com.android.launcher3.taskbar.background.TransientTaskbarBlurBackgroundView\$BlurProperties"
        )?.let { propsCls ->
            try {
                val setter = propsCls.getDeclaredMethod("setBlurRadius", Int::class.javaPrimitiveType)
                safeHook(setter) { chain ->
                    if (curEnabled && curBlurScale < 0.99f) {
                        val r = chain.getArg(0) as? Int
                        if (r != null && r > 0) {
                            val newR = if (curBlurScale <= 0.01f) 0 else maxOf(2, (r * curBlurScale).toInt())
                            return@safeHook chain.proceed(arrayOf(newR))
                        }
                    }
                    chain.proceed()
                }
                Log.i(TAG, "Hooked Taskbar BlurProperties.setBlurRadius")
            } catch (t: Throwable) {
                Log.w(TAG, "Failed to hook Taskbar BlurProperties: ${t.message}")
            }
        }

        // 2. Reduce muddy grey blendColorAlpha & keep stroke/shadow crisp on Taskbar glass
        loadClassOrNull(
            classLoader,
            "com.android.launcher3.taskbar.background.TransientTaskbarBlurBackgroundView"
        )?.let { tbCls ->
            try {
                val blendField = tbCls.getDeclaredField("blendColorAlpha").apply { isAccessible = true }
                val strokeField = tbCls.getDeclaredField("enableStrokeAndShadow").apply { isAccessible = true }
                for (m in tbCls.declaredMethods) {
                    if (m.name == "onApplyBlurProperties" || m.name == "updateBackgroundView") {
                        safeHook(m) { chain ->
                            if (curEnabled) {
                                try {
                                    val target = chain.thisObject
                                    if (target != null) {
                                        val curAlpha = blendField.getFloat(target)
                                        val maxAllowed = (curTint * 0.9f).coerceIn(0.04f, 0.35f)
                                        if (curAlpha > maxAllowed) {
                                            blendField.setFloat(target, maxAllowed)
                                        }
                                        strokeField.setBoolean(target, true)
                                    }
                                } catch (_: Throwable) {
                                }
                            }
                            chain.proceed()
                        }
                    }
                }
                Log.i(TAG, "Hooked TransientTaskbarBlurBackgroundView glass clarity")
            } catch (t: Throwable) {
                Log.w(TAG, "Failed to hook TransientTaskbarBlurBackgroundView: ${t.message}")
            }
        }
    }

    private fun hookAstraFlowIslandRim() {
        try {
            val ctor = RuntimeShader::class.java.getDeclaredConstructor(String::class.java)
            hook(ctor)
                .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                .intercept { chain ->
                    if (!curEnabled) return@intercept chain.proceed()
                    val src = chain.getArg(0) as? String ?: return@intercept chain.proceed()
                    if (!src.contains("uSurfaceColor") ||
                        !src.contains("u_edgeArray") ||
                        !src.contains("uEffectAlpha") ||
                        !src.contains("rectData.coner") ||
                        src.contains("lgOuterRim")
                    ) {
                        return@intercept chain.proceed()
                    }

                    var patched = src
                    var hit = false
                    if (patched.contains(ISLAND_RET_92)) {
                        val rep = ISLAND_GLASS_RIM_PATCH.replace(
                            "__ORIG_RET_EXPR__",
                            "surface * (1.0 - coverage) + half4(coverage)"
                        )
                        patched = patched.replace(ISLAND_RET_92, rep)
                        hit = true
                    }
                    if (patched.contains(ISLAND_RET_92_NATIVE)) {
                        val rep = ISLAND_GLASS_RIM_PATCH.replace(
                            "__ORIG_RET_EXPR__",
                            "mix(surface, color, uEffectAlpha) * coverage"
                        )
                        patched = patched.replace(ISLAND_RET_92_NATIVE, rep)
                        hit = true
                    }
                    if (patched.contains(ISLAND_RET_93)) {
                        val rep = ISLAND_GLASS_RIM_PATCH.replace(
                            "__ORIG_RET_EXPR__",
                            "half4(color.rgb * uSurfaceColor.a, uSurfaceColor.a)"
                        )
                        patched = patched.replace(ISLAND_RET_93, rep)
                        hit = true
                    }
                    if (!hit) return@intercept chain.proceed()
                    patched = ISLAND_HEADER + patched

                    try {
                        val res = chain.proceed(arrayOf(patched))
                        (chain.thisObject as? RuntimeShader)?.let { sh ->
                            pushLiquidGlassUniforms(sh, configVersion.get())
                        }
                        res
                    } catch (e: Throwable) {
                        Log.w(TAG, "AstraFlow island rim patch fallback: ${e.message}")
                        chain.proceed()
                    }
                }
            Log.i(TAG, "Hooked AstraFlow island 3D glass rim")
        } catch (t: Throwable) {
            Log.w(TAG, "Failed to hook AstraFlow island rim: ${t.message}")
        }
    }

    private fun registerReceiverOnContext(ctx: Context) {
        if (!receiverRegistered.compareAndSet(false, true)) return
        try {
            val appCtx = ctx.applicationContext ?: ctx
            val filter = IntentFilter(GlassConfig.ACTION_UPDATE_CONFIG)
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(context: Context?, intent: Intent?) {
                    if (intent == null) return
                    val def = GlassConfig.PRESET_IOS26
                    curEnabled = intent.getBooleanExtra(GlassConfig.KEY_ENABLED, def.enabled)
                    curRefraction = intent.getFloatExtra(GlassConfig.KEY_REFRACTION, def.refraction)
                    curBevel = intent.getFloatExtra(GlassConfig.KEY_BEVEL, def.bevelPx)
                    curDispersion = intent.getFloatExtra(GlassConfig.KEY_DISPERSION, def.dispersion)
                    curSpecular = intent.getFloatExtra(GlassConfig.KEY_SPECULAR, def.specular)
                    curTint = intent.getFloatExtra(GlassConfig.KEY_TINT, def.tint)
                    curBlurScale = intent.getFloatExtra(GlassConfig.KEY_BLUR_SCALE, def.blurScale)
                    val newVer = configVersion.incrementAndGet()
                    val snapshot = synchronized(shaderVersions) { shaderVersions.keys.toList() }
                    for (sh in snapshot) {
                        pushLiquidGlassUniforms(sh, newVer)
                    }
                    Log.i(TAG, "Live config applied in ${appCtx.packageName}: enabled=$curEnabled ref=$curRefraction bevel=$curBevel disp=$curDispersion spec=$curSpecular tint=$curTint blur=$curBlurScale (refreshed ${snapshot.size} shaders)")
                }
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                appCtx.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED)
            } else {
                @Suppress("DEPRECATION")
                appCtx.registerReceiver(receiver, filter)
            }
            Log.i(TAG, "Live config receiver registered in ${appCtx.packageName}")
        } catch (t: Throwable) {
            receiverRegistered.set(false)
            Log.w(TAG, "Failed to register receiver on context: ${t.message}")
        }
    }

    private fun tryRegisterFromActivityThread(): Boolean {
        return try {
            val at = Class.forName("android.app.ActivityThread")
            val app = at.getMethod("currentApplication").invoke(null) as? Application
            if (app != null) {
                registerReceiverOnContext(app)
                true
            } else {
                false
            }
        } catch (_: Throwable) {
            false
        }
    }

    private fun hookLiveConfigReceiver() {
        // 1. Try immediately (in API 102 onPackageReady, Application may already exist!)
        if (tryRegisterFromActivityThread()) return

        // 2. Retry shortly on main looper once Application finishes binding
        try {
            Handler(Looper.getMainLooper()).postDelayed({
                if (!receiverRegistered.get()) tryRegisterFromActivityThread()
            }, 1500L)
        } catch (_: Throwable) {
        }

        // 3. Also hook Application.onCreate as backup
        try {
            val onCreate = Application::class.java.getDeclaredMethod("onCreate")
            safeHook(onCreate) { chain ->
                val res = chain.proceed()
                (chain.thisObject as? Application)?.let { registerReceiverOnContext(it) }
                res
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Failed to hook Application.onCreate: ${t.message}")
        }
    }

    private fun hookSafeBlurRadius(classLoader: ClassLoader) {
        // 1. BlurConfig.getBlurRadius()
        loadClassOrNull(classLoader, "com.oplusos.systemui.common.blurability.BlurConfig")?.let { clazz ->
            try {
                val m = clazz.getDeclaredMethod("getBlurRadius")
                safeHook(m) { chain ->
                    val res = chain.proceed()
                    if (curEnabled && curBlurScale < 0.99f && res is Int && res > 4) {
                        maxOf(4, (res * curBlurScale).toInt())
                    } else {
                        res
                    }
                }
            } catch (_: Throwable) {
            }
        }

        // 2. BackgroundBlurDrawable.setBlurRadius(int) (dialog backdrop blur)
        loadClassOrNull(classLoader, "com.android.internal.graphics.drawable.BackgroundBlurDrawable")?.let { clazz ->
            try {
                val m = clazz.getDeclaredMethod("setBlurRadius", Int::class.javaPrimitiveType)
                safeHook(m) { chain ->
                    if (curEnabled && curBlurScale < 0.99f) {
                        val r = chain.getArg(0) as? Int
                        if (r != null && r > 0) {
                            val newR = if (curBlurScale <= 0.01f) 0 else maxOf(1, (r * curBlurScale).toInt())
                            return@safeHook chain.proceed(arrayOf(newR))
                        }
                    }
                    chain.proceed()
                }
            } catch (_: Throwable) {
            }
        }

        // 3. SystemUI & OPPO Motion BlurUtils.applyBlur(ViewRootImpl, int radius, ...)
        val blurUtilsClasses = listOf(
            "com.android.systemui.statusbar.BlurUtils",
            "com.oplusos.systemui.common.blurability.motion.BlurUtils"
        )
        for (clsName in blurUtilsClasses) {
            loadClassOrNull(classLoader, clsName)?.let { clazz ->
                for (m in clazz.declaredMethods) {
                    if (m.name == "applyBlur" && m.parameterTypes.size >= 2 && m.parameterTypes[1] == Int::class.javaPrimitiveType) {
                        safeHook(m) { chain ->
                            if (curEnabled && curBlurScale < 0.99f) {
                                val r = chain.getArg(1) as? Int
                                if (r != null && r > 0) {
                                    val args = chain.args.toTypedArray()
                                    args[1] = if (curBlurScale <= 0.01f) 0 else maxOf(1, (r * curBlurScale).toInt())
                                    return@safeHook chain.proceed(args)
                                }
                            }
                            chain.proceed()
                        }
                    }
                }
            }
        }
    }

    private fun hookShaderBuilder(classLoader: ClassLoader) {
        val candidates = listOf(
            "com.oplus.posteffect.agsl.BlurDrawableShaderBaseStringKt" to "buildShaderString",
            "com.oplus.posteffect.agsl.a" to "a"
        )
        for ((clsName, methodName) in candidates) {
            val clazz = loadClassOrNull(classLoader, clsName) ?: continue
            for (m in clazz.declaredMethods) {
                if (m.name != methodName) continue
                if (m.parameterTypes.firstOrNull() != StringBuilder::class.java) continue
                safeHook(m) { chain ->
                    val res = chain.proceed()
                    try {
                        val sb = chain.getArg(0) as? StringBuilder
                        if (sb != null) patchShaderStringBuilder(sb)
                    } catch (_: Throwable) {
                    }
                    res
                }
                Log.i(TAG, "Hooked shader builder: $clsName.$methodName")
            }
        }
    }

    private fun patchShaderStringBuilder(sb: StringBuilder) {
        val original = sb.toString()
        if (!original.contains("uniBDFBitmap") ||
            !original.contains("uMatrix") ||
            !original.contains("uMatrixParams") ||
            !original.contains("matrixScale") ||
            !original.contains("matrixTrans") ||
            !original.contains("rectData") ||
            !original.contains(MAIN_SIGNATURE) ||
            !original.contains(RETURN_ANCHOR) ||
            original.contains("u_lgParams")
        ) {
            return
        }

        val mainIdx = original.indexOf(MAIN_SIGNATURE)
        val returnIdx = original.lastIndexOf(RETURN_ANCHOR)
        if (mainIdx < 0 || returnIdx <= mainIdx) return

        val mainBody = original.substring(mainIdx, returnIdx)
        val sdfCandidates = buildList {
            if (mainBody.contains("shapeResult.sdf")) add("shapeResult.sdf")
            if (mainBody.contains("sdf =") || mainBody.contains("float sdf")) add("sdf")
            add("lgSdRoundBox(rectData.pos, rectData.halfSize, lgR)")
        }

        var chosenPatched: String? = null
        for (sdfExpr in sdfCandidates) {
            val body = AGSL_REFRACT_BODY.replace("__LG_SDF_EXPR__", sdfExpr)
            val candidate = buildString(original.length + 2400) {
                append(original, 0, mainIdx)
                append(AGSL_HEADER_AND_HELPERS)
                append('\n')
                append(original, mainIdx, returnIdx)
                append('\n')
                append(body)
                append('\n')
                append(original, returnIdx, original.length)
            }
            val key = candidate.hashCode()
            val isValid = validatedShaderCache.getOrPut(key) {
                try {
                    RuntimeShader(candidate)
                    true
                } catch (e: Throwable) {
                    Log.w(TAG, "Skip shader candidate ($sdfExpr): ${e.message}")
                    false
                }
            }
            if (isValid) {
                chosenPatched = candidate
                break
            }
        }
        val finalPatched = chosenPatched ?: return

        sb.setLength(0)
        sb.append(finalPatched)
    }

    private fun hookDrawableShaderUniforms(classLoader: ClassLoader) {
        // 1. SystemUI DrawableShader (unobfuscated)
        loadClassOrNull(classLoader, "com.oplus.posteffect.agsl.DrawableShader")?.let { clazz ->
            for (m in clazz.declaredMethods) {
                if (m.name == "setBaseUniform" && m.parameterTypes.firstOrNull() == RuntimeShader::class.java) {
                    safeHook(m) { chain ->
                        val res = chain.proceed()
                        (chain.getArg(0) as? RuntimeShader)?.let {
                            pushLiquidGlassUniforms(it, configVersion.get())
                        }
                        res
                    }
                } else if ((m.name == "getShaderDirect" || m.name == "getShaderOrNull") && m.returnType == RuntimeShader::class.java) {
                    safeHook(m) { chain ->
                        val res = chain.proceed()
                        (res as? RuntimeShader)?.let { sh ->
                            val ver = configVersion.get()
                            if (shaderVersions[sh] != ver) {
                                pushLiquidGlassUniforms(sh, ver)
                            }
                        }
                        res
                    }
                }
            }
            Log.i(TAG, "Hooked SystemUI DrawableShader uniforms")
        }

        // 2. ColorOS 17 Launcher DrawableShader (R8-obfuscated to com.oplus.posteffect.agsl.b)
        loadClassOrNull(classLoader, "com.oplus.posteffect.agsl.b")?.let { clazz ->
            for (m in clazz.declaredMethods) {
                if (m.parameterTypes.firstOrNull() == RuntimeShader::class.java) {
                    safeHook(m) { chain ->
                        val res = chain.proceed()
                        (chain.getArg(0) as? RuntimeShader)?.let {
                            pushLiquidGlassUniforms(it, configVersion.get())
                        }
                        res
                    }
                } else if (m.returnType == RuntimeShader::class.java) {
                    safeHook(m) { chain ->
                        val res = chain.proceed()
                        (res as? RuntimeShader)?.let { sh ->
                            val ver = configVersion.get()
                            if (shaderVersions[sh] != ver) {
                                pushLiquidGlassUniforms(sh, ver)
                            }
                        }
                        res
                    }
                }
            }
            Log.i(TAG, "Hooked Launcher agsl.b uniforms")
        }
    }

    /**
     * Keep cross-window blur enabled in SystemUI (including AstraFlow / Star-Island)
     * even when Android Power Save Mode (low_power=1) is enabled.
     */
    private fun hookKeepBlurInPowerSave() {
        try {
            val clazz = Class.forName("android.view.CrossWindowBlurListeners")
            val isEnabled = clazz.getDeclaredMethod("isCrossWindowBlurEnabled")
            safeHook(isEnabled) { true }
            for (m in clazz.declaredMethods) {
                if (m.name.startsWith("notifyListener") &&
                    m.parameterTypes.lastOrNull() == Boolean::class.javaPrimitiveType
                ) {
                    val boolIdx = m.parameterTypes.size - 1
                    safeHook(m) { chain ->
                        val newArgs = chain.args.toTypedArray()
                        newArgs[boolIdx] = true
                        chain.proceed(newArgs)
                    }
                }
            }
            Log.i(TAG, "Hooked CrossWindowBlurListeners to keep blur enabled in Power Save Mode")
        } catch (t: Throwable) {
            Log.w(TAG, "hookKeepBlurInPowerSave failed: ${t.message}")
        }
    }

    /**
     * Hide ColorOS unfolded fullscreen & split-screen top 3-dot handle (mCaptionHandle)
     * so it doesn't bleed through the translucent Star-Island glass pill, while keeping
     * floating-window handles untouched.
     */
    private fun hookHideFullscreenThreeDots(classLoader: ClassLoader) {
        val clazz = loadClassOrNull(
            classLoader,
            "com.android.wm.shell.windowdecor.viewholder.FullscreenCaptionHandleViewHolder"
        ) ?: return
        try {
            val handleField = clazz.getDeclaredField("mCaptionHandle").apply { isAccessible = true }
            val hideHandle: (Any?) -> Unit = { holder ->
                try {
                    val v = if (holder != null) handleField.get(holder) as? android.view.View else null
                    if (v != null) {
                        v.alpha = 0f
                        v.visibility = android.view.View.INVISIBLE
                    }
                } catch (_: Throwable) {
                }
            }

            for (ctor in clazz.declaredConstructors) {
                try {
                    hook(ctor)
                        .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                        .intercept { chain ->
                            val res = chain.proceed()
                            hideHandle(chain.thisObject)
                            res
                        }
                } catch (_: Throwable) {
                }
            }

            val targetMethods = setOf(
                "updateFullscreenTaskIndicatorVisibility",
                "showEnterAnimIfNeed",
                "showSplitHintAnim",
                "startHandleViewAnimator",
                "bindData"
            )
            for (m in clazz.declaredMethods) {
                if (m.name in targetMethods) {
                    safeHook(m) { chain ->
                        val res = chain.proceed()
                        hideHandle(chain.thisObject)
                        res
                    }
                }
            }
            Log.i(TAG, "Hooked FullscreenCaptionHandleViewHolder to hide fullscreen/split 3-dot handle")
        } catch (t: Throwable) {
            Log.w(TAG, "hookHideFullscreenThreeDots failed: ${t.message}")
        }
    }

    /**
     * Force ColorOS UX icon theme to THEME_MATERIAL ("材料") + ART+ redrawn third-party icons
     * ONLY inside com.android.systemui (so Star-Island / AstraFlow uses Material + ART+ icons
     * while com.android.launcher keeps "彩昼").
     */
    private fun hookSystemUiMaterialIcons() {
        try {
            val themeCls = Class.forName("android.app.OplusUxIconConstants\$IconTheme")
            val materialTheme = themeCls.getField("THEME_MATERIAL").getInt(null)
            val cfgCls = Class.forName("android.app.OplusIconConfig")

            val setTheme = cfgCls.getDeclaredMethod("setTheme", Int::class.javaPrimitiveType)
            safeHook(setTheme) { chain ->
                chain.proceed(arrayOf(materialTheme))
            }

            val getTheme = cfgCls.getDeclaredMethod("getTheme")
            safeHook(getTheme) { materialTheme }

            val setArtPlusOn = cfgCls.getDeclaredMethod("setArtPlusOn", Boolean::class.javaPrimitiveType)
            safeHook(setArtPlusOn) { chain ->
                chain.proceed(arrayOf(true))
            }

            val isArtPlusOn = cfgCls.getDeclaredMethod("isArtPlusOn")
            safeHook(isArtPlusOn) { true }

            // Also hook OplusUxIconConfigParser.parseConfig so upstream local `theme` & `artPlus`
            // bitfield branches (bits 4..7 = theme, bits 8..11 = artPlus) run the full Material+ART+ path!
            val parserCls = Class.forName("android.app.OplusUxIconConfigParser")
            val extraCfgCls = Class.forName("oplus.content.res.OplusExtraConfiguration")
            val uxCfgField = extraCfgCls.getField("mUxIconConfig")
            val loggedOnce = AtomicBoolean(false)
            for (m in parserCls.declaredMethods) {
                if (m.name == "parseConfig" && m.parameterTypes.size >= 2 && m.parameterTypes[1] == extraCfgCls) {
                    safeHook(m) { chain ->
                        val extra = chain.getArg(1)
                        if (extra != null) {
                            val orig = uxCfgField.getLong(extra)
                            val patched = (orig and (0xFFL shl 4).inv()) or
                                ((materialTheme.toLong() and 0xFL) shl 4) or
                                (1L shl 8)
                            uxCfgField.setLong(extra, patched)
                            if (loggedOnce.compareAndSet(false, true)) {
                                Log.i(
                                    TAG,
                                    "Patched SystemUI mUxIconConfig 0x${orig.toString(16)} -> 0x${patched.toString(16)} (material=$materialTheme, artPlus=1)"
                                )
                            }
                            try {
                                chain.proceed()
                            } finally {
                                uxCfgField.setLong(extra, orig)
                            }
                        } else {
                            chain.proceed()
                        }
                    }
                }
            }

            Log.i(TAG, "Hooked OplusUxIconConfigParser.parseConfig + OplusIconConfig in SystemUI (THEME_MATERIAL=$materialTheme, ArtPlusOn=true)")
        } catch (t: Throwable) {
            Log.w(TAG, "hookSystemUiMaterialIcons failed: ${t.message}")
        }
    }

    private fun pushLiquidGlassUniforms(shader: RuntimeShader, ver: Long) {
        try {
            shader.setFloatUniform("u_lgParams", curRefraction, curBevel, curDispersion, curSpecular)
            shader.setFloatUniform("u_lgParams2", curTint, if (curEnabled) 1.0f else 0.0f, 0.0f, 0.0f)
            shaderVersions[shader] = ver
        } catch (_: IllegalArgumentException) {
            shaderVersions[shader] = ver
        } catch (_: Throwable) {
        }
    }
}
