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

package com.xilinx.rapidwright.placer.cellplacer.report;

import java.util.Collections;

/**
 * Prints the log of a placement run: a banner for every step, whose name then
 * prefixes its lines. Tables are printed as they are.
 */
public final class ConsoleProgress implements PlacementListener {

    private static final int BANNER_WIDTH = 60;

    private String step = "placer";

    @Override
    public void beginStep(String name) {
        step = name;
        String rule = String.join("", Collections.nCopies(BANNER_WIDTH, "#"));
        int inside = BANNER_WIDTH - 2;
        int left = (inside + name.length()) / 2;
        System.out.println(rule);
        System.out.println(String.format("#%-" + inside + "s#",
                String.format("%" + left + "s", name)));
        System.out.println(rule);
    }

    @Override
    public void log(String line) {
        boolean table = line.startsWith("+") || line.startsWith("|");
        System.out.println(table ? line : "[" + step + "] " + line);
    }

    /** The console shows the log only; snapshots are for drawing */
    @Override
    public void update(Stage stage, int step, double hpwl, double overflow, double[] x,
            double[] y) {
    }
}
