#pragma once
#include <stdint.h>
#include <math.h>

namespace home {
// An arrow moves a tile by at most one row. Emit only the affected cells
// in increasing destination order, retaining the source index for each.
constexpr int Columns = 12, MoveSlots = 1 + 3 * (Columns + 1);
inline int replacements(int32_t* out, int from, int to, int count, int columns) {
    if (columns < 1 || columns > Columns || from < 0 || from >= count ||
        to < 0 || to >= count || from == to) return 0;
    int first = from < to ? from : to, last = from < to ? to : from;
    if (last - first > columns) return 0;
    out[0] = first;
    for (int j = 0; j <= last - first; ++j) {
        int i = first + j;
        out[1 + 3*j] = i == to ? from : from < to ? i + 1 : i - 1;
        out[2 + 3*j] = i / columns;
        out[3 + 3*j] = i % columns;
    }
    return last - first + 1;
}

// Source coordinate pairs precede the output rows. Each destination row
// holds (source, x, y) on input and (animation, dx, dy) on return.
inline void reflow(int32_t* data, int previous, int count, int width, int height) {
    for (int i = 0, p = previous * 2; i < count; ++i, p += 3) {
        int src = data[p];
        int32_t x = 0, y = 0;
        if (src >= 0 && src < previous) {
            // Subtract like Java int, including extreme synthetic window coordinates.
            x = int32_t(uint32_t(data[2 * src]) - uint32_t(data[p + 1]));
            y = int32_t(uint32_t(data[2 * src + 1]) - uint32_t(data[p + 2]));
        }
        bool wrap = fabsf(float(y)) > height / 2.f && fabsf(float(x)) > width * 1.5f;
        data[p] = (!x && !y) ? 0 : wrap ? 2 : 1;
        data[p + 1] = x;
        data[p + 2] = y;
    }
}

// Values shared with HomeNavigation. Classic rows wrap horizontally. In the
// scene layout an incomplete last row remembers the column for the return.
enum Zone { Stay, Profile, Weather, Clock, Shelf, Dock, Classic };
enum Key { Up = 19, Down, Left, Right };
// Negative results are actions within the current card. Timer advances
// never stop at the Remove button. A single card may still be removed.
enum Carousel { Hold = -1, Resume = -2, Remove = -3 };
inline int64_t advanceDelay(int seconds, int count, bool news, bool shown, bool resumed,
                            bool upNext, bool focused, bool idle) {
    if (seconds <= 0 || count < 2 || !shown || !resumed || upNext || (focused && !idle)) return 0;
    return int64_t(news && seconds < 15 ? 15 : seconds) * 1000;
}

inline int carousel(int index, int count, int direction, bool user, bool canRemove, bool selected) {
    if (index < 0 || index >= count || (direction != 1 && direction != -1)) return Hold;
    if (user && direction < 0 && selected) return Resume;
    if (user && direction > 0 && !selected && canRemove) return Remove;
    if (count < 2) return Hold;
    if (direction < 0) return index ? index-1 : count-1;
    return index+1 == count ? 0 : index+1;
}

struct Focus {
    int zone, index, column;
};
inline Focus navigate(int zone, int key, int i, int count, int columns, int previous,
                      int shelf, bool profile, bool weather) {
    Focus stay{Stay, i, previous};
    if (zone >= Profile && zone <= Clock) {
        if (key == Right && zone != Clock) return {zone == Profile && weather ? Weather : Clock, i, previous};
        if (key == Left && zone != Profile) {
            if (zone == Clock && weather) return {Weather, i, previous};
            if (profile) return {Profile, i, previous};
        }
        if (key == Down) return shelf ? Focus{Shelf, shelf - 1, previous} : Focus{Dock, i, previous};
        return stay;
    }
    if (zone == Shelf) {
        if (key == Up) return {Clock, i, previous};
        if (key == Down) return {Dock, i, previous};
        if (key == Left && i > 0) return {Shelf, i - 1, previous};
        if (key == Right && i < shelf - 1) return {Shelf, i + 1, previous};
        return stay;
    }
    if ((zone != Dock && zone != Classic) || i < 0 || i >= count || columns < 1) return stay;
    bool classic = zone == Classic;
    switch (key) {
        case Left:
            if (i && (classic || i % columns)) return {Dock, i - 1, -1};
            return {Stay, i, -1};
        case Right:
            if (i + 1 < count && (classic || (i + 1) % columns)) return {Dock, i + 1, -1};
            return {Stay, i, -1};
        case Up:
            if (i < columns) return {shelf ? Shelf : Clock, 0, previous};
            if (!classic && previous >= 0)
                return {Dock, int32_t(uint32_t((i / columns - 1) * columns) + uint32_t(previous)), -1};
            return {Dock, i - columns, -1};
        case Down:
            if (i / columns < (count - 1) / columns) {
                if (columns >= count - i) return {Dock, count - 1, classic ? -1 : i % columns};
                return {Dock, i + columns, -1};
            }
    }
    return stay;
}

// The focus cache follows the same arrows as the remote, including both
// directions across a short last row. Keep horizontal repeats first.
inline void neighbours(int32_t* out, int index, int count, int columns, int remembered) {
    constexpr int keys[] = {Left, Right, Up, Down};
    for (int k = 0; k < 4; ++k) {
        auto f = navigate(Dock, keys[k], index, count, columns, remembered, 0, false, false);
        out[k] = f.zone == Dock && f.index >= 0 && f.index < count ? f.index : -1;
    }
}

inline int delta(int key, int columns) {
    switch (key) {
        case Left: return -1;
        case Right: return 1;
        case Up: return -columns;
        case Down: return columns;
        case 4: case 23: case 66: case 111: return INT32_MAX;
        default: return 0;
    }
}
} // namespace home
