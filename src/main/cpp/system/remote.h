#pragma once
#include <stdint.h>
#include <string.h>
#include "common/text.h"

namespace remote {
// Vendors use ASSIST and VOICE_ASSIST for the same physical button.
// Honour an existing separate voice binding, including its multi-tap window.
inline int mappingKey(int key, bool ownMapping) {
    return key == 231 && !ownMapping ? 219 : key;
}

// Some remotes send both a direct key and the system assist signal. Suppress
// the second path, but preserve distinct taps on the same path.
inline bool assistantTap(int source, int previous, int64_t elapsed) {
    return source >= 1 && source <= 3 && (previous == 0 || elapsed < 0 ||
           elapsed >= (source == previous ? 45 : 300));
}

// Only dismiss a verified Google overlay. On Mi TV a panel can return and
// the audio input can reopen after Back. Wait for a continuous quiet period.
// focus: 0 unknown, 1 application, 2 Google panel, 3 another system window.
inline int assistStep(int focus, int64_t elapsed, int attempts, bool appearedAgain,
                      int64_t quiet, bool recording) {
    if (elapsed < 0 || elapsed >= 3200 || attempts < 0 || attempts > 2 ||
        quiet < 0 || quiet > elapsed || focus < 0 || focus > 2) return -1;
    if (focus == 2 && (attempts == 0 || (attempts == 1 && appearedAgain))) {
        // Back before Google actually opens the audio input may leave it running.
        return recording || elapsed >= 240 ? 1 : 0;
    }
    return attempts > 0 && focus == 1 && quiet >= 500 && !recording ? 2 : 0;
}

// The variable part of a keycode: target accepts the same optional sign
// and ASCII trim as Integer.parseInt(value.trim()). Unusual digits, very
// long inputs and overflows go back to Android without dispatching a key.
inline int64_t targetCode(text::View value) {
    int p = 0, end = value.size;
    while (p < end && value.data[p] <= 32) ++p;
    while (end > p && value.data[end-1] <= 32) --end;
    bool negative = p < end && value.data[p] == '-';
    if (negative || (p < end && value.data[p] == '+')) ++p;
    if (p == end) return INT64_MIN;
    int64_t n = 0;
    for (; p < end; ++p) {
        int digit = value.data[p] - '0';
        if (digit < 0 || digit > 9) return INT64_MIN;
        n = n * 10 + digit;
        if (n > int64_t(INT32_MAX) + negative) return INT64_MIN;
    }
    return negative ? -n : n;
}

// Input is already unique and in saved order. Editing one mapping must
// never move the other keys or move an existing key to the end.
template<class Output>
inline bool writeOrder(Output& out, const int32_t* keys, int count, int code, int edit) {
    bool append = edit > 0;
    for (int i = 0; i < count; ++i) {
        if (keys[i] == code) {
            if (edit < 0) continue;
            append = false;
        }
        if (out.size) out.put(',');
        out.number(keys[i]);
    }
    if (append) {
        if (out.size) out.put(',');
        out.number(code);
    }
    return out.ok();
}

// Resolve a snapshot of the mapper preferences. Never copy action targets.
// Nonempty entries arrive in map order, followed by empty single-tap
// overrides that suppress legacy bindings but do not establish an order.
struct KeyOrder {
    static constexpr int Limit = 512;
    enum { Legacy = 1, Modern = 2, Suppressed = 4, Listed = 8 };
    int32_t codes[Limit];
    uint8_t flags[Limit];
    int count = 0;

    static bool decimal(text::View key, int from, int end, int32_t& code) {
        if (from >= end || end - from > 10 || (end - from > 1 && key.data[from] == '0')) return false;
        int64_t number = 0;
        for (int i = from; i < end; ++i) {
            int digit = key.data[i] - '0';
            if (digit < 0 || digit > 9) return false;
            number = number * 10 + digit;
        }
        if (number > INT32_MAX) return false;
        code = int32_t(number);
        return true;
    }

    int find(int32_t code) const {
        for (int i = 0; i < count; ++i) if (codes[i] == code) return i;
        return count;
    }

    bool add(text::View key, bool empty) {
        if (!key.at(0, "key_")) return false;
        int end = key.until(4, '_');
        int32_t code;
        if (!decimal(key, 4, end, code)) return false;
        bool legacy = end == key.size;
        if (!legacy && (end + 2 != key.size || key.data[end + 1] < '1' || key.data[end + 1] > '3'))
            return false;
        int i = find(code);
        if (empty) {
            if (!legacy && key.data[end + 1] == '1' && i < count) flags[i] |= Suppressed;
            return true;
        }
        if (i == count) {
            if (count >= Limit) return false;
            codes[count] = code;
            flags[count++] = 0;
        }
        flags[i] |= legacy ? Legacy : Modern;
        return true;
    }

    int resolve(text::View order, int32_t* out) {
        int size = 0;
        auto emit = [&](int i) {
            if (i == count || (flags[i] & Listed)) return;
            if ((flags[i] & Modern) || ((flags[i] & Legacy) && !(flags[i] & Suppressed))) {
                out[size++] = codes[i];
                flags[i] |= Listed;
            }
        };
        for (int start = 0; start < order.size; ) {
            int end = order.until(start, ','), last = end;
            while (start < last && order.data[start] <= 32) ++start;
            while (last > start && order.data[last-1] <= 32) --last;
            if (last > start) {
                int32_t code;
                if (!decimal(order, start, last, code)) return -1;
                emit(find(code));
            }
            start = end + 1;
        }
        for (int i = 0; i < count; ++i) emit(i);
        return size;
    }
};

struct Line {
    const uint8_t* data;
    int length;
    template<size_t N>
    bool starts(const char (&token)[N]) const {
        return length >= int(N-1) && !memcmp(data, token, N-1);
    }
    template<size_t N>
    bool ends(const char (&token)[N]) const {
        return length >= int(N-1) && !memcmp(data + length - (N-1), token, N-1);
    }
    template<size_t N>
    bool contains(const char (&token)[N]) const {
        const uint8_t* p = data;
        const uint8_t* end = data + length;
        while (end - p >= int(N-1)) {
            p = static_cast<const uint8_t*>(memchr(p, token[0], size_t(end-p) - (N-2)));
            if (!p) return false;
            if (!memcmp(p, token, N-1)) return true;
            ++p;
        }
        return false;
    }
};

// One getevent connection owns one unfinished line. Lower ten bits of the
// result give its new length. Triples above them encode events in input order.
constexpr int KeyLine = 512, KeyBlock = 4096;
inline int keyCode(Line line) {
    int sign;
    if (line.contains("KEY_VOLUMEUP") || line.contains(" 0073 ")) sign = 0;
    else if (line.contains("KEY_VOLUMEDOWN") || line.contains(" 0072 ")) sign = 4;
    else return 0;
    while (line.length && line.data[line.length-1] <= 32) --line.length;
    if (line.ends("DOWN") || line.ends("00000001")) return sign|1;
    if (line.ends("REPEAT") || line.ends("00000002")) return sign|3;
    if (line.ends("UP") || line.ends("00000000")) return sign|2;
    return 0;
}

// The caller commits the scratch line only after a complete successful scan.
// For non-ASCII packets use Android's original per-packet UTF-8 decoding.
inline int64_t keyEvents(const uint8_t* block, int size, uint8_t* line, int used) {
    if (!block || size < 0 || size > KeyBlock || !line || used < 0 || used > KeyLine) return -1;
    int shift = 10;
    int64_t events = 0;
    for (int i=0; i<size; ++i) {
        uint8_t ch = block[i];
        if (ch >= 128) return -1;
        if (ch != '\n' && ch != '\r') {
            if (used < KeyLine) line[used++] = ch;
        } else if (used) {
            int code = keyCode({line,used});
            if (code) {
                if (shift > 60) return -1;
                events |= int64_t(code)<<shift;
                shift += 3;
            }
            used = 0;
        }
    }
    return events|used;
}

// State is scoped to one binder response. Result slots hold the section or
// key status and up to two [start,end) spans in this block, never pointers.
// A partial line stays in the caller's buffer. -1 means the section is over.
inline int scan(const uint8_t* data, int size, bool eof, bool keys, int32_t* result) {
    result[1] = result[3] = -1;
    result[2] = result[4] = 0;
    int pos = 0;
    while (pos < size) {
        int start = pos;
        while (pos < size && data[pos] != '\n' && data[pos] != '\r') ++pos;
        if (pos == size && !eof) return start;
        Line line{data + start, pos-start};
        if (keys) {
            if (line.contains("KeyDowns:")) {
                result[0] = line.contains("KeyDowns: 0 ") ? 0 : 1;
                if (result[0]) return -1;
            } else if (line.starts("Input Dispatcher State:")) return -1;
        } else if (!result[0]) {
            if (line.contains("volume changes")) result[0] = 1;
        } else if (line.contains("from android/WindowManager")
                && line.contains("adjustSuggestedStreamVolume")) {
            result[1] = result[3];
            result[2] = result[4];
            result[3] = start;
            result[4] = pos;
        } else if (line.starts("Events log:") || line.starts("Audio event log:")) return -1;
        if (pos < size) ++pos;
    }
    return pos;
}

// Read one Binder response. Only the two most recent matching lines survive
// a block boundary. Hand an unsupported block back unconsumed, with the
// section and matches from the preceding blocks intact.
struct Dump {
    static constexpr int Block = 8192, Limit = 512;
    uint8_t data[Block];
    struct Match {
        uint8_t bytes[Limit];
        int length = 0;
    } lines[2];
    int next = 0, prefix = 0;

    template<class Read>
    int read(bool keys, Read input) {
        int section = keys ? -1 : 0;
        int used = 0;
        for (;;) {
            int n = input(data+used,Block-used);
            if (n < 0 || n > Block-used) return -2;
            used += n;
            if (!used) return section;
            int32_t spans[5] = {section};
            int consumed = scan(data,used,n == 0,keys,spans);
            if (!consumed && used == Block) {
                prefix = used;
                return section;
            }
            for (int i=1; i<=3; i+=2) {
                if (spans[i] < 0) continue;
                if (spans[i+1]-spans[i] > Limit) {
                    prefix = used;
                    return section;
                }
                for (int p=spans[i]; p<spans[i+1]; ++p) {
                    if (data[p] >= 128) {
                        prefix = used;
                        return section;
                    }
                }
            }
            for (int i=1; i<=3; i+=2) {
                if (spans[i] < 0) continue;
                Match& match = lines[next];
                match.length = spans[i+1]-spans[i];
                memcpy(match.bytes,data+spans[i],size_t(match.length));
                next ^= 1;
            }
            section = spans[0];
            if (consumed < 0 || !n) return section;
            used -= consumed;
            if (used && consumed) memmove(data,data+consumed,size_t(used));
        }
    }
};

enum Action { Ignore, Down, Up, Hold, Pulse220, Pulse250 };
inline int event(bool standard, bool held, bool single, int direction, int physical) {
    if (!direction) return held ? Up : Ignore;
    if (physical == 1) return standard || !held ? Down : Hold;
    if (physical == -1 && !held && single) return Down;
    if (held) return Up;
    if (standard) return Ignore;
    return physical == 0 ? Pulse220 : Pulse250;
}

// The input watcher has a separate lifetime from the handler timers.
// A release needs two consecutive zero readings on pulsed IR remotes.
enum PollCommand { NoChange, Press, Release, Activity, Boost };
enum PollField { Held, Zeros, FastDir, FastTime, PollFields };
template<class T>
inline int poll(T* s, bool standard, int dir, int physical, bool single, int64_t now, bool keysOnly) {
    if (now < 0 || s[FastTime] < 0 || dir < -1 || dir > 1 ||
            physical < -1 || physical > 1) return -1;
    if (keysOnly) {
        if (!s[Held] || physical < 0) return NoChange;
        if (physical) {
            s[Zeros] = 0;
            return Activity;
        }
        if (!standard && !s[Zeros]) {
            s[Zeros] = 1;
            return NoChange;
        }
        s[Held] = s[Zeros] = 0;
        return Release;
    }
    int action = event(standard, s[Held], single, dir, physical);
    if (action == Down || action == Hold || action == Up) {
        s[Held] = action != Up;
        s[Zeros] = 0;
        return action == Down ? Press : action == Up ? Release : Activity;
    }
    if (action != Pulse220 && action != Pulse250) return NoChange;
    bool fast = s[FastDir] == dir && now - s[FastTime] < (action == Pulse220 ? 220 : 250);
    s[FastDir] = dir;
    s[FastTime] = now;
    return fast ? Boost : NoChange;
}

// Each service owns its own history. The low nine bits of the command are
// the next delay in ms. Only Android touches the handler or audio manager.
enum VolumeSource { Standard = 1, Projector, LongPress, Timer };
enum VolumeCommand { Cancel = 512, Step = 1024 };
enum VolumeField { Direction, Pressed, Active, LastDir, LastDown, Pulse, LastStep, VolumeFields };

template<class T>
inline int volume(T* s, int source, int dir, bool down, bool repeat, int64_t now) {
    if (source < Standard || source > Timer || dir < -1 || dir > 1 || now < 0 ||
        s[Direction] < -1 || s[Direction] > 1 || s[Pressed] < 0 || s[Active] < 0 ||
        s[LastDown] < 0 || s[LastStep] < 0) return -1;
    const bool changed = s[Direction] != dir;
    if (source == Timer) {
        if (!s[Direction]) return 0;
        if (now - s[Pressed] > 4500 && now - s[Active] > 4500) {
            s[Direction] = 0;
            return 0;
        }
        return Step | 85;
    }
    if (source == LongPress) {
        if (!dir) return 0;
        if (!down) {
            s[Direction] = 0;
            return Cancel;
        }
        s[Pressed] = now;
        if (!changed) return 0;
        s[Direction] = dir;
        return Cancel | Step | 85;
    }
    if (source == Standard) {
        if (repeat) return 0;
        if (!down) {
            if (!dir || !changed) s[Direction] = 0;
            return Cancel;
        }
        if (!changed) return 0;
        s[Direction] = dir;
        s[Pressed] = s[Active] = now;
        return Cancel | 320;
    }
    if (!down) {
        if (s[Pressed] > 0) s[Pulse] = now > s[Pressed] ? now - s[Pressed] : 0;
        if (dir && changed) return 0;
        s[Direction] = 0;
        return Cancel;
    }
    s[Active] = now;
    if (changed) s[Pressed] = now;
    const bool burst = s[LastDir] == dir && s[Pulse] < 110 && now - s[LastDown] < 240;
    if (!repeat) {
        s[LastDir] = dir;
        s[LastDown] = now;
    }
    s[Direction] = dir;
    if (repeat || burst) return Cancel | 85 | (now - s[LastStep] >= 70 ? Step : 0);
    return changed ? (Cancel | 280) : 0;
}

// A negative value means keep counting until timeout. Zero means no target.
inline int tap(int mask, int count, bool timeout) {
    int maximum = mask & 4 ? 3 : mask & 2 ? 2 : mask & 1 ? 1 : 0;
    if (!timeout && count < maximum) return -count;
    if (count == 3 && (mask & 4)) return 3;
    if ((count == 2 || count == 3) && (mask & 2)) return 2;
    return mask & 1;
}

// Unlike ordinary remapped keys, an unmatched Back gesture must still navigate.
enum BackResult { NormalBack = 4, HeldBack = 5 };
inline int backTap(int mask, int count, bool timeout, bool held) {
    if (mask <= 0 || mask > 7 || count < 1 || count > 3) return 0;
    if (held) return HeldBack;
    int selected = tap(mask, count, timeout);
    return selected == 0 ? NormalBack : selected;
}
} // namespace remote
