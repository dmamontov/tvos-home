#pragma once
#include "common/json_stream.h"
#include <math.h>

// One event from the app's WebView script. Positive delays repeat
// scrolling. Complemented delays advance the slide, including a zero pause.
namespace page_scroll {
constexpr int MaxChars = 384;
constexpr int64_t Fallback = INT64_MIN;
enum Slot { NextPause, Previous, Stalls, Size };

class Reply : private fields::Stream<32> {
    double y = 0, maximum = 0, viewport = 0;
    bool moved = false, done = false;

    bool read() {
        constexpr const char* keys[] = {"y", "max", "viewport", "moved", "done"};
        unsigned seen = 0;
        space();
        bool valid = object(keys, [&](int key) {
            seen |= 1u << key;
            if (key < 3) return decimal(key == 0 ? y : key == 1 ? maximum : viewport);
            bool& value = key == 3 ? moved : done;
            if (literal("true")) value = true;
            else if (!literal("false")) return false;
            return true;
        });
        space();
        return valid && seen == 31 && at == input.size;
    }

public:
    explicit Reply(text::View src) : Stream(src) {}

    int64_t step(double* state, int durationSec, int pauseSec) {
        if (!state || !input.data || input.size < 2 || input.size > MaxChars ||
            !isfinite(state[NextPause]) || !isfinite(state[Previous]) ||
            !(state[Stalls] >= 0 && state[Stalls] < INT32_MAX) || !read()) return Fallback;
        state[Stalls] = moved || y > state[Previous] + .5 ? 0 : state[Stalls] + 1;
        state[Previous] = y;
        int64_t pause = (pauseSec < 0 ? 0 : pauseSec > 300 ? 300 : pauseSec) * 1000LL;
        if (maximum <= 1) return ~((durationSec < 1 ? 1 : durationSec) * 1000LL);
        if (done || state[Stalls] >= 12) return ~pause;
        if (y >= state[NextPause]) {
            state[NextPause] = y + (viewport < 1 ? 1 : viewport) * .85;
            return pause;
        }
        return 80;
    }
};
} // namespace page_scroll
