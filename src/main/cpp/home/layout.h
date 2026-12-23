#pragma once
#include <math.h>
#include <float.h>
#include <stdint.h>

namespace layout {
// Math.round(float) resolves ties toward positive infinity, including for negative offsets.
inline int rounded(float value) {
    return static_cast<int>(floor(double(value) + .5));
}

inline int slide(int duration, float remaining, int travel) {
    if (isnan(remaining)) return 0;
    float fraction = fminf(1.f, fabsf(remaining) / (travel < 1 ? 1 : travel));
    float ms = duration * float(sqrt(double(fraction)));
    return ms >= 2147483648.f ? INT32_MAX : rounded(ms);
}

struct Grid {
    int columns, width, tile, padX, padY;
};

// Up selects a fixed, centered crop for a wide phone (including senders
// which omit their model). The default keeps the entire original screen.
inline bool mirrorFill(int iw, int ih, int w, int h, int kind, int choice) {
    if (iw<=0 || ih<=0 || w<=0 || h<=0 || iw<=ih || w<=h || choice<=0) return false;
    const double frame=double(iw)/ih, screen=double(w)/h;
    if (frame<=screen || frame>screen*1.45 || screen<1.72 || screen>1.84) return false;
    if (kind==1) return frame>=1.98 && frame<=2.35;
    return kind==0 && frame>2.15 && frame<2.19;
}

// Keep both dimensions on the same scale and round only the final pixels.
inline int64_t scaledSize(int iw, int ih, int w, int h, bool cover) {
    if (iw <= 0 || ih <= 0 || w <= 0 || h <= 0) return 0;
    const float sx = w / float(iw), sy = h / float(ih);
    const float scale = cover ? fmaxf(sx, sy) : fminf(sx, sy);
    auto size = [scale](int side) -> int64_t {
        float value = side * scale;
        return value >= 2147483648.f ? INT32_MAX : rounded(value);
    };
    return (size(iw) << 32) | size(ih);
}

// Scale an Android TV wordmark down within the tile. Other aspect ratios
// fill the card. Keep Java's single-precision operation order for Skia.
inline void bannerTransform(float* out, int iw, int ih, int w, int h) {
    float sx = w / float(iw), sy = h / float(ih);
    float aspect = iw / float(ih);
    float scale = aspect > 1.69f && aspect < 2.05f ? sx * .81f : fmaxf(sx, sy);
    out[0] = scale;
    out[1] = w * .5f - iw * scale * .5f;
    out[2] = h * .5f - ih * scale * .5f;
}

// requested=0 selects the custom percentage layout. All other rows use a fixed count.
inline Grid grid(int screen, float unit, float scale, int requested) {
    const int side = rounded(45 * unit);
    const int edge = rounded(25 * unit);
    const int available = screen - 2 * side;
    const float base = (available - 120.f * unit) / 6;
    const float gap = 24 * unit;
    if (requested && requested != 6) {
        int tray = screen - 2 * edge;
        scale = tray / (requested * base + (requested - 1) * 24.f * unit + 40 * unit);
        int pad = rounded(20 * unit * scale);
        return {requested, tray - 2 * pad, rounded(base * scale), pad, pad};
    }
    int tile = rounded(base * scale);
    int extra = static_cast<int>(ceilf(tile * (1.224f - 1.f) * .5f));
    int padX = side - edge > extra ? side - edge : extra;
    int padY = rounded(20 * unit);
    if (scale == 1.f) return {6, available, tile, padX, padY};
    int columns = static_cast<int>((available + gap * scale) / ((base + gap) * scale));
    if (columns < 1) columns = 1;
    int width = columns * tile + rounded((columns - 1) * gap * scale);
    return {columns, width < available ? width : available, tile, padX, padY};
}

inline float focus(float time, bool shortLift) {
    if (shortLift) {
        constexpr float peak = 108.5f / 132;
        time = time <= peak ? time * (.7f / peak) : .7f + (time - peak) * (.3f / (1.f - peak));
    }
    if (time >= 1.f) return 1.f;
    if (time < .7f) {
        float u = time / .7f, tail = 1.f - u;
        return 1.024f * (1.f - tail * tail * (1.f - .24f * u));
    }
    float u = (time - .7f) / .3f;
    return 1.f + .024f * (1.f - u) * (1.f - u) * (1.f + 2.f * u);
}

inline int tint(float mix, int levels) {
    constexpr float swap = .76f;
    float amount = mix < swap ? mix / swap : (1.f - mix) / (1.f - swap);
    int alpha = rounded(255 * fmaxf(0, fminf(1, amount)));
    return levels == 256 ? alpha : rounded(alpha * float(levels - 1) / 255.f);
}

// Records contain x, y, height, and the power tile flag. An exact tie keeps
// the first view in focus order, even for repeated arrow events during a reveal.
inline int move(const int32_t* cells, int count, int current, int key, int minimum) {
    const auto* from = cells + current * 4;
    const bool vertical = key == 19 || key == 20;
    float best = FLT_MAX;
    int selected = -1;
    for (int i = 0; i < count; ++i) {
        if (i == current) continue;
        const auto* to = cells + i * 4;
        float dx = float(int64_t(to[0]) - from[0]), dy = float(int64_t(to[1]) - from[1]);
        float along = key == 21 ? -dx : key == 22 ? dx : key == 19 ? -dy : dy;
        if (along <= minimum) continue;
        float across = vertical ? dx : dy;
        float score = along + fabsf(across) * 2.2f;
        if (from[3] || to[3]) {
            if (vertical && along < (int64_t(from[2]) + to[2]) * .45f) continue;
            if (!vertical && fabsf(across) < (from[2] > to[2] ? from[2] : to[2]) / 2.f)
                score = along + across * .1f;
        }
        if (score < best) { best = score; selected = i; }
    }
    return selected;
}

// Control Center. Slots follow focus order: power, network, audio, four shortcuts.
// A hidden slot has x = -1. Keep the fallback Settings shortcut on an empty panel.
constexpr int PanelSize = 2 + 7 * 4;
struct Controls {
    int width, tile, top;
    explicit Controls(float unit) : width(rounded(216 * unit)), tile(rounded(48 * unit)),
                                   top(rounded(40 * unit)) {}
    int start(int i) const { return rounded(i * (width - tile) / 3.f); }

    void panel(int mask, bool empty, int32_t* out) const {
        if (!mask && empty) mask = 1 << 5;
        auto set = [&](int index, int x, int y, int w, int h) {
            int32_t* box = out + 2 + index * 4;
            box[0] = x; box[1] = y; box[2] = w; box[3] = h;
        };
        for (int i = 0; i < 7; ++i) set(i, -1, 0, 0, 0);
        int col = start(1) + tile;
        bool power = mask & 1;
        if (power) set(0, 0, top, col, col);
        int capsules = 0;
        for (int i = 1; i <= 2; ++i) {
            if (!(mask & (1 << i))) continue;
            set(i, power || capsules ? width - col : 0, top + (power ? start(capsules) : 0),
                !power && (mask & 6) != 6 ? width : col, tile);
            ++capsules;
        }
        const int rows = power ? 2 : capsules ? 1 : 0;
        int n = 0;
        for (int i = 3; i < 7; ++i) n += (mask >> i) & 1;
        int pos = 0;
        for (int i = 3; i < 7; ++i) {
            if (!(mask & (1 << i))) continue;
            int x = n == 1 ? (width - tile) / 2 : rounded(pos * (width - tile) / float(n - 1));
            set(i, x, top + start(rows), tile, tile);
            ++pos;
        }
        out[0] = width;
        out[1] = top + start(n ? rows : rows - 1) + tile;
    }

    void picker(float unit, int screen, int rows, int columns, int32_t* out) const {
        int gap = start(1) - tile;
        int h = (screen - rounded(82 * unit) - top + gap) / rows - gap;
        if (h > tile) h = tile;
        out[0] = columns == 1 ? width : start(1) + tile;
        out[1] = h;
        out[3] = width - out[0];
        for (int i = 0; i < rows; ++i)
            out[4 + i] = top + (h == tile ? start(i) : i * (h + gap));
        out[2] = out[3 + rows] + h;
    }
};

inline void lean(float* out, int dx, int dy, float scale, float x, float y) {
    float remaining = 1.f - fmaxf(0, fminf(1, (scale - 1.f) / (1.224f - 1.f)));
    out[2] = dy ? 0.f : float((dx > 0) - (dx < 0));
    out[3] = float((dy > 0) - (dy < 0));
    out[0] = x + (out[3] * 6.f - x) * remaining;
    out[1] = y + ((dy ? 0.f : -out[2] * 7.f) - y) * remaining;
}

// The furthest card still needed after a move. The original viewport test
// is strict: a card exactly on the edge must not retain another poster.
inline int lastWarm(int screen, int width, int pitch) {
    if (pitch <= 0) return 2;
    int last = 1 + ((screen + width) / 2 - 1) / pitch;
    return last < 2 ? 2 : last;
}

// One record per card: translation, scale, opacity, poster priority (0=skip, 1=now, 2=ahead).
// Close All scrolls to the button while keeping the deck anchored to the final app.
inline int deck(float* out, int count, int focus, int screen, int width, bool close,
                float unit, int button, int viewport, int left) {
    int anchor = close ? (count > 1 ? count - 2 : 0) : focus;
    const int pitch = width + rounded(width * -.06f);
    const int last = lastWarm(screen, width, pitch);
    for (int i = 0; i < count; ++i, out += 4) {
        int rel = i - anchor;
        float scale = rel > 0 ? 1.025f : rel == 0 ? 1.f : rel == -1 ? .974f : .933f;
        float edge = width * (rel > 0 ? 702.f : rel == -1 ? -95.f : -133.f) / 720.f;
        out[0] = rel == 0 ? 0 : edge - (rel > 0 ? 1 : rel) * pitch + (scale - 1.f) * width * .5f;
        out[1] = scale;
        out[2] = rel >= 0 ? 1.f : rel == -1 ? .77f : rel == -2 ? .48f : 0;
        bool warm = rel >= -3 && rel <= last;
        out[3] = !warm ? 0 : rel == -3 || (rel >= 2 && screen <= 2 * width) ? 2 : 1;
    }
    int target = focus * pitch;
    if (close) {
        if (!button) button = rounded(84 * unit);
        target += rounded(width * .06f) + rounded(40 * unit) + button / 2 - viewport / 2 + left;
    }
    return target < 0 ? 0 : target;
}

inline int sample(int w, int h, bool cover) {
    int64_t width = w, height = h;
    int size = 1;
    for (;;) {
        int64_t cols = (width + size - 1) / size, rows = (height + size - 1) / size;
        if (cover ? (cols <= 1440 && rows <= 1440 && cols * rows <= 1440 * 810)
                  : (width / size <= 4096 && height / size <= 4096 && cols * rows <= 2400000))
            return size;
        size *= 2;
    }
}
} // namespace layout
