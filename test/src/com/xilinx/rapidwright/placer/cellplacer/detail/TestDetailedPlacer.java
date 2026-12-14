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

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;

import com.xilinx.rapidwright.placer.cellplacer.db.BelPlace.Slot;
import com.xilinx.rapidwright.placer.cellplacer.db.IncrementalHPWL;
import com.xilinx.rapidwright.placer.cellplacer.db.PlaceDB;
import com.xilinx.rapidwright.placer.cellplacer.db.PlaceNetlist;
import com.xilinx.rapidwright.placer.cellplacer.db.PlaceNetlist.CellPositions;
import com.xilinx.rapidwright.placer.cellplacer.db.PlaceNetlist.ResourceType;
import com.xilinx.rapidwright.placer.cellplacer.db.SliceFabric;
import com.xilinx.rapidwright.placer.cellplacer.db.SliceFabric.SliceSite;
import com.xilinx.rapidwright.placer.cellplacer.db.SliceOccupancy.SliceRules;
import com.xilinx.rapidwright.placer.cellplacer.db.TestSliceRules;
import com.xilinx.rapidwright.placer.cellplacer.detail.SetMatching.AssignmentSolver;
import com.xilinx.rapidwright.placer.cellplacer.legalize.LegalizeOptions;
import com.xilinx.rapidwright.placer.cellplacer.legalize.Legalizer;
import com.xilinx.rapidwright.util.ParallelismTools;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

public class TestDetailedPlacer {

    private static double cheapest(double[][] cost, int row, boolean[] used) {
        if (row == cost.length) {
            return 0;
        }
        double best = Double.POSITIVE_INFINITY;
        for (int j = 0; j < used.length; j++) {
            if (!used[j]) {
                used[j] = true;
                best = Math.min(best, cost[row][j] + cheapest(cost, row + 1, used));
                used[j] = false;
            }
        }
        return best;
    }

    @Test
    public void testAssignmentIsOptimal() {
        Random random = new Random(1);
        for (int trial = 0; trial < 200; trial++) {
            int rows = 1 + random.nextInt(5);
            double[][] cost = new double[rows][rows + random.nextInt(3)];
            for (double[] row : cost) {
                for (int j = 0; j < row.length; j++) {
                    row[j] = random.nextInt(41) - 20;
                }
            }
            int[] columns = AssignmentSolver.solve(cost);
            double total = 0;
            Set<Integer> distinct = new HashSet<>();
            for (int i = 0; i < rows; i++) {
                total += cost[i][columns[i]];
                distinct.add(columns[i]);
            }
            Assertions.assertEquals(rows, distinct.size());
            Assertions.assertEquals(cheapest(cost, 0, new boolean[cost[0].length]), total);
        }
    }

    private static PlaceNetlist randomProblem(Random random, int movable, int size) {
        PlaceNetlist.Builder builder = PlaceNetlist.builder();
        for (int v = 0; v < movable; v++) {
            builder.addMovable(v % 2 == 0 ? ResourceType.LUT : ResourceType.FF, 0, 0);
        }
        for (int v = 0; v < 20; v++) {
            builder.addFixed(random.nextInt(size), random.nextInt(size));
        }
        for (int e = 0; e < movable * 2; e++) {
            for (int pin = 0; pin < 2 + random.nextInt(4); pin++) {
                builder.connect("n" + e, random.nextInt(movable + 20));
            }
        }
        return builder.build();
    }

    @Test
    public void testDeltasMatchRecomputation() {
        Random random = new Random(2);
        PlaceNetlist problem = randomProblem(random, 40, 6);
        double[] x = problem.getInitialPositions().copyX();
        double[] y = problem.getInitialPositions().copyY();
        IncrementalHPWL wirelength = new IncrementalHPWL(problem, x, y);
        for (int trial = 0; trial < 2000; trial++) {
            int a = random.nextInt(40);
            int b = random.nextInt(40);
            double before = problem.getHPWL(new CellPositions(x, y));
            if (trial % 2 == 0) {
                double px = random.nextInt(6);
                double py = random.nextInt(6);
                double delta = wirelength.moveDelta(a, px, py);
                wirelength.move(a, px, py);
                Assertions.assertEquals(problem.getHPWL(new CellPositions(x, y)), before + delta);
            } else if (a != b) {
                double delta = wirelength.swapDelta(a, b);
                double ax = x[a];
                double ay = y[a];
                wirelength.move(a, x[b], y[b]);
                wirelength.move(b, ax, ay);
                Assertions.assertEquals(problem.getHPWL(new CellPositions(x, y)), before + delta);
            }
        }
    }

    @Test
    public void testImprovesAndStaysLegal() {
        int size = 12;
        List<SliceSite> sites = new ArrayList<>();
        for (int row = 0; row < size; row++) {
            for (int column = 0; column < size; column++) {
                sites.add(new SliceSite(column, row, 0));
            }
        }
        SliceFabric fabric = new SliceFabric(size, size, 1, sites);
        int movable = 600;
        PlaceNetlist problem = randomProblem(new Random(3), movable, size);
        SliceRules rules = TestSliceRules.random(problem, new Random(4));
        List<Slot> start = place(problem, fabric, rules, false);
        Assumptions.assumeTrue(ParallelismTools.getParallel(), "Parallelism is disabled");
        List<Slot> result;
        try {
            ParallelismTools.setParallel(false);
            result = place(problem, fabric, rules, true);
            ParallelismTools.setParallel(true);
            for (int run = 0; run < 3; run++) {
                List<Slot> parallel = place(problem, fabric, rules, true);
                for (int v = 0; v < movable; v++) {
                    Assertions.assertEquals(result.get(v).getSite(), parallel.get(v).getSite());
                    Assertions.assertEquals(result.get(v).getBEL(), parallel.get(v).getBEL());
                }
            }
        } finally {
            ParallelismTools.setParallel(true);
        }

        Assertions.assertTrue(length(problem, result) < length(problem, start));
        TestSliceRules.assertLegal(problem, rules, result);
    }

    /** Legalizes, then optionally runs the detailed placer. */
    private static List<Slot> place(PlaceNetlist problem, SliceFabric fabric, SliceRules rules,
            boolean detail) {
        PlaceDB database = new PlaceDB(problem, fabric, rules);
        database.setGlobalPositions(problem.getInitialPositions());
        new Legalizer(new LegalizeOptions()).run(database);
        if (detail) {
            new DetailedPlacer(new DetailedPlaceOptions()).run(database);
        }
        return database.getPlacement().getSlots();
    }

    private static double length(PlaceNetlist problem, List<Slot> slots) {
        double[] x = problem.getInitialPositions().copyX();
        double[] y = problem.getInitialPositions().copyY();
        for (int v = 0; v < slots.size(); v++) {
            x[v] = slots.get(v).getSite().getColumn();
            y[v] = slots.get(v).getSite().getRow();
        }
        return problem.getHPWL(new CellPositions(x, y));
    }
}
