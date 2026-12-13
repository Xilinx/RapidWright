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

/**
 * Which cells may share a slice. The placer does no packing: a slice takes one
 * LUT and one flip-flop per letter, and all its flip-flops have the same control
 * set. That is always legal, at the cost of using more slices than packing would.
 */
public final class SliceRules {

    private final int[] controlSet;

    /** @param controlSet Control set id of each movable flip-flop, -1 for LUTs */
    public SliceRules(int[] controlSet) {
        this.controlSet = controlSet;
    }

    /**
     * @param cell    A movable cell
     * @param bel     BEL index in a slice, of the type of the cell
     * @param bels    Cell on each BEL of that type in the slice, or -1
     * @param leaving A cell to treat as absent, or -1
     * @return Whether the cell may be put on the BEL
     */
    public boolean fits(int cell, int bel, int[] bels, int leaving) {
        for (int i = 0; i < bels.length; i++) {
            int other = bels[i];
            if (other < 0 || other == cell || other == leaving) {
                continue;
            }
            if (i == bel || controlSet[cell] >= 0 && controlSet[other] != controlSet[cell]) {
                return false;
            }
        }
        return true;
    }

    /** Flip-flops of one control set are interchangeable, as are all LUTs. */
    public int getControlSet(int cell) {
        return controlSet[cell];
    }
}
