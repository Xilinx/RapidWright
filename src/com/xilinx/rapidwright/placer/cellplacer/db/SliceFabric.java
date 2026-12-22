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
import java.util.Collections;
import java.util.List;

/**
 * The free slices of a device and the size of its tile grid. A tile may hold
 * several slices, told apart by their lane.
 */
public final class SliceFabric {

    private final int columns;

    private final int rows;

    private final int lanes;

    private final List<SliceSite> sites;

    public SliceFabric(int columns, int rows, int lanes, List<SliceSite> sites) {
        this.columns = columns;
        this.rows = rows;
        this.lanes = lanes;
        this.sites = Collections.unmodifiableList(sites);
    }

    public int getColumns() {
        return columns;
    }

    public int getRows() {
        return rows;
    }

    /** Slices per tile */
    public int getLanes() {
        return lanes;
    }

    public List<SliceSite> getSites() {
        return sites;
    }

    /** @return Site index at [column][row * lanes + lane], or -1 */
    public int[][] createSiteGrid() {
        int[][] grid = new int[columns][rows * lanes];
        for (int[] column : grid) {
            Arrays.fill(column, -1);
        }
        for (int i = 0; i < sites.size(); i++) {
            SliceSite site = sites.get(i);
            grid[site.getColumn()][site.getRow() * lanes + site.getLane()] = i;
        }
        return grid;
    }

    /** A free slice available to the placer. */
    public static final class SliceSite {

        private final int column;

        private final int row;

        private final int lane;

        /**
         * @param column Tile column
         * @param row    Tile row
         * @param lane   Index of the slice among those of its tile
         */
        public SliceSite(int column, int row, int lane) {
            this.column = column;
            this.row = row;
            this.lane = lane;
        }

        public int getColumn() {
            return column;
        }

        public int getRow() {
            return row;
        }

        public int getLane() {
            return lane;
        }
    }
}
