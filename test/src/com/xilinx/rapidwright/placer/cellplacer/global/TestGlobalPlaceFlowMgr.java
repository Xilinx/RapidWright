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


package com.xilinx.rapidwright.placer.cellplacer.global;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.TreeSet;

import com.xilinx.rapidwright.placer.cellplacer.global.GlobalPlaceData.Box;
import com.xilinx.rapidwright.placer.cellplacer.global.GlobalPlaceData.CellGroup;
import com.xilinx.rapidwright.placer.cellplacer.global.GlobalPlaceData.GlobalPlaceNetlist;
import com.xilinx.rapidwright.placer.cellplacer.global.GlobalPlaceData.Row;
import com.xilinx.rapidwright.util.ParallelismTools;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

/**
 * Guards global placement against unintended changes: the expected values are
 * its own results on generated designs.
 */
public class TestGlobalPlaceFlowMgr {

    @Test
    public void testRowsAndObstacles() {
        assertPlacement(3000, 2, false, GlobalPlaceOptions.InitialNetModel.STAR, 0.8,
                283909.4364620555, 0.07064348219674128);
    }

    @Test
    public void testB2BStart() {
        assertPlacement(1000, 3, false, GlobalPlaceOptions.InitialNetModel.BOTH, 1.0,
                54841.16288369253, 0.1414124411837575);
    }

    @Test
    public void testFPGAShapedRows() {
        assertPlacement(2000, 9, true, GlobalPlaceOptions.InitialNetModel.STAR, 0.9,
                17981.081604116265, 0.059998993558776144);
    }

    @Test
    public void testPlacementDoesNotDependOnThreads() {
        Assumptions.assumeTrue(ParallelismTools.getParallel(), "Parallelism is disabled");
        try {
            ParallelismTools.setParallel(false);
            double[][] serial = place();
            ParallelismTools.setParallel(true);
            for (int run = 0; run < 3; run++) {
                double[][] parallel = place();
                Assertions.assertArrayEquals(serial[0], parallel[0]);
                Assertions.assertArrayEquals(serial[1], parallel[1]);
            }
        } finally {
            ParallelismTools.setParallel(true);
        }
    }

    /** Large enough for every stage to split its work. */
    private static double[][] place() {
        GlobalPlaceOptions options = options(0.9);
        return new GlobalPlaceFlowMgr(generate(12000, 5, false), options,
                (stage, step, hpwl, overflow, x, y) -> { }).place();
    }

    private static GlobalPlaceOptions options(double densityLimit) {
        GlobalPlaceOptions options = new GlobalPlaceOptions();
        options.densityLimit = densityLimit;
        // Cover the refinement too, which the placer leaves off
        options.refineIterations = 10;
        options.refineGridFactor = 3;
        return options;
    }

    private static void assertPlacement(int cells, long seed, boolean fpga,
            GlobalPlaceOptions.InitialNetModel model, double density, double expectedHPWL,
            double expectedOverflow) {
        double[] last = new double[2];
        GlobalPlaceOptions options = options(density);
        options.initialNetModel = model;
        new GlobalPlaceFlowMgr(generate(cells, seed, fpga), options,
                (stage, step, hpwl, overflow, x, y) -> {
            last[0] = hpwl;
            last[1] = overflow;
        }).place();
        Assertions.assertEquals(expectedHPWL, last[0], 1e-9 * expectedHPWL);
        Assertions.assertEquals(expectedOverflow, last[1], 1e-12);
    }

    /**
     * Rows with gaps, fixed pads and weighted nets with pin offsets. FPGA shaped
     * designs have unit rows of single site spans and cells of fractional area.
     */
    private static GlobalPlaceData generate(int cells, long seed, boolean fpga) {
        Random r = new Random(seed);
        double rowHeight = fpga ? 1 : 8;
        double width = fpga ? Math.ceil(Math.sqrt(cells) * 1.2)
                : Math.ceil(Math.sqrt(cells * 3.5 * rowHeight) * 1.4);
        double height = Math.ceil(width / rowHeight) * rowHeight;
        int numRows = (int) (height / rowHeight);
        List<Box> macros = new ArrayList<>();
        for (int i = 0; i < (fpga ? 0 : 4); i++) {
            double w = Math.floor(width * (0.05 + 0.1 * r.nextDouble()));
            double h = rowHeight * (1 + r.nextInt(Math.max(1, numRows / 8)));
            double x = Math.floor(r.nextDouble() * (width - w));
            double y = rowHeight * r.nextInt(Math.max(1, numRows - (int) (h / rowHeight)));
            macros.add(new Box(x, y, x + w, y + h));
        }
        List<Row> rows = new ArrayList<>();
        for (int i = 0; i < numRows; i++) {
            List<double[]> spans = new ArrayList<>();
            if (fpga) {
                for (int c = 0; c + 1 <= width; c += 2) {
                    if (c % 14 != 6) {
                        spans.add(new double[] {c, c + 1});
                    }
                }
            } else if (i % 5 == 2) {
                spans.add(new double[] {0, Math.floor(width * 0.4)});
                spans.add(new double[] {Math.floor(width * 0.5), width});
            } else {
                spans.add(new double[] {0, width});
            }
            rows.add(new Row(i * rowHeight, rowHeight, 1.0, spans));
        }

        int numVertices = cells + 4 + cells / 50;
        GlobalPlaceNetlist.Builder netlist = GlobalPlaceNetlist.builder();
        double[] cellWidth = new double[cells];
        double[] cellHeight = new double[cells];
        double[] area = new double[cells];
        for (int v = 0; v < numVertices; v++) {
            boolean movable = v < cells;
            double w = fpga ? 1 : 1 + r.nextInt(4);
            double x = 0;
            double y = 0;
            if (!movable) {
                x = r.nextDouble() * width;
                y = r.nextDouble() * height;
                if (fpga) {
                    x = Math.floor(x);
                    y = Math.floor(y);
                }
            }
            netlist.addVertex(x, y, movable);
            if (movable) {
                cellWidth[v] = w;
                cellHeight[v] = rowHeight;
                area[v] = fpga ? 0.125 : w * rowHeight;
            }
        }
        for (int e = 0; e < (int) (cells * 1.2); e++) {
            int pins = r.nextInt(10) == 0 ? 3 + r.nextInt(18) : 2 + r.nextInt(3);
            TreeSet<Integer> members = new TreeSet<>();
            int center = r.nextInt(cells);
            members.add(center);
            while (members.size() < pins) {
                members.add(r.nextInt(8) == 0 ? r.nextInt(numVertices)
                        : Math.floorMod(center + r.nextInt(41) - 20, cells));
            }
            double[] offsetX = new double[pins];
            double[] offsetY = new double[pins];
            double weight = r.nextInt(5) == 0 ? 2.0 : 1.0;
            for (int q = 0; q < pins; q++) {
                offsetX[q] = fpga ? 0.5 : r.nextInt(3) * 0.5;
                offsetY[q] = fpga ? 0.5 : r.nextInt(9);
            }
            netlist.addNet(members.stream().mapToInt(Integer::intValue).toArray(), offsetX,
                    offsetY, weight);
        }
        int[] all = new int[cells];
        for (int i = 0; i < cells; i++) {
            all[i] = i;
        }
        return new GlobalPlaceData(netlist.build(), cellWidth, cellHeight, area,
                new Box(0, 0, width, height),
                Collections.singletonList(new CellGroup(all, rows, macros)));
    }
}
