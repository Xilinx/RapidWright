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

import com.xilinx.rapidwright.placer.cellplacer.util.ParallelLoops;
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
}
