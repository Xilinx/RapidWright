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

package com.xilinx.rapidwright.placer.cellplacer.db;

import java.util.Optional;

import com.xilinx.rapidwright.design.Cell;

/**
 * Slice resources the placer can move. A slice has eight letters (A-H), and the
 * placer uses one BEL of each type per letter, so a BEL index is a letter.
 */
public enum ResourceType {
    LUT("6LUT"),
    FF("FF");

    /** BELs of one type that the placer uses in a slice */
    public static final int BELS_PER_SLICE = 8;

    private final String belSuffix;

    ResourceType(String belSuffix) {
        this.belSuffix = belSuffix;
    }

    public String getBELName(int bel) {
        return (char) ('A' + bel) + belSuffix;
    }

    public static Optional<ResourceType> of(Cell cell) {
        String type = cell.getType();
        if (type.length() == 4 && type.startsWith("LUT")) {
            return Optional.of(LUT);
        }
        switch (type) {
        case "FDRE":
        case "FDSE":
        case "FDCE":
        case "FDPE":
            return Optional.of(FF);
        default:
            return Optional.empty();
        }
    }
}
