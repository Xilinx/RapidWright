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

import com.xilinx.rapidwright.placer.cellplacer.db.PlacementNetlist;

/** Follows a placement run. */
@FunctionalInterface
public interface PlacementListener {

    /** The stage a snapshot was taken at */
    public enum Stage {
        /** Random starting positions of global placement */
        SEED,
        /** After an accepted initial quadratic round */
        INITIAL,
        /** Linear system solution, the lower bound */
        LOWER_BOUND,
        /** Look-ahead legalization, the upper bound */
        UPPER_BOUND,
        /** The result of global placement */
        GLOBAL,
        LEGALIZED,
        DETAILED
    }

    /** Called once, before the first update. */
    public default void begin(PlacementNetlist netlist) {
    }

    /**
     * The following lines belong to a step of the run.
     *
     * @param name  Short name of the step
     * @param title What the step does, for a heading
     */
    public default void beginStep(String name, String title) {
    }

    /** A line of text, or a whole table, about the run */
    public default void log(String line) {
    }

    /** @return A listener that tells this one and then the next */
    public default PlacementListener andThen(PlacementListener next) {
        PlacementListener first = this;
        return new PlacementListener() {
            @Override
            public void begin(PlacementNetlist netlist) {
                first.begin(netlist);
                next.begin(netlist);
            }

            @Override
            public void beginStep(String name, String title) {
                first.beginStep(name, title);
                next.beginStep(name, title);
            }

            @Override
            public void log(String line) {
                first.log(line);
                next.log(line);
            }

            @Override
            public void update(Stage stage, int step, double hpwl, double overflow, double[] x,
                    double[] y) {
                first.update(stage, step, hpwl, overflow, x, y);
                next.update(stage, step, hpwl, overflow, x, y);
            }
        };
    }

    /**
     * @param step     Iteration or round within the stage
     * @param hpwl     Wirelength of the placement
     * @param overflow Fraction of the area that is overfilled, 0 once legal
     * @param x        Columns of the movable cells; must not be modified or kept
     * @param y        Rows of the movable cells; must not be modified or kept
     */
    void update(Stage stage, int step, double hpwl, double overflow, double[] x, double[] y);
}
