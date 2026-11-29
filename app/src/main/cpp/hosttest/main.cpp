#include "../decode.h"
#include "../imgproc.h"
#include "../grade.h"
#include <chrono>
#include <cstdio>
#include <vector>

static std::vector<char> slurp(const char* f) {
    FILE* fp = fopen(f, "rb"); std::vector<char> v;
    if (!fp) return v;
    fseek(fp, 0, SEEK_END); v.resize(ftell(fp)); fseek(fp, 0, SEEK_SET);
    fread(v.data(), 1, v.size(), fp); fclose(fp); return v;
}
static double now() { return std::chrono::duration<double>(std::chrono::steady_clock::now().time_since_epoch()).count(); }

int main(int argc, char** argv) {
    for (int i = 1; i < argc; i++) {
        auto buf = slurp(argv[i]);
        Thumb th; std::string te = extract_thumb(buf.data(), buf.size(), th);
        printf("%s thumb kind=%c bytes=%zu flip=%d err='%s'\n", argv[i], th.kind ? th.kind : '-', th.data.size(), th.flip, te.c_str());
        double t0 = now();
        Decoded d; std::string e = decode_raw(buf.data(), buf.size(), true, d);
        if (!e.empty()) { printf("  half ERR %s\n", e.c_str()); continue; }
        double t1 = now();
        Proxy px; build_proxy(d.rgb.data(), d.w, d.h, 2048, px);
        float p[P_COUNT] = {0}; p[P_BASE_EV] = px.autoEv;
        int bins[768]; histogram(px, p, bins);
        long tot = 0, clipped = 0; for (int k = 0; k < 256; k++) tot += bins[256 + k]; clipped = bins[256 + 255];
        std::vector<uint8_t> out((size_t)px.w * px.h * 4);
        std::vector<uint16_t> p16(px.lin.size());
        for (size_t k = 0; k < p16.size(); k++) p16[k] = (uint16_t)std::min(65535.f, px.lin[k] * 65535.f);
        render_rgba8(p16.data(), px.w, px.h, p, out.data(), px.w * 4);
        char fn[512]; snprintf(fn, sizeof fn, "%s.proxy.ppm", argv[i]);
        FILE* f = fopen(fn, "wb"); fprintf(f, "P6\n%d %d\n255\n", px.w, px.h);
        for (size_t k = 0; k < (size_t)px.w * px.h; k++) fwrite(&out[k * 4], 1, 3, f);
        fclose(f);
        double t2 = now();
        Decoded full; e = decode_raw(buf.data(), buf.size(), false, full);
        double t3 = now();
        std::vector<uint8_t> fo((size_t)full.w * full.h * 4);
        render_rgba8(full.rgb.data(), full.w, full.h, p, fo.data(), full.w * 4);
        double t4 = now();
        printf("  half %dx%d %.2fs proxy %dx%d autoEv=%.2f histG tot=%ld clip=%ld | full %dx%d decode %.2fs render %.2fs err='%s'\n  meta %s\n",
               d.w, d.h, t1 - t0, px.w, px.h, px.autoEv, tot, clipped, full.w, full.h, t3 - t2, t4 - t3, e.c_str(), d.metaJson.c_str());
    }
}
