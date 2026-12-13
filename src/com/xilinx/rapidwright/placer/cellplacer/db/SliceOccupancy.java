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
}
