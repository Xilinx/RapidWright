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
package com.xilinx.rapidwright.design.xdc;

import com.xilinx.rapidwright.edif.EDIFCell;
import com.xilinx.rapidwright.edif.EDIFPort;
import com.xilinx.rapidwright.timing.clock.ClockNetwork;

/** What object queries need to know of primitive cell types. */
final class CellTypes {
    private CellTypes() {
    }

    /** Whether a cell type is sequential: a primitive with a clock input pin. */
    static boolean isSequential(EDIFCell type) {
        if (type == null || !type.isLeafCellOrBlackBox()) return false;
        for (EDIFPort p : type.getPorts()) {
            if (p.isInput() && ClockNetwork.isClockPinName(p.getBusName())) return true;
        }
        return false;
    }

    /**
     * Whether a port of a primitive is a clock input, by its name (C, CB, or a name containing CLK): a scalar input,
     * as a bus with such a name is data (e.g. the C operand of a DSP).
     */
    static boolean isClockInput(EDIFPort p) {
        return p.isInput() && !p.isBus() && ClockNetwork.isClockPinName(p.getName());
    }

    /** The number of output (and inout) bits of a cell type */
    static int numOutputBits(EDIFCell type) {
        int n = 0;
        for (EDIFPort p : type.getPorts()) {
            if (!p.isInput()) n += p.getWidth();
        }
        return n;
    }

    private static boolean isProcessingSystem(EDIFCell type) {
        String n = type.getName();
        return n.length() > 2 && n.startsWith("PS") && Character.isDigit(n.charAt(2));
    }

    /**
     * The netlist name of a pin of a processing system that Vivado's constraints name differently: its internal clock
     * pins (e.g. PS11 PMCRCLKCLKINT[0]) are the netlist's pins without "INT" (PMCRCLKCLK[0]). Else null.
     */
    static String netlistPinName(EDIFCell type, String constraintName) {
        int b = constraintName.indexOf('[');
        String base = b < 0 ? constraintName : constraintName.substring(0, b);
        if (!isProcessingSystem(type) || !base.endsWith("INT") || base.length() == 3) return null;
        return base.substring(0, base.length() - 3) + constraintName.substring(base.length());
    }

    /** The other way round: the name in constraints of a pin of a processing system, or null */
    static String constraintPinName(EDIFCell type, String netlistName) {
        if (!isProcessingSystem(type)) return null;
        int b = netlistName.indexOf('[');
        return b < 0 ? netlistName + "INT" : netlistName.substring(0, b) + "INT" + netlistName.substring(b);
    }

    /**
     * Vivado's PRIMITIVE_GROUP and PRIMITIVE_SUBGROUP of a primitive, as "group.subgroup" (PRIMITIVE_TYPE is
     * group.subgroup.REF_NAME), from its type name; empty for a hierarchical cell (whose PRIMITIVE_TYPE is empty).
     */
    static String primitiveType(EDIFCell type) {
        return type == null || !type.isLeafCellOrBlackBox() ? "" : primitiveType(type.getName());
    }

    /** The same by the type name: it returns constants only and allocates nothing, so it needs no cache */
    static String primitiveType(String n) {
        if (n.startsWith("FDRE") || n.startsWith("FDSE") || n.startsWith("FDCE") || n.startsWith("FDPE")) {
            return "REGISTER.SDR";
        }
        if (n.equals("LDCE") || n.equals("LDPE") || n.equals("LDCE_1") || n.equals("LDPE_1")) return "REGISTER.LATCH";
        if (n.startsWith("IDDR") || n.startsWith("ODDR")) return "REGISTER.DDR";
        if (isLut(n)) return "CLB.LUT";
        if (isDistributedRam(n)) return "CLB.dram";
        if (n.startsWith("RAM") && !n.startsWith("RAMB")) return "CLB.LUTRAM";
        if (n.startsWith("ROM")) return "CLB.drom";
        if (n.startsWith("SRL")) return "CLB.SRL";
        if (n.startsWith("CARRY") || n.startsWith("LOOKAHEAD")) return "CLB.CARRY";
        if (n.equals("MUXF7") || n.equals("MUXF8") || n.equals("MUXF9")) return "CLB.MUXFX";
        if (n.startsWith("BUFG") || n.startsWith("MBUFG") || n.startsWith("BUFCE") || n.startsWith("BUFDIV")
                || n.equals("BUFR") || n.equals("BUFH")) {
            return "CLOCK.BUFFER";
        }
        if (n.startsWith("MMCM") || n.startsWith("PLL") || n.startsWith("XPLL") || n.startsWith("DPLL")) {
            return "CLOCK.PLL";
        }
        if (n.startsWith("GT") || n.startsWith("IBUFDS_GT") || n.startsWith("OBUFDS_GT")) return "ADVANCED.GT";
        if (n.startsWith("RAMB") || n.startsWith("FIFO")) return "BLOCKRAM.BRAM";
        if (n.startsWith("URAM")) return "BLOCKRAM.URAM";
        if (n.startsWith("DSP")) return "ARITHMETIC.DSP";
        if (n.startsWith("IBUF")) return "I/O.INPUT_BUFFER";
        if (n.startsWith("OBUF")) return "I/O.OUTPUT_BUFFER";
        if (n.startsWith("IOBUF")) return "I/O.BIDIR_BUFFER";
        return "OTHERS.others";
    }

    /** LUT1 to LUT6, also with _2 (LUT6_2), and LUT6CY */
    private static boolean isLut(String n) {
        if (!n.startsWith("LUT") || n.length() == 3 || n.charAt(3) < '1' || n.charAt(3) > '6') return false;
        return n.length() == 4 || n.length() == 6 && n.endsWith("_2") || n.equals("LUT6CY");
    }

    /** RAMD or RAMS with 32, 64 or 64E, also with X2 */
    private static boolean isDistributedRam(String n) {
        if (!n.startsWith("RAMD") && !n.startsWith("RAMS")) return false;
        int end = n.endsWith("X2") ? n.length() - 2 : n.length();
        return end == 6 && (n.startsWith("32", 4) || n.startsWith("64", 4)) || end == 7 && n.startsWith("64E", 4);
    }
}
