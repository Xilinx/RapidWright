/*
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

package com.xilinx.rapidwright.design.xdc.parser;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import com.xilinx.rapidwright.design.Design;
import com.xilinx.rapidwright.design.Unisim;
import com.xilinx.rapidwright.design.xdc.UnsupportedConstraintElement;
import com.xilinx.rapidwright.design.xdc.XDCConstraints;
import com.xilinx.rapidwright.design.xdc.XDCParser;
import com.xilinx.rapidwright.edif.EDIFCell;
import com.xilinx.rapidwright.edif.EDIFCellInst;
import com.xilinx.rapidwright.edif.EDIFDirection;
import com.xilinx.rapidwright.edif.EDIFHierCellInst;
import com.xilinx.rapidwright.edif.EDIFHierNet;
import com.xilinx.rapidwright.edif.EDIFHierPortInst;
import com.xilinx.rapidwright.edif.EDIFNet;
import com.xilinx.rapidwright.edif.EDIFNetlist;
import com.xilinx.rapidwright.edif.EDIFPort;

import tcl.lang.Interp;
import tcl.lang.TclException;
import tcl.lang.TclObject;

public class TestGetNetsAndPins {

    /**
     * Builds a small hierarchical netlist with:
     * - Top-level port clk_in -> IBUF -> clk_ibuf -> BUFGCE(bufg_top) -> clk_top_net
     * - Submodule u_clkgen containing:
     *   - BUFGCE(bufg_a) driving clk_a_net (and clk_bus[0])
     *   - BUFG_GT(bufg_gt_pclk) driving pclk_net
     *   - BUFG_GT(bufg_gt_coreclk) driving coreclk_net
     *   - inner submodule u_sub receiving clk_a_net on port clk_i -> inner_clk -> FDRE(ff_inner)
     * - Top-level FDRE(ff_top) driven by clk_top_net (C connected; CE, D, Q, R unconnected)
     * - Flattened-style top-level net "flat_blk/clk_flat_0" driven by BUFGCE(bufg_flat)
     */
    private static Design buildTestDesign() {
        Design d = new Design("test_xdc_nets_pins", "xcvu3p-ffvc1517-2-e");
        EDIFNetlist nl = d.getNetlist();
        EDIFCell top = nl.getTopCell();
        EDIFCell ibufCell = nl.getHDIPrimitive(Unisim.IBUF);
        EDIFCell bufgCell = nl.getHDIPrimitive(Unisim.BUFGCE);
        EDIFCell bufgGtCell = nl.getHDIPrimitive(Unisim.BUFG_GT);
        EDIFCell fdreCell = nl.getHDIPrimitive(Unisim.FDRE);

        // Inner leaf-containing module: sub_mod(clk_i)
        EDIFCell subMod = new EDIFCell(nl.getWorkLibrary(), "sub_mod");
        EDIFPort subClkPort = subMod.createPort("clk_i", EDIFDirection.INPUT, 1);
        EDIFCellInst ffInner = subMod.createChildCellInst("ff_inner", fdreCell);
        EDIFNet innerClk = subMod.createNet("inner_clk");
        innerClk.createPortInst(subClkPort);
        innerClk.createPortInst("C", ffInner);

        // Mid module: clkgen_mod(ref_clk)
        EDIFCell clkgenMod = new EDIFCell(nl.getWorkLibrary(), "clkgen_mod");
        EDIFPort cgRefPort = clkgenMod.createPort("ref_clk", EDIFDirection.INPUT, 1);
        EDIFCellInst bufgA = clkgenMod.createChildCellInst("bufg_a", bufgCell);
        EDIFCellInst bufgPclk = clkgenMod.createChildCellInst("bufg_gt_pclk", bufgGtCell);
        EDIFCellInst bufgCore = clkgenMod.createChildCellInst("bufg_gt_coreclk", bufgGtCell);
        EDIFCellInst uSub = clkgenMod.createChildCellInst("u_sub", subMod);

        EDIFNet cgRef = clkgenMod.createNet("cg_ref");
        cgRef.createPortInst(cgRefPort);
        cgRef.createPortInst("I", bufgA);
        cgRef.createPortInst("I", bufgPclk);
        cgRef.createPortInst("I", bufgCore);

        EDIFNet clkANet = clkgenMod.createNet("clk_a_net");
        clkANet.createPortInst("O", bufgA);
        clkANet.createPortInst("clk_i", uSub);

        EDIFNet pclkNet = clkgenMod.createNet("pclk_net");
        pclkNet.createPortInst("O", bufgPclk);
        EDIFCellInst ffPclk = clkgenMod.createChildCellInst("ff_pclk", fdreCell);
        pclkNet.createPortInst("C", ffPclk);

        EDIFNet coreclkNet = clkgenMod.createNet("coreclk_net");
        coreclkNet.createPortInst("O", bufgCore);
        EDIFCellInst ffCore = clkgenMod.createChildCellInst("ff_core", fdreCell);
        coreclkNet.createPortInst("C", ffCore);

        // Bus-named net in clkgenMod
        EDIFCellInst bufgBus = clkgenMod.createChildCellInst("bufg_bus", bufgCell);
        cgRef.createPortInst("I", bufgBus);
        EDIFNet clkBus0 = clkgenMod.createNet("clk_bus[0]");
        clkBus0.createPortInst("O", bufgBus);
        EDIFCellInst ffBus = clkgenMod.createChildCellInst("ff_bus", fdreCell);
        clkBus0.createPortInst("C", ffBus);

        // Top-level wiring
        EDIFPort topClkIn = top.createPort("clk_in", EDIFDirection.INPUT, 1);
        EDIFCellInst ibuf = top.createChildCellInst("ibuf_inst", ibufCell);
        EDIFCellInst bufgTop = top.createChildCellInst("bufg_top", bufgCell);
        EDIFCellInst ffTop = top.createChildCellInst("ff_top", fdreCell);
        EDIFCellInst uClkgen = top.createChildCellInst("u_clkgen", clkgenMod);

        EDIFNet portNet = top.createNet("clk_in_net");
        portNet.createPortInst(topClkIn);
        portNet.createPortInst("I", ibuf);

        EDIFNet ibufOut = top.createNet("clk_ibuf");
        ibufOut.createPortInst("O", ibuf);
        ibufOut.createPortInst("I", bufgTop);
        ibufOut.createPortInst("ref_clk", uClkgen);

        EDIFNet topClkNet = top.createNet("clk_top_net");
        topClkNet.createPortInst("O", bufgTop);
        topClkNet.createPortInst("C", ffTop);

        // Flattened-style top-level net with '/' in its local name
        EDIFCellInst bufgFlat = top.createChildCellInst("bufg_flat", bufgCell);
        ibufOut.createPortInst("I", bufgFlat);
        EDIFNet flatNet = top.createNet("flat_blk/clk_flat_0");
        flatNet.createPortInst("O", bufgFlat);
        EDIFCellInst ffFlat = top.createChildCellInst("ff_flat", fdreCell);
        flatNet.createPortInst("C", ffFlat);

        return d;
    }

    private static List<String> evalNames(Design d, String tcl) throws TclException {
        XDCConstraints c = new XDCConstraints();
        RegularEdifCellLookup lookup = new RegularEdifCellLookup(d.getNetlist());
        Interp interp = XDCParser.makeTclInterp(c, d.getDevice(), lookup);
        try {
            interp.eval(tcl);
            DesignObject<EDIFHierCellInst> obj = DesignObject.unwrapTclObject(interp, interp.getResult(), lookup)
                    .orElseThrow(() -> new AssertionError("Expected DesignObject, got: " + interp.getResult()));
            if (obj instanceof NetObject<?>) {
                return ((NetObject<?>) obj).getNets().stream()
                        .map(EDIFHierNet::getHierarchicalNetName)
                        .collect(Collectors.toList());
            }
            if (obj instanceof PinObject<?>) {
                return ((PinObject<?>) obj).getPins().stream()
                        .map(PinObject.Pin::getFullName)
                        .collect(Collectors.toList());
            }
            if (obj instanceof CellObject<?>) {
                return ((CellObject<EDIFHierCellInst>) obj).getCells().stream()
                        .map(EDIFHierCellInst::getFullHierarchicalInstName)
                        .collect(Collectors.toList());
            }
            throw new AssertionError("Unexpected DesignObject: " + obj.getClass() + " " + obj);
        } finally {
            interp.dispose();
        }
    }

    @Test
    public void testGetNetsPatternsAndFlags() throws TclException {
        Design d = buildTestDesign();

        // Literal and list
        Assertions.assertEquals(Collections.singletonList("clk_top_net"),
                evalNames(d, "get_nets clk_top_net"));
        Assertions.assertEquals(Arrays.asList("clk_top_net", "u_clkgen/clk_a_net"),
                evalNames(d, "get_nets {clk_top_net u_clkgen/clk_a_net}"));

        // Wildcard at specific hierarchy level (does not cross into nested modules)
        Assertions.assertEquals(Arrays.asList("u_clkgen/clk_a_net", "u_clkgen/clk_bus[0]"),
                evalNames(d, "get_nets u_clkgen/clk_*"));
        Assertions.assertEquals(Collections.singletonList("u_clkgen/clk_bus[0]"),
                evalNames(d, "get_nets {u_clkgen/clk_bus\\[0\\]}"));

        // Single-char wildcard '?'
        Assertions.assertEquals(Collections.singletonList("u_clkgen/clk_a_net"),
                evalNames(d, "get_nets u_clkgen/clk_?_net"));

        // Flattened top-level net containing '/'
        Assertions.assertEquals(Collections.singletonList("flat_blk/clk_flat_0"),
                evalNames(d, "get_nets flat_blk/clk_flat_*"));

        // -hierarchical without -regexp (matches local net name at every level)
        Assertions.assertEquals(Collections.singletonList("u_clkgen/u_sub/inner_clk"),
                evalNames(d, "get_nets -hierarchical inner_*"));
        Assertions.assertEquals(Arrays.asList("u_clkgen/coreclk_net", "u_clkgen/pclk_net"),
                evalNames(d, "get_nets -hier *clk_net"));

        // -hierarchical -regexp -nocase (matches full hierarchical path)
        Assertions.assertEquals(Collections.singletonList("u_clkgen/u_sub/inner_clk"),
                evalNames(d, "get_nets -hier -regexp -nocase {.*/INNER_CLK}"));

        // -of_objects from pins, cells, ports
        Assertions.assertEquals(Collections.singletonList("u_clkgen/clk_a_net"),
                evalNames(d, "get_nets -of_objects [get_pins u_clkgen/bufg_a/O]"));
        Assertions.assertEquals(Collections.singletonList("u_clkgen/clk_a_net"),
                evalNames(d, "get_nets -of_object [get_pins u_clkgen/bufg_a/O]"));
        Assertions.assertEquals(Collections.singletonList("clk_in_net"),
                evalNames(d, "get_nets -of [get_ports clk_in]"));

        // -boundary_type on hierarchical pin (u_clkgen/u_sub/clk_i)
        Assertions.assertEquals(Collections.singletonList("u_clkgen/clk_a_net"),
                evalNames(d, "get_nets -of [get_pins u_clkgen/u_sub/clk_i]"));
        Assertions.assertEquals(Collections.singletonList("u_clkgen/u_sub/inner_clk"),
                evalNames(d, "get_nets -boundary_type lower -of [get_pins u_clkgen/u_sub/clk_i]"));
        Assertions.assertEquals(Arrays.asList("u_clkgen/clk_a_net", "u_clkgen/u_sub/inner_clk"),
                evalNames(d, "get_nets -boundary_type both -of [get_pins u_clkgen/u_sub/clk_i]"));

        // -segments and -parent_net
        Assertions.assertEquals(Arrays.asList("u_clkgen/clk_a_net", "u_clkgen/u_sub/inner_clk"),
                evalNames(d, "get_nets -segments -of [get_pins u_clkgen/u_sub/ff_inner/C]"));
        Assertions.assertEquals(Collections.singletonList("u_clkgen/clk_a_net"),
                evalNames(d, "get_nets -parent_net [get_nets u_clkgen/u_sub/inner_clk]"));
    }

    @Test
    public void testGetPinsAndChainedQueries() throws TclException {
        Design d = buildTestDesign();

        // Literal pin list with partial missing entries returns only existing pins
        Assertions.assertEquals(Arrays.asList("bufg_top/O", "u_clkgen/bufg_a/O"),
                evalNames(d, "get_pins {bufg_top/O u_clkgen/bufg_a/O missing_cell/O}"));

        // Wildcard pin includes all defined ports on BUFGCE (including unconnected CE)
        Assertions.assertEquals(Arrays.asList("bufg_top/CE", "bufg_top/I", "bufg_top/O"),
                evalNames(d, "get_pins bufg_top/*"));

        // -leaf -of_objects [get_nets <inner_alias>] -filter DIRECTION==OUT crosses up to outer driver!
        Assertions.assertEquals(Collections.singletonList("u_clkgen/bufg_a/O"),
                evalNames(d, "get_pins -leaf -of [get_nets u_clkgen/u_sub/inner_clk] -filter {DIRECTION == OUT}"));

        // Full chain: get_nets -of [get_pins -leaf -of [get_nets inner_alias] -filter DIRECTION==OUT]
        Assertions.assertEquals(Collections.singletonList("u_clkgen/clk_a_net"),
                evalNames(d, "get_nets -of [get_pins -leaf -of [get_nets u_clkgen/u_sub/inner_clk] -filter DIRECTION==OUT]"));

        // Full chain: get_nets -of [get_pins -filter REF_PIN_NAME=~O -of_objects [list [get_cells -hierarchical ...]]]
        Assertions.assertEquals(Arrays.asList("u_clkgen/coreclk_net", "u_clkgen/pclk_net"),
                evalNames(d, "get_nets -of [get_pins -filter REF_PIN_NAME=~O -of_objects [list [get_cells -hierarchical bufg_gt_pclk] [get_cells -hierarchical bufg_gt_coreclk]]]"));

        // -leaf without DIRECTION==OUT returns all leaf pins (driver + loads)
        Assertions.assertEquals(Arrays.asList("u_clkgen/bufg_a/O", "u_clkgen/u_sub/ff_inner/C"),
                evalNames(d, "get_pins -leaf -of_objects [get_nets u_clkgen/u_sub/inner_clk]"));

        // Filter with boolean IS_LEAF && DIRECTION == OUT
        Assertions.assertEquals(Collections.singletonList("u_clkgen/bufg_a/O"),
                evalNames(d, "get_pins -of_objects [get_nets -segments -of_objects [get_pins u_clkgen/u_sub/ff_inner/C]] -filter {IS_LEAF && DIRECTION == OUT}"));

        // get_cells -of_objects from pins
        Assertions.assertEquals(Collections.singletonList("u_clkgen/bufg_a"),
                evalNames(d, "get_cells -of_objects [get_pins -leaf -of [get_nets u_clkgen/u_sub/inner_clk] -filter {DIRECTION == OUT}]"));
    }

    @Test
    public void testGetPinsDefaultAndNoSlashPatterns() throws TclException {
        Design d = buildTestDesign();

        // Direct top-level child cells: bufg_flat (3), bufg_top (3), ff_flat (5), ff_top (5), ibuf_inst (2), u_clkgen (1)
        List<String> expectedTopPins = Arrays.asList(
                "bufg_flat/CE", "bufg_flat/I", "bufg_flat/O",
                "bufg_top/CE", "bufg_top/I", "bufg_top/O",
                "ff_flat/C", "ff_flat/CE", "ff_flat/D", "ff_flat/Q", "ff_flat/R",
                "ff_top/C", "ff_top/CE", "ff_top/D", "ff_top/Q", "ff_top/R",
                "ibuf_inst/I", "ibuf_inst/O",
                "u_clkgen/ref_clk"
        );
        Assertions.assertEquals(expectedTopPins, evalNames(d, "get_pins"));
        Assertions.assertEquals(expectedTopPins, evalNames(d, "get_pins *"));

        // Filtered default pattern (no positional pattern)
        Assertions.assertEquals(
                Arrays.asList("bufg_flat/O", "bufg_top/O", "ff_flat/Q", "ff_top/Q", "ibuf_inst/O"),
                evalNames(d, "get_pins -filter {DIRECTION == OUT}"));

        // No-slash prefix/suffix wildcard matches direct child cells' relative pin names
        Assertions.assertEquals(
                Arrays.asList("bufg_top/CE", "bufg_top/I", "bufg_top/O"),
                evalNames(d, "get_pins bufg_top*"));

        // Scoped get_pins -filter {DIRECTION == OUT} matches direct children of current_instance only
        Assertions.assertEquals(
                Arrays.asList("u_clkgen/bufg_a/O", "u_clkgen/bufg_bus/O", "u_clkgen/bufg_gt_coreclk/O",
                        "u_clkgen/bufg_gt_pclk/O", "u_clkgen/ff_bus/Q", "u_clkgen/ff_core/Q", "u_clkgen/ff_pclk/Q"),
                evalNames(d, "current_instance u_clkgen\nget_pins -filter {DIRECTION == OUT}"));
    }

    @Test
    public void testUnconnectedPinsEnumeratedWithoutNetlistMutation() throws TclException {
        Design d = buildTestDesign();
        EDIFCellInst ffTop = d.getNetlist().getTopCell().getCellInst("ff_top");
        Assertions.assertEquals(1, ffTop.getPortInsts().size());

        // All 5 FDRE pins returned (only C is connected)
        Assertions.assertEquals(
                Arrays.asList("ff_top/C", "ff_top/CE", "ff_top/D", "ff_top/Q", "ff_top/R"),
                evalNames(d, "get_pins -of [get_cells ff_top]"));
        Assertions.assertEquals(
                Collections.singletonList("ff_top/C"),
                evalNames(d, "get_pins -of [get_cells ff_top] -filter {IS_CONNECTED}"));
        Assertions.assertEquals(
                Arrays.asList("ff_top/CE", "ff_top/D", "ff_top/Q", "ff_top/R"),
                evalNames(d, "get_pins -of [get_cells ff_top] -filter {!IS_CONNECTED}"));

        // Direct literal lookup and reverse -of_objects on an unconnected pin
        Assertions.assertEquals(Collections.singletonList("ff_top/D"), evalNames(d, "get_pins ff_top/D"));
        Assertions.assertEquals(Collections.singletonList("ff_top"), evalNames(d, "get_cells -of [get_pins ff_top/D]"));
        Assertions.assertEquals(Collections.emptyList(), evalNames(d, "get_nets -of [get_pins ff_top/D]"));

        // Multi-bit bus port with one unconnected bit
        EDIFNetlist nl = d.getNetlist();
        EDIFCell busMod = new EDIFCell(nl.getWorkLibrary(), "bus_mod");
        busMod.createPort("din[1:0]", EDIFDirection.INPUT, 2);
        EDIFCellInst uBus = nl.getTopCell().createChildCellInst("u_bus", busMod);
        nl.getTopCell().getNet("clk_top_net").createPortInst("din[0]", uBus); // din[0] connected; din[1] unconnected
        Assertions.assertEquals(1, uBus.getPortInsts().size());
        Assertions.assertEquals(Arrays.asList("u_bus/din[0]", "u_bus/din[1]"),
                evalNames(d, "get_pins -of [get_cells u_bus]"));
        Assertions.assertEquals(Collections.singletonList("u_bus/din[1]"),
                evalNames(d, "get_pins -of [get_cells u_bus] -filter {!IS_CONNECTED}"));
        Assertions.assertEquals(Collections.singletonList("u_bus/din[1]"),
                evalNames(d, "get_pins {u_bus/din[1]}"));

        // Verify zero netlist mutation on both cells
        Assertions.assertEquals(1, ffTop.getPortInsts().size());
        Assertions.assertEquals(1, uBus.getPortInsts().size());
    }

    @Test
    public void testMissingLiteralGetPinsReturnsEmptyCollection() throws TclException {
        Design d = buildTestDesign();

        Assertions.assertEquals(Collections.emptyList(), evalNames(d, "get_pins missing_cell/O"));
        Assertions.assertEquals(Collections.emptyList(), evalNames(d, "get_pins {missing1/A missing2/B}"));
        Assertions.assertEquals(Collections.emptyList(), evalNames(d, "get_pins ff_top/NO_SUCH_PIN"));

        XDCConstraints c = new XDCConstraints();
        RegularEdifCellLookup lookup = new RegularEdifCellLookup(d.getNetlist());
        Interp interp = XDCParser.makeTclInterp(c, d.getDevice(), lookup);
        try {
            interp.eval("llength [get_pins missing_cell/O]");
            Assertions.assertEquals("0", interp.getResult().toString());
            interp.eval("set_property DONT_TOUCH true [get_pins missing_cell/O]");
            Assertions.assertTrue(c.getUnsupportedConstraints().isEmpty());
        } finally {
            interp.dispose();
        }
    }

    @Test
    public void testSetPropertyNetPropertiesAndListenerOrder() throws TclException {
        Design d = buildTestDesign();
        List<String> xdcLines = Arrays.asList(
                "set_property USER_CLOCK_ROOT X1Y2 [get_nets u_clkgen/clk_*]",
                "set_property -quiet CLOCK_DELAY_GROUP grp1 [get_nets -of [get_pins -filter REF_PIN_NAME=~O -of_objects [list [get_cells -hierarchical bufg_gt_pclk] [get_cells -hierarchical bufg_gt_coreclk]]]]",
                "set_property USER_CLOCK_ROOT X3Y4 [get_nets -of [get_pins -leaf -of [get_nets u_clkgen/u_sub/inner_clk] -filter DIRECTION==OUT]]",
                "set_property USER_CLOCK_ROOT X5Y6 [get_nets -of [get_clocks unsupported_clk]]"
        );

        XDCConstraints c = new XDCConstraints();
        RegularEdifCellLookup lookup = new RegularEdifCellLookup(d.getNetlist());
        Interp interp = XDCParser.makeTclInterp(c, d.getDevice(), lookup);
        List<String> events = new ArrayList<>();
        SetPropertyCommand<?> setProp = (SetPropertyCommand<?>) interp.getCommand("set_property");
        setProp.setPropertyListener((key, val, target) -> {
            if (target instanceof NetObject<?>) {
                events.add(key + "=" + val + "->" + ((NetObject<?>) target).getNets().stream()
                        .map(EDIFHierNet::getHierarchicalNetName).collect(Collectors.joining(",")));
            } else if (target instanceof UnsupportedCmdResult<?>) {
                events.add(key + "=" + val + "->UNSUPPORTED");
            }
        });
        try {
            interp.eval(String.join("\n", xdcLines));
        } finally {
            interp.dispose();
        }

        // Exact execution order preserved (later X3Y4 overwrites earlier X1Y2 on u_clkgen/clk_a_net)
        Assertions.assertEquals(Arrays.asList(
                "USER_CLOCK_ROOT=X1Y2->u_clkgen/clk_a_net,u_clkgen/clk_bus[0]",
                "CLOCK_DELAY_GROUP=grp1->u_clkgen/coreclk_net,u_clkgen/pclk_net",
                "USER_CLOCK_ROOT=X3Y4->u_clkgen/clk_a_net",
                "USER_CLOCK_ROOT=X5Y6->UNSUPPORTED"
        ), events);

        // Final netProperties map reflects resolved properties
        Map<String, Map<String, String>> np = c.getNetProperties();
        Assertions.assertEquals("X3Y4", np.get("u_clkgen/clk_a_net").get("USER_CLOCK_ROOT"));
        Assertions.assertEquals("X1Y2", np.get("u_clkgen/clk_bus[0]").get("USER_CLOCK_ROOT"));
        Assertions.assertEquals("grp1", np.get("u_clkgen/pclk_net").get("CLOCK_DELAY_GROUP"));
        Assertions.assertEquals("grp1", np.get("u_clkgen/coreclk_net").get("CLOCK_DELAY_GROUP"));
        Assertions.assertEquals(1, c.getUnsupportedConstraints().size());

        // Roundtrip of resolved net properties via getAllAsXdc()
        List<String> emitted = c.getAllAsXdc().collect(Collectors.toList());
        XDCConstraints reparsed = XDCParser.parseXDC(d.getDevice(), emitted, new RegularEdifCellLookup(d.getNetlist()));
        Assertions.assertEquals(emitted, reparsed.getAllAsXdc().collect(Collectors.toList()));
    }

    @Test
    public void testNetPropertyOrderPreservedRelativeToUnsupportedCommands() {
        Design d = buildTestDesign();
        RegularEdifCellLookup lookup = new RegularEdifCellLookup(d.getNetlist());

        // Earlier unsupported assignment, later resolved assignment -> resolved must stay AFTER unsupported
        List<String> lines = Arrays.asList(
                "set_property USER_CLOCK_ROOT X0Y0 [get_nets -of [get_clocks clk]]",
                "set_property USER_CLOCK_ROOT X1Y1 [get_nets clk_top_net]"
        );
        XDCConstraints c = XDCParser.parseXDC(d.getDevice(), lines, lookup);
        List<String> emitted = c.getAllAsXdc().collect(Collectors.toList());
        Assertions.assertEquals(Arrays.asList(
                "set_property USER_CLOCK_ROOT X0Y0 [get_nets -of [get_clocks clk]]",
                "set_property USER_CLOCK_ROOT X1Y1 [get_nets {clk_top_net}]"
        ), emitted);
        XDCConstraints reparsed = XDCParser.parseXDC(d.getDevice(), emitted, lookup);
        Assertions.assertEquals(emitted, reparsed.getAllAsXdc().collect(Collectors.toList()));

        // Resolved -> unsupported -> resolved on same net/property -> intermediate assignment preserved before unsupported, final after
        List<String> overwriteLines = Arrays.asList(
                "set_property USER_CLOCK_ROOT X0Y0 [get_nets clk_top_net]",
                "set_property USER_CLOCK_ROOT X1Y1 [get_nets -of [get_clocks clk]]",
                "set_property USER_CLOCK_ROOT X2Y2 [get_nets clk_top_net]"
        );
        XDCConstraints c2 = XDCParser.parseXDC(d.getDevice(), overwriteLines, lookup);
        Assertions.assertEquals("X2Y2", c2.getNetProperties().get("clk_top_net").get("USER_CLOCK_ROOT"));
        List<String> emitted2 = c2.getAllAsXdc().collect(Collectors.toList());
        Assertions.assertEquals(Arrays.asList(
                "set_property USER_CLOCK_ROOT X0Y0 [get_nets {clk_top_net}]",
                "set_property USER_CLOCK_ROOT X1Y1 [get_nets -of [get_clocks clk]]",
                "set_property USER_CLOCK_ROOT X2Y2 [get_nets {clk_top_net}]"
        ), emitted2);
        XDCConstraints reparsed2 = XDCParser.parseXDC(d.getDevice(), emitted2, lookup);
        Assertions.assertEquals(emitted2, reparsed2.getAllAsXdc().collect(Collectors.toList()));

        // Interleaved inside current_instance scope (in-scope net and out-of-scope net via -of_objects)
        List<String> scopedLines = Arrays.asList(
                "current_instance u_clkgen",
                "set_property USER_CLOCK_ROOT X0Y0 [get_nets -of [get_clocks clk]]",
                "set_property USER_CLOCK_ROOT X3Y3 [get_nets clk_a_net]",
                "current_instance -quiet",
                "current_instance u_clkgen/u_sub",
                "set_property USER_CLOCK_ROOT X4Y4 [get_nets -of [get_pins -leaf -of [get_nets inner_clk] -filter {DIRECTION == OUT}]]",
                "current_instance -quiet"
        );
        XDCConstraints c3 = XDCParser.parseXDC(d.getDevice(), scopedLines, lookup);
        Assertions.assertEquals("X4Y4", c3.getNetProperties().get("u_clkgen/clk_a_net").get("USER_CLOCK_ROOT"));
        List<String> emitted3 = c3.getAllAsXdc().collect(Collectors.toList());
        XDCConstraints reparsed3 = XDCParser.parseXDC(d.getDevice(), emitted3, lookup);
        Assertions.assertEquals("X4Y4", reparsed3.getNetProperties().get("u_clkgen/clk_a_net").get("USER_CLOCK_ROOT"));
        Assertions.assertEquals(emitted3, reparsed3.getAllAsXdc().collect(Collectors.toList()));
    }

    @Test
    public void testCurrentInstanceScopingAndFailClosed() throws TclException {
        Design d = buildTestDesign();

        // Scoped relative lookup through unmodified XDCParser.makeTclInterp
        Assertions.assertEquals(Collections.singletonList("u_clkgen/clk_a_net"),
                evalNames(d, "current_instance u_clkgen\nget_nets clk_a_net"));
        Assertions.assertEquals(Collections.singletonList("u_clkgen/u_sub/inner_clk"),
                evalNames(d, "current_instance u_clkgen\ncurrent_instance u_sub\nget_nets inner_clk"));
        // Step back up with .. and reset with -quiet
        Assertions.assertEquals(Collections.singletonList("u_clkgen/clk_a_net"),
                evalNames(d, "current_instance u_clkgen/u_sub\ncurrent_instance ..\nget_nets clk_a_net"));
        Assertions.assertEquals(Collections.singletonList("clk_top_net"),
                evalNames(d, "current_instance u_clkgen\ncurrent_instance -quiet\nget_nets clk_top_net"));

        // Relative current_instance inside u_clkgen for a top-level-only name does NOT fall back to top-level
        XDCConstraints c = new XDCConstraints();
        RegularEdifCellLookup lookup = new RegularEdifCellLookup(d.getNetlist());
        Interp interp = XDCParser.makeTclInterp(c, d.getDevice(), lookup);
        try {
            interp.eval("current_instance u_clkgen\ncurrent_instance u_clkgen\nset_property USER_CLOCK_ROOT X0Y0 [get_nets clk_a_net]");
            Assertions.assertFalse(lookup.isScopeValid());
            Assertions.assertTrue(c.getNetProperties().isEmpty());
            Assertions.assertTrue(c.getAllAsXdc().anyMatch(l -> l.equals("set_property USER_CLOCK_ROOT X0Y0 [get_nets clk_a_net]")));
            // Reset restores valid scope
            interp.eval("current_instance -quiet\nset_property USER_CLOCK_ROOT X0Y0 [get_nets clk_top_net]");
            Assertions.assertTrue(lookup.isScopeValid());
            Assertions.assertEquals("X0Y0", c.getNetProperties().get("clk_top_net").get("USER_CLOCK_ROOT"));
        } finally {
            interp.dispose();
        }

        // Public XDCParser.parseXDC preserves current_instance scope for unsupported commands and roundtrips cleanly
        List<String> scopedXdc = Arrays.asList(
                "current_instance u_clkgen",
                "set_false_path -through [get_ports -scoped_to_current_instance ref_clk]",
                "set_false_path -from [get_ports -scoped_to_current_instance ref_clk] -to [get_pins bufg_a/O]",
                "set_property USER_CLOCK_ROOT X2Y3 [get_nets clk_a_net]",
                "current_instance -quiet"
        );
        XDCConstraints parsed = XDCParser.parseXDC(d.getDevice(), scopedXdc, new RegularEdifCellLookup(d.getNetlist()));
        Assertions.assertEquals("X2Y3", parsed.getNetProperties().get("u_clkgen/clk_a_net").get("USER_CLOCK_ROOT"));
        List<String> emitted = parsed.getAllAsXdc().collect(Collectors.toList());
        Assertions.assertEquals(Arrays.asList(
                "current_instance u_clkgen",
                "set_false_path -through [get_ports -scoped_to_current_instance ref_clk]",
                "set_false_path -from [get_ports -scoped_to_current_instance ref_clk] -to [get_pins bufg_a/O]",
                "set_property USER_CLOCK_ROOT X2Y3 [get_nets {clk_a_net}]",
                "current_instance -quiet"
        ), emitted);
        XDCConstraints reparsed = XDCParser.parseXDC(d.getDevice(), emitted, new RegularEdifCellLookup(d.getNetlist()));
        Assertions.assertEquals(emitted, reparsed.getAllAsXdc().collect(Collectors.toList()));
    }

    @Test
    public void testCurrentInstanceWithFlattenedSlashedInstanceName() throws TclException {
        Design d = buildTestDesign();
        EDIFNetlist nl = d.getNetlist();
        EDIFCell subMod = nl.getWorkLibrary().getCell("sub_mod");
        EDIFCell top = nl.getTopCell();
        EDIFCell clkgenMod = nl.getWorkLibrary().getCell("clkgen_mod");

        // Flattened child instances whose local EDIF names literally contain '/'
        top.createChildCellInst("block/sub", subMod);
        clkgenMod.createChildCellInst("inner/blk", subMod);

        // Relative entry into top-level flattened child "block/sub"
        Assertions.assertEquals(Collections.singletonList("block/sub/inner_clk"),
                evalNames(d, "current_instance block/sub\nget_nets inner_clk"));

        // Stepping back up with '..' from flattened "block/sub" returns to root
        Assertions.assertEquals(Collections.singletonList("clk_top_net"),
                evalNames(d, "current_instance block/sub\ncurrent_instance ..\nget_nets clk_top_net"));

        // Relative entry into nested flattened child "inner/blk" under u_clkgen
        Assertions.assertEquals(Collections.singletonList("u_clkgen/inner/blk/inner_clk"),
                evalNames(d, "current_instance u_clkgen\ncurrent_instance inner/blk\nget_nets inner_clk"));

        // Relative '../inner/blk' from u_clkgen/u_sub resolves sibling flattened child
        Assertions.assertEquals(Collections.singletonList("u_clkgen/inner/blk/inner_clk"),
                evalNames(d, "current_instance u_clkgen/u_sub\ncurrent_instance ../inner/blk\nget_nets inner_clk"));

        // Missing relative slashed path inside u_clkgen does NOT fall back to top-level "block/sub"
        XDCConstraints c = new XDCConstraints();
        RegularEdifCellLookup lookup = new RegularEdifCellLookup(nl);
        Interp interp = XDCParser.makeTclInterp(c, d.getDevice(), lookup);
        try {
            interp.eval("current_instance u_clkgen\ncurrent_instance block/sub");
            Assertions.assertFalse(lookup.isScopeValid());
        } finally {
            interp.dispose();
        }
    }

    @Test
    public void testSlashedNetsCacheInvalidatedAcrossParses() {
        Design d = buildTestDesign();
        EDIFNetlist nl = d.getNetlist();
        RegularEdifCellLookup lookup = new RegularEdifCellLookup(nl);

        List<String> query = Collections.singletonList("set_property USER_CLOCK_ROOT X1Y1 [get_nets flat_blk/clk_flat_*]");
        XDCConstraints first = XDCParser.parseXDC(d.getDevice(), query, lookup);
        Assertions.assertEquals(Collections.singleton("flat_blk/clk_flat_0"), first.getNetProperties().keySet());

        // Mutate the netlist between parseXDC calls: add a second flattened slashed net
        nl.getTopCell().createNet("flat_blk/clk_flat_1");

        XDCConstraints second = XDCParser.parseXDC(d.getDevice(), query, lookup);
        Assertions.assertEquals(
                new java.util.HashSet<>(Arrays.asList("flat_blk/clk_flat_0", "flat_blk/clk_flat_1")),
                second.getNetProperties().keySet());

        // Explicit invalidation while caller-managed caching is enabled
        lookup.setCacheAllCellInsts(true);
        try {
            XDCConstraints third = XDCParser.parseXDC(d.getDevice(), query, lookup);
            Assertions.assertEquals(2, third.getNetProperties().size());
            nl.getTopCell().createNet("flat_blk/clk_flat_2");
            lookup.clearSlashedNetsCache();
            XDCConstraints fourth = XDCParser.parseXDC(d.getDevice(), query, lookup);
            Assertions.assertEquals(3, fourth.getNetProperties().size());
        } finally {
            lookup.setCacheAllCellInsts(false);
        }
    }

    @Test
    public void testUnsupportedFilterFallsBackToUnsupportedCmdResult() throws TclException {
        Design d = buildTestDesign();
        XDCConstraints c = new XDCConstraints();
        RegularEdifCellLookup lookup = new RegularEdifCellLookup(d.getNetlist());
        Interp interp = XDCParser.makeTclInterp(c, d.getDevice(), lookup);
        try {
            interp.eval("set_property USER_CLOCK_ROOT X1Y1 [get_nets -of [get_pins -of [get_cells ff_top] -filter {IS_PRESET || IS_RESET}]]");
            Assertions.assertTrue(c.getNetProperties().isEmpty());
            Assertions.assertEquals(1, c.getUnsupportedConstraints().size());
        } finally {
            interp.dispose();
        }
    }

    @Test
    public void testScopedNetPropertyAndUnsupportedCommandRoundTrip() {
        Design d = buildTestDesign();
        RegularEdifCellLookup lookup = new RegularEdifCellLookup(d.getNetlist());

        // Single-level current_instance: no duplicate current_instance, relative net and pin names
        List<String> singleScope = Arrays.asList(
                "current_instance u_clkgen",
                "set_property KEEP true [get_nets clk_a_net]",
                "set_max_delay 5 [get_pins ff_pclk/D]"
        );
        XDCConstraints parsed = XDCParser.parseXDC(d.getDevice(), singleScope, lookup);
        Assertions.assertEquals("true", parsed.getNetProperties().get("u_clkgen/clk_a_net").get("KEEP"));
        Assertions.assertTrue(parsed.isCellReferencedInConstraints("u_clkgen/ff_pclk"));
        List<String> emitted = parsed.getAllAsXdc().collect(Collectors.toList());
        Assertions.assertEquals(Arrays.asList(
                "current_instance u_clkgen",
                "set_property KEEP true [get_nets {clk_a_net}]",
                "set_max_delay 5 [get_pins ff_pclk/D]"
        ), emitted);
        Assertions.assertEquals(emitted, parsed.clone().getAllAsXdc().collect(Collectors.toList()));
        XDCConstraints reparsed = XDCParser.parseXDC(d.getDevice(), emitted, lookup);
        Assertions.assertEquals("true", reparsed.getNetProperties().get("u_clkgen/clk_a_net").get("KEEP"));
        Assertions.assertEquals(emitted, reparsed.getAllAsXdc().collect(Collectors.toList()));

        // Nested relative current_instance + current_instance .. round-trip
        List<String> nestedScope = Arrays.asList(
                "current_instance u_clkgen",
                "current_instance u_sub",
                "set_property KEEP true [get_nets inner_clk]",
                "set_max_delay 5 [get_pins ff_inner/D]",
                "current_instance ..",
                "set_property KEEP true [get_nets clk_a_net]"
        );
        XDCConstraints parsedNested = XDCParser.parseXDC(d.getDevice(), nestedScope, lookup);
        Assertions.assertEquals("true", parsedNested.getNetProperties().get("u_clkgen/u_sub/inner_clk").get("KEEP"));
        Assertions.assertEquals("true", parsedNested.getNetProperties().get("u_clkgen/clk_a_net").get("KEEP"));
        List<String> emittedNested = parsedNested.getAllAsXdc().collect(Collectors.toList());
        Assertions.assertEquals(Arrays.asList(
                "current_instance u_clkgen",
                "current_instance u_sub",
                "set_property KEEP true [get_nets {inner_clk}]",
                "set_max_delay 5 [get_pins ff_inner/D]",
                "current_instance ..",
                "set_property KEEP true [get_nets {clk_a_net}]"
        ), emittedNested);
        XDCConstraints reparsedNested = XDCParser.parseXDC(d.getDevice(), emittedNested, lookup);
        Assertions.assertEquals("true", reparsedNested.getNetProperties().get("u_clkgen/u_sub/inner_clk").get("KEEP"));
        Assertions.assertEquals("true", reparsedNested.getNetProperties().get("u_clkgen/clk_a_net").get("KEEP"));
        Assertions.assertEquals(emittedNested, reparsedNested.getAllAsXdc().collect(Collectors.toList()));

        // Out-of-scope net property inside nested current_instance followed by scoped command and current_instance ..
        List<String> outOfScope = Arrays.asList(
                "current_instance u_clkgen",
                "current_instance u_sub",
                "set_property USER_CLOCK_ROOT X4Y4 [get_nets -of [get_pins -leaf -of [get_nets inner_clk] -filter {DIRECTION == OUT}]]",
                "set_max_delay 5 [get_pins ff_inner/D]",
                "current_instance ..",
                "set_property KEEP true [get_nets clk_a_net]"
        );
        XDCConstraints parsedOut = XDCParser.parseXDC(d.getDevice(), outOfScope, lookup);
        Assertions.assertEquals("X4Y4", parsedOut.getNetProperties().get("u_clkgen/clk_a_net").get("USER_CLOCK_ROOT"));
        Assertions.assertEquals("true", parsedOut.getNetProperties().get("u_clkgen/clk_a_net").get("KEEP"));
        List<String> emittedOut = parsedOut.getAllAsXdc().collect(Collectors.toList());
        Assertions.assertEquals(Arrays.asList(
                "current_instance u_clkgen",
                "current_instance u_sub",
                "current_instance -quiet",
                "set_property USER_CLOCK_ROOT X4Y4 [get_nets {u_clkgen/clk_a_net}]",
                "current_instance u_clkgen/u_sub",
                "set_max_delay 5 [get_pins ff_inner/D]",
                "current_instance ..",
                "set_property KEEP true [get_nets {clk_a_net}]"
        ), emittedOut);
        XDCConstraints reparsedOut = XDCParser.parseXDC(d.getDevice(), emittedOut, lookup);
        Assertions.assertEquals("X4Y4", reparsedOut.getNetProperties().get("u_clkgen/clk_a_net").get("USER_CLOCK_ROOT"));
        Assertions.assertEquals("true", reparsedOut.getNetProperties().get("u_clkgen/clk_a_net").get("KEEP"));
        Assertions.assertEquals(emittedOut, reparsedOut.getAllAsXdc().collect(Collectors.toList()));
    }

    @Test
    public void testDesignObjectCapturesScopeBeforeLookupReset() throws TclException {
        Design d = buildTestDesign();
        RegularEdifCellLookup lookup = new RegularEdifCellLookup(d.getNetlist());
        XDCConstraints c = new XDCConstraints();
        Interp interp = XDCParser.makeTclInterp(c, d.getDevice(), lookup);
        DesignObject<EDIFHierCellInst> cellObj;
        DesignObject<EDIFHierCellInst> netObj;
        DesignObject<EDIFHierCellInst> pinObj;
        try {
            interp.eval("current_instance u_clkgen");
            interp.eval("get_cells ff_pclk");
            cellObj = DesignObject.unwrapTclObject(interp, interp.getResult(), lookup).orElseThrow(AssertionError::new);
            interp.eval("get_nets clk_a_net");
            netObj = DesignObject.unwrapTclObject(interp, interp.getResult(), lookup).orElseThrow(AssertionError::new);
            interp.eval("get_pins ff_pclk/D");
            pinObj = DesignObject.unwrapTclObject(interp, interp.getResult(), lookup).orElseThrow(AssertionError::new);
        } finally {
            interp.dispose();
            lookup.resetCurrentInstance();
        }

        // After lookup.resetCurrentInstance(), toXdc() still uses the scope captured at construction time
        Assertions.assertEquals("[get_cells ff_pclk]", cellObj.toXdc());
        Assertions.assertEquals("[get_nets clk_a_net]", netObj.toXdc());
        Assertions.assertEquals("[get_pins ff_pclk/D]", pinObj.toXdc());

        // Explicit root scope override emits absolute paths
        Assertions.assertEquals("[get_cells u_clkgen/ff_pclk]", cellObj.toXdc(""));
        Assertions.assertEquals("[get_nets u_clkgen/clk_a_net]", netObj.toXdc(""));
        Assertions.assertEquals("[get_pins u_clkgen/ff_pclk/D]", pinObj.toXdc(""));
    }

    @Test
    public void testOutOfScopeUnsupportedCommandsRoundTrip() {
        Design d = buildTestDesign();
        RegularEdifCellLookup lookup = new RegularEdifCellLookup(d.getNetlist());

        // Out-of-scope pin in unsupported command inside current_instance hoists the resolved query to root
        // and executes the unsupported command under current_instance u_clkgen/u_sub
        List<String> pinLines = Arrays.asList(
                "current_instance u_clkgen/u_sub",
                "set_false_path -through [get_pins -leaf -of [get_nets inner_clk] -filter {DIRECTION == OUT}]",
                "set_max_delay 5 [get_pins ff_inner/D]",
                "current_instance ..",
                "set_property KEEP true [get_nets clk_a_net]"
        );
        XDCConstraints parsedPin = XDCParser.parseXDC(d.getDevice(), pinLines, lookup);
        Assertions.assertTrue(parsedPin.isCellReferencedInConstraints("u_clkgen/bufg_a"));
        Assertions.assertTrue(parsedPin.isCellReferencedInConstraints("u_clkgen/u_sub/ff_inner"));
        List<String> emittedPin = parsedPin.getAllAsXdc().collect(Collectors.toList());
        Assertions.assertEquals(Arrays.asList(
                "set rw_xdc_obj_0 [get_pins u_clkgen/bufg_a/O]",
                "current_instance u_clkgen/u_sub",
                "set_false_path -through $rw_xdc_obj_0",
                "set_max_delay 5 [get_pins ff_inner/D]",
                "current_instance ..",
                "set_property KEEP true [get_nets {clk_a_net}]"
        ), emittedPin);
        XDCConstraints reparsedPin = XDCParser.parseXDC(d.getDevice(), emittedPin, lookup);
        Assertions.assertEquals(emittedPin, reparsedPin.getAllAsXdc().collect(Collectors.toList()));
        Assertions.assertTrue(reparsedPin.isCellReferencedInConstraints("u_clkgen/bufg_a"));
        Assertions.assertTrue(reparsedPin.isCellReferencedInConstraints("u_clkgen/u_sub/ff_inner"));

        // duplicateWithReplacedCellNames preserves cell references for both in-scope and out-of-scope pins
        XDCConstraints renamed = parsedPin.duplicateWithReplacedCellNames(name -> {
            if (name.equals("u_clkgen/bufg_a")) return "u_clkgen/bufg_b";
            if (name.equals("u_clkgen/u_sub/ff_inner")) return "other_blk/ff_moved";
            return name;
        });
        Assertions.assertTrue(renamed.isCellReferencedInConstraints("u_clkgen/bufg_b"));
        Assertions.assertTrue(renamed.isCellReferencedInConstraints("other_blk/ff_moved"));
        Assertions.assertFalse(renamed.isCellReferencedInConstraints("u_clkgen/bufg_a"));
        Assertions.assertFalse(renamed.isCellReferencedInConstraints("u_clkgen/u_sub/ff_inner"));
        // Moving ff_inner out of u_clkgen/u_sub automatically hoists its pin query at root while keeping scope
        Assertions.assertEquals(Arrays.asList(
                "set rw_xdc_obj_0 [get_pins u_clkgen/bufg_b/O]",
                "current_instance u_clkgen/u_sub",
                "set_false_path -through $rw_xdc_obj_0",
                "current_instance -quiet",
                "set rw_xdc_obj_1 [get_pins other_blk/ff_moved/D]",
                "current_instance u_clkgen/u_sub",
                "set_max_delay 5 $rw_xdc_obj_1",
                "current_instance ..",
                "set_property KEEP true [get_nets {clk_a_net}]"
        ), renamed.getAllAsXdc().collect(Collectors.toList()));

        // Mixed in-scope + out-of-scope net, pin, and cell collections hoist full root-relative queries
        List<String> mixedLines = Arrays.asList(
                "current_instance u_clkgen/u_sub",
                "set_false_path -through [get_nets -segments -of [get_pins ff_inner/C]]",
                "set_false_path -through [get_pins -leaf -of [get_nets inner_clk]]",
                "set_false_path -from [get_cells -of [get_pins -leaf -of [get_nets inner_clk]]]",
                "set_property DONT_TOUCH true [get_pins -leaf -of [get_nets inner_clk] -filter {DIRECTION == OUT}]",
                "current_instance -quiet"
        );
        XDCConstraints parsedMixed = XDCParser.parseXDC(d.getDevice(), mixedLines, lookup);
        List<String> emittedMixed = parsedMixed.getAllAsXdc().collect(Collectors.toList());
        Assertions.assertEquals(Arrays.asList(
                "set rw_xdc_obj_0 [get_nets {u_clkgen/clk_a_net u_clkgen/u_sub/inner_clk}]",
                "current_instance u_clkgen/u_sub",
                "set_false_path -through $rw_xdc_obj_0",
                "current_instance -quiet",
                "set rw_xdc_obj_1 [get_pins {u_clkgen/bufg_a/O u_clkgen/u_sub/ff_inner/C}]",
                "current_instance u_clkgen/u_sub",
                "set_false_path -through $rw_xdc_obj_1",
                "current_instance -quiet",
                "set rw_xdc_obj_2 [get_cells {u_clkgen/bufg_a u_clkgen/u_sub/ff_inner}]",
                "current_instance u_clkgen/u_sub",
                "set_false_path -from $rw_xdc_obj_2",
                "current_instance -quiet",
                "set rw_xdc_obj_3 [get_pins u_clkgen/bufg_a/O]",
                "current_instance u_clkgen/u_sub",
                "set_property DONT_TOUCH true $rw_xdc_obj_3",
                "current_instance -quiet"
        ), emittedMixed);
        XDCConstraints reparsedMixed = XDCParser.parseXDC(d.getDevice(), emittedMixed, lookup);
        Assertions.assertEquals(emittedMixed, reparsedMixed.getAllAsXdc().collect(Collectors.toList()));

        // Out-of-scope current_instance [get_cells ...] updates activeScope to the new target scope
        List<String> ciCellLines = Arrays.asList(
                "set tgt [get_cells u_clkgen]",
                "current_instance u_clkgen/u_sub",
                "current_instance $tgt",
                "set_property KEEP true [get_nets clk_a_net]"
        );
        XDCConstraints parsedCi = XDCParser.parseXDC(d.getDevice(), ciCellLines, lookup);
        List<String> emittedCi = parsedCi.getAllAsXdc().collect(Collectors.toList());
        Assertions.assertEquals(Arrays.asList(
                "current_instance u_clkgen/u_sub",
                "current_instance -quiet",
                "current_instance [get_cells u_clkgen]",
                "set_property KEEP true [get_nets {clk_a_net}]"
        ), emittedCi);
        XDCConstraints reparsedCi = XDCParser.parseXDC(d.getDevice(), emittedCi, lookup);
        Assertions.assertEquals("true", reparsedCi.getNetProperties().get("u_clkgen/clk_a_net").get("KEEP"));
        Assertions.assertEquals(emittedCi, reparsedCi.getAllAsXdc().collect(Collectors.toList()));
    }

    @Test
    public void testNetPropertyHistoryInterveningCommandAndDirectMutations() {
        Design d = buildTestDesign();
        RegularEdifCellLookup lookup = new RegularEdifCellLookup(d.getNetlist());

        // Intermediate net property before an intervening unsupported command is preserved, while same-slot overwrites coalesce
        List<String> lines = Arrays.asList(
                "set_property MARK_DEBUG true [get_nets clk_top_net]",
                "set_property USER_CLOCK_ROOT X0Y0 [get_nets clk_top_net]",
                "set_property USER_CLOCK_ROOT X1Y1 [get_nets clk_top_net]",
                "set_max_delay 5 -through [get_nets -of [get_clocks clk]]",
                "set_property MARK_DEBUG false [get_nets clk_top_net]"
        );
        XDCConstraints parsed = XDCParser.parseXDC(d.getDevice(), lines, lookup);
        Assertions.assertEquals("false", parsed.getNetProperties().get("clk_top_net").get("MARK_DEBUG"));
        Assertions.assertEquals("X1Y1", parsed.getNetProperties().get("clk_top_net").get("USER_CLOCK_ROOT"));
        List<String> emitted = parsed.getAllAsXdc().collect(Collectors.toList());
        Assertions.assertEquals(Arrays.asList(
                "set_property MARK_DEBUG true [get_nets {clk_top_net}]",
                "set_property USER_CLOCK_ROOT X1Y1 [get_nets {clk_top_net}]",
                "set_max_delay 5 -through [get_nets -of [get_clocks clk]]",
                "set_property MARK_DEBUG false [get_nets {clk_top_net}]"
        ), emitted);
        XDCConstraints reparsed = XDCParser.parseXDC(d.getDevice(), emitted, lookup);
        Assertions.assertEquals(emitted, reparsed.getAllAsXdc().collect(Collectors.toList()));

        // clone() and duplicateWithReplacedCellNames() keep history and netProperties synced and independent
        XDCConstraints cloned = parsed.clone();
        XDCConstraints duplicated = parsed.duplicateWithReplacedCellNames(n -> n);
        Assertions.assertEquals(emitted, cloned.getAllAsXdc().collect(Collectors.toList()));
        Assertions.assertEquals(emitted, duplicated.getAllAsXdc().collect(Collectors.toList()));

        // Direct mutations to getNetProperties() (add, update, remove) are handled gracefully
        cloned.getNetProperties().get("clk_top_net").put("MARK_DEBUG", "override");
        cloned.getNetProperties().get("clk_top_net").remove("USER_CLOCK_ROOT");
        cloned.getNetProperties().computeIfAbsent("u_clkgen/clk_a_net", k -> new java.util.HashMap<>()).put("KEEP", "true");
        Assertions.assertEquals(Arrays.asList(
                "set_property MARK_DEBUG true [get_nets {clk_top_net}]",
                "set_property KEEP true [get_nets {u_clkgen/clk_a_net}]",
                "set_max_delay 5 -through [get_nets -of [get_clocks clk]]",
                "set_property MARK_DEBUG override [get_nets {clk_top_net}]"
        ), cloned.getAllAsXdc().collect(Collectors.toList()));

        // Original and duplicated remain unaffected by mutations on cloned
        Assertions.assertEquals(emitted, parsed.getAllAsXdc().collect(Collectors.toList()));
        Assertions.assertEquals(emitted, duplicated.getAllAsXdc().collect(Collectors.toList()));
    }

    @Test
    public void testMixedResolvedOutOfScopeAndUnresolvedRelativeArgs() {
        Design d = buildTestDesign();
        RegularEdifCellLookup lookup = new RegularEdifCellLookup(d.getNetlist());

        // Resolved out-of-scope -from paired with unresolved scope-relative -to (IS_RESET filter stays opaque):
        // only -from is hoisted to root; set_false_path executes under u_clkgen/u_sub so ff_inner/D stays scoped
        List<String> lines = Arrays.asList(
                "current_instance u_clkgen/u_sub",
                "set_false_path -from [get_pins -leaf -of [get_nets inner_clk] -filter {DIRECTION == OUT}] -to [get_pins ff_inner/D -filter {IS_RESET}]"
        );
        XDCConstraints parsed = XDCParser.parseXDC(d.getDevice(), lines, lookup);
        Assertions.assertTrue(parsed.isCellReferencedInConstraints("u_clkgen/bufg_a"));
        List<String> emitted = parsed.getAllAsXdc().collect(Collectors.toList());
        Assertions.assertEquals(Arrays.asList(
                "set rw_xdc_obj_0 [get_pins u_clkgen/bufg_a/O]",
                "current_instance u_clkgen/u_sub",
                "set_false_path -from $rw_xdc_obj_0 -to [get_pins ff_inner/D -filter IS_RESET]"
        ), emitted);
        XDCConstraints reparsed = XDCParser.parseXDC(d.getDevice(), emitted, lookup);
        Assertions.assertEquals(emitted, reparsed.getAllAsXdc().collect(Collectors.toList()));
        Assertions.assertTrue(reparsed.isCellReferencedInConstraints("u_clkgen/bufg_a"));

        // Preceding in-scope command + multiple out-of-scope args + in-scope resolved arg + unresolved relative arg
        // + nested get_clocks wrapping an out-of-scope query + mixed [list ...] with out-of-scope pin and scoped port
        List<String> complexLines = Arrays.asList(
                "current_instance u_clkgen/u_sub",
                "set_max_delay 5 [get_pins ff_inner/D]",
                "set_false_path -from [get_pins -leaf -of [get_nets inner_clk] -filter {DIRECTION == OUT}] -through [get_pins ff_inner/C] -to [get_pins ff_inner/D -filter {IS_RESET == 1}]",
                "set_false_path -from [get_clocks -of_objects [get_pins -leaf -of [get_nets inner_clk] -filter {DIRECTION == OUT}]] -to [get_pins ff_inner/D -filter {IS_RESET}]",
                "set_false_path -from [list [get_pins -leaf -of [get_nets inner_clk] -filter {DIRECTION == OUT}] [get_ports -scoped_to_current_instance clk_i]] -to [get_pins ff_inner/D -filter {IS_RESET}]",
                "current_instance ..",
                "set_property KEEP true [get_nets clk_a_net]"
        );
        XDCConstraints parsedComplex = XDCParser.parseXDC(d.getDevice(), complexLines, lookup);
        List<String> emittedComplex = parsedComplex.getAllAsXdc().collect(Collectors.toList());
        Assertions.assertEquals(Arrays.asList(
                "current_instance u_clkgen/u_sub",
                "set_max_delay 5 [get_pins ff_inner/D]",
                "current_instance -quiet",
                "set rw_xdc_obj_0 [get_pins u_clkgen/bufg_a/O]",
                "current_instance u_clkgen/u_sub",
                "set_false_path -from $rw_xdc_obj_0 -through [get_pins ff_inner/C] -to [get_pins ff_inner/D -filter {IS_RESET == 1}]",
                "current_instance -quiet",
                "set rw_xdc_obj_1 [get_pins u_clkgen/bufg_a/O]",
                "current_instance u_clkgen/u_sub",
                "set_false_path -from [get_clocks -of_objects $rw_xdc_obj_1] -to [get_pins ff_inner/D -filter IS_RESET]",
                "current_instance -quiet",
                "set rw_xdc_obj_2 [get_pins u_clkgen/bufg_a/O]",
                "current_instance u_clkgen/u_sub",
                "set_false_path -from [list $rw_xdc_obj_2 [get_ports -scoped_to_current_instance clk_i]] -to [get_pins ff_inner/D -filter IS_RESET]",
                "current_instance ..",
                "set_property KEEP true [get_nets {clk_a_net}]"
        ), emittedComplex);
        XDCConstraints reparsedComplex = XDCParser.parseXDC(d.getDevice(), emittedComplex, lookup);
        Assertions.assertEquals(emittedComplex, reparsedComplex.getAllAsXdc().collect(Collectors.toList()));
    }

    @Test
    public void testMutatingUnsupportedConstraintsKeepsScopesAndNetPropsSynced() {
        Design d = buildTestDesign();
        RegularEdifCellLookup lookup = new RegularEdifCellLookup(d.getNetlist());

        List<String> lines = Arrays.asList(
                "current_instance u_clkgen",
                "set_property KEEP true [get_nets clk_a_net]",
                "set_false_path -through [get_pins ff_pclk/D]",
                "set_property MARK_DEBUG true [get_nets clk_a_net]",
                "current_instance u_sub",
                "set_max_delay 5 [get_pins ff_inner/D]",
                "current_instance -quiet",
                "set_property USER_CLOCK_ROOT X1Y1 [get_nets clk_top_net]"
        );

        // 1. remove(0) removes "current_instance u_clkgen"; surviving scoped net properties and commands
        // must still emit valid scope transitions and exact relative ordering
        XDCConstraints parsedRemove0 = XDCParser.parseXDC(d.getDevice(), lines, lookup);
        parsedRemove0.getUnsupportedConstraints().remove(0);
        List<String> emittedRemove0 = parsedRemove0.getAllAsXdc().collect(Collectors.toList());
        Assertions.assertEquals(Arrays.asList(
                "current_instance u_clkgen",
                "set_property KEEP true [get_nets {clk_a_net}]",
                "set_false_path -through [get_pins ff_pclk/D]",
                "set_property MARK_DEBUG true [get_nets {clk_a_net}]",
                "current_instance u_sub",
                "set_max_delay 5 [get_pins ff_inner/D]",
                "current_instance -quiet",
                "set_property USER_CLOCK_ROOT X1Y1 [get_nets {clk_top_net}]"
        ), emittedRemove0);
        XDCConstraints reparsedRemove0 = XDCParser.parseXDC(d.getDevice(), emittedRemove0, lookup);
        Assertions.assertEquals(emittedRemove0, reparsedRemove0.getAllAsXdc().collect(Collectors.toList()));

        // 2. removeIf(...) removing a scoped unsupported command between two net properties merges the
        // surrounding net properties in order without shifting later scopes or net properties
        XDCConstraints parsedRemoveIf = XDCParser.parseXDC(d.getDevice(), lines, lookup);
        boolean removed = parsedRemoveIf.getUnsupportedConstraints().removeIf(
                elems -> elems.stream().anyMatch(e -> e.referencesCell("u_clkgen/ff_pclk")));
        Assertions.assertTrue(removed);
        List<String> emittedRemoveIf = parsedRemoveIf.getAllAsXdc().collect(Collectors.toList());
        Assertions.assertEquals(Arrays.asList(
                "current_instance u_clkgen",
                "set_property KEEP true [get_nets {clk_a_net}]",
                "set_property MARK_DEBUG true [get_nets {clk_a_net}]",
                "current_instance u_sub",
                "set_max_delay 5 [get_pins ff_inner/D]",
                "current_instance -quiet",
                "set_property USER_CLOCK_ROOT X1Y1 [get_nets {clk_top_net}]"
        ), emittedRemoveIf);
        XDCConstraints reparsedRemoveIf = XDCParser.parseXDC(d.getDevice(), emittedRemoveIf, lookup);
        Assertions.assertEquals(emittedRemoveIf, reparsedRemoveIf.getAllAsXdc().collect(Collectors.toList()));

        // 3. Removing a command with an overwritten net property on either side coalesces cleanly in-slot
        List<String> overwriteLines = Arrays.asList(
                "set_property USER_CLOCK_ROOT X0Y0 [get_nets clk_top_net]",
                "set_false_path -through [get_pins ff_top/D]",
                "set_property USER_CLOCK_ROOT X2Y2 [get_nets clk_top_net]"
        );
        XDCConstraints parsedOverwrite = XDCParser.parseXDC(d.getDevice(), overwriteLines, lookup);
        parsedOverwrite.getUnsupportedConstraints().remove(0);
        Assertions.assertEquals(
                Collections.singletonList("set_property USER_CLOCK_ROOT X2Y2 [get_nets {clk_top_net}]"),
                parsedOverwrite.getAllAsXdc().collect(Collectors.toList()));

        // 4. add(0, ...), set(...), and clear() keep scopes and net properties intact
        XDCConstraints parsedMutate = XDCParser.parseXDC(d.getDevice(), lines, lookup);
        List<UnsupportedConstraintElement> extraCmd = Collections.singletonList(
                new UnsupportedConstraintElement.NameConstraintElement("set_input_delay 1 [get_ports clk_in]"));
        parsedMutate.getUnsupportedConstraints().add(0, extraCmd);
        List<String> emittedWithAdd = parsedMutate.getAllAsXdc().collect(Collectors.toList());
        Assertions.assertEquals("set_input_delay 1 [get_ports clk_in]", emittedWithAdd.get(0));
        Assertions.assertEquals("current_instance u_clkgen", emittedWithAdd.get(1));

        parsedMutate.getUnsupportedConstraints().clear();
        List<String> emittedCleared = parsedMutate.getAllAsXdc().collect(Collectors.toList());
        Assertions.assertEquals(Arrays.asList(
                "current_instance u_clkgen",
                "set_property KEEP true [get_nets {clk_a_net}]",
                "set_property MARK_DEBUG true [get_nets {clk_a_net}]",
                "current_instance -quiet",
                "set_property USER_CLOCK_ROOT X1Y1 [get_nets {clk_top_net}]"
        ), emittedCleared);
        XDCConstraints reparsedCleared = XDCParser.parseXDC(d.getDevice(), emittedCleared, lookup);
        Assertions.assertEquals(emittedCleared, reparsedCleared.getAllAsXdc().collect(Collectors.toList()));
    }

    @Test
    public void testDuplicateWithReplacedCellNamesDynamicQuoting() {
        Design d = buildTestDesign();
        RegularEdifCellLookup lookup = new RegularEdifCellLookup(d.getNetlist());

        // Scoped single-pin command + cell property
        List<String> scopedLines = Arrays.asList(
                "current_instance u_clkgen",
                "set_property DONT_TOUCH true [get_cells ff_pclk]",
                "set_max_delay 5 [get_pins ff_pclk/D]"
        );
        XDCConstraints parsed = XDCParser.parseXDC(d.getDevice(), scopedLines, lookup);

        // 1. Out-of-scope rename introducing '$' -> braced to prevent Tcl variable expansion
        XDCConstraints dollarOut = parsed.duplicateWithReplacedCellNames(
                n -> n.equals("u_clkgen/ff_pclk") ? "other_blk/ff$renamed" : n);
        List<String> emittedDollarOut = dollarOut.getAllAsXdc().collect(Collectors.toList());
        Assertions.assertEquals(Arrays.asList(
                "set_property DONT_TOUCH true [get_cells {other_blk/ff$renamed}]",
                "set rw_xdc_obj_0 [get_pins {other_blk/ff$renamed/D}]",
                "current_instance u_clkgen",
                "set_max_delay 5 $rw_xdc_obj_0"
        ), emittedDollarOut);
        // Must parse cleanly in Tcl without "can't read \"renamed\": no such variable"
        XDCConstraints reparsedDollarOut = XDCParser.parseXDC(d.getDevice(), emittedDollarOut, null);
        Assertions.assertTrue(reparsedDollarOut.getCellProperties().containsKey("other_blk/ff$renamed"));
        Assertions.assertTrue(reparsedDollarOut.getAllAsXdc().anyMatch(
                l -> l.equals("set_max_delay 5 [get_pins {other_blk/ff$renamed/D}]")));

        // 2. In-scope rename introducing '$' -> relative path, dynamically braced
        XDCConstraints dollarIn = parsed.duplicateWithReplacedCellNames(
                n -> n.equals("u_clkgen/ff_pclk") ? "u_clkgen/ff$renamed" : n);
        List<String> emittedDollarIn = dollarIn.getAllAsXdc().collect(Collectors.toList());
        Assertions.assertEquals(Arrays.asList(
                "set_property DONT_TOUCH true [get_cells {u_clkgen/ff$renamed}]",
                "current_instance u_clkgen",
                "set_max_delay 5 [get_pins {ff$renamed/D}]"
        ), emittedDollarIn);
        XDCConstraints reparsedDollarIn = XDCParser.parseXDC(d.getDevice(), emittedDollarIn, null);
        Assertions.assertEquals(emittedDollarIn, reparsedDollarIn.getAllAsXdc().collect(Collectors.toList()));

        // 3. Rename introducing whitespace -> [list {...}] so Tcl/Vivado does not split the name
        XDCConstraints spaceOut = parsed.duplicateWithReplacedCellNames(
                n -> n.equals("u_clkgen/ff_pclk") ? "other blk/ff 1" : n);
        List<String> emittedSpaceOut = spaceOut.getAllAsXdc().collect(Collectors.toList());
        Assertions.assertEquals(Arrays.asList(
                "set_property DONT_TOUCH true [get_cells [list {other blk/ff 1}]]",
                "set rw_xdc_obj_0 [get_pins [list {other blk/ff 1/D}]]",
                "current_instance u_clkgen",
                "set_max_delay 5 $rw_xdc_obj_0"
        ), emittedSpaceOut);
        XDCConstraints reparsedSpaceOut = XDCParser.parseXDC(d.getDevice(), emittedSpaceOut, null);
        Assertions.assertTrue(reparsedSpaceOut.getCellProperties().containsKey("other blk/ff 1"));
        Assertions.assertTrue(reparsedSpaceOut.getAllAsXdc().anyMatch(
                l -> l.equals("set_max_delay 5 [get_pins [list {other blk/ff 1/D}]]")));

        // 4. Rename introducing braces and backslashes -> [list ...] with backslash-escaped special chars
        XDCConstraints braceOut = parsed.duplicateWithReplacedCellNames(
                n -> n.equals("u_clkgen/ff_pclk") ? "other_blk/ff{1}" : n);
        List<String> emittedBraceOut = braceOut.getAllAsXdc().collect(Collectors.toList());
        Assertions.assertEquals(Arrays.asList(
                "set_property DONT_TOUCH true [get_cells [list other_blk/ff\\{1\\}]]",
                "set rw_xdc_obj_0 [get_pins [list other_blk/ff\\{1\\}/D]]",
                "current_instance u_clkgen",
                "set_max_delay 5 $rw_xdc_obj_0"
        ), emittedBraceOut);
        XDCConstraints reparsedBraceOut = XDCParser.parseXDC(d.getDevice(), emittedBraceOut, null);
        Assertions.assertTrue(reparsedBraceOut.getCellProperties().containsKey("other_blk/ff{1}"));
        Assertions.assertTrue(reparsedBraceOut.getAllAsXdc().anyMatch(
                l -> l.equals("set_max_delay 5 [get_pins [list other_blk/ff\\{1\\}/D]]")));

        XDCConstraints backslashOut = parsed.duplicateWithReplacedCellNames(
                n -> n.equals("u_clkgen/ff_pclk") ? "other_blk/ff\\1" : n);
        List<String> emittedBackslashOut = backslashOut.getAllAsXdc().collect(Collectors.toList());
        Assertions.assertEquals(Arrays.asList(
                "set_property DONT_TOUCH true [get_cells [list other_blk/ff\\\\1]]",
                "set rw_xdc_obj_0 [get_pins [list other_blk/ff\\\\1/D]]",
                "current_instance u_clkgen",
                "set_max_delay 5 $rw_xdc_obj_0"
        ), emittedBackslashOut);
        XDCConstraints reparsedBackslashOut = XDCParser.parseXDC(d.getDevice(), emittedBackslashOut, null);
        Assertions.assertTrue(reparsedBackslashOut.getCellProperties().containsKey("other_blk/ff\\1"));
        Assertions.assertTrue(reparsedBackslashOut.getAllAsXdc().anyMatch(
                l -> l.equals("set_max_delay 5 [get_pins [list other_blk/ff\\\\1/D]]")));

        // 5. Rename introducing numeric brackets (ff[0]) vs non-numeric brackets (ff[cmd])
        XDCConstraints numericBracket = parsed.duplicateWithReplacedCellNames(
                n -> n.equals("u_clkgen/ff_pclk") ? "other_blk/ff[0]" : n);
        List<String> emittedNumBracket = numericBracket.getAllAsXdc().collect(Collectors.toList());
        Assertions.assertEquals(Arrays.asList(
                "set_property DONT_TOUCH true [get_cells {other_blk/ff[0]}]",
                "set rw_xdc_obj_0 [get_pins other_blk/ff[0]/D]",
                "current_instance u_clkgen",
                "set_max_delay 5 $rw_xdc_obj_0"
        ), emittedNumBracket);
        XDCConstraints reparsedNumBracket = XDCParser.parseXDC(d.getDevice(), emittedNumBracket, null);
        Assertions.assertTrue(reparsedNumBracket.getCellProperties().containsKey("other_blk/ff[0]"));
        Assertions.assertTrue(reparsedNumBracket.getAllAsXdc().anyMatch(
                l -> l.equals("set_max_delay 5 [get_pins other_blk/ff[0]/D]")));

        XDCConstraints nonNumericBracket = parsed.duplicateWithReplacedCellNames(
                n -> n.equals("u_clkgen/ff_pclk") ? "other_blk/ff[cmd]" : n);
        List<String> emittedNonNumBracket = nonNumericBracket.getAllAsXdc().collect(Collectors.toList());
        Assertions.assertEquals(Arrays.asList(
                "set_property DONT_TOUCH true [get_cells {other_blk/ff[cmd]}]",
                "set rw_xdc_obj_0 [get_pins {other_blk/ff[cmd]/D}]",
                "current_instance u_clkgen",
                "set_max_delay 5 $rw_xdc_obj_0"
        ), emittedNonNumBracket);
        // Must not attempt to execute Tcl command "cmd"
        XDCConstraints reparsedNonNumBracket = XDCParser.parseXDC(d.getDevice(), emittedNonNumBracket, null);
        Assertions.assertTrue(reparsedNonNumBracket.getCellProperties().containsKey("other_blk/ff[cmd]"));
        Assertions.assertTrue(reparsedNonNumBracket.getAllAsXdc().anyMatch(
                l -> l.equals("set_max_delay 5 [get_pins {other_blk/ff[cmd]/D}]")));

        // 6. Multi-element mixed collections with special-character renamed cells
        List<String> multiLines = Arrays.asList(
                "set_false_path -from [get_cells {u_clkgen/ff_pclk u_clkgen/ff_core}] -to [get_pins {u_clkgen/ff_pclk/D u_clkgen/ff_core/D}]"
        );
        XDCConstraints parsedMulti = XDCParser.parseXDC(d.getDevice(), multiLines, lookup);

        // Dollar sign inside multi-element flat braced list stays safe (no variable expansion inside {...})
        XDCConstraints multiDollar = parsedMulti.duplicateWithReplacedCellNames(
                n -> n.equals("u_clkgen/ff_pclk") ? "other_blk/ff$renamed" : n);
        List<String> emittedMultiDollar = multiDollar.getAllAsXdc().collect(Collectors.toList());
        Assertions.assertEquals(Collections.singletonList(
                "set_false_path -from [get_cells {other_blk/ff$renamed u_clkgen/ff_core}] -to [get_pins {u_clkgen/ff_core/D other_blk/ff$renamed/D}]"
        ), emittedMultiDollar);
        XDCConstraints reparsedMultiDollar = XDCParser.parseXDC(d.getDevice(), emittedMultiDollar, null);
        Assertions.assertEquals(emittedMultiDollar, reparsedMultiDollar.getAllAsXdc().collect(Collectors.toList()));

        // Whitespace and braces inside multi-element collection switch cleanly to [list ...]
        XDCConstraints multiSpecial = parsedMulti.duplicateWithReplacedCellNames(n -> {
            if (n.equals("u_clkgen/ff_pclk")) return "other blk/ff 1";
            if (n.equals("u_clkgen/ff_core")) return "other_blk/ff{1}";
            return n;
        });
        List<String> emittedMultiSpecial = multiSpecial.getAllAsXdc().collect(Collectors.toList());
        Assertions.assertEquals(Collections.singletonList(
                "set_false_path -from [get_cells [list {other blk/ff 1} other_blk/ff\\{1\\}]] -to [get_pins [list other_blk/ff\\{1\\}/D {other blk/ff 1/D}]]"
        ), emittedMultiSpecial);
        XDCConstraints reparsedMultiSpecial = XDCParser.parseXDC(d.getDevice(), emittedMultiSpecial, null);
        Assertions.assertEquals(emittedMultiSpecial, reparsedMultiSpecial.getAllAsXdc().collect(Collectors.toList()));
    }

    @Test
    public void testStringifiedCellWordWithOpaqueSiblingGetterAndNestedGetter() {
        Design d = buildTestDesign();
        RegularEdifCellLookup lookup = new RegularEdifCellLookup(d.getNetlist());

        // 1. Bare top-level stringified cell word + opaque sibling getter: renaming cell out of scope must NOT
        // switch the whole command to root (which would break the opaque scope-relative -to getter)
        List<String> bareLines = Arrays.asList(
                "current_instance u_clkgen",
                "set_false_path -from [get_cells ff_pclk]/Q -to [get_pins ff_pclk/D -filter {IS_RESET}]"
        );
        XDCConstraints parsedBare = XDCParser.parseXDC(d.getDevice(), bareLines, lookup);
        XDCConstraints movedBare = parsedBare.duplicateWithReplacedCellNames(
                n -> n.equals("u_clkgen/ff_pclk") ? "other_blk/ff_moved" : n);
        List<String> emittedBare = movedBare.getAllAsXdc().collect(Collectors.toList());
        Assertions.assertEquals(Arrays.asList(
                "current_instance u_clkgen",
                "set_false_path -from other_blk/ff_moved/Q -to [get_pins ff_pclk/D -filter IS_RESET]"
        ), emittedBare);

        // 2. Stringified cell word inside an unsupported getter + opaque sibling getter: only the getter
        // containing the out-of-scope cell word is hoisted at root; sibling -to stays under u_clkgen
        List<String> nestedLines = Arrays.asList(
                "current_instance u_clkgen",
                "set_false_path -from [get_pins [get_cells ff_pclk]/Q -filter {IS_RESET}] -to [get_pins ff_pclk/D -filter {IS_RESET}]"
        );
        XDCConstraints parsedNested = XDCParser.parseXDC(d.getDevice(), nestedLines, lookup);
        XDCConstraints movedNested = parsedNested.duplicateWithReplacedCellNames(
                n -> n.equals("u_clkgen/ff_pclk") ? "other_blk/ff_moved" : n);
        List<String> emittedNested = movedNested.getAllAsXdc().collect(Collectors.toList());
        Assertions.assertEquals(Arrays.asList(
                "set rw_xdc_obj_0 [get_pins other_blk/ff_moved/Q -filter IS_RESET]",
                "current_instance u_clkgen",
                "set_false_path -from $rw_xdc_obj_0 -to [get_pins ff_pclk/D -filter IS_RESET]"
        ), emittedNested);

        // 3. Deeply nested [get_clocks -of_objects [get_pins [get_cells ff_pclk]/Q -filter {IS_RESET}]] + opaque -to
        List<String> deepLines = Arrays.asList(
                "current_instance u_clkgen",
                "set_false_path -from [get_clocks -of_objects [get_pins [get_cells ff_pclk]/Q -filter {IS_RESET}]] -to [get_pins ff_pclk/D -filter {IS_RESET}]"
        );
        XDCConstraints parsedDeep = XDCParser.parseXDC(d.getDevice(), deepLines, lookup);
        XDCConstraints movedDeep = parsedDeep.duplicateWithReplacedCellNames(
                n -> n.equals("u_clkgen/ff_pclk") ? "other_blk/ff_moved" : n);
        List<String> emittedDeep = movedDeep.getAllAsXdc().collect(Collectors.toList());
        Assertions.assertEquals(Arrays.asList(
                "set rw_xdc_obj_0 [get_pins other_blk/ff_moved/Q -filter IS_RESET]",
                "current_instance u_clkgen",
                "set_false_path -from [get_clocks -of_objects $rw_xdc_obj_0] -to [get_pins ff_pclk/D -filter IS_RESET]"
        ), emittedDeep);

        // 4. Mixed pattern list inside a hoisted unsupported getter: out-of-scope renamed cell word paired with
        // an opaque scope-relative pattern (ff_core/D) qualifies the relative sibling with u_clkgen/ at root
        List<String> mixedListLines = Arrays.asList(
                "current_instance u_clkgen",
                "set_false_path -from [get_pins [list [get_cells ff_pclk]/Q ff_core/D] -filter {IS_RESET == 0}]"
        );
        XDCConstraints parsedMixedList = XDCParser.parseXDC(d.getDevice(), mixedListLines, lookup);
        XDCConstraints movedMixedList = parsedMixedList.duplicateWithReplacedCellNames(
                n -> n.equals("u_clkgen/ff_pclk") ? "other_blk/ff_moved" : n);
        List<String> emittedMixedList = movedMixedList.getAllAsXdc().collect(Collectors.toList());
        Assertions.assertEquals(Arrays.asList(
                "set rw_xdc_obj_0 [get_pins {other_blk/ff_moved/Q u_clkgen/ff_core/D} -filter {IS_RESET == 0}]",
                "current_instance u_clkgen",
                "set_false_path -from $rw_xdc_obj_0"
        ), emittedMixedList);

        // Mixed list where the renamed cell also introduces whitespace -> switches cleanly to [list ...]
        XDCConstraints movedMixedSpace = parsedMixedList.duplicateWithReplacedCellNames(
                n -> n.equals("u_clkgen/ff_pclk") ? "other blk/ff 1" : n);
        List<String> emittedMixedSpace = movedMixedSpace.getAllAsXdc().collect(Collectors.toList());
        Assertions.assertEquals(Arrays.asList(
                "set rw_xdc_obj_0 [get_pins [list {other blk/ff 1/Q} u_clkgen/ff_core/D] -filter {IS_RESET == 0}]",
                "current_instance u_clkgen",
                "set_false_path -from $rw_xdc_obj_0"
        ), emittedMixedSpace);

        // 5. Double-quoted multi-pattern stringified word ("[get_cells ff_pclk]/Q ff_core/D") inside a hoisted
        // getter: splits into pattern tokens and qualifies the opaque relative sibling with u_clkgen/
        List<String> quotedMultiLines = Arrays.asList(
                "current_instance u_clkgen",
                "set_false_path -from [get_pins \"[get_cells ff_pclk]/Q ff_core/D\" -filter {IS_RESET == 0}]"
        );
        XDCConstraints parsedQuotedMulti = XDCParser.parseXDC(d.getDevice(), quotedMultiLines, lookup);
        XDCConstraints movedQuotedMulti = parsedQuotedMulti.duplicateWithReplacedCellNames(
                n -> n.equals("u_clkgen/ff_pclk") ? "other_blk/ff_moved" : n);
        List<String> emittedQuotedMulti = movedQuotedMulti.getAllAsXdc().collect(Collectors.toList());
        Assertions.assertEquals(Arrays.asList(
                "set rw_xdc_obj_0 [get_pins {other_blk/ff_moved/Q u_clkgen/ff_core/D} -filter {IS_RESET == 0}]",
                "current_instance u_clkgen",
                "set_false_path -from $rw_xdc_obj_0"
        ), emittedQuotedMulti);

        // 6. -hierarchical mixed pattern list: root query uses non-hierarchical exact path for moved cell while
        // opaque hierarchical pattern stays scoped inside u_clkgen, combined via [concat ...]
        List<String> hierMixedLines = Arrays.asList(
                "current_instance u_clkgen",
                "set_false_path -from [get_pins -hierarchical [list [get_cells ff_pclk]/Q */D] -filter {IS_RESET == 0}]"
        );
        XDCConstraints parsedHierMixed = XDCParser.parseXDC(d.getDevice(), hierMixedLines, lookup);
        XDCConstraints movedHierMixed = parsedHierMixed.duplicateWithReplacedCellNames(
                n -> n.equals("u_clkgen/ff_pclk") ? "other_blk/ff_moved" : n);
        List<String> emittedHierMixed = movedHierMixed.getAllAsXdc().collect(Collectors.toList());
        Assertions.assertEquals(Arrays.asList(
                "set rw_xdc_obj_0 [get_pins other_blk/ff_moved/Q -filter {IS_RESET == 0}]",
                "current_instance u_clkgen",
                "set_false_path -from [concat $rw_xdc_obj_0 [get_pins -hierarchical {*/D} -filter {IS_RESET == 0}]]"
        ), emittedHierMixed);

        // 7. -regexp mixed pattern list: splits out-of-scope pattern and opaque regex pattern via [concat ...]
        List<String> regexpMixedLines = Arrays.asList(
                "current_instance u_clkgen",
                "set_false_path -from [get_pins -regexp [list [get_cells ff_pclk]/Q {^ff_.*/D$}] -filter {IS_RESET == 0}]"
        );
        XDCConstraints parsedRegexpMixed = XDCParser.parseXDC(d.getDevice(), regexpMixedLines, lookup);
        XDCConstraints movedRegexpMixed = parsedRegexpMixed.duplicateWithReplacedCellNames(
                n -> n.equals("u_clkgen/ff_pclk") ? "other_blk/ff_moved" : n);
        List<String> emittedRegexpMixed = movedRegexpMixed.getAllAsXdc().collect(Collectors.toList());
        Assertions.assertEquals(Arrays.asList(
                "set rw_xdc_obj_0 [get_pins -regexp other_blk/ff_moved/Q -filter {IS_RESET == 0}]",
                "current_instance u_clkgen",
                "set_false_path -from [concat $rw_xdc_obj_0 [get_pins -regexp {^ff_.*/D$} -filter {IS_RESET == 0}]]"
        ), emittedRegexpMixed);

        // 8. Singleton pattern list with whitespace introduced by rename preserves Tcl-list element boundary
        List<String> singletonSpaceLines = Arrays.asList(
                "current_instance u_clkgen",
                "set_false_path -from [get_pins [list [get_cells ff_pclk]/Q] -filter {IS_RESET == 0}]"
        );
        XDCConstraints parsedSingletonSpace = XDCParser.parseXDC(d.getDevice(), singletonSpaceLines, lookup);
        XDCConstraints movedSingletonSpace = parsedSingletonSpace.duplicateWithReplacedCellNames(
                n -> n.equals("u_clkgen/ff_pclk") ? "other blk/ff 1" : n);
        List<String> emittedSingletonSpace = movedSingletonSpace.getAllAsXdc().collect(Collectors.toList());
        Assertions.assertEquals(Arrays.asList(
                "set rw_xdc_obj_0 [get_pins [list {other blk/ff 1/Q}] -filter {IS_RESET == 0}]",
                "current_instance u_clkgen",
                "set_false_path -from $rw_xdc_obj_0"
        ), emittedSingletonSpace);

        // 9. Double-quoted -regexp with embedded literal quantifier braces (^ff_.{2}/D) preserves braces intact
        List<String> quantifiedRegexpLines = Arrays.asList(
                "current_instance u_clkgen",
                "set_false_path -from [get_pins -regexp \"[get_cells ff_pclk]/Q ^ff_.{2}/D\" -filter {IS_RESET == 0}]"
        );
        XDCConstraints parsedQuantRegexp = XDCParser.parseXDC(d.getDevice(), quantifiedRegexpLines, lookup);
        XDCConstraints movedQuantRegexp = parsedQuantRegexp.duplicateWithReplacedCellNames(
                n -> n.equals("u_clkgen/ff_pclk") ? "other_blk/ff_moved" : n);
        List<String> emittedQuantRegexp = movedQuantRegexp.getAllAsXdc().collect(Collectors.toList());
        Assertions.assertEquals(Arrays.asList(
                "set rw_xdc_obj_0 [get_pins -regexp other_blk/ff_moved/Q -filter {IS_RESET == 0}]",
                "current_instance u_clkgen",
                "set_false_path -from [concat $rw_xdc_obj_0 [get_pins -regexp [list ^ff_.\\{2\\}/D] -filter {IS_RESET == 0}]]"
        ), emittedQuantRegexp);
    }

    @Test
    public void testMutatingUnsupportedConstraintsWithNonRootCurrentInstance() {
        Design d = buildTestDesign();
        RegularEdifCellLookup lookup = new RegularEdifCellLookup(d.getNetlist());

        List<UnsupportedConstraintElement> ciDotDot = Arrays.asList(
                new UnsupportedConstraintElement.NameConstraintElement("current_instance"),
                new UnsupportedConstraintElement.SyntaxConstraintElement(" "),
                new UnsupportedConstraintElement.NameConstraintElement("..")
        );

        // 1. Inserting a non-root current_instance via add() marks post-scope unknown so the surviving
        // scoped command explicitly resets and restores u_clkgen
        List<String> linesAdd = Arrays.asList(
                "current_instance u_clkgen",
                "set_max_delay 5 [get_pins ff_pclk/D]"
        );
        XDCConstraints parsedAdd = XDCParser.parseXDC(d.getDevice(), linesAdd, lookup);
        parsedAdd.getUnsupportedConstraints().add(1, ciDotDot);
        List<String> emittedAdd = parsedAdd.getAllAsXdc().collect(Collectors.toList());
        Assertions.assertEquals(Arrays.asList(
                "current_instance u_clkgen",
                "current_instance ..",
                "current_instance -quiet",
                "current_instance u_clkgen",
                "set_max_delay 5 [get_pins ff_pclk/D]"
        ), emittedAdd);
        XDCConstraints reparsedAdd = XDCParser.parseXDC(d.getDevice(), emittedAdd, lookup);
        Assertions.assertEquals(emittedAdd, reparsedAdd.getAllAsXdc().collect(Collectors.toList()));

        // 2. Replacing a nested non-root current_instance via set() also marks post-scope unknown
        List<String> linesSet = Arrays.asList(
                "current_instance u_clkgen",
                "current_instance u_sub",
                "set_max_delay 5 [get_pins ff_inner/D]"
        );
        XDCConstraints parsedSet = XDCParser.parseXDC(d.getDevice(), linesSet, lookup);
        parsedSet.getUnsupportedConstraints().set(1, ciDotDot);
        List<String> emittedSet = parsedSet.getAllAsXdc().collect(Collectors.toList());
        Assertions.assertEquals(Arrays.asList(
                "current_instance u_clkgen",
                "current_instance ..",
                "current_instance -quiet",
                "current_instance u_clkgen/u_sub",
                "set_max_delay 5 [get_pins ff_inner/D]"
        ), emittedSet);
        XDCConstraints reparsedSet = XDCParser.parseXDC(d.getDevice(), emittedSet, lookup);
        Assertions.assertEquals(emittedSet, reparsedSet.getAllAsXdc().collect(Collectors.toList()));

        // 3. Mutating an inner list returned by getUnsupportedConstraints().get(i) updates scope tracking too
        XDCConstraints parsedInner = XDCParser.parseXDC(d.getDevice(), linesSet, lookup);
        List<UnsupportedConstraintElement> inner = parsedInner.getUnsupportedConstraints().get(1);
        inner.clear();
        inner.addAll(ciDotDot);
        List<String> emittedInner = parsedInner.getAllAsXdc().collect(Collectors.toList());
        Assertions.assertEquals(emittedSet, emittedInner);
    }

    @Test
    public void testQuotingBracketsInCurrentInstanceAndProperties() throws TclException {
        Design d = buildTestDesign();
        EDIFNetlist nl = d.getNetlist();
        EDIFCell top = nl.getTopCell();
        EDIFCell weirdMod = new EDIFCell(nl.getWorkLibrary(), "weird_mod");
        weirdMod.createChildCellInst("ff_w", nl.getHDIPrimitive(Unisim.FDRE));
        top.createChildCellInst("u[boom]", weirdMod);
        RegularEdifCellLookup lookup = new RegularEdifCellLookup(nl);

        List<String> lines = Arrays.asList(
                "current_instance {u[boom]}",
                "set_property PROP_A {[boom]} [get_cells ff_w]",
                "set_property PROP_B a\\{b [get_cells ff_w]",
                "set_property PROP_EMPTY {} [get_cells ff_w]",
                "current_instance",
                "set_property NET_P {[boom]} [get_nets clk_top_net]",
                "set_property PIN_P {[boom]} [get_pins ff_top/D]"
        );
        XDCConstraints parsed = XDCParser.parseXDC(d.getDevice(), lines, lookup);
        List<String> emitted = parsed.getAllAsXdc().collect(Collectors.toList());
        Assertions.assertTrue(emitted.contains("current_instance {u[boom]}"), "emitted: " + emitted);
        Assertions.assertTrue(emitted.stream().anyMatch(l -> l.contains("set_property NET_P {[boom]}")),
                "emitted: " + emitted);
        Assertions.assertTrue(emitted.stream().anyMatch(l -> l.contains("set_property PROP_A {[boom]}")),
                "emitted: " + emitted);
        Assertions.assertTrue(emitted.stream().anyMatch(l -> l.contains("set_property PIN_P {[boom]}")),
                "emitted: " + emitted);

        // Re-evaluate emitted XDC with a trap 'boom' command that throws if command substitution ever fires
        XDCConstraints reparsed = new XDCConstraints();
        Interp interp = XDCParser.makeTclInterp(reparsed, d.getDevice(), lookup);
        try {
            interp.createCommand("boom", (ip, av) -> {
                throw new AssertionError("Command substitution executed 'boom'!");
            });
            interp.eval(String.join("\n", emitted));
        } finally {
            interp.dispose();
            lookup.resetCurrentInstance();
        }
        Assertions.assertEquals("[boom]", reparsed.getCellProperties().get("u[boom]/ff_w").get("PROP_A"));
        Assertions.assertEquals("a{b", reparsed.getCellProperties().get("u[boom]/ff_w").get("PROP_B"));
        Assertions.assertEquals("", reparsed.getCellProperties().get("u[boom]/ff_w").get("PROP_EMPTY"));
        Assertions.assertEquals("[boom]", reparsed.getNetProperties().get("clk_top_net").get("NET_P"));
    }

    @Test
    public void testDuplicateWithReplacedCellNamesRenamesScopes() {
        Design d = buildTestDesign();
        RegularEdifCellLookup lookup = new RegularEdifCellLookup(d.getNetlist());

        List<String> lines = Arrays.asList(
                "current_instance u_clkgen",
                "set_false_path -from [get_cells ff_pclk]",
                "current_instance u_sub",
                "set_max_delay 5 [get_pins ff_inner/D]",
                "current_instance"
        );
        XDCConstraints parsed = XDCParser.parseXDC(d.getDevice(), lines, lookup);
        XDCConstraints renamed = parsed.duplicateWithReplacedCellNames(n -> {
            if (n.equals("u_clkgen")) return "u_renamed";
            if (n.startsWith("u_clkgen/u_sub")) return "u_renamed/u_sub2" + n.substring("u_clkgen/u_sub".length());
            if (n.startsWith("u_clkgen/")) return "u_renamed/" + n.substring("u_clkgen/".length());
            return n;
        });
        List<String> emitted = renamed.getAllAsXdc().collect(Collectors.toList());
        Assertions.assertEquals(Arrays.asList(
                "current_instance u_renamed",
                "set_false_path -from [get_cells ff_pclk]",
                "current_instance u_sub2",
                "set_max_delay 5 [get_pins ff_inner/D]",
                "current_instance"
        ), emitted);
        // None of the emitted lines reference the old scope name
        Assertions.assertTrue(emitted.stream().noneMatch(l -> l.contains("u_clkgen")), "emitted: " + emitted);
    }

    @Test
    public void testHoistedRegexpEscapesRenamedMetacharacters() throws TclException {
        Design d = buildTestDesign();
        EDIFNetlist nl = d.getNetlist();
        EDIFCell top = nl.getTopCell();
        EDIFCell other = new EDIFCell(nl.getWorkLibrary(), "other_blk");
        other.createChildCellInst("ff[0]", nl.getHDIPrimitive(Unisim.FDRE));
        other.createChildCellInst("ff0", nl.getHDIPrimitive(Unisim.FDRE));
        top.createChildCellInst("other", other);
        RegularEdifCellLookup lookup = new RegularEdifCellLookup(nl);

        List<String> lines = Arrays.asList(
                "current_instance u_clkgen",
                "set_false_path -from [get_pins -hierarchical -regexp [list [get_cells ff_pclk]/Q {^ff_.*/D$}] -filter {IS_RESET == 0}]"
        );
        XDCConstraints parsed = XDCParser.parseXDC(d.getDevice(), lines, lookup);
        XDCConstraints moved = parsed.duplicateWithReplacedCellNames(
                n -> n.equals("u_clkgen/ff_pclk") ? "other/ff[0]" : n);
        List<String> emitted = moved.getAllAsXdc().collect(Collectors.toList());
        String rootLine = emitted.get(0);
        Assertions.assertTrue(rootLine.startsWith("set rw_xdc_obj_0 [get_pins -hierarchical -regexp "),
                "rootLine: " + rootLine);
        // Verify that evaluating the emitted -hierarchical -regexp call (without the unsupported -filter) matches
        // ONLY other/ff[0]/Q and NOT other/ff0/Q (proving [0] was regex-escaped rather than a character class)
        String getPinsCall = rootLine.substring(rootLine.indexOf('['), rootLine.indexOf(" -filter")) + "]";
        Assertions.assertEquals(Arrays.asList("other/ff[0]/Q"), evalNames(d, "return " + getPinsCall));
    }

    @Test
    public void testHoistedTempVarAvoidsUserVariableCollision() {
        Design d = buildTestDesign();
        RegularEdifCellLookup lookup = new RegularEdifCellLookup(d.getNetlist());

        List<String> lines = Arrays.asList(
                "current_instance u_clkgen",
                "set_false_path -comment rw_xdc_obj_0 -from [get_cells ff_pclk] -to [get_pins ff_core/D -filter {IS_RESET}]",
                "current_instance"
        );
        XDCConstraints parsed = XDCParser.parseXDC(d.getDevice(), lines, lookup);
        XDCConstraints moved = parsed.duplicateWithReplacedCellNames(
                n -> n.equals("u_clkgen/ff_pclk") ? "other_blk/ff_moved" : n);
        List<String> emitted = moved.getAllAsXdc().collect(Collectors.toList());
        Assertions.assertTrue(emitted.stream().noneMatch(l -> l.startsWith("set rw_xdc_obj_0 ")),
                "Must not overwrite user rw_xdc_obj_0: " + emitted);
        Assertions.assertTrue(emitted.stream().anyMatch(l -> l.startsWith("set rw_xdc_obj_1 ")),
                "Should allocate rw_xdc_obj_1 instead: " + emitted);
    }

    @Test
    public void testHierarchicalLocalNameIndexParityWithUncached() {
        // Build a design with > 8 unique hierarchical cell types so HierIndex uses its HashMap local-name indexes
        Design d = new Design("hier_idx", "xcvu3p-ffvc1517-2-e");
        EDIFNetlist nl = d.getNetlist();
        EDIFCell top = nl.getTopCell();
        EDIFCell fdre = nl.getHDIPrimitive(Unisim.FDRE);
        EDIFCell lut1 = nl.getHDIPrimitive(Unisim.LUT1);
        for (int i = 0; i < 12; i++) {
            EDIFCell mod = new EDIFCell(nl.getWorkLibrary(), "mod_" + i);
            EDIFCellInst ff = mod.createChildCellInst("shared_ff", fdre);
            EDIFCellInst uniq = mod.createChildCellInst("uniq_ff_" + i, fdre);
            mod.createChildCellInst("lut_a_" + i, lut1);
            EDIFNet sn = mod.createNet("shared_net");
            sn.createPortInst("Q", ff);
            sn.createPortInst("D", uniq);
            mod.createNet("uniq_net_" + i);
            top.createChildCellInst("u_" + i + "_a", mod);
            top.createChildCellInst("u_" + i + "_b", mod);
        }

        String[] queries = {
                "get_cells -hier {shared_ff}",
                "get_cells -hier {uniq_ff_7}",
                "get_cells -hier {uniq_ff_*}",
                "get_cells -hier {*_ff_1*}",
                "get_cells -hier {shared_ff uniq_ff_0 *ff_0}",
                "get_cells -hier {does_not_exist}",
                "current_instance u_3_a\nget_cells -hier {shared_ff}",
                "current_instance u_3_a\nget_cells -hier {u_3_a}",
                "get_nets -hier {shared_net}",
                "get_nets -hier {uniq_net_5}",
                "get_nets -hier {uniq_net_1*}",
                "get_nets -hier {*_net_3}",
                "get_nets -hier {shared_net uniq_net_0}",
                "current_instance u_4_b\nget_nets -hier {shared_net}",
                "get_nets -hier -regexp {.*/uniq_net_2}",
                "get_pins -hier {uniq_ff_7/C}",
                "get_pins -hier {uniq_ff_*/Q}",
                "get_pins -hier {*/CE}",
                "get_pins -hier {*/O}",
                "get_pins -hier -filter {DIRECTION == OUT}",
                "current_instance u_2_a\nget_pins -hier {*/Q}"
        };

        RegularEdifCellLookup cached = new RegularEdifCellLookup(nl);
        cached.setCacheAllCellInsts(true);
        RegularEdifCellLookup uncached = new RegularEdifCellLookup(nl);
        uncached.setCacheAllCellInsts(false);

        for (String q : queries) {
            List<String> gotCached = evalNamesWithLookup(d, cached, q);
            List<String> gotUncached = evalNamesWithLookup(d, uncached, q);
            Assertions.assertEquals(gotUncached, gotCached, "Mismatch for query: " + q);
        }
        // Sanity check non-empty counts
        Assertions.assertEquals(24, evalNamesWithLookup(d, cached, "get_cells -hier {shared_ff}").size());
        Assertions.assertEquals(2, evalNamesWithLookup(d, cached, "get_cells -hier {uniq_ff_7}").size());
        Assertions.assertEquals(0, evalNamesWithLookup(d, cached, "current_instance u_3_a\nget_cells -hier {u_3_a}").size());
        Assertions.assertEquals(24, evalNamesWithLookup(d, cached, "get_nets -hier {shared_net}").size());
        Assertions.assertEquals(2, evalNamesWithLookup(d, cached, "get_pins -hier {uniq_ff_7/C}").size());
        cached.setCacheAllCellInsts(false);
    }

    private static List<String> evalNamesWithLookup(Design d, RegularEdifCellLookup lookup, String tcl) {
        XDCConstraints c = new XDCConstraints();
        Interp interp = XDCParser.makeTclInterp(c, d.getDevice(), lookup);
        lookup.resetCurrentInstance();
        try {
            interp.eval(tcl);
            TclObject res = interp.getResult();
            if (res.toString().isEmpty()) {
                return Collections.emptyList();
            }
            DesignObject<EDIFHierCellInst> obj = DesignObject.unwrapTclObject(interp, res, lookup).orElse(null);
            if (obj instanceof CellObject<?>) {
                return ((CellObject<EDIFHierCellInst>) obj).getCells().stream()
                        .map(EDIFHierCellInst::getFullHierarchicalInstName).collect(Collectors.toList());
            }
            if (obj instanceof NetObject<?>) {
                return ((NetObject<?>) obj).getNets().stream()
                        .map(EDIFHierNet::getHierarchicalNetName).collect(Collectors.toList());
            }
            if (obj instanceof PinObject<?>) {
                return ((PinObject<?>) obj).getPins().stream()
                        .map(PinObject.Pin::getFullName).collect(Collectors.toList());
            }
            return Collections.singletonList(res.toString());
        } catch (TclException e) {
            throw new RuntimeException("Tcl eval failed for: " + tcl + " -> " + interp.getResult(), e);
        } finally {
            interp.dispose();
            lookup.resetCurrentInstance();
        }
    }

    @Test
    public void testGetCellsUsesFilterExpressionAndSdcWildcard() throws TclException {
        Design d = buildTestDesign();
        // Single REF_NAME (without ORIG_REF_NAME), &&, !, =~, and -of_objects -filter
        List<String> fdres = evalNames(d, "get_cells -hier -filter {REF_NAME == FDRE}");
        Assertions.assertTrue(fdres.contains("ff_top"));
        Assertions.assertTrue(fdres.contains("u_clkgen/ff_pclk"));
        Assertions.assertFalse(fdres.contains("u_clkgen/bufg_gt_pclk"));

        List<String> filteredAnd = evalNames(d,
                "get_cells -hier -filter {REF_NAME == FDRE && PARENT == u_clkgen && NAME =~ *pclk}");
        Assertions.assertEquals(Arrays.asList("u_clkgen/ff_pclk"), filteredAnd);

        List<String> ofFiltered = evalNames(d,
                "get_cells -of_objects [get_nets clk_top_net] -filter {REF_NAME == FDRE}");
        Assertions.assertEquals(Arrays.asList("ff_top"), ofFiltered);

        // Unsupported property still fails closed to UnsupportedCmdResult
        XDCConstraints c = XDCParser.parseXDC(d.getDevice(),
                Arrays.asList("set_false_path -from [get_cells -hier -filter {UNKNOWN_PROP == 1}]"),
                new RegularEdifCellLookup(d.getNetlist()));
        Assertions.assertEquals(1, c.getUnsupportedConstraints().size());

        // WildcardPattern.sdc handles escaped *, ?, and *? normalization
        Assertions.assertTrue(EdifCellLookup.WildcardPattern.sdc("a\\*b").matches("a*b"));
        Assertions.assertFalse(EdifCellLookup.WildcardPattern.sdc("a\\*b").matches("axxb"));
        Assertions.assertTrue(EdifCellLookup.WildcardPattern.sdc("a\\?b").matches("a?b"));
        Assertions.assertFalse(EdifCellLookup.WildcardPattern.sdc("a\\?b").matches("axb"));
        Assertions.assertTrue(EdifCellLookup.WildcardPattern.sdc("*?").matches("ab"));
        Assertions.assertFalse(EdifCellLookup.WildcardPattern.sdc("*?").matches(""));
    }

    @Test
    public void testLeafHierPortInstsNonThrowingMultiDriverAndInout() {
        Design d = new Design("multi_drv", "xcvu3p-ffvc1517-2-e");
        EDIFNetlist nl = d.getNetlist();
        EDIFCell top = nl.getTopCell();
        EDIFCell buf = nl.getHDIPrimitive(Unisim.LUT1);
        EDIFCell iobuf = nl.getHDIPrimitive(Unisim.IOBUF);
        EDIFCellInst b1 = top.createChildCellInst("b1", buf);
        EDIFCellInst b2 = top.createChildCellInst("b2", buf);
        EDIFCellInst io = top.createChildCellInst("io0", iobuf);
        EDIFNet n = top.createNet("multi_n");
        n.createPortInst("O", b1);
        n.createPortInst("O", b2);
        n.createPortInst("I0", b1);
        n.createPortInst("IO", io);

        EDIFHierNet hn = nl.getHierNetFromName("multi_n");
        Assertions.assertThrows(RuntimeException.class, () -> hn.getLeafHierPortInsts());
        Set<EDIFHierNet> visited = new HashSet<>();
        List<EDIFHierPortInst> withInout = hn.getLeafHierPortInsts(true, true, false, visited, false, true);
        Assertions.assertEquals(1, visited.size());
        Assertions.assertEquals(4, withInout.size());
        List<EDIFHierPortInst> withoutInout = hn.getLeafHierPortInsts(true, true, false, new HashSet<>(), false, false);
        Assertions.assertEquals(3, withoutInout.size());
    }

    @Test
    public void testOneBitBusPinScopedRegexpParentSubclassRefNameAndEscapedDollar() throws TclException {
        Design d = buildTestDesign();
        EDIFNetlist nl = d.getNetlist();
        EDIFCell top = nl.getTopCell();

        // 1. One-bit bus port data[0:0] -> pin name is data[0], not data[0:0] (both cached & uncached)
        EDIFCell bus1 = new EDIFCell(nl.getWorkLibrary(), "bus1_specialized");
        bus1.addProperty("ORIG_REF_NAME", "bus1");
        bus1.createPort("data[0:0]", EDIFDirection.INPUT, 1);
        top.createChildCellInst("u_bus1", bus1);

        RegularEdifCellLookup cached = new RegularEdifCellLookup(nl);
        cached.setCacheAllCellInsts(true);
        RegularEdifCellLookup uncached = new RegularEdifCellLookup(nl);
        uncached.setCacheAllCellInsts(false);
        Assertions.assertEquals(Arrays.asList("u_bus1/data[0]"),
                evalNamesWithLookup(d, cached, "get_pins -hier {u_bus1/*}"));
        Assertions.assertEquals(Arrays.asList("u_bus1/data[0]"),
                evalNamesWithLookup(d, cached, "get_pins -hier {*/data[0]}"));
        Assertions.assertEquals(Arrays.asList("u_bus1/data[0]"),
                evalNamesWithLookup(d, uncached, "get_pins -hier {u_bus1/*}"));
        cached.setCacheAllCellInsts(false);

        // 2. Scoped get_cells -hier -regexp with PARENT == u_clkgen matches scope-relative names
        Assertions.assertEquals(Arrays.asList("u_clkgen/ff_pclk"),
                evalNames(d, "current_instance u_clkgen\nget_cells -hier -regexp {ff_pclk} -filter {PARENT == u_clkgen}"));

        // 3. RegularEdifCellLookup subclass still resolves REF_NAME vs ORIG_REF_NAME accurately
        RegularEdifCellLookup subclassLookup = new RegularEdifCellLookup(nl) { };
        Assertions.assertEquals(Arrays.asList("u_bus1"),
                evalNamesWithLookup(d, subclassLookup, "get_cells -hier -filter {REF_NAME == bus1_specialized}"));
        Assertions.assertEquals(Collections.emptyList(),
                evalNamesWithLookup(d, subclassLookup, "get_cells -hier -filter {REF_NAME == bus1}"));
        Assertions.assertEquals(Arrays.asList("u_bus1"),
                evalNamesWithLookup(d, subclassLookup, "get_cells -hier -filter {ORIG_REF_NAME == bus1}"));

        // 4. UnsupportedCmdResult with escaped dollar + unbalanced brace does not get double-braced
        XDCConstraints c = XDCParser.parseXDC(d.getDevice(),
                Arrays.asList("set_false_path -from [get_clocks a\\$\\} b]"),
                new RegularEdifCellLookup(nl));
        List<String> emitted = c.getAllAsXdc().collect(Collectors.toList());
        Assertions.assertEquals(Arrays.asList("set_false_path -from [get_clocks a\\$\\} b]"), emitted);
        XDCConstraints reparsed = XDCParser.parseXDC(d.getDevice(), emitted, new RegularEdifCellLookup(nl));
        Assertions.assertEquals(emitted, reparsed.getAllAsXdc().collect(Collectors.toList()));
    }

    @Test
    public void testPinClockPatternlessHierRegexpUnsupportedHandlesSlashedWildcardsAndCacheClear() throws TclException {
        Design d = buildTestDesign();
        EDIFNetlist nl = d.getNetlist();
        EDIFCell top = nl.getTopCell();
        EDIFCell fdre = nl.getHDIPrimitive(Unisim.FDRE);
        EDIFCell clkgen = top.getCellInst("u_clkgen").getCellType();

        // 1. Pin-targeted create_clock must stay in unsupported constraints with [get_pins ...], not [get_ports ...]
        XDCConstraints pinClk = XDCParser.parseXDC(d.getDevice(),
                Arrays.asList("create_clock -period 10 -name c_pin [get_pins -hier bufg_top/O]"),
                new RegularEdifCellLookup(nl));
        Assertions.assertTrue(pinClk.getClockConstraints().isEmpty(), "Pin clock must not emit as port ClockConstraint");
        List<String> pinClkXdc = pinClk.getAllAsXdc().collect(Collectors.toList());
        Assertions.assertEquals(Arrays.asList("create_clock -period 10 -name c_pin [get_pins bufg_top/O]"), pinClkXdc);

        // 2. Patternless get_cells -hier under current_instance excludes the current instance itself
        List<String> patternlessCells = evalNames(d, "current_instance u_clkgen\nget_cells -hier");
        List<String> starCells = evalNames(d, "current_instance u_clkgen\nget_cells -hier *");
        Assertions.assertFalse(patternlessCells.contains("u_clkgen"), "Must exclude current_instance: " + patternlessCells);
        Assertions.assertEquals(starCells, patternlessCells);

        // 3. Patternless get_nets -regexp uses ".*" default rather than throwing PatternSyntaxException on "*"
        List<String> topRegexpNets = evalNames(d, "get_nets -regexp");
        Assertions.assertTrue(topRegexpNets.contains("clk_top_net"), "topRegexpNets: " + topRegexpNets);
        List<String> hierRegexpNets = evalNames(d, "get_nets -hier -regexp -filter {NAME =~ .*pclk.*}");
        Assertions.assertTrue(hierRegexpNets.contains("u_clkgen/pclk_net"), "hierRegexpNets: " + hierRegexpNets);

        // 4. Unsupported handles inside get_nets / get_pins / get_cells pattern or -filter args fall back cleanly
        List<String> unsupportedHandleLines = Arrays.asList(
                "set_property MARK_DEBUG true [get_nets [get_property NAME [get_clocks clk]]]",
                "set_property MARK_DEBUG true [get_nets [list clk_top_net [get_property NAME [get_clocks clk]]]]",
                "set_false_path -from [get_pins [get_property NAME [get_clocks clk]]]",
                "set_false_path -from [get_pins \"[get_property NAME [get_clocks clk]]/Q\"]",
                "set_false_path -from [get_cells [get_property NAME [get_clocks clk]]]",
                "set_false_path -from [get_cells -hier -filter \"NAME == [get_property NAME [get_clocks clk]]\"]"
        );
        XDCConstraints unsup = XDCParser.parseXDC(d.getDevice(), unsupportedHandleLines, new RegularEdifCellLookup(nl));
        Assertions.assertEquals(unsupportedHandleLines.size(), unsup.getUnsupportedConstraints().size());

        // 5. Wildcard get_nets matches flattened net locally named "flat/clk_0" inside child instance u_clkgen
        clkgen.createNet("flat/clk_0");
        RegularEdifCellLookup cached = new RegularEdifCellLookup(nl);
        cached.setCacheAllCellInsts(true);
        RegularEdifCellLookup uncached = new RegularEdifCellLookup(nl);
        uncached.setCacheAllCellInsts(false);
        Assertions.assertEquals(Arrays.asList("u_clkgen/flat/clk_0"),
                evalNamesWithLookup(d, cached, "get_nets u_clkgen/flat/clk_0"));
        Assertions.assertEquals(Arrays.asList("u_clkgen/flat/clk_0"),
                evalNamesWithLookup(d, cached, "get_nets u_clkgen/flat/clk_*"));
        Assertions.assertEquals(Arrays.asList("u_clkgen/flat/clk_0"),
                evalNamesWithLookup(d, uncached, "get_nets u_clkgen/flat/clk_*"));

        // 6. Wildcard get_pins / get_cells handles '/' inside flattened instance names ("blk/ff0", "u_clkgen/blk/ff1")
        top.createChildCellInst("blk/ff0", fdre);
        clkgen.createChildCellInst("blk/ff1", fdre);
        cached.clearSlashedNetsCache();
        Assertions.assertEquals(Arrays.asList("blk/ff0/Q"),
                evalNamesWithLookup(d, cached, "get_pins blk/ff*/Q"));
        Assertions.assertEquals(Arrays.asList("blk/ff0/Q"),
                evalNamesWithLookup(d, uncached, "get_pins blk/ff*/Q"));
        Assertions.assertEquals(Arrays.asList("u_clkgen/blk/ff1/Q"),
                evalNamesWithLookup(d, cached, "get_pins u_clkgen/blk/ff*/Q"));
        Assertions.assertEquals(Arrays.asList("blk/ff0"),
                evalNamesWithLookup(d, cached, "get_cells blk/ff*"));

        // 7. clearSlashedNetsCache() also invalidates hierIndex so newly added nets are visible to cached -hier queries
        List<String> beforeAdd = evalNamesWithLookup(d, cached, "get_nets -hier clk_*");
        Assertions.assertFalse(beforeAdd.contains("clk_new"));
        top.createNet("clk_new");
        cached.clearSlashedNetsCache();
        List<String> afterClear = evalNamesWithLookup(d, cached, "get_nets -hier clk_*");
        Assertions.assertTrue(afterClear.contains("clk_new"), "Expected clk_new after clearSlashedNetsCache: " + afterClear);
        cached.setCacheAllCellInsts(false);
    }
}
