#pragma once
#include <stdint.h>

// Unix names are raw UTF-8. JNI's modified UTF-8 is not suitable for emoji.
// Reject ambiguous names and let the platform perform the original scan.
namespace filenames {
// When present the caller's output buffer holds at least n UTF-16 units.
inline int decode(const char* s, int n, uint16_t* out) {
    const auto* bytes = reinterpret_cast<const uint8_t*>(s);
    int count = 0;
    for (int i = 0; i < n;) {
        uint8_t c = bytes[i++];
        if (c < 0x80) {
            if (out) out[count] = c;
            ++count;
            continue;
        }
        if (c < 0xc2 || c > 0xf4) return -1;
        int tail = c < 0xe0 ? 1 : c < 0xf0 ? 2 : 3;
        if (tail > n - i) return -1;
        uint8_t next = bytes[i];
        if ((c == 0xe0 && next < 0xa0) || (c == 0xed && next >= 0xa0) ||
            (c == 0xf0 && next < 0x90) || (c == 0xf4 && next >= 0x90) ||
            (c == 0xef && next == 0xbf && bytes[i+1] == 0xbd)) return -1;
        int code = c & (0x3f >> tail);
        while (tail--) {
            uint8_t part = bytes[i++];
            if ((part & 0xc0) != 0x80) return -1;
            code = (code << 6) | (part & 0x3f);
        }
        if (code >= 0x10000) {
            code -= 0x10000;
            if (out) out[count] = uint16_t(0xd800 + (code >> 10));
            ++count;
            code = 0xdc00 + (code & 0x3ff);
        }
        if (out) out[count] = uint16_t(code);
        ++count;
    }
    return count;
}
} // namespace filenames
