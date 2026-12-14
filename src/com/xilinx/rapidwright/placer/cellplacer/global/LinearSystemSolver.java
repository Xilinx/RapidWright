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

import com.xilinx.rapidwright.placer.cellplacer.global.GlobalPlaceData.GlobalPlaceNetlist;
import com.xilinx.rapidwright.placer.cellplacer.util.ParallelUtils.ParallelLoops;
import com.xilinx.rapidwright.util.ParallelismTools;

/**
 * A symmetric system, a diagonal plus off-diagonals in compressed rows, and its
 * solver: Jacobi preconditioned conjugate gradient, warm started, stepping both
 * axes together until each reaches the relative residual tolerance.
 */
final class LinearSystemSolver {

    static final int GRAIN = 4096;

    int[] rowStart;

    int[] column;

    double[] value;

    double[] diagonal;

    double[] rhs;

    int size() {
        return diagonal.length;
    }

    void multiply(double[] in, double[] out) {
        ParallelLoops.forRange(diagonal.length, GRAIN, i -> {
            double sum = diagonal[i] * in[i];
            for (int e = rowStart[i]; e < rowStart[i + 1]; e++) {
                sum += value[e] * in[column[e]];
            }
            out[i] = sum;
        });
    }

    /** How far a solve got */
    static final class Convergence {

        /** Conjugate gradient steps of the axis that needed more */
        final int steps;

        /** Relative residual of the axis that ended farther from the solution */
        final double residual;

        Convergence(int steps, double residual) {
            this.steps = steps;
            this.residual = residual;
        }
    }

    static Convergence solve(LinearSystemSolver systemX, double[] x, LinearSystemSolver systemY,
            double[] y, double tolerance, int maxIterations) {
        Axis ax = new Axis(systemX, x);
        Axis ay = new Axis(systemY, y);
        int it = 0;
        for (; it < maxIterations && (ax.isLive(tolerance) || ay.isLive(tolerance)); it++) {
            boolean stepX = ax.isLive(tolerance);
            boolean stepY = ay.isLive(tolerance);
            ParallelismTools.invokeAll(() -> {
                if (stepX) {
                    ax.step();
                }
            }, () -> {
                if (stepY) {
                    ay.step();
                }
            });
        }
        return new Convergence(it, Math.max(ax.residual, ay.residual));
    }

    private static final class Axis {

        private final LinearSystemSolver system;

        private final double[] solution;

        private final double[] r;

        private final double[] z;

        private final double[] ap;

        private double[] p;

        private double bNorm;

        private double rho;

        private double residual;

        private boolean active;

        Axis(LinearSystemSolver system, double[] solution) {
            this.system = system;
            this.solution = solution;
            int n = system.size();
            r = new double[n];
            z = new double[n];
            ap = new double[n];
            system.multiply(solution, ap);
            for (int i = 0; i < n; i++) {
                r[i] = system.rhs[i] - ap[i];
                z[i] = r[i] / system.diagonal[i];
            }
            bNorm = Math.sqrt(ParallelLoops.dot(system.rhs, system.rhs));
            if (!(bNorm > 0.0)) {
                return;
            }
            p = z.clone();
            rho = ParallelLoops.dot(r, z);
            residual = Math.sqrt(ParallelLoops.dot(r, r)) / bNorm;
            active = true;
        }

        boolean isLive(double tolerance) {
            return active && residual > tolerance;
        }

        void step() {
            system.multiply(p, ap);
            double pap = ParallelLoops.dot(p, ap);
            if (!(pap > 0.0)) {
                active = false;
                return;
            }
            double a = rho / pap;
            ParallelLoops.forRange(r.length, LinearSystemSolver.GRAIN, i -> {
                solution[i] += a * p[i];
                r[i] -= a * ap[i];
                z[i] = r[i] / system.diagonal[i];
            });
            residual = Math.sqrt(ParallelLoops.dot(r, r)) / bNorm;
            double next = ParallelLoops.dot(r, z);
            if (!(next > 0.0)) {
                active = false;
                return;
            }
            double beta = next / rho;
            ParallelLoops.forRange(r.length, GRAIN, i -> p[i] = z[i] + beta * p[i]);
            rho = next;
        }
    }

    /**
     * Builds the two quadratic wirelength model, one per axis, with the
     * Bound2Bound model or the star model. Port of KTPlace simpl_lss.cc.
     */
    static final class LinearSystemBuilder {

        private static final int GRAIN = 1024;

        private final GlobalPlaceNetlist netlist;

        private final double floorX;

        private final double floorY;

        final LinearSystemSolver x = new LinearSystemSolver();

        final LinearSystemSolver y = new LinearSystemSolver();

        /**
         * @param floorX Shortest pin distance used to weight a horizontal spring
         * @param floorY Shortest pin distance used to weight a vertical spring
         */
        LinearSystemBuilder(GlobalPlaceNetlist netlist, double floorX, double floorY) {
            this.netlist = netlist;
            this.floorX = floorX;
            this.floorY = floorY;
        }

        void buildB2B(double[] cellX, double[] cellY, double alpha, double[] anchorX,
                double[] anchorY) {
            double[] px = netlist.fixedX.clone();
            double[] py = netlist.fixedY.clone();
            for (int i = 0; i < netlist.numMovable; i++) {
                px[netlist.movableVertex[i]] = cellX[i];
                py[netlist.movableVertex[i]] = cellY[i];
            }
            ParallelismTools.invokeAll(() -> buildB2BAxis(x, px, floorX, alpha, anchorX, true),
                    () -> buildB2BAxis(y, py, floorY, alpha, anchorY, false));
        }

        private void buildB2BAxis(LinearSystemSolver system, double[] pos, double lengthFloor,
                double alpha, double[] anchor, boolean horizontal) {
            Extremes extremes = findExtremes(pos, horizontal);
            int size = netlist.numMovable;
            int[] rowStart = countRows(extremes);
            Rows rows = new Rows(rowStart);
            ParallelLoops.forRange(size, GRAIN, i -> {
                fillRow(i, rows, extremes, pos, lengthFloor, horizontal);
                if (alpha > 0.0) {
                    double w = alpha / Math.max(
                            Math.abs(pos[netlist.movableVertex[i]] - anchor[i]), lengthFloor);
                    rows.diagonal[i] += w;
                    rows.rhs[i] += w * anchor[i];
                }
                rows.diagonal[i] = Math.max(rows.diagonal[i], 1e-12);
            });
            system.rowStart = rowStart;
            system.column = rows.column;
            system.value = rows.value;
            system.diagonal = rows.diagonal;
            system.rhs = rows.rhs;
        }

        /** The pins of each net that bound it along one axis. */
        private static final class Extremes {

            private final int[] low;

            private final int[] high;

            Extremes(int nets) {
                low = new int[nets];
                high = new int[nets];
            }
        }

        /** A system under construction, with room for every entry. */
        private static final class Rows {

            private final int[] start;

            private final int[] column;

            private final double[] value;

            private final double[] diagonal;

            private final double[] rhs;

            Rows(int[] start) {
                this.start = start;
                column = new int[start[start.length - 1]];
                value = new double[column.length];
                diagonal = new double[start.length - 1];
                rhs = new double[start.length - 1];
            }
        }

        private Extremes findExtremes(double[] pos, boolean horizontal) {
            GlobalPlaceNetlist.Net[] nets = netlist.nets;
            Extremes extremes = new Extremes(nets.length);
            int[] low = extremes.low;
            int[] high = extremes.high;
            ParallelLoops.forRange(nets.length, GRAIN, n -> {
                int[] cells = nets[n].cells;
                double[] offset = horizontal ? nets[n].offsetX : nets[n].offsetY;
                for (int q = 1; q < cells.length; q++) {
                    double pin = pos[cells[q]] + offset[q];
                    if (pin < pos[cells[low[n]]] + offset[low[n]]) {
                        low[n] = q;
                    }
                    if (pin > pos[cells[high[n]]] + offset[high[n]]) {
                        high[n] = q;
                    }
                }
            });
            return extremes;
        }

        /** Counts the entries of each row first, so rows can be filled concurrently. */
        private int[] countRows(Extremes extremes) {
            int size = netlist.numMovable;
            int[] rowStart = new int[size + 1];
            ParallelLoops.forRange(size, GRAIN, i -> {
                int entries = 0;
                for (int e = netlist.pinStart[i]; e < netlist.pinStart[i + 1]; e++) {
                    int n = netlist.pinNet[e];
                    int q = netlist.pinIndex[e];
                    int[] cells = netlist.nets[n].cells;
                    int lo = extremes.low[n];
                    int hi = extremes.high[n];
                    if (lo == hi) {
                        continue;
                    }
                    boolean extreme = q == lo || q == hi;
                    int count = extreme ? cells.length : 2;
                    for (int k = 0; k < count; k++) {
                        int other = extreme ? k : k == 0 ? lo : hi;
                        if ((!extreme || other != q)
                                && netlist.variableOfVertex[cells[other]]
                                        != GlobalPlaceNetlist.NO_VARIABLE) {
                            entries++;
                        }
                    }
                }
                rowStart[i + 1] = entries;
            });
            for (int i = 0; i < size; i++) {
                rowStart[i + 1] += rowStart[i];
            }
            return rowStart;
        }

        /** Adds the Bound2Bound springs of the pins of movable cell i to its row. */
        private void fillRow(int i, Rows rows, Extremes extremes, double[] pos, double lengthFloor,
                boolean horizontal) {
            int slot = rows.start[i];
            for (int e = netlist.pinStart[i]; e < netlist.pinStart[i + 1]; e++) {
                int n = netlist.pinNet[e];
                int q = netlist.pinIndex[e];
                GlobalPlaceNetlist.Net net = netlist.nets[n];
                int lo = extremes.low[n];
                int hi = extremes.high[n];
                if (lo == hi) {
                    continue;
                }
                double[] offset = horizontal ? net.offsetX : net.offsetY;
                double base = net.weight / (net.cells.length - 1);
                double own = pos[net.cells[q]] + offset[q];
                boolean extreme = q == lo || q == hi;
                int count = extreme ? net.cells.length : 2;
                for (int k = 0; k < count; k++) {
                    int other = extreme ? k : k == 0 ? lo : hi;
                    if (extreme && other == q) {
                        continue;
                    }
                    int cell = net.cells[other];
                    double pin = pos[cell] + offset[other];
                    double ownOffset = own - pos[net.cells[q]];
                    double w = base / Math.max(Math.abs(own - pin), lengthFloor);
                    int variable = netlist.variableOfVertex[cell];
                    rows.diagonal[i] += w;
                    if (variable != GlobalPlaceNetlist.NO_VARIABLE) {
                        rows.column[slot] = variable;
                        rows.value[slot++] = -w;
                        rows.rhs[i] += w * ((pin - pos[cell]) - ownOffset);
                    } else {
                        rows.rhs[i] += w * (pin - ownOffset);
                    }
                }
            }
        }

        /**
         * Builds the star model: nets of three or more pins get a variable of their
         * own at their center.
         *
         * @return Number of variables, cells first and then net centers
         */
        int buildStar() {
            int[] starOf = new int[netlist.nets.length];
            int size = netlist.numMovable;
            for (int n = 0; n < netlist.nets.length; n++) {
                starOf[n] = GlobalPlaceNetlist.NO_VARIABLE;
                int[] cells = netlist.nets[n].cells;
                boolean movable = Arrays.stream(cells).anyMatch(
                        c -> netlist.variableOfVertex[c] != GlobalPlaceNetlist.NO_VARIABLE);
                if (cells.length >= 3 && movable) {
                    starOf[n] = size++;
                }
            }
            int variables = size;
            ParallelismTools.invokeAll(() -> buildStarAxis(x, starOf, variables, true),
                    () -> buildStarAxis(y, starOf, variables, false));
            return size;
        }

        private void buildStarAxis(LinearSystemSolver system, int[] starOf, int size,
                boolean horizontal) {
            Springs springs = new Springs(size);
            for (int n = 0; n < netlist.nets.length; n++) {
                GlobalPlaceNetlist.Net net = netlist.nets[n];
                int p = net.cells.length;
                if (p < 2) {
                    continue;
                }
                if (p == 2) {
                    springs.join(end(net, 0, horizontal), end(net, 1, horizontal), net.weight);
                } else if (starOf[n] != GlobalPlaceNetlist.NO_VARIABLE) {
                    End star = new End(starOf[n], 0.0, 0.0);
                    double w = net.weight * p / (p - 1);
                    for (int q = 0; q < p; q++) {
                        springs.join(end(net, q, horizontal), star, w);
                    }
                }
            }
            springs.store(system);
        }

        private End end(GlobalPlaceNetlist.Net net, int q, boolean horizontal) {
            int c = net.cells[q];
            return new End(netlist.variableOfVertex[c],
                    horizontal ? net.offsetX[q] : net.offsetY[q],
                    horizontal ? netlist.fixedX[c] : netlist.fixedY[c]);
        }

        /** One end of a two-pin spring. */
        private static final class End {

            private final int variable;

            private final double offset;

            private final double fixed;

            End(int variable, double offset, double fixed) {
                this.variable = variable;
                this.offset = offset;
                this.fixed = fixed;
            }
        }

        /** Accumulates springs, keeping the entries of each row in insertion order. */
        private static final class Springs {

            private final double[] diagonal;

            private final double[] rhs;

            private final int[] head;

            private final int[] tail;

            private final Entries entries;

            private int[] next = new int[1024];

            Springs(int size) {
                diagonal = new double[size];
                rhs = new double[size];
                head = new int[size];
                tail = new int[size];
                entries = new Entries(size);
                Arrays.fill(head, -1);
            }

            void join(End a, End b, double w) {
                pull(a, b, w);
                pull(b, a, w);
            }

            private void pull(End self, End other, double w) {
                int row = self.variable;
                if (row == GlobalPlaceNetlist.NO_VARIABLE) {
                    return;
                }
                diagonal[row] += w;
                if (other.variable == GlobalPlaceNetlist.NO_VARIABLE) {
                    rhs[row] += w * (other.fixed + other.offset - self.offset);
                    return;
                }
                int slot = entries.size;
                entries.add(other.variable, -w);
                if (slot == next.length) {
                    next = Arrays.copyOf(next, slot * 2);
                }
                next[slot] = -1;
                if (head[row] < 0) {
                    head[row] = slot;
                } else {
                    next[tail[row]] = slot;
                }
                tail[row] = slot;
                rhs[row] += w * (other.offset - self.offset);
            }

            void store(LinearSystemSolver system) {
                Entries ordered = new Entries(diagonal.length);
                for (int i = 0; i < diagonal.length; i++) {
                    for (int e = head[i]; e >= 0; e = next[e]) {
                        ordered.add(entries.column[e], entries.value[e]);
                    }
                    ordered.endRow(i);
                    diagonal[i] = Math.max(diagonal[i], 1e-12);
                }
                ordered.store(system);
                system.diagonal = diagonal;
                system.rhs = rhs;
            }
        }

        /** Growable compressed sparse rows. */
        private static final class Entries {

            private final int[] rowStart;

            private int[] column = new int[1024];

            private double[] value = new double[1024];

            private int size;

            Entries(int rows) {
                rowStart = new int[rows + 1];
            }

            void add(int col, double val) {
                if (size == column.length) {
                    column = Arrays.copyOf(column, size * 2);
                    value = Arrays.copyOf(value, size * 2);
                }
                column[size] = col;
                value[size++] = val;
            }

            void endRow(int row) {
                rowStart[row + 1] = size;
            }

            void store(LinearSystemSolver system) {
                system.rowStart = rowStart;
                system.column = column;
                system.value = value;
            }
        }
    }
}
