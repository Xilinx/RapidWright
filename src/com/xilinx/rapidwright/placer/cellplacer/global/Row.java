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

/** A placement row: a horizontal band with the intervals of it that hold sites. */
public final class Row {

    final double y;

    final double height;

    final double sitePitch;

    final List<double[]> spans;

    /**
     * @param y         Lower edge of the row
     * @param height    Height of the row
     * @param sitePitch Width of one site
     * @param spans     {start, end} of each contiguous run of sites
     */
    public Row(double y, double height, double sitePitch, List<double[]> spans) {
        this.y = y;
        this.height = height;
        this.sitePitch = sitePitch;
        this.spans = spans;
    }
}
