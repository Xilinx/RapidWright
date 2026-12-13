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

/** Coordinates of every vertex of a problem, in tile column and row units. */
public final class CellPositions {

    private final double[] x;

    private final double[] y;

    public CellPositions(double[] x, double[] y) {
        this.x = x;
        this.y = y;
    }

    public int size() {
        return x.length;
    }

    public double getX(int vertex) {
        return x[vertex];
    }

    public double getY(int vertex) {
        return y[vertex];
    }

    /** @return A mutable copy of the columns */
    public double[] copyX() {
        return x.clone();
    }

    /** @return A mutable copy of the rows */
    public double[] copyY() {
        return y.clone();
    }
}
