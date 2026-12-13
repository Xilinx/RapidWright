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

package com.xilinx.rapidwright.placer.cellplacer;

import java.util.HashSet;
import java.util.Set;

import com.xilinx.rapidwright.design.Cell;
import com.xilinx.rapidwright.design.Design;
import com.xilinx.rapidwright.design.DesignTools;
import com.xilinx.rapidwright.design.Net;
import com.xilinx.rapidwright.edif.EDIFHierCellInst;
import com.xilinx.rapidwright.edif.EDIFHierPortInst;
import com.xilinx.rapidwright.edif.EDIFPortInst;
import com.xilinx.rapidwright.placer.cellplacer.db.PlacementNetlist;
import com.xilinx.rapidwright.placer.cellplacer.db.ResourceType;
import com.xilinx.rapidwright.placer.cellplacer.report.PlacementReport;
import com.xilinx.rapidwright.rwroute.RWRoute;
import com.xilinx.rapidwright.support.RapidWrightDCP;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

public class TestCellPlacer {

    @Test
    public void testBuilderDropsTrivialAndWideNets() {
        PlacementNetlist.Builder builder = PlacementNetlist.builder().maxFanout(2);
        for (int i = 0; i < 3; i++) {
            builder.connect("wide", builder.addFixed(i, 0));
        }
        builder.connect("single", 0).connect("single", 0).connect("pair", 0).connect("pair", 1);
        Assertions.assertEquals(1, builder.build().getNumNets());
    }

    /** UltraScale+ with a pblock, and Versal. */
    @ParameterizedTest
    @ValueSource(strings = {"bnn.dcp", "hwct_pr1.dcp", "two_clk_check_NetTools.dcp",
            "picoblaze_2022.2.dcp"})
    public void testPlaceAndRouteDesign(String name) {
        Design design = RapidWrightDCP.loadDCP(name);
        Set<String> cells = new HashSet<>();
        design.getCells().forEach(cell -> cells.add(cell.getName()));

        PlacementReport report = new CellPlacer().place(design);

        Assertions.assertTrue(report.getNumMovableCells() > 0);
        Assertions.assertTrue(report.getDetailedHPWL() < report.getLegalHPWL(), report.toString());
        // Global placement must not scatter the cells
        Assertions.assertTrue(report.getGlobalHPWL() < 1.5 * report.getInputHPWL(),
                report.toString());
        Set<String> bels = new HashSet<>();
        for (Cell cell : design.getCells()) {
            if (cells.contains(cell.getName())) {
                Assertions.assertTrue(cell.isPlaced(), cell.getName());
                Assertions.assertTrue(bels.add(cell.getSiteName() + "/" + cell.getBELName()));
                assertInputsConnected(design, cell);
            }
        }
        Assertions.assertEquals(cells.size(), bels.size());

        // Nets driven from outside the logic cannot be routed in either placement, and
        // the router leaves some pins of fixed cells alone; we must add none
        long baseline = countUnroutedPins(RapidWrightDCP.loadDCP(name));
        long unrouted = countUnroutedPins(design);
        Assertions.assertTrue(unrouted <= baseline,
                unrouted + " unrouted pins, " + baseline + " in the input placement");
    }

    private static long countUnroutedPins(Design design) {
        design.unrouteDesign();
        DesignTools.createMissingSitePinInsts(design);
        RWRoute.routeDesignFullNonTimingDriven(design);
        return design.getNets().stream()
                .filter(net -> !net.isClockNet() && net.getSource() != null)
                .flatMap(net -> net.getPins().stream())
                .filter(pin -> !pin.isOutPin() && !pin.isRouted()).count();
    }

    /** The wire of every input of a LUT or flip-flop carries the input's net. */
    private static void assertInputsConnected(Design design, Cell cell) {
        if (!ResourceType.of(cell).isPresent() || cell.isRoutethru()) {
            return;
        }
        EDIFHierCellInst inst = cell.getEDIFHierCellInst();
        for (EDIFPortInst port : inst.getInst().getPortInsts()) {
            EDIFHierPortInst hierPort = new EDIFHierPortInst(inst.getParent(), port);
            Net expected = design.getNetlist().getPhysicalNetFromPin(hierPort, design);
            // Constant clock enables and resets are tied off by the router
            boolean constant = expected != null && expected.isStaticNet();
            if (!port.isInput() || expected == null
                    || constant && !port.getName().equals("D")) {
                continue;
            }
            String wire = cell.getSiteWireNameFromLogicalPin(port.getName());
            Assertions.assertEquals(expected, cell.getSiteInst().getNetFromSiteWire(wire),
                    cell.getName() + " " + port.getName());
        }
    }
}
