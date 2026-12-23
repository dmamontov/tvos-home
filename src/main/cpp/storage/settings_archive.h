#pragma once
#include "storage/cache_writer.h"

// Version 1 of the app's SharedPreferences backup. Only the typed entries
// cross JNI on export. The writer never retains a key across two batches.
namespace settings_archive {
using text::View;
enum Type { Group, Bool, Int, Long, Float, String, Set, Member };
constexpr int MaxRows = 32, MaxLabels = 96, MaxChars = 1024 * 1024;

class Number : private fields::Stream<1> {
public:
    explicit Number(View src) : Stream(src) {}
    bool valid() {
        return input.data && input.size > 0 && input.size <= 32 &&
               (digit() || input.data[0] == '-') && skip() && at == input.size;
    }
};

// Each record contains a tag and a signed value or set length. Labels hold
// each key followed by zero or more strings. Android formats fractional
// values so that a float promoted to double has exactly the old precision.
template<class Word, class Get>
bool write(cache::Writer& w, const Word* rows, int count, int labels, Get get) {
    if (!rows || count < 1 || count > MaxRows || labels < count || labels > MaxLabels) return false;
    int cursor = 0;
    auto quoted = [&]() {
        return cursor < labels && get(cursor++, [&](View text) {
            if (!text.data) return false;
            w.quote(text);
            return w.ok();
        });
    };
    constexpr const char* types[] = {"", "bool", "int", "long", "float", "string", "set"};
    for (int i = 0; i < count; ++i) {
        int64_t tag = rows[2*i], value = rows[2*i+1];
        if (tag < Bool || tag > Set) return false;
        if (i) w.put(',');
        w.raw("\n      ");
        if (!quoted()) return false;
        w.raw(": {\n        \"t\": \"");
        w.raw(types[tag]);
        w.raw("\",\n        \"v\": ");
        switch (tag) {
            case Bool:
                if (value != 0 && value != 1) return false;
                w.raw(value ? "true" : "false");
                break;
            case Int:
                if (value < INT32_MIN || value > INT32_MAX) return false;
                [[fallthrough]];
            case Long:
                w.number(value);
                break;
            case Float:
                if (cursor == labels || !get(cursor++, [&](View token) {
                    if (!Number(token).valid()) return false;
                    for (int j = 0; j < token.size; ++j) w.put(token.data[j]);
                    return w.ok();
                })) return false;
                break;
            case String:
                if (!quoted()) return false;
                break;
            case Set:
                if (value < 0 || value > labels - cursor) return false;
                w.put('[');
                for (int j = 0; j < value; ++j) {
                    if (j) w.put(',');
                    w.raw("\n          ");
                    if (!quoted()) return false;
                }
                if (value) w.raw("\n        ");
                w.put(']');
                break;
        }
        w.raw("\n      }");
        if (!w.ok()) return false;
    }
    return cursor == labels;
}

// Accept only the schema emitted by tvOS Home. Each callback stages data
// in an isolated destination, never an Android Editor. A bad final delimiter,
// unknown field or exceeded bound discards the whole destination.
class Reader : private fields::Stream<4096> {
    bool token(char c) {
        space();
        if (!take(c)) return false;
        space();
        return true;
    }

    template<class Accept>
    bool entry(View key, Accept& accept) {
        if (!token('{') || !literal("\"t\"") || !token(':')) return false;
        Type tag;
        if (literal("\"bool\"")) tag = Bool;
        else if (literal("\"int\"")) tag = Int;
        else if (literal("\"long\"")) tag = Long;
        else if (literal("\"float\"")) tag = Float;
        else if (literal("\"string\"")) tag = String;
        else if (literal("\"set\"")) tag = Set;
        else return false;
        if (!token(',') || !literal("\"v\"") || !token(':')) return false;
        int64_t value = 0;
        View label{};
        switch (tag) {
            case Bool:
                if (literal("true")) value = 1;
                else if (!literal("false")) return false;
                break;
            case Int: case Long:
                if (literal("-9223372036854775808")) value = INT64_MIN;
                else if (!integer(value)) return false;
                if (tag == Int && (value < INT32_MIN || value > INT32_MAX)) return false;
                break;
            case Float: {
                int start = at;
                if (at == input.size || (!digit() && input.data[at] != '-') ||
                    !skip() || at - start > 32) return false;
                label = {input.data + start, at - start};
                break;
            }
            case String:
                if (!string(label)) return false;
                break;
            case Set:
                if (!accept(tag, key, 0, View{})) return false;
                return array([&](int) {
                    used = 0;
                    View member;
                    return string(member) && accept(Member, View{}, 0, member);
                }) && token('}');
            default: return false;
        }
        return token('}') && accept(tag, key, value, label);
    }

    template<class Parse>
    bool dictionary(Parse parse) {
        if (!token('{')) return false;
        if (take('}')) return true;
        do {
            used = 0;
            space();
            View key;
            if (!string(key) || !token(':') || !parse(key)) return false;
            space();
        } while (take(','));
        return take('}');
    }

public:
    explicit Reader(View data) : Stream(data) {}
    template<class Accept>
    bool read(Accept accept) {
        int64_t stamp;
        if (!input.data || input.size < 2 || input.size > MaxChars ||
            !token('{') || !literal("\"format\"") || !token(':') ||
            !literal("\"tvos-home-backup\"") || !token(',') ||
            !literal("\"version\"") || !token(':') || !take('1') || !token(',') ||
            !literal("\"timestamp\"") || !token(':') || !integer(stamp) ||
            !token(',') || !literal("\"prefs\"") || !token(':')) return false;
        return dictionary([&](View name) {
            return accept(Group, name, 0, View{}) &&
                   dictionary([&](View key) { return entry(key, accept); });
        }) && token('}') && at == input.size;
    }
};
} // namespace settings_archive
