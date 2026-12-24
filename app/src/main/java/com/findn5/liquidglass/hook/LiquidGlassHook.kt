package com.findn5.liquidglass.hook

import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.RuntimeShader
import android.os.Build
import com.findn5.liquidglass.GlassConfig
import de.robv.android.xposed.IXposedHookLoadPackage
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XSharedPreferences
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.callbacks.XC_LoadPackage
import java.util.Collections
import java.util.WeakHashMap
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

class LiquidGlassHook : IXposedHookLoadPackage {

    companion object {
        private const val TAG = "[FindN5LiquidGlass]"
        private const val MODULE_PKG = "com.findn5.liquidglass"
        private val TARGET_PKGS = setOf("com.android.systemui", "com.android.launcher")

        // Exact anchor strings verified from OPPO Find N5 SystemUI.apk (classes.dex)
        private const val MAIN_SIGNATURE = "half4 main(float2 position) {"
        private const val RETURN_ANCHOR = "return outputCol"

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
        float lgD = lgSdRoundBox(rectData.pos, rectData.halfSize, lgR);
        float lgEdge = max(-lgD, 0.0);
        float lgBevel = max(min(u_lgParams.y, min(rectData.halfSize.x, rectData.halfSize.y)), 1.0);
        float lgT = clamp(lgEdge / lgBevel, 0.0, 1.0);
        float lgInvT = 1.0 - lgT;
        float lgSlope = pow(lgInvT, 1.65) * 2.4;
        float2 lgN = lgCalcNormal(rectData.pos, rectData.halfSize, lgR);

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

        // Keep glass genuinely crystal-transparent!
        // Because we run AFTER OPPO's doBlend/blendOptics/blendEdge, we bypass OPPO's milky whitewash & double-exposure.
        // Only preserve vivid colored active tiles (e.g. blue/green/orange toggles) subtly; keep neutral cards pure glass.
        half3 lgOrig = outputCol.rgb;
        half lgOrigChroma = max(lgOrig.r, max(lgOrig.g, lgOrig.b)) - min(lgOrig.r, min(lgOrig.g, lgOrig.b));
        half lgColorKeep = smoothstep(half(0.14), half(0.42), lgOrigChroma) * half(0.42);
        lgRef = mix(lgRef, lgOrig, lgColorKeep);

        // Subtle 3D glass thickness dark refraction groove just inside the outer bright rim
        float lgGroove = smoothstep(lgBevel * 0.48, lgBevel * 0.14, lgEdge) * smoothstep(0.5, lgBevel * 0.14, lgEdge);
        lgRef *= (half(1.0) - half(lgGroove * 0.14 * min(u_lgParams.x + 0.25, 1.2)));

        // Controlled glass tint (never blows out to solid white)
        half lgFinalLuma = dot(lgRef, half3(0.2126, 0.7152, 0.0722));
        half lgOverBright = smoothstep(half(0.60), half(0.92), lgFinalLuma);
        // Gentle highlight roll-off so white text/icons on bright backgrounds stay readable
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
"""
    }

    private var prefs: XSharedPreferences? = null
    @Volatile
    private var lastReloadMs: Long = 0L
    private val validatedShaderCache = ConcurrentHashMap<Int, Boolean>()

    // Live in-memory config updated instantly via broadcast (fallback to XSharedPreferences on cold start)
    @Volatile private var curEnabled: Boolean = GlassConfig.PRESET_IOS26.enabled
    @Volatile private var curRefraction: Float = GlassConfig.PRESET_IOS26.refraction
    @Volatile private var curBevel: Float = GlassConfig.PRESET_IOS26.bevelPx
    @Volatile private var curDispersion: Float = GlassConfig.PRESET_IOS26.dispersion
    @Volatile private var curSpecular: Float = GlassConfig.PRESET_IOS26.specular
    @Volatile private var curTint: Float = GlassConfig.PRESET_IOS26.tint
    @Volatile private var curBlurScale: Float = GlassConfig.PRESET_IOS26.blurScale
    @Volatile private var receivedBroadcast: Boolean = false

    private val configVersion = AtomicLong(1L)
    private val receiverRegistered = AtomicBoolean(false)
    private val shaderVersions = Collections.synchronizedMap(WeakHashMap<RuntimeShader, Long>())

    private fun syncFromPrefsIfNeeded() {
        if (receivedBroadcast) return
        val now = System.currentTimeMillis()
        if (now - lastReloadMs < 1000L && prefs != null) return
        lastReloadMs = now
        try {
            val p = prefs ?: XSharedPreferences(MODULE_PKG, GlassConfig.PREFS_NAME).also { prefs = it }
            if (p.hasFileChanged()) p.reload()
            val def = GlassConfig.PRESET_IOS26
            curEnabled = p.getBoolean(GlassConfig.KEY_ENABLED, def.enabled)
            curRefraction = p.getFloat(GlassConfig.KEY_REFRACTION, def.refraction)
            curBevel = p.getFloat(GlassConfig.KEY_BEVEL, def.bevelPx)
            curDispersion = p.getFloat(GlassConfig.KEY_DISPERSION, def.dispersion)
            curSpecular = p.getFloat(GlassConfig.KEY_SPECULAR, def.specular)
            curTint = p.getFloat(GlassConfig.KEY_TINT, def.tint)
            curBlurScale = p.getFloat(GlassConfig.KEY_BLUR_SCALE, def.blurScale)
            configVersion.incrementAndGet()
        } catch (_: Throwable) {
        }
    }

    override fun handleLoadPackage(lpparam: XC_LoadPackage.LoadPackageParam) {
        if (lpparam.packageName == MODULE_PKG) {
            // Self-hook so MainActivity knows LSPosed module is active
            XposedHelpers.findAndHookMethod(
                "com.findn5.liquidglass.MainActivity",
                lpparam.classLoader,
                "isModuleActive",
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        param.result = true
                    }
                }
            )
            return
        }

        if (lpparam.packageName !in TARGET_PKGS) return

        syncFromPrefsIfNeeded()
        hookLiveConfigReceiver()
        hookPreBlurRadius(lpparam.classLoader)
        hookShaderBuilder(lpparam.classLoader)
        hookDrawableShaderUniforms(lpparam.classLoader)
    }

    private fun hookPreBlurRadius(classLoader: ClassLoader) {
        // NOTE: Do NOT hook BlurDrawableManager.blurBuffers(List, float[]) because that FloatArray
        // packs non-radius parameters (dimensions/flags/types) and scaling it crashes SystemUI.
        // Only hook strictly-typed integer radius APIs with full try/catch guards.

        // 1. Scale BlurConfig.getBlurRadius() (single-point read hook, no set/get loop)
        XposedHelpers.findClassIfExists("com.oplusos.systemui.common.blurability.BlurConfig", classLoader)?.let { clazz ->
            try {
                XposedHelpers.findAndHookMethod(clazz, "getBlurRadius", object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        try {
                            if (!curEnabled || curBlurScale >= 0.99f) return
                            val r = param.result as? Int ?: return
                            if (r > 4) {
                                param.result = maxOf(4, (r * curBlurScale).toInt())
                            }
                        } catch (_: Throwable) {
                        }
                    }
                })
                XposedBridge.log("$TAG Hooked BlurConfig.getBlurRadius safely")
            } catch (t: Throwable) {
                XposedBridge.log("$TAG Failed to hook BlurConfig.getBlurRadius: ${t.message}")
            }
        }

        // 2. Scale Android framework BackgroundBlurDrawable.setBlurRadius(int) (shade backdrop blur)
        XposedHelpers.findClassIfExists("com.android.internal.graphics.drawable.BackgroundBlurDrawable", classLoader)?.let { clazz ->
            try {
                XposedHelpers.findAndHookMethod(clazz, "setBlurRadius", Int::class.javaPrimitiveType, object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        try {
                            if (!curEnabled || curBlurScale >= 0.99f) return
                            val r = param.args.firstOrNull() as? Int ?: return
                            if (r > 0) {
                                param.args[0] = if (curBlurScale <= 0.01f) 0 else maxOf(1, (r * curBlurScale).toInt())
                            }
                        } catch (_: Throwable) {
                        }
                    }
                })
                XposedBridge.log("$TAG Hooked BackgroundBlurDrawable.setBlurRadius safely")
            } catch (t: Throwable) {
                XposedBridge.log("$TAG Failed to hook BackgroundBlurDrawable: ${t.message}")
            }
        }

        // 3. Scale or disable fullscreen shade pull-down blur (AOSP + OPPO Motion BlurUtils.applyBlur)
        val applyBlurHook = object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                try {
                    if (!curEnabled || curBlurScale >= 0.99f) return
                    // Signature: applyBlur(ViewRootImpl, int radius, ...)
                    val r = param.args.getOrNull(1) as? Int ?: return
                    if (r > 0) {
                        param.args[1] = if (curBlurScale <= 0.01f) 0 else maxOf(1, (r * curBlurScale).toInt())
                    }
                } catch (_: Throwable) {
                }
            }
        }
        val blurUtilsClasses = listOf(
            "com.android.systemui.statusbar.BlurUtils",
            "com.oplusos.systemui.common.blurability.motion.BlurUtils"
        )
        for (clsName in blurUtilsClasses) {
            XposedHelpers.findClassIfExists(clsName, classLoader)?.let { clazz ->
                try {
                    XposedBridge.hookAllMethods(clazz, "applyBlur", applyBlurHook)
                    XposedBridge.log("$TAG Hooked $clsName.applyBlur safely")
                } catch (t: Throwable) {
                    XposedBridge.log("$TAG Failed to hook $clsName.applyBlur: ${t.message}")
                }
            }
        }

        // 4. Scale or disable SurfaceControl.Transaction.setBackgroundBlurRadius (Find N5 large-screen QS/shade backdrop)
        XposedHelpers.findClassIfExists("android.view.SurfaceControl\$Transaction", classLoader)?.let { clazz ->
            try {
                XposedBridge.hookAllMethods(clazz, "setBackgroundBlurRadius", object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        try {
                            if (!curEnabled || curBlurScale >= 0.99f) return
                            val r = param.args.getOrNull(1) as? Int ?: return
                            if (r > 0) {
                                param.args[1] = if (curBlurScale <= 0.01f) 0 else maxOf(1, (r * curBlurScale).toInt())
                            }
                        } catch (_: Throwable) {
                        }
                    }
                })
                XposedBridge.log("$TAG Hooked SurfaceControl.Transaction.setBackgroundBlurRadius safely")
            } catch (t: Throwable) {
                XposedBridge.log("$TAG Failed to hook SurfaceControl.Transaction.setBackgroundBlurRadius: ${t.message}")
            }
        }
    }

    private fun hookLiveConfigReceiver() {
        try {
            XposedHelpers.findAndHookMethod(
                Application::class.java,
                "onCreate",
                object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        if (!receiverRegistered.compareAndSet(false, true)) return
                        val app = param.thisObject as? Application ?: return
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
                                receivedBroadcast = true
                                val newVer = configVersion.incrementAndGet()
                                // Immediately refresh every tracked live RuntimeShader
                                val snapshot = synchronized(shaderVersions) { shaderVersions.keys.toList() }
                                for (sh in snapshot) {
                                    pushLiquidGlassUniforms(sh, newVer)
                                }
                            }
                        }
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            app.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED)
                        } else {
                            @Suppress("DEPRECATION")
                            app.registerReceiver(receiver, filter)
                        }
                        XposedBridge.log("$TAG Live config receiver registered in ${app.packageName}")
                    }
                }
            )
        } catch (t: Throwable) {
            XposedBridge.log("$TAG Failed to register live config receiver: ${t.message}")
        }
    }

    private fun hookShaderBuilder(classLoader: ClassLoader) {
        val builderHook = object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                val sb = param.args.firstOrNull() as? StringBuilder ?: return
                val original = sb.toString()

                // Only patch shaders that contain ALL required OPPO live-blur symbols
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

                val patched = buildString(original.length + 2400) {
                    append(original, 0, mainIdx)
                    append(AGSL_HEADER_AND_HELPERS)
                    append('\n')
                    append(original, mainIdx, returnIdx)
                    append('\n')
                    append(AGSL_REFRACT_BODY)
                    append('\n')
                    append(original, returnIdx, original.length)
                }

                // Pre-validate AGSL compilation (cached by hash) so no card ever fails to render
                val key = patched.hashCode()
                val isValid = validatedShaderCache.getOrPut(key) {
                    try {
                        RuntimeShader(patched)
                        true
                    } catch (e: Throwable) {
                        XposedBridge.log("$TAG Skip incompatible shader variant: ${e.message}")
                        false
                    }
                }
                if (!isValid) return

                sb.setLength(0)
                sb.append(patched)
            }
        }

        // SystemUI (unobfuscated) + ColorOS 17 Launcher (R8-obfuscated to com.oplus.posteffect.agsl.a.a)
        val candidates = listOf(
            "com.oplus.posteffect.agsl.BlurDrawableShaderBaseStringKt" to "buildShaderString",
            "com.oplus.posteffect.agsl.a" to "a"
        )
        for ((clsName, methodName) in candidates) {
            val clazz = XposedHelpers.findClassIfExists(clsName, classLoader) ?: continue
            XposedBridge.hookAllMethods(clazz, methodName, builderHook)
            XposedBridge.log("$TAG Hooked shader builder: $clsName.$methodName")
        }
    }

    private fun hookDrawableShaderUniforms(classLoader: ClassLoader) {
        val onArgShader = object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                val shader = param.args.firstOrNull() as? RuntimeShader ?: return
                syncFromPrefsIfNeeded()
                pushLiquidGlassUniforms(shader, configVersion.get())
            }
        }
        val onResultShader = object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                val shader = param.result as? RuntimeShader ?: return
                val ver = configVersion.get()
                if (shaderVersions[shader] != ver) {
                    pushLiquidGlassUniforms(shader, ver)
                }
            }
        }

        // 1. SystemUI DrawableShader (unobfuscated)
        XposedHelpers.findClassIfExists("com.oplus.posteffect.agsl.DrawableShader", classLoader)?.let { clazz ->
            try {
                XposedHelpers.findAndHookMethod(clazz, "setBaseUniform", RuntimeShader::class.java, onArgShader)
                XposedBridge.hookAllMethods(clazz, "getShaderDirect", onResultShader)
                XposedBridge.hookAllMethods(clazz, "getShaderOrNull", onResultShader)
                XposedBridge.log("$TAG Hooked SystemUI DrawableShader uniforms & live refresh")
            } catch (t: Throwable) {
                XposedBridge.log("$TAG Failed to hook SystemUI DrawableShader: ${t.message}")
            }
        }

        // 2. ColorOS 17 Launcher DrawableShader (R8-obfuscated to com.oplus.posteffect.agsl.b)
        XposedHelpers.findClassIfExists("com.oplus.posteffect.agsl.b", classLoader)?.let { clazz ->
            try {
                for (m in clazz.declaredMethods) {
                    if (m.parameterTypes.firstOrNull() == RuntimeShader::class.java) {
                        XposedBridge.hookMethod(m, onArgShader)
                    } else if (m.returnType == RuntimeShader::class.java) {
                        XposedBridge.hookMethod(m, onResultShader)
                    }
                }
                XposedBridge.log("$TAG Hooked Launcher agsl.b uniforms & live refresh")
            } catch (t: Throwable) {
                XposedBridge.log("$TAG Failed to hook Launcher agsl.b: ${t.message}")
            }
        }
    }

    private fun pushLiquidGlassUniforms(shader: RuntimeShader, ver: Long) {
        try {
            shader.setFloatUniform("u_lgParams", curRefraction, curBevel, curDispersion, curSpecular)
            shader.setFloatUniform("u_lgParams2", curTint, if (curEnabled) 1.0f else 0.0f, 0.0f, 0.0f)
            shaderVersions[shader] = ver
        } catch (_: IllegalArgumentException) {
            // Shader instance was not patched with u_lgParams; mark synced so we don't retry
            shaderVersions[shader] = ver
        } catch (_: Throwable) {
            // Never crash SystemUI
        }
    }
}
