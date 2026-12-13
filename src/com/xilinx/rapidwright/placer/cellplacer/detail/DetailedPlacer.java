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

package com.xilinx.rapidwright.placer.cellplacer.detail;

import java.util.function.Consumer;

import com.xilinx.rapidwright.placer.cellplacer.db.BelPlacement;
import com.xilinx.rapidwright.placer.cellplacer.db.CellPositions;
import com.xilinx.rapidwright.placer.cellplacer.db.PlacementDatabase;
import com.xilinx.rapidwright.placer.cellplacer.db.PlacementStage;
import com.xilinx.rapidwright.placer.cellplacer.report.LogTable;

/**
 * Detailed placement of LUTs and flip-flops on slices: {@link GlobalSwap} and
 * {@link IndependentSetMatching} alternate while they shorten the wirelength.
 * Every move respects the slice rules, and moves are evaluated concurrently but
 * applied in a fixed order, so the result does not depend on the number of
 * threads.
 */
public final class DetailedPlacer implements PlacementStage {

    private final DetailedPlaceOptions options;

    /** Takes a line about each pass */
    private final Consumer<String> log;

    public DetailedPlacer(DetailedPlaceOptions options) {
        this(options, line -> { });
    }

    public DetailedPlacer(DetailedPlaceOptions options, Consumer<String> log) {
        this.options = options;
        this.log = log;
    }

    @Override
    public CellPositions run(PlacementDatabase database) {
        BelPlacement placement = database.getPlacement();
        GlobalSwap swap = new GlobalSwap(placement, options);
        IndependentSetMatching matching = new IndependentSetMatching(placement, options);
        double previous = placement.getHPWL();
        LogTable table = new LogTable("pass", "HPWL", "change").minWidth(12);
        log.accept("global swap and independent set matching");
        log.accept(table.header());
        log.accept(table.row("legalized", String.format("%.6e", previous), ""));
        for (int pass = 0; pass < options.maxPasses; pass++) {
            swap.run();
            matching.run();
            double current = placement.getHPWL();
            log.accept(table.row(pass + 1, String.format("%.6e", current),
                    String.format("%+.2f%%", 100 * (current - previous) / previous)));
            if (previous - current < options.minImprovement * previous) {
                break;
            }
            previous = current;
        }
        log.accept(table.rule());
        return database.getPlacedPositions();
    }
}
