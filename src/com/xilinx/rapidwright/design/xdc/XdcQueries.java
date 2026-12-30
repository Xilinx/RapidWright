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
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.xilinx.rapidwright.design.xdc.NetlistIndex.Match;
import com.xilinx.rapidwright.design.xdc.XdcObject.Kind;
import com.xilinx.rapidwright.edif.EDIFCell;
import com.xilinx.rapidwright.edif.EDIFHierNet;
import com.xilinx.rapidwright.edif.EDIFHierPortInst;
import com.xilinx.rapidwright.edif.EDIFNet;
import com.xilinx.rapidwright.edif.EDIFNetlist;
import com.xilinx.rapidwright.edif.EDIFPort;
import com.xilinx.rapidwright.edif.EDIFPortInst;

/**
 * Evaluates the object queries of XDC files on a netlist, as Vivado (2026.1) does:
 * <ul>
 * <li>Without -hierarchical, a pattern is matched level by level from the current instance: its wildcards do not match
 * across levels of the hierarchy, but do match a '/' in a name (of a flattened hierarchy).</li>
 * <li>With -hierarchical, it is matched with the name of each cell or net in its own scope, and for pins with
 * "cell/pin"; a regular expression (-regexp) with the name relative to the current instance.</li>
 * <li>A bus name stands for all bits of the bus.</li>
 * <li>The results of the patterns of a query follow each other, with an object that several of them match in each;
 * those of -of_objects have no duplicates.</li>
 * </ul>
 * Without a netlist, queries return objects by name only, without expanding wildcards.
 */
final class XdcQueries {
    /** The index of the netlist, null without one */
    final NetlistIndex index;
    /** The queries with a search, by command, current instance and arguments */
    private final Map<List<Object>, XdcQuery> known = new HashMap<>();
    /** The patterns used last, by hash: scripts repeat a few for many instances */
    private final NamePattern[] patterns = new NamePattern[64];

    XdcQueries(EDIFNetlist netlist) {
        index = netlist == null ? null : new NetlistIndex(netlist);
    }

    /** Gets a query: the same one again if it is a search with the same arguments, as that gives the same objects. */
    XdcQuery query(String command, List<Object> args, Scope scope, int commandIndex) {
        // (a clock query depends on the clocks before it)
        boolean isKnown = !command.endsWith("_clocks");
        boolean search = false;
        for (Object a : args) {
            isKnown &= a instanceof String || a instanceof XdcQuery && ((XdcQuery) a).key != null;
            search |= !(a instanceof String) || ((String) a).startsWith("-") || ((String) a).indexOf('*') >= 0;
        }
        if (!isKnown || !search) return new XdcQuery(this, command, args, scope, commandIndex);
        List<Object> key = new ArrayList<>(args.size() + 2);
        key.add(command);
        key.add(scope.name());
        for (Object a : args) key.add(a instanceof XdcQuery ? ((XdcQuery) a).key : a);
        XdcQuery q = known.get(key);
        if (q == null) {
            known.put(key, q = new XdcQuery(this, command, args, scope, commandIndex));
            q.key = new Object();
        }
        return q;
    }

    List<XdcObject> evaluate(XdcQuery q) {
        switch (q.command) {
            case "get_cells":
                return cellsPinsOrNets(Kind.CELL, q);
            case "get_pins":
                return cellsPinsOrNets(Kind.PIN, q);
            case "get_nets":
                return cellsPinsOrNets(Kind.NET, q);
            case "get_ports":
                return ports(q);
            case "get_clocks":
                return clocks(q);
            case "all_clocks":
                return Collections.singletonList(XdcObject.ofClocks("*", q.index));
            case "all_inputs":
                return find(q, Kind.PORT, "DIRECTION != OUT", Match.LEVELS);
            case "all_outputs":
                return find(q, Kind.PORT, "DIRECTION != IN", Match.LEVELS);
            case "all_registers":
                return registers(q);
            case "all_latches":
                return find(q, Kind.CELL, LATCH, Match.LOCAL);
            case "all_fanin":
            case "all_fanout":
                return new NetlistTrace(index).trace(q, options(q, NetlistTrace.FLAGS, NetlistTrace.VALUED));
            case "filter":
                return filter(q);
            case "current_design":
                return Collections.emptyList();
            default:
                throw new XdcException(XdcException.UNSUPPORTED, "unsupported nested command " + q.command);
        }
    }

    // ------------------------------------------------------------------------------------------
    // Arguments
    // ------------------------------------------------------------------------------------------

    private static final String[] VALUED = {"-filter", "-of_objects", "-match_style", "-hsc"};
    private static final String[] FLAGS = {"-hierarchical", "-quiet", "-verbose", "-regexp", "-nocase", "-leaf",
        "-include_replicated_objects"};
    private static final String[] NET_FLAGS = {"-hierarchical", "-quiet", "-verbose", "-regexp", "-nocase",
        "-segments", "-top_net_of_hierarchical_group", "-parent_net"};
    private static final String[] NET_VALUED = {"-filter", "-of_objects", "-match_style", "-hsc",
        "-boundary_type"};
    private static final String[] PORT_FLAGS = {"-quiet", "-verbose", "-regexp", "-nocase",
        "-scoped_to_current_instance", "-no_traverse", "-prop_thru_buffers"};
    private static final String[] CLOCK_FLAGS = {"-quiet", "-verbose", "-regexp", "-nocase",
        "-include_generated_clocks"};

    static XdcException invalid(XdcQuery q, String what) {
        return new XdcException(XdcException.INVALID_QUERY, q.command + " " + what + " (not valid)");
    }

    static XdcException unsupported(XdcQuery q, String what) {
        return new XdcException(XdcException.UNSUPPORTED, q.command + " " + what + " (not supported)");
    }

    /** Reads the options, checking for what Vivado rejects. */
    private static XdcOptions options(XdcQuery q, String[] flags, String[] valued) {
        XdcOptions o = new XdcOptions(q.args, flags, valued);
        if (!o.getUnknown().isEmpty()) {
            throw invalid(q, "with an unknown or ambiguous option " + o.getUnknown().get(0));
        }
        if (o.has("-of_objects") && !o.getPositional().isEmpty()) throw invalid(q, "-of_objects with a pattern");
        int most = q.command.equals("filter") ? 2 : 1;
        if (o.getPositional().size() > most) throw invalid(q, "with too many arguments");
        if (o.has("-nocase") && !o.has("-regexp")) throw invalid(q, "-nocase without -regexp");
        return o;
    }

    private XdcFilter parseFilter(XdcQuery q, Kind kind, XdcOptions o, Object expr) {
        if (expr == null) return null;
        XdcFilter f;
        try {
            f = XdcFilter.parse(XdcInterpreter.toText(expr), o.has("-regexp"), o.has("-nocase"), q.scope);
        } catch (IllegalArgumentException e) {
            throw invalid(q, "-filter with a syntax error");
        }
        if (f != null && index != null) {
            Set<String> notFound = new LinkedHashSet<>();
            f.check(index, kind == Kind.NET, notFound);
            for (String p : notFound) {
                q.warnings.add("-filter property " + p + " not in the netlist (no object has it)");
            }
        }
        return f;
    }

    private static List<XdcObject> filter(XdcFilter f, List<XdcObject> objects) {
        if (f == null) return objects;
        List<XdcObject> out = new ArrayList<>();
        for (XdcObject o : objects) {
            if (f.test(o)) out.add(o);
        }
        return out;
    }

    /** The patterns (strings) and objects of the argument of a query; one for all objects without an argument */
    static List<Object> patterns(XdcOptions o) {
        if (o.getPositional().isEmpty()) return Collections.singletonList(o.has("-regexp") ? ".*" : "*");
        List<Object> out = new ArrayList<>();
        addPatterns(o.getPositional().get(0), out);
        return out;
    }

    static void addPatterns(Object value, List<Object> out) {
        if (value instanceof XdcQuery) {
            out.addAll(((XdcQuery) value).objects());
        } else if (value instanceof List) {
            // (an element is one pattern, also with white space in it)
            for (Object e : (List<?>) value) {
                if (e instanceof List || e instanceof XdcObject) {
                    addPatterns(e, out);
                } else {
                    out.add(e.toString());
                }
            }
        } else if (value instanceof XdcObject) {
            out.add(value);
        } else {
            out.addAll(XdcInterpreter.splitList(value.toString(), false));
        }
    }

    /** The objects of a value that is to be a list of objects, not names, of some kinds */
    static List<XdcObject> objects(XdcQuery q, Object value, Kind... kinds) {
        List<XdcObject> out = new ArrayList<>();
        if (value instanceof XdcQuery) {
            out = ((XdcQuery) value).objects();
        } else {
            List<Object> l = new ArrayList<>();
            addPatterns(value, l);
            if (l.isEmpty() && !(value instanceof List)) throw invalid(q, "of objects given by name");
            for (Object o : l) {
                if (!(o instanceof XdcObject)) throw invalid(q, "of objects given by name");
                out.add((XdcObject) o);
            }
        }
        for (XdcObject o : out) {
            if (Arrays.asList(kinds).contains(o.getKind())) continue;
            // (those of a clock are only known once the clock network is traced)
            throw o.getKind() == Kind.CLOCK ? unsupported(q, "of clocks")
                    : invalid(q, "of " + o.getKind() + " objects");
        }
        return out;
    }

    // ------------------------------------------------------------------------------------------
    // Queries by name
    // ------------------------------------------------------------------------------------------

    private List<XdcObject> cellsPinsOrNets(Kind kind, XdcQuery q) {
        XdcOptions o = kind == Kind.NET ? options(q, NET_FLAGS, NET_VALUED) : options(q, FLAGS, VALUED);
        XdcFilter filter = parseFilter(q, kind, o, o.get("-filter"));
        // (the filter is for the nets that the options that go from net to net give)
        boolean derived = o.has("-segments") || o.has("-parent_net");
        XdcFilter f = derived ? null : filter;
        List<XdcObject> out;
        if (o.has("-of_objects")) {
            out = kind == Kind.CELL ? filter(f, cellsOf(q, o)) : kind == Kind.PIN ? pinsOf(q, o, f)
                    : filter(f, netsOf(q, o));
        } else {
            out = new ArrayList<>();
            for (Object p : patterns(o)) {
                if (p instanceof XdcObject && ((XdcObject) p).getKind() == kind) {
                    if (f == null || f.test((XdcObject) p)) out.add((XdcObject) p);
                } else if (index == null) {
                    XdcObject x = XdcObject.ofName(kind, q.scope.nameOf(XdcInterpreter.toText(p)));
                    if (f == null || f.test(x)) out.add(x);
                } else {
                    find(kind, q, o, XdcInterpreter.toText(p), f, out);
                }
            }
        }
        return derived && index != null ? filter(filter, segments(o, out)) : out;
    }

    private void find(Kind kind, XdcQuery q, XdcOptions o, String pattern, XdcFilter filter, List<XdcObject> out) {
        boolean hier = o.has("-hierarchical");
        boolean regexp = o.has("-regexp");
        Scope from = q.scope;
        if (!hier) {
            while (pattern.startsWith("../") && from.parent != null) {
                pattern = pattern.substring(3);
                from = from.parent;
            }
            if (!regexp && pattern.indexOf('*') < 0 && pattern.indexOf('?') < 0) {
                List<XdcObject> found = new ArrayList<>(1);
                findNamed(kind, from, pattern, found);
                out.addAll(filter(filter, found));
                return;
            }
        }
        if (kind == Kind.PIN && !hier && pattern.equals(regexp ? ".*" : "*")) pattern += "/" + pattern;
        NamePattern p = pattern(q, o, pattern);
        Match match = !hier ? Match.LEVELS : regexp ? Match.PATH : Match.LOCAL;
        String prefix = "";
        XdcFilter name = hier && p.isAll() && filter != null ? filter.nameComparison() : null;
        if (name != null) {
            // All objects, with a filter by name: search for that name
            p = name.namePattern();
            match = Match.NAME;
            if (!name.isScopedName() && from.parent != null) prefix = from.nameOf("");
            name.setKnown(true);
        }
        List<XdcObject> found = p.isExact() ? out : new ArrayList<>();
        index.search(kind, from, p, match, prefix, filter, found);
        if (name != null) name.setKnown(false);
        if (found != out) addMatches(p, from, found, out);
    }

    /** The pattern of a text, as the options of a query have it read */
    private NamePattern pattern(XdcQuery q, XdcOptions o, String text) {
        boolean regexp = o.has("-regexp");
        boolean nocase = regexp && o.has("-nocase");
        int i = text.hashCode() & patterns.length - 1;
        if (patterns[i] == null || !patterns[i].is(text, regexp, nocase)) {
            patterns[i] = regexp ? NamePattern.regexp(text, nocase) : NamePattern.glob(text);
            if (patterns[i] == null) throw invalid(q, "with a regular expression that is not valid");
        }
        return patterns[i];
    }

    /** Adds the objects of which the name relative to a scope, or that of the bus they are a bit of, matches. */
    private static void addMatches(NamePattern p, Scope from, List<XdcObject> found, List<XdcObject> out) {
        for (XdcObject o : found) {
            String name = o.getName().substring(from.nameOf("").length());
            int bit = o.getKind() == Kind.PIN || o.getKind() == Kind.PORT ? name.lastIndexOf('[') : -1;
            if (p.matches(name) || bit > 0 && p.matches(name.substring(0, bit))) out.add(o);
        }
    }

    private void findNamed(Kind kind, Scope from, String name, List<XdcObject> out) {
        int slash = kind == Kind.PIN ? name.lastIndexOf('/') : 0;
        if (name.isEmpty() || slash < 0) return;
        XdcObject x = kind == Kind.PIN ? index.find(Kind.CELL, from, name.substring(0, slash))
                : index.find(kind, from, name);
        if (x == null) return;
        if (kind == Kind.PIN) {
            index.addPin(x, name.substring(slash + 1), out);
        } else {
            out.add(x);
        }
    }

    /** All objects of a kind that a filter expression accepts */
    private List<XdcObject> find(XdcQuery q, Kind kind, String filter, Match match) {
        options(q, new String[]{"-quiet", "-verbose"}, new String[0]);
        if (index == null) throw unsupported(q, "without a netlist");
        XdcFilter f = XdcFilter.parse(filter, false, false, q.scope);
        List<XdcObject> out = new ArrayList<>();
        NamePattern all = NamePattern.glob("*");
        if (kind == Kind.PORT) {
            index.addPorts(index.top, all, out);
            return filter(f, out);
        }
        index.search(kind, q.scope, all, match, "", f, out);
        return out;
    }

    private List<XdcObject> ports(XdcQuery q) {
        XdcOptions o = options(q, PORT_FLAGS, VALUED);
        XdcFilter filter = parseFilter(q, Kind.PORT, o, o.get("-filter"));
        if (o.has("-of_objects")) return filter(filter, portsOf(q, o));
        List<XdcObject> out = new ArrayList<>();
        boolean scoped = o.has("-scoped_to_current_instance") && q.scope.parent != null;
        for (Object pattern : patterns(o)) {
            if (pattern instanceof XdcObject && ((XdcObject) pattern).getKind() == Kind.PORT) {
                out.add((XdcObject) pattern);
                continue;
            }
            String s = XdcInterpreter.toText(pattern);
            if (index == null) {
                out.add(XdcObject.ofName(Kind.PORT, s));
                continue;
            }
            NamePattern p = pattern(q, o, s);
            Scope from = scoped ? q.scope : index.top;
            List<XdcObject> pins = new ArrayList<>();
            index.addPorts(from, p, pins);
            if (!p.isExact()) {
                List<XdcObject> found = pins;
                pins = new ArrayList<>();
                addMatches(p, from, found, pins);
            }
            if (!scoped) {
                out.addAll(pins);
                continue;
            }
            // The pins of the current instance (as the ports of a design scoped to it), each traversed to the
            // top-level port it connects to unless -no_traverse
            Set<String> seen = new HashSet<>();
            for (XdcObject pin : pins) {
                List<XdcObject> top = new ArrayList<>();
                if (!o.has("-no_traverse") && pin.getPin() != null) {
                    addTopPorts(pin.getPin().getHierarchicalNet(), new HashSet<>(), top);
                }
                XdcObject x = top.isEmpty() ? pin : top.get(0);
                if (seen.add(x.getName())) out.add(x);
            }
        }
        return filter(filter, out);
    }

    private static List<XdcObject> clocks(XdcQuery q) {
        XdcOptions o = options(q, CLOCK_FLAGS, VALUED);
        if (o.has("-filter")) {
            q.warnings.add("get_clocks -filter (empty result)");
            return Collections.emptyList();
        }
        boolean generated = o.has("-include_generated_clocks");
        if (o.has("-of_objects")) {
            List<XdcObject> of = objects(q, o.get("-of_objects"), Kind.values());
            return Collections.singletonList(XdcObject.ofClocksOf(of, generated, q.index));
        }
        List<XdcObject> out = new ArrayList<>();
        for (Object p : patterns(o)) {
            out.add(p instanceof XdcObject && ((XdcObject) p).getKind() == Kind.CLOCK ? (XdcObject) p
                    : XdcObject.ofClocks(XdcInterpreter.toText(p), o.has("-regexp"), o.has("-nocase"), generated,
                            q.index));
        }
        return out;
    }

    // ------------------------------------------------------------------------------------------
    // -of_objects
    // ------------------------------------------------------------------------------------------

    /** Collects objects without duplicates. */
    private static final class Distinct {
        final List<XdcObject> list = new ArrayList<>();
        private final Set<String> names = new HashSet<>();

        void add(XdcObject o) {
            if (names.add(o.getName())) list.add(o);
        }
    }

    /** The cells of pins, or those on nets: as Vivado, the cells (leaf or hierarchical) at the net's own level */
    private List<XdcObject> cellsOf(XdcQuery q, XdcOptions o) {
        Distinct out = new Distinct();
        for (XdcObject x : objects(q, o.get("-of_objects"), Kind.PIN, Kind.NET)) {
            if (x.scope == null) continue;
            if (x.getKind() == Kind.PIN) {
                if (x.inst != null) out.add(XdcObject.cell(x.scope, x.inst));
                continue;
            }
            for (EDIFPortInst p : x.net.getPortInsts()) {
                if (p.getCellInst() != null) out.add(XdcObject.cell(x.scope, p.getCellInst()));
            }
        }
        return out.list;
    }

    /** The pins of cells, or those on nets: at the net's own level, or with -leaf the leaf pins of the whole net */
    private List<XdcObject> pinsOf(XdcQuery q, XdcOptions o, XdcFilter filter) {
        Distinct cells = new Distinct();
        Distinct out = new Distinct();
        for (XdcObject x : objects(q, o.get("-of_objects"), Kind.CELL, Kind.NET)) {
            if (x.scope == null) continue;
            if (x.getKind() == Kind.CELL) {
                cells.add(x);
            } else if (o.has("-leaf")) {
                for (EDIFHierPortInst p : x.getNet().getLeafHierPortInsts(true, true)) out.add(XdcObject.ofPin(p));
            } else {
                for (EDIFPortInst p : x.net.getPortInsts()) {
                    if (p.getCellInst() != null) {
                        out.add(XdcObject.pin(x.scope, p.getCellInst(), p.getPort(), p.getName()));
                    } else if (x.scope.parent != null) {
                        out.add(XdcObject.pin(x.scope.parent, x.scope.inst, p.getPort(), p.getName()));
                    }
                }
            }
        }
        List<XdcObject> pins = filter(filter, out.list);
        if (!cells.list.isEmpty()) index.addPins(cells.list, filter, pins);
        return pins;
    }

    /**
     * The nets of pins (those outside of their cell, with -boundary_type lower inside, with both outside and inside),
     * of the pins of cells, or of ports.
     */
    private List<XdcObject> netsOf(XdcQuery q, XdcOptions o) {
        String type = o.has("-boundary_type") ? XdcInterpreter.toText(o.get("-boundary_type")).toLowerCase() : "upper";
        if (!type.equals("upper") && !type.equals("lower") && !type.equals("both")) {
            throw invalid(q, "-boundary_type " + type);
        }
        Distinct out = new Distinct();
        for (XdcObject x : objects(q, o.get("-of_objects"), Kind.PIN, Kind.CELL, Kind.PORT)) {
            if (x.getKind() == Kind.PORT) {
                EDIFNet n = index == null ? null : index.top.inst.getCellType().getInternalNet(x.getName());
                if (n != null) out.add(XdcObject.net(index.top, n));
                continue;
            }
            if (x.inst == null) continue;
            for (EDIFPortInst p : x.getKind() == Kind.CELL ? x.inst.getPortInsts()
                    : Collections.singletonList(x.inst.getPortInst(x.pinName))) {
                if (p == null) continue;
                if (!type.equals("lower") && p.getNet() != null) out.add(XdcObject.net(x.scope, p.getNet()));
                EDIFNet in = type.equals("upper") ? null : x.inst.getCellType().getInternalNet(p.getName());
                if (in != null) out.add(XdcObject.net(new Scope(x.scope, x.inst), in));
            }
        }
        return out.list;
    }

    /** The other names of nets: with -segments all of them, or the highest of those; with -parent_net the parent */
    private List<XdcObject> segments(XdcOptions o, List<XdcObject> nets) {
        Distinct out = new Distinct();
        for (XdcObject n : nets) {
            EDIFHierNet net = n.getNet();
            if (o.has("-parent_net")) {
                EDIFHierNet parent = index.netlist.getParentNet(net);
                out.add(parent == null ? n : XdcObject.ofNet(parent));
                continue;
            }
            EDIFHierNet highest = net;
            for (EDIFHierNet a : index.netlist.getNetAliases(net)) {
                if (!o.has("-top_net_of_hierarchical_group")) {
                    out.add(XdcObject.ofNet(a));
                } else if (a.getHierarchicalInst().getDepth() < highest.getHierarchicalInst().getDepth()) {
                    highest = a;
                }
            }
            if (o.has("-top_net_of_hierarchical_group")) out.add(XdcObject.ofNet(highest));
        }
        return out.list;
    }

    /** The top-level ports on nets or on the nets of cells */
    private List<XdcObject> portsOf(XdcQuery q, XdcOptions o) {
        if (index == null) throw unsupported(q, "-of_objects without a netlist");
        List<XdcObject> out = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (XdcObject x : objects(q, o.get("-of_objects"), Kind.NET, Kind.CELL)) {
            if (x.getKind() == Kind.NET) {
                addTopPorts(x.getNet(), seen, out);
            } else if (x.inst != null) {
                for (EDIFPortInst p : x.inst.getPortInsts()) {
                    if (p.getNet() != null) addTopPorts(new EDIFHierNet(x.scope.hier(), p.getNet()), seen, out);
                }
            }
        }
        return out;
    }

    private void addTopPorts(EDIFHierNet net, Set<String> seen, List<XdcObject> out) {
        if (net == null || net.getNet() == null) return;
        for (EDIFHierNet a : index.netlist.getNetAliases(net)) {
            if (!a.getHierarchicalInst().isTopLevelInst()) continue;
            for (EDIFPortInst p : a.getNet().getPortInsts()) {
                if (p.isTopLevelPort() && seen.add(p.getName())) out.add(XdcObject.port(p.getName(), p.getPort()));
            }
        }
    }

    // ------------------------------------------------------------------------------------------
    // Others
    // ------------------------------------------------------------------------------------------

    private static final String LATCH = "REF_NAME == LDCE || REF_NAME == LDPE";

    /**
     * all_registers [-cells | -clock_pins | -output_pins] [-edge_triggered] [-level_sensitive] [-no_hierarchy]: the
     * sequential leaf cells below the current instance (latches are level-sensitive, the others edge-triggered), or
     * their clock or output pins. The options -clock, -rise_clock, -fall_clock, -data_pins and -async_pins are not
     * supported.
     */
    private List<XdcObject> registers(XdcQuery q) {
        XdcOptions o = new XdcOptions(q.args, new String[]{"-cells", "-data_pins", "-clock_pins", "-async_pins",
            "-output_pins", "-level_sensitive", "-edge_triggered", "-no_hierarchy", "-quiet", "-verbose"},
                new String[]{"-clock", "-rise_clock", "-fall_clock"});
        if (!o.getUnknown().isEmpty() || !o.getPositional().isEmpty()) {
            throw invalid(q, "with an unknown or ambiguous option or an argument");
        }
        for (String s : new String[]{"-clock", "-rise_clock", "-fall_clock", "-data_pins", "-async_pins"}) {
            if (o.has(s)) throw unsupported(q, s);
        }
        if (index == null) throw unsupported(q, "without a netlist");
        // Both (or neither) of -edge_triggered and -level_sensitive: all registers
        boolean latches = o.has("-level_sensitive") || !o.has("-edge_triggered");
        boolean flops = o.has("-edge_triggered") || !o.has("-level_sensitive");
        XdcFilter f = XdcFilter.parse(!flops ? LATCH : latches ? "IS_SEQUENTIAL || " + LATCH : "IS_SEQUENTIAL", false,
                false, q.scope);
        List<XdcObject> cells = new ArrayList<>();
        // (-no_hierarchy only narrows the search below a current instance, not at the top)
        index.search(Kind.CELL, q.scope, NamePattern.glob("*"),
                o.has("-no_hierarchy") && q.scope.parent != null ? Match.LEVELS : Match.LOCAL, "", f, cells);
        if (!o.has("-clock_pins") && !o.has("-output_pins")) return cells;
        List<XdcObject> pins = new ArrayList<>();
        for (XdcObject c : cells) {
            EDIFCell type = c.inst.getCellType();
            for (EDIFPortInst p : c.inst.getPortInsts()) {
                EDIFPort port = p.getPort();
                if (o.has("-output_pins") ? port.isOutput() : CellTypes.isSequential(type)
                        ? CellTypes.isClockInput(port) : port.getName().equals("G")) {
                    pins.add(XdcObject.pin(c.scope, c.inst, port, p.getName()));
                }
            }
        }
        return pins;
    }

    /** filter objects [expression]: the objects that a filter expression accepts, as the -filter option does */
    private List<XdcObject> filter(XdcQuery q) {
        XdcOptions o = options(q, new String[]{"-regexp", "-nocase", "-quiet", "-verbose"}, new String[0]);
        int n = o.getPositional().size();
        if (n == 0) throw invalid(q, "without objects");
        List<XdcObject> of = objects(q, o.getPositional().get(0), Kind.CELL, Kind.PIN, Kind.PORT, Kind.NET);
        Kind kind = of.isEmpty() ? null : of.get(0).getKind();
        return filter(parseFilter(q, kind, o, n < 2 ? null : o.getPositional().get(1)), of);
    }
}
