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

import com.xilinx.rapidwright.placer.cellplacer.util.Ranges;

/** A symmetric system: a diagonal plus off-diagonals in compressed rows. */
final class SparseSystem {

    static final int GRAIN = 4096;

    int[] rowStart;

    int[] column;

    double[] value;

    double[] diagonal;

    double[] rhs;

    int size() {
        return diagonal.length;
    }

    void multiply(double[] in, double[] out) {
        Ranges.forRange(diagonal.length, GRAIN, i -> {
            double sum = diagonal[i] * in[i];
            for (int e = rowStart[i]; e < rowStart[i + 1]; e++) {
                sum += value[e] * in[column[e]];
            }
            out[i] = sum;
        });
    }
}
