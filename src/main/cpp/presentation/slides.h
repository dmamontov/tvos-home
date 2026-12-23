#pragma once
#include "common/json_stream.h"
#include "storage/card_writer.h"

namespace slides {
using text::View;
constexpr int MaxChars = 256 * 1024, Limit = 64, Numbers = 5, Labels = 3;
enum Flag { Muted = 1, Loop = 2, Scroll = 4, Enabled = 8,
            Video = 16, Web = 32, Cover = 64, Fill = 128 };

struct Slide {
    View labels[Labels]{}; // id, mediaId, url
    int32_t values[Numbers]{}; // flags, duration, speed, pause, order
};

inline bool nonempty(View text) {
    for (int i = 0; i < text.size; ++i) if (text.data[i] > 32) return true;
    return false;
}

// Android has already parsed the request and supplied missing IDs/defaults.
// Fold the validation results into the consumed prefix of the input array.
// Never decide duplicates by hash alone, including for empty or non-ASCII IDs.
enum Issue { Duplicate = 1, Duration = 2, Order = 4, Media = 8, Url = 16, Speed = 32, Pause = 64 };
template<class Getter>
bool validate(int32_t* rows, int count, Getter get) {
    if (count < 0 || count > Limit || (count && !rows)) return false;
    uint16_t keys[cache::Capacity];
    View ids[Limit];
    int used = 0;
    for (int i = 0; i < count; ++i) {
        const int32_t* row = rows + Numbers * i;
        int flags = row[0], issues = 0;
        if (flags < 0 || flags > 255 || ((flags & Video) && (flags & Web))) return false;
        if (!get(Labels * i, [&](View id) {
            if (!id.data || id.size < 0 || id.size > cache::Capacity - used) return false;
            for (int j = 0; j < i; ++j) {
                if (ids[j].size == id.size && id.at(0, ids[j])) {
                    issues |= Duplicate;
                    ids[i] = ids[j];
                    return true;
                }
            }
            if (id.size) memcpy(keys + used, id.data, size_t(id.size) * sizeof(uint16_t));
            ids[i] = {keys + used, id.size};
            used += id.size;
            return true;
        })) return false;
        if (!(flags & Video) && (row[1] < 1 || row[1] > 86400)) issues |= Duration;
        if (row[4] < 0) issues |= Order;
        if (flags & Web) {
            if (!get(Labels * i + 2, [&](View url) {
                if (!url.data || (!url.at(0, "http://") && !url.at(0, "https://"))) issues |= Url;
                return true;
            })) return false;
            if (row[2] < 5 || row[2] > 1000) issues |= Speed;
            if (row[3] < 0 || row[3] > 300) issues |= Pause;
        } else if (!get(Labels * i + 1, [&](View id) {
            if (!id.data || !nonempty(id)) issues |= Media;
            return true;
        })) return false;
        rows[i] = issues;
    }
    return true;
}

// Only canonical playlists stored in SQLite. Browser requests, legacy fields,
// missing IDs and nonstandard encodings retain the original platform rules.
class Reader : private fields::Stream<2048> {
    bool row(Slide& s) {
        constexpr const char* names[] = {
            "id", "mediaId", "url", "type", "fitMode", "muted", "loop", "webpageAutoScroll",
            "enabled", "durationSec", "webpageScrollSpeedPxPerSec", "webpageScrollPauseSec", "order"
        };
        unsigned seen = 0;
        int32_t& bits = s.values[0];
        bool ok = object(names, [&](int k) {
            seen |= 1u << k;
            if (k < 3) {
                if (k && literal("null")) return true;
                return string(s.labels[k]) && nonempty(s.labels[k]);
            }
            if (k == 3 || k == 4) {
                View name;
                if (!string(name)) return false;
                if (k == 3) {
                    if (name.size == 5 && name.at(0, "image")) return true;
                    if (name.size == 5 && name.at(0, "video")) bits |= Video;
                    else if (name.size == 7 && name.at(0, "webpage")) bits |= Web;
                    else return false;
                } else {
                    if (name.size == 7 && name.at(0, "contain")) return true;
                    if (name.size == 5 && name.at(0, "cover")) bits |= Cover;
                    else if (name.size == 4 && name.at(0, "fill")) bits |= Fill;
                    else return false;
                }
                return true;
            }
            if (k < 9) {
                if (literal("true")) bits |= 1 << (k - 5);
                else if (!literal("false")) return false;
                return true;
            }
            return int32(s.values[k - 8]);
        });
        return ok && seen == 0x1fff;
    }

public:
    explicit Reader(View src) : Stream(src) {}
    template<class Visit>
    bool read(Visit visit) {
        if (!input.data || input.size < 2 || input.size > MaxChars) return false;
        space();
        bool ok = array([&](int i) {
            used = 0;
            Slide slide;
            return i < Limit && row(slide) && visit(slide);
        });
        space();
        return ok && at == input.size;
    }
};

// Preserve Slide.toJson field order, nulls and Android's JSON escaping.
template<class Getter>
bool write(cache::Writer& out, const int32_t* values, int count, Getter get) {
    if (count < 0 || count > Limit || (count && !values)) return false;
    out.put('[');
    for (int i = 0; i < count; ++i, values += Numbers) {
        int flags = values[0];
        if (flags < 0 || flags > 255 || ((flags & Video) && (flags & Web)) ||
                ((flags & Cover) && (flags & Fill))) return false;
        auto field = [&](int k) {
            return get(Labels * i + k, [&](View v) {
                if (v.data) out.quote(v);
                else if (k) out.raw("null");
                else return false;
                return out.ok();
            });
        };
        if (i) out.put(',');
        out.raw("{\"id\":");
        if (!field(0)) return false;
        out.raw(",\"type\":\"");
        out.raw(flags & Video ? "video" : flags & Web ? "webpage" : "image");
        out.raw("\",\"durationSec\":"); out.number(values[1]);
        out.raw(",\"mediaId\":"); if (!field(1)) return false;
        out.raw(",\"url\":"); if (!field(2)) return false;
        out.raw(",\"fitMode\":\"");
        out.raw(flags & Cover ? "cover" : flags & Fill ? "fill" : "contain");
        out.raw("\",\"muted\":"); out.raw(flags & Muted ? "true" : "false");
        out.raw(",\"loop\":"); out.raw(flags & Loop ? "true" : "false");
        out.raw(",\"webpageAutoScroll\":"); out.raw(flags & Scroll ? "true" : "false");
        out.raw(",\"webpageScrollSpeedPxPerSec\":"); out.number(values[2]);
        out.raw(",\"webpageScrollPauseSec\":"); out.number(values[3]);
        out.raw(",\"enabled\":"); out.raw(flags & Enabled ? "true" : "false");
        out.raw(",\"order\":"); out.number(values[4]);
        out.put('}');
        if (!out.ok()) return false;
    }
    out.put(']');
    return out.ok();
}
} // namespace slides
