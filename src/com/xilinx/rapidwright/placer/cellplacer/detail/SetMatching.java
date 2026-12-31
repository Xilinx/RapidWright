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
import java.util.Arrays;
import java.util.List;

import com.xilinx.rapidwright.placer.cellplacer.db.BelPlace;
import com.xilinx.rapidwright.placer.cellplacer.db.BelPlace.Location;
import com.xilinx.rapidwright.placer.cellplacer.db.PlaceNetlist.ResourceType;
import com.xilinx.rapidwright.placer.cellplacer.db.SliceFabric.SliceSite;
import com.xilinx.rapidwright.placer.cellplacer.db.SliceOccupancy;
import com.xilinx.rapidwright.placer.cellplacer.db.SliceOccupancy.SliceRules;
import com.xilinx.rapidwright.placer.cellplacer.util.ParallelUtils.ParallelLoops;

/**
 * Reshuffles small groups of nearby cells at once, which single swaps cannot.
 * <p>
 * The cells of a group share no net, so moving one does not change what another
 * costs. Their best arrangement on their own BELs and a few free ones nearby is
 * then an assignment problem, solved exactly.
 * <p>
 * Groups are gathered one after another, and those of a batch share no net and no
 * slice, so a batch is solved in parallel.
 */
final class SetMatching {

    private final DetailedPlaceOptions options;

    /** Cost of a BEL a cell may not use, larger than any wirelength change */
    private static final double FORBIDDEN = 1e12;

    private final BelPlace placement;

    /** Cells already in a group during this run */
    private boolean[] grouped;

    /** Number of the last batch to use each net */
    private final int[] batchOfNet;

    /** Number of the last batch to use each slice, for each resource type */
    private final int[][] batchOfSlice;

    private int batchNumber;

    SetMatching(BelPlace placement, DetailedPlaceOptions options) {
        this.options = options;
        this.placement = placement;
        int slices = placement.getOccupancy().getNumSites();
        batchOfNet = new int[placement.getNetlist().getNumNets()];
        batchOfSlice = new int[ResourceType.values().length][slices];
    }

    /** Cells that may trade places, and the BELs open to them. */
    private static final class Group {

        private final List<Integer> cells = new ArrayList<>();

        /** The BEL of each cell, in order, followed by the free ones */
        private final List<Location> bels = new ArrayList<>();

        /** cost[cell][bel] is the wirelength change of that choice */
        private double[][] cost;

        private int[] chosenBEL;
    }

    void run() {
        grouped = new boolean[placement.getNumCells()];
        List<Integer> waiting = new ArrayList<>(placement.getNumCells());
        for (int cell = 0; cell < placement.getNumCells(); cell++) {
            waiting.add(cell);
        }
        while (!waiting.isEmpty()) {
            waiting = runRound(waiting);
        }
    }

    /** @return Cells that clashed with a batch and must wait for the next round */
    private List<Integer> runRound(List<Integer> cells) {
        List<Integer> waiting = new ArrayList<>();
        List<Group> batch = new ArrayList<>();
        batchNumber++;
        for (int cell : cells) {
            if (grouped[cell]) {
                continue;
            }
            Group group = gather(cell);
            if (group == null) {
                waiting.add(cell);
                continue;
            }
            batch.add(group);
            if (batch.size() == options.matchingBatchSize) {
                reassign(batch);
                batchNumber++;
            }
        }
        reassign(batch);
        return waiting;
    }

    /** Solves the groups of a batch together and applies what gains. */
    private void reassign(List<Group> batch) {
        ParallelLoops.forRange(batch.size(), 1, i -> solve(batch.get(i)));
        batch.forEach(this::apply);
        batch.clear();
    }

    /**
     * Collects cells around the first that share no net and can trade places with
     * it, then free BELs they could use.
     *
     * @return null if the batch already uses the slice or a net of the first cell
     */
    private Group gather(int first) {
        int type = placement.getNetlist().getType(first).ordinal();
        int home = placement.sliceOf(first);
        if (batchOfSlice[type][home] == batchNumber || !claimNets(first)) {
            return null;
        }
        Group group = new Group();
        add(group, first);
        List<Location> freeBELs = new ArrayList<>();
        SliceSite site = placement.getOccupancy().getSite(home);
        int lanes = placement.getFabric().getLanes();
        int column = site.getColumn();
        int row = site.getRow() * lanes + site.getLane();
        // Rings of growing distance around the first cell
        for (int distance = 0; distance <= options.matchingRadius
                && group.cells.size() < options.matchingMaxCells; distance++) {
            for (int dx = -distance; dx <= distance; dx++) {
                int dy = distance - Math.abs(dx);
                collect(group, freeBELs, column + dx, row - dy);
                if (dy != 0) {
                    collect(group, freeBELs, column + dx, row + dy);
                }
            }
        }
        // Claim the slices only now, as a group may use several BELs of one
        group.bels.forEach(bel -> batchOfSlice[type][bel.slice] = batchNumber);
        freeBELs.forEach(bel -> batchOfSlice[type][bel.slice] = batchNumber);
        group.bels.addAll(freeBELs);
        return group;
    }

    private void add(Group group, int cell) {
        grouped[cell] = true;
        group.cells.add(cell);
        group.bels.add(placement.locationOf(cell));
    }

    /** Takes what the group can use from the slice at a grid position. */
    private void collect(Group group, List<Location> freeBELs, int column, int row) {
        SliceOccupancy slices = placement.getOccupancy();
        if (column < 0 || column >= slices.getColumns() || row < 0 || row >= slices.getRows()) {
            return;
        }
        int slice = slices.siteAt(column, row);
        int first = group.cells.get(0);
        ResourceType type = placement.getNetlist().getType(first);
        if (slice < 0 || batchOfSlice[type.ordinal()][slice] == batchNumber) {
            return;
        }
        boolean tookFreeBEL = false;
        for (int bel = 0; bel < ResourceType.BELS_PER_SLICE; bel++) {
            int cell = slices.get(slice, type, bel);
            if (cell < 0) {
                if (!tookFreeBEL && freeBELs.size() < options.matchingMaxFreeBELs
                        && placement.isLegal(first, slice, bel, -1)) {
                    freeBELs.add(new Location(slice, bel));
                    tookFreeBEL = true;
                }
            } else if (group.cells.size() < options.matchingMaxCells && !grouped[cell]
                    && canTrade(cell, first) && claimNets(cell)) {
                add(group, cell);
            }
        }
    }

    /** Flip-flops trade only with those of the same control set. */
    private boolean canTrade(int cell, int other) {
        SliceRules rules = placement.getRules();
        return rules.getControlSet(cell) == rules.getControlSet(other);
    }

    /** Reserves the nets of the cell, unless the batch already has one of them. */
    private boolean claimNets(int cell) {
        int[] nets = placement.getWirelength().getNets(cell);
        if (Arrays.stream(nets).anyMatch(net -> batchOfNet[net] == batchNumber)) {
            return false;
        }
        for (int net : nets) {
            batchOfNet[net] = batchNumber;
        }
        return true;
    }

    private void solve(Group group) {
        if (group.cells.size() == 1 && group.bels.size() == 1) {
            return;
        }
        group.cost = new double[group.cells.size()][group.bels.size()];
        for (int i = 0; i < group.cells.size(); i++) {
            int cell = group.cells.get(i);
            for (int j = 0; j < group.bels.size(); j++) {
                Location bel = group.bels.get(j);
                int leaving = placement.occupantAt(cell, bel.slice, bel.bel);
                group.cost[i][j] = placement.isLegal(cell, bel.slice, bel.bel, leaving)
                        ? placement.moveChange(cell, bel.slice) : FORBIDDEN;
            }
        }
        group.chosenBEL = AssignmentSolver.solve(group.cost);
    }

    private void apply(Group group) {
        if (group.chosenBEL == null) {
            return;
        }
        double gain = 0;
        for (int i = 0; i < group.chosenBEL.length; i++) {
            gain -= group.cost[i][group.chosenBEL[i]];
        }
        if (gain <= 1e-9) {
            return;
        }
        group.cells.forEach(placement::lift);
        for (int i = 0; i < group.chosenBEL.length; i++) {
            placement.put(group.cells.get(i), group.bels.get(group.chosenBEL[i]));
        }
    }

    /** Minimum cost assignment of rows to distinct columns (Hungarian method). */
    static final class AssignmentSolver {

        private AssignmentSolver() {
        }

        /**
         * @param cost cost[row][column], with at least as many columns as rows
         * @return The column of each row
         */
        static int[] solve(double[][] cost) {
            int rows = cost.length;
            int columns = rows == 0 ? 0 : cost[0].length;
            double[] rowPotential = new double[rows + 1];
            double[] columnPotential = new double[columns + 1];
            int[] rowOf = new int[columns + 1];
            int[] previous = new int[columns + 1];
            for (int row = 1; row <= rows; row++) {
                rowOf[0] = row;
                int column = 0;
                double[] slack = new double[columns + 1];
                boolean[] visited = new boolean[columns + 1];
                Arrays.fill(slack, Double.POSITIVE_INFINITY);
                while (rowOf[column] != 0) {
                    visited[column] = true;
                    int current = rowOf[column];
                    double delta = Double.POSITIVE_INFINITY;
                    int next = 0;
                    for (int j = 1; j <= columns; j++) {
                        if (visited[j]) {
                            continue;
                        }
                        double reduced = cost[current - 1][j - 1] - rowPotential[current]
                                - columnPotential[j];
                        if (reduced < slack[j]) {
                            slack[j] = reduced;
                            previous[j] = column;
                        }
                        if (slack[j] < delta) {
                            delta = slack[j];
                            next = j;
                        }
                    }
                    for (int j = 0; j <= columns; j++) {
                        if (visited[j]) {
                            rowPotential[rowOf[j]] += delta;
                            columnPotential[j] -= delta;
                        } else {
                            slack[j] -= delta;
                        }
                    }
                    column = next;
                }
                while (column != 0) {
                    rowOf[column] = rowOf[previous[column]];
                    column = previous[column];
                }
            }
            int[] result = new int[rows];
            for (int j = 1; j <= columns; j++) {
                if (rowOf[j] != 0) {
                    result[rowOf[j] - 1] = j - 1;
                }
            }
            return result;
        }
    }
}
