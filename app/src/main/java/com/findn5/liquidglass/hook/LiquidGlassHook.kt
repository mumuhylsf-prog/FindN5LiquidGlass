package com.findn5.liquidglass.hook

import android.graphics.RuntimeShader
import com.findn5.liquidglass.GlassConfig
import de.robv.android.xposed.IXposedHookLoadPackage
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XSharedPreferences
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.callbacks.XC_LoadPackage

class LiquidGlassHook : IXposedHookLoadPackage {

    companion object {
        private const val TAG = "[FindN5LiquidGlass]"
        private const val MODULE_PKG = "com.findn5.liquidglass"
        private val TARGET_PKGS = setOf("com.android.systemui", "com.android.launcher")

        // Exact anchor strings verified from OPPO Find N5 SystemUI.apk (classes.dex)
        private const val MAIN_SIGNATURE = "half4 main(float2 position) {"
        private const val INJECT_ANCHOR =
            "outputCol = mix(outputCol, half4(inputColor.rgb, 1.0), inputColor.a);"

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
    if (u_lgParams2.y > 0.5 && u_lgParams.x > 0.001 && min(rectData.halfSize.x, rectData.halfSize.y) < 420.0) {
        float lgR = min(rectData.coner, min(rectData.halfSize.x, rectData.halfSize.y));
        float lgD = lgSdRoundBox(rectData.pos, rectData.halfSize, lgR);
        float lgEdge = max(-lgD, 0.0);
        float lgBevel = max(min(u_lgParams.y, min(rectData.halfSize.x, rectData.halfSize.y)), 1.0);
        float lgT = clamp(lgEdge / lgBevel, 0.0, 1.0);
        float lgInvT = 1.0 - lgT;
        float lgSlope = pow(lgInvT, 1.65) * 2.4;
        float2 lgN = lgCalcNormal(rectData.pos, rectData.halfSize, lgR);

        float lgShiftMag = lgBevel * u_lgParams.x * 0.95;
        float2 lgShiftCoords = -lgN * lgSlope * lgShiftMag;
        float2 lgCenterNorm = rectData.pos / max(rectData.halfSize, float2(1.0));
        lgShiftCoords += -lgCenterNorm * lgInvT * 3.5 * u_lgParams.x;

        float2 lgShiftPos = float2(lgShiftCoords.x, -lgShiftCoords.y);
        float lgDisp = u_lgParams.z * 0.45;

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

        // Preserve OPPO native light/dark scrim so icons/text contrast never washes out
        half lgBgLuma = dot(lgRef, half3(0.2126, 0.7152, 0.0722));
        lgRef = mix(half3(lgBgLuma), lgRef, half(1.08));
        lgRef = mix(lgRef, inputColor.rgb, inputColor.a * half(0.85));

        // Prevent highlight blowout on bright wallpapers/tiles (e.g. flashlight / music card)
        half lgFinalLuma = dot(lgRef, half3(0.2126, 0.7152, 0.0722));
        // Gently compress highlights when background is already very bright
        half lgOverBright = smoothstep(half(0.62), half(0.95), lgFinalLuma);
        lgRef *= mix(half(1.0), half(0.88), lgOverBright);

        // Only apply subtle glass tint on darker surfaces; zero whitewash on bright surfaces
        half lgDarkFactor = clamp(half(1.0) - smoothstep(half(0.32), half(0.68), lgFinalLuma), half(0.0), half(1.0));
        lgRef = mix(lgRef, half3(0.92, 0.96, 1.0), half(u_lgParams2.x) * lgDarkFactor * half(0.45));

        // Crisp, thin glass rim specular (avoid wide interior whitewash on small circular tiles)
        float lgRim = smoothstep(2.6, 0.0, lgEdge);
        float lgFine = smoothstep(1.3, 0.0, lgEdge);
        float2 lgL = normalize(float2(0.65, 0.76));
        float lgNdl1 = max(dot(lgN, -lgL), 0.0);
        float lgNdl2 = max(dot(lgN,  lgL), 0.0);

        float lgSpecRaw = (pow(lgNdl1, 2.8) * lgRim * 0.55 + pow(lgNdl1, 7.0) * lgFine * 0.45
                         + pow(lgNdl2, 3.2) * lgRim * 0.25 + pow(lgNdl2, 6.0) * lgFine * 0.18)
                         * u_lgParams.w;

        // Attenuate specular on bright tiles & use soft-shoulder blend so it never clips to solid white
        half lgSpecAmt = half(lgSpecRaw) * mix(half(0.95), half(0.18), lgOverBright);
        half3 lgSpecCol = half3(1.0) + half3(0.07, 0.02, -0.07) * half(u_lgParams.z * (lgNdl1 - lgNdl2));
        half3 lgOut = lgRef + (half3(1.0) - lgRef) * lgSpecCol * clamp(lgSpecAmt, half(0.0), half(0.75));
        outputCol = half4(clamp(lgOut, half3(0.0), half3(1.0)), 1.0);
    }
"""
    }

    private var prefs: XSharedPreferences? = null
    @Volatile
    private var lastReloadMs: Long = 0L
    private val validatedShaderCache = java.util.concurrent.ConcurrentHashMap<Int, Boolean>()

    private fun getPrefs(): XSharedPreferences {
        val existing = prefs ?: XSharedPreferences(MODULE_PKG, GlassConfig.PREFS_NAME).also {
            prefs = it
        }
        val now = System.currentTimeMillis()
        if (now - lastReloadMs > 800L) {
            lastReloadMs = now
            if (existing.hasFileChanged()) {
                existing.reload()
            }
        }
        return existing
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

        hookShaderBuilder(lpparam.classLoader)
        hookDrawableShaderUniforms(lpparam.classLoader)
    }

    private fun hookShaderBuilder(classLoader: ClassLoader) {
        try {
            val clazz = XposedHelpers.findClass(
                "com.oplus.posteffect.agsl.BlurDrawableShaderBaseStringKt",
                classLoader
            )
            XposedBridge.hookAllMethods(clazz, "buildShaderString", object : XC_MethodHook() {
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
                        !original.contains("inputColor") ||
                        !original.contains(MAIN_SIGNATURE) ||
                        !original.contains(INJECT_ANCHOR) ||
                        original.contains("u_lgParams")
                    ) {
                        return
                    }

                    val mainIdx = original.indexOf(MAIN_SIGNATURE)
                    val anchorIdx = original.indexOf(INJECT_ANCHOR, startIndex = mainIdx)
                    if (mainIdx < 0 || anchorIdx < 0) return

                    val insertAfterAnchor = anchorIdx + INJECT_ANCHOR.length
                    val patched = buildString(original.length + 2400) {
                        append(original, 0, mainIdx)
                        append(AGSL_HEADER_AND_HELPERS)
                        append('\n')
                        append(original, mainIdx, insertAfterAnchor)
                        append('\n')
                        append(AGSL_REFRACT_BODY)
                        append(original, insertAfterAnchor, original.length)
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
            })
            XposedBridge.log("$TAG Hooked BlurDrawableShaderBaseStringKt.buildShaderString")
        } catch (t: Throwable) {
            XposedBridge.log("$TAG Failed to hook buildShaderString: ${t.message}")
        }
    }

    private fun hookDrawableShaderUniforms(classLoader: ClassLoader) {
        try {
            val clazz = XposedHelpers.findClass(
                "com.oplus.posteffect.agsl.DrawableShader",
                classLoader
            )
            XposedHelpers.findAndHookMethod(
                clazz,
                "setBaseUniform",
                RuntimeShader::class.java,
                object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        val shader = param.args.firstOrNull() as? RuntimeShader ?: return
                        pushLiquidGlassUniforms(shader)
                    }
                }
            )
            XposedBridge.log("$TAG Hooked DrawableShader.setBaseUniform")
        } catch (t: Throwable) {
            XposedBridge.log("$TAG Failed to hook DrawableShader.setBaseUniform: ${t.message}")
        }
    }

    private fun pushLiquidGlassUniforms(shader: RuntimeShader) {
        try {
            val p = getPrefs()
            val def = GlassConfig.PRESET_IOS26
            val enabled = p.getBoolean(GlassConfig.KEY_ENABLED, def.enabled)
            val refraction = p.getFloat(GlassConfig.KEY_REFRACTION, def.refraction)
            val bevelPx = p.getFloat(GlassConfig.KEY_BEVEL, def.bevelPx)
            val dispersion = p.getFloat(GlassConfig.KEY_DISPERSION, def.dispersion)
            val specular = p.getFloat(GlassConfig.KEY_SPECULAR, def.specular)
            val tint = p.getFloat(GlassConfig.KEY_TINT, def.tint)

            shader.setFloatUniform("u_lgParams", refraction, bevelPx, dispersion, specular)
            shader.setFloatUniform("u_lgParams2", tint, if (enabled) 1.0f else 0.0f, 0.0f, 0.0f)
        } catch (_: IllegalArgumentException) {
            // Shader instance was not patched with u_lgParams; ignore safely
        } catch (_: Throwable) {
            // Never crash SystemUI
        }
    }
}
