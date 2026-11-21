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

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.regex.Pattern;

import com.xilinx.rapidwright.edif.EDIFCell;
import com.xilinx.rapidwright.edif.EDIFCellInst;
import com.xilinx.rapidwright.edif.EDIFDirection;
import com.xilinx.rapidwright.edif.EDIFHierCellInst;
import com.xilinx.rapidwright.edif.EDIFHierNet;
import com.xilinx.rapidwright.edif.EDIFHierPortInst;
import com.xilinx.rapidwright.edif.EDIFNetlist;
import com.xilinx.rapidwright.edif.EDIFPort;
import com.xilinx.rapidwright.edif.EDIFPortInst;
import com.xilinx.rapidwright.edif.EDIFTools;
import tcl.lang.Command;
import tcl.lang.Interp;
import tcl.lang.TclException;
import tcl.lang.TclList;
import tcl.lang.TclObject;

/**
 * Tcl command: {@code get_pins}.
 * <p>
 * Resolves cell pins in an {@link EDIFNetlist} (including unconnected ports defined on each cell type's
 * {@link EDIFPort}s, without mutating the netlist) by literal/wildcard/regexp pattern (optionally
 * {@code -hierarchical} and {@code -nocase}) or via {@code -of_objects} (from cells, nets, or pins, optionally
 * {@code -leaf}) and {@code -filter} (supporting {@code NAME}, {@code REF_PIN_NAME}, {@code DIRECTION},
 * {@code IS_LEAF}, {@code PARENT_CELL}, {@code IS_CONNECTED}, {@code BUS_NAME}). Unsupported flags or filter
 * properties fall back to {@link UnsupportedCmdResult}.
 */
public class GetPinsCommand<T> implements Command {

    private static final Set<String> SUPPORTED_FILTER_PROPS = new HashSet<>(Arrays.asList(
            "NAME", "REF_PIN_NAME", "DIRECTION", "IS_LEAF", "PARENT_CELL", "IS_CONNECTED", "BUS_NAME"));

    private final EdifCellLookup<T> cellLookup;
    private final EDIFNetlist netlist;

    public GetPinsCommand(EdifCellLookup<T> cellLookup) {
        this.cellLookup = cellLookup;
        this.netlist = cellLookup.getNetlist();
    }

    @Override
    public void cmdProc(Interp interp, TclObject[] argv) throws TclException {
        if (netlist == null || !cellLookup.isScopeValid()) {
            interp.setResult(UnsupportedCmdResult.makeTclObj(interp, argv, cellLookup, false, false));
            return;
        }

        boolean hierFlag = false;
        boolean regexpFlag = false;
        boolean nocaseFlag = false;
        boolean leafFlag = false;
        TclObject filterArg = null;
        TclObject ofArg = null;
        TclObject patternArg = null;

        for (int i = 1; i < argv.length; i++) {
            if (TclHashIdentifiedObject.isNonFlagObjectArg(interp, argv[i])) {
                if (patternArg != null) {
                    interp.setResult(UnsupportedCmdResult.makeTclObj(interp, argv, cellLookup, false, false));
                    return;
                }
                patternArg = argv[i];
                continue;
            }
            String item = argv[i].toString();
            switch (item) {
                case "-hier":
                case "-hierarchical":
                    hierFlag = true;
                    break;
                case "-regexp":
                    regexpFlag = true;
                    break;
                case "-nocase":
                    nocaseFlag = true;
                    break;
                case "-leaf":
                    leafFlag = true;
                    break;
                case "-quiet":
                case "-verbose":
                    break;
                case "-filter":
                    if (i + 1 >= argv.length) {
                        interp.setResult(UnsupportedCmdResult.makeTclObj(interp, argv, cellLookup, false, false));
                        return;
                    }
                    filterArg = argv[++i];
                    break;
                case "-of":
                case "-of_object":
                case "-of_objects":
                    if (i + 1 >= argv.length) {
                        interp.setResult(UnsupportedCmdResult.makeTclObj(interp, argv, cellLookup, false, false));
                        return;
                    }
                    ofArg = argv[++i];
                    break;
                case "-hsc":
                    if (i + 1 >= argv.length || !"/".equals(argv[++i].toString())) {
                        interp.setResult(UnsupportedCmdResult.makeTclObj(interp, argv, cellLookup, false, false));
                        return;
                    }
                    break;
                default:
                    if (item.startsWith("-") || patternArg != null) {
                        interp.setResult(UnsupportedCmdResult.makeTclObj(interp, argv, cellLookup, false, false));
                        return;
                    }
                    patternArg = argv[i];
                    break;
            }
        }

        // Per Vivado UG835, -of_objects cannot be combined with positional patterns
        if (ofArg != null && patternArg != null) {
            interp.setResult(UnsupportedCmdResult.makeTclObj(interp, argv, cellLookup, false, false));
            return;
        }

        FilterExpression filter = null;
        if (filterArg != null) {
            String filterStr = TclHashIdentifiedObject.tryUnpackAsString(interp, filterArg.toString(), cellLookup);
            filter = filterStr == null ? null
                    : FilterExpression.parse(filterStr, SUPPORTED_FILTER_PROPS, regexpFlag, nocaseFlag);
            if (filter == null) {
                interp.setResult(UnsupportedCmdResult.makeTclObj(interp, argv, cellLookup, false, false));
                return;
            }
        }

        Set<PinObject.Pin> matched = new LinkedHashSet<>();
        boolean alreadyFiltered = false;

        if (ofArg != null) {
            List<Object> refs = new ArrayList<>();
            if (!DesignObject.flattenReflectObjects(interp, ofArg, refs)) {
                interp.setResult(UnsupportedCmdResult.makeTclObj(interp, argv, cellLookup, false, false));
                return;
            }
            if (!collectPinsOfObjects(refs, leafFlag, filter, matched)) {
                interp.setResult(UnsupportedCmdResult.makeTclObj(interp, argv, cellLookup, false, false));
                return;
            }
        } else {
            List<String> rawPatterns = XDCTools.extractPatterns(interp, patternArg, regexpFlag ? ".*" : "*");
            List<String> patterns = new ArrayList<>(rawPatterns.size());
            List<Boolean> wasStringified = new ArrayList<>(rawPatterns.size());
            for (String raw : rawPatterns) {
                boolean hasHandle = TclHashIdentifiedObject.containsStringifiedObject(raw);
                String unpacked = hasHandle ? TclHashIdentifiedObject.tryUnpackAsString(interp, raw, cellLookup) : raw;
                if (unpacked == null) {
                    interp.setResult(UnsupportedCmdResult.makeTclObj(interp, argv, cellLookup, false, false));
                    return;
                }
                wasStringified.add(hasHandle);
                patterns.add(unpacked);
            }
            if (!collectPinsByPatterns(patterns, wasStringified, hierFlag, regexpFlag, nocaseFlag, filter, matched)) {
                interp.setResult(UnsupportedCmdResult.makeTclObj(interp, argv, cellLookup, false, false));
                return;
            }
            alreadyFiltered = true;
        }

        List<PinObject.Pin> result;
        if (filter == null || alreadyFiltered) {
            result = new ArrayList<>(matched);
        } else {
            result = new ArrayList<>();
            for (PinObject.Pin p : matched) {
                if (filter.test(prop -> getPinProperty(p, prop))) {
                    result.add(p);
                }
            }
        }

        XDCTools.sortByKey(result, PinObject.Pin::getFullName);
        TclObject list = TclList.newInstance();
        for (PinObject.Pin pin : result) {
            TclList.append(interp, list, TclHashIdentifiedObject.createReflectObject(interp, PinObject.Pin.class, pin));
        }
        interp.setResult(list);
    }

    private boolean collectPinsOfObjects(List<Object> refs, boolean leafFlag, FilterExpression filter,
                                         Set<PinObject.Pin> out) {
        for (Object ref : refs) {
            if (cellLookup.getCellClass().isInstance(ref)) {
                EDIFHierCellInst cell = cellLookup.toEdifHierCellInst(cellLookup.castCellInst(ref));
                addPinsOfCell(cell, leafFlag, out);
            } else if (ref instanceof CellObject<?>) {
                for (Object c : ((CellObject<?>) ref).getCells()) {
                    EDIFHierCellInst cell = cellLookup.toEdifHierCellInst(cellLookup.castCellInst(c));
                    addPinsOfCell(cell, leafFlag, out);
                }
            } else if (ref instanceof EDIFHierNet) {
                addPinsOfNet((EDIFHierNet) ref, leafFlag, filter, out);
            } else if (ref instanceof NetObject<?>) {
                for (EDIFHierNet n : ((NetObject<?>) ref).getNets()) {
                    addPinsOfNet(n, leafFlag, filter, out);
                }
            } else if (ref instanceof PinObject.Pin) {
                PinObject.Pin p = (PinObject.Pin) ref;
                if (!leafFlag || p.isLeaf()) {
                    out.add(p);
                }
            } else if (ref instanceof EDIFHierPortInst) {
                PinObject.Pin p = PinObject.Pin.of((EDIFHierPortInst) ref);
                if (!leafFlag || p.isLeaf()) {
                    out.add(p);
                }
            } else if (ref instanceof PinObject<?>) {
                for (PinObject.Pin p : ((PinObject<?>) ref).getPins()) {
                    if (!leafFlag || p.isLeaf()) {
                        out.add(p);
                    }
                }
            } else {
                return false;
            }
        }
        return true;
    }

    private static final class PortBit {
        final EDIFPort port;
        final String pinName;

        PortBit(EDIFPort port, String pinName) {
            this.port = port;
            this.pinName = pinName;
        }
    }

    /** Sentinel indicating a cell type has no EDIFPort declarations and must inspect EDIFPortInsts per instance. */
    private static final List<PortBit> EMPTY_PORTS_FALLBACK = Collections.singletonList(null);

    private static PinObject.Pin makePin(EDIFHierCellInst ci, EDIFHierCellInst parent, EDIFCellInst inst,
                                         EDIFPort port, String pinName) {
        EDIFPortInst pi = inst.getPortInst(pinName);
        if (pi != null) {
            return PinObject.Pin.of(new EDIFHierPortInst(parent, pi));
        }
        return PinObject.Pin.unconnected(ci, port, pinName);
    }

    private static void emitIfFiltered(PinObject.Pin pin, FilterExpression filter, Consumer<PinObject.Pin> consumer) {
        if (filter == null || filter.test(prop -> getPinProperty(pin, prop))) {
            consumer.accept(pin);
        }
    }

    /**
     * Resolves a literal pin name on an existing non-top cell instance without iterating all ports/bits or mutating
     * the netlist.
     */
    private static PinObject.Pin resolvePinOnCell(EDIFHierCellInst ci, String pinName) {
        if (ci == null || ci.isTopLevelInst()) {
            return null;
        }
        EDIFCell cellType = ci.getCellType();
        Collection<EDIFPort> ports = cellType.getPorts();
        if (ports == null || ports.isEmpty()) {
            EDIFPortInst existing = ci.getInst().getPortInst(pinName);
            return existing != null ? PinObject.Pin.of(new EDIFHierPortInst(ci.getParent(), existing)) : null;
        }
        EDIFPort port = cellType.getPortByPortInstName(pinName);
        if (port == null) {
            return null;
        }
        if (port.isBus()) {
            int lb = pinName.lastIndexOf('[');
            if (lb < 0 || !pinName.endsWith("]")) {
                return null;
            }
            int namedIdx;
            try {
                namedIdx = Integer.parseInt(pinName.substring(lb + 1, pinName.length() - 1));
            } catch (NumberFormatException e) {
                return null;
            }
            int portIdx = port.getPortIndexFromNameIndex(namedIdx);
            if (portIdx < 0 || portIdx >= port.getWidth() || !pinName.equals(port.getPortInstNameFromPort(portIdx))) {
                return null;
            }
        } else if (!pinName.equals(port.getName())) {
            return null;
        }
        return makePin(ci, ci.getParent(), ci.getInst(), port, pinName);
    }

    /**
     * Enumerates pins on {@code ci} whose local name matches {@code pinNamePred} (and optionally {@code filter}),
     * checking the name predicate before allocating {@link EDIFHierPortInst} or {@link PinObject.Pin} objects.
     */
    private static void forEachMatchingCellPin(EDIFHierCellInst ci, EdifCellLookup.WildcardPattern pinWp,
                                               Predicate<String> pinNamePred, FilterExpression filter,
                                               Consumer<PinObject.Pin> consumer) {
        if (ci == null || ci.isTopLevelInst()) {
            return;
        }
        if (pinWp != null && pinWp.isLiteral()) {
            PinObject.Pin pin = resolvePinOnCell(ci, pinWp.getLiteral());
            if (pin != null) {
                emitIfFiltered(pin, filter, consumer);
            }
            return;
        }
        EDIFCellInst inst = ci.getInst();
        EDIFHierCellInst parent = ci.getParent();
        EDIFCell cellType = ci.getCellType();
        Collection<EDIFPort> ports = cellType.getPorts();
        if (ports == null || ports.isEmpty()) {
            for (EDIFPortInst pi : inst.getPortInsts()) {
                String pn = pi.getName();
                if ((pinWp == null || pinWp.matches(pn)) && (pinNamePred == null || pinNamePred.test(pn))) {
                    emitIfFiltered(PinObject.Pin.of(new EDIFHierPortInst(parent, pi)), filter, consumer);
                }
            }
            return;
        }
        boolean onlyOut = filter != null && filter.requiresDirectionOut();
        for (EDIFPort port : ports) {
            if (onlyOut && port.getDirection() != EDIFDirection.OUTPUT) {
                continue;
            }
            int width = port.getWidth();
            if (width == 1) {
                String pinName = port.getPortInstNameFromPort(0);
                if ((pinWp == null || pinWp.matches(pinName)) && (pinNamePred == null || pinNamePred.test(pinName))) {
                    emitIfFiltered(makePin(ci, parent, inst, port, pinName), filter, consumer);
                }
            } else {
                for (int i = 0; i < width; i++) {
                    String pinName = port.getPortInstNameFromPort(i);
                    if ((pinWp == null || pinWp.matches(pinName))
                            && (pinNamePred == null || pinNamePred.test(pinName))) {
                        emitIfFiltered(makePin(ci, parent, inst, port, pinName), filter, consumer);
                    }
                }
            }
        }
    }

    /**
     * Resolves a literal full hierarchical pin name, supporting both instantiated {@link EDIFHierPortInst}s and
     * valid unconnected ports/bits on existing cells without mutating the netlist.
     */
    private PinObject.Pin resolveLiteralPin(String full) {
        EDIFHierPortInst hpi = netlist.getHierPortInstFromName(full);
        if (hpi != null) {
            return PinObject.Pin.of(hpi);
        }
        int slash = full.lastIndexOf(EDIFTools.EDIF_HIER_SEP);
        if (slash <= 0 || slash == full.length() - 1) {
            return null;
        }
        String cellPath = full.substring(0, slash);
        String pinName = full.substring(slash + 1);
        EDIFHierCellInst ci = netlist.getHierCellInstFromName(cellPath);
        return resolvePinOnCell(ci, pinName);
    }

    private void addPinsOfCell(EDIFHierCellInst cell, boolean leafFlag, Set<PinObject.Pin> out) {
        if (cell == null) {
            return;
        }
        if (cell.isTopLevelInst()) {
            if (leafFlag) {
                for (EDIFCellInst child : cell.getCellType().getCellInsts()) {
                    addPinsOfCell(cell.getChild(child), true, out);
                }
            }
            return;
        }
        if (!leafFlag || cell.getCellType().isLeafCellOrBlackBox()) {
            forEachMatchingCellPin(cell, null, null, null, out::add);
        } else {
            // -leaf on a hierarchical cell: descend to leaf cells underneath
            Queue<EDIFHierCellInst> q = new ArrayDeque<>();
            q.add(cell);
            while (!q.isEmpty()) {
                EDIFHierCellInst cur = q.poll();
                for (EDIFCellInst child : cur.getCellType().getCellInsts()) {
                    EDIFHierCellInst hChild = cur.getChild(child);
                    if (child.getCellType().isLeafCellOrBlackBox()) {
                        forEachMatchingCellPin(hChild, null, null, null, out::add);
                    } else {
                        q.add(hChild);
                    }
                }
            }
        }
    }

    private void addPinsOfNet(EDIFHierNet net, boolean leafFlag, FilterExpression filter, Set<PinObject.Pin> out) {
        if (net == null) {
            return;
        }
        if (!leafFlag) {
            EDIFHierCellInst parent = net.getHierarchicalInst();
            for (EDIFPortInst pi : net.getNet().getPortInsts()) {
                if (pi.getCellInst() != null) {
                    out.add(PinObject.Pin.of(new EDIFHierPortInst(parent, pi)));
                }
            }
            return;
        }
        // -leaf on a net: all leaf cell pins across the flat net (all aliases).
        // Fast path when the filter restricts to DIRECTION == OUT: EDIFNetlist#getParentNet finds
        // the net segment containing the leaf driver in O(hierarchy depth) without walking sinks.
        if (filter != null && filter.requiresDirectionOut()) {
            try {
                EDIFHierNet parentNet = netlist.getParentNet(net);
                if (parentNet != null) {
                    EDIFHierCellInst parentInst = parentNet.getHierarchicalInst();
                    boolean foundLeafDriver = false;
                    for (EDIFPortInst pi : parentNet.getNet().getPortInsts()) {
                        if (pi.getCellInst() != null && pi.getCellInst().getCellType().isLeafCellOrBlackBox()
                                && pi.isOutput()) {
                            out.add(PinObject.Pin.of(new EDIFHierPortInst(parentInst, pi)));
                            foundLeafDriver = true;
                        }
                    }
                    if (foundLeafDriver) {
                        return;
                    }
                    // Top-level input port driver: no leaf output pin on the net
                    for (EDIFPortInst pi : parentNet.getNet().getPortInsts()) {
                        if (pi.getCellInst() == null && parentInst.isTopLevelInst() && pi.isInput()) {
                            return;
                        }
                    }
                }
            } catch (RuntimeException ignored) {
                // Multi-source / tristate net: fall through to full alias walk
            }
        }
        try {
            EDIFHierNet parentNet = netlist.getParentNet(net);
            if (parentNet != null) {
                List<EDIFHierPortInst> physPins = netlist.getPhysicalPins(parentNet);
                if (physPins != null) {
                    for (EDIFHierPortInst p : physPins) {
                        if (p.getPortInst().getCellInst() != null) {
                            out.add(PinObject.Pin.of(p));
                        }
                    }
                    return;
                }
            }
        } catch (RuntimeException ignored) {
            // Fall through to general alias BFS
        }
        for (EDIFHierPortInst p : net.getLeafHierPortInsts(true, true, false, new HashSet<>(), false, true)) {
            out.add(PinObject.Pin.of(p));
        }
    }

    private static List<PortBit> matchingPortBitsForCellType(EDIFCell cellType, EdifCellLookup.WildcardPattern pinWp,
                                                             boolean onlyOut) {
        Collection<EDIFPort> ports = cellType.getPorts();
        if (ports == null || ports.isEmpty()) {
            return EMPTY_PORTS_FALLBACK;
        }
        if (pinWp.isLiteral()) {
            String lit = pinWp.getLiteral();
            EDIFPort port = cellType.getPortByPortInstName(lit);
            if (port == null || (onlyOut && port.getDirection() != EDIFDirection.OUTPUT)) {
                return Collections.emptyList();
            }
            if (port.isBus()) {
                int lb = lit.lastIndexOf('[');
                if (lb < 0 || !lit.endsWith("]")) {
                    return Collections.emptyList();
                }
                int namedIdx;
                try {
                    namedIdx = Integer.parseInt(lit.substring(lb + 1, lit.length() - 1));
                } catch (NumberFormatException e) {
                    return Collections.emptyList();
                }
                int portIdx = port.getPortIndexFromNameIndex(namedIdx);
                if (portIdx < 0 || portIdx >= port.getWidth() || !lit.equals(port.getPortInstNameFromPort(portIdx))) {
                    return Collections.emptyList();
                }
            } else if (!lit.equals(port.getName())) {
                return Collections.emptyList();
            }
            return Collections.singletonList(new PortBit(port, lit));
        }
        List<PortBit> found = null;
        for (EDIFPort port : ports) {
            if (onlyOut && port.getDirection() != EDIFDirection.OUTPUT) {
                continue;
            }
            int width = port.getWidth();
            if (width == 1) {
                String pn = port.getPortInstNameFromPort(0);
                if (pinWp.matches(pn)) {
                    if (found == null) found = new ArrayList<>();
                    found.add(new PortBit(port, pn));
                }
            } else {
                for (int i = 0; i < width; i++) {
                    String pn = port.getPortInstNameFromPort(i);
                    if (pinWp.matches(pn)) {
                        if (found == null) found = new ArrayList<>();
                        found.add(new PortBit(port, pn));
                    }
                }
            }
        }
        return found == null ? Collections.emptyList() : found;
    }

    private static void collectHierPinsViaIndex(RegularEdifCellLookup.HierIndex hierIndex, EDIFHierCellInst base,
                                                EdifCellLookup.WildcardPattern pinWp, FilterExpression filter,
                                                Set<PinObject.Pin> out) {
        boolean atRoot = base == null || base.isTopLevelInst();
        boolean onlyOut = filter != null && filter.requiresDirectionOut();
        Map<EDIFCell, List<PortBit>> portsByType = new IdentityHashMap<>();
        for (Map.Entry<EDIFCell, List<EDIFHierCellInst>> e : hierIndex.nonLeafInstsByType.entrySet()) {
            Collection<EDIFCellInst> children = e.getKey().getCellInsts();
            if (children.isEmpty()) {
                continue;
            }
            List<EDIFCellInst> matchingChildren = null;
            for (EDIFCellInst child : children) {
                EDIFCell ct = child.getCellType();
                List<PortBit> bits = portsByType.computeIfAbsent(ct,
                        c -> matchingPortBitsForCellType(c, pinWp, onlyOut));
                if (!bits.isEmpty()) {
                    if (matchingChildren == null) matchingChildren = new ArrayList<>();
                    matchingChildren.add(child);
                }
            }
            if (matchingChildren == null) {
                continue;
            }
            for (EDIFHierCellInst parentInst : e.getValue()) {
                if (!RegularEdifCellLookup.HierIndex.isInScope(parentInst, base, atRoot)) {
                    continue;
                }
                for (EDIFCellInst child : matchingChildren) {
                    EDIFHierCellInst ci = parentInst.getChild(child);
                    List<PortBit> bits = portsByType.get(child.getCellType());
                    if (bits == EMPTY_PORTS_FALLBACK) {
                        forEachMatchingCellPin(ci, pinWp, null, filter, out::add);
                    } else {
                        for (PortBit pb : bits) {
                            emitIfFiltered(makePin(ci, parentInst, child, pb.port, pb.pinName), filter, out::add);
                        }
                    }
                }
            }
        }
    }

    private boolean collectPinsByPatterns(List<String> patterns, List<Boolean> wasStringified,
                                          boolean hierFlag, boolean regexpFlag, boolean nocaseFlag,
                                          FilterExpression filter, Set<PinObject.Pin> out) {
        T baseObj = cellLookup.getCurrentInstance();
        EDIFHierCellInst base = cellLookup.toEdifHierCellInst(baseObj);
        String basePrefix = base.isTopLevelInst() ? "" : base.getFullHierarchicalInstName();
        RegularEdifCellLookup.HierIndex hierIndex = (hierFlag && cellLookup instanceof RegularEdifCellLookup)
                ? ((RegularEdifCellLookup) cellLookup).getHierIndexOrNull()
                : null;

        for (int idx = 0; idx < patterns.size(); idx++) {
            String pat = patterns.get(idx);
            if (pat.isEmpty()) {
                continue;
            }
            boolean absFromHandle = wasStringified.get(idx);
            if (regexpFlag) {
                int flags = nocaseFlag ? Pattern.CASE_INSENSITIVE : 0;
                Pattern rx = Pattern.compile(pat, flags);
                T searchBase = absFromHandle ? cellLookup.getRoot() : baseObj;
                EDIFHierCellInst searchBaseInst = cellLookup.toEdifHierCellInst(searchBase);
                String relBase = absFromHandle ? "" : basePrefix;
                if (hierFlag) {
                    cellLookup.getAllCellInstsUnder(searchBase).forEach(t -> {
                        EDIFHierCellInst ci = cellLookup.toEdifHierCellInst(t);
                        if (ci.isTopLevelInst() || ci.equals(searchBaseInst)) {
                            return;
                        }
                        matchCellPinsRegexp(ci, relBase, rx, filter, out);
                    });
                } else {
                    cellLookup.getChildrenOf(searchBase).forEach(t -> {
                        EDIFHierCellInst ci = cellLookup.toEdifHierCellInst(t);
                        matchCellPinsRegexp(ci, relBase, rx, filter, out);
                    });
                }
            } else if (hierFlag) {
                // Vivado UG835: -hierarchical without -regexp applies pattern at each level of hierarchy
                // (e.g. "bufg*/O" or "*/C" matches localCellName/pinName; a pattern without '/' matches pinName)
                int slash = pat.lastIndexOf('/');
                String cellPat = slash >= 0 ? pat.substring(0, slash) : "*";
                String pinPat = slash >= 0 ? pat.substring(slash + 1) : pat;
                EdifCellLookup.WildcardPattern cellWp = EdifCellLookup.WildcardPattern.sdc(cellPat);
                EdifCellLookup.WildcardPattern pinWp = EdifCellLookup.WildcardPattern.sdc(pinPat);
                T searchBase = absFromHandle ? cellLookup.getRoot() : baseObj;
                EDIFHierCellInst searchBaseInst = cellLookup.toEdifHierCellInst(searchBase);
                if (cellWp.matchesAll() && hierIndex != null) {
                    collectHierPinsViaIndex(hierIndex, searchBaseInst, pinWp, filter, out);
                } else {
                    cellLookup.collectHierCellInstsByLocalWildcard(searchBase, Collections.singletonList(cellWp), t -> {
                        EDIFHierCellInst ci = cellLookup.toEdifHierCellInst(t);
                        if (ci.isTopLevelInst() || ci.equals(searchBaseInst)) {
                            return;
                        }
                        forEachMatchingCellPin(ci, pinWp, null, filter, out::add);
                    });
                }
            } else {
                // Non-hierarchical glob/literal pattern
                if (!FilterExpression.hasUnescapedWildcard(pat)) {
                    String unescaped = FilterExpression.unescapeSdcLiteral(pat);
                    String full = (absFromHandle || basePrefix.isEmpty())
                            ? unescaped : basePrefix + EDIFTools.EDIF_HIER_SEP + unescaped;
                    PinObject.Pin pin = resolveLiteralPin(full);
                    if (pin != null) {
                        emitIfFiltered(pin, filter, out::add);
                    }
                } else {
                    int slash = pat.lastIndexOf('/');
                    T searchBase = absFromHandle ? cellLookup.getRoot() : baseObj;
                    if (slash < 0) {
                        // Pattern without '/' (e.g. default '*', 'bufg*', '*O'): match direct child cells'
                        // full relative pin names (<childName>/<pinName>) under the current instance
                        EdifCellLookup.WildcardPattern fullWp = EdifCellLookup.WildcardPattern.sdc(pat);
                        cellLookup.getChildrenOf(searchBase).forEach(t -> {
                            EDIFHierCellInst ci = cellLookup.toEdifHierCellInst(t);
                            if (ci.isTopLevelInst()) {
                                return;
                            }
                            String relCellPrefix = cellLookup.getRelativeOriginalName(t) + EDIFTools.EDIF_HIER_SEP;
                            forEachMatchingCellPin(ci, null, pn -> fullWp.matches(relCellPrefix + pn), filter, out::add);
                        });
                    } else {
                        String cellPat = pat.substring(0, slash);
                        String pinPat = pat.substring(slash + 1);
                        EdifCellLookup.WildcardPattern pinWp = EdifCellLookup.WildcardPattern.sdc(pinPat);
                        cellLookup.getHierCellInstsFromWildcardName(searchBase, cellPat).forEach(t -> {
                            EDIFHierCellInst ci = cellLookup.toEdifHierCellInst(t);
                            if (ci.isTopLevelInst()) {
                                return;
                            }
                            forEachMatchingCellPin(ci, pinWp, null, filter, out::add);
                        });
                    }
                }
            }
        }
        return true;
    }

    private static void matchCellPinsRegexp(EDIFHierCellInst ci, String relBase, Pattern rx,
                                            FilterExpression filter, Set<PinObject.Pin> out) {
        String cellFull = ci.getFullHierarchicalInstName();
        String relCell = (!relBase.isEmpty() && cellFull.startsWith(relBase + "/"))
                ? cellFull.substring(relBase.length() + 1) : cellFull;
        String relPrefix = relCell + "/";
        forEachMatchingCellPin(ci, null, pn -> rx.matcher(relPrefix + pn).matches(), filter, out::add);
    }

    static String getPinProperty(PinObject.Pin pin, String prop) {
        switch (prop) {
            case "NAME":
                return pin.getFullName();
            case "REF_PIN_NAME":
                return pin.getPinName();
            case "DIRECTION": {
                EDIFDirection dir = pin.getPort().getDirection();
                if (dir == EDIFDirection.INPUT) return "IN";
                if (dir == EDIFDirection.OUTPUT) return "OUT";
                if (dir == EDIFDirection.INOUT) return "INOUT";
                return "";
            }
            case "IS_LEAF":
                return pin.isLeaf() ? "1" : "0";
            case "PARENT_CELL":
                return pin.getFullCellName();
            case "IS_CONNECTED":
                return pin.isConnected() ? "1" : "0";
            case "BUS_NAME":
                return pin.getPort().isBus() ? pin.getPort().getBusName() : "";
            default:
                return null;
        }
    }
}
