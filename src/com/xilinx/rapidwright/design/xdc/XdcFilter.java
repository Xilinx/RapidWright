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

import java.math.BigInteger;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import com.xilinx.rapidwright.design.xdc.XdcObject.Kind;
import com.xilinx.rapidwright.edif.EDIFCell;
import com.xilinx.rapidwright.edif.EDIFCellInst;
import com.xilinx.rapidwright.edif.EDIFNet;
import com.xilinx.rapidwright.edif.EDIFPort;
import com.xilinx.rapidwright.edif.EDIFPortInst;
import com.xilinx.rapidwright.edif.EDIFPropertyObject;
import com.xilinx.rapidwright.edif.EDIFPropertyValue;

/**
 * A -filter expression of an object query, as Vivado reads it: comparisons of a property with a value (==, !=, and =~
 * and !~ with a pattern), properties that are true or, after a '!', not, joined by &amp;&amp; and ||, which have the
 * same precedence, and parentheses. A property that the object cannot have does not compare to anything, not even
 * with != or '!'; one that is not set on the object is as an empty one, but no pattern matches it.
 */
final class XdcFilter {
    /** What a node is: both of two expressions, one of them, a comparison (or true property) or its opposite */
    private static final int AND = 0, OR = 1, IS = 2, IS_NOT = 3;

    private final int op;
    private final XdcFilter left;
    private final XdcFilter right;
    /** The property, in upper case */
    private final String property;
    /** The value to compare with, null for a property that is to be true or for a pattern */
    private final String value;
    private final NamePattern pattern;
    /** The scope SCOPED_NAME is relative to */
    private Scope scope;
    /** Whether the object is already known to pass this comparison */
    private boolean known;
    /** Whether an instance of the netlist has this property, for one that is not computed */
    private boolean missing;

    private XdcFilter(int op, XdcFilter left, XdcFilter right, String property, String value, NamePattern pattern) {
        this.op = op;
        this.left = left;
        this.right = right;
        this.property = property;
        this.value = value;
        this.pattern = pattern;
    }

    // ------------------------------------------------------------------------------------------
    // Reading
    // ------------------------------------------------------------------------------------------

    /** Reads an expression. */
    private static final class Reader {
        final String s;
        final boolean regexp;
        final boolean nocase;
        int p;

        Reader(String s, boolean regexp, boolean nocase) {
            this.s = s;
            this.regexp = regexp;
            this.nocase = nocase;
        }

        boolean skip(String t) {
            while (p < s.length() && s.charAt(p) <= ' ') p++;
            if (!s.startsWith(t, p)) return false;
            p += t.length();
            return true;
        }

        RuntimeException error() {
            return new IllegalArgumentException("syntax error at position " + p);
        }

        XdcFilter expression() {
            XdcFilter f = operand();
            while (true) {
                int op = skip("&&") ? AND : skip("||") ? OR : -1;
                if (op < 0) return f;
                f = new XdcFilter(op, f, operand(), null, null, null);
            }
        }

        XdcFilter operand() {
            if (skip("(")) {
                XdcFilter f = expression();
                if (!skip(")")) throw error();
                return f;
            }
            boolean not = skip("!");
            skip("");
            int start = p;
            while (p < s.length() && (Character.isLetterOrDigit(s.charAt(p)) || "_.:".indexOf(s.charAt(p)) >= 0)) p++;
            if (p == start) throw error();
            String prop = s.substring(start, p).toUpperCase(Locale.ROOT);
            boolean pattern = false;
            if (skip("=~")) {
                pattern = true;
            } else if (skip("!~")) {
                pattern = true;
                not = !not;
            } else if (skip("!=")) {
                not = !not;
            } else if (!skip("==")) {
                return new XdcFilter(not ? IS_NOT : IS, null, null, prop, null, null);
            }
            String v = value();
            NamePattern q = !pattern ? null : regexp ? NamePattern.regexp(v, nocase) : NamePattern.glob(v);
            if (pattern && q == null) throw error();
            return new XdcFilter(not ? IS_NOT : IS, null, null, prop, pattern ? null : v, q);
        }

        /** value := '"' text '"' | '{' text '}' | text without white space, parentheses, quotes and operators */
        String value() {
            skip("");
            char c = p < s.length() ? s.charAt(p) : 0;
            int start = p;
            if (c == '"' || c == '{') {
                p = s.indexOf(c == '"' ? '"' : '}', p + 1);
                if (p < 0) throw error();
                return s.substring(start + 1, p++);
            }
            while (p < s.length() && s.charAt(p) > ' ' && "()!=&|\"".indexOf(s.charAt(p)) < 0) p++;
            if (p == start) throw error();
            return s.substring(start, p);
        }
    }

    /**
     * @return The filter, or null if the expression is empty (all objects pass).
     * @throws IllegalArgumentException If it is not valid.
     */
    static XdcFilter parse(String expr, boolean regexp, boolean nocase, Scope scope) {
        Reader r = new Reader(expr, regexp, nocase);
        if (r.skip("") && r.p == expr.length()) return null;
        XdcFilter f = r.expression();
        r.skip("");
        if (r.p < expr.length()) throw r.error();
        f.setScope(scope);
        return f;
    }

    private void setScope(Scope s) {
        scope = s;
        if (left != null) {
            left.setScope(s);
            right.setScope(s);
        }
    }

    /** The properties that are computed; any other one is as set on the cells or nets of the netlist. */
    private static final Set<String> COMPUTED = new HashSet<>(Arrays.asList("NAME", "SCOPED_NAME", "REF_NAME",
            "LIB_CELL", "ORIG_REF_NAME", "PARENT", "PARENT_CELL", "IS_PRIMITIVE", "IS_SEQUENTIAL", "PRIMITIVE_TYPE",
            "PRIMITIVE_GROUP", "PRIMITIVE_SUBGROUP", "REF_PIN_NAME", "BUS_NAME", "DIRECTION", "IS_LEAF",
            "IS_CONNECTED", "IS_CLOCK", "IS_INVERTED", "IS_ENABLE", "IS_PRESET", "IS_CLEAR", "IS_RESET", "IS_SET"));

    /** The properties that depend on where an object is in the hierarchy */
    private static final Set<String> HIERARCHICAL = new HashSet<>(Arrays.asList("NAME", "SCOPED_NAME", "PARENT",
            "PARENT_CELL"));

    /** Tells the filter which of the other properties no net or no cell in the netlist has, and adds them to a set. */
    void check(NetlistIndex index, boolean ofNets, Set<String> notFound) {
        if (left != null) {
            left.check(index, ofNets, notFound);
            right.check(index, ofNets, notFound);
        } else if (!COMPUTED.contains(property)) {
            missing = !index.hasProperty(ofNets, property);
            if (missing) notFound.add(property);
        }
    }

    boolean reads(Set<String> properties) {
        return left == null ? properties.contains(property) : left.reads(properties) && right.reads(properties);
    }

    /**
     * @return A comparison of the name (NAME, or else SCOPED_NAME), or some of them of which one is enough, that all
     * objects that pass the filter pass, for objects to be looked for by name, or null if there is none.
     */
    XdcFilter nameComparison() {
        if (op == IS) {
            boolean byName = pattern != null ? pattern.isExact()
                    : value != null && value.indexOf('*') < 0 && value.indexOf('?') < 0;
            return byName && (property.equals("NAME") || isScopedName()) ? this : null;
        }
        if (op == IS_NOT) return null;
        XdcFilter l = left.nameComparison();
        XdcFilter r = right.nameComparison();
        if (op == OR) {
            if (l == null || r == null || l.isScopedName() != r.isScopedName()) return null;
            XdcFilter either = l == left && r == right ? this : new XdcFilter(OR, l, r, null, null, null);
            return either.namePattern() == null ? null : either;
        }
        // The one that starts with the longer path narrows the search most
        return l == null || r != null && r.namePattern().literalPath().length() > l.namePattern().literalPath().length()
                ? r : l;
    }

    boolean isScopedName() {
        return op == OR ? left.isScopedName() : "SCOPED_NAME".equals(property);
    }

    NamePattern namePattern() {
        return op == OR ? NamePattern.either(left.namePattern(), right.namePattern())
                : pattern != null ? pattern : NamePattern.glob(value);
    }

    /** @return A property that is not computed and that all objects have that pass the filter, or null. */
    String neededProperty() {
        if (left == null) return COMPUTED.contains(property) || compare(null, null) == (op == IS) ? null : property;
        String l = left.neededProperty();
        String r = right.neededProperty();
        return op == AND ? l != null ? l : r : l != null && l.equals(r) ? l : null;
    }

    /** @return The name of the instance that all cells that pass the filter are directly in, or null if there is none. */
    String neededParent() {
        if (op == AND) {
            String l = left.neededParent();
            return l != null ? l : right.neededParent();
        }
        boolean isExact = op == IS && property.equals("PARENT") && value != null && !isBoolean(value)
                && number(value) == null;
        return isExact ? value : null;
    }

    /** Sets whether the objects to test are known to pass this comparison. */
    void setKnown(boolean known) {
        this.known = known;
    }

    // ------------------------------------------------------------------------------------------
    // Evaluation
    // ------------------------------------------------------------------------------------------

    boolean test(XdcObject o) {
        if (known) return true;
        switch (op) {
            case AND:
                return left.test(o) && right.test(o);
            case OR:
                return left.test(o) || right.test(o);
            default:
                if (missing) return false;
                String v = get(o);
                return v != UNKNOWN && compare(v, o.inst == null ? null : o.inst.getCellType()) == (op == IS);
        }
    }

    /**
     * Evaluates the filter with what is known without the hierarchical name: of a cell (or, if inst is null, of all
     * cells of a type), of a pin of all cells of a type (if it is not -1), of a net, or of any object if all are null.
     * @return 1 if they pass, 0 if they do not, -1 if it depends on what is not known.
     */
    int testLocal(NetlistIndex.Type type, int pin, EDIFCellInst inst, EDIFNet net) {
        if (known) return 1;
        if (op == AND || op == OR) {
            int l = left.testLocal(type, pin, inst, net);
            int decides = op == OR ? 1 : 0;
            if (l == decides) return l;
            int r = right.testLocal(type, pin, inst, net);
            return r == decides || l == 1 - decides ? r : l;
        }
        if (missing) return 0;
        String v = net != null || type == null ? null : pin < 0 ? ofType(type.cell)
                : ofPin(type.cell, type.port(pin), type.pinName(pin));
        if (v == null) {
            if (net == null && inst == null || HIERARCHICAL.contains(property)) return -1;
            v = net != null ? ofNet(net) : ofInstance(inst, null, null);
        }
        return v != UNKNOWN && compare(v, type == null ? null : type.cell) == (op == IS) ? 1 : 0;
    }

    /** The value of a property that the object does not have (compared by identity) */
    private static final String UNKNOWN = new String("unknown");

    /** The value of the property of an object: null if it is not set, {@link #UNKNOWN} if objects do not have it */
    private String get(XdcObject o) {
        if (property.equals("NAME")) return o.getName();
        if (property.equals("SCOPED_NAME")) {
            String prefix = scope == null ? "" : scope.nameOf("");
            return o.getName().startsWith(prefix) ? o.getName().substring(prefix.length()) : UNKNOWN;
        }
        if (o.getKind() == Kind.PORT) return o.port == null ? UNKNOWN : ofPort(o);
        if (o.scope == null) return UNKNOWN;
        if (o.getKind() == Kind.NET) return property.equals("PARENT_CELL") ? o.scope.name() : ofNet(o.net);
        if (o.inst == null) return UNKNOWN;
        boolean pin = o.getKind() == Kind.PIN;
        String v = pin ? ofPin(o.inst.getCellType(), o.port, o.pinName) : ofType(o.inst.getCellType());
        return v != null ? v : property.equals("PARENT") ? o.scope.name()
                : property.equals("PARENT_CELL") ? o.scope.nameOf(o.inst.getName())
                : ofInstance(o.inst, o.port, o.pinName);
    }

    /** The value of the property of an instance or of a pin of it, null if not set */
    private String ofInstance(EDIFCellInst inst, EDIFPort port, String pinName) {
        switch (property) {
            case "IS_CONNECTED": {
                EDIFPortInst p = inst.getPortInst(pinName);
                return p != null && p.getNet() != null ? "1" : "0";
            }
            case "IS_INVERTED": {
                String inverted = ofNetlist(inst, "IS_" + port.getBusName() + "_INVERTED");
                return inverted != null && inverted.endsWith("1") ? "1" : "0";
            }
            case "ORIG_REF_NAME": {
                // As the netlist holds it on the instance or (as Vivado writes it) on the cell type
                String v = ofNetlist(inst, property);
                if (v == null) v = ofNetlist(inst.getCellType(), property);
                return v != null ? v : inst.getCellType().getName();
            }
            default:
                return ofNetlist(inst, property);
        }
    }

    private String ofNet(EDIFNet net) {
        if (property.equals("BUS_NAME")) {
            String bus = NetlistIndex.Type.busOf(net.getName());
            return bus == null ? "" : bus;
        }
        return COMPUTED.contains(property) ? UNKNOWN : ofNetlist(net, property);
    }

    /** @return The value of a property as the netlist holds it, in whichever case its name is, or null. */
    static String ofNetlist(EDIFPropertyObject o, String property) {
        EDIFPropertyValue v = o.getProperty(property);
        Map<String, EDIFPropertyValue> all = v == null ? o.getPropertiesMap() : null;
        if (all == null || all.isEmpty()) return v == null ? null : v.getValue();
        for (Map.Entry<String, EDIFPropertyValue> e : all.entrySet()) {
            if (e.getKey().equalsIgnoreCase(property)) return e.getValue().getValue();
        }
        return null;
    }

    static boolean hasProperty(EDIFPropertyObject o, String property) {
        Map<String, EDIFPropertyValue> all = o.getPropertiesMap();
        if (all.isEmpty()) return false;
        if (all.containsKey(property)) return true;
        for (String name : all.keySet()) {
            if (name.equalsIgnoreCase(property)) return true;
        }
        return false;
    }

    private String ofPort(XdcObject o) {
        switch (property) {
            case "DIRECTION":
                return o.port.isInput() ? "IN" : o.port.isOutput() ? "OUT" : "INOUT";
            case "BUS_NAME":
                return o.port.isBus() ? o.port.getBusName() : null;
            default:
                return UNKNOWN;
        }
    }

    /** The value of the property of the cells of a type, or null if it depends on the cell */
    private String ofType(EDIFCell type) {
        switch (property) {
            case "REF_NAME":
            case "LIB_CELL":
                return type.getName();
            case "IS_PRIMITIVE":
                return type.isLeafCellOrBlackBox() ? "1" : "0";
            case "IS_SEQUENTIAL":
                return CellTypes.isSequential(type) ? "1" : "0";
            case "PRIMITIVE_GROUP":
            case "PRIMITIVE_SUBGROUP":
            case "PRIMITIVE_TYPE": {
                String t = CellTypes.primitiveType(type);
                int dot = t.indexOf('.');
                return dot < 0 ? "" : property.equals("PRIMITIVE_GROUP") ? t.substring(0, dot)
                        : property.equals("PRIMITIVE_SUBGROUP") ? t.substring(dot + 1) : t + "." + type.getName();
            }
            case "NAME":
            case "SCOPED_NAME":
            case "PARENT":
            case "ORIG_REF_NAME":
                return null;
            default:
                return COMPUTED.contains(property) ? UNKNOWN : null;
        }
    }

    /** The value of the property of a pin of the cells of a type, or null if it depends on the cell */
    private String ofPin(EDIFCell type, EDIFPort port, String name) {
        switch (property) {
            case "REF_PIN_NAME":
                return name;
            case "BUS_NAME":
                return port.isBus() ? port.getBusName() : "";
            case "REF_NAME":
                return type.getName();
            case "DIRECTION":
                return port.isInput() ? "IN" : port.isOutput() ? "OUT" : "INOUT";
            case "IS_LEAF":
                return type.isLeafCellOrBlackBox() ? "1" : "0";
            case "IS_CLOCK":
                return CellTypes.isSequential(type) && CellTypes.isClockInput(port) ? "1" : "0";
            case "IS_ENABLE":
                return isRegisterPin(type, name, "CE");
            case "IS_PRESET":
                return isRegisterPin(type, name, "PRE");
            case "IS_CLEAR":
                return isRegisterPin(type, name, "CLR");
            case "IS_RESET":
                return isRegisterPin(type, name, "R");
            case "IS_SET":
                return isRegisterPin(type, name, "S");
            case "NAME":
            case "SCOPED_NAME":
            case "PARENT_CELL":
            case "IS_CONNECTED":
            case "IS_INVERTED":
                return null;
            default:
                return UNKNOWN;
        }
    }

    private static String isRegisterPin(EDIFCell type, String name, String pin) {
        return name.equals(pin) && CellTypes.primitiveType(type).startsWith("REGISTER.") ? "1" : "0";
    }

    private boolean compare(String v, EDIFCell type) {
        if (pattern != null) {
            if (v == null) return false;
            if (pattern.matches(v)) return true;
            // A pin of a processing system, as constraints name it
            String alias = property.equals("REF_PIN_NAME") ? CellTypes.constraintPinName(type, v) : null;
            return alias != null && pattern.matches(alias);
        }
        String a = v == null ? "" : v;
        if (value == null) return isTrue(a);
        if (value.equals(a) || property.equals("DIRECTION") && value.equalsIgnoreCase(a)) return true;
        if (property.equals("REF_PIN_NAME")) return value.equals(CellTypes.constraintPinName(type, a));
        if (isBoolean(value) && isBoolean(a)) return isTrue(value) == isTrue(a);
        BigInteger number = number(value);
        return number != null && number.equals(number(a));
    }

    private static boolean isBoolean(String s) {
        return isTrue(s) || s.equals("0") || s.equalsIgnoreCase("false") || s.equals("1'b0");
    }

    private static boolean isTrue(String s) {
        return s.equals("1") || s.equalsIgnoreCase("true") || s.equals("1'b1");
    }

    /** The value of a Verilog number, e.g. 12 or 8'hff, or null */
    private static BigInteger number(String s) {
        if (s.isEmpty() || !Character.isDigit(s.charAt(0))) return null;
        int q = s.indexOf('\'');
        int radix = 10;
        if (q >= 0) {
            char c = q + 1 < s.length() ? Character.toLowerCase(s.charAt(q + 1)) : 0;
            radix = c == 'b' ? 2 : c == 'o' ? 8 : c == 'd' ? 10 : c == 'h' ? 16 : 0;
            if (radix == 0) return null;
        }
        try {
            return new BigInteger(q < 0 ? s : s.substring(q + 2), radix);
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
