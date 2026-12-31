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

import java.util.Arrays;
import java.util.stream.IntStream;

import com.xilinx.rapidwright.placer.cellplacer.db.BelPlace;
import com.xilinx.rapidwright.placer.cellplacer.db.BelPlace.Location;
import com.xilinx.rapidwright.placer.cellplacer.db.IncrementalHPWL;
import com.xilinx.rapidwright.placer.cellplacer.db.PlaceNetlist.ResourceType;
import com.xilinx.rapidwright.placer.cellplacer.db.SliceOccupancy;
import com.xilinx.rapidwright.placer.cellplacer.util.ParallelUtils.ParallelLoops;

/**
 * Moves one cell at a time towards where its nets want it (after FastDP).
 * <p>
 * A cell's wires are shortest at the median of the other pins of its nets. For
 * each cell, the slices around that point are searched for the change that
 * shortens the wirelength most: either moving to a free BEL, or swapping with the
 * cell on a used one.
 * <p>
 * To run in parallel, a batch of cells searches at once while nothing moves. The
 * moves found are then made one by one, in cell order. An earlier move can spoil
 * a later one, so those cells search again until none are left.
 */
final class GlobalSwap {

    private final DetailedPlaceOptions options;

    /** Changes smaller than this are not worth making */
    private static final double MIN_GAIN = 1e-9;

    private static final double ILLEGAL = Double.POSITIVE_INFINITY;

    private final BelPlace placement;

    GlobalSwap(BelPlace placement, DetailedPlaceOptions options) {
        this.options = options;
        this.placement = placement;
    }

    /** A change a cell would like to make. */
    private static final class Move {

        private final Location target;

        /** The cell to swap with, or -1 */
        private final int other;

        Move(Location target, int other) {
            this.target = target;
            this.other = other;
        }
    }

    void run() {
        int cells = placement.getNumCells();
        for (int first = 0; first < cells; first += options.swapBatchSize) {
            int end = Math.min(first + options.swapBatchSize, cells);
            improve(IntStream.range(first, end).toArray());
        }
    }

    private void improve(int[] batch) {
        int[] cells = batch;
        // The first move of a round is never spoilt, so this ends
        while (cells.length > 0) {
            Move[] moves = findMoves(cells);
            cells = makeMoves(cells, moves);
        }
    }

    /** Searches for all cells at once. Changes nothing. */
    private Move[] findMoves(int[] cells) {
        Move[] moves = new Move[cells.length];
        ParallelLoops.forRange(cells.length, 4, i -> moves[i] = findBestMove(cells[i]));
        return moves;
    }

    /** @return The cells whose move was no longer good when its turn came */
    private int[] makeMoves(int[] cells, Move[] moves) {
        int[] spoilt = new int[cells.length];
        int count = 0;
        for (int i = 0; i < cells.length; i++) {
            if (moves[i] == null) {
                continue;
            }
            if (isStillGood(cells[i], moves[i])) {
                placement.moveOrSwap(cells[i], moves[i].target);
            } else {
                spoilt[count++] = cells[i];
            }
        }
        return Arrays.copyOf(spoilt, count);
    }

    private boolean isStillGood(int cell, Move move) {
        Location target = move.target;
        return placement.occupantAt(cell, target.slice, target.bel) == move.other
                && target.slice != placement.sliceOf(cell)
                && wirelengthChange(cell, target.slice, target.bel) < -MIN_GAIN;
    }

    /**
     * @return The change in wirelength of putting the cell on the BEL, swapping
     *         with its occupant if any, or ILLEGAL if the slice rules forbid it
     */
    private double wirelengthChange(int cell, int slice, int bel) {
        int other = placement.occupantAt(cell, slice, bel);
        if (other < 0) {
            return placement.isLegal(cell, slice, bel, -1)
                    ? placement.moveChange(cell, slice) : ILLEGAL;
        }
        boolean legal = placement.isLegal(cell, slice, bel, other) && placement
                .isLegal(other, placement.sliceOf(cell), placement.belOf(cell), cell);
        return legal ? placement.getWirelength().swapDelta(cell, other) : ILLEGAL;
    }

    /** @return The move that shortens the wirelength most, or null */
    private Move findBestMove(int cell) {
        IncrementalHPWL wirelength = placement.getWirelength();
        double[] columns = wirelength.optimalInterval(cell, true);
        double[] rows = wirelength.optimalInterval(cell, false);
        if (columns == null) {
            return null;
        }
        // The point of the optimal region nearest to where the cell is
        double x = wirelength.getX(cell);
        double y = wirelength.getY(cell);
        double targetX = Math.max(columns[0], Math.min(x, columns[1]));
        double targetY = Math.max(rows[0], Math.min(y, rows[1]));
        if (targetX == x && targetY == y) {
            return null;
        }
        return searchAround(cell, (int) Math.round(targetX), (int) Math.round(targetY));
    }

    private Move searchAround(int cell, int column, int row) {
        SliceOccupancy slices = placement.getOccupancy();
        // The slice grid has one row for each slice of a tile
        int lanes = placement.getFabric().getLanes();
        int gridRow = row * lanes;
        int lastColumn = Math.min(slices.getColumns() - 1, column + options.swapRadius);
        int lastRow = Math.min(slices.getRows() - 1,
                gridRow + (options.swapRadius + 1) * lanes - 1);
        Move best = null;
        double bestChange = -MIN_GAIN;
        for (int c = Math.max(0, column - options.swapRadius); c <= lastColumn; c++) {
            for (int r = Math.max(0, gridRow - options.swapRadius * lanes); r <= lastRow; r++) {
                int slice = slices.siteAt(c, r);
                if (slice < 0 || slice == placement.sliceOf(cell)) {
                    continue;
                }
                boolean triedFreeBEL = false;
                for (int bel = 0; bel < ResourceType.BELS_PER_SLICE; bel++) {
                    int other = placement.occupantAt(cell, slice, bel);
                    // Free BELs of a slice are alike in wirelength: try one
                    if (other < 0 && triedFreeBEL) {
                        continue;
                    }
                    double change = wirelengthChange(cell, slice, bel);
                    triedFreeBEL |= other < 0 && change != ILLEGAL;
                    if (change < bestChange) {
                        bestChange = change;
                        best = new Move(new Location(slice, bel), other);
                    }
                }
            }
        }
        return best;
    }
}
