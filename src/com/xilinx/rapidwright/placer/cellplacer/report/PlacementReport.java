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

package com.xilinx.rapidwright.placer.cellplacer.report;

/** Summary of a placement run. Wirelengths are HPWL in tile units. */
public final class PlacementReport {

    private final int numMovableCells;

    private final double inputHPWL;

    private final double globalHPWL;

    private final double legalHPWL;

    private final double detailedHPWL;

    public PlacementReport(int numMovableCells, double inputHPWL, double globalHPWL,
            double legalHPWL,
            double detailedHPWL) {
        this.numMovableCells = numMovableCells;
        this.inputHPWL = inputHPWL;
        this.globalHPWL = globalHPWL;
        this.legalHPWL = legalHPWL;
        this.detailedHPWL = detailedHPWL;
    }

    public int getNumMovableCells() {
        return numMovableCells;
    }

    /** Wirelength of the incoming placement */
    public double getInputHPWL() {
        return inputHPWL;
    }

    public double getGlobalHPWL() {
        return globalHPWL;
    }

    public double getLegalHPWL() {
        return legalHPWL;
    }

    /** Wirelength of the result, after detailed placement */
    public double getDetailedHPWL() {
        return detailedHPWL;
    }

    @Override
    public String toString() {
        return String.format("%d cells placed, HPWL: input %.4e, global %.4e, legalized %.4e, "
                + "detailed %.4e", numMovableCells, inputHPWL, globalHPWL, legalHPWL,
                detailedHPWL);
    }
}
