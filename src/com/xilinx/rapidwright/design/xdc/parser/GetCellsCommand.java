/*
 * Copyright (c) 2025, Advanced Micro Devices, Inc.
 * All rights reserved.
 *
 * Author: Jakob Wenzel, Technical University of Darmstadt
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

import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import com.xilinx.rapidwright.edif.EDIFHierCellInst;
import com.xilinx.rapidwright.edif.EDIFHierNet;
import com.xilinx.rapidwright.edif.EDIFHierPortInst;
import com.xilinx.rapidwright.edif.EDIFPortInst;
import com.xilinx.rapidwright.edif.EDIFTools;
import com.xilinx.rapidwright.util.Pair;
import tcl.lang.Command;
import tcl.lang.Interp;
import tcl.lang.TclException;
import tcl.lang.TclList;
import tcl.lang.TclObject;

/**
 * Tcl command: get_cells
 */
public class GetCellsCommand<T> implements Command {

    private static final Set<String> SUPPORTED_FILTER_PROPS = new HashSet<>(Arrays.asList(
            "NAME", "REF_NAME", "ORIG_REF_NAME", "PARENT", "IS_PRIMITIVE"));

    private final EdifCellLookup<T> cellLookup;

    public GetCellsCommand(EdifCellLookup<T> cellLookup) {
        this.cellLookup = cellLookup;
    }

    @Override
    public void cmdProc(Interp interp, TclObject[] argv) throws TclException {
        if (!cellLookup.isScopeValid()) {
            interp.setResult(UnsupportedCmdResult.makeTclObj(interp, argv, cellLookup, false, false));
            return;
        }
        boolean hierFlag = false;
        boolean regexpFlag = false;
        boolean nocaseFlag = false;
        TclObject filter = null;
        TclObject ofArg = null;
        TclObject cellName = null;

        for (int i = 1; i < argv.length; i++) {
            if (TclHashIdentifiedObject.isNonFlagObjectArg(interp, argv[i])) {
                if (cellName != null) {
                    String s = new UnsupportedCmdResult<>(interp, argv, cellLookup, false, false).toString();
                    throw new RuntimeException("Duplicate cell-name string or unsupported flag: "+s);
                }
                cellName = argv[i];
                continue;
            }
            String item = argv[i].toString();
            switch (item) {
                case "-hier":
                case "-hierarchical":
                    hierFlag = true;
                    break;
                case "-filter":
                    if (i + 1 >= argv.length) {
                        interp.setResult(UnsupportedCmdResult.makeTclObj(interp, argv, cellLookup, false, false));
                        return;
                    }
                    filter = argv[++i];
                    break;
                case "-regexp":
                    regexpFlag = true;
                    break;
                case "-nocase":
                    nocaseFlag = true;
                    break;
                case "-quiet":
                case "-verbose":
                    //Ignore
                    break;
                case "-of_objects":
                case "-of_object":
                case "-of":
                    if (i + 1 >= argv.length) {
                        interp.setResult(UnsupportedCmdResult.makeTclObj(interp, argv, cellLookup, false, false));
                        return;
                    }
                    ofArg = argv[++i];
                    break;
                default:
                    if (cellName != null) {
                        String s = new UnsupportedCmdResult<>(interp, argv, cellLookup, false, false).toString();
                        throw new RuntimeException("Duplicate cell-name string or unsupported flag: "+s);
                    }
                    cellName = argv[i];
                    break;
            }

        }

        if (ofArg != null) {
            FilterExpression ofFilter = null;
            if (filter != null) {
                String filterStr = TclHashIdentifiedObject.tryUnpackAsString(interp, filter.toString(), cellLookup);
                ofFilter = filterStr == null ? null
                        : FilterExpression.parse(filterStr, SUPPORTED_FILTER_PROPS, regexpFlag, nocaseFlag);
                if (ofFilter == null) {
                    interp.setResult(UnsupportedCmdResult.makeTclObj(interp, argv, cellLookup, false, false));
                    return;
                }
            }
            if (cellName != null || !getCellsOfObjects(interp, ofArg, ofFilter)) {
                interp.setResult(UnsupportedCmdResult.makeTclObj(interp, argv, cellLookup, false, false));
            }
            return;
        }

        if (cellName != null && !regexpFlag && filter == null && !hierFlag) {
            if (!simpleGetCells(interp, cellName)) {
                interp.setResult(UnsupportedCmdResult.makeTclObj(interp, argv, cellLookup, false, false));
            }
        } else {
            if (!complexGetCells(interp, hierFlag, regexpFlag, nocaseFlag, cellName, filter, argv)) {
                interp.setResult(UnsupportedCmdResult.makeTclObj(interp, argv, cellLookup, false, false));
            }
        }
    }

    private boolean getCellsOfObjects(Interp interp, TclObject ofArg, FilterExpression filter) throws TclException {
        if (cellLookup.getNetlist() == null) {
            return false;
        }
        List<Object> refs = new ArrayList<>();
        if (!DesignObject.flattenReflectObjects(interp, ofArg, refs)) {
            return false;
        }
        Set<T> cells = new LinkedHashSet<>();
        for (Object ref : refs) {
            if (ref instanceof PinObject.Pin) {
                addCellOfPin(((PinObject.Pin) ref).getCellInst(), cells);
            } else if (ref instanceof EDIFHierPortInst) {
                EDIFHierPortInst hpi = (EDIFHierPortInst) ref;
                if (hpi.getPortInst().getCellInst() != null) {
                    addCellOfPin(hpi.getFullHierarchicalInst(), cells);
                }
            } else if (ref instanceof PinObject<?>) {
                for (PinObject.Pin p : ((PinObject<?>) ref).getPins()) {
                    addCellOfPin(p.getCellInst(), cells);
                }
            } else if (ref instanceof EDIFHierNet) {
                addCellsOfNet((EDIFHierNet) ref, cells);
            } else if (ref instanceof NetObject<?>) {
                for (EDIFHierNet n : ((NetObject<?>) ref).getNets()) {
                    addCellsOfNet(n, cells);
                }
            } else if (cellLookup.getCellClass().isInstance(ref)) {
                cells.add(cellLookup.castCellInst(ref));
            } else if (ref instanceof CellObject<?>) {
                for (Object c : ((CellObject<?>) ref).getCells()) {
                    cells.add(cellLookup.castCellInst(c));
                }
            } else {
                return false;
            }
        }
        List<T> sorted;
        if (filter == null) {
            sorted = new ArrayList<>(cells);
        } else {
            sorted = new ArrayList<>();
            for (T cell : cells) {
                if (filter.test(prop -> getCellProperty(cell, prop))) {
                    sorted.add(cell);
                }
            }
        }
        XDCTools.sortByKey(sorted, cellLookup::getAbsoluteOriginalName);
        TclObject list = TclList.newInstance();
        for (T cell : sorted) {
            TclList.append(interp, list, cellLookup.toReflectObj(interp, cell));
        }
        interp.setResult(list);
        return true;
    }

    private void addCellOfPin(EDIFHierCellInst hci, Set<T> out) {
        if (hci != null && !hci.isTopLevelInst()) {
            if (cellLookup.getCellClass().isInstance(hci)) {
                out.add(cellLookup.castCellInst(hci));
            } else {
                T c = cellLookup.getInstFromOriginalName(hci.getFullHierarchicalInstName());
                if (c != null) out.add(c);
            }
        }
    }

    private void addCellsOfNet(EDIFHierNet net, Set<T> out) {
        if (net == null) {
            return;
        }
        EDIFHierCellInst parent = net.getHierarchicalInst();
        for (EDIFPortInst pi : net.getNet().getPortInsts()) {
            if (pi.getCellInst() != null) {
                EDIFHierCellInst hci = parent.getChild(pi.getCellInst());
                if (cellLookup.getCellClass().isInstance(hci)) {
                    out.add(cellLookup.castCellInst(hci));
                } else {
                    T c = cellLookup.getInstFromOriginalName(hci.getFullHierarchicalInstName());
                    if (c != null) out.add(c);
                }
            }
        }
    }

    private String getCellParentName(T cell) {
        T parent = cellLookup.getParent(cell);
        if (parent != null) {
            return parent.equals(cellLookup.getRoot()) ? "" : cellLookup.getAbsoluteOriginalName(parent);
        }
        String full = cellLookup.getAbsoluteOriginalName(cell);
        int slash = full.lastIndexOf(EDIFTools.EDIF_HIER_SEP);
        return slash > 0 ? full.substring(0, slash) : "";
    }

    private String getCellProperty(T cell, String prop) {
        switch (prop) {
            case "NAME":
                return cellLookup.getAbsoluteOriginalName(cell);
            case "ORIG_REF_NAME":
                return cellLookup.getCellType(cell);
            case "REF_NAME": {
                EDIFHierCellInst hci = cellLookup.toEdifHierCellInst(cell);
                if (hci != null) {
                    return hci.getCellType().getName();
                }
                return cellLookup.getCellType(cell);
            }
            case "PARENT":
                return getCellParentName(cell);
            case "IS_PRIMITIVE": {
                EDIFHierCellInst hci = cellLookup.toEdifHierCellInst(cell);
                return hci != null ? (hci.getCellType().isPrimitive() ? "1" : "0") : null;
            }
            default:
                return null;
        }
    }

    private static int cellDebugCallCout = 0;

    private boolean complexGetCells(Interp interp, boolean hierFlag, boolean regexFlag, boolean nocaseFlag,
                                    TclObject cellNameObj, TclObject filterArg, TclObject[] argv) throws TclException {
        Stream<T> candidateSupplier = null;
        List<Pair<Predicate<T>, Function<T, String>>> filter = new ArrayList<>();
        T base = cellLookup.getCurrentInstance();

        if (!hierFlag) {
            return false;
        }

        FilterExpression parsedFilter = null;
        if (filterArg != null) {
            String filterStr = TclHashIdentifiedObject.tryUnpackAsString(interp, filterArg.toString(), cellLookup);
            parsedFilter = filterStr == null ? null
                    : FilterExpression.parse(filterStr, SUPPORTED_FILTER_PROPS, regexFlag, nocaseFlag);
            if (parsedFilter == null) {
                return false;
            }
            Set<String> reqParents = parsedFilter.extractRequiredParentEquals();
            if (reqParents != null) {
                T root = cellLookup.getRoot();
                boolean atRoot = cellLookup.isAtRootScope();
                String basePrefix = atRoot ? "" : cellLookup.getAbsoluteOriginalName(base);
                List<T> roots = new ArrayList<>();
                for (String r : reqParents) {
                    Stream<T> matchedRoots = cellLookup.getHierCellInstsFromWildcardName(root, r);
                    matchedRoots.forEach(p -> {
                        if (atRoot || p.equals(base)
                                || cellLookup.getAbsoluteOriginalName(p).startsWith(basePrefix + "/")) {
                            roots.add(p);
                        }
                    });
                }
                candidateSupplier = roots.stream().flatMap(cellLookup::getChildrenOf);
                System.out.println("Supplying candidates from direct children of " + roots + ". raw roots: " + reqParents);
            }
            final FilterExpression cellFilter = parsedFilter;
            filter.add(new Pair<>(
                    eci -> cellFilter.test(prop -> getCellProperty(eci, prop)),
                    eci -> "checked filter " + filterStr + " on " + eci));
        }

        List<T> indexedCells = null;
        if (cellNameObj != null) {
            if (regexFlag) {
                String cellNames = TclHashIdentifiedObject.tryUnpackAsString(interp, cellNameObj.toString(), cellLookup);
                if (cellNames == null) {
                    return false;
                }
                Pattern rx = Pattern.compile(cellNames, nocaseFlag ? Pattern.CASE_INSENSITIVE : 0);
                String basePrefix = cellLookup.isAtRootScope() ? "" : cellLookup.getAbsoluteOriginalName(base);
                String basePrefixSlash = basePrefix.isEmpty() ? "" : basePrefix + "/";
                if (candidateSupplier == null) {
                    candidateSupplier = cellLookup.getAllCellInstsUnder(base).filter(c -> !c.equals(base));
                }
                filter.add(new Pair<>(eci -> {
                    String full = cellLookup.getAbsoluteOriginalName(eci);
                    String rel = (!basePrefixSlash.isEmpty() && full.startsWith(basePrefixSlash))
                            ? full.substring(basePrefixSlash.length()) : full;
                    return rx.matcher(rel).matches();
                }, eci -> "Checking if " + eci + " matches regex " + cellNames));
            } else {
                // Vivado UG835: -hierarchical without -regexp applies each pattern to the local cell name at every
                // level of the hierarchy under current_instance
                List<EdifCellLookup.WildcardPattern> patterns = extractWildcardPatterns(interp, cellNameObj);
                if (patterns == null) {
                    return false;
                }
                if (candidateSupplier == null) {
                    indexedCells = new ArrayList<>();
                    final FilterExpression cellFilter = parsedFilter;
                    final List<T> outList = indexedCells;
                    cellLookup.collectHierCellInstsByLocalWildcard(base, patterns, eci -> {
                        if (cellFilter == null || cellFilter.test(prop -> getCellProperty(eci, prop))) {
                            outList.add(eci);
                        }
                    });
                } else {
                    filter.add(new Pair<>(eci -> {
                        String local = cellLookup.getRelativeOriginalName(eci);
                        for (EdifCellLookup.WildcardPattern wp : patterns) {
                            if (wp.matches(local)) {
                                return true;
                            }
                        }
                        return false;
                    }, eci -> "Checking if " + eci + " matches local wildcard " + patterns));
                }
            }
        }

        List<T> cells;
        if (indexedCells != null) {
            cells = indexedCells;
        } else {
            if (candidateSupplier == null) {
                System.out.println("Supplying candidates from all cells");
                candidateSupplier = cellLookup.getAllCellInstsUnder(base).filter(c -> !c.equals(base));
            }
            boolean debugFiltering = false;
            if (!debugFiltering) {
                Stream<T> resultStream = candidateSupplier;
                for (Pair<Predicate<T>, ?> filterStage : filter) {
                    resultStream = resultStream.filter(filterStage.getFirst());
                }
                cells = resultStream.collect(Collectors.toList());
            } else {
                Path debugFile = Paths.get("./debugCellFiltering/" + (cellDebugCallCout++) + ".txt");
                try {
                    Files.createDirectories(debugFile.getParent());
                } catch (IOException e) {
                    throw new RuntimeException(e);
                }
                System.out.println("Writing debug info to " + debugFile);
                try (PrintStream ps = new PrintStream(Files.newOutputStream(debugFile))) {
                    ps.println("Debugging for " + Arrays.toString(argv));

                    ps.println("hierFlag = " + hierFlag);
                    ps.println("regexFlag = " + regexFlag);
                    ps.println("cellNames = " + cellNameObj);
                    ps.println("filterArg = " + filterArg);

                    cells = new ArrayList<>();
                    Iterable<T> iterable = candidateSupplier::iterator;
                    for (T eci : iterable) {
                        ps.println("checking eci: " + eci);
                        boolean in = true;
                        for (int i = 0; i < filter.size(); i++) {
                            Predicate<T> f = filter.get(i).getFirst();
                            boolean test = f.test(eci);
                            if (!test) {
                                ps.println("\tFiltered out by filter " + i + ": " + filter.get(i).getSecond().apply(eci));
                                in = false;
                                break;
                            } else {
                                ps.println("\taccepted by filter " + i + ": " + filter.get(i).getSecond().apply(eci));
                            }
                        }
                        if (in) {
                            ps.println("\tadding!");
                            cells.add(eci);
                        }
                    }
                } catch (IOException e) {
                    throw new RuntimeException(e);
                }
            }
        }

        TclObject list = TclList.newInstance();
        if (cells.isEmpty()) {
            System.out.println("did not find cell for call "+Arrays.toString(argv));
        } else {
            XDCTools.sortByKey(cells, cellLookup::getAbsoluteOriginalName);
            for (T cell : cells) {
                TclList.append(interp, list, cellLookup.toReflectObj(interp, cell));
            }
        }
        interp.setResult(list);
        return true;
    }

    private List<EdifCellLookup.WildcardPattern> extractWildcardPatterns(Interp interp, TclObject cellNameObj) {
        List<String> raw = XDCTools.extractPatterns(interp, cellNameObj, null);
        List<EdifCellLookup.WildcardPattern> out = new ArrayList<>(raw.size());
        for (String item : raw) {
            String unpacked = TclHashIdentifiedObject.tryUnpackAsString(interp, item, cellLookup);
            if (unpacked == null) {
                return null;
            }
            if (!unpacked.isEmpty()) {
                out.add(EdifCellLookup.WildcardPattern.sdc(unpacked));
            }
        }
        return out;
    }

    private boolean simpleGetCells(Interp interp, TclObject cellName) throws TclException {
        List<String> rawPatterns = XDCTools.extractPatterns(interp, cellName, null);
        String[] names = new String[rawPatterns.size()];
        boolean[] fromHandles = new boolean[rawPatterns.size()];
        for (int i = 0; i < rawPatterns.size(); i++) {
            String raw = rawPatterns.get(i);
            boolean fromHandle = TclHashIdentifiedObject.containsStringifiedObject(raw);
            String name = fromHandle ? TclHashIdentifiedObject.tryUnpackAsString(interp, raw, cellLookup) : raw;
            if (name == null) {
                return false;
            }
            names[i] = name;
            fromHandles[i] = fromHandle;
        }
        T base = cellLookup.getCurrentInstance();
        TclObject list = TclList.newInstance();
        for (int i = 0; i < names.length; i++) {
            appendSimpleCells(interp, list, base, names[i], fromHandles[i]);
        }
        interp.setResult(list);
        return true;
    }

    private void appendSimpleCells(Interp interp, TclObject list, T base, String cellName, boolean fromHandle) throws TclException {
        T searchBase = fromHandle ? cellLookup.getRoot() : base;
        if (cellLookup.isChildLookupByOriginalName() && !FilterExpression.hasUnescapedWildcard(cellName)) {
            T res = cellLookup.getLiteralHierCellInst(searchBase, cellName);
            if (res == null) {
                System.out.println("did not find cell for " + cellName);
            } else {
                TclList.append(interp, list, cellLookup.toReflectObj(interp, res));
            }
            return;
        }
        List<T> cells = cellLookup.getHierCellInstsFromWildcardName(searchBase, cellName).collect(Collectors.toList());
        if (cells.isEmpty()) {
            System.out.println("did not find cell for " + cellName);
        } else {
            XDCTools.sortByKey(cells, cellLookup::getAbsoluteOriginalName);
            for (T cell : cells) {
                TclList.append(interp, list, cellLookup.toReflectObj(interp, cell));
            }
        }
    }
}
