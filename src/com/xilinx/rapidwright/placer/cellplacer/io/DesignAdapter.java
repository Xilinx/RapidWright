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

package com.xilinx.rapidwright.placer.cellplacer.io;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Collectors;

import com.xilinx.rapidwright.design.Cell;
import com.xilinx.rapidwright.design.ConstraintGroup;
import com.xilinx.rapidwright.design.Design;
import com.xilinx.rapidwright.design.DesignTools;
import com.xilinx.rapidwright.design.Net;
import com.xilinx.rapidwright.design.NetType;
import com.xilinx.rapidwright.design.SiteInst;
import com.xilinx.rapidwright.design.SitePinInst;
import com.xilinx.rapidwright.device.BEL;
import com.xilinx.rapidwright.device.BELPin;
import com.xilinx.rapidwright.device.Series;
import com.xilinx.rapidwright.device.Site;
import com.xilinx.rapidwright.device.SitePIP;
import com.xilinx.rapidwright.device.Tile;
import com.xilinx.rapidwright.edif.EDIFHierCellInst;
import com.xilinx.rapidwright.edif.EDIFHierNet;
import com.xilinx.rapidwright.edif.EDIFHierPortInst;
import com.xilinx.rapidwright.edif.EDIFNetlist;
import com.xilinx.rapidwright.edif.EDIFPortInst;
import com.xilinx.rapidwright.placer.cellplacer.db.BelPlacement.Slot;
import com.xilinx.rapidwright.placer.cellplacer.db.PlacementDatabase;
import com.xilinx.rapidwright.placer.cellplacer.db.PlacementNetlist;
import com.xilinx.rapidwright.placer.cellplacer.db.ResourceType;
import com.xilinx.rapidwright.placer.cellplacer.db.SliceFabric;
import com.xilinx.rapidwright.placer.cellplacer.db.SliceFabric.SliceSite;
import com.xilinx.rapidwright.placer.cellplacer.db.SliceRules;
import com.xilinx.rapidwright.util.Utils;

/**
 * Adapts a placed RapidWright {@link Design} to the placer: reads it into a
 * {@link PlacementDatabase} and writes the placement of one back. Only slices
 * holding nothing but LUTs and flip-flops are vacated; every other cell stays
 * where it is and acts as a fixed anchor. Movable vertex v of the netlist is
 * movable cell v.
 */
public final class DesignAdapter {

    /** Wider nets (clocks, resets, constants) do not attract cells */
    private static final int MAX_FANOUT = 1000;

    private static final Set<Series> SUPPORTED = EnumSet.of(Series.UltraScalePlus, Series.Versal);

    private final Design design;

    private final List<Cell> movable = new ArrayList<>();

    /** Sites emptied of their cells before these are placed again */
    private final Set<SiteInst> vacated = new LinkedHashSet<>();

    private final Map<SliceSite, Site> deviceSites = new HashMap<>();

    /** @param design A placed design */
    public DesignAdapter(Design design) {
        if (!SUPPORTED.contains(design.getDevice().getSeries())) {
            throw new IllegalArgumentException(
                    "ERROR: Only " + SUPPORTED + " devices are supported");
        }
        this.design = design;
    }

    /** Reads the design. Call once. */
    public PlacementDatabase read() {
        warnAboutPBlocks();
        selectMovableCells();
        SliceFabric fabric = createFabric();
        PlacementNetlist.Builder builder = PlacementNetlist.builder().maxFanout(MAX_FANOUT);
        List<Cell> cells = addVertices(builder);
        SliceRules rules = new SliceRules(findControlSets(connect(builder, cells)));
        return new PlacementDatabase(builder.build(), fabric, rules);
    }

    /** Unroutes the design and moves the movable cells to their slots. */
    public void write(PlacementDatabase database) {
        PlacementNetlist netlist = database.getNetlist();
        List<Slot> slots = database.getPlacement().getSlots();
        design.unrouteDesign();
        removeVacatedSites();
        Set<SiteInst> filled = new LinkedHashSet<>();
        for (int v = 0; v < slots.size(); v++) {
            Cell cell = movable.get(v);
            Site site = deviceSites.get(slots.get(v).getSite());
            ResourceType type = netlist.getType(v);
            place(cell, type, site, type.getBELName(slots.get(v).getBEL()));
            filled.add(cell.getSiteInst());
        }
        // Design.routeSites() would also re-route the fixed slices and drop pin mappings
        // TODO: Improve the performance of SiteInst.routeSite(). It searches all pins of
        // a net for each pin it wires, so writing a design with very large clock, reset
        // or enable nets takes tens of minutes. RW_CELLPLACER_SKIP_WRITE=1 skips the
        // write while developing the placer.
        filled.forEach(SiteInst::routeSite);
        for (int v = 0; v < slots.size(); v++) {
            if (netlist.getType(v) == ResourceType.FF) {
                connectData(movable.get(v));
            }
        }
        filled.forEach(DesignAdapter::removeUnusedLookAheadPins);
    }

    /**
     * Removes the pins on Versal look-ahead inputs that no flip-flop selects. Routing a site can
     * leave them behind, and the router cannot reach them.
     */
    private static void removeUnusedLookAheadPins(SiteInst si) {
        for (SitePinInst pin : new ArrayList<>(si.getSitePinInsts())) {
            if (!pin.getName().startsWith("LAG")) {
                continue;
            }
            BELPin port = pin.getBELPin();
            List<BELPin> sinks = port.getSiteConns().stream().filter(sink -> !sink.equals(port))
                    .collect(Collectors.toList());
            if (sinks.stream().noneMatch(sink -> isSelected(si, sink))) {
                sinks.forEach(sink -> si.unrouteIntraSiteNet(port, sink));
                pin.getNet().removePin(pin, true);
            }
        }
    }

    private static boolean isSelected(SiteInst si, BELPin input) {
        SitePIP pip = si.getUsedSitePIP(input.getBELName());
        return pip != null && pip.getInputPinName().equals(input.getName());
    }

    /** Pblocks are not supported yet, so say when a design has one. */
    private void warnAboutPBlocks() {
        for (ConstraintGroup group : ConstraintGroup.values()) {
            if (design.getXDCConstraints(group).stream().anyMatch(c -> c.contains("pblock"))) {
                System.out.println("WARNING: Pblock constraints are ignored by the cell placer");
                return;
            }
        }
    }

    private static boolean isMovable(Cell cell) {
        return ResourceType.of(cell).isPresent() && !cell.isLocked()
                && cell.getEDIFHierCellInst() != null;
    }

    // TODO: Place every cell, not only LUTs and flip-flops. CARRY8, wide muxes, LUT RAM,
    // shift registers, BRAM, URAM, DSP, IO and clock buffers stay where the input design
    // has them, as do the LUTs and flip-flops sharing a slice with one. Placing them
    // needs macros that move as one (carry chains, DSP and BRAM cascades), legalization
    // for each site type, and IO and clock constraints.
    private void selectMovableCells() {
        List<SiteInst> siteInsts = new ArrayList<>(design.getSiteInsts());
        siteInsts.sort(Comparator.comparing(SiteInst::getSiteName));
        for (SiteInst si : siteInsts) {
            if (!Utils.isSLICE(si.getSiteTypeEnum())) {
                continue;
            }
            // Routethrus are wiring, which routing the sites again recreates
            List<Cell> cells = si.getCells().stream().filter(c -> !c.isRoutethru())
                    .collect(Collectors.toList());
            if (!cells.isEmpty() && cells.stream().allMatch(DesignAdapter::isMovable)) {
                vacated.add(si);
                movable.addAll(cells);
            }
        }
        movable.sort(Comparator.comparing(Cell::getName));
    }

    private SliceFabric createFabric() {
        Map<Tile, List<Site>> tiles = new LinkedHashMap<>();
        for (Site site : design.getDevice().getAllSites()) {
            if (Utils.isSLICE(site.getSiteTypeEnum())) {
                tiles.computeIfAbsent(site.getTile(), k -> new ArrayList<>()).add(site);
            }
        }
        List<SliceSite> slices = new ArrayList<>();
        int lanes = 1;
        for (Map.Entry<Tile, List<Site>> tile : tiles.entrySet()) {
            List<Site> sites = tile.getValue();
            sites.sort(Comparator.comparingInt(Site::getInstanceX));
            lanes = Math.max(lanes, sites.size());
            for (int lane = 0; lane < sites.size(); lane++) {
                SiteInst si = design.getSiteInstFromSite(sites.get(lane));
                if (si != null && !vacated.contains(si)) {
                    continue;
                }
                SliceSite free = new SliceSite(tile.getKey().getColumn(),
                        tile.getKey().getRow(), lane);
                slices.add(free);
                deviceSites.put(free, sites.get(lane));
            }
        }
        return new SliceFabric(design.getDevice().getColumns(), design.getDevice().getRows(), lanes,
                slices);
    }

    /** Adds the movable cells and then the fixed ones, in that order. */
    private List<Cell> addVertices(PlacementNetlist.Builder builder) {
        List<Cell> cells = new ArrayList<>(movable);
        for (Cell cell : movable) {
            builder.addMovable(ResourceType.of(cell).get(), cell.getSite().getTile().getColumn(),
                    cell.getSite().getTile().getRow());
        }
        design.getCells().stream()
                .filter(c -> c.isPlaced() && !vacated.contains(c.getSiteInst())
                        && c.getEDIFHierCellInst() != null)
                .sorted(Comparator.comparing(Cell::getName))
                .forEach(c -> {
                    builder.addFixed(c.getSite().getTile().getColumn(),
                            c.getSite().getTile().getRow());
                    cells.add(c);
                });
        return cells;
    }

    /** @return The signal on each port of each movable cell */
    private List<Map<String, String>> connect(PlacementNetlist.Builder builder,
            List<Cell> cells) {
        EDIFNetlist netlist = design.getNetlist();
        List<Map<String, String>> signals = new ArrayList<>();
        // Asking a net for its signal walks all its pins, so ask each net only once
        Map<String, String> signalOfNet = new HashMap<>();
        for (int v = 0; v < cells.size(); v++) {
            EDIFHierCellInst inst = cells.get(v).getEDIFHierCellInst();
            Map<String, String> netOfPort = new TreeMap<>();
            for (EDIFPortInst port : inst.getInst().getPortInsts()) {
                EDIFHierNet net = new EDIFHierPortInst(inst.getParent(), port).getHierarchicalNet();
                EDIFHierNet parent = netlist.getParentNet(net);
                EDIFHierNet source = parent == null ? net : parent;
                String name = source.getHierarchicalNetName();
                builder.connect(name, v);
                if (v < movable.size()) {
                    netOfPort.put(port.getName(),
                            signalOfNet.computeIfAbsent(name, k -> signalOf(source)));
                }
            }
            if (v < movable.size()) {
                signals.add(netOfPort);
            }
        }
        return signals;
    }

    /** All constant drivers are one signal. */
    private static String signalOf(EDIFHierNet source) {
        NetType constant = source.getNet().getPhysStaticSourceType();
        return constant == NetType.GND || constant == NetType.VCC ? constant.name()
                : source.getHierarchicalNetName();
    }

    /** A control set is the flip-flop type with everything but its data. */
    private int[] findControlSets(List<Map<String, String>> netOfPort) {
        int[] controlSet = new int[movable.size()];
        Map<String, Integer> ids = new HashMap<>();
        for (int v = 0; v < movable.size(); v++) {
            Cell cell = movable.get(v);
            if (ResourceType.of(cell).get() != ResourceType.FF) {
                controlSet[v] = -1;
                continue;
            }
            Map<String, String> controls = new TreeMap<>(netOfPort.get(v));
            controls.remove("D");
            controls.remove("Q");
            String key = cell.getType() + controls + cell.getPropertyValueString("IS_C_INVERTED");
            controlSet[v] = ids.computeIfAbsent(key, k -> ids.size());
        }
        return controlSet;
    }

    /** Removes pins net by net afterwards, not searching a whole net per pin. */
    private void removeVacatedSites() {
        Map<Net, Set<SitePinInst>> removedPins = new HashMap<>();
        for (SiteInst si : vacated) {
            design.removeSiteInst(si, false, removedPins);
        }
        DesignTools.batchRemoveSitePins(removedPins, true);
    }

    private void place(Cell cell, ResourceType type, Site site, String bel) {
        Set<String> connected = new HashSet<>(cell.getPinMappingsP2L().keySet());
        List<String> inputs = new ArrayList<>(new TreeSet<>(cell.getPinMappingsP2L().values()));
        cell.unplace();
        if (!design.placeCell(cell, site, site.getBEL(bel))) {
            throw new IllegalStateException(
                    "ERROR: Could not place " + cell.getName() + " on " + site + "/" + bel);
        }
        if (type == ResourceType.FF) {
            // placeCell() adds default mappings, which would hook an unused enable or
            // reset up to whatever shares the wire
            new ArrayList<>(cell.getPinMappingsP2L().keySet()).stream()
                    .filter(pin -> !connected.contains(pin)).forEach(cell::removePinMapping);
        } else {
            mapLutPins(cell, inputs);
        }
    }

    /** A LUT may come from a 5LUT, so it is given the pins of a 6LUT. */
    private static void mapLutPins(Cell cell, List<String> logicalPins) {
        new ArrayList<>(cell.getPinMappingsP2L().keySet()).forEach(cell::removePinMapping);
        int next = 1;
        for (String pin : logicalPins) {
            if (pin.startsWith("I")) {
                cell.addPinMapping("A" + next++, pin);
            }
        }
        cell.addPinMapping("O6", "O");
    }

    /**
     * Makes sure the D input of a flip-flop is on its net, through a path that
     * can be routed. routeSite() leaves constants unconnected and on Versal can
     * pick the look-ahead input, which only a neighbor can reach.
     */
    private void connectData(Cell cell) {
        EDIFHierCellInst inst = cell.getEDIFHierCellInst();
        EDIFHierPortInst data =
                new EDIFHierPortInst(inst.getParent(), inst.getInst().getPortInst("D"));
        Net net = design.getNetlist().getPhysicalNetFromPin(data, design);
        if (net == null) {
            return;
        }
        SiteInst si = cell.getSiteInst();
        BELPin input = cell.getBEL().getPin("D");
        BELPin output = input.getSourcePin();
        BEL mux = output.getBEL();
        boolean lookAhead = si.getUsedSitePIPs().stream().anyMatch(pip -> pip.getBELName()
                .equals(mux.getName()) && pip.getInputPinName().endsWith("LAG"));
        if (!lookAhead && net.equals(si.getNetFromSiteWire(input.getSiteWireName()))) {
            return;
        }
        BELPin source = chooseInput(cell, mux, net);
        if (source != null) {
            si.unrouteIntraSiteNet(output, input);
            si.addSitePIP(mux.getName(), source.getName());
        }
        if (source == null || !routeBypass(cell, source, net)
                || !si.routeIntraSiteNet(net, output, input)) {
            throw new IllegalStateException(
                    "ERROR: Could not connect the data input of " + cell.getName());
        }
    }

    /** A local LUT output carrying the net if there is one, else the bypass. */
    private static BELPin chooseInput(Cell cell, BEL mux, Net net) {
        for (BELPin pin : mux.getPins()) {
            if (pin.isInput() && !pin.getName().endsWith("LAG")
                    && net.equals(cell.getSiteInst().getNetFromSiteWire(pin.getSiteWireName()))) {
                return pin;
            }
        }
        return mux.getPin("BYP");
    }

    /** Brings the net in from its site pin, if the chosen input is the bypass. */
    private static boolean routeBypass(Cell cell, BELPin chosen, Net net) {
        if (!chosen.getName().equals("BYP")) {
            return true;
        }
        Set<String> clock = sitePinsReaching(cell.getBEL().getPin("CLK"), 0);
        BELPin port = chosen.getSourcePin();
        while (port != null && !port.isSitePort()) {
            port = directSitePort(port.getBEL(), clock);
        }
        return port != null && cell.getSiteInst().routeIntraSiteNet(net, port, chosen);
    }

    /** The source of the input a routing BEL takes straight from a site pin. */
    private static BELPin directSitePort(BEL bel, Set<String> clock) {
        for (BELPin pin : bel.getPins()) {
            BELPin source = pin.isInput() ? pin.getSourcePin() : null;
            if (source != null && source.isSitePort() && !clock.contains(source.getName())) {
                return source;
            }
        }
        return null;
    }

    /** Names of the site pins that can drive an input, through routing BELs. */
    private static Set<String> sitePinsReaching(BELPin input, int depth) {
        Set<String> ports = new TreeSet<>();
        BELPin source = input.isSitePort() ? input : input.getSourcePin();
        if (source == null || depth > 4) {
            return ports;
        }
        if (source.isSitePort()) {
            ports.add(source.getName());
            return ports;
        }
        for (BELPin pin : source.getBEL().getPins()) {
            if (pin.isInput()) {
                ports.addAll(sitePinsReaching(pin, depth + 1));
            }
        }
        return ports;
    }
}
