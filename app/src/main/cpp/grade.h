// Shared colour pipeline. MUST stay in sync with the GLSL in GlRenderer.kt —
// the GPU path drives the live preview, this CPU path drives the histogram and
// the full-resolution export, so both have to produce the same pixels.
#pragma once
#include <cmath>
#include <cstdint>

enum {
    P_EV = 0, P_TEMP, P_TINT, P_CONTRAST, P_HIGHLIGHTS, P_SHADOWS,
    P_SATURATION, P_VIBRANCE, P_BASE_EV, P_COUNT = 10
};

struct GradeConsts {
    float k;          // exposure gain
    float wb[3];      // white-balance multipliers (Rec.2020, luminance-normalised)
    float contrast, highlights, shadows, sat, vib;
};

static inline float clampf(float v, float lo, float hi) { return v < lo ? lo : (v > hi ? hi : v); }

static inline GradeConsts make_consts(const float* p) {
    GradeConsts c;
    c.k = exp2f(p[P_EV] + p[P_BASE_EV]);
    float t = p[P_TEMP] * 0.5f, ti = p[P_TINT] * 0.35f;
    float m0 = exp2f(t), m1 = exp2f(-ti), m2 = exp2f(-t);
    float n = 0.2627f * m0 + 0.6780f * m1 + 0.0593f * m2;
    c.wb[0] = m0 / n; c.wb[1] = m1 / n; c.wb[2] = m2 / n;
    c.contrast = p[P_CONTRAST]; c.highlights = p[P_HIGHLIGHTS]; c.shadows = p[P_SHADOWS];
    c.sat = p[P_SATURATION]; c.vib = p[P_VIBRANCE];
    return c;
}

static inline float srgb_oetf(float x) {
    x = clampf(x, 0.f, 1.f);
    return x <= 0.0031308f ? 12.92f * x : 1.055f * powf(x, 1.f / 2.4f) - 0.055f;
}

// in: linear Rec.2020 scene values; out: display sRGB 0..1
static inline void grade_px(const GradeConsts& g, float r, float gr, float b, float* out) {
    r *= g.k * g.wb[0]; gr *= g.k * g.wb[1]; b *= g.k * g.wb[2];
    // Rec.2020 -> Rec.709 primaries
    float R = 1.6605f * r - 0.5876f * gr - 0.0728f * b;
    float G = -0.1246f * r + 1.1329f * gr - 0.0083f * b;
    float B = -0.0182f * r - 0.1006f * gr + 1.1187f * b;
    R = fmaxf(R, 0.f); G = fmaxf(G, 0.f); B = fmaxf(B, 0.f);
    // tone: contrast / highlights / shadows in log2 luminance around 18% grey
    float Y = 0.2126f * R + 0.7152f * G + 0.0722f * B;
    if (Y > 1e-7f) {
        float L = log2f(Y / 0.18f);
        L *= 1.f + 0.6f * g.contrast;
        float ws = 1.f / (1.f + expf((L + 2.0f) * 1.5f));
        float wh = 1.f / (1.f + expf(-(L - 1.0f) * 1.5f));
        L += g.shadows * 1.5f * ws + g.highlights * 1.5f * wh;
        float s = 0.18f * exp2f(L) / Y;
        R *= s; G *= s; B *= s;
        Y *= s;
    }
    // saturation + vibrance (vibrance boosts low-saturation pixels more)
    float mx = fmaxf(R, fmaxf(G, B)), mn = fminf(R, fminf(G, B));
    float cs = mx > 1e-7f ? (mx - mn) / mx : 0.f;
    float f = (1.f + g.sat) * (1.f + g.vib * (1.f - cs));
    f = fmaxf(f, 0.f);
    R = fmaxf(Y + (R - Y) * f, 0.f); G = fmaxf(Y + (G - Y) * f, 0.f); B = fmaxf(Y + (B - Y) * f, 0.f);
    // filmic: Narkowicz ACES fit
    float c3[3] = {R * 0.8f, G * 0.8f, B * 0.8f};
    for (int i = 0; i < 3; i++) {
        float x = c3[i];
        x = (x * (2.51f * x + 0.03f)) / (x * (2.43f * x + 0.59f) + 0.14f);
        out[i] = srgb_oetf(x);
    }
}
