/*
 *
 * Copyright (c) 2026, Advanced Micro Devices, Inc.
 * All rights reserved.
 *
 * Author: Chris Lavin, Advanced Micro Devices, Inc.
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

package com.xilinx.rapidwright.timing.sta;

import java.util.Collections;
import java.util.List;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import com.xilinx.rapidwright.design.Cell;
import com.xilinx.rapidwright.design.Design;
import com.xilinx.rapidwright.edif.EDIFCell;
import com.xilinx.rapidwright.edif.EDIFHierCellInst;
import com.xilinx.rapidwright.edif.EDIFHierPortInst;
import com.xilinx.rapidwright.edif.EDIFNetlist;
import com.xilinx.rapidwright.edif.EDIFPortInst;
import com.xilinx.rapidwright.support.RapidWrightDCP;
import com.xilinx.rapidwright.timing.TimingManager;
import com.xilinx.rapidwright.timing.clock.TimingConstraints;
import com.xilinx.rapidwright.timing.family.Corner;

/**
 * Tests the pins that the constraints of a design fix at a value and the constants that follow from them
 * ({@link ConstantPins}), and the timing arcs that the graph leaves out for them, as Vivado's constant
 * propagation disables them.
 */
public class TestConstantPins {

    /** A flip-flop and a LUT input that its output drives */
    private static final class Target {
        Cell ff;
        Cell lut;
        /** The index of the LUT input that the flip-flop drives, and of another input of the LUT */
        int constant;
        int other;
        int lutSize;
    }

    private static boolean hasOutEdge(StaGraph g, String pinName, byte kind) {
        int p = g.getPin(pinName);
        for (int i = 0; p >= 0 && i < g.getOutDegree(p); i++) {
            if (g.getEdgeKind(g.getOutEdge(p, i)) == kind) {
                return true;
            }
        }
        return false;
    }

    private static StaGraph build(Design d, FamilyArcProvider provider) {
        return new StaGraphBuilder(d, provider).build();
    }

    /**
     * Finds a flip-flop that launches a path into an input of a LUT (not one of a LUT6_2) with at least two
     * inputs, which the graph times.
     */
    private static Target findTarget(Design d, StaGraph g) {
        EDIFNetlist netlist = d.getNetlist();
        for (Cell ff : d.getCells()) {
            if (!ff.getType().equals("FDRE") || ff.isRoutethru()) continue;
            EDIFHierCellInst inst = ff.getEDIFHierCellInst();
            if (inst == null || inst.getInst().getPortInst("Q") == null || inst.getInst().getPortInst("D") == null
                    || inst.getInst().getPortInst("CE") == null || inst.getInst().getPortInst("R") == null) continue;
            String name = inst.getFullHierarchicalInstName();
            if (!hasOutEdge(g, name + "/C", StaGraph.CLK_TO_Q)) continue;
            List<EDIFHierPortInst> pins = FamilyArcProvider.getPhysicalPins(netlist,
                    new EDIFHierPortInst(inst.getParent(), inst.getInst().getPortInst("Q")));
            if (pins == null) continue;
            for (EDIFHierPortInst p : pins) {
                int size = LutInputs.getSize(p.getCellType().getName());
                int i = LutInputs.getInputIndex(p.getPortInst().getName());
                if (size < 2 || i < 0 || !p.isInput()) continue;
                Cell lut = d.getCell(p.getFullHierarchicalInstName());
                if (lut == null || lut.getBEL() == null) continue;
                EDIFCell parent = lut.getParentCell();
                if (parent != null && parent.getName().equals("LUT6_2")) continue;
                String lutName = p.getFullHierarchicalInstName();
                if (!hasOutEdge(g, lutName + "/I" + i, StaGraph.CELL_COMB)) continue;
                // Another input of the LUT, on a net that is neither the flip-flop's nor a constant
                for (int j = 0; j < size; j++) {
                    EDIFPortInst otherPort = p.getPortInst().getCellInst().getPortInst("I" + j);
                    if (j == i || otherPort == null || otherPort.getNet() == null
                            || otherPort.getNet() == p.getPortInst().getNet()
                            || otherPort.getNet().isGND() || otherPort.getNet().isVCC()) continue;
                    Target t = new Target();
                    t.ff = ff;
                    t.lut = lut;
                    t.constant = i;
                    t.other = j;
                    t.lutSize = size;
                    return t;
                }
            }
        }
        return null;
    }

    /**
     * Sets the function of a LUT: with input {@code constant} at {@code value} it is input {@code other} (or 0
     * if {@code zero}), else the inverse of input {@code other}.
     */
    private static void setFunction(Target t, boolean value, boolean zero) {
        long init = 0;
        for (int row = 0; row < (1 << t.lutSize); row++) {
            boolean selected = (((row >> t.constant) & 1) != 0) == value;
            boolean other = ((row >> t.other) & 1) != 0;
            boolean out = selected ? !zero && other : !other;
            if (out) {
                init |= 1L << row;
            }
        }
        t.lut.getEDIFHierCellInst().getInst().addProperty("INIT", (1 << t.lutSize) + "'h" + Long.toHexString(init));
    }

    /** The number of edges into a pin of a graph, 0 if the graph does not have the pin */
    private static int inDegree(StaGraph g, String pinName) {
        int p = g.getPin(pinName);
        return p < 0 ? 0 : g.getInDegree(p);
    }

    /** The number of edges out of a pin of a graph, 0 if the graph does not have the pin */
    private static int outDegree(StaGraph g, String pinName) {
        int p = g.getPin(pinName);
        return p < 0 ? 0 : g.getOutDegree(p);
    }

    /**
     * A value that the constraints set on the output of a flip-flop (set_case_analysis) makes it a constant: like
     * Vivado, the graph launches no path from it, has no edge from it to its loads, and gives the LUT that it
     * drives the arcs of its function with that input fixed, down to none when that function is a constant,
     * which then propagates to the LUT's loads. A value set on an input of the LUT fixes that input alone.
     */
    @ParameterizedTest
    @ValueSource(strings = {"picoblaze_2022.2.dcp", "picoblaze_ooc_X10Y235_2022_1.dcp"})
    public void testCaseAnalysis(String dcp) {
        Design d = RapidWrightDCP.loadDCP(dcp);
        FamilyArcProvider provider = new FamilyArcProvider(d, Corner.SLOW_MAX);
        StaGraph g = build(d, provider);
        Target t = findTarget(d, g);
        Assertions.assertNotNull(t, "no flip-flop driving a timed LUT input");
        String ffName = t.ff.getEDIFHierCellInst().getFullHierarchicalInstName();
        String lutName = t.lut.getEDIFHierCellInst().getFullHierarchicalInstName();
        String constantPin = lutName + "/I" + t.constant;
        String otherPin = lutName + "/I" + t.other;

        for (boolean value : new boolean[] {false, true}) {
            // The LUT: input "other" when the flip-flop's input has the value, else the inverse of input "other"
            setFunction(t, value, false);
            provider.setCaseAnalysis(null);
            g = build(d, provider);
            Assertions.assertTrue(hasOutEdge(g, ffName + "/C", StaGraph.CLK_TO_Q));
            Assertions.assertTrue(outDegree(g, ffName + "/Q") > 0);
            Assertions.assertEquals(1, inDegree(g, constantPin));
            Assertions.assertTrue(hasOutEdge(g, constantPin, StaGraph.CELL_COMB));
            Assertions.assertTrue(hasOutEdge(g, otherPin, StaGraph.CELL_COMB));
            Assertions.assertTrue(outDegree(g, lutName + "/O") > 0);

            // The value on the flip-flop's output: it launches nothing and its net has no edges
            provider.setCaseAnalysis(Collections.singletonMap(ffName + "/Q", value ? 1 : 0));
            g = build(d, provider);
            Assertions.assertFalse(hasOutEdge(g, ffName + "/C", StaGraph.CLK_TO_Q));
            Assertions.assertEquals(0, outDegree(g, ffName + "/Q"));
            Assertions.assertEquals(0, inDegree(g, constantPin));
            // The LUT is now a buffer of its input "other": only that input has an arc
            for (int i = 0; i < t.lutSize; i++) {
                Assertions.assertEquals(i == t.other, hasOutEdge(g, lutName + "/I" + i, StaGraph.CELL_COMB), "I" + i);
            }
            Assertions.assertTrue(outDegree(g, lutName + "/O") > 0);

            // The opposite value: the LUT is an inverter of its input "other"
            provider.setCaseAnalysis(Collections.singletonMap(ffName + "/Q", value ? 0 : 1));
            g = build(d, provider);
            Assertions.assertFalse(hasOutEdge(g, ffName + "/C", StaGraph.CLK_TO_Q));
            Assertions.assertFalse(hasOutEdge(g, constantPin, StaGraph.CELL_COMB));
            Assertions.assertTrue(hasOutEdge(g, otherPin, StaGraph.CELL_COMB));

            // The value on the LUT input instead: the flip-flop still launches its paths, but none into that input
            provider.setCaseAnalysis(Collections.singletonMap(constantPin, value ? 1 : 0));
            g = build(d, provider);
            Assertions.assertTrue(hasOutEdge(g, ffName + "/C", StaGraph.CLK_TO_Q));
            Assertions.assertEquals(0, inDegree(g, constantPin));
            for (int i = 0; i < t.lutSize; i++) {
                Assertions.assertEquals(i == t.other, hasOutEdge(g, lutName + "/I" + i, StaGraph.CELL_COMB), "I" + i);
            }

            // With a function that is 0 for the value, the LUT has no arc and its output is a constant: no edge
            // to its loads
            setFunction(t, value, true);
            provider.setCaseAnalysis(null);
            g = build(d, provider);
            Assertions.assertTrue(outDegree(g, lutName + "/O") > 0);
            int numEdges = g.getNumEdges();
            provider.setCaseAnalysis(Collections.singletonMap(ffName + "/Q", value ? 1 : 0));
            g = build(d, provider);
            for (int i = 0; i < t.lutSize; i++) {
                Assertions.assertFalse(hasOutEdge(g, lutName + "/I" + i, StaGraph.CELL_COMB), "I" + i);
            }
            Assertions.assertEquals(0, outDegree(g, lutName + "/O"));

            // A value on a pin that is not one of a placed cell changes nothing
            provider.setCaseAnalysis(Collections.singletonMap("no_such_cell/Q", 1));
            Assertions.assertEquals(numEdges, build(d, provider).getNumEdges());
        }
    }

    /**
     * A value that the constraints set on the data input of a flip-flop fixes that input: no edge into it, so that
     * it is no timing endpoint, while its driver keeps its other loads.
     */
    @Test
    public void testCaseAnalysisOfFlipFlopInput() {
        Design d = RapidWrightDCP.loadDCP("picoblaze_2022.2.dcp");
        FamilyArcProvider provider = new FamilyArcProvider(d, Corner.SLOW_MAX);
        StaGraph g = build(d, provider);
        Target t = findTarget(d, g);
        Assertions.assertNotNull(t);
        String pin = t.ff.getEDIFHierCellInst().getFullHierarchicalInstName() + "/D";
        Assertions.assertEquals(1, inDegree(g, pin));
        Assertions.assertTrue(g.isPinKind(g.getPin(pin), StaGraph.PIN_END));
        // (The edges into a pin are numbered from getInEdgeStart())
        int driver = g.getEdgeFrom(g.getInEdgeStart(g.getPin(pin)));
        String driverName = g.getPinName(driver);
        int loads = g.getOutDegree(driver);
        provider.setCaseAnalysis(Collections.singletonMap(pin, 0));
        g = build(d, provider);
        Assertions.assertEquals(0, inDegree(g, pin));
        Assertions.assertFalse(g.getPin(pin) >= 0 && g.isPinKind(g.getPin(pin), StaGraph.PIN_END));
        Assertions.assertEquals(loads - 1, outDegree(g, driverName));
        Assertions.assertTrue(hasOutEdge(g, t.ff.getEDIFHierCellInst().getFullHierarchicalInstName() + "/C",
                StaGraph.CLK_TO_Q));
    }

    /**
     * A value on a pin of a LUT6_2 is that of the pins of its two LUTs that the pin connects: an input fixes
     * that input of both, an output only the LUT that drives it.
     */
    @Test
    public void testCaseAnalysisOfMacroPins() {
        Design d = RapidWrightDCP.loadDCP("picoblaze_2022.2.dcp");
        FamilyArcProvider provider = new FamilyArcProvider(d, Corner.SLOW_MAX);
        StaGraph g = build(d, provider);
        // A LUT6_2 whose two LUTs both have an arc from one of its inputs, on a net with other loads than these
        // two, and whose LUT6 drives a net
        String macro = null;
        int input = -1;
        String driver = null;
        int loads = 0;
        for (Cell c : d.getCells()) {
            EDIFCell parent = c.getParentCell();
            if (!c.getType().equals("LUT6") || parent == null || !parent.getName().equals("LUT6_2")) continue;
            String name = c.getParentHierarchicalInstName();
            if (outDegree(g, name + "/LUT6/O") == 0) continue;
            for (int i = 0; i < 5 && input < 0; i++) {
                if (!hasOutEdge(g, name + "/LUT6/I" + i, StaGraph.CELL_COMB)
                        || !hasOutEdge(g, name + "/LUT5/I" + i, StaGraph.CELL_COMB)
                        || inDegree(g, name + "/LUT6/I" + i) != 1 || inDegree(g, name + "/LUT5/I" + i) != 1) continue;
                int from = g.getEdgeFrom(g.getInEdgeStart(g.getPin(name + "/LUT6/I" + i)));
                if (from != g.getEdgeFrom(g.getInEdgeStart(g.getPin(name + "/LUT5/I" + i)))
                        || g.getOutDegree(from) <= 2) continue;
                macro = name;
                input = i;
                driver = g.getPinName(from);
                loads = g.getOutDegree(from);
            }
            if (input >= 0) break;
        }
        Assertions.assertNotNull(macro, "no LUT6_2 with an input that both its LUTs use");

        // The input of the macro: that of its two LUTs, not the other loads of its net
        provider.setCaseAnalysis(Collections.singletonMap(macro + "/I" + input, 0));
        g = build(d, provider);
        Assertions.assertFalse(hasOutEdge(g, macro + "/LUT6/I" + input, StaGraph.CELL_COMB));
        Assertions.assertFalse(hasOutEdge(g, macro + "/LUT5/I" + input, StaGraph.CELL_COMB));
        Assertions.assertEquals(0, inDegree(g, macro + "/LUT6/I" + input));
        Assertions.assertEquals(0, inDegree(g, macro + "/LUT5/I" + input));
        Assertions.assertEquals(loads - 2, outDegree(g, driver));

        provider.setCaseAnalysis(Collections.singletonMap(macro + "/O6", 1));
        g = build(d, provider);
        Assertions.assertEquals(0, inDegree(g, macro + "/LUT6/O"));
        Assertions.assertEquals(0, outDegree(g, macro + "/LUT6/O"));
        Assertions.assertTrue(hasOutEdge(g, macro + "/LUT5/I" + input, StaGraph.CELL_COMB));
    }

    /** The timing analysis of a design takes the constants from its set_case_analysis constraints. */
    @Test
    public void testCaseAnalysisOfDesignConstraints() {
        Design d = RapidWrightDCP.loadDCP("picoblaze_2022.2.dcp");
        TimingManager tm = new TimingManager(d);
        Target t = findTarget(d, tm.getStaGraph());
        Assertions.assertNotNull(t);
        String ffName = t.ff.getEDIFHierCellInst().getFullHierarchicalInstName();
        int arcs = tm.getStaGraph().getNumEdges();
        d.addXDCConstraint("set_case_analysis 0 [get_pins {" + ffName + "/Q}]");
        Assertions.assertEquals(0, TimingConstraints.fromDesign(d).getCaseValues().get(ffName + "/Q"));
        tm = new TimingManager(d);
        Assertions.assertFalse(hasOutEdge(tm.getStaGraph(), ffName + "/C", StaGraph.CLK_TO_Q));
        Assertions.assertEquals(0, outDegree(tm.getStaGraph(), ffName + "/Q"));
        Assertions.assertTrue(tm.getStaGraph().getNumEdges() < arcs);
    }

    /** A LUT function with some inputs fixed is a constant or not. */
    @Test
    public void testConstantValue() {
        int v = LutInputs.VALUE_SHIFT;
        // AND2
        Assertions.assertEquals(-1, LutInputs.getConstantValue(0x8, 2, 0));
        Assertions.assertEquals(0, LutInputs.getConstantValue(0x8, 2, 0b01));
        Assertions.assertEquals(-1, LutInputs.getConstantValue(0x8, 2, 0b01 | (0b01 << v)));
        Assertions.assertEquals(1, LutInputs.getConstantValue(0x8, 2, 0b11 | (0b11 << v)));
        // OR2
        Assertions.assertEquals(1, LutInputs.getConstantValue(0xE, 2, 0b10 | (0b10 << v)));
        Assertions.assertEquals(-1, LutInputs.getConstantValue(0xE, 2, 0b10));
        // The lower half of a LUT6 function, as the LUT5 of a LUT6_2 computes it, and its lower 16 bits
        long init = 0xFFFFFFFF0000FFFFL;
        Assertions.assertEquals(1, LutInputs.getConstantValue(init, 6, 0b100000 | (0b100000 << v)));
        Assertions.assertEquals(-1, LutInputs.getConstantValue(init, 5, 0));
        Assertions.assertEquals(0, LutInputs.getConstantValue(init, 5, 0b10000 | (0b10000 << v)));
        Assertions.assertEquals(1, LutInputs.getConstantValue(init, 4, 0));
        // An input that has a value keeps it when it is also tied
        Assertions.assertEquals(0b01, LutInputs.addTiedInputs(0b01, 0b01 | (0b01 << v)));
        Assertions.assertEquals(0b11 | (0b10 << v), LutInputs.addTiedInputs(0b01, 0b11 | (0b11 << v)));
        Assertions.assertEquals(0b11 | (0b01 << v), LutInputs.addTiedInputs(0b01 | (0b01 << v), 0b10));
        // Inputs
        Assertions.assertEquals(3, LutInputs.getInputIndex("I3"));
        Assertions.assertEquals(-1, LutInputs.getInputIndex("O"));
        Assertions.assertEquals(-1, LutInputs.getInputIndex("I6"));
    }
}
