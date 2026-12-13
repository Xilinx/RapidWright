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

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

import com.xilinx.rapidwright.placer.cellplacer.global.GlobalPlaceData.Box;
import com.xilinx.rapidwright.placer.cellplacer.global.GlobalPlaceData.Row;
import com.xilinx.rapidwright.placer.cellplacer.util.ParallelSort;

/** The rows of a cell group with the obstacles cut out of them. */
final class PlacementRows {

    private static final Comparator<double[]> BY_PAIR = (a, b) -> {
        if (a[0] != b[0]) {
            return a[0] < b[0] ? -1 : 1;
        }
        return a[1] < b[1] ? -1 : a[1] > b[1] ? 1 : 0;
    };

    final List<Row> rows = new ArrayList<>();

    PlacementRows(List<Row> raw, List<Box> obstacles) {
        List<Row> sorted = new ArrayList<>(raw);
        sorted.sort(Comparator.comparingDouble(r -> r.y));
        for (Row row : sorted) {
            List<double[]> cuts = new ArrayList<>();
            for (Box o : obstacles) {
                if (o.yh > row.y && o.yl < row.y + row.height) {
                    cuts.add(new double[] {o.xl, o.xh});
                }
            }
            cuts.sort(BY_PAIR);
            List<double[]> spans = new ArrayList<>(row.spans);
            spans.sort(BY_PAIR);
            List<double[]> open = new ArrayList<>();
            for (double[] span : spans) {
                double a = span[0];
                for (double[] cut : cuts) {
                    if (cut[1] <= a || cut[0] >= span[1]) {
                        continue;
                    }
                    if (cut[0] > a) {
                        open.add(new double[] {a, cut[0]});
                    }
                    a = Math.max(a, cut[1]);
                }
                if (span[1] > a) {
                    open.add(new double[] {a, span[1]});
                }
            }
            rows.add(new Row(row.y, row.height, row.sitePitch, open));
        }
    }

    private int firstRowAbove(double y) {
        int low = 0;
        int high = rows.size();
        while (low < high) {
            int mid = (low + high) >>> 1;
            if (y < rows.get(mid).y + rows.get(mid).height) {
                high = mid;
            } else {
                low = mid + 1;
            }
        }
        return low;
    }

    /** Index of the first of the sorted, disjoint spans that ends after x. */
    private static int firstSpanEndingAfter(List<double[]> spans, double x) {
        int low = 0;
        int high = spans.size();
        while (low < high) {
            int mid = (low + high) >>> 1;
            if (spans.get(mid)[1] > x) {
                high = mid;
            } else {
                low = mid + 1;
            }
        }
        return low;
    }

    /**
     * @param vertical True for the profile along x (cut lines are vertical)
     */
    CumulativeArea getProfile(Box b, boolean vertical) {
        int first = firstRowAbove(b.yl);
        double lo = vertical ? b.xl : b.yl;
        double hi = vertical ? b.xh : b.yh;
        CumulativeArea out = new CumulativeArea(lo);
        if (vertical) {
            int count = 0;
            for (int i = first; i < rows.size() && rows.get(i).y < b.yh; i++) {
                List<double[]> spans = rows.get(i).spans;
                for (int k = firstSpanEndingAfter(spans, lo);
                        k < spans.size() && spans.get(k)[0] < hi; k++) {
                    count += 2;
                }
            }
            double[] at = new double[count];
            double[] change = new double[count];
            int n = 0;
            for (int i = first; i < rows.size() && rows.get(i).y < b.yh; i++) {
                Row r = rows.get(i);
                double h = Math.min(b.yh, r.y + r.height) - Math.max(b.yl, r.y);
                for (int k = firstSpanEndingAfter(r.spans, lo);
                        k < r.spans.size() && r.spans.get(k)[0] < hi; k++) {
                    double a = Math.max(r.spans.get(k)[0], lo);
                    double z = Math.min(r.spans.get(k)[1], hi);
                    if (h > 0.0 && z > a) {
                        at[n] = a;
                        change[n++] = h;
                        at[n] = z;
                        change[n++] = -h;
                    }
                }
            }
            ParallelSort.pairs(at, change, 0, n);
            double height = 0.0;
            for (int i = 0; i < n; i++) {
                out.extend(at[i], height * (at[i] - out.lastEdge()));
                height += change[i];
            }
        } else {
            for (int i = first; i < rows.size() && rows.get(i).y < b.yh; i++) {
                Row r = rows.get(i);
                double a = Math.max(lo, r.y);
                double z = Math.min(hi, r.y + r.height);
                if (z > a) {
                    double length = 0.0;
                    for (int k = firstSpanEndingAfter(r.spans, b.xl);
                            k < r.spans.size() && r.spans.get(k)[0] < b.xh; k++) {
                        length += Math.max(0.0, Math.min(b.xh, r.spans.get(k)[1])
                                - Math.max(b.xl, r.spans.get(k)[0]));
                    }
                    out.extend(a, 0.0);
                    out.extend(z, length * (z - a));
                }
            }
        }
        out.extend(hi, 0.0);
        out.close(hi);
        return out;
    }
}
