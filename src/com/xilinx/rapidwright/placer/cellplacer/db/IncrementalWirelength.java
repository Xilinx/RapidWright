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

package com.xilinx.rapidwright.placer.cellplacer.db;

import java.util.Arrays;

/**
 * Half-perimeter wirelength under single cell moves. Each net caches its
 * bounding box and how many pins lie on each side, so that a net is only
 * rescanned when a move takes away the sole pin of a side.
 */
public final class IncrementalWirelength {

    private static final int XL = 0;

    private static final int XH = 1;

    private static final int YL = 2;

    private static final int YH = 3;

    private final PlacementNetlist problem;

    private final double[] x;

    private final double[] y;

    private final double[][] side;

    private final int[][] count;

    private final int[][] netsOfVertex;

    public IncrementalWirelength(PlacementNetlist problem, double[] x, double[] y) {
        this.problem = problem;
        this.x = x;
        this.y = y;
        side = new double[problem.getNumNets()][4];
        count = new int[problem.getNumNets()][4];
        int[] degree = new int[problem.getNumVertices()];
        for (int e = 0; e < problem.getNumNets(); e++) {
            for (int v : problem.getNet(e)) {
                degree[v]++;
            }
        }
        netsOfVertex = new int[degree.length][];
        for (int v = 0; v < degree.length; v++) {
            netsOfVertex[v] = new int[degree[v]];
        }
        for (int e = problem.getNumNets() - 1; e >= 0; e--) {
            for (int v : problem.getNet(e)) {
                netsOfVertex[v][--degree[v]] = e;
            }
            scan(e);
        }
    }

    /** @return The nets of a vertex, ascending. Callers must not modify it. */
    public int[] getNets(int v) {
        return netsOfVertex[v];
    }

    public double getX(int v) {
        return x[v];
    }

    public double getY(int v) {
        return y[v];
    }

    private void scan(int e) {
        double[] box = side[e];
        box[XL] = Double.POSITIVE_INFINITY;
        box[XH] = Double.NEGATIVE_INFINITY;
        box[YL] = Double.POSITIVE_INFINITY;
        box[YH] = Double.NEGATIVE_INFINITY;
        for (int v : problem.getNet(e)) {
            include(e, x[v], y[v]);
        }
    }

    private void include(int e, double px, double py) {
        include(e, XL, px, px < side[e][XL]);
        include(e, XH, px, px > side[e][XH]);
        include(e, YL, py, py < side[e][YL]);
        include(e, YH, py, py > side[e][YH]);
    }

    private void include(int e, int s, double value, boolean beyond) {
        if (beyond) {
            side[e][s] = value;
            count[e][s] = 1;
        } else if (side[e][s] == value) {
            count[e][s]++;
        }
    }

    /** Box of net e without vertex v, as {xl, xh, yl, yh}. */
    private void boxWithout(int e, int v, double[] box) {
        double[] cached = side[e];
        boolean sole = x[v] == cached[XL] && count[e][XL] == 1
                || x[v] == cached[XH] && count[e][XH] == 1
                || y[v] == cached[YL] && count[e][YL] == 1
                || y[v] == cached[YH] && count[e][YH] == 1;
        if (!sole) {
            System.arraycopy(cached, 0, box, 0, 4);
            return;
        }
        box[XL] = Double.POSITIVE_INFINITY;
        box[XH] = Double.NEGATIVE_INFINITY;
        box[YL] = Double.POSITIVE_INFINITY;
        box[YH] = Double.NEGATIVE_INFINITY;
        for (int u : problem.getNet(e)) {
            if (u != v) {
                box[XL] = Math.min(box[XL], x[u]);
                box[XH] = Math.max(box[XH], x[u]);
                box[YL] = Math.min(box[YL], y[u]);
                box[YH] = Math.max(box[YH], y[u]);
            }
        }
    }

    /** Change in length of net e if its vertex v moved to (px, py). */
    private double netDelta(int e, int v, double px, double py, double[] box) {
        boxWithout(e, v, box);
        double after = Math.max(box[XH], px) - Math.min(box[XL], px)
                + Math.max(box[YH], py) - Math.min(box[YL], py);
        double[] now = side[e];
        return after - (now[XH] - now[XL] + now[YH] - now[YL]);
    }

    /** Change in wirelength if v moved to (px, py). */
    public double moveDelta(int v, double px, double py) {
        double[] box = new double[4];
        double delta = 0;
        for (int e : netsOfVertex[v]) {
            delta += netDelta(e, v, px, py, box);
        }
        return delta;
    }

    /** Change in wirelength if two vertices exchanged their positions. */
    public double swapDelta(int a, int b) {
        return swapHalf(a, b) + swapHalf(b, a);
    }

    /** Nets holding both vertices keep their shape and are skipped. */
    private double swapHalf(int v, int partner) {
        double[] box = new double[4];
        int[] other = netsOfVertex[partner];
        double delta = 0;
        int j = 0;
        for (int e : netsOfVertex[v]) {
            while (j < other.length && other[j] < e) {
                j++;
            }
            if (j == other.length || other[j] != e) {
                delta += netDelta(e, v, x[partner], y[partner], box);
            }
        }
        return delta;
    }

    public void move(int v, double px, double py) {
        if (x[v] == px && y[v] == py) {
            return;
        }
        x[v] = px;
        y[v] = py;
        for (int e : netsOfVertex[v]) {
            scan(e);
        }
    }

    /**
     * The interval of positions along one axis minimizing the wirelength of the
     * nets of v with the other pins held still: the median of their box edges.
     *
     * @return {low, high}, or null if v has no other pins
     */
    public double[] optimalInterval(int v, boolean horizontal) {
        double[] edges = new double[2 * netsOfVertex[v].length];
        double[] box = new double[4];
        int n = 0;
        for (int e : netsOfVertex[v]) {
            boxWithout(e, v, box);
            if (box[XL] <= box[XH]) {
                edges[n++] = box[horizontal ? XL : YL];
                edges[n++] = box[horizontal ? XH : YH];
            }
        }
        if (n == 0) {
            return null;
        }
        Arrays.sort(edges, 0, n);
        return new double[] {edges[n / 2 - 1], edges[n / 2]};
    }
}
