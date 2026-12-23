#pragma once
#include "catalog/cloud.h"

namespace stremio {
using text::View;
constexpr int Recent = 60, MaxRows = 16384;

// The wire format is accepted only for a complete, successful result. All
// errors, session handling and less common representations stay with Java.
class Reader : private fields::Cursor<4096> {
    template<size_t N>
    static bool is(View k, const char (&name)[N]) {
        return k.size == int(N - 1) && k.at(0, name);
    }

    bool time(int64_t& t) {
        if (literal("null")) { t = 0; return true; }
        if (at == input.size || input.data[at] != '"') return integer(t);
        View s;
        if (!string(s)) return false;
        t = s.size ? content::timestamp(s, content::Library) : 0;
        return t != content::Fallback;
    }

    bool flag(bool& value) {
        value = literal("true");
        return value || literal("false") || literal("null");
    }

    template<class Parse>
    bool fieldsOf(Parse parse) {
        if (!take('{')) return false;
        space();
        if (take('}')) return true;
        unsigned seen = 0;
        int fields = 0;
        do {
            space();
            View k;
            if (++fields > 128 || !string(k)) return false;
            space();
            if (!take(':')) return false;
            space();
            if (!parse(k, seen)) return false;
            space();
        } while (take(','));
        return take('}');
    }

    static bool first(unsigned& seen, unsigned bit) {
        if (seen & bit) return false;
        seen |= bit;
        return true;
    }

    struct Program {
        cloud::Row data;
        bool removed = false, temporary = false, live = false;
        int64_t modified = 0;
    };

    bool state(cloud::Row& r) {
        if (literal("null")) return true;
        return fieldsOf([&](View k, unsigned& seen) {
            if (is(k, "video_id"))
                return first(seen, 1) && (literal("null") || string(r.text[cloud::Video]));
            if (is(k, "timeOffset"))
                return first(seen, 2) && (literal("null") || integer(r.position));
            if (is(k, "duration"))
                return first(seen, 4) && (literal("null") || integer(r.duration));
            if (is(k, "lastWatched")) return first(seen, 8) && time(r.watched);
            return scalar();
        });
    }

    bool hints(bool& live) {
        if (literal("null")) return true;
        return fieldsOf([&](View k, unsigned& seen) {
            if (is(k, "isLive")) return first(seen, 1) && flag(live);
            return scalar();
        });
    }

    bool read(Program& p) {
        auto& r = p.data;
        r.text[cloud::Video] = {input.data, 0};
        return fieldsOf([&](View k, unsigned& seen) {
            if (is(k, "_id")) return first(seen, 1) && string(r.text[cloud::Id]);
            if (is(k, "type")) return first(seen, 2) && string(r.text[cloud::Type]);
            if (is(k, "name")) return first(seen, 4) && string(r.text[cloud::Title]);
            if (is(k, "poster"))
                return first(seen, 8) && (literal("null") || string(r.text[cloud::Poster]));
            if (is(k, "_mtime")) return first(seen, 16) && time(p.modified);
            if (is(k, "removed")) return first(seen, 32) && flag(p.removed);
            if (is(k, "temp")) return first(seen, 64) && flag(p.temporary);
            if (is(k, "state")) return first(seen, 128) && state(r);
            if (is(k, "behaviorHints")) return first(seen, 256) && hints(p.live);
            return scalar();
        });
    }

    // Keep insertion order for ties. Store offsets, not decoded strings.
    int offsets[Recent];
    int64_t times[Recent];
    int count = 0;
    void add(int pos, int64_t t, int max) {
        if (!max || (count == max && t <= times[count - 1])) return;
        int i = count < max ? count++ : max - 1;
        while (i > 0 && times[i - 1] < t) {
            times[i] = times[i - 1];
            offsets[i] = offsets[i - 1];
            --i;
        }
        times[i] = t;
        offsets[i] = pos;
    }

    bool metadata(int limit) {
        if (!take('[')) return false;
        space();
        int start = at;
        View id;
        if (!string(id)) return false;
        space();
        if (!take(',')) return false;
        space();
        int64_t t;
        if (!time(t)) return false;
        space();
        if (!take(']')) return false;
        add(start, t, limit);
        return true;
    }

    bool program(int limit) {
        int start = at;
        Program p;
        if (!read(p)) return false;
        View type = p.data.text[cloud::Type];
        if (!p.live && (!p.removed || p.temporary) && p.data.position > 0 &&
            p.data.text[cloud::Id].size && !is(type,"other") && !is(type,"tv"))
            add(start, p.modified, limit);
        return true;
    }

    bool collect(int limit, bool ids) {
        if (limit < 0 || limit > Recent) return false;
        space();
        bool result = false;
        if (!fieldsOf([&](View k, unsigned& seen) {
            if (is(k, "error")) return first(seen, 1) && literal("null");
            if (!is(k, "result") || !first(seen, 2) || !take('[')) return false;
            result = true;
            space();
            if (take(']')) return true;
            int rows = 0;
            do {
                space();
                used = 0;
                if (++rows > MaxRows || !(ids ? metadata(limit) : program(limit))) return false;
                space();
            } while (take(','));
            return take(']');
        })) return false;
        space();
        return result && at == input.size;
    }

public:
    explicit Reader(View src) : Cursor(src) {}

    template<class Emit>
    int latest(int limit, Emit emit) {
        if (!collect(limit, true)) return -1;
        for (int i = 0; i < count; ++i) {
            View id;
            used = 0;
            at = offsets[i];
            if (!string(id) || !emit(i, id)) return -1;
        }
        return count;
    }

    template<class Emit>
    bool items(int limit, Emit emit) {
        if (!collect(limit, false)) return false;
        for (int i = 0; i < count; ++i) {
            used = 0;
            at = offsets[i];
            Program p;
            if (!read(p)) return false;
            auto& r = p.data;
            if (r.watched <= 0) r.watched = p.modified;
            r.next = r.position <= 1000;
            if (r.next) r.position = 0;
            int64_t episode = content::episode(r.text[cloud::Id], r.text[cloud::Video]);
            if (episode == content::Fallback) return false;
            r.season = int32_t(uint64_t(episode) >> 32);
            r.episode = int32_t(episode);
            if (!emit(r)) return false;
        }
        return true;
    }
};
} // namespace stremio
