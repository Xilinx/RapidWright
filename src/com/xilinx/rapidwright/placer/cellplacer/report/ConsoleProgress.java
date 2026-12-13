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

import com.xilinx.rapidwright.util.MessageGenerator;

/**
 * Prints the log of a placement run: a RapidWright header for every step, whose
 * name then prefixes its lines. Tables are printed as they are.
 */
public final class ConsoleProgress implements PlacementListener {

    private String step = "placer";

    @Override
    public void beginStep(String name, String title) {
        step = name;
        MessageGenerator.printHeader(title);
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
