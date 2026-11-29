#pragma once
#include <cstdint>
#include <cstring>
#include <vector>

struct Proxy {
    int w = 0, h = 0;
    std::vector<float> lin;      // linear Rec.2020 RGB, for histogram
    std::vector<uint16_t> half;  // RGBA half-float, uploaded as GL_RGBA16F
    float autoEv = 0.f;
};

void build_proxy(const uint16_t* rgb, int w, int h, int maxSide, Proxy& px);
void histogram(const Proxy& px, const float* params, int* bins);
void render_rgba8(const uint16_t* rgb, int w, int h, const float* params, uint8_t* dst, int dstStride);
