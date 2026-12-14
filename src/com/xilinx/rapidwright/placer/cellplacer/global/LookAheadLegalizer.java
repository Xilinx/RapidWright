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

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.function.IntToDoubleFunction;

import com.xilinx.rapidwright.placer.cellplacer.global.GlobalPlaceData.Box;
import com.xilinx.rapidwright.placer.cellplacer.global.GlobalPlaceData.CellGroup;
import com.xilinx.rapidwright.placer.cellplacer.global.GlobalPlaceData.Row;
import com.xilinx.rapidwright.placer.cellplacer.global.LegalizeArea.BinGrid;
import com.xilinx.rapidwright.placer.cellplacer.global.LegalizeArea.BinGrid.BinRegion;
import com.xilinx.rapidwright.placer.cellplacer.global.LegalizeArea.CumulativeArea;
import com.xilinx.rapidwright.placer.cellplacer.global.LegalizeArea.PlaceRows;
import com.xilinx.rapidwright.placer.cellplacer.util.ParallelUtils.ParallelLoops;
import com.xilinx.rapidwright.placer.cellplacer.util.ParallelUtils.ParallelSort;
import com.xilinx.rapidwright.util.ParallelismTools;

/**
 * Look-ahead legalization of one cell group: clusters of overfilled bins
 * are grown until their density fits, then recursively split between a cut of
 * the cells and a cut of the area, with nonlinear scaling on each side. Port of
 * KTPlace simpl_lal.cc.
 */
final class LookAheadLegalizer {

    /** Blocks smaller than this are not worth splitting across threads */
    private static final int PARALLEL_CELLS = 512;

    private final int[] cells;

    private final double[] width;

    private final double[] height;

    private final double[] area;

    private final List<Box> obstacles;

    private final Box die;

    private final GlobalPlaceOptions options;

    private final double densityLimit;

    private final PlaceRows freeSpace;

    private BinGrid grid;

    LookAheadLegalizer(GlobalPlaceData design, CellGroup group,
            GlobalPlaceOptions options, double densityLimit) {
        this.cells = group.cells;
        this.width = design.width;
        this.height = design.height;
        this.area = design.area;
        this.obstacles = group.obstacles;
        this.die = design.die;
        this.options = options;
        this.densityLimit = densityLimit;
        this.freeSpace = new PlaceRows(group.rows, group.obstacles);
        buildGrid(defaultBinsPerAxis(design.binsPerAxis));
    }

    private int defaultBinsPerAxis(int suggested) {
        if (options.binsPerAxis > 0) {
            return options.binsPerAxis;
        }
        return suggested > 0 ? suggested
                : (int) Math.max(16.0,
                        Math.min(Math.sqrt(Math.max(cells.length, 1) / 51.0), 256.0));
    }

    private void buildGrid(int perAxis) {
        grid = new BinGrid(die, perAxis);
        double smallestSite = Double.MAX_VALUE;
        for (Row row : freeSpace.rows) {
            if (!(row.height > 0.0) || !(row.sitePitch > 0.0)) {
                continue;
            }
            smallestSite = Math.min(smallestSite, row.sitePitch * row.height);
            for (double[] span : row.spans) {
                grid.deposit(new Box(span[0], row.y, span[1], row.y + row.height));
            }
        }
        double sliver = smallestSite < Double.MAX_VALUE ? 1e-3 * smallestSite : 0.0;
        for (int k = 0; k < grid.size(); k++) {
            if (grid.available[k] < sliver) {
                grid.available[k] = 0.0;
            }
        }
    }

    /** Multiplies the number of bins per axis. */
    void refineGrid(int factor) {
        buildGrid(grid.nx * factor);
    }

    double getAvailableArea() {
        double total = 0.0;
        for (double a : grid.available) {
            total += a;
        }
        return total;
    }

    /** Cell area in excess of what the bins may hold. */
    double getExcessArea(double[] x, double[] y) {
        double[] occupancy = new double[grid.size()];
        for (int i : cells) {
            occupancy[binOf(x, y, i)] += area[i];
        }
        double excess = 0.0;
        for (int k = 0; k < occupancy.length; k++) {
            excess += Math.max(occupancy[k] - densityLimit * grid.available[k], 0.0);
        }
        return excess;
    }

    private double centre(double[] pos, int i, boolean horizontal) {
        return pos[i] + 0.5 * (horizontal ? width[i] : height[i]);
    }

    private int binOf(double[] x, double[] y, int i) {
        return grid.getBin(centre(x, i, true), centre(y, i, false));
    }

    private double density(double[] occupancy, BinRegion r) {
        double used = grid.sum(occupancy, r);
        double room = grid.sum(grid.available, r);
        if (room > 0.0) {
            return used / room;
        }
        return used > 0.0 ? Double.POSITIVE_INFINITY : 0.0;
    }

    /** State shared by the regions of one legalization pass. */
    private final class Pass {

        private final double[] x;

        private final double[] y;

        private final IntList[] members = new IntList[grid.size()];

        private final int[] bin = new int[width.length];

        private final double[] occupancy = new double[grid.size()];

        private final int[] taken = new int[width.length];

        Pass(double[] x, double[] y) {
            this.x = x;
            this.y = y;
            Arrays.setAll(members, k -> new IntList());
            for (int i : cells) {
                int k = binOf(x, y, i);
                bin[i] = k;
                members[k].add(i);
                occupancy[k] += area[i];
            }
        }

        void legalizeRegion(BinRegion bins, int turn) {
            IntList inside = new IntList();
            for (int iy = bins.y0; iy <= bins.y1; iy++) {
                for (int ix = bins.x0; ix <= bins.x1; ix++) {
                    int k = grid.at(ix, iy);
                    for (int m = 0; m < members[k].size; m++) {
                        int i = members[k].values[m];
                        if (bin[i] == k && taken[i] != turn) {
                            taken[i] = turn;
                            inside.add(i);
                        }
                    }
                }
            }
            int[] regionCells = Arrays.copyOf(inside.values, inside.size);
            split(new Block(grid.getBox(bins), 1, true, regionCells.clone(),
                    grid.sum(grid.available, bins)), x, y);
            for (int i : regionCells) {
                int k = binOf(x, y, i);
                if (k != bin[i]) {
                    occupancy[bin[i]] -= area[i];
                    occupancy[k] += area[i];
                    bin[i] = k;
                    members[k].add(i);
                }
            }
        }
    }

    /** Spreads the cells of the group, updating x and y in place. */
    void legalize(double[] x, double[] y) {
        Pass pass = new Pass(x, y);
        List<BinRegion> batch = new ArrayList<>();
        List<BinRegion> reaches = new ArrayList<>();
        List<Integer> turns = new ArrayList<>();
        int turn = 0;
        for (BinRegion cluster : overfilledClusters(pass.occupancy)) {
            BinRegion bins = grow(cluster, pass.occupancy);
            BinRegion reach = reachOf(bins);
            // Regions whose neighborhoods are disjoint are independent
            if (reaches.stream().anyMatch(reach::touches)) {
                runBatch(pass, batch, turns);
                batch.clear();
                reaches.clear();
                turns.clear();
                bins = grow(cluster, pass.occupancy);
            }
            batch.add(bins);
            reaches.add(reachOf(bins));
            turns.add(++turn);
        }
        runBatch(pass, batch, turns);
        clampToDie(x, y);
    }

    /** Regions of a batch share no bins, so they may run concurrently. */
    private void runBatch(Pass pass, List<BinRegion> batch, List<Integer> turns) {
        ParallelLoops.forRange(batch.size(), 1,
                b -> pass.legalizeRegion(batch.get(b), turns.get(b)));
    }

    private BinRegion reachOf(BinRegion r) {
        return new BinRegion(Math.max(r.x0 - 1, 0), Math.min(r.x1 + 1, grid.nx - 1),
                Math.max(r.y0 - 1, 0), Math.min(r.y1 + 1, grid.ny - 1));
    }

    private List<BinRegion> overfilledClusters(double[] occupancy) {
        boolean[] over = new boolean[grid.size()];
        for (int k = 0; k < grid.size(); k++) {
            over[k] = occupancy[k] > densityLimit * grid.available[k];
        }
        int[][] steps = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
        List<BinRegion> regions = new ArrayList<>();
        ArrayDeque<Integer> frontier = new ArrayDeque<>();
        for (int seed = 0; seed < grid.size(); seed++) {
            if (!over[seed]) {
                continue;
            }
            over[seed] = false;
            frontier.push(seed);
            int x0 = seed % grid.nx;
            int x1 = x0;
            int y0 = seed / grid.nx;
            int y1 = y0;
            while (!frontier.isEmpty()) {
                int k = frontier.pop();
                int ix = k % grid.nx;
                int iy = k / grid.nx;
                x0 = Math.min(x0, ix);
                x1 = Math.max(x1, ix);
                y0 = Math.min(y0, iy);
                y1 = Math.max(y1, iy);
                for (int[] step : steps) {
                    int nx = ix + step[0];
                    int ny = iy + step[1];
                    if (nx < 0 || ny < 0 || nx >= grid.nx || ny >= grid.ny) {
                        continue;
                    }
                    int kk = grid.at(nx, ny);
                    if (over[kk]) {
                        over[kk] = false;
                        frontier.push(kk);
                    }
                }
            }
            regions.add(new BinRegion(x0, x1, y0, y1));
        }
        return regions;
    }

    /** Extends one side at a time, towards the sparsest, until it fits. */
    private BinRegion grow(BinRegion r, double[] occupancy) {
        while (density(occupancy, r) > densityLimit) {
            BinRegion[] wider = {
                    new BinRegion(Math.max(r.x0 - 1, 0), r.x1, r.y0, r.y1),
                    new BinRegion(r.x0, Math.min(r.x1 + 1, grid.nx - 1), r.y0, r.y1),
                    new BinRegion(r.x0, r.x1, Math.max(r.y0 - 1, 0), r.y1),
                    new BinRegion(r.x0, r.x1, r.y0, Math.min(r.y1 + 1, grid.ny - 1))};
            BinRegion best = null;
            double bestDensity = Double.POSITIVE_INFINITY;
            for (BinRegion w : wider) {
                if (w.getNumBins() == r.getNumBins()) {
                    continue;
                }
                double d = density(occupancy, w);
                if (best == null || d < bestDensity) {
                    best = w;
                    bestDensity = d;
                }
            }
            if (best == null) {
                break;
            }
            r = best;
        }
        return r;
    }

    /** A rectangle and the cells to be spread over it. */
    private static final class Block {

        private final Box box;

        private final int level;

        private final boolean vertical;

        private final int[] cells;

        private final double regionRoom;

        Block(Box box, int level, boolean vertical, int[] cells, double regionRoom) {
            this.box = box;
            this.level = level;
            this.vertical = vertical;
            this.cells = cells;
            this.regionRoom = regionRoom;
        }
    }

    /** A slice of a box perpendicular to the cut, and the cells assigned to it. */
    private static final class Stripe {

        private final double start;

        private final double end;

        private final double capacity;

        private final IntList cells = new IntList();

        private double used;

        Stripe(double start, double end, double capacity) {
            this.start = start;
            this.end = end;
            this.capacity = capacity;
        }
    }

    private void split(Block region, double[] x, double[] y) {
        if (region.level >= options.maxLevel || region.cells.length <= options.minCellsToSplit) {
            return;
        }
        boolean vertical = region.vertical;
        double[] pos = vertical ? x : y;
        int[] sorted = region.cells;
        sort(sorted, i -> centre(pos, i, vertical));
        double cellArea = 0.0;
        for (int i : sorted) {
            cellArea += area[i];
        }
        int m = 0;
        double lowArea = 0.0;
        while (m + 1 < sorted.length && (m == 0 || lowArea < 0.5 * cellArea)) {
            lowArea += area[sorted[m++]];
        }
        int[] low = Arrays.copyOfRange(sorted, 0, m);
        int[] high = Arrays.copyOfRange(sorted, m, sorted.length);

        Box box = region.box;
        double lo = vertical ? box.xl : box.yl;
        double hi = vertical ? box.xh : box.yh;
        CumulativeArea room = freeSpace.getProfile(box, vertical);
        double share = cellArea > 0.0 ? lowArea / cellArea : 0.5;
        double cutline = room.getTotal() > 0.0 ? room.getCoordinateAt(share * room.getTotal())
                : lo + share * (hi - lo);

        Box lowBox = vertical ? new Box(box.xl, box.yl, cutline, box.yh)
                : new Box(box.xl, box.yl, box.xh, cutline);
        Box highBox = vertical ? new Box(cutline, box.yl, box.xh, box.yh)
                : new Box(box.xl, cutline, box.xh, box.yh);

        // The two sides hold different cells
        if (sorted.length < PARALLEL_CELLS) {
            nonlinearScale(low, lowBox, vertical, cutline, true, pos, region.regionRoom);
            nonlinearScale(high, highBox, vertical, cutline, false, pos, region.regionRoom);
        } else {
            ParallelismTools.invokeAll(
                    () -> nonlinearScale(low, lowBox, vertical, cutline, true, pos,
                            region.regionRoom),
                    () -> nonlinearScale(high, highBox, vertical, cutline, false, pos,
                            region.regionRoom));
        }

        Block lowBlock = new Block(lowBox, region.level + 1, !vertical, low, region.regionRoom);
        Block highBlock =
                new Block(highBox, region.level + 1, !vertical, high, region.regionRoom);
        if (sorted.length < PARALLEL_CELLS) {
            split(lowBlock, x, y);
            split(highBlock, x, y);
        } else {
            ParallelismTools.invokeAll(() -> split(lowBlock, x, y), () -> split(highBlock, x, y));
        }
    }

    private List<Stripe> getStripes(Box box, boolean vertical, double cellArea,
            double regionRoom) {
        double lo = vertical ? box.xl : box.yl;
        double hi = vertical ? box.xh : box.yh;
        CumulativeArea room = freeSpace.getProfile(box, vertical);

        List<Double> edges = new ArrayList<>();
        edges.add(lo);
        edges.add(hi);
        for (Box o : obstacles) {
            if (o.xh <= box.xl || o.xl >= box.xh || o.yh <= box.yl || o.yl >= box.yh) {
                continue;
            }
            for (double edge : new double[] {vertical ? o.xl : o.yl, vertical ? o.xh : o.yh}) {
                if (edge > lo && edge < hi) {
                    edges.add(edge);
                }
            }
        }
        double[] sorted = edges.stream().mapToDouble(Double::doubleValue).sorted().distinct()
                .toArray();
        List<Double> cuts = new ArrayList<>(sorted.length);
        for (double edge : sorted) {
            cuts.add(edge);
        }

        double limit = options.stripeAreaFraction
                * (regionRoom > 0.0 ? regionRoom : room.getTotal());
        double fill = room.getTotal() > 0.0
                ? Math.min(densityLimit, cellArea / room.getTotal()) : densityLimit;
        for (int s = 0; s + 1 < cuts.size();) {
            double a = cuts.get(s);
            double b = cuts.get(s + 1);
            double here = room.getBetween(a, b);
            double mid = room.getCoordinateAt(room.getBefore(a) + 0.5 * here);
            if (here > limit && mid > a && mid < b) {
                cuts.add(s + 1, mid);
            } else {
                s++;
            }
        }

        List<Stripe> stripes = new ArrayList<>();
        for (int s = 0; s + 1 < cuts.size(); s++) {
            stripes.add(new Stripe(cuts.get(s), cuts.get(s + 1),
                    fill * room.getBetween(cuts.get(s), cuts.get(s + 1))));
        }
        return stripes;
    }

    private void nonlinearScale(int[] side, Box box, boolean vertical, double cutline,
            boolean belowCut, double[] pos, double regionRoom) {
        if (side.length == 0) {
            return;
        }
        double cellArea = 0.0;
        for (int i : side) {
            cellArea += area[i];
        }
        List<Stripe> stripes = getStripes(box, vertical, cellArea, regionRoom);
        // Farthest from the cut line first
        stripes.sort(Comparator.comparingDouble((Stripe s) -> {
            double center = 0.5 * (s.start + s.end);
            return -(belowCut ? cutline - center : center - cutline);
        }));

        int[] order = side.clone();
        sort(order, i -> {
            double c = centre(pos, i, vertical);
            return -(belowCut ? cutline - c : c - cutline);
        });
        int s = 0;
        for (int i : order) {
            while (s + 1 < stripes.size() && stripes.get(s).used >= stripes.get(s).capacity) {
                s++;
            }
            stripes.get(s).cells.add(i);
            stripes.get(s).used += area[i];
        }

        for (Stripe stripe : stripes) {
            if (stripe.cells.size == 0) {
                continue;
            }
            double lo = Double.MAX_VALUE;
            double hi = -lo;
            for (int m = 0; m < stripe.cells.size; m++) {
                double c = centre(pos, stripe.cells.values[m], vertical);
                lo = Math.min(lo, c);
                hi = Math.max(hi, c);
            }
            for (int m = 0; m < stripe.cells.size; m++) {
                int i = stripe.cells.values[m];
                double t = hi > lo ? (centre(pos, i, vertical) - lo) / (hi - lo) : 0.5;
                double size = vertical ? width[i] : height[i];
                double c = stripe.start + t * (stripe.end - stripe.start);
                pos[i] = clamp(c - 0.5 * size, stripe.start,
                        Math.max(stripe.start, stripe.end - size));
            }
        }
    }

    private static double clamp(double v, double lo, double hi) {
        return v < lo ? lo : hi < v ? hi : v;
    }

    private void clampToDie(double[] x, double[] y) {
        for (int i : cells) {
            x[i] = clamp(x[i], die.xl, Math.max(die.xl, die.xh - width[i]));
            y[i] = clamp(y[i], die.yl, Math.max(die.yl, die.yh - height[i]));
        }
    }

    /** Sorts cell indices by key, ties by index. */
    private void sort(int[] cells, IntToDoubleFunction key) {
        double[] keys = new double[cells.length];
        ParallelLoops.forRange(cells.length, PARALLEL_CELLS,
                m -> keys[m] = key.applyAsDouble(cells[m]));
        ParallelSort.byKey(cells, keys);
    }

    private static final class IntList {

        private int[] values = new int[4];

        private int size;

        void add(int value) {
            if (size == values.length) {
                values = Arrays.copyOf(values, size * 2);
            }
            values[size++] = value;
        }
    }
}
