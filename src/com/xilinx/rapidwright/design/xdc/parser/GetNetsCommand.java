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

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

import com.xilinx.rapidwright.edif.EDIFCell;
import com.xilinx.rapidwright.edif.EDIFHierCellInst;
import com.xilinx.rapidwright.edif.EDIFHierNet;
import com.xilinx.rapidwright.edif.EDIFHierPortInst;
import com.xilinx.rapidwright.edif.EDIFNet;
import com.xilinx.rapidwright.edif.EDIFNetlist;
import com.xilinx.rapidwright.edif.EDIFPortInst;
import com.xilinx.rapidwright.edif.EDIFTools;
import tcl.lang.Command;
import tcl.lang.Interp;
import tcl.lang.TclException;
import tcl.lang.TclList;
import tcl.lang.TclObject;

/**
 * Tcl command: {@code get_nets}.
 * <p>
 * Resolves nets in an {@link EDIFNetlist} by literal/wildcard/regexp pattern (optionally {@code -hierarchical} and
 * {@code -nocase}) or via {@code -of_objects} (from pins, cells, ports, or nets), supporting {@code -segments},
 * {@code -parent_net}, {@code -top_net_of_hierarchical_group}, {@code -boundary_type}, and {@code -filter}
 * ({@code NAME}, {@code PARENT}, {@code PARENT_CELL}, {@code BUS_NAME}). Unsupported flags or filter properties fall
 * back to {@link UnsupportedCmdResult}.
 */
public class GetNetsCommand<T> implements Command {

    private static final Set<String> SUPPORTED_FILTER_PROPS = new HashSet<>(Arrays.asList(
            "NAME", "PARENT", "PARENT_CELL", "BUS_NAME"));

    private final EdifCellLookup<T> cellLookup;
    private final EDIFNetlist netlist;

    public GetNetsCommand(EdifCellLookup<T> cellLookup) {
        this.cellLookup = cellLookup;
        this.netlist = cellLookup.getNetlist();
    }

    @Override
    public void cmdProc(Interp interp, TclObject[] argv) throws TclException {
        if (netlist == null || !cellLookup.isScopeValid()) {
            interp.setResult(UnsupportedCmdResult.makeTclObj(interp, argv, cellLookup, true, true));
            return;
        }

        boolean hierFlag = false;
        boolean regexpFlag = false;
        boolean nocaseFlag = false;
        boolean segmentsFlag = false;
        boolean parentNetFlag = false;
        boolean topNetFlag = false;
        String boundaryType = "upper";
        TclObject filterArg = null;
        TclObject ofArg = null;
        TclObject patternArg = null;

        for (int i = 1; i < argv.length; i++) {
            if (TclHashIdentifiedObject.isNonFlagObjectArg(interp, argv[i])) {
                if (patternArg != null) {
                    interp.setResult(UnsupportedCmdResult.makeTclObj(interp, argv, cellLookup, true, true));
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
                case "-segments":
                    segmentsFlag = true;
                    break;
                case "-parent_net":
                    parentNetFlag = true;
                    break;
                case "-top_net_of_hierarchical_group":
                    topNetFlag = true;
                    break;
                case "-boundary_type":
                    if (i + 1 >= argv.length) {
                        interp.setResult(UnsupportedCmdResult.makeTclObj(interp, argv, cellLookup, true, true));
                        return;
                    }
                    boundaryType = argv[++i].toString().toLowerCase();
                    if (!boundaryType.equals("upper") && !boundaryType.equals("lower") && !boundaryType.equals("both")) {
                        interp.setResult(UnsupportedCmdResult.makeTclObj(interp, argv, cellLookup, true, true));
                        return;
                    }
                    break;
                case "-quiet":
                case "-verbose":
                    break;
                case "-filter":
                    if (i + 1 >= argv.length) {
                        interp.setResult(UnsupportedCmdResult.makeTclObj(interp, argv, cellLookup, true, true));
                        return;
                    }
                    filterArg = argv[++i];
                    break;
                case "-of":
                case "-of_object":
                case "-of_objects":
                    if (i + 1 >= argv.length) {
                        interp.setResult(UnsupportedCmdResult.makeTclObj(interp, argv, cellLookup, true, true));
                        return;
                    }
                    ofArg = argv[++i];
                    break;
                case "-hsc":
                    if (i + 1 >= argv.length || !"/".equals(argv[++i].toString())) {
                        interp.setResult(UnsupportedCmdResult.makeTclObj(interp, argv, cellLookup, true, true));
                        return;
                    }
                    break;
                default:
                    if (item.startsWith("-") || patternArg != null) {
                        interp.setResult(UnsupportedCmdResult.makeTclObj(interp, argv, cellLookup, true, true));
                        return;
                    }
                    patternArg = argv[i];
                    break;
            }
        }

        if (ofArg != null && patternArg != null) {
            interp.setResult(UnsupportedCmdResult.makeTclObj(interp, argv, cellLookup, true, true));
            return;
        }
        if (parentNetFlag && topNetFlag) {
            interp.setResult(UnsupportedCmdResult.makeTclObj(interp, argv, cellLookup, true, true));
            return;
        }

        FilterExpression filter = null;
        if (filterArg != null) {
            String filterStr = TclHashIdentifiedObject.tryUnpackAsString(interp, filterArg.toString(), cellLookup);
            filter = filterStr == null ? null
                    : FilterExpression.parse(filterStr, SUPPORTED_FILTER_PROPS, regexpFlag, nocaseFlag);
            if (filter == null) {
                interp.setResult(UnsupportedCmdResult.makeTclObj(interp, argv, cellLookup, true, true));
                return;
            }
        }

        Collection<EDIFHierNet> matched;

        if (ofArg != null) {
            Set<EDIFHierNet> matchedSet = new LinkedHashSet<>();
            List<Object> refs = new ArrayList<>();
            if (!DesignObject.flattenReflectObjects(interp, ofArg, refs)) {
                interp.setResult(UnsupportedCmdResult.makeTclObj(interp, argv, cellLookup, true, true));
                return;
            }
            if (!collectNetsOfObjects(refs, boundaryType, matchedSet)) {
                interp.setResult(UnsupportedCmdResult.makeTclObj(interp, argv, cellLookup, true, true));
                return;
            }
            matched = matchedSet;
        } else {
            List<String> rawPatterns = XDCTools.extractPatterns(interp, patternArg, regexpFlag ? ".*" : "*");
            List<String> patterns = new ArrayList<>(rawPatterns.size());
            List<Boolean> wasStringified = new ArrayList<>(rawPatterns.size());
            for (String raw : rawPatterns) {
                boolean hasHandle = TclHashIdentifiedObject.containsStringifiedObject(raw);
                String unpacked = hasHandle ? TclHashIdentifiedObject.tryUnpackAsString(interp, raw, cellLookup) : raw;
                if (unpacked == null) {
                    interp.setResult(UnsupportedCmdResult.makeTclObj(interp, argv, cellLookup, true, true));
                    return;
                }
                wasStringified.add(hasHandle);
                patterns.add(unpacked);
            }
            matched = (hierFlag && !regexpFlag && patterns.size() == 1)
                    ? new ArrayList<>()
                    : new LinkedHashSet<>();
            collectNetsByPatterns(patterns, wasStringified, hierFlag, regexpFlag, nocaseFlag, matched);
        }

        // Apply -segments / -parent_net / -top_net_of_hierarchical_group
        Collection<EDIFHierNet> expanded;
        if (segmentsFlag) {
            expanded = new LinkedHashSet<>();
            for (EDIFHierNet n : matched) {
                addAliases(n, expanded);
            }
        } else if (parentNetFlag) {
            expanded = new LinkedHashSet<>();
            for (EDIFHierNet n : matched) {
                try {
                    EDIFHierNet p = netlist.getParentNet(n);
                    if (p != null) {
                        expanded.add(p);
                    }
                } catch (RuntimeException ignored) {
                    expanded.add(n);
                }
            }
        } else if (topNetFlag) {
            expanded = new LinkedHashSet<>();
            for (EDIFHierNet n : matched) {
                List<EDIFHierNet> aliases = new ArrayList<>();
                addAliases(n, aliases);
                EDIFHierNet best = n;
                int bestDepth = depthOf(n);
                for (EDIFHierNet a : aliases) {
                    int d = depthOf(a);
                    if (d < bestDepth) {
                        bestDepth = d;
                        best = a;
                    }
                }
                expanded.add(best);
            }
        } else {
            expanded = matched;
        }

        List<EDIFHierNet> result;
        if (filter == null) {
            result = new ArrayList<>(expanded);
        } else {
            result = new ArrayList<>();
            for (EDIFHierNet n : expanded) {
                if (filter.test(prop -> getNetProperty(n, prop))) {
                    result.add(n);
                }
            }
        }

        XDCTools.sortByKey(result, EDIFHierNet::getHierarchicalNetName);
        TclObject list = TclList.newInstance();
        for (EDIFHierNet net : result) {
            TclList.append(interp, list, TclHashIdentifiedObject.createReflectObject(interp, EDIFHierNet.class, net));
        }
        interp.setResult(list);
    }

    private boolean collectNetsOfObjects(List<Object> refs, String boundaryType, Set<EDIFHierNet> out) {
        for (Object ref : refs) {
            if (ref instanceof PinObject.Pin) {
                addNetsOfPin((PinObject.Pin) ref, boundaryType, out);
            } else if (ref instanceof EDIFHierPortInst) {
                addNetsOfPin(PinObject.Pin.of((EDIFHierPortInst) ref), boundaryType, out);
            } else if (ref instanceof PinObject<?>) {
                for (PinObject.Pin p : ((PinObject<?>) ref).getPins()) {
                    addNetsOfPin(p, boundaryType, out);
                }
            } else if (cellLookup.getCellClass().isInstance(ref)) {
                addNetsOfCell(cellLookup.toEdifHierCellInst(cellLookup.castCellInst(ref)), out);
            } else if (ref instanceof CellObject<?>) {
                for (Object c : ((CellObject<?>) ref).getCells()) {
                    addNetsOfCell(cellLookup.toEdifHierCellInst(cellLookup.castCellInst(c)), out);
                }
            } else if (ref instanceof EDIFHierNet) {
                out.add((EDIFHierNet) ref);
            } else if (ref instanceof NetObject<?>) {
                out.addAll(((NetObject<?>) ref).getNets());
            } else if (ref instanceof NameDesignObject<?>) {
                NameDesignObject<?> ndo = (NameDesignObject<?>) ref;
                if (ndo.getType() == ObjType.Pin) {
                    // Unresolved literal pin names: look up in netlist (adds nothing if absent)
                    for (String pinName : ndo.getObjects()) {
                        EDIFHierPortInst p = netlist.getHierPortInstFromName(FilterExpression.unescapeSdcLiteral(pinName));
                        if (p != null) {
                            addNetsOfPin(PinObject.Pin.of(p), boundaryType, out);
                        }
                    }
                    continue;
                }
                if (ndo.getType() != ObjType.Port) {
                    return false;
                }
                EDIFHierCellInst top = netlist.getTopHierCellInst();
                EDIFCell topCell = top.getCellType();
                for (String portPat : ndo.getObjects()) {
                    EdifCellLookup.WildcardPattern wp = EdifCellLookup.WildcardPattern.sdc(portPat);
                    if (wp.isLiteral()) {
                        EDIFNet net = topCell.getInternalNet(wp.getLiteral());
                        if (net != null) {
                            out.add(new EDIFHierNet(top, net));
                        }
                    } else {
                        for (java.util.Map.Entry<String, EDIFNet> e : topCell.getInternalNetMap().entrySet()) {
                            if (e.getValue() != null && wp.matches(e.getKey())) {
                                out.add(new EDIFHierNet(top, e.getValue()));
                            }
                        }
                    }
                }
            } else {
                return false;
            }
        }
        return true;
    }

    private static void addNetsOfPin(PinObject.Pin pin, String boundaryType, Set<EDIFHierNet> out) {
        if (pin == null) {
            return;
        }
        EDIFHierPortInst hpi = pin.getPortInst();
        boolean isHierPin = !pin.isLeaf() && pin.getCellInst() != null && !pin.getCellInst().isTopLevelInst();
        if (!isHierPin || boundaryType.equals("upper") || boundaryType.equals("both")) {
            EDIFHierNet upper = hpi != null ? hpi.getHierarchicalNet() : null;
            if (upper != null) {
                out.add(upper);
            }
        }
        if (isHierPin && (boundaryType.equals("lower") || boundaryType.equals("both"))) {
            EDIFHierNet lower = null;
            if (hpi != null) {
                lower = hpi.getInternalNet();
            } else if (pin.getCellInst() != null) {
                EDIFNet inner = pin.getCellInst().getCellType().getInternalNet(pin.getPinName());
                if (inner != null) {
                    lower = new EDIFHierNet(pin.getCellInst(), inner);
                }
            }
            if (lower != null) {
                out.add(lower);
            }
        }
    }

    private static void addNetsOfCell(EDIFHierCellInst cell, Set<EDIFHierNet> out) {
        if (cell == null || cell.isTopLevelInst()) {
            return;
        }
        EDIFHierCellInst parent = cell.getParent();
        for (EDIFPortInst pi : cell.getInst().getPortInsts()) {
            if (pi.getNet() != null) {
                out.add(new EDIFHierNet(parent, pi.getNet()));
            }
        }
    }

    private void collectNetsByPatterns(List<String> patterns, List<Boolean> wasStringified,
                                       boolean hierFlag, boolean regexpFlag, boolean nocaseFlag,
                                       Collection<EDIFHierNet> out) {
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
            T searchBase = absFromHandle ? cellLookup.getRoot() : baseObj;
            EDIFHierCellInst searchBaseInst = absFromHandle ? netlist.getTopHierCellInst() : base;
            String relBase = absFromHandle ? "" : basePrefix;

            if (regexpFlag) {
                int flags = nocaseFlag ? Pattern.CASE_INSENSITIVE : 0;
                Pattern rx = Pattern.compile(pat, flags);
                if (hierFlag) {
                    if (hierIndex != null) {
                        hierIndex.forEachNonLeafInstUnder(searchBaseInst,
                                ci -> matchCellNetsRegexp(ci, relBase, rx, out));
                    } else {
                        cellLookup.getAllCellInstsUnder(searchBase).forEach(t -> {
                            EDIFHierCellInst ci = cellLookup.toEdifHierCellInst(t);
                            matchCellNetsRegexp(ci, relBase, rx, out);
                        });
                    }
                } else {
                    matchCellNetsRegexp(searchBaseInst, relBase, rx, out);
                }
            } else if (hierFlag) {
                // Vivado UG835: -hierarchical without -regexp applies pattern to local net name at every level
                EdifCellLookup.WildcardPattern wp = EdifCellLookup.WildcardPattern.sdc(pat);
                if (hierIndex != null) {
                    hierIndex.collectNets(searchBaseInst, Collections.singletonList(wp), out::add);
                } else {
                    cellLookup.getAllCellInstsUnder(searchBase).forEach(t -> {
                        EDIFHierCellInst ci = cellLookup.toEdifHierCellInst(t);
                        for (EDIFNet n : ci.getCellType().getNets()) {
                            if (wp.matches(n.getName())) {
                                out.add(new EDIFHierNet(ci, n));
                            }
                        }
                    });
                }
            } else {
                // Non-hierarchical literal or wildcard pattern relative to searchBase
                if (!FilterExpression.hasUnescapedWildcard(pat)) {
                    String unescaped = FilterExpression.unescapeSdcLiteral(pat);
                    String full = relBase.isEmpty() ? unescaped : relBase + EDIFTools.EDIF_HIER_SEP + unescaped;
                    EDIFHierNet net = netlist.getHierNetFromName(full);
                    if (net != null) {
                        out.add(net);
                    }
                } else {
                    int slash = pat.lastIndexOf('/');
                    if (slash < 0) {
                        // Top-level (of searchBase) net wildcard
                        EdifCellLookup.WildcardPattern wp = EdifCellLookup.WildcardPattern.sdc(pat);
                        for (EDIFNet n : searchBaseInst.getCellType().getNets()) {
                            if (wp.matches(n.getName())) {
                                out.add(new EDIFHierNet(searchBaseInst, n));
                            }
                        }
                    } else {
                        // Hierarchical path prefix + local net wildcard: descend into matching parent instances
                        String dirPat = pat.substring(0, slash);
                        String netPat = pat.substring(slash + 1);
                        EdifCellLookup.WildcardPattern netWp = EdifCellLookup.WildcardPattern.sdc(netPat);
                        cellLookup.getHierCellInstsFromWildcardName(searchBase, dirPat).forEach(t -> {
                            EDIFHierCellInst ci = cellLookup.toEdifHierCellInst(t);
                            for (EDIFNet n : ci.getCellType().getNets()) {
                                if (netWp.matches(n.getName())) {
                                    out.add(new EDIFHierNet(ci, n));
                                }
                            }
                        });
                        // Also check flattened nets whose local name itself contains '/' at searchBase
                        // and at each matching intermediate hierarchy prefix
                        List<EDIFNet> slashed = getSlashedNets(searchBaseInst.getCellType());
                        if (!slashed.isEmpty()) {
                            EdifCellLookup.WildcardPattern fullWp = EdifCellLookup.WildcardPattern.sdc(pat);
                            for (EDIFNet n : slashed) {
                                if (fullWp.matches(n.getName())) {
                                    out.add(new EDIFHierNet(searchBaseInst, n));
                                }
                            }
                        }
                        for (int s = pat.indexOf('/'); s >= 0 && s < slash; s = pat.indexOf('/', s + 1)) {
                            String pDir = pat.substring(0, s);
                            String pNet = pat.substring(s + 1);
                            EdifCellLookup.WildcardPattern pNetWp = EdifCellLookup.WildcardPattern.sdc(pNet);
                            cellLookup.getHierCellInstsFromWildcardName(searchBase, pDir).forEach(t -> {
                                EDIFHierCellInst ci = cellLookup.toEdifHierCellInst(t);
                                List<EDIFNet> childSlashed = getSlashedNets(ci.getCellType());
                                if (!childSlashed.isEmpty()) {
                                    for (EDIFNet n : childSlashed) {
                                        if (pNetWp.matches(n.getName())) {
                                            out.add(new EDIFHierNet(ci, n));
                                        }
                                    }
                                }
                            });
                        }
                    }
                }
            }
        }
    }

    private List<EDIFNet> getSlashedNets(EDIFCell cell) {
        if (cellLookup instanceof RegularEdifCellLookup) {
            return ((RegularEdifCellLookup) cellLookup).getSlashedNets(cell);
        }
        List<EDIFNet> found = new ArrayList<>();
        for (EDIFNet n : cell.getNets()) {
            if (n.getName().indexOf('/') >= 0) {
                found.add(n);
            }
        }
        return found;
    }

    private static void matchCellNetsRegexp(EDIFHierCellInst ci, String relBase, Pattern rx, Collection<EDIFHierNet> out) {
        String cellFull = ci.getFullHierarchicalInstName();
        String prefix;
        if (relBase.isEmpty()) {
            prefix = cellFull.isEmpty() ? "" : cellFull + "/";
        } else if (cellFull.equals(relBase)) {
            prefix = "";
        } else if (cellFull.startsWith(relBase + "/")) {
            prefix = cellFull.substring(relBase.length() + 1) + "/";
        } else {
            return;
        }
        for (EDIFNet n : ci.getCellType().getNets()) {
            if (rx.matcher(prefix + n.getName()).matches()) {
                out.add(new EDIFHierNet(ci, n));
            }
        }
    }

    private void addAliases(EDIFHierNet net, Collection<EDIFHierNet> out) {
        try {
            out.addAll(netlist.getNetAliases(net));
            return;
        } catch (RuntimeException ignored) {
            // Undriven or multi-driver net: walk aliases directly via non-throwing traversal
        }
        Set<EDIFHierNet> visited = new LinkedHashSet<>();
        net.getLeafHierPortInsts(true, false, false, visited, false, false);
        out.addAll(visited);
    }

    private static int depthOf(EDIFHierNet n) {
        EDIFHierCellInst ci = n.getHierarchicalInst();
        return ci.isTopLevelInst() ? 0 : ci.getDepth();
    }

    static String getNetProperty(EDIFHierNet net, String prop) {
        switch (prop) {
            case "NAME":
                return net.getHierarchicalNetName();
            case "PARENT":
            case "PARENT_CELL":
                return net.getHierarchicalInstName();
            case "BUS_NAME": {
                String name = net.getNet().getName();
                int b = name.lastIndexOf('[');
                return (b > 0 && name.endsWith("]")) ? name.substring(0, b) : "";
            }
            default:
                return null;
        }
    }
}
