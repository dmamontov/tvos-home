#pragma once

#include <stdint.h>

// All times here are microseconds. Sender timestamps and local monotonic
// timestamps have unrelated origins. Only compare deltas within each clock.
namespace airplay {
enum Mode { Interactive, Automatic, Smooth };
enum Slot {
    Valid, Pts, Arrival, Excess, LastGap, Goal, Reserve, Due, ModeId,
    Gaps, PeakWait, AudioCap, Slots
};

inline int64_t limit(int64_t x, int64_t hi) {
    return x < 0 ? 0 : x > hi ? hi : x;
}

// The state belongs to one decoder and crosses JNI in a fixed-size array.
// No global handles, references to Java packets or heap allocations.
template<class T>
inline int64_t schedule(T* s, int64_t pts, int64_t now, int mode, int audioMs) {
    // Unsigned subtraction also handles malformed extreme timestamps.
    uint64_t step = uint64_t(pts) - uint64_t(s[Pts]);
    uint64_t elapsed = uint64_t(now) - uint64_t(s[Arrival]);
    bool reset = !s[Valid] || mode != s[ModeId] || pts < s[Pts] || now < s[Arrival] ||
                 step > 120000 || elapsed > 500000 ||
                 uint64_t(s[Reserve]) > 100000 || uint64_t(s[Goal]) > 100000 ||
                 uint64_t(s[Due]) > 100000 || uint64_t(s[Excess]) > 500000 ||
                 uint64_t(s[LastGap]) > 2000000;
    s[Valid] = 1;
    s[ModeId] = mode;
    s[Pts] = pts;
    s[Arrival] = now;
    if (reset || (mode != Automatic && mode != Smooth)) {
        s[Excess] = s[Goal] = s[Reserve] = s[Due] = s[LastGap] = s[AudioCap] = 0;
        return 0;
    }
    // Several codec configuration units can share the first picture's PTS.
    int64_t pending = limit(s[Due] - int64_t(elapsed), 100000);
    if (!step) return s[Due] = pending;
    int64_t delta = int64_t(elapsed) - int64_t(step);
    // Delay above the fastest observed path. Let the baseline follow drift.
    int64_t late = limit(s[Excess] + delta, 500000);
    s[Excess] = late - late / 128;
    int64_t since = s[LastGap] ? limit(s[LastGap] + int64_t(elapsed), 2000000) : 0;
    if (delta >= 25000 && elapsed >= 40000) {
        if (s[Gaps] < INT64_MAX) ++s[Gaps];
        // A single pause or a cluster of late packets is insufficient to
        // turn an interactive desktop into buffered video.
        if (since >= 180000 && since <= 1600000) {
            int64_t sample = limit(delta + 10000, 100000);
            s[Goal] = sample >= s[Goal] ? sample : (7 * s[Goal] + sample) / 8;
        }
        if (!since || since >= 180000) since = 1;
    }
    if (since > 1600000) s[Goal] = 0;
    s[LastGap] = since;

    // The audio engine adapts its own cushion. When it has a live estimate,
    // constrain extra video buffering without reconfiguring the audio device.
    s[AudioCap] = audioMs > 0 ? limit(int64_t(audioMs) * 1000 + 20000, 100000) : 100000;
    int64_t goal = mode == Smooth ? 95000 : limit(s[Goal], s[AudioCap]);
    int64_t reserve = s[Reserve];
    // A late frame already paid for part of the reserve. Use this slack
    // immediately, building any remainder gradually during normal playback.
    if (goal > reserve) {
        reserve += limit(goal - reserve, limit(int64_t(step) / 8, 2500));
        if (late > reserve) reserve = limit(late, goal);
    } else {
        reserve -= limit(reserve - goal, limit(int64_t(step) / 12, 1500));
    }
    s[Reserve] = reserve;
    int64_t wait = limit(reserve - late, 100000);
    if (wait < pending) wait = pending;
    s[Due] = wait;
    if (wait > s[PeakWait]) s[PeakWait] = wait;
    return wait;
}
}
