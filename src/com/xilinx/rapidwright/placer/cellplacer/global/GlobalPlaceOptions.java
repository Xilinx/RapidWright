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

/**
 * Settings of global placement. The defaults are those the placer was tuned with for
 * UltraScale+ and Versal.
 */
public final class GlobalPlaceOptions {

    /** Network model of the initial placement rounds */
    public enum InitialNetModel {
        STAR, B2B, BOTH
    }

    /** Fraction of the area of a bin that cells may fill */
    public double densityLimit = 0.7;

    /** Width of a density bin in tile columns, if binsPerAxis is 0 */
    public int columnsPerBin = 10;

    /** Bins along each axis of the density grid, 0 to size it from the design */
    public int binsPerAxis = 0;

    /** The log has every this many iterations, besides the first and the last */
    public int reportEvery = 5;

    /** Seed of the random starting positions */
    public long seed = 20240607L;

    public InitialNetModel initialNetModel = InitialNetModel.STAR;

    public int initialMaxRounds = 15;

    /** Iterations of lower and upper bound, at most */
    public int maxIterations = 100;

    /** Weight of the pull towards the upper bound, per iteration */
    public double alphaBase = 0.02;

    /** Relative residual at which the linear solver stops */
    public double cgTolerance = 1e-4;

    public int cgMaxIterations = 60;

    /** Depth of the recursive spreading of an overfilled region */
    public int maxLevel = 20;

    public int minCellsToSplit = 4;

    public double stripeAreaFraction = 0.1;

    /** Iteration whose gap between the bounds the later gaps are compared with */
    public int gapReferenceIteration = 10;

    /** Stop when the gap is this fraction of the reference and no longer improving */
    public double gapRelaxedFraction = 0.25;

    /** Stop when the gap is this fraction of the reference */
    public double gapTightFraction = 0.05;

    public int stallIterations = 6;

    /**
     * Iterations after convergence on a finer density grid. Off: bins narrower
     * than the spacing of slice columns have no capacity, so cells were thrown
     * out of them and across the device.
     */
    public int refineIterations = 0;

    public int refineGridFactor = 1;
}
