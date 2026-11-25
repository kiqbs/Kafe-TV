package io.kafetv;

/**
 * Frosted glass, Liquid Glass and the Liquid Glass clock drawn on the GPU with AGSL (Android 13+; Scene and GlassClock
 * provide bitmap/flat fallbacks on Android 8 to 12).
 */
final class Shaders {
    private Shaders() {}

    /**
     * Glass in a rounded-corner shape. The glass background comes from `frost`: the blurred background image
     * (Backdrop), scaled up with linear filtering at one texture read per pixel.
     * tint: color and strength of the smoky tint; glow: accent color rising from the bottom; lift: extra brightness
     * (focus); body: 1 = full glass, 0 = only the rim highlight. Returns premultiplied color (Skia's convention).
     */
    static final String GLASS =
        "uniform shader frost;\n" +
        "uniform float2 frostScale;\n" +     // frosted image size / screen size
        "uniform float2 offset;\n" +         // layer offset on screen (the layer moves without being redrawn)
        "uniform float2 center;\n" +
        "uniform float2 halfSize;\n" +
        "uniform float2 invHalf;\n" +        // 1 / halfSize (per-shape math done on the CPU, not per pixel)
        "uniform float radius;\n" +
        "uniform float top;\n" +
        "uniform float4 depth;\n" +          // 1/refraction band, refraction shift (px), 1/highlight band, 1/height
        "uniform half4 tint;\n" +
        "uniform half4 glow;\n" +
        "uniform float lift;\n" +
        "uniform float body;\n" +
        "float hash(float2 p) {\n" +
        "  p = fract(p * float2(123.34, 456.21));\n" +
        "  p += dot(p, p + 45.32);\n" +
        "  return fract(p.x * p.y);\n" +
        "}\n" +
        "half4 main(float2 xy) {\n" +
        "  float2 d = xy - center;\n" +
        "  float2 q = abs(d) - (halfSize - radius);\n" +
        "  float sd = length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - radius;\n" +
        "  float aa = clamp(0.5 - sd, 0.0, 1.0);\n" +
        "  if (aa <= 0.0) { return half4(0.0); }\n" +
        "  float2 dir = d * invHalf;\n" +
        "  float ty = xy.y - top;\n" +
        "  float rim = 1.0 - clamp(-sd * 0.4545, 0.0, 1.0);\n" +
        "  float light = clamp(-dir.y * 0.75 - dir.x * 0.25 + 0.3, 0.0, 1.0);\n" +
        "  float sheen = (1.0 - clamp(ty * depth.z, 0.0, 1.0)) * 0.06;\n" +
        "  float hl = rim * (0.08 + 0.5 * light) + sheen * body;\n" +
        "  half3 col = half3(0.0);\n" +
        "  if (body > 0.0) {\n" +
        "    float edge = 1.0 - clamp(-sd * depth.x, 0.0, 1.0);\n" +
        "    float2 sxy = xy - dir * (edge * edge * depth.y);\n" +
        "    half3 bg = frost.eval((sxy + offset) * frostScale).rgb * 1.12 + half3(0.02);\n" +
        "    col = mix(bg, tint.rgb, tint.a);\n" +
        "    col = mix(col, glow.rgb, glow.a * smoothstep(0.1, 1.0, ty * depth.w));\n" +
        "    col += half3(lift);\n" +
        "    col *= 1.0 - 0.2 * (1.0 - clamp(-sd * 0.0625, 0.0, 1.0)) * clamp(dir.y, 0.0, 1.0);\n" +
        "    col += (hash(xy) - 0.5) * 0.0039;\n" +
        "  }\n" +
        "  float a = body + hl * (1.0 - body);\n" +
        "  return half4((col * body + half3(hl)) * aa, a * aa);\n" +
        "}\n";

    /**
     * Liquid Glass for the shelf and the cards: the background shows through the glass, lightly blurred (`imageA`: the
     * photo at 480×270), with a slight color boost; near the edge the glass bends the image outward (a lens), with
     * slight color dispersion; `imageB`/`mixB`: the next photo during a transition, blended here. Premultiplied color.
     */
    static final String LIQUID =
        "uniform shader imageA;\n" +
        "uniform shader imageB;\n" +
        "uniform float mixB;\n" +
        "uniform float2 imageScale;\n" +
        "uniform float2 offset;\n" +
        "uniform float2 center;\n" +
        "uniform float2 halfSize;\n" +
        "uniform float radius;\n" +
        "uniform half4 tint;\n" +
        "uniform float lift;\n" +
        "uniform float band;\n" +
        "uniform float refraction;\n" +
        "uniform float specular;\n" +
        "float hash(float2 p) {\n" +
        "  p = fract(p * float2(123.34, 456.21));\n" +
        "  p += dot(p, p + 45.32);\n" +
        "  return fract(p.x * p.y);\n" +
        "}\n" +
        "half3 bgAt(float2 p) {\n" +
        "  half3 a = imageA.eval(p * imageScale).rgb;\n" +
        "  if (mixB <= 0.0) { return a; }\n" +
        "  return mix(a, imageB.eval(p * imageScale).rgb, half(mixB));\n" +
        "}\n" +
        "half4 main(float2 xy) {\n" +
        "  float2 d = xy - center;\n" +
        "  float2 q = abs(d) - (halfSize - radius);\n" +
        "  float sd = length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - radius;\n" +
        "  float aa = clamp(0.5 - sd, 0.0, 1.0);\n" +
        "  if (aa <= 0.0) { return half4(0.0); }\n" +
        "  float2 sg = float2(d.x < 0.0 ? -1.0 : 1.0, d.y < 0.0 ? -1.0 : 1.0);\n" +
        "  float2 n = (q.x > 0.0 && q.y > 0.0) ? normalize(q) * sg : (q.x > q.y ? float2(sg.x, 0.0) : float2(0.0, sg.y));\n" +
        "  float inner = -sd;\n" +
        "  float e = clamp(inner / band, 0.0, 1.0);\n" +
        "  float bend = (1.0 - e) * (1.0 - e);\n" +
        "  float2 p = xy + offset - n * (bend * refraction);\n" +
        "  half3 bg;\n" +
        "  if (bend > 0.01) {\n" +
        "    float2 ca = n * (bend * refraction * 0.22);\n" +
        "    bg = half3(bgAt(p + ca).r, bgAt(p).g, bgAt(p - ca).b);\n" +
        "  } else {\n" +
        "    bg = bgAt(p);\n" +
        "  }\n" +
        "  half l = dot(bg, half3(0.2126, 0.7152, 0.0722));\n" +
        "  bg = mix(half3(l), bg, 1.18) * 1.06;\n" +
        "  half3 col = mix(bg, tint.rgb, tint.a) + half3(lift);\n" +
        "  float ny = d.y / halfSize.y;\n" +
        "  col *= half(1.0 - 0.12 * smoothstep(0.1, 1.0, ny));\n" +
        "  col += half3(0.045 * (1.0 - smoothstep(-1.0, -0.15, ny)));\n" +
        "  float2 L = float2(-0.4, -0.917);\n" +
        "  float facing = clamp(dot(n, L), 0.0, 1.0);\n" +
        "  float back = clamp(-dot(n, L), 0.0, 1.0);\n" +
        "  float rim = 1.0 - smoothstep(0.0, 2.4, inner);\n" +
        "  float halo = 1.0 - smoothstep(0.0, 11.0, inner);\n" +
        "  float spec = rim * (0.22 + 0.78 * facing + 0.4 * back) + halo * (0.12 * facing + 0.05 * back);\n" +
        "  col += half3(spec * specular);\n" +
        "  col += half3((hash(xy) - 0.5) * 0.0039);\n" +
        "  return half4(col * half(aa), half(aa));\n" +
        "}\n";

    /**
     * Glass clock for the home screen and screensaver: the digits are clear glass over the photo behind them.
     * `slope` (opaque): R and G = the surface slope, B = the height; `cover`: the sharp rendering of the digits.
     */
    static final String GLASS_TEXT =
        "uniform shader imageA;\n" +
        "uniform shader imageB;\n" +
        "uniform shader slope;\n" +
        "uniform shader cover;\n" +
        "uniform float3 placeA;\n" +
        "uniform float3 placeB;\n" +
        "uniform float mixB;\n" +
        "uniform float2 origin;\n" +        // the clock's top-left corner on screen
        "uniform float2 ink;\n" +           // top and height of the digits (in the bitmaps)
        "uniform float refraction;\n" +     // how many px the edge bends the photo
        "uniform float specular;\n" +
        "uniform float alpha;\n" +
        "half3 photo(float2 p) {\n" +
        "  half3 a = imageA.eval((p - placeA.xy) / placeA.z).rgb;\n" +
        "  if (mixB <= 0.0) { return a; }\n" +
        "  return mix(a, imageB.eval((p - placeB.xy) / placeB.z).rgb, half(mixB));\n" +
        "}\n" +
        "half4 main(float2 xy) {\n" +
        "  float2 local = xy - origin;\n" +
        "  half a = cover.eval(local).a;\n" +
        "  if (a <= 0.0) { return half4(0.0); }\n" +
        "  half3 s = slope.eval(local).rgb;\n" +
        "  float2 n = (float2(s.r, s.g) - 0.5) * 2.0;\n" +
        "  float bend = length(n);\n" +
        "  float height = float(s.b);\n" +
        "  float2 p = xy + n * refraction;\n" +
        "  half3 bg;\n" +
        "  if (bend > 0.02) {\n" +
        "    float2 ca = n * (refraction * 0.2);\n" +
        "    bg = half3(photo(p + ca).r, photo(p).g, photo(p - ca).b);\n" +
        "  } else {\n" +
        "    bg = photo(p);\n" +
        "  }\n" +
        "  half l = dot(bg, half3(0.2126, 0.7152, 0.0722));\n" +
        "  bg = mix(half3(l), bg, 1.15);\n" +
        "  float ty = clamp((local.y - ink.x) / ink.y, 0.0, 1.0);\n" +
        "  half3 col = bg * 0.86 + half3(0.07 + 0.11 * (1.0 - ty));\n" +
        "  float2 dir = n / max(bend, 0.001);\n" +
        "  float2 L = float2(-0.447, -0.894);\n" +
        "  float facing = clamp(-dot(dir, L), 0.0, 1.0);\n" +
        "  float back = clamp(dot(dir, L), 0.0, 1.0);\n" +
        "  float edge = smoothstep(0.05, 0.35, bend);\n" +
        "  float rim = (1.0 - smoothstep(0.5, 0.6, height)) * edge;\n" +
        "  float glow = (1.0 - smoothstep(0.5, 0.86, height)) * edge;\n" +
        "  col += half3((rim * (0.28 + 0.9 * facing + 0.45 * back) + glow * (0.05 + 0.1 * facing)) * specular);\n" +
        "  col *= half(1.0 - 0.1 * back * bend * (1.0 - rim));\n" +
        "  half k = a * half(alpha);\n" +
        "  return half4(col * k, k);\n" +
        "}\n";

    /** Time of day (ms since local midnight) of an instant; `fallback` if there is no data. */
    static long timeOfDay(long at, long fallback) {
        if (at == 0) return fallback;
        java.util.Calendar c = java.util.Calendar.getInstance();
        c.setTimeInMillis(at);
        return ((c.get(java.util.Calendar.HOUR_OF_DAY) * 60L + c.get(java.util.Calendar.MINUTE)) * 60 + c.get(java.util.Calendar.SECOND)) * 1000L;
    }
}
