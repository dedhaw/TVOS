package com.halo.tvhome;

import android.graphics.Bitmap;
import android.opengl.EGL14;
import android.opengl.EGLConfig;
import android.opengl.EGLContext;
import android.opengl.EGLDisplay;
import android.opengl.EGLSurface;
import android.opengl.EGLExt;
import android.opengl.GLES30;
import android.opengl.GLUtils;
import android.util.Log;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;

/**
 * Single shared offscreen EGL14 + GLES30 renderer bound exclusively to {@link LiquidGlass#EXECUTOR}.
 * Ports the bilalgursen/liquid-glass WebGL2 fragment shader faithfully to OpenGL ES 3.0 (#version 300 es)
 * for Android 9 (SDK 28). Falls back cleanly (returns {@code null}) on any EGL/GL error.
 */
final class LiquidGlassGl {
    private static final String TAG = "LiquidGlassGl";
    private static final float DESIGN_HEIGHT = 120.0f;

    private static final String VERTEX_SHADER =
            "#version 300 es\n"
          + "in vec2 a;\n"
          + "void main() { gl_Position = vec4(a, 0.0, 1.0); }\n";

    private static final String FRAGMENT_SHADER =
            "#version 300 es\n"
          + "precision highp float;\n"
          + "uniform vec2 uSize, uCenter, uHalf, uLightDir;\n"
          + "uniform float uUnit, uDevicePx, uCssPx, uRadius, uBevel, uBand, uFieldRadius;\n"
          + "uniform float uRim, uCaustic, uInner, uTopRefl, uTopBase, uRimWidth, uFresnel;\n"
          + "uniform float uLightMix, uEdgeClear;\n"
          + "uniform vec3 uSurface, uColor, uBorder;\n"
          + "uniform float uBorderWidth, uBorderAlpha;\n"
          + "uniform vec4 uOutline;\n"
          + "uniform float uOutlineWidth;\n"
          + "uniform sampler2D uBack, uAround;\n"
          + "uniform float uTextured, uRefract, uMag, uDisp, uBlurCenter, uBlurEdge, uBlurShift;\n"
          + "uniform float uFrost, uFrostBlur, uFrostMix, uFrostEdge, uSaturation, uBendCurve, uEdgeBand;\n"
          + "uniform float uBackSkip;\n"
          + "uniform vec2 uRadial;\n"
          + "uniform vec4 uBezel;\n"
          + "uniform float uBezelShine;\n"
          + "uniform vec4 uGlow;\n"
          + "uniform vec4 uAroundBox;\n"
          + "uniform float uAroundScale, uReach;\n"
          + "uniform vec4 uMirror, uSeen;\n"
          + "uniform vec2 uBounce;\n"
          + "uniform float uFall, uSoft;\n"
          + "uniform vec2 uUnder;\n"
          + "out vec4 outColor;\n"
          + "\n"
          + "vec2 toUv(vec2 d) {\n"
          + "  return clamp((d - uAroundBox.xy) / uAroundBox.zw, vec2(0.0005), vec2(0.9995));\n"
          + "}\n"
          + "vec3 backdrop(vec2 st, float lod) {\n"
          + "  vec4 c = textureLod(uBack, st, max(lod - uBackSkip, 0.0));\n"
          + "  return c.rgb + (1.0 - c.a) * uSurface;\n"
          + "}\n"
          + "vec3 around(vec2 d, float spread) {\n"
          + "  vec2 st = clamp((d - uAroundBox.xy) / uAroundBox.zw, vec2(0.002), vec2(0.998));\n"
          + "  vec4 c = textureLod(uAround, st, log2(max(spread * uAroundScale, 1.0)));\n"
          + "  return c.rgb + (1.0 - c.a) * uSurface;\n"
          + "}\n"
          + "vec3 frosted(vec2 p, float sigma) {\n"
          + "  float lod = max(log2(sigma * 0.8 * uUnit) - 0.5, 0.0);\n"
          + "  vec3 sum = vec3(0.0);\n"
          + "  float total = 0.0;\n"
          + "  for (int i = 0; i < 32; i++) {\n"
          + "    float f = float(i) + 0.5;\n"
          + "    float r = sqrt(f / 32.0) * 2.5 * sigma;\n"
          + "    float a = f * 2.39996323;\n"
          + "    float w = exp(-0.5 * r * r / (sigma * sigma));\n"
          + "    sum += backdrop(toUv(p + r * vec2(cos(a), sin(a))), lod) * w;\n"
          + "    total += w;\n"
          + "  }\n"
          + "  return sum / total;\n"
          + "}\n"
          + "vec3 bent(vec2 p, vec2 bend, float split, float lod) {\n"
          + "  return vec3(\n"
          + "    backdrop(toUv(p + bend * (1.0 + split)), lod).r,\n"
          + "    backdrop(toUv(p + bend), lod).g,\n"
          + "    backdrop(toUv(p + bend * (1.0 - split)), lod).b);\n"
          + "}\n"
          + "float roundRect(vec2 p, vec2 b, float r) {\n"
          + "  vec2 q = abs(p) - b + r;\n"
          + "  return length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - r;\n"
          + "}\n"
          + "float shape(vec2 p) {\n"
          + "  return roundRect(p, uHalf, uRadius);\n"
          + "}\n"
          + "float field(vec2 p) {\n"
          + "  return roundRect(p, uHalf, uFieldRadius);\n"
          + "}\n"
          + "vec3 dim(vec3 k) { return pow(clamp(k, 0.0, 1.0), vec3(1.0 / 2.2)); }\n"
          + "float height(vec2 p, float bevel) {\n"
          + "  float t = pow(clamp(-shape(p) / bevel, 0.0, 1.0), 1.0 / 1.4);\n"
          + "  return sqrt(1.0 - (1.0 - t) * (1.0 - t));\n"
          + "}\n"
          + "float radialRatio(float d) {\n"
          + "  return clamp(1.0 - abs(d) / (min(uHalf.x, uHalf.y) * uEdgeBand / 0.35), 0.0, 1.0);\n"
          + "}\n"
          + "vec2 radialBend(vec2 q, float d) {\n"
          + "  float k = pow(radialRatio(d), uBendCurve) * smoothstep(1.5 * uCssPx, -0.5 * uCssPx, d);\n"
          + "  return -q / max(length(q), 1e-4) * k * uRadial;\n"
          + "}\n"
          + "vec3 frostedRadial(vec2 q, float dq, float sigma) {\n"
          + "  float lod = max(log2(sigma * 0.8 * uUnit) - 0.5, 0.0);\n"
          + "  vec3 sum = vec3(0.0);\n"
          + "  float total = 0.0;\n"
          + "  for (int i = 0; i < 32; i++) {\n"
          + "    float f = float(i) + 0.5;\n"
          + "    float r = sqrt(f / 32.0) * 2.5 * sigma;\n"
          + "    float a = f * 2.39996323;\n"
          + "    vec2 t = q + r * vec2(cos(a), sin(a));\n"
          + "    float dt = shape(t);\n"
          + "    float w = exp(-0.5 * r * r / (sigma * sigma)) * step(dt, 0.0);\n"
          + "    sum += backdrop(toUv(uCenter + t + radialBend(t, dt)), lod) * w;\n"
          + "    total += w;\n"
          + "  }\n"
          + "  return total > 1e-4 ? sum / total : backdrop(toUv(uCenter + q + radialBend(q, dq)), lod);\n"
          + "}\n"
          + "\n"
          + "void main() {\n"
          + "  // FBO row 0 (gl_FragCoord.y = 0.5) maps directly to row 0 (top) of Android Bitmap.\n"
          + "  vec2 px = gl_FragCoord.xy;\n"
          + "  vec2 local = px / uUnit - uCenter;\n"
          + "  float dist = shape(local);\n"
          + "  float aa = max(fwidth(dist), 1e-4);\n"
          + "  float ny = local.y / uHalf.y;\n"
          + "  float nx = local.x / uHalf.x;\n"
          + "  float ly = local.y;\n"
          + "\n"
          + "  float e = 1.25;\n"
          + "  float h = height(local, uBevel);\n"
          + "  vec2 grad = vec2(height(local + vec2(e, 0.0), uBevel) - h, height(local + vec2(0.0, e), uBevel) - h) / e;\n"
          + "  vec3 normal = normalize(vec3(-grad * 42.0, 1.0));\n"
          + "  float depth = clamp(1.0 - h, 0.0, 1.0);\n"
          + "  float edge = 1.0 - smoothstep(0.0, uBevel * uEdgeBand, -dist);\n"
          + "  vec2 dir = normalize(vec2(shape(local + vec2(e, 0.0)) - dist, shape(local + vec2(0.0, e)) - dist) + 1e-6);\n"
          + "\n"
          + "  vec3 glass;\n"
          + "  if (uTextured > 0.5 && uBezel.x > 0.0) {\n"
          + "    float fd = field(local);\n"
          + "    vec2 way = normalize(vec2(field(local + vec2(e, 0.0)) - fd, field(local + vec2(0.0, e)) - fd) + 1e-6);\n"
          + "    float x = clamp(-dist / uBezel.x, 0.0, 1.0);\n"
          + "    float pull = uBezel.y * (1.0 - sqrt((2.0 - x) * x));\n"
          + "    vec2 base = uCenter + local / uBezel.z - way * pull;\n"
          + "    vec2 spread = way * pull * uBezel.w;\n"
          + "    bool split = dot(spread, spread) * uUnit * uUnit >= 0.04;\n"
          + "    if (uFrostBlur > 0.0) {\n"
          + "      glass = split\n"
          + "        ? vec3(frosted(base + spread * 0.7778, uFrostBlur).r, frosted(base, uFrostBlur).g, frosted(base - spread * 0.7778, uFrostBlur).b)\n"
          + "        : frosted(base, uFrostBlur);\n"
          + "    } else if (split) {\n"
          + "      float wide = max(log2(max(length(spread) * uUnit / 3.0, 1.0)), 0.0);\n"
          + "      vec3 a = backdrop(toUv(base + spread), wide);\n"
          + "      vec3 b = backdrop(toUv(base + spread * 0.6667), wide);\n"
          + "      vec3 c = backdrop(toUv(base + spread * 0.3333), wide);\n"
          + "      vec3 d = backdrop(toUv(base), wide);\n"
          + "      vec3 f = backdrop(toUv(base - spread * 0.3333), wide);\n"
          + "      vec3 g = backdrop(toUv(base - spread * 0.6667), wide);\n"
          + "      vec3 k = backdrop(toUv(base - spread), wide);\n"
          + "      glass = vec3(\n"
          + "        (a.r + b.r * 0.6667 + c.r * 0.3333) * 0.5,\n"
          + "        (b.g * 0.3333 + c.g * 0.6667 + d.g + f.g * 0.6667 + g.g * 0.3333) / 3.0,\n"
          + "        (f.b * 0.3333 + g.b * 0.6667 + k.b) * 0.5);\n"
          + "    } else {\n"
          + "      glass = backdrop(toUv(base), 0.0);\n"
          + "    }\n"
          + "    if (uSaturation != 1.0) glass = max(mix(vec3(dot(glass, vec3(0.2126, 0.7152, 0.0722))), glass, uSaturation), 0.0);\n"
          + "  } else if (uTextured > 0.5 && (uRadial.x > 0.0 || uRadial.y > 0.0)) {\n"
          + "    float ratio = radialRatio(dist);\n"
          + "    float sharpLod = max(uBlurShift, 0.0);\n"
          + "    if (uFrostBlur > 0.0) {\n"
          + "      vec3 frost = frostedRadial(local, dist, uFrostBlur * mix(1.0, uFrostEdge, pow(ratio, 1.3)));\n"
          + "      glass = uFrostMix < 1.0 ? mix(bent(uCenter + local, radialBend(local, dist), uDisp * 0.35, sharpLod), frost, uFrostMix) : frost;\n"
          + "    } else {\n"
          + "      glass = bent(uCenter + local, radialBend(local, dist), uDisp * 0.35, sharpLod);\n"
          + "    }\n"
          + "    if (uSaturation != 1.0) glass = max(mix(vec3(dot(glass, vec3(0.2126, 0.7152, 0.0722))), glass, uSaturation), 0.0);\n"
          + "  } else if (uTextured > 0.5) {\n"
          + "    float bendEdge = edge;\n"
          + "    vec2 bendDir = dir;\n"
          + "    if (uBand > 0.0) {\n"
          + "      float fd = field(local);\n"
          + "      bendDir = normalize(vec2(field(local + vec2(e, 0.0)) - fd, field(local + vec2(0.0, e)) - fd) + 1e-6);\n"
          + "      bendEdge = 1.0 - smoothstep(0.0, uBand, -fd);\n"
          + "    }\n"
          + "    vec2 magnified = local / (uMag * h + 1.0);\n"
          + "    vec2 bend = -bendDir * uRefract * pow(bendEdge, uBendCurve);\n"
          + "    float split = uDisp * 0.35;\n"
          + "    float lod = max(mix(uBlurCenter, uBlurEdge, pow(bendEdge, 1.3)) + uBlurShift, 0.0);\n"
          + "    vec2 at = uCenter + magnified;\n"
          + "    if (uFrostBlur > 0.0) {\n"
          + "      vec3 frost = frosted(at + bend, uFrostBlur * mix(1.0, uFrostEdge, pow(bendEdge, 1.3)));\n"
          + "      glass = uFrostMix < 1.0 ? mix(bent(at, bend, split, lod), frost, uFrostMix) : frost;\n"
          + "    } else {\n"
          + "      glass = bent(at, bend, split, lod);\n"
          + "    }\n"
          + "    if (uSaturation != 1.0) glass = max(mix(vec3(dot(glass, vec3(0.2126, 0.7152, 0.0722))), glass, uSaturation), 0.0);\n"
          + "  } else {\n"
          + "    glass = mix(uSurface, uColor, 1.0 - edge * uEdgeClear);\n"
          + "  }\n"
          + "\n"
          + "  // Top reflection.\n"
          + "  float top = (1.0 - smoothstep(-0.05, 0.75, ny)) * (1.0 - nx * 0.12) * uTopRefl * 0.6 + uTopBase;\n"
          + "  vec3 topDim = dim(1.0 - vec3(1.0, 1.0, 0.72) * top);\n"
          + "  glass *= topDim;\n"
          + "\n"
          + "  // Frosted resting tint mix.\n"
          + "  glass = mix(glass, uColor, uFrost * step(0.5, uTextured));\n"
          + "\n"
          + "  // Inner shading: just inside the rim, a wide band on the left, a deep ring.\n"
          + "  float up = clamp(-dir.y, 0.0, 1.0);\n"
          + "  float right = clamp(dir.x, 0.0, 1.0);\n"
          + "  float left = clamp(-dir.x, 0.0, 1.0);\n"
          + "  float down = clamp(dir.y, 0.0, 1.0);\n"
          + "  float innerBand = smoothstep(uBevel * -0.19, uBevel * -0.024, dist);\n"
          + "  glass *= dim(vec3(1.0 - innerBand * (up + left * 0.6 + right * 0.3 + down * 0.15) * uInner * 2.2));\n"
          + "  float deepBand = smoothstep(uBevel * -0.73, uBevel * -0.13, dist);\n"
          + "  glass *= dim(vec3(1.0 - deepBand * left * uInner * 2.0));\n"
          + "  float hx = (dist + uBevel * 0.45) / (uBevel * 0.26);\n"
          + "  float ring = exp(-hx * hx);\n"
          + "  glass *= dim(vec3(1.0 - ring * (right * 0.9 + up * 0.5 + left * 0.4 + down * 0.3) * uInner * 1.5));\n"
          + "\n"
          + "  // Rim light + fresnel + surrounding mirror.\n"
          + "  float fresnel = pow(clamp(1.0 - normal.z, 0.0, 1.0), 6.0);\n"
          + "  float rimW = max(uDevicePx * 1.1, 1.0) * uRimWidth;\n"
          + "  float rimLine = 1.0 - smoothstep(0.0, rimW * 1.6, abs(dist + rimW * 1.8));\n"
          + "  float fall = exp(-(ly / 30.0) * (ly / 30.0));\n"
          + "  float studio = right * right * fall * 0.9 + down * down * 0.2 + left * left * 0.55;\n"
          + "  float lightCos = dot(dir, uLightDir);\n"
          + "  float facing = clamp(lightCos, 0.0, 1.0);\n"
          + "  float away = clamp(-lightCos, 0.0, 1.0);\n"
          + "  float aimed = facing * facing * 0.9 + away * away * 0.55;\n"
          + "  float lean = uLightMix * 0.4;\n"
          + "  float rimDir = mix(studio, aimed, lean);\n"
          + "  float front = mix(right, facing, lean);\n"
          + "  float back = mix(left, away, lean);\n"
          + "\n"
          + "  float into = clamp(-dist / uMirror.z, 0.0, 1.0);\n"
          + "  float look = uReach * (1.0 - into);\n"
          + "  vec2 rimAt = uCenter + local - dir * dist;\n"
          + "  vec2 across = vec2(-dir.y, dir.x) * uSoft * 0.7;\n"
          + "  bool mirrors = uMirror.x + uMirror.y > 0.0 && into < 1.0;\n"
          + "  float inside = min(uHalf.x, uHalf.y);\n"
          + "  vec3 seen = vec3(0.0);\n"
          + "  vec3 under = mirrors ? vec3(0.0) : uSurface;\n"
          + "  if (mirrors) {\n"
          + "    for (int i = 0; i < 3; i++) {\n"
          + "      float ahead = look * (0.4 + 0.3 * float(i));\n"
          + "      vec2 at = rimAt + dir * ahead;\n"
          + "      seen += (around(at, uSoft) * 0.4 + around(at + across, uSoft) * 0.3 + around(at - across, uSoft) * 0.3) * uSeen[i];\n"
          + "      vec2 below = rimAt - dir * min(ahead, inside);\n"
          + "      under += (around(below, uSoft) * 0.4 + around(below + across, uSoft) * 0.3 + around(below - across, uSoft) * 0.3) * uSeen[i];\n"
          + "    }\n"
          + "  }\n"
          + "  vec3 lies = abs(under - uSurface);\n"
          + "  under = mix(uSurface, under, smoothstep(uUnder.x, uUnder.y, max(max(lies.r, lies.g), lies.b)));\n"
          + "  float seenMax = max(max(seen.r, seen.g), seen.b);\n"
          + "  vec3 bounce = mix(vec3(1.0), seen / max(seenMax, 1e-3), smoothstep(0.08, 0.5, seenMax) * uBounce.y);\n"
          + "  vec3 rimCol = mix(vec3(1.0), bounce, down * 0.6);\n"
          + "  rimCol = mix(rimCol, bounce * uBounce.x, back * 0.85);\n"
          + "  glass += rimCol * (rimLine * rimDir * uRim + fresnel * front * uFresnel * step(0.001, uRim));\n"
          + "\n"
          + "  if (mirrors) {\n"
          + "    vec3 differs = (seen - under) * uSeen.w;\n"
          + "    float much = max(max(abs(differs.r), abs(differs.g)), abs(differs.b));\n"
          + "    vec3 hue = differs / max(much, 1e-4);\n"
          + "    much = min(much, 1.0);\n"
          + "    float band = pow(1.0 - into, uFall) * uMirror.y * smoothstep(0.0, rimW * 1.8, -dist);\n"
          + "    float mirror = min(max(rimLine * uMirror.x, band), 1.0) * much;\n"
          + "    glass *= 1.0 - max(-hue, 0.0) * mirror * uMirror.w;\n"
          + "    glass += max(clamp(under + hue, 0.0, 1.0) - glass, 0.0) * mirror;\n"
          + "  }\n"
          + "\n"
          + "  // Glow luminance lift.\n"
          + "  if (uGlow.w > 0.0) {\n"
          + "    vec2 gd = (local - uGlow.xy) / max(uGlow.z, 1.0);\n"
          + "    float glowHere = uGlow.w * exp(-dot(gd, gd));\n"
          + "    float glassL = max(dot(glass, vec3(0.2126, 0.7152, 0.0722)), 1e-4);\n"
          + "    glass *= pow(glassL, 1.0 / (1.0 + glowHere)) / glassL;\n"
          + "  }\n"
          + "\n"
          + "  // Warm bottom caustic.\n"
          + "  glass += vec3(1.0, 0.92, 0.86) * smoothstep(0.72, 0.98, depth) * down * uCaustic;\n"
          + "\n"
          + "  // Inner border line + outer hairline outline + bezel rim shine.\n"
          + "  float lineAlpha = step(1e-4, uBorderWidth) * uBorderAlpha;\n"
          + "  glass = mix(glass, uBorder, smoothstep(-uBorderWidth - aa, -uBorderWidth + aa, dist) * lineAlpha);\n"
          + "  if (uOutlineWidth > 0.0) {\n"
          + "    glass = mix(glass, uOutline.rgb, smoothstep(-uOutlineWidth - aa, -uOutlineWidth + aa, dist) * uOutline.a);\n"
          + "  }\n"
          + "  if (uBezelShine > 0.0) {\n"
          + "    float toLight = abs(dir.x + dir.y);\n"
          + "    float along = max(-dist, 0.0) / (1.22 * uCssPx * sqrt(max(1.0, toLight)));\n"
          + "    if (along < 1.0) {\n"
          + "      glass = mix(glass, vec3(1.0), uBezelShine * pow(min(1.0, toLight), 1.5) * (1.0 - pow(along, 1.5)));\n"
          + "    }\n"
          + "  }\n"
          + "\n"
          + "  outColor = vec4(clamp(glass, 0.0, 1.0), 1.0);\n"
          + "}\n";

    private static EGLDisplay eglDisplay = EGL14.EGL_NO_DISPLAY;
    private static EGLContext eglContext = EGL14.EGL_NO_CONTEXT;
    private static EGLSurface eglSurface = EGL14.EGL_NO_SURFACE;
    private static boolean initialized;
    private static boolean unavailable;
    private static int transientFailures;
    private static final int MAX_TRANSIENT_FAILURES = 3;

    private static int program;
    private static int vbo;
    private static int fbo;
    private static int rbo;
    private static int fboW;
    private static int fboH;
    private static int backTex;
    private static ByteBuffer readBuf;

    // Uniform locations
    private static int uSize, uCenter, uHalf, uLightDir;
    private static int uUnit, uDevicePx, uCssPx, uRadius, uBevel, uBand, uFieldRadius;
    private static int uRim, uCaustic, uInner, uTopRefl, uTopBase, uRimWidth, uFresnel;
    private static int uLightMix, uEdgeClear;
    private static int uSurface, uColor, uBorder;
    private static int uBorderWidth, uBorderAlpha;
    private static int uOutline, uOutlineWidth;
    private static int uBack, uAround;
    private static int uTextured, uRefract, uMag, uDisp, uBlurCenter, uBlurEdge, uBlurShift;
    private static int uFrost, uFrostBlur, uFrostMix, uFrostEdge, uSaturation, uBendCurve, uEdgeBand;
    private static int uBackSkip;
    private static int uRadial, uBezel, uBezelShine, uGlow;
    private static int uAroundBox, uAroundScale, uReach;
    private static int uMirror, uSeen, uBounce, uFall, uSoft, uUnder;

    private static final String FRAGMENT_WITH_REACH;

    static {
        // Inject uReach uniform cleanly where look distance uses uReach instead of uSoft.
        FRAGMENT_WITH_REACH = FRAGMENT_SHADER
                .replace("uniform float uAroundScale;\n", "uniform float uAroundScale, uReach;\n")
                .replace("  float look = uSoft * (1.0 - into);\n"
                       + "  // Actually uReach passed via uFall? Wait: look distance is stored in uSeen? Let's pass uReach directly!\n",
                         "  float look = uReach * (1.0 - into);\n");
    }

    /**
     * Renders Liquid Glass on the GPU into an {@link Bitmap.Config#ARGB_8888} bitmap of size
     * {@code outW x outH}. Must be called on {@link LiquidGlass#EXECUTOR}. Returns {@code null}
     * if GLES30 is unavailable or fails so the caller can fall back to CPU.
     */
    static synchronized Bitmap render(Bitmap cropBmp, int outW, int outH,
                                      float cropLeftDu, float cropTopDu,
                                      float cropWidthDu, float cropHeightDu,
                                      float aroundScale, float backSkip,
                                      float cssPxPerDu, float radiusDu,
                                      float bevelDu, float bandDu, float fieldRadiusDu,
                                      float refractDu, float bendDepth, float bendCurve,
                                      float dispersion, float magnify, float zoom, float rimShine,
                                      float radialX, float radialY,
                                      float bezelDepthDu, float bezelPullDu, float bezelSplit,
                                      float frost, float frostBlurDu, float frostMix, float frostEdge,
                                      float saturation, float clearBlur, float clearBlurEdge,
                                      float lightStrength, float rim, float rimWidth,
                                      float fresnel, float inner, float reflection, float caustic,
                                      float mirrorGain, float reachedDu,
                                      int tintColor, int surfaceColor,
                                      int borderColor, float borderAlpha, float borderWidthDu,
                                      int outlineColor, float outlineAlpha, float outlineWidthDu,
                                      float lightDirX, float lightDirY, float lightMix,
                                      float glowXDu, float glowYDu, float glowRadiusDu, float glowAmount) {
        if (unavailable || cropBmp == null || cropBmp.isRecycled() || outW <= 0 || outH <= 0) {
            return null;
        }
        try {
            if (!ensureInit()) return null;
            if (!EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)) {
                Log.w(TAG, "eglMakeCurrent failed: 0x" + Integer.toHexString(EGL14.eglGetError()));
                releaseLocked();
                if (!ensureInit() || !EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)) {
                    failTransient();
                    return null;
                }
            }
            if (!ensureFbo(outW, outH)) {
                failTransient();
                return null;
            }
            // Drain any stale error flag left by a previous attempt before rendering.
            for (int i = 0; i < 8; i++) {
                if (GLES30.glGetError() == GLES30.GL_NO_ERROR) break;
            }

            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fbo);
            GLES30.glViewport(0, 0, outW, outH);
            GLES30.glUseProgram(program);

            // Upload padded backdrop crop once to texture unit 0, shared with unit 2 (uAround).
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0);
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, backTex);
            GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, cropBmp, 0);
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE);
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE);
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR);
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR_MIPMAP_LINEAR);
            GLES30.glGenerateMipmap(GLES30.GL_TEXTURE_2D);

            GLES30.glActiveTexture(GLES30.GL_TEXTURE2);
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, backTex);

            float unit = outH / DESIGN_HEIGHT;
            float hx = Math.max(outW * 0.5f / unit, 0.5f);
            float hy = Math.max(outH * 0.5f / unit, 0.5f);
            float cx = outW * 0.5f / unit;
            float cy = outH * 0.5f / unit;

            GLES30.glUniform2f(uSize, outW, outH);
            GLES30.glUniform2f(uCenter, cx, cy);
            GLES30.glUniform2f(uHalf, hx, hy);
            GLES30.glUniform2f(uLightDir, lightDirX, lightDirY);
            GLES30.glUniform1f(uUnit, unit);
            GLES30.glUniform1f(uDevicePx, 1.0f / unit);
            GLES30.glUniform1f(uCssPx, cssPxPerDu);
            GLES30.glUniform1f(uRadius, radiusDu);
            GLES30.glUniform1f(uBevel, bevelDu);
            GLES30.glUniform1f(uBand, bandDu);
            GLES30.glUniform1f(uFieldRadius, fieldRadiusDu);

            float str = clamp(lightStrength, 1e-4f, 3.0f);
            GLES30.glUniform1f(uRim, 0.55f * str * Math.max(0f, rim));
            GLES30.glUniform1f(uCaustic, 0.08f * str * Math.max(0f, caustic));
            GLES30.glUniform1f(uInner, 0.10f * str * Math.max(0f, inner));
            GLES30.glUniform1f(uTopRefl, 0.30f * str * Math.max(0f, reflection));
            GLES30.glUniform1f(uTopBase, 0.02f * str * Math.max(0f, reflection));
            GLES30.glUniform1f(uRimWidth, Math.max(0.05f, rimWidth));
            GLES30.glUniform1f(uFresnel, 0.02f * Math.max(0f, fresnel));
            GLES30.glUniform1f(uLightMix, clamp(lightMix, 0f, 1f));
            GLES30.glUniform1f(uEdgeClear, 0.2f);

            GLES30.glUniform3f(uSurface, r(surfaceColor), g(surfaceColor), b(surfaceColor));
            GLES30.glUniform3f(uColor, r(tintColor), g(tintColor), b(tintColor));
            GLES30.glUniform3f(uBorder, r(borderColor), g(borderColor), b(borderColor));
            GLES30.glUniform1f(uBorderWidth, borderWidthDu);
            GLES30.glUniform1f(uBorderAlpha, clamp(borderAlpha, 0f, 1f));
            GLES30.glUniform4f(uOutline, r(outlineColor), g(outlineColor), b(outlineColor), clamp(outlineAlpha, 0f, 1f));
            GLES30.glUniform1f(uOutlineWidth, outlineWidthDu);

            GLES30.glUniform1f(uTextured, 1.0f);
            GLES30.glUniform1f(uRefract, refractDu);
            GLES30.glUniform1f(uMag, Math.max(0f, magnify));
            GLES30.glUniform1f(uDisp, Math.max(0f, dispersion));
            GLES30.glUniform1f(uBlurCenter, Math.max(0f, clearBlur));
            GLES30.glUniform1f(uBlurEdge, Math.max(0f, clearBlurEdge));
            GLES30.glUniform1f(uBlurShift, (float) (Math.log(Math.max(unit / 2.27f, 1e-3f)) / Math.log(2.0)));
            GLES30.glUniform1f(uBackSkip, backSkip);

            GLES30.glUniform1f(uFrost, clamp(frost, 0f, 1f));
            GLES30.glUniform1f(uFrostBlur, Math.max(0f, frostBlurDu));
            GLES30.glUniform1f(uFrostMix, clamp(frostMix, 0f, 1f));
            GLES30.glUniform1f(uFrostEdge, Math.max(0.05f, frostEdge));
            GLES30.glUniform1f(uSaturation, Math.max(0f, saturation));
            GLES30.glUniform1f(uBendCurve, Math.max(0.05f, bendCurve));
            GLES30.glUniform1f(uEdgeBand, 0.35f * Math.max(0.05f, bendDepth));

            GLES30.glUniform2f(uRadial, radialX, radialY);
            GLES30.glUniform4f(uBezel, bezelDepthDu, bezelPullDu, clamp(zoom, 0.25f, 8.0f), Math.max(0f, bezelSplit));
            GLES30.glUniform1f(uBezelShine, clamp(rimShine, 0f, 1f));
            GLES30.glUniform4f(uGlow, glowXDu, glowYDu, Math.max(1.0f, glowRadiusDu), Math.max(0f, glowAmount));

            GLES30.glUniform4f(uAroundBox, cropLeftDu, cropTopDu, cropWidthDu, cropHeightDu);
            GLES30.glUniform1f(uAroundScale, aroundScale);
            GLES30.glUniform1f(uReach, reachedDu);

            float clear = clamp((1.0f - clamp(frost, 0f, 1f)) / 0.4f, 0f, 1f);
            float mirror = str * Math.max(0f, mirrorGain) * clear;
            float deep = 0.58f * Math.max(1.0f, Math.min(hx, Math.min(hy, reachedDu > 0f ? reachedDu : Float.POSITIVE_INFINITY)));
            GLES30.glUniform4f(uMirror, mirror, 0.7f * mirror, Math.max(0.01f, deep), 0.65f);
            GLES30.glUniform4f(uSeen, 0.25f, 0.35f, 0.40f, 1.8f);
            GLES30.glUniform2f(uBounce, 0.6f, clear);
            GLES30.glUniform1f(uFall, 1.0f);
            GLES30.glUniform1f(uSoft, Math.max(0f, reachedDu));
            GLES30.glUniform2f(uUnder, 0.08f, 0.24f);

            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vbo);
            GLES30.glEnableVertexAttribArray(0);
            GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 0, 0);
            GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3);

            int byteCount = outW * outH * 4;
            if (readBuf == null || readBuf.capacity() < byteCount) {
                readBuf = ByteBuffer.allocateDirect(byteCount).order(ByteOrder.nativeOrder());
            }
            readBuf.clear();
            readBuf.limit(byteCount);
            GLES30.glPixelStorei(GLES30.GL_PACK_ALIGNMENT, 4);
            GLES30.glReadPixels(0, 0, outW, outH, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, readBuf);

            int glErr = GLES30.glGetError();
            if (glErr != GLES30.GL_NO_ERROR) {
                Log.w(TAG, "GL error during render: 0x" + Integer.toHexString(glErr));
                failTransient();
                return null;
            }

            readBuf.rewind();
            Bitmap out = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888);
            out.copyPixelsFromBuffer(readBuf);
            transientFailures = 0;
            return out;
        } catch (Throwable t) {
            Log.w(TAG, "GLES30 render failed, falling back to CPU", t);
            failTransient();
            return null;
        }
    }

    private static void failTransient() {
        releaseLocked();
        if (++transientFailures >= MAX_TRANSIENT_FAILURES) {
            unavailable = true;
        }
    }

    /** Tears down all EGL14 / GLES30 resources cleanly. Safe to call from {@link LiquidGlass#EXECUTOR}. */
    static synchronized void release() {
        unavailable = false;
        transientFailures = 0;
        releaseLocked();
    }

    /**
     * One-time off-main warm-up: initializes the shared EGL/GLES30 context, compiles and links
     * the shader program, and validates a small offscreen FBO so the first visible bake is fast.
     */
    static synchronized void warmup() {
        if (initialized || unavailable) return;
        try {
            if (!ensureInit()) return;
            if (!EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)) {
                releaseLocked();
                return;
            }
            for (int i = 0; i < 8; i++) {
                if (GLES30.glGetError() == GLES30.GL_NO_ERROR) break;
            }
            if (!ensureFbo(8, 8)) {
                releaseLocked();
                return;
            }
            transientFailures = 0;
        } catch (Throwable t) {
            Log.w(TAG, "GLES30 warmup failed", t);
            releaseLocked();
        }
    }

    private static boolean ensureInit() {
        if (initialized) return true;

        eglDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY);
        if (eglDisplay == EGL14.EGL_NO_DISPLAY) {
            unavailable = true;
            return false;
        }
        int[] vers = new int[2];
        if (!EGL14.eglInitialize(eglDisplay, vers, 0, vers, 1)) {
            unavailable = true;
            eglDisplay = EGL14.EGL_NO_DISPLAY;
            return false;
        }

        int[] cfgAttribs = {
                EGL14.EGL_RENDERABLE_TYPE, EGLExt.EGL_OPENGL_ES3_BIT_KHR,
                EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT,
                EGL14.EGL_RED_SIZE, 8,
                EGL14.EGL_GREEN_SIZE, 8,
                EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_ALPHA_SIZE, 8,
                EGL14.EGL_NONE
        };
        EGLConfig[] configs = new EGLConfig[1];
        int[] numConfigs = new int[1];
        if (!EGL14.eglChooseConfig(eglDisplay, cfgAttribs, 0, configs, 0, 1, numConfigs, 0) || numConfigs[0] <= 0) {
            unavailable = true;
            releaseLocked();
            return false;
        }

        int[] ctxAttribs = {
                EGL14.EGL_CONTEXT_CLIENT_VERSION, 3,
                EGL14.EGL_NONE
        };
        eglContext = EGL14.eglCreateContext(eglDisplay, configs[0], EGL14.EGL_NO_CONTEXT, ctxAttribs, 0);
        if (eglContext == EGL14.EGL_NO_CONTEXT) {
            unavailable = true;
            releaseLocked();
            return false;
        }

        int[] pbufAttribs = {
                EGL14.EGL_WIDTH, 1,
                EGL14.EGL_HEIGHT, 1,
                EGL14.EGL_NONE
        };
        eglSurface = EGL14.eglCreatePbufferSurface(eglDisplay, configs[0], pbufAttribs, 0);
        if (eglSurface == EGL14.EGL_NO_SURFACE) {
            unavailable = true;
            releaseLocked();
            return false;
        }

        if (!EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)) {
            unavailable = true;
            releaseLocked();
            return false;
        }

        String glVer = GLES30.glGetString(GLES30.GL_VERSION);
        if (glVer == null || !glVer.contains("OpenGL ES 3.")) {
            Log.w(TAG, "GLES3 not available: " + glVer);
            unavailable = true;
            releaseLocked();
            return false;
        }

        int vs = compileShader(GLES30.GL_VERTEX_SHADER, VERTEX_SHADER);
        int fs = compileShader(GLES30.GL_FRAGMENT_SHADER, FRAGMENT_WITH_REACH);
        if (vs == 0 || fs == 0) {
            if (vs != 0) GLES30.glDeleteShader(vs);
            if (fs != 0) GLES30.glDeleteShader(fs);
            unavailable = true;
            releaseLocked();
            return false;
        }

        program = GLES30.glCreateProgram();
        GLES30.glAttachShader(program, vs);
        GLES30.glAttachShader(program, fs);
        GLES30.glBindAttribLocation(program, 0, "a");
        GLES30.glLinkProgram(program);
        GLES30.glDeleteShader(vs);
        GLES30.glDeleteShader(fs);

        int[] linked = new int[1];
        GLES30.glGetProgramiv(program, GLES30.GL_LINK_STATUS, linked, 0);
        if (linked[0] == 0) {
            Log.w(TAG, "Program link failed: " + GLES30.glGetProgramInfoLog(program));
            unavailable = true;
            releaseLocked();
            return false;
        }

        GLES30.glUseProgram(program);
        cacheUniforms();

        int[] bufs = new int[1];
        GLES30.glGenBuffers(1, bufs, 0);
        vbo = bufs[0];
        FloatBuffer fb = ByteBuffer.allocateDirect(6 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer();
        fb.put(new float[]{-1f, -1f, 3f, -1f, -1f, 3f}).position(0);
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vbo);
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, 6 * 4, fb, GLES30.GL_STATIC_DRAW);

        int[] texs = new int[1];
        GLES30.glGenTextures(1, texs, 0);
        backTex = texs[0];
        GLES30.glUniform1i(uBack, 0);
        GLES30.glUniform1i(uAround, 2);

        int[] fbos = new int[1];
        GLES30.glGenFramebuffers(1, fbos, 0);
        fbo = fbos[0];
        int[] rbos = new int[1];
        GLES30.glGenRenderbuffers(1, rbos, 0);
        rbo = rbos[0];

        initialized = true;
        return true;
    }

    private static boolean ensureFbo(int w, int h) {
        if (fboW == w && fboH == h) return true;
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fbo);
        GLES30.glBindRenderbuffer(GLES30.GL_RENDERBUFFER, rbo);
        GLES30.glRenderbufferStorage(GLES30.GL_RENDERBUFFER, GLES30.GL_RGBA8, w, h);
        GLES30.glFramebufferRenderbuffer(GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_RENDERBUFFER, rbo);
        int status = GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER);
        if (status != GLES30.GL_FRAMEBUFFER_COMPLETE) {
            Log.w(TAG, "FBO incomplete: 0x" + Integer.toHexString(status));
            return false;
        }
        fboW = w;
        fboH = h;
        return true;
    }

    private static int compileShader(int type, String src) {
        int shader = GLES30.glCreateShader(type);
        if (shader == 0) return 0;
        GLES30.glShaderSource(shader, src);
        GLES30.glCompileShader(shader);
        int[] ok = new int[1];
        GLES30.glGetShaderiv(shader, GLES30.GL_COMPILE_STATUS, ok, 0);
        if (ok[0] == 0) {
            Log.w(TAG, "Shader compile failed: " + GLES30.glGetShaderInfoLog(shader));
            GLES30.glDeleteShader(shader);
            return 0;
        }
        return shader;
    }

    private static void cacheUniforms() {
        uSize = u("uSize");
        uCenter = u("uCenter");
        uHalf = u("uHalf");
        uLightDir = u("uLightDir");
        uUnit = u("uUnit");
        uDevicePx = u("uDevicePx");
        uCssPx = u("uCssPx");
        uRadius = u("uRadius");
        uBevel = u("uBevel");
        uBand = u("uBand");
        uFieldRadius = u("uFieldRadius");
        uRim = u("uRim");
        uCaustic = u("uCaustic");
        uInner = u("uInner");
        uTopRefl = u("uTopRefl");
        uTopBase = u("uTopBase");
        uRimWidth = u("uRimWidth");
        uFresnel = u("uFresnel");
        uLightMix = u("uLightMix");
        uEdgeClear = u("uEdgeClear");
        uSurface = u("uSurface");
        uColor = u("uColor");
        uBorder = u("uBorder");
        uBorderWidth = u("uBorderWidth");
        uBorderAlpha = u("uBorderAlpha");
        uOutline = u("uOutline");
        uOutlineWidth = u("uOutlineWidth");
        uBack = u("uBack");
        uAround = u("uAround");
        uTextured = u("uTextured");
        uRefract = u("uRefract");
        uMag = u("uMag");
        uDisp = u("uDisp");
        uBlurCenter = u("uBlurCenter");
        uBlurEdge = u("uBlurEdge");
        uBlurShift = u("uBlurShift");
        uBackSkip = u("uBackSkip");
        uFrost = u("uFrost");
        uFrostBlur = u("uFrostBlur");
        uFrostMix = u("uFrostMix");
        uFrostEdge = u("uFrostEdge");
        uSaturation = u("uSaturation");
        uBendCurve = u("uBendCurve");
        uEdgeBand = u("uEdgeBand");
        uRadial = u("uRadial");
        uBezel = u("uBezel");
        uBezelShine = u("uBezelShine");
        uGlow = u("uGlow");
        uAroundBox = u("uAroundBox");
        uAroundScale = u("uAroundScale");
        uReach = u("uReach");
        uMirror = u("uMirror");
        uSeen = u("uSeen");
        uBounce = u("uBounce");
        uFall = u("uFall");
        uSoft = u("uSoft");
        uUnder = u("uUnder");
    }

    private static int u(String name) {
        return GLES30.glGetUniformLocation(program, name);
    }

    private static void releaseLocked() {
        if (eglDisplay != EGL14.EGL_NO_DISPLAY) {
            if (eglContext != EGL14.EGL_NO_CONTEXT && eglSurface != EGL14.EGL_NO_SURFACE) {
                EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext);
            }
            if (rbo != 0) {
                GLES30.glDeleteRenderbuffers(1, new int[]{rbo}, 0);
                rbo = 0;
            }
            if (fbo != 0) {
                GLES30.glDeleteFramebuffers(1, new int[]{fbo}, 0);
                fbo = 0;
            }
            if (backTex != 0) {
                GLES30.glDeleteTextures(1, new int[]{backTex}, 0);
                backTex = 0;
            }
            if (vbo != 0) {
                GLES30.glDeleteBuffers(1, new int[]{vbo}, 0);
                vbo = 0;
            }
            if (program != 0) {
                GLES30.glDeleteProgram(program);
                program = 0;
            }
            EGL14.eglMakeCurrent(eglDisplay, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT);
            if (eglSurface != EGL14.EGL_NO_SURFACE) {
                EGL14.eglDestroySurface(eglDisplay, eglSurface);
                eglSurface = EGL14.EGL_NO_SURFACE;
            }
            if (eglContext != EGL14.EGL_NO_CONTEXT) {
                EGL14.eglDestroyContext(eglDisplay, eglContext);
                eglContext = EGL14.EGL_NO_CONTEXT;
            }
            EGL14.eglTerminate(eglDisplay);
            eglDisplay = EGL14.EGL_NO_DISPLAY;
        }
        fboW = 0;
        fboH = 0;
        readBuf = null;
        initialized = false;
    }

    private static float clamp(float v, float lo, float hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }

    private static float r(int color) { return ((color >> 16) & 0xFF) / 255.0f; }
    private static float g(int color) { return ((color >> 8) & 0xFF) / 255.0f; }
    private static float b(int color) { return (color & 0xFF) / 255.0f; }

    private LiquidGlassGl() {}
}
