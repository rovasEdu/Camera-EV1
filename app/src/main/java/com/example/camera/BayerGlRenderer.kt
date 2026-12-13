package com.example.camera

import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.opengl.GLES30
import android.opengl.Matrix
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import android.view.Surface
import com.example.model.BlackWhiteLevels
import com.example.model.CustomLut3D
import com.example.model.LogTransferCurve
import com.example.model.RadialEdgeCorrectionConfig
import com.example.model.RenderStylePreset
import com.example.model.VideoHighlightReconConfig
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

data class ShaderRenderParams(
    val renderStyle: RenderStylePreset = RenderStylePreset("neutral", "Neutro"),
    val logCurve: LogTransferCurve = LogTransferCurve.BT_709,
    val blackWhiteLevels: BlackWhiteLevels = BlackWhiteLevels(),
    val isLogOutputEnabled: Boolean = false,
    val isRawVideoMode: Boolean = false,
    val showFocusPeaking: Boolean = false,
    val showZebras: Boolean = false,
    val wbKelvin: Int = 5500,
    val wbTint: Int = 0,
    val isFrontCamera: Boolean = false,
    val sensorOrientation: Int = 90,
    val hdrRollOff: Float = 1.0f,
    val videoHighlightRecon: VideoHighlightReconConfig = VideoHighlightReconConfig(),
    val radialEdgeCorrection: RadialEdgeCorrectionConfig = RadialEdgeCorrectionConfig()
)

class BayerGlRenderer {

    companion object {
        private const val TAG = "BayerGlRenderer"
        private const val EGL_RECORDABLE_ANDROID = 0x3142

        private val FULLSCREEN_QUAD = floatArrayOf(
            -1f, -1f, 0f, 0f,
             1f, -1f, 1f, 0f,
            -1f,  1f, 0f, 1f,
             1f,  1f, 1f, 1f
        )

        private const val VERTEX_SHADER = """#version 300 es
            layout(location = 0) in vec2 aPosition;
            layout(location = 1) in vec2 aTexCoord;
            uniform mat4 uTexMatrix;
            uniform vec2 uUvScale;
            uniform int uMirrorX;
            uniform int uDisplayRotationDeg;
            out vec2 vTexCoord;
            void main() {
                gl_Position = vec4(aPosition, 0.0, 1.0);
                vec2 s = (aTexCoord - vec2(0.5)) * uUvScale;
                if (uMirrorX == 1) {
                    s.x = -s.x;
                }
                vec2 r = s;
                if (uDisplayRotationDeg == 90) {
                    r = vec2(s.y, -s.x);
                } else if (uDisplayRotationDeg == 180) {
                    r = vec2(-s.x, -s.y);
                } else if (uDisplayRotationDeg == 270) {
                    r = vec2(-s.y, s.x);
                }
                vec2 centered = r + vec2(0.5);
                vec4 tc = uTexMatrix * vec4(centered, 0.0, 1.0);
                vTexCoord = tc.xy;
            }
        """

        // OpenGL ES 2.0 fallback shaders for emulators or drivers that reject ES 3.0 contexts
        private const val VERTEX_SHADER_ES2 = """
            attribute vec2 aPosition;
            attribute vec2 aTexCoord;
            uniform mat4 uTexMatrix;
            uniform vec2 uUvScale;
            uniform int uMirrorX;
            uniform int uDisplayRotationDeg;
            varying vec2 vTexCoord;
            void main() {
                gl_Position = vec4(aPosition, 0.0, 1.0);
                vec2 s = (aTexCoord - vec2(0.5)) * uUvScale;
                if (uMirrorX == 1) {
                    s.x = -s.x;
                }
                vec2 r = s;
                if (uDisplayRotationDeg == 90) {
                    r = vec2(s.y, -s.x);
                } else if (uDisplayRotationDeg == 180) {
                    r = vec2(-s.x, -s.y);
                } else if (uDisplayRotationDeg == 270) {
                    r = vec2(-s.y, s.x);
                }
                vec2 centered = r + vec2(0.5);
                vec4 tc = uTexMatrix * vec4(centered, 0.0, 1.0);
                vTexCoord = tc.xy;
            }
        """

        private const val FRAGMENT_SHADER_OES_ES2 = """
            #extension GL_OES_EGL_image_external : require
            precision mediump float;
            varying vec2 vTexCoord;
            uniform samplerExternalOES uCameraTex;
            uniform float uGainEv;
            uniform vec3 uWbGains;
            void main() {
                vec2 uv = clamp(vTexCoord, vec2(0.0), vec2(1.0));
                vec3 sampleRgb = texture2D(uCameraTex, uv).rgb;
                vec3 outColor = clamp(sampleRgb * uWbGains * exp2(uGainEv * 0.25), 0.0, 1.0);
                gl_FragColor = vec4(outColor, 1.0);
            }
        """

        // Real-time GPU Cinema Pipeline: Linearization, DCG+LOFIC shoulder, WB, AGX/ACES,
        // Log Transfer Curves (Apple Log 2 / ACEScct / HLG / PQ), 3D LUT, Sobel Peaking & Zebras
        private const val FRAGMENT_SHADER_OES = """#version 300 es
            #extension GL_OES_EGL_image_external_essl3 : require
            precision highp float;

            in vec2 vTexCoord;
            out vec4 fragColor;

            uniform samplerExternalOES uCameraTex;
            uniform highp sampler3D uLutTex;
            uniform int uHasLut;
            uniform float uLutStrength;
            uniform vec2 uTexelSize;

            uniform float uGainEv;
            uniform float uContrast;
            uniform float uBlackPoint;
            uniform float uWhitePoint;
            uniform float uHighlights;
            uniform float uMidtones;
            uniform float uShadows;
            uniform float uSaturation;
            uniform float uSharpness;
            uniform int uKeepVignette;
            uniform int uHighlightRecon;

            uniform int uTonemapMode;     // 0=OFF, 1=AGX, 2=ACES
            uniform int uTransferCurve;   // 0=BT709, 1=APPLE_LOG, 2=ACES_CCT, 3=HLG, 4=PQ, 5=LINEAR
            uniform int uShowPeaking;
            uniform int uShowZebras;
            uniform int uEncodePass;      // 1 when rendering to DirectLog MediaCodec (no overlays)
            uniform vec3 uWbGains;
            uniform float uTimeSec;
            uniform float uHdrRollOff;

            // Non-RAW Video Highlight Reconstruction (Color Propagation)
            uniform int uVideoHlEnabled;
            uniform float uVideoHlThreshold;
            uniform float uVideoHlStrength;

            // Gradual Radial Border Correction (exposure/vignette, contrast, sharpness, noise, chroma, texture, clarity, dehaze)
            uniform int uRadialEnabled;
            uniform vec2 uRadialGeo;      // x=innerRadius, y=outerRadius
            uniform vec4 uRadialTone;     // x=exposureEv, y=contrast, z=sharpness, w=dehaze
            uniform vec4 uRadialDetail;   // x=lumaNoise, y=chromaNoise, z=texture, w=clarity

            vec3 srgbToLinear(vec3 c) {
                return pow(max(c, vec3(0.0)), vec3(2.2));
            }

            vec3 linearToSrgb(vec3 c) {
                return pow(max(c, vec3(0.0)), vec3(1.0 / 2.2));
            }

            vec3 tonemapACES(vec3 x) {
                const float a = 2.51;
                const float b = 0.03;
                const float c = 2.43;
                const float d = 0.59;
                const float e = 0.14;
                return clamp((x * (a * x + b)) / (x * (c * x + d) + e), 0.0, 1.0);
            }

            vec3 tonemapAgX(vec3 col) {
                mat3 agxInset = mat3(
                    0.84247906, 0.04232824, 0.04237565,
                    0.07843360, 0.87846864, 0.07843360,
                    0.07922375, 0.07916613, 0.87914297
                );
                vec3 v = agxInset * max(col, vec3(1e-5));
                v = clamp((log2(v) + 12.47393) / 16.5, 0.0, 1.0);
                vec3 v2 = v * v;
                vec3 v4 = v2 * v2;
                vec3 y = 15.5 * v4 * v2 - 40.14 * v4 * v + 31.96 * v4 - 6.868 * v2 * v + 0.4298 * v2 + 0.1191 * v - 0.00232;
                return clamp(y, 0.0, 1.0);
            }

            vec3 encodeAppleLog(vec3 x) {
                const float R_t = 0.01;
                const float gamma = 0.0855286;
                const float beta = 0.00964052;
                const float delta = 0.385537;
                vec3 lin = max(x, vec3(0.0));
                return clamp(gamma * log2(lin + beta) + delta + R_t, 0.0, 1.0);
            }

            vec3 encodeAcesCct(vec3 x) {
                vec3 lin = max(x, vec3(0.0));
                vec3 logPart = (log2(max(lin, vec3(0.0078125))) + 9.72) / 17.52;
                vec3 linPart = 10.5402377 * lin + 0.0729055;
                return clamp(mix(logPart, linPart, step(lin, vec3(0.0078125))), 0.0, 1.0);
            }

            vec3 encodeHLG(vec3 x) {
                vec3 lin = max(x, vec3(0.0));
                vec3 low = sqrt(3.0 * lin);
                vec3 high = 0.17883277 * log(max(12.0 * lin - 0.28466892, vec3(1e-5))) + 0.55991073;
                return clamp(mix(high, low, step(lin, vec3(1.0 / 12.0))), 0.0, 1.0);
            }

            vec3 encodePQ(vec3 x) {
                vec3 safeX = max(clamp(x, 0.0, 1.0), vec3(1e-6));
                vec3 y = pow(safeX, vec3(0.1593017578));
                vec3 num = 0.8359375 + 18.8515625 * y;
                vec3 den = 1.0 + 18.6875 * y;
                return pow(max(num / den, vec3(1e-6)), vec3(78.84375));
            }

            void main() {
                vec2 uv = clamp(vTexCoord, vec2(0.0), vec2(1.0));
                vec3 sampleRgb = texture(uCameraTex, uv).rgb;
                vec3 lin = srgbToLinear(sampleRgb);

                lin *= uWbGains * exp2(uGainEv * 0.25);

                // Non-RAW Video Highlight Reconstruction: Color Propagation from unclipped 8-direction neighbors
                if (uVideoHlEnabled == 1) {
                    float maxC = max(lin.r, max(lin.g, lin.b));
                    if (maxC >= uVideoHlThreshold) {
                        vec3 propColor = vec3(0.0);
                        float propWeight = 0.0;
                        vec2 dirs[8] = vec2[8](
                            vec2(1.0, 0.0), vec2(-1.0, 0.0), vec2(0.0, 1.0), vec2(0.0, -1.0),
                            vec2(0.707, 0.707), vec2(-0.707, 0.707), vec2(0.707, -0.707), vec2(-0.707, -0.707)
                        );
                        for (int i = 0; i < 8; i++) {
                            vec2 uv1 = clamp(uv + dirs[i] * uTexelSize * 2.0, vec2(0.0), vec2(1.0));
                            vec3 n1 = srgbToLinear(texture(uCameraTex, uv1).rgb) * uWbGains * exp2(uGainEv * 0.25);
                            float n1Max = max(n1.r, max(n1.g, n1.b));
                            if (n1Max < uVideoHlThreshold && n1Max > 0.08) {
                                float n1L = max(dot(n1, vec3(0.2126, 0.7152, 0.0722)), 0.02);
                                propColor += (n1 / n1L);
                                propWeight += 1.0;
                            } else {
                                vec2 uv2 = clamp(uv + dirs[i] * uTexelSize * 5.0, vec2(0.0), vec2(1.0));
                                vec3 n2 = srgbToLinear(texture(uCameraTex, uv2).rgb) * uWbGains * exp2(uGainEv * 0.25);
                                float n2Max = max(n2.r, max(n2.g, n2.b));
                                if (n2Max < uVideoHlThreshold && n2Max > 0.08) {
                                    float n2L = max(dot(n2, vec3(0.2126, 0.7152, 0.0722)), 0.02);
                                    propColor += (n2 / n2L) * 0.65;
                                    propWeight += 0.65;
                                }
                            }
                        }
                        float clipFactor = clamp((maxC - uVideoHlThreshold) / max(1.0 - uVideoHlThreshold, 0.05), 0.0, 1.0);
                        float curL = max(dot(lin, vec3(0.2126, 0.7152, 0.0722)), 0.02);
                        if (propWeight > 0.05) {
                            vec3 chromaRatio = propColor / propWeight;
                            vec3 propagated = chromaRatio * curL;
                            lin = mix(lin, propagated, clamp(clipFactor * uVideoHlStrength * 0.85, 0.0, 0.9));
                        }
                        // Soft highlight knee compression
                        float postMax = max(lin.r, max(lin.g, lin.b));
                        if (postMax > uVideoHlThreshold) {
                            float ex = postMax - uVideoHlThreshold;
                            float knee = ex / (1.0 + ex * (1.0 + uVideoHlStrength * 2.2));
                            float target = uVideoHlThreshold + knee * (1.0 - uVideoHlThreshold + 0.35);
                            lin *= (target / max(postMax, 1e-4));
                        }
                    }
                } else if (uHighlightRecon == 1) {
                    float maxC = max(lin.r, max(lin.g, lin.b));
                    if (maxC > 0.85) {
                        float knee = (maxC - 0.85) / (1.0 + (maxC - 0.85));
                        float target = 0.85 + knee * 0.35;
                        lin *= (target / maxC);
                    }
                }

                // Per-technology HDR Highlight Roll-Off shoulder
                if (abs(uHdrRollOff - 1.0) > 0.02) {
                    float pMax = max(lin.r, max(lin.g, lin.b));
                    if (pMax > 0.75) {
                        float ex = pMax - 0.75;
                        float softP = 0.75 + ex / (1.0 + ex * max(uHdrRollOff - 0.25, 0.0) * 0.65);
                        lin *= (softP / max(pMax, 1e-4));
                    }
                }

                vec3 smallBlur = lin;
                bool needSmall = (uSharpness > 1.02) || (uRadialEnabled == 1);
                if (needSmall) {
                    smallBlur = (
                        srgbToLinear(texture(uCameraTex, uv + vec2(uTexelSize.x, 0.0)).rgb) +
                        srgbToLinear(texture(uCameraTex, uv - vec2(uTexelSize.x, 0.0)).rgb) +
                        srgbToLinear(texture(uCameraTex, uv + vec2(0.0, uTexelSize.y)).rgb) +
                        srgbToLinear(texture(uCameraTex, uv - vec2(0.0, uTexelSize.y)).rgb)
                    ) * 0.25 * uWbGains * exp2(uGainEv * 0.25);
                }

                if (uSharpness > 1.02) {
                    lin = max(lin + (lin - smallBlur) * (uSharpness - 1.0) * 0.65, vec3(0.0));
                }

                // Gradual Radial Border Correction (exposure/vignette, contrast, sharpness, noise, chroma, texture, clarity, dehaze)
                if (uRadialEnabled == 1) {
                    vec2 cUv = (uv - vec2(0.5)) * 2.0;
                    float dist = length(cUv);
                    float rMask = smoothstep(uRadialGeo.x, max(uRadialGeo.y, uRadialGeo.x + 0.05), dist);
                    if (rMask > 0.002) {
                        // Luma & Chroma Noise Reduction at capture borders
                        if (uRadialDetail.x > 0.005 || uRadialDetail.y > 0.005) {
                            float yCur = dot(lin, vec3(0.2126, 0.7152, 0.0722));
                            float yBl = dot(smallBlur, vec3(0.2126, 0.7152, 0.0722));
                            float yOut = mix(yCur, yBl, clamp(uRadialDetail.x * rMask * 0.85, 0.0, 0.9));
                            vec3 cOut = mix(lin - vec3(yCur), smallBlur - vec3(yBl), clamp(uRadialDetail.y * rMask * 0.9, 0.0, 0.95));
                            lin = max(vec3(yOut) + cOut, vec3(0.0));
                        }
                        // Medium-radius blur for Clarity & Dehaze at borders
                        vec3 wideBlur = smallBlur;
                        if (abs(uRadialDetail.w) > 0.005 || abs(uRadialTone.w) > 0.005) {
                            wideBlur = (
                                srgbToLinear(texture(uCameraTex, uv + vec2(uTexelSize.x * 4.0, 0.0)).rgb) +
                                srgbToLinear(texture(uCameraTex, uv - vec2(uTexelSize.x * 4.0, 0.0)).rgb) +
                                srgbToLinear(texture(uCameraTex, uv + vec2(0.0, uTexelSize.y * 4.0)).rgb) +
                                srgbToLinear(texture(uCameraTex, uv - vec2(0.0, uTexelSize.y * 4.0)).rgb)
                            ) * 0.25 * uWbGains * exp2(uGainEv * 0.25);
                        }
                        // Dehaze
                        if (abs(uRadialTone.w) > 0.005) {
                            float darkCh = min(wideBlur.r, min(wideBlur.g, wideBlur.b));
                            float dh = uRadialTone.w * rMask * 0.42;
                            if (dh > 0.0) {
                                float t = clamp(1.0 - dh * darkCh * 1.4, 0.45, 1.0);
                                lin = max((lin - vec3(darkCh * dh * 0.55)) / t, vec3(0.0));
                            } else {
                                float mist = (-dh) * 0.35;
                                lin = mix(lin, vec3(0.65), mist);
                            }
                        }
                        // Exposure / Vignette (EV)
                        if (abs(uRadialTone.x) > 0.005) {
                            lin *= exp2(uRadialTone.x * rMask);
                        }
                        // Contrast around 0.18 pivot
                        if (abs(uRadialTone.y) > 0.005) {
                            float cPow = clamp(1.0 + uRadialTone.y * rMask * 0.55, 0.45, 1.85);
                            lin = 0.18 * pow(max(lin / 0.18, vec3(1e-6)), vec3(cPow));
                        }
                        // Clarity (mid-frequency local contrast)
                        if (abs(uRadialDetail.w) > 0.005) {
                            lin = max(lin + (lin - wideBlur) * (uRadialDetail.w * rMask * 0.55), vec3(0.0));
                        }
                        // Texture + Border Sharpness
                        float fineBoost = (uRadialDetail.z * 0.50 + uRadialTone.z * 0.55) * rMask;
                        if (abs(fineBoost) > 0.005) {
                            vec3 det = clamp(lin - smallBlur, vec3(-0.18), vec3(0.18));
                            lin = max(lin + det * fineBoost, vec3(0.0));
                        }
                    }
                }

                float luma = dot(lin, vec3(0.2126, 0.7152, 0.0722));
                float shadowMask = clamp(1.0 - luma * 2.5, 0.0, 1.0);
                float highMask = clamp((luma - 0.55) * 2.2, 0.0, 1.0);
                float midMask = clamp(1.0 - abs(luma - 0.5) * 2.5, 0.0, 1.0);
                lin *= exp2(uShadows * 0.45 * shadowMask + uMidtones * 0.35 * midMask + uHighlights * 0.45 * highMask);

                float bp = clamp(uBlackPoint * 0.02, -0.05, 0.12);
                float wp = clamp(1.0 + uWhitePoint * 0.08, 0.65, 1.45);
                lin = clamp((lin - bp) / max(wp - bp, 0.05), 0.0, 8.0);
                if (abs(uContrast) > 0.001) {
                    lin = pow(max(lin, vec3(1e-6)), vec3(1.0 + uContrast * 0.35));
                }

                float postLuma = dot(lin, vec3(0.2126, 0.7152, 0.0722));
                lin = mix(vec3(postLuma), lin, clamp(1.0 + uSaturation * 0.5, 0.0, 2.0));

                if (uKeepVignette == 1) {
                    vec2 centered = uv - vec2(0.5);
                    float vig = 1.0 - dot(centered, centered) * 0.42;
                    lin *= clamp(vig, 0.65, 1.0);
                }

                vec3 outColor;
                if (uTransferCurve == 1) {
                    outColor = encodeAppleLog(lin);
                } else if (uTransferCurve == 2) {
                    outColor = encodeAcesCct(lin);
                } else if (uTransferCurve == 3) {
                    outColor = encodeHLG(lin);
                } else if (uTransferCurve == 4) {
                    // Encode exact SMPTE ST.2084 PQ on hardware encoder pass; show bright tone-mapped HDR preview on viewfinder
                    outColor = (uEncodePass == 1) ? encodePQ(lin) : tonemapAgX(lin * 1.12);
                } else if (uTransferCurve == 5) {
                    outColor = clamp(lin, 0.0, 1.0);
                } else {
                    if (uTonemapMode == 1) {
                        outColor = tonemapAgX(lin);
                    } else if (uTonemapMode == 2) {
                        outColor = linearToSrgb(tonemapACES(lin));
                    } else {
                        outColor = linearToSrgb(clamp(lin, 0.0, 1.0));
                    }
                }

                if (uHasLut == 1) {
                    vec3 lutCoord = clamp(outColor, 0.0, 1.0);
                    vec3 lutColor = texture(uLutTex, lutCoord).rgb;
                    outColor = mix(outColor, lutColor, clamp(uLutStrength, 0.0, 1.0));
                }

                if (uEncodePass == 0) {
                    if (uShowZebras == 1) {
                        float clipVal = max(sampleRgb.r, max(sampleRgb.g, sampleRgb.b));
                        if (clipVal > 0.96) {
                            float stripe = step(0.5, fract((gl_FragCoord.x + gl_FragCoord.y) * 0.09 + uTimeSec * 2.0));
                            outColor = mix(outColor, vec3(0.95, 0.72, 0.15), stripe * 0.75);
                        }
                    }

                    if (uShowPeaking == 1) {
                        vec3 cL = texture(uCameraTex, uv - vec2(uTexelSize.x * 1.5, 0.0)).rgb;
                        vec3 cR = texture(uCameraTex, uv + vec2(uTexelSize.x * 1.5, 0.0)).rgb;
                        vec3 cU = texture(uCameraTex, uv - vec2(0.0, uTexelSize.y * 1.5)).rgb;
                        vec3 cD = texture(uCameraTex, uv + vec2(0.0, uTexelSize.y * 1.5)).rgb;
                        float gx = dot(cR - cL, vec3(0.333));
                        float gy = dot(cD - cU, vec3(0.333));
                        float edge = sqrt(gx * gx + gy * gy);
                        if (edge > 0.11) {
                            outColor = mix(outColor, vec3(0.95, 0.06, 0.10), clamp(edge * 3.8, 0.4, 0.92));
                        }
                    }
                }

                fragColor = vec4(clamp(outColor, 0.0, 1.0), 1.0);
            }
        """
    }

    private var glThread: HandlerThread? = null
    private var glHandler: Handler? = null

    private var eglDisplay: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
    private var eglConfig: EGLConfig? = null
    private var eglInitialized: Boolean = false
    private var isGles3: Boolean = false
    private var displaySurface: EGLSurface = EGL14.EGL_NO_SURFACE
    private var encoderSurface: EGLSurface = EGL14.EGL_NO_SURFACE
    private var outputWindowSurface: Surface? = null

    private var programId = 0
    private var oesTextureId = 0
    private var lutTextureId = 0
    private var hasLutUploaded = false

    private var cameraSurfaceTexture: SurfaceTexture? = null
    private var cameraInputSurface: Surface? = null
    @Volatile
    private var previewWidth = 1080
    @Volatile
    private var previewHeight = 1440
    private var cameraBufferWidth = 1920
    private var cameraBufferHeight = 1440
    private var encoderWidth = 4096
    private var encoderHeight = 3072
    private var isEncodingActive = false
    private var startTimeNs = System.nanoTime()

    private val texMatrix = FloatArray(16).apply { Matrix.setIdentityM(this, 0) }
    private val vertexBuffer: FloatBuffer = ByteBuffer.allocateDirect(FULLSCREEN_QUAD.size * 4)
        .order(ByteOrder.nativeOrder())
        .asFloatBuffer()
        .apply {
            put(FULLSCREEN_QUAD)
            position(0)
        }

    @Volatile
    private var currentParams = ShaderRenderParams()

    @Volatile
    private var pendingLut: CustomLut3D? = null

    @Volatile
    private var lutDirty = false

    @Volatile
    private var frameCallback: ((Long) -> Unit)? = null

    @Volatile
    private var displayRotationDeg: Int = 0

    fun updateDisplayRotation(rotationDegrees: Int) {
        val normalized = ((rotationDegrees % 360) + 360) % 360
        displayRotationDeg = when (normalized) {
            90, 180, 270 -> normalized
            else -> 0
        }
    }

    fun updateParams(params: ShaderRenderParams) {
        currentParams = params
    }

    fun updateLut(lut: CustomLut3D?) {
        pendingLut = lut
        lutDirty = true
    }

    fun updateCameraBufferSize(width: Int, height: Int) {
        val w = width.coerceAtLeast(320)
        val h = height.coerceAtLeast(240)
        cameraBufferWidth = w
        cameraBufferHeight = h
        glHandler?.post {
            runCatching { cameraSurfaceTexture?.setDefaultBufferSize(w, h) }
        }
    }

    /**
     * Synchronously applies SurfaceTexture.setDefaultBufferSize on the GL thread BEFORE
     * CameraDevice.createCaptureSession so CamX never configures a stale or unsupported buffer size.
     */
    fun updateCameraBufferSizeSync(width: Int, height: Int) {
        val w = width.coerceAtLeast(320)
        val h = height.coerceAtLeast(240)
        cameraBufferWidth = w
        cameraBufferHeight = h
        val handler = glHandler ?: return
        if (Thread.currentThread() == handler.looper.thread) {
            runCatching { cameraSurfaceTexture?.setDefaultBufferSize(w, h) }
            return
        }
        val latch = CountDownLatch(1)
        handler.post {
            runCatching { cameraSurfaceTexture?.setDefaultBufferSize(w, h) }
            latch.countDown()
        }
        latch.await(250L, TimeUnit.MILLISECONDS)
    }

    fun start(
        outputSurface: Surface,
        width: Int,
        height: Int,
        onCameraSurfaceReady: (Surface) -> Unit,
        onFrameRendered: (Long) -> Unit = {}
    ) {
        stop()
        previewWidth = width.coerceAtLeast(1)
        previewHeight = height.coerceAtLeast(1)
        frameCallback = onFrameRendered
        startTimeNs = System.nanoTime()

        val thread = HandlerThread("PhotonLeitzGL").apply { start() }
        glThread = thread
        val handler = Handler(thread.looper)
        glHandler = handler

        handler.post {
            if (!outputSurface.isValid) {
                Log.w(TAG, "Skipping EGL init: outputSurface is no longer valid")
                return@post
            }
            if (!initEgl(outputSurface)) {
                Log.e(TAG, "Failed to initialize EGL14 context")
                releaseInternal()
                return@post
            }
            if (!initGlResources()) {
                Log.e(TAG, "Failed to compile GLSL Bayer/Cinema shader")
                releaseInternal()
                return@post
            }
            val st = SurfaceTexture(oesTextureId).apply {
                setDefaultBufferSize(cameraBufferWidth, cameraBufferHeight)
                setOnFrameAvailableListener({ renderFrame() }, handler)
            }
            cameraSurfaceTexture = st
            val camSurf = Surface(st)
            cameraInputSurface = camSurf
            onCameraSurfaceReady(camSurf)
        }
    }

    fun updateOutputSize(width: Int, height: Int) {
        previewWidth = width.coerceAtLeast(1)
        previewHeight = height.coerceAtLeast(1)
    }

    fun attachEncoderSurface(surface: Surface, width: Int, height: Int) {
        val handler = glHandler ?: return
        val latch = CountDownLatch(1)
        handler.post {
            detachEncoderSurfaceInternal()
            val cfg = eglConfig
            if (cfg != null && eglDisplay != EGL14.EGL_NO_DISPLAY && surface.isValid) {
                val attrs = intArrayOf(EGL14.EGL_NONE)
                val surf = EGL14.eglCreateWindowSurface(eglDisplay, cfg, surface, attrs, 0)
                if (surf != null && surf != EGL14.EGL_NO_SURFACE) {
                    encoderSurface = surf
                    encoderWidth = width
                    encoderHeight = height
                    isEncodingActive = true
                }
            }
            latch.countDown()
        }
        latch.await(1500L, TimeUnit.MILLISECONDS)
    }

    fun detachEncoderSurface() {
        val handler = glHandler ?: return
        val latch = CountDownLatch(1)
        handler.post {
            detachEncoderSurfaceInternal()
            latch.countDown()
        }
        latch.await(1000L, TimeUnit.MILLISECONDS)
    }

    private fun detachEncoderSurfaceInternal() {
        isEncodingActive = false
        if (encoderSurface != EGL14.EGL_NO_SURFACE && eglDisplay != EGL14.EGL_NO_DISPLAY) {
            EGL14.eglMakeCurrent(eglDisplay, displaySurface, displaySurface, eglContext)
            EGL14.eglDestroySurface(eglDisplay, encoderSurface)
            encoderSurface = EGL14.EGL_NO_SURFACE
        }
    }

    fun stop() {
        val handler = glHandler
        val thread = glThread
        glHandler = null
        glThread = null
        if (handler != null && thread != null) {
            val latch = CountDownLatch(1)
            handler.post {
                releaseInternal()
                latch.countDown()
            }
            latch.await(1500L, TimeUnit.MILLISECONDS)
            thread.quitSafely()
        }
    }

    private fun chooseBestConfig(
        display: EGLDisplay,
        renderableType: Int,
        includeRecordable: Boolean
    ): EGLConfig? {
        val attribs = if (includeRecordable) {
            intArrayOf(
                EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT,
                EGL14.EGL_RED_SIZE, 8,
                EGL14.EGL_GREEN_SIZE, 8,
                EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_ALPHA_SIZE, 8,
                EGL14.EGL_RENDERABLE_TYPE, renderableType,
                EGL_RECORDABLE_ANDROID, 1,
                EGL14.EGL_NONE
            )
        } else {
            intArrayOf(
                EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT,
                EGL14.EGL_RED_SIZE, 8,
                EGL14.EGL_GREEN_SIZE, 8,
                EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_ALPHA_SIZE, 8,
                EGL14.EGL_RENDERABLE_TYPE, renderableType,
                EGL14.EGL_NONE
            )
        }
        val configs = arrayOfNulls<EGLConfig>(1)
        val numConfigs = IntArray(1)
        val ok = EGL14.eglChooseConfig(display, attribs, 0, configs, 0, 1, numConfigs, 0)
        return if (ok && numConfigs[0] > 0) configs[0] else null
    }

    private fun initEgl(outputSurface: Surface): Boolean {
        if (!outputSurface.isValid) return false
        eglDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        if (eglDisplay == EGL14.EGL_NO_DISPLAY) return false
        val version = IntArray(2)
        if (!EGL14.eglInitialize(eglDisplay, version, 0, version, 1)) return false
        eglInitialized = true

        // Tiered config selection: prefer GLES 3.0 + recordable, gracefully fall back on emulators/older drivers
        var cfg = chooseBestConfig(eglDisplay, EGLExt.EGL_OPENGL_ES3_BIT_KHR, includeRecordable = true)
            ?: chooseBestConfig(eglDisplay, EGLExt.EGL_OPENGL_ES3_BIT_KHR, includeRecordable = false)
        var tryEs3 = cfg != null
        if (cfg == null) {
            cfg = chooseBestConfig(eglDisplay, EGL14.EGL_OPENGL_ES2_BIT, includeRecordable = true)
                ?: chooseBestConfig(eglDisplay, EGL14.EGL_OPENGL_ES2_BIT, includeRecordable = false)
            tryEs3 = false
        }
        if (cfg == null) return false
        eglConfig = cfg

        if (tryEs3) {
            val es3Attribs = intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE)
            val ctx3 = EGL14.eglCreateContext(eglDisplay, cfg, EGL14.EGL_NO_CONTEXT, es3Attribs, 0)
            if (ctx3 != null && ctx3 != EGL14.EGL_NO_CONTEXT) {
                eglContext = ctx3
                isGles3 = true
            } else {
                EGL14.eglGetError() // Clear error before ES2 fallback
            }
        }
        if (eglContext == EGL14.EGL_NO_CONTEXT) {
            val es2Attribs = intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE)
            eglContext = EGL14.eglCreateContext(eglDisplay, cfg, EGL14.EGL_NO_CONTEXT, es2Attribs, 0)
            isGles3 = false
        }
        if (eglContext == EGL14.EGL_NO_CONTEXT) return false

        val surfAttribs = intArrayOf(EGL14.EGL_NONE)
        displaySurface = EGL14.eglCreateWindowSurface(eglDisplay, cfg, outputSurface, surfAttribs, 0)
        if (displaySurface == EGL14.EGL_NO_SURFACE) return false
        outputWindowSurface = outputSurface

        val current = EGL14.eglMakeCurrent(eglDisplay, displaySurface, displaySurface, eglContext)
        EGL14.eglGetError() // Drain any driver probe status
        return current
    }

    private fun linkProgram(vertSrc: String, fragSrc: String): Int {
        val vShader = compileShader(GLES20.GL_VERTEX_SHADER, vertSrc)
        val fShader = compileShader(GLES20.GL_FRAGMENT_SHADER, fragSrc)
        if (vShader == 0 || fShader == 0) {
            if (vShader != 0) GLES20.glDeleteShader(vShader)
            if (fShader != 0) GLES20.glDeleteShader(fShader)
            return 0
        }

        val prog = GLES20.glCreateProgram()
        GLES20.glAttachShader(prog, vShader)
        GLES20.glAttachShader(prog, fShader)
        GLES20.glBindAttribLocation(prog, 0, "aPosition")
        GLES20.glBindAttribLocation(prog, 1, "aTexCoord")
        GLES20.glLinkProgram(prog)
        val linkStatus = IntArray(1)
        GLES20.glGetProgramiv(prog, GLES20.GL_LINK_STATUS, linkStatus, 0)
        GLES20.glDeleteShader(vShader)
        GLES20.glDeleteShader(fShader)
        if (linkStatus[0] == 0) {
            Log.e(TAG, "Shader link error: ${GLES20.glGetProgramInfoLog(prog)}")
            GLES20.glDeleteProgram(prog)
            return 0
        }
        return prog
    }

    private fun initGlResources(): Boolean {
        programId = if (isGles3) {
            linkProgram(VERTEX_SHADER, FRAGMENT_SHADER_OES).also { prog ->
                if (prog == 0) {
                    Log.w(TAG, "Falling back to OpenGL ES 2.0 shader pipeline")
                    isGles3 = false
                }
            }
        } else {
            0
        }
        if (programId == 0) {
            programId = linkProgram(VERTEX_SHADER_ES2, FRAGMENT_SHADER_OES_ES2)
        }
        if (programId == 0) return false

        val texIds = IntArray(2)
        GLES20.glGenTextures(2, texIds, 0)
        oesTextureId = texIds[0]
        lutTextureId = texIds[1]

        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTextureId)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)

        return true
    }

    private fun uploadLutIfNeeded() {
        if (!lutDirty) return
        lutDirty = false
        if (!isGles3) {
            hasLutUploaded = false
            return
        }
        val lut = pendingLut
        if (lut == null) {
            hasLutUploaded = false
            return
        }
        val bytes = ByteArray(lut.data.size) { i ->
            (lut.data[i].coerceIn(0f, 1f) * 255f).toInt().toByte()
        }
        val buf = ByteBuffer.allocateDirect(bytes.size).apply {
            put(bytes)
            position(0)
        }
        GLES30.glBindTexture(GLES30.GL_TEXTURE_3D, lutTextureId)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_WRAP_R, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexImage3D(
            GLES30.GL_TEXTURE_3D,
            0,
            GLES30.GL_RGB8,
            lut.size,
            lut.size,
            lut.size,
            0,
            GLES30.GL_RGB,
            GLES30.GL_UNSIGNED_BYTE,
            buf
        )
        hasLutUploaded = true
    }

    private fun renderFrame() {
        val st = cameraSurfaceTexture ?: return
        if (programId == 0 || eglDisplay == EGL14.EGL_NO_DISPLAY || displaySurface == EGL14.EGL_NO_SURFACE) return
        if (outputWindowSurface?.isValid != true) return

        if (!EGL14.eglMakeCurrent(eglDisplay, displaySurface, displaySurface, eglContext)) return
        runCatching {
            st.updateTexImage()
            st.getTransformMatrix(texMatrix)
        }.onFailure { return }
        // Clear any benign driver probe error (e.g. EGL_PROTECTED_CONTENT_EXT 0x32c0 on EGL_emulation)
        EGL14.eglGetError()

        uploadLutIfNeeded()

        val params = currentParams
        val timestampNs = st.timestamp.takeIf { it > 0L } ?: System.nanoTime()

        // Pass 1: Live Viewfinder with aspect-correct center-crop + Peaking/Zebras
        drawQuad(previewWidth, previewHeight, params, encodePass = false)
        EGL14.eglSwapBuffers(eglDisplay, displaySurface)

        // Pass 2: Hardware DirectLog / Log Video EGL Surface (Open Gate 4:3 or 8K@30, clean, zero overlays)
        if (isEncodingActive && encoderSurface != EGL14.EGL_NO_SURFACE) {
            if (EGL14.eglMakeCurrent(eglDisplay, encoderSurface, encoderSurface, eglContext)) {
                drawQuad(encoderWidth, encoderHeight, params, encodePass = true)
                EGLExt.eglPresentationTimeANDROID(eglDisplay, encoderSurface, timestampNs)
                EGL14.eglSwapBuffers(eglDisplay, encoderSurface)
                EGL14.eglMakeCurrent(eglDisplay, displaySurface, displaySurface, eglContext)
            }
        }

        frameCallback?.invoke(timestampNs)
    }

    private fun computeAspectUvScale(targetW: Int, targetH: Int, isPortraitViewport: Boolean): Pair<Float, Float> {
        val srcW = if (isPortraitViewport) cameraBufferHeight.toFloat() else cameraBufferWidth.toFloat()
        val srcH = if (isPortraitViewport) cameraBufferWidth.toFloat() else cameraBufferHeight.toFloat()
        val srcAspect = (srcW / srcH.coerceAtLeast(1f)).coerceAtLeast(0.1f)
        val dstAspect = (targetW.toFloat() / targetH.toFloat().coerceAtLeast(1f)).coerceAtLeast(0.1f)
        return if (dstAspect > srcAspect) {
            1f to (srcAspect / dstAspect)
        } else {
            (dstAspect / srcAspect) to 1f
        }
    }

    private fun drawQuad(width: Int, height: Int, params: ShaderRenderParams, encodePass: Boolean) {
        GLES20.glViewport(0, 0, width, height)
        GLES20.glClearColor(0.03f, 0.035f, 0.04f, 1f)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
        GLES20.glUseProgram(programId)

        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTextureId)
        GLES20.glUniform1i(GLES20.glGetUniformLocation(programId, "uCameraTex"), 0)

        if (isGles3) {
            GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_3D, lutTextureId)
            GLES20.glUniform1i(GLES20.glGetUniformLocation(programId, "uLutTex"), 1)
            GLES20.glUniform1i(GLES20.glGetUniformLocation(programId, "uHasLut"), if (hasLutUploaded) 1 else 0)
            GLES20.glUniform1f(GLES20.glGetUniformLocation(programId, "uLutStrength"), params.renderStyle.lutStrength)
        }

        val dispRot = displayRotationDeg
        val isPortraitContent = if (encodePass) {
            dispRot == 0 || dispRot == 180
        } else {
            height > width
        }
        val (uvScaleX, uvScaleY) = computeAspectUvScale(width, height, isPortraitViewport = isPortraitContent)
        GLES20.glUniform2f(GLES20.glGetUniformLocation(programId, "uUvScale"), uvScaleX, uvScaleY)

        val mirrorX = if (!encodePass && params.isFrontCamera) 1 else 0
        GLES20.glUniform1i(GLES20.glGetUniformLocation(programId, "uMirrorX"), mirrorX)

        // Front camera faces the user, so device CCW rotation rotates the scene CW relative to portrait UV space
        val effectiveRot = if (params.isFrontCamera) {
            (360 - dispRot) % 360
        } else {
            dispRot
        }
        GLES20.glUniform1i(GLES20.glGetUniformLocation(programId, "uDisplayRotationDeg"), effectiveRot)

        GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(programId, "uTexMatrix"), 1, false, texMatrix, 0)

        val rs = params.renderStyle
        GLES20.glUniform1f(GLES20.glGetUniformLocation(programId, "uGainEv"), rs.gain)

        val wbDelta = (params.wbKelvin - 5500f) / 4500f
        val tintDelta = params.wbTint / 100f
        GLES20.glUniform3f(
            GLES20.glGetUniformLocation(programId, "uWbGains"),
            (1f + wbDelta * 0.25f).coerceIn(0.65f, 1.55f),
            (1f - tintDelta * 0.12f).coerceIn(0.75f, 1.25f),
            (1f - wbDelta * 0.28f).coerceIn(0.65f, 1.55f)
        )

        if (isGles3) {
            GLES20.glUniform2f(GLES20.glGetUniformLocation(programId, "uTexelSize"), 1f / width, 1f / height)
            GLES20.glUniform1f(GLES20.glGetUniformLocation(programId, "uContrast"), rs.contrast)
            GLES20.glUniform1f(GLES20.glGetUniformLocation(programId, "uBlackPoint"), rs.blackPoint)
            GLES20.glUniform1f(GLES20.glGetUniformLocation(programId, "uWhitePoint"), rs.whitePoint)
            GLES20.glUniform1f(GLES20.glGetUniformLocation(programId, "uHighlights"), rs.highlights)
            GLES20.glUniform1f(GLES20.glGetUniformLocation(programId, "uMidtones"), rs.midtones)
            GLES20.glUniform1f(GLES20.glGetUniformLocation(programId, "uShadows"), rs.shadows)
            GLES20.glUniform1f(GLES20.glGetUniformLocation(programId, "uSaturation"), rs.saturation)
            GLES20.glUniform1f(GLES20.glGetUniformLocation(programId, "uSharpness"), rs.sharpness)
            GLES20.glUniform1i(GLES20.glGetUniformLocation(programId, "uKeepVignette"), if (rs.keepVignetting) 1 else 0)
            GLES20.glUniform1i(GLES20.glGetUniformLocation(programId, "uHighlightRecon"), if (rs.highlightReconstruction) 1 else 0)

            GLES20.glUniform1i(GLES20.glGetUniformLocation(programId, "uTonemapMode"), rs.tonemappingMode.shaderIndex)
            val curveIdx = if (params.isLogOutputEnabled) params.logCurve.shaderIndex else 0
            GLES20.glUniform1i(GLES20.glGetUniformLocation(programId, "uTransferCurve"), curveIdx)
            GLES20.glUniform1i(GLES20.glGetUniformLocation(programId, "uShowPeaking"), if (params.showFocusPeaking) 1 else 0)
            GLES20.glUniform1i(GLES20.glGetUniformLocation(programId, "uShowZebras"), if (params.showZebras) 1 else 0)
            GLES20.glUniform1i(GLES20.glGetUniformLocation(programId, "uEncodePass"), if (encodePass) 1 else 0)

            val timeSec = ((System.nanoTime() - startTimeNs) / 1_000_000_000.0).toFloat()
            GLES20.glUniform1f(GLES20.glGetUniformLocation(programId, "uTimeSec"), timeSec)
            GLES20.glUniform1f(GLES20.glGetUniformLocation(programId, "uHdrRollOff"), params.hdrRollOff)

            val vhl = params.videoHighlightRecon
            val enableVideoColorProp = vhl.enabled && !params.isRawVideoMode
            GLES20.glUniform1i(GLES20.glGetUniformLocation(programId, "uVideoHlEnabled"), if (enableVideoColorProp) 1 else 0)
            GLES20.glUniform1f(GLES20.glGetUniformLocation(programId, "uVideoHlThreshold"), vhl.threshold.coerceIn(0.70f, 0.99f))
            GLES20.glUniform1f(GLES20.glGetUniformLocation(programId, "uVideoHlStrength"), vhl.strength.coerceIn(0f, 1f))

            val rad = params.radialEdgeCorrection
            val enableRad = rad.hasActiveAdjustments && !params.isRawVideoMode
            GLES20.glUniform1i(GLES20.glGetUniformLocation(programId, "uRadialEnabled"), if (enableRad) 1 else 0)
            val radInner = rad.innerRadius.coerceIn(0.15f, 0.85f)
            val radOuter = (radInner + rad.feather.coerceIn(0.10f, 1.0f)).coerceIn(radInner + 0.08f, 1.35f)
            GLES20.glUniform2f(GLES20.glGetUniformLocation(programId, "uRadialGeo"), radInner, radOuter)
            GLES20.glUniform4f(
                GLES20.glGetUniformLocation(programId, "uRadialTone"),
                rad.exposureVignette,
                rad.contrast,
                rad.sharpness,
                rad.dehaze
            )
            GLES20.glUniform4f(
                GLES20.glGetUniformLocation(programId, "uRadialDetail"),
                rad.lumaNoise,
                rad.chromaNoise,
                rad.texture,
                rad.clarity
            )
        }

        vertexBuffer.position(0)
        GLES20.glEnableVertexAttribArray(0)
        GLES20.glVertexAttribPointer(0, 2, GLES20.GL_FLOAT, false, 16, vertexBuffer)

        vertexBuffer.position(2)
        GLES20.glEnableVertexAttribArray(1)
        GLES20.glVertexAttribPointer(1, 2, GLES20.GL_FLOAT, false, 16, vertexBuffer)

        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        GLES20.glDisableVertexAttribArray(0)
        GLES20.glDisableVertexAttribArray(1)
    }

    private fun compileShader(type: Int, source: String): Int {
        val shader = GLES20.glCreateShader(type)
        GLES20.glShaderSource(shader, source)
        GLES20.glCompileShader(shader)
        val compiled = IntArray(1)
        GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, compiled, 0)
        if (compiled[0] == 0) {
            Log.e(TAG, "GLSL compile error: ${GLES20.glGetShaderInfoLog(shader)}")
            GLES20.glDeleteShader(shader)
            return 0
        }
        return shader
    }

    private fun releaseInternal() {
        detachEncoderSurfaceInternal()
        runCatching { cameraSurfaceTexture?.setOnFrameAvailableListener(null) }
        runCatching { cameraInputSurface?.release() }
        cameraInputSurface = null
        runCatching { cameraSurfaceTexture?.release() }
        cameraSurfaceTexture = null

        val hasCurrentContext = eglDisplay != EGL14.EGL_NO_DISPLAY &&
            displaySurface != EGL14.EGL_NO_SURFACE &&
            eglContext != EGL14.EGL_NO_CONTEXT &&
            EGL14.eglMakeCurrent(eglDisplay, displaySurface, displaySurface, eglContext)

        if (hasCurrentContext) {
            if (programId != 0) {
                GLES20.glDeleteProgram(programId)
            }
            if (oesTextureId != 0 || lutTextureId != 0) {
                GLES20.glDeleteTextures(2, intArrayOf(oesTextureId, lutTextureId), 0)
            }
        }
        programId = 0
        oesTextureId = 0
        lutTextureId = 0
        hasLutUploaded = false

        if (eglDisplay != EGL14.EGL_NO_DISPLAY) {
            EGL14.eglMakeCurrent(eglDisplay, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            if (displaySurface != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(eglDisplay, displaySurface)
            if (eglContext != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(eglDisplay, eglContext)
            EGL14.eglReleaseThread()
            if (eglInitialized) {
                EGL14.eglTerminate(eglDisplay)
            }
        }
        eglInitialized = false
        isGles3 = false
        eglConfig = null
        outputWindowSurface = null
        displaySurface = EGL14.EGL_NO_SURFACE
        eglContext = EGL14.EGL_NO_CONTEXT
        eglDisplay = EGL14.EGL_NO_DISPLAY
    }
}
