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

import java.util.List;

import com.xilinx.rapidwright.placer.cellplacer.global.GlobalPlaceData.Box;
import com.xilinx.rapidwright.placer.cellplacer.global.GlobalPlaceData.Row;

/** Everything the engine places: the netlist, the cell sizes and the usable area. */
public final class GlobalPlaceData {

    final GlobalPlaceNetlist netlist;

    /** Size of each movable cell */
    final double[] width;

    final double[] height;

    /** Area each movable cell occupies in its group's rows */
    final double[] area;

    final Box die;

    final List<CellGroup> groups;

    final int binsPerAxis;

    /** Sizes the density grid from the number of cells, as suits an ASIC die. */
    public GlobalPlaceData(GlobalPlaceNetlist netlist, double[] width, double[] height,
            double[] area, Box die, List<CellGroup> groups) {
        this(netlist, width, height, area, die, groups, 0);
    }

    /** @param binsPerAxis Density grid unless the options set one, or 0 */
    public GlobalPlaceData(GlobalPlaceNetlist netlist, double[] width, double[] height,
            double[] area, Box die, List<CellGroup> groups, int binsPerAxis) {
        this.binsPerAxis = binsPerAxis;
        this.netlist = netlist;
        this.width = width;
        this.height = height;
        this.area = area;
        this.die = die;
        this.groups = groups;
    }

    /** Axis aligned rectangle. */
    public static final class Box {

        public final double xl;

        public final double yl;

        public final double xh;

        public final double yh;

        public Box(double xl, double yl, double xh, double yh) {
            this.xl = xl;
            this.yl = yl;
            this.xh = xh;
            this.yh = yh;
        }
    }

    /** A placement row: a horizontal band with the intervals of it that hold sites. */
    public static final class Row {

        final double y;

        final double height;

        final double sitePitch;

        final List<double[]> spans;

        /**
         * @param y         Lower edge of the row
         * @param height    Height of the row
         * @param sitePitch Width of one site
         * @param spans     {start, end} of each contiguous run of sites
         */
        public Row(double y, double height, double sitePitch, List<double[]> spans) {
            this.y = y;
            this.height = height;
            this.sitePitch = sitePitch;
            this.spans = spans;
        }
    }

    /**
     * Movable cells that compete for the same placement area. An ASIC design has one
     * group; an FPGA has one per resource type, each with its own rows.
     */
    public static final class CellGroup {

        final int[] cells;

        final List<Row> rows;

        final List<Box> obstacles;

        /**
         * @param cells     Ascending indices of movable cells
         * @param rows      The area those cells may use
         * @param obstacles Blocked rectangles within the rows
         */
        public CellGroup(int[] cells, List<Row> rows, List<Box> obstacles) {
            this.cells = cells;
            this.rows = rows;
            this.obstacles = obstacles;
        }
    }
}
