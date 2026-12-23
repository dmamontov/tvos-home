#pragma once
#include "storage/cache_writer.h"
#include "catalog/viewers.h"
#include <stdlib.h>

// Mirrors Suggestions.Item.toJson and WatchCloud.saveCache. A null string
// omits its key (JSONObject.put semantics). An empty string is still written.
namespace cards {
using cache::Writer;
using text::View;
constexpr int MaxRows = 64, ShelfNumbers = 3, ShelfStrings = 9, CloudNumbers = 6, CloudStrings = 5;

struct Object {
    Writer& out;
    bool first = true;
    void key(const char* name) {
        if (!first) out.put(',');
        first = false;
        out.put('"');
        out.raw(name);
        out.raw("\":");
    }
    void number(const char* name,int64_t value) {
        key(name);
        out.number(value);
    }
    void string(const char* name,View value) {
        if (value.data) {
            key(name);
            out.quote(value);
        }
    }

    // Android supplies the shortest representation used by its own JSON
    // writer. Validate the token before inserting any unquoted bytes.
    bool rating(View v) {
        if (!v.data || v.size<1 || v.size>32) return false;
        int p = 0;
        auto take = [&](int c) {
            if (p == v.size || v.data[p] != c) return false;
            ++p;
            return true;
        };
        auto digits = [&]() {
            int start = p;
            while (p<v.size && v.data[p]>='0' && v.data[p]<='9') ++p;
            return p>start;
        };
        take('-');
        if (!take('0') && !digits()) return false;
        if (take('.') && !digits()) return false;
        if (take('e') || take('E')) {
            if (!take('-')) take('+');
            if (!digits()) return false;
        }
        if (p != v.size) return false;
        key("rating");
        for (int i=0;i<v.size;++i) out.put(v.data[i]);
        return out.ok();
    }
};

// The shelf goes to a UTF-8 file. Encode one row at a time rather than
// keeping all titles in another UTF-16 string. No heap buffer survives the call.
class File {
    int capacity = 0;
public:
    static constexpr int Limit = 65536;
    uint8_t* data = nullptr;
    int size = 0;
    File() = default;
    File(const File&) = delete;
    File& operator=(const File&) = delete;
    ~File() { free(data); }

    bool put(uint8_t c) {
        if (size == capacity) {
            if (capacity == Limit) return false;
            int n = capacity ? 2*capacity : 1024;
            void* bytes = realloc(data,size_t(n));
            if (!bytes) return false;
            capacity = n;
            data = static_cast<uint8_t*>(bytes);
        }
        data[size++] = c;
        return true;
    }

    template<class Long, class Getter>
    bool shelf(const Long* values,int count,Getter get) {
        if (count < 0 || count > MaxRows || (count && !values) || !put('[')) return false;
        Writer out;
        constexpr const char* keys[] = {"type","title","overview","backdrop","logo","year","genres","rating","link"};
        for (int i=0;i<count;++i,values+=ShelfNumbers) {
            out.size = 0;
            if (i) out.put(',');
            out.put('{');
            Object item{out};
            item.number("id",values[0]);
            item.number("providerId",values[1]);
            for (int k=0;k<ShelfStrings;++k) {
                if (!get(i*ShelfStrings+k,[&](View text) {
                    if (k==7) return item.rating(text);
                    if (k==4 && !text.data) out.raw(",\"logo\":\"\"");
                    else item.string(keys[k],text);
                    return out.ok();
                })) return false;
            }
            item.number("pub",values[2]);
            out.put('}');
            if (!out.ok() || !cache::utf8({out.data,out.size},[this](uint8_t c) { return put(c); }))
                return false;
        }
        return put(']');
    }
};

// Cloud resume rows go to a SharedPreferences string.
template<class Long, class Getter>
bool cloud(Writer& out,const Long* values,int count,Getter get) {
    if (count < 0 || count > MaxRows || (count && !values)) return false;
    constexpr const char* keys[] = {"id","type","video","title","poster"};
    out.put('[');
    for (int i=0;i<count;++i,values+=CloudNumbers) {
        if (i) out.put(',');
        out.put('{');
        Object item{out};
        for (int k=0;k<CloudStrings;++k) {
            if (!get(i*CloudStrings+k,[&](View text) {
                item.string(keys[k],text);
                return out.ok();
            })) return false;
        }
        item.number("s",values[0]);
        item.number("e",values[1]);
        item.number("pos",values[2]);
        item.number("dur",values[3]);
        item.number("at",values[4]);
        item.key("next");
        out.raw(values[5] ? "true}" : "false}");
        if (!out.ok()) return false;
    }
    out.put(']');
    return out.ok();
}
// Profiles share the same flat Android JSON strings and null handling.
template<class Int, class Getter>
bool profiles(Writer& out, const Int* colors, int count, Getter get) {
    if (count < 0 || count > viewers::Limit || (count && !colors)) return false;
    constexpr const char* keys[] = {"id", "name", "emoji"};
    out.put('[');
    for (int i=0; i<count; ++i) {
        if (i) out.put(',');
        out.put('{');
        Object item{out};
        for (int field=0; field<3; ++field) {
            if (field==2) item.number("color", colors[i]);
            if (!get(i*3+field, [&](View value) {
                item.string(keys[field], value);
                return out.ok();
            })) return false;
        }
        out.put('}');
    }
    out.put(']');
    return out.ok();
}
} // namespace cards
