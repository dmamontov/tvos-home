#pragma once
#include "presentation/slides.h"

// Browser responses use the same field order, escaping and explicit nulls
// as Model on Android. Discard a whole batch on overflow or bad UTF-16.
namespace presentation {
using cache::Writer;
using text::View;
constexpr int StatusLabels = 8, MediaLimit = 32, MediaLabels = 4;

inline bool encode(cards::File& file, const Writer& w) {
    return w.ok() && cache::utf8({w.data, w.size}, [&](uint8_t c) { return file.put(c); });
}

template<class Get>
bool playback(cards::File& file, bool available, int index, int total, Get get) {
    Writer w;
    w.raw("{\"playback\":{\"available\":");
    w.raw(available ? "true" : "false");
    constexpr const char* keys[] = {"state", "playlistId", "playlistName", "slideId",
                                    "slideType", "mediaName", "url", "error"};
    for (int i = 0; i < StatusLabels; ++i) {
        if (i == 4) {
            w.raw(",\"slideIndex\":"); w.number(index);
            w.raw(",\"slideCount\":"); w.number(total);
        }
        if (!get(i, [&](View text) {
            if (!text.data && !i) return true; // JSONObject.put("state", null) omits the field.
            w.raw(",\""); w.raw(keys[i]); w.raw("\":");
            if (text.data) w.quote(text);
            else w.raw("null");
            return w.ok();
        })) return false;
    }
    w.raw("}}");
    return encode(file, w);
}

// The caller supplies the outer array once for the whole cursor. Keep
// timestamps and byte counts as signed 64-bit integers (no double conversion).
template<class Word, class Get>
bool media(cards::File& file, const Word* numbers, int count, bool comma, Get get) {
    if (!numbers || count < 1 || count > MediaLimit) return false;
    constexpr const char* keys[] = {"id", "fileName", "displayName", "mimeType"};
    Writer w;
    for (int row = 0; row < count; ++row) {
        w.size = 0;
        if (row || comma) w.put(',');
        w.put('{');
        cards::Object item{w};
        for (int i = 0; i < MediaLabels; ++i) {
            if (!get(row * MediaLabels + i, [&](View v) {
                item.string(keys[i], v);
                return w.ok();
            })) return false;
        }
        item.number("sizeBytes", numbers[2 * row]);
        item.number("createdAt", numbers[2 * row + 1]);
        w.put('}');
        if (!encode(file, w)) return false;
    }
    return true;
}

template<class Get>
bool playlist(cards::File& file, const int32_t* values, int count, Get get,
              View id, View name, int64_t created, int64_t updated, bool active, bool plural) {
    Writer w;
    w.raw(plural ? "{\"playlists\":[{" : "{\"playlist\":{");
    cards::Object item{w};
    item.string("id", id);
    item.string("name", name);
    item.key("slides");
    if (!slides::write(w, values, count, get)) return false;
    item.number("createdAt", created);
    item.number("updatedAt", updated);
    item.key("active");
    w.raw(active ? "true" : "false");
    w.raw(plural ? "}]}" : "}}");
    return encode(file, w);
}
} // namespace presentation
