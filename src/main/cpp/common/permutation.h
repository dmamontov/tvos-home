#pragma once
#include <stdint.h>

// Reproduce java.util.Random and Collections.shuffle for one or more
// consecutive permutations. The state is scoped to a single request.
class Permutation {
    static constexpr uint64_t multiplier = 0x5deece66dULL, mask = (1ULL << 48) - 1;
    uint64_t state;
    uint64_t draw() {
        state = (state * multiplier + 11) & mask;
        return state >> 17;
    }

public:
    explicit Permutation(uint64_t seed) : state((seed ^ multiplier) & mask) {}

    void shuffle(int32_t* order, int n) {
        for (int i = n; i > 1; --i) {
            uint64_t bits = draw();
            int j;
            if (!(i & (i - 1))) j = int((i * bits) >> 31);
            else {
                while (bits - bits % i + (i - 1) > INT32_MAX) bits = draw();
                j = int(bits % i);
            }
            int32_t tmp = order[i-1];
            order[i-1] = order[j];
            order[j] = tmp;
        }
    }
};
