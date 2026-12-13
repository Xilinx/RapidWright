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

package com.xilinx.rapidwright.placer.cellplacer.db;

import java.util.List;

/**
 * The one database all stages of the cell placer share. It holds the problem (the
 * netlist, the free slices and the slice rules) and the current placement, which
 * the global placer starts, the legalizer makes legal and the detailed placer
 * improves.
 */
public final class PlacementDatabase {

    private final PlacementNetlist netlist;

    private final Fabric fabric;

    private final SliceRules rules;

    private Positions globalPositions;

    private BelPlacement placement;

    public PlacementDatabase(PlacementNetlist netlist, Fabric fabric, SliceRules rules) {
        this.netlist = netlist;
        this.fabric = fabric;
        this.rules = rules;
    }

    public PlacementNetlist getNetlist() {
        return netlist;
    }

    public Fabric getFabric() {
        return fabric;
    }

    public SliceRules getRules() {
        return rules;
    }

    /** Where global placement wants each cell */
    public Positions getGlobalPositions() {
        return require(globalPositions, "global placement");
    }

    public void setGlobalPositions(Positions positions) {
        globalPositions = positions;
    }

    /** Puts every movable cell on a BEL. */
    public void setSlots(List<Slot> slots) {
        placement = new BelPlacement(netlist, fabric, rules, slots);
    }

    /** The legal placement, changed in place by the detailed placer */
    public BelPlacement getPlacement() {
        return require(placement, "legalization");
    }

    /** @return Where every vertex is in the legal placement */
    public Positions getPlacedPositions() {
        Positions initial = netlist.getInitialPositions();
        double[] x = initial.copyX();
        double[] y = initial.copyY();
        List<Slot> slots = getPlacement().getSlots();
        for (int v = 0; v < slots.size(); v++) {
            x[v] = slots.get(v).getSite().getColumn();
            y[v] = slots.get(v).getSite().getRow();
        }
        return new Positions(x, y);
    }

    private static <T> T require(T value, String stage) {
        if (value == null) {
            throw new IllegalStateException("ERROR: Run " + stage + " first");
        }
        return value;
    }
}
