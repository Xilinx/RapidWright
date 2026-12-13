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

package com.xilinx.rapidwright.placer.cellplacer.db;

/** A free slice available to the placer. */
public final class SliceSite {

    private final int column;

    private final int row;

    private final int lane;

    /**
     * @param column Tile column
     * @param row    Tile row
     * @param lane   Index of the slice among those of its tile
     */
    public SliceSite(int column, int row, int lane) {
        this.column = column;
        this.row = row;
        this.lane = lane;
    }

    public int getColumn() {
        return column;
    }

    public int getRow() {
        return row;
    }

    public int getLane() {
        return lane;
    }
}
