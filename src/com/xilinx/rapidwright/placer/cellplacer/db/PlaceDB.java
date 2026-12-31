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

import java.util.List;

import com.xilinx.rapidwright.placer.cellplacer.db.BelPlace.Slot;
import com.xilinx.rapidwright.placer.cellplacer.db.PlaceNetlist.CellPositions;
import com.xilinx.rapidwright.placer.cellplacer.db.SliceOccupancy.SliceRules;

/**
 * The one database all stages of the cell placer share. It holds the problem (the
 * netlist, the free slices and the slice rules) and the current placement, which
 * the global placer starts, the legalizer makes legal and the detailed placer
 * improves.
 */
public final class PlaceDB {

    private final PlaceNetlist netlist;

    private final SliceFabric fabric;

    private final SliceRules rules;

    private CellPositions globalPositions;

    private BelPlace placement;

    public PlaceDB(PlaceNetlist netlist, SliceFabric fabric, SliceRules rules) {
        this.netlist = netlist;
        this.fabric = fabric;
        this.rules = rules;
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

    /** Where global placement wants each cell */
    public CellPositions getGlobalPositions() {
        return require(globalPositions, "global placement");
    }

    public void setGlobalPositions(CellPositions positions) {
        globalPositions = positions;
    }

    /** Puts every movable cell on a BEL. */
    public void setSlots(List<Slot> slots) {
        placement = new BelPlace(netlist, fabric, rules, slots);
    }

    /** The legal placement, changed in place by the detailed placer */
    public BelPlace getPlacement() {
        return require(placement, "legalization");
    }

    /** @return Where every vertex is in the legal placement */
    public CellPositions getPlacedPositions() {
        CellPositions initial = netlist.getInitialPositions();
        double[] x = initial.copyX();
        double[] y = initial.copyY();
        List<Slot> slots = getPlacement().getSlots();
        for (int v = 0; v < slots.size(); v++) {
            x[v] = slots.get(v).getSite().getColumn();
            y[v] = slots.get(v).getSite().getRow();
        }
        return new CellPositions(x, y);
    }

    private static <T> T require(T value, String stage) {
        if (value == null) {
            throw new IllegalStateException("ERROR: Run " + stage + " first");
        }
        return value;
    }

    /** One step of the placement flow, working on the shared database. */
    public interface PlaceStage {

        /** @return Where every vertex is once the stage is done */
        CellPositions run(PlaceDB database);
    }
}
