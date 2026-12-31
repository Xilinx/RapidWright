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

package com.xilinx.rapidwright.timing.clock;

import java.util.Arrays;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import com.xilinx.rapidwright.device.ClockRegion;
import com.xilinx.rapidwright.device.Node;
import com.xilinx.rapidwright.device.PIP;
import com.xilinx.rapidwright.device.Tile;
import com.xilinx.rapidwright.device.TileTypeEnum;
import com.xilinx.rapidwright.device.Wire;
import com.xilinx.rapidwright.timing.family.Corner;

/**
 * Times the nodes of clock routes: classifies them ({@code ClockNodeClassifier}), caching the class
 * of each base wire per tile type (and per device when a class rule holds on some devices only), and
 * computes their delays from the {@code ClockDelayParams}.
 * Nodes of classes the parameters do not have get 0 ps, with one warning per class
 * ({@code getUnknownClasses}).
 */
public final class ClockNodeDelayModel {

    private static final short NOT_COMPUTED = -3;
    private static final short DATA_CLASS = -2;
    private static final short UNKNOWN_CLASS = -1;

    private final ClockNodeClassifier classifier;
    private final ClockDelayParams params;
    private final Map<TileTypeEnum, short[]> cache = new EnumMap<>(TileTypeEnum.class);
    /** The caches per device name, used instead of {@link #cache} when a class rule holds on some devices only */
    private final Map<String, Map<TileTypeEnum, short[]>> deviceCaches = new HashMap<>();
    private final Set<String> unknownClasses = new TreeSet<>();

    ClockNodeDelayModel(ClockNodeClassifier classifier, ClockDelayParams params) {
        this.classifier = classifier;
        this.params = params;
    }

    ClockDelayParams getParams() {
        return params;
    }

    /** @return The classes met that the parameters do not have (timed as 0 ps). */
    Set<String> getUnknownClasses() {
        return unknownClasses;
    }

    /**
     * Gets the parameter class index of a node.
     * @return The index, -2 for a DATA node, -1 for a class the parameters do not have.
     */
    synchronized int getClassIndex(Node node) {
        Tile tile = node.getTile();
        TileTypeEnum type = tile.getTileTypeEnum();
        Map<TileTypeEnum, short[]> byType = !classifier.hasDeviceScopedRules() ? cache
                : deviceCaches.computeIfAbsent(tile.getDevice().getName(), (k) -> new EnumMap<>(TileTypeEnum.class));
        short[] classes = byType.get(type);
        int wire = node.getWireIndex();
        if (classes == null) {
            classes = new short[tile.getWireCount()];
            Arrays.fill(classes, NOT_COMPUTED);
            byType.put(type, classes);
        }
        short c = classes[wire];
        if (c == NOT_COMPUTED) {
            String name = classifier.classify(node);
            if (ClockNodeClassifier.DATA.equals(name)) {
                c = DATA_CLASS;
            } else {
                int idx = name == null ? -1 : params.getClassIndex(name);
                if (idx < 0 && name != null && name.startsWith("CLK_VDISTR_")) {
                    // Fallback when a timing data set omits higher-level vertical distribution
                    // spine classes (e.g. CLK_VDISTR_LVL2): use the closest vertical distribution
                    // spine class present in the parameters rather than 0 ps.
                    idx = params.getClassIndex("CLK_VDISTR_LVL1");
                    if (idx < 0) {
                        idx = params.getClassIndex("CLK_VDISTR");
                    }
                }
                if (idx < 0) {
                    unknownClasses.add(String.valueOf(name));
                    c = UNKNOWN_CLASS;
                } else {
                    c = (short) idx;
                }
            }
            classes[wire] = c;
        }
        return c;
    }

    /**
     * Checks if a node is timed as general interconnect in clock routes: by the delay of the device's data
     * interconnect model (see {@link com.xilinx.rapidwright.timing.delayestimator.DelayEstimator}) rather than by a
     * clock node class of the parameters.
     * @param node The node.
     * @return True if so.
     */
    public boolean isDataNode(Node node) {
        return getClassIndex(node) == DATA_CLASS;
    }

    /**
     * Checks if a node belongs to a clock node class of the parameters, which times it in clock routes. A node
     * that neither is a data node ({@link #isDataNode(Node)}) nor has a clock class gets 0 ps.
     * @param node The node.
     * @return True if so.
     */
    public boolean hasClockClass(Node node) {
        return getClassIndex(node) >= 0;
    }

    /**
     * Gets the delay of a node of a clock route at every corner: that of its clock node class (base, length, clock
     * region, SLR and fanout terms), or of the data interconnect model for a data node, 0 for other nodes. The
     * delays that depend on how the route leaves the node (tap terms, programmable delay taps) are not included.
     * Safe to call from several threads.
     * @param node The node.
     * @param branches The number of nodes it drives in the route.
     * @param out Receives the delays in ps, indexed by {@link Corner#ordinal()}; its length must be
     *            {@code Corner.values().length}.
     */
    public void getDelays(Node node, int branches, float[] out) {
        int cls = getClassIndex(node);
        if (cls == DATA_CLASS) {
            ClockDelayParams.DataNodeDelay d = params.getDataNodeDelay();
            for (Corner c : Corner.values()) {
                out[c.ordinal()] = d.getDelay(node, c);
            }
            return;
        }
        if (cls < 0) {
            Arrays.fill(out, 0f);
            return;
        }
        int length = 0;
        int crCols = 0;
        int crRows = 0;
        int slrs = 0;
        if (params.dependsOnSpan(cls)) {
            int[] span = getSpan(node);
            length = span[0];
            crCols = span[1];
            crRows = span[2];
            slrs = span[3];
        }
        for (int c = 0; c < out.length; c++) {
            out[c] = params.getClassDelay(cls, c, length, crCols, crRows, slrs, branches);
        }
    }

    /**
     * Gets the delay a node adds by the way it is left on a path, at every corner: its class's tap
     * terms, its class's {@link ClockData.Term#INTO_MUX} term if the node the PIP leaving it enters is of a
     * multiplexer class, and the delay of the programmable delay tap of the PIP leaving it if its wire has a delay
     * tap table.
     * @param node The node.
     * @param tapX Tiles |dx| between the PIP entering the node and the PIP leaving it (or the load).
     * @param tapY Tiles |dy| likewise.
     * @param leaving The PIP leaving the node, or null (e.g. for a load's site pin node).
     * @param out Receives the delays, by corner ordinal.
     */
    void getLeaveDelays(Node node, int tapX, int tapY, PIP leaving, float[] out) {
        getLeaveDelays(node, tapX, Math.abs(tapY), false, leaving, out);
    }

    /**
     * Gets the delay a node adds by the way it is left on a path, at every corner, as
     * {@link #getLeaveDelays(Node, int, int, PIP, float[])}, with its class's terms of the tap direction and of
     * the end it is entered at ({@link ClockData.Term#TAP_Y_DOWN}, {@link ClockData.Term#ENTER_HIGH},
     * {@link ClockData.Term#TAP_Y_DOWN_LEN}, {@link ClockData.Term#ENTER_HIGH_LEN}).
     * @param node The node.
     * @param tapX Tiles |dx| between the PIP entering the node and the PIP leaving it (or the load).
     * @param signedTapY Tiles dy likewise: the tile Y coordinate of the leaving PIP's tile minus that of the entering
     *                   PIP's tile, negative when the node is left below the tile it is entered at.
     * @param enterHigh Whether the node is entered at the highest tile of its wires (see
     *                  {@link #isEnteredAtHighEnd(Node, Tile)}).
     * @param leaving The PIP leaving the node, or null (e.g. for a load's site pin node).
     * @param out Receives the delays, by corner ordinal.
     */
    void getLeaveDelays(Node node, int tapX, int signedTapY, boolean enterHigh, PIP leaving, float[] out) {
        getLeaveDelays(node, tapX, signedTapY, enterHigh, leaving, null, 0, out);
    }

    /**
     * Gets the delay a node adds by the way it is left on a path, at every corner, as
     * {@link #getLeaveDelays(Node, int, int, boolean, PIP, float[])}, with its class's entering-edge term (see
     * {@link ClockData#IN_EDGE_PREFIX}): the lines matching the class of the node driving it, the direction of the edge
     * into it and the class of the node the PIP leaving it enters.
     * @param node The node.
     * @param tapX Tiles |dx| between the PIP entering the node and the PIP leaving it (or the load).
     * @param signedTapY Tiles dy likewise, negative when the node is left below the tile it is entered at.
     * @param enterHigh Whether the node is entered at the highest tile of its wires.
     * @param leaving The PIP leaving the node, or null (e.g. for a load's site pin node).
     * @param driver The node driving the node in the route, or null (the route's source: no entering-edge term).
     * @param driverSignedTapY The tile Y coordinate of the PIP entering the node minus that of the tile its driver is
     *                         entered at (the driver's own tile if it is the route's source).
     * @param out Receives the delays, by corner ordinal.
     */
    void getLeaveDelays(Node node, int tapX, int signedTapY, boolean enterHigh, PIP leaving, Node driver,
                        int driverSignedTapY, float[] out) {
        getLeaveDelays(getClassIndex(node), node, tapX, signedTapY, enterHigh, leaving, null, driver,
                driverSignedTapY, out);
    }

    /**
     * Gets the delay a node adds by the way it is left on a path, at every corner, as
     * {@link #getLeaveDelays(Node, int, int, boolean, PIP, Node, int, float[])}, for a caller that has the node's
     * class index and the node the PIP leaving it enters (a route, which times every node once per node it drives).
     * @param cls The class index of the node (see {@link #getClassIndex(Node)}).
     * @param node The node.
     * @param tapX Tiles |dx| between the PIP entering the node and the PIP leaving it (or the load).
     * @param signedTapY Tiles dy likewise, negative when the node is left below the tile it is entered at.
     * @param enterHigh Whether the node is entered at the highest tile of its wires.
     * @param leaving The PIP leaving the node, or null (e.g. for a load's site pin node).
     * @param driven The node the PIP leaving the node enters, or null to take it from the PIP.
     * @param driver The node driving the node in the route, or null (the route's source: no entering-edge term).
     * @param driverSignedTapY The tile Y coordinate of the PIP entering the node minus that of the tile its driver is
     *                         entered at (the driver's own tile if it is the route's source).
     * @param out Receives the delays, by corner ordinal.
     */
    void getLeaveDelays(int cls, Node node, int tapX, int signedTapY, boolean enterHigh, PIP leaving, Node driven,
                        Node driver, int driverSignedTapY, float[] out) {
        int features = cls < 0 ? 0 : params.getFeatures(cls);
        boolean direction = (features & ClockDelayParams.HAS_DIRECTION) != 0;
        boolean terms = direction || (features & ClockDelayParams.HAS_TAP) != 0;
        // The length only scales the terms of a tap downwards and of an entry at the highest tile
        int length = (features & ClockDelayParams.HAS_LEAVE_LENGTH) != 0 && (signedTapY < 0 || enterHigh)
                ? getSpan(node)[0] : 0;
        int tapY = Math.abs(signedTapY);
        int table = leaving == null || leaving.getDelayIndex() <= 0 ? -1 : getDelayTapTable(node);
        boolean inEdge = (features & ClockDelayParams.HAS_IN_EDGE) != 0 && leaving != null && driver != null;
        // The class of the node the leaving PIP enters, for the terms that depend on it
        int drivenCls = -1;
        if (inEdge || leaving != null && (features & ClockDelayParams.HAS_INTO_MUX) != 0) {
            if (driven == null) {
                driven = leaving.isReversed() ? leaving.getStartNode() : leaving.getEndNode();
            }
            drivenCls = driven == null ? -1 : getClassIndex(driven);
        }
        boolean intoMux = (features & ClockDelayParams.HAS_INTO_MUX) != 0 && drivenCls >= 0
                && params.isMuxClass(drivenCls);
        float[] inEdgeSums = !inEdge ? null
                : params.getInEdgeSums(cls, getClassIndex(driver), Integer.signum(driverSignedTapY), drivenCls);
        for (int c = 0; c < out.length; c++) {
            float leave = 0f;
            if (terms) {
                leave = direction ? params.getLeaveDelay(cls, c, tapX, signedTapY, enterHigh, length)
                        : params.getLeaveDelay(cls, c, tapX, tapY);
            }
            out[c] = leave
                    + (intoMux ? params.getIntoMuxDelay(cls, c) : 0f)
                    + (table < 0 ? 0f : params.getDelayTapDelay(table, c, leaving.getDelayIndex()));
            if (inEdge) {
                out[c] += inEdgeSums == null ? 0f : inEdgeSums[c] * params.getRouteScale(c);
            }
        }
    }

    /** Whether a node is of a class with an entering-edge term (see {@link ClockData#IN_EDGE_PREFIX}). */
    boolean dependsOnInEdge(Node node) {
        int cls = getClassIndex(node);
        return cls >= 0 && params.dependsOnInEdge(cls);
    }

    /**
     * Checks if a node is entered at the highest tile of its wires: the tile it is entered at has the largest tile Y
     * coordinate of the tiles of the node's wires, and the node spans more than one tile in Y. Only computed when the
     * node's class has a term of the entry end ({@link ClockData.Term#ENTER_HIGH} or
     * {@link ClockData.Term#ENTER_HIGH_LEN}); false otherwise.
     * @param node The node.
     * @param entry The tile of the PIP entering the node.
     * @return True if so.
     */
    boolean isEnteredAtHighEnd(Node node, Tile entry) {
        int cls = getClassIndex(node);
        if (cls < 0 || entry == null || !params.dependsOnEntryEnd(cls)) {
            return false;
        }
        int y0 = Integer.MAX_VALUE;
        int y1 = Integer.MIN_VALUE;
        for (Wire w : node.getAllWiresInNode()) {
            int y = w.getTile().getTileYCoordinate();
            y0 = Math.min(y0, y);
            y1 = Math.max(y1, y);
        }
        return y0 < y1 && entry.getTileYCoordinate() == y1;
    }

    private final Map<TileTypeEnum, short[]> tapTableCache = new EnumMap<>(TileTypeEnum.class);

    /** The delay tap table of a node's base wire (-1 if none), cached per tile type */
    private synchronized int getDelayTapTable(Node node) {
        if (params.getNumDelayTapTables() == 0) {
            return -1;
        }
        Tile tile = node.getTile();
        short[] tables = tapTableCache.get(tile.getTileTypeEnum());
        if (tables == null) {
            tables = new short[tile.getWireCount()];
            Arrays.fill(tables, NOT_COMPUTED);
            tapTableCache.put(tile.getTileTypeEnum(), tables);
        }
        int w = node.getWireIndex();
        if (tables[w] == NOT_COMPUTED) {
            tables[w] = (short) params.getDelayTapTable(node.getWireName());
        }
        return tables[w];
    }

    /**
     * Gets the span of a node, over the tiles of all its wires.
     * @return {LENGTH (dx+dy of the tile coordinates), clock-region columns spanned, clock-region rows
     * spanned, SLRs touched minus 1}.
     */
    static int[] getSpan(Node node) {
        int x0 = Integer.MAX_VALUE;
        int x1 = Integer.MIN_VALUE;
        int y0 = Integer.MAX_VALUE;
        int y1 = Integer.MIN_VALUE;
        int c0 = Integer.MAX_VALUE;
        int c1 = Integer.MIN_VALUE;
        int r0 = Integer.MAX_VALUE;
        int r1 = Integer.MIN_VALUE;
        int s0 = Integer.MAX_VALUE;
        int s1 = Integer.MIN_VALUE;
        for (Wire w : node.getAllWiresInNode()) {
            Tile t = w.getTile();
            x0 = Math.min(x0, t.getTileXCoordinate());
            x1 = Math.max(x1, t.getTileXCoordinate());
            y0 = Math.min(y0, t.getTileYCoordinate());
            y1 = Math.max(y1, t.getTileYCoordinate());
            ClockRegion cr = t.getClockRegion();
            if (cr != null) {
                c0 = Math.min(c0, cr.getColumn());
                c1 = Math.max(c1, cr.getColumn());
                r0 = Math.min(r0, cr.getRow());
                r1 = Math.max(r1, cr.getRow());
            }
            if (t.getSLR() != null) {
                int s = t.getSLRIndex();
                s0 = Math.min(s0, s);
                s1 = Math.max(s1, s);
            }
        }
        return new int[]{
            x1 >= x0 ? (x1 - x0) + (y1 - y0) : 0,
            c1 >= c0 ? c1 - c0 : 0,
            r1 >= r0 ? r1 - r0 : 0,
            s1 >= s0 ? s1 - s0 : 0
        };
    }
}
