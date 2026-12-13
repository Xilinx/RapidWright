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
import java.util.List;

import com.xilinx.rapidwright.placer.cellplacer.db.BelPlacement.Slot;
import com.xilinx.rapidwright.placer.cellplacer.db.PlacementDatabase;
import com.xilinx.rapidwright.placer.cellplacer.db.PlacementNetlist;
import com.xilinx.rapidwright.placer.cellplacer.db.ResourceType;
import com.xilinx.rapidwright.placer.cellplacer.db.SliceFabric;
import com.xilinx.rapidwright.placer.cellplacer.db.SliceFabric.SliceSite;
import com.xilinx.rapidwright.placer.cellplacer.db.SliceRules;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

public class TestLegalizer {

    /** One slice per tile of a single row */
    private static SliceFabric row(int columns) {
        List<SliceSite> sites = new ArrayList<>();
        for (int column = 0; column < columns; column++) {
            sites.add(new SliceSite(column, 0, 0));
        }
        return new SliceFabric(columns, 1, 1, sites);
    }

    private static List<Slot> legalize(PlacementNetlist netlist, SliceFabric fabric,
            int[] controlSets) {
        PlacementDatabase database =
                new PlacementDatabase(netlist, fabric, new SliceRules(controlSets));
        database.setGlobalPositions(netlist.getInitialPositions());
        new Legalizer(new LegalizeOptions()).run(database);
        return database.getPlacement().getSlots();
    }

    @Test
    public void testPrefersWirelengthOverDistance() {
        PlacementNetlist.Builder builder = PlacementNetlist.builder();
        for (int i = 0; i < 2; i++) {
            builder.addMovable(ResourceType.FF, 5, 0);
        }
        builder.connect("n", 1).connect("n", builder.addFixed(9, 0));
        // The first cell takes the slice at 5; the second goes to the pin it connects to, at 9
        List<Slot> slots = legalize(builder.build(), row(11), new int[] {0, 1});
        Assertions.assertEquals(9, slots.get(1).getSite().getColumn());
    }

    @Test
    public void testFillsAnOpenSliceBeforeOpeningOne() {
        PlacementNetlist.Builder builder = PlacementNetlist.builder();
        builder.addMovable(ResourceType.FF, 0, 0);
        builder.addMovable(ResourceType.FF, 3, 0);
        List<Slot> slots = legalize(builder.build(), row(5), new int[] {0, 0});
        Assertions.assertEquals(slots.get(0).getSite(), slots.get(1).getSite());
        Assertions.assertNotEquals(slots.get(0).getBEL(), slots.get(1).getBEL());
    }
}
