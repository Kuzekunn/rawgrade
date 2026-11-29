// Image buffers + processing that doesn't touch LibRaw (kept separate so it can
// be compiled and tested on the host).
#include "grade.h"
#include "imgproc.h"
#include <algorithm>
#include <thread>
#include <vector>

static inline uint16_t f2h(float f) {
    uint32_t x; memcpy(&x, &f, 4);
    uint32_t sign = (x >> 16) & 0x8000;
    int32_t e = ((x >> 23) & 0xff) - 127 + 15;
    uint32_t m = x & 0x7fffff;
    if (e <= 0) return (uint16_t)sign;                 // flush tiny values to 0
    if (e >= 31) return (uint16_t)(sign | 0x7c00);     // inf
    return (uint16_t)(sign | (e << 10) | ((m + 0x1000) >> 13));
}

void build_proxy(const uint16_t* rgb, int w, int h, int maxSide, Proxy& px) {
    int step = 1;
    while (std::max(w, h) / step > maxSide) step++;
    px.w = w / step; px.h = h / step;
    px.lin.assign((size_t)px.w * px.h * 3, 0.f);
    px.half.assign((size_t)px.w * px.h * 4, 0);
    const float inv = 1.f / (65535.f * step * step);
    double logsum = 0; size_t n = 0;
    for (int y = 0; y < px.h; y++) {
        for (int x = 0; x < px.w; x++) {
            float acc[3] = {0, 0, 0};
            for (int dy = 0; dy < step; dy++) {
                const uint16_t* s = rgb + ((size_t)(y * step + dy) * w + x * step) * 3;
                for (int dx = 0; dx < step; dx++, s += 3) { acc[0] += s[0]; acc[1] += s[1]; acc[2] += s[2]; }
            }
            size_t o = (size_t)y * px.w + x;
            for (int c = 0; c < 3; c++) { acc[c] *= inv; px.lin[o * 3 + c] = acc[c]; px.half[o * 4 + c] = f2h(acc[c]); }
            px.half[o * 4 + 3] = 0x3c00;
            float Y = 0.2627f * acc[0] + 0.6780f * acc[1] + 0.0593f * acc[2];
            logsum += log(std::max(Y, 1e-5f)); n++;
        }
    }
    float gm = (float)exp(logsum / std::max<size_t>(n, 1));
    px.autoEv = clampf(log2f(0.10f / gm), -1.f, 5.f);
}

void histogram(const Proxy& px, const float* p, int* bins /*256*3*/) {
    std::fill(bins, bins + 768, 0);
    GradeConsts g = make_consts(p);
    size_t n = (size_t)px.w * px.h;
    size_t stride = std::max<size_t>(1, n / 250000);
    float o[3];
    for (size_t i = 0; i < n; i += stride) {
        const float* s = &px.lin[i * 3];
        grade_px(g, s[0], s[1], s[2], o);
        for (int c = 0; c < 3; c++) bins[c * 256 + (int)(o[c] * 255.f + 0.5f)]++;
    }
}

void render_rgba8(const uint16_t* rgb, int w, int h, const float* p, uint8_t* dst, int dstStride) {
    GradeConsts g = make_consts(p);
    int nt = std::max(1u, std::min(8u, std::thread::hardware_concurrency()));
    std::vector<std::thread> ts;
    for (int t = 0; t < nt; t++) {
        ts.emplace_back([=, &g]() {
            float o[3];
            const float inv = 1.f / 65535.f;
            for (int y = t; y < h; y += nt) {
                const uint16_t* s = rgb + (size_t)y * w * 3;
                uint8_t* d = dst + (size_t)y * dstStride;
                for (int x = 0; x < w; x++, s += 3, d += 4) {
                    grade_px(g, s[0] * inv, s[1] * inv, s[2] * inv, o);
                    d[0] = (uint8_t)(o[0] * 255.f + 0.5f);
                    d[1] = (uint8_t)(o[1] * 255.f + 0.5f);
                    d[2] = (uint8_t)(o[2] * 255.f + 0.5f);
                    d[3] = 255;
                }
            }
        });
    }
    for (auto& th : ts) th.join();
}
