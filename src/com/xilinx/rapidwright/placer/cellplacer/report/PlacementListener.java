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

package com.xilinx.rapidwright.placer.cellplacer.report;

import com.xilinx.rapidwright.placer.cellplacer.db.Fabric;
import com.xilinx.rapidwright.placer.cellplacer.db.PlacementNetlist;
import com.xilinx.rapidwright.placer.cellplacer.db.Positions;
import com.xilinx.rapidwright.placer.cellplacer.global.GlobalPlacerObserver;

/**
 * Follows a placement run: the global placement iterations, when also given to
 * the global placer, and the placement after each later stage.
 */
public interface PlacementListener extends GlobalPlacerObserver {

    /** Listens to nothing */
    PlacementListener NONE = (stage, step, hpwl, overflow, x, y) -> { };

    public default void begin(PlacementNetlist problem, Fabric fabric) {
    }

    /** A named stage finished with these positions of all vertices. */
    public default void placed(String stage, Positions positions, double hpwl) {
    }
}
