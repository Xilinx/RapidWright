/*
 *
 * Copyright (c) 2017-2022, Xilinx, Inc.
 * Copyright (c) 2022-2023, Advanced Micro Devices, Inc.
 * All rights reserved.
 *
 * Author: Chris Lavin, Xilinx Research Labs.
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

package com.xilinx.rapidwright.edif;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Queue;
import java.util.Set;

import org.jetbrains.annotations.NotNull;

/**
 * Combines an {@link EDIFNet} with a full hierarchical
 * instance name to uniquely identify a net in a netlist.
 *
 * Created on: Sep 13, 2017
 */
public class EDIFHierNet implements Comparable<EDIFHierNet> {

    @NotNull
    private final EDIFHierCellInst hierarchicalInst;
    @NotNull
    private final EDIFNet net;

    /**
     * Constructor
     * @param hierarchicalInst Parent instance cell that contains this net
     * @param net The actual net object
     */
    public EDIFHierNet(@NotNull EDIFHierCellInst hierarchicalInst, @NotNull EDIFNet net) {
        this.hierarchicalInst = Objects.requireNonNull(hierarchicalInst);
        this.net = Objects.requireNonNull(net);
    }

    /**
     * @return the hierarchicalInstName
     */
    public String getHierarchicalInstName() {
        return hierarchicalInst.getFullHierarchicalInstName();
    }

    /**
     * @return the net
     */
    public EDIFNet getNet() {
        return net;
    }

    /**
     * Given a port on the net, gives the full hierarchical name of the instance
     * attached to the port.
     * @param port The reference port of the instance.
     * @return Full hierarchical name of the instance attached to the port.
     */
    public String getHierarchicalInstName(EDIFPortInst port) {
        StringBuilder sb = new StringBuilder();
        if (hierarchicalInst.enterHierarchicalName(sb)) {
            sb.append(EDIFTools.EDIF_HIER_SEP);
        }
        sb.append(port.getCellInst().getName());
        return sb.toString();
    }

    public String getHierarchicalNetName() {
        StringBuilder sb = new StringBuilder();
        if (hierarchicalInst.enterHierarchicalName(sb)) {
            sb.append(EDIFTools.EDIF_HIER_SEP);
        }
        sb.append(net.getName());
        return sb.toString();
    }

    /**
     * Gets the parent cell instance where this net is defined.
     * @return The parent cell instance of this net.
     */
    public EDIFCellInst getParentInst() {
        return hierarchicalInst.getInst();
    }

    /* (non-Javadoc)
     * @see java.lang.Object#hashCode()
     */
    @Override
    public int hashCode() {
        final int prime = 31;
        int result = 1;
        //TODO does it make sense for hierarchicalInst or net to be null?
        result = prime * result + ((hierarchicalInst == null) ? 0 : hierarchicalInst.hashCode());
        result = prime * result + ((net == null) ? 0 : net.hashCode());
        return result;
    }

    /* (non-Javadoc)
     * @see java.lang.Object#equals(java.lang.Object)
     */
    @Override
    public boolean equals(Object obj) {
        if (this == obj)
            return true;
        if (obj == null)
            return false;
        if (getClass() != obj.getClass())
            return false;
        EDIFHierNet other = (EDIFHierNet) obj;
        if (hierarchicalInst == null) {
            if (other.hierarchicalInst != null)
                return false;
        } else if (!hierarchicalInst.equals(other.hierarchicalInst))
            return false;
        if (net == null) {
            if (other.net != null)
                return false;
        } else if (!net.equals(other.net))
            return false;
        return true;
    }

    /* (non-Javadoc)
     * @see java.lang.Object#toString()
     */
    @Override
    public String toString() {
        return getHierarchicalNetName();
    }


    public EDIFHierCellInst getHierarchicalInst() {
        return hierarchicalInst;
    }

    /**
     * Gets the sorted ArrayList of EDIFHierPortInsts on this net as a collection.
     * @return The collection of EDIFPortInsts on this net.
     */
    public Collection<EDIFHierPortInst> getPortInsts() {
        Collection<EDIFPortInst> portInsts = net.getPortInsts();
        Collection<EDIFHierPortInst> hierPortInsts = new ArrayList<>(portInsts.size());
        for (EDIFPortInst portInst : portInsts) {
            hierPortInsts.add(new EDIFHierPortInst(hierarchicalInst, portInst));
        }
        return hierPortInsts;
    }

    /**
     * This returns all sources on the net, either output ports of the
     * cell instances in the cell or the top level input ports.
     * @return A list of EDIFHierPortInst sources.
     */
    public List<EDIFHierPortInst> getSourcePortInsts(boolean includeTopLevelPorts) {
        List<EDIFPortInst> portInsts = net.getSourcePortInsts(includeTopLevelPorts);
        List<EDIFHierPortInst> hierPortInsts = new ArrayList<>(portInsts.size());
        for (EDIFPortInst portInst : portInsts) {
            hierPortInsts.add(new EDIFHierPortInst(hierarchicalInst, portInst));
        }
        return hierPortInsts;
    }

    /**
     * Gets all connected leaf port instances (inputs and outputs, but not inouts) on this
     * hierarchical net and its aliases.
     * @return The list of all leaf cell port instances connected to this hierarchical net and its
     * aliases.
     */
    public List<EDIFHierPortInst> getLeafHierPortInsts() {
        return getLeafHierPortInsts(true);
    }

    /**
     * Gets all connected leaf port instances (inputs, and optionally outputs, but not inouts) on this
     * hierarchical net and its aliases.
     * @param includeSourcePins A flag to include source pins in the result.  Setting this to false
     * only returns the sinks.
     * @return The list of all leaf cell port instances connected to this hierarchical net and its
     * aliases.
     */
    public List<EDIFHierPortInst> getLeafHierPortInsts(boolean includeSourcePins) {
        return getLeafHierPortInsts(includeSourcePins, true);
    }


    /**
     * Gets all connected leaf port instances (inputs, and/or outputs, but not inouts) on this
     * hierarchical net and its aliases. Setting includeSourcePins and includeSinkPins to false
     * will return an empty list.
     * @param includeSourcePins A flag to include source pins in the result.
     * @param includeSinkPins A flag to include sink pins in the result.
     * @return The list of all leaf cell port instances connected to this hierarchical net and its
     * aliases.
     */
    public List<EDIFHierPortInst> getLeafHierPortInsts(boolean includeSourcePins, boolean includeSinkPins) {
        return getLeafHierPortInsts(includeSourcePins, includeSinkPins, new HashSet<>());
    }

    /**
     * Gets all connected leaf port instances (inputs, and optionally outputs, but not inouts) on this
     * hierarchical net and its aliases.
     * @param includeSourcePins A flag to include source pins in the result.
     * @param visited An initial set of EDIFHierNet-s that have already been visited and will not
     * be visited again. Pre-populating this set can be useful for blocking traversal.
     * @return The list of all leaf cell port instances connected to this hierarchical net and its
     * aliases.
     */
    public List<EDIFHierPortInst> getLeafHierPortInsts(boolean includeSourcePins, Set<EDIFHierNet> visited) {
        return getLeafHierPortInsts(includeSourcePins, true, visited);
    }

    /**
     * Gets all connected leaf port instances (inputs, and/or outputs, but not inouts) on this
     * hierarchical net and its aliases. Setting includeSourcePins and includeSinkPins to false
     * will return an empty list.
     * @param includeSourcePins A flag to include source pins in the result.
     * @param includeSinkPins A flag to include sink pins in the result.
     * @param includeTopLevelPins A flag to include top-level pins in the result.
     * @return The list of all leaf cell port instances connected to this hierarchical net and its
     * aliases.
     */
    public List<EDIFHierPortInst> getLeafHierPortInsts(boolean includeSourcePins, boolean includeSinkPins, boolean includeTopLevelPins) {
        return getLeafHierPortInsts(includeSourcePins, includeSinkPins, includeTopLevelPins, new HashSet<>());
    }

    /**
     * Gets all connected leaf port instances (inputs, and/or outputs, but not inouts) on this
     * hierarchical net and its aliases. Setting includeSourcePins and includeSinkPins to false
     * will return an empty list.
     * @param includeSourcePins A flag to include source pins in the result.
     * @param includeSinkPins A flag to include sink pins in the result.
     * @param visited An initial set of EDIFHierNet-s that have already been visited and will not
     * be visited again. Pre-populating this set can be useful for blocking traversal.
     * @return The list of all leaf cell port instances connected to this hierarchical net and its
     * aliases.
     */
    public List<EDIFHierPortInst> getLeafHierPortInsts(boolean includeSourcePins, boolean includeSinkPins, Set<EDIFHierNet> visited) {
        return getLeafHierPortInsts(includeSourcePins, includeSinkPins, false, visited);
    }

    /**
     * Gets all connected leaf port instances (inputs, and/or outputs, but not inouts) on this
     * hierarchical net and its aliases. Setting includeSourcePins and includeSinkPins to false
     * will return an empty list.
     * @param includeSourcePins A flag to include source pins in the result.
     * @param includeSinkPins A flag to include sink pins in the result.
     * @param includeTopLevelPins A flag to include top-level pins in the result.
     * @param visited An initial set of EDIFHierNet-s that have already been visited and will not
     * be visited again. Pre-populating this set can be useful for blocking traversal.
     * @return The list of all leaf cell port instances connected to this hierarchical net and its
     * aliases.
     */
    public List<EDIFHierPortInst> getLeafHierPortInsts(boolean includeSourcePins, boolean includeSinkPins, boolean includeTopLevelPins, Set<EDIFHierNet> visited) {
        return getLeafHierPortInsts(includeSourcePins, includeSinkPins, includeTopLevelPins, visited, true, false);
    }

    /**
     * Gets all connected leaf port instances on this hierarchical net and its aliases. Setting
     * {@code includeSourcePins}, {@code includeSinkPins}, and {@code includeInoutPins} to false will return an empty
     * list.
     *
     * @param includeSourcePins A flag to include source (output) pins in the result.
     * @param includeSinkPins A flag to include sink (input) pins in the result.
     * @param includeTopLevelPins A flag to include top-level pins in the result.
     * @param visited An initial set of EDIFHierNet-s that have already been visited and will not be visited again.
     *        All visited alias nets are added to this set during traversal.
     * @param throwOnMultipleSources If true, throws a {@link RuntimeException} when multiple drivers are encountered.
     * @param includeInoutPins A flag to include bidirectional (inout) leaf pins (and top-level inout pins when
     *        {@code includeTopLevelPins} is true).
     * @return The list of matching leaf cell port instances connected to this hierarchical net and its aliases.
     */
    public List<EDIFHierPortInst> getLeafHierPortInsts(boolean includeSourcePins, boolean includeSinkPins,
                                                       boolean includeTopLevelPins, Set<EDIFHierNet> visited,
                                                       boolean throwOnMultipleSources, boolean includeInoutPins) {
        if (!includeSourcePins && !includeSinkPins && !includeInoutPins) {
            return Collections.emptyList();
        }

        List<EDIFHierPortInst> leafCellPins = new ArrayList<>();
        Queue<EDIFHierNet> queue = new ArrayDeque<>();
        queue.add(this);

        EDIFHierNet parentNet = null;
        while (!queue.isEmpty()) {
            EDIFHierNet net = queue.poll();
            if (!visited.add(net)) {
                continue;
            }
            for (EDIFPortInst relP : net.getNet().getPortInsts()) {
                EDIFHierPortInst p = new EDIFHierPortInst(net.getHierarchicalInst(), relP);

                boolean isCellPin = relP.getCellInst() != null && relP.getCellInst().getCellType().isLeafCellOrBlackBox();
                if (isCellPin) {
                    if ((includeSinkPins && p.isInput())
                            || (includeSourcePins && p.isOutput())
                            || (includeInoutPins && relP.getDirection() == EDIFDirection.INOUT)) {
                        leafCellPins.add(p);
                    }
                }

                if (throwOnMultipleSources) {
                    boolean isToplevelInput = p.getHierarchicalInst().isTopLevelInst() && relP.getCellInst() == null && p.isInput();
                    if (isToplevelInput || (isCellPin && p.isOutput())) {
                        if (parentNet != null) {
                            throw new RuntimeException("Multiple sources!");
                        }
                        parentNet = net;
                    }
                }

                if (p.getPortInst().getCellInst() == null) {
                    // Moving up in hierarchy
                    if (!p.getHierarchicalInst().isTopLevelInst()) {
                        final EDIFHierPortInst upPort = p.getPortInParent();
                        final EDIFHierNet upNet = (upPort != null) ? upPort.getHierarchicalNet() : null;
                        if (upNet != null) {
                            queue.add(upNet);
                        }
                    } else if (includeTopLevelPins && ((includeSinkPins && p.isOutput())
                            || (includeSourcePins && p.isInput())
                            || (includeInoutPins && relP.getDirection() == EDIFDirection.INOUT))) {
                        // Add top-level hierarchical port insts
                        leafCellPins.add(p);
                    }
                } else {
                    // Moving down in hierarchy
                    EDIFHierNet downNet = p.getInternalNet();
                    if (downNet != null) {
                        queue.add(downNet);
                    }
                }
            }
        }

        return leafCellPins;
    }

    /**
     * Gets the first leaf cell source port inst for this net, or null if none could
     * be found. If there are multiple sources, this method will return the first
     * arbitrarily chosen source encountered.
     * 
     * @return First source port instance for this net, or null if none exists.
     */
    public EDIFHierPortInst getLeafSourcePortInst() {
        List<EDIFHierPortInst> portInsts = getLeafHierPortInsts(true, false, false);
        return portInsts.size() > 0 ? portInsts.get(0) : null;
    }

    @Override
    public int compareTo(EDIFHierNet o) {
        return this.toString().compareTo(o.toString());
    }

    /**
     * Checks if the provided logical hierarchical net is an alias of this net. Two
     * logical hierarchical nets are aliases if they belong to the same physical
     * net. Doesn't use any cached information about the netlist so it will not
     * scale, but is always operating on the current state of the netlist
     * connectivity. See {@link EDIFNetlist#getParentNet(EDIFHierNet)} for scaling
     * queries of this kind.
     * 
     * @param possibleAlias The logical hierarchical net to check if this net is an
     *                      alias.
     * @return True if this net and the provided net are aliases (samephysical net).
     */
    public boolean isAlias(EDIFHierNet possibleAlias) {
        if (this.equals(possibleAlias))
            return true;

        Queue<EDIFHierNet> queue = new ArrayDeque<>();
        queue.add(possibleAlias);
        HashSet<EDIFHierNet> visited = new HashSet<>();

        while (!queue.isEmpty()) {
            EDIFHierNet net = queue.poll();
            if (!visited.add(net)) {
                continue;
            }
            for (EDIFPortInst relP : net.getNet().getPortInsts()) {
                EDIFHierPortInst p = new EDIFHierPortInst(net.getHierarchicalInst(), relP);
                if (p.getPortInst().getCellInst() == null) {
                    // Moving up in hierarchy
                    if (!p.getHierarchicalInst().isTopLevelInst()) {
                        final EDIFHierPortInst upPort = p.getPortInParent();
                        if (upPort != null && upPort.getNet() != null) {
                            EDIFHierNet alias = upPort.getHierarchicalNet();
                            if (this.equals(alias))
                                return true;
                            queue.add(alias);
                        }
                    }
                } else {
                    // Moving down in hierarchy
                    EDIFHierNet alias = p.getInternalNet();
                    if (alias == null) {
                        // Looks unconnected
                        continue;
                    }
                    if (this.equals(alias))
                        return true;
                    queue.add(alias);
                }
            }
        }
        return false;
    }
}
