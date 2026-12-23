#pragma once
#include "catalog/content.h"
#include "common/json_fields.h"

// Flat Nuvio responses and the app's own shared Nuvio/Stremio cache.
// Keep the entire response in its original UTF-16 buffer. If a field is
// ambiguous, or a service changes the shape, Java retries the whole input.
namespace cloud {
using text::View;
constexpr int ProgressRows = 200, LibraryRows = 500, Limit = 20;
constexpr int MaxChars = 1024 * 1024, KeyChars = 2048;
enum class Mode { Progress, Cache, Library, Metadata };
enum Field { Id, Type, Video, Title, Poster, Season, Episode, Position, Duration, At, Next, Unknown };

struct Row {
    View text[5]{};
    int32_t season = -1, episode = -1;
    int64_t position = 0, duration = 0, watched = 0;
    bool next = false, escapedId = false;
};

inline bool same(View a, View b) {
    return a.size == b.size && (!a.size || a.at(0, b));
}

// Nuvio account profiles use a different schema from home households.
// Sort responses by index. Keep the saved order and whitespace on disk.
class Profiles : private fields::Cursor<2048> {
    static constexpr int Limit = 6;
    struct Profile { int index = 0; View name{}; };

    bool record(bool saved, Profile& row) {
        if (!take('{')) return false;
        space();
        bool index = false, name = false;
        int count = 0;
        if (!take('}')) {
            do {
                space();
                View key;
                if (++count > 64 || !string(key)) return false;
                space();
                if (!take(':')) return false;
                space();
                if (saved ? key.size == 1 && key.at(0, "i")
                          : key.size == 13 && key.at(0, "profile_index")) {
                    int64_t value;
                    if (index || !integer(value) || value < INT32_MIN || value > INT32_MAX) return false;
                    index = true;
                    row.index = int(value);
                } else if (saved ? key.size == 1 && key.at(0, "n")
                                 : key.size == 4 && key.at(0, "name")) {
                    if (name) return false;
                    name = true;
                    if ((saved || !literal("null")) && !string(row.name)) return false;
                } else if (!scalar()) return false;
                space();
            } while (take(','));
            if (!take('}')) return false;
        }
        if (!saved) {
            while (row.name.size && row.name.data[row.name.size - 1] <= 32) --row.name.size;
            while (row.name.size && row.name.data[0] <= 32) {
                ++row.name.data;
                --row.name.size;
            }
        }
        return !saved || index;
    }

public:
    explicit Profiles(View data) : Cursor(data) {}

    template<class Writer, class Emit>
    bool read(bool saved, Writer& cache, Emit emit) {
        Profile rows[Limit];
        int count = 0, scanned = 0;
        space();
        if (!take('[')) return false;
        space();
        if (!take(']')) {
            do {
                space();
                Profile row;
                if (++scanned > 64 || !record(saved, row)) return false;
                space();
                if (!saved && (row.index < 1 || row.index > Limit)) continue;
                if (count == Limit) return false;
                int slot = count++;
                while (!saved && slot && rows[slot - 1].index > row.index) {
                    rows[slot] = rows[slot - 1];
                    --slot;
                }
                rows[slot] = row;
            } while (take(','));
            if (!take(']')) return false;
        }
        space();
        if (at != input.size) return false;
        if (!saved) {
            cache.put('[');
            for (int i = 0; i < count; ++i) {
                if (i) cache.put(',');
                cache.raw("{\"i\":"); cache.number(rows[i].index);
                cache.raw(",\"n\":"); cache.quote(rows[i].name);
                cache.put('}');
            }
            cache.put(']');
            if (!cache.ok()) return false;
        }
        for (int i = 0; i < count; ++i)
            if (!emit(rows[i].index, rows[i].name)) return false;
        return true;
    }
};

class Reader : private fields::Cursor<4096> {
    static int field(Mode mode, View key) {
        if (mode == Mode::Metadata) {
            if (key.size == 1 && key.at(0, "t")) return Title;
            if (key.size == 1 && key.at(0, "p")) return Poster;
            return Unknown;
        }
        if (mode == Mode::Library) {
            if (key.size == 10 && key.at(0, "content_id")) return Id;
            if (key.size == 4 && key.at(0, "name")) return Title;
            if (key.size == 6 && key.at(0, "poster")) return Poster;
            return Unknown;
        }
        static constexpr const char* cache[] = {"id","type","video","title","poster",
                                                "s","e","pos","dur","at","next"};
        static constexpr const char* progress[] = {"content_id","content_type","video_id",nullptr,nullptr,
                                                   "season","episode","position","duration","last_watched",nullptr};
        const auto& names = mode == Mode::Cache ? cache : progress;
        for (int i = 0; i < Unknown; ++i) {
            if (!names[i] || size_t(key.size) != strlen(names[i])) continue;
            int k = 0;
            while (k < key.size && key.data[k] == names[i][k]) ++k;
            if (k == key.size) return i;
        }
        return Unknown;
    }

    bool value(Mode mode, int id, Row& row) {
        if (id == Unknown) {
            if (mode == Mode::Cache || mode == Mode::Metadata) return false;
            return scalar();
        }
        if (id < Season) {
            if (mode == Mode::Library && id == Poster && literal("null")) return true;
            int before = used;
            if (!string(row.text[id])) return false;
            if (id == Id) row.escapedId = used != before;
            return true;
        }
        if (id == Next) {
            row.next = literal("true");
            return row.next || literal("false");
        }
        if (mode == Mode::Progress && literal("null")) return true;
        int64_t n;
        if (!integer(n)) return false;
        if (id == Season || id == Episode) {
            if (n < INT32_MIN || n > INT32_MAX) return false;
            (id == Season ? row.season : row.episode) = int32_t(n);
        } else if (id == Position) row.position = n;
        else if (id == Duration) row.duration = n;
        else row.watched = n;
        return true;
    }

    bool object(Mode mode, Row& row) {
        if (!take('{')) return false;
        space();
        int seen = 0, count = 0;
        if (!take('}')) {
            do {
                space();
                View name;
                if (++count > 64 || !string(name)) return false;
                int id = field(mode, name);
                if (id != Unknown && (seen & (1 << id))) return false;
                seen |= 1 << id;
                space();
                if (!take(':')) return false;
                space();
                if (!value(mode, id, row)) return false;
                space();
            } while (take(','));
            if (!take('}')) return false;
        }
        return mode == Mode::Metadata || row.text[Id].data != nullptr;
    }

    int pinned = 0;
    template<class Receive>
    bool array(Mode mode, int max, Receive receive) {
        space();
        if (!take('[')) return false;
        space();
        int count = 0;
        if (!take(']')) {
            do {
                space();
                used = pinned;
                int offset = at;
                Row row;
                if (++count > max || !object(mode, row) || !receive(row, offset)) return false;
                space();
            } while (take(','));
            if (!take(']')) return false;
        }
        space();
        return at == input.size;
    }

public:
    explicit Reader(View src) : Cursor(src) {}

    template<class Emit>
    bool cached(Emit emit) {
        return array(Mode::Cache, Limit, [&](const Row& r, int) { return emit(r); });
    }

    // The insertion order of a title is the first eligible row, even if a later
    // episode replaces it. Equal timestamps keep the earlier episode.
    template<class Emit>
    bool progress(int limit, int64_t minimum, double completed, Emit emit) {
        if (limit < 0 || limit > Limit) return false;
        View ids[ProgressRows];
        int offsets[ProgressRows];
        int64_t times[ProgressRows];
        int count = 0;
        if (!array(Mode::Progress, ProgressRows, [&](const Row& r, int start) {
            View id = r.text[Id];
            if (!id.size || r.duration <= 0 || r.position < minimum ||
                double(r.position) / double(r.duration) >= completed) return true;
            int i = 0;
            while (i < count && !same(id, ids[i])) ++i;
            if (i == count) {
                // Unescaped identifiers point into the input. Only escaped
                // identifiers must outlive the scratch buffer of this row.
                if (r.escapedId) {
                    memmove(scratch + pinned, id.data, size_t(id.size) * sizeof(uint16_t));
                    id.data = scratch + pinned;
                    pinned += id.size;
                }
                ids[count++] = id;
            } else if (r.watched <= times[i]) return true;
            times[i] = r.watched;
            offsets[i] = start;
            return true;
        })) return false;
        if (limit == 0 || count == 0) return true;
        if (count < limit) limit = count;
        content::newest(times, offsets, count, limit);
        for (int i = 0; i < limit; ++i) {
            used = 0;
            at = offsets[i];
            Row row;
            if (!object(Mode::Progress, row) || !emit(row)) return false;
        }
        return true;
    }

    // The key view may refer to scratch until the next record. Offsets always
    // refer to the original input. Return the closing brace for appending.
    template<class Visit>
    bool metadataRows(int& count, int& close, Visit visit) {
        space();
        if (!take('{')) return false;
        space();
        count = 0;
        if (!take('}')) {
            do {
                used = 0;
                space();
                View id;
                if (++count > 4096 || !string(id)) return false;
                space();
                if (!take(':')) return false;
                space();
                int start = at;
                Row r;
                if (!object(Mode::Metadata, r) || !visit(id, start, at)) return false;
                space();
            } while (take(','));
            if (!take('}')) return false;
        }
        close = at - 1;
        space();
        return at == input.size;
    }

    // Save just the last matching object offset, as in JSONObject / Map.put.
    // Duplicate requested ids (different episodes) get the same title.
    template<class Emit>
    bool titles(bool metadata, const View* keys, int n, Emit emit) {
        if (n < 1 || n > Limit) return false;
        int offsets[Limit];
        for (int i = 0; i < n; ++i) offsets[i] = -1;
        auto record = [&](View id, int start) {
            for (int i = 0; i < n; ++i) if (same(id, keys[i])) offsets[i] = start;
        };
        if (metadata) {
            int count, close;
            if (!metadataRows(count, close, [&](View id, int start, int) {
                record(id, start);
                return true;
            })) return false;
        } else if (!array(Mode::Library, LibraryRows, [&](const Row& r, int start) {
            record(r.text[Id], start);
            return true;
        })) return false;
        for (int i = 0; i < n; ++i) {
            if (offsets[i] < 0) continue;
            at = offsets[i];
            used = 0;
            Row r;
            if (!object(metadata ? Mode::Metadata : Mode::Library, r) ||
                !emit(i, r.text[Title], r.text[Poster])) return false;
        }
        return true;
    }
};
} // namespace cloud
