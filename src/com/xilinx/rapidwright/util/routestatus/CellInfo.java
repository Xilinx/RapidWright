/*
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

package com.xilinx.rapidwright.util.routestatus;

import static com.xilinx.rapidwright.util.routestatus.RouteStatusNetlist.CHUNK;
import static com.xilinx.rapidwright.util.routestatus.RouteStatusNetlist.isBusBit;
import static com.xilinx.rapidwright.util.routestatus.RouteStatusNetlist.isBusRangeDeclaration;
import static com.xilinx.rapidwright.util.routestatus.RouteStatusNetlist.isPrimitive;
import static com.xilinx.rapidwright.util.routestatus.RouteStatusNetlist.pow31;
import static com.xilinx.rapidwright.util.routestatus.RouteStatusNetlist.slot;

import java.util.Arrays;
import java.util.Collection;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

import com.xilinx.rapidwright.design.NetType;
import com.xilinx.rapidwright.edif.EDIFCell;
import com.xilinx.rapidwright.edif.EDIFCellInst;
import com.xilinx.rapidwright.edif.EDIFNet;
import com.xilinx.rapidwright.edif.EDIFPort;
import com.xilinx.rapidwright.edif.EDIFPortInst;
import com.xilinx.rapidwright.util.ParallelismTools;

/** The connectivity of a (non-leaf) cell definition, precomputed once for all its instances. */
final class CellInfo {

    /** Connection kinds of a port instance on a net, as precomputed per cell definition */
    static final byte OWN_PORT = 0;
    static final byte LEAF_OUTPUT = 1;
    static final byte LEAF_INPUT = 2;
    static final byte LEAF_INOUT = 3;
    static final byte HIER = 4;
    /** Pins of black boxes (leaf cells that are not primitives) are not counted */
    static final byte BLACK_BOX = 5;
    static final byte BLACK_BOX_OUTPUT = 6;
    static final byte BLACK_BOX_INOUT = 7;
    /** Flags of a port instance on a net, combined with its connection kind */
    static final byte KIND_MASK = 0x0f;
    /** A hierarchical output port that dangles inside the child */
    static final byte DANGLING = 0x10;
    /** A hierarchical output port that only has a net inside the child */
    static final byte PORT_ONLY = 0x20;
    /** A hierarchical inout port that dangles inside the child */
    static final byte DANGLING_INOUT = 0x40;
    /** A hierarchical output port */
    static final byte CHILD_OUTPUT = (byte) 0x80;

    final int numSlots;
    final EDIFNet[] nets;
    /** Per net: the hash code of its name, and 31^(length of its name) */
    final int[] nameHashes;
    final int[] namePows;
    /**
     * Per net: whether it is not a net, but a placeholder declaring the range of a bus (see
     * isBusRangeDeclaration()), or a net without connections that is not the bit of a bus
     */
    final boolean[] notNets;
    /** Per net: the range of its port instances in the arrays below */
    final int[] start;
    /** Per port instance: connection kind and flags, child index, and port slot */
    final byte[] kinds;
    final int[] childIdx;
    final int[] slots;
    /** Per port instance: the name of the pin of a leaf cell (null otherwise) */
    final String[] leafPinNames;
    /** Per net, the static source type driving it from within this cell, if any */
    final NetType[] staticTypes;
    /**
     * Per net, whether it connects to nothing but a constant source, and Vivado does not take it as a
     * part of GND (VCC) if it is named as a bit of a bus. It takes one of the constants of each cell
     * (other than the top cell) as such, whether GND or VCC: any that is used, else {@link #keptConstant}.
     */
    final boolean[] ownConstants;
    /** The net of the constant source with the last name if no constant of the cell is used, or -1 */
    final int keptConstant;
    final EDIFCellInst[] children;
    final boolean[] childIsLeaf;
    /** Total number of instances in this cell's subtree */
    long leafCount;
    /** True if the cell is a macro primitive, or inside one */
    boolean insideMacro;
    boolean macroVisited;
    /** Per child: whether it only weakly drives its nets (e.g. a pull-up), so does not name them */
    final boolean[] childIsWeakDriver;
    /** Per child: whether it is a black box (a leaf cell that is not a primitive) */
    final boolean[] childIsBlackBox;
    /**
     * Per child that is a macro: the numbers of its unconnected input ports that Vivado ties to GND,
     * and to VCC (or null if none, see {@link RouteStatusNetlist.TiedMacro})
     */
    final int[][] childTies;

    /** Per port slot: whether a net inside connects to it, and whether that net connects to nothing else */
    final boolean[] ownConnected;
    final boolean[] ownPortOnly;
    /** Per port slot: whether it is (part of) an output port */
    final boolean[] ownOutputs;
    private final Map<EDIFPort, Integer>[] childOffsets;
    private final boolean[][] childConnected;
    private final boolean[][] childPortOnly;

    @SuppressWarnings("unchecked")
    CellInfo(EDIFCell cell, RouteStatusNetlist netlist) {
        Map<EDIFPort, Integer> offsets = netlist.getPortOffsets(cell);
        numSlots = offsets.get(null);
        ownConnected = new boolean[numSlots];
        ownPortOnly = new boolean[numSlots];
        ownOutputs = new boolean[numSlots];
        for (EDIFPort port : cell.getPorts()) {
            if (port.isOutput()) {
                int offset = offsets.get(port);
                Arrays.fill(ownOutputs, offset, offset + Math.max(1, port.getWidth()), true);
            }
        }
        children = toArray(cell.getCellInsts(), new EDIFCellInst[0]);
        childIsLeaf = new boolean[children.length];
        // Per hierarchical child: the port slots of its cell, and which are connected inside
        childOffsets = new Map[children.length];
        childConnected = new boolean[children.length][];
        childPortOnly = new boolean[children.length][];
        childIsWeakDriver = new boolean[children.length];
        childIsBlackBox = new boolean[children.length];
        childTies = new int[children.length][];
        Map<EDIFCellInst, Integer> childIndex = initChildren(netlist);
        nets = toArray(cell.getNets(), new EDIFNet[0]);
        nameHashes = new int[nets.length];
        namePows = new int[nets.length];
        notNets = new boolean[nets.length];
        start = new int[nets.length + 1];
        staticTypes = new NetType[nets.length];
        Chunk[] chunks = initNetChunks(offsets, childIndex);
        int total = 0;
        for (Chunk chunk : chunks) {
            total += chunk.size;
        }
        kinds = new byte[total];
        childIdx = new int[total];
        slots = new int[total];
        leafPinNames = new String[total];
        concatenate(chunks);
        ownConstants = new boolean[nets.length];
        keptConstant = findOwnConstants();
    }

    /** Finds {@link #ownConstants}, and returns {@link #keptConstant}. */
    private int findOwnConstants() {
        int kept = -1;
        String keptName = null;
        boolean used = false;
        for (int n = 0; n < nets.length; n++) {
            if (staticTypes[n] == null) {
                continue;
            }
            if (start[n + 1] - start[n] > 1) {
                used = true;
                continue;
            }
            ownConstants[n] = true;
            String name = nets[n].getPortInsts().get(0).getCellInst().getName();
            if (keptName == null || name.compareTo(keptName) > 0) {
                kept = n;
                keptName = name;
            }
        }
        if (used || kept < 0) {
            return -1;
        }
        ownConstants[kept] = false;
        return kept;
    }

    /**
     * Describes the children of the cell.
     * @return The index of each child.
     */
    private Map<EDIFCellInst, Integer> initChildren(RouteStatusNetlist netlist) {
        Map<EDIFCellInst, Integer> childIndex = new IdentityHashMap<>(children.length);
        for (int i = 0; i < children.length; i++) {
            childIndex.put(children[i], i);
            EDIFCell type = children[i].getCellType();
            childIsLeaf[i] = type.isLeafCellOrBlackBox();
            String typeName = type.getName();
            childIsWeakDriver[i] = childIsLeaf[i] && (typeName.equals("PULLUP") || typeName.equals("PULLDOWN")
                    || typeName.equals("KEEPER"));
            childIsBlackBox[i] = childIsLeaf[i] && !isPrimitive(type);
            if (!childIsLeaf[i] && isMacro(type)) {
                childTies[i] = netlist.countUnconnectedTies(children[i]);
            }
            if (!childIsLeaf[i]) {
                childOffsets[i] = netlist.getPortOffsets(type);
                CellInfo childInfo = netlist.getCellInfo(type);
                childConnected[i] = childInfo.ownConnected;
                childPortOnly[i] = childInfo.ownPortOnly;
            }
        }
        return childIndex;
    }

    /** Checks whether a cell is an expanded macro primitive (in the primitives library, with contents). */
    private static boolean isMacro(EDIFCell type) {
        return type.getLibrary() != null && type.getLibrary().isHDIPrimitivesLibrary();
    }

    /** Tallies the port instances of the nets, each chunk of nets into its own arrays (in parallel). */
    private Chunk[] initNetChunks(Map<EDIFPort, Integer> offsets, Map<EDIFCellInst, Integer> childIndex) {
        int numChunks = Math.max(1, (nets.length + CHUNK - 1) / CHUNK);
        Chunk[] chunks = new Chunk[numChunks];
        if (numChunks == 1) {
            // A single chunk, tallied directly
            chunks[0] = initNets(0, nets.length, offsets, childIndex);
            return chunks;
        }
        ParallelismTools.chunkedStream(0, numChunks, 1).forEach((r) -> {
            for (int c = r[0]; c < r[1]; c++) {
                chunks[c] = initNets(c * CHUNK, Math.min(nets.length, (c + 1) * CHUNK), offsets, childIndex);
            }
        });
        return chunks;
    }

    /** Concatenates the port instances of the chunks of nets. */
    private void concatenate(Chunk[] chunks) {
        int offset = 0;
        for (int c = 0; c < chunks.length; c++) {
            Chunk chunk = chunks[c];
            System.arraycopy(chunk.kinds, 0, kinds, offset, chunk.size);
            System.arraycopy(chunk.childIdx, 0, childIdx, offset, chunk.size);
            System.arraycopy(chunk.slots, 0, slots, offset, chunk.size);
            System.arraycopy(chunk.leafPinNames, 0, leafPinNames, offset, chunk.size);
            for (int n = c * CHUNK, end = Math.min(nets.length, (c + 1) * CHUNK); n < end; n++) {
                start[n + 1] += offset;
            }
            offset += chunk.size;
        }
    }

    /** The port instances of a range of nets, before concatenation. */
    private static class Chunk {
        int size;
        byte[] kinds;
        int[] childIdx;
        int[] slots;
        String[] leafPinNames;

        Chunk(int capacity) {
            kinds = new byte[capacity];
            childIdx = new int[capacity];
            slots = new int[capacity];
            leafPinNames = new String[capacity];
        }

        void ensureCapacity(int capacity) {
            if (capacity > kinds.length) {
                int newCapacity = Math.max(capacity, kinds.length * 2);
                kinds = Arrays.copyOf(kinds, newCapacity);
                childIdx = Arrays.copyOf(childIdx, newCapacity);
                slots = Arrays.copyOf(slots, newCapacity);
                leafPinNames = Arrays.copyOf(leafPinNames, newCapacity);
            }
        }
    }

    /**
     * Tallies the port instances of nets [from, to). Sets start[n + 1] to the end of net n's
     * port instances within the chunk (offset by the chunk's start later).
     */
    private Chunk initNets(int from, int to, Map<EDIFPort, Integer> offsets, Map<EDIFCellInst, Integer> childIndex) {
        Chunk chunk = new Chunk(Math.max(16, (to - from) * 4));
        for (int n = from; n < to; n++) {
            String name = nets[n].getName();
            nameHashes[n] = name.hashCode();
            namePows[n] = pow31(name.length());
            List<EDIFPortInst> epis = nets[n].getPortInsts();
            int count = epis.size();
            notNets[n] = count == 0 && (isBusRangeDeclaration(name) || !isBusBit(name));
            int base = chunk.size;
            chunk.ensureCapacity(base + count);
            for (int p = 0; p < count; p++) {
                addPortInst(chunk, base + p, n, epis.get(p), count == 1, offsets, childIndex);
            }
            chunk.size = base + count;
            start[n + 1] = chunk.size;
        }
        return chunk;
    }

    /**
     * Tallies port instance i (of a chunk), on net n: its connection kind and flags, child, port slot
     * and leaf pin name.
     * @param only Whether it is the only port instance on the net.
     */
    private void addPortInst(Chunk chunk, int i, int n, EDIFPortInst epi, boolean only, Map<EDIFPort, Integer> offsets,
                             Map<EDIFCellInst, Integer> childIndex) {
        EDIFCellInst eci = epi.getCellInst();
        if (eci == null) {
            chunk.kinds[i] = OWN_PORT;
            chunk.slots[i] = slot(offsets, epi);
            // (concurrent writes of the same value are harmless)
            ownConnected[chunk.slots[i]] = true;
            if (only) {
                ownPortOnly[chunk.slots[i]] = true;
            }
            return;
        }
        int c = childIndex.get(eci);
        chunk.childIdx[i] = c;
        if (childIsBlackBox[c]) {
            chunk.kinds[i] = epi.isOutput() ? BLACK_BOX_OUTPUT : epi.isInput() ? BLACK_BOX : BLACK_BOX_INOUT;
        } else if (childIsLeaf[c]) {
            chunk.leafPinNames[i] = epi.getName();
            if (epi.isOutput()) {
                chunk.kinds[i] = LEAF_OUTPUT;
                EDIFCell type = eci.getCellType();
                String typeName = type.getName();
                if ((typeName.equals("GND") || typeName.equals("VCC")) && isPrimitive(type)) {
                    staticTypes[n] = typeName.equals("GND") ? NetType.GND : NetType.VCC;
                }
            } else {
                chunk.kinds[i] = epi.isInput() ? LEAF_INPUT : LEAF_INOUT;
            }
        } else {
            int slot = slot(childOffsets[c], epi);
            chunk.slots[i] = slot;
            byte kind = HIER;
            if (epi.isOutput()) {
                kind |= CHILD_OUTPUT;
                if (!childConnected[c][slot]) {
                    kind |= DANGLING;
                }
                if (childPortOnly[c][slot]) {
                    kind |= PORT_ONLY;
                }
            } else if (!epi.isInput() && !childConnected[c][slot]) {
                kind |= DANGLING_INOUT;
            }
            chunk.kinds[i] = kind;
        }
    }

    /** Copies a (large) collection into an array, in parallel if parallel processing is enabled. */
    private static <T> T[] toArray(Collection<T> collection, T[] empty) {
        if (ParallelismTools.getParallel() && collection.size() > 4 * CHUNK) {
            return ParallelismTools.stream(collection).toArray((n) -> Arrays.copyOf(empty, n));
        }
        return collection.toArray(empty);
    }
}
