#pragma once
#include "common/text.h"

// Preserve the presentation upload form's string handling. Android owns
// UTF-8 decoding, file access, random identifiers, and publication.
namespace presentation {
using text::View;

struct Disposition {
    static constexpr int Limit = 65534;

    static int at(View line, const char* pattern) {
        int size = int(strlen(pattern));
        for (int i = 0; i <= line.size - size; ++i) {
            if (line.data[i] != ';') continue;
            int j = 1;
            while (j < size && line.data[i+j] == pattern[j]) ++j;
            if (j == size) return i + size;
        }
        return -1;
    }

    // One-based starting position distinguishes an absent field from "".
    // The old form extractor prefers the spaced spelling even when it occurs later.
    static uint32_t param(View all, View line, const char* spaced, const char* tight) {
        int p = at(line, spaced);
        if (p < 0) p = at(line, tight);
        if (p < 0) return 0;
        int end = line.until(p, '"');
        int length = end == line.size ? 0 : end - p;
        return (uint32_t(line.data - all.data + p + 1) << 16) | uint32_t(length);
    }

    static int64_t fields(View input) {
        if (!input.data || input.size < 0 || input.size > Limit) return -1;
        constexpr char key[] = "content-disposition";
        constexpr int size = sizeof(key) - 1;
        View selected{};
        for (int start = 0; start < input.size;) {
            int end = start;
            while (end < input.size && !input.at(end, "\r\n")) ++end;
            if (end - start >= size) {
                int i = 0;
                for (; i < size; ++i) {
                    int c = input.data[start + i];
                    if (c >= 128) return -1; // platform case folding
                    if (c >= 'A' && c <= 'Z') c += 'a' - 'A';
                    if (c != key[i]) break;
                }
                if (i == size) selected = {input.data + start, end - start};
            }
            start = end + 2;
        }
        if (!selected.data) return 0;
        uint32_t name = param(input, selected, "; name=\"", ";name=\"");
        uint32_t file = param(input, selected, "; filename=\"", ";filename=\"");
        return int64_t((uint64_t(name) << 32) | file);
    }
};

struct UploadName {
    static constexpr int Limit = 4096;
    char display[Limit + 1];
    char stored[64 + 1 + 12 + 1];
    const char* type = "application/octet-stream";

    static bool alnum(int c) {
        return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9');
    }

    static const char* mime(const char* ext) {
        if (!strcmp(ext, "jpg") || !strcmp(ext, "jpeg")) return "image/jpeg";
        if (!strcmp(ext, "png")) return "image/png";
        if (!strcmp(ext, "gif")) return "image/gif";
        if (!strcmp(ext, "webp")) return "image/webp";
        if (!strcmp(ext, "mp4") || !strcmp(ext, "m4v")) return "video/mp4";
        if (!strcmp(ext, "webm")) return "video/webm";
        if (!strcmp(ext, "mkv")) return "video/x-matroska";
        if (!strcmp(ext, "mov")) return "video/quicktime";
        if (!strcmp(ext, "3gp") || !strcmp(ext, "3gpp")) return "video/3gpp";
        if (!strcmp(ext, "avi")) return "video/x-msvideo";
        return "application/octet-stream";
    }

    bool make(View id, View original) {
        if (!id.data || id.size < 1 || id.size > 64 || !original.data ||
            original.size < 0 || original.size > Limit) return false;
        for (int i = 0; i < id.size; ++i) {
            if (!alnum(id.data[i]) && id.data[i] != '-') return false;
            stored[i] = char(id.data[i]);
        }
        stored[id.size] = 0;
        int start = original.size;
        while (start && original.data[start-1] != '/' && original.data[start-1] != '\\') --start;
        int length = 0, dot = -1;
        for (int i = start; i < original.size; ++i) {
            int c = original.data[i];
            if (!length && c == ' ') continue;
            if (c == '.') dot = length;
            // Android's negated regex class consumes a complete code point.
            if (c >= 0xd800 && c <= 0xdbff && i + 1 < original.size &&
                original.data[i+1] >= 0xdc00 && original.data[i+1] <= 0xdfff) ++i;
            display[length++] = alnum(c) || c == '.' || c == '-' || c == ' ' ? char(c) : '_';
        }
        while (length && display[length-1] == ' ') --length;
        display[length] = 0;
        if (!length) memcpy(display, "upload", 7);
        type = "application/octet-stream";
        if (dot < 0 || length - dot - 1 > 12) return true;
        char suffix[13]{};
        int pos = id.size;
        for (int i = dot + 1; i < length; ++i) {
            char c = display[i];
            suffix[i - dot - 1] = c >= 'A' && c <= 'Z' ? char(c + 32) : c;
            if (!alnum(c)) continue;
            if (pos == id.size) stored[pos++] = '.';
            stored[pos++] = c;
        }
        stored[pos] = 0;
        type = mime(suffix);
        return true;
    }
};
} // namespace presentation
