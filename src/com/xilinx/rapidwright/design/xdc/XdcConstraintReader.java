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
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.xilinx.rapidwright.design.blocks.PBlockRange;
import com.xilinx.rapidwright.design.xdc.UnsupportedConstraintElement.CellConstraintElement;
import com.xilinx.rapidwright.design.xdc.UnsupportedConstraintElement.DesignObjectQueryElement;
import com.xilinx.rapidwright.design.xdc.UnsupportedConstraintElement.DesignObjectQueryElement.QueryItem;
import com.xilinx.rapidwright.design.xdc.UnsupportedConstraintElement.DesignObjectQueryElement.QueryKind;
import com.xilinx.rapidwright.design.xdc.UnsupportedConstraintElement.NameConstraintElement;
import com.xilinx.rapidwright.design.xdc.UnsupportedConstraintElement.NestedCommandConstraintElement;
import com.xilinx.rapidwright.design.xdc.UnsupportedConstraintElement.NetConstraintElement;
import com.xilinx.rapidwright.design.xdc.UnsupportedConstraintElement.QuotedWordConstraintElement;
import com.xilinx.rapidwright.design.xdc.UnsupportedConstraintElement.SyntaxConstraintElement;
import com.xilinx.rapidwright.design.xdc.XdcObject.Kind;
import com.xilinx.rapidwright.device.Device;

/**
 * Collects the constraints of XDC files in {@link XDCConstraints}, to be changed and written again: properties of
 * cells and nets, package pins, clocks of ports and pblocks as such, and every other command as
 * {@link UnsupportedConstraintElement}s, with variables replaced by their values.
 * <p>
 * Queries for cells, pins and nets are replaced by the objects they return, if the netlist surely has what they ask
 * for. Others are kept as they are, for Vivado to evaluate, as are all but those for names without a netlist, and the
 * names of get_ports.
 */
final class XdcConstraintReader implements XdcInterpreter.Handler {
    private static final String[] NONE = {};
    private static final String[] QUIET = {"-quiet", "-verbose"};
    private static final String[] SCOPED = {"-quiet", "-verbose", "-scoped_to_current_instance"};
    private static final String[] FLAGS = {"-quiet", "-verbose", "-hierarchical", "-regexp", "-nocase", "-leaf",
        "-segments", "-parent_net", "-top_net_of_hierarchical_group"};
    private static final String[] VALUED = {"-filter", "-of_objects", "-boundary_type", "-hsc"};

    /** The queries that can be replaced by their objects, and the properties that a filter may read for that */
    private static final Map<String, Set<String>> PROPERTIES = new HashMap<>();
    static {
        PROPERTIES.put("get_cells", new HashSet<>(Arrays.asList("NAME", "REF_NAME", "ORIG_REF_NAME", "PARENT",
                "IS_PRIMITIVE")));
        PROPERTIES.put("get_pins", new HashSet<>(Arrays.asList("NAME", "REF_PIN_NAME", "DIRECTION", "IS_LEAF",
                "PARENT_CELL", "IS_CONNECTED", "BUS_NAME")));
        PROPERTIES.put("get_nets", new HashSet<>(Arrays.asList("NAME", "PARENT_CELL", "BUS_NAME")));
        PROPERTIES.put("get_ports", Collections.emptySet());
    }

    private static final Set<String> NOT_PORTS = new HashSet<>(Arrays.asList("get_pins", "get_nets", "get_cells"));

    private static final UnsupportedConstraintElement SPACE = new SyntaxConstraintElement(" ");
    private static final UnsupportedConstraintElement OPEN = new SyntaxConstraintElement("[");
    private static final UnsupportedConstraintElement CLOSE = new SyntaxConstraintElement("]");
    private static final UnsupportedConstraintElement OPEN_BRACE = new SyntaxConstraintElement("{");
    private static final UnsupportedConstraintElement CLOSE_BRACE = new SyntaxConstraintElement("}");

    private final XDCConstraints constraints;
    private final Device device;
    private final boolean hasNetlist;
    /** The current instance of the command being read */
    private String scope;
    /** Whether the arguments being added are those of one of Tcl's commands, for which a list of lists stays one */
    private boolean ofTcl;
    /** The ports (or buses) with a clock that is kept as a command, as are the clocks after it, to stay after it */
    private final Set<String> keptClocks = new HashSet<>();
    private boolean allClocksKept;

    /**
     * @param constraints Where to add the constraints.
     * @param device The device, or null (then ranges of pblocks are kept as commands).
     * @param hasNetlist Whether the interpreter has a netlist.
     */
    XdcConstraintReader(XDCConstraints constraints, Device device, boolean hasNetlist) {
        this.constraints = constraints;
        this.device = device;
        this.hasNetlist = hasNetlist;
    }

    @Override
    public boolean reads(String command, String property) {
        return true;
    }

    @Override
    public boolean keeps(XdcQuery query) {
        return !hasNetlist || !isResolved(query);
    }

    @Override
    public void handle(XdcInterpreter.Command c) {
        if (c.error != null) {
            throw new RuntimeException(c.getName() + " with "
                    + (c.error.detail == null ? c.error.getMessage() : c.error.detail) + " in line " + c.getLine());
        }
        scope = c.scope.name();
        if (isConstraint(c.getName(), c.args)) return;
        ofTcl = isOfTcl(c.getName());
        List<UnsupportedConstraintElement> elements = new ArrayList<>(1 + 2 * c.args.size());
        elements.add(new NameConstraintElement(c.getName()));
        addArguments(c.args, elements);
        constraints.addUnsupportedConstraint(elements, scope, c.getCurrentInstance());
    }

    /** Adds the constraint of a command, if it is one of the common ones. */
    private boolean isConstraint(String command, List<Object> args) {
        switch (command) {
            case "set_property":
                return isProperty(args);
            case "create_clock":
                return isClock(args);
            case "create_pblock":
                if (args.size() != 1 || !isResolved(args.get(0))) return false;
                PBlockConstraint pblock = new PBlockConstraint();
                String name = XdcInterpreter.toText(args.get(0));
                pblock.getPblock().setName(name);
                if (constraints.getPBlockConstraints().putIfAbsent(name, pblock) != null) {
                    throw new RuntimeException("duplicate pblock name: " + name);
                }
                return true;
            case "add_cells_to_pblock":
                return isPBlockCells(args);
            case "resize_pblock":
                return isPBlockRange(args);
            default:
                return false;
        }
    }

    // ------------------------------------------------------------------------------------------
    // Common constraints
    // ------------------------------------------------------------------------------------------

    private boolean isProperty(List<Object> args) {
        int i = 0;
        while (i < args.size() && Arrays.asList(QUIET).contains(args.get(i))) i++;
        if (args.size() != i + 3 || !isResolved(args.get(i)) || !isResolved(args.get(i + 1))) return false;
        String key = XdcInterpreter.toText(args.get(i));
        String value = XdcInterpreter.toText(args.get(i + 1));
        Object target = args.get(i + 2);
        List<XdcObject> objects = objects(target);
        PBlockConstraint pblock = target instanceof XdcQuery ? pblock(target) : null;
        if (!key.equals("-dict")) {
            setProperty(key, value, target, objects, pblock);
            return true;
        }
        List<String> dict = XdcInterpreter.splitList(value);
        if (dict.size() % 2 != 0) return false;
        for (int k = 0; k < dict.size(); k += 2) {
            setProperty(dict.get(k), dict.get(k + 1), target, objects, pblock);
        }
        return true;
    }

    private void setProperty(String key, String value, Object target, List<XdcObject> objects,
                             PBlockConstraint pblock) {
        if (objects != null && objects.isEmpty() || pblock != null && setPBlockProperty(key, value, pblock)) return;
        Kind kind = objects == null ? null : objects.get(0).getKind();
        // (names of registers may be patterns, which the netlist has to be searched for)
        if (kind == Kind.CELL && (hasNetlist || !key.equals("ASYNC_REG"))) {
            for (XdcObject o : objects) {
                constraints.getCellProperties().computeIfAbsent(o.getName(), n -> new HashMap<>()).put(key, value);
            }
        } else if (kind == Kind.NET && hasNetlist) {
            for (XdcObject o : objects) constraints.setNetProperty(o.getName(), key, value, scope);
        } else if (kind == Kind.PORT && (key.equals("IOSTANDARD") || key.equals("PACKAGE_PIN") || key.equals("LOC"))) {
            boolean isPin = !key.equals("IOSTANDARD");
            if (isPin && device != null && device.getActivePackage() != null
                    && !device.getActivePackage().getPackagePinMap().containsKey(value)) {
                throw new RuntimeException("Invalid pin for " + XdcInterpreter.toText(objects) + ": " + value);
            }
            for (XdcObject o : objects) {
                PackagePinConstraint pin = constraints.getPinConstraints().computeIfAbsent(o.getName(),
                        PackagePinConstraint::new);
                if (isPin) {
                    pin.setPackagePin(value);
                } else {
                    pin.setIOStandard(value);
                }
            }
        } else {
            List<UnsupportedConstraintElement> elements = new ArrayList<>(7);
            elements.add(new NameConstraintElement("set_property"));
            elements.add(SPACE);
            elements.add(new NameConstraintElement(XDCTools.quotedName(key)));
            elements.add(SPACE);
            elements.add(new NameConstraintElement(XDCTools.quotedName(value)));
            addArguments(Collections.singletonList(target), elements);
            constraints.addUnsupportedConstraint(elements, scope, scope);
        }
    }

    private static boolean setPBlockProperty(String key, String value, PBlockConstraint pblock) {
        boolean yes = value.equals("1") || value.equalsIgnoreCase("true");
        if (!yes && !value.equals("0") && !value.equalsIgnoreCase("false")) return false;
        switch (key) {
            case "CONTAIN_ROUTING":
                pblock.getPblock().setContainRouting(yes);
                return true;
            case "IS_SOFT":
                pblock.getPblock().setIsSoft(yes);
                return true;
            case "EXCLUDE_PLACEMENT":
                pblock.getPblock().setExcludePlacement(yes);
                return true;
            default:
                return false;
        }
    }

    private boolean isClock(List<Object> args) {
        XdcOptions o = new XdcOptions(args, new String[]{"-quiet", "-verbose", "-add"},
                new String[]{"-name", "-period", "-waveform"});
        List<Object> of = o.getPositional();
        // (without any, a clock of no port)
        if (of.isEmpty() && o.getUnknown().isEmpty()) return false;
        Object target = of.size() == 1 ? of.get(0) : null;
        List<XdcObject> ports = objects(target);
        if (ports != null && !ports.isEmpty() && ports.get(0).getKind() != Kind.PORT) return false;
        boolean isKept = allClocksKept || ports == null || !o.getUnknown().isEmpty() || !o.has("-period")
                || o.has("-add") || !isResolved(args);
        for (int i = 0; ports != null && i < ports.size(); i++) {
            String name = ports.get(i).getName();
            isKept |= keptClocks.contains(bus(name));
            // (a pattern: any port)
            if (name.indexOf('*') >= 0 || name.indexOf('?') >= 0) isKept = allClocksKept = true;
        }
        if (!isKept && addClocks(o, ports)) return true;
        if (ports == null && target instanceof XdcQuery) ports = mayBePorts((XdcQuery) target);
        if (ports != null) {
            for (XdcObject p : ports) keptClocks.add(bus(p.getName()));
        } else if (target instanceof String && ((String) target).indexOf('*') < 0) {
            for (String p : XdcInterpreter.splitList((String) target)) keptClocks.add(bus(p));
        } else {
            allClocksKept = true;
        }
        return false;
    }

    /** The ports that a query that is kept may return, or null if any */
    private List<XdcObject> mayBePorts(XdcQuery q) {
        if (NOT_PORTS.contains(q.command)) return Collections.emptyList();
        XdcOptions o = new XdcOptions(q.args, SCOPED, NONE);
        if (!hasNetlist || !q.command.equals("get_ports") || !o.has(SCOPED[2]) || !o.getUnknown().isEmpty()) return null;
        // The ports of an instance, such as an IP: known are the top-level ports that they are connected to
        List<XdcObject> out = new ArrayList<>();
        try {
            for (XdcObject p : q.objects()) {
                if (p.getKind() == Kind.PORT) out.add(p);
            }
        } catch (XdcException | IllegalArgumentException e) {
            return null;
        }
        return out;
    }

    /** The name of the bus that a port is a bit of, else its name */
    private static String bus(String port) {
        int i = port.indexOf('[');
        return i > 0 ? port.substring(0, i) : port;
    }

    private boolean addClocks(XdcOptions o, List<XdcObject> ports) {
        String waveform = o.has("-waveform") ? XdcInterpreter.toText(o.get("-waveform")) : null;
        double period;
        try {
            period = Double.parseDouble(XdcInterpreter.toText(o.get("-period")));
            List<String> edges = waveform == null ? Collections.emptyList() : XdcInterpreter.splitList(waveform);
            if (edges.size() == 2 && Double.parseDouble(edges.get(0)) == 0
                    && Math.abs(Double.parseDouble(edges.get(1)) - period / 2) < 0.001) {
                // The one that a clock has without the option
                waveform = null;
            }
        } catch (NumberFormatException e) {
            return false;
        }
        for (XdcObject p : ports) {
            String name = o.has("-name") ? XdcInterpreter.toText(o.get("-name")) : p.getName();
            constraints.getClockConstraints().put(p.getName(),
                    new ClockConstraint(name, period, p.getName(), waveform));
        }
        return true;
    }

    /** The pblock that a value names, if it was created before, else null */
    private PBlockConstraint pblock(Object v) {
        if (v instanceof XdcQuery) {
            XdcQuery q = (XdcQuery) v;
            XdcOptions o = new XdcOptions(q.args, QUIET, NONE);
            if (!q.command.equals("get_pblocks") || o.getPositional().size() != 1) return null;
            v = o.getPositional().get(0);
        }
        return isResolved(v) ? constraints.getPBlockConstraints().get(XdcInterpreter.toText(v)) : null;
    }

    private boolean isPBlockCells(List<Object> args) {
        XdcOptions o = new XdcOptions(args, new String[]{"-top", "-quiet", "-verbose"}, NONE);
        boolean top = o.has("-top");
        List<Object> of = o.getPositional();
        if (of.size() != (top ? 1 : 2) || !o.getUnknown().isEmpty()) return false;
        PBlockConstraint pblock = pblock(of.get(0));
        List<XdcObject> cells = top ? Collections.emptyList() : pblockCells(of.get(1));
        if (pblock == null || cells == null || !cells.isEmpty() && cells.get(0).getKind() != Kind.CELL) return false;
        if (top) pblock.getCells().add("");
        for (XdcObject c : cells) pblock.getCells().add(c.getName());
        return true;
    }

    /**
     * The cells to add to a pblock: of a search of the whole hierarchy, which may well find a module and the many
     * thousands of cells in it, without those inside of others, which are in the pblock with these
     */
    private List<XdcObject> pblockCells(Object v) {
        boolean isSearch = hasNetlist && v instanceof XdcQuery
                && new XdcOptions(((XdcQuery) v).args, FLAGS, VALUED).has("-hierarchical");
        if (!isSearch || !isResolved(v)) return objects(v);
        List<XdcObject> cells = ((XdcQuery) v).objects();
        Set<String> modules = new HashSet<>();
        for (XdcObject c : cells) {
            if (c.inst != null && !c.inst.getCellType().isLeafCellOrBlackBox()) modules.add(c.getName());
        }
        Map<Scope, Boolean> isInside = new IdentityHashMap<>();
        List<XdcObject> out = new ArrayList<>();
        for (XdcObject c : cells) {
            if (!isInside(c.scope, modules, isInside)) out.add(c);
        }
        return sorted(out);
    }

    private static boolean isInside(Scope s, Set<String> modules, Map<Scope, Boolean> known) {
        if (s == null || s.parent == null) return false;
        Boolean yes = known.get(s);
        if (yes == null) known.put(s, yes = modules.contains(s.name()) || isInside(s.parent, modules, known));
        return yes;
    }

    private boolean isPBlockRange(List<Object> args) {
        XdcOptions o = new XdcOptions(args, QUIET, new String[]{"-add"});
        PBlockConstraint pblock = o.getPositional().size() == 1 ? pblock(o.getPositional().get(0)) : null;
        if (pblock == null || device == null || !o.getUnknown().isEmpty()) return false;
        List<PBlockRange> ranges = new ArrayList<>();
        for (Map.Entry<String, Object> e : o.getSequence()) {
            if (!isResolved(e.getValue())) return false;
            if (!e.getKey().equals("-add")) continue;
            for (String range : XdcInterpreter.splitList(XdcInterpreter.toText(e.getValue()))) {
                try {
                    ranges.add(new PBlockRange(device, range));
                } catch (RuntimeException x) {
                    // One of what a PBlockRange cannot have, such as SLR0:SLR0
                    return false;
                }
            }
        }
        pblock.getPblock().addAll(ranges);
        return true;
    }

    // ------------------------------------------------------------------------------------------
    // Objects
    // ------------------------------------------------------------------------------------------

    /** Whether the queries in a value can be replaced by their objects */
    private boolean isResolved(Object v) {
        if (v instanceof XdcQuery) return isResolved((XdcQuery) v);
        if (v instanceof XdcText || v instanceof List) {
            for (Object e : v instanceof XdcText ? ((XdcText) v).parts : (List<?>) v) {
                if (!isResolved(e)) return false;
            }
        }
        return true;
    }

    private boolean isResolved(XdcQuery q) {
        Set<String> properties = PROPERTIES.get(q.command);
        if (properties == null) return false;
        boolean isByName = !hasNetlist || q.command.equals("get_ports");
        XdcOptions o = new XdcOptions(q.args, isByName ? QUIET : FLAGS, isByName ? NONE : VALUED);
        if (!o.getUnknown().isEmpty() || isByName && o.getPositional().size() != 1) return false;
        for (Object a : q.args) {
            if (!isResolved(a)) return false;
        }
        if (o.has("-hsc") && !o.get("-hsc").equals("/")) return false;
        try {
            if (o.has("-filter")) {
                XdcFilter f = XdcFilter.parse(XdcInterpreter.toText(o.get("-filter")), o.has("-regexp"),
                        o.has("-nocase"), q.scope);
                if (f != null && !f.reads(properties)) return false;
            }
            q.objects();
            return true;
        } catch (XdcException | IllegalArgumentException e) {
            return false;
        }
    }

    /** The objects that a value stands for, if they are known and all of one kind, else null */
    private List<XdcObject> objects(Object v) {
        if (v instanceof XdcObject) return Collections.singletonList((XdcObject) v);
        if (!(v instanceof List)) return null;
        List<XdcObject> out = new ArrayList<>();
        if (!(v instanceof XdcQuery)) {
            for (Object e : (List<?>) v) {
                List<XdcObject> l = objects(e);
                if (l == null) return null;
                out.addAll(l);
                if (!l.isEmpty() && out.get(0).getKind() != l.get(0).getKind()) return null;
            }
            return out;
        }
        XdcQuery q = (XdcQuery) v;
        if (!isResolved(q)) return null;
        if (q.command.equals("get_ports")) {
            // The names as they are, also of ports that the netlist does not have
            for (Object p : XdcQueries.patterns(new XdcOptions(q.args, QUIET, NONE))) {
                out.add(p instanceof XdcObject ? (XdcObject) p : XdcObject.ofName(Kind.PORT, p.toString()));
            }
            return out;
        }
        return hasNetlist && q.size() > 1 ? sorted(q.objects()) : q.objects();
    }

    /** The objects by name, each once */
    private static List<XdcObject> sorted(List<XdcObject> objects) {
        XdcObject[] all = objects.toArray(new XdcObject[0]);
        Arrays.sort(all, Comparator.comparing(XdcObject::getName));
        List<XdcObject> out = new ArrayList<>(all.length);
        for (int i = 0; i < all.length; i++) {
            if (i == 0 || !all[i].getName().equals(all[i - 1].getName())) out.add(all[i]);
        }
        return out;
    }

    // ------------------------------------------------------------------------------------------
    // Other commands
    // ------------------------------------------------------------------------------------------

    private void addArguments(List<Object> args, List<UnsupportedConstraintElement> out) {
        for (Object a : args) {
            out.add(SPACE);
            add(a, out);
        }
    }

    /** Adds the text that a value can be read from again. */
    private void add(Object v, List<UnsupportedConstraintElement> out) {
        if (v instanceof XdcText && !((XdcText) v).isScript && XdcInterpreter.isText(v)) v = v.toString();
        if (v instanceof XdcInterpreter.Joined && ((List<?>) v).size() == 1) v = ((List<?>) v).get(0);
        boolean isJoined = v instanceof XdcInterpreter.Joined;
        boolean isNested = ofTcl && v instanceof List && !(v instanceof XdcQuery)
                && ((List<?>) v).stream().anyMatch(e -> e instanceof List && !(isJoined && e instanceof XdcQuery));
        List<XdcObject> objects = isNested ? null : objects(v);
        if (objects != null) {
            out.add(query(objects));
        } else if (v instanceof XdcQuery) {
            List<UnsupportedConstraintElement> command = new ArrayList<>();
            command.add(OPEN);
            command.add(new NameConstraintElement(((XdcQuery) v).command));
            boolean outer = ofTcl;
            ofTcl = isOfTcl(((XdcQuery) v).command);
            addArguments(((XdcQuery) v).args, command);
            ofTcl = outer;
            command.add(CLOSE);
            out.add(new NestedCommandConstraintElement(command));
        } else if (v instanceof List) {
            addList((List<?>) v, out);
        } else if (v instanceof XdcText) {
            addText((XdcText) v, out);
        } else {
            addWord(v.toString(), out);
        }
    }

    /** Whether a command is one of Tcl's own: those of Vivado have names such as set_x */
    private static boolean isOfTcl(String command) {
        return command.indexOf('_') < 0;
    }

    private UnsupportedConstraintElement query(List<XdcObject> objects) {
        Kind kind = objects.isEmpty() ? Kind.CELL : objects.get(0).getKind();
        if (kind == Kind.PORT) {
            List<String> names = new ArrayList<>();
            for (XdcObject o : objects) names.add(o.getName());
            return new SyntaxConstraintElement(XDCTools.formatObjectQuery("get_ports", names, true));
        }
        List<QueryItem> items = new ArrayList<>(objects.size());
        for (XdcObject o : objects) {
            int slash = kind == Kind.PIN ? pinSlash(o) : -1;
            String name = o.getName();
            items.add(kind == Kind.CELL ? QueryItem.forCell(name) : kind == Kind.NET ? QueryItem.forNet(name)
                    : slash < 0 ? QueryItem.forTopPin(name)
                    : QueryItem.forPin(name.substring(0, slash), name.substring(slash + 1)));
        }
        return new DesignObjectQueryElement(kind == Kind.CELL ? QueryKind.CELL : kind == Kind.PIN ? QueryKind.PIN
                : QueryKind.NET, items, scope);
    }

    /** The index of the '/' between the names of the cell and the pin, or -1 */
    private static int pinSlash(XdcObject pin) {
        String name = pin.getName();
        return pin.pinName == null ? name.lastIndexOf('/') : name.length() - pin.pinName.length() - 1;
    }

    private void addList(List<?> v, List<UnsupportedConstraintElement> out) {
        if (v instanceof XdcInterpreter.Joined && v.stream().anyMatch(e -> e instanceof XdcQuery)) {
            // (a list has a query as one element)
            out.add(new SyntaxConstraintElement("[concat"));
            for (Object e : v) {
                out.add(SPACE);
                add(e instanceof XdcQuery ? e : new ArrayList<>(Collections.singletonList(e)), out);
            }
            out.add(CLOSE);
            return;
        }
        List<UnsupportedConstraintElement> elements = new ArrayList<>();
        boolean isCommand = false;
        for (Object e : v) {
            if (!elements.isEmpty()) elements.add(SPACE);
            int from = elements.size();
            add(e, elements);
            isCommand |= e instanceof String && ((String) e).matches("(?s).*[{}\\\\\n\r].*");
            for (UnsupportedConstraintElement x : elements.subList(from, elements.size())) {
                isCommand |= x instanceof DesignObjectQueryElement || x instanceof NestedCommandConstraintElement
                        || x instanceof SyntaxConstraintElement && x.toXdc().startsWith("[")
                        || x instanceof QuotedWordConstraintElement && ((QuotedWordConstraintElement) x).hasCommand();
            }
        }
        out.add(isCommand ? new SyntaxConstraintElement("[list ") : OPEN_BRACE);
        out.addAll(elements);
        out.add(isCommand ? CLOSE : CLOSE_BRACE);
    }

    private void addText(XdcText v, List<UnsupportedConstraintElement> out) {
        if (!v.isScript) {
            List<UnsupportedConstraintElement> parts = new ArrayList<>();
            addParts(v, parts);
            out.add(new QuotedWordConstraintElement(parts));
            return;
        }
        out.add(OPEN_BRACE);
        for (Object p : v.parts) {
            if (p instanceof String) {
                out.add(new NameConstraintElement((String) p));
            } else if (p instanceof XdcText) {
                // (it may be in quotes there)
                out.add(new SyntaxConstraintElement("[join [list "));
                add(p, out);
                out.add(CLOSE);
                out.add(CLOSE);
            } else {
                add(p, out);
            }
        }
        out.add(CLOSE_BRACE);
    }

    /** Adds the parts of a word. */
    private void addParts(XdcText v, List<UnsupportedConstraintElement> out) {
        for (Object p : v.parts) {
            List<XdcObject> objects = XdcInterpreter.isText(p) ? null : objects(p);
            if (objects != null) {
                for (XdcObject o : objects) {
                    if (o != objects.get(0)) out.add(new NameConstraintElement(" "));
                    addName(o, out);
                }
            } else if (XdcInterpreter.isText(p)) {
                out.add(new NameConstraintElement(XdcInterpreter.toText(p)));
            } else if (p instanceof XdcText) {
                addParts((XdcText) p, out);
            } else {
                List<UnsupportedConstraintElement> command = new ArrayList<>();
                add(p, command);
                out.add(new NestedCommandConstraintElement(command));
            }
        }
    }

    /** Adds the name of an object, as a part of a word. */
    private void addName(XdcObject o, List<UnsupportedConstraintElement> out) {
        String name = o.getName();
        int slash = o.getKind() == Kind.PIN ? pinSlash(o) : -1;
        if (o.getKind() == Kind.CELL) {
            out.add(new CellConstraintElement(name, scope));
        } else if (o.getKind() == Kind.NET) {
            out.add(new NetConstraintElement(name, scope));
        } else if (slash >= 0) {
            out.add(new CellConstraintElement(name.substring(0, slash), scope));
            out.add(new NameConstraintElement(name.substring(slash)));
        } else {
            out.add(new NameConstraintElement(name));
        }
    }

    private static void addWord(String s, List<UnsupportedConstraintElement> out) {
        if (s.isEmpty()) {
            out.add(new SyntaxConstraintElement("{}"));
        } else if (!XDCTools.pinNameNeedsQuoting(s)) {
            out.add(new NameConstraintElement(s));
        } else if (XDCTools.hasBalancedBraces(s)) {
            out.add(OPEN_BRACE);
            out.add(new NameConstraintElement(s));
            out.add(CLOSE_BRACE);
        } else {
            out.add(new NameConstraintElement(XDCTools.quotedName(s)));
        }
    }
}
