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


package com.xilinx.rapidwright.placer.cellplacer.db;

import java.util.ArrayList;
import java.util.List;

import com.xilinx.rapidwright.placer.cellplacer.db.PlaceNetlist.CellPositions;
import com.xilinx.rapidwright.placer.cellplacer.db.SliceFabric.SliceSite;
import com.xilinx.rapidwright.placer.cellplacer.db.SliceOccupancy.SliceRules;

/**
 * The placement being improved by the detailed placer: which BEL every movable
 * cell is on, kept together with the slice occupancy and the wirelength.
 * "Slice" arguments are indices of free slices of the fabric.
 */
public final class BelPlace {

    /** A BEL of a slice */
    public static final class Location {

        public final int slice;

        public final int bel;

        public Location(int slice, int bel) {
            this.slice = slice;
            this.bel = bel;
        }
    }

    private final PlaceNetlist netlist;

    private final SliceFabric fabric;

    private final SliceRules rules;

    private final SliceOccupancy occupancy;

    private final IncrementalHPWL wirelength;

    private final int[] sliceOfCell;

    private final int[] belOfCell;

    public BelPlace(PlaceNetlist netlist, SliceFabric fabric, SliceRules rules,
            List<Slot> slots) {
        this.netlist = netlist;
        this.fabric = fabric;
        this.rules = rules;
        occupancy = new SliceOccupancy(fabric, rules);
        sliceOfCell = new int[netlist.getNumMovable()];
        belOfCell = new int[netlist.getNumMovable()];
        double[] x = netlist.getInitialPositions().copyX();
        double[] y = netlist.getInitialPositions().copyY();
        for (int cell = 0; cell < sliceOfCell.length; cell++) {
            SliceSite site = slots.get(cell).getSite();
            sliceOfCell[cell] = occupancy.indexOf(site);
            belOfCell[cell] = slots.get(cell).getBEL();
            occupancy.set(sliceOfCell[cell], netlist.getType(cell), belOfCell[cell], cell);
            x[cell] = site.getColumn();
            y[cell] = site.getRow();
        }
        wirelength = new IncrementalHPWL(netlist, x, y);
    }

    public PlaceNetlist getNetlist() {
        return netlist;
    }

    public SliceFabric getFabric() {
        return fabric;
    }

    public SliceRules getRules() {
        return rules;
    }

    public SliceOccupancy getOccupancy() {
        return occupancy;
    }

    public IncrementalHPWL getWirelength() {
        return wirelength;
    }

    public int getNumCells() {
        return sliceOfCell.length;
    }

    public int sliceOf(int cell) {
        return sliceOfCell[cell];
    }

    public int belOf(int cell) {
        return belOfCell[cell];
    }

    public Location locationOf(int cell) {
        return new Location(sliceOfCell[cell], belOfCell[cell]);
    }

    /** @return The cell on a BEL that could hold {@code cell}, or -1 if free */
    public int occupantAt(int cell, int slice, int bel) {
        return occupancy.get(slice, netlist.getType(cell), bel);
    }

    /** Whether the slice rules allow the cell on the BEL once leaving is gone. */
    public boolean isLegal(int cell, int slice, int bel, int leaving) {
        return occupancy.accepts(slice, netlist.getType(cell), cell, bel, leaving);
    }

    /** Wirelength change if the cell alone moved to the slice. */
    public double moveChange(int cell, int slice) {
        SliceSite site = occupancy.getSite(slice);
        return wirelength.moveDelta(cell, site.getColumn(), site.getRow());
    }

    /** Takes the cell off its BEL, to be followed by {@link #put}. */
    public void lift(int cell) {
        occupancy.set(sliceOfCell[cell], netlist.getType(cell), belOfCell[cell], -1);
    }

    public void put(int cell, Location target) {
        SliceSite site = occupancy.getSite(target.slice);
        occupancy.set(target.slice, netlist.getType(cell), target.bel, cell);
        sliceOfCell[cell] = target.slice;
        belOfCell[cell] = target.bel;
        wirelength.move(cell, site.getColumn(), site.getRow());
    }

    /** Puts the cell on the BEL, moving any cell there to where this one was. */
    public void moveOrSwap(int cell, Location target) {
        int other = occupantAt(cell, target.slice, target.bel);
        Location origin = locationOf(cell);
        lift(cell);
        if (other >= 0) {
            lift(other);
            put(other, origin);
        }
        put(cell, target);
    }

    public double getHPWL() {
        double[] x = new double[netlist.getNumVertices()];
        double[] y = new double[x.length];
        for (int vertex = 0; vertex < x.length; vertex++) {
            x[vertex] = wirelength.getX(vertex);
            y[vertex] = wirelength.getY(vertex);
        }
        return netlist.getHPWL(new CellPositions(x, y));
    }

    public List<Slot> getSlots() {
        List<Slot> slots = new ArrayList<>(sliceOfCell.length);
        for (int cell = 0; cell < sliceOfCell.length; cell++) {
            slots.add(new Slot(occupancy.getSite(sliceOfCell[cell]), belOfCell[cell]));
        }
        return slots;
    }

    /** A BEL of a slice of the fabric. */
    public static final class Slot {

        private final SliceSite site;

        private final int bel;

        public Slot(SliceSite site, int bel) {
            this.site = site;
            this.bel = bel;
        }

        public SliceSite getSite() {
            return site;
        }

        public int getBEL() {
            return bel;
        }
    }
}
