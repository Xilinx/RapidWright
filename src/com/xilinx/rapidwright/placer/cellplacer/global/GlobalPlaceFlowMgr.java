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
import java.util.Random;

import com.xilinx.rapidwright.placer.cellplacer.global.GlobalPlaceData.Box;
import com.xilinx.rapidwright.placer.cellplacer.global.GlobalPlaceData.CellGroup;
import com.xilinx.rapidwright.placer.cellplacer.global.GlobalPlaceData.GlobalPlaceNetlist;
import com.xilinx.rapidwright.placer.cellplacer.global.LinearSystemSolver.LinearSystemBuilder;
import com.xilinx.rapidwright.placer.cellplacer.report.FlowLog.LogTable;
import com.xilinx.rapidwright.placer.cellplacer.report.PlaceListener;
import com.xilinx.rapidwright.placer.cellplacer.report.PlaceListener.Stage;
import com.xilinx.rapidwright.placer.cellplacer.util.ParallelUtils.ParallelLoops;

/**
 * The global placement loop: quadratic solves give a lower bound, look-ahead
 * legalization an upper bound, and anchors with growing weight pull the two
 * together. Ported from KTPlace, after SimPL (Kim, Lee and Markov, ICCAD 2010).
 */
public final class GlobalPlaceFlowMgr {

    private final GlobalPlaceData design;

    private final GlobalPlaceNetlist netlist;

    private LinearSystemBuilder systems;

    private final GlobalPlaceOptions options;

    private final PlaceListener listener;

    private final double densityLimit;

    private final List<LookAheadLegalizer> legalizers = new ArrayList<>();

    private double availableArea;

    private int globalIterations;

    /** Of the linear solve that gave the current lower bound */
    private LinearSystemSolver.Convergence convergence;

    public GlobalPlaceFlowMgr(GlobalPlaceData design, GlobalPlaceOptions options,
            PlaceListener listener) {
        this.design = design;
        this.netlist = design.netlist;
        this.options = options;
        this.listener = listener;
        this.densityLimit = Math.max(0.05, Math.min(options.densityLimit, 1.0));
    }

    private static double mean(double[] values) {
        double sum = 0.0;
        for (double v : values) {
            sum += v;
        }
        return values.length == 0 ? 1.0 : sum / values.length;
    }

    private void updateAvailableArea() {
        availableArea = 0.0;
        for (LookAheadLegalizer legalizer : legalizers) {
            availableArea += legalizer.getAvailableArea();
        }
    }

    /** @return {x, y} lower left corners of the movable cells */
    public double[][] place() {
        if (netlist.numMovable == 0) {
            return new double[2][0];
        }
        return run();
    }

    private double[][] run() {
        legalizers.clear();
        for (CellGroup group : design.groups) {
            legalizers.add(new LookAheadLegalizer(design, group, options, densityLimit));
        }
        systems = new LinearSystemBuilder(netlist, mean(design.width), mean(design.height));
        updateAvailableArea();
        double[][] lower = initialPlacement();
        double[][] upper = globalPlacement(lower);
        report(Stage.GLOBAL, globalIterations, upper);
        return upper;
    }

    private void report(Stage stage, int step, double[][] p) {
        listener.update(stage, step, getHPWL(p[0], p[1]), getOverflow(p), p[0], p[1]);
    }

    private double getOverflow(double[][] p) {
        double excess = 0.0;
        for (LookAheadLegalizer legalizer : legalizers) {
            excess += legalizer.getExcessArea(p[0], p[1]);
        }
        return availableArea > 0.0 ? excess / availableArea : 0.0;
    }

    private double getHPWL(double[] x, double[] y) {
        double[] px = netlist.fixedX.clone();
        double[] py = netlist.fixedY.clone();
        for (int i = 0; i < netlist.numMovable; i++) {
            px[netlist.movableVertex[i]] = x[i];
            py[netlist.movableVertex[i]] = y[i];
        }
        return ParallelLoops.sum(netlist.nets.length, n -> {
            GlobalPlaceNetlist.Net net = netlist.nets[n];
            if (net.cells.length < 2) {
                return 0.0;
            }
            double xl = Double.POSITIVE_INFINITY;
            double yl = Double.POSITIVE_INFINITY;
            double xh = Double.NEGATIVE_INFINITY;
            double yh = Double.NEGATIVE_INFINITY;
            for (int q = 0; q < net.cells.length; q++) {
                double cx = px[net.cells[q]] + net.offsetX[q];
                double cy = py[net.cells[q]] + net.offsetY[q];
                xl = Math.min(xl, cx);
                yl = Math.min(yl, cy);
                xh = Math.max(xh, cx);
                yh = Math.max(yh, cy);
            }
            return (xh - xl) + (yh - yl);
        });
    }

    private void solve(double[] x, double[] y) {
        convergence = LinearSystemSolver.solve(systems.x, x, systems.y, y, options.cgTolerance,
                options.cgMaxIterations);
    }

    private double[][] initialPlacement() {
        double[][] lower = new double[2][netlist.numMovable];
        Random random = new Random(options.seed);
        Box die = design.die;
        for (int i = 0; i < netlist.numMovable; i++) {
            lower[0][i] = die.xl
                    + random.nextDouble() * Math.max(die.xh - die.xl - design.width[i], 0.0);
            lower[1][i] = die.yl
                    + random.nextDouble() * Math.max(die.yh - die.yl - design.height[i], 0.0);
        }
        report(Stage.SEED, 0, lower);
        Rounds rounds = new Rounds(lower, getHPWL(lower[0], lower[1]));
        if (options.initialNetModel != GlobalPlaceOptions.InitialNetModel.B2B) {
            rounds.run(true);
        }
        if (options.initialNetModel != GlobalPlaceOptions.InitialNetModel.STAR) {
            rounds.run(false);
        }
        listener.log(String.format("initial quadratic placement: %d rounds, HPWL %.6e",
                rounds.count, rounds.bestHPWL));
        return rounds.best;
    }

    /** Initial quadratic rounds, repeated while they shorten the wirelength. */
    private final class Rounds {

        private double[][] best;

        private double bestHPWL;

        private int count;

        Rounds(double[][] seed, double hpwl) {
            best = seed;
            bestHPWL = hpwl;
        }

        void run(boolean star) {
            double[][] extended = null;
            if (star) {
                int size = systems.buildStar();
                extended = new double[2][size];
                for (int axis = 0; axis < 2; axis++) {
                    Box die = design.die;
                    double center = axis == 0 ? 0.5 * (die.xl + die.xh) : 0.5 * (die.yl + die.yh);
                    java.util.Arrays.fill(extended[axis], center);
                    System.arraycopy(best[axis], 0, extended[axis], 0, netlist.numMovable);
                }
            }
            for (int round = 0; round < options.initialMaxRounds; round++) {
                double[][] source = star ? extended : best;
                double[][] next = {source[0].clone(), source[1].clone()};
                if (!star) {
                    systems.buildB2B(next[0], next[1], 0.0, null, null);
                }
                solve(next[0], next[1]);
                if (star) {
                    extended = next;
                    next = new double[][] {
                            java.util.Arrays.copyOf(next[0], netlist.numMovable),
                            java.util.Arrays.copyOf(next[1], netlist.numMovable)};
                }
                double hpwl = getHPWL(next[0], next[1]);
                count++;
                boolean first = star && round == 0;
                if (!first && !(hpwl < bestHPWL)) {
                    break;
                }
                best = next;
                bestHPWL = hpwl;
                report(Stage.INITIAL, count, best);
            }
        }
    }

    private double[][] legalize(double[][] lower) {
        double[][] upper = {lower[0].clone(), lower[1].clone()};
        // Groups hold disjoint cells and do not see each other
        ParallelLoops.forRange(legalizers.size(), 1,
                g -> legalizers.get(g).legalize(upper[0], upper[1]));
        return upper;
    }

    private void anchoredSolve(double[][] lower, double[][] upper, int iteration) {
        double alpha = options.alphaBase * (1.0 + iteration);
        systems.buildB2B(lower[0], lower[1], alpha, upper[0], upper[1]);
        solve(lower[0], lower[1]);
    }

    private double[][] globalPlacement(double[][] lower) {
        double[][] upper = null;
        double gapReference = 0.0;
        double bestUpper = Double.MAX_VALUE;
        int stalled = 0;
        boolean converged = false;
        listener.log("convergence");
        LogTable table = new LogTable("iteration", "lower bound", "upper bound", "gap",
                "overflow", "CG steps", "residual").minWidth(12);
        listener.log(table.header());
        for (int it = 0; it < options.maxIterations; it++) {
            globalIterations = it + 1;
            upper = legalize(lower);
            double upperHPWL = getHPWL(upper[0], upper[1]);
            double gap = upperHPWL - getHPWL(lower[0], lower[1]);
            report(Stage.LOWER_BOUND, it, lower);
            report(Stage.UPPER_BOUND, it, upper);

            if (globalIterations == options.gapReferenceIteration) {
                gapReference = gap;
            }
            stalled = upperHPWL < bestUpper ? 0 : stalled + 1;
            bestUpper = Math.min(bestUpper, upperHPWL);
            converged = globalIterations > options.gapReferenceIteration
                    && gapReference > 0.0
                    && (gap < options.gapTightFraction * gapReference
                            || (gap <= options.gapRelaxedFraction * gapReference
                                    && stalled >= options.stallIterations));
            if (converged || globalIterations == 1 || globalIterations % options.reportEvery == 0
                    || globalIterations == options.maxIterations) {
                logIteration(table, lower, upperHPWL, gap);
            }
            if (converged) {
                break;
            }
            anchoredSolve(lower, upper, it);
        }
        listener.log(table.rule());
        listener.log(String.format("stopped after %d iterations: %s", globalIterations,
                converged ? "the bounds converged" : "reached the iteration limit"));
        if (upper != null && options.refineIterations > 0) {
            upper = refine(lower, upper);
        }
        return upper != null ? upper : lower;
    }

    private static String scientific(double value) {
        return String.format("%.6e", value);
    }

    /**
     * The overflow is that of the lower bound, as the upper bound has next to
     * none. The first lower bound is the initial placement, so it has no solve.
     */
    private void logIteration(LogTable table, double[][] lower, double upperHPWL, double gap) {
        boolean solved = globalIterations > 1;
        listener.log(table.row(globalIterations, scientific(upperHPWL - gap),
                scientific(upperHPWL), String.format("%.0f%%", 100 * gap / upperHPWL),
                String.format("%.4f", getOverflow(lower)), solved ? convergence.steps : "",
                solved ? String.format("%.1e", convergence.residual) : ""));
    }

    /** Further iterations on a finer density grid. */
    private double[][] refine(double[][] lower, double[][] upper) {
        for (LookAheadLegalizer legalizer : legalizers) {
            legalizer.refineGrid(options.refineGridFactor);
        }
        updateAvailableArea();
        for (int r = 0; r < options.refineIterations; r++) {
            anchoredSolve(lower, upper, globalIterations + r);
            upper = legalize(lower);
        }
        return upper;
    }
}
