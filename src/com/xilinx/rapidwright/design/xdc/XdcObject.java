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
package com.xilinx.rapidwright.design.xdc;

import java.util.List;

import com.xilinx.rapidwright.edif.EDIFCellInst;
import com.xilinx.rapidwright.edif.EDIFHierCellInst;
import com.xilinx.rapidwright.edif.EDIFHierNet;
import com.xilinx.rapidwright.edif.EDIFHierPortInst;
import com.xilinx.rapidwright.edif.EDIFNet;
import com.xilinx.rapidwright.edif.EDIFPort;
import com.xilinx.rapidwright.edif.EDIFPortInst;

/**
 * A design object that an object query of a constraint (get_cells, get_pins, get_ports, get_nets or get_clocks)
 * returns, see {@link XdcInterpreter}.
 * <p>
 * Clocks are not resolved when constraints are read, as auto-derived clocks only exist once the clock network is
 * traced: a {@link Kind#CLOCK} object is a query (a name pattern, or the clocks of other objects), to be resolved
 * against the clocks defined before it (see {@link #getQueryIndex()}), as Vivado does.
 */
public final class XdcObject {

    /** Kind of design object */
    public enum Kind {
        /** A cell instance (leaf or hierarchical) */
        CELL,
        /** A pin of a cell instance */
        PIN,
        /** A top-level port */
        PORT,
        /** A net */
        NET,
        /** A clock query */
        CLOCK
    }

    private final Kind kind;
    private String name;
    /** The instance the object is in; null for a port, a clock or an object known by name only */
    final Scope scope;
    /** The cell, or the cell of the pin */
    final EDIFCellInst inst;
    final EDIFNet net;
    /** The port, or that of the pin, and the name of the pin (a bit of it) */
    final EDIFPort port;
    final String pinName;
    /** The hierarchical cell, pin or net, once asked for; what a clock query asks for */
    private Object hier;

    /** What a clock query asks for */
    private static final class Clocks {
        boolean includeGenerated;
        List<XdcObject> of;
        int queryIndex;
        /** Null if the name of the query is that of the clock it asks for, or if it asks for no clock by name (one for
         * the clocks of objects, or a regular expression that is not valid) */
        NamePattern pattern;
        boolean isName;
    }

    private XdcObject(Kind kind, String name, Scope scope, EDIFCellInst inst, EDIFNet net, EDIFPort port,
                      String pinName, Object hier) {
        this.kind = kind;
        this.name = name;
        this.scope = scope;
        this.inst = inst;
        this.net = net;
        this.port = port;
        this.pinName = pinName;
        this.hier = hier;
    }

    public static XdcObject ofCell(EDIFHierCellInst cell) {
        return new XdcObject(Kind.CELL, null, Scope.of(cell.getParent()), cell.getInst(), null, null, null, cell);
    }

    public static XdcObject ofPin(EDIFHierPortInst pin) {
        EDIFPortInst p = pin.getPortInst();
        return new XdcObject(Kind.PIN, p.getCellInst() == null ? pin.toString() : null,
                Scope.of(pin.getHierarchicalInst()), p.getCellInst(), null, p.getPort(), p.getName(), pin);
    }

    static XdcObject ofNet(EDIFHierNet net) {
        return new XdcObject(Kind.NET, null, Scope.of(net.getHierarchicalInst()), null, net.getNet(), null, null, net);
    }

    static XdcObject cell(Scope scope, EDIFCellInst inst) {
        return new XdcObject(Kind.CELL, null, scope, inst, null, null, null, null);
    }

    static XdcObject pin(Scope scope, EDIFCellInst inst, EDIFPort port, String pinName) {
        return new XdcObject(Kind.PIN, null, scope, inst, null, port, pinName, null);
    }

    static XdcObject net(Scope scope, EDIFNet net) {
        return new XdcObject(Kind.NET, null, scope, null, net, null, null, null);
    }

    static XdcObject port(String name, EDIFPort port) {
        return new XdcObject(Kind.PORT, name, null, null, null, port, null, null);
    }

    /** An object known by name only (not in a netlist) */
    public static XdcObject ofName(Kind kind, String name) {
        return new XdcObject(kind, name, null, null, null, null, null, null);
    }

    /**
     * The clocks whose names match a pattern.
     * @param index The index of the command of the query.
     */
    public static XdcObject ofClocks(String pattern, int index) {
        return ofClocks(pattern, false, false, false, index);
    }

    static XdcObject ofClocks(String pattern, boolean regexp, boolean nocase, boolean includeGenerated, int index) {
        Clocks c = new Clocks();
        c.isName = !regexp && pattern.indexOf('*') < 0 && pattern.indexOf('?') < 0;
        if (!c.isName) c.pattern = regexp ? NamePattern.regexp(pattern, nocase) : NamePattern.glob(pattern);
        c.includeGenerated = includeGenerated;
        c.queryIndex = index;
        return new XdcObject(Kind.CLOCK, pattern, null, null, null, null, null, c);
    }

    static XdcObject ofClocksOf(List<XdcObject> objects, boolean includeGenerated, int index) {
        Clocks c = new Clocks();
        c.of = objects;
        c.includeGenerated = includeGenerated;
        c.queryIndex = index;
        return new XdcObject(Kind.CLOCK, "-of_objects", null, null, null, null, null, c);
    }

    public Kind getKind() {
        return kind;
    }

    /** @return The full hierarchical name; the pattern of a clock query, "-of_objects" for the clocks of objects. */
    public String getName() {
        if (name == null) {
            name = scope.nameOf(kind == Kind.NET ? net.getName() : inst.getName());
            if (kind == Kind.PIN) name += "/" + pinName;
        }
        return name;
    }

    /** @return The cell instance, or null if this is not a cell or there is no netlist. */
    public EDIFHierCellInst getCell() {
        if (kind != Kind.CELL) return null;
        if (hier == null && scope != null) hier = scope.hier().getChild(inst);
        return (EDIFHierCellInst) hier;
    }

    /** @return The pin, or null if this is not a pin, there is no netlist or the netlist has no such port instance (a
     * pin that is not connected). */
    public EDIFHierPortInst getPin() {
        if (kind != Kind.PIN) return null;
        if (hier == null && scope != null) {
            EDIFPortInst p = inst.getPortInst(pinName);
            if (p != null) hier = new EDIFHierPortInst(scope.hier(), p);
        }
        return (EDIFHierPortInst) hier;
    }

    /** @return Whether {@link #getPin()} gives a pin, or this is not a pin or is known by name only. */
    public boolean isConnected() {
        return kind != Kind.PIN || inst == null || hier != null || inst.getPortInst(pinName) != null;
    }

    /** @return The net, or null if this is not a net or there is no netlist. */
    public EDIFHierNet getNet() {
        if (kind != Kind.NET) return null;
        if (hier == null && scope != null) hier = new EDIFHierNet(scope.hier(), net);
        return (EDIFHierNet) hier;
    }

    /** @return For a clock query: whether it asks for the clocks generated from the clocks it matches too. */
    public boolean isIncludeGenerated() {
        return ((Clocks) hier).includeGenerated;
    }

    /** @return For a clock query: the objects whose clocks it asks for, or null if it is a name pattern. */
    public List<XdcObject> getClockOf() {
        return ((Clocks) hier).of;
    }

    /** @return For a clock query: the index of its command, which only sees the clocks defined before it. */
    public int getQueryIndex() {
        return ((Clocks) hier).queryIndex;
    }

    /** @return Whether the pattern of a clock query matches the name of a clock. */
    public boolean matchesClockName(String clockName) {
        Clocks c = (Clocks) hier;
        if (c.isName) return name.equals(clockName);
        NamePattern p = c.pattern;
        if (p == null) return false;
        synchronized (p) {
            return p.matches(clockName);
        }
    }

    @Override
    public String toString() {
        return kind + ":" + getName();
    }
}
