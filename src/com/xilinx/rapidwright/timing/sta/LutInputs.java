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

import com.xilinx.rapidwright.design.Cell;
import com.xilinx.rapidwright.design.Design;
import com.xilinx.rapidwright.design.Net;
import com.xilinx.rapidwright.design.NetType;
import com.xilinx.rapidwright.design.tools.LUTTools;
import com.xilinx.rapidwright.edif.EDIFCell;
import com.xilinx.rapidwright.edif.EDIFCellInst;
import com.xilinx.rapidwright.edif.EDIFPortInst;

/**
 * The inputs of LUT cells that their function depends on: the arc providers give no timing arc to
 * the others, as Vivado does not time through them. Also the outputs of LUT cells that are constants
 * once their constant inputs are fixed, for {@link ConstantPins}.
 */
final class LutInputs {

    /**
     * In a word of constant inputs, bit i is set if input I&lt;i&gt; is constant and bit
     * {@code VALUE_SHIFT + i} if its value is 1.
     */
    static final int VALUE_SHIFT = 8;

    private LutInputs() {
    }

    /**
     * Gets the number of inputs of a LUT1 to LUT6 cell type.
     * @param cellType The cell type.
     * @return The number of inputs, 0 if the type is not one of these LUTs.
     */
    static int getSize(String cellType) {
        if (cellType.length() == 4 && cellType.startsWith("LUT")) {
            char n = cellType.charAt(3);
            if (n >= '1' && n <= '6') {
                return n - '0';
            }
        }
        return 0;
    }

    /**
     * Gets the index of a LUT input port.
     * @param portName The name of the port instance.
     * @return i for I&lt;i&gt; (0 to 5), -1 for any other name.
     */
    static int getInputIndex(String portName) {
        if (portName.length() == 2 && portName.charAt(0) == 'I') {
            int i = portName.charAt(1) - '0';
            return i >= 0 && i <= 5 ? i : -1;
        }
        return -1;
    }

    /**
     * Finds the inputs that the function of a LUT depends on, as Vivado times no arc from the others:
     * the LUT5 and LUT6 of a LUT6_2 take their function from the LUT6_2 (the LUT5 its lower half), and
     * the sixth input of a LUT6_2 tied to a constant fixes the half of the function that its LUT6
     * computes; other inputs tied to constants keep their arcs.
     * @param design The design.
     * @param c The LUT cell.
     * @param cellInst Its cell instance.
     * @param lutSize Its number of inputs.
     * @return A mask whose bit i is set if the function depends on input I&lt;i&gt; (all bits if the
     * function is unknown).
     */
    static int getDependencies(Design design, Cell c, EDIFCellInst cellInst, int lutSize) {
        return getDependencies(design, c, cellInst, lutSize, false);
    }

    /**
     * Finds the inputs that the function of a LUT depends on (see
     * {@link #getDependencies(Design, Cell, EDIFCellInst, int)}).
     * @param propagateConstants Whether to fix every input tied to a constant at its value, as Vivado's
     *                           constant propagation does: the function restricted to the other inputs
     *                           may then not depend on some of them (e.g. a LUT5 whose INIT is 0 once
     *                           its GND inputs are fixed has no arcs at all), and the constant inputs
     *                           have no arcs either.
     */
    static int getDependencies(Design design, Cell c, EDIFCellInst cellInst, int lutSize,
                               boolean propagateConstants) {
        return getDependencies(design, c, cellInst, lutSize, propagateConstants, 0);
    }

    /**
     * Finds the inputs that the function of a LUT depends on (see
     * {@link #getDependencies(Design, Cell, EDIFCellInst, int, boolean)}), with more constant inputs
     * than those tied to power or ground.
     * @param constants The inputs of the cell that are constant for another reason (see
     *                  {@link ConstantPins}), as a word of constant inputs (see {@link #VALUE_SHIFT});
     *                  0 for none.
     */
    static int getDependencies(Design design, Cell c, EDIFCellInst cellInst, int lutSize,
                               boolean propagateConstants, int constants) {
        int all = (1 << lutSize) - 1;
        EDIFCellInst functionInst = getFunctionInst(design, c, cellInst);
        if (functionInst == null) {
            return all;
        }
        long init;
        try {
            init = LUTTools.getInitValue(functionInst.getProperty(LUTTools.LUT_INIT).getValue());
        } catch (RuntimeException e) {
            return all;
        }
        // Unless constants are propagated, keep the arcs of inputs tied to constants, except for the
        // sixth input of a LUT6_2 that uses both its outputs: its LUT6 then computes the upper half of
        // the function
        if (propagateConstants || functionInst != cellInst) {
            constants = addTiedInputs(constants, getTiedInputs(c, functionInst, propagateConstants ? 0 : 5, lutSize));
        }
        int constMask = constants & all;
        int constValue = (constants >>> VALUE_SHIFT) & constMask;
        int dependencies = 0;
        for (int row = 0; row <= all; row++) {
            if ((row & constMask) != constValue) continue;
            for (int i = 0; i < lutSize; i++) {
                int bit = 1 << i;
                if ((constMask & bit) != 0 || (row & bit) != 0) continue;
                if (((init >>> row) & 1) != ((init >>> (row | bit)) & 1)) {
                    dependencies |= bit;
                }
            }
        }
        return dependencies;
    }

    /**
     * Gets the value of the output of a LUT whose function, with its constant inputs fixed at their
     * values, is a constant.
     * @param design The design.
     * @param c The LUT cell: a LUT1 to LUT6 (also the LUT5 or LUT6 of a LUT6_2).
     * @param cellInst Its cell instance.
     * @param lutSize Its number of inputs.
     * @param constants The inputs of the cell that are constant besides those tied to power or ground,
     *                  as a word of constant inputs (see {@link #VALUE_SHIFT}); 0 for none.
     * @return 0 or 1, the constant value of the output; -1 if it is not constant or the function is
     * unknown.
     */
    static int getConstantOutput(Design design, Cell c, EDIFCellInst cellInst, int lutSize, int constants) {
        EDIFCellInst functionInst = getFunctionInst(design, c, cellInst);
        if (functionInst == null) {
            return -1;
        }
        long init;
        try {
            init = LUTTools.getInitValue(functionInst.getProperty(LUTTools.LUT_INIT).getValue());
        } catch (RuntimeException e) {
            return -1;
        }
        return getConstantValue(init, lutSize, addTiedInputs(constants, getTiedInputs(c, functionInst, 0, lutSize)));
    }

    /**
     * Adds the inputs tied to power or ground to the constant inputs of a LUT: an input that already has
     * a value keeps it.
     * @param constants The constant inputs, as a word of constant inputs (see {@link #VALUE_SHIFT}).
     * @param tied The tied inputs, as such a word.
     * @return The word of both.
     */
    static int addTiedInputs(int constants, int tied) {
        int free = ~constants & ((1 << VALUE_SHIFT) - 1);
        return constants | (tied & (free | (free << VALUE_SHIFT)));
    }

    /**
     * Gets the instance that has the function of a LUT cell: the LUT6_2 of its LUT5 or LUT6, else
     * the cell's own.
     * @return The instance, or null if it is not found.
     */
    private static EDIFCellInst getFunctionInst(Design design, Cell c, EDIFCellInst cellInst) {
        EDIFCell parent = c.getParentCell();
        if (parent != null && parent.getName().equals("LUT6_2")) {
            return design.getNetlist().getCellInstFromHierName(c.getParentHierarchicalInstName());
        }
        return cellInst;
    }

    /**
     * Finds the inputs of a LUT cell that are tied to power or ground, in the netlist or by the
     * routing of its site.
     * @param c The cell.
     * @param functionInst The instance with the inputs (see {@link #getFunctionInst}).
     * @param first The first input to look at.
     * @param lutSize The number of inputs.
     * @return A word of constant inputs (see {@link #VALUE_SHIFT}).
     */
    private static int getTiedInputs(Cell c, EDIFCellInst functionInst, int first, int lutSize) {
        int constants = 0;
        for (int i = first; i < lutSize; i++) {
            EDIFPortInst portInst = functionInst.getPortInst("I" + i);
            if (portInst == null || portInst.getNet() == null) {
                continue;
            }
            Net physNet = null;
            String physPin = c.getPhysicalPinMapping("I" + i);
            if (physPin != null && c.getBEL().getPin(physPin) != null) {
                physNet = c.getSiteInst().getNetFromSiteWire(c.getBEL().getPin(physPin).getSiteWireName());
            }
            if (portInst.getNet().isGND() || (physNet != null && physNet.getType() == NetType.GND)) {
                constants |= 1 << i;
            } else if (portInst.getNet().isVCC() || (physNet != null && physNet.getType() == NetType.VCC)) {
                constants |= (1 << i) | (1 << (VALUE_SHIFT + i));
            }
        }
        return constants;
    }

    /**
     * Evaluates a LUT function with some inputs fixed.
     * @param init The function: bit r is its value for the inputs whose bits are those of r.
     * @param size The number of inputs.
     * @param constants The constant inputs, as a word of constant inputs (see {@link #VALUE_SHIFT}).
     * @return 0 or 1 if the function has that value for every value of the other inputs, else -1.
     */
    static int getConstantValue(long init, int size, int constants) {
        int all = (1 << size) - 1;
        int constMask = constants & all;
        int constValue = (constants >>> VALUE_SHIFT) & constMask;
        int value = -1;
        for (int row = 0; row <= all; row++) {
            if ((row & constMask) != constValue) continue;
            int bit = (int) ((init >>> row) & 1);
            if (value < 0) {
                value = bit;
            } else if (value != bit) {
                return -1;
            }
        }
        return value;
    }

    /**
     * Checks if a LUT input has timing arcs.
     * @param portName The name of the input port instance (I0 to I5).
     * @param dependencies The LUT's dependencies, see {@link #getDependencies}.
     * @return False for an input I&lt;i&gt; that the function does not depend on.
     */
    static boolean isUsed(String portName, int dependencies) {
        if (portName.length() == 2 && portName.charAt(0) == 'I') {
            int i = portName.charAt(1) - '0';
            return i < 0 || i > 5 || ((dependencies >> i) & 1) != 0;
        }
        return true;
    }
}
