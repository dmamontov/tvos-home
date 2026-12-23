#pragma once
#include "common/json_fields.h"
#include "common/permutation.h"
#include <math.h>

// Only the compact, flat array written by Suggestions.Item.toJson. The
// caller discards all rows and uses org.json for any unfamiliar encoding.
namespace shelf {
using text::View;
constexpr int MaxChars = 256 * 1024, MaxRows = 64;
constexpr int MaxSources = 12, MaxPool = 20, MaxRounds = 3;

// The sharp photo and its alpha mask share fractional destination edges.
// Source edges truncate to integers, matching Canvas.drawBitmap(Rect, RectF).
constexpr int StoryFields = 10;
inline bool story(float* plan, int screenW, int screenH, int width, int height) {
    if (screenW < 1 || screenH < 1 || screenW > 65535 || screenH > 65535
            || width < 1 || height < 1 || width > 1048576 || height > 1048576) return false;
    int w = screenW < 1280 ? screenW : 1280;
    int h = w * screenH / screenW;
    int tiny = 32 * height / width;
    if (h < 1 || tiny > 16777216) return false;
    float left = w * .4f, box = w - left;
    float scale = fmaxf(box / width, float(h) / height);
    float sw = box / scale, sh = h / scale;
    plan[0] = float(w);
    plan[1] = float(h);
    plan[2] = float(tiny > 0 ? tiny : 1);
    plan[3] = left;
    plan[4] = float(int((width - sw) / 2));
    plan[5] = float(int((height - sh) / 2));
    plan[6] = float(int((width + sw) / 2));
    plan[7] = float(int((height + sh) / 2));
    plan[8] = left + box * .35f;
    plan[9] = w * .62f;
    return true;
}

// High word = row count. Each low bit selects a row from the first
// source. Neither the order within a source nor the items cross JNI.
inline int64_t mix(int first, int second, bool alternate) {
    if (first < 0 || second < 0) return -1;
    if (alternate) {
        if (first > 32 || second > 32-first) return -1;
    } else {
        if (first > 6) first = 6;
        if (second > 24-first) second = 24-first;
    }
    int n = 0;
    uint32_t choices = 0;
    while (first || second) {
        if (first) {
            choices |= uint32_t(1) << n++;
            --first;
        }
        if (second && (alternate || !first)) {
            ++n;
            --second;
        }
    }
    return (int64_t(n) << 32) | choices;
}

// Draw each service's permutation first, then rotate services between rows.
// The platform applies locale-specific title matching to these candidates.
inline int candidates(const int32_t* sizes, int count, int rounds, uint64_t seed, int32_t* out) {
    if (count <= 0 || count > MaxSources || rounds <= 0 || rounds > MaxRounds) return -1;
    int32_t sources[MaxSources], pools[MaxSources][MaxPool];
    Permutation random(seed);
    for (int i = 0; i < count; ++i) {
        if (sizes[i] < 0 || sizes[i] > MaxPool) return -1;
        sources[i] = i;
        for (int j = 0; j < sizes[i]; ++j) pools[i][j] = j;
        random.shuffle(pools[i], sizes[i]);
    }
    random.shuffle(sources, count);
    int n = 0;
    for (int round = 0; round < rounds; ++round) {
        for (int j = 0; j < count; ++j) {
            int i = sources[j];
            if (round < sizes[i]) out[n++] = (i << 16) | pools[i][round];
        }
    }
    return n;
}

enum Field { Type, Title, Overview, Backdrop, Logo, Year, Genres, Link, Id, Provider, Published, Rating };

struct Item {
    View fields[Id]{};
    int32_t id = 0, provider = 0;
    int64_t published = 0;
    double rating = 0;
};

class Reader : private fields::Cursor<4096> {
    int field() {
        if (!take('"')) return -1;
        int pos = at;
        at = input.until(at, '"');
        int n = at - pos;
        if (!take('"') || !take(':')) return -1;
        switch (n) {
            case 2: if (input.at(pos, "id")) return Id; break;
            case 3: if (input.at(pos, "pub")) return Published; break;
            case 4:
                if (input.at(pos, "type")) return Type;
                if (input.at(pos, "logo")) return Logo;
                if (input.at(pos, "year")) return Year;
                if (input.at(pos, "link")) return Link;
                break;
            case 5: if (input.at(pos, "title")) return Title; break;
            case 6:
                if (input.at(pos, "genres")) return Genres;
                if (input.at(pos, "rating")) return Rating;
                break;
            case 8:
                if (input.at(pos, "overview")) return Overview;
                if (input.at(pos, "backdrop")) return Backdrop;
                break;
            case 10: if (input.at(pos, "providerId")) return Provider; break;
        }
        return -1;
    }

    bool number(int key, Item& item) {
        bool negative = take('-');
        if (!digit()) return false;
        int start = at;
        int64_t value = 0;
        do {
            if (at - start == 18) return false;
            value = value * 10 + input.data[at++] - '0';
        } while (digit());
        if (at - start > 1 && input.data[start] == '0') return false;
        if (key == Rating) {
            // Integers with <= 15 digits and powers of ten up to 10^14 are
            // exact doubles. A single division rounds like Double.parseDouble.
            if (negative || at - start > 15) return false;
            int64_t scale = 1;
            if (take('.')) {
                if (!digit()) return false;
                do {
                    if (at - start >= 16) return false;
                    value = value * 10 + input.data[at++] - '0';
                    scale *= 10;
                } while (digit());
            }
            item.rating = double(value) / double(scale);
        } else {
            if (negative) value = -value;
            if (key == Published) item.published = value;
            else if (value < INT32_MIN || value > INT32_MAX) return false;
            else if (key == Id) item.id = int32_t(value);
            else item.provider = int32_t(value);
        }
        return true;
    }

public:
    explicit Reader(View data) : Cursor(data) {}

    template<class Emit>
    bool read(Emit emit) {
        if (!input.data || input.size < 2 || input.size > MaxChars || !take('[')) return false;
        if (take(']')) return at == input.size;
        int count = 0;
        do {
            if (++count > MaxRows || !take('{')) return false;
            Item row;
            unsigned seen = 0;
            used = 0;
            do {
                int key = field();
                if (key < 0 || (seen & (1u << key))) return false;
                seen |= 1u << key;
                if (key < Id ? !string(row.fields[key]) : !number(key, row)) return false;
            } while (take(','));
            if (!take('}') || !emit(row)) return false;
        } while (take(','));
        return take(']') && at == input.size;
    }
};

// Search only needs titles from the disk cache. Continue to validate
// every row after the tenth hit, so a truncated tail rejects the whole file.
class Trends {
    uint16_t chars[2048];
    int used = 0;
public:
    View titles[10];
    int count = 0;

    bool read(View json) {
        count = used = 0;
        return Reader(json).read([&](const Item& row) {
            View title = row.fields[Title], type = row.fields[Type];
            if (count == 10 || !title.size || (type.size == 4 && type.at(0, "news"))) return true;
            for (int i = 0; i < count; ++i)
                if (titles[i].size == title.size && titles[i].at(0, title)) return true;
            // The reader's unescape scratch is reused by the very next row.
            if (title.size > int(sizeof(chars)/sizeof(chars[0]))-used) return false;
            memcpy(chars+used, title.data, size_t(title.size)*sizeof(chars[0]));
            titles[count++] = {chars+used, title.size};
            used += title.size;
            return true;
        });
    }
};
} // namespace shelf
