#pragma once
#include "common/json_fields.h"

// Sequential access to remote JSON. Only decoded escapes in requested
// fields use scratch space. Unrelated subtrees are syntax checked in place.
namespace fields {
template<int Capacity>
class Stream : public Cursor<Capacity> {
    using Base = Cursor<Capacity>;
protected:
    using Base::at;
    using Base::used;
    using Base::input;
    using Base::take;
    using Base::digit;
    using Base::string;
    using Base::literal;
    using Base::integer;
    using Base::space;
    explicit Stream(View data) : Base(data) {}

    bool skipString() {
        if (!take('"')) return false;
        while (at < input.size) {
            int ch = input.data[at++];
            if (ch == '"') return true;
            if (ch < 32 || (ch == '\\' && text::jsonEscape(input, at) < 0)) return false;
        }
        return false;
    }

    bool digits() {
        if (!digit()) return false;
        do { ++at; } while (digit());
        return true;
    }

    bool skip(int depth = 0) {
        if (at == input.size || depth > 16) return false;
        int ch = input.data[at];
        if (ch == '"') return skipString();
        if (ch == '{' || ch == '[') {
            ++at;
            space();
            int end = ch == '{' ? '}' : ']';
            if (take(end)) return true;
            do {
                space();
                if (ch == '{') {
                    if (!skipString()) return false;
                    space();
                    if (!take(':')) return false;
                    space();
                }
                if (!skip(depth + 1)) return false;
                space();
            } while (take(','));
            return take(end);
        }
        if (ch == 't') return literal("true");
        if (ch == 'f') return literal("false");
        if (ch == 'n') return literal("null");
        take('-');
        if (!take('0') && !digits()) return false;
        if (take('.') && !digits()) return false;
        if (take('e') || take('E')) {
            if (!take('+')) take('-');
            if (!digits()) return false;
        }
        return true;
    }

    template<class Parse>
    bool array(Parse parse) {
        if (!take('[')) return false;
        space();
        if (take(']')) return true;
        int i = 0;
        do {
            space();
            if (!parse(i++)) return false;
            space();
        } while (take(','));
        return take(']');
    }

    // Share the scanner across schemas. A duplicate selected key needs
    // platform handling. Escaped keys never consume the row's scratch space.
    int nextKey(const char* const* names, int n, unsigned& seen) {
        space();
        int saved = used;
        View name;
        if (!string(name)) return -1;
        int key = 0;
        for (; key < n; ++key) {
            const char* s = names[key];
            if (name.size && name.data[0] != s[0]) continue;
            int j = 0;
            while (j < name.size && s[j] && name.data[j] == s[j]) ++j;
            if (j == name.size && !s[j]) break;
        }
        used = saved;
        space();
        if (!take(':')) return -1;
        space();
        if (key < n) {
            unsigned bit = 1u << key;
            if (seen & bit) return -1;
            seen |= bit;
        }
        return key;
    }

    template<size_t N, class Parse>
    bool object(const char* const (&names)[N], Parse parse) {
        static_assert(N > 0 && N <= 32);
        if (!take('{')) return false;
        space();
        if (take('}')) return true;
        unsigned seen = 0;
        do {
            int key = nextKey(names, int(N), seen);
            if (key < 0 || !(key == int(N) ? skip() : parse(key))) return false;
            space();
        } while (take(','));
        return take('}');
    }

    template<class Parse>
    bool member(const char* name, Parse parse) {
        const char* names[] = {name};
        bool found = false;
        return object(names, [&](int) {
            found = true;
            return parse();
        }) && found;
    }

    bool int32(int32_t& out) {
        int64_t n;
        if (!integer(n) || n < INT32_MIN || n > INT32_MAX) return false;
        out = int32_t(n);
        return true;
    }

    // At most fifteen digits, and at most fourteen after the dot. Both
    // operands are then exactly representable before double division.
    bool rating(double& out, bool quoted = false) {
        return literal("null") || decimal(out,quoted,false);
    }

    bool decimal(double& out, bool quoted = false, bool signedValue = true) {
        bool quote = quoted && take('"');
        bool negative = signedValue && take('-');
        if (!digit()) return false;
        int start = at;
        int64_t value = 0, scale = 1;
        do {
            if (at - start >= 15) return false;
            value = value*10 + input.data[at++] - '0';
        } while (digit());
        if (at - start > 1 && input.data[start] == '0') return false;
        if (take('.')) {
            if (!digit()) return false;
            do {
                if (at - start >= 16) return false;
                value = value*10 + input.data[at++] - '0';
                scale *= 10;
            } while (digit());
        }
        if (quote && !take('"')) return false;
        out = (negative ? -double(value) : double(value))/double(scale);
        return true;
    }
};
} // namespace fields
