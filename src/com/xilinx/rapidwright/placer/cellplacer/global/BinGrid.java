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

/** The density grid over the die, with the placeable area of every bin. */
final class BinGrid {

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

    Box getBox(BinRect r) {
        return new Box(columnEdge(r.x0), rowEdge(r.y0), columnEdge(r.x1 + 1), rowEdge(r.y1 + 1));
    }

    double sum(double[] field, BinRect r) {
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
}
