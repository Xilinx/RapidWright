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

import static com.xilinx.rapidwright.util.routestatus.NodeKeys.nodeKey;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

import com.xilinx.rapidwright.design.Cell;
import com.xilinx.rapidwright.design.CellPinStaticDefaults;
import com.xilinx.rapidwright.design.Design;
import com.xilinx.rapidwright.design.Net;
import com.xilinx.rapidwright.design.NetType;
import com.xilinx.rapidwright.design.SiteInst;
import com.xilinx.rapidwright.design.Unisim;
import com.xilinx.rapidwright.device.Node;
import com.xilinx.rapidwright.device.PIP;
import com.xilinx.rapidwright.device.Series;
import com.xilinx.rapidwright.device.SitePin;
import com.xilinx.rapidwright.util.Utils;

/**
 * The routing of the GND and VCC nets of a design, to find the site pins that it ties to a constant.
 */
final class StaticRouting {

    /** Kinds of missing ties, as found by the rules of each series */
    static final int VCC_TIE = 1;

    static final int GND_TIE = 2;

    /** Limit of the search for the general routing that leads to a site pin (see {@link #needsRouting}) */
    private static final int MAX_NODES_TO_GENERAL_ROUTING = 1000;

    private final Design design;

    /** The nodes that the routing of GND and VCC leads to, see {@link #isRoutingTo} */
    private Set<Long> staticRoutingEnds;

    StaticRouting(Design design) {
        this.design = design;
    }

    /** Checks whether the routing of GND or VCC leads to a site pin (even without site routing) */
    boolean isRoutingTo(SiteInst si, String sitePinName) {
        if (staticRoutingEnds == null) {
            staticRoutingEnds = new HashSet<>();
            // (getGndNet() and getVccNet() would create the nets if absent)
            for (Net net : new Net[]{design.getNet(Net.GND_NET), design.getNet(Net.VCC_NET)}) {
                if (net == null) {
                    continue;
                }
                for (PIP pip : net.getPIPs()) {
                    Node end = pip.isReversed() ? pip.getStartNode() : pip.getEndNode();
                    if (end != null) {
                        staticRoutingEnds.add(nodeKey(end));
                    }
                }
            }
        }
        int pinIndex = si.getSite().getPinIndex(sitePinName);
        Node node = (pinIndex < 0) ? null : si.getSite().getConnectedNode(pinIndex);
        return node != null && staticRoutingEnds.contains(nodeKey(node));
    }

    /**
     * Checks whether Vivado wants routing for an input site pin that the site routing of GND or VCC
     * uses. It wants none for pins that no constant can be routed to, as only dedicated connections
     * (e.g. from the cascade output of a neighboring site) lead to them. Its exceptions are the carry
     * inputs of slices (except in Versal devices), and the pins of some PHY and memory controller sites
     * (other than CLK_FROM_EXT).
     * @param node The node of the site pin.
     */
    static boolean needsRouting(Node node) {
        SitePin sitePin = node.getSitePin();
        if (node.isTied() || sitePin == null || isReachedByGeneralRouting(node)) {
            return true;
        }
        if (Utils.isSLICE(sitePin.getSite().getSiteTypeEnum())) {
            return node.getTile().getDevice().getSeries() != Series.Versal;
        }
        String siteType = sitePin.getSite().getSiteTypeEnum().name();
        return siteType.equals("PHY_CONTROL") || siteType.equals("LPDDRMC") || siteType.equals("X5PHY_LS")
                || (siteType.equals("X5PHY_HS") && !sitePin.getPinName().equals("CLK_FROM_EXT"));
    }

    /** Checks whether an interconnect tile is found upstream of a node, or there is too much to search. */
    private static boolean isReachedByGeneralRouting(Node node) {
        Set<Node> visited = new HashSet<>();
        Deque<Node> queue = new ArrayDeque<>();
        visited.add(node);
        queue.add(node);
        while (!queue.isEmpty()) {
            for (Node uphill : queue.poll().getAllUphillNodes()) {
                if (Utils.isInterConnect(uphill.getTile().getTileTypeEnum())
                        || visited.size() >= MAX_NODES_TO_GENERAL_ROUTING) {
                    return true;
                }
                if (visited.add(uphill)) {
                    queue.add(uphill);
                }
            }
        }
        return false;
    }

    /**
     * Checks whether Vivado leaves the site routing of a cell as it is stored in a checkpoint, so that
     * its pins on GND and VCC without site routing need no routing. It completes the site routing of
     * I/O logic (bitslices), and of cells with inputs that the cell library ties to a constant if
     * unconnected (as is the enable of the BUFMRCE or BUFHCE that it turns a BUFMR or BUFH into).
     * @param cell A placed cell, or null for a top level port.
     */
    static boolean keepsSiteRouting(Cell cell) {
        if (cell == null) {
            return false;
        }
        SiteInst si = cell.getSiteInst();
        String type = cell.getType();
        if (si.getSiteTypeEnum().name().startsWith("BITSLICE")
                || type.equals("BUFMR") || type.equals("BUFH")) {
            return false;
        }
        Unisim unisim;
        try {
            unisim = Unisim.valueOf(type);
        } catch (IllegalArgumentException e) {
            return false;
        }
        Map<Unisim, Map<String, NetType>> defaults = CellPinStaticDefaults.getCellPinDefaultsMap()
                .get(si.getDesign().getSeries());
        Map<String, NetType> pins = (defaults == null) ? null : defaults.get(unisim);
        return defaults != null && (pins == null || pins.isEmpty());
    }
}
