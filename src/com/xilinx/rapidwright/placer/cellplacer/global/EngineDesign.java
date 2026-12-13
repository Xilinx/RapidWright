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

import java.util.List;

/** Everything the engine places: the netlist, the cell sizes and the usable area. */
public final class EngineDesign {

    final EngineNetlist netlist;

    /** Size of each movable cell */
    final double[] width;

    final double[] height;

    /** Area each movable cell occupies in its group's rows */
    final double[] area;

    final Box die;

    final List<CellGroup> groups;

    final int binsPerAxis;

    /** Sizes the density grid from the number of cells, as suits an ASIC die. */
    public EngineDesign(EngineNetlist netlist, double[] width, double[] height, double[] area,
            Box die, List<CellGroup> groups) {
        this(netlist, width, height, area, die, groups, 0);
    }

    /** @param binsPerAxis Density grid unless the options set one, or 0 */
    public EngineDesign(EngineNetlist netlist, double[] width, double[] height, double[] area,
            Box die, List<CellGroup> groups, int binsPerAxis) {
        this.binsPerAxis = binsPerAxis;
        this.netlist = netlist;
        this.width = width;
        this.height = height;
        this.area = area;
        this.die = die;
        this.groups = groups;
    }
}
