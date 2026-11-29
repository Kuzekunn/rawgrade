#include "decode.h"
#include "libraw/libraw.h"
#include <cstdio>
#include <memory>

static std::string jesc(const char* s) {
    std::string o;
    for (; *s; s++) {
        unsigned char c = (unsigned char)*s;
        if (c == '"' || c == '\\') { o += '\\'; o += (char)c; }
        else if (c >= 0x20 && c < 0x7f) o += (char)c;
    }
    return o;
}

static std::string meta_json(LibRaw& lr) {
    auto& d = lr.imgdata;
    char b[1024];
    float be = d.color.dng_levels.baseline_exposure;
    snprintf(b, sizeof b,
             "{\"make\":\"%s\",\"model\":\"%s\",\"lens\":\"%s\",\"iso\":%.0f,"
             "\"shutter\":%.6f,\"aperture\":%.1f,\"focal\":%.1f,\"timestamp\":%lld,"
             "\"rawWidth\":%d,\"rawHeight\":%d,\"flip\":%d,\"baselineExposure\":%.3f}",
             jesc(d.idata.normalized_make[0] ? d.idata.normalized_make : d.idata.make).c_str(),
             jesc(d.idata.normalized_model[0] ? d.idata.normalized_model : d.idata.model).c_str(),
             jesc(d.lens.Lens).c_str(), d.other.iso_speed, d.other.shutter, d.other.aperture,
             d.other.focal_len, (long long)d.other.timestamp, d.sizes.width, d.sizes.height,
             d.sizes.flip, (be > -100.f && be < 100.f) ? be : 0.f);
    return b;
}

std::string decode_raw(const void* buf, size_t size, bool halfSize, Decoded& out) {
    auto lr = std::make_unique<LibRaw>();
    auto& P = lr->imgdata.params;
    P.output_bps = 16;
    P.gamm[0] = P.gamm[1] = 1.0;     // linear
    P.no_auto_bright = 1;
    P.use_camera_wb = 1;
    P.output_color = 8;              // Rec.2020 (linear because of gamm=1)
    P.highlight = 2;                 // blend clipped highlights
    P.user_qual = 3;                 // AHD
    P.half_size = halfSize ? 1 : 0;
    lr->imgdata.rawparams.max_raw_memory_mb = 4096;

    int r = lr->open_buffer(buf, size);
    if (r != LIBRAW_SUCCESS) return std::string("open: ") + libraw_strerror(r);
    r = lr->unpack();
    if (r != LIBRAW_SUCCESS) return std::string("unpack: ") + libraw_strerror(r);
    out.metaJson = meta_json(*lr);
    r = lr->dcraw_process();
    if (r != LIBRAW_SUCCESS) return std::string("process: ") + libraw_strerror(r);
    int err = 0;
    libraw_processed_image_t* img = lr->dcraw_make_mem_image(&err);
    if (!img) return std::string("mem_image: ") + libraw_strerror(err);
    lr->recycle();  // release LibRaw's working buffers before we copy
    if (img->colors != 3 || img->bits != 16) {
        LibRaw::dcraw_clear_mem(img);
        return "unexpected output format";
    }
    out.w = img->width; out.h = img->height;
    size_t n = (size_t)out.w * out.h * 3;
    out.rgb.resize(n);
    memcpy(out.rgb.data(), img->data, n * 2);
    LibRaw::dcraw_clear_mem(img);
    return "";
}

std::string extract_thumb(const void* buf, size_t size, Thumb& out) {
    auto lr = std::make_unique<LibRaw>();
    int r = lr->open_buffer(buf, size);
    if (r != LIBRAW_SUCCESS) return libraw_strerror(r);
    out.flip = lr->imgdata.sizes.flip;
    r = lr->unpack_thumb();
    if (r != LIBRAW_SUCCESS) return libraw_strerror(r);
    int err = 0;
    libraw_processed_image_t* t = lr->dcraw_make_mem_thumb(&err);
    if (!t) return libraw_strerror(err);
    if (t->type == LIBRAW_IMAGE_JPEG) {
        out.kind = 'J';
    } else if (t->type == LIBRAW_IMAGE_BITMAP && t->colors == 3 && t->bits == 8) {
        out.kind = 'B'; out.w = t->width; out.h = t->height;
    } else {
        LibRaw::dcraw_clear_mem(t);
        return "unsupported thumbnail";
    }
    out.data.assign(t->data, t->data + t->data_size);
    LibRaw::dcraw_clear_mem(t);
    return "";
}
