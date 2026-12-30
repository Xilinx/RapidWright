/*
 *
 * Copyright (c) 2026, Advanced Micro Devices, Inc.
 * All rights reserved.
 *
 * Author: Chris Lavin, Advanced Micro Devices, Inc.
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
package com.xilinx.rapidwright.design.xdc;

import java.util.List;

/** Text with the results of commands in it, e.g. the word {@code [get_cells u0]/C}. */
final class XdcText {
    final List<Object> parts;
    /** Whether it is a script or expression, else a word */
    final boolean isScript;

    XdcText(List<Object> parts, boolean isScript) {
        this.parts = parts;
        this.isScript = isScript;
    }

    @Override
    public String toString() {
        StringBuilder sb = new StringBuilder();
        for (Object p : parts) sb.append(XdcInterpreter.toText(p));
        return sb.toString();
    }
}
