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

import java.util.Arrays;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

import com.xilinx.rapidwright.placer.cellplacer.db.PlaceNetlist.ResourceType;
import com.xilinx.rapidwright.placer.cellplacer.db.SliceFabric.SliceSite;

/** Which cell is on each BEL of each free slice of a fabric. */
public final class SliceOccupancy {

    private final SliceFabric fabric;

    private final SliceRules rules;

    private final int[][] siteAt;

    private final Map<SliceSite, Integer> indices = new IdentityHashMap<>();

    /** Vertex on each BEL, indexed by site, type and BEL, or -1 */
    private final int[][][] occupant;

    public SliceOccupancy(SliceFabric fabric, SliceRules rules) {
        this.fabric = fabric;
        this.rules = rules;
        siteAt = fabric.createSiteGrid();
        List<SliceSite> sites = fabric.getSites();
        for (int i = 0; i < sites.size(); i++) {
            indices.put(sites.get(i), i);
        }
        occupant = new int[sites.size()][ResourceType.values().length]
                [ResourceType.BELS_PER_SLICE];
        for (int[][] slice : occupant) {
            for (int[] bels : slice) {
                Arrays.fill(bels, -1);
            }
        }
    }

    public int getNumSites() {
        return occupant.length;
    }

    public SliceSite getSite(int site) {
        return fabric.getSites().get(site);
    }

    public int indexOf(SliceSite site) {
        return indices.get(site);
    }

    /** Columns of the site grid */
    public int getColumns() {
        return siteAt.length;
    }

    /** Rows of the site grid: tile rows times lanes */
    public int getRows() {
        return fabric.getRows() * fabric.getLanes();
    }

    /** @return The site at a grid position, or -1 if there is no free slice */
    public int siteAt(int column, int row) {
        return siteAt[column][row];
    }

    /** @return The vertex on the BEL, or -1 */
    public int get(int site, ResourceType type, int bel) {
        return occupant[site][type.ordinal()][bel];
    }

    public void set(int site, ResourceType type, int bel, int v) {
        occupant[site][type.ordinal()][bel] = v;
    }

    /** Whether the slice has no cell of the type */
    public boolean isEmpty(int site, ResourceType type) {
        for (int v : occupant[site][type.ordinal()]) {
            if (v >= 0) {
                return false;
            }
        }
        return true;
    }

    /** Whether v may sit on the BEL once leaving is gone. */
    public boolean accepts(int site, ResourceType type, int v, int bel, int leaving) {
        return rules.fits(v, bel, occupant[site][type.ordinal()], leaving);
    }

    /**
     * Which cells may share a slice. The placer does no packing: a slice takes one
     * LUT and one flip-flop per letter, and all its flip-flops have the same control
     * set. That is always legal, at the cost of using more slices than packing would.
     */
    public static final class SliceRules {

        private final int[] controlSet;

        /** @param controlSet Control set id of each movable flip-flop, -1 for LUTs */
        public SliceRules(int[] controlSet) {
            this.controlSet = controlSet;
        }

        /**
         * @param cell    A movable cell
         * @param bel     BEL index in a slice, of the type of the cell
         * @param bels    Cell on each BEL of that type in the slice, or -1
         * @param leaving A cell to treat as absent, or -1
         * @return Whether the cell may be put on the BEL
         */
        public boolean fits(int cell, int bel, int[] bels, int leaving) {
            for (int i = 0; i < bels.length; i++) {
                int other = bels[i];
                if (other < 0 || other == cell || other == leaving) {
                    continue;
                }
                if (i == bel || controlSet[cell] >= 0 && controlSet[other] != controlSet[cell]) {
                    return false;
                }
            }
            return true;
        }

        /** Flip-flops of one control set are interchangeable, as are all LUTs. */
        public int getControlSet(int cell) {
            return controlSet[cell];
        }
    }
}
