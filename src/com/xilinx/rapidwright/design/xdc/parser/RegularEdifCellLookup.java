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

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.Set;
import java.util.function.BiPredicate;
import java.util.function.Consumer;
import java.util.stream.Stream;

import com.xilinx.rapidwright.edif.EDIFCell;
import com.xilinx.rapidwright.edif.EDIFCellInst;
import com.xilinx.rapidwright.edif.EDIFHierCellInst;
import com.xilinx.rapidwright.edif.EDIFHierNet;
import com.xilinx.rapidwright.edif.EDIFNet;
import com.xilinx.rapidwright.edif.EDIFNetlist;
import com.xilinx.rapidwright.edif.EDIFPropertyValue;

/**
 * Default cell lookup for normal designs.
 * <p>
 * This assumes that the EDIFNetlist matches what a regular synthesis run would produce. No rewriting of cell names
 * is performed.
 */
public class RegularEdifCellLookup extends EdifCellLookup<EDIFHierCellInst> {

    private final EDIFNetlist netlist;
    private final Object slashedNetsLock = new Object();
    /** Lazily cached list of nets whose local name contains '/' (flattened netlists), per EDIFCell. */
    private Map<EDIFCell, List<EDIFNet>> slashedNetsCache;
    /** Lazily cached list of child cell instances whose local name contains '/' (flattened netlists), per EDIFCell. */
    private Map<EDIFCell, List<EDIFCellInst>> slashedChildrenCache;
    private final Object hierIndexLock = new Object();
    /** Per-parse lazy hierarchical local-name index for -hierarchical cell/net/pin queries. */
    private volatile HierIndex hierIndex;

    /**
     * Lazy per-parse index of non-leaf instances grouped by {@link EDIFCell}, plus on-demand local-name maps for
     * child cell instances and nets. Avoids allocating leaf {@link EDIFHierCellInst} objects or scanning the full
     * hierarchy on repeated {@code -hierarchical} queries.
     */
    static final class HierIndex {
        private static final int LINEAR_OWNER_THRESHOLD = 8;

        /** Every reachable hierarchical instance whose cell type has child instances or internal nets. */
        final Map<EDIFCell, List<EDIFHierCellInst>> nonLeafInstsByType;
        /** Lazily built map: local child cell name -> EDIFCell (if 1 owner) or List<EDIFCell>. */
        private Map<String, Object> childNameToParentTypes;
        private String[] sortedChildNames;
        /** Lazily built map: local net name -> EDIFCell (if 1 owner) or List<EDIFCell>. */
        private Map<String, Object> netNameToOwnerTypes;
        private String[] sortedNetNames;

        HierIndex(EDIFNetlist netlist) {
            Map<EDIFCell, List<EDIFHierCellInst>> byType = new IdentityHashMap<>();
            EDIFHierCellInst top = netlist.getTopHierCellInst();
            if (top != null && !top.getCellType().isLeafCellOrBlackBox()) {
                Queue<EDIFHierCellInst> q = new ArrayDeque<>();
                q.add(top);
                byType.computeIfAbsent(top.getCellType(), k -> new ArrayList<>(1)).add(top);
                while (!q.isEmpty()) {
                    EDIFHierCellInst cur = q.poll();
                    for (EDIFCellInst child : cur.getCellType().getCellInsts()) {
                        EDIFCell childType = child.getCellType();
                        if (!childType.isLeafCellOrBlackBox()) {
                            EDIFHierCellInst hChild = cur.getChild(child);
                            byType.computeIfAbsent(childType, k -> new ArrayList<>()).add(hChild);
                            q.add(hChild);
                        }
                    }
                }
            }
            this.nonLeafInstsByType = byType;
        }

        static boolean isInScope(EDIFHierCellInst inst, EDIFHierCellInst base, boolean atRoot) {
            return atRoot || inst.equals(base) || inst.isDescendantOf(base);
        }

        @SuppressWarnings("unchecked")
        private static void addOwner(Map<String, Object> map, String name, EDIFCell owner) {
            Object prev = map.get(name);
            if (prev == null) {
                map.put(name, owner);
            } else if (prev instanceof EDIFCell) {
                if (prev != owner) {
                    List<EDIFCell> list = new ArrayList<>(2);
                    list.add((EDIFCell) prev);
                    list.add(owner);
                    map.put(name, list);
                }
            } else {
                ((List<EDIFCell>) prev).add(owner);
            }
        }

        private synchronized Map<String, Object> getChildNameIndex() {
            if (childNameToParentTypes == null) {
                Map<String, Object> idx = new HashMap<>();
                for (EDIFCell parentType : nonLeafInstsByType.keySet()) {
                    for (EDIFCellInst ci : parentType.getCellInsts()) {
                        addOwner(idx, ci.getName(), parentType);
                    }
                }
                childNameToParentTypes = idx;
            }
            return childNameToParentTypes;
        }

        private synchronized String[] getSortedChildNames() {
            if (sortedChildNames == null) {
                Map<String, Object> idx = getChildNameIndex();
                String[] arr = idx.keySet().toArray(new String[0]);
                Arrays.sort(arr);
                sortedChildNames = arr;
            }
            return sortedChildNames;
        }

        private synchronized Map<String, Object> getNetNameIndex() {
            if (netNameToOwnerTypes == null) {
                Map<String, Object> idx = new HashMap<>();
                for (EDIFCell ownerType : nonLeafInstsByType.keySet()) {
                    for (EDIFNet net : ownerType.getNets()) {
                        addOwner(idx, net.getName(), ownerType);
                    }
                }
                netNameToOwnerTypes = idx;
            }
            return netNameToOwnerTypes;
        }

        private synchronized String[] getSortedNetNames() {
            if (sortedNetNames == null) {
                Map<String, Object> idx = getNetNameIndex();
                String[] arr = idx.keySet().toArray(new String[0]);
                Arrays.sort(arr);
                sortedNetNames = arr;
            }
            return sortedNetNames;
        }

        private static int lowerBound(String[] sorted, String prefix) {
            int lo = 0;
            int hi = sorted.length;
            while (lo < hi) {
                int mid = (lo + hi) >>> 1;
                if (sorted[mid].compareTo(prefix) < 0) {
                    lo = mid + 1;
                } else {
                    hi = mid;
                }
            }
            return lo;
        }

        private void emitCellsForParentType(EDIFCell parentType, String childName,
                                            EDIFHierCellInst base, boolean atRoot,
                                            Consumer<EDIFHierCellInst> out) {
            EDIFCellInst child = parentType.getCellInst(childName);
            if (child == null) {
                return;
            }
            List<EDIFHierCellInst> insts = nonLeafInstsByType.get(parentType);
            if (insts == null) {
                return;
            }
            for (EDIFHierCellInst parentInst : insts) {
                if (isInScope(parentInst, base, atRoot)) {
                    out.accept(parentInst.getChild(child));
                }
            }
        }

        @SuppressWarnings("unchecked")
        private void emitCellsForName(String childName, Object owners,
                                      EDIFHierCellInst base, boolean atRoot,
                                      Consumer<EDIFHierCellInst> out) {
            if (owners instanceof EDIFCell) {
                emitCellsForParentType((EDIFCell) owners, childName, base, atRoot, out);
            } else if (owners != null) {
                for (EDIFCell parentType : (List<EDIFCell>) owners) {
                    emitCellsForParentType(parentType, childName, base, atRoot, out);
                }
            }
        }

        private void collectCellsSingle(EDIFHierCellInst base, boolean atRoot,
                                        WildcardPattern pat, Consumer<EDIFHierCellInst> out) {
            if (pat.matchesAll()) {
                for (Map.Entry<EDIFCell, List<EDIFHierCellInst>> e : nonLeafInstsByType.entrySet()) {
                    Collection<EDIFCellInst> children = e.getKey().getCellInsts();
                    if (children.isEmpty()) {
                        continue;
                    }
                    for (EDIFHierCellInst parentInst : e.getValue()) {
                        if (isInScope(parentInst, base, atRoot)) {
                            for (EDIFCellInst child : children) {
                                out.accept(parentInst.getChild(child));
                            }
                        }
                    }
                }
                return;
            }
            if (pat.isLiteral()) {
                String lit = pat.getLiteral();
                if (nonLeafInstsByType.size() <= LINEAR_OWNER_THRESHOLD) {
                    for (EDIFCell parentType : nonLeafInstsByType.keySet()) {
                        emitCellsForParentType(parentType, lit, base, atRoot, out);
                    }
                    return;
                }
                Object owners = getChildNameIndex().get(lit);
                if (owners != null) {
                    emitCellsForName(lit, owners, base, atRoot, out);
                }
                return;
            }
            String prefix = pat.getLiteralPrefix();
            if (!prefix.isEmpty()) {
                Map<String, Object> idx = getChildNameIndex();
                String[] sorted = getSortedChildNames();
                for (int i = lowerBound(sorted, prefix); i < sorted.length && sorted[i].startsWith(prefix); i++) {
                    String name = sorted[i];
                    if (pat.matches(name)) {
                        emitCellsForName(name, idx.get(name), base, atRoot, out);
                    }
                }
                return;
            }
            for (Map.Entry<String, Object> e : getChildNameIndex().entrySet()) {
                if (pat.matches(e.getKey())) {
                    emitCellsForName(e.getKey(), e.getValue(), base, atRoot, out);
                }
            }
        }

        void collectCells(EDIFHierCellInst base, List<WildcardPattern> patterns, Consumer<EDIFHierCellInst> out) {
            if (patterns.isEmpty()) {
                return;
            }
            boolean atRoot = base == null || base.isTopLevelInst();
            if (patterns.size() == 1) {
                collectCellsSingle(base, atRoot, patterns.get(0), out);
                return;
            }
            for (WildcardPattern pat : patterns) {
                if (pat.matchesAll()) {
                    collectCellsSingle(base, atRoot, pat, out);
                    return;
                }
            }
            Set<EDIFHierCellInst> seen = new HashSet<>();
            Consumer<EDIFHierCellInst> dedup = c -> {
                if (seen.add(c)) {
                    out.accept(c);
                }
            };
            for (WildcardPattern pat : patterns) {
                collectCellsSingle(base, atRoot, pat, dedup);
            }
        }

        private void emitNetsForOwnerType(EDIFCell ownerType, String netName,
                                          EDIFHierCellInst base, boolean atRoot,
                                          Consumer<EDIFHierNet> out) {
            EDIFNet net = ownerType.getNet(netName);
            if (net == null) {
                return;
            }
            List<EDIFHierCellInst> insts = nonLeafInstsByType.get(ownerType);
            if (insts == null) {
                return;
            }
            for (EDIFHierCellInst ownerInst : insts) {
                if (isInScope(ownerInst, base, atRoot)) {
                    out.accept(new EDIFHierNet(ownerInst, net));
                }
            }
        }

        @SuppressWarnings("unchecked")
        private void emitNetsForName(String netName, Object owners,
                                     EDIFHierCellInst base, boolean atRoot,
                                     Consumer<EDIFHierNet> out) {
            if (owners instanceof EDIFCell) {
                emitNetsForOwnerType((EDIFCell) owners, netName, base, atRoot, out);
            } else if (owners != null) {
                for (EDIFCell ownerType : (List<EDIFCell>) owners) {
                    emitNetsForOwnerType(ownerType, netName, base, atRoot, out);
                }
            }
        }

        private void collectNetsSingle(EDIFHierCellInst base, boolean atRoot,
                                       WildcardPattern pat, Consumer<EDIFHierNet> out) {
            if (pat.matchesAll()) {
                for (Map.Entry<EDIFCell, List<EDIFHierCellInst>> e : nonLeafInstsByType.entrySet()) {
                    Collection<EDIFNet> nets = e.getKey().getNets();
                    if (nets.isEmpty()) {
                        continue;
                    }
                    for (EDIFHierCellInst ownerInst : e.getValue()) {
                        if (isInScope(ownerInst, base, atRoot)) {
                            for (EDIFNet net : nets) {
                                out.accept(new EDIFHierNet(ownerInst, net));
                            }
                        }
                    }
                }
                return;
            }
            if (pat.isLiteral()) {
                String lit = pat.getLiteral();
                if (nonLeafInstsByType.size() <= LINEAR_OWNER_THRESHOLD) {
                    for (EDIFCell ownerType : nonLeafInstsByType.keySet()) {
                        emitNetsForOwnerType(ownerType, lit, base, atRoot, out);
                    }
                    return;
                }
                Object owners = getNetNameIndex().get(lit);
                if (owners != null) {
                    emitNetsForName(lit, owners, base, atRoot, out);
                }
                return;
            }
            String prefix = pat.getLiteralPrefix();
            if (!prefix.isEmpty()) {
                Map<String, Object> idx = getNetNameIndex();
                String[] sorted = getSortedNetNames();
                for (int i = lowerBound(sorted, prefix); i < sorted.length && sorted[i].startsWith(prefix); i++) {
                    String name = sorted[i];
                    if (pat.matches(name)) {
                        emitNetsForName(name, idx.get(name), base, atRoot, out);
                    }
                }
                return;
            }
            for (Map.Entry<String, Object> e : getNetNameIndex().entrySet()) {
                if (pat.matches(e.getKey())) {
                    emitNetsForName(e.getKey(), e.getValue(), base, atRoot, out);
                }
            }
        }

        void collectNets(EDIFHierCellInst base, List<WildcardPattern> patterns, Consumer<EDIFHierNet> out) {
            if (patterns.isEmpty()) {
                return;
            }
            boolean atRoot = base == null || base.isTopLevelInst();
            if (patterns.size() == 1) {
                collectNetsSingle(base, atRoot, patterns.get(0), out);
                return;
            }
            for (WildcardPattern pat : patterns) {
                if (pat.matchesAll()) {
                    collectNetsSingle(base, atRoot, pat, out);
                    return;
                }
            }
            Set<EDIFHierNet> seen = new HashSet<>();
            Consumer<EDIFHierNet> dedup = n -> {
                if (seen.add(n)) {
                    out.accept(n);
                }
            };
            for (WildcardPattern pat : patterns) {
                collectNetsSingle(base, atRoot, pat, dedup);
            }
        }

        void forEachNonLeafInstUnder(EDIFHierCellInst base, Consumer<EDIFHierCellInst> out) {
            boolean atRoot = base == null || base.isTopLevelInst();
            for (List<EDIFHierCellInst> insts : nonLeafInstsByType.values()) {
                for (EDIFHierCellInst inst : insts) {
                    if (isInScope(inst, base, atRoot)) {
                        out.accept(inst);
                    }
                }
            }
        }
    }

    public RegularEdifCellLookup(EDIFNetlist netlist) {
        this.netlist = netlist;
    }

    /** Drops any cached slashed-net/child lists and hierarchical name indexes (e.g. after a netlist edit). */
    public void clearSlashedNetsCache() {
        synchronized (slashedNetsLock) {
            slashedNetsCache = null;
            slashedChildrenCache = null;
        }
        clearHierIndex();
    }

    private void clearHierIndex() {
        synchronized (hierIndexLock) {
            hierIndex = null;
        }
    }

    /**
     * @return The per-parse {@link HierIndex} when caching is enabled on this exact lookup class, or {@code null}
     *         otherwise (so subclasses with rewritten names or uncached lookups fall back to live traversal).
     */
    HierIndex getHierIndexOrNull() {
        if (!isCacheAllCellInsts() || !isChildLookupByOriginalName()) {
            return null;
        }
        HierIndex idx = hierIndex;
        if (idx == null) {
            synchronized (hierIndexLock) {
                idx = hierIndex;
                if (idx == null) {
                    idx = new HierIndex(netlist);
                    hierIndex = idx;
                }
            }
        }
        return idx;
    }

    @Override
    public void collectHierCellInstsByLocalWildcard(EDIFHierCellInst base, List<WildcardPattern> patterns,
                                                    Consumer<EDIFHierCellInst> out) {
        HierIndex idx = getHierIndexOrNull();
        if (idx != null) {
            idx.collectCells(base, patterns, out);
            return;
        }
        super.collectHierCellInstsByLocalWildcard(base, patterns, out);
    }

    @Override
    public void clearAllCellInstsCache() {
        super.clearAllCellInstsCache();
        clearSlashedNetsCache();
        clearHierIndex();
    }

    @Override
    public void setCacheAllCellInsts(boolean cache) {
        super.setCacheAllCellInsts(cache);
        clearSlashedNetsCache();
        clearHierIndex();
    }

    @Override
    public EDIFNetlist getNetlist() {
        return netlist;
    }

    @Override
    public EDIFHierCellInst getParent(EDIFHierCellInst cell) {
        if (cell == null || cell.isTopLevelInst()) {
            return null;
        }
        return cell.getParent();
    }

    /**
     * @return The nets of {@code cell} whose local name contains {@code '/'} (as in flattened netlists), cached per
     *         {@link EDIFCell} while {@link #isCacheAllCellInsts()} is enabled. Empty list for purely hierarchical
     *         cells.
     */
    List<EDIFNet> getSlashedNets(EDIFCell cell) {
        if (!isCacheAllCellInsts()) {
            return scanSlashedNets(cell);
        }
        synchronized (slashedNetsLock) {
            if (slashedNetsCache == null) {
                slashedNetsCache = new IdentityHashMap<>();
            }
            List<EDIFNet> list = slashedNetsCache.get(cell);
            if (list == null) {
                list = scanSlashedNets(cell);
                slashedNetsCache.put(cell, list);
            }
            return list;
        }
    }

    private static List<EDIFNet> scanSlashedNets(EDIFCell cell) {
        List<EDIFNet> found = null;
        for (EDIFNet n : cell.getNets()) {
            if (n.getName().indexOf('/') >= 0) {
                if (found == null) found = new ArrayList<>();
                found.add(n);
            }
        }
        return found == null ? Collections.emptyList() : Collections.unmodifiableList(found);
    }

    @Override
    protected List<? extends EDIFHierCellInst> getSlashedChildrenOf(EDIFHierCellInst cell) {
        List<EDIFCellInst> insts = getSlashedChildInsts(cell.getCellType());
        if (insts.isEmpty()) {
            return Collections.emptyList();
        }
        List<EDIFHierCellInst> out = new ArrayList<>(insts.size());
        for (EDIFCellInst ci : insts) {
            out.add(cell.getChild(ci));
        }
        return out;
    }

    private List<EDIFCellInst> getSlashedChildInsts(EDIFCell cell) {
        if (!isCacheAllCellInsts()) {
            return scanSlashedChildInsts(cell);
        }
        synchronized (slashedNetsLock) {
            if (slashedChildrenCache == null) {
                slashedChildrenCache = new IdentityHashMap<>();
            }
            List<EDIFCellInst> list = slashedChildrenCache.get(cell);
            if (list == null) {
                list = scanSlashedChildInsts(cell);
                slashedChildrenCache.put(cell, list);
            }
            return list;
        }
    }

    private static List<EDIFCellInst> scanSlashedChildInsts(EDIFCell cell) {
        List<EDIFCellInst> found = null;
        for (EDIFCellInst ci : cell.getCellInsts()) {
            if (ci.getName().indexOf('/') >= 0) {
                if (found == null) found = new ArrayList<>();
                found.add(ci);
            }
        }
        return found == null ? Collections.emptyList() : Collections.unmodifiableList(found);
    }

    @Override
    public Stream<? extends EDIFHierCellInst> getChildrenOf(EDIFHierCellInst f) {
        return f.getCellType().getCellInsts().stream().map(f::getChild);
    }

    /**
     * True for this class itself: its children are looked up by instance name, the relative original name. A
     * subclass that changes getChild or getRelativeOriginalName gets the generic lookup unless it overrides this.
     */
    @Override
    protected boolean isChildLookupByOriginalName() {
        return getClass() == RegularEdifCellLookup.class;
    }

    @Override
    protected Stream<? extends EDIFHierCellInst> getChildrenWithName(EDIFHierCellInst cell, String part,
                                                                     BiPredicate<String, EDIFHierCellInst> filter,
                                                                     WildcardPattern pattern) {
        if (getClass() != RegularEdifCellLookup.class) {
            return super.getChildrenWithName(cell, part, filter, pattern);
        }
        // Match the instance names (the relative original names) first, build hierarchical instances of the
        // matches only
        return cell.getCellType().getCellInsts().stream().filter(ci -> pattern.matches(ci.getName())).map(cell::getChild);
    }

    @Override
    public EDIFHierCellInst getChild(EDIFHierCellInst cell, String name) {
        EDIFCellInst child = cell.getCellType().getCellInst(name);
        if (child==null) {
            return null;
        }
        return cell.getChild(child);
    }

    @Override
    public EDIFHierCellInst toEdifHierCellInst(EDIFHierCellInst cell) {
        return cell;
    }


    @Override
    public EDIFHierCellInst getRoot() {
        return netlist.getTopHierCellInst();
    }

    @Override
    public String getAbsoluteFinalName(EDIFHierCellInst current) {
        return current.getFullHierarchicalInstName();
    }

    @Override
    public String getRelativeFinalName(EDIFHierCellInst current) {
        return current.getInst().getName();
    }

    @Override
    public String getAbsoluteOriginalName(EDIFHierCellInst current) {
        return current.getFullHierarchicalInstName();
    }

    @Override
    public String getRelativeOriginalName(EDIFHierCellInst current) {
        return current.getInst().getName();
    }

    @Override
    public String getCellType(EDIFHierCellInst current) {
        EDIFPropertyValue prop = current.getCellType().getProperty("ORIG_REF_NAME");
        if (prop != null) {
            return prop.getValue();
        }
        return current.getCellType().getName();
    }

    @Override
    public Class<EDIFHierCellInst> getCellClass() {
        return EDIFHierCellInst.class;
    }

    @Override
    public EDIFHierCellInst getInstFromOriginalName(String cellName) {
        return netlist.getHierCellInstFromName(cellName);
    }

    @Override
    public EDIFHierCellInst getInstFromFinalName(String s) {
        return netlist.getHierCellInstFromName(s);
    }
}
