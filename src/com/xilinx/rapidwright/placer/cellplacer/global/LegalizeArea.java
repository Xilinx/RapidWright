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
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;

import com.xilinx.rapidwright.placer.cellplacer.global.GlobalPlaceData.Box;
import com.xilinx.rapidwright.placer.cellplacer.global.GlobalPlaceData.Row;
import com.xilinx.rapidwright.placer.cellplacer.util.ParallelUtils.ParallelSort;

/**
 * Where look-ahead legalization may put cells: the bins that
 * measure density, the rows of free slices and the free area along them.
 */
public final class LegalizeArea {

    private LegalizeArea() {
    }

    /** The density grid over the die, with the placeable area of every bin. */
    static final class BinGrid {

        final double originX;

        final double originY;

        final double dx;

        final double dy;

        final int nx;

        final int ny;

        final double[] available;

        BinGrid(Box die, int perAxis) {
            originX = die.xl;
            originY = die.yl;
            nx = perAxis;
            ny = perAxis;
            dx = Math.max(die.xh - die.xl, 1e-9) / perAxis;
            dy = Math.max(die.yh - die.yl, 1e-9) / perAxis;
            available = new double[nx * ny];
        }

        int size() {
            return nx * ny;
        }

        int at(int ix, int iy) {
            return iy * nx + ix;
        }

        private static int clampIndex(double f, int n) {
            return (int) Math.max(0.0, Math.min(f, n - 1e-9));
        }

        int getColumn(double x) {
            return clampIndex((x - originX) / dx, nx);
        }

        int getRow(double y) {
            return clampIndex((y - originY) / dy, ny);
        }

        int getBin(double x, double y) {
            return at(getColumn(x), getRow(y));
        }

        private double columnEdge(int t) {
            return originX + t * dx;
        }

        private double rowEdge(int t) {
            return originY + t * dy;
        }

        Box getBox(BinRegion r) {
            return new Box(columnEdge(r.x0), rowEdge(r.y0),
                    columnEdge(r.x1 + 1), rowEdge(r.y1 + 1));
        }

        double sum(double[] field, BinRegion r) {
            double total = 0.0;
            for (int iy = r.y0; iy <= r.y1; iy++) {
                for (int ix = r.x0; ix <= r.x1; ix++) {
                    total += field[at(ix, iy)];
                }
            }
            return total;
        }

        /** Adds the overlap of a rectangle with each bin to the available area. */
        void deposit(Box b) {
            if (!(b.xh > b.xl) || !(b.yh > b.yl)) {
                return;
            }
            for (int iy = getRow(b.yl); iy <= getRow(b.yh); iy++) {
                double oy = Math.min(b.yh, rowEdge(iy + 1)) - Math.max(b.yl, rowEdge(iy));
                for (int ix = getColumn(b.xl); ix <= getColumn(b.xh); ix++) {
                    double ox = Math.min(b.xh, columnEdge(ix + 1)) - Math.max(b.xl, columnEdge(ix));
                    if (ox > 0.0 && oy > 0.0) {
                        available[at(ix, iy)] += ox * oy;
                    }
                }
            }
        }

        /** An inclusive rectangle of bins. */
        static final class BinRegion {

            final int x0;

            final int x1;

            final int y0;

            final int y1;

            BinRegion(int x0, int x1, int y0, int y1) {
                this.x0 = x0;
                this.x1 = x1;
                this.y0 = y0;
                this.y1 = y1;
            }

            int getNumBins() {
                return (x1 - x0 + 1) * (y1 - y0 + 1);
            }

            boolean touches(BinRegion other) {
                return x0 <= other.x1 && other.x0 <= x1 && y0 <= other.y1 && other.y0 <= y1;
            }
        }
    }

    /** The rows of a cell group with the obstacles cut out of them. */
    static final class PlaceRows {

        private static final Comparator<double[]> BY_PAIR = (a, b) -> {
            if (a[0] != b[0]) {
                return a[0] < b[0] ? -1 : 1;
            }
            return a[1] < b[1] ? -1 : a[1] > b[1] ? 1 : 0;
        };

        final List<Row> rows = new ArrayList<>();

        PlaceRows(List<Row> raw, List<Box> obstacles) {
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

    /** Cumulative placeable area along one axis of a box, piecewise linear. */
    static final class CumulativeArea {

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
}
