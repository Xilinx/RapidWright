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

import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ForkJoinTask;
import java.util.concurrent.RecursiveAction;

import com.xilinx.rapidwright.design.xdc.XdcObject.Kind;
import com.xilinx.rapidwright.edif.EDIFCell;
import com.xilinx.rapidwright.edif.EDIFCellInst;
import com.xilinx.rapidwright.edif.EDIFLibrary;
import com.xilinx.rapidwright.edif.EDIFNet;
import com.xilinx.rapidwright.edif.EDIFNetlist;
import com.xilinx.rapidwright.edif.EDIFPort;
import com.xilinx.rapidwright.edif.EDIFPropertyObject;

/**
 * Finds the cells, pins and nets of a netlist by name. Names are indexed per cell type, not per instance: a pattern is
 * matched down the hierarchy (see {@link NamePattern}), and what a type is known not to have is not looked for again
 * in its other instances. The netlist must not change while an index of it is used.
 */
final class NetlistIndex {
    /** Fewer names than this are not worth a task */
    private static final int TASK = 1 << 14;

    final EDIFNetlist netlist;
    final Scope top;
    private final Map<EDIFCell, Type> types = new IdentityHashMap<>();
    /** The number of names read by searches before all are indexed, and how many are worth that (-1: not known yet) */
    private long read;
    private long enough = -1;

    /** What is indexed of a cell type */
    static final class Type {
        final int id;
        final EDIFCell cell;
        final boolean leaf;

        /** The instances in it, their types, and the character pairs of their names and of all those below them */
        private EDIFCellInst[] insts;
        private Type[] types;
        private long[] pairs;
        /** The pairs of all the instances below, once they are indexed ({@code folded}) */
        private long below;
        private boolean folded;
        /** Whether the name of an instance in it has a '/' (from a flattened hierarchy) */
        private boolean slash;

        /** The nets in it, the pairs of their names, and which of them have the property last looked for (as the bits
         * of a set) */
        private EDIFNet[] nets;
        private long[] netPairs;
        private long netsBelow;
        private boolean netsFolded;
        private long[] withProperty;
        /** Whether the name of a net in it has a '/': 1 or 0, or -1 if not known yet */
        private int netSlash = -1;

        /** The search that has been in it last, where the matches for that are, by the state from which it was
         * searched, for the other instances of the type, and what its filter gives for the cells of the type, plus 2 (0
         * if not known yet) */
        private Search search;
        private Hits[] hits;
        private int accepted;

        /**
         * Its ports, the bits of which are its pins: the number of the first pin of each (and of all pins), the name
         * of the bus each is, or is a bit of, or null, and the index of the first bit. A module may have a great many
         * pins, so that names are only made for those found.
         */
        private EDIFPort[] ports;
        private int[] firstPin;
        private String[] buses;
        private int[] left;
        private String[] pinNames;
        private Map<String, Integer> portOf;
        /** The character pairs of the names of the pins of each port, of all, and of all those below, once known */
        private long[] portPairs;
        private long pinPairs;
        private long pinsBelow;
        private boolean pinsFolded;

        private Type(int id, EDIFCell cell) {
            this.id = id;
            this.cell = cell;
            this.leaf = cell.isLeafCellOrBlackBox();
        }

        private void readPorts() {
            if (ports != null) return;
            EDIFPort[] all = cell.getPorts().toArray(new EDIFPort[0]);
            firstPin = new int[all.length + 1];
            buses = new String[all.length];
            left = new int[all.length];
            for (int q = 0; q < all.length; q++) {
                EDIFPort p = all[q];
                buses[q] = p.isBus() ? p.getBusName() : busOf(p.getName());
                left[q] = p.isBus() ? p.getLeft() : 0;
                firstPin[q + 1] = firstPin[q] + p.getWidth();
            }
            pinNames = new String[firstPin[all.length]];
            ports = all;
        }

        /** Reads the pairs of the names of the pins, without making the names. */
        private void readPinPairs() {
            readPorts();
            portPairs = new long[ports.length];
            for (int q = 0; q < ports.length; q++) {
                EDIFPort p = ports[q];
                portPairs[q] = p.isBus() ? NamePattern.pairsOfBus(buses[q]) : NamePattern.pairs(p.getName());
                pinPairs |= portPairs[q];
            }
        }

        /** @return The number of a pin, or -1. */
        private int pin(String name) {
            readPorts();
            if (portOf == null) {
                portOf = new HashMap<>(ports.length * 2);
                for (int q = 0; q < ports.length; q++) {
                    portOf.put(ports[q].isBus() ? buses[q] + "[" : ports[q].getName(), q);
                }
            }
            Integer q = portOf.get(name);
            if (q != null) return firstPin[q];
            int b = name.lastIndexOf('[') + 1;
            q = b == 0 || name.charAt(name.length() - 1) != ']' ? null : portOf.get(name.substring(0, b));
            for (int k = q == null ? ports.length : 0; k < ports.length; k++) {
                // (that port in most cases, but another may have other bits of the bus)
                int port = (q + k) % ports.length;
                if (!ports[port].isBus() || !buses[port].equals(buses[q])) continue;
                for (int i = firstPin[port]; i < firstPin[port + 1]; i++) {
                    if (isNumber(name, b, index(port, i))) return i;
                }
            }
            return -1;
        }

        /** Whether what a name has from a position on is a number and ']' */
        private static boolean isNumber(String name, int from, int number) {
            int i = name.length() - 2;
            do {
                if (i < from || name.charAt(i--) != '0' + number % 10) return false;
                number /= 10;
            } while (number > 0);
            return i == from - 1;
        }

        /** The index in its bus of a pin of a port */
        private int index(int port, int pin) {
            int bit = pin - firstPin[port];
            return ports[port].isLittleEndian() ? left[port] - bit : left[port] + bit;
        }

        private int portOf(int pin) {
            int q = Arrays.binarySearch(firstPin, pin);
            return q < 0 ? -q - 2 : q;
        }

        String pinName(int pin) {
            if (pinNames[pin] == null) {
                int q = portOf(pin);
                pinNames[pin] = ports[q].isBus() ? buses[q] + "[" + index(q, pin) + "]" : ports[q].getName();
            }
            return pinNames[pin];
        }

        EDIFPort port(int pin) {
            return ports[portOf(pin)];
        }

        /** @return The pins whose name, or the name of whose bus if it stands for its bits, a pattern matches. */
        private int[] pins(NamePattern p, int state, boolean ofBuses) {
            readPorts();
            long need = portPairs == null ? 0 : p.needed(state);
            boolean bits = p.mayEndWith(']');
            int[] match = new int[4];
            int n = 0;
            for (int q = 0; q < ports.length; q++) {
                if (need != 0 && (portPairs[q] & need) != need) continue;
                boolean isBus = ports[q].isBus();
                int s = isBus ? p.run(state, buses[q]) : p.run(state, ports[q].getName());
                boolean yes = (ofBuses || !isBus) && p.accepts(s)
                        || ofBuses && !isBus && buses[q] != null && p.accepts(p.run(state, buses[q]));
                if (!yes && isBus && s != NamePattern.DEAD) s = p.step(s, '[');
                if (!yes && (!isBus || !bits || s == NamePattern.DEAD || (p.needed(s) & ~NamePattern.INDEX) != 0)) {
                    continue;
                }
                for (int i = firstPin[q]; i < firstPin[q + 1]; i++) {
                    if (!yes && !p.accepts(p.run(p.run(s, index(q, i)), "]"))) continue;
                    if (n == match.length) match = Arrays.copyOf(match, n * 2);
                    match[n++] = i;
                }
            }
            return Arrays.copyOf(match, n);
        }

        /**
         * The bus name of a net or scalar port named as a bus bit ("name[3]"), else null. Netlists may hold the bits
         * of a bus as scalar ports (e.g. a one-bit bus "clk_p[0:0]" as the port "clk_p[0]").
         */
        static String busOf(String port) {
            int b = port.lastIndexOf('[');
            int n = port.length() - 1;
            if (b <= 0 || b >= n - 1 || port.charAt(n) != ']') return null;
            for (int i = b + 1; i < n; i++) {
                if (!Character.isDigit(port.charAt(i))) return null;
            }
            return port.substring(0, b);
        }
    }

    NetlistIndex(EDIFNetlist netlist) {
        this.netlist = netlist;
        this.top = Scope.of(netlist.getTopHierCellInst());
    }

    Type type(EDIFCell cell) {
        synchronized (types) {
            Type t = types.get(cell);
            if (t == null) {
                t = new Type(types.size(), cell);
                types.put(cell, t);
            }
            return t;
        }
    }

    // ------------------------------------------------------------------------------------------
    // Indexing
    // ------------------------------------------------------------------------------------------

    /** What to read of a type */
    private enum What {
        /** The names and types of the instances */
        INSTS,
        /** The names of the nets */
        NETS,
        /** Which nets have a property */
        NET_PROPERTY,
        /** The names of the pins */
        PINS
    }

    /** Reads a range of the instances or nets of a type, or first makes the arrays for all of them. */
    private final class Read extends RecursiveAction {
        private static final long serialVersionUID = 1L;
        private final transient Type type;
        private final What what;
        private final String property;
        private final int from;
        private final int to;

        Read(Type type, What what, String property) {
            this(type, what, property, -1, what == What.INSTS ? type.cell.getCellInsts().size()
                    : what == What.PINS ? type.cell.getPorts().size() : type.cell.getNets().size());
        }

        private Read(Type type, What what, String property, int from, int to) {
            this.type = type;
            this.what = what;
            this.property = property;
            this.from = from;
            this.to = to;
        }

        @Override
        protected void compute() {
            if (from >= 0) {
                read(from, to);
                return;
            }
            if (what == What.PINS) {
                type.readPinPairs();
                return;
            }
            if (what == What.INSTS) {
                type.insts = type.cell.getCellInsts().toArray(new EDIFCellInst[0]);
                type.types = new Type[to];
                type.pairs = new long[to];
            } else {
                if (type.nets == null) type.nets = type.cell.getNets().toArray(new EDIFNet[0]);
                if (what == What.NETS) type.netPairs = new long[to];
                if (what == What.NET_PROPERTY) type.withProperty = new long[(to + 63) / 64];
            }
            if (to <= TASK) {
                read(0, to);
                return;
            }
            List<Read> parts = new ArrayList<>();
            for (int i = 0; i < to; i += TASK) {
                parts.add(new Read(type, what, property, i, Math.min(to, i + TASK)));
            }
            invokeAll(parts);
        }

        private void read(int start, int end) {
            if (what == What.NETS) {
                for (int i = start; i < end; i++) type.netPairs[i] = NamePattern.pairs(type.nets[i].getName());
                return;
            }
            if (what == What.NET_PROPERTY) {
                // (no two tasks write to the same bits, as TASK is a multiple of 64)
                for (int i = start; i < end; i++) {
                    if (XdcFilter.hasProperty(type.nets[i], property)) type.withProperty[i >> 6] |= 1L << i;
                }
                return;
            }
            // The types met last, as looking up a type is slower than reading a name
            Type[] recent = new Type[64];
            for (int i = start; i < end; i++) {
                EDIFCellInst inst = type.insts[i];
                type.pairs[i] = NamePattern.pairs(inst.getName());
                EDIFCell c = inst.getCellType();
                int h = System.identityHashCode(c) >>> 4 & 63;
                if (recent[h] == null || recent[h].cell != c) recent[h] = type(c);
                type.types[i] = recent[h];
            }
        }
    }

    /** Runs the tasks, in parallel if there is enough to do, and empties the list. */
    private static void run(List<Read> reads) {
        long n = 0;
        for (Read r : reads) n += r.to;
        if (n >= 2 * TASK) {
            ForkJoinTask.invokeAll(reads);
        } else {
            for (Read r : reads) r.compute();
        }
        reads.clear();
    }

    /** Indexes the instances of a type and of all below it, if not done before. */
    private void index(Type t) {
        if (t.folded) return;
        List<Read> reads = new ArrayList<>();
        BitSet met = new BitSet(types.size());
        List<Type> level = Collections.singletonList(t);
        while (!level.isEmpty()) {
            for (Type u : level) {
                if (u.insts == null) reads.add(new Read(u, What.INSTS, null));
            }
            run(reads);
            List<Type> next = new ArrayList<>();
            for (Type u : level) {
                for (Type c : u.types) {
                    if (c.leaf || c.folded || met.get(c.id)) continue;
                    met.set(c.id);
                    next.add(c);
                }
            }
            level = next;
        }
        fold(t);
    }

    /** Whether to search the types met only, as there were too few searches yet to index all below a type */
    private boolean isShallow(Type t) {
        if (t.folded) return false;
        if (enough < 0) {
            enough = 0;
            for (EDIFLibrary l : netlist.getLibraries()) {
                for (EDIFCell c : l.getCells()) enough += c.getCellInsts().size() * 2L;
            }
        }
        return read < enough;
    }

    /** Reads the names of the instances of a type, if not done before. */
    private void read(Type t) {
        if (t.insts != null) return;
        List<Read> reads = new ArrayList<>();
        reads.add(new Read(t, What.INSTS, null));
        run(reads);
        for (long p : t.pairs) t.slash |= p < 0;
        read += t.insts.length;
    }

    private Type level(Scope s) {
        return type(s.inst.getCellType());
    }

    private static long fold(Type t) {
        if (t.folded) return t.below;
        t.folded = true;
        long v = 0;
        for (int i = 0; i < t.insts.length; i++) {
            long p = t.pairs[i];
            if (p < 0) t.slash = true;
            if (!t.types[i].leaf) t.pairs[i] = p |= fold(t.types[i]);
            v |= p;
        }
        t.below = v & ~NamePattern.SLASH;
        return t.below;
    }

    /** The types below a type, if their instances are indexed, and itself */
    private List<Type> below(Type t, boolean leaves) {
        List<Type> all = new ArrayList<>();
        BitSet met = new BitSet(types.size());
        all.add(t);
        met.set(t.id);
        for (int k = 0; k < all.size(); k++) {
            Type u = all.get(k);
            for (int i = 0; !u.leaf && i < u.types.length; i++) {
                Type c = u.types[i];
                if (c.leaf && !leaves || met.get(c.id)) continue;
                met.set(c.id);
                all.add(c);
            }
        }
        return all;
    }

    /** Indexes the nets of a type, and of all below it if they are to be searched too. */
    private void indexNets(Type t, boolean all) {
        if (t.netsFolded) return;
        List<Read> reads = new ArrayList<>();
        for (Type u : all ? below(t, false) : Collections.singletonList(t)) {
            if (u.netPairs == null) reads.add(new Read(u, What.NETS, null));
        }
        run(reads);
        if (all) foldNets(t);
    }

    /** Whether the name of a net of a type has a '/' */
    private boolean netSlash(Type t) {
        if (t.netSlash < 0) {
            if (t.netPairs == null) indexNets(t, false);
            t.netSlash = 0;
            for (long p : t.netPairs) t.netSlash |= (int) (p >>> 63);
        }
        return t.netSlash > 0;
    }

    private static long foldNets(Type t) {
        if (t.netsFolded) return t.netsBelow;
        t.netsFolded = true;
        for (long p : t.netPairs) t.netsBelow |= p;
        for (Type c : t.types) {
            if (!c.leaf) t.netsBelow |= foldNets(c);
        }
        return t.netsBelow;
    }

    /** Indexes the pins of a type and of all below it, if not done before. */
    private void indexPins(Type t) {
        if (t.pinsFolded) return;
        List<Read> reads = new ArrayList<>();
        for (Type u : below(t, true)) {
            if (u.portPairs == null) reads.add(new Read(u, What.PINS, null));
        }
        run(reads);
        foldPins(t);
    }

    private static void foldPins(Type t) {
        if (t.pinsFolded) return;
        t.pinsFolded = true;
        for (int i = 0; !t.leaf && i < t.types.length; i++) {
            Type c = t.types[i];
            foldPins(c);
            t.pinsBelow |= c.pinPairs | c.pinsBelow;
        }
    }

    // ------------------------------------------------------------------------------------------
    // Objects of a given name
    // ------------------------------------------------------------------------------------------

    /**
     * The scopes by the scope from which and the path by which they are found: only those that {@link #find} comes to
     * first, so that nothing it may find before is missed by starting there.
     */
    private final Map<Scope, Map<String, Scope>> paths = new IdentityHashMap<>();
    /** The last path to a name, the scope that it leads to first, and where the rest of the name starts */
    private String lastPath = "";
    private Scope lastFrom;
    private Scope lastFound;
    private int lastRest;

    /**
     * Finds the cell or net of a name relative to a scope. As the names of a flattened hierarchy have a '/', any '/'
     * may or may not be the end of a level, and several objects may have the same full name. As in Vivado, it is the one
     * in the instance with the shortest name then, level by level, whatever was looked for before.
     * @return It, or null if there is none.
     */
    XdcObject find(Kind kind, Scope from, String name) {
        // The names of an XDC file mostly come in runs in the same scope, or in scopes near to each other
        int slash = name.lastIndexOf('/');
        boolean isLast = from == lastFrom && slash == lastPath.length() && name.startsWith(lastPath);
        if (slash > 0 && !isLast) {
            Map<String, Scope> known = paths(from);
            Scope s = null;
            int rest = 0;
            for (int i = slash; s == null && i > 0; i = name.lastIndexOf('/', i - 1)) {
                s = known.get(name.substring(0, i));
                rest = i + 1;
            }
            if (s == null) {
                s = from;
                rest = 0;
            }
            for (int i = name.indexOf('/', rest); i >= 0; i = name.indexOf('/', i + 1)) {
                EDIFCellInst c = parent(s, name.substring(rest, i));
                if (c == null) continue;
                known.put(name.substring(0, i), s = new Scope(s, c));
                rest = i + 1;
            }
            lastFrom = from;
            lastPath = name.substring(0, slash);
            lastFound = s;
            lastRest = rest;
        }
        if (slash <= 0) return local(kind, from, name);
        XdcObject o = local(kind, lastFound, name.substring(lastRest));
        if (o != null) return o;
        List<XdcObject> all = findAll(kind, from, name);
        return all.isEmpty() ? null : all.get(0);
    }

    /** Finds all cells or nets of a name relative to a scope: first the one that {@link #find} gives. */
    private List<XdcObject> findAll(Kind kind, Scope from, String name) {
        List<XdcObject> out = new ArrayList<>(1);
        findAll(kind, from, name, 0, paths(from), out);
        return out;
    }

    private Map<String, Scope> paths(Scope from) {
        return paths.computeIfAbsent(from, k -> new HashMap<>());
    }

    private static XdcObject local(Kind kind, Scope s, String name) {
        if (kind == Kind.CELL) {
            EDIFCellInst i = s.inst.getCellType().getCellInst(name);
            return i == null ? null : XdcObject.cell(s, i);
        }
        EDIFNet n = s.inst.getCellType().getNet(name);
        return n == null ? null : XdcObject.net(s, n);
    }

    /** The instance of a name in a scope if it has something in it, else null */
    private static EDIFCellInst parent(Scope s, String name) {
        EDIFCellInst c = s.inst.getCellType().getCellInst(name);
        return c == null || c.getCellType().isLeafCellOrBlackBox() ? null : c;
    }

    /** Tries all ways to read a name from a position on. */
    private static void findAll(Kind kind, Scope s, String name, int at, Map<String, Scope> known,
                                List<XdcObject> out) {
        for (int i = name.indexOf('/', at); i >= 0; i = name.indexOf('/', i + 1)) {
            EDIFCellInst c = parent(s, name.substring(at, i));
            if (c == null) continue;
            Scope in = known.get(name.substring(0, i));
            findAll(kind, in != null && in.parent == s ? in : new Scope(s, c), name, i + 1, known, out);
        }
        XdcObject o = local(kind, s, name.substring(at));
        if (o != null) out.add(o);
    }

    /** @return The scope of a path relative to another one, or null if it is that of a primitive, or of none. */
    Scope scope(Scope from, String path) {
        XdcObject c = find(Kind.CELL, from, path);
        if (c == null || c.inst.getCellType().isPrimitive()) return null;
        Map<String, Scope> known = paths(from);
        Scope s = known.get(path);
        if (s != null && s.inst == c.inst) return s;
        s = new Scope(c.scope, c.inst);
        if (c.scope == (path.indexOf('/') < 0 ? from : lastFound)) known.put(path, s);
        return s;
    }

    /** @return The top-level port of a name, else the pin or net of it relative to a scope, else null. */
    XdcObject named(Scope from, String name) {
        Type t = level(top);
        int port = t.pin(name);
        if (port >= 0) return XdcObject.port(name, t.port(port));
        List<XdcObject> pin = new ArrayList<>(1);
        addPin(from, name, pin);
        return pin.isEmpty() ? find(Kind.NET, from, name) : pin.get(0);
    }

    /** Adds the pin of a name relative to a scope, or the pins of the bus of that name. */
    void addPin(Scope from, String name, List<XdcObject> out) {
        int slash = name.lastIndexOf('/');
        XdcObject cell = slash < 0 ? null : find(Kind.CELL, from, name.substring(0, slash));
        if (cell == null) return;
        int n = out.size();
        String pin = name.substring(slash + 1);
        addPin(cell, pin, out);
        if (out.size() > n) return;
        // It may be one of another cell of the same name
        for (XdcObject c : findAll(Kind.CELL, from, name.substring(0, slash))) {
            if (out.size() == n) addPin(c, pin, out);
        }
    }

    /** Adds the pin of a cell of a name, or the pins of the bus of that name. */
    void addPin(XdcObject cell, String name, List<XdcObject> out) {
        Type t = type(cell.inst.getCellType());
        int k = t.pin(name);
        if (k >= 0) {
            out.add(XdcObject.pin(cell.scope, cell.inst, t.port(k), t.pinName(k)));
            return;
        }
        int n = out.size();
        for (int q = 0; q < t.ports.length; q++) {
            if (!name.equals(t.buses[q])) continue;
            for (k = t.firstPin[q]; k < t.firstPin[q + 1]; k++) {
                out.add(XdcObject.pin(cell.scope, cell.inst, t.ports[q], t.pinName(k)));
            }
        }
        String alias = out.size() > n ? null : CellTypes.netlistPinName(t.cell, name);
        if (alias != null) addPin(cell, alias, out);
    }

    /** Adds the pins of cells that a filter accepts, or all pins if it is null. */
    void addPins(List<XdcObject> cells, XdcFilter filter, List<XdcObject> out) {
        Type last = null;
        byte[] accepted = null;
        for (XdcObject cell : cells) {
            Type t = type(cell.inst.getCellType());
            if (t != last) {
                t.readPorts();
                last = t;
                accepted = new byte[t.pinNames.length];
                for (int k = 0; k < accepted.length; k++) {
                    accepted[k] = (byte) (filter == null ? 1 : filter.testLocal(t, k, null, null));
                }
            }
            for (int k = 0; k < accepted.length; k++) {
                if (accepted[k] == 0) continue;
                XdcObject pin = XdcObject.pin(cell.scope, cell.inst, t.port(k), t.pinName(k));
                if (accepted[k] == 1 || filter.test(pin)) out.add(pin);
            }
        }
    }

    /** Adds the pins of a type (as ports, if it is the top cell's) whose name or bus name matches. */
    void addPorts(Scope s, NamePattern p, List<XdcObject> out) {
        Type t = level(s);
        int one = p.literal() == null ? -1 : t.pin(p.literal());
        for (int k : one < 0 ? t.pins(p, 0, true) : new int[]{one}) {
            out.add(s.parent == null ? XdcObject.port(t.pinName(k), t.port(k))
                    : XdcObject.pin(s.parent, s.inst, t.port(k), t.pinName(k)));
        }
    }

    // ------------------------------------------------------------------------------------------
    // Searches
    // ------------------------------------------------------------------------------------------

    /** How a pattern is matched: see {@link #search} */
    enum Match {
        /** Level by level, wildcards not matching across levels */
        LEVELS,
        /** The name relative to the scope, wildcards matching across levels */
        PATH,
        /** The names of the cells or nets in their own scope, at any level; for pins, "cell/pin" */
        LOCAL,
        /** As {@link #PATH}, but the name of a bus does not stand for its bits */
        NAME
    }

    /**
     * Adds the objects below a scope whose names match a pattern, in the order of the netlist, depth first.
     * @param prefix What precedes the names in the scope for {@link Match#PATH} (e.g. the full name of the scope and
     * '/', to match full names), else "".
     * @param filter A filter the objects have to pass, or null.
     */
    void search(Kind kind, Scope from, NamePattern p, Match match, String prefix, XdcFilter filter,
                List<XdcObject> out) {
        int state = p.run(0, prefix);
        Type t = level(from);
        if (state == NamePattern.DEAD || t.leaf) return;
        if (filter != null && filter.testLocal(null, -1, null, null) == 0) return;
        String parent = kind == Kind.CELL && filter != null && (match == Match.PATH || match == Match.LOCAL)
                ? filter.neededParent() : null;
        if (parent != null) {
            if (parent.isEmpty()) searchIn(top, from, p, match, filter, out);
            for (XdcObject c : findAll(Kind.CELL, top, parent)) {
                searchIn(new Scope(c.scope, c.inst), from, p, match, filter, out);
            }
            return;
        }
        boolean shallow = match == Match.LEVELS && isShallow(t);
        if (!shallow) index(t);
        read(t);
        Search search = new Search(kind, p, match, shallow, filter, out);
        // The scope of the literal start of the pattern, as long as no name has a '/'
        String path = match == Match.LOCAL || !prefix.isEmpty() && !p.literalPath().startsWith(prefix) ? ""
                : p.literalPath().substring(prefix.length());
        for (int at = 0; at < path.length() && !t.slash && !(kind == Kind.NET && netSlash(t)); ) {
            int e = path.indexOf('/', at);
            if (e < 0) e = path.length();
            EDIFCellInst c = t.cell.getCellInst(path.substring(at, e));
            if (c == null) return;
            t = type(c.getCellType());
            state = p.step(p.run(state, c.getName()), match == Match.LEVELS ? NamePattern.LEVEL : '/');
            at = e + 1;
            if (kind == Kind.PIN && at > path.length()) search.addPins(from, c, t, state);
            if (t.leaf) return;
            read(t);
            from = new Scope(from, c);
        }
        if (kind == Kind.PIN && !shallow) indexPins(t);
        if (kind == Kind.NET && match != Match.LEVELS && search.netsWith == null) indexNets(t, true);
        search.visit(from, t, state);
    }

    /** Adds the cells directly in an instance whose names match, if it is the scope to search or in this. */
    private void searchIn(Scope s, Scope from, NamePattern p, Match match, XdcFilter filter, List<XdcObject> out) {
        Scope in = s;
        while (in != null && !in.equals(from)) in = in.parent;
        if (in == null) return;
        int state = match == Match.LOCAL ? 0 : p.run(0, s.nameOf("").substring(from.nameOf("").length()));
        Type t = level(s);
        if (t.leaf || state == NamePattern.DEAD) return;
        Search search = new Search(Kind.CELL, p, match, true, filter, out);
        if (match == Match.LOCAL && p.literal() != null) {
            EDIFCellInst c = t.cell.getCellInst(p.literal());
            if (c != null) search.addCell(s, c, type(c.getCellType()));
            return;
        }
        read(t);
        long need = p.needed(state);
        for (int i = 0; i < t.insts.length; i++) {
            if ((t.pairs[i] & need) == need && p.accepts(p.run(state, t.insts[i].getName()))) search.addCell(s, t.insts[i], t.types[i]);
        }
    }

    /** The nets of a type that match, and the instances that match or have matches in them (null for all) */
    private static final class Hits {
        private static final Hits ALL = new Hits(null, null);
        private final int[] nets;
        private final int[] insts;

        private Hits(int[] nets, int[] insts) {
            this.nets = nets;
            this.insts = insts;
        }
    }

    private final class Search {
        private final Kind kind;
        private final NamePattern p;
        private final boolean local;
        private final boolean all;
        /** Whether to look for the pins of processing systems by the name they have in constraints */
        private final boolean aliases;
        private final char level;
        /** Whether not all types are indexed */
        private final boolean shallow;
        private final XdcFilter filter;
        private final List<XdcObject> out;
        /** The matches so far, whether or not the filter accepts them */
        private long found;
        /** The pins of the type met last that match from a state */
        private Type lastType;
        private int lastState;
        private int[] lastPins;
        private final Map<Long, int[]> pins = new HashMap<>();
        /** The only nets that the filter may accept, by their property, see {@link #netsWith}, or null */
        private final BitSet[] netsWith;
        /** Whether the name of a bus stands for its bits */
        private final boolean buses;

        Search(Kind kind, NamePattern p, Match match, boolean shallow, XdcFilter filter, List<XdcObject> out) {
            this.kind = kind;
            this.p = p;
            this.local = match == Match.LOCAL;
            this.all = p.isAll();
            String pin = p.toString();
            pin = pin.substring(pin.lastIndexOf('/') + 1);
            this.aliases = kind == Kind.PIN && pin.contains("INT") && pin.matches("\\w+INT(\\[.*)?");
            this.level = match == Match.LEVELS ? NamePattern.LEVEL : '/';
            this.shallow = shallow;
            this.filter = filter;
            this.out = out;
            String property = kind == Kind.NET && filter != null ? filter.neededProperty() : null;
            this.netsWith = property == null ? null : netsWith(property);
            this.buses = match != Match.NAME;
        }

        /** Forgets what an earlier search left in a type. */
        private void enter(Type t) {
            if (t.search == this) return;
            t.search = this;
            t.hits = null;
            t.accepted = 0;
        }

        /** What is known of the matches in a type */
        private Hits hits(Type t, int state) {
            enter(t);
            Hits[] h = t.hits;
            return h == null || state >= h.length || h[state] == null ? Hits.ALL : h[state];
        }

        void visit(Scope s, Type t, int state) {
            Hits known = hits(t, state);
            int[] nets = kind == Kind.NET ? nets(s, t, state, known.nets) : null;
            if (known.insts != null) {
                for (int i : known.insts) instance(s, t, i, state);
                return;
            }
            if (shallow) {
                read(t);
                read += t.insts.length;
            }
            // (level by level, only the nets of the types met are indexed: those below are not known)
            boolean any = shallow || aliases || kind == Kind.NET && (level == NamePattern.LEVEL || netsWith != null);
            long need = any ? 0 : p.needed(state);
            int[] insts = new int[4];
            int n = 0;
            for (int i = 0; i < t.insts.length; i++) {
                long have = t.pairs[i];
                if (kind == Kind.PIN) {
                    have |= t.types[i].pinPairs | t.types[i].pinsBelow;
                } else if (kind == Kind.NET) {
                    if (t.types[i].leaf || netsWith != null && netsWith[t.types[i].id] == null) continue;
                    have |= t.types[i].netsBelow;
                }
                if ((have & need) != need) continue;
                long before = found;
                instance(s, t, i, state);
                if (found == before) continue;
                if (n == insts.length) insts = Arrays.copyOf(insts, n * 2);
                insts[n++] = i;
            }
            if (t.hits == null || state >= t.hits.length) {
                t.hits = t.hits == null ? new Hits[state + 1] : Arrays.copyOf(t.hits, state * 2);
            }
            t.hits[state] = new Hits(nets, Arrays.copyOf(insts, n));
        }

        /** Searches an instance in a type. */
        private void instance(Scope s, Type t, int i, int state) {
            EDIFCellInst inst = t.insts[i];
            Type c = t.types[i];
            int after = all ? state : p.run(state, inst.getName());
            if (kind == Kind.CELL && p.accepts(after)) addCell(s, inst, c);
            int in = after == NamePattern.DEAD || c.leaf && kind != Kind.PIN ? NamePattern.DEAD : p.step(after, level);
            if (kind == Kind.PIN && in != NamePattern.DEAD) addPins(s, inst, c, in);
            if (c.leaf) return;
            if (local) in = 0;
            if (in == NamePattern.DEAD) return;
            Hits known = hits(c, in);
            if (known.insts == null || known.insts.length > 0 || kind == Kind.NET && known.nets.length > 0) {
                visit(new Scope(s, inst), c, in);
            }
        }

        /** Adds a cell that matches, if the filter accepts it. */
        void addCell(Scope s, EDIFCellInst inst, Type c) {
            enter(c);
            if (c.accepted == 0) c.accepted = filter == null ? 3 : filter.testLocal(c, -1, null, null) + 2;
            int accept = c.accepted - 2;
            if (accept < 0) accept = filter.testLocal(c, -1, inst, null);
            // (none that the filter accepts is as none that matches, if this is the same for all instances of a type)
            if (accept == 0) return;
            found++;
            XdcObject o = XdcObject.cell(s, inst);
            if (accept > 0 || filter.test(o)) out.add(o);
        }

        /** Adds the nets of a type that match, all of them or only those known to, and gives their numbers. */
        private int[] nets(Scope s, Type t, int state, int[] known) {
            if (known == null) {
                BitSet with = netsWith == null ? null : netsWith[t.id];
                if (netsWith == null && t.netPairs == null) indexNets(t, false);
                long need = netsWith == null ? p.needed(state) : 0;
                int end = netsWith == null ? t.nets.length : with == null ? 0 : with.length();
                known = new int[4];
                int n = 0;
                for (int i = 0; i < end; i++) {
                    if (with != null) i = with.nextSetBit(i);
                    if (need != 0 && (t.netPairs[i] & need) != need
                            || !all && !p.accepts(p.run(state, t.nets[i].getName()))
                            || filter != null && filter.testLocal(null, -1, null, t.nets[i]) == 0) continue;
                    if (n == known.length) known = Arrays.copyOf(known, n * 2);
                    known[n++] = i;
                }
                known = Arrays.copyOf(known, n);
            }
            found += known.length;
            for (int i : known) add(XdcObject.net(s, t.nets[i]));
            return known;
        }

        void addPins(Scope s, EDIFCellInst inst, Type t, int state) {
            long need = aliases || t.portPairs == null ? 0 : p.needed(state);
            if ((t.pinPairs & need) != need) return;
            for (int k : pins(t, state)) add(XdcObject.pin(s, inst, t.port(k), t.pinName(k)));
        }

        private int[] pins(Type t, int state) {
            if (t == lastType && state == lastState) {
                found += lastPins.length;
                return lastPins;
            }
            Long key = (long) t.id << 32 | state;
            int[] match = pins.get(key);
            if (match == null) {
                match = t.pins(p, state, buses);
                for (int k = 0; aliases && k < t.pinNames.length; k++) {
                    String alias = CellTypes.constraintPinName(t.cell, t.pinName(k));
                    if (alias == null || !p.accepts(p.run(state, alias))) continue;
                    match = Arrays.copyOf(match, match.length + 1);
                    match[match.length - 1] = k;
                }
                int n = 0;
                for (int k : match) {
                    if (filter == null || filter.testLocal(t, k, null, null) != 0) match[n++] = k;
                }
                match = Arrays.copyOf(match, n);
                pins.put(key, match);
            }
            lastType = t;
            lastState = state;
            lastPins = match;
            found += match.length;
            return match;
        }

        private void add(XdcObject o) {
            if (filter == null || filter.test(o)) out.add(o);
        }
    }

    // ------------------------------------------------------------------------------------------
    // Properties
    // ------------------------------------------------------------------------------------------

    /** The nets with a property, see {@link #netsWith} */
    private final Map<String, BitSet[]> netsWith = new HashMap<>();
    /** The names of the properties of the instances met, also in upper case */
    private final Set<String> instProperties = new HashSet<>();
    /** The types of which the instances are not all gone through for that, and where to go on in the last of these */
    private List<Type> todo;
    private int next;

    /** @return Whether a net, or else an instance, in the netlist has a property. */
    boolean hasProperty(boolean ofNets, String property) {
        if (ofNets) return netsWith(property)[level(top).id] != null;
        index(level(top));
        if (todo == null) todo = new ArrayList<>(types.values());
        while (!instProperties.contains(property) && !todo.isEmpty()) {
            Type t = todo.get(todo.size() - 1);
            int n = t.insts == null ? 0 : t.insts.length;
            for (int to = Math.min(n, next + TASK); next < to; next++) {
                for (String name : t.insts[next].getPropertiesMap().keySet()) {
                    if (instProperties.add(name)) instProperties.add(name.toUpperCase());
                }
            }
            if (next < n) continue;
            todo.remove(todo.size() - 1);
            next = 0;
        }
        return instProperties.contains(property);
    }

    /**
     * The nets that have a property: their numbers, by that of the type they are in; null for a type if there is none
     * in it or below it.
     */
    private BitSet[] netsWith(String property) {
        BitSet[] found = netsWith.get(property);
        if (found != null) return found;
        index(level(top));
        List<Type> all = below(level(top), false);
        List<Read> reads = new ArrayList<>();
        for (Type t : all) reads.add(new Read(t, What.NET_PROPERTY, property));
        run(reads);
        found = new BitSet[types.size()];
        for (Type t : all) {
            BitSet with = BitSet.valueOf(t.withProperty);
            if (!with.isEmpty()) found[t.id] = with;
            t.withProperty = null;
        }
        foldNetsWith(level(top), found, new BitSet());
        netsWith.put(property, found);
        return found;
    }

    private static void foldNetsWith(Type t, BitSet[] found, BitSet done) {
        done.set(t.id);
        for (Type c : t.types) {
            if (c.leaf) continue;
            if (!done.get(c.id)) foldNetsWith(c, found, done);
            if (found[t.id] == null && found[c.id] != null) found[t.id] = new BitSet(0);
        }
    }
}
