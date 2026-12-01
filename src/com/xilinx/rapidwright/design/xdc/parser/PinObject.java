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
import java.util.List;
import java.util.Objects;
import java.util.stream.Stream;

import com.xilinx.rapidwright.design.xdc.UnsupportedConstraintElement;
import com.xilinx.rapidwright.design.xdc.UnsupportedConstraintElement.DesignObjectQueryElement;
import com.xilinx.rapidwright.design.xdc.UnsupportedConstraintElement.DesignObjectQueryElement.QueryItem;
import com.xilinx.rapidwright.design.xdc.UnsupportedConstraintElement.DesignObjectQueryElement.QueryKind;
import com.xilinx.rapidwright.edif.EDIFHierCellInst;
import com.xilinx.rapidwright.edif.EDIFHierPortInst;
import com.xilinx.rapidwright.edif.EDIFPort;
import com.xilinx.rapidwright.edif.EDIFTools;

/**
 * Tcl representation of a list of resolved cell pins ({@link Pin}), covering both instantiated
 * {@link EDIFHierPortInst}s and unconnected pins defined on a cell type's {@link EDIFPort}s without mutating the
 * netlist.
 *
 * @param <T> the cell representation
 */
public class PinObject<T> extends DesignObject<T> {

    /**
     * Immutable representation of a resolved cell pin, either backed by an instantiated {@link EDIFHierPortInst} or
     * by a cell instance and {@link EDIFPort} bit definition (when unconnected/uninstantiated).
     */
    public static final class Pin {
        private final EDIFHierCellInst cellInst;
        private final EDIFPort port;
        private final String pinName;
        private final EDIFHierPortInst portInst;

        private Pin(EDIFHierCellInst cellInst, EDIFPort port, String pinName, EDIFHierPortInst portInst) {
            this.cellInst = cellInst;
            this.port = Objects.requireNonNull(port);
            this.pinName = Objects.requireNonNull(pinName);
            this.portInst = portInst;
        }

        public static Pin of(EDIFHierPortInst portInst) {
            Objects.requireNonNull(portInst);
            EDIFHierCellInst cellInst = portInst.getPortInst().getCellInst() != null
                    ? portInst.getFullHierarchicalInst()
                    : null;
            return new Pin(cellInst, portInst.getPortInst().getPort(), portInst.getPortInst().getName(), portInst);
        }

        public static Pin unconnected(EDIFHierCellInst cellInst, EDIFPort port, String pinName) {
            Objects.requireNonNull(cellInst);
            return new Pin(cellInst, port, pinName, null);
        }

        /** @return The cell instance owning this pin, or {@code null} for top-level internal ports. */
        public EDIFHierCellInst getCellInst() {
            return cellInst;
        }

        /** @return The {@link EDIFPort} definition of this pin. */
        public EDIFPort getPort() {
            return port;
        }

        /** @return Local pin name on the cell (e.g. {@code "C"} or {@code "A[0]"}). */
        public String getPinName() {
            return pinName;
        }

        /** @return Backing {@link EDIFHierPortInst} if instantiated in the netlist, or {@code null} if unconnected. */
        public EDIFHierPortInst getPortInst() {
            return portInst;
        }

        /** @return Full hierarchical name of the owning cell instance, or empty string if none. */
        public String getFullCellName() {
            if (cellInst != null) {
                return cellInst.getFullHierarchicalInstName();
            }
            return portInst != null ? portInst.getFullHierarchicalInstName() : "";
        }

        /** @return Full hierarchical pin name (e.g. {@code "u_sub/ff_0/D"}). */
        public String getFullName() {
            if (portInst != null) {
                return portInst.toString();
            }
            String cellFull = cellInst.getFullHierarchicalInstName();
            return cellFull.isEmpty() ? pinName : cellFull + EDIFTools.EDIF_HIER_SEP + pinName;
        }

        public boolean isLeaf() {
            return cellInst != null && !cellInst.isTopLevelInst() && cellInst.getCellType().isLeafCellOrBlackBox();
        }

        public boolean isConnected() {
            if (portInst != null && portInst.getNet() != null) {
                return true;
            }
            if (cellInst != null && !cellInst.isTopLevelInst() && !cellInst.getCellType().isLeafCellOrBlackBox()) {
                return cellInst.getCellType().getInternalNet(pinName) != null;
            }
            return false;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof Pin)) return false;
            Pin other = (Pin) o;
            if (cellInst != null || other.cellInst != null) {
                return Objects.equals(cellInst, other.cellInst) && Objects.equals(pinName, other.pinName);
            }
            return Objects.equals(portInst, other.portInst);
        }

        @Override
        public int hashCode() {
            return cellInst != null ? Objects.hash(cellInst, pinName) : Objects.hash(portInst);
        }

        @Override
        public String toString() {
            return getFullName();
        }
    }

    private final List<Pin> pins;
    private final String scope;

    public PinObject(List<Pin> pins) {
        this(pins, null);
    }

    public PinObject(List<Pin> pins, EdifCellLookup<? super T> cellLookup) {
        this.pins = pins;
        this.scope = cellLookup != null ? cellLookup.getCurrentInstanceFinalName() : "";
    }

    public List<Pin> getPins() {
        return pins;
    }

    private String effectiveScope(String activeScope) {
        return activeScope != null ? activeScope : scope;
    }

    @Override
    public String toXdc() {
        return toXdc(scope);
    }

    @Override
    public String toXdc(String activeScope) {
        String effective = effectiveScope(activeScope);
        return UnsupportedConstraintElement.toXdc(toUnsupportedConstraintElement(effective), effective);
    }

    @Override
    public Stream<UnsupportedConstraintElement> toUnsupportedConstraintElement() {
        return toUnsupportedConstraintElement(scope);
    }

    @Override
    public Stream<UnsupportedConstraintElement> toUnsupportedConstraintElement(String activeScope) {
        String effective = effectiveScope(activeScope);
        List<QueryItem> items = new ArrayList<>(pins.size());
        for (Pin pin : pins) {
            String cellName = pin.getFullCellName();
            if (!cellName.isEmpty()) {
                items.add(QueryItem.forPin(cellName, pin.getPinName()));
            } else {
                items.add(QueryItem.forTopPin(pin.getFullName()));
            }
        }
        return Stream.of(new DesignObjectQueryElement(QueryKind.PIN, items, effective));
    }

    @Override
    public String toString() {
        return pins.toString();
    }
}
