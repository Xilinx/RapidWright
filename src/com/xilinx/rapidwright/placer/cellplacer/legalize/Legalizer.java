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

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.stream.IntStream;

import com.xilinx.rapidwright.placer.cellplacer.db.BelPlacement.Slot;
import com.xilinx.rapidwright.placer.cellplacer.db.CellPositions;
import com.xilinx.rapidwright.placer.cellplacer.db.IncrementalWirelength;
import com.xilinx.rapidwright.placer.cellplacer.db.PlacementDatabase;
import com.xilinx.rapidwright.placer.cellplacer.db.PlacementNetlist;
import com.xilinx.rapidwright.placer.cellplacer.db.PlacementStage;
import com.xilinx.rapidwright.placer.cellplacer.db.ResourceType;
import com.xilinx.rapidwright.placer.cellplacer.db.SliceFabric;
import com.xilinx.rapidwright.placer.cellplacer.db.SliceOccupancy;
import com.xilinx.rapidwright.placer.cellplacer.db.SliceRules;

/**
 * Snaps the global placement onto BELs, one cell at a time from left to right.
 * Of the nearest slices that the slice rules allow, a cell
 * takes the one that adds the least wirelength, and is not moved again.
 * <p>
 * A slice has one control set, so flip-flops of many control sets can use up the
 * slices nearby and push later ones far away. Opening a slice for flip-flops is
 * therefore penalized, which fills the open slices first.
 */
public final class Legalizer implements PlacementStage {

    private final LegalizeOptions options;

    public Legalizer(LegalizeOptions options) {
        this.options = options;
    }

    @Override
    public String getName() {
        return "Legalized";
    }

    @Override
    public CellPositions run(PlacementDatabase database) {
        database.setSlots(legalize(database.getNetlist(), database.getFabric(),
                database.getGlobalPositions(), database.getRules()));
        return database.getPlacedPositions();
    }

    private List<Slot> legalize(PlacementNetlist netlist, SliceFabric fabric, CellPositions target,
            SliceRules rules) {
        SliceOccupancy slices = new SliceOccupancy(fabric, rules);
        // Cells still to be legalized count where global placement put them
        IncrementalWirelength wirelength =
                new IncrementalWirelength(netlist, target.copyX(), target.copyY());
        Slot[] slots = new Slot[netlist.getNumMovable()];
        int[] cells = IntStream.range(0, slots.length)
                .boxed()
                .sorted(Comparator.<Integer>comparingDouble(target::getX)
                        .thenComparingInt(cell -> cell))
                .mapToInt(Integer::intValue)
                .toArray();
        for (int cell : cells) {
            ResourceType type = netlist.getType(cell);
            Candidate best = null;
            double bestCost = Double.MAX_VALUE;
            Search search = new Search(fabric, slices, type, cell, target, options.candidateSlices);
            for (Candidate candidate : search.run()) {
                Slot slot = candidate.slot;
                double cost = wirelength.moveDelta(cell, slot.getSite().getColumn(),
                        slot.getSite().getRow());
                if (type == ResourceType.FF && slices.isEmpty(candidate.slice, type)) {
                    cost += options.openSliceCost;
                }
                if (cost < bestCost) {
                    best = candidate;
                    bestCost = cost;
                }
            }
            if (best == null) {
                throw new IllegalStateException("ERROR: No legal slice left for a " + type);
            }
            slots[cell] = best.slot;
            slices.set(best.slice, type, best.slot.getBEL(), cell);
            wirelength.move(cell, best.slot.getSite().getColumn(), best.slot.getSite().getRow());
        }
        return Arrays.asList(slots);
    }

    /** A BEL that can take a cell, in a slice some distance from where it wants to be */
    private static final class Candidate {

        private final int slice;

        private final Slot slot;

        private final double distance;

        Candidate(int slice, Slot slot, double distance) {
            this.slice = slice;
            this.slot = slot;
            this.distance = distance;
        }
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

        /** The nearest candidates so far, nearest first */
        private final List<Candidate> nearest = new ArrayList<>();

        private final int count;

        /** A slice must be nearer than this to become a candidate */
        private double limit = Double.MAX_VALUE;

        Search(SliceFabric fabric, SliceOccupancy slices, ResourceType type, int cell,
                CellPositions target, int count) {
            this.count = count;
            this.slices = slices;
            this.type = type;
            this.cell = cell;
            this.x = target.getX(cell);
            this.y = target.getY(cell);
            this.lanes = fabric.getLanes();
        }

        List<Candidate> run() {
            int column = (int) Math.round(x);
            int reach = slices.getColumns() + slices.getRows();
            // Stop once a whole column is too far away
            for (int dx = 0; dx < reach && dx - 1 < limit; dx++) {
                searchColumn(column - dx);
                if (dx > 0) {
                    searchColumn(column + dx);
                }
            }
            return nearest;
        }

        private void searchColumn(int column) {
            if (column < 0 || column >= slices.getColumns()) {
                return;
            }
            int row = (int) Math.round(y * lanes);
            for (int dy = 0; dy < slices.getRows()
                    && Math.abs(column - x) + (double) dy / lanes - 1 < limit; dy++) {
                consider(column, row - dy);
                if (dy > 0) {
                    consider(column, row + dy);
                }
            }
        }

        private void consider(int column, int gridRow) {
            if (gridRow < 0 || gridRow >= slices.getRows()) {
                return;
            }
            int slice = slices.siteAt(column, gridRow);
            double distance = Math.abs(column - x) + Math.abs((double) gridRow / lanes - y);
            if (slice < 0 || distance >= limit) {
                return;
            }
            int bel = findBEL(slice);
            if (bel < 0) {
                return;
            }
            int index = nearest.size();
            while (index > 0 && nearest.get(index - 1).distance > distance) {
                index--;
            }
            Slot slot = new Slot(slices.getSite(slice), bel);
            nearest.add(index, new Candidate(slice, slot, distance));
            if (nearest.size() > count) {
                nearest.remove(count);
            }
            if (nearest.size() == count) {
                limit = nearest.get(count - 1).distance;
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
