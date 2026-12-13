/*
 *
 * Copyright (c) 2026, Advanced Micro Devices, Inc.
 * All rights reserved.
 *
 * Author: Coherent Ho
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

import java.util.Arrays;

/** Cumulative placeable area along one axis of a box, piecewise linear. */
final class CumulativeArea {

    private double[] edges = new double[16];

    private double[] prefix = new double[16];

    private int size;

    CumulativeArea(double start) {
        edges[0] = start;
        size = 1;
    }

    /** Appends a segment up to "to" holding the given area. */
    void extend(double to, double area) {
        if (to > edges[size - 1]) {
            append(to, prefix[size - 1] + area);
        }
    }

    double lastEdge() {
        return edges[size - 1];
    }

    /** Ensures there is at least one segment. */
    void close(double end) {
        if (size == 1) {
            append(end, 0.0);
        }
    }

    private void append(double edge, double total) {
        if (size == edges.length) {
            edges = Arrays.copyOf(edges, size * 2);
            prefix = Arrays.copyOf(prefix, size * 2);
        }
        edges[size] = edge;
        prefix[size++] = total;
    }

    double getTotal() {
        return prefix[size - 1];
    }

    double getBefore(double c) {
        if (c <= edges[0]) {
            return 0.0;
        }
        if (c >= edges[size - 1]) {
            return getTotal();
        }
        int low = 0;
        int high = size;
        while (low < high) {
            int mid = (low + high) >>> 1;
            if (edges[mid] <= c) {
                low = mid + 1;
            } else {
                high = mid;
            }
        }
        int k = low - 1;
        double f = (c - edges[k]) / (edges[k + 1] - edges[k]);
        return prefix[k] + f * (prefix[k + 1] - prefix[k]);
    }

    double getBetween(double a, double b) {
        return getBefore(b) - getBefore(a);
    }

    double getCoordinateAt(double target) {
        if (target <= 0.0) {
            return edges[0];
        }
        if (target >= getTotal()) {
            return edges[size - 1];
        }
        int low = 0;
        int high = size;
        while (low < high) {
            int mid = (low + high) >>> 1;
            if (prefix[mid] < target) {
                low = mid + 1;
            } else {
                high = mid;
            }
        }
        int k = low;
        double step = prefix[k] - prefix[k - 1];
        double f = step > 0.0 ? (target - prefix[k - 1]) / step : 1.0;
        return edges[k - 1] + f * (edges[k] - edges[k - 1]);
    }
}
