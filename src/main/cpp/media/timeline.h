#pragma once
#include <stdint.h>
#include <string.h>

namespace timeline {
enum Operation { Begin = 1, Publish, Remove, Expire, Clear };
constexpr int Limit = 12, First = 3, Length = First + Limit;

// [count, generation, pending, deadlines...]. Reading a frame never renews it.
// Only the latest capture may publish, even after a close or a screen-off event.
template<class T>
inline int change(T* state, int op, int index, int64_t request, int64_t now, int64_t ttl) {
    if (op < Begin || op > Clear || state[0] < 0 || state[0] > Limit) return -1;
    int n = int(state[0]), start = 0, drop = 0;
    auto* times = state + First;
    if (op == Begin || op == Remove) {
        if (index >= n || index < -1) return -1;
        if (op == Begin) {
            state[1] = T(uint64_t(state[1]) + 1);
            state[2] = 1;
        } else if (request) state[2] = 0;
        if (index >= 0) { start = index; drop = 1; }
    } else if (op == Clear) {
        state[2] = 0;
        drop = n;
    } else {
        if (op == Publish && (!state[2] || state[1] != request)) return -1;
        while (drop < n && times[drop] <= now) ++drop;
        if (op == Publish && n - drop == Limit) ++drop;
    }
    if (drop) {
        memmove(times + start, times + start + drop, (n - start - drop) * sizeof(T));
        n -= drop;
        memset(times + n, 0, drop * sizeof(T));
    }
    if (op == Publish) {
        times[n++] = T(uint64_t(now) + uint64_t(ttl));
        state[2] = 0;
    }
    state[0] = n;
    return drop;
}
} // namespace timeline
