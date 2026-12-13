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

/** Observes the placement as global placement progresses. */
@FunctionalInterface
public interface GlobalPlacerObserver {

    /** The stage a snapshot was taken at */
    public enum Stage {
        /** Random starting positions */
        SEED,
        /** After an accepted initial quadratic round */
        INITIAL,
        /** Linear system solution, the lower bound */
        LOWER_BOUND,
        /** Look-ahead legalization, the upper bound */
        UPPER_BOUND,
        /** The returned placement */
        RESULT
    }

    /**
     * @param x Columns of the movable cells; must not be modified or kept
     * @param y Rows of the movable cells; must not be modified or kept
     */
    public void accept(Stage stage, int step, double hpwl, double overflow, double[] x, double[] y);
}
