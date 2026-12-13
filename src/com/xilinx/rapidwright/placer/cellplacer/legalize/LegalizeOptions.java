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

package com.xilinx.rapidwright.placer.cellplacer.legalize;

/**
 * Settings of legalization. The defaults are those the placer was tuned with for
 * UltraScale+ and Versal.
 */
public final class LegalizeOptions {

    /** Nearest legal slices a cell chooses from */
    public int candidateSlices = 32;

    /** Extra cost, in tiles of wirelength, of the first flip-flop of a slice */
    public double openSliceCost = 8;
}
