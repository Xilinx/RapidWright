/*
 *
 * Copyright (c) 2026, Advanced Micro Devices, Inc.
 * All rights reserved.
 *
 * This file is part of RapidWright.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 *
 */

package com.xilinx.rapidwright.placer.cellplacer.global;

/** The 64 bit Mersenne Twister, matching C++ std::mt19937_64. */
final class Mt19937 {

    private static final int N = 312;

    private static final int M = 156;

    private final long[] state = new long[N];

    private int index = N;

    Mt19937(long seed) {
        state[0] = seed;
        for (int i = 1; i < N; i++) {
            state[i] = 6364136223846793005L * (state[i - 1] ^ (state[i - 1] >>> 62)) + i;
        }
    }

    long next() {
        if (index == N) {
            for (int i = 0; i < N; i++) {
                long x = (state[i] & 0xFFFFFFFF80000000L) | (state[(i + 1) % N] & 0x7FFFFFFFL);
                long mixed = state[(i + M) % N] ^ (x >>> 1);
                state[i] = (x & 1) == 0 ? mixed : mixed ^ 0xB5026F5AA96619E9L;
            }
            index = 0;
        }
        long y = state[index++];
        y ^= (y >>> 29) & 0x5555555555555555L;
        y ^= (y << 17) & 0x71D67FFFEDA60000L;
        y ^= (y << 37) & 0xFFF7EEE000000000L;
        return y ^ (y >>> 43);
    }

    /** Uniform in [0, 1). */
    double nextUnit() {
        return (next() >>> 11) * 0x1.0p-53;
    }
}
