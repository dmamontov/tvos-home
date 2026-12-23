#pragma once
#include "home/layout.h"
#include <string.h>

namespace menu {
enum Flag { Dock = 1, Folder = 2, Settings = 4, OtherGroup = 8,
            Movable = 16, Package = 32, System = 64, Demo = 128 };
enum Action { Open = 1, Move, Rename, Icon, Show, Other, Hide, Info, Uninstall, Reset, More };
constexpr int Capacity = 12;

// Files uses one bit per action in visible order. Android rechecks file
// permissions and current package state before performing any operation.
inline int fileActions(int flags) {
    constexpr int copy = 1, move = 2, rename = 4, remove = 8, paste = 16,
                  moveHere = 32, cancel = 64, create = 128;
    if (flags & 8) return ((flags & 16) ? moveHere : paste) | cancel | create;
    if (!(flags & 1)) return create;
    int mask = create;
    if (!(flags & 2)) mask |= copy | move;
    if (!(flags & 4)) mask |= rename | remove;
    return mask;
}

// Bits correspond to AppAction ordinals. Open is handled by a short press.
inline int installedActions(int flags) {
    constexpr int cache = 2, stop = 4, startup = 8, info = 16, uninstall = 32;
    const bool self = flags & 1, system = flags & 2, enabled = flags & 4, youtube = flags & 8;
    int mask = cache | info;
    if (!self && !system) {
        mask |= uninstall;
        if (enabled) mask |= stop;
    }
    if (!self && enabled && (!system || youtube)) mask |= startup;
    return mask;
}

// Emit the action IDs in display order. The first word is the number
// of rows before opening More. Android owns the callbacks for each ID.
inline int apps(int* out, int flags) {
    const bool dock = flags & Dock, other = flags & OtherGroup, settings = flags & Settings;
    const bool move = dock ? (flags & Movable) != 0 : !other;
    const bool info = (flags & Package) && (dock ? !(flags & Demo) : !settings);
    const bool remove = info && !(flags & System);
    int rows[Capacity], n = 0;
    rows[n++] = Open;
    if (dock && move) rows[n++] = Move;
    if (dock || !(flags & Folder)) {
        rows[n++] = Rename;
        rows[n++] = Icon;
    }
    if (!dock && move) rows[n++] = Move;
    if (other && (!dock || !settings)) rows[n++] = Show;
    if (!settings) {
        if (!other) rows[n++] = Other;
        rows[n++] = Hide;
    }
    if (info) rows[n++] = Info;
    if (remove) rows[n++] = Uninstall;
    if (dock || !other) rows[n++] = Reset;
    if (n <= 5) {
        out[0] = n;
        memcpy(out + 1, rows, n * sizeof(int));
        return n + 1;
    }
    out[0] = remove ? 3 : 2;
    out[1] = move ? Move : Open;
    out[2] = More;
    int used = 3;
    if (remove) out[used++] = Uninstall;
    for (int i = 0; i < n; ++i)
        if (rows[i] != out[1] && rows[i] != Uninstall) out[used++] = rows[i];
    return used;
}

inline void place(int* pos, float aw, float ah, int w, int measured, int gap, int edge,
                  int screenW, int screenH, bool compact) {
    int x = layout::rounded(pos[0] + aw) + gap;
    if (x + w > screenW - edge) x = pos[0] - w - gap;
    if (x < edge) x = edge;
    int h = measured < screenH - 2 * edge ? measured : screenH - 2 * edge;
    float center = pos[1] + ah / 2.f;
    int y = compact ? pos[1] : int(center - h / 2.f);
    if (y > screenH - h - edge) y = screenH - h - edge;
    if (y < edge) y = edge;
    float pivot = center - y;
    if (pivot > h) pivot = float(h);
    if (pivot <= 0) pivot = 0;
    pos[3] = x > pos[0] ? 0 : w;
    memcpy(pos + 4, &pivot, sizeof(float));
    pos[0] = x;
    pos[1] = y;
    pos[2] = h;
}
} // namespace menu
