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

/**
 * Movable cells that compete for the same placement area. An ASIC design has one
 * group; an FPGA has one per resource type, each with its own rows.
 */
public final class CellGroup {

    final int[] cells;

    final List<Row> rows;

    final List<Box> obstacles;

    /**
     * @param cells     Ascending indices of movable cells
     * @param rows      The area those cells may use
     * @param obstacles Blocked rectangles within the rows
     */
    public CellGroup(int[] cells, List<Row> rows, List<Box> obstacles) {
        this.cells = cells;
        this.rows = rows;
        this.obstacles = obstacles;
    }
}
