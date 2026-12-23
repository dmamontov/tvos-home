#pragma once
#include <stdint.h>

namespace tiles {
// Priority is shared by multiple sessions of the same app and by folder members.
enum Indicator { Off, Resident, Working, Paused, Playing, Disconnected };

// Reconcile the two independent subscriptions once on Home entry. A group
// that was switched off still needs one pass to clear existing tiles.
enum SignalPlan { Apps = 1, Hdmi = 2, RefreshApps = 4, RefreshHdmi = 8 };
inline int signals(int previous, bool apps, bool hdmiEnabled) {
    int next = (apps ? Apps : 0) | (hdmiEnabled ? Hdmi : 0);
    const int changed = next ^ previous;
    if (changed & Apps) next |= RefreshApps;
    if (changed & Hdmi) next |= RefreshHdmi;
    return next;
}

// Android TvInputManager reports connection state, not whether a game or
// a video is playing. Unknown sources must not acquire an "online" badge.
inline int hdmi(int state) {
    switch (state) {
        case 0: return Playing;
        case 1: return Paused;
        case 2: return Disconnected;
        default: return Off;
    }
}

// Android PlaybackState and RunningAppProcessInfo.importance. A session may
// outlive playback. No session (-1) differs from an idle session (STATE_NONE).
inline int indicator(int importance, int playback) {
    switch (playback) {
        case 3: case 4: case 5: return Playing; // play, fast-forward, rewind
        case 2: return Paused;
        case 6: case 8: case 9: case 10: case 11: return Working; // buffering, connecting, skipping
    }
    if (importance > 0 && importance < 400) return Working;
    if (playback >= 0 || (importance >= 400 && importance < 1000)) return Resident;
    return Off;
}

// Nonnegative values refer to the current Home list, -1 to the new folder,
// -(index+2) to a child. Never rewrite a partial layout on invalid input.
constexpr int Max = 512;
enum Edit { Join, Extract, Dissolve };
inline int layout(int32_t* out, int op, int size, int anchor, int item, int children) {
    if (size < 1 || size > Max || anchor < 0 || anchor >= size ||
        children < 0 || children > Max || children == 1) return 0;
    if (op == Join) {
        if (item < 0 || item >= size || anchor == item || children == Max) return 0;
    } else if ((op != Extract && op != Dissolve) || children < 2 ||
               (op == Extract && (item < 0 || item >= children))) return 0;
    int p = 0;
    for (int i = 0; i < size; ++i) {
        if (i != anchor) {
            if (op != Join || i != item) out[p++] = i;
        } else if (op == Join) out[p++] = -1;
        else if (op == Extract) {
            out[p++] = children == 2 ? -2 - (1 - item) : -1;
            out[p++] = -2 - item;
        } else for (int j = 0; j < children; ++j) out[p++] = -2 - j;
    }
    return p;
}

// Limit the folder grid to two rows. Only the visible page owns Android views.
inline int next(int i, int n, int key) {
    if (i < 0 || i >= n || n > Max) return i;
    if (key == 21 && i > 0) return i - 1;
    if (key == 22 && i + 1 < n) return i + 1;
    if (key == 19 && i >= 4) return i - 4;
    if (key == 20 && (i / 4 + 1) * 4 < n) return i + 4 < n ? i + 4 : n - 1;
    return i;
}

// Android 9 "activity oom" rows contain a PID:name/user token. Only take
// live Proc rows, never associations, component names or historic records.
// Compact names in place so the diagnostic text does not escape the reader.
inline int extract(int8_t* data, int size, int user) {
    int out = 0;
    for (int start = 0; start < size;) {
        int end = start;
        while (end < size && data[end] != 10) ++end;
        int a = start;
        start = end + 1;
        while (a < end && data[a] == ' ') ++a;
        if (end-a < 10 || data[a] != 'P' || data[a+1] != 'r' || data[a+2] != 'o' ||
                data[a+3] != 'c' || data[a+4] != ' ' || data[a+5] != '#') continue;
        for (int i = a+6; i < end; ++i) {
            if (data[i-1] != ' ' || data[i] < '1' || data[i] > '9') continue;
            int p = i;
            while (p < end && data[p] >= '0' && data[p] <= '9') ++p;
            if (p >= end || data[p++] != ':') continue;
            int name = p;
            while (p < end && data[p] > ' ' && data[p] != '/') ++p;
            int slash = p;
            if (slash == name || end-p < 4 || data[p] != '/' || data[p+1] != 'u') continue;
            p += 2;
            int uid = 0, first = p;
            while (p < end && data[p] >= '0' && data[p] <= '9' && uid < 100000)
                uid = uid*10 + data[p++] - '0';
            if (first == p || uid != user || p == end || (data[p] != 'a' && data[p] != 's')) continue;
            for (int j=name; j<slash; ++j) data[out++] = data[j];
            data[out++] = 10;
            break;
        }
    }
    return out;
}

// Match exact application names and their private ":service" processes.
// ps headings, similar prefixes and dotted subpackages are not matches.
inline bool running(const uint16_t* list, int size, const uint16_t* name, int len) {
    if (len <= 0 || len > size) return false;
    for (int pos = 0; pos < size;) {
        while (pos < size && list[pos] <= 32) ++pos;
        int start = pos;
        while (pos < size && list[pos] > 32 && list[pos] != ':') ++pos;
        if (pos - start == len) {
            int i = 0;
            while (i < len && list[start+i] == name[i]) ++i;
            if (i == len) return true;
        }
        while (pos < size && list[pos] != 10 && list[pos] != 13) ++pos;
    }
    return false;
}

// The Android window expands from the real tile. Its return uses that same
// anchor, with the expanded face covering the whole viewport at t=0.
inline void frame(float* out, float t, float left, float top, float w, float h,
                  float width, float height) {
    if (!(t >= 0)) t = 0;
    if (t > 1) t = 1;
    float r = 1 - t;
    float v = r*r*r;
    out[0] = left * (1-v);
    out[1] = top * (1-v);
    out[2] = w + (width-w) * v;
    out[3] = h + (height-h) * v;
    out[4] = t < .50f ? .80f + .40f*t : 2*r;
    out[5] = (1-v) * h;
}
} // namespace tiles
