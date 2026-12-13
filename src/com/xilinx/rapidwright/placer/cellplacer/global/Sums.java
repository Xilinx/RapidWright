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

import java.util.function.IntToDoubleFunction;

import com.xilinx.rapidwright.placer.cellplacer.util.Ranges;

/** Summation in fixed size chunks, so results match KTPlace to the last bit. */
final class Sums {

    private static final int GRAIN = 4096;

    private Sums() {
    }

    static double sum(int n, IntToDoubleFunction term) {
        double[] partial = new double[(n + GRAIN - 1) / GRAIN];
        Ranges.forRange(partial.length, 1, c -> {
            double sum = 0.0;
            for (int i = c * GRAIN; i < Math.min(n, (c + 1) * GRAIN); i++) {
                sum += term.applyAsDouble(i);
            }
            partial[c] = sum;
        });
        double total = 0.0;
        for (double value : partial) {
            total += value;
        }
        return total;
    }

    static double dot(double[] a, double[] b) {
        return sum(a.length, i -> a[i] * b[i]);
    }
}
