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
import java.util.Arrays;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

import com.xilinx.rapidwright.design.Cell;
import com.xilinx.rapidwright.design.CellPinStaticDefaults;
import com.xilinx.rapidwright.design.Design;
import com.xilinx.rapidwright.design.Net;
import com.xilinx.rapidwright.design.NetType;
import com.xilinx.rapidwright.design.SiteInst;
import com.xilinx.rapidwright.design.Unisim;
import com.xilinx.rapidwright.device.BEL;
import com.xilinx.rapidwright.device.BELPin;
import com.xilinx.rapidwright.device.Node;
import com.xilinx.rapidwright.device.PIP;
import com.xilinx.rapidwright.device.Series;
import com.xilinx.rapidwright.device.SitePin;
import com.xilinx.rapidwright.edif.EDIFCellInst;
import com.xilinx.rapidwright.edif.EDIFHierCellInst;
import com.xilinx.rapidwright.edif.EDIFHierNet;
import com.xilinx.rapidwright.edif.EDIFHierPortInst;
import com.xilinx.rapidwright.edif.EDIFPort;
import com.xilinx.rapidwright.edif.EDIFPortInst;
import com.xilinx.rapidwright.util.ParallelismTools;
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

    /** Cells on LUTs that are not a LUT (or gate) */
    private static final Pattern LUT_RAM_TYPES = Pattern.compile("SRL|RAM|CFGLUT");

    /** Cell types with library defaults that Vivado does not tie through routing */
    private static final Set<String> UNTIED_TYPES = new HashSet<>(Arrays.asList(
            "BUFR", "BUFCE_ROW", "DPLL", "MMCME5", "XPLL", "RAMD32M64"));

    private final Design design;

    /** The ties found by {@link #findLibraryTies()}, and those of them in the netlist as {@link #netTie} */
    private int libraryTies;

    /** Whether the cells in slices make Vivado route VCC to all inputs on it, see {@link #keepsSliceSiteRouting} */
    private volatile boolean routesVccInSlices;

    /** The nodes that the routing of GND and VCC leads to, see {@link #isRoutingTo} */
    private Set<Long> staticRoutingEnds;

    /** The types of flat nets, by each of their segments, see {@link #getFlatNetType} */
    private final Map<EDIFHierNet, NetType> flatNetTypes = new ConcurrentHashMap<>();

    StaticRouting(Design design) {
        this.design = design;
    }

    /** Checks whether the routing of GND or VCC leads to a site pin (even without site routing) */
    boolean isRoutingTo(SiteInst si, String sitePinName) {
        int pinIndex = si.getSite().getPinIndex(sitePinName);
        return isRoutingTo((pinIndex < 0) ? null : si.getSite().getConnectedNode(pinIndex));
    }

    private synchronized boolean isRoutingTo(Node node) {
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
        if (node.isTied() || sitePin == null || isReachedByGeneralRouting(node, false)) {
            return true;
        }
        if (Utils.isSLICE(sitePin.getSite().getSiteTypeEnum())) {
            return node.getTile().getDevice().getSeries() != Series.Versal;
        }
        String siteType = sitePin.getSite().getSiteTypeEnum().name();
        return siteType.equals("PHY_CONTROL") || siteType.equals("LPDDRMC") || siteType.equals("X5PHY_LS")
                || (siteType.equals("X5PHY_HS") && !sitePin.getPinName().equals("CLK_FROM_EXT"));
    }

    /**
     * Checks whether an interconnect tile is found upstream of a node, or there is too much to search.
     * @param orTied Whether a tied node upstream also counts.
     */
    private static boolean isReachedByGeneralRouting(Node node, boolean orTied) {
        Set<Node> visited = new HashSet<>();
        Deque<Node> queue = new ArrayDeque<>();
        visited.add(node);
        queue.add(node);
        while (!queue.isEmpty()) {
            for (Node uphill : queue.poll().getAllUphillNodes()) {
                if ((orTied && uphill.isTied()) || Utils.isInterConnect(uphill.getTile().getTileTypeEnum())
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
     * In slices, see {@link #keepsSliceSiteRouting}. Needs {@link #findLibraryTies()} called.
     * @param cell A placed cell, or null for a top level port.
     * @param pin The name of the logical pin of the cell on GND or VCC.
     * @param constant The type of the net of the pin.
     */
    boolean keepsSiteRouting(Cell cell, String pin, NetType constant) {
        if (cell == null) {
            return false;
        }
        SiteInst si = cell.getSiteInst();
        String type = cell.getType();
        if (Utils.isSLICE(si) && keepsSliceSiteRouting(cell, pin, constant)) {
            return true;
        }
        if (si.getSiteTypeEnum().name().startsWith("BITSLICE")
                || type.equals("BUFMR") || type.equals("BUFH")) {
            return false;
        }
        if (UNTIED_TYPES.contains(type) && !Utils.isSLICE(si)) {
            return true;
        }
        Map<String, NetType> pins = getLibraryDefaults(cell);
        return pins != null && pins.isEmpty();
    }

    /**
     * Checks whether Vivado leaves the site routing of a cell in a slice as it is stored, although the
     * given pin on GND or VCC has none. It completes that of LUTs with unconnected inputs, which it ties
     * to VCC. Otherwise, GND on LUTs, carry blocks, multiplexers and the data input of flip-flops needs
     * no routing. Neither does VCC (other than on flip-flops), unless the design has a cell on a 5-input
     * LUT or (except in 7-series devices) on a flip-flop.
     */
    private boolean keepsSliceSiteRouting(Cell cell, String pin, NetType constant) {
        BEL bel = cell.getBEL();
        if (LUT_RAM_TYPES.matcher(cell.getType()).lookingAt() || hasSiteRouting(cell, pin)
                || (bel.isLUT() && hasUnconnectedInput(cell))) {
            return false;
        }
        return (constant == NetType.VCC) ? !bel.isFF() && !routesVccInSlices : !bel.isFF() || pin.equals("D");
    }

    /** Checks whether the site routing of any net leads to a logical pin of a cell */
    private static boolean hasSiteRouting(Cell cell, String pin) {
        for (String physPin : RouteStatusNetlist.getPhysicalPins(cell, pin)) {
            BELPin belPin = cell.getBEL().getPin(physPin);
            if (belPin != null && cell.getSiteInst().getNetFromSiteWire(belPin.getSiteWireName()) != null) {
                return true;
            }
        }
        return false;
    }

    /** Checks whether an input of a cell is not connected */
    private static boolean hasUnconnectedInput(Cell cell) {
        EDIFCellInst inst = cell.getEDIFCellInst();
        if (inst == null) {
            return false;
        }
        for (EDIFPort port : inst.getCellType().getPorts()) {
            for (int i = 0; port.isInput() && i < port.getWidth(); i++) {
                if (isUnconnected(inst, port.isBus() ? port.getPortInstNameFromPort(i) : port.getName())) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * Checks whether an input is not connected. The inputs that Vivado disconnected and marked when it wrote an
     * abstract shell do not count, as it does not tie them when it opens the shell.
     */
    private static boolean isUnconnected(EDIFCellInst inst, String pin) {
        EDIFPortInst portInst = inst.getPortInst(pin);
        return (portInst == null || portInst.getNet() == null)
                && inst.getProperty("PinAttr:" + pin + ":KEEP_PRSHELL_DISCONNECT") == null;
    }

    /**
     * Gets the constants that the cell library ties the inputs of a cell to if unconnected, by pin name.
     * @return The constants (may be empty), or null if the type of the cell or the series is unknown.
     */
    private static Map<String, NetType> getLibraryDefaults(Cell cell) {
        Map<Unisim, Map<String, NetType>> defaults = CellPinStaticDefaults.getCellPinDefaultsMap()
                .get(cell.getSiteInst().getDesign().getSeries());
        try {
            Unisim unisim = Unisim.valueOf(cell.getType());
            return (defaults == null) ? null : defaults.getOrDefault(unisim, Collections.emptyMap());
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /**
     * Checks whether a BEL pin gets its signal from outside of its site: from a site pin, through an
     * optional inverter, or as the pin of a flip-flop.
     */
    static boolean isFedFromSitePin(Cell cell, BELPin belPin) {
        return belPin.getConnectedSitePinName() != null || getOptionalInverter(belPin) != null
                || (cell.getBEL().isFF() && Utils.isSLICE(cell.getSiteInst()));
    }

    /** Gets the optional inverter that drives a BEL pin, or null */
    private static BEL getOptionalInverter(BELPin belPin) {
        for (BELPin driver : belPin.getSiteConns()) {
            if (driver.isOutput() && !driver.isSitePort() && driver.getBEL().canInvert()) {
                return driver.getBEL();
            }
        }
        return null;
    }

    /**
     * Finds the ties that Vivado adds when it opens the design, and which are then not routed: it ties
     * the unconnected inputs of placed cells for which the cell library has a default, by site routing
     * from the site pin. An input behind an optional inverter is tied to VCC at the site pin.
     */
    void findLibraryTies() {
        Map<String, Map<String, NetType>> defaultsByType = new ConcurrentHashMap<>();
        Map<String, Map<String, NetType>> lutDefaultsByType = new ConcurrentHashMap<>();
        libraryTies = ParallelismTools.stream(design.getSiteInsts().toArray(new SiteInst[0]))
                .mapToInt((si) -> findLibraryTies(si, defaultsByType, lutDefaultsByType)).reduce(0, (a, b) -> a | b);
    }

    private int findLibraryTies(SiteInst si, Map<String, Map<String, NetType>> defaultsByType,
                                Map<String, Map<String, NetType>> lutDefaultsByType) {
        boolean slice = Utils.isSLICE(si);
        int ties = 0;
        for (Cell cell : si.getCells()) {
            if (cell.isRoutethru() || cell.getBEL() == null || cell.getType() == null
                    || Cell.LOCKED.equals(cell.getName())) {
                continue;
            }
            if (slice && !routesVccInSlices && (cell.getBEL().getName().endsWith("5LUT")
                    || (cell.getBEL().isFF() && design.getSeries() != Series.Series7))) {
                routesVccInSlices = true;
            }
            // (in Versal devices, flip-flops are also placed on other BELs of a slice)
            boolean all = !slice || cell.getBEL().isFF();
            Map<String, NetType> defaults = (all ? defaultsByType : lutDefaultsByType)
                    .computeIfAbsent(cell.getType(), (type) -> getTiedDefaults(cell, all));
            EDIFCellInst inst = (slice && defaults.isEmpty()) ? null : cell.getEDIFCellInst();
            if (inst == null) {
                continue;
            }
            for (Map.Entry<String, NetType> e : defaults.entrySet()) {
                if (isUnconnected(inst, e.getKey())) {
                    ties |= findLibraryTie(cell, e.getKey(), e.getValue());
                }
            }
            if (!slice) {
                ties |= findUnroutedLoads(cell);
            }
        }
        return ties;
    }

    /**
     * Finds the inputs of a placed cell outside of slices on GND or VCC that have no site routing (which
     * Vivado completes when it opens the design), and whose site pin the routing of GND and VCC does not
     * lead to. (In Versal devices GND is tied off at optional inverters.) Cells with some site routing are
     * left out, as Vivado accepts single inputs without it in the designs that it routed.
     */
    private int findUnroutedLoads(Cell cell) {
        SiteInst si = cell.getSiteInst();
        Map<String, String> pinMappings = cell.getPinMappingsP2L();
        for (String physPin : pinMappings.keySet()) {
            BELPin belPin = cell.getBEL().getPin(physPin);
            if (belPin != null && si.getNetFromSiteWire(belPin.getSiteWireName()) != null) {
                return 0;
            }
        }
        EDIFHierCellInst inst = null;
        int ties = 0;
        for (Map.Entry<String, String> e : pinMappings.entrySet()) {
            BELPin belPin = cell.getBEL().getPin(e.getKey());
            if (belPin == null || !belPin.isInput()) {
                continue;
            }
            inst = (inst == null) ? SiteRouting.getLogicalCell(design, cell) : inst;
            EDIFHierPortInst pin = (inst == null) ? null : inst.getPortInst(e.getValue());
            NetType constant = (pin == null || pin.getNet() == null) ? null
                    : getFlatNetType(pin.getHierarchicalNet());
            if (constant == null || !constant.isStaticNetType()) {
                continue;
            }
            BEL inverter = getOptionalInverter(belPin);
            boolean tiedAtInverter = inverter != null && constant == NetType.GND && design.getSeries() == Series.Versal;
            if (!tiedAtInverter && !keepsSiteRouting(cell, e.getValue(), constant)
                    && isMissingAtSitePin(si, (inverter == null) ? belPin : inverter.getNonInvertingPin(), false, null)) {
                ties |= (constant == NetType.GND) ? GND_TIE : VCC_TIE;
            }
        }
        return ties;
    }

    /** Gets the type of the flat net that a net is part of, visiting each flat net only once (as they may be huge) */
    private NetType getFlatNetType(EDIFHierNet net) {
        NetType type = getNetType(net);
        type = (type == NetType.WIRE) ? flatNetTypes.get(net) : type;
        if (type == null) {
            List<EDIFHierNet> segments = RouteStatusNetlist.getSegments(net);
            type = segments.stream().map(StaticRouting::getNetType).filter(NetType::isStaticNetType).findFirst()
                    .orElse(NetType.WIRE);
            for (EDIFHierNet segment : segments) {
                flatNetTypes.put(segment, type);
            }
        }
        return type;
    }

    private static NetType getNetType(EDIFHierNet net) {
        return net.getNet().isVCC() ? NetType.VCC : net.getNet().isGND() ? NetType.GND : NetType.WIRE;
    }

    /**
     * Checks whether the site pin that leads to a BEL pin needs routing, but neither has it nor is used.
     * @param cellNet The net on the pin of the cell, or null if there is none. If it is GND or VCC, the site pin may
     *                be used by a constant (the other one if there is an optional inverter in between).
     */
    private boolean isMissingAtSitePin(SiteInst si, BELPin belPin, boolean orTied, Net cellNet) {
        // (inverters with more than two inputs have no known non-inverting pin)
        String sitePin = (belPin == null) ? null : belPin.getConnectedSitePinName();
        Net net = (sitePin == null) ? null : si.getNetFromSiteWire(sitePin);
        if (sitePin == null || (cellNet == null ? net != null || si.getSitePinInst(sitePin) != null
                : net == null || !net.isStaticNet() || !cellNet.isStaticNet())) {
            return false;
        }
        Node node = SiteRouting.getSitePinNode(si, sitePin);
        return node != null && !node.isTied() && !isRoutingTo(node) && isReachedByGeneralRouting(node, orTied);
    }

    /**
     * Gets the library defaults of a cell that Vivado ties through routing. In slices, those are only
     * the control inputs of flip-flops, latches, shift registers and LUT RAMs.
     * @param all Whether to get all defaults: those of a cell on a flip-flop, or outside of slices.
     */
    private static Map<String, NetType> getTiedDefaults(Cell cell, boolean all) {
        Map<String, NetType> defaults = getLibraryDefaults(cell);
        if (defaults == null || defaults.isEmpty() || UNTIED_TYPES.contains(cell.getType())) {
            return Collections.emptyMap();
        }
        if (all) {
            return defaults;
        }
        Map<String, NetType> tied = new HashMap<>();
        if (LUT_RAM_TYPES.matcher(cell.getType()).lookingAt()) {
            for (String pin : new String[]{"CE", "WE"}) {
                if (defaults.containsKey(pin)) {
                    tied.put(pin, NetType.VCC);
                }
            }
        }
        return tied;
    }

    private static int netTie(int tie) {
        return tie << 2;
    }

    private int findLibraryTie(Cell cell, String pin, NetType constant) {
        SiteInst si = cell.getSiteInst();
        String type = cell.getType();
        int defaultTie = (constant == NetType.VCC) ? VCC_TIE : GND_TIE;
        // Vivado also connects the inputs of clock buffers to the net of their default, and the clocks of
        // block RAMs to VCC (which is inverted in the site), even if they are routed already
        boolean clockBuffer = type.startsWith("BUFG") && !type.equals("BUFG_GT_SYNC");
        int ties = clockBuffer ? netTie(defaultTie)
                : (type.matches("(RAMB|FIFO).*") && pin.contains("CLK")) ? netTie(VCC_TIE) : 0;
        Set<String> physPins = cell.getAllPhysicalPinMappings(pin);
        if (physPins == null || physPins.isEmpty()) {
            physPins = Collections.singleton(pin);
        }
        for (String physPin : physPins) {
            BELPin belPin = cell.getBEL().getPin(physPin);
            if (belPin == null) {
                continue;
            }
            BEL inverter = getOptionalInverter(belPin);
            if (!isMissingAtSitePin(si, (inverter == null) ? belPin : inverter.getNonInvertingPin(), true,
                    si.getNetFromSiteWire(belPin.getSiteWireName()))) {
                continue;
            }
            // (clock buffers need both the net of the default and VCC if there is an inverter)
            ties |= ((inverter != null) ? VCC_TIE : defaultTie) | (clockBuffer ? defaultTie : 0);
        }
        return ties;
    }

    /** Gets the ties found by {@link #findLibraryTies()} ({@link #VCC_TIE} and {@link #GND_TIE}) */
    int getLibraryTies() {
        return libraryTies & (GND_TIE | VCC_TIE);
    }

    /** Gets those ties for which Vivado connects the input to GND or VCC in the netlist */
    int getLibraryTiesInNetlist() {
        return libraryTies >> 2;
    }
}
