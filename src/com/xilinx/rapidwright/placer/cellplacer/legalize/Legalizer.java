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

package com.xilinx.rapidwright.placer.cellplacer.legalize;

import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.stream.IntStream;

import com.xilinx.rapidwright.placer.cellplacer.db.Fabric;
import com.xilinx.rapidwright.placer.cellplacer.db.PlacementDatabase;
import com.xilinx.rapidwright.placer.cellplacer.db.PlacementNetlist;
import com.xilinx.rapidwright.placer.cellplacer.db.PlacementStage;
import com.xilinx.rapidwright.placer.cellplacer.db.Positions;
import com.xilinx.rapidwright.placer.cellplacer.db.ResourceType;
import com.xilinx.rapidwright.placer.cellplacer.db.SliceOccupancy;
import com.xilinx.rapidwright.placer.cellplacer.db.SliceRules;
import com.xilinx.rapidwright.placer.cellplacer.db.Slot;

/**
 * Snaps the global placement onto BELs, greedily: every cell takes the nearest
 * slice that has a BEL the slice rules allow, and is not moved again. LUTs go
 * first, then flip-flops, each from left to right.
 */
public final class Legalizer implements PlacementStage {

    @Override
    public String getName() {
        return "Legalized";
    }

    @Override
    public Positions run(PlacementDatabase database) {
        database.setSlots(legalize(database.getNetlist(), database.getFabric(),
                database.getGlobalPositions(), database.getRules()));
        return database.getPlacedPositions();
    }

    private static List<Slot> legalize(PlacementNetlist netlist, Fabric fabric, Positions target,
            SliceRules rules) {
        SliceOccupancy slices = new SliceOccupancy(fabric, rules);
        Slot[] slots = new Slot[netlist.getNumMovable()];
        for (ResourceType type : ResourceType.values()) {
            int[] cells = IntStream.range(0, slots.length)
                    .filter(cell -> netlist.getType(cell) == type)
                    .boxed()
                    .sorted(Comparator.<Integer>comparingDouble(target::getX)
                            .thenComparingInt(cell -> cell))
                    .mapToInt(Integer::intValue)
                    .toArray();
            for (int cell : cells) {
                slots[cell] = new Search(fabric, slices, type, cell, target).run();
                slices.set(slices.indexOf(slots[cell].getSite()), type, slots[cell].getBEL(),
                        cell);
            }
        }
        return Arrays.asList(slots);
    }

    /** Looks outwards from where one cell wants to be, column by column. */
    private static final class Search {

        private final SliceOccupancy slices;

        private final ResourceType type;

        private final int cell;

        private final double x;

        private final double y;

        /** Slices per tile: the slice grid has that many rows per tile row */
        private final int lanes;

        private Slot best;

        private double bestDistance = Double.MAX_VALUE;

        Search(Fabric fabric, SliceOccupancy slices, ResourceType type, int cell,
                Positions target) {
            this.slices = slices;
            this.type = type;
            this.cell = cell;
            this.x = target.getX(cell);
            this.y = target.getY(cell);
            this.lanes = fabric.getLanes();
        }

        Slot run() {
            int column = (int) Math.round(x);
            int reach = slices.getColumns() + slices.getRows();
            // Stop once a whole column is farther than the best slice found
            for (int dx = 0; dx < reach && dx - 1 < bestDistance; dx++) {
                searchColumn(column - dx);
                if (dx > 0) {
                    searchColumn(column + dx);
                }
            }
            if (best == null) {
                throw new IllegalStateException("ERROR: No legal slice left for a " + type);
            }
            return best;
        }

        private void searchColumn(int column) {
            if (column < 0 || column >= slices.getColumns()) {
                return;
            }
            int row = (int) Math.round(y * lanes);
            for (int dy = 0; dy < slices.getRows()
                    && Math.abs(column - x) + (double) dy / lanes - 1 < bestDistance; dy++) {
                consider(column, row - dy);
                consider(column, row + dy);
            }
        }

        private void consider(int column, int gridRow) {
            if (gridRow < 0 || gridRow >= slices.getRows()) {
                return;
            }
            int slice = slices.siteAt(column, gridRow);
            double distance = Math.abs(column - x) + Math.abs((double) gridRow / lanes - y);
            if (slice < 0 || distance >= bestDistance) {
                return;
            }
            int bel = findBEL(slice);
            if (bel >= 0) {
                best = new Slot(slices.getSite(slice), bel);
                bestDistance = distance;
            }
        }

        /** @return A BEL of the slice that takes the cell, or -1 */
        private int findBEL(int slice) {
            for (int bel = 0; bel < ResourceType.BELS_PER_SLICE; bel++) {
                if (slices.accepts(slice, type, cell, bel, -1)) {
                    return bel;
                }
            }
            return -1;
        }
    }
}
