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

/** Tuning knobs of the engine, with the defaults of KTPlace. */
public final class GlobalPlacerOptions {

    /** Network model of the initial placement rounds */
    public enum InitialNetModel {
        STAR, B2B, BOTH
    }

    /** Bins along each axis of the density grid, 0 to size it from the design */
    int binsPerAxis = 0;

    double cgTolerance = 1e-4;

    int cgMaxIterations = 60;

    int initialMaxRounds = 15;

    InitialNetModel initialNetModel = InitialNetModel.STAR;

    int maxIterations = 100;

    long seed = 20240607L;

    double densityLimit = 1.0;

    double alphaBase = 0.02;

    int maxLevel = 20;

    int minCellsToSplit = 4;

    double stripeAreaFraction = 0.1;

    int gapReferenceIteration = 10;

    double gapRelaxedFraction = 0.25;

    double gapTightFraction = 0.05;

    int stallIterations = 6;

    int refineIterations = 10;

    int refineGridFactor = 3;

    /**
     * Iterations run after convergence on a density grid this many times finer.
     * A grid finer than the spacing of the sites reports false overflow.
     */
    public GlobalPlacerOptions refinement(int iterations, int gridFactor) {
        refineIterations = iterations;
        refineGridFactor = gridFactor;
        return this;
    }

    public GlobalPlacerOptions initialNetModel(InitialNetModel model) {
        initialNetModel = model;
        return this;
    }

    /** Fraction of the area of a bin that cells may fill. */
    public GlobalPlacerOptions densityLimit(double limit) {
        densityLimit = limit;
        return this;
    }

}
