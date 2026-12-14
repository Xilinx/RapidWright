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
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

import com.xilinx.rapidwright.placer.cellplacer.db.BelPlace.Slot;
import com.xilinx.rapidwright.placer.cellplacer.db.PlaceNetlist.ResourceType;
import com.xilinx.rapidwright.placer.cellplacer.db.SliceOccupancy.SliceRules;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

public class TestSliceRules {

    /** Random control sets for the flip-flops of a netlist. */
    public static SliceRules random(PlaceNetlist netlist, Random random) {
        int[] controlSet = new int[netlist.getNumMovable()];
        for (int v = 0; v < controlSet.length; v++) {
            controlSet[v] = netlist.getType(v) == ResourceType.FF ? random.nextInt(3) : -1;
        }
        return new SliceRules(controlSet);
    }

    /** Adds the cells one by one, checking that the rules accept each. */
    public static void assertLegal(PlaceNetlist netlist, SliceRules rules, List<Slot> slots) {
        Map<String, int[]> slices = new HashMap<>();
        for (int v = 0; v < slots.size(); v++) {
            Slot slot = slots.get(v);
            int[] bels = slices.computeIfAbsent(netlist.getType(v) + " "
                    + slot.getSite().getColumn() + "," + slot.getSite().getRow(), k -> empty());
            Assertions.assertTrue(rules.fits(v, slot.getBEL(), bels, -1), "cell " + v);
            bels[slot.getBEL()] = v;
        }
    }

    private static int[] empty() {
        int[] bels = new int[ResourceType.BELS_PER_SLICE];
        Arrays.fill(bels, -1);
        return bels;
    }

    @Test
    public void testOneCellPerBELAndOneControlSetPerSlice() {
        SliceRules rules = new SliceRules(new int[] {0, 0, 1});
        int[] bels = empty();
        bels[0] = 0;

        Assertions.assertFalse(rules.fits(1, 0, bels, -1));
        Assertions.assertTrue(rules.fits(1, 1, bels, -1));
        Assertions.assertFalse(rules.fits(2, 1, bels, -1));
        Assertions.assertTrue(rules.fits(2, 1, bels, 0));
    }
}
