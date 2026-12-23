#pragma once
#include <stdint.h>
#include <string.h>
#include "storage/filenames.h"

namespace receive {
constexpr int Buffer = 16384, MaxLine = 4095, MaxFields = 64, Slots = 13;
constexpr int Block = 65536;
constexpr int Invalid = -1;

// Scan only newly arrived bytes. The original header is still present until
// an empty CRLF line is reached. No payload byte is interpreted as a header.
inline int end(const uint8_t* data, int count, int32_t& cursor, int32_t& start) {
    if (!data || count < 0 || count > Buffer || cursor < 0 || cursor > count ||
        start < 0 || start > cursor || cursor-start > MaxLine) return Invalid;
    while (cursor < count) {
        int c = data[cursor];
        if (c == '\r') {
            if (cursor+1 == count) return 0;
            if (data[cursor+1] != '\n') return Invalid;
            if (cursor == start) return start ? cursor+2 : Invalid;
            cursor += 2;
            start = cursor;
        } else {
            if (c < 32 || c > 126 || cursor-start == MaxLine) return Invalid;
            ++cursor;
        }
    }
    return 0;
}

struct Span {
    const uint8_t* ptr;
    int size;
    static uint8_t lower(uint8_t c) {
        return c >= 'A' && c <= 'Z' ? uint8_t(c+32) : c;
    }
    bool same(Span other) const {
        if (size != other.size) return false;
        for (int i=0;i<size;++i) if (lower(ptr[i]) != lower(other.ptr[i])) return false;
        return true;
    }
    bool is(const char* name) const {
        return same({reinterpret_cast<const uint8_t*>(name),int(strlen(name))});
    }
};

inline int span(int begin, int end) { return (begin<<16) | (end-begin); }

template<size_t N>
inline int find(const uint8_t* data, int begin, int end, const char (&key)[N]) {
    for (int i=begin;i<=end-int(N-1);++i) {
        if (data[i]==key[0] && !memcmp(data+i,key,N-1)) return i;
    }
    return end;
}

// Split the raw path before URL decoding. Only the sender's metadata uses
// query separators. Empty fields differ from missing fields in Shortcuts.
inline void post(const uint8_t* data, int from, int end, int32_t* result) {
    if (from>=end || data[from]!='/') return;
    int slash = find(data,from+1,end,"/");
    if (slash == end) return;
    result[1] = -1;
    result[8] = span(from+1,slash);
    int name = find(data,slash+1,end,"/");
    result[9] = span(slash+1,name);
    if (name == end) return;
    int ext = find(data,name+1,end,"?ext=");
    result[10] = span(name+1,ext);
    if (ext == end) return;
    int size = find(data,ext+5,end,"&bytes=");
    result[11] = span(ext+5,size);
    if (size != end) result[12] = span(size+7,end);
}

// Each packed span is offset:16, length:16, with -1 for an absent header.
// Unknown names still participate in the case-insensitive duplicate check.
inline bool fields(const uint8_t* data, int size, int32_t* result) {
    if (!data || !result || size < 4 || size > Buffer ||
        memcmp(data+size-4,"\r\n\r\n",4)) return false;
    for (int i=0;i<Slots;++i) result[i] = -1;
    int first = 0;
    while (first < size && data[first] != '\r') ++first;
    if (first > MaxLine || first+2 > size || data[first+1] != '\n') return false;
    int a = 0;
    while (a < first && data[a] != ' ') ++a;
    int b = a+1;
    while (b < first && data[b] != ' ') ++b;
    if (b+8 > first || memcmp(data+b+1,"HTTP/1.",7)) return false;
    // String.split(" ") drops trailing empty tokens only.
    int version = b+1;
    while (version < first && data[version] != ' ') ++version;
    while (version < first) if (data[version++] != ' ') return false;
    result[0] = a;
    result[1] = span(a+1,b);
    if (a == 4 && !memcmp(data,"POST",4)) post(data,a+1,b,result);

    Span names[MaxFields];
    int n = 0, pos = first+2;
    while (pos < size-2) {
        int start = pos;
        while (pos < size-2 && data[pos] != ':' && data[pos] != '\r') ++pos;
        if (pos == start || pos == size-2 || data[pos] != ':' || n == MaxFields) return false;
        Span key{data+start,pos-start};
        for (int i=0;i<n;++i) if (names[i].same(key)) return false;
        names[n++] = key;
        int from = ++pos;
        while (pos < size-2 && data[pos] != '\r') ++pos;
        if (pos >= size-2 || data[pos+1] != '\n' || pos-start > MaxLine) return false;
        int until = pos;
        while (from < until && data[from] == ' ') ++from;
        while (until > from && data[until-1] == ' ') --until;
        int slot = key.is("host") ? 2 : key.is("origin") ? 3 :
                   key.is("content-length") ? 4 : key.is("transfer-encoding") ? 5 :
                   key.is("expect") ? 6 : key.is("x-file-size") ? 7 : -1;
        if (slot >= 0) result[slot] = span(from,until);
        pos += 2;
    }
    return pos == size-2;
}

inline int hex(int c) {
    return c >= '0' && c <= '9' ? c-'0' :
           c >= 'A' && c <= 'F' ? c-'A'+10 :
           c >= 'a' && c <= 'f' ? c-'a'+10 : -1;
}

// Shortcuts can send the extension separately. The server has already
// split the raw path, so '+' is literal and a decoded '?' is never syntax.
constexpr int NameBytes = 238, EncodedName = 3*NameBytes;
inline int unescape(const uint16_t* raw, int length, char* dest) {
    if (!raw || !dest || length < 0 || length > EncodedName) return -1;
    int n = 0;
    for (int i = 0; i < length; ++i) {
        if (n == NameBytes || raw[i] > 127) return -1;
        int c = raw[i];
        if (c == '%') {
            if (length-i < 3) return -1;
            int a = hex(raw[i+1]), b = hex(raw[i+2]);
            if (a < 0 || b < 0) return -1;
            c = 16*a+b;
            i += 2;
        }
        dest[n++] = char(c);
    }
    return n;
}

// Fall back for platform-specific Unicode case folding or malformed input.
// This formats a suggestion only. FileInbox still validates the entire name.
inline int offerName(const uint16_t* item, int length, const uint16_t* ext, int extra, uint16_t* out) {
    if (!out || extra < 0) return -1;
    char name[NameBytes];
    int n = unescape(item, length, name);
    if (n < 0) return -1;
    if (extra) {
        char suffix[NameBytes];
        int k = unescape(ext, extra, suffix);
        if (k < 0) return -1;
        int dot = n-1;
        while (dot > 0 && name[dot] != '.') --dot;
        for (int i = 0; i < k; ++i) if (uint8_t(suffix[i]) >= 128) return -1;
        if (dot > 0)
            for (int i = dot+1; i < n; ++i) if (uint8_t(name[i]) >= 128) return -1;
        bool same = dot > 0 && Span{reinterpret_cast<const uint8_t*>(name+dot+1), n-dot-1}
                                  .same({reinterpret_cast<const uint8_t*>(suffix), k});
        if (!same) {
            if (n+1+k > NameBytes) return -1;
            name[n++] = '.';
            memcpy(name+n, suffix, size_t(k));
            n += k;
        }
    }
    return filenames::decode(name, n, out);
}

// One body, one connection. No persistent pointers. A caller can feed any
// fragment, including one byte of a CRLF pair. Only bytes in [0,written) are
// payload. There is no socket read or file I/O while the array is borrowed.
enum Phase { Size, Extension, SizeLF, Payload, DataCR, DataLF, FinalCR, FinalLF, Done };
struct Chunks {
    int64_t phase, left, column;
    bool valid() const {
        return phase >= Size && phase <= Done && left >= 0 && left <= INT64_C(0xfffffffffffffff)
            && column >= 0 && column <= MaxLine && (phase != Size || column <= 15)
            && (phase != Payload || left > 0);
    }

    int decode(uint8_t* data, int n) {
        if (!data || n < 0 || n > Block || !valid()) return Invalid;
        int written = 0, p = 0;
        while (p < n && phase != Done) {
            if (phase == Payload) {
                int length = left < n-p ? int(left) : n-p;
                if (p != written) memmove(data+written,data+p,size_t(length));
                p += length;
                written += length;
                left -= length;
                if (!left) phase = DataCR;
                continue;
            }
            int c = data[p++];
            switch (phase) {
                case Size:
                case Extension:
                    if (c == '\r') {
                        if (!column) return Invalid;
                        phase = SizeLF;
                        break;
                    }
                    if (column == MaxLine || c < 32 || c > 126) return Invalid;
                    if (phase == Size) {
                        if (c == ';' && column) phase = Extension;
                        else {
                            int d = hex(c);
                            if (d < 0 || column >= 15 || left > (INT64_C(0xfffffffffffffff)>>4))
                                return Invalid;
                            left = left*16+d;
                        }
                    }
                    ++column;
                    break;
                case SizeLF:
                    if (c != '\n') return Invalid;
                    phase = left ? Payload : FinalCR;
                    break;
                case DataCR:
                case FinalCR:
                    if (c != '\r') return Invalid;
                    ++phase;
                    break;
                case DataLF:
                case FinalLF:
                    if (c != '\n') return Invalid;
                    phase = phase == FinalLF ? Done : Size;
                    column = 0;
                    break;
                default: return Invalid;
            }
        }
        return written;
    }
};
} // namespace receive
