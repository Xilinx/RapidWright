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

/**
 * Settings of detailed placement. The defaults are those the placer was tuned with for
 * UltraScale+ and Versal.
 */
public final class DetailedPlaceOptions {

    /** Passes of swapping and matching, at most */
    public int maxPasses = 40;

    /** A pass that shortens the wirelength by less than this fraction is the last */
    public double minImprovement = 5e-4;

    /** Distance in tiles global swap searches around the best place of a cell */
    public int swapRadius = 5;

    /** Cells global swap evaluates concurrently */
    public int swapBatchSize = 256;

    /** Distance in slices from which a matching group gathers cells */
    public int matchingRadius = 8;

    public int matchingMaxCells = 48;

    public int matchingMaxFreeBELs = 24;

    /** Matching groups solved concurrently */
    public int matchingBatchSize = 64;
}
