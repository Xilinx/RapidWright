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

    /**
     * Cells and nets as the engine sees them. A vertex is any cell; positions are lower
     * left corners and pins are offsets from them.
     */
    public static final class GlobalPlaceNetlist {

        static final int NO_VARIABLE = -1;

        final int numMovable;

        final int[] movableVertex;

        final int[] variableOfVertex;

        final double[] fixedX;

        final double[] fixedY;

        final Net[] nets;

        /** Pins of movable cell i are [pinStart[i], pinStart[i + 1]) */
        final int[] pinStart;

        final int[] pinNet;

        final int[] pinIndex;

        private GlobalPlaceNetlist(Builder builder) {
            int n = builder.vertices.size();
            fixedX = new double[n];
            fixedY = new double[n];
            variableOfVertex = new int[n];
            List<Integer> movable = new ArrayList<>();
            for (int v = 0; v < n; v++) {
                double[] vertex = builder.vertices.get(v);
                fixedX[v] = vertex[0];
                fixedY[v] = vertex[1];
                variableOfVertex[v] = NO_VARIABLE;
                if (vertex[2] != 0) {
                    variableOfVertex[v] = movable.size();
                    movable.add(v);
                }
            }
            numMovable = movable.size();
            movableVertex = movable.stream().mapToInt(Integer::intValue).toArray();
            nets = builder.nets.toArray(new Net[0]);

            pinStart = new int[numMovable + 1];
            for (Net net : nets) {
                for (int c : net.cells) {
                    if (variableOfVertex[c] != NO_VARIABLE) {
                        pinStart[variableOfVertex[c] + 1]++;
                    }
                }
            }
            for (int i = 0; i < numMovable; i++) {
                pinStart[i + 1] += pinStart[i];
            }
            pinNet = new int[pinStart[numMovable]];
            pinIndex = new int[pinStart[numMovable]];
            int[] cursor = pinStart.clone();
            for (int e = 0; e < nets.length; e++) {
                for (int q = 0; q < nets[e].cells.length; q++) {
                    int v = variableOfVertex[nets[e].cells[q]];
                    if (v != NO_VARIABLE) {
                        pinNet[cursor[v]] = e;
                        pinIndex[cursor[v]++] = q;
                    }
                }
            }
        }

        public static Builder builder() {
            return new Builder();
        }

        public int getNumMovable() {
            return numMovable;
        }

        static final class Net {

            final int[] cells;

            final double[] offsetX;

            final double[] offsetY;

            final double weight;

            Net(int[] cells, double[] offsetX, double[] offsetY, double weight) {
                this.cells = cells;
                this.offsetX = offsetX;
                this.offsetY = offsetY;
                this.weight = weight;
            }
        }

        public static final class Builder {

            private final List<double[]> vertices = new ArrayList<>();

            private final List<Net> nets = new ArrayList<>();

            /** @return The new vertex index */
            public int addVertex(double x, double y, boolean movable) {
                vertices.add(new double[] {x, y, movable ? 1 : 0});
                return vertices.size() - 1;
            }

            /** Adds a net with at most one pin per vertex. */
            public Builder addNet(int[] cells, double[] offsetX, double[] offsetY, double weight) {
                nets.add(new Net(cells, offsetX, offsetY, weight));
                return this;
            }

            public GlobalPlaceNetlist build() {
                return new GlobalPlaceNetlist(this);
            }
        }
    }
}
