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

package com.xilinx.rapidwright.placer.cellplacer.detail;

import com.xilinx.rapidwright.placer.cellplacer.db.BelPlacement;
import com.xilinx.rapidwright.placer.cellplacer.db.PlacementDatabase;
import com.xilinx.rapidwright.placer.cellplacer.db.PlacementStage;
import com.xilinx.rapidwright.placer.cellplacer.db.Positions;

/**
 * Detailed placement of LUTs and flip-flops on slices: {@link GlobalSwap} and
 * {@link IndependentSetMatching} alternate while they shorten the wirelength.
 * Every move respects the slice rules, and moves are evaluated concurrently but
 * applied in a fixed order, so the result does not depend on the number of
 * threads.
 */
public final class DetailedPlacer implements PlacementStage {

    private static final int MAX_PASSES = 40;

    private static final double MIN_IMPROVEMENT = 5e-4;

    @Override
    public String getName() {
        return "Detailed placement";
    }

    @Override
    public Positions run(PlacementDatabase database) {
        BelPlacement placement = database.getPlacement();
        GlobalSwap swap = new GlobalSwap(placement);
        IndependentSetMatching matching = new IndependentSetMatching(placement);
        double previous = placement.getHPWL();
        for (int pass = 0; pass < MAX_PASSES; pass++) {
            swap.run();
            matching.run();
            double current = placement.getHPWL();
            if (previous - current < MIN_IMPROVEMENT * previous) {
                break;
            }
            previous = current;
        }
        return database.getPlacedPositions();
    }
}
