#pragma once
#include "home/layout.h"
#include "common/text.h"

namespace policy {
// Android Bluetooth Class of Device values. Only accept output devices.
inline int audioKind(int device, bool sink, bool source, bool renders) {
    if (source && !sink) return -1;
    switch (device) {
        case 0x404: case 0x408: case 0x418: return 0;
        case 0x414: case 0x41c: case 0x420: case 0x428: return 1;
        case 0x400: return sink || renders ? 1 : -1;
        case -1: case 0: case 0x1f00: return sink ? 1 : -1;
        default: return -1;
    }
}

// In AudioDevices.Action order. Forget completes only after bonding ends.
enum Action { Pair, Connect, Disconnect, Forget, Wait, Done, Failed };
inline Action audioAction(bool connect, bool paired, bool bonding, int state, int sent) {
    if (sent == Forget) return paired || bonding ? Wait : Done;
    if (state == 2) return connect ? Done : sent == Disconnect ? Wait : Disconnect;
    if (state == 1 || state == 3) return Wait;
    if (!connect) return state == 0 ? Done : Wait;
    if (bonding) return Wait;
    if (!paired) return sent == Pair ? Wait : sent == -1 ? Pair : Failed;
    return state < 0 || sent == Connect ? Wait : Connect;
}

// One immutable Bluetooth scan on the Android worker. Only numeric flags
// cross JNI. Addresses, device objects and user actions stay on Android.
namespace audio {
constexpr int Limit = 512;
enum Status { Available, Paired, Saved, Pairing, Connecting, Connected, Disconnecting,
    PairFailed, ConnectFailed, DisconnectFailed, Restricted, Forgetting, ForgetFailed, ForgetUnavailable };
enum Flag { Bonded = 8, Target = 32, Removing = 64, WantConnected = 128 };
inline int group(int flags) { return (flags & 7) == 2 ? 0 : (flags & Bonded) ? 1 : 2; }

inline int status(int flags, bool& recovered) {
    const int state = flags & 7;
    const bool paired = flags & Bonded, connect = flags & WantConnected;
    if (flags & Target) {
        if (flags & Removing) return Forgetting;
        if (!paired) return Pairing;
        return connect ? Connecting : Disconnecting;
    }
    if (state == 1) return Connecting;
    if (state == 3) return Disconnecting;
    int failure = (flags >> 8) - 1;
    if (failure >= 0) {
        if (failure == ForgetFailed || failure == ForgetUnavailable) {
            if (paired) return failure;
        } else if ((state == 2) != connect) return failure;
        recovered = true;
    }
    if (state == 2) return Connected;
    if (paired && state == 4) return Paired; // Awaiting the A2DP proxy.
    return paired ? Saved : Available;
}

// Stable group order. Upper bits of a result identify the source device.
inline int order(const int32_t* flags, int n, int32_t* rows) {
    if (n < 0 || n > Limit) return -1;
    int next[3]{};
    for (int i = 0; i < n; ++i) {
        if (flags[i] < 0 || (flags[i] >> 8) > ForgetUnavailable + 1) return -1;
        ++next[group(flags[i])];
    }
    next[2] = next[0] + next[1];
    next[1] = next[0];
    next[0] = 0;
    bool recovered = false;
    for (int i = 0; i < n; ++i)
        rows[next[group(flags[i])]++] = (i << 8) | status(flags[i], recovered);
    return recovered ? 1 : 0;
}
} // namespace audio

// Stable upper bound in a short, already ordered list. More recent engagement
// wins in the first two groups. Later groups prefer larger weights and lower IDs.
template<typename T>
inline int rank(const T* rows, int size, int bucket, int64_t metric, int64_t id) {
    int lo = 0, hi = size;
    while (lo < hi) {
        int mid = (lo + hi) / 2;
        const T* other = rows + mid * 3;
        bool before = bucket != other[0] ? bucket < other[0]
                    : metric != other[1] ? metric > other[1]
                    : bucket < 2 ? id > other[2] : id < other[2];
        if (before) hi = mid;
        else lo = mid + 1;
    }
    return lo;
}

// A probe does not mutate the shortlist. A row must have a usable title
// before the caller can evict another program. The low bits hold its group.
template<typename T>
inline int programSlot(const T* rows, int count, int limit, int source, int64_t pos, int64_t duration,
                       int64_t metric, int64_t id) {
    if (duration > 0 && double(pos) > double(duration) * .97) return -1;
    int bucket = !source ? 0 : pos > 0 ? 1 : source;
    int index = rank(rows, count, bucket, metric, id);
    return index < limit ? index * 4 + bucket : -1;
}

inline int64_t presentation(int64_t stepUs, int64_t now, int64_t ready, int64_t target,
                            int64_t ptsUs, int64_t newestUs) {
    if (stepUs <= 0 || stepUs > 100000) return now;
    // Do not stretch a burst after an underrun, or add delay when the
    // decoder already holds more than 100 ms of compressed input.
    bool burst = int64_t(uint64_t(now) - uint64_t(ready)) < stepUs * 500;
    bool behind = newestUs > ptsUs && uint64_t(newestUs) - uint64_t(ptsUs) > 100000;
    if (burst || behind) return now > target ? now : target;
    int64_t phase = int64_t(uint64_t(target) - 1000000);
    if (phase > ready) ready = phase;
    // Match the two's-complement long arithmetic of the decoder callback.
    int64_t paced = int64_t(uint64_t(ready) + uint64_t(stepUs) * 1000);
    int64_t limit = int64_t(uint64_t(now) + 3000000);
    if (paced > limit) paced = limit;
    if (paced < target) paced = target;
    return paced > now ? paced : now;
}

inline double apparent(double t, double rh, double wind) {
    double pressure = rh / 100 * 6.105 * exp(17.27 * t / (237.7 + t));
    return t + .33 * pressure - .70 * wind - 4.;
}

inline int wwo(int code) {
    switch (code) {
        case 113: return 0;
        case 116: return 2;
        case 143: case 248: case 260: return 45;
        case 176: case 263: case 266: case 293: case 296: case 353: return 61;
        case 299: case 302: case 356: return 63;
        case 305: case 308: case 359: return 65;
        case 179: case 227: case 323: case 326: case 368: return 71;
        case 329: case 332: case 335: case 371: return 73;
        case 230: case 338: case 392: case 395: return 75;
        case 182: case 185: case 281: case 284: case 311: case 314: case 317: case 320:
        case 350: case 362: case 365: case 374: case 377: return 66;
        case 200: case 386: case 389: return 95;
        default: return 3;
    }
}

// Strip the same suffixes in the same order as MET's Java adapter.
inline int met(text::View input) {
    if (input.size > 128) return -1;
    char symbol[129];
    for (int i = 0; i < input.size; ++i) {
        if (!input.data[i] || input.data[i] > 127) return -1;
        symbol[i] = char(input.data[i]);
    }
    symbol[input.size] = 0;
    const char* suffixes[] = {"_day", "_night", "_polartwilight"};
    for (auto suffix : suffixes) {
        char* dst = symbol;
        size_t n = strlen(suffix);
        for (const char* p = symbol; *p; ) {
            if (strncmp(p, suffix, n) == 0) p += n;
            else *dst++ = *p++;
        }
        *dst = 0;
    }
    bool heavy = !strncmp(symbol, "heavy", 5), light = !strncmp(symbol, "light", 5);
    if (strstr(symbol, "thunder")) return 95;
    if (strstr(symbol, "snow")) return heavy ? 75 : light ? 71 : 73;
    if (strstr(symbol, "sleet")) return 66;
    if (strstr(symbol, "rain")) {
        if (strstr(symbol, "showers")) return heavy ? 82 : 80;
        return heavy ? 65 : light ? 61 : 63;
    }
    if (!strcmp(symbol, "clearsky")) return 0;
    if (!strcmp(symbol, "fair")) return 1;
    if (!strcmp(symbol, "partlycloudy")) return 2;
    return !strcmp(symbol, "fog") ? 45 : 3;
}

inline uint32_t temperature(int temp, bool fahrenheit) {
    constexpr int stops[] = {-24,-12,0,9,16,22,28,35};
    constexpr uint32_t colors[] = {0xff918aff,0xff528eff,0xff57cbff,0xff50dccd,
                                   0xff96e477,0xfff9da56,0xffffa337,0xffff634c};
    float c = fahrenheit ? int32_t(uint32_t(temp) - 32) * 5.f / 9 : float(temp);
    if (c <= stops[0]) return colors[0];
    for (int i = 1; i < 8; ++i) {
        if (c > stops[i]) continue;
        float mix = (c - stops[i - 1]) / (stops[i] - stops[i - 1]);
        uint32_t rgb = 0xff000000;
        for (int shift = 0; shift <= 16; shift += 8) {
            int a = (colors[i - 1] >> shift) & 255, b = (colors[i] >> shift) & 255;
            rgb |= layout::rounded(a + mix * (b - a)) << shift;
        }
        return rgb;
    }
    return colors[7];
}
} // namespace policy
