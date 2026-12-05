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

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.xilinx.rapidwright.design.Cell;
import com.xilinx.rapidwright.design.Design;
import com.xilinx.rapidwright.edif.EDIFCellInst;
import com.xilinx.rapidwright.edif.EDIFHierNet;
import com.xilinx.rapidwright.edif.EDIFHierPortInst;
import com.xilinx.rapidwright.edif.EDIFNetlist;
import com.xilinx.rapidwright.edif.EDIFPortInst;

/**
 * The cell pins of a design that the constraints fix at a logic value ({@code set_case_analysis}),
 * and those that are constants because of them. Vivado's timing analysis propagates such constants
 * and disables the timing arcs that can then never switch, so that no path goes through them;
 * {@link FamilyArcProvider} leaves the same arcs out of the graph.
 * <p>
 * A value set on an output pin of a cell (e.g. the output of a register that holds a configuration
 * value) makes the net of the pin a constant: the cell has no arc into that pin (a register launches
 * no path from it) and the net has no edge to its loads. A value set on an input pin fixes that input
 * of its cell alone: it has no edge from its net. A value set on a pin of a macro (e.g. a LUT6_2) is
 * that of the pins of the macro's cells that the pin connects inside it, through the macros that a
 * macro is made of (e.g. a LUT RAM). An input that never changes, by its own value or on a constant
 * net, has no arcs either, whatever its cell.
 * <p>
 * A value that the constraints set has precedence over a tie-off of the pin and over what follows from
 * the other values: all the set values apply before any constant is derived, so that the result does
 * not depend on the order of the constraints.
 * <p>
 * The constants propagate through the LUTs: the output of a LUT1 to LUT6 (also the LUT5 and LUT6 of a
 * LUT6_2) is a constant when the function, with the constant inputs fixed at their values (those tied
 * to power or ground included), is one. Other cells do not propagate constants here (carry LUTs,
 * carry look-ahead and carry chains, multiplexers, memories, DSP and other blocks), which keeps arcs
 * that Vivado disables but removes none that it times.
 * <p>
 * An instance is immutable once built and may be read from several threads.
 */
final class ConstantPins {

    private final Design design;
    private final EDIFNetlist netlist;
    /** The value of the constant nets, by their parent net */
    private final Map<EDIFHierNet, Boolean> netValues = new HashMap<>();
    /** The constant inputs of the LUT1 to LUT6 cells with any, as words of constant inputs (see {@link LutInputs}) */
    private final Map<Cell, Integer> lutConstants = new IdentityHashMap<>();
    /** The constant inputs, by port name, of the other cells with any */
    private final Map<Cell, Set<String>> constantInputs = new IdentityHashMap<>();
    /** The outputs, by port name, that drive a constant net, by cell */
    private final Map<Cell, Set<String>> constantOutputs = new IdentityHashMap<>();
    /** The constant nets whose loads are still to be visited */
    private final ArrayDeque<EDIFHierNet> work = new ArrayDeque<>();
    /** The LUT inputs that the constraints set, until all the set values are known; null afterwards */
    private List<EDIFHierPortInst> setLutInputs = new ArrayList<>();

    private ConstantPins(Design design) {
        this.design = design;
        this.netlist = design.getNetlist();
    }

    /**
     * Finds the constants of a design.
     * @param design The design.
     * @param caseValues The values (0 or 1) that the constraints set on pins, by pin name (the
     *                   hierarchical name of the cell, '/' and the name of the port instance).
     * @return The constant pins of the design.
     */
    static ConstantPins of(Design design, Map<String, Integer> caseValues) {
        ConstantPins constants = new ConstantPins(design);
        // All the set values first, then what follows from them: an output that the values of a part of
        // the inputs of its LUT seem to fix could be another with the rest of them
        for (Map.Entry<String, Integer> e : caseValues.entrySet()) {
            constants.setCaseValue(e.getKey(), e.getValue() != 0);
        }
        List<EDIFHierPortInst> lutInputs = constants.setLutInputs;
        constants.setLutInputs = null;
        for (EDIFHierPortInst pin : lutInputs) {
            constants.setConstantOutputs(design.getCell(pin.getFullHierarchicalInstName()), pin);
        }
        constants.propagate();
        return constants;
    }

    /**
     * Gets the inputs of a LUT cell (a LUT1 to LUT6) that are constants, other than those tied to
     * power or ground.
     * @param cell The cell.
     * @return A word of constant inputs (see {@link LutInputs#VALUE_SHIFT}), 0 if none.
     */
    int getLutConstants(Cell cell) {
        Integer constants = lutConstants.get(cell);
        return constants == null ? 0 : constants;
    }

    /**
     * Checks if an input of a cell is a constant, other than by being tied to power or ground.
     * @param cell The cell.
     * @param portName The name of the input port instance.
     * @return True if the input never changes.
     */
    boolean isConstantInput(Cell cell, String portName) {
        Set<String> ports = constantInputs.get(cell);
        if (ports != null) {
            return ports.contains(portName);
        }
        int i = LutInputs.getInputIndex(portName);
        return i >= 0 && ((getLutConstants(cell) >> i) & 1) != 0;
    }

    /**
     * Checks if an output of a cell is a constant: the constraints fix it at a value, or it is the output
     * of a LUT whose function became a constant.
     * @param cell The cell.
     * @param portName The name of the output port instance.
     * @return True if the output never changes.
     */
    boolean isConstantOutput(Cell cell, String portName) {
        Set<String> ports = constantOutputs.get(cell);
        return ports != null && ports.contains(portName);
    }

    /**
     * Checks if a cell has a pin that is a constant, other than by being tied to power or ground.
     * @param cell The cell.
     * @return True if it has one.
     */
    boolean hasConstantPin(Cell cell) {
        return lutConstants.containsKey(cell) || constantInputs.containsKey(cell) || constantOutputs.containsKey(cell);
    }

    /** Fixes the pin of a name at the value that the constraints set on it. */
    private void setCaseValue(String pinName, boolean value) {
        EDIFHierPortInst pin = netlist.getHierPortInstFromName(pinName);
        if (pin == null || pin.getPortInst().isTopLevelPort() || pin.getPortInst().getCellInst() == null) {
            return;
        }
        setCaseValue(pin, value);
    }

    /**
     * Fixes a pin at the value that the constraints set on it: a pin of a placed leaf cell, or the pins
     * of the placed cells of a macro that a pin of the macro connects inside it (its inputs for an input
     * of the macro, its output for an output), through the macros inside the macro if any (e.g. the
     * cells of a LUT RAM, each a macro of one cell).
     */
    private void setCaseValue(EDIFHierPortInst pin, boolean value) {
        if (pin.getCellType().isMacro()) {
            // (Only the pins of the cells of the macro itself: the net goes on outside it)
            EDIFHierNet internal = pin.getInternalNet();
            if (internal == null) {
                return;
            }
            for (EDIFPortInst inner : internal.getNet().getPortInsts()) {
                if (inner.getCellInst() != null && inner.isOutput() == pin.isOutput()) {
                    setCaseValue(new EDIFHierPortInst(internal.getHierarchicalInst(), inner), value);
                }
            }
            return;
        }
        Cell c = design.getCell(pin.getFullHierarchicalInstName());
        if (c == null || c.getBEL() == null || c.getSiteInst() == null) {
            return;
        }
        if (pin.isOutput()) {
            setConstantOutput(c, pin, value);
        } else {
            setConstantInput(c, pin, value);
        }
    }

    /** Makes an output of a cell and its net constants, unless the net already is one. */
    private void setConstantOutput(Cell c, EDIFHierPortInst output, boolean value) {
        EDIFHierNet net = output.getHierarchicalNet();
        if (net == null) {
            return;
        }
        EDIFHierNet parent = netlist.getParentNet(net);
        if (parent != null) {
            net = parent;
        }
        if (netValues.putIfAbsent(net, value) == null) {
            constantOutputs.computeIfAbsent(c, k -> new HashSet<>(2)).add(output.getPortInst().getName());
            work.add(net);
        }
    }

    /**
     * Fixes an input of a cell, and makes the outputs of a LUT whose function is then a constant
     * constants (once all the values that the constraints set are known).
     */
    private void setConstantInput(Cell c, EDIFHierPortInst pin, boolean value) {
        EDIFPortInst portInst = pin.getPortInst();
        int lutSize = LutInputs.getSize(pin.getCellType().getName());
        int i = LutInputs.getInputIndex(portInst.getName());
        if (lutSize == 0 || i < 0) {
            constantInputs.computeIfAbsent(c, k -> new HashSet<>(2)).add(portInst.getName());
            return;
        }
        int constants = getLutConstants(c);
        if ((constants & (1 << i)) != 0) {
            return;
        }
        constants |= (1 << i) | (value ? 1 << (LutInputs.VALUE_SHIFT + i) : 0);
        lutConstants.put(c, constants);
        if (setLutInputs != null) {
            setLutInputs.add(pin);
        } else {
            setConstantOutputs(c, pin);
        }
    }

    /**
     * Makes the outputs of a LUT constants if its function, with its constant inputs fixed at their
     * values, is one.
     * @param c The LUT cell.
     * @param pin One of its pins.
     */
    private void setConstantOutputs(Cell c, EDIFHierPortInst pin) {
        EDIFCellInst cellInst = pin.getPortInst().getCellInst();
        int lutSize = LutInputs.getSize(pin.getCellType().getName());
        int v = LutInputs.getConstantOutput(design, c, cellInst, lutSize, getLutConstants(c));
        if (v < 0) {
            return;
        }
        for (EDIFPortInst out : cellInst.getPortInsts()) {
            if (out.isOutput() && out.getNet() != null) {
                setConstantOutput(c, new EDIFHierPortInst(pin.getHierarchicalInst(), out), v == 1);
            }
        }
    }

    /** Visits the loads of the constant nets. */
    private void propagate() {
        Map<EDIFHierNet, List<EDIFHierPortInst>> pinMap = work.isEmpty() ? null : netlist.getPhysicalNetPinMap();
        while (!work.isEmpty()) {
            EDIFHierNet net = work.poll();
            boolean value = netValues.get(net);
            List<EDIFHierPortInst> pins = pinMap.get(net);
            if (pins == null) continue;
            for (EDIFHierPortInst p : pins) {
                if (!p.isInput() || p.getPortInst().isTopLevelPort()) continue;
                Cell c = design.getCell(p.getFullHierarchicalInstName());
                if (c == null || c.getBEL() == null || c.getSiteInst() == null) continue;
                setConstantInput(c, p, value);
            }
        }
    }
}
