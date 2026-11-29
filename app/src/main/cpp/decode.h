#pragma once
#include <cstdint>
#include <string>
#include <vector>

struct Decoded {
    int w = 0, h = 0;
    std::vector<uint16_t> rgb;   // linear Rec.2020, 16-bit, orientation applied
    std::string metaJson;
};

// Returns empty string on success, otherwise an error message.
std::string decode_raw(const void* buf, size_t size, bool halfSize, Decoded& out);

struct Thumb {
    char kind = 0;               // 'J' = JPEG bytes, 'B' = raw RGB8
    int w = 0, h = 0, flip = 0;
    std::vector<uint8_t> data;
};
std::string extract_thumb(const void* buf, size_t size, Thumb& out);
